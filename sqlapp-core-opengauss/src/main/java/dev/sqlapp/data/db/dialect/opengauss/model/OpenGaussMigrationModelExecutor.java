/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.opengauss.model;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.stream.Collectors;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.opengauss.OpenGaussB;
import dev.sqlapp.data.db.dialect.opengauss.metadata.DolphinMetadataConnection;
import dev.sqlapp.data.db.dialect.postgres.model.PostgresMigrationModelExecutor;
import dev.sqlapp.data.schemas.migration.MigrationModel;
import dev.sqlapp.data.schemas.migration.MigrationTreeStep;
import dev.sqlapp.jdbc.transform.MigrationModelExecutionSettings;
import dev.sqlapp.jdbc.transform.MigrationModelTransactionEvidence;

/**
 * sqlapp Transform on openGauss 5.0 and later, in {@code PG} and
 * Oracle-compatible {@code A} databases. It keeps the PostgreSQL run model (Runner-owned transaction,
 * advisory output locks, management markers, savepoints per model) and
 * replaces what the openGauss catalog and SQL lack:
 * <ul>
 * <li>Outputs and the tables of tree steps are looked up by name in
 * {@code pg_class}: there is no {@code to_regclass}.</li>
 * <li>Row-level security is the {@code enable_rowsecurity} storage option and
 * {@code pg_rlspolicy}; partitions are {@code pg_class.parttype}; stored
 * generated columns are {@code pg_attrdef.adgencol}. openGauss has no identity
 * columns.</li>
 * <li>Output locks are taken with {@code pg_try_advisory_xact_lock}, retried
 * until {@code lockTimeout} elapses, because only a system administrator may
 * set {@code lockwait_timeout}. For such a role the run also sets
 * {@code lockwait_timeout}, which bounds its waits for table locks; for other
 * roles those waits follow the server setting.</li>
 * <li>openGauss 5.0 has no aggregate {@code FILTER} clause; conditional counts
 * use {@code CASE}.</li>
 * <li>The stage is a session temporary table dropped after use, because
 * openGauss rejects {@code ON COMMIT DROP}; a rolled-back model or run drops it
 * with the rest of its DDL.</li>
 * <li>Incremental models merge with {@code MERGE INTO ... ON (key)}, because
 * there is no {@code INSERT ... ON CONFLICT}. The output locks keep sqlapp runs
 * apart; another writer inserting the same new key can still make the MERGE
 * fail with a unique violation.</li>
 * <li>The transaction evidence names {@code txid_current()}, but openGauss
 * offers no function that looks up the outcome of a past transaction.</li>
 * <li>A structural rebuild reports as lost only the storage options that
 * differ from the defaults {@code orientation=row} and {@code compression=no},
 * which every openGauss table records and a new table gets again.</li>
 * </ul>
 * Structural rebuilds and tree steps are verified on openGauss 5.0.0 and
 * 7.0.0-RC3, in {@code PG} and {@code A} databases.
 * <p>
 * In a MySQL-compatible {@code B} database, where {@code dolphin} reads SQL
 * as MySQL does, the catalog queries of the executor run on
 * {@link DolphinMetadataConnection#session(Connection)}, and the statements
 * that hold model SQL, and the others the executor writes, run on the
 * caller's connection as they are: model SQL keeps the MySQL meaning of
 * {@code "text"} and {@code ||} that its author wrote it for. Verified on
 * openGauss 7.0.0-RC3.
 * </p>
 */
public final class OpenGaussMigrationModelExecutor extends PostgresMigrationModelExecutor {
	/** Management marker prefix of openGauss outputs. */
	static final String MARKER_PREFIX = "sqlapp-opengauss-transform:1";

	/** The caller's connection of the last {@link #session(Connection)}, and its session. */
	private Connection sessionTarget;
	private Connection session;

	public OpenGaussMigrationModelExecutor(final Dialect dialect) {
		super(dialect);
	}

	/**
	 * The connection for the executor's catalog queries: in a B database the same
	 * session for the same caller's connection, so that the run is recognized.
	 */
	private Connection session(final Connection connection) {
		if (!(dialect instanceof OpenGaussB) || connection == session) {
			return connection;
		}
		if (connection != sessionTarget) {
			sessionTarget = connection;
			session = DolphinMetadataConnection.session(connection);
		}
		return session;
	}

	/**
	 * Model SQL and the executor's own statements run on the caller's connection,
	 * with the caller's SQL modes. In a B database they run with
	 * {@code application_name=gsql}, because otherwise dolphin stores
	 * {@code false} for a boolean constant of a model query when the stage is
	 * created with {@code CREATE TABLE ... AS} (openGauss 7.0.0-RC3). dolphin
	 * also rejects {@code CREATE TABLE s.`Name` AS SELECT} for a backquoted name
	 * with an upper-case letter unless {@code ansi_quotes} is set, so the
	 * executor's own copy of the stage into a new output runs with it; that
	 * statement holds no model SQL. dolphin has no {@code ONLY} in
	 * {@code TRUNCATE} and {@code DELETE}; the executor refuses outputs and tree
	 * tables with inheritance children, so the statements run without it.
	 */
	@Override
	protected void execute(final Connection connection, final String sql, final java.util.Map<String, Object> parameters)
			throws SQLException {
		final Connection caller = DolphinMetadataConnection.unwrapSession(connection);
		if (!(dialect instanceof OpenGaussB)) {
			super.execute(caller, sql, parameters);
			return;
		}
		final boolean copy = sql.startsWith("CREATE TABLE ") && sql.endsWith(" AS SELECT * FROM " + stageRelation());
		final String statement = withoutOnly(sql);
		DolphinMetadataConnection.withDolphinSession(caller, copy ? List.of("ansi_quotes") : List.of(),
				() -> super.execute(caller, statement, parameters));
	}

	/** The executor's TRUNCATE or DELETE without {@code ONLY}, which dolphin lacks. */
	static String withoutOnly(final String sql) {
		if (sql.startsWith("TRUNCATE TABLE ONLY ")) {
			return "TRUNCATE TABLE " + sql.substring("TRUNCATE TABLE ONLY ".length());
		}
		if (sql.startsWith("DELETE FROM ONLY ")) {
			return "DELETE FROM " + sql.substring("DELETE FROM ONLY ".length());
		}
		return sql;
	}

	@Override
	public void validateModels(final Connection connection, final List<MigrationModel> models) throws SQLException {
		super.validateModels(session(connection), models);
	}

	@Override
	public List<String> reviewModels(final Connection connection, final List<MigrationModel> models,
			final MigrationModelExecutionSettings settings) throws SQLException {
		return super.reviewModels(session(connection), models, settings);
	}

	@Override
	public void beginRun(final Connection connection, final List<MigrationModel> models,
			final MigrationModelExecutionSettings settings) throws SQLException {
		super.beginRun(session(connection), models, settings);
	}

	@Override
	public void beginRun(final Connection connection, final List<MigrationModel> models,
			final List<MigrationTreeStep> steps, final MigrationModelExecutionSettings settings) throws SQLException {
		super.beginRun(session(connection), models, steps, settings);
	}

	@Override
	public dev.sqlapp.jdbc.sql.JdbcTreeDataExecutionResult buildTreeStep(final Connection connection,
			final MigrationTreeStep step, final TreeStepWork work) throws SQLException {
		return super.buildTreeStep(session(connection), step, work);
	}

	@Override
	public void endRun(final Connection connection) throws SQLException {
		super.endRun(session(connection));
	}

	@Override
	public void materialize(final Connection connection, final MigrationModel model, final String selectSql)
			throws SQLException {
		super.materialize(session(connection), model, selectSql);
	}

	@Override
	public IncrementalState incrementalState(final Connection connection, final MigrationModel model)
			throws SQLException {
		return super.incrementalState(session(connection), model);
	}

	@Override
	public void materializeIncremental(final Connection connection, final MigrationModel model, final String selectSql,
			final boolean incremental, final String fingerprint) throws SQLException {
		super.materializeIncremental(session(connection), model, selectSql, incremental, fingerprint);
	}

	/**
	 * dolphin looks up the view of {@code COMMENT ON VIEW s.`Name`} in lower case
	 * (openGauss 7.0.0-RC3), so in a B database the marker of a view is written
	 * with {@code "name"} identifiers under {@code ansi_quotes}.
	 */
	@Override
	protected void writeMarker(final Connection connection, final MigrationModel model, final String kind,
			final String lineage) throws SQLException {
		if (!(dialect instanceof OpenGaussB) || !"VIEW".equals(kind)) {
			super.writeMarker(connection, model, kind, lineage);
			return;
		}
		final Connection caller = DolphinMetadataConnection.unwrapSession(connection);
		final String sql = "COMMENT ON VIEW " + ansiRelation(model) + " IS '"
				+ markerText(model, lineage).replace("'", "''") + "'";
		DolphinMetadataConnection.withDolphinSession(caller, List.of("ansi_quotes"),
				() -> super.execute(caller, sql, java.util.Map.of()));
	}

	private String ansiRelation(final MigrationModel model) {
		final String name = ansiIdentifier(model.name());
		return model.schemaName() == null ? name : ansiIdentifier(model.schemaName()) + "." + name;
	}

	private String ansiIdentifier(final String name) {
		return '"' + dialect.unquote(name).replace("\"", "\"\"") + '"';
	}

	@Override
	protected String managementMarkerPrefix() {
		return MARKER_PREFIX;
	}

	/** The server reports PostgreSQL 9.2; the dialect already requires openGauss 5.0. */
	@Override
	protected void validateServerVersion(final Connection connection) {
	}

	@Override
	protected String lockTimeoutSetting() {
		return "lockwait_timeout";
	}

	/**
	 * Sets {@code lockwait_timeout} when the current role may: the setting needs a
	 * system administrator.
	 */
	@Override
	protected String startLockTimeout(final Connection connection, final long millis) throws SQLException {
		final String schema;
		final boolean allowed;
		try (var statement = connection.createStatement(); var rows = statement.executeQuery(
				"SELECT pg_catalog.current_schema(), COALESCE((SELECT s.context <> 'superuser' OR r.rolsystemadmin"
						+ " OR r.rolsuper FROM pg_catalog.pg_settings s, pg_catalog.pg_roles r"
						+ " WHERE s.name = 'lockwait_timeout' AND r.rolname = current_user), false)")) {
			rows.next();
			schema = rows.getString(1);
			allowed = rows.getBoolean(2);
		}
		if (allowed) {
			try (var statement = connection.prepareStatement("SELECT set_config('lockwait_timeout', ?, true)")) {
				statement.setString(1, millis + "ms");
				statement.executeQuery().close();
			}
		}
		return schema;
	}

	/**
	 * Try-locks retried until {@code lockTimeout}, so that the wait is bounded
	 * whatever the role may set. The lock stays transaction-scoped.
	 */
	@Override
	protected void lockOutput(final Connection connection, final int key) throws SQLException {
		final long started = System.nanoTime();
		final long timeout = java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(lockTimeoutMillis());
		while (true) {
			try (var statement = connection.prepareStatement("SELECT pg_try_advisory_xact_lock(?, ?)")) {
				statement.setInt(1, LOCK_KEY);
				statement.setInt(2, key);
				try (var rows = statement.executeQuery()) {
					if (!rows.next() || !rows.getBoolean(1) && rows.wasNull())
						throw new SQLException("Cannot determine the openGauss Transform output lock status");
					if (rows.getBoolean(1))
						return;
				}
			}
			if (System.nanoTime() - started >= timeout)
				throw new SQLException("openGauss Transform output lock wait exceeded lockTimeout", "55P03");
			try {
				Thread.sleep(Math.min(25, Math.max(1, lockTimeoutMillis())));
			} catch (InterruptedException interrupted) {
				Thread.currentThread().interrupt();
				throw new SQLException("Interrupted while waiting for an openGauss Transform output lock", "57014",
						interrupted);
			}
		}
	}

	/**
	 * In a B database a declaration is written in MySQL types, {@code format_type}
	 * backquotes some type names and a boolean cast to text is {@code 0} or
	 * {@code 1}; these are mapped to the PostgreSQL forms.
	 */
	@Override
	protected String canonicalType(final String definition) {
		String canonical = super.canonicalType(definition);
		if (!(dialect instanceof OpenGaussB)) {
			return canonical;
		}
		final int separator = canonical.indexOf(':');
		final String name = separator < 0 ? "" : canonical.substring(0, separator + 1);
		String value = (separator < 0 ? canonical : canonical.substring(separator + 1)).replace("`", "");
		final int last = value.lastIndexOf(':');
		if (last >= 0 && (value.endsWith(":0") || value.endsWith(":1")) && last == value.length() - 2) {
			value = value.substring(0, last) + (value.endsWith("1") ? ":true" : ":false");
		}
		final int end = value.indexOf(':') < 0 ? value.length() : value.indexOf(':');
		String type = value.substring(0, end);
		type = switch (type) {
		case "datetime" -> "timestamp(0)";
		case "tinyintunsigned" -> "uint1";
		// The PostgreSQL form writes int2, int4 and int8 as names, also inside uint2 to uint8.
		case "smallintunsigned", "usmallint" -> "uint2";
		case "intunsigned", "uinteger" -> "uint4";
		case "bigintunsigned", "ubigint" -> "uint8";
		default -> type.startsWith("datetime(") ? "timestamp" + type.substring("datetime".length()) : type;
		};
		return name + type + value.substring(end);
	}

	@Override
	protected String countWhere(final String condition) {
		return "count(CASE WHEN " + condition + " THEN 1 END)";
	}

	@Override
	protected String createStageSql(final String selectSql) {
		return "CREATE TEMP TABLE " + stageName() + " AS\n" + selectSql;
	}

	@Override
	protected String outputOidSql(final MigrationModel model) {
		final String schema = model.schemaName() == null ? "pg_catalog.current_schema()"
				: literal(dialect.unquote(model.schemaName()));
		return "(SELECT o.oid FROM pg_catalog.pg_class o JOIN pg_catalog.pg_namespace s ON s.oid=o.relnamespace"
				+ " WHERE s.nspname=" + schema + " AND o.relname=" + literal(dialect.unquote(model.name())) + ")";
	}

	@Override
	protected String relationOidSql(final String schema, final String name) {
		return "(SELECT o.oid FROM pg_catalog.pg_class o JOIN pg_catalog.pg_namespace s ON s.oid=o.relnamespace"
				+ " WHERE s.nspname=" + literal(schema) + " AND o.relname=" + literal(dialect.unquote(name)) + ")";
	}

	@Override
	protected String rowSecurityEnabledCondition() {
		return "'enable_rowsecurity=true' = ANY(COALESCE(c.reloptions, '{}'::text[]))";
	}

	/**
	 * The storage options other than {@code orientation=row} and
	 * {@code compression=no}, which every table records.
	 */
	@Override
	protected String lostStorageOptionsSql() {
		return "(SELECT CASE WHEN count(*) > 0 THEN '{' || string_agg(o, ',') || '}' END"
				+ " FROM pg_catalog.unnest(c.reloptions) o WHERE o NOT IN ('orientation=row', 'compression=no'))";
	}

	/**
	 * Verified on openGauss 5.0.0 and 7.0.0-RC3: DROP and CREATE roll back with the
	 * run.
	 */
	@Override
	protected boolean supportsStructuralRebuild() {
		return true;
	}

	/** Verified on openGauss 5.0.0 and 7.0.0-RC3 through the Runner. */
	@Override
	public boolean supportsTreeSteps() {
		return true;
	}

	@Override
	protected String rowSecurityCondition() {
		return "'enable_rowsecurity=true' = ANY(COALESCE(c.reloptions, '{}'::text[]))"
				+ " OR EXISTS (SELECT 1 FROM pg_catalog.pg_rlspolicy p WHERE p.polrelid=c.oid)";
	}

	@Override
	protected String inheritanceCondition() {
		return "COALESCE(c.parttype, 'n') <> 'n'"
				+ " OR EXISTS (SELECT 1 FROM pg_catalog.pg_inherits h WHERE h.inhrelid=c.oid OR h.inhparent=c.oid)";
	}

	@Override
	protected String generatedColumnCondition(final Connection connection) {
		return "EXISTS (SELECT 1 FROM pg_catalog.pg_attrdef d JOIN pg_catalog.pg_attribute a"
				+ " ON a.attrelid=d.adrelid AND a.attnum=d.adnum WHERE d.adrelid=c.oid AND NOT a.attisdropped"
				+ " AND COALESCE(d.adgencol, '') <> '')";
	}

	@Override
	protected String upsertSql(final MigrationModel model, final String relation) {
		final List<String> keys = keyNames(model);
		final String on = keys.stream().map(this::identifier).map(key -> "t." + key + " = s." + key)
				.collect(Collectors.joining(" AND "));
		final List<String> columns = model.columns().stream().map(column -> identifier(column.name())).toList();
		final List<String> updates = model.columns().stream()
				.filter(column -> keys.stream().noneMatch(key -> key.equals(column.name())))
				.map(column -> identifier(column.name()) + " = s." + identifier(column.name())).toList();
		return "MERGE INTO " + relation + " AS t USING " + stageRelation() + " AS s ON (" + on + ")"
				+ (updates.isEmpty() ? "" : "\nWHEN MATCHED THEN UPDATE SET " + String.join(", ", updates))
				+ "\nWHEN NOT MATCHED THEN INSERT (" + String.join(", ", columns) + ") VALUES ("
				+ columns.stream().map(column -> "s." + column).collect(Collectors.joining(", ")) + ")";
	}

	@Override
	public MigrationModelTransactionEvidence transactionEvidence(final Connection connection) throws SQLException {
		try (var statement = session(connection).createStatement();
				var rows = statement.executeQuery("SELECT txid_current()::text, pg_catalog.version()")) {
			rows.next();
			return new MigrationModelTransactionEvidence(dialect.getProductName(), rows.getString(2),
					rows.getString(1), "bigint", null, executionSettings().replacement(), lockTimeoutMillis());
		}
	}

	@Override
	public String transactionStatus(final Connection connection, final MigrationModelTransactionEvidence evidence) {
		throw new UnsupportedOperationException(
				"openGauss offers no lookup of a past transaction outcome; check the outputs and their markers.");
	}
}
