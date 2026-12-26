/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.oceanbase.mysql.partition;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import dev.sqlapp.data.db.dialect.mysql.partition.MySqlPartitionApplySupport;
import dev.sqlapp.data.db.maintenance.DatabaseIdentity;
import dev.sqlapp.data.db.maintenance.TableIdentity;
import dev.sqlapp.data.db.maintenance.partition.PartitionExpiry;
import dev.sqlapp.data.db.maintenance.partition.PartitionExpiryResult;
import dev.sqlapp.data.db.maintenance.partition.PartitionPlan;
import dev.sqlapp.data.db.maintenance.partition.PartitionPolicy;
import dev.sqlapp.data.db.maintenance.partition.PartitionRunRecorder;
import dev.sqlapp.data.db.maintenance.partition.PlannedPartition;
import dev.sqlapp.data.db.sql.SqlOperation;

/**
 * Database and session operations for OceanBase 4.2+ MySQL-mode partition
 * maintenance and row purge.
 * <ul>
 * <li>Run lock: named lock via {@code GET_LOCK} / {@code RELEASE_LOCK}, shared
 * between partition maintenance and row purge.</li>
 * <li>Timeouts: {@code ob_trx_lock_timeout} and {@code ob_query_timeout} in
 * microseconds, restored when the run ends.</li>
 * <li>Expiry: direct {@code DROP PARTITION} with NULL-key protection on the
 * lowest partition and catalog verification via
 * {@code information_schema.PARTITIONS}; {@code INNODB_TABLES} is not
 * used.</li>
 * </ul>
 */
public class OceanBaseMySqlPartitionApplySupport extends MySqlPartitionApplySupport {
	/** OceanBase transaction row-lock wait timeout session variable (microseconds). */
	static final String OB_TRX_LOCK_TIMEOUT = "ob_trx_lock_timeout";
	/** OceanBase query execution timeout session variable (microseconds). */
	static final String OB_QUERY_TIMEOUT = "ob_query_timeout";

	private static final int ER_LOCK_WAIT_TIMEOUT = 1205;
	private static final int OB_TRANS_TIMEOUT = 6003;
	private static final int OB_TIMEOUT = 4012;
	private static final int ER_QUERY_INTERRUPTED = 1317;
	private static final int ER_QUERY_TIMEOUT = 3024;
	private static final int ER_FILSORT_ABORT = 1028;

	private final Map<Connection, Map<String, String>> savedTimeouts = Collections
			.synchronizedMap(new IdentityHashMap<>());

	/** Creates the support instance. */
	public OceanBaseMySqlPartitionApplySupport() {
	}

	@Override
	protected String productLabel() {
		return "OceanBase MySQL";
	}

	@Override
	public String applyProblem(final Connection connection) {
		return null;
	}

	@Override
	public DatabaseIdentity identify(final Connection connection) {
		try {
			final String cluster = queryOptional(connection, "SELECT @@GLOBAL.ob_cluster_name");
			final String tenant = queryOptional(connection, "SELECT @@GLOBAL.ob_tenant_name");
			if (cluster != null && !cluster.isBlank() && tenant != null && !tenant.isBlank()) {
				return new DatabaseIdentity("oceanbase-mysql:" + cluster + ":" + tenant, cluster + "/" + tenant,
						"oceanbase-mysql");
			}
			final String database = queryOptional(connection, "SELECT DATABASE()");
			final String comment = queryOptional(connection, "SELECT @@version_comment");
			if (comment != null && !comment.isBlank()) {
				final String label = database == null || database.isBlank() ? comment : database;
				return new DatabaseIdentity("oceanbase-mysql:" + label, label, "oceanbase-mysql");
			}
			return DatabaseIdentity.UNKNOWN;
		} catch (final SQLException e) {
			return DatabaseIdentity.UNKNOWN;
		}
	}

	private static String queryOptional(final Connection connection, final String sql) throws SQLException {
		try {
			return queryString(connection, sql);
		} catch (final SQLException e) {
			if (e.getSQLState() != null && e.getSQLState().startsWith("08")) {
				throw e;
			}
			return null;
		}
	}

	@Override
	protected boolean isValidSettingValue(final String value) {
		return value != null && value.matches("-?[0-9]+");
	}

	/**
	 * Converts a duration to microseconds, at least 1000 (1 ms).
	 *
	 * @param duration positive timeout duration
	 * @return microseconds
	 */
	static long microseconds(final Duration duration) {
		final long nanos = duration.toNanos();
		final long micros = (nanos + 999L) / 1000L;
		return Math.max(1000L, micros);
	}

	@Override
	public void setTimeouts(final Connection connection, final Duration lockTimeout, final Duration statementTimeout)
			throws SQLException {
		if (!savedTimeouts.containsKey(connection)) {
			savedTimeouts.put(connection, readTimeouts(connection));
		}
		applyTimeouts(connection, lockTimeout, statementTimeout);
	}

	@Override
	public Map<String, String> setSessionTimeouts(final Connection connection, final Duration lockTimeout,
			final Duration statementTimeout) throws SQLException {
		final Map<String, String> saved = readTimeouts(connection);
		applyTimeouts(connection, lockTimeout, statementTimeout);
		return saved;
	}

	private static Map<String, String> readTimeouts(final Connection connection) throws SQLException {
		final Map<String, String> saved = new LinkedHashMap<>();
		saved.put(OB_TRX_LOCK_TIMEOUT, queryString(connection, "SELECT @@SESSION." + OB_TRX_LOCK_TIMEOUT));
		saved.put(OB_QUERY_TIMEOUT, queryString(connection, "SELECT @@SESSION." + OB_QUERY_TIMEOUT));
		return saved;
	}

	private static void applyTimeouts(final Connection connection, final Duration lockTimeout,
			final Duration statementTimeout) throws SQLException {
		// OceanBase reports ER_LOCK_WAIT_TIMEOUT (1205) when ob_query_timeout expires
		// while waiting on a row lock. Keep ob_query_timeout at or above lockTimeout so
		// that a shorter statementTimeout is enforced via JDBC query timeout (KILL QUERY
		// -> ER_QUERY_INTERRUPTED / STATEMENT_TIMEOUT) instead of being misclassified as
		// a lock timeout.
		final Duration queryTimeout;
		if (statementTimeout != null && lockTimeout != null) {
			queryTimeout = lockTimeout.compareTo(statementTimeout) > 0 ? lockTimeout : statementTimeout;
		} else {
			queryTimeout = statementTimeout != null ? statementTimeout : lockTimeout;
		}
		try (Statement statement = connection.createStatement()) {
			if (lockTimeout != null) {
				statement.execute("SET SESSION " + OB_TRX_LOCK_TIMEOUT + " = " + microseconds(lockTimeout));
			}
			if (queryTimeout != null) {
				statement.execute("SET SESSION " + OB_QUERY_TIMEOUT + " = " + microseconds(queryTimeout));
			}
		}
	}

	@Override
	public void runEnded(final Connection connection) throws SQLException {
		final Map<String, String> saved = savedTimeouts.remove(connection);
		if (saved != null) {
			restoreSessionSettings(connection, saved);
		}
		super.runEnded(connection);
	}

	@Override
	public PermissionCheck checkDetachPermissions(final Connection connection, final TableIdentity parent,
			final String partitionSchemaName) throws SQLException {
		if (partitionSchemaName != null && !partitionSchemaName.equals(parent.schemaName())) {
			return new PermissionCheck(PermissionCheck.Result.DENIED,
					"An OceanBase MySQL partition is in the database of its table, not in " + partitionSchemaName);
		}
		final List<String> missing = new ArrayList<>();
		for (final String privilege : List.of("ALTER", "DROP")) {
			if (!hasPrivilege(connection, parent.schemaName(), parent.tableName(), privilege)) {
				missing.add(privilege);
			}
		}
		return missing.isEmpty() ? PermissionCheck.granted()
				: new PermissionCheck(PermissionCheck.Result.UNKNOWN,
						"Dropping a partition from " + parent.schemaName() + "." + parent.tableName()
								+ " needs privileges that are not granted directly to the user: " + missing
								+ " (privileges through roles are not seen)");
	}

	@Override
	public PartitionState partitionState(final Connection connection, final TableIdentity parent,
			final String schemaName, final String tableName) throws SQLException {
		if (schemaName == null || !schemaName.equals(parent.schemaName())) {
			return PartitionState.missing();
		}
		return partitionExists(connection, parent, tableName) ? new PartitionState(0L, PartitionState.Kind.ATTACHED)
				: PartitionState.missing();
	}

	@Override
	public List<String> pendingDetaches(final Connection connection, final TableIdentity parent) {
		return List.of();
	}

	@Override
	public String validateBeforeExpiry(final Connection connection, final TableIdentity parent,
			final PartitionPolicy policy, final PartitionPlan plan, final PlannedPartition target) throws SQLException {
		try {
			requireNoNullKeyRows(connection, parent, target.name());
			return null;
		} catch (final SQLException e) {
			return e.getMessage();
		}
	}

	@Override
	public void executeExpiry(final Connection connection, final TableIdentity parent,
			final PartitionExpiry.Action action, final PlannedPartition expiry, final Duration lockTimeout,
			final Duration statementTimeout, final List<String> executed) throws SQLException {
		if (action != PartitionExpiry.Action.DROP_PARTITION) {
			throw new SQLException("OceanBase partition expiry supports only DROP_PARTITION, not " + action, "HY000");
		}
		final List<SqlOperation> sql = expiry.sql();
		if (sql.isEmpty()) {
			throw new SQLException("No SQL generated for OceanBase DROP_PARTITION of " + expiry.name(), "HY000");
		}
		requireNoNullKeyRows(connection, parent, expiry.name());
		final int timeout = queryTimeoutSeconds(statementTimeout);
		for (final SqlOperation operation : sql) {
			run(connection, operation, timeout, executed);
		}
	}

	@Override
	public PartitionExpiryResult.Status verifyAutoExpiry(final Connection connection, final TableIdentity parent,
			final PartitionExpiry.Action action, final PartitionRunRecorder.DetachTarget target,
			final boolean afterUncertainError) throws SQLException {
		if (action != PartitionExpiry.Action.DROP_PARTITION) {
			return PartitionExpiryResult.Status.NEEDS_REVIEW;
		}
		if (!partitionExists(connection, parent, target.name())) {
			return afterUncertainError ? PartitionExpiryResult.Status.VERIFIED_APPLIED
					: PartitionExpiryResult.Status.APPLIED;
		}
		return PartitionExpiryResult.Status.NEEDS_REVIEW;
	}

	@Override
	public FailureKind classify(final SQLException e) {
		final int code = e.getErrorCode();
		if (code == ER_LOCK_WAIT_TIMEOUT || code == OB_TRANS_TIMEOUT) {
			return FailureKind.LOCK_TIMEOUT;
		}
		if (code == OB_TIMEOUT || code == ER_QUERY_TIMEOUT || code == ER_QUERY_INTERRUPTED || code == ER_FILSORT_ABORT
				|| e instanceof SQLTimeoutException) {
			return FailureKind.STATEMENT_TIMEOUT;
		}
		return super.classify(e);
	}
}
