/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.db2.partition;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.CallableStatement;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import dev.sqlapp.data.db.maintenance.DatabaseIdentity;
import dev.sqlapp.data.db.maintenance.RunLockHolders;
import dev.sqlapp.data.db.maintenance.TableIdentity;
import dev.sqlapp.data.db.maintenance.partition.PartitionApplySupport;
import dev.sqlapp.data.db.maintenance.partition.PartitionPlanIssue;
import dev.sqlapp.data.db.maintenance.partition.PartitionPolicy;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.util.CommonUtils;

/**
 * Database operations of partition maintenance on IBM Db2 LUW 11.5 and 12.1.
 * <ul>
 * <li>Identity: {@code CURRENT SERVER} combined with host and instance names
 * when readable.</li>
 * <li>Parent identity: deterministic 64-bit identity derived from
 * {@code (TABSCHEMA, TABNAME, CREATE_TIME)} for range-partitioned tables (where
 * Db2 sets {@code SYSCAT.TABLES.TBSPACEID = -6, TABLEID = 0}), and encoded
 * {@code (TBSPACEID, TABLEID)} for standalone detached tables.</li>
 * <li>Run lock: {@code DBMS_LOCK} when the module exists, as
 * {@link #isDbmsLockAvailable(Connection)} reads once per connection from
 * {@code SYSCAT.MODULES}; otherwise an in-JVM cooperative lock, which the plan
 * reports as {@code IN_JVM_RUN_LOCK}. An error of {@code DBMS_LOCK} itself,
 * such as a missing {@code EXECUTE} privilege, is not taken as a reason to fall
 * back: it fails the operation.</li>
 * <li>Timeouts: {@code SET CURRENT LOCK TIMEOUT <seconds>} (restored on
 * {@link #runEnded}) and JDBC query timeout for statements.</li>
 * <li>Clock: {@code CURRENT TIMESTAMP - CURRENT TIMEZONE} (exact UTC).</li>
 * </ul>
 */
public class Db2PartitionApplySupport implements PartitionApplySupport {

	/** SQLCODE for rollback due to deadlock or lock timeout (reason code 68). */
	static final int SQLCODE_LOCK_TIMEOUT_ROLLBACK = -911;

	/**
	 * SQLCODE for unsuccessful execution due to deadlock or timeout (reason 68).
	 */
	static final int SQLCODE_LOCK_TIMEOUT_NO_ROLLBACK = -913;

	/** SQLCODE for processing cancelled due to interrupt (JDBC query timeout). */
	static final int SQLCODE_STATEMENT_CANCELLED = -952;

	/** SQLCODE for JCC communication error / disconnect. */
	static final int SQLCODE_COMMUNICATION_ERROR = -4499;

	private static final String LOCK_PREFIX = "sqlapp:pm:";

	private static final String LOCK_TIMEOUT_SETTING = "CURRENT LOCK TIMEOUT";

	private static final Set<String> DETACHING_STATUSES = Set.of("L", "D", "I");

	private static final ConcurrentHashMap<String, Connection> LOCAL_LOCKS = new ConcurrentHashMap<>();

	private record LockToken(String name, String dbmsHandle) {
	}

	private final Map<Connection, Integer> savedLockTimeouts = Collections.synchronizedMap(new IdentityHashMap<>());

	/** Whether DBMS_LOCK exists, read once by connection. */
	private final Map<Connection, Boolean> dbmsLockAvailable = Collections.synchronizedMap(new IdentityHashMap<>());

	private final Map<Connection, Set<LockToken>> heldLocks = Collections.synchronizedMap(new IdentityHashMap<>());

	/** Run locks of the session, by lock name; see {@link #tryLockSession}. */
	private final Map<Connection, Map<String, LockToken>> sessionLocks = Collections
			.synchronizedMap(new IdentityHashMap<>());

	@Override
	public DatabaseIdentity identify(Connection connection) {
		String dbName = queryQuietly(connection, "SELECT TRIM(CURRENT SERVER) FROM SYSIBM.SYSDUMMY1");
		if (CommonUtils.isEmpty(dbName)) {
			return DatabaseIdentity.UNKNOWN;
		}
		String hostName = queryQuietly(connection,
				"SELECT TRIM(HOST_NAME) FROM SYSIBMADM.ENV_SYS_INFO FETCH FIRST 1 ROW ONLY");
		String instName = queryQuietly(connection,
				"SELECT TRIM(INST_NAME) FROM TABLE(SYSPROC.ENV_GET_INST_INFO()) FETCH FIRST 1 ROW ONLY");
		StringBuilder systemId = new StringBuilder("db2:");
		if (!CommonUtils.isEmpty(hostName)) {
			systemId.append(hostName).append(':');
		}
		if (!CommonUtils.isEmpty(instName)) {
			systemId.append(instName).append(':');
		}
		systemId.append(dbName);
		return new DatabaseIdentity(systemId.toString(), dbName, dbName);
	}

	@Override
	public String applyProblem(Connection connection) throws SQLException {
		DatabaseMetaData metaData = connection.getMetaData();
		int major = metaData.getDatabaseMajorVersion();
		int minor = metaData.getDatabaseMinorVersion();
		if (major < 11 || (major == 11 && minor < 5)) {
			return "Db2 partition maintenance requires Db2 LUW 11.5 or later: " + metaData.getDatabaseProductVersion();
		}
		return null;
	}

	@Override
	public TableIdentity resolveTable(Connection connection, String schemaName, String tableName) throws SQLException {
		if (CommonUtils.isEmpty(schemaName) || CommonUtils.isEmpty(tableName)) {
			return null;
		}
		String sql = "SELECT TRIM(t.TABSCHEMA), TRIM(t.TABNAME), t.TBSPACEID, t.TABLEID, t.CREATE_TIME"
				+ " FROM SYSCAT.TABLES t" + " WHERE t.TABSCHEMA = ? AND t.TABNAME = ? AND t.TYPE = 'T'";
		try (PreparedStatement ps = connection.prepareStatement(sql)) {
			ps.setString(1, schemaName);
			ps.setString(2, tableName);
			try (ResultSet rs = ps.executeQuery()) {
				if (!rs.next()) {
					return null;
				}
				String resolvedSchema = rs.getString(1);
				String resolvedTable = rs.getString(2);
				int tbspaceId = rs.getInt(3);
				int tableId = rs.getInt(4);
				Timestamp createTime = rs.getTimestamp(5);
				long id = (tbspaceId > 0 && tableId > 0) ? encodeTableId(tbspaceId, tableId)
						: hashParentId(resolvedSchema, resolvedTable, createTime);
				return new TableIdentity(id, resolvedSchema, resolvedTable);
			}
		}
	}

	@Override
	public EmptyTableCheck checkTableEmpty(Connection connection, String schemaName, String tableName)
			throws SQLException {
		String qualified = CommonUtils.isEmpty(schemaName) ? Db2PartitionDdlFactory.quote(tableName)
				: Db2PartitionDdlFactory.quote(schemaName) + "." + Db2PartitionDdlFactory.quote(tableName);
		boolean hasRow;
		try (Statement st = connection.createStatement();
				ResultSet rs = st.executeQuery("SELECT 1 FROM " + qualified + " FETCH FIRST 1 ROW ONLY")) {
			hasRow = rs.next();
		}
		if (!hasRow) {
			return EmptyTableCheck.ofEmpty();
		}
		Long approxRows = null;
		try (PreparedStatement ps = connection
				.prepareStatement("SELECT CARD FROM SYSCAT.TABLES WHERE TABSCHEMA = ? AND TABNAME = ?")) {
			ps.setString(1, schemaName);
			ps.setString(2, tableName);
			try (ResultSet rs = ps.executeQuery()) {
				if (rs.next()) {
					long card = rs.getLong(1);
					if (!rs.wasNull() && card >= 0) {
						approxRows = card;
					}
				}
			}
		} catch (SQLException ignored) {
		}
		return EmptyTableCheck.notEmpty(approxRows);
	}

	@Override
	public List<PartitionPlanIssue> checkInitializeBlockers(Connection connection, Table table, PartitionPolicy policy)
			throws SQLException {
		List<PartitionPlanIssue> blockers = new ArrayList<>();
		String schemaName = table.getSchemaName();
		String tableName = table.getName();
		try (PreparedStatement ps = connection.prepareStatement(
				"SELECT TRIM(TRIGSCHEMA), TRIM(TRIGNAME) FROM SYSCAT.TRIGGERS WHERE TABSCHEMA = ? AND TABNAME = ?")) {
			ps.setString(1, schemaName);
			ps.setString(2, tableName);
			try (ResultSet rs = ps.executeQuery()) {
				while (rs.next()) {
					blockers.add(new PartitionPlanIssue(PartitionPlanIssue.Severity.ERROR,
							PartitionPlanIssue.Code.INITIALIZATION_BLOCKED, null, null,
							"Db2 empty-table initialization is blocked by trigger " + rs.getString(1) + "."
									+ rs.getString(2)));
				}
			}
		}
		try (PreparedStatement ps = connection.prepareStatement(
				"SELECT TRIM(TABSCHEMA), TRIM(TABNAME), DTYPE FROM SYSCAT.TABDEP WHERE BSCHEMA = ? AND BNAME = ? AND BTYPE = 'T'")) {
			ps.setString(1, schemaName);
			ps.setString(2, tableName);
			try (ResultSet rs = ps.executeQuery()) {
				while (rs.next()) {
					blockers.add(new PartitionPlanIssue(PartitionPlanIssue.Severity.ERROR,
							PartitionPlanIssue.Code.INITIALIZATION_BLOCKED, null, null,
							"Db2 empty-table initialization is blocked by dependent object (" + rs.getString(3) + ") "
									+ rs.getString(1) + "." + rs.getString(2)));
				}
			}
		}
		return blockers;
	}

	@Override
	public void setTimeouts(Connection connection, Duration lockTimeout, Duration statementTimeout)
			throws SQLException {
		if (!savedLockTimeouts.containsKey(connection)) {
			savedLockTimeouts.put(connection, lockTimeout(connection));
		}
		if (lockTimeout != null) {
			long secs = Math.min(32767L, seconds(lockTimeout));
			try (Statement st = connection.createStatement()) {
				st.execute("SET CURRENT LOCK TIMEOUT " + secs);
			}
		}
	}

	/**
	 * Sets the lock timeout; the statement timeout is the query timeout of each
	 * statement.
	 */
	@Override
	public Map<String, String> setSessionTimeouts(Connection connection, Duration lockTimeout,
			Duration statementTimeout) throws SQLException {
		Integer before = lockTimeout(connection);
		if (lockTimeout != null) {
			setLockTimeout(connection, (int) Math.min(32767L, seconds(lockTimeout)));
		}
		return Map.of(LOCK_TIMEOUT_SETTING, before == null ? "NULL" : before.toString());
	}

	@Override
	public boolean restoreSessionSettings(Connection connection, Map<String, String> settings) throws SQLException {
		String saved = settings.get(LOCK_TIMEOUT_SETTING);
		if (saved == null) {
			return true;
		}
		Integer before = "NULL".equals(saved) ? null : Integer.valueOf(saved);
		setLockTimeout(connection, before);
		return java.util.Objects.equals(before, lockTimeout(connection));
	}

	/** @return the lock timeout in seconds, -1 to wait, or {@code null} for the one of the database */
	private static Integer lockTimeout(Connection connection) throws SQLException {
		try (Statement st = connection.createStatement();
				ResultSet rs = st.executeQuery("SELECT CURRENT LOCK TIMEOUT FROM SYSIBM.SYSDUMMY1")) {
			rs.next();
			int value = rs.getInt(1);
			return rs.wasNull() ? null : value;
		}
	}

	private static void setLockTimeout(Connection connection, Integer seconds) throws SQLException {
		String value = seconds == null ? "NULL"
				: seconds == -1 ? "WAIT" : seconds == 0 ? "NOT WAIT" : seconds.toString();
		try (Statement st = connection.createStatement()) {
			st.execute("SET CURRENT LOCK TIMEOUT " + value);
		}
	}

	@Override
	public int queryTimeoutSeconds(Duration statementTimeout) {
		if (statementTimeout == null) {
			return 0;
		}
		return (int) Math.min(Integer.MAX_VALUE, seconds(statementTimeout));
	}

	@Override
	public void transactionEnded(Connection connection) throws SQLException {
		releaseLocks(connection);
	}

	@Override
	public void runEnded(Connection connection) throws SQLException {
		try {
			Map<String, LockToken> session = sessionLocks.remove(connection);
			if (session != null) {
				synchronized (session) {
					heldLocks.computeIfAbsent(connection, c -> Collections.synchronizedSet(new LinkedHashSet<>()))
							.addAll(session.values());
				}
			}
			releaseLocks(connection);
		} finally {
			dbmsLockAvailable.remove(connection);
			if (savedLockTimeouts.containsKey(connection)) {
				setLockTimeout(connection, savedLockTimeouts.remove(connection));
			}
		}
	}

	@Override
	public boolean tryLock(Connection connection, TableIdentity parent) throws SQLException {
		return acquireLock(connection, parent, 0);
	}

	@Override
	public boolean lock(Connection connection, TableIdentity parent, Duration wait) throws SQLException {
		int waitSeconds = wait == null ? 0 : (int) Math.min(32767L, seconds(wait));
		return acquireLock(connection, parent, waitSeconds);
	}

	@Override
	public PermissionCheck checkPermissions(Connection connection, TableIdentity parent, String partitionSchemaName)
			throws SQLException {
		String user = currentUser(connection);
		if (hasAdminAuthority(connection, user)
				|| hasAlterOnTable(connection, user, parent.schemaName(), parent.tableName())) {
			return PermissionCheck.granted();
		}
		return new PermissionCheck(PermissionCheck.Result.DENIED,
				"User " + user + " lacks ALTER/CONTROL privilege on " + parent.schemaName() + "." + parent.tableName());
	}

	@Override
	public PermissionCheck checkDetachPermissions(Connection connection, TableIdentity parent,
			String partitionSchemaName) throws SQLException {
		String user = currentUser(connection);
		if (hasAdminAuthority(connection, user)) {
			return PermissionCheck.granted();
		}
		List<String> missing = new ArrayList<>();
		if (!hasAlterOnTable(connection, user, parent.schemaName(), parent.tableName())) {
			missing.add("ALTER/CONTROL on " + parent.schemaName() + "." + parent.tableName());
		}
		String targetSchema = CommonUtils.isEmpty(partitionSchemaName) ? parent.schemaName() : partitionSchemaName;
		if (!hasCreateInSchema(connection, user, targetSchema)) {
			missing.add("CREATEIN/CREATETAB on schema " + targetSchema);
		}
		return missing.isEmpty() ? PermissionCheck.granted()
				: new PermissionCheck(PermissionCheck.Result.DENIED,
						"User " + user + " lacks " + String.join(", ", missing));
	}

	@Override
	public PermissionCheck checkRetirePermissions(Connection connection, long tableId, String archiveSchemaName)
			throws SQLException {
		if (archiveSchemaName != null) {
			return new PermissionCheck(PermissionCheck.Result.DENIED,
					"Db2 does not support moving tables across schemas");
		}
		Map<Long, TableState> states = tablesById(connection, List.of(tableId));
		TableState state = states.get(tableId);
		if (state == null) {
			return PermissionCheck.granted();
		}
		String user = currentUser(connection);
		if (hasAdminAuthority(connection, user) || hasDropOnTable(connection, user, state.schemaName(), state.name())) {
			return PermissionCheck.granted();
		}
		return new PermissionCheck(PermissionCheck.Result.DENIED,
				"User " + user + " lacks CONTROL/DROPIN privilege on " + state.schemaName() + "." + state.name());
	}

	@Override
	public Instant currentTime(Connection connection) throws SQLException {
		try (Statement st = connection.createStatement();
				ResultSet rs = st.executeQuery("SELECT CURRENT TIMESTAMP - CURRENT TIMEZONE FROM SYSIBM.SYSDUMMY1")) {
			if (rs.next()) {
				Timestamp ts = rs.getTimestamp(1);
				if (ts != null) {
					LocalDateTime utc = ts.toLocalDateTime();
					return utc.toInstant(ZoneOffset.UTC);
				}
			}
		}
		throw new SQLException("CURRENT TIMESTAMP - CURRENT TIMEZONE returned no value");
	}

	@Override
	public PartitionState partitionState(Connection connection, TableIdentity parent, String schemaName,
			String tableName) throws SQLException {
		String targetSchema = CommonUtils.isEmpty(schemaName) ? parent.schemaName() : schemaName;
		String partStatus = null;
		boolean partExists = false;
		try (PreparedStatement ps = connection.prepareStatement("SELECT TRIM(STATUS) FROM SYSCAT.DATAPARTITIONS"
				+ " WHERE TABSCHEMA = ? AND TABNAME = ? AND DATAPARTITIONNAME = ?")) {
			ps.setString(1, parent.schemaName());
			ps.setString(2, parent.tableName());
			ps.setString(3, tableName);
			try (ResultSet rs = ps.executeQuery()) {
				if (rs.next()) {
					partExists = true;
					partStatus = rs.getString(1);
				}
			}
		}
		if (partExists) {
			if (CommonUtils.isEmpty(partStatus)) {
				return new PartitionState(0L, PartitionState.Kind.ATTACHED);
			}
			if ("A".equalsIgnoreCase(partStatus)) {
				return new PartitionState(0L, PartitionState.Kind.NOT_ORDINARY);
			}
			if (DETACHING_STATUSES.contains(partStatus.toUpperCase(Locale.ROOT))) {
				Long detachedId = findStandaloneTableId(connection, targetSchema, tableName);
				if (detachedId != null) {
					return new PartitionState(detachedId, PartitionState.Kind.DETACHED);
				}
				return new PartitionState(0L, PartitionState.Kind.DETACH_PENDING);
			}
		}
		Long detachedId = findStandaloneTableId(connection, targetSchema, tableName);
		if (detachedId != null) {
			return new PartitionState(detachedId, PartitionState.Kind.DETACHED);
		}
		return PartitionState.missing();
	}

	@Override
	public Map<Long, TableState> tablesById(Connection connection, Collection<Long> ids) throws SQLException {
		Map<Long, TableState> result = new LinkedHashMap<>();
		if (ids == null || ids.isEmpty()) {
			return result;
		}
		List<Long> validIds = new ArrayList<>();
		for (Long id : ids) {
			if (id != null && decodeTbspaceId(id) > 0 && decodeTableId(id) > 0) {
				validIds.add(id);
			}
		}
		if (validIds.isEmpty()) {
			return result;
		}
		StringBuilder where = new StringBuilder();
		for (int i = 0; i < validIds.size(); i++) {
			if (i > 0) {
				where.append(" OR ");
			}
			where.append("(t.TBSPACEID = ? AND t.TABLEID = ?)");
		}
		String sql = "SELECT t.TBSPACEID, t.TABLEID, TRIM(t.TABSCHEMA), TRIM(t.TABNAME), t.TYPE,"
				+ " CASE WHEN EXISTS (SELECT 1 FROM SYSCAT.DATAPARTITIONEXPRESSION e"
				+ " WHERE e.TABSCHEMA = t.TABSCHEMA AND e.TABNAME = t.TABNAME) THEN 1 ELSE 0 END AS IS_PARTITIONED"
				+ " FROM SYSCAT.TABLES t WHERE " + where;
		try (PreparedStatement ps = connection.prepareStatement(sql)) {
			int idx = 1;
			for (Long id : validIds) {
				ps.setInt(idx++, decodeTbspaceId(id));
				ps.setInt(idx++, decodeTableId(id));
			}
			try (ResultSet rs = ps.executeQuery()) {
				while (rs.next()) {
					long id = encodeTableId(rs.getInt(1), rs.getInt(2));
					String schema = rs.getString(3);
					String name = rs.getString(4);
					String type = rs.getString(5);
					boolean partitioned = rs.getInt(6) == 1;
					boolean ordinary = "T".equals(type) && !partitioned;
					result.put(id, new TableState(id, schema, name, ordinary, false, false));
				}
			}
		}
		return result;
	}

	@Override
	public void lockTable(Connection connection, String schemaName, String tableName) throws SQLException {
		String qualified = CommonUtils.isEmpty(schemaName) ? Db2PartitionDdlFactory.quote(tableName)
				: Db2PartitionDdlFactory.quote(schemaName) + "." + Db2PartitionDdlFactory.quote(tableName);
		try (Statement st = connection.createStatement()) {
			st.execute("LOCK TABLE " + qualified + " IN EXCLUSIVE MODE");
		}
	}

	@Override
	public FailureKind classify(SQLException e) {
		for (Throwable current = e; current != null; current = current.getCause()) {
			if (current instanceof SQLException sql) {
				int code = sql.getErrorCode();
				String state = sql.getSQLState();
				String message = sql.getMessage();
				if ((code == SQLCODE_LOCK_TIMEOUT_ROLLBACK || code == SQLCODE_LOCK_TIMEOUT_NO_ROLLBACK)
						&& isLockTimeoutReason(message)) {
					return FailureKind.LOCK_TIMEOUT;
				}
				if (code == SQLCODE_STATEMENT_CANCELLED || "57014".equals(state)) {
					return FailureKind.STATEMENT_TIMEOUT;
				}
				if (code == SQLCODE_COMMUNICATION_ERROR || (state != null && state.startsWith("08"))) {
					return FailureKind.CONNECTION;
				}
			}
		}
		return FailureKind.DDL_ERROR;
	}

	static boolean isLockTimeoutReason(String message) {
		if (message == null) {
			return false;
		}
		return message.contains("reason code \"68\"") || message.contains("REASON CODE=68")
				|| message.contains("Reason code \"68\"") || message.contains(" 68.");
	}

	/**
	 * @return the identity of a table that has its own table space entry
	 */
	public static long encodeTableId(int tbspaceId, int tableId) {
		return (((long) tbspaceId) << 32) | (tableId & 0xFFFFFFFFL);
	}

	static int decodeTbspaceId(long encoded) {
		return (int) (encoded >>> 32);
	}

	static int decodeTableId(long encoded) {
		return (int) encoded;
	}

	/**
	 * @return the identity of a range-partitioned table, which has no table space
	 *         entry of its own
	 */
	public static long hashParentId(String schema, String table, Timestamp createTime) {
		try {
			MessageDigest md = MessageDigest.getInstance("SHA-256");
			md.update((schema == null ? "" : schema).getBytes(StandardCharsets.UTF_8));
			md.update((byte) 0);
			md.update((table == null ? "" : table).getBytes(StandardCharsets.UTF_8));
			md.update((byte) 0);
			if (createTime != null) {
				md.update(Long.toString(createTime.getTime()).getBytes(StandardCharsets.UTF_8));
				md.update((byte) '.');
				md.update(Integer.toString(createTime.getNanos()).getBytes(StandardCharsets.UTF_8));
			}
			long raw = ByteBuffer.wrap(md.digest()).getLong() & Long.MAX_VALUE;
			return raw == 0L ? 1L : raw;
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}

	private boolean acquireLock(Connection connection, TableIdentity parent, int waitSeconds) throws SQLException {
		LockToken token = acquireToken(connection, lockKey(connection, parent), waitSeconds);
		if (token == null) {
			return false;
		}
		heldLocks.computeIfAbsent(connection, c -> Collections.synchronizedSet(new LinkedHashSet<>())).add(token);
		return true;
	}

	/**
	 * @return the lock, or {@code null} when another session or connection holds it
	 */
	private LockToken acquireToken(Connection connection, String key, int waitSeconds) throws SQLException {
		Boolean available = dbmsLockAvailable.get(connection);
		if (available == null) {
			available = isDbmsLockAvailable(connection);
			dbmsLockAvailable.put(connection, available);
		}
		if (available) {
			String dbmsHandle = requestDbmsLock(connection, key, waitSeconds);
			return dbmsHandle == null ? null : new LockToken(key, dbmsHandle);
		}
		while (true) {
			Connection existing = LOCAL_LOCKS.putIfAbsent(key, connection);
			if (existing == null || existing == connection) {
				return new LockToken(key, null);
			}
			if (isClosedQuietly(existing)) {
				if (LOCAL_LOCKS.remove(key, existing)) {
					continue;
				}
			}
			return null;
		}
	}

	/**
	 * Takes the same run lock as {@link #tryLock}, held over the transactions of
	 * the session until {@link #unlockSession}. On Db2 12 and later
	 * {@code DBMS_LOCK} keeps it over a rollback, so that it lasts over the batches
	 * of a row purge; otherwise it is the in-JVM lock. It is not released by
	 * {@link #transactionEnded}, only by {@link #unlockSession} or
	 * {@link #runEnded}.
	 */
	@Override
	public boolean tryLockSession(Connection connection, TableIdentity table) throws SQLException {
		String key = lockKey(connection, table);
		Map<String, LockToken> held = sessionLocks.computeIfAbsent(connection,
				c -> Collections.synchronizedMap(new LinkedHashMap<>()));
		if (held.containsKey(key)) {
			return true;
		}
		LockToken token = acquireToken(connection, key, 0);
		if (token == null) {
			return false;
		}
		held.put(key, token);
		return true;
	}

	@Override
	public boolean unlockSession(Connection connection, TableIdentity table) throws SQLException {
		Map<String, LockToken> held = sessionLocks.get(connection);
		LockToken token = held == null ? null : held.remove(lockKey(connection, table));
		if (token == null) {
			return false;
		}
		boolean released = releaseToken(connection, token);
		if (token.dbmsHandle() != null && !connection.getAutoCommit()) {
			// as in releaseLocks: the release ran in a new unit of work
			connection.rollback();
		}
		return released;
	}

	/**
	 * Reads whether the run lock uses {@code DBMS_LOCK}: on Db2 12 and later, when
	 * the module exists. Its {@code EXECUTE} privilege is not read here: without it
	 * the lock fails with the error of Db2 rather than falling back. The inspector
	 * reads the same, so that the plan warns exactly when the apply uses an in-JVM
	 * lock.
	 * <p>
	 * Db2 11.5 keeps the locks of {@code DBMS_LOCK} as rows of
	 * {@code SYSTOOLS.DBMS_LOCK_DET} written in the transaction of the caller: a
	 * lock that another session holds fails the request with SQLCODE -206 instead
	 * of the result 1, and the lock of a session that ended without a release is
	 * kept, since only that failing path cleans them up. Checked on 11.5.8; 12.1.5
	 * keeps the lock with the session over a rollback and ends it with the session.
	 *
	 * @param connection connection
	 * @return {@code true} when the run lock uses {@code DBMS_LOCK}
	 * @throws SQLException when the catalog cannot be read
	 */
	public static boolean isDbmsLockAvailable(Connection connection) throws SQLException {
		if (connection.getMetaData().getDatabaseMajorVersion() < 12) {
			return false;
		}
		try (PreparedStatement statement = connection
				.prepareStatement("SELECT COUNT(*) FROM SYSCAT.MODULES WHERE MODULENAME = 'DBMS_LOCK'");
				ResultSet rs = statement.executeQuery()) {
			return rs.next() && rs.getInt(1) > 0;
		}
	}

	/**
	 * Requests a DBMS_LOCK, held by the session until released.
	 *
	 * @return the lock handle, or {@code null} when another session holds the lock
	 *         ({@code DBMS_LOCK.REQUEST} returned 1, timeout, or 2, deadlock)
	 * @throws SQLException when {@code DBMS_LOCK} fails or returns another result
	 */
	private static String requestDbmsLock(Connection connection, String key, int waitSeconds) throws SQLException {
		String handle;
		try (CallableStatement alloc = connection.prepareCall("CALL DBMS_LOCK.ALLOCATE_UNIQUE(?, ?)")) {
			alloc.setString(1, key);
			alloc.registerOutParameter(2, Types.VARCHAR);
			alloc.execute();
			handle = alloc.getString(2);
		}
		if (CommonUtils.isEmpty(handle)) {
			throw new SQLException("DBMS_LOCK.ALLOCATE_UNIQUE returned no lock handle for " + key);
		}
		try (Statement statement = connection.createStatement()) {
			statement.execute(lockCall("REQUEST", handle, Math.max(0, waitSeconds)));
			return handle;
		} catch (SQLException e) {
			if (LOCK_HELD.equals(e.getSQLState())) {
				return null;
			}
			throw e;
		}
	}

	/**
	 * Releases every lock, and then reports the first that was not released, so
	 * that the caller discards the connection: the session lock would otherwise
	 * stay with a pooled connection.
	 */
	private void releaseLocks(Connection connection) throws SQLException {
		Set<LockToken> tokens = heldLocks.remove(connection);
		if (tokens == null) {
			return;
		}
		List<String> failed = new ArrayList<>();
		boolean ran = false;
		Map<String, LockToken> session = sessionLocks.getOrDefault(connection, Map.of());
		synchronized (tokens) {
			for (LockToken token : tokens) {
				if (session.containsKey(token.name())) {
					// the same lock is held for the session; see tryLockSession
					continue;
				}
				ran |= token.dbmsHandle() != null;
				if (!releaseToken(connection, token)) {
					failed.add(token.name());
				}
			}
		}
		if (ran && !connection.getAutoCommit()) {
			// the release ran in a new unit of work, which the driver does not let a
			// connection close with (ERRORCODE -4471); a rollback keeps the release,
			// checked on 12.1.5
			connection.rollback();
		}
		if (!failed.isEmpty()) {
			throw new SQLException("The run lock could not be released: " + failed);
		}
	}

	/**
	 * @return {@code true} when the lock is no longer held:
	 *         {@code DBMS_LOCK.RELEASE} returned 0, or 4 (the session does not own
	 *         it)
	 */
	private static boolean releaseToken(Connection connection, LockToken token) {
		if (token.dbmsHandle() == null) {
			LOCAL_LOCKS.remove(token.name(), connection);
			return true;
		}
		try (Statement statement = connection.createStatement()) {
			statement.execute(lockCall("RELEASE", token.dbmsHandle(), -1));
			return true;
		} catch (SQLException e) {
			return false;
		}
	}

	/**
	 * SQLSTATE of {@code DBMS_LOCK.REQUEST} returning 1 or 2: another session holds
	 * the lock.
	 */
	static final String LOCK_HELD = "75L01";

	/** SQLSTATE of another result of {@code DBMS_LOCK} than 0 and 4. */
	static final String LOCK_FAILED = "75L02";

	/**
	 * A compound statement that calls {@code DBMS_LOCK.REQUEST} in exclusive mode
	 * or {@code DBMS_LOCK.RELEASE}. They are functions that modify SQL data, which
	 * Db2 runs only on the right of a {@code SET} in compound SQL, not in
	 * {@code VALUES} (SQLCODE -740); the statement gives the result by its
	 * SQLSTATE: none for 0 and 4, {@link #LOCK_HELD} for 1 and 2 of a request, and
	 * {@link #LOCK_FAILED} for any other.
	 *
	 * @param wait seconds to wait for a request; not used for a release
	 */
	static String lockCall(String function, String handle, int wait) {
		String literal = "'" + handle.replace("'", "''") + "'";
		boolean request = "REQUEST".equals(function);
		String call = request ? "DBMS_LOCK.REQUEST(" + literal + ", 6, " + wait + ", FALSE)"
				: "DBMS_LOCK.RELEASE(" + literal + ")";
		// SIGNAL takes a variable as its message, not an expression
		String failed = "SIGNAL SQLSTATE '" + LOCK_FAILED + "' SET MESSAGE_TEXT = m;";
		String check = request
				? " IF r IN (1, 2) THEN SIGNAL SQLSTATE '" + LOCK_HELD + "' SET MESSAGE_TEXT = m;"
						+ " ELSEIF r NOT IN (0, 4) THEN " + failed + " END IF;"
				: " IF r NOT IN (0, 4) THEN " + failed + " END IF;";
		return "BEGIN DECLARE r INTEGER; DECLARE m VARCHAR(70); SET r = " + call + "; SET m = 'DBMS_LOCK." + function
				+ " returned ' || VARCHAR(r);" + check + " END";
	}

	/**
	 * @see RunLockHolders#isClosed(Connection)
	 */
	private static boolean isClosedQuietly(Connection connection) {
		return RunLockHolders.isClosed(connection);
	}

	private String lockKey(Connection connection, TableIdentity parent) {
		DatabaseIdentity id = identify(connection);
		String dbId = id.systemIdentifier() != null ? id.systemIdentifier() : "db2";
		String raw = LOCK_PREFIX + dbId + ":" + parent.schemaName() + "." + parent.tableName();
		return raw.length() <= 128 ? raw : raw.substring(0, 128);
	}

	private static Long findStandaloneTableId(Connection connection, String schemaName, String tableName)
			throws SQLException {
		String sql = "SELECT t.TBSPACEID, t.TABLEID FROM SYSCAT.TABLES t"
				+ " WHERE t.TABSCHEMA = ? AND t.TABNAME = ? AND t.TYPE = 'T'" + " AND t.TBSPACEID > 0 AND t.TABLEID > 0"
				+ " AND NOT EXISTS (SELECT 1 FROM SYSCAT.DATAPARTITIONEXPRESSION e"
				+ " WHERE e.TABSCHEMA = t.TABSCHEMA AND e.TABNAME = t.TABNAME)";
		try (PreparedStatement ps = connection.prepareStatement(sql)) {
			ps.setString(1, schemaName);
			ps.setString(2, tableName);
			try (ResultSet rs = ps.executeQuery()) {
				if (rs.next()) {
					return encodeTableId(rs.getInt(1), rs.getInt(2));
				}
			}
		}
		return null;
	}

	private static String currentUser(Connection connection) throws SQLException {
		try (Statement st = connection.createStatement();
				ResultSet rs = st.executeQuery("SELECT TRIM(SESSION_USER) FROM SYSIBM.SYSDUMMY1")) {
			return rs.next() ? rs.getString(1) : "";
		}
	}

	private static boolean hasAdminAuthority(Connection connection, String user) {
		String sql = "SELECT 1 FROM TABLE(SYSPROC.AUTH_LIST_AUTHORITIES_FOR_AUTHID(?, 'U'))"
				+ " WHERE AUTHORITY IN ('SYSADM', 'DBADM')" + " AND (D_USER = 'Y' OR D_GROUP = 'Y' OR D_PUBLIC = 'Y'"
				+ " OR ROLE_USER = 'Y' OR ROLE_GROUP = 'Y' OR ROLE_PUBLIC = 'Y')" + " FETCH FIRST 1 ROW ONLY";
		try (PreparedStatement ps = connection.prepareStatement(sql)) {
			ps.setString(1, user);
			try (ResultSet rs = ps.executeQuery()) {
				return rs.next();
			}
		} catch (SQLException e) {
			return false;
		}
	}

	private static boolean hasAlterOnTable(Connection connection, String user, String schemaName, String tableName)
			throws SQLException {
		try (PreparedStatement ps = connection.prepareStatement(
				"SELECT 1 FROM SYSCAT.TABLES WHERE TABSCHEMA = ? AND TABNAME = ? AND (OWNER = ? OR DEFINER = ?)")) {
			ps.setString(1, schemaName);
			ps.setString(2, tableName);
			ps.setString(3, user);
			ps.setString(4, user);
			try (ResultSet rs = ps.executeQuery()) {
				if (rs.next()) {
					return true;
				}
			}
		}
		try (PreparedStatement ps = connection
				.prepareStatement("SELECT 1 FROM SYSCAT.TABAUTH WHERE TABSCHEMA = ? AND TABNAME = ?"
						+ " AND GRANTEE IN (?, 'PUBLIC') AND (ALTERAUTH IN ('Y', 'G') OR CONTROLAUTH = 'Y')")) {
			ps.setString(1, schemaName);
			ps.setString(2, tableName);
			ps.setString(3, user);
			try (ResultSet rs = ps.executeQuery()) {
				if (rs.next()) {
					return true;
				}
			}
		}
		try (PreparedStatement ps = connection.prepareStatement("SELECT 1 FROM SYSCAT.SCHEMAAUTH WHERE SCHEMANAME = ?"
				+ " AND GRANTEE IN (?, 'PUBLIC') AND ALTERINAUTH IN ('Y', 'G')")) {
			ps.setString(1, schemaName);
			ps.setString(2, user);
			try (ResultSet rs = ps.executeQuery()) {
				return rs.next();
			}
		}
	}

	private static boolean hasCreateInSchema(Connection connection, String user, String schemaName)
			throws SQLException {
		if (user != null && user.equalsIgnoreCase(schemaName)) {
			return true;
		}
		try (PreparedStatement ps = connection
				.prepareStatement("SELECT 1 FROM SYSCAT.SCHEMATA WHERE SCHEMANAME = ? AND OWNER = ?")) {
			ps.setString(1, schemaName);
			ps.setString(2, user);
			try (ResultSet rs = ps.executeQuery()) {
				if (rs.next()) {
					return true;
				}
			}
		}
		try (PreparedStatement ps = connection.prepareStatement("SELECT 1 FROM SYSCAT.SCHEMAAUTH WHERE SCHEMANAME = ?"
				+ " AND GRANTEE IN (?, 'PUBLIC') AND CREATEINAUTH IN ('Y', 'G')")) {
			ps.setString(1, schemaName);
			ps.setString(2, user);
			try (ResultSet rs = ps.executeQuery()) {
				if (rs.next()) {
					return true;
				}
			}
		}
		try (PreparedStatement ps = connection.prepareStatement(
				"SELECT 1 FROM SYSCAT.DBAUTH WHERE GRANTEE IN (?, 'PUBLIC') AND CREATETABAUTH = 'Y'")) {
			ps.setString(1, user);
			try (ResultSet rs = ps.executeQuery()) {
				return rs.next();
			}
		}
	}

	private static boolean hasDropOnTable(Connection connection, String user, String schemaName, String tableName)
			throws SQLException {
		try (PreparedStatement ps = connection.prepareStatement(
				"SELECT 1 FROM SYSCAT.TABLES WHERE TABSCHEMA = ? AND TABNAME = ? AND (OWNER = ? OR DEFINER = ?)")) {
			ps.setString(1, schemaName);
			ps.setString(2, tableName);
			ps.setString(3, user);
			ps.setString(4, user);
			try (ResultSet rs = ps.executeQuery()) {
				if (rs.next()) {
					return true;
				}
			}
		}
		try (PreparedStatement ps = connection
				.prepareStatement("SELECT 1 FROM SYSCAT.TABAUTH WHERE TABSCHEMA = ? AND TABNAME = ?"
						+ " AND GRANTEE IN (?, 'PUBLIC') AND CONTROLAUTH = 'Y'")) {
			ps.setString(1, schemaName);
			ps.setString(2, tableName);
			ps.setString(3, user);
			try (ResultSet rs = ps.executeQuery()) {
				if (rs.next()) {
					return true;
				}
			}
		}
		try (PreparedStatement ps = connection.prepareStatement("SELECT 1 FROM SYSCAT.SCHEMAAUTH WHERE SCHEMANAME = ?"
				+ " AND GRANTEE IN (?, 'PUBLIC') AND DROPINAUTH IN ('Y', 'G')")) {
			ps.setString(1, schemaName);
			ps.setString(2, user);
			try (ResultSet rs = ps.executeQuery()) {
				return rs.next();
			}
		}
	}

	private static String queryQuietly(Connection connection, String sql) {
		try (Statement st = connection.createStatement(); ResultSet rs = st.executeQuery(sql)) {
			return rs.next() ? rs.getString(1) : null;
		} catch (SQLException ignored) {
			return null;
		}
	}

	private static long seconds(Duration duration) {
		long secs = duration.getSeconds() + (duration.getNano() > 0 ? 1 : 0);
		return Math.max(1, secs);
	}
}
