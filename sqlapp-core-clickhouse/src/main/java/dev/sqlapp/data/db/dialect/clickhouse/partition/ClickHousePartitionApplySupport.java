/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.clickhouse.partition;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLNonTransientConnectionException;
import java.sql.SQLTransientConnectionException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import dev.sqlapp.data.db.maintenance.DatabaseIdentity;
import dev.sqlapp.data.db.maintenance.RunLockHolders;
import dev.sqlapp.data.db.maintenance.TableIdentity;
import dev.sqlapp.data.db.maintenance.partition.PartitionApplySupport;
import dev.sqlapp.data.db.maintenance.partition.PartitionBoundValue;
import dev.sqlapp.data.db.maintenance.partition.PartitionExpiry;
import dev.sqlapp.data.db.maintenance.partition.PartitionExpiryResult;
import dev.sqlapp.data.db.maintenance.partition.PartitionKey;
import dev.sqlapp.data.db.maintenance.partition.PartitionPlan;
import dev.sqlapp.data.db.maintenance.partition.PartitionPolicy;
import dev.sqlapp.data.db.maintenance.partition.PartitionRunRecorder;
import dev.sqlapp.data.db.maintenance.partition.PlannedPartition;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;

/**
 * Database operations for applying ClickHouse partition maintenance (Phase 1:
 * {@code DROP_PARTITION}).
 * <ul>
 * <li>Non-transactional: ClickHouse HTTP JDBC throws on
 * {@code setAutoCommit(false)}, {@code commit()}, and {@code rollback()}.</li>
 * <li>Run lock: cooperative in-JVM lock keyed by database identity and table
 * UUID (same pattern as SAP HANA / Informix).</li>
 * <li>Timeouts: passed per DDL statement via
 * {@code SETTINGS max_execution_time = <sec>, lock_acquire_timeout = <sec>}.</li>
 * <li>Pre-drop safety guard: verifies {@code system.parts} {@code max_date} /
 * {@code max_time} is populated (not 1970-01-01 / epoch 0) and strictly below
 * the retention boundary.</li>
 * <li>Post-drop verification: captures {@code max(max_block_number)} before
 * DDL; absent or strictly newer {@code min_block_number > pre.max_block_number}
 * confirms removal, otherwise returns {@code NEEDS_REVIEW}.</li>
 * </ul>
 */
public class ClickHousePartitionApplySupport implements PartitionApplySupport {

	private static final int CH_TIMEOUT_EXCEEDED = 159;
	private static final int CH_SIZE_EXCEEDS_MAX_DROP = 359;
	private static final LocalDate EPOCH_DATE = LocalDate.of(1970, 1, 1);

	/** Cooperative in-JVM locks: lock key -> owning connection. */
	private static final ConcurrentHashMap<String, Connection> LOCAL_LOCKS = new ConcurrentHashMap<>();

	/** Transaction-scoped lock keys held by each connection. */
	private final Map<Connection, Set<String>> heldLocks = Collections.synchronizedMap(new IdentityHashMap<>());

	/**
	 * Session-scoped lock keys held by each connection (survive transactionEnded).
	 */
	private final Map<Connection, Set<String>> sessionLocks = Collections.synchronizedMap(new IdentityHashMap<>());

	@Override
	public boolean supportsTransactions() {
		return false;
	}

	@Override
	public DatabaseIdentity identify(Connection connection) {
		try (Statement st = connection.createStatement();
				ResultSet rs = st.executeQuery("SELECT toString(serverUUID()), currentDatabase()")) {
			if (rs.next()) {
				String serverUuid = rs.getString(1);
				String db = rs.getString(2);
				if (serverUuid != null && !serverUuid.isBlank() && db != null && !db.isBlank()) {
					return new DatabaseIdentity("clickhouse:" + serverUuid, db, db);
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
				.prepareStatement("SELECT toString(uuid), database, name FROM system.tables"
						+ " WHERE database = ? AND name = ? AND is_temporary = 0")) {
			ps.setString(1, schemaName);
			ps.setString(2, tableName);
			try (ResultSet rs = ps.executeQuery()) {
				if (!rs.next()) {
					return null;
				}
				String uuid = rs.getString(1);
				if (uuid == null || uuid.isBlank() || ClickHousePartitionInspector.ZERO_UUID.equals(uuid)) {
					return null;
				}
				return new TableIdentity(0L, rs.getString(2), rs.getString(3), uuid);
			}
		}
	}

	@Override
	public PartitionKey resolveKey(Connection connection, String schemaName, String tableName) throws SQLException {
		String serverTimeZone;
		try (Statement st = connection.createStatement(); ResultSet rs = st.executeQuery("SELECT serverTimeZone()")) {
			serverTimeZone = rs.next() ? rs.getString(1) : null;
		}
		String partitionKey;
		try (PreparedStatement ps = connection.prepareStatement(
				"SELECT partition_key FROM system.tables WHERE database = ? AND name = ? AND is_temporary = 0")) {
			ps.setString(1, schemaName);
			ps.setString(2, tableName);
			try (ResultSet rs = ps.executeQuery()) {
				if (!rs.next()) {
					throw new PartitionKey.UnsupportedKeyException("Table not found: " + schemaName + "." + tableName);
				}
				partitionKey = rs.getString(1);
			}
		}
		Table table = new Table(tableName);
		table.setSchemaName(schemaName);
		table.getSpecifics().put("clickhouse.partition_key", partitionKey);
		try (PreparedStatement ps = connection
				.prepareStatement("SELECT name, type FROM system.columns WHERE database = ? AND table = ?")) {
			ps.setString(1, schemaName);
			ps.setString(2, tableName);
			try (ResultSet rs = ps.executeQuery()) {
				while (rs.next()) {
					Column col = new Column(rs.getString(1));
					dev.sqlapp.data.schemas.SchemaProperties.DATA_TYPE_NAME.setValue(col, rs.getString(2));
					table.getColumns().add(col);
				}
			}
		}
		return ClickHousePartitionKeys.recognize(table, serverTimeZone).key();
	}

	@Override
	public void setTimeouts(Connection connection, Duration lockTimeout, Duration statementTimeout) {
		// ClickHouse HTTP JDBC is stateless per statement; timeouts are appended via
		// SETTINGS.
	}

	@Override
	public Map<String, String> setSessionTimeouts(Connection connection, Duration lockTimeout,
			Duration statementTimeout) {
		return Map.of();
	}

	@Override
	public boolean restoreSessionSettings(Connection connection, Map<String, String> settings) {
		return true;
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
	}

	private String lockKey(Connection connection, TableIdentity parent) {
		DatabaseIdentity id = identify(connection);
		String server = id.systemIdentifier() != null ? id.systemIdentifier() : "clickhouse";
		String tableId = parent.uid() != null ? parent.uid() : (parent.schemaName() + "." + parent.tableName());
		return server + "|" + tableId;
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
			if (isClosed(owner)) {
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

	/**
	 * @see RunLockHolders#isClosed(Connection)
	 */
	private static boolean isClosed(Connection connection) {
		return RunLockHolders.isClosed(connection);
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
		String[] dstParts = ClickHouseMoveCompatibility.splitTargetTable(parent.schemaName(),
				policy.expiry().targetTable());
		String srcDb = parent.schemaName();
		String srcTbl = parent.tableName();
		String dstDb = dstParts[0];
		String dstTbl = dstParts[1];
		List<List<String>> grants;
		try {
			grants = collectEffectiveGrants(connection);
		} catch (SQLException e) {
			return new PermissionCheck(PermissionCheck.Result.UNKNOWN,
					"Could not inspect ClickHouse grants: " + e.getMessage());
		}
		boolean srcSelect = grantsHavePrivilege(grants, srcDb, srcTbl, SELECT_PRIVS);
		boolean srcAlterDelete = grantsHavePrivilege(grants, srcDb, srcTbl, ALTER_DELETE_PRIVS);
		boolean dstInsert = grantsHavePrivilege(grants, dstDb, dstTbl, INSERT_PRIVS);
		if (srcSelect && srcAlterDelete && dstInsert) {
			return PermissionCheck.granted();
		}
		List<String> missing = new java.util.ArrayList<>();
		if (!srcSelect) {
			missing.add("SELECT on " + srcDb + "." + srcTbl);
		}
		if (!srcAlterDelete) {
			missing.add("ALTER DELETE on " + srcDb + "." + srcTbl);
		}
		if (!dstInsert) {
			missing.add("INSERT on " + dstDb + "." + dstTbl);
		}
		return new PermissionCheck(PermissionCheck.Result.DENIED,
				"Current ClickHouse user (and enabled roles) lacks required MOVE privileges: "
						+ String.join(", ", missing));
	}

	private PermissionCheck checkDropPermissions(Connection connection, TableIdentity parent) {
		String targetDb = parent.schemaName();
		String targetTable = parent.tableName();
		try {
			List<List<String>> grants = collectEffectiveGrants(connection);
			if (grantsHavePrivilege(grants, targetDb, targetTable, ALTER_DELETE_PRIVS)) {
				return PermissionCheck.granted();
			}
		} catch (SQLException e) {
			return new PermissionCheck(PermissionCheck.Result.UNKNOWN,
					"Could not inspect ClickHouse grants: " + e.getMessage());
		}
		return new PermissionCheck(PermissionCheck.Result.DENIED,
				"Current ClickHouse user (and enabled roles) lacks ALTER DELETE privilege on " + targetDb + "."
						+ targetTable);
	}

	private static final Set<String> ALTER_DELETE_PRIVS = Set.of("ALL", "ALL PRIVILEGES", "ALTER", "ALTER TABLE",
			"ALTER DELETE");
	private static final Set<String> SELECT_PRIVS = Set.of("ALL", "ALL PRIVILEGES", "SELECT");
	private static final Set<String> INSERT_PRIVS = Set.of("ALL", "ALL PRIVILEGES", "INSERT");

	/**
	 * @return the {@code SHOW GRANTS} lines of the user, then those of each enabled
	 *         role, one list each: a partial {@code REVOKE} of the user does not
	 *         take away what a role grants
	 */
	private static List<List<String>> collectEffectiveGrants(Connection connection) throws SQLException {
		List<List<String>> grants = new java.util.ArrayList<>();
		try (Statement st = connection.createStatement()) {
			List<String> own = new java.util.ArrayList<>();
			readGrants(st, "SHOW GRANTS", own);
			grants.add(own);
			List<String> roles = new java.util.ArrayList<>();
			try (ResultSet rs = st.executeQuery("SELECT arrayJoin(enabledRoles())")) {
				while (rs.next()) {
					String role = rs.getString(1);
					if (role != null && !role.isBlank()) {
						roles.add(role);
					}
				}
			}
			for (String role : roles) {
				String quotedRole = "`" + role.replace("`", "``") + "`";
				List<String> ofRole = new java.util.ArrayList<>();
				readGrants(st, "SHOW GRANTS FOR " + quotedRole, ofRole);
				grants.add(ofRole);
			}
		}
		return grants;
	}

	private static void readGrants(Statement st, String sql, List<String> out) throws SQLException {
		try (ResultSet rs = st.executeQuery(sql)) {
			while (rs.next()) {
				String line = rs.getString(1);
				if (line != null && !line.isBlank()) {
					out.add(line);
				}
			}
		}
	}

	private static boolean grantsHavePrivilege(List<List<String>> sources, String targetDb, String targetTable,
			Set<String> allowedPrivs) {
		for (List<String> lines : sources) {
			if (sourceHasPrivilege(lines, targetDb, targetTable, allowedPrivs)) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Whether the {@code SHOW GRANTS} lines of one user or role give the privilege
	 * on the table: a {@code GRANT} matches, and no partial {@code REVOKE} of the
	 * privilege, or of a privilege that contains it, covers the table.
	 */
	static boolean sourceHasPrivilege(List<String> lines, String targetDb, String targetTable,
			Set<String> allowedPrivs) {
		boolean granted = false;
		for (String line : lines) {
			if (grantMatchesPrivilege(line, targetDb, targetTable, allowedPrivs)) {
				granted = true;
				break;
			}
		}
		if (!granted) {
			return false;
		}
		for (String line : lines) {
			if (revokeMatchesPrivilege(line, targetDb, targetTable, allowedPrivs)) {
				return false;
			}
		}
		return true;
	}

	private static final java.util.regex.Pattern GRANT_PATTERN = java.util.regex.Pattern
			.compile("^GRANT\\s+(.+?)\\s+ON\\s+(\\S+)\\s+TO\\b", java.util.regex.Pattern.CASE_INSENSITIVE);

	private static final java.util.regex.Pattern REVOKE_PATTERN = java.util.regex.Pattern
			.compile("^REVOKE\\s+(.+?)\\s+ON\\s+(\\S+)\\s+FROM\\b", java.util.regex.Pattern.CASE_INSENSITIVE);

	/**
	 * Whether a partial {@code REVOKE} line takes the privilege away on the table.
	 * A revoke of some columns only ({@code SELECT(c)}) is taken as a revoke of the
	 * privilege, since the table-level privilege is then not whole. A revoke of the
	 * grant option only keeps the privilege.
	 */
	static boolean revokeMatchesPrivilege(String revokeSql, String targetDb, String targetTable,
			Set<String> allowedPrivs) {
		if (revokeSql == null || revokeSql.isBlank()) {
			return false;
		}
		String trimmed = revokeSql.trim();
		if (trimmed.toUpperCase(java.util.Locale.ROOT).startsWith("REVOKE GRANT OPTION FOR ")) {
			return false;
		}
		java.util.regex.Matcher m = REVOKE_PATTERN.matcher(trimmed);
		if (!m.find() || !targetMatches(m.group(2), targetDb, targetTable)) {
			return false;
		}
		for (String priv : privileges(m.group(1))) {
			int column = priv.indexOf('(');
			String name = (column < 0 ? priv : priv.substring(0, column)).trim();
			if (allowedPrivs.contains(name)) {
				return true;
			}
		}
		return false;
	}

	/** Splits a privilege list at the commas outside parentheses, normalized. */
	private static List<String> privileges(String privList) {
		List<String> result = new java.util.ArrayList<>();
		int depth = 0;
		int start = 0;
		for (int i = 0; i <= privList.length(); i++) {
			char c = i < privList.length() ? privList.charAt(i) : ',';
			if (c == '(') {
				depth++;
			} else if (c == ')') {
				depth--;
			} else if (c == ',' && depth == 0) {
				result.add(
						privList.substring(start, i).trim().replaceAll("\\s+", " ").toUpperCase(java.util.Locale.ROOT));
				start = i + 1;
			}
		}
		return result;
	}

	/**
	 * Parses a single ClickHouse {@code SHOW GRANTS} line and checks whether it
	 * grants {@code ALL}, {@code ALTER}, {@code ALTER TABLE}, or
	 * {@code ALTER DELETE} (table-level, not column-level) on
	 * {@code targetDb.targetTable}.
	 */
	static boolean grantAllowsDropPartition(String grantSql, String targetDb, String targetTable) {
		return grantMatchesPrivilege(grantSql, targetDb, targetTable, ALTER_DELETE_PRIVS);
	}

	static boolean grantAllowsMoveSourceSelect(String grantSql, String targetDb, String targetTable) {
		return grantMatchesPrivilege(grantSql, targetDb, targetTable, SELECT_PRIVS);
	}

	static boolean grantAllowsMoveTargetInsert(String grantSql, String targetDb, String targetTable) {
		return grantMatchesPrivilege(grantSql, targetDb, targetTable, INSERT_PRIVS);
	}

	private static boolean grantMatchesPrivilege(String grantSql, String targetDb, String targetTable,
			Set<String> allowedPrivs) {
		if (grantSql == null || grantSql.isBlank()) {
			return false;
		}
		java.util.regex.Matcher m = GRANT_PATTERN.matcher(grantSql.trim());
		if (!m.find()) {
			return false;
		}
		String privList = m.group(1);
		String target = m.group(2);
		if (!targetMatches(target, targetDb, targetTable)) {
			return false;
		}
		for (String priv : privileges(privList)) {
			if (allowedPrivs.contains(priv)) {
				return true;
			}
		}
		return false;
	}

	private static boolean targetMatches(String target, String targetDb, String targetTable) {
		int dot = -1;
		boolean inBacktick = false;
		for (int i = 0; i < target.length(); i++) {
			char c = target.charAt(i);
			if (c == '`') {
				inBacktick = !inBacktick;
			} else if (c == '.' && !inBacktick) {
				dot = i;
				break;
			}
		}
		if (dot < 0) {
			return false;
		}
		String db = unquoteBackticks(target.substring(0, dot));
		String tbl = unquoteBackticks(target.substring(dot + 1));
		boolean dbMatch = "*".equals(db) || db.equals(targetDb);
		boolean tblMatch = "*".equals(tbl) || tbl.equals(targetTable);
		return dbMatch && tblMatch;
	}

	private static String unquoteBackticks(String ident) {
		if (ident.length() >= 2 && ident.startsWith("`") && ident.endsWith("`")) {
			return ident.substring(1, ident.length() - 1).replace("``", "`");
		}
		return ident;
	}

	@Override
	public Instant currentTime(Connection connection) throws SQLException {
		try (Statement st = connection.createStatement();
				ResultSet rs = st.executeQuery("SELECT toUnixTimestamp64Micro(now64(6))")) {
			if (!rs.next()) {
				throw new SQLException("Could not read ClickHouse current time");
			}
			long micros = rs.getLong(1);
			return Instant.ofEpochSecond(Math.floorDiv(micros, 1_000_000L), Math.floorMod(micros, 1_000_000L) * 1_000L);
		}
	}

	@Override
	public PartitionState partitionState(Connection connection, TableIdentity parent, String schemaName,
			String partitionId) throws SQLException {
		try (PreparedStatement ps = connection.prepareStatement(
				"SELECT count() FROM system.parts WHERE database = ? AND table = ? AND partition_id = ? AND active = 1 AND rows > 0")) {
			ps.setString(1, parent.schemaName());
			ps.setString(2, parent.tableName());
			ps.setString(3, partitionId);
			try (ResultSet rs = ps.executeQuery()) {
				if (rs.next() && rs.getLong(1) > 0) {
					return new PartitionState(0L, PartitionState.Kind.ATTACHED);
				}
			}
		}
		return PartitionState.missing();
	}

	@Override
	public String validateBeforeExpiry(Connection connection, TableIdentity parent, PartitionPolicy policy,
			PartitionPlan plan, PlannedPartition target) throws SQLException {
		PartitionBoundValue boundary = plan.retentionBoundary();
		if (boundary == null || boundary.value() == null) {
			return "Retention boundary is unavailable; refusing to drop partition " + target.name();
		}
		try (PreparedStatement ps = connection
				.prepareStatement("SELECT max(max_date), max(toUnixTimestamp(max_time)), count() FROM system.parts"
						+ " WHERE database = ? AND table = ? AND partition_id = ? AND active = 1 AND rows > 0")) {
			ps.setString(1, parent.schemaName());
			ps.setString(2, parent.tableName());
			ps.setString(3, target.name());
			try (ResultSet rs = ps.executeQuery()) {
				if (!rs.next() || rs.getLong(3) == 0L) {
					return null;
				}
				if (plan.keyClass() == LocalDate.class) {
					String maxDateStr = rs.getString(1);
					if (maxDateStr == null || maxDateStr.isBlank()) {
						return "Refusing to drop partition " + target.name() + ": system.parts max_date is unset";
					}
					LocalDate maxDate = LocalDate.parse(maxDateStr);
					if (!maxDate.isAfter(EPOCH_DATE)) {
						return "Refusing to drop partition " + target.name()
								+ ": system.parts max_date is unset (1970-01-01)";
					}
					LocalDate cutoff = (LocalDate) boundary.value();
					if (!maxDate.isBefore(cutoff)) {
						return "Refusing to drop partition " + target.name() + ": system.parts max_date " + maxDate
								+ " is not before retention boundary " + cutoff;
					}
					return null;
				}
				long maxEpoch = rs.getLong(2);
				if (maxEpoch <= 0L) {
					return "Refusing to drop partition " + target.name() + ": system.parts max_time is unset (epoch 0)";
				}
				Instant maxInstant = Instant.ofEpochSecond(maxEpoch);
				Instant cutoffInstant = ((OffsetDateTime) boundary.value()).toInstant();
				if (!maxInstant.isBefore(cutoffInstant)) {
					return "Refusing to expire partition " + target.name() + ": system.parts max_time " + maxInstant
							+ " is not before retention boundary " + cutoffInstant;
				}
			}
		}
		if (policy.expiry() != null && policy.expiry().action() == PartitionExpiry.Action.MOVE) {
			String[] dstParts = ClickHouseMoveCompatibility.splitTargetTable(parent.schemaName(),
					policy.expiry().targetTable());
			TableIdentity dst = resolveTable(connection, dstParts[0], dstParts[1]);
			if (dst == null || dst.uid() == null) {
				return "MOVE target table " + dstParts[0] + "." + dstParts[1]
						+ " no longer exists or has no valid UUID";
			}
			if (dst.uid().equals(parent.uid())) {
				return "MOVE target table has the same UUID as the source table";
			}
		}
		return null;
	}

	@Override
	public String capturePartitionSnapshot(Connection connection, TableIdentity parent, PartitionPolicy policy,
			String schemaName, String partitionId) throws SQLException {
		if (policy == null || policy.expiry() == null || policy.expiry().action() != PartitionExpiry.Action.MOVE) {
			return capturePartitionSnapshot(connection, parent, schemaName, partitionId);
		}
		long srcMaxBlock = 0L;
		long srcRows = 0L;
		long srcParts = 0L;
		try (PreparedStatement ps = connection.prepareStatement(
				"SELECT coalesce(max(max_block_number), 0), coalesce(sum(rows), 0), count() FROM system.parts"
						+ " WHERE database = ? AND table = ? AND partition_id = ? AND active = 1 AND rows > 0")) {
			ps.setString(1, parent.schemaName());
			ps.setString(2, parent.tableName());
			ps.setString(3, partitionId);
			try (ResultSet rs = ps.executeQuery()) {
				if (rs.next()) {
					srcMaxBlock = rs.getLong(1);
					srcRows = rs.getLong(2);
					srcParts = rs.getLong(3);
				}
			}
		}
		if (srcParts == 0L) {
			return null;
		}
		String[] dstParts = ClickHouseMoveCompatibility.splitTargetTable(parent.schemaName(),
				policy.expiry().targetTable());
		TableIdentity dst = resolveTable(connection, dstParts[0], dstParts[1]);
		if (dst == null || dst.uid() == null) {
			return null;
		}
		long dstMaxBlock = 0L;
		long dstRows = 0L;
		try (PreparedStatement ps = connection
				.prepareStatement("SELECT coalesce(max(max_block_number), 0), coalesce(sum(rows), 0) FROM system.parts"
						+ " WHERE database = ? AND table = ? AND partition_id = ? AND active = 1 AND rows > 0")) {
			ps.setString(1, dstParts[0]);
			ps.setString(2, dstParts[1]);
			ps.setString(3, partitionId);
			try (ResultSet rs = ps.executeQuery()) {
				if (rs.next()) {
					dstMaxBlock = rs.getLong(1);
					dstRows = rs.getLong(2);
				}
			}
		}
		return "maxBlock=" + srcMaxBlock + ";parts=" + srcParts + ";srcRows=" + srcRows + ";dstUuid=" + dst.uid()
				+ ";dstDb=" + dstParts[0] + ";dstTable=" + dstParts[1] + ";dstMaxBlock=" + dstMaxBlock + ";dstRows="
				+ dstRows;
	}

	@Override
	public String capturePartitionSnapshot(Connection connection, TableIdentity parent, String schemaName,
			String partitionId) throws SQLException {
		try (PreparedStatement ps = connection
				.prepareStatement("SELECT max(max_block_number), count() FROM system.parts"
						+ " WHERE database = ? AND table = ? AND partition_id = ? AND active = 1 AND rows > 0")) {
			ps.setString(1, parent.schemaName());
			ps.setString(2, parent.tableName());
			ps.setString(3, partitionId);
			try (ResultSet rs = ps.executeQuery()) {
				if (rs.next() && rs.getLong(2) > 0L) {
					return "maxBlock=" + rs.getLong(1) + ";parts=" + rs.getLong(2);
				}
			}
		}
		return null;
	}

	@Override
	public void executeExpiry(Connection connection, TableIdentity parent, PartitionExpiry.Action action,
			PlannedPartition expiry, Duration lockTimeout, Duration statementTimeout, List<String> executed)
			throws SQLException {
		long execSec = Math.max(1L, (statementTimeout.toMillis() + 999L) / 1000L);
		long lockSec = Math.max(1L, (lockTimeout.toMillis() + 999L) / 1000L);
		String settings = " SETTINGS max_execution_time = " + execSec + ", lock_acquire_timeout = " + lockSec;
		for (SqlOperation op : expiry.sql()) {
			String sql = op.getSqlText() + settings;
			try (Statement st = connection.createStatement()) {
				st.execute(sql);
			}
			executed.add(sql);
		}
	}

	@Override
	public PartitionExpiryResult.Status verifyAutoExpiry(Connection connection, TableIdentity parent,
			PartitionExpiry.Action action, PartitionRunRecorder.DetachTarget target, boolean afterUncertainError)
			throws SQLException {
		// 1. Check source partition removal (absent or strictly newer late-arriving
		// blocks)
		boolean sourceRemoved = false;
		try (PreparedStatement ps = connection
				.prepareStatement("SELECT min(min_block_number), count() FROM system.parts"
						+ " WHERE database = ? AND table = ? AND partition_id = ? AND active = 1 AND rows > 0")) {
			ps.setString(1, parent.schemaName());
			ps.setString(2, parent.tableName());
			ps.setString(3, target.name());
			try (ResultSet rs = ps.executeQuery()) {
				if (!rs.next() || rs.getLong(2) == 0L) {
					sourceRemoved = true;
				} else {
					long currentMinBlock = rs.getLong(1);
					Long preMaxBlock = parseLongField(target.snapshot(), "maxBlock");
					if (preMaxBlock != null && currentMinBlock > preMaxBlock) {
						sourceRemoved = true;
					}
				}
			}
		}
		if (!sourceRemoved) {
			return PartitionExpiryResult.Status.NEEDS_REVIEW;
		}
		if (action != PartitionExpiry.Action.MOVE) {
			return afterUncertainError ? PartitionExpiryResult.Status.VERIFIED_APPLIED
					: PartitionExpiryResult.Status.APPLIED;
		}
		// 2. For MOVE, source removal alone is not enough: verify arrival on the exact
		// same-UUID target table
		String dstUuid = parseStringField(target.snapshot(), "dstUuid");
		String dstDb = parseStringField(target.snapshot(), "dstDb");
		String dstTable = parseStringField(target.snapshot(), "dstTable");
		Long preSrcRows = parseLongField(target.snapshot(), "srcRows");
		Long preDstMaxBlock = parseLongField(target.snapshot(), "dstMaxBlock");
		Long preDstRows = parseLongField(target.snapshot(), "dstRows");
		if (dstUuid == null || dstDb == null || dstTable == null || preSrcRows == null || preDstMaxBlock == null
				|| preDstRows == null) {
			return PartitionExpiryResult.Status.NEEDS_REVIEW;
		}
		TableIdentity currentDst = resolveTable(connection, dstDb, dstTable);
		if (currentDst == null || !dstUuid.equals(currentDst.uid())) {
			return PartitionExpiryResult.Status.NEEDS_REVIEW;
		}
		try (PreparedStatement ps = connection.prepareStatement(
				"SELECT coalesce(max(max_block_number), 0), coalesce(sum(rows), 0), count() FROM system.parts"
						+ " WHERE database = ? AND table = ? AND partition_id = ? AND active = 1 AND rows > 0")) {
			ps.setString(1, dstDb);
			ps.setString(2, dstTable);
			ps.setString(3, target.name());
			try (ResultSet rs = ps.executeQuery()) {
				if (rs.next() && rs.getLong(3) > 0L) {
					long currentDstMaxBlock = rs.getLong(1);
					long currentDstRows = rs.getLong(2);
					boolean arrived = currentDstMaxBlock > preDstMaxBlock
							&& (!afterUncertainError || currentDstRows >= preDstRows + preSrcRows);
					if (arrived) {
						return afterUncertainError ? PartitionExpiryResult.Status.VERIFIED_APPLIED
								: PartitionExpiryResult.Status.APPLIED;
					}
				}
			}
		}
		return PartitionExpiryResult.Status.NEEDS_REVIEW;
	}

	static Long parseMaxBlock(String snapshot) {
		return parseLongField(snapshot, "maxBlock");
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
		if (e.getErrorCode() == CH_TIMEOUT_EXCEEDED) {
			return FailureKind.STATEMENT_TIMEOUT;
		}
		if (e.getErrorCode() == CH_SIZE_EXCEEDS_MAX_DROP) {
			return FailureKind.DDL_ERROR;
		}
		if (e instanceof SQLNonTransientConnectionException || e instanceof SQLTransientConnectionException) {
			return FailureKind.CONNECTION;
		}
		String sqlState = e.getSQLState();
		if (sqlState != null && sqlState.startsWith("08")) {
			return FailureKind.CONNECTION;
		}
		String msg = e.getMessage();
		if (msg != null && (msg.contains("Connection refused") || msg.contains("Connection reset")
				|| msg.contains("closed") || msg.contains("Broken pipe") || msg.contains("EOF"))) {
			return FailureKind.CONNECTION;
		}
		if (e.getErrorCode() > 0) {
			return FailureKind.DDL_ERROR;
		}
		return FailureKind.OTHER;
	}
}
