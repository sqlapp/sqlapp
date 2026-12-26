/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.db2.model;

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
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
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
 * Db2 for Linux, UNIX and Windows 11.5+ model builds inside a Runner-owned
 * transaction (sqlapp Transform 1a). Db2 DDL is transactional, so a failed run
 * rolls back every output, marker and lineage change.
 * <ul>
 * <li>Every output carries a management marker in its table comment, written
 * when sqlapp creates it: a hash of the resolved schema and relation and, for
 * incremental models, the lineage fingerprint. An existing relation without a
 * matching marker is never taken over.</li>
 * <li>A compatible existing table keeps the relation, its indexes, grants and
 * dependent views; only its rows are replaced by DELETE and INSERT from a
 * result frozen in a declared global temporary table. Db2 TRUNCATE must be the
 * first statement of a unit of work, so it is not offered. A changed structure,
 * a changed view shape and a kind change are refused; structural rebuilds are
 * not supported yet.</li>
 * <li>{@link #beginRun} sets {@code CURRENT LOCK TIMEOUT} (3 seconds by
 * default, whole seconds) and locks one row per output in the schema's
 * {@value #LOCK_TABLE} table, in one sorted order, so sqlapp runs that write
 * the same outputs exclude each other. {@link #endRun} restores the previous
 * lock timeout. A Db2 lock timeout rolls back the whole unit of work.</li>
 * <li>Declared global temporary tables need a user temporary table space that
 * the user may use.</li>
 * </ul>
 * Create one executor per run, as the shared Runner does.
 */
public final class Db2MigrationModelExecutor extends AbstractMigrationModelExecutor {
	/**
	 * Table of output lock rows in each output schema; reserved as a model name.
	 */
	public static final String LOCK_TABLE = "SQLAPP_TRANSFORM_LOCK";
	/** Default lock wait of a run. */
	public static final Duration DEFAULT_LOCK_TIMEOUT = Duration.ofSeconds(3);
	static final String MARKER_PREFIX = "sqlapp-db2-transform:1";
	static final String LOCK_MARKER = "sqlapp-db2-transform-lock:1";
	private static final String LOCK_COLUMN = "RELATION";
	/** Db2 table comments hold at most 254 bytes. */
	private static final int REMARKS_BYTES = 254;
	/** Lineage text kept in the comment, such as {@code sha256:<hex>}. */
	static final java.util.regex.Pattern LINEAGE = java.util.regex.Pattern.compile("[A-Za-z0-9_:-]{1,128}");
	private static final Set<DataType> TYPES = EnumSet.of(DataType.BOOLEAN, DataType.SMALLINT, DataType.INT,
			DataType.BIGINT, DataType.REAL, DataType.DOUBLE, DataType.DECIMAL, DataType.NUMERIC, DataType.CHAR,
			DataType.VARCHAR, DataType.BINARY, DataType.VARBINARY, DataType.DATE, DataType.TIME, DataType.TIMESTAMP);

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

	/** What the catalog says about an existing relation. */
	private record Output(String schema, String name, String type, String remarks, List<String> unsafe,
			List<String> primaryKey) {
	}

	private Connection catalogConnection;
	private String currentSchema;
	private String serverVersion;
	/** Relations looked up, by "schema\0name"; a mapped null means none exists. */
	private final Map<String, Output> outputs = new HashMap<>();
	private Connection active;
	private Connection session;
	private Integer originalLockTimeout;
	private int lockTimeoutSeconds = (int) DEFAULT_LOCK_TIMEOUT.toSeconds();

	public Db2MigrationModelExecutor(Dialect dialect) {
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
	public String identifier(String name) {
		if (dialect.unquote(name).getBytes(StandardCharsets.UTF_8).length > 128)
			throw new IllegalArgumentException("Db2 model identifiers must fit 128 UTF-8 bytes: " + name);
		return super.identifier(name);
	}

	/**
	 * After {@link #validateModels}, a model without a schema is qualified with
	 * CURRENT SCHEMA, the schema its lock row and marker are derived from.
	 */
	@Override
	public String relation(MigrationModel model) {
		if (model.schemaName() == null && currentSchema != null)
			return qualified(currentSchema, model.name());
		return super.relation(model);
	}

	/** Db2 needs a FROM clause and has no untyped NULL in a select list. */
	@Override
	public String fixtureRelation(MigrationModelUnitTestDefinition.Fixture fixture) {
		if (fixture.sql() == null && fixture.rows().isEmpty())
			return "(SELECT " + fixture.columns().stream().map(c -> "CAST(NULL AS VARCHAR(1)) AS " + identifier(c))
					.collect(Collectors.joining(", ")) + " FROM SYSIBM.SYSDUMMY1 WHERE 1=0)";
		return super.fixtureRelation(fixture);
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
				throw new IllegalArgumentException("Reserved Db2 Transform relation: " + LOCK_TABLE);
			relation(model);
			if (model.materialization() == MigrationModel.Materialization.VIEW && !model.parameters().isEmpty())
				throw new IllegalArgumentException("Db2 VIEW models require parameter-free SQL: " + model.name());
			for (var column : model.columns()) {
				var definition = new Column(column.name()).setDataType(column.dataType()).setLength(column.length())
						.setScale(column.scale());
				validateType(definition);
				if ((column.dataType() == DataType.REAL || column.dataType() == DataType.DOUBLE)
						&& model.primaryKey().stream().anyMatch(key -> key.equalsIgnoreCase(column.name())))
					throw new IllegalArgumentException(
							"Db2 Transform does not support floating-point primary keys: " + column.name());
			}
		}
		catalogConnection = null;
		outputs.clear();
		if (models.isEmpty())
			return;
		var names = new java.util.LinkedHashSet<String>();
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
			if (lock != null && (!"T".equals(lock.type()) || !LOCK_MARKER.equals(lock.remarks())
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
		int major = metadata.getDatabaseMajorVersion(), minor = metadata.getDatabaseMinorVersion();
		if (major < 11 || major == 11 && minor < 5)
			throw new IllegalArgumentException("sqlapp Transform on Db2 requires Db2 11.5 or later; the server is "
					+ metadata.getDatabaseProductVersion());
		if (connection.isReadOnly())
			throw new IllegalArgumentException("Db2 Transform requires a writable JDBC connection");
		serverVersion = metadata.getDatabaseProductVersion();
		try (var statement = connection.createStatement();
				var rows = statement.executeQuery("VALUES (CURRENT SCHEMA)")) {
			if (!rows.next())
				throw new SQLException("Cannot read the Db2 CURRENT SCHEMA");
			String schema = rows.getString(1);
			currentSchema = schema == null ? null : schema.strip();
		}
		if (currentSchema == null || currentSchema.isEmpty())
			throw new IllegalArgumentException("Db2 Transform needs a CURRENT SCHEMA");
	}

	/** Two catalog queries for the whole set: relations and their primary keys. */
	private Map<String, Output> readOutputs(Connection connection, List<String> names) throws SQLException {
		String where = names.stream().map(n -> "(T.TABSCHEMA = ? AND T.TABNAME = ?)")
				.collect(Collectors.joining(" OR "));
		Map<String, List<String>> keys = new HashMap<>();
		try (PreparedStatement statement = connection.prepareStatement(
				"""
						SELECT K.TABSCHEMA, K.TABNAME, K.COLNAME FROM SYSCAT.TABCONST T
						JOIN SYSCAT.KEYCOLUSE K ON K.CONSTNAME = T.CONSTNAME AND K.TABSCHEMA = T.TABSCHEMA AND K.TABNAME = T.TABNAME
						WHERE T.TYPE = 'P' AND (%s) ORDER BY K.TABSCHEMA, K.TABNAME, K.COLSEQ
						"""
						.formatted(where))) {
			bindNames(statement, names);
			try (var rows = statement.executeQuery()) {
				while (rows.next())
					keys.computeIfAbsent(key(rows.getString(1).strip(), rows.getString(2)), k -> new ArrayList<>())
							.add(rows.getString(3));
			}
		}
		Map<String, Output> result = new LinkedHashMap<>();
		try (PreparedStatement statement = connection.prepareStatement(Db2ModelCatalog.outputsSql(where))) {
			bindNames(statement, names);
			try (var rows = statement.executeQuery()) {
				while (rows.next()) {
					String schema = rows.getString(1).strip(), name = rows.getString(2);
					List<String> unsafe = Db2ModelCatalog.unsafe(rows);
					result.put(key(schema, name), new Output(schema, name, rows.getString(3).strip(), rows.getString(4),
							unsafe, List.copyOf(keys.getOrDefault(key(schema, name), List.of()))));
				}
			}
		}
		return result;
	}

	private static void bindNames(PreparedStatement statement, List<String> names) throws SQLException {
		int index = 1;
		for (String name : names) {
			int separator = name.indexOf('\u0000');
			statement.setString(index++, name.substring(0, separator));
			statement.setString(index++, name.substring(separator + 1));
		}
	}

	/** Why an existing output must not be changed, or null. */
	private String problem(MigrationModel model, Output output) {
		String where = qualified(output.schema(), output.name());
		if (!"T".equals(output.type()) && !"V".equals(output.type()))
			return where + " is not a regular table or view (type " + output.type() + ")";
		Marker marker = Marker.parse(output.remarks());
		if (marker == null)
			return where + " exists but was not created by sqlapp Transform (no management marker)."
					+ " Keep, move or drop it after review; it is never taken over automatically";
		if (!marker.id().equals(Marker.id(output.schema(), output.name())))
			return where + " carries the marker of another relation; a renamed or moved output is not taken over";
		if (!output.unsafe().isEmpty())
			return where + " has " + String.join(", ", output.unsafe())
					+ ", which sqlapp Transform does not support yet";
		boolean view = model.materialization() == MigrationModel.Materialization.VIEW;
		if (view != "V".equals(output.type()))
			return where + ": it is a " + ("V".equals(output.type()) ? "view" : "table") + " but model " + model.name()
					+ " builds a " + (view ? "view" : "table") + "; Db2 Transform does not rebuild structure yet."
					+ " Drop it after review to build it again";
		return null;
	}

	// ---------------------------------------------------------------- run

	@Override
	public void beginRun(Connection connection, List<MigrationModel> models, MigrationModelExecutionSettings settings)
			throws SQLException {
		active = null;
		if (connection.getAutoCommit())
			throw new IllegalArgumentException("Db2 model execution requires a Runner-owned transaction");
		if (settings.rebuildStructure())
			throw new IllegalArgumentException("Structural rebuilds (rebuildStructure) are not supported on Db2 yet");
		if (settings.replacement() == MigrationModelExecutionSettings.Replacement.TRUNCATE)
			throw new IllegalArgumentException("Db2 TRUNCATE must be the first statement of a unit of work, so"
					+ " Transform replaces rows with DELETE; set replacement to AUTO or DELETE");
		int seconds = lockTimeoutSeconds(settings.lockTimeout());
		validateModels(connection, models);
		Integer original;
		try (var statement = connection.createStatement();
				var rows = statement.executeQuery("VALUES (CURRENT LOCK TIMEOUT)")) {
			rows.next();
			original = rows.getInt(1);
			if (rows.wasNull())
				original = null;
		}
		try (var statement = connection.createStatement()) {
			statement.execute("SET CURRENT LOCK TIMEOUT " + seconds);
		}
		session = connection;
		originalLockTimeout = original;
		lockTimeoutSeconds = seconds;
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
			if (lockTimedOut(e))
				throw new IllegalStateException("Another sqlapp Transform run writes "
						+ relations.stream().map(r -> r.replace('\u0000', '.')).toList()
						+ "; its lock was not released within " + seconds
						+ " seconds and Db2 rolled back the unit of work. Run again after it ends.", e);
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
					"Db2 lockTimeout must be a whole number of seconds between 1 and 32767: " + value);
		return (int) value.getSeconds();
	}

	/**
	 * SQLCODE -911 (SQLSTATE 40001): deadlock or lock timeout, unit of work rolled
	 * back.
	 */
	static boolean lockTimedOut(SQLException failure) {
		for (Throwable cause = failure; cause != null; cause = cause.getCause())
			if (cause instanceof SQLException sql && (sql.getErrorCode() == -911 || "40001".equals(sql.getSQLState())))
				return true;
		return false;
	}

	private void ensureLockTable(Connection connection, String schema) throws SQLException {
		if (outputs.get(key(schema, LOCK_TABLE)) != null)
			return;
		var table = new Table(LOCK_TABLE).setSchemaName(schema);
		table.setDialect(dialect);
		table.getColumns().add(new Column(LOCK_COLUMN).setDataType(DataType.VARCHAR).setLength(128L).setNotNull(true));
		table.setPrimaryKey("PK_" + uuid(), table.getColumns().get(LOCK_COLUMN));
		try {
			createTable(connection, table);
		} catch (SQLException e) {
			if ("42710".equals(e.getSQLState()))
				throw new IllegalStateException("Another sqlapp Transform run created " + qualified(schema, LOCK_TABLE)
						+ " at the same time; run again", e);
			throw e;
		}
		comment(connection, qualified(schema, LOCK_TABLE), LOCK_MARKER);
	}

	/** Locks the output's row until the end of the transaction, adding it once. */
	private void lockOutput(Connection connection, String relation) throws SQLException {
		int separator = relation.indexOf('\u0000');
		String schema = relation.substring(0, separator), name = relation.substring(separator + 1);
		String table = qualified(schema, LOCK_TABLE), column = identifier(LOCK_COLUMN);
		if (touchLockRow(connection, table, column, name) == 1)
			return;
		try (var statement = connection.prepareStatement("INSERT INTO " + table + " (" + column + ") VALUES (?)")) {
			statement.setString(1, name);
			statement.executeUpdate();
		} catch (SQLException e) {
			// A concurrent first run added the row and committed: lock it now.
			if (!"23505".equals(e.getSQLState()) || touchLockRow(connection, table, column, name) != 1)
				throw e;
		}
	}

	private static int touchLockRow(Connection connection, String table, String column, String name)
			throws SQLException {
		try (var statement = connection.prepareStatement(
				"UPDATE " + table + " SET " + column + " = " + column + " WHERE " + column + " = ?")) {
			statement.setString(1, name);
			return statement.executeUpdate();
		}
	}

	@Override
	public void endRun(Connection connection) throws SQLException {
		if (session != connection)
			return;
		session = null;
		active = null;
		String value = originalLockTimeout == null ? "NULL"
				: originalLockTimeout < 0 ? "WAIT"
						: originalLockTimeout == 0 ? "NOT WAIT" : String.valueOf(originalLockTimeout);
		try (var statement = connection.createStatement()) {
			statement.execute("SET CURRENT LOCK TIMEOUT " + value);
		}
	}

	/** Db2 offers no lookup of a past transaction outcome by ID. */
	@Override
	public MigrationModelTransactionEvidence transactionEvidence(Connection connection) {
		return new MigrationModelTransactionEvidence(dialect.getProductName(), serverVersion, null, null, null,
				MigrationModelExecutionSettings.Replacement.DELETE, lockTimeoutSeconds * 1000L);
	}

	private Output requireRun(Connection connection, MigrationModel model) throws SQLException {
		if (active != connection || connection.getAutoCommit())
			throw new IllegalStateException(
					"Call beginRun on this connection before building Db2 models; it takes the output locks");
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
		Marker marker = Marker.parse(output.remarks());
		return new IncrementalState(true, "T".equals(output.type()) && marker != null ? marker.lineage() : null);
	}

	@Override
	public void materialize(Connection connection, MigrationModel model, String selectSql) throws SQLException {
		Output output = requireRun(connection, model);
		if (model.isIncremental())
			throw new IllegalArgumentException("Use materializeIncremental with lineage for Db2 incremental models");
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
			throw new IllegalArgumentException("Expected a Db2 incremental model");
		if (fingerprint == null || !LINEAGE.matcher(fingerprint).matches())
			throw new IllegalArgumentException(
					"Db2 lineage must be 1 to 128 letters, digits, '_', '-' or ':' to fit the table comment");
		if (incremental && !fingerprint.equals(incrementalState(connection, model).fingerprint()))
			throw new IllegalArgumentException(
					"Db2 incremental lineage is missing or changed; use fullRefresh: " + model.name());
		buildTable(connection, model, output, selectSql, incremental, fingerprint);
		outputs.remove(key(schema(model), dialect.unquote(model.name())));
	}

	private void buildView(Connection connection, MigrationModel model, Output output, String selectSql)
			throws SQLException {
		String query;
		var context = new ParametersContext();
		try (var evaluated = SqlParser.getInstance().parse(dialect, selectSql).eval(context)) {
			if (!evaluated.getBindParameters().isEmpty())
				throw new IllegalArgumentException("Db2 VIEW models require parameter-free SQL: " + model.name());
			query = MigrationModelQuery.select(dialect, evaluated.getSql());
		} catch (java.io.IOException failure) {
			throw new SQLException("Could not close Db2 query parameters", failure);
		}
		String relation = relation(model);
		List<String> before = output == null ? null : Db2ModelCatalog.shape(connection, relation);
		statement(connection,
				(output == null ? "CREATE VIEW " : "CREATE OR REPLACE VIEW ") + relation + " AS\n" + query);
		if (before != null) {
			List<String> after = Db2ModelCatalog.shape(connection, relation);
			// Db2 replaces a view whatever its dependents expect; keep the existing
			// columns, as PostgreSQL CREATE OR REPLACE VIEW does, and roll back otherwise.
			if (after.size() < before.size() || !after.subList(0, before.size()).equals(before))
				throw new IllegalArgumentException(relation + ": view model " + model.name()
						+ " changes the names, types or order of existing columns; Db2 Transform does not rebuild"
						+ " views yet, and the run is rolled back");
		}
		comment(connection, relation, new Marker(Marker.id(schema(model), dialect.unquote(model.name())), null).text());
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
				declare(connection, raw, "AS (" + MigrationModelQuery.metadataQuery(query) + ") WITH NO DATA");
				stages.add(raw);
				try (var statement = connection.prepareStatement("INSERT INTO " + raw + "\n" + query)) {
					prepareParameters(evaluated);
					evaluated.setBind(statement);
					statement.execute();
				}
			} catch (java.io.IOException problem) {
				throw new SQLException("Could not close Db2 stage parameters", problem);
			}
			Table source = MigrationModelStages.read(connection, dialect, raw);
			MigrationModelOutputColumns.validate(model, source.getColumns().stream().map(Column::getName).toList(),
					false);
			Table desired = desired(model, source);
			if (model.hasDeclaredColumns())
				validateConversions(connection, model, source, desired, raw);
			List<String> keys = keys(desired);
			if (!keys.isEmpty())
				checkKeys(connection, model, source, keys, raw);
			declare(connection, typed,
					"(" + desired.getColumns().stream()
							.map(c -> identifier(c.getName()) + " " + type(c) + (c.isNotNull() ? " NOT NULL" : ""))
							.collect(Collectors.joining(", ")) + ")");
			stages.add(typed);
			String columns = desired.getColumns().stream().map(c -> identifier(c.getName()))
					.collect(Collectors.joining(", "));
			statement(connection, "INSERT INTO " + typed + " (" + columns + ") SELECT "
					+ desired.getColumns().stream()
							.map(c -> cast(c, identifier(MigrationModelStages.find(source, c.getName()).getName())))
							.collect(Collectors.joining(", "))
					+ " FROM " + raw);
			String target = relation(model);
			Marker marker = output == null ? null : Marker.parse(output.remarks());
			if (output == null) {
				createTable(connection, desired);
				statement(connection,
						"INSERT INTO " + target + " (" + columns + ") SELECT " + columns + " FROM " + typed);
				comment(connection, target,
						new Marker(Marker.id(desired.getSchemaName(), desired.getName()), fingerprint).text());
			} else {
				List<String> staged = Db2ModelCatalog.shape(connection, typed),
						actual = Db2ModelCatalog.shape(connection, target);
				if (!staged.equals(actual) || !Set.copyOf(keys).equals(Set.copyOf(output.primaryKey())))
					throw new IllegalArgumentException(target + ": model " + model.name() + " returns columns " + staged
							+ " with primary key " + keys + " but its table has " + actual + " with primary key "
							+ output.primaryKey() + "; Db2 Transform does not rebuild structure yet");
				if (incremental)
					statement(connection, merge(target, typed, desired, keys));
				else {
					statement(connection, "DELETE FROM " + target);
					statement(connection,
							"INSERT INTO " + target + " (" + columns + ") SELECT " + columns + " FROM " + typed);
				}
				if (fingerprint != null && !fingerprint.equals(marker.lineage()))
					comment(connection, target, new Marker(marker.id(), fingerprint).text());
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
				+ " HAVING COUNT(*) > 1) AS DUPLICATED) FROM SYSIBM.SYSDUMMY1";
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
		return "MERGE INTO " + target + " AS T USING " + typed + " AS S ON " + on
				+ (updates.isEmpty() ? "" : " WHEN MATCHED THEN UPDATE SET " + String.join(", ", updates))
				+ " WHEN NOT MATCHED THEN INSERT (" + columns + ") VALUES (" + values + ")";
	}

	/**
	 * Fails when casting a value to its declared type would change it. Db2 compares
	 * character strings with blank padding, so lengths are compared too.
	 */
	private void validateConversions(Connection connection, MigrationModel model, Table source, Table desired,
			String stage) throws SQLException {
		var sql = new MigrationModelStages.SqlExpressions(this::cast, Db2MigrationModelExecutor::different,
				expression -> "LENGTH(" + expression + ")", expression -> "VARCHAR(" + expression + ")",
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
			throw new IllegalArgumentException("Unsupported Db2 Transform type " + column.getDataType() + " of column "
					+ column.getName() + "; convert it explicitly in the model SELECT");
		if (column.getDataType().isBinary() && column.getLength() == null)
			throw new IllegalArgumentException(
					"Db2 binary model columns require an explicit length: " + column.getName());
		identifier(column.getName());
		type(column);
	}

	String type(Column column) {
		String sql = dialect.createSqlBuilder().addTypeDefinition(column).toString().strip();
		if (sql.isEmpty() || sql.contains("$"))
			throw new IllegalArgumentException(
					"Specify the length or precision of Db2 model column " + column.getName());
		return sql;
	}

	private String cast(Column column, String expression) {
		return "CAST(" + expression + " AS " + type(column) + ")";
	}

	/** Type of a bound parameter, so that the stage has a definite column type. */
	static String parameterType(Object value) {
		if (value == null || value instanceof CharSequence || value instanceof Character)
			return "VARCHAR(32672)";
		if (value instanceof byte[])
			return "VARBINARY(32672)";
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
			if (scale > 31 || decimal.precision() - decimal.scale() > 31 - scale)
				throw new IllegalArgumentException("Db2 decimal model parameter exceeds precision 31");
			return "DECIMAL(31," + scale + ")";
		}
		if (value instanceof java.math.BigInteger)
			return "DECIMAL(31,0)";
		if (value instanceof java.sql.Timestamp || value instanceof java.time.LocalDateTime)
			return "TIMESTAMP(9)";
		if (value instanceof java.sql.Date || value instanceof java.time.LocalDate)
			return "DATE";
		if (value instanceof java.sql.Time || value instanceof java.time.LocalTime)
			return "TIME";
		throw new IllegalArgumentException("Unsupported Db2 model parameter type: " + value.getClass().getSimpleName());
	}

	private void declare(Connection connection, String stage, String definition) throws SQLException {
		try {
			statement(connection, "DECLARE GLOBAL TEMPORARY TABLE " + stage + " " + definition
					+ " ON COMMIT PRESERVE ROWS NOT LOGGED WITH REPLACE");
		} catch (SQLException e) {
			if ("42727".equals(e.getSQLState()))
				throw new IllegalArgumentException("Db2 Transform stages rows in a declared global temporary table,"
						+ " which needs a user temporary table space that the user may use;"
						+ " create one (CREATE USER TEMPORARY TABLESPACE) and grant USE on it", e);
			throw e;
		}
	}

	private void createTable(Connection connection, Table table) throws SQLException {
		var registry = dialect.createSqlFactoryRegistry();
		registry.getOptions().setCreateIfNotExists(false);
		registry.getOptions().setDecorateSchemaName(table.getSchemaName() != null);
		registry.getOptions().setForceQuoteNames(true);
		for (var operation : registry.createSqlRequired(table, SqlType.CREATE))
			statement(connection, operation.getSqlText());
	}

	private void comment(Connection connection, String relation, String text) throws SQLException {
		if (text.getBytes(StandardCharsets.UTF_8).length > REMARKS_BYTES)
			throw new IllegalArgumentException("Db2 Transform marker does not fit a table comment: " + relation);
		try (var statement = connection
				.prepareStatement("COMMENT ON TABLE " + relation + " IS '" + text.replace("'", "''") + "'")) {
			statement.execute();
		}
	}

	private static void statement(Connection connection, String sql) throws SQLException {
		try (var statement = connection.createStatement()) {
			statement.execute(sql);
		}
	}

	private static String stageName() {
		return "SESSION.\"SQLAPP_MODEL_" + uuid() + "\"";
	}

	private static String uuid() {
		return UUID.randomUUID().toString().replace("-", "").toUpperCase(java.util.Locale.ROOT);
	}

	/** For tests: the marker text of a resolved output. */
	static String markerText(String schema, String name, String lineage) {
		return new Marker(Marker.id(schema, name), lineage).text();
	}

	@Override
	public String toString() {
		return "Db2MigrationModelExecutor[" + Objects.toString(currentSchema) + "]";
	}
}
