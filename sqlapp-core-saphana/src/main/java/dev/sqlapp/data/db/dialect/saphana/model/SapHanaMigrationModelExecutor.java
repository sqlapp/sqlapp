/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.saphana.model;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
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
 * SAP HANA 2.0 model builds inside a Runner-owned transaction (sqlapp Transform
 * 1a). {@link #beginRun} turns off the session's DDL auto-commit, so CREATE,
 * COMMENT and every row change of a run commit or roll back together.
 * <ul>
 * <li>Every output carries a management marker in its comment, written when
 * sqlapp creates it: a hash of the resolved schema and relation and, for
 * incremental models, the lineage fingerprint. An existing relation without a
 * matching marker is never taken over.</li>
 * <li>A compatible existing table keeps the relation, its indexes, grants and
 * dependent views; only its rows are replaced, by DELETE (AUTO) or TRUNCATE,
 * from a result frozen in a local temporary table. A changed structure, a
 * changed view shape, a changed row or column store and a kind change are
 * refused; structural rebuilds are not supported yet.</li>
 * <li>{@link #beginRun} sets the session lock wait timeout (3 seconds by
 * default) and locks one row per output in the schema's {@value #LOCK_TABLE}
 * table, in one sorted order, so sqlapp runs that write the same outputs
 * exclude each other. A HANA lock wait timeout rolls back the whole
 * transaction. {@link #endRun} restores the lock wait timeout and DDL
 * auto-commit.</li>
 * <li>Storage ROWSTORE or COLUMNSTORE creates a row or column table; the
 * default is a column table.</li>
 * </ul>
 * Create one executor per run, as the shared Runner does.
 */
public final class SapHanaMigrationModelExecutor extends AbstractMigrationModelExecutor {
	/**
	 * Table of output lock rows in each output schema; reserved as a model name.
	 */
	public static final String LOCK_TABLE = "SQLAPP_TRANSFORM_LOCK";
	/** Default lock wait of a run. */
	public static final Duration DEFAULT_LOCK_TIMEOUT = Duration.ofSeconds(3);
	static final String MARKER_PREFIX = "sqlapp-hana-transform:1";
	static final String LOCK_MARKER = "sqlapp-hana-transform-lock:1";
	private static final String LOCK_COLUMN = "RELATION";
	/** SAP HANA identifiers hold at most 127 characters. */
	private static final int IDENTIFIER_LENGTH = 127;
	/** Longest NVARCHAR and VARBINARY of SAP HANA 2. */
	private static final int MAX_LENGTH = 5000;
	/** Lineage text kept in the comment, such as {@code sha256:<hex>}. */
	static final Pattern LINEAGE = Pattern.compile("[A-Za-z0-9_:-]{1,128}");
	/** Lock wait timeout (131) and deadlock (133) roll back the transaction. */
	private static final Set<Integer> ROLLED_BACK = Set.of(131, 133);
	private static final int UNIQUE_VIOLATION = 301;
	private static final Set<DataType> TYPES = EnumSet.of(DataType.BOOLEAN, DataType.UTINYINT, DataType.SMALLINT,
			DataType.INT, DataType.BIGINT, DataType.REAL, DataType.DOUBLE, DataType.DECIMAL, DataType.NUMERIC,
			DataType.VARCHAR, DataType.NVARCHAR, DataType.VARBINARY, DataType.DATE, DataType.TIME, DataType.DATETIME,
			DataType.TIMESTAMP);

	/** Parsed management marker. */
	record Marker(String id, String lineage) {
		String text() {
			return MARKER_PREFIX + " id=" + id + (lineage == null ? "" : " lineage=" + lineage);
		}

		/** @return the marker, or null when the comment is not one of this format */
		static Marker parse(String comment) {
			if (comment == null || !comment.startsWith(MARKER_PREFIX + " "))
				return null;
			Map<String, String> values = new HashMap<>();
			for (String part : comment.substring(MARKER_PREFIX.length() + 1).split(" ")) {
				int eq = part.indexOf('=');
				if (eq <= 0 || values.put(part.substring(0, eq), part.substring(eq + 1)) != null)
					return null;
			}
			if (!Set.of("id", "lineage").containsAll(values.keySet()) || values.get("id") == null)
				return null;
			return new Marker(values.get("id"), values.get("lineage"));
		}

		/**
		 * Stable identity of a resolved output: base64url SHA-256 of schema and name.
		 */
		static String id(String schema, String name) {
			return Base64.getUrlEncoder().withoutPadding()
					.encodeToString(sha256((schema + "\u0000" + name).getBytes(StandardCharsets.UTF_8)));
		}
	}

	/** What the catalog says about an existing relation; kind is T or V. */
	record Output(String schema, String name, String kind, String store, String comment, List<String> unsafe,
			List<String> primaryKey) {
	}

	private Connection catalogConnection;
	private String currentSchema;
	private String serverVersion;
	/** Relations looked up, by "schema\0name"; a mapped null means none exists. */
	private final Map<String, Output> outputs = new HashMap<>();
	private Connection active;
	private Connection session;
	private long originalLockTimeout;
	private boolean originalDdlAutoCommit;
	private long lockTimeoutMillis = DEFAULT_LOCK_TIMEOUT.toMillis();
	private MigrationModelExecutionSettings.Replacement replacement = MigrationModelExecutionSettings.Replacement.DELETE;

	public SapHanaMigrationModelExecutor(Dialect dialect) {
		super(dialect);
	}

	private static byte[] sha256(byte[] value) {
		try {
			return MessageDigest.getInstance("SHA-256").digest(value);
		} catch (NoSuchAlgorithmException impossible) {
			throw new IllegalStateException(impossible);
		}
	}

	private static String key(String schema, String name) {
		return schema + "\u0000" + name;
	}

	private String schema(MigrationModel model) {
		return model.schemaName() == null ? currentSchema : dialect.unquote(model.schemaName());
	}

	@Override
	public boolean supportsStorage(MigrationModel.Storage storage) {
		return true;
	}

	@Override
	public String identifier(String name) {
		if (dialect.unquote(name).codePointCount(0, dialect.unquote(name).length()) > IDENTIFIER_LENGTH)
			throw new IllegalArgumentException(
					"SAP HANA model identifiers must fit " + IDENTIFIER_LENGTH + " characters: " + name);
		return super.identifier(name);
	}

	/**
	 * After {@link #validateModels}, a model without a schema is qualified with
	 * CURRENT_SCHEMA, the schema its lock row and marker are derived from.
	 */
	@Override
	public String relation(MigrationModel model) {
		if (model.schemaName() == null && currentSchema != null)
			return qualified(currentSchema, model.name());
		return super.relation(model);
	}

	/** SAP HANA has no VALUES table constructor and needs FROM DUMMY. */
	@Override
	public String fixtureRelation(MigrationModelUnitTestDefinition.Fixture fixture) {
		if (fixture.sql() != null)
			return super.fixtureRelation(fixture);
		if (fixture.rows().isEmpty())
			return "(SELECT " + fixture.columns().stream().map(c -> "CAST(NULL AS NVARCHAR(1)) AS " + identifier(c))
					.collect(Collectors.joining(", ")) + " FROM DUMMY WHERE 1=0)";
		List<String> rows = new ArrayList<>();
		for (var row : fixture.rows()) {
			List<String> values = new ArrayList<>();
			for (int i = 0; i < fixture.columns().size(); i++)
				values.add(literal(row.get(i)) + " AS " + identifier(fixture.columns().get(i)));
			rows.add("SELECT " + String.join(", ", values) + " FROM DUMMY");
		}
		return "(" + String.join(" UNION ALL ", rows) + ")";
	}

	/** Unicode text literals, so fixtures keep characters outside ASCII. */
	@Override
	protected String literal(Object value) {
		if (value instanceof CharSequence || value instanceof Character)
			return "N'" + value.toString().replace("'", "''") + "'";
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
		validateStorage(models);
		readContext(connection);
		for (var model : models) {
			if (LOCK_TABLE.equals(dialect.unquote(model.name())))
				throw new IllegalArgumentException("Reserved SAP HANA Transform relation: " + LOCK_TABLE);
			relation(model);
			if (model.materialization() == MigrationModel.Materialization.VIEW && !model.parameters().isEmpty())
				throw new IllegalArgumentException("SAP HANA VIEW models require parameter-free SQL: " + model.name());
			for (var column : model.columns()) {
				var definition = new Column(column.name()).setDataType(column.dataType()).setLength(column.length())
						.setScale(column.scale());
				validateType(definition);
				if ((column.dataType() == DataType.DECIMAL || column.dataType() == DataType.NUMERIC)
						&& column.length() == null)
					throw new IllegalArgumentException("Declare the precision of SAP HANA decimal model column "
							+ column.name() + "; DECIMAL without precision is a floating-point decimal");
				if ((column.dataType() == DataType.REAL || column.dataType() == DataType.DOUBLE)
						&& model.primaryKey().stream().anyMatch(key -> key.equalsIgnoreCase(column.name())))
					throw new IllegalArgumentException(
							"SAP HANA Transform does not support floating-point primary keys: " + column.name());
			}
		}
		catalogConnection = null;
		outputs.clear();
		if (models.isEmpty())
			return;
		var names = new LinkedHashSet<String>();
		for (var model : models) {
			names.add(key(schema(model), dialect.unquote(model.name())));
			names.add(key(schema(model), LOCK_TABLE));
		}
		for (String name : names)
			outputs.put(name, null);
		outputs.putAll(readOutputs(connection, List.copyOf(names)));
		List<String> problems = new ArrayList<>();
		for (var model : models) {
			Output output = outputs.get(key(schema(model), dialect.unquote(model.name())));
			if (output != null) {
				String problem = problem(model, output);
				if (problem != null)
					problems.add(problem);
			}
			Output lock = outputs.get(key(schema(model), LOCK_TABLE));
			if (lock != null && (!"T".equals(lock.kind()) || !LOCK_MARKER.equals(lock.comment())
					|| !lock.unsafe().isEmpty() || !lock.primaryKey().equals(List.of(LOCK_COLUMN))))
				problems.add(qualified(lock.schema(), LOCK_TABLE)
						+ " is not the lock table of sqlapp Transform; move it aside, since the name is reserved");
		}
		if (!problems.isEmpty()) {
			outputs.clear();
			throw new IllegalArgumentException(
					"Existing outputs cannot be used by sqlapp Transform; nothing was changed:" + problems.stream()
							.distinct().map(p -> System.lineSeparator() + "  " + p).collect(Collectors.joining()));
		}
		catalogConnection = connection;
	}

	private void readContext(Connection connection) throws SQLException {
		var metadata = connection.getMetaData();
		if (metadata.getDatabaseMajorVersion() != 2)
			throw new IllegalArgumentException("sqlapp Transform on SAP HANA requires SAP HANA 2.0; the server is "
					+ metadata.getDatabaseProductVersion());
		if (connection.isReadOnly())
			throw new IllegalArgumentException("SAP HANA Transform requires a writable JDBC connection");
		serverVersion = metadata.getDatabaseProductVersion();
		try (var statement = connection.createStatement();
				var rows = statement.executeQuery("SELECT CURRENT_SCHEMA FROM DUMMY")) {
			currentSchema = rows.next() ? rows.getString(1) : null;
		}
		if (currentSchema == null || currentSchema.isEmpty())
			throw new IllegalArgumentException("SAP HANA Transform needs a CURRENT_SCHEMA");
	}

	/** Two catalog queries for the whole set: relations and their primary keys. */
	private Map<String, Output> readOutputs(Connection connection, List<String> names) throws SQLException {
		Map<String, List<String>> keys = new HashMap<>();
		try (PreparedStatement statement = connection.prepareStatement(
				"SELECT SCHEMA_NAME, TABLE_NAME, COLUMN_NAME FROM CONSTRAINTS WHERE IS_PRIMARY_KEY = 'TRUE' AND ("
						+ SapHanaModelCatalog.where(names.size(), "SCHEMA_NAME", "TABLE_NAME")
						+ ") ORDER BY SCHEMA_NAME, TABLE_NAME, POSITION")) {
			bindNames(statement, names, 1);
			try (var rows = statement.executeQuery()) {
				while (rows.next())
					keys.computeIfAbsent(key(rows.getString(1), rows.getString(2)), k -> new ArrayList<>())
							.add(rows.getString(3));
			}
		}
		Map<String, Output> result = new LinkedHashMap<>();
		try (PreparedStatement statement = connection.prepareStatement(SapHanaModelCatalog.outputsSql(names.size()))) {
			bindNames(statement, names, 1);
			bindNames(statement, names, 1 + 2 * names.size());
			try (var rows = statement.executeQuery()) {
				while (rows.next()) {
					String schema = rows.getString(1), name = rows.getString(2);
					result.put(key(schema, name),
							new Output(schema, name, rows.getString(3), rows.getString(4), rows.getString(5),
									SapHanaModelCatalog.unsafe(rows),
									List.copyOf(keys.getOrDefault(key(schema, name), List.of()))));
				}
			}
		}
		return result;
	}

	private static void bindNames(PreparedStatement statement, List<String> names, int first) throws SQLException {
		int index = first;
		for (String name : names) {
			int separator = name.indexOf('\u0000');
			statement.setString(index++, name.substring(0, separator));
			statement.setString(index++, name.substring(separator + 1));
		}
	}

	/** Why an existing output must not be changed, or null. */
	private String problem(MigrationModel model, Output output) {
		String where = qualified(output.schema(), output.name());
		Marker marker = Marker.parse(output.comment());
		if (marker == null)
			return where + " exists but was not created by sqlapp Transform (no management marker)."
					+ " Keep, move or drop it after review; it is never taken over automatically";
		if (!marker.id().equals(Marker.id(output.schema(), output.name())))
			return where + " carries the marker of another relation; a renamed or moved output is not taken over";
		if (!output.unsafe().isEmpty())
			return where + " has " + String.join(", ", output.unsafe())
					+ ", which sqlapp Transform does not support yet";
		boolean view = model.materialization() == MigrationModel.Materialization.VIEW;
		if (view != "V".equals(output.kind()))
			return where + ": it is a " + ("V".equals(output.kind()) ? "view" : "table") + " but model " + model.name()
					+ " builds a " + (view ? "view" : "table")
					+ "; SAP HANA Transform does not rebuild structure yet. Drop it after review to build it again";
		String store = store(model);
		if (store != null && !store.equals(output.store()))
			return where + " is a " + output.store().toLowerCase(Locale.ROOT) + " table but model " + model.name()
					+ " asks for storage " + model.storage() + "; SAP HANA Transform does not rebuild structure yet";
		return null;
	}

	/** Catalog TABLE_TYPE an explicit storage asks for, or null. */
	private static String store(MigrationModel model) {
		return switch (model.storage()) {
		case ROWSTORE -> "ROW";
		case COLUMNSTORE -> "COLUMN";
		default -> null;
		};
	}

	// ---------------------------------------------------------------- run

	@Override
	public void beginRun(Connection connection, List<MigrationModel> models, MigrationModelExecutionSettings settings)
			throws SQLException {
		active = null;
		if (connection.getAutoCommit())
			throw new IllegalArgumentException("SAP HANA model execution requires a Runner-owned transaction");
		if (settings.rebuildStructure())
			throw new IllegalArgumentException(
					"Structural rebuilds (rebuildStructure) are not supported on SAP HANA yet");
		long millis = lockTimeoutMillis(settings.lockTimeout());
		var chosen = settings.replacement() == MigrationModelExecutionSettings.Replacement.TRUNCATE
				? MigrationModelExecutionSettings.Replacement.TRUNCATE
				: MigrationModelExecutionSettings.Replacement.DELETE;
		validateModels(connection, models);
		long originalTimeout;
		boolean originalDdl;
		try (var statement = connection.createStatement()) {
			try (var rows = statement.executeQuery(
					"SELECT LOCK_WAIT_TIMEOUT FROM M_TRANSACTIONS WHERE CONNECTION_ID = CURRENT_CONNECTION")) {
				if (!rows.next())
					throw new IllegalArgumentException("Cannot read the SAP HANA lock wait timeout of this session"
							+ " from M_TRANSACTIONS; Transform restores it after the run");
				originalTimeout = rows.getLong(1);
			}
			try (var rows = statement.executeQuery("SELECT VALUE FROM M_SESSION_CONTEXT"
					+ " WHERE CONNECTION_ID = CURRENT_CONNECTION AND KEY = 'DDL_AUTO_COMMIT'")) {
				originalDdl = !rows.next() || !"FALSE".equalsIgnoreCase(rows.getString(1));
			}
			statement.execute("SET TRANSACTION AUTOCOMMIT DDL OFF");
			session = connection;
			originalLockTimeout = originalTimeout;
			originalDdlAutoCommit = originalDdl;
			statement.execute("SET TRANSACTION LOCK WAIT TIMEOUT " + millis);
		}
		lockTimeoutMillis = millis;
		replacement = chosen;
		var schemas = new TreeSet<String>();
		var relations = new TreeSet<String>();
		for (var model : models) {
			schemas.add(schema(model));
			relations.add(key(schema(model), dialect.unquote(model.name())));
		}
		try {
			for (String schema : schemas)
				ensureLockTable(connection, schema);
			// One deterministic order for every run, so that two runs cannot deadlock.
			for (String relation : relations)
				lockOutput(connection, relation);
		} catch (SQLException e) {
			if (rolledBack(e))
				throw new IllegalStateException("Another sqlapp Transform run writes "
						+ relations.stream().map(r -> r.replace('\u0000', '.')).toList()
						+ "; its lock was not released within " + millis
						+ " ms and SAP HANA rolled back the transaction. Run again after it ends.", e);
			throw e;
		}
		// Check the outputs again under the locks.
		validateModels(connection, models);
		active = connection;
	}

	static long lockTimeoutMillis(Duration timeout) {
		Duration value = timeout == null ? DEFAULT_LOCK_TIMEOUT : timeout;
		if (value.getNano() % 1_000_000 != 0 || value.toMillis() < 1 || value.toMillis() > Integer.MAX_VALUE)
			throw new IllegalArgumentException(
					"SAP HANA lockTimeout must be a whole number of milliseconds between 1 ms and " + Integer.MAX_VALUE
							+ " ms: " + value);
		return value.toMillis();
	}

	/** Lock wait timeout or deadlock: SAP HANA rolled back the transaction. */
	static boolean rolledBack(SQLException failure) {
		for (Throwable cause = failure; cause != null; cause = cause.getCause())
			if (cause instanceof SQLException sql && ROLLED_BACK.contains(sql.getErrorCode()))
				return true;
		return false;
	}

	private void ensureLockTable(Connection connection, String schema) throws SQLException {
		if (outputs.get(key(schema, LOCK_TABLE)) != null)
			return;
		var table = new Table(LOCK_TABLE).setSchemaName(schema);
		table.setDialect(dialect);
		table.getColumns().add(new Column(LOCK_COLUMN).setDataType(DataType.NVARCHAR)
				.setLength((long) IDENTIFIER_LENGTH).setNotNull(true));
		table.setPrimaryKey("PK_" + uuid(), table.getColumns().get(LOCK_COLUMN));
		try {
			createTable(connection, table);
		} catch (SQLException e) {
			// 288: the name is taken, by a run that created the table meanwhile.
			if (e.getErrorCode() == 288)
				throw new IllegalStateException("Another sqlapp Transform run created " + qualified(schema, LOCK_TABLE)
						+ " at the same time; run again", e);
			throw e;
		}
		comment(connection, "TABLE", qualified(schema, LOCK_TABLE), LOCK_MARKER);
	}

	/** Locks the output's row until the end of the transaction, adding it once. */
	private void lockOutput(Connection connection, String relation) throws SQLException {
		int separator = relation.indexOf('\u0000');
		String schema = relation.substring(0, separator), name = relation.substring(separator + 1);
		String table = qualified(schema, LOCK_TABLE), column = identifier(LOCK_COLUMN);
		if (lockRow(connection, table, column, name))
			return;
		try (var statement = connection.prepareStatement("INSERT INTO " + table + " (" + column + ") VALUES (?)")) {
			statement.setString(1, name);
			statement.executeUpdate();
		} catch (SQLException e) {
			// A concurrent first run added the row and committed: lock it now.
			if (e.getErrorCode() != UNIQUE_VIOLATION || !lockRow(connection, table, column, name))
				throw e;
		}
	}

	private static boolean lockRow(Connection connection, String table, String column, String name)
			throws SQLException {
		try (var statement = connection
				.prepareStatement("SELECT " + column + " FROM " + table + " WHERE " + column + " = ? FOR UPDATE")) {
			statement.setString(1, name);
			try (var rows = statement.executeQuery()) {
				return rows.next();
			}
		}
	}

	@Override
	public void endRun(Connection connection) throws SQLException {
		if (session != connection)
			return;
		session = null;
		active = null;
		try (var statement = connection.createStatement()) {
			statement.execute("SET TRANSACTION LOCK WAIT TIMEOUT " + originalLockTimeout);
			statement.execute("SET TRANSACTION AUTOCOMMIT DDL " + (originalDdlAutoCommit ? "ON" : "OFF"));
		}
	}

	/** SAP HANA offers no lookup of a past transaction outcome by ID. */
	@Override
	public MigrationModelTransactionEvidence transactionEvidence(Connection connection) {
		return new MigrationModelTransactionEvidence(dialect.getProductName(), serverVersion, null, null, null,
				replacement, lockTimeoutMillis);
	}

	private Output requireRun(Connection connection, MigrationModel model) throws SQLException {
		if (active != connection || connection.getAutoCommit())
			throw new IllegalStateException(
					"Call beginRun on this connection before building SAP HANA models; it takes the output locks");
		String key = key(schema(model), dialect.unquote(model.name()));
		if (catalogConnection != connection || !outputs.containsKey(key))
			validateModels(connection, List.of(model));
		return outputs.get(key);
	}

	// ---------------------------------------------------------------- build

	@Override
	public IncrementalState incrementalState(Connection connection, MigrationModel model) throws SQLException {
		Output output = requireRun(connection, model);
		if (output == null)
			return new IncrementalState(false, null);
		Marker marker = Marker.parse(output.comment());
		return new IncrementalState(true, "T".equals(output.kind()) && marker != null ? marker.lineage() : null);
	}

	@Override
	public void materialize(Connection connection, MigrationModel model, String selectSql) throws SQLException {
		Output output = requireRun(connection, model);
		if (model.isIncremental())
			throw new IllegalArgumentException(
					"Use materializeIncremental with lineage for SAP HANA incremental models");
		if (model.materialization() == MigrationModel.Materialization.VIEW)
			buildView(connection, model, output, selectSql);
		else
			buildTable(connection, model, output, selectSql, false, null);
		outputs.remove(key(schema(model), dialect.unquote(model.name())));
	}

	@Override
	public void materializeIncremental(Connection connection, MigrationModel model, String selectSql,
			boolean incremental, String fingerprint) throws SQLException {
		Output output = requireRun(connection, model);
		if (!model.isIncremental())
			throw new IllegalArgumentException("Expected a SAP HANA incremental model");
		if (fingerprint == null || !LINEAGE.matcher(fingerprint).matches())
			throw new IllegalArgumentException(
					"SAP HANA lineage must be 1 to 128 letters, digits, '_', '-' or ':' to fit the table comment");
		if (incremental && !fingerprint.equals(incrementalState(connection, model).fingerprint()))
			throw new IllegalArgumentException(
					"SAP HANA incremental lineage is missing or changed; use fullRefresh: " + model.name());
		buildTable(connection, model, output, selectSql, incremental, fingerprint);
		outputs.remove(key(schema(model), dialect.unquote(model.name())));
	}

	private void buildView(Connection connection, MigrationModel model, Output output, String selectSql)
			throws SQLException {
		String query;
		var context = new ParametersContext();
		try (var evaluated = SqlParser.getInstance().parse(dialect, selectSql).eval(context)) {
			if (!evaluated.getBindParameters().isEmpty())
				throw new IllegalArgumentException("SAP HANA VIEW models require parameter-free SQL: " + model.name());
			query = MigrationModelQuery.select(dialect, evaluated.getSql());
		} catch (java.io.IOException failure) {
			throw new SQLException("Could not close SAP HANA query parameters", failure);
		}
		String relation = relation(model);
		List<String> before = output == null ? null : SapHanaModelCatalog.shape(connection, relation);
		statement(connection,
				(output == null ? "CREATE VIEW " : "CREATE OR REPLACE VIEW ") + relation + " AS\n" + query);
		if (before != null) {
			List<String> after = SapHanaModelCatalog.shape(connection, relation);
			// SAP HANA replaces a view whatever its dependents expect and invalidates
			// them; keep the existing columns and roll back otherwise.
			if (after.size() < before.size() || !after.subList(0, before.size()).equals(before))
				throw new IllegalArgumentException(relation + ": view model " + model.name()
						+ " changes the names, types or order of existing columns; SAP HANA Transform does not"
						+ " rebuild views yet, and the run is rolled back");
		}
		// CREATE OR REPLACE VIEW drops the comment, so the marker is written each time.
		comment(connection, "VIEW", relation,
				new Marker(Marker.id(schema(model), dialect.unquote(model.name())), null).text());
	}

	private void buildTable(Connection connection, MigrationModel model, Output output, String selectSql,
			boolean incremental, String fingerprint) throws SQLException {
		String raw = stageName(), typed = stageName();
		List<String> stages = new ArrayList<>();
		Throwable failure = null;
		try {
			Map<String, Object> parameters = new HashMap<>(model.parameters());
			if (model.isIncremental())
				parameters.put(MigrationModel.INCREMENTAL_PARAMETER, incremental);
			var values = new ParametersContext();
			values.putAll(parameters);
			try (var evaluated = SqlParser.getInstance().parse(dialect, selectSql).eval(values)) {
				var types = evaluated.getBindParameters().stream().flatMap(holder -> holder.stream())
						.map(parameter -> parameterType(parameter.getValue())).toList();
				String query = MigrationModelQuery
						.parameterCasts(MigrationModelQuery.select(dialect, evaluated.getSql()), types);
				statement(connection, "CREATE LOCAL TEMPORARY COLUMN TABLE " + raw + " AS ("
						+ MigrationModelQuery.metadataQuery(query) + ") WITH NO DATA");
				stages.add(raw);
				try (var statement = connection.prepareStatement("INSERT INTO " + raw + "\n" + query)) {
					prepareParameters(evaluated);
					evaluated.setBind(statement);
					statement.execute();
				}
			} catch (java.io.IOException problem) {
				throw new SQLException("Could not close SAP HANA stage parameters", problem);
			}
			Table source = MigrationModelStages.read(connection, dialect, raw);
			MigrationModelOutputColumns.validate(model, source.getColumns().stream().map(Column::getName).toList(),
					false);
			Table desired = desired(model, source);
			// Also undeclared: a floating DECIMAL stage column reads as DECIMAL(34,0).
			validateConversions(connection, model, source, desired, raw);
			List<String> keys = keys(desired);
			if (!keys.isEmpty())
				checkKeys(connection, model, source, keys, raw);
			statement(connection, "CREATE LOCAL TEMPORARY COLUMN TABLE " + typed + " ("
					+ desired.getColumns().stream()
							.map(c -> identifier(c.getName()) + " " + type(c) + (c.isNotNull() ? " NOT NULL" : ""))
							.collect(Collectors.joining(", "))
					+ ")");
			stages.add(typed);
			String columns = desired.getColumns().stream().map(c -> identifier(c.getName()))
					.collect(Collectors.joining(", "));
			statement(connection, "INSERT INTO " + typed + " (" + columns + ") SELECT "
					+ desired.getColumns().stream()
							.map(c -> cast(c, identifier(MigrationModelStages.find(source, c.getName()).getName())))
							.collect(Collectors.joining(", "))
					+ " FROM " + raw);
			String target = relation(model);
			Marker marker = output == null ? null : Marker.parse(output.comment());
			if (output == null) {
				createTable(connection, desired);
				statement(connection,
						"INSERT INTO " + target + " (" + columns + ") SELECT " + columns + " FROM " + typed);
				comment(connection, "TABLE", target,
						new Marker(Marker.id(desired.getSchemaName(), desired.getName()), fingerprint).text());
			} else {
				List<String> staged = SapHanaModelCatalog.shape(connection, typed),
						actual = SapHanaModelCatalog.shape(connection, target);
				if (!staged.equals(actual) || !Set.copyOf(keys).equals(Set.copyOf(output.primaryKey())))
					throw new IllegalArgumentException(target + ": model " + model.name() + " returns columns " + staged
							+ " with primary key " + keys + " but its table has " + actual + " with primary key "
							+ output.primaryKey() + "; SAP HANA Transform does not rebuild structure yet");
				if (incremental)
					statement(connection, merge(target, typed, desired, keys));
				else {
					statement(connection,
							(replacement == MigrationModelExecutionSettings.Replacement.TRUNCATE ? "TRUNCATE TABLE "
									: "DELETE FROM ") + target);
					statement(connection,
							"INSERT INTO " + target + " (" + columns + ") SELECT " + columns + " FROM " + typed);
				}
				if (fingerprint != null && !fingerprint.equals(marker.lineage()))
					comment(connection, "TABLE", target, new Marker(marker.id(), fingerprint).text());
			}
		} catch (SQLException | RuntimeException problem) {
			failure = problem;
			throw problem;
		} finally {
			for (int i = stages.size() - 1; i >= 0; i--) {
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
	}

	private Table desired(MigrationModel model, Table source) {
		var table = new Table(dialect.unquote(model.name())).setSchemaName(schema(model));
		table.setDialect(dialect);
		if (model.hasDeclaredColumns())
			MigrationModelOutputColumns.populate(model, table);
		else
			for (var column : source.getColumns())
				table.getColumns().add(column.clone().setIdentity(false));
		for (var column : table.getColumns())
			validateType(column);
		if (!model.primaryKey().isEmpty())
			table.setPrimaryKey("PK_" + uuid(), model.primaryKey().stream()
					.map(key -> MigrationModelStages.find(table, key)).toArray(Column[]::new));
		if (model.storage() == MigrationModel.Storage.ROWSTORE)
			table.setTableDataStoreType(Table.TableDataStoreType.Row);
		else if (model.storage() == MigrationModel.Storage.COLUMNSTORE)
			table.setTableDataStoreType(Table.TableDataStoreType.Column);
		return table;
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
				+ " HAVING COUNT(*) > 1)) FROM DUMMY";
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
				.map(name -> identifier(name) + " = S." + identifier(name)).toList();
		String columns = desired.getColumns().stream().map(c -> identifier(c.getName()))
				.collect(Collectors.joining(", "));
		String values = desired.getColumns().stream().map(c -> "S." + identifier(c.getName()))
				.collect(Collectors.joining(", "));
		return "MERGE INTO " + target + " T USING " + typed + " S ON " + on
				+ (updates.isEmpty() ? "" : " WHEN MATCHED THEN UPDATE SET " + String.join(", ", updates))
				+ " WHEN NOT MATCHED THEN INSERT (" + columns + ") VALUES (" + values + ")";
	}

	/**
	 * Fails when casting a value to its output type would change it. SAP HANA
	 * compares character strings ignoring trailing blanks, so lengths are compared
	 * too.
	 */
	private void validateConversions(Connection connection, MigrationModel model, Table source, Table desired,
			String stage) throws SQLException {
		var sql = new MigrationModelStages.SqlExpressions(this::cast, SapHanaMigrationModelExecutor::different,
				expression -> "LENGTH(" + expression + ")", expression -> "TO_NVARCHAR(" + expression + ")",
				(column, expression) -> "LENGTH(" + expression + ") > " + column.getLength());
		MigrationModelStages.validateConversions(connection, model, source, desired, stage, TYPES, this::identifier,
				(back, name) -> different(back, name) + " OR LENGTH(" + back + ") <> LENGTH(" + name + ")", sql);
	}

	static String different(String left, String right) {
		return "(" + left + " <> " + right + " OR (" + left + " IS NULL AND " + right + " IS NOT NULL) OR (" + left
				+ " IS NOT NULL AND " + right + " IS NULL))";
	}

	private void validateType(Column column) {
		if (!TYPES.contains(column.getDataType()))
			throw new IllegalArgumentException("Unsupported SAP HANA Transform type " + column.getDataType()
					+ " of column " + column.getName() + "; convert it explicitly in the model SELECT");
		if ((column.getDataType().isBinary() || column.getDataType().isCharacter()) && column.getLength() == null)
			throw new IllegalArgumentException(
					"SAP HANA text and binary model columns require an explicit length: " + column.getName());
		identifier(column.getName());
		type(column);
	}

	String type(Column column) {
		String sql = dialect.createSqlBuilder().addTypeDefinition(column).toString().strip();
		if (sql.isEmpty() || sql.contains("$"))
			throw new IllegalArgumentException(
					"Specify the length or precision of SAP HANA model column " + column.getName());
		return sql;
	}

	private String cast(Column column, String expression) {
		return "CAST(" + expression + " AS " + type(column) + ")";
	}

	/**
	 * Type of a bound parameter, so that the stage has a definite column type. SAP
	 * HANA CAST truncates text silently, so a longer value is refused.
	 */
	static String parameterType(Object value) {
		if (value == null)
			return "NVARCHAR(" + MAX_LENGTH + ")";
		if (value instanceof CharSequence || value instanceof Character) {
			String text = value.toString();
			if (text.codePointCount(0, text.length()) > MAX_LENGTH)
				throw new IllegalArgumentException(
						"SAP HANA text model parameters hold at most " + MAX_LENGTH + " characters");
			return "NVARCHAR(" + MAX_LENGTH + ")";
		}
		if (value instanceof byte[] bytes) {
			if (bytes.length > MAX_LENGTH)
				throw new IllegalArgumentException(
						"SAP HANA binary model parameters hold at most " + MAX_LENGTH + " bytes");
			return "VARBINARY(" + MAX_LENGTH + ")";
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
			return "REAL";
		if (value instanceof Double)
			return "DOUBLE";
		if (value instanceof java.math.BigDecimal decimal) {
			int scale = Math.max(0, decimal.scale());
			if (scale > 38 || decimal.precision() - decimal.scale() > 38 - scale)
				throw new IllegalArgumentException("SAP HANA decimal model parameter exceeds precision 38");
			return "DECIMAL(38," + scale + ")";
		}
		if (value instanceof java.math.BigInteger integer) {
			if (integer.abs().toString().length() > 38)
				throw new IllegalArgumentException("SAP HANA decimal model parameter exceeds precision 38");
			return "DECIMAL(38,0)";
		}
		if (value instanceof java.sql.Timestamp || value instanceof java.time.LocalDateTime)
			return "TIMESTAMP";
		if (value instanceof java.sql.Date || value instanceof java.time.LocalDate)
			return "DATE";
		if (value instanceof java.sql.Time || value instanceof java.time.LocalTime)
			return "TIME";
		throw new IllegalArgumentException(
				"Unsupported SAP HANA model parameter type: " + value.getClass().getSimpleName());
	}

	private void createTable(Connection connection, Table table) throws SQLException {
		var registry = dialect.createSqlFactoryRegistry();
		registry.getOptions().setCreateIfNotExists(false);
		registry.getOptions().setDecorateSchemaName(table.getSchemaName() != null);
		registry.getOptions().setForceQuoteNames(true);
		for (var operation : registry.createSqlRequired(table, SqlType.CREATE))
			statement(connection, operation.getSqlText());
	}

	private static void comment(Connection connection, String kind, String relation, String text) throws SQLException {
		statement(connection, "COMMENT ON " + kind + " " + relation + " IS '" + text.replace("'", "''") + "'");
	}

	private static void statement(Connection connection, String sql) throws SQLException {
		try (var statement = connection.createStatement()) {
			statement.execute(sql);
		}
	}

	/** A local temporary table: its name starts with {@code #}. */
	private static String stageName() {
		return "\"#SQLAPP_MODEL_" + uuid() + "\"";
	}

	private static String uuid() {
		return UUID.randomUUID().toString().replace("-", "").toUpperCase(Locale.ROOT);
	}

	/** For tests: the marker text of a resolved output. */
	static String markerText(String schema, String name, String lineage) {
		return new Marker(Marker.id(schema, name), lineage).text();
	}

	@Override
	public String toString() {
		return "SapHanaMigrationModelExecutor[" + Objects.toString(currentSchema) + "]";
	}
}
