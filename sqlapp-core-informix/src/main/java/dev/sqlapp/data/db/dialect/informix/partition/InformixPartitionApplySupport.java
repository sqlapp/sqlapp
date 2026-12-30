/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.informix.partition;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLNonTransientConnectionException;
import java.sql.SQLTransientConnectionException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import dev.sqlapp.data.db.maintenance.DatabaseIdentity;
import dev.sqlapp.data.db.maintenance.RunLockHolders;
import dev.sqlapp.data.db.maintenance.TableIdentity;
import dev.sqlapp.data.db.maintenance.partition.PartitionApplySupport;
import dev.sqlapp.util.CommonUtils;

/**
 * Database operations of applying partition maintenance on IBM Informix.
 * <ul>
 * <li>Identity: {@code DBINFO('dbhostname')}, {@code DBSERVERNAME} and
 * {@code DBINFO('dbname')}.</li>
 * <li>Parent identity: {@code systables.tabid} of the fragmented table.</li>
 * <li>Run lock: Informix has no server-side named advisory lock, so an in-JVM
 * cooperative lock keyed by database identity and {@code tabid} is used, for
 * a transaction ({@link #tryLock}) or over the transactions of a session
 * ({@link #tryLockSession}), as row purge takes it.</li>
 * <li>Timeouts: {@code SET LOCK MODE TO WAIT <seconds>} / {@code NOT WAIT}
 * (restored on {@link #runEnded}), at most the statement timeout, and JDBC
 * {@code queryTimeout} for statement timeouts, which the driver reports as
 * {@code -80505}. The query timeout does not end a wait for a lock.</li>
 * <li>Clock: {@code DBINFO('utc_current')} (exact UTC epoch seconds).</li>
 * <li>Permissions: DBA ({@code sysusers.usertype = 'D'}), {@code informix},
 * table owner, or {@code ALTER} privilege in {@code systabauth} (plus
 * {@code RESOURCE}/{@code DBA} for {@code DETACH}).</li>
 * </ul>
 */
public class InformixPartitionApplySupport implements PartitionApplySupport {

	/** Informix / ISAM lock wait, deadlock, or busy errors. */
	private static final Set<Integer> LOCK_ERROR_CODES = Set.of(-107, -113, -143, -144, -154, -243, -244, -245, -246,
			-250, -263, -271, -291);

	/** Informix statement interrupted / cancelled by user. */
	private static final int SQLCODE_STATEMENT_INTERRUPTED = -213;

	/** The JDBC query timeout, as the Informix driver reports it. */
	public static final int SQLCODE_QUERY_TIMEOUT = -80505;

	/** Informix connection / network failure codes. */
	private static final Set<Integer> CONNECTION_ERROR_CODES = Set.of(-908, -25582, -79716);

	/** Cooperative in-JVM locks: lock key -> owning connection. */
	private static final ConcurrentHashMap<String, Connection> LOCAL_LOCKS = new ConcurrentHashMap<>();

	/** Lock keys held by each connection. */
	private final Map<Connection, Set<String>> heldLocks = Collections.synchronizedMap(new IdentityHashMap<>());

	/** Lock keys held by each connection over its transactions. */
	private final Map<Connection, Set<String>> sessionLocks = Collections.synchronizedMap(new IdentityHashMap<>());

	/** Connections whose session LOCK MODE was changed by {@link #setTimeouts}. */
	private final Map<Connection, Boolean> changedLockMode = Collections.synchronizedMap(new IdentityHashMap<>());

	@Override
	public DatabaseIdentity identify(Connection connection) {
		try (Statement st = connection.createStatement();
				ResultSet rs = st
						.executeQuery("SELECT TRIM(DBINFO('dbname')), TRIM(DBINFO('dbhostname')), TRIM(DBSERVERNAME)"
								+ " FROM sysmaster:sysdual")) {
			if (rs.next()) {
				String dbName = rs.getString(1);
				String hostName = rs.getString(2);
				String serverName = rs.getString(3);
				if (!CommonUtils.isEmpty(dbName)) {
					StringBuilder systemId = new StringBuilder("informix:");
					if (!CommonUtils.isEmpty(hostName)) {
						systemId.append(hostName).append(':');
					}
					if (!CommonUtils.isEmpty(serverName)) {
						systemId.append(serverName).append(':');
					}
					systemId.append(dbName);
					return new DatabaseIdentity(systemId.toString(), dbName, dbName);
				}
			}
		} catch (SQLException e) {
			return DatabaseIdentity.UNKNOWN;
		}
		return DatabaseIdentity.UNKNOWN;
	}

	@Override
	public String applyProblem(Connection connection) throws SQLException {
		try (Statement st = connection.createStatement();
				ResultSet rs = st.executeQuery(
						"SELECT is_logging FROM sysmaster:\"informix\".sysdatabases WHERE name = DBINFO('dbname')")) {
			if (!rs.next() || rs.getInt(1) != 1 || rs.wasNull()) {
				return "Informix maintenance requires a transaction-logged database";
			}
		}
		return null;
	}

	@Override
	public TableIdentity resolveTable(Connection connection, String schemaName, String tableName) throws SQLException {
		if (CommonUtils.isEmpty(schemaName) || CommonUtils.isEmpty(tableName)) {
			return null;
		}
		String sql = "SELECT t.tabid, TRIM(t.owner), t.tabname" + " FROM \"informix\".systables t"
				+ " WHERE t.owner = ? AND t.tabname = ? AND t.tabtype = 'T'";
		try (PreparedStatement ps = connection.prepareStatement(sql)) {
			ps.setString(1, schemaName);
			ps.setString(2, tableName);
			try (ResultSet rs = ps.executeQuery()) {
				if (!rs.next()) {
					return null;
				}
				return new TableIdentity(rs.getLong(1), rs.getString(2), rs.getString(3));
			}
		}
	}

	@Override
	public EmptyTableCheck checkTableEmpty(Connection connection, String schemaName, String tableName)
			throws SQLException {
		String qualified = CommonUtils.isEmpty(schemaName) ? InformixPartitionDdlFactory.quote(tableName)
				: InformixPartitionDdlFactory.quote(schemaName) + "." + InformixPartitionDdlFactory.quote(tableName);
		boolean hasRow;
		try (Statement st = connection.createStatement();
				ResultSet rs = st.executeQuery("SELECT FIRST 1 1 FROM " + qualified)) {
			hasRow = rs.next();
		}
		if (!hasRow) {
			return EmptyTableCheck.ofEmpty();
		}
		Long approxRows = null;
		try (PreparedStatement ps = connection.prepareStatement(
				"SELECT nrows FROM \"informix\".systables WHERE owner = ? AND tabname = ?")) {
			ps.setString(1, schemaName);
			ps.setString(2, tableName);
			try (ResultSet rs = ps.executeQuery()) {
				if (rs.next()) {
					long rows = rs.getLong(1);
					if (!rs.wasNull() && rows >= 0) {
						approxRows = rows;
					}
				}
			}
		} catch (SQLException ignored) {
		}
		return EmptyTableCheck.notEmpty(approxRows);
	}

	/**
	 * Sets {@code SET LOCK MODE TO WAIT} to the lock timeout, or to the statement
	 * timeout when that is shorter: the JDBC query timeout ends a statement only
	 * after a wait for a lock is over, so a lock wait is bounded by the lock mode
	 * alone. A lock wait longer than the statement timeout therefore fails as a
	 * lock timeout.
	 */
	@Override
	public void setTimeouts(Connection connection, Duration lockTimeout, Duration statementTimeout)
			throws SQLException {
		if (lockTimeout != null && statementTimeout != null && !statementTimeout.isNegative()
				&& !statementTimeout.isZero() && statementTimeout.compareTo(lockTimeout) < 0) {
			lockTimeout = statementTimeout;
		}
		if (lockTimeout != null) {
			long secs = lockTimeout.isZero() || lockTimeout.isNegative() ? 0L : seconds(lockTimeout);
			try (Statement st = connection.createStatement()) {
				if (secs <= 0L) {
					st.execute("SET LOCK MODE TO NOT WAIT");
				} else {
					st.execute("SET LOCK MODE TO WAIT " + secs);
				}
			}
			changedLockMode.put(connection, Boolean.TRUE);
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
	public void transactionEnded(Connection connection) {
		releaseLocks(connection);
	}

	@Override
	public void runEnded(Connection connection) throws SQLException {
		releaseLocks(connection);
		Set<String> session = sessionLocks.remove(connection);
		if (session != null) {
			synchronized (session) {
				for (String key : session) {
					LOCAL_LOCKS.remove(key, connection);
				}
			}
		}
		if (changedLockMode.remove(connection) != null) {
			try (Statement st = connection.createStatement()) {
				st.execute("SET LOCK MODE TO NOT WAIT");
			}
		}
	}

	@Override
	public boolean tryLock(Connection connection, TableIdentity parent) {
		return acquireLocalLock(connection, lockKey(connection, parent));
	}

	/**
	 * Takes the same in-JVM run lock as {@link #tryLock}, held over the
	 * transactions of the session until {@link #unlockSession} or
	 * {@link #runEnded}; {@link #transactionEnded} does not release it.
	 */
	@Override
	public boolean tryLockSession(Connection connection, TableIdentity table) {
		String key = lockKey(connection, table);
		Set<String> held = sessionLocks.computeIfAbsent(connection,
				c -> Collections.synchronizedSet(new LinkedHashSet<>()));
		while (true) {
			Connection existing = LOCAL_LOCKS.putIfAbsent(key, connection);
			if (existing == null || existing == connection) {
				held.add(key);
				return true;
			}
			if (isClosedQuietly(existing) && LOCAL_LOCKS.remove(key, existing)) {
				continue;
			}
			return false;
		}
	}

	@Override
	public boolean unlockSession(Connection connection, TableIdentity table) {
		Set<String> held = sessionLocks.get(connection);
		String key = lockKey(connection, table);
		if (held == null || !held.remove(key)) {
			return false;
		}
		Set<String> transactionLocks = heldLocks.get(connection);
		if (transactionLocks == null || !transactionLocks.contains(key)) {
			LOCAL_LOCKS.remove(key, connection);
		}
		return true;
	}

	/**
	 * {@code SET LOCK MODE} and the query timeout already last for the session:
	 * this sets the lock mode, which {@link #runEnded} puts back to
	 * {@code NOT WAIT}, the default of a session, and saves nothing.
	 */
	@Override
	public Map<String, String> setSessionTimeouts(Connection connection, Duration lockTimeout,
			Duration statementTimeout) throws SQLException {
		setTimeouts(connection, lockTimeout, statementTimeout);
		return Map.of();
	}

	@Override
	public boolean restoreSessionSettings(Connection connection, Map<String, String> settings) {
		return true;
	}

	@Override
	public boolean lock(Connection connection, TableIdentity parent, Duration wait) {
		String key = lockKey(connection, parent);
		if (acquireLocalLock(connection, key)) {
			return true;
		}
		if (wait == null || wait.isZero() || wait.isNegative()) {
			return false;
		}
		long deadline = System.nanoTime() + wait.toNanos();
		while (System.nanoTime() < deadline) {
			try {
				Thread.sleep(25L);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				return false;
			}
			if (acquireLocalLock(connection, key)) {
				return true;
			}
		}
		return false;
	}

	@Override
	public PermissionCheck checkPermissions(Connection connection, TableIdentity parent, String partitionSchemaName)
			throws SQLException {
		String user = currentUser(connection);
		if (CommonUtils.isEmpty(user)) {
			return new PermissionCheck(PermissionCheck.Result.UNKNOWN, "Could not determine current Informix USER");
		}
		if (isDbaOrOwner(connection, user, parent.schemaName()) || hasAlterOnTable(connection, user, parent.id())) {
			return PermissionCheck.granted();
		}
		return new PermissionCheck(PermissionCheck.Result.DENIED,
				"User " + user + " lacks ALTER privilege on " + parent.schemaName() + "." + parent.tableName());
	}

	@Override
	public PermissionCheck checkDetachPermissions(Connection connection, TableIdentity parent,
			String partitionSchemaName) throws SQLException {
		String user = currentUser(connection);
		if (CommonUtils.isEmpty(user)) {
			return new PermissionCheck(PermissionCheck.Result.UNKNOWN, "Could not determine current Informix USER");
		}
		if (isDba(connection, user)) {
			return PermissionCheck.granted();
		}
		List<String> missing = new ArrayList<>();
		if (!user.equals(parent.schemaName()) && !hasAlterOnTable(connection, user, parent.id())) {
			missing.add("ALTER on " + parent.schemaName() + "." + parent.tableName());
		}
		if (!hasResourcePrivilege(connection, user)) {
			missing.add("RESOURCE privilege to create detached table");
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
					"Informix does not support moving tables across owners");
		}
		Map<Long, TableState> states = tablesById(connection, List.of(tableId));
		TableState state = states.get(tableId);
		if (state == null) {
			return PermissionCheck.granted();
		}
		String user = currentUser(connection);
		if (CommonUtils.isEmpty(user)) {
			return new PermissionCheck(PermissionCheck.Result.UNKNOWN, "Could not determine current Informix USER");
		}
		if (isDbaOrOwner(connection, user, state.schemaName())) {
			return PermissionCheck.granted();
		}
		return new PermissionCheck(PermissionCheck.Result.DENIED,
				"User " + user + " does not own " + state.schemaName() + "." + state.name() + " and is not a DBA");
	}

	@Override
	public Instant currentTime(Connection connection) throws SQLException {
		try (Statement st = connection.createStatement();
				ResultSet rs = st.executeQuery("SELECT DBINFO('utc_current') FROM sysmaster:sysdual")) {
			if (rs.next()) {
				long epochSeconds = rs.getLong(1);
				if (!rs.wasNull()) {
					return Instant.ofEpochSecond(epochSeconds);
				}
			}
		}
		throw new SQLException("DBINFO('utc_current') returned no value");
	}

	@Override
	public PartitionState partitionState(Connection connection, TableIdentity parent, String schemaName,
			String tableName) throws SQLException {
		try (PreparedStatement ps = connection.prepareStatement(
				"SELECT 1 FROM \"informix\".sysfragments" + " WHERE tabid = ? AND fragtype = 'T' AND partition = ?")) {
			ps.setLong(1, parent.id());
			ps.setString(2, tableName);
			try (ResultSet rs = ps.executeQuery()) {
				if (rs.next()) {
					return new PartitionState(0L, PartitionState.Kind.ATTACHED);
				}
			}
		}
		String targetOwner = CommonUtils.isEmpty(schemaName) ? parent.schemaName() : schemaName;
		try (PreparedStatement ps = connection.prepareStatement(
				"SELECT tabid FROM \"informix\".systables" + " WHERE owner = ? AND tabname = ? AND tabtype = 'T'")) {
			ps.setString(1, targetOwner);
			ps.setString(2, tableName);
			try (ResultSet rs = ps.executeQuery()) {
				if (rs.next()) {
					return new PartitionState(rs.getLong(1), PartitionState.Kind.DETACHED);
				}
			}
		}
		return PartitionState.missing();
	}

	@Override
	public Map<Long, TableState> tablesById(Connection connection, Collection<Long> ids) throws SQLException {
		if (ids == null || ids.isEmpty()) {
			return Map.of();
		}
		List<Long> uniqueIds = new ArrayList<>(new LinkedHashSet<>(ids));
		String placeholders = String.join(", ", Collections.nCopies(uniqueIds.size(), "?"));
		String sql = "SELECT t.tabid, TRIM(t.owner), t.tabname, t.tabtype,"
				+ " (SELECT COUNT(*) FROM \"informix\".sysinherits h"
				+ " WHERE h.class = 'T' AND (h.child = t.tabid OR h.parent = t.tabid)) AS inherit_count"
				+ " FROM \"informix\".systables t" + " WHERE t.tabid IN (" + placeholders + ")";
		Map<Long, TableState> result = new LinkedHashMap<>();
		try (PreparedStatement ps = connection.prepareStatement(sql)) {
			for (int i = 0; i < uniqueIds.size(); i++) {
				ps.setLong(i + 1, uniqueIds.get(i));
			}
			try (ResultSet rs = ps.executeQuery()) {
				while (rs.next()) {
					long tabid = rs.getLong(1);
					String owner = rs.getString(2);
					String name = rs.getString(3);
					String tabtype = rs.getString(4);
					boolean ordinary = "T".equalsIgnoreCase(tabtype != null ? tabtype.trim() : "");
					boolean inheritance = rs.getInt(5) > 0;
					result.put(tabid, new TableState(tabid, owner, name, ordinary, false, inheritance));
				}
			}
		}
		return result;
	}

	@Override
	public void lockTable(Connection connection, String schemaName, String tableName) throws SQLException {
		String target = CommonUtils.isEmpty(schemaName) ? InformixPartitionDdlFactory.quote(tableName)
				: InformixPartitionDdlFactory.quote(schemaName) + "." + InformixPartitionDdlFactory.quote(tableName);
		try (Statement st = connection.createStatement()) {
			st.execute("LOCK TABLE " + target + " IN EXCLUSIVE MODE");
		}
	}

	@Override
	public FailureKind classify(SQLException e) {
		if (e == null) {
			return FailureKind.OTHER;
		}
		for (Throwable t = e; t != null; t = t.getCause()) {
			if (t instanceof SQLTransientConnectionException || t instanceof SQLNonTransientConnectionException) {
				return FailureKind.CONNECTION;
			}
			if (t instanceof SQLException sqlEx) {
				int code = sqlEx.getErrorCode();
				if (LOCK_ERROR_CODES.contains(code)) {
					return FailureKind.LOCK_TIMEOUT;
				}
				if (code == SQLCODE_STATEMENT_INTERRUPTED || code == SQLCODE_QUERY_TIMEOUT) {
					return FailureKind.STATEMENT_TIMEOUT;
				}
				if (CONNECTION_ERROR_CODES.contains(code)) {
					return FailureKind.CONNECTION;
				}
				String state = sqlEx.getSQLState();
				if (state != null && state.startsWith("08")) {
					return FailureKind.CONNECTION;
				}
			}
		}
		return FailureKind.DDL_ERROR;
	}

	private boolean isDbaOrOwner(Connection connection, String user, String owner) throws SQLException {
		if (owner != null && owner.equals(user)) {
			return true;
		}
		return isDba(connection, user);
	}

	private boolean isDba(Connection connection, String user) throws SQLException {
		if ("informix".equals(user)) {
			return true;
		}
		try (PreparedStatement ps = connection
				.prepareStatement("SELECT usertype FROM \"informix\".sysusers WHERE username = ?")) {
			ps.setString(1, user);
			try (ResultSet rs = ps.executeQuery()) {
				if (rs.next()) {
					String type = rs.getString(1);
					return type != null && "D".equalsIgnoreCase(type.trim());
				}
			}
		}
		return false;
	}

	private boolean hasResourcePrivilege(Connection connection, String user) throws SQLException {
		if ("informix".equals(user)) {
			return true;
		}
		try (PreparedStatement ps = connection
				.prepareStatement("SELECT usertype FROM \"informix\".sysusers WHERE username IN (?, 'public')")) {
			ps.setString(1, user);
			try (ResultSet rs = ps.executeQuery()) {
				while (rs.next()) {
					String type = rs.getString(1);
					if (type != null) {
						String trimmed = type.trim();
						if ("D".equalsIgnoreCase(trimmed) || "R".equalsIgnoreCase(trimmed)) {
							return true;
						}
					}
				}
			}
		}
		return false;
	}

	private boolean hasAlterOnTable(Connection connection, String user, long tabid) throws SQLException {
		try (PreparedStatement ps = connection.prepareStatement(
				"SELECT tabauth FROM \"informix\".systabauth" + " WHERE tabid = ? AND grantee IN (?, 'public')")) {
			ps.setLong(1, tabid);
			ps.setString(2, user);
			try (ResultSet rs = ps.executeQuery()) {
				while (rs.next()) {
					String tabauth = rs.getString(1);
					// Informix tabauth 9-char mask: su-idxar- (index 6 = alter 'a'/'A')
					if (tabauth != null && tabauth.length() >= 7) {
						char alterChar = tabauth.charAt(6);
						if (alterChar == 'a' || alterChar == 'A') {
							return true;
						}
					}
				}
			}
		}
		return false;
	}

	private static String currentUser(Connection connection) throws SQLException {
		try (Statement st = connection.createStatement();
				ResultSet rs = st.executeQuery("SELECT TRIM(USER) FROM sysmaster:sysdual")) {
			return rs.next() ? rs.getString(1) : null;
		}
	}

	private boolean acquireLocalLock(Connection connection, String key) {
		while (true) {
			Connection existing = LOCAL_LOCKS.putIfAbsent(key, connection);
			if (existing == null || existing == connection) {
				heldLocks.computeIfAbsent(connection, c -> Collections.synchronizedSet(new LinkedHashSet<>())).add(key);
				return true;
			}
			if (isClosedQuietly(existing)) {
				if (LOCAL_LOCKS.remove(key, existing)) {
					continue;
				}
			}
			return false;
		}
	}

	private void releaseLocks(Connection connection) {
		Set<String> keys = heldLocks.remove(connection);
		if (keys == null) {
			return;
		}
		Set<String> session = sessionLocks.getOrDefault(connection, Set.of());
		synchronized (keys) {
			for (String key : keys) {
				// a session lock of the same key stays held
				if (!session.contains(key)) {
					LOCAL_LOCKS.remove(key, connection);
				}
			}
		}
	}

	private String lockKey(Connection connection, TableIdentity parent) {
		DatabaseIdentity id = identify(connection);
		String dbId = id.systemIdentifier() != null ? id.systemIdentifier() + ":" + id.databaseName() : "informix";
		return dbId + ":" + parent.id();
	}

	/**
	 * @see RunLockHolders#isClosed(Connection)
	 */
	private static boolean isClosedQuietly(Connection connection) {
		return RunLockHolders.isClosed(connection);
	}

	private static long seconds(Duration duration) {
		long millis = duration.toMillis();
		if (millis <= 0L) {
			return 0L;
		}
		return Math.max(1L, (millis + 999L) / 1000L);
	}
}
