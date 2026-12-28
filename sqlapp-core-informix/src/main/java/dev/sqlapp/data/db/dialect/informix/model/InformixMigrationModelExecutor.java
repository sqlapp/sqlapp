/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.informix.model;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.informix.model.InformixModelCatalog.Relation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.migration.MigrationModel;
import dev.sqlapp.data.schemas.migration.MigrationModelUnitTestDefinition;
import dev.sqlapp.jdbc.transform.AbstractMigrationModelExecutor;
import dev.sqlapp.jdbc.transform.MigrationModelExecutionSettings;
import dev.sqlapp.jdbc.transform.MigrationModelOutputColumns;
import dev.sqlapp.jdbc.transform.MigrationModelQuery;
import dev.sqlapp.jdbc.transform.MigrationModelStages;
import dev.sqlapp.jdbc.transform.MigrationModelTransactionEvidence;
import dev.sqlapp.jdbc.sql.SqlParser;

/**
 * IBM Informix 12.10+ model builds inside a Runner-owned transaction (sqlapp
 * Transform). In a logged database Informix DDL is transactional, so a failed
 * run rolls back every output, ownership row and lineage change.
 * <ul>
 * <li>Informix has no object comments, so ownership and lineage live in the
 * {@value #STATE} table: one row per output with its relation name, the
 * {@code systables.tabid} sqlapp created and the incremental lineage. An
 * existing relation without a matching row is never taken over.</li>
 * <li>The state rows are also the run locks: {@link #beginRun} sets
 * {@code SET LOCK MODE TO WAIT} (3 seconds by default) and locks one row per
 * output in one sorted order, so sqlapp runs that write the same outputs
 * exclude each other. {@link #endRun} restores the previous lock mode.</li>
 * <li>A compatible existing table keeps the relation, its indexes, grants and
 * dependent views; its rows are replaced by DELETE and INSERT, or merged on the
 * primary key, from a result frozen in a temporary table. Informix allows no
 * statement after TRUNCATE in a transaction, so TRUNCATE is not offered.</li>
 * <li>Informix has no CREATE OR REPLACE VIEW: a view is dropped and created
 * again in the run, its existing columns must stay and its privileges are
 * granted again. Views with dependent views are refused, because DROP VIEW
 * drops them too.</li>
 * </ul>
 * The connection needs {@code DELIMIDENT=Y}; the database must be logged and
 * not MODE ANSI. Create one executor per run, as the shared Runner does.
 */
public final class InformixMigrationModelExecutor extends AbstractMigrationModelExecutor {
	/** Ownership, lineage and lock rows of outputs; reserved as a model name. */
	public static final String STATE = "SQLAPP_TRANSFORM_STATE";
	/** Default lock wait of a run. */
	public static final Duration DEFAULT_LOCK_TIMEOUT = Duration.ofSeconds(3);
	/** Lineage text, such as {@code sha256:<hex>}. */
	static final Pattern LINEAGE = Pattern.compile("[A-Za-z0-9_:-]{1,128}");
	private static final int MAX_VARCHAR = 255, MAX_LVARCHAR = 32739, MAX_PRECISION = 32;
	/**
	 * Informix lock conflicts: -243..-246 positioning/reading, -263, -271,
	 * -288/-289 table locks.
	 */
	private static final Set<Integer> LOCK_ERRORS = Set.of(-243, -244, -245, -246, -263, -271, -288, -289);
	private static final int UNIQUE_VIOLATION = -268;
	private static final Set<DataType> TYPES = EnumSet.of(DataType.BOOLEAN, DataType.SMALLINT, DataType.INT,
			DataType.BIGINT, DataType.REAL, DataType.DOUBLE, DataType.DECIMAL, DataType.NUMERIC, DataType.CHAR,
			DataType.VARCHAR, DataType.LONGVARCHAR, DataType.NCHAR, DataType.NVARCHAR, DataType.DATE, DataType.TIME,
			DataType.DATETIME, DataType.TIMESTAMP);
	private static final String PRIVILEGES = "SU*IDXARN";
	private static final List<String> PRIVILEGE_NAMES = List.of("SELECT", "UPDATE", "", "INSERT", "DELETE", "INDEX",
			"ALTER", "REFERENCES", "UNDER");

	/** An existing relation and its ownership row, if any. */
	record Output(Relation relation, boolean owned, String fingerprint) {
	}

	private Connection catalogConnection;
	private String user;
	private String serverVersion;
	private boolean stateExists;
	/** Relations looked up by name; a mapped null means none exists. */
	private final Map<String, Output> outputs = new HashMap<>();
	private Connection active;
	private Connection session;
	private Integer originalLockMode;
	private int lockTimeoutSeconds = (int) DEFAULT_LOCK_TIMEOUT.toSeconds();

	public InformixMigrationModelExecutor(Dialect dialect) {
		super(dialect);
	}

	private String name(MigrationModel model) {
		return dialect.unquote(model.name());
	}

	private String owner(MigrationModel model) {
		return model.schemaName() == null ? user : dialect.unquote(model.schemaName());
	}

	@Override
	public String identifier(String name) {
		if (dialect.unquote(name).getBytes(StandardCharsets.UTF_8).length > 128)
			throw new IllegalArgumentException("Informix model identifiers must fit 128 bytes: " + name);
		return super.identifier(name);
	}

	/**
	 * After {@link #validateModels}, a model without a schema is qualified with the
	 * connected user, who owns the relations sqlapp creates.
	 */
	@Override
	public String relation(MigrationModel model) {
		if (model.schemaName() == null && user != null)
			return qualified(user, model.name());
		return super.relation(model);
	}

	/** Informix has no VALUES table constructor and needs a FROM clause. */
	@Override
	public String fixtureRelation(MigrationModelUnitTestDefinition.Fixture fixture) {
		if (fixture.sql() != null)
			return super.fixtureRelation(fixture);
		if (fixture.rows().isEmpty())
			return "(SELECT " + fixture.columns().stream().map(c -> "CAST(NULL AS VARCHAR(1)) AS " + identifier(c))
					.collect(Collectors.joining(", ")) + " FROM SYSTABLES WHERE TABID = 1 AND 1=0)";
		List<String> rows = new ArrayList<>();
		for (var row : fixture.rows()) {
			List<String> values = new ArrayList<>();
			for (int i = 0; i < fixture.columns().size(); i++)
				values.add(literal(row.get(i)) + " AS " + identifier(fixture.columns().get(i)));
			rows.add("SELECT " + String.join(", ", values) + " FROM SYSTABLES WHERE TABID = 1");
		}
		return "(" + String.join(" UNION ALL ", rows) + ")";
	}

	/** Informix spells boolean literals 't' and 'f'. */
	@Override
	protected String literal(Object value) {
		if (value instanceof Boolean bool)
			return bool ? "'t'::BOOLEAN" : "'f'::BOOLEAN";
		return super.literal(value);
	}

	@Override
	public String predicateNotTrue(String expression) {
		return "CASE WHEN (" + expression + ") THEN 0 ELSE 1 END = 1";
	}

	// ---------------------------------------------------------------- catalog

	/** Read-only checks of the connection, models and existing outputs. */
	@Override
	public void validateModels(Connection connection, List<MigrationModel> models) throws SQLException {
		try {
			validate(connection, models);
		} catch (SQLException e) {
			if (lockConflict(e))
				throw new IllegalStateException("Another sqlapp Transform run holds the ownership rows of "
						+ models.stream().map(MigrationModel::name).toList() + "; run again after it ends", e);
			throw e;
		}
	}

	private void validate(Connection connection, List<MigrationModel> models) throws SQLException {
		validateStorage(models);
		readContext(connection);
		for (var model : models) {
			if (STATE.equals(name(model)))
				throw new IllegalArgumentException("Reserved Informix Transform relation: " + STATE);
			relation(model);
			if (model.materialization() == MigrationModel.Materialization.VIEW && !model.parameters().isEmpty())
				throw new IllegalArgumentException("Informix VIEW models require parameter-free SQL: " + model.name());
			for (var column : model.columns()) {
				validateType(declared(new Column(column.name()).setDataType(column.dataType())
						.setLength(column.length()).setScale(column.scale())));
				if ((column.dataType() == DataType.REAL || column.dataType() == DataType.DOUBLE)
						&& model.primaryKey().stream().anyMatch(key -> key.equalsIgnoreCase(column.name())))
					throw new IllegalArgumentException(
							"Informix Transform does not support floating-point primary keys: " + column.name());
			}
		}
		catalogConnection = null;
		outputs.clear();
		if (models.isEmpty())
			return;
		var names = new LinkedHashSet<String>();
		for (var model : models)
			names.add(name(model));
		names.add(STATE);
		var relations = InformixModelCatalog.read(connection, List.copyOf(names), user);
		Relation state = relations.get(STATE);
		List<String> problems = new ArrayList<>();
		if (state != null && (!"T".equals(state.type()) || !state.unsafe().isEmpty()
				|| !state.primaryKey().equals(List.of("RELATION"))
				|| !InformixModelCatalog.shape(connection, "SELECT * FROM " + qualified(state.owner(), STATE)).stream()
						.map(column -> column.substring(0, column.lastIndexOf(':'))).toList().equals(STATE_SHAPE)))
			problems.add(qualified(state.owner(), STATE)
					+ " is not the state table of sqlapp Transform; move it aside, since the name is reserved");
		stateExists = state != null;
		names.remove(STATE);
		Map<String, Object[]> rows = stateExists && problems.isEmpty()
				? InformixModelCatalog.state(connection, qualified(state.owner(), STATE), List.copyOf(names))
				: Map.of();
		for (var model : models) {
			Relation relation = relations.get(name(model));
			if (relation == null) {
				outputs.put(name(model), null);
				continue;
			}
			Object[] row = rows.get(relation.name());
			boolean owned = row != null && Objects.equals(row[0], relation.tabId());
			outputs.put(name(model), new Output(relation, owned, owned ? (String) row[1] : null));
			String problem = problem(model, relation, owned);
			if (problem != null)
				problems.add(problem);
		}
		if (!problems.isEmpty()) {
			outputs.clear();
			throw new IllegalArgumentException(
					"Existing outputs cannot be used by sqlapp Transform; nothing was changed:" + problems.stream()
							.distinct().map(p -> System.lineSeparator() + "  " + p).collect(Collectors.joining()));
		}
		catalogConnection = connection;
	}

	private static final List<String> STATE_SHAPE = List.of("RELATION:varchar(128,0)", "TAB_ID:int(10,0)",
			"FINGERPRINT:varchar(128,0)");

	private void readContext(Connection connection) throws SQLException {
		var metadata = connection.getMetaData();
		int major = metadata.getDatabaseMajorVersion(), minor = metadata.getDatabaseMinorVersion();
		if (major < 12 || major == 12 && minor < 10)
			throw new IllegalArgumentException("sqlapp Transform on Informix requires Informix 12.10 or later;"
					+ " the server is " + metadata.getDatabaseProductVersion());
		if (connection.isReadOnly())
			throw new IllegalArgumentException("Informix Transform requires a writable JDBC connection");
		serverVersion = metadata.getDatabaseProductVersion();
		try (var statement = connection.createStatement(); var rows = statement.executeQuery("""
				SELECT "tabname", USER, D.IS_LOGGING, D.IS_ANSI FROM SYSTABLES T, SYSMASTER:SYSDATABASES D
				WHERE T.TABID = 1 AND D.NAME = DBINFO('dbname')""")) {
			if (!rows.next())
				throw new SQLException("Cannot read the Informix database of the connection");
			if (!"systables".equals(rows.getString(1).strip()))
				throw new IllegalArgumentException("Informix Transform quotes every identifier: connect with"
						+ " DELIMIDENT=Y (for example jdbc:informix-sqli://host:port/db:INFORMIXSERVER=name;DELIMIDENT=Y)");
			user = rows.getString(2).strip();
			if (rows.getInt(3) == 0)
				throw new IllegalArgumentException("Informix Transform needs a logged database (CREATE DATABASE ..."
						+ " WITH LOG), so that a failed run rolls back its DDL");
			if (rows.getInt(4) != 0)
				throw new IllegalArgumentException("Informix Transform does not support MODE ANSI databases yet");
		}
	}

	/** Why an existing output must not be changed, or null. */
	private String problem(MigrationModel model, Relation relation, boolean owned) {
		String where = qualified(relation.owner(), relation.name());
		if (!"T".equals(relation.type()) && !"V".equals(relation.type()))
			return where + " is not a regular table or view (type " + relation.type() + ")";
		if (!owned)
			return where + " exists but was not created by sqlapp Transform (no ownership row in " + STATE + ")."
					+ " Keep, move or drop it after review; it is never taken over automatically";
		if (!relation.owner().equals(owner(model)))
			return where + " is owned by " + relation.owner() + " but model " + model.name() + " writes " + owner(model)
					+ "; Informix table names are unique in a database";
		var unsafe = relation.unsafe().stream()
				.filter(flag -> relation.view() || !InformixModelCatalog.FLAGS.subList(5, 8).contains(flag)).toList();
		if (!unsafe.isEmpty())
			return where + " has " + String.join(", ", unsafe) + ", which sqlapp Transform does not support yet";
		boolean view = model.materialization() == MigrationModel.Materialization.VIEW;
		if (view != relation.view())
			return where + ": it is a " + (relation.view() ? "view" : "table") + " but model " + model.name()
					+ " builds a " + (view ? "view" : "table")
					+ "; Informix Transform does not rebuild structure yet. Drop it after review to build it again";
		return null;
	}

	// ---------------------------------------------------------------- run

	@Override
	public void beginRun(Connection connection, List<MigrationModel> models, MigrationModelExecutionSettings settings)
			throws SQLException {
		active = null;
		if (connection.getAutoCommit())
			throw new IllegalArgumentException("Informix model execution requires a Runner-owned transaction");
		if (settings.rebuildStructure())
			throw new IllegalArgumentException(
					"Structural rebuilds (rebuildStructure) are not supported on Informix yet");
		if (settings.replacement() == MigrationModelExecutionSettings.Replacement.TRUNCATE)
			throw new IllegalArgumentException("Informix allows no statement after TRUNCATE in a transaction, so"
					+ " Transform replaces rows with DELETE; set replacement to AUTO or DELETE");
		int seconds = lockTimeoutSeconds(settings.lockTimeout());
		readContext(connection);
		Integer original;
		try (var statement = connection.createStatement();
				var rows = statement.executeQuery(
						"SELECT SQS_LOCKMODE FROM SYSMASTER:SYSSQLSTAT WHERE SQS_SESSIONID = DBINFO('sessionid')")) {
			original = rows.next() ? rows.getInt(1) : null;
		}
		statement(connection, "SET LOCK MODE TO WAIT " + seconds);
		session = connection;
		originalLockMode = original;
		lockTimeoutSeconds = seconds;
		validateModels(connection, models);
		var relations = new TreeSet<String>();
		for (var model : models)
			relations.add(name(model));
		try {
			ensureStateTable(connection);
			// One deterministic order for every run, so that two runs cannot deadlock.
			for (String relation : relations)
				lockOutput(connection, relation);
		} catch (SQLException e) {
			if (lockConflict(e))
				throw new IllegalStateException("Another sqlapp Transform run writes " + relations
						+ "; its lock was not released within " + seconds + " seconds. Run again after it ends.", e);
			throw e;
		}
		// Check the outputs again under the locks.
		validateModels(connection, models);
		active = connection;
	}

	static int lockTimeoutSeconds(Duration timeout) {
		Duration value = timeout == null ? DEFAULT_LOCK_TIMEOUT : timeout;
		if (value.getNano() != 0 || value.getSeconds() < 1 || value.getSeconds() > 32767)
			throw new IllegalArgumentException(
					"Informix lockTimeout must be a whole number of seconds between 1 and 32767: " + value);
		return (int) value.getSeconds();
	}

	static boolean lockConflict(SQLException failure) {
		for (Throwable cause = failure; cause != null; cause = cause.getCause())
			if (cause instanceof SQLException sql && LOCK_ERRORS.contains(sql.getErrorCode()))
				return true;
		return false;
	}

	private String stateTable() {
		return identifier(STATE);
	}

	private void ensureStateTable(Connection connection) throws SQLException {
		if (stateExists)
			return;
		try {
			// Row locks: the rows are the run locks of the outputs.
			statement(connection,
					"CREATE TABLE " + stateTable()
							+ " (\"RELATION\" VARCHAR(128) NOT NULL, \"TAB_ID\" INTEGER, \"FINGERPRINT\" VARCHAR(128),"
							+ " PRIMARY KEY (\"RELATION\") CONSTRAINT \"PK_" + uuid() + "\") LOCK MODE ROW");
		} catch (SQLException e) {
			if (e.getErrorCode() == -310)
				throw new IllegalStateException(
						"Another sqlapp Transform run created " + STATE + " at the same time; run again", e);
			throw e;
		}
		stateExists = true;
	}

	/**
	 * Locks the output's state row until the end of the transaction, adding it
	 * once.
	 */
	private void lockOutput(Connection connection, String relation) throws SQLException {
		if (touchStateRow(connection, relation) == 1)
			return;
		try (var statement = connection.prepareStatement("INSERT INTO " + stateTable()
				+ " (\"RELATION\", \"TAB_ID\", \"FINGERPRINT\") VALUES (?, NULL, NULL)")) {
			statement.setString(1, relation);
			statement.executeUpdate();
		} catch (SQLException e) {
			// A concurrent first run added the row and committed: lock it now.
			if (e.getErrorCode() != UNIQUE_VIOLATION || touchStateRow(connection, relation) != 1)
				throw e;
		}
	}

	private int touchStateRow(Connection connection, String relation) throws SQLException {
		try (var statement = connection.prepareStatement(
				"UPDATE " + stateTable() + " SET \"RELATION\" = \"RELATION\" WHERE \"RELATION\" = ?")) {
			statement.setString(1, relation);
			return statement.executeUpdate();
		}
	}

	private void writeState(Connection connection, String relation, int tabId, String fingerprint) throws SQLException {
		try (var statement = connection.prepareStatement(
				"UPDATE " + stateTable() + " SET \"TAB_ID\" = ?, \"FINGERPRINT\" = ? WHERE \"RELATION\" = ?")) {
			statement.setInt(1, tabId);
			statement.setString(2, fingerprint);
			statement.setString(3, relation);
			if (statement.executeUpdate() != 1)
				throw new SQLException("The Informix Transform state row of " + relation + " is missing");
		}
	}

	@Override
	public void endRun(Connection connection) throws SQLException {
		if (session != connection)
			return;
		session = null;
		active = null;
		String mode = originalLockMode == null || originalLockMode == 0 ? "NOT WAIT"
				: originalLockMode < 0 ? "WAIT" : "WAIT " + originalLockMode;
		statement(connection, "SET LOCK MODE TO " + mode);
	}

	/** Informix offers no lookup of a past transaction outcome by ID. */
	@Override
	public MigrationModelTransactionEvidence transactionEvidence(Connection connection) {
		return new MigrationModelTransactionEvidence(dialect.getProductName(), serverVersion, null, null, null,
				MigrationModelExecutionSettings.Replacement.DELETE, lockTimeoutSeconds * 1000L);
	}

	private Output requireRun(Connection connection, MigrationModel model) throws SQLException {
		if (active != connection || connection.getAutoCommit())
			throw new IllegalStateException(
					"Call beginRun on this connection before building Informix models; it takes the output locks");
		if (catalogConnection != connection || !outputs.containsKey(name(model)))
			validateModels(connection, List.of(model));
		return outputs.get(name(model));
	}

	// ---------------------------------------------------------------- build

	@Override
	public IncrementalState incrementalState(Connection connection, MigrationModel model) throws SQLException {
		Output output = requireRun(connection, model);
		if (output == null)
			return new IncrementalState(false, null);
		return new IncrementalState(true, output.relation().view() ? null : output.fingerprint());
	}

	@Override
	public void materialize(Connection connection, MigrationModel model, String selectSql) throws SQLException {
		Output output = requireRun(connection, model);
		if (model.isIncremental())
			throw new IllegalArgumentException(
					"Use materializeIncremental with lineage for Informix incremental models");
		if (model.materialization() == MigrationModel.Materialization.VIEW)
			buildView(connection, model, output, selectSql);
		else
			buildTable(connection, model, output, selectSql, false, null);
		outputs.remove(name(model));
	}

	@Override
	public void materializeIncremental(Connection connection, MigrationModel model, String selectSql,
			boolean incremental, String fingerprint) throws SQLException {
		Output output = requireRun(connection, model);
		if (!model.isIncremental())
			throw new IllegalArgumentException("Expected an Informix incremental model");
		if (fingerprint == null || !LINEAGE.matcher(fingerprint).matches())
			throw new IllegalArgumentException("Informix lineage must be 1 to 128 letters, digits, '_', '-' or ':'");
		if (incremental && !fingerprint.equals(incrementalState(connection, model).fingerprint()))
			throw new IllegalArgumentException(
					"Informix incremental lineage is missing or changed; use fullRefresh: " + model.name());
		buildTable(connection, model, output, selectSql, incremental, fingerprint);
		outputs.remove(name(model));
	}

	/**
	 * Informix has no CREATE OR REPLACE VIEW: the view is dropped and created in
	 * the run, which rolls back if the existing columns or privileges would change.
	 */
	private void buildView(Connection connection, MigrationModel model, Output output, String selectSql)
			throws SQLException {
		String query;
		try (var evaluated = SqlParser.getInstance().parse(dialect, selectSql).eval(new ParametersContext())) {
			if (!evaluated.getBindParameters().isEmpty())
				throw new IllegalArgumentException("Informix VIEW models require parameter-free SQL: " + model.name());
			query = MigrationModelQuery.select(dialect, evaluated.getSql());
		} catch (java.io.IOException failure) {
			throw new SQLException("Could not close Informix query parameters", failure);
		}
		String relation = relation(model);
		List<String> before = null;
		List<String[]> grants = List.of();
		if (output != null) {
			before = InformixModelCatalog.shape(connection, "SELECT * FROM " + relation);
			grants = InformixModelCatalog.grants(connection, output.relation().tabId());
			statement(connection, "DROP VIEW " + relation);
		}
		// Informix needs view column names for expressions; take them from the query.
		List<String> labels = new ArrayList<>();
		try (var prepared = connection.prepareStatement(query)) {
			var metadata = prepared.getMetaData();
			for (int i = 1; i <= metadata.getColumnCount(); i++)
				labels.add(identifier(metadata.getColumnLabel(i)));
		}
		statement(connection, "CREATE VIEW " + relation + " (" + String.join(", ", labels) + ") AS\n" + query);
		int tabId = InformixModelCatalog.tabId(connection, name(model));
		if (before != null) {
			List<String> after = InformixModelCatalog.shape(connection, "SELECT * FROM " + relation);
			if (after.size() < before.size() || !after.subList(0, before.size()).equals(before))
				throw new IllegalArgumentException(relation + ": view model " + model.name()
						+ " changes the names, types or order of existing columns " + before + " to " + after
						+ "; Informix Transform does not rebuild views yet, and the run is rolled back");
			for (String[] grant : grants)
				grant(connection, relation, grant);
			var restored = InformixModelCatalog.grants(connection, tabId);
			if (!same(restored, grants))
				throw new IllegalStateException(relation + ": the privileges of the view could not be restored after"
						+ " creating it again; the run is rolled back");
		}
		writeState(connection, name(model), tabId, null);
	}

	private static boolean same(List<String[]> left, List<String[]> right) {
		return left.stream().map(g -> String.join("\u0000", g)).sorted().toList()
				.equals(right.stream().map(g -> String.join("\u0000", g)).sorted().toList());
	}

	/**
	 * Grants one systabauth row again; upper case letters carry WITH GRANT OPTION.
	 */
	private void grant(Connection connection, String relation, String[] grant) throws SQLException {
		String grantee = "public".equals(grant[1]) ? "PUBLIC" : "'" + grant[1].replace("'", "''") + "'";
		for (boolean option : new boolean[] { false, true }) {
			List<String> privileges = new ArrayList<>();
			for (int i = 0; i < grant[2].length() && i < PRIVILEGES.length(); i++) {
				char c = grant[2].charAt(i);
				if (c == '-' || PRIVILEGE_NAMES.get(i).isEmpty())
					continue;
				if (Character.isUpperCase(c) == option)
					privileges.add(PRIVILEGE_NAMES.get(i));
			}
			if (!privileges.isEmpty())
				statement(connection, "GRANT " + String.join(", ", privileges) + " ON " + relation + " TO " + grantee
						+ (option ? " WITH GRANT OPTION" : ""));
		}
	}

	private void buildTable(Connection connection, MigrationModel model, Output output, String selectSql,
			boolean incremental, String fingerprint) throws SQLException {
		List<String> stages = new ArrayList<>();
		Throwable failure = null;
		try {
			Map<String, Object> parameters = new HashMap<>(model.parameters());
			if (model.isIncremental())
				parameters.put(MigrationModel.INCREMENTAL_PARAMETER, incremental);
			var values = new ParametersContext();
			values.putAll(parameters);
			Table source;
			String raw = stageName();
			try (var evaluated = SqlParser.getInstance().parse(dialect, selectSql).eval(values)) {
				var types = evaluated.getBindParameters().stream().flatMap(holder -> holder.stream())
						.map(parameter -> parameterType(parameter.getValue())).toList();
				String query = MigrationModelQuery
						.parameterCasts(MigrationModelQuery.select(dialect, evaluated.getSql()), types);
				try (var prepared = connection.prepareStatement(query)) {
					source = MigrationModelStages.describe(dialect, prepared.getMetaData());
				}
				for (var column : source.getColumns())
					validateType(column);
				declare(connection, raw, source.getColumns(), false);
				stages.add(raw);
				String columns = source.getColumns().stream().map(c -> identifier(c.getName()))
						.collect(Collectors.joining(", "));
				// Informix accepts a UNION in INSERT ... SELECT only inside a derived table.
				try (var statement = connection.prepareStatement(
						"INSERT INTO " + raw + " (" + columns + ") SELECT * FROM (" + query + ") Q")) {
					prepareParameters(evaluated);
					evaluated.setBind(statement);
					statement.execute();
				}
			} catch (java.io.IOException problem) {
				throw new SQLException("Could not close Informix stage parameters", problem);
			}
			MigrationModelOutputColumns.validate(model, source.getColumns().stream().map(Column::getName).toList(),
					false);
			Table desired = desired(model, source);
			validateConversions(connection, model, source, desired, raw);
			List<String> keys = keys(desired);
			if (!keys.isEmpty())
				checkKeys(connection, model, source, keys, raw);
			String typed = stageName();
			declare(connection, typed, desired.getColumns(), true);
			stages.add(typed);
			String columns = desired.getColumns().stream().map(c -> identifier(c.getName()))
					.collect(Collectors.joining(", "));
			statement(connection, "INSERT INTO " + typed + " (" + columns + ") SELECT "
					+ desired.getColumns().stream()
							.map(c -> cast(c, identifier(MigrationModelStages.find(source, c.getName()).getName())))
							.collect(Collectors.joining(", "))
					+ " FROM " + raw);
			String target = relation(model);
			int tabId;
			if (output == null) {
				createTable(connection, desired);
				statement(connection,
						"INSERT INTO " + target + " (" + columns + ") SELECT " + columns + " FROM " + typed);
				tabId = InformixModelCatalog.tabId(connection, name(model));
			} else {
				// Temporary tables report every column as nullable: take nullability from the
				// model.
				List<String> types = InformixModelCatalog.shape(connection, "SELECT * FROM " + typed),
						staged = new ArrayList<>(),
						actual = InformixModelCatalog.shape(connection, "SELECT * FROM " + target);
				for (int i = 0; i < types.size(); i++) {
					String type = types.get(i);
					staged.add(type.substring(0, type.lastIndexOf(':') + 1)
							+ (desired.getColumns().get(i).isNotNull() ? "NOT NULL" : "NULL"));
				}
				if (!staged.equals(actual) || !Set.copyOf(keys).equals(Set.copyOf(output.relation().primaryKey())))
					throw new IllegalArgumentException(target + ": model " + model.name() + " returns columns " + staged
							+ " with primary key " + keys + " but its table has " + actual + " with primary key "
							+ output.relation().primaryKey() + "; Informix Transform does not rebuild structure yet");
				if (incremental)
					statement(connection, merge(target, typed, desired, keys));
				else {
					statement(connection, "DELETE FROM " + target);
					statement(connection,
							"INSERT INTO " + target + " (" + columns + ") SELECT " + columns + " FROM " + typed);
				}
				tabId = output.relation().tabId();
			}
			writeState(connection, name(model), tabId, fingerprint);
		} catch (SQLException | RuntimeException problem) {
			failure = problem;
			throw problem;
		} finally {
			for (int i = stages.size() - 1; i >= 0; i--)
				try {
					statement(connection, "DROP TABLE " + stages.get(i));
				} catch (SQLException cleanup) {
					if (failure != null)
						failure.addSuppressed(cleanup);
					else
						throw cleanup;
				}
		}
	}

	private Table desired(MigrationModel model, Table source) {
		var table = new Table(name(model)).setSchemaName(owner(model));
		table.setDialect(dialect);
		if (model.hasDeclaredColumns())
			MigrationModelOutputColumns.populate(model, table);
		else
			for (var column : source.getColumns())
				table.getColumns().add(column.clone().setIdentity(false).setDefaultValue(null).setNullable(true));
		for (var column : table.getColumns())
			validateType(declared(column));
		if (!model.primaryKey().isEmpty()) {
			var keys = model.primaryKey().stream().map(key -> MigrationModelStages.find(table, key))
					.toArray(Column[]::new);
			// Informix primary key columns are NOT NULL.
			for (var key : keys)
				key.setNotNull(true);
			table.setPrimaryKey("PK_" + uuid(), keys);
		}
		return table;
	}

	/** Informix DECIMAL(p) is floating point: a declared decimal gets scale 0. */
	private static Column declared(Column column) {
		if ((column.getDataType() == DataType.DECIMAL || column.getDataType() == DataType.NUMERIC)
				&& column.getScale() == null)
			column.setScale(0);
		return column;
	}

	private static List<String> keys(Table table) {
		var key = table.getConstraints().getPrimaryKeyConstraint();
		return key == null ? List.of() : key.getColumns().stream().map(c -> c.getName()).toList();
	}

	/** Rejects NULL and duplicated primary keys among the staged rows. */
	private void checkKeys(Connection connection, MigrationModel model, Table source, List<String> keys, String raw)
			throws SQLException {
		List<String> names = keys.stream().map(key -> identifier(MigrationModelStages.find(source, key).getName()))
				.toList();
		String list = String.join(", ", names);
		String sql = "SELECT (SELECT COUNT(*) FROM " + raw + " WHERE "
				+ names.stream().map(n -> n + " IS NULL").collect(Collectors.joining(" OR "))
				+ "), (SELECT COUNT(*) FROM (SELECT " + list + " FROM " + raw + " WHERE "
				+ names.stream().map(n -> n + " IS NOT NULL").collect(Collectors.joining(" AND ")) + " GROUP BY " + list
				+ " HAVING COUNT(*) > 1) D) FROM SYSTABLES WHERE TABID = 1";
		try (var statement = connection.createStatement(); var rows = statement.executeQuery(sql)) {
			rows.next();
			long nulls = rows.getLong(1), duplicated = rows.getLong(2);
			if (nulls > 0 || duplicated > 0)
				throw new IllegalArgumentException("Rows of model " + model.name() + " do not fit primary key " + keys
						+ ": " + nulls + " rows with a NULL key, " + duplicated
						+ " duplicated keys. Make the model SQL return one row per key.");
		}
	}

	private String merge(String target, String typed, Table desired, List<String> keys) {
		String on = keys.stream().map(key -> "T." + identifier(key) + " = S." + identifier(key))
				.collect(Collectors.joining(" AND "));
		var updates = desired.getColumns().stream().map(Column::getName).filter(name -> !keys.contains(name))
				.map(name -> "T." + identifier(name) + " = S." + identifier(name)).toList();
		String columns = desired.getColumns().stream().map(c -> identifier(c.getName()))
				.collect(Collectors.joining(", "));
		String values = desired.getColumns().stream().map(c -> "S." + identifier(c.getName()))
				.collect(Collectors.joining(", "));
		return "MERGE INTO " + target + " T USING " + typed + " S ON " + on
				+ (updates.isEmpty() ? "" : " WHEN MATCHED THEN UPDATE SET " + String.join(", ", updates))
				+ " WHEN NOT MATCHED THEN INSERT (" + columns + ") VALUES (" + values + ")";
	}

	/**
	 * Fails when casting a value to its output type would change it. Informix
	 * compares text ignoring trailing blanks and truncates text silently on CAST,
	 * so character lengths are compared too.
	 */
	private void validateConversions(Connection connection, MigrationModel model, Table source, Table desired,
			String stage) throws SQLException {
		var sql = new MigrationModelStages.SqlExpressions(this::cast, InformixMigrationModelExecutor::different,
				expression -> "OCTET_LENGTH(" + expression + ")",
				expression -> "CAST(" + expression + " AS VARCHAR(64))",
				(column, expression) -> "CHAR_LENGTH(" + expression + ") > " + column.getLength());
		try {
			MigrationModelStages.validateConversions(connection, model, source, desired, stage, TYPES, this::identifier,
					(back, name) -> different(back, name) + " OR CHAR_LENGTH(" + back + ") <> CHAR_LENGTH(" + name
							+ ")",
					sql);
		} catch (SQLException e) {
			if ("22003".equals(e.getSQLState()) || e.getErrorCode() == -1226)
				throw new IllegalArgumentException("Model " + model.name() + " has values that do not fit its"
						+ " declared columns; convert them explicitly in the model SELECT", e);
			throw e;
		}
	}

	static String different(String left, String right) {
		return "(" + left + " <> " + right + " OR (" + left + " IS NULL AND " + right + " IS NOT NULL) OR (" + left
				+ " IS NOT NULL AND " + right + " IS NULL))";
	}

	private void validateType(Column column) {
		if (!TYPES.contains(column.getDataType()))
			throw new IllegalArgumentException("Unsupported Informix Transform type " + column.getDataType()
					+ " of column " + column.getName() + "; convert it explicitly in the model SELECT");
		if ((column.getDataType() == DataType.DECIMAL || column.getDataType() == DataType.NUMERIC)
				&& (column.getScale() == null || column.getScale() > MAX_PRECISION
						|| column.getLength() != null && column.getScale() > column.getLength()))
			throw new IllegalArgumentException("Column " + column.getName() + " is a floating-point Informix"
					+ " DECIMAL; cast it to DECIMAL(p,s) in the model SELECT or declare its type");
		if (column.getDataType().isCharacter() && column.getLength() == null)
			throw new IllegalArgumentException(
					"Informix text model columns require an explicit length: " + column.getName());
		if ((column.getDataType() == DataType.VARCHAR || column.getDataType() == DataType.NVARCHAR)
				&& column.getLength() != null && column.getLength() > MAX_VARCHAR)
			throw new IllegalArgumentException("Informix VARCHAR holds at most " + MAX_VARCHAR + " bytes; declare "
					+ column.getName() + " as LONGVARCHAR (LVARCHAR) instead");
		identifier(column.getName());
		type(column);
	}

	String type(Column column) {
		String sql = dialect.createSqlBuilder().addTypeDefinition(column).toString().strip();
		if (sql.isEmpty() || sql.contains("$"))
			throw new IllegalArgumentException(
					"Specify the length or precision of Informix model column " + column.getName());
		return sql;
	}

	private String cast(Column column, String expression) {
		return "CAST(" + expression + " AS " + type(column) + ")";
	}

	/**
	 * Type of a bound parameter: Informix cannot prepare an untyped parameter in a
	 * select list.
	 */
	static String parameterType(Object value) {
		if (value == null)
			return "VARCHAR(1)";
		if (value instanceof CharSequence || value instanceof Character) {
			int length = value.toString().getBytes(StandardCharsets.UTF_8).length;
			if (length > MAX_LVARCHAR)
				throw new IllegalArgumentException(
						"Informix text model parameters hold at most " + MAX_LVARCHAR + " bytes");
			return length <= MAX_VARCHAR ? "VARCHAR(" + Math.max(1, length) + ")" : "LVARCHAR(" + length + ")";
		}
		if (value instanceof Boolean)
			return "BOOLEAN";
		if (value instanceof Byte || value instanceof Short)
			return "SMALLINT";
		if (value instanceof Integer)
			return "INTEGER";
		if (value instanceof Long)
			return "BIGINT";
		if (value instanceof Float)
			return "SMALLFLOAT";
		if (value instanceof Double)
			return "FLOAT";
		if (value instanceof java.math.BigDecimal decimal) {
			int scale = Math.max(0, decimal.scale());
			if (scale > MAX_PRECISION || decimal.precision() - decimal.scale() > MAX_PRECISION - scale)
				throw new IllegalArgumentException(
						"Informix decimal model parameter exceeds precision " + MAX_PRECISION);
			return "DECIMAL(" + MAX_PRECISION + "," + scale + ")";
		}
		if (value instanceof java.math.BigInteger integer) {
			if (integer.abs().toString().length() > MAX_PRECISION)
				throw new IllegalArgumentException(
						"Informix decimal model parameter exceeds precision " + MAX_PRECISION);
			return "DECIMAL(" + MAX_PRECISION + ",0)";
		}
		if (value instanceof java.sql.Timestamp || value instanceof java.time.LocalDateTime)
			return "DATETIME YEAR TO FRACTION(5)";
		if (value instanceof java.sql.Date || value instanceof java.time.LocalDate)
			return "DATE";
		if (value instanceof java.sql.Time || value instanceof java.time.LocalTime)
			return "DATETIME HOUR TO SECOND";
		throw new IllegalArgumentException(
				"Unsupported Informix model parameter type: " + value.getClass().getSimpleName());
	}

	/** A temporary table, private to the session and dropped after the model. */
	private void declare(Connection connection, String stage, List<Column> columns, boolean notNull)
			throws SQLException {
		statement(connection,
				"CREATE TEMP TABLE " + stage + " (" + columns.stream().map(
						c -> identifier(c.getName()) + " " + type(c) + (notNull && c.isNotNull() ? " NOT NULL" : ""))
						.collect(Collectors.joining(", ")) + ") WITH NO LOG");
	}

	private void createTable(Connection connection, Table table) throws SQLException {
		var registry = dialect.createSqlFactoryRegistry();
		registry.getOptions().setCreateIfNotExists(false);
		registry.getOptions().setDecorateSchemaName(true);
		registry.getOptions().setForceQuoteNames(true);
		for (var operation : registry.createSqlRequired(table, SqlType.CREATE))
			statement(connection, operation.getSqlText());
	}

	private static void statement(Connection connection, String sql) throws SQLException {
		try (var statement = connection.createStatement()) {
			statement.execute(sql);
		}
	}

	private static String uuid() {
		return UUID.randomUUID().toString().replace("-", "").toUpperCase(Locale.ROOT);
	}

	private static String stageName() {
		return "\"sqlapp_m_" + uuid().toLowerCase(Locale.ROOT) + "\"";
	}

	@Override
	public String toString() {
		return "InformixMigrationModelExecutor[" + Objects.toString(user) + "]";
	}
}
