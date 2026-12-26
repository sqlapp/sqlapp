/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.vertica.partition;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLNonTransientConnectionException;
import java.sql.SQLTransientConnectionException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import dev.sqlapp.data.db.maintenance.DatabaseIdentity;
import dev.sqlapp.data.db.maintenance.RunLockHolders;
import dev.sqlapp.data.db.maintenance.TableIdentity;
import dev.sqlapp.data.db.maintenance.partition.PartitionApplySupport;
import dev.sqlapp.data.db.maintenance.partition.PartitionExpiry;
import dev.sqlapp.data.db.maintenance.partition.PartitionExpiryResult;
import dev.sqlapp.data.db.maintenance.partition.PartitionKey;
import dev.sqlapp.data.db.maintenance.partition.PartitionPlan;
import dev.sqlapp.data.db.maintenance.partition.PartitionPolicy;
import dev.sqlapp.data.db.maintenance.partition.PartitionRunRecorder;
import dev.sqlapp.data.db.maintenance.partition.PlannedPartition;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.SchemaProperties;
import dev.sqlapp.data.schemas.Table;

/**
 * Database operations for applying Vertica 25.1+ partition maintenance
 * ({@code DROP_PARTITION} and {@code MOVE}).
 * <ul>
 * <li>Version gate: requires Vertica 25.1.0 or later.</li>
 * <li>Run lock: cooperative in-JVM lock keyed by {@code database_id} and
 * {@code table_id}.</li>
 * <li>Timeouts: sets both {@code ALTER SESSION SET LockTimeout} (bounds lock
 * waits in {@code MOVE_PARTITIONS_TO_TABLE} for both superusers and
 * non-superusers) and {@code SET SESSION RUNTIMECAP}, restoring both on
 * completion.</li>
 * <li>Return-value inspection: inspects the string returned by
 * {@code DROP_PARTITIONS} / {@code MOVE_PARTITIONS_TO_TABLE} and refuses to
 * mark applied when nothing was dropped or moved.</li>
 * <li>Row counting: measures live rows
 * ({@code ros_row_count - deleted_row_count}) on a single superprojection per
 * table, summing across nodes for segmented projections and taking {@code MAX}
 * across nodes for unsegmented (replicated) projections.</li>
 * </ul>
 */
public class VerticaPartitionApplySupport implements PartitionApplySupport {

	private static final int VERTICA_LOCK_TIMEOUT_CODE = 11692;
	private static final int VERTICA_RUNTIMECAP_EXCEEDS_USER_LIMIT_CODE = 4059;
	private static final String LOCK_TIMEOUT_CLEAR = "__CLEAR__";
	private static final Pattern MOVED_COUNT_PATTERN = Pattern
			.compile("^(\\d+)\\s+distinct\\s+partition\\s+values?\\s+moved\\b", Pattern.CASE_INSENSITIVE);
	private static final Pattern VERSION_PATTERN = Pattern.compile("v?(\\d+)\\.(\\d+)");

	/** Cooperative in-JVM locks: lock key -> owning connection. */
	private static final ConcurrentHashMap<String, Connection> LOCAL_LOCKS = new ConcurrentHashMap<>();

	/** Transaction-scoped lock keys held by each connection. */
	private final Map<Connection, Set<String>> heldLocks = Collections.synchronizedMap(new IdentityHashMap<>());

	/**
	 * Session-scoped lock keys held by each connection (survive transactionEnded).
	 */
	private final Map<Connection, Set<String>> sessionLocks = Collections.synchronizedMap(new IdentityHashMap<>());

	/**
	 * Original session timeout settings captured once per connection before
	 * modification, so {@link #restoreSessionSettings} and {@link #runEnded}
	 * restore exact prior values.
	 */
	private final Map<Connection, Map<String, String>> savedSessionTimeouts = Collections
			.synchronizedMap(new IdentityHashMap<>());

	@Override
	public boolean supportsTransactions() {
		return true;
	}

	@Override
	public String applyProblem(Connection connection) throws SQLException {
		DatabaseMetaData meta = connection.getMetaData();
		int major = meta.getDatabaseMajorVersion();
		int minor = meta.getDatabaseMinorVersion();
		if (major > 0) {
			if (!isSupportedVersion(major, minor)) {
				return "Vertica partition maintenance requires Vertica 25.1.0 or later (found " + major + "." + minor
						+ ")";
			}
			return null;
		}
		try (Statement st = connection.createStatement(); ResultSet rs = st.executeQuery("SELECT version()")) {
			if (rs.next()) {
				String ver = rs.getString(1);
				if (!isSupportedVersionString(ver)) {
					return "Vertica partition maintenance requires Vertica 25.1.0 or later (found " + ver + ")";
				}
			}
		}
		return null;
	}

	static boolean isSupportedVersion(int major, int minor) {
		return major > 25 || (major == 25 && minor >= 1);
	}

	static boolean isSupportedVersionString(String version) {
		if (version == null || version.isBlank()) {
			return false;
		}
		Matcher m = VERSION_PATTERN.matcher(version);
		if (!m.find()) {
			return false;
		}
		int major = Integer.parseInt(m.group(1));
		int minor = Integer.parseInt(m.group(2));
		return isSupportedVersion(major, minor);
	}

	@Override
	public DatabaseIdentity identify(Connection connection) {
		try (Statement st = connection.createStatement();
				ResultSet rs = st.executeQuery("SELECT database_id, database_name FROM v_catalog.databases")) {
			if (rs.next()) {
				String dbId = rs.getString(1);
				String dbName = rs.getString(2);
				if (dbId != null && !dbId.isBlank() && dbName != null && !dbName.isBlank()) {
					return new DatabaseIdentity("vertica:" + dbId, dbName, dbName);
				}
			}
		} catch (SQLException e) {
			return DatabaseIdentity.UNKNOWN;
		}
		return DatabaseIdentity.UNKNOWN;
	}

	@Override
	public TableIdentity resolveTable(Connection connection, String schemaName, String tableName) throws SQLException {
		if (schemaName == null || tableName == null) {
			return null;
		}
		try (PreparedStatement ps = connection
				.prepareStatement("SELECT table_id, table_schema, table_name FROM v_catalog.tables"
						+ " WHERE table_schema = ? AND table_name = ? AND NOT is_temp_table")) {
			ps.setString(1, schemaName);
			ps.setString(2, tableName);
			try (ResultSet rs = ps.executeQuery()) {
				if (!rs.next()) {
					return null;
				}
				long tableId = rs.getLong(1);
				return new TableIdentity(tableId, rs.getString(2), rs.getString(3), String.valueOf(tableId));
			}
		}
	}

	@Override
	public PartitionKey resolveKey(Connection connection, String schemaName, String tableName) throws SQLException {
		String partitionExpr;
		String groupExpr;
		try (PreparedStatement ps = connection
				.prepareStatement("SELECT partition_expression, partition_group_expression FROM v_catalog.tables"
						+ " WHERE table_schema = ? AND table_name = ? AND NOT is_temp_table")) {
			ps.setString(1, schemaName);
			ps.setString(2, tableName);
			try (ResultSet rs = ps.executeQuery()) {
				if (!rs.next()) {
					throw new PartitionKey.UnsupportedKeyException("Table not found: " + schemaName + "." + tableName);
				}
				partitionExpr = rs.getString(1);
				groupExpr = rs.getString(2);
			}
		}
		Table table = new Table(tableName);
		table.setSchemaName(schemaName);
		table.getSpecifics().put("PARTITION_EXPRESSION", partitionExpr);
		if (groupExpr != null) {
			table.getSpecifics().put("PARTITION_GROUP_EXPRESSION", groupExpr);
		}
		try (PreparedStatement ps = connection.prepareStatement(
				"SELECT column_name, data_type FROM v_catalog.columns WHERE table_schema = ? AND table_name = ? ORDER BY ordinal_position")) {
			ps.setString(1, schemaName);
			ps.setString(2, tableName);
			try (ResultSet rs = ps.executeQuery()) {
				while (rs.next()) {
					Column col = new Column(rs.getString(1));
					SchemaProperties.DATA_TYPE_NAME.setValue(col, rs.getString(2));
					table.getColumns().add(col);
				}
			}
		}
		return VerticaPartitionKeys.recognize(table).key();
	}

	@Override
	public void setTimeouts(Connection connection, Duration lockTimeout, Duration statementTimeout)
			throws SQLException {
		applySessionTimeouts(connection, lockTimeout, statementTimeout);
	}

	@Override
	public Map<String, String> setSessionTimeouts(Connection connection, Duration lockTimeout,
			Duration statementTimeout) throws SQLException {
		return applySessionTimeouts(connection, lockTimeout, statementTimeout);
	}

	private Map<String, String> applySessionTimeouts(Connection connection, Duration lockTimeout,
			Duration statementTimeout) throws SQLException {
		Map<String, String> saved = savedSessionTimeouts.get(connection);
		if (saved == null) {
			saved = readSessionTimeouts(connection);
			savedSessionTimeouts.put(connection, saved);
		}
		long lockSec = Math.max(1L, (lockTimeout.toMillis() + 999L) / 1000L);
		long execSec = Math.max(1L, (statementTimeout.toMillis() + 999L) / 1000L);
		try (Statement st = connection.createStatement()) {
			st.execute("ALTER SESSION SET LockTimeout = " + lockSec);
			try {
				st.execute("SET SESSION RUNTIMECAP '" + execSec + " seconds'");
			} catch (SQLException e) {
				// Error 4059: requested RUNTIMECAP exceeds the user's own configured ceiling,
				// which is already stricter than statementTimeout — keep the stricter cap.
				if (e.getErrorCode() != VERTICA_RUNTIMECAP_EXCEEDS_USER_LIMIT_CODE) {
					throw e;
				}
			}
		}
		return saved;
	}

	private static Map<String, String> readSessionTimeouts(Connection connection) throws SQLException {
		String lockTimeoutSetting = LOCK_TIMEOUT_CLEAR;
		try (Statement st = connection.createStatement();
				ResultSet rs = st
						.executeQuery("SELECT current_value, current_level FROM v_monitor.configuration_parameters"
								+ " WHERE parameter_name = 'LockTimeout'")) {
			if (rs.next()) {
				String value = rs.getString(1);
				String level = rs.getString(2);
				if ("SESSION".equalsIgnoreCase(level) && value != null && !value.isBlank()) {
					lockTimeoutSetting = value.trim();
				}
			}
		}
		String runtimeCapSetting = "UNLIMITED";
		try (Statement st = connection.createStatement(); ResultSet rs = st.executeQuery("SHOW RUNTIMECAP")) {
			if (rs.next()) {
				String setting = rs.getString(2);
				if (setting != null && !setting.isBlank()) {
					runtimeCapSetting = setting.trim();
				}
			}
		}
		return Map.of("LockTimeout", lockTimeoutSetting, "RUNTIMECAP", runtimeCapSetting);
	}

	@Override
	public boolean restoreSessionSettings(Connection connection, Map<String, String> settings) {
		Map<String, String> toRestore = (settings != null && !settings.isEmpty()) ? settings
				: savedSessionTimeouts.get(connection);
		if (toRestore == null || toRestore.isEmpty()) {
			return true;
		}
		boolean ok = restoreTimeouts(connection, toRestore);
		if (ok) {
			savedSessionTimeouts.remove(connection);
		}
		return ok;
	}

	private static boolean restoreTimeouts(Connection connection, Map<String, String> settings) {
		try (Statement st = connection.createStatement()) {
			String lockVal = settings.get("LockTimeout");
			if (lockVal == null || LOCK_TIMEOUT_CLEAR.equals(lockVal)) {
				st.execute("ALTER SESSION CLEAR PARAMETER LockTimeout");
			} else {
				st.execute("ALTER SESSION SET LockTimeout = " + Long.parseLong(lockVal.trim()));
			}
			String capVal = settings.get("RUNTIMECAP");
			if (capVal == null || capVal.isBlank() || "UNLIMITED".equalsIgnoreCase(capVal)
					|| "NONE".equalsIgnoreCase(capVal)) {
				st.execute("SET SESSION RUNTIMECAP NONE");
			} else {
				st.execute("SET SESSION RUNTIMECAP '" + capVal.replace("'", "''") + "'");
			}
			return true;
		} catch (SQLException | NumberFormatException e) {
			return false;
		}
	}

	@Override
	public boolean tryLock(Connection connection, TableIdentity parent) {
		return acquireLocalLock(connection, lockKey(connection, parent), false);
	}

	@Override
	public boolean lock(Connection connection, TableIdentity parent, Duration wait) {
		String key = lockKey(connection, parent);
		long deadline = System.nanoTime() + Math.max(0L, wait.toNanos());
		while (true) {
			if (acquireLocalLock(connection, key, false)) {
				return true;
			}
			if (System.nanoTime() >= deadline) {
				return false;
			}
			try {
				Thread.sleep(25L);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				return false;
			}
		}
	}

	@Override
	public boolean tryLockSession(Connection connection, TableIdentity parent) {
		return acquireLocalLock(connection, lockKey(connection, parent), true);
	}

	@Override
	public boolean unlockSession(Connection connection, TableIdentity parent) {
		String key = lockKey(connection, parent);
		boolean removed = LOCAL_LOCKS.remove(key, connection);
		Set<String> held = sessionLocks.get(connection);
		if (held != null) {
			synchronized (held) {
				held.remove(key);
			}
		}
		return removed;
	}

	@Override
	public void transactionEnded(Connection connection) {
		releaseLocks(connection, heldLocks);
	}

	@Override
	public void runEnded(Connection connection) {
		releaseLocks(connection, heldLocks);
		releaseLocks(connection, sessionLocks);
		Map<String, String> saved = savedSessionTimeouts.remove(connection);
		if (saved != null && !isClosed(connection)) {
			restoreTimeouts(connection, saved);
		}
	}

	private String lockKey(Connection connection, TableIdentity parent) {
		DatabaseIdentity id = identify(connection);
		String db = id.systemIdentifier() != null ? id.systemIdentifier() : "vertica";
		String tableId = parent.uid() != null ? parent.uid() : String.valueOf(parent.id());
		return db + "|" + tableId;
	}

	private boolean acquireLocalLock(Connection connection, String key, boolean session) {
		while (true) {
			Connection owner = LOCAL_LOCKS.putIfAbsent(key, connection);
			if (owner == null || owner == connection) {
				Map<Connection, Set<String>> target = session ? sessionLocks : heldLocks;
				Set<String> held = target.computeIfAbsent(connection,
						c -> Collections.synchronizedSet(new LinkedHashSet<>()));
				held.add(key);
				return true;
			}
			// the owner may be running a statement: do not wait for it
			if (RunLockHolders.isClosed(owner)) {
				LOCAL_LOCKS.remove(key, owner);
				continue;
			}
			return false;
		}
	}

	private void releaseLocks(Connection connection, Map<Connection, Set<String>> lockMap) {
		Set<String> held = lockMap.remove(connection);
		if (held == null) {
			return;
		}
		synchronized (held) {
			for (String key : held) {
				LOCAL_LOCKS.remove(key, connection);
			}
		}
	}

	private static boolean isClosed(Connection connection) {
		try {
			return connection.isClosed();
		} catch (SQLException | RuntimeException e) {
			return true;
		}
	}

	@Override
	public PermissionCheck checkPermissions(Connection connection, TableIdentity parent, String partitionSchemaName) {
		return PermissionCheck.granted();
	}

	@Override
	public PermissionCheck checkDetachPermissions(Connection connection, TableIdentity parent,
			String partitionSchemaName) throws SQLException {
		return checkDropPermissions(connection, parent);
	}

	@Override
	public PermissionCheck checkExpiryPermissions(Connection connection, TableIdentity parent, PartitionPolicy policy,
			String partitionSchemaName) throws SQLException {
		if (policy == null || policy.expiry() == null || policy.expiry().action() != PartitionExpiry.Action.MOVE) {
			return checkDropPermissions(connection, parent);
		}
		String[] dstParts = PartitionExpiry.splitTargetTable(parent.schemaName(), policy.expiry().targetTable());
		String srcSchema = parent.schemaName();
		String srcTable = parent.tableName();
		String dstSchema = dstParts[0];
		String dstTable = dstParts[1];
		try {
			// HAS_TABLE_PRIVILEGE evaluates both schema USAGE (including grants via roles
			// and PUBLIC) and the table privilege, throwing 42501/42V01 when schema USAGE
			// or table access is missing.
			boolean srcSelect = hasTablePrivilege(connection, srcSchema, srcTable, "SELECT");
			boolean srcTruncate = hasTablePrivilege(connection, srcSchema, srcTable, "TRUNCATE");
			boolean dstInsert = hasTablePrivilege(connection, dstSchema, dstTable, "INSERT");
			if (srcSelect && srcTruncate && dstInsert) {
				return PermissionCheck.granted();
			}
			List<String> missing = new ArrayList<>();
			if (!srcSelect) {
				missing.add("SELECT (and schema USAGE) on " + srcSchema + "." + srcTable);
			}
			if (!srcTruncate) {
				missing.add("TRUNCATE (and schema USAGE) on " + srcSchema + "." + srcTable);
			}
			if (!dstInsert) {
				missing.add("INSERT (and schema USAGE) on " + dstSchema + "." + dstTable);
			}
			return new PermissionCheck(PermissionCheck.Result.DENIED,
					"Current Vertica user lacks required MOVE privileges: " + String.join(", ", missing));
		} catch (SQLException e) {
			return new PermissionCheck(PermissionCheck.Result.UNKNOWN,
					"Could not inspect Vertica privileges: " + e.getMessage());
		}
	}

	private PermissionCheck checkDropPermissions(Connection connection, TableIdentity parent) {
		try {
			if (hasTablePrivilege(connection, parent.schemaName(), parent.tableName(), "TRUNCATE")) {
				return PermissionCheck.granted();
			}
			return new PermissionCheck(PermissionCheck.Result.DENIED,
					"Current Vertica user lacks required DROP_PARTITION privilege: TRUNCATE (and schema USAGE) on "
							+ parent.schemaName() + "." + parent.tableName());
		} catch (SQLException e) {
			return new PermissionCheck(PermissionCheck.Result.UNKNOWN,
					"Could not inspect Vertica privileges: " + e.getMessage());
		}
	}

	private static boolean hasTablePrivilege(Connection connection, String schemaName, String tableName,
			String privilege) throws SQLException {
		try (PreparedStatement ps = connection.prepareStatement("SELECT HAS_TABLE_PRIVILEGE(?, ?)")) {
			ps.setString(1, VerticaPartitionDdlFactory.quotedTableName(schemaName, tableName));
			ps.setString(2, privilege);
			try (ResultSet rs = ps.executeQuery()) {
				return rs.next() && rs.getBoolean(1);
			}
		} catch (SQLException e) {
			String sqlState = e.getSQLState();
			String msg = e.getMessage();
			String lower = msg == null ? "" : msg.toLowerCase(Locale.ROOT);
			if ("42501".equals(sqlState) || "42V01".equals(sqlState) || "42P01".equals(sqlState)
					|| lower.contains("permission denied") || lower.contains("does not exist")) {
				return false;
			}
			throw e;
		}
	}

	@Override
	public Instant currentTime(Connection connection) throws SQLException {
		try (Statement st = connection.createStatement(); ResultSet rs = st.executeQuery("SELECT CURRENT_TIMESTAMP")) {
			if (!rs.next()) {
				throw new SQLException("Could not read Vertica CURRENT_TIMESTAMP");
			}
			Timestamp ts = rs.getTimestamp(1);
			if (ts == null) {
				throw new SQLException("Vertica CURRENT_TIMESTAMP returned null");
			}
			return ts.toInstant();
		}
	}

	@Override
	public PartitionState partitionState(Connection connection, TableIdentity parent, String schemaName,
			String partitionKey) throws SQLException {
		PartitionMetrics metrics = queryPartitionMetrics(connection, parent.id(), partitionKey);
		if (metrics.rosCount() > 0L) {
			return new PartitionState(0L, PartitionState.Kind.ATTACHED);
		}
		return PartitionState.missing();
	}

	@Override
	public String validateBeforeExpiry(Connection connection, TableIdentity parent, PartitionPolicy policy,
			PartitionPlan plan, PlannedPartition target) throws SQLException {
		if (policy.expiry() != null && policy.expiry().action() == PartitionExpiry.Action.MOVE) {
			String[] dstParts = PartitionExpiry.splitTargetTable(parent.schemaName(), policy.expiry().targetTable());
			TableIdentity dst = resolveTable(connection, dstParts[0], dstParts[1]);
			if (dst == null || dst.uid() == null) {
				return "MOVE target table " + dstParts[0] + "." + dstParts[1]
						+ " no longer exists (refusing to let Vertica auto-create it)";
			}
			if (dst.uid().equals(parent.uid())) {
				return "MOVE target table has the same table_id as the source table";
			}
		}
		return null;
	}

	@Override
	public String capturePartitionSnapshot(Connection connection, TableIdentity parent, PartitionPolicy policy,
			String schemaName, String partitionKey) throws SQLException {
		PartitionMetrics src = queryPartitionMetrics(connection, parent.id(), partitionKey);
		if (src.rosCount() == 0L) {
			return null;
		}
		if (policy == null || policy.expiry() == null || policy.expiry().action() != PartitionExpiry.Action.MOVE) {
			return "maxRosId=" + src.maxRosId() + ";srcRows=" + src.liveRows() + ";rosCount=" + src.rosCount();
		}
		String[] dstParts = PartitionExpiry.splitTargetTable(parent.schemaName(), policy.expiry().targetTable());
		TableIdentity dst = resolveTable(connection, dstParts[0], dstParts[1]);
		if (dst == null || dst.uid() == null) {
			return null;
		}
		PartitionMetrics dstMetrics = queryPartitionMetrics(connection, dst.id(), partitionKey);
		return "maxRosId=" + src.maxRosId() + ";srcRows=" + src.liveRows() + ";rosCount=" + src.rosCount() + ";dstId="
				+ dst.uid() + ";dstSchema=" + dstParts[0] + ";dstTable=" + dstParts[1] + ";dstMaxRosId="
				+ dstMetrics.maxRosId() + ";dstRows=" + dstMetrics.liveRows();
	}

	@Override
	public String capturePartitionSnapshot(Connection connection, TableIdentity parent, String schemaName,
			String partitionKey) throws SQLException {
		PartitionMetrics src = queryPartitionMetrics(connection, parent.id(), partitionKey);
		if (src.rosCount() == 0L) {
			return null;
		}
		return "maxRosId=" + src.maxRosId() + ";srcRows=" + src.liveRows() + ";rosCount=" + src.rosCount();
	}

	@Override
	public void executeExpiry(Connection connection, TableIdentity parent, PartitionExpiry.Action action,
			PlannedPartition expiry, Duration lockTimeout, Duration statementTimeout, List<String> executed)
			throws SQLException {
		for (SqlOperation op : expiry.sql()) {
			String sql = op.getSqlText();
			String resultText = null;
			try (Statement st = connection.createStatement(); ResultSet rs = st.executeQuery(sql)) {
				if (rs.next()) {
					resultText = rs.getString(1);
				}
			}
			executed.add(sql);
			if (action == PartitionExpiry.Action.MOVE) {
				if (parseMovedPartitionCount(resultText) < 1) {
					throw new SQLException("Vertica MOVE_PARTITIONS_TO_TABLE did not move any partition: "
							+ String.valueOf(resultText), "22000");
				}
			} else {
				if (!isDropSuccess(resultText)) {
					throw new SQLException(
							"Vertica DROP_PARTITIONS did not drop the partition: " + String.valueOf(resultText),
							"22000");
				}
			}
		}
	}

	static boolean isDropSuccess(String resultText) {
		return resultText != null && "Partition dropped".equalsIgnoreCase(resultText.trim());
	}

	static int parseMovedPartitionCount(String resultText) {
		if (resultText == null || resultText.isBlank()) {
			return 0;
		}
		Matcher m = MOVED_COUNT_PATTERN.matcher(resultText.trim());
		if (!m.find()) {
			return 0;
		}
		try {
			return Integer.parseInt(m.group(1));
		} catch (NumberFormatException e) {
			return 0;
		}
	}

	@Override
	public PartitionExpiryResult.Status verifyAutoExpiry(Connection connection, TableIdentity parent,
			PartitionExpiry.Action action, PartitionRunRecorder.DetachTarget target, boolean afterUncertainError)
			throws SQLException {
		if (!afterUncertainError) {
			// Server returned an explicit success string ("Partition dropped" or
			// "N distinct partition values moved"). For DROP_PARTITION, that return
			// string is authoritative even if late-arriving rows or mergeout create
			// new ROS containers immediately after.
			if (action != PartitionExpiry.Action.MOVE) {
				return PartitionExpiryResult.Status.APPLIED;
			}
			return verifyMoveArrival(connection, target, false) ? PartitionExpiryResult.Status.APPLIED
					: PartitionExpiryResult.Status.NEEDS_REVIEW;
		}
		// After an uncertain error / disconnect, never trust ros_id progression
		// (Tuple Mover mergeout assigns new ros_ids to existing rows). Only treat
		// the source partition as removed when it is completely absent.
		PartitionMetrics currentSrc = queryPartitionMetrics(connection, parent.id(), target.name());
		if (currentSrc.rosCount() > 0L) {
			return PartitionExpiryResult.Status.NEEDS_REVIEW;
		}
		if (action != PartitionExpiry.Action.MOVE) {
			return PartitionExpiryResult.Status.VERIFIED_APPLIED;
		}
		return verifyMoveArrival(connection, target, true) ? PartitionExpiryResult.Status.VERIFIED_APPLIED
				: PartitionExpiryResult.Status.NEEDS_REVIEW;
	}

	private boolean verifyMoveArrival(Connection connection, PartitionRunRecorder.DetachTarget target,
			boolean requireRowIncrease) throws SQLException {
		String dstId = parseStringField(target.snapshot(), "dstId");
		String dstSchema = parseStringField(target.snapshot(), "dstSchema");
		String dstTable = parseStringField(target.snapshot(), "dstTable");
		Long preSrcRows = parseLongField(target.snapshot(), "srcRows");
		Long preDstMaxRosId = parseLongField(target.snapshot(), "dstMaxRosId");
		Long preDstRows = parseLongField(target.snapshot(), "dstRows");
		if (dstId == null || dstSchema == null || dstTable == null || preSrcRows == null || preDstMaxRosId == null
				|| preDstRows == null) {
			return false;
		}
		TableIdentity currentDst = resolveTable(connection, dstSchema, dstTable);
		if (currentDst == null || !dstId.equals(currentDst.uid())) {
			return false;
		}
		PartitionMetrics currentDstMetrics = queryPartitionMetrics(connection, currentDst.id(), target.name());
		return currentDstMetrics.rosCount() > 0L && currentDstMetrics.maxRosId() > preDstMaxRosId
				&& (!requireRowIncrease || currentDstMetrics.liveRows() >= preDstRows + preSrcRows);
	}

	private record PartitionMetrics(long liveRows, long minRosId, long maxRosId, long rosCount) {
		static final PartitionMetrics EMPTY = new PartitionMetrics(0L, 0L, 0L, 0L);
	}

	/**
	 * Measures live rows ({@code ros_row_count - deleted_row_count}) and ROS ID
	 * range for one partition on a single superprojection of {@code anchorTableId}.
	 * For segmented projections, sums live rows across all nodes; for unsegmented
	 * (replicated) projections, takes {@code MAX} of per-node sums.
	 */
	private static PartitionMetrics queryPartitionMetrics(Connection connection, long anchorTableId,
			String partitionKey) throws SQLException {
		long projectionId;
		boolean segmented;
		try (PreparedStatement ps = connection
				.prepareStatement("SELECT projection_id, is_segmented FROM v_catalog.projections"
						+ " WHERE anchor_table_id = ? AND is_super_projection = true"
						+ " ORDER BY projection_id LIMIT 1")) {
			ps.setLong(1, anchorTableId);
			try (ResultSet rs = ps.executeQuery()) {
				if (!rs.next()) {
					return PartitionMetrics.EMPTY;
				}
				projectionId = rs.getLong(1);
				segmented = rs.getBoolean(2);
			}
		}
		String aggExpr = segmented ? "COALESCE(SUM(node_live_rows), 0)" : "COALESCE(MAX(node_live_rows), 0)";
		String sql = "SELECT " + aggExpr + ", COALESCE(MIN(min_ros), 0), COALESCE(MAX(max_ros), 0),"
				+ " COALESCE(SUM(cnt), 0)" + " FROM (" + "   SELECT node_name,"
				+ "     SUM(ros_row_count - deleted_row_count) AS node_live_rows," + "     MIN(ros_id) AS min_ros,"
				+ "     MAX(ros_id) AS max_ros," + "     COUNT(*) AS cnt" + "   FROM v_monitor.partitions"
				+ "   WHERE projection_id = ? AND partition_key = ?" + "   GROUP BY node_name" + " ) per_node";
		try (PreparedStatement ps = connection.prepareStatement(sql)) {
			ps.setLong(1, projectionId);
			ps.setString(2, partitionKey);
			try (ResultSet rs = ps.executeQuery()) {
				if (!rs.next() || rs.getLong(4) == 0L) {
					return PartitionMetrics.EMPTY;
				}
				return new PartitionMetrics(rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getLong(4));
			}
		}
	}

	private static Long parseLongField(String snapshot, String key) {
		String val = parseStringField(snapshot, key);
		if (val == null) {
			return null;
		}
		try {
			return Long.parseLong(val);
		} catch (NumberFormatException e) {
			return null;
		}
	}

	private static String parseStringField(String snapshot, String key) {
		if (snapshot == null || snapshot.isBlank()) {
			return null;
		}
		String prefix = key + "=";
		for (String part : snapshot.split(";")) {
			if (part.startsWith(prefix)) {
				return part.substring(prefix.length());
			}
		}
		return null;
	}

	@Override
	public FailureKind classify(SQLException e) {
		if (e == null) {
			return FailureKind.OTHER;
		}
		String sqlState = e.getSQLState();
		String msg = e.getMessage();
		String lowerMsg = msg == null ? "" : msg.toLowerCase(Locale.ROOT);
		if (e.getErrorCode() == VERTICA_LOCK_TIMEOUT_CODE || "55V03".equals(sqlState)
				|| (lowerMsg.contains("lock") && lowerMsg.contains("timeout"))) {
			return FailureKind.LOCK_TIMEOUT;
		}
		if ("57014".equals(sqlState) || lowerMsg.contains("runtimecap")
				|| (lowerMsg.contains("runtime") && lowerMsg.contains("exceeded"))) {
			return FailureKind.STATEMENT_TIMEOUT;
		}
		if (e instanceof SQLNonTransientConnectionException || e instanceof SQLTransientConnectionException) {
			return FailureKind.CONNECTION;
		}
		if (sqlState != null && sqlState.startsWith("08")) {
			return FailureKind.CONNECTION;
		}
		if (lowerMsg.contains("connection refused") || lowerMsg.contains("connection reset")
				|| lowerMsg.contains("broken pipe") || lowerMsg.contains("closed") || lowerMsg.contains("eof")) {
			return FailureKind.CONNECTION;
		}
		if (e.getErrorCode() > 0 || sqlState != null) {
			return FailureKind.DDL_ERROR;
		}
		return FailureKind.OTHER;
	}
}
