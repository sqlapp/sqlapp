/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.tidb.partition;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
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

/**
 * TiDB session operations and direct partition expiry. Named locks are cluster-wide;
 * GET_LOCK has a minimum wait of one second. No MySQL InnoDB table-id catalog or
 * binary-log session variables are used.
 */
public class TiDbPartitionApplySupport extends MySqlPartitionApplySupport {
	private final String configuredClusterId;
	private final Map<Connection, Map<String, String>> timeouts = Collections.synchronizedMap(new IdentityHashMap<>());

	public TiDbPartitionApplySupport(String configuredClusterId) { this.configuredClusterId = configuredClusterId; }
	@Override
	protected String productLabel() { return "TiDB"; }
	@Override
	protected long minimumNamedLockWaitSeconds() { return 1; }

	@Override
	public DatabaseIdentity identify(Connection connection) {
		String cluster = configuredClusterId;
		try {
			if (cluster == null) {
				// This row was added in later TiDB releases. An absent row is not an identity.
				cluster = queryString(connection, "SELECT VARIABLE_VALUE FROM mysql.tidb WHERE VARIABLE_NAME='cluster_id'");
			}
			String database = connection.getCatalog();
			return cluster == null || cluster.isBlank() || database == null ? DatabaseIdentity.UNKNOWN
					: new DatabaseIdentity("tidb-cluster:" + cluster, database, database);
		} catch (SQLException failure) {
			return DatabaseIdentity.UNKNOWN;
		}
	}

	@Override
	public String applyProblem(Connection connection) throws SQLException {
		if (!identify(connection).isComplete()) {
			return "Cannot identify this TiDB maintenance target. Set dialect option tidb.maintenanceClusterId to a"
					+ " stable unique ID for this cluster on every planning and apply connection; never reuse it for a clone.";
		}
		if (!"pessimistic".equalsIgnoreCase(queryString(connection, "SELECT @@SESSION.tidb_txn_mode"))) {
			return "TiDB maintenance requires session tidb_txn_mode=pessimistic";
		}
		return null;
	}

	@Override
	public TableIdentity resolveTable(Connection connection, String schema, String name) throws SQLException {
		try (var statement = connection.prepareStatement(
				"SELECT TABLE_SCHEMA,TABLE_NAME FROM information_schema.TABLES WHERE TABLE_SCHEMA=? AND TABLE_NAME=?"
				+ " AND TABLE_TYPE='BASE TABLE'")) {
			statement.setString(1, schema);
			statement.setString(2, name);
			try (var rows = statement.executeQuery()) {
				return rows.next() ? new TableIdentity(0, rows.getString(1), rows.getString(2)) : null;
			}
		}
	}

	@Override
	public void setTimeouts(Connection connection, Duration lockTimeout, Duration statementTimeout) throws SQLException {
		if (!timeouts.containsKey(connection)) timeouts.put(connection, readTimeouts(connection));
		applyTimeouts(connection, lockTimeout, statementTimeout);
	}
	@Override
	public Map<String, String> setSessionTimeouts(Connection connection, Duration lockTimeout, Duration statementTimeout)
			throws SQLException {
		Map<String, String> saved = readTimeouts(connection);
		applyTimeouts(connection, lockTimeout, statementTimeout);
		return saved;
	}
	private Map<String, String> readTimeouts(Connection connection) throws SQLException {
		Map<String, String> saved = new LinkedHashMap<>();
		for (String name : List.of("innodb_lock_wait_timeout", "max_execution_time")) {
			saved.put(name, queryString(connection, "SELECT @@SESSION." + name));
		}
		return saved;
	}
	private void applyTimeouts(Connection connection, Duration lockTimeout, Duration statementTimeout) throws SQLException {
		if (lockTimeout != null && (lockTimeout.isNegative() || lockTimeout.compareTo(Duration.ofHours(1)) > 0)) {
			throw new IllegalArgumentException("TiDB lockTimeout must be between zero and 3600 seconds");
		}
		if (statementTimeout != null && statementTimeout.isNegative()) {
			throw new IllegalArgumentException("TiDB statementTimeout must not be negative");
		}
		try (var statement = connection.createStatement()) {
			if (lockTimeout != null) {
				long seconds = Math.max(1, lockTimeout.getSeconds() + (lockTimeout.getNano() == 0 ? 0 : 1));
				statement.execute("SET SESSION innodb_lock_wait_timeout=" + seconds);
			}
			if (statementTimeout != null) {
				statement.execute("SET SESSION max_execution_time=" + Math.max(1, statementTimeout.toMillis()));
			}
		}
	}
	@Override
	public void runEnded(Connection connection) throws SQLException {
		SQLException failure = null;
		Map<String, String> saved = timeouts.remove(connection);
		try { if (saved != null) restoreSessionSettings(connection, saved); }
		catch (SQLException error) { failure = error; }
		try { super.runEnded(connection); }
		catch (SQLException error) { if (failure == null) failure = error; else failure.addSuppressed(error); }
		if (failure != null) throw failure;
	}

	@Override
	public PermissionCheck checkDetachPermissions(Connection connection, TableIdentity parent, String partitionSchema)
			throws SQLException {
		if (partitionSchema != null && !partitionSchema.equals(parent.schemaName())) {
			return new PermissionCheck(PermissionCheck.Result.DENIED, "TiDB partitions belong to their parent database");
		}
		for (String privilege : List.of("ALTER", "DROP")) {
			if (!hasPrivilege(connection, parent.schemaName(), parent.tableName(), privilege)) {
				return new PermissionCheck(PermissionCheck.Result.UNKNOWN,
						"TiDB partition expiry requires ALTER and DROP; grants through roles may not be visible");
			}
		}
		return PermissionCheck.granted();
	}
	@Override
	public PartitionState partitionState(Connection connection, TableIdentity parent, String schema, String name)
			throws SQLException {
		if (schema == null || !schema.equals(parent.schemaName())) return PartitionState.missing();
		return partitionExists(connection, parent, name) ? new PartitionState(0L, PartitionState.Kind.ATTACHED)
				: PartitionState.missing();
	}
	@Override
	public List<String> pendingDetaches(Connection connection, TableIdentity parent) throws SQLException { return List.of(); }
	@Override
	public String validateBeforeExpiry(Connection connection, TableIdentity parent, PartitionPolicy policy,
			PartitionPlan plan, PlannedPartition target) throws SQLException {
		try { requireNoNullKeyRows(connection, parent, target.name()); return null; }
		catch (SQLException failure) { return failure.getMessage(); }
	}

	@Override
	protected boolean requireNoNullKeyRows(Connection connection, TableIdentity parent, String name) throws SQLException {
		if (super.requireNoNullKeyRows(connection, parent, name) && !hasExternalWriteQuiescence()) {
			throw new SQLException("TiDB cannot lock out concurrent NULL partition-key writes before DROP PARTITION. "
					+ "The lowest partition requires a simple NOT NULL key column; use row purge for nullable or expression keys.");
		}
		return false;
	}
	/** Only the explicitly selected externally quiescent implementation opts in. */
	protected boolean hasExternalWriteQuiescence() { return false; }
	@Override
	public void executeExpiry(Connection connection, TableIdentity parent, PartitionExpiry.Action action,
			PlannedPartition expiry, Duration lockTimeout, Duration statementTimeout, List<String> executed) throws SQLException {
		if (action != PartitionExpiry.Action.DROP_PARTITION) throw new SQLException("TiDB expiry supports only DROP_PARTITION");
		if (expiry.sql().isEmpty()) throw new SQLException("No SQL generated for TiDB partition expiry");
		requireNoNullKeyRows(connection, parent, expiry.name());
		for (var sql : expiry.sql()) run(connection, sql, queryTimeoutSeconds(statementTimeout), executed);
	}
	@Override
	public PartitionExpiryResult.Status verifyAutoExpiry(Connection connection, TableIdentity parent,
			PartitionExpiry.Action action, PartitionRunRecorder.DetachTarget target, boolean uncertain) throws SQLException {
		if (action != PartitionExpiry.Action.DROP_PARTITION || partitionExists(connection, parent, target.name())) {
			return PartitionExpiryResult.Status.NEEDS_REVIEW;
		}
		return uncertain ? PartitionExpiryResult.Status.VERIFIED_APPLIED : PartitionExpiryResult.Status.APPLIED;
	}
}
