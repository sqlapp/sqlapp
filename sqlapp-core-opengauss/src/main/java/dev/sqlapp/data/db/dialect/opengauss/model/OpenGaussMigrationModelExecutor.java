/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.opengauss.model;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.stream.Collectors;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.postgres.model.PostgresMigrationModelExecutor;
import dev.sqlapp.data.schemas.migration.MigrationModel;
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
 */
public final class OpenGaussMigrationModelExecutor extends PostgresMigrationModelExecutor {
	/** Management marker prefix of openGauss outputs. */
	static final String MARKER_PREFIX = "sqlapp-opengauss-transform:1";

	public OpenGaussMigrationModelExecutor(final Dialect dialect) {
		super(dialect);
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
		try (var statement = connection.createStatement();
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
