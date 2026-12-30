/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.saphana.partition;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLNonTransientConnectionException;
import java.sql.SQLTransientConnectionException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Calendar;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import java.util.concurrent.ConcurrentHashMap;

import dev.sqlapp.data.db.dialect.saphana.metadata.SapHanaTableReader;
import dev.sqlapp.data.db.maintenance.DatabaseIdentity;
import dev.sqlapp.data.db.maintenance.RunLockHolders;
import dev.sqlapp.data.db.maintenance.TableIdentity;
import dev.sqlapp.data.db.maintenance.partition.PartitionApplySupport;
import dev.sqlapp.data.db.maintenance.partition.PartitionKey;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.PartitioningType;
import dev.sqlapp.data.schemas.Table;

/**
 * Database operations of applying partition maintenance on SAP HANA 2.0+.
 * <ul>
 * <li>Identity: {@code SYSTEM_ID} and {@code DATABASE_NAME} from
 * {@code SYS.M_DATABASE}.</li>
 * <li>Parent identity: {@code TABLES.TABLE_OID} of the partitioned column
 * table.</li>
 * <li>Run lock: SAP HANA 2.0 has no server-side named advisory lock, so an
 * in-JVM cooperative lock keyed by database identity and {@code TABLE_OID} is
 * used (closed/aborted connections release their locks automatically).</li>
 * <li>Timeouts: {@code SET TRANSACTION LOCK WAIT TIMEOUT <ms>} for lock waits
 * and JDBC {@code queryTimeout} for statement timeouts.</li>
 * <li>Permissions: schema owner ({@code SCHEMAS.SCHEMA_OWNER = CURRENT_USER})
 * or {@code ALTER} privilege on the table or schema in
 * {@code EFFECTIVE_PRIVILEGES}.</li>
 * </ul>
 */
public class SapHanaPartitionApplySupport implements PartitionApplySupport {

	private static final int HANA_LOCK_WAIT_TIMEOUT = 131;
	private static final int HANA_DEADLOCK = 133;
	private static final int HANA_REQUEST_CANCELLED = 139;
	private static final int HANA_RESOURCE_BUSY_NOWAIT = 146;
	private static final int HANA_STATEMENT_TIMEOUT = 613;
	private static final int HANA_CLIENT_CONNECTION_FAILED = -10709;
	private static final int HANA_CLIENT_RECV_FAILED = -10807;
	private static final int HANA_CLIENT_SESSION_NOT_CONNECTED = -10821;

	/** Cooperative in-JVM locks: lock key -> owning connection. */
	private static final ConcurrentHashMap<String, Connection> LOCAL_LOCKS = new ConcurrentHashMap<>();

	/** Lock keys held by each connection. */
	private final Map<Connection, Set<String>> heldLocks = Collections.synchronizedMap(new IdentityHashMap<>());

	/**
	 * Lock keys held by each connection over its transactions; see
	 * {@link #tryLockSession}.
	 */
	private final Map<Connection, Set<String>> sessionLocks = Collections.synchronizedMap(new IdentityHashMap<>());

	/**
	 * The SAP HANA driver does not support {@code abort} and reports a lost
	 * connection as open. DDL commits on its own, so close has nothing to commit.
	 */
	@Override
	public boolean isCloseSafeWithoutAbort() {
		return true;
	}

	@Override
	public DatabaseIdentity identify(Connection connection) {
		try (Statement statement = connection.createStatement();
				ResultSet rs = statement.executeQuery("SELECT SYSTEM_ID, DATABASE_NAME FROM SYS.M_DATABASE")) {
			if (rs.next()) {
				String systemId = rs.getString(1);
				String dbName = rs.getString(2);
				if (systemId != null && !systemId.isBlank() && dbName != null && !dbName.isBlank()) {
					return new DatabaseIdentity("saphana:" + systemId, dbName, dbName);
				}
			}
		} catch (SQLException e) {
			return DatabaseIdentity.UNKNOWN;
		}
		return DatabaseIdentity.UNKNOWN;
	}

	@Override
	public String applyProblem(Connection connection) throws SQLException {
		int major = connection.getMetaData().getDatabaseMajorVersion();
		if (major < 2) {
			return "SAP HANA partition maintenance requires SAP HANA 2.0 or later: "
					+ connection.getMetaData().getDatabaseProductVersion();
		}
		return null;
	}

	@Override
	public TableIdentity resolveTable(Connection connection, String schemaName, String tableName) throws SQLException {
		if (schemaName == null || tableName == null) {
			return null;
		}
		try (PreparedStatement ps = connection.prepareStatement(
				"SELECT t.TABLE_OID, t.SCHEMA_NAME, t.TABLE_NAME FROM TABLES t"
						+ " WHERE t.SCHEMA_NAME = ? AND t.TABLE_NAME = ?")) {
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
		String qualified = quoteIdentifier(schemaName) + "." + quoteIdentifier(tableName);
		boolean hasRow;
		try (Statement st = connection.createStatement();
				ResultSet rs = st.executeQuery("SELECT 1 FROM " + qualified + " LIMIT 1")) {
			hasRow = rs.next();
		}
		if (!hasRow) {
			return EmptyTableCheck.ofEmpty();
		}
		Long approxRows = null;
		try (PreparedStatement ps = connection
				.prepareStatement("SELECT RECORD_COUNT FROM M_TABLES WHERE SCHEMA_NAME = ? AND TABLE_NAME = ?")) {
			ps.setString(1, schemaName);
			ps.setString(2, tableName);
			try (ResultSet rs = ps.executeQuery()) {
				if (rs.next()) {
					long rows = rs.getLong(1);
					if (!rs.wasNull()) {
						approxRows = rows;
					}
				}
			}
		} catch (SQLException ignored) {
		}
		return EmptyTableCheck.notEmpty(approxRows);
	}

	@Override
	public void lockTable(Connection connection, String schemaName, String tableName) throws SQLException {
		String qualified = quoteIdentifier(schemaName) + "." + quoteIdentifier(tableName);
		try (Statement st = connection.createStatement()) {
			st.execute("LOCK TABLE " + qualified + " IN EXCLUSIVE MODE");
		}
	}

	private static String quoteIdentifier(String name) {
		return "\"" + name.replace("\"", "\"\"") + "\"";
	}

	@Override
	public void setTimeouts(Connection connection, Duration lockTimeout, Duration statementTimeout)
			throws SQLException {
		if (lockTimeout != null) {
			long millis = Math.max(0L, Math.min(86_400_000L, lockTimeout.toMillis()));
			try (Statement st = connection.createStatement()) {
				st.execute("SET TRANSACTION LOCK WAIT TIMEOUT " + millis);
			}
		}
	}

	@Override
	public int queryTimeoutSeconds(Duration statementTimeout) {
		if (statementTimeout == null) {
			return 0;
		}
		long seconds = Math.max(1L, (statementTimeout.toMillis() + 999L) / 1000L);
		return (int) Math.min(Integer.MAX_VALUE, seconds);
	}

	@Override
	public boolean tryLock(Connection connection, TableIdentity parent) throws SQLException {
		return acquireLocalLock(connection, lockKey(connection, parent));
	}

	@Override
	public boolean lock(Connection connection, TableIdentity parent, Duration wait) throws SQLException {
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
	public void transactionEnded(Connection connection) {
		releaseLocks(connection);
	}

	@Override
	public void runEnded(Connection connection) {
		releaseLocks(connection);
		Set<String> keys = sessionLocks.remove(connection);
		if (keys != null) {
			synchronized (keys) {
				for (String key : keys) {
					LOCAL_LOCKS.remove(key, connection);
				}
			}
		}
	}

	/**
	 * Takes the same in-JVM run lock as {@link #tryLock}, held over the
	 * transactions of the session until {@link #unlockSession} or
	 * {@link #runEnded}; {@link #transactionEnded} does not release it.
	 */
	@Override
	public boolean tryLockSession(Connection connection, TableIdentity table) throws SQLException {
		String key = lockKey(connection, table);
		Set<String> held = sessionLocks.computeIfAbsent(connection,
				c -> Collections.synchronizedSet(new LinkedHashSet<>()));
		if (held.contains(key)) {
			return true;
		}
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
	public boolean unlockSession(Connection connection, TableIdentity table) throws SQLException {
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

	@Override
	public PermissionCheck checkPermissions(Connection connection, TableIdentity parent, String partitionSchemaName)
			throws SQLException {
		String currentUser = queryString(connection, "SELECT CURRENT_USER FROM DUMMY");
		if (currentUser == null || currentUser.isBlank()) {
			return new PermissionCheck(PermissionCheck.Result.UNKNOWN, "Could not determine CURRENT_USER");
		}
		try (PreparedStatement ps = connection
				.prepareStatement("SELECT SCHEMA_OWNER FROM SCHEMAS WHERE SCHEMA_NAME = ?")) {
			ps.setString(1, parent.schemaName());
			try (ResultSet rs = ps.executeQuery()) {
				if (rs.next() && currentUser.equals(rs.getString(1))) {
					return PermissionCheck.granted();
				}
			}
		} catch (SQLException e) {
			return new PermissionCheck(PermissionCheck.Result.UNKNOWN, e.getMessage());
		}
		try (PreparedStatement ps = connection
				.prepareStatement("SELECT 1 FROM EFFECTIVE_PRIVILEGES WHERE USER_NAME = CURRENT_USER AND ("
						+ "(OBJECT_TYPE = 'TABLE' AND SCHEMA_NAME = ? AND OBJECT_NAME = ? AND PRIVILEGE = 'ALTER')"
						+ " OR (OBJECT_TYPE = 'SCHEMA' AND SCHEMA_NAME = ? AND PRIVILEGE = 'ALTER')" + ") LIMIT 1")) {
			ps.setString(1, parent.schemaName());
			ps.setString(2, parent.tableName());
			ps.setString(3, parent.schemaName());
			try (ResultSet rs = ps.executeQuery()) {
				if (rs.next()) {
					return PermissionCheck.granted();
				}
			}
		} catch (SQLException e) {
			return new PermissionCheck(PermissionCheck.Result.UNKNOWN, e.getMessage());
		}
		return new PermissionCheck(PermissionCheck.Result.DENIED, "User " + currentUser + " does not own schema "
				+ parent.schemaName() + " and lacks ALTER on " + parent.schemaName() + "." + parent.tableName());
	}

	@Override
	public PermissionCheck checkDetachPermissions(Connection connection, TableIdentity parent,
			String partitionSchemaName) {
		return new PermissionCheck(PermissionCheck.Result.DENIED, "SAP HANA 2.0 does not support detaching partitions");
	}

	@Override
	public Instant currentTime(Connection connection) throws SQLException {
		try (Statement st = connection.createStatement();
				ResultSet rs = st.executeQuery("SELECT CURRENT_UTCTIMESTAMP FROM DUMMY")) {
			if (rs.next()) {
				try {
					LocalDateTime ldt = rs.getObject(1, LocalDateTime.class);
					if (ldt != null) {
						return ldt.toInstant(ZoneOffset.UTC);
					}
				} catch (SQLException | AbstractMethodError ignored) {
				}
				Timestamp ts = rs.getTimestamp(1, Calendar.getInstance(TimeZone.getTimeZone("UTC")));
				if (ts != null) {
					return ts.toInstant();
				}
			}
		}
		throw new SQLException("SELECT CURRENT_UTCTIMESTAMP FROM DUMMY returned no rows");
	}

	@Override
	public PartitionState partitionState(Connection connection, TableIdentity parent, String schemaName,
			String tableName) throws SQLException {
		int level1;
		try {
			level1 = Integer.parseInt(tableName);
		} catch (NumberFormatException e) {
			return PartitionState.missing();
		}
		try (PreparedStatement ps = connection
				.prepareStatement("SELECT MIN(PART_ID) FROM TABLE_PARTITIONS WHERE SCHEMA_NAME = ? AND TABLE_NAME = ?"
						+ " AND LEVEL_1_PARTITION = ?")) {
			ps.setString(1, parent.schemaName());
			ps.setString(2, parent.tableName());
			ps.setInt(3, level1);
			try (ResultSet rs = ps.executeQuery()) {
				if (rs.next()) {
					long partId = rs.getLong(1);
					if (!rs.wasNull()) {
						return new PartitionState(partId, PartitionState.Kind.ATTACHED);
					}
				}
			}
		}
		return PartitionState.missing();
	}

	@Override
	public PartitionKey resolveKey(Connection connection, String schemaName, String tableName) throws SQLException {
		Table table = new Table(tableName);
		table.setSchemaName(schemaName);
		try (PreparedStatement ps = connection
				.prepareStatement("SELECT LEVEL_1_TYPE, LEVEL_1_EXPRESSION, LEVEL_2_TYPE FROM PARTITIONED_TABLES"
						+ " WHERE SCHEMA_NAME = ? AND TABLE_NAME = ?")) {
			ps.setString(1, schemaName);
			ps.setString(2, tableName);
			try (ResultSet rs = ps.executeQuery()) {
				if (!rs.next()) {
					throw new PartitionKey.UnsupportedKeyException("the table is not partitioned");
				}
				table.toPartitioning();
				table.getPartitioning().setPartitioningType(PartitioningType.parse(rs.getString(1)));
				String level2Type = rs.getString(3);
				if (level2Type != null && !level2Type.isBlank()) {
					table.getPartitioning().setSubPartitioningType(PartitioningType.parse(level2Type));
				}
				for (String token : SapHanaTableReader.partitionColumns(rs.getString(2))) {
					if (SapHanaPartitionKeys.isExpressionToken(token)) {
						table.getPartitioning().getPartitioningColumns().addExpression(token);
					} else {
						table.getPartitioning().getPartitioningColumns().add(token);
					}
				}
			}
		}
		try (PreparedStatement ps = connection.prepareStatement(
				"SELECT COLUMN_NAME, DATA_TYPE_NAME FROM TABLE_COLUMNS WHERE SCHEMA_NAME = ? AND TABLE_NAME = ?")) {
			ps.setString(1, schemaName);
			ps.setString(2, tableName);
			try (ResultSet rs = ps.executeQuery()) {
				while (rs.next()) {
					Column column = new Column(rs.getString(1));
					column.setDataTypeName(rs.getString(2));
					table.getColumns().add(column);
				}
			}
		}
		return SapHanaPartitionKeys.recognize(table, true).toPartitionKey();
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
				if (code == HANA_LOCK_WAIT_TIMEOUT || code == HANA_DEADLOCK || code == HANA_RESOURCE_BUSY_NOWAIT) {
					return FailureKind.LOCK_TIMEOUT;
				}
				if (code == HANA_REQUEST_CANCELLED || code == HANA_STATEMENT_TIMEOUT) {
					return FailureKind.STATEMENT_TIMEOUT;
				}
				if (code == HANA_CLIENT_CONNECTION_FAILED || code == HANA_CLIENT_RECV_FAILED
						|| code == HANA_CLIENT_SESSION_NOT_CONNECTED) {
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
		String dbId = id.systemIdentifier() != null ? id.systemIdentifier() + ":" + id.databaseName() : "saphana";
		return dbId + ":" + parent.id();
	}

	/**
	 * @see RunLockHolders#isClosed(Connection)
	 */
	private static boolean isClosedQuietly(Connection connection) {
		return RunLockHolders.isClosed(connection);
	}

	private static String queryString(Connection connection, String sql) throws SQLException {
		try (Statement st = connection.createStatement(); ResultSet rs = st.executeQuery(sql)) {
			return rs.next() ? rs.getString(1) : null;
		}
	}
}
