/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.oracle.partition;

import java.sql.CallableStatement;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLNonTransientConnectionException;
import java.sql.SQLTransientConnectionException;
import java.sql.Statement;
import java.sql.Types;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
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
import dev.sqlapp.data.db.maintenance.partition.PartitionExpiry;
import dev.sqlapp.data.db.maintenance.partition.PartitionExpiryResult;
import dev.sqlapp.data.db.maintenance.partition.PartitionPlan;
import dev.sqlapp.data.db.maintenance.partition.PartitionPolicy;
import dev.sqlapp.data.db.maintenance.partition.PartitionRunRecorder;
import dev.sqlapp.data.db.maintenance.partition.PlannedPartition;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;

/**
 * Database operations of applying partition maintenance on Oracle 12.2+ / 18c+.
 * <ul>
 * <li>Identity: {@code SYS_CONTEXT('USERENV', 'DB_UNIQUE_NAME')} and
 * {@code CON_NAME}.</li>
 * <li>Parent identity: {@code ALL_OBJECTS.OBJECT_ID} of the partitioned
 * table.</li>
 * <li>Run lock: {@code DBMS_LOCK} when the user can execute it, as
 * {@link #isDbmsLockAvailable(Connection)} reads once per connection from
 * {@code ALL_OBJECTS}; otherwise an in-JVM cooperative lock keyed by database
 * identity and table name, which the plan reports as {@code IN_JVM_RUN_LOCK}.
 * An error of {@code DBMS_LOCK} itself is not taken as a reason to fall back:
 * it fails the operation.</li>
 * <li>Timeouts: {@code ALTER SESSION SET DDL_LOCK_TIMEOUT = <seconds>} for DDL
 * lock waits, plus JDBC {@code queryTimeout} for statements.</li>
 * <li>Detach: 3 auto-committing steps ({@code CREATE TABLE ... FOR EXCHANGE},
 * {@code EXCHANGE PARTITION}, {@code DROP PARTITION}) with state checks between
 * steps so interrupted detaches can be finished via {@code FINALIZE}.</li>
 * </ul>
 */
public class OraclePartitionApplySupport implements PartitionApplySupport {

	private static final String LOCK_PREFIX = "SQLAPP_PART_";
	private static final int ORA_RESOURCE_BUSY = 54;
	private static final int ORA_TIMEOUT_WAITING_LOCK = 4021;
	private static final int ORA_RESOURCE_BUSY_WAIT = 30006;
	private static final int ORA_USER_CANCEL = 1013;
	private static final int ORA_EOF_ON_COMM = 3113;
	private static final int ORA_NOT_CONNECTED = 3114;
	private static final int ORA_IO_ERROR = 17002;
	private static final int ORA_CLOSED_CONNECTION = 17008;

	/** Saved session DDL_LOCK_TIMEOUT by connection. */
	private final Map<Connection, Map<String, String>> savedSettings = Collections
			.synchronizedMap(new IdentityHashMap<>());

	/** JDBC query timeout for detach statements by connection. */
	private final Map<Connection, Integer> detachTimeouts = Collections.synchronizedMap(new IdentityHashMap<>());

	/** Lock timeout seconds for detach statements by connection. */
	private final Map<Connection, Long> detachLockTimeouts = Collections.synchronizedMap(new IdentityHashMap<>());

	/** Active DBMS_LOCK handles (or fallback keys) held per transaction. */
	private final Map<Connection, Set<LockToken>> heldLocks = Collections.synchronizedMap(new IdentityHashMap<>());

	/** Active DBMS_LOCK handles (or fallback keys) held for the session. */
	private final Map<Connection, Set<LockToken>> sessionLocks = Collections.synchronizedMap(new IdentityHashMap<>());

	/** Whether DBMS_LOCK can be executed, read once by connection. */
	private final Map<Connection, Boolean> dbmsLockAvailable = Collections.synchronizedMap(new IdentityHashMap<>());

	/**
	 * Fallback in-process cooperative locks when DBMS_LOCK is not granted: lock key
	 * -> owning connection.
	 */
	private static final ConcurrentHashMap<String, Connection> LOCAL_LOCKS = new ConcurrentHashMap<>();

	private record LockToken(String name, String dbmsHandle) {
	}

	@Override
	public DatabaseIdentity identify(Connection connection) {
		try (Statement statement = connection.createStatement();
				ResultSet rs = statement.executeQuery(
						"SELECT SYS_CONTEXT('USERENV', 'DB_UNIQUE_NAME'), SYS_CONTEXT('USERENV', 'CON_NAME') FROM DUAL")) {
			if (rs.next()) {
				String db = rs.getString(1);
				String con = rs.getString(2);
				if (db != null && !db.isBlank()) {
					String id = con == null || con.isBlank() ? "oracle:" + db : "oracle:" + db + ":" + con;
					return new DatabaseIdentity(id, db, "oracle");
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
		int minor = connection.getMetaData().getDatabaseMinorVersion();
		if (major < 12 || (major == 12 && minor < 2)) {
			return "Oracle partition maintenance requires Oracle 12.2 (18c dialect) or later: "
					+ connection.getMetaData().getDatabaseProductVersion();
		}
		return null;
	}

	@Override
	public TableIdentity resolveTable(Connection connection, String schemaName, String tableName) throws SQLException {
		if (schemaName == null || tableName == null) {
			return null;
		}
		String owner = resolveOwner(connection, schemaName);
		try (PreparedStatement ps = connection
				.prepareStatement("SELECT o.OBJECT_ID, o.OWNER, o.OBJECT_NAME FROM ALL_OBJECTS o"
						+ " WHERE o.OBJECT_TYPE = 'TABLE' AND UPPER(o.OWNER) = UPPER(?) AND UPPER(o.OBJECT_NAME) = UPPER(?)")) {
			ps.setString(1, owner);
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
		String owner = resolveOwner(connection, schemaName);
		String qualified = quote(owner) + "." + quote(tableName);
		boolean hasRow;
		try (Statement st = connection.createStatement();
				ResultSet rs = st.executeQuery("SELECT 1 FROM " + qualified + " FETCH FIRST 1 ROW ONLY")) {
			hasRow = rs.next();
		}
		if (!hasRow) {
			return EmptyTableCheck.ofEmpty();
		}
		Long approxRows = null;
		try (PreparedStatement ps = connection.prepareStatement(
				"SELECT NUM_ROWS FROM ALL_TABLES WHERE UPPER(OWNER) = UPPER(?) AND UPPER(TABLE_NAME) = UPPER(?)")) {
			ps.setString(1, owner);
			ps.setString(2, tableName);
			try (ResultSet rs = ps.executeQuery()) {
				if (rs.next()) {
					long rows = rs.getLong(1);
					if (!rs.wasNull()) {
						approxRows = rows;
					}
				}
			}
		}
		return EmptyTableCheck.notEmpty(approxRows);
	}

	@Override
	public void setTimeouts(Connection connection, Duration lockTimeout, Duration statementTimeout)
			throws SQLException {
		if (!savedSettings.containsKey(connection)) {
			savedSettings.put(connection, readSessionSettings(connection));
		}
		applyDdlLockTimeout(connection, lockTimeout);
	}

	@Override
	public int queryTimeoutSeconds(Duration statementTimeout) {
		return statementTimeout == null ? 0 : (int) Math.min(Integer.MAX_VALUE, seconds(statementTimeout));
	}

	@Override
	public Map<String, String> setSessionTimeouts(Connection connection, Duration lockTimeout,
			Duration statementTimeout) throws SQLException {
		Map<String, String> previous = readSessionSettings(connection);
		applyDdlLockTimeout(connection, lockTimeout);
		if (lockTimeout != null) {
			detachLockTimeouts.put(connection, Math.min(1_000_000L, seconds(lockTimeout)));
		} else {
			detachLockTimeouts.remove(connection);
		}
		if (statementTimeout != null) {
			detachTimeouts.put(connection, queryTimeoutSeconds(statementTimeout));
		} else {
			detachTimeouts.remove(connection);
		}
		return previous;
	}

	@Override
	public boolean restoreSessionSettings(Connection connection, Map<String, String> settings) throws SQLException {
		detachTimeouts.remove(connection);
		detachLockTimeouts.remove(connection);
		if (settings == null || settings.isEmpty()) {
			return true;
		}
		String ddlLockTimeout = settings.get("DDL_LOCK_TIMEOUT");
		if (ddlLockTimeout != null) {
			int value = Integer.parseInt(ddlLockTimeout);
			try (Statement st = connection.createStatement()) {
				st.execute("ALTER SESSION SET DDL_LOCK_TIMEOUT = " + Math.max(0, Math.min(1_000_000, value)));
			}
		}
		return true;
	}

	@Override
	public void transactionEnded(Connection connection) throws SQLException {
		releaseLocks(connection, heldLocks);
	}

	@Override
	public void runEnded(Connection connection) throws SQLException {
		detachTimeouts.remove(connection);
		detachLockTimeouts.remove(connection);
		Map<String, String> saved = savedSettings.remove(connection);
		try {
			if (saved != null) {
				restoreSessionSettings(connection, saved);
			}
		} finally {
			// every lock is released even when an earlier step fails
			try {
				releaseLocks(connection, heldLocks);
			} finally {
				releaseLocks(connection, sessionLocks);
			}
		}
		dbmsLockAvailable.remove(connection);
	}

	@Override
	public boolean tryLock(Connection connection, TableIdentity parent) throws SQLException {
		return acquireLock(connection, parent, 0, heldLocks);
	}

	@Override
	public boolean lock(Connection connection, TableIdentity parent, Duration wait) throws SQLException {
		int waitSeconds = wait == null ? 0 : (int) Math.min(Integer.MAX_VALUE, seconds(wait));
		return acquireLock(connection, parent, waitSeconds, heldLocks);
	}

	@Override
	public boolean tryLockSession(Connection connection, TableIdentity parent) throws SQLException {
		return acquireLock(connection, parent, 0, sessionLocks);
	}

	@Override
	public boolean unlockSession(Connection connection, TableIdentity parent) throws SQLException {
		String key = lockKey(connection, parent);
		Set<LockToken> tokens = sessionLocks.get(connection);
		if (tokens == null) {
			return false;
		}
		LockToken found = null;
		synchronized (tokens) {
			for (LockToken token : tokens) {
				if (token.name().equals(key)) {
					found = token;
					break;
				}
			}
			if (found != null) {
				tokens.remove(found);
			}
		}
		if (found == null) {
			return false;
		}
		// a lock that is not released is reported, so that the connection is discarded
		return releaseToken(connection, found);
	}

	@Override
	public PermissionCheck checkPermissions(Connection connection, TableIdentity parent, String partitionSchemaName)
			throws SQLException {
		return checkTablePrivilege(connection, parent.schemaName(), "ALTER ANY TABLE");
	}

	@Override
	public PermissionCheck checkDetachPermissions(Connection connection, TableIdentity parent,
			String partitionSchemaName) throws SQLException {
		PermissionCheck alter = checkTablePrivilege(connection, parent.schemaName(), "ALTER ANY TABLE");
		if (alter.result() != PermissionCheck.Result.GRANTED) {
			return alter;
		}
		PermissionCheck create = checkTablePrivilege(connection,
				partitionSchemaName != null ? partitionSchemaName : parent.schemaName(), "CREATE ANY TABLE");
		if (create.result() != PermissionCheck.Result.GRANTED) {
			return create;
		}
		return checkLockTablePrivilege(connection, parent.schemaName(), parent.tableName());
	}

	@Override
	public PermissionCheck checkExpiryPermissions(Connection connection, TableIdentity parent, PartitionPolicy policy,
			String partitionSchemaName) throws SQLException {
		if (policy == null || policy.expiry() == null
				|| policy.expiry().action() != PartitionExpiry.Action.DROP_PARTITION) {
			return checkDetachPermissions(connection, parent, partitionSchemaName);
		}
		return checkTablePrivilege(connection, parent.schemaName(), "ALTER ANY TABLE");
	}

	@Override
	public String validateBeforeExpiry(Connection connection, TableIdentity parent, PartitionPolicy policy,
			PartitionPlan plan, PlannedPartition target) throws SQLException {
		if (policy == null || policy.expiry() == null
				|| policy.expiry().action() != PartitionExpiry.Action.DROP_PARTITION) {
			return null;
		}
		try (PreparedStatement ps = connection.prepareStatement(
				"SELECT COUNT(*) FROM ALL_TAB_PARTITIONS WHERE UPPER(TABLE_OWNER) = UPPER(?) AND UPPER(TABLE_NAME) = UPPER(?)")) {
			ps.setString(1, parent.schemaName());
			ps.setString(2, parent.tableName());
			try (ResultSet rs = ps.executeQuery()) {
				if (rs.next() && rs.getInt(1) <= 1) {
					return "Cannot drop the only remaining partition " + target.name() + " on " + parent.schemaName()
							+ "." + parent.tableName();
				}
			}
		}
		return null;
	}

	@Override
	public void executeExpiry(Connection connection, TableIdentity parent, PartitionExpiry.Action action,
			PlannedPartition expiry, Duration lockTimeout, Duration statementTimeout, List<String> executed)
			throws SQLException {
		if (action != PartitionExpiry.Action.DROP_PARTITION) {
			PartitionApplySupport.super.executeExpiry(connection, parent, action, expiry, lockTimeout,
					statementTimeout, executed);
			return;
		}
		if (expiry.sql().isEmpty()) {
			throw new SQLException("No SQL generated for Oracle DROP_PARTITION of " + expiry.name());
		}
		Integer timeout = detachTimeouts.get(connection);
		int querySecs = timeout != null && timeout > 0 ? timeout : queryTimeoutSeconds(statementTimeout);
		for (SqlOperation op : expiry.sql()) {
			try (Statement st = connection.createStatement()) {
				if (querySecs > 0) {
					st.setQueryTimeout(querySecs);
				}
				st.execute(op.getSqlText());
			}
			executed.add(op.getSqlText());
		}
	}

	@Override
	public PartitionExpiryResult.Status verifyAutoExpiry(Connection connection, TableIdentity parent,
			PartitionExpiry.Action action, PartitionRunRecorder.DetachTarget target, boolean uncertain)
			throws SQLException {
		if (action != PartitionExpiry.Action.DROP_PARTITION
				|| partitionExists(connection, parent.schemaName(), parent.tableName(), target.name())) {
			return PartitionExpiryResult.Status.NEEDS_REVIEW;
		}
		return uncertain ? PartitionExpiryResult.Status.VERIFIED_APPLIED : PartitionExpiryResult.Status.APPLIED;
	}

	@Override
	public PermissionCheck checkRetirePermissions(Connection connection, long tableId, String archiveSchemaName)
			throws SQLException {
		if (archiveSchemaName != null) {
			return new PermissionCheck(PermissionCheck.Result.DENIED,
					"Oracle does not support moving tables across schemas");
		}
		Map<Long, TableState> states = tablesById(connection, List.of(tableId));
		TableState state = states.get(tableId);
		if (state == null) {
			return PermissionCheck.granted();
		}
		return checkTablePrivilege(connection, state.schemaName(), "DROP ANY TABLE");
	}

	@Override
	public Instant currentTime(Connection connection) throws SQLException {
		try (Statement st = connection.createStatement();
				ResultSet rs = st.executeQuery("SELECT SYSTIMESTAMP FROM DUAL")) {
			if (rs.next()) {
				try {
					OffsetDateTime odt = rs.getObject(1, OffsetDateTime.class);
					if (odt != null) {
						return odt.toInstant();
					}
				} catch (SQLException | AbstractMethodError ignored) {
				}
				return rs.getTimestamp(1).toInstant();
			}
		}
		throw new SQLException("SELECT SYSTIMESTAMP FROM DUAL returned no rows");
	}

	@Override
	public PartitionState partitionState(Connection connection, TableIdentity parent, String schemaName,
			String tableName) throws SQLException {
		String owner = schemaName != null ? schemaName : parent.schemaName();
		Long partitionSegmentId = findPartitionSegmentId(connection, parent.schemaName(), parent.tableName(),
				tableName);
		boolean partitionExists = partitionExists(connection, parent.schemaName(), parent.tableName(), tableName);
		boolean tableExists = standaloneTableExists(connection, owner, tableName);
		Long tableSegmentId = tableExists ? findStandaloneTableSegmentId(connection, owner, tableName) : null;
		if (partitionExists && tableExists) {
			// The partition existed before CREATE TABLE ... FOR EXCHANGE allocated the
			// newer staging table, so the original segment ID is the smaller of the two
			// both before and after EXCHANGE PARTITION swaps them (including when empty).
			Long id = partitionSegmentId != null && tableSegmentId != null
					? Math.min(partitionSegmentId, tableSegmentId)
					: (partitionSegmentId != null ? partitionSegmentId : tableSegmentId);
			return new PartitionState(id, PartitionState.Kind.DETACH_PENDING);
		}
		if (partitionExists) {
			return new PartitionState(partitionSegmentId, PartitionState.Kind.ATTACHED);
		}
		if (tableExists) {
			return new PartitionState(tableSegmentId, PartitionState.Kind.DETACHED);
		}
		return PartitionState.missing();
	}

	@Override
	public List<String> pendingDetaches(Connection connection, TableIdentity parent) throws SQLException {
		List<String> pending = new ArrayList<>();
		try (PreparedStatement ps = connection
				.prepareStatement("SELECT p.TABLE_OWNER, p.PARTITION_NAME FROM ALL_TAB_PARTITIONS p"
						+ " JOIN ALL_TABLES t ON t.OWNER = p.TABLE_OWNER AND t.TABLE_NAME = p.PARTITION_NAME"
						+ " WHERE UPPER(p.TABLE_OWNER) = UPPER(?) AND UPPER(p.TABLE_NAME) = UPPER(?)"
						+ " ORDER BY p.PARTITION_POSITION")) {
			ps.setString(1, parent.schemaName());
			ps.setString(2, parent.tableName());
			try (ResultSet rs = ps.executeQuery()) {
				while (rs.next()) {
					pending.add(rs.getString(1) + "." + rs.getString(2));
				}
			}
		}
		return pending;
	}

	@Override
	public void executeDetach(Connection connection, TableIdentity parent, PlannedPartition detach,
			List<String> executed) throws SQLException {
		String owner = detach.schemaName() != null ? detach.schemaName() : parent.schemaName();
		String partName = detach.name();
		Integer timeout = detachTimeouts.get(connection);
		Long lockTimeoutSecs = detachLockTimeouts.get(connection);
		for (SqlOperation op : detach.sql()) {
			if (op.getSqlType() == SqlType.CREATE) {
				if (standaloneTableExists(connection, owner, partName)) {
					continue;
				}
			} else if (op.getSqlType() == SqlType.DETACH_PARTITION) {
				if (!partitionExists(connection, parent.schemaName(), parent.tableName(), partName)) {
					continue;
				}
				if (hasRows(connection, owner, partName, null)) {
					// Standalone table already holds rows from an earlier completed EXCHANGE.
					if (hasRows(connection, parent.schemaName(), parent.tableName(), partName)) {
						throw new SQLException("Both partition " + partName + " and standalone table " + owner + "."
								+ partName + " contain rows; manual reconciliation is required");
					}
					continue;
				}
				Long partitionSegmentId = findPartitionSegmentId(connection, parent.schemaName(), parent.tableName(),
						partName);
				Long tableSegmentId = findStandaloneTableSegmentId(connection, owner, partName);
				if (partitionSegmentId != null && tableSegmentId != null && tableSegmentId < partitionSegmentId) {
					// Empty partition whose segments were already swapped by an earlier EXCHANGE.
					continue;
				}
			} else if (op.getSqlType() == SqlType.DROP_PARTITION) {
				if (!partitionExists(connection, parent.schemaName(), parent.tableName(), partName)) {
					continue;
				}
				dropEmptyPartitionGuarded(connection, parent, partName, op.getSqlText(), timeout, lockTimeoutSecs);
				executed.add(op.getSqlText());
				continue;
			}
			try (Statement st = connection.createStatement()) {
				if (timeout != null && timeout > 0) {
					st.setQueryTimeout(timeout);
				}
				st.execute(op.getSqlText());
			}
			executed.add(op.getSqlText());
		}
	}

	/**
	 * Locks the partition exclusively to drain any in-flight DML, verifies the
	 * partition is still empty after {@code EXCHANGE PARTITION}, and only then
	 * executes {@code DROP PARTITION}. Oracle DDL implicitly commits before
	 * executing, so the lock cannot span into {@code DROP PARTITION} itself, but
	 * holding the partition lock across the emptiness check prevents MVCC-invisible
	 * uncommitted inserts and catches any rows written after {@code EXCHANGE}.
	 */
	private static void dropEmptyPartitionGuarded(Connection connection, TableIdentity parent, String partName,
			String dropSql, Integer queryTimeout, Long lockTimeoutSecs) throws SQLException {
		boolean prevAutoCommit = connection.getAutoCommit();
		if (prevAutoCommit) {
			connection.setAutoCommit(false);
		}
		try {
			String lockSql = lockPartitionSql(parent.schemaName(), parent.tableName(), partName, lockTimeoutSecs);
			try (Statement lockSt = connection.createStatement()) {
				if (queryTimeout != null && queryTimeout > 0) {
					lockSt.setQueryTimeout(queryTimeout);
				}
				lockSt.execute(lockSql);
			}
			if (hasRows(connection, parent.schemaName(), parent.tableName(), partName)) {
				try {
					connection.rollback();
				} catch (SQLException ignored) {
				}
				throw new SQLException("Partition " + partName + " of " + parent.schemaName() + "." + parent.tableName()
						+ " contains rows after EXCHANGE PARTITION; refusing to drop non-empty partition");
			}
			try (Statement st = connection.createStatement()) {
				if (queryTimeout != null && queryTimeout > 0) {
					st.setQueryTimeout(queryTimeout);
				}
				st.execute(dropSql);
			}
		} catch (SQLException e) {
			try {
				connection.rollback();
			} catch (SQLException ignored) {
			}
			throw e;
		} finally {
			if (prevAutoCommit) {
				try {
					connection.setAutoCommit(true);
				} catch (SQLException ignored) {
				}
			}
		}
	}

	private static String lockPartitionSql(String owner, String tableName, String partName, Long lockTimeoutSecs) {
		String qualified = owner == null ? quote(tableName) : quote(owner) + "." + quote(tableName);
		String waitClause = lockTimeoutSecs != null && lockTimeoutSecs > 0 ? " WAIT " + lockTimeoutSecs : " NOWAIT";
		return "LOCK TABLE " + qualified + " PARTITION (" + quote(partName) + ") IN EXCLUSIVE MODE" + waitClause;
	}

	@Override
	public Map<Long, TableState> tablesById(Connection connection, Collection<Long> ids) throws SQLException {
		if (ids == null || ids.isEmpty()) {
			return Map.of();
		}
		List<Long> idList = new ArrayList<>(new LinkedHashSet<>(ids));
		Map<Long, TableState> result = new HashMap<>();
		String placeholders = String.join(",", Collections.nCopies(idList.size(), "?"));
		String sql = "SELECT NVL(o.DATA_OBJECT_ID, o.OBJECT_ID), o.OWNER, o.OBJECT_NAME, t.PARTITIONED FROM ALL_OBJECTS o"
				+ " JOIN ALL_TABLES t ON t.OWNER = o.OWNER AND t.TABLE_NAME = o.OBJECT_NAME"
				+ " WHERE o.OBJECT_TYPE = 'TABLE' AND NVL(o.DATA_OBJECT_ID, o.OBJECT_ID) IN (" + placeholders + ")";
		try (PreparedStatement ps = connection.prepareStatement(sql)) {
			for (int i = 0; i < idList.size(); i++) {
				ps.setLong(i + 1, idList.get(i));
			}
			try (ResultSet rs = ps.executeQuery()) {
				while (rs.next()) {
					long id = rs.getLong(1);
					String owner = rs.getString(2);
					String name = rs.getString(3);
					boolean partitioned = "YES".equalsIgnoreCase(rs.getString(4));
					result.put(id, new TableState(id, owner, name, !partitioned, false, false));
				}
			}
		}
		return result;
	}

	@Override
	public void lockTable(Connection connection, String schemaName, String tableName) throws SQLException {
		String qualified = schemaName == null ? quote(tableName) : quote(schemaName) + "." + quote(tableName);
		try (Statement st = connection.createStatement()) {
			st.execute("LOCK TABLE " + qualified + " IN EXCLUSIVE MODE");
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
				if (code == ORA_RESOURCE_BUSY || code == ORA_TIMEOUT_WAITING_LOCK || code == ORA_RESOURCE_BUSY_WAIT) {
					return FailureKind.LOCK_TIMEOUT;
				}
				if (code == ORA_USER_CANCEL) {
					return FailureKind.STATEMENT_TIMEOUT;
				}
				if (code == ORA_EOF_ON_COMM || code == ORA_NOT_CONNECTED || code == ORA_IO_ERROR
						|| code == ORA_CLOSED_CONNECTION) {
					return FailureKind.CONNECTION;
				}
			}
		}
		return FailureKind.DDL_ERROR;
	}

	private boolean acquireLock(Connection connection, TableIdentity parent, int waitSeconds,
			Map<Connection, Set<LockToken>> store) throws SQLException {
		String key = lockKey(connection, parent);
		Boolean available = dbmsLockAvailable.get(connection);
		if (available == null) {
			available = isDbmsLockAvailable(connection);
			dbmsLockAvailable.put(connection, available);
		}
		if (available) {
			String dbmsHandle = requestDbmsLock(connection, key, waitSeconds);
			if (dbmsHandle == null) {
				return false;
			}
			store.computeIfAbsent(connection, c -> Collections.synchronizedSet(new LinkedHashSet<>()))
					.add(new LockToken(key, dbmsHandle));
			return true;
		}
		// DBMS_LOCK cannot be executed by the current user
		while (true) {
			Connection existing = LOCAL_LOCKS.putIfAbsent(key, connection);
			if (existing == null || existing == connection) {
				store.computeIfAbsent(connection, c -> Collections.synchronizedSet(new LinkedHashSet<>()))
						.add(new LockToken(key, null));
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

	/**
	 * Reads whether the current user can execute {@code SYS.DBMS_LOCK}:
	 * {@code ALL_OBJECTS} lists the package only to a user with a privilege on it,
	 * such as {@code EXECUTE} granted directly, through an enabled role or to
	 * {@code PUBLIC}, or {@code EXECUTE ANY PROCEDURE}. The inspector reads the
	 * same, so that the plan warns exactly when the apply uses an in-JVM lock.
	 *
	 * @param connection connection
	 * @return {@code true} when the run lock uses {@code DBMS_LOCK}
	 * @throws SQLException when the dictionary cannot be read
	 */
	public static boolean isDbmsLockAvailable(Connection connection) throws SQLException {
		try (PreparedStatement statement = connection.prepareStatement("SELECT COUNT(*) FROM ALL_OBJECTS"
				+ " WHERE OWNER = 'SYS' AND OBJECT_NAME = 'DBMS_LOCK' AND OBJECT_TYPE = 'PACKAGE'");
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
		try (CallableStatement cs = connection.prepareCall(
				"DECLARE v_handle VARCHAR2(128); v_res INTEGER; BEGIN" + " DBMS_LOCK.ALLOCATE_UNIQUE(?, v_handle);"
						+ " v_res := DBMS_LOCK.REQUEST(v_handle, DBMS_LOCK.X_MODE, ?, FALSE);"
						+ " ? := v_handle; ? := v_res; END;")) {
			cs.setString(1, key);
			cs.setInt(2, Math.max(0, waitSeconds));
			cs.registerOutParameter(3, Types.VARCHAR);
			cs.registerOutParameter(4, Types.INTEGER);
			cs.execute();
			String handle = cs.getString(3);
			int res = cs.getInt(4);
			if (res == 0 || res == 4) {
				if (handle == null || handle.isEmpty()) {
					throw new SQLException("DBMS_LOCK.ALLOCATE_UNIQUE returned no lock handle for " + key);
				}
				return handle;
			}
			if (res == 1 || res == 2) {
				return null;
			}
			throw new SQLException("DBMS_LOCK.REQUEST returned " + res + " for the run lock " + key);
		}
	}

	/**
	 * Releases every lock of the store, and then reports the first that was not
	 * released, so that the caller discards the connection: the session lock would
	 * otherwise stay with a pooled connection.
	 */
	private void releaseLocks(Connection connection, Map<Connection, Set<LockToken>> store) throws SQLException {
		Set<LockToken> tokens = store.remove(connection);
		if (tokens == null) {
			return;
		}
		List<LockToken> failed = new ArrayList<>();
		synchronized (tokens) {
			for (LockToken token : tokens) {
				if (!releaseToken(connection, token)) {
					failed.add(token);
				}
			}
		}
		if (!failed.isEmpty()) {
			throw new SQLException(
					"The run lock could not be released: " + failed.stream().map(LockToken::name).toList());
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
		try (CallableStatement cs = connection.prepareCall("BEGIN ? := DBMS_LOCK.RELEASE(?); END;")) {
			cs.registerOutParameter(1, Types.INTEGER);
			cs.setString(2, token.dbmsHandle());
			cs.execute();
			int result = cs.getInt(1);
			return result == 0 || result == 4;
		} catch (SQLException e) {
			return false;
		}
	}

	/**
	 * @see RunLockHolders#isClosed(Connection)
	 */
	private static boolean isClosedQuietly(Connection connection) {
		return RunLockHolders.isClosed(connection);
	}

	private String lockKey(Connection connection, TableIdentity parent) {
		DatabaseIdentity id = identify(connection);
		String dbId = id.systemIdentifier() != null ? id.systemIdentifier() : "oracle";
		String raw = LOCK_PREFIX + dbId + ":" + parent.schemaName().toUpperCase(Locale.ROOT) + "."
				+ parent.tableName().toUpperCase(Locale.ROOT);
		return raw.length() <= 128 ? raw : raw.substring(0, 128);
	}

	private static PermissionCheck checkLockTablePrivilege(Connection connection, String owner, String tableName)
			throws SQLException {
		PermissionCheck lockAny = checkTablePrivilege(connection, owner, "LOCK ANY TABLE");
		if (lockAny.result() == PermissionCheck.Result.GRANTED) {
			return lockAny;
		}
		try (PreparedStatement ps = connection
				.prepareStatement("SELECT COUNT(*) FROM ALL_TAB_PRIVS WHERE UPPER(TABLE_SCHEMA) = UPPER(?)"
						+ " AND UPPER(TABLE_NAME) = UPPER(?) AND PRIVILEGE <> 'READ'")) {
			ps.setString(1, owner);
			ps.setString(2, tableName);
			try (ResultSet rs = ps.executeQuery()) {
				if (rs.next() && rs.getInt(1) > 0) {
					return PermissionCheck.granted();
				}
			}
		} catch (SQLException e) {
			return new PermissionCheck(PermissionCheck.Result.UNKNOWN, e.getMessage());
		}
		return new PermissionCheck(PermissionCheck.Result.DENIED, "User does not own schema " + owner
				+ ", lacks LOCK ANY TABLE, and has no non-READ object privilege on " + owner + "." + tableName);
	}

	private static PermissionCheck checkTablePrivilege(Connection connection, String owner, String sysPriv)
			throws SQLException {
		String currentUser = queryString(connection, "SELECT USER FROM DUAL");
		if (currentUser != null && owner != null && currentUser.equalsIgnoreCase(owner)) {
			return PermissionCheck.granted();
		}
		try (PreparedStatement ps = connection
				.prepareStatement("SELECT COUNT(*) FROM SESSION_PRIVS WHERE PRIVILEGE = ?")) {
			ps.setString(1, sysPriv);
			try (ResultSet rs = ps.executeQuery()) {
				if (rs.next() && rs.getInt(1) > 0) {
					return PermissionCheck.granted();
				}
			}
		} catch (SQLException e) {
			return new PermissionCheck(PermissionCheck.Result.UNKNOWN, e.getMessage());
		}
		return new PermissionCheck(PermissionCheck.Result.DENIED,
				"User " + currentUser + " does not own schema " + owner + " and lacks " + sysPriv);
	}

	private static boolean partitionExists(Connection connection, String owner, String tableName, String partitionName)
			throws SQLException {
		try (PreparedStatement ps = connection
				.prepareStatement("SELECT 1 FROM ALL_TAB_PARTITIONS WHERE UPPER(TABLE_OWNER) = UPPER(?)"
						+ " AND UPPER(TABLE_NAME) = UPPER(?) AND UPPER(PARTITION_NAME) = UPPER(?)")) {
			ps.setString(1, owner);
			ps.setString(2, tableName);
			ps.setString(3, partitionName);
			try (ResultSet rs = ps.executeQuery()) {
				return rs.next();
			}
		}
	}

	private static boolean standaloneTableExists(Connection connection, String owner, String tableName)
			throws SQLException {
		try (PreparedStatement ps = connection.prepareStatement(
				"SELECT 1 FROM ALL_TABLES WHERE UPPER(OWNER) = UPPER(?) AND UPPER(TABLE_NAME) = UPPER(?)"
						+ " AND NVL(PARTITIONED, 'NO') = 'NO'")) {
			ps.setString(1, owner);
			ps.setString(2, tableName);
			try (ResultSet rs = ps.executeQuery()) {
				return rs.next();
			}
		}
	}

	private static Long findPartitionSegmentId(Connection connection, String owner, String tableName,
			String partitionName) throws SQLException {
		try (PreparedStatement ps = connection.prepareStatement(
				"SELECT NVL(o.DATA_OBJECT_ID, 0) FROM ALL_OBJECTS o WHERE o.OBJECT_TYPE = 'TABLE PARTITION'"
						+ " AND UPPER(o.OWNER) = UPPER(?) AND UPPER(o.OBJECT_NAME) = UPPER(?)"
						+ " AND UPPER(o.SUBOBJECT_NAME) = UPPER(?)")) {
			ps.setString(1, owner);
			ps.setString(2, tableName);
			ps.setString(3, partitionName);
			try (ResultSet rs = ps.executeQuery()) {
				return rs.next() ? rs.getLong(1) : null;
			}
		}
	}

	private static Long findStandaloneTableSegmentId(Connection connection, String owner, String tableName)
			throws SQLException {
		try (PreparedStatement ps = connection
				.prepareStatement("SELECT NVL(o.DATA_OBJECT_ID, o.OBJECT_ID) FROM ALL_OBJECTS o"
						+ " JOIN ALL_TABLES t ON t.OWNER = o.OWNER AND t.TABLE_NAME = o.OBJECT_NAME"
						+ " WHERE o.OBJECT_TYPE = 'TABLE' AND UPPER(o.OWNER) = UPPER(?)"
						+ " AND UPPER(o.OBJECT_NAME) = UPPER(?) AND NVL(t.PARTITIONED, 'NO') = 'NO'")) {
			ps.setString(1, owner);
			ps.setString(2, tableName);
			try (ResultSet rs = ps.executeQuery()) {
				return rs.next() ? rs.getLong(1) : null;
			}
		}
	}

	private static boolean hasRows(Connection connection, String owner, String tableName, String partitionName)
			throws SQLException {
		String qualified = owner == null ? quote(tableName) : quote(owner) + "." + quote(tableName);
		String sql = partitionName == null ? "SELECT 1 FROM " + qualified + " WHERE ROWNUM = 1"
				: "SELECT 1 FROM " + qualified + " PARTITION (" + quote(partitionName) + ") WHERE ROWNUM = 1";
		try (Statement st = connection.createStatement(); ResultSet rs = st.executeQuery(sql)) {
			return rs.next();
		}
	}

	private static Map<String, String> readSessionSettings(Connection connection) {
		Map<String, String> map = new LinkedHashMap<>();
		try (Statement st = connection.createStatement();
				ResultSet rs = st.executeQuery("SELECT VALUE FROM V$PARAMETER WHERE NAME = 'ddl_lock_timeout'")) {
			if (rs.next() && rs.getString(1) != null) {
				map.put("DDL_LOCK_TIMEOUT", rs.getString(1));
				return map;
			}
		} catch (SQLException ignored) {
		}
		map.put("DDL_LOCK_TIMEOUT", "0");
		return map;
	}

	private static void applyDdlLockTimeout(Connection connection, Duration lockTimeout) throws SQLException {
		if (lockTimeout == null) {
			return;
		}
		long secs = Math.min(1_000_000L, seconds(lockTimeout));
		try (Statement st = connection.createStatement()) {
			st.execute("ALTER SESSION SET DDL_LOCK_TIMEOUT = " + secs);
		}
	}

	private static String resolveOwner(Connection connection, String schemaName) throws SQLException {
		if (schemaName != null && !schemaName.isBlank()) {
			return schemaName;
		}
		return queryString(connection, "SELECT USER FROM DUAL");
	}

	private static String queryString(Connection connection, String sql) throws SQLException {
		try (Statement st = connection.createStatement(); ResultSet rs = st.executeQuery(sql)) {
			return rs.next() ? rs.getString(1) : null;
		}
	}

	private static long seconds(Duration duration) {
		long secs = duration.getSeconds() + (duration.getNano() > 0 ? 1 : 0);
		return Math.max(1, secs);
	}

	private static String quote(String identifier) {
		return "\"" + identifier.replace("\"", "\"\"") + "\"";
	}
}
