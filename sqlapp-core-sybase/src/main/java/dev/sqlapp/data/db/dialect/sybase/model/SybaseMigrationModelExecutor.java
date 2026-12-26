/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sybase.model;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.sybase.model.SybaseModelCatalog.Output;
import dev.sqlapp.data.db.dialect.sybase.model.SybaseModelCatalog.StoredColumn;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.migration.MigrationModel;
import dev.sqlapp.data.schemas.migration.MigrationModelUnitTestDefinition;
import dev.sqlapp.jdbc.sql.SqlParser;
import dev.sqlapp.jdbc.transform.AbstractMigrationModelExecutor;
import dev.sqlapp.jdbc.transform.MigrationModelExecutionSettings;
import dev.sqlapp.jdbc.transform.MigrationModelOutputColumns;
import dev.sqlapp.jdbc.transform.MigrationModelQuery;
import dev.sqlapp.jdbc.transform.MigrationModelStages;
import dev.sqlapp.jdbc.transform.MigrationModelTransactions;

/**
 * SAP ASE 16.0+ models (sqlapp Transform). ASE rolls back DDL only when the
 * database option {@code ddl in tran} is set, so a run cannot be one
 * transaction: the Runner uses auto-commit, each DDL statement commits, and the
 * rows and lineage of each model are published in one model-owned DML
 * transaction. A later failure leaves earlier models published.
 * <ul>
 * <li>Outputs are tables and views of the connection user in the current
 * database. ASE has no comments on tables, so ownership is recorded in the
 * {@value #STATE} table, one row per output with its object id; that row also
 * keeps the lineage of incremental tables and changes with the rows.</li>
 * <li>The model SELECT runs once, as a derived table, into a session temporary
 * table ({@code #...}) whose column types the catalog gives exactly. It
 * therefore cannot end with ORDER BY. ASE removes trailing blanks from VARCHAR
 * and trailing zero bytes from VARBINARY values when it stores them; such
 * values are refused instead of being changed.</li>
 * <li>A compatible existing table keeps the relation, its indexes, grants and
 * dependent views; its rows are replaced by DELETE and INSERT, or merged on the
 * primary key. A changed structure, a view whose existing columns would change
 * and a kind change are refused before any DDL.</li>
 * <li>sqlapp takes no locks between runs: callers coordinate writers of the
 * outputs. {@code lockTimeout} sets {@code set lock wait} for the run.</li>
 * </ul>
 * Create one executor per run, as the shared Runner does.
 */
public final class SybaseMigrationModelExecutor extends AbstractMigrationModelExecutor {
	/** Ownership and lineage of outputs; reserved as a model name. */
	public static final String STATE = "SQLAPP_TRANSFORM_STATE";
	private static final String NAME = "OBJECT_NAME", ID = "OBJECT_ID", KIND = "KIND", FINGERPRINT = "FINGERPRINT";
	/** Catalog shape of the state table, as {@link StoredColumn#shape} gives it. */
	static final List<String> STATE_SHAPE = List.of(NAME + ":varchar(255,null,null):NOT NULL",
			ID + ":int(4,null,null):NOT NULL", KIND + ":char(1,null,null):NOT NULL",
			FINGERPRINT + ":varchar(128,null,null):NULL");
	/** Lineage text kept in the state table, such as {@code sha256:<hex>}. */
	static final Pattern LINEAGE = Pattern.compile("[A-Za-z0-9_:-]{1,128}");
	/** ASE 16.0 SP03 reports 16000. */
	static final int MINIMUM_VERSION = 16000;
	/**
	 * Longest identifier in bytes; checked in characters before the server checks
	 * bytes.
	 */
	private static final int MAX_IDENTIFIER = 255;
	/** Longest character or binary value an expression holds. */
	private static final int MAX_EXPRESSION = 16384;
	private static final String DERIVED_ORDER_BY = "154";
	private static final Set<DataType> TYPES = EnumSet.of(DataType.BOOLEAN, DataType.TINYINT, DataType.UTINYINT,
			DataType.SMALLINT, DataType.USMALLINT, DataType.INT, DataType.UINT, DataType.BIGINT, DataType.UBIGINT,
			DataType.REAL, DataType.FLOAT, DataType.DOUBLE, DataType.DECIMAL, DataType.NUMERIC, DataType.MONEY,
			DataType.SMALLMONEY, DataType.CHAR, DataType.VARCHAR, DataType.NCHAR, DataType.NVARCHAR, DataType.BINARY,
			DataType.VARBINARY, DataType.DATE, DataType.TIME, DataType.DATETIME, DataType.SMALLDATETIME,
			DataType.TIMESTAMP);
	/** Types whose stored values lose trailing blanks or zero bytes. */
	private static final Set<DataType> TRIMMED = EnumSet.of(DataType.VARCHAR, DataType.NVARCHAR, DataType.VARBINARY);

	/** The ownership record of an output. */
	record State(int id, String kind, String fingerprint) {
	}

	private Connection validatedConnection;
	private final Set<MigrationModel> validatedModels = new HashSet<>();
	/** Relations looked up by name; a mapped null means none exists. */
	private final Map<String, Output> outputs = new HashMap<>();
	private final Map<String, State> states = new HashMap<>();
	/** The session lock wait to restore, or null when the run did not set one. */
	private Integer restoreLockWait;

	public SybaseMigrationModelExecutor(Dialect dialect) {
		super(dialect);
	}

	@Override
	public boolean supportsTransactions() {
		return false;
	}

	@Override
	public String describeFailure(SQLException failure) {
		return failure instanceof SybaseModelPublicationException ? failure.getMessage()
				: super.describeFailure(failure);
	}

	/**
	 * Bracketed names. ASE has no escape for a closing bracket, and names starting
	 * with {@code #} are temporary tables, so both are refused.
	 */
	@Override
	public String identifier(String name) {
		String bare = dialect.unquote(Objects.requireNonNull(name, "name"));
		if (bare.isEmpty() || bare.indexOf('[') >= 0 || bare.indexOf(']') >= 0 || bare.startsWith("#"))
			throw new IllegalArgumentException(
					"SAP ASE model identifiers must not be empty, contain brackets or start with '#': " + name);
		if (bare.codePointCount(0, bare.length()) > MAX_IDENTIFIER)
			throw new IllegalArgumentException(
					"SAP ASE model identifiers hold at most " + MAX_IDENTIFIER + " characters: " + name);
		return "[" + bare + "]";
	}

	/** Outputs belong to the connection user, so a model names no schema. */
	@Override
	public String relation(MigrationModel model) {
		if (model.schemaName() != null)
			throw new IllegalArgumentException("SAP ASE Transform builds outputs owned by the connection user in the"
					+ " current database; remove schema " + model.schemaName() + " from model " + model.name());
		return identifier(model.name());
	}

	/** ASE has no VALUES table constructor; a SELECT needs no FROM. */
	@Override
	public String fixtureRelation(MigrationModelUnitTestDefinition.Fixture fixture) {
		return unionFixtureRelation(fixture);
	}

	@Override
	protected String literal(Object value) {
		if (value instanceof Boolean flag)
			return flag ? "1" : "0";
		return super.literal(value);
	}

	@Override
	public String dataTestLiteral(Object value) {
		return literal(value);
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
		validatedConnection = null;
		validatedModels.clear();
		outputs.clear();
		states.clear();
		if (!connection.getAutoCommit())
			throw new IllegalArgumentException("SAP ASE model execution requires auto-commit: ASE does not roll back"
					+ " DDL, so each model is published on its own");
		readContext(connection);
		for (var model : models) {
			if (STATE.equals(dialect.unquote(model.name())))
				throw new IllegalArgumentException("Reserved SAP ASE Transform relation: " + STATE);
			relation(model);
			if (model.materialization() == MigrationModel.Materialization.VIEW && !model.parameters().isEmpty())
				throw new IllegalArgumentException("SAP ASE VIEW models require parameter-free SQL: " + model.name());
			for (var column : model.columns()) {
				validateType(new Column(column.name()).setDataType(column.dataType()).setLength(column.length())
						.setScale(column.scale()).setNullable(!column.notNull()
								&& !model.primaryKey().stream().anyMatch(key -> key.equalsIgnoreCase(column.name()))));
				if ((column.dataType() == DataType.REAL || column.dataType() == DataType.DOUBLE
						|| column.dataType() == DataType.FLOAT)
						&& model.primaryKey().stream().anyMatch(key -> key.equalsIgnoreCase(column.name())))
					throw new IllegalArgumentException(
							"SAP ASE Transform does not support floating-point primary keys: " + column.name());
			}
		}
		if (models.isEmpty())
			return;
		var names = new LinkedHashSet<String>();
		for (var model : models)
			names.add(dialect.unquote(model.name()));
		names.add(STATE);
		for (String name : names)
			outputs.put(name, null);
		for (var output : SybaseModelCatalog.read(connection, List.copyOf(names)))
			outputs.put(output.name(), output);
		List<String> problems = new ArrayList<>();
		Output state = outputs.get(STATE);
		if (state != null) {
			if (!state.table() || !state.unsafe().isEmpty() || !state.primaryKey().equals(List.of(NAME))
					|| !SybaseModelCatalog.columns(connection, state.id()).stream().map(c -> c.shape(true)).toList()
							.equals(STATE_SHAPE))
				problems.add(identifier(STATE)
						+ " is not the ownership table of sqlapp Transform; move it aside, since the name is reserved");
			else
				try (var statement = connection.createStatement();
						var rows = statement.executeQuery("SELECT " + identifier(NAME) + ", " + identifier(ID) + ", "
								+ identifier(KIND) + ", " + identifier(FINGERPRINT) + " FROM " + identifier(STATE))) {
					while (rows.next())
						states.put(rows.getString(1), new State(rows.getInt(2), rows.getString(3), rows.getString(4)));
				}
		}
		for (var model : models) {
			Output output = outputs.get(dialect.unquote(model.name()));
			if (output != null) {
				String problem = problem(model, output);
				if (problem != null)
					problems.add(problem);
			}
		}
		if (!problems.isEmpty()) {
			outputs.clear();
			states.clear();
			throw new IllegalArgumentException(
					"Existing outputs cannot be used by sqlapp Transform; nothing was changed:" + problems.stream()
							.distinct().map(p -> System.lineSeparator() + "  " + p).collect(Collectors.joining()));
		}
		validatedConnection = connection;
		validatedModels.addAll(models);
	}

	private void readContext(Connection connection) throws SQLException {
		if (connection.isReadOnly())
			throw new IllegalArgumentException("SAP ASE Transform requires a writable JDBC connection");
		try (var statement = connection.createStatement();
				var rows = statement.executeQuery("SELECT @@version_number, db_name()")) {
			rows.next();
			int version = rows.getInt(1);
			if (version < MINIMUM_VERSION)
				throw new IllegalArgumentException(
						"sqlapp Transform on SAP ASE requires ASE 16.0 or later; the server reports version number "
								+ version);
			if ("tempdb".equalsIgnoreCase(rows.getString(2)))
				throw new IllegalArgumentException(
						"SAP ASE Transform does not build outputs in tempdb; connect to a user database");
		}
	}

	/** Why an existing output must not be changed, or null. */
	private String problem(MigrationModel model, Output output) {
		String where = identifier(output.name());
		if (!output.table() && !output.view())
			return where + " is not a table or view (object type " + output.type() + ")";
		State state = states.get(output.name());
		if (state == null || state.id() != output.id() || !state.kind().equals(output.type()))
			return where + " exists but was not created by sqlapp Transform (no ownership record in " + STATE + ")."
					+ " Keep, move or drop it after review; it is never taken over automatically";
		if (!output.unsafe().isEmpty())
			return where + " has " + String.join(", ", output.unsafe())
					+ ", which sqlapp Transform does not support yet";
		boolean view = model.materialization() == MigrationModel.Materialization.VIEW;
		if (view != output.view())
			return where + ": it is a " + (output.view() ? "view" : "table") + " but model " + model.name()
					+ " builds a " + (view ? "view" : "table")
					+ "; SAP ASE Transform does not rebuild structure yet. Drop it after review to build it again";
		return null;
	}

	// ---------------------------------------------------------------- run

	@Override
	public void beginRun(Connection connection, List<MigrationModel> models, MigrationModelExecutionSettings settings)
			throws SQLException {
		if (settings.rebuildStructure())
			throw new IllegalArgumentException(
					"Structural rebuilds (rebuildStructure) are not supported on SAP ASE yet");
		if (settings.replacement() == MigrationModelExecutionSettings.Replacement.TRUNCATE)
			throw new IllegalArgumentException("SAP ASE Transform replaces rows with DELETE inside the publication"
					+ " transaction; set replacement to AUTO or DELETE");
		if (!connection.getAutoCommit())
			throw new IllegalArgumentException("SAP ASE Transform requires auto-commit; DDL is not transactional");
		Duration timeout = settings.lockTimeout();
		if (timeout != null) {
			if (timeout.toNanos() % 1_000_000_000L != 0 || timeout.getSeconds() > Integer.MAX_VALUE)
				throw new IllegalArgumentException("SAP ASE lockTimeout must be whole seconds: " + timeout);
			try (var statement = connection.createStatement();
					var rows = statement.executeQuery("SELECT @@lock_timeout")) {
				rows.next();
				int previous = rows.getInt(1);
				statement.execute("set lock wait " + timeout.getSeconds());
				restoreLockWait = previous;
			}
		}
	}

	/** Restores the session lock wait that the run changed. */
	@Override
	public void endRun(Connection connection) throws SQLException {
		if (restoreLockWait == null)
			return;
		statement(connection, restoreLockWait < 0 ? "set lock wait" : "set lock wait " + restoreLockWait);
		restoreLockWait = null;
	}

	private Output require(Connection connection, MigrationModel model) throws SQLException {
		if (!connection.getAutoCommit() || validatedConnection != connection || !validatedModels.contains(model))
			validateModels(connection, List.of(model));
		return outputs.get(dialect.unquote(model.name()));
	}

	// ---------------------------------------------------------------- build

	@Override
	public IncrementalState incrementalState(Connection connection, MigrationModel model) throws SQLException {
		Output output = require(connection, model);
		if (output == null)
			return new IncrementalState(false, null);
		State state = states.get(output.name());
		return new IncrementalState(true, output.table() && state != null ? state.fingerprint() : null);
	}

	@Override
	public void materialize(Connection connection, MigrationModel model, String selectSql) throws SQLException {
		Output output = require(connection, model);
		if (model.isIncremental())
			throw new IllegalArgumentException(
					"Use materializeIncremental with lineage for SAP ASE incremental models");
		validatedModels.remove(model);
		if (model.materialization() == MigrationModel.Materialization.VIEW)
			buildView(connection, model, output, selectSql);
		else
			buildTable(connection, model, output, selectSql, false, null);
	}

	@Override
	public void materializeIncremental(Connection connection, MigrationModel model, String selectSql,
			boolean incremental, String fingerprint) throws SQLException {
		Output output = require(connection, model);
		if (!model.isIncremental())
			throw new IllegalArgumentException("Expected an SAP ASE incremental model");
		if (fingerprint == null || !LINEAGE.matcher(fingerprint).matches())
			throw new IllegalArgumentException("SAP ASE lineage must be 1 to 128 letters, digits, '_', '-' or ':'");
		if (incremental && !fingerprint.equals(incrementalState(connection, model).fingerprint()))
			throw new IllegalArgumentException(
					"SAP ASE incremental lineage is missing or changed; use fullRefresh: " + model.name());
		validatedModels.remove(model);
		buildTable(connection, model, output, selectSql, incremental, fingerprint);
	}

	/**
	 * ASE commits CREATE OR REPLACE VIEW at once, so the new columns are compared
	 * with the existing view before any DDL.
	 */
	private void buildView(Connection connection, MigrationModel model, Output output, String selectSql)
			throws SQLException {
		String query;
		try (var evaluated = SqlParser.getInstance().parse(dialect, selectSql).eval(new ParametersContext())) {
			if (!evaluated.getBindParameters().isEmpty())
				throw new IllegalArgumentException("SAP ASE VIEW models require parameter-free SQL: " + model.name());
			query = MigrationModelQuery.select(dialect, evaluated.getSql());
		} catch (java.io.IOException failure) {
			throw new SQLException("Could not close SAP ASE query parameters", failure);
		}
		String relation = relation(model), name = dialect.unquote(model.name());
		if (output != null) {
			List<String> before = shape(connection, "SELECT * FROM " + relation), after = shape(connection, query);
			if (after.size() < before.size() || !after.subList(0, before.size()).equals(before))
				throw new IllegalArgumentException(relation + ": view model " + model.name() + " changes the names,"
						+ " types or order of existing columns " + before + " to " + after
						+ "; SAP ASE Transform does not rebuild views yet, and nothing was changed");
			// ASE keeps the object id of a replaced view, and with it the ownership.
			statement(connection, "CREATE OR REPLACE VIEW " + relation + " AS\n" + query);
			return;
		}
		ensureStateTable(connection);
		statement(connection, "CREATE VIEW " + relation + " AS\n" + query);
		try {
			int id = SybaseModelCatalog.id(connection, name);
			record(connection, relation, name, new State(id, "V", null), () -> {
			});
			outputs.put(name, new Output(name, id, "V", List.of(), List.of()));
		} catch (SQLException | RuntimeException failure) {
			dropUnrecorded(connection, "VIEW", relation, failure);
			throw failure;
		}
	}

	private void buildTable(Connection connection, MigrationModel model, Output output, String selectSql,
			boolean incremental, String fingerprint) throws SQLException {
		List<String> stages = new ArrayList<>();
		Throwable failure = null;
		boolean published = false;
		String target = relation(model);
		try {
			Map<String, Object> parameters = new HashMap<>(model.parameters());
			if (model.isIncremental())
				parameters.put(MigrationModel.INCREMENTAL_PARAMETER, incremental);
			var values = new ParametersContext();
			values.putAll(parameters);
			String raw = stageName();
			List<String> labels;
			try (var evaluated = SqlParser.getInstance().parse(dialect, selectSql).eval(values)) {
				var types = evaluated.getBindParameters().stream().flatMap(holder -> holder.stream())
						.map(parameter -> parameterType(parameter.getValue())).toList();
				String query = MigrationModelQuery
						.parameterCasts(MigrationModelQuery.select(dialect, evaluated.getSql()), types);
				labels = labels(connection, model, MigrationModelQuery.metadataQuery(query));
				StringBuilder lengths = new StringBuilder("q.*");
				for (int i = 0; i < labels.size(); i++)
					lengths.append(", DATALENGTH(q.").append(identifier(labels.get(i))).append(") AS ")
							.append(identifier(lengthColumn(i)));
				try {
					if (types.isEmpty()) {
						statement(connection, "SELECT " + lengths + " INTO " + raw + " FROM (\n" + query + "\n) q");
						stages.add(raw);
					} else {
						// jTDS may run a prepared statement as a temporary procedure, which drops
						// the temporary tables it creates: the stage is created empty first, its
						// types taken from the typed parameter casts, and filled by INSERT.
						statement(connection, "SELECT " + lengths + " INTO " + raw + " FROM (\n"
								+ MigrationModelQuery.metadataQuery(query) + "\n) q WHERE 1=0");
						stages.add(raw);
						try (var statement = connection.prepareStatement(
								"INSERT INTO " + raw + " SELECT " + lengths + " FROM (\n" + query + "\n) q")) {
							prepareParameters(evaluated);
							evaluated.setBind(statement);
							statement.execute();
						}
					}
				} catch (SQLException problem) {
					if (DERIVED_ORDER_BY.equals(String.valueOf(problem.getErrorCode())))
						throw new IllegalArgumentException("SAP ASE Transform runs the SELECT of model " + model.name()
								+ " as a derived table, which cannot end with ORDER BY; remove it, since outputs keep"
								+ " no row order", problem);
					throw problem;
				}
			} catch (java.io.IOException problem) {
				throw new SQLException("Could not close SAP ASE stage parameters", problem);
			}
			List<StoredColumn> stored = SybaseModelCatalog.temporaryColumns(connection, raw);
			if (stored.size() != labels.size() * 2)
				throw new SQLException(
						"SAP ASE stage " + raw + " has " + stored.size() + " columns; expected " + labels.size() * 2);
			Table source = new Table(raw);
			source.setDialect(dialect);
			for (var column : stored.subList(0, labels.size())) {
				Column converted = column.column(dialect);
				if (converted.getDataType() == null || !TYPES.contains(converted.getDataType()))
					throw new IllegalArgumentException(
							"Unsupported SAP ASE Transform type " + column.typeName() + " of column " + column.name()
									+ " in model " + model.name() + "; convert it explicitly in the model SELECT");
				source.getColumns().add(converted);
			}
			MigrationModelOutputColumns.validate(model, labels, false);
			rejectTrimmedValues(connection, model, source, raw);
			Table desired = desired(model, source);
			validateConversions(connection, model, source, desired, raw);
			List<String> keys = keys(desired);
			if (!keys.isEmpty())
				checkKeys(connection, model, source, keys, raw);
			String typed = stageName();
			statement(connection,
					"CREATE TABLE " + typed + " (" + desired.getColumns().stream()
							.map(c -> identifier(c.getName()) + " " + type(c) + (c.isNotNull() ? " NOT NULL" : " NULL"))
							.collect(Collectors.joining(", ")) + ")");
			stages.add(typed);
			String columns = desired.getColumns().stream().map(c -> identifier(c.getName()))
					.collect(Collectors.joining(", "));
			statement(connection, "INSERT INTO " + typed + " (" + columns + ") SELECT "
					+ desired.getColumns().stream()
							.map(c -> cast(c, identifier(MigrationModelStages.find(source, c.getName()).getName())))
							.collect(Collectors.joining(", "))
					+ " FROM " + raw);
			String name = desired.getName();
			if (output == null) {
				ensureStateTable(connection);
				createTable(connection, desired);
				try {
					int id = SybaseModelCatalog.id(connection, name);
					publish(connection, target, typed, desired, keys, new State(id, "U", fingerprint), false);
					outputs.put(name, new Output(name, id, "U", List.of(), keys));
				} catch (SybaseModelPublicationException uncertain) {
					throw uncertain;
				} catch (SQLException | RuntimeException rolledBack) {
					dropUnrecorded(connection, "TABLE", target, rolledBack);
					throw rolledBack;
				}
			} else {
				Set<String> staged = SybaseModelCatalog.temporaryColumns(connection, typed).stream()
						.map(c -> c.shape(true)).collect(Collectors.toSet()),
						actual = SybaseModelCatalog.columns(connection, output.id()).stream().map(c -> c.shape(true))
								.collect(Collectors.toSet());
				if (!staged.equals(actual) || !Set.copyOf(keys).equals(Set.copyOf(output.primaryKey())))
					throw new IllegalArgumentException(target + ": model " + model.name() + " returns columns "
							+ new java.util.TreeSet<>(staged) + " with primary key " + keys + " but its table has "
							+ new java.util.TreeSet<>(actual) + " with primary key " + output.primaryKey()
							+ "; SAP ASE Transform does not rebuild structure yet");
				publish(connection, target, typed, desired, keys, new State(output.id(), "U", fingerprint),
						incremental);
			}
			published = true;
		} catch (SQLException | RuntimeException problem) {
			failure = problem;
			throw problem;
		} finally {
			cleanup(connection, stages, failure, published, target);
		}
	}

	/** Drops the stages; DROP is DDL, so never while a rollback is unconfirmed. */
	private void cleanup(Connection connection, List<String> stages, Throwable failure, boolean published,
			String target) throws SQLException {
		boolean safe = false;
		try {
			safe = connection.getAutoCommit();
		} catch (SQLException inspection) {
			if (failure != null)
				failure.addSuppressed(inspection);
		}
		SQLException cleanupFailure = null;
		if (safe)
			for (int i = stages.size() - 1; i >= 0; i--)
				try {
					statement(connection, "DROP TABLE " + stages.get(i));
				} catch (SQLException cleanup) {
					if (failure != null)
						failure.addSuppressed(cleanup);
					else if (cleanupFailure == null)
						cleanupFailure = cleanup;
				}
		if (failure == null && cleanupFailure != null)
			throw published
					? new SybaseModelPublicationException(
							SybaseModelPublicationException.Outcome.PUBLISHED_CLEANUP_FAILED, target, cleanupFailure)
					: cleanupFailure;
	}

	/**
	 * Drops an output created by this build whose ownership record was rolled back,
	 * so that a retry can create it again.
	 */
	private void dropUnrecorded(Connection connection, String kind, String relation, Throwable failure) {
		try {
			if (connection.getAutoCommit())
				statement(connection, "DROP " + kind + " " + relation);
		} catch (SQLException drop) {
			failure.addSuppressed(drop);
		}
	}

	private void publish(Connection connection, String target, String typed, Table desired, List<String> keys,
			State state, boolean incremental) throws SQLException {
		String columns = desired.getColumns().stream().map(c -> identifier(c.getName()))
				.collect(Collectors.joining(", "));
		record(connection, target, desired.getName(), state, () -> {
			if (incremental)
				statement(connection, merge(target, typed, desired, keys));
			else {
				statement(connection, "DELETE FROM " + target);
				statement(connection,
						"INSERT INTO " + target + " (" + columns + ") SELECT " + columns + " FROM " + typed);
			}
		});
	}

	/** Changes the rows, if any, and the ownership record in one transaction. */
	private void record(Connection connection, String target, String name, State state,
			MigrationModelTransactions.Work rows) throws SQLException {
		MigrationModelTransactions.publish(connection, () -> {
			rows.execute();
			try (var statement = connection
					.prepareStatement("DELETE FROM " + identifier(STATE) + " WHERE " + identifier(NAME) + " = ?")) {
				statement.setString(1, name);
				statement.executeUpdate();
			}
			try (var statement = connection.prepareStatement(
					"INSERT INTO " + identifier(STATE) + " (" + identifier(NAME) + ", " + identifier(ID) + ", "
							+ identifier(KIND) + ", " + identifier(FINGERPRINT) + ") VALUES (?, ?, ?, ?)")) {
				statement.setString(1, name);
				statement.setInt(2, state.id());
				statement.setString(3, state.kind());
				statement.setString(4, state.fingerprint());
				statement.executeUpdate();
			}
		}, (outcome, cause) -> new SybaseModelPublicationException(
				SybaseModelPublicationException.Outcome.valueOf(outcome.name()), target, cause));
		states.put(name, state);
	}

	private void ensureStateTable(Connection connection) throws SQLException {
		if (outputs.get(STATE) != null)
			return;
		statement(connection,
				"CREATE TABLE " + identifier(STATE) + " (" + identifier(NAME) + " VARCHAR(255) NOT NULL, "
						+ identifier(ID) + " INT NOT NULL, " + identifier(KIND) + " CHAR(1) NOT NULL, "
						+ identifier(FINGERPRINT) + " VARCHAR(128) NULL, CONSTRAINT " + identifier("PK_" + shortId())
						+ " PRIMARY KEY (" + identifier(NAME) + "))");
		outputs.put(STATE, new Output(STATE, SybaseModelCatalog.id(connection, STATE), "U", List.of(), List.of(NAME)));
	}

	/** Labels of the model result, read without running the query. */
	private List<String> labels(Connection connection, MigrationModel model, String query) throws SQLException {
		List<String> labels = new ArrayList<>();
		try (var statement = connection.createStatement()) {
			statement.execute("set fmtonly on");
			try (var rows = statement.executeQuery(query)) {
				var metadata = rows.getMetaData();
				for (int i = 1; i <= metadata.getColumnCount(); i++)
					labels.add(metadata.getColumnLabel(i));
			} finally {
				statement.execute("set fmtonly off");
			}
		}
		Set<String> seen = new HashSet<>();
		for (String label : labels) {
			if (label == null || label.isEmpty())
				throw new IllegalArgumentException("Every result column of model " + model.name() + " needs a name");
			identifier(label);
			if (!seen.add(label.toLowerCase(Locale.ROOT)))
				throw new IllegalArgumentException("Ambiguous model result column labels: " + label);
		}
		for (int i = 0; i < labels.size(); i++)
			if (seen.contains(lengthColumn(i).toLowerCase(Locale.ROOT)))
				throw new IllegalArgumentException("Model " + model.name() + " must not return column "
						+ lengthColumn(i) + ", which the SAP ASE stage uses");
		if (labels.isEmpty())
			throw new IllegalArgumentException("Model " + model.name() + " returns no columns");
		return labels;
	}

	private static String lengthColumn(int index) {
		return "SQLAPP_LENGTH_" + (index + 1);
	}

	/** Column names and types of a query, from an empty stage, before any DDL. */
	private List<String> shape(Connection connection, String query) throws SQLException {
		String stage = stageName();
		statement(connection, "SELECT q.* INTO " + stage + " FROM (\n" + query + "\n) q WHERE 1=0");
		try {
			return SybaseModelCatalog.temporaryColumns(connection, stage).stream().map(c -> c.shape(false)).toList();
		} finally {
			statement(connection, "DROP TABLE " + stage);
		}
	}

	/**
	 * Refuses values that ASE changed when it stored them in the stage: trailing
	 * blanks of VARCHAR and trailing zero bytes of VARBINARY.
	 */
	private void rejectTrimmedValues(Connection connection, MigrationModel model, Table source, String raw)
			throws SQLException {
		List<Integer> checked = new ArrayList<>();
		for (int i = 0; i < source.getColumns().size(); i++)
			if (TRIMMED.contains(source.getColumns().get(i).getDataType()))
				checked.add(i);
		if (checked.isEmpty())
			return;
		String sql = "SELECT " + checked.stream()
				.map(i -> "SUM(CASE WHEN DATALENGTH(" + identifier(source.getColumns().get(i).getName()) + ") <> "
						+ identifier(lengthColumn(i)) + " THEN 1 ELSE 0 END)")
				.collect(Collectors.joining(", ")) + " FROM " + raw;
		List<String> changed = new ArrayList<>();
		try (var statement = connection.createStatement(); var rows = statement.executeQuery(sql)) {
			rows.next();
			for (int j = 0; j < checked.size(); j++)
				if (rows.getLong(j + 1) != 0)
					changed.add(source.getColumns().get(checked.get(j)).getName());
		}
		if (!changed.isEmpty())
			throw new IllegalArgumentException("Model " + model.name() + " returns values in " + changed
					+ " that end with blanks (VARCHAR) or zero bytes (VARBINARY); SAP ASE removes them when it stores"
					+ " the values. Trim them or convert them to CHAR or BINARY in the model SELECT");
	}

	private Table desired(MigrationModel model, Table source) {
		var table = new Table(dialect.unquote(model.name()));
		table.setDialect(dialect);
		if (model.hasDeclaredColumns())
			MigrationModelOutputColumns.populate(model, table);
		else
			for (var column : source.getColumns()) {
				// ASE BIT holds no NULL, so a BIT result keeps NOT NULL.
				boolean bit = column.getDataType() == DataType.BOOLEAN;
				table.getColumns().add(column.clone().setIdentity(false).setDefaultValue(null)
						.setNullable(!bit || !column.isNotNull()));
			}
		for (String key : model.primaryKey())
			MigrationModelStages.find(table, key).setNotNull(true);
		for (var column : table.getColumns())
			validateType(column);
		if (!model.primaryKey().isEmpty())
			table.setPrimaryKey("PK_" + shortId(), model.primaryKey().stream()
					.map(key -> MigrationModelStages.find(table, key)).toArray(Column[]::new));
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
		long nulls, duplicated;
		try (var statement = connection.createStatement()) {
			try (var rows = statement.executeQuery("SELECT COUNT(*) FROM " + raw + " WHERE "
					+ names.stream().map(n -> n + " IS NULL").collect(Collectors.joining(" OR ")))) {
				rows.next();
				nulls = rows.getLong(1);
			}
			try (var rows = statement.executeQuery("SELECT COUNT(*) FROM (SELECT " + list + " FROM " + raw + " WHERE "
					+ names.stream().map(n -> n + " IS NOT NULL").collect(Collectors.joining(" AND ")) + " GROUP BY "
					+ list + " HAVING COUNT(*) > 1) d")) {
				rows.next();
				duplicated = rows.getLong(1);
			}
		}
		if (nulls > 0 || duplicated > 0)
			throw new IllegalArgumentException("Rows of model " + model.name() + " do not fit primary key " + keys
					+ ": " + nulls + " rows with a NULL key, " + duplicated
					+ " duplicated keys. Make the model SQL return one row per key.");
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
		return "MERGE INTO " + target + " AS T USING " + typed + " AS S ON " + on
				+ (updates.isEmpty() ? "" : " WHEN MATCHED THEN UPDATE SET " + String.join(", ", updates))
				+ " WHEN NOT MATCHED THEN INSERT (" + columns + ") VALUES (" + values + ")";
	}

	/**
	 * Fails when casting a value to its output type would change it. ASE compares
	 * text ignoring trailing blanks and, by the sort order, case, so text is
	 * compared as bytes; it truncates text and rounds decimals without an error.
	 */
	private void validateConversions(Connection connection, MigrationModel model, Table source, Table desired,
			String stage) throws SQLException {
		var sql = new MigrationModelStages.SqlExpressions(this::cast, SybaseMigrationModelExecutor::different,
				expression -> "DATALENGTH(" + expression + ")",
				expression -> "CONVERT(VARCHAR(64), " + expression + ", 140)",
				(column, expression) -> column.getDataType().isBinary() ? "1=0"
						: "CHAR_LENGTH(RTRIM(" + expression + ")) > " + column.getLength());
		try {
			MigrationModelStages.validateConversions(connection, model, source, desired, stage, TYPES, this::identifier,
					(back, name) -> different(bytes("RTRIM(" + back + ")"), bytes("RTRIM(" + name + ")")), sql);
		} catch (SQLException e) {
			if (e.getSQLState() != null && e.getSQLState().startsWith("22"))
				throw new IllegalArgumentException("Model " + model.name() + " has values that do not fit its"
						+ " declared columns (" + e.getSQLState() + "); convert them explicitly in the model SELECT",
						e);
			throw e;
		}
	}

	private static String bytes(String expression) {
		return "CONVERT(VARBINARY(" + MAX_EXPRESSION + "), " + expression + ")";
	}

	/** ASE has no IS DISTINCT FROM. */
	static String different(String left, String right) {
		return "(CASE WHEN " + left + " = " + right + " THEN 0 WHEN " + left + " IS NULL AND " + right
				+ " IS NULL THEN 0 ELSE 1 END = 1)";
	}

	private void validateType(Column column) {
		if (!TYPES.contains(column.getDataType()))
			throw new IllegalArgumentException("Unsupported SAP ASE Transform type " + column.getDataType()
					+ " of column " + column.getName() + "; convert it explicitly in the model SELECT");
		if (column.getDataType() == DataType.BOOLEAN && !column.isNotNull())
			throw new IllegalArgumentException("SAP ASE BIT columns cannot hold NULL; declare column "
					+ column.getName() + " notNull or convert it, for example to TINYINT, in the model SELECT");
		if ((column.getDataType().isBinary() || column.getDataType().isCharacter()) && column.getLength() == null)
			throw new IllegalArgumentException(
					"SAP ASE text and binary model columns require an explicit length: " + column.getName());
		identifier(column.getName());
		type(column);
	}

	String type(Column column) {
		String sql = dialect.createSqlBuilder().addTypeDefinition(column).toString().strip();
		if (sql.isEmpty() || sql.contains("$"))
			throw new IllegalArgumentException(
					"Specify the length or precision of SAP ASE model column " + column.getName());
		return sql;
	}

	private String cast(Column column, String expression) {
		return "CAST(" + expression + " AS " + type(column) + ")";
	}

	/**
	 * Type of a bound parameter, so that the stage can be created from the query
	 * with the parameters replaced by typed NULLs.
	 */
	String parameterType(Object value) {
		if (value == null)
			return "VARCHAR(1)";
		if (value instanceof CharSequence || value instanceof Character) {
			int length = value.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
			if (length > MAX_EXPRESSION)
				throw new IllegalArgumentException(
						"SAP ASE text model parameters hold at most " + MAX_EXPRESSION + " bytes");
			return "VARCHAR(" + Math.max(1, length) + ")";
		}
		if (value instanceof byte[] bytes) {
			if (bytes.length > MAX_EXPRESSION)
				throw new IllegalArgumentException(
						"SAP ASE binary model parameters hold at most " + MAX_EXPRESSION + " bytes");
			return "VARBINARY(" + Math.max(1, bytes.length) + ")";
		}
		if (value instanceof Boolean)
			return "BIT";
		if (value instanceof Byte || value instanceof Short)
			return "SMALLINT";
		if (value instanceof Integer)
			return "INT";
		if (value instanceof Long)
			return "BIGINT";
		if (value instanceof Float)
			return "REAL";
		if (value instanceof Double)
			return "DOUBLE PRECISION";
		if (value instanceof java.math.BigDecimal decimal) {
			int scale = Math.max(0, decimal.scale());
			if (scale > 38 || decimal.precision() - decimal.scale() > 38 - scale)
				throw new IllegalArgumentException("SAP ASE decimal model parameter exceeds precision 38");
			return "NUMERIC(38," + scale + ")";
		}
		if (value instanceof java.math.BigInteger integer) {
			if (integer.abs().toString().length() > 38)
				throw new IllegalArgumentException("SAP ASE decimal model parameter exceeds precision 38");
			return "NUMERIC(38,0)";
		}
		if (value instanceof java.sql.Timestamp || value instanceof java.time.LocalDateTime)
			return "BIGDATETIME";
		if (value instanceof java.sql.Date || value instanceof java.time.LocalDate)
			return "DATE";
		if (value instanceof java.sql.Time || value instanceof java.time.LocalTime)
			return "BIGTIME";
		throw new IllegalArgumentException(
				"Unsupported SAP ASE model parameter type: " + value.getClass().getSimpleName());
	}

	private void createTable(Connection connection, Table table) throws SQLException {
		var registry = dialect.createSqlFactoryRegistry();
		registry.getOptions().setCreateIfNotExists(false);
		registry.getOptions().setDecorateSchemaName(false);
		registry.getOptions().setForceQuoteNames(true);
		for (var operation : registry.createSqlRequired(table, SqlType.CREATE))
			statement(connection, operation.getSqlText());
	}

	private static void statement(Connection connection, String sql) throws SQLException {
		try (var statement = connection.createStatement()) {
			statement.execute(sql);
		}
	}

	private static String shortId() {
		return UUID.randomUUID().toString().replace("-", "").substring(0, 20).toUpperCase(Locale.ROOT);
	}

	/** A temporary table private to the session. */
	private static String stageName() {
		return "#sqlapp_m_" + shortId();
	}

	@Override
	public String toString() {
		return "SybaseMigrationModelExecutor[" + Objects.toString(validatedConnection) + "]";
	}
}
