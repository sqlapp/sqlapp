/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.cockroach.purge;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import dev.sqlapp.data.db.maintenance.DatabaseIdentity;
import dev.sqlapp.data.db.maintenance.MaintenanceSessionSupport;
import dev.sqlapp.data.db.maintenance.RunLockHolders;
import dev.sqlapp.data.db.maintenance.TableIdentity;

/**
 * Session operations of maintenance on CockroachDB, checked on 24.3 and 25.4:
 * <ul>
 * <li>Run lock: CockroachDB accepts {@code pg_try_advisory_lock(bigint)} but
 * does not keep other sessions out (two sessions both get {@code true}), so the
 * run lock is kept in this JVM by cluster, database and table. Runs of other
 * processes are not excluded; row purge reports this with
 * {@code IN_JVM_RUN_LOCK}.</li>
 * <li>Timeouts: {@code SET LOCAL lock_timeout} and
 * {@code SET LOCAL statement_timeout} for a transaction, {@code SET} for the
 * session. {@code set_config(name, value, true)} does not change the
 * transaction setting on CockroachDB, so it is not used.</li>
 * <li>Identity: {@code crdb_internal.cluster_id()}, the same through every
 * node, with the OID and name of the current database. A table is identified
 * by its descriptor ID ({@code pg_class.oid}), which a table dropped and
 * created again does not keep.</li>
 * <li>Clock: {@code clock_timestamp()}.</li>
 * </ul>
 */
public class CockroachMaintenanceSessionSupport implements MaintenanceSessionSupport {

	/** Prefix of the system identifier of a CockroachDB cluster. */
	public static final String CLUSTER_PREFIX = "cockroach-cluster:";

	/** Settings that {@link #setSessionTimeouts} changes. */
	static final List<String> SESSION_SETTINGS = List.of("lock_timeout", "statement_timeout");

	/** Cooperative in-JVM locks: lock key -> owning connection. */
	private static final ConcurrentHashMap<String, Connection> LOCAL_LOCKS = new ConcurrentHashMap<>();

	/** Lock keys held by each connection for its transaction. */
	private final Map<Connection, Set<String>> heldLocks = Collections.synchronizedMap(new IdentityHashMap<>());

	/** Lock keys held by each connection over its transactions. */
	private final Map<Connection, Set<String>> sessionLocks = Collections.synchronizedMap(new IdentityHashMap<>());

	@Override
	public DatabaseIdentity identify(Connection connection) {
		String cluster = queryQuietly(connection, "SELECT crdb_internal.cluster_id()::text");
		String databaseId = queryQuietly(connection,
				"SELECT oid::text FROM pg_catalog.pg_database WHERE datname = current_database()");
		String databaseName = queryQuietly(connection, "SELECT current_database()");
		return new DatabaseIdentity(cluster == null ? null : CLUSTER_PREFIX + cluster, databaseId, databaseName);
	}

	@Override
	public TableIdentity resolveTable(Connection connection, String schemaName, String tableName) throws SQLException {
		if (schemaName == null || tableName == null) {
			return null;
		}
		try (PreparedStatement statement = connection.prepareStatement(
				"SELECT c.oid FROM pg_catalog.pg_class c JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace "
						+ "WHERE n.nspname = ? AND c.relname = ? AND c.relkind = 'r'")) {
			statement.setString(1, schemaName);
			statement.setString(2, tableName);
			try (ResultSet rs = statement.executeQuery()) {
				return rs.next() ? new TableIdentity(rs.getLong(1), schemaName, tableName) : null;
			}
		}
	}

	@Override
	public void setTimeouts(Connection connection, Duration lockTimeout, Duration statementTimeout)
			throws SQLException {
		try (Statement statement = connection.createStatement()) {
			statement.execute("SET LOCAL lock_timeout = " + millis(lockTimeout));
			statement.execute("SET LOCAL statement_timeout = " + millis(statementTimeout));
		}
	}

	@Override
	public Map<String, String> setSessionTimeouts(Connection connection, Duration lockTimeout,
			Duration statementTimeout) throws SQLException {
		Map<String, String> saved = new LinkedHashMap<>();
		for (String name : SESSION_SETTINGS) {
			saved.put(name, currentSetting(connection, name));
		}
		try (Statement statement = connection.createStatement()) {
			statement.execute("SET lock_timeout = " + millis(lockTimeout));
			statement.execute("SET statement_timeout = " + millis(statementTimeout));
		}
		return saved;
	}

	@Override
	public boolean restoreSessionSettings(Connection connection, Map<String, String> settings) throws SQLException {
		for (Map.Entry<String, String> setting : settings.entrySet()) {
			if (!SESSION_SETTINGS.contains(setting.getKey())) {
				throw new IllegalArgumentException("Not a setting of row purge: " + setting.getKey());
			}
			try (PreparedStatement statement = connection.prepareStatement("SELECT pg_catalog.set_config(?, ?, false)")) {
				statement.setString(1, setting.getKey());
				statement.setString(2, setting.getValue());
				try (ResultSet rs = statement.executeQuery()) {
					rs.next();
				}
			}
		}
		for (Map.Entry<String, String> setting : settings.entrySet()) {
			if (!Objects.equals(setting.getValue(), currentSetting(connection, setting.getKey()))) {
				return false;
			}
		}
		return true;
	}

	/**
	 * @param value positive time
	 * @return the time in whole milliseconds, rounded up, so that a positive time
	 *         never becomes 0, which CockroachDB reads as no limit
	 */
	static long millis(Duration value) {
		if (value == null || value.isNegative() || value.isZero()) {
			throw new IllegalArgumentException("A time limit must be positive: " + value);
		}
		long millis = value.toMillis();
		return value.minusMillis(millis).isZero() ? millis : millis + 1;
	}

	@Override
	public boolean tryLock(Connection connection, TableIdentity table) throws SQLException {
		return acquire(connection, lockKey(connection, table), heldLocks);
	}

	@Override
	public boolean lock(Connection connection, TableIdentity table, Duration wait) throws SQLException {
		String key = lockKey(connection, table);
		if (acquire(connection, key, heldLocks)) {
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
			if (acquire(connection, key, heldLocks)) {
				return true;
			}
		}
		return false;
	}

	@Override
	public void transactionEnded(Connection connection) {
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

	@Override
	public void runEnded(Connection connection) {
		transactionEnded(connection);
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
		return acquire(connection, lockKey(connection, table), sessionLocks);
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

	private static boolean acquire(Connection connection, String key, Map<Connection, Set<String>> holder) {
		Set<String> held = holder.computeIfAbsent(connection, c -> Collections.synchronizedSet(new LinkedHashSet<>()));
		while (true) {
			Connection existing = LOCAL_LOCKS.putIfAbsent(key, connection);
			if (existing == null || existing == connection) {
				held.add(key);
				return true;
			}
			if (RunLockHolders.isClosed(existing) && LOCAL_LOCKS.remove(key, existing)) {
				continue;
			}
			return false;
		}
	}

	private String lockKey(Connection connection, TableIdentity table) {
		DatabaseIdentity id = identify(connection);
		return id.systemIdentifier() + ":" + id.databaseName() + ":" + table.id();
	}

	@Override
	public Instant currentTime(Connection connection) throws SQLException {
		try (PreparedStatement statement = connection.prepareStatement("SELECT pg_catalog.clock_timestamp()");
				ResultSet rs = statement.executeQuery()) {
			rs.next();
			return rs.getObject(1, OffsetDateTime.class).toInstant();
		}
	}

	private static String currentSetting(Connection connection, String name) throws SQLException {
		try (PreparedStatement statement = connection.prepareStatement("SELECT pg_catalog.current_setting(?)")) {
			statement.setString(1, name);
			try (ResultSet rs = statement.executeQuery()) {
				rs.next();
				return rs.getString(1);
			}
		}
	}

	/** @return the single value, or {@code null} when the query fails or is empty */
	private static String queryQuietly(Connection connection, String sql) {
		try (PreparedStatement statement = connection.prepareStatement(sql); ResultSet rs = statement.executeQuery()) {
			return rs.next() ? rs.getString(1) : null;
		} catch (SQLException e) {
			return null;
		}
	}
}
