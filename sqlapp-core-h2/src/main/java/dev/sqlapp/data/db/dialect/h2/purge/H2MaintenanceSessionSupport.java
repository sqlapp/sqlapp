/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-h2.
 */
package dev.sqlapp.data.db.dialect.h2.purge;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import dev.sqlapp.data.db.maintenance.DatabaseIdentity;
import dev.sqlapp.data.db.maintenance.MaintenanceSessionSupport;
import dev.sqlapp.data.db.maintenance.TableIdentity;

/**
 * Session operations of maintenance on H2 2.x, an embedded and test database.
 * <p>
 * H2 has no named lock, so the run lock is kept in this JVM by database and
 * table: runs of other processes are not excluded. H2 has no table identifier
 * either; a table is identified by its schema and name, so a table dropped and
 * created again under the same name is not noticed. The identity of the
 * database is {@code H2}, the database path (or {@code mem:<name>} for an
 * in-memory database) and the database name.
 * </p>
 */
public class H2MaintenanceSessionSupport implements MaintenanceSessionSupport {

	/**
	 * Run locks of this JVM, by database and table, with the connection holding
	 * them.
	 */
	private static final ConcurrentHashMap<String, Connection> LOCKS = new ConcurrentHashMap<>();

	/** Locks taken by {@link #tryLock} for the transaction, by connection. */
	private static final ConcurrentHashMap<Connection, List<String>> TRANSACTION_LOCKS = new ConcurrentHashMap<>();

	@Override
	public DatabaseIdentity identify(Connection connection) {
		try {
			String name = query(connection, "SELECT DATABASE()");
			String path = query(connection, "SELECT DATABASE_PATH()");
			return new DatabaseIdentity("H2", path != null ? path : "mem:" + name, name);
		} catch (SQLException e) {
			return DatabaseIdentity.UNKNOWN;
		}
	}

	@Override
	public TableIdentity resolveTable(Connection connection, String schemaName, String tableName) throws SQLException {
		return table(connection, schemaName, tableName);
	}

	/**
	 * @return the base table, or {@code null}
	 */
	static TableIdentity table(Connection connection, String schemaName, String tableName) throws SQLException {
		if (schemaName == null || tableName == null) {
			return null;
		}
		try (PreparedStatement statement = connection.prepareStatement(
				"SELECT TABLE_TYPE FROM INFORMATION_SCHEMA.TABLES " + "WHERE TABLE_SCHEMA = ? AND TABLE_NAME = ?")) {
			statement.setString(1, schemaName);
			statement.setString(2, tableName);
			try (ResultSet rs = statement.executeQuery()) {
				if (!rs.next() || !"BASE TABLE".equals(rs.getString(1))) {
					return null;
				}
				return new TableIdentity(0, schemaName, tableName, uid(schemaName, tableName));
			}
		}
	}

	static String uid(String schemaName, String tableName) {
		return schemaName + "." + tableName;
	}

	@Override
	public void setTimeouts(Connection connection, Duration lockTimeout, Duration statementTimeout)
			throws SQLException {
		setLockTimeout(connection, millis(lockTimeout));
	}

	@Override
	public int queryTimeoutSeconds(Duration statementTimeout) {
		if (statementTimeout == null) {
			return 0;
		}
		long seconds = statementTimeout.toSeconds();
		return (int) Math.max(1, statementTimeout.minusSeconds(seconds).isZero() ? seconds : seconds + 1);
	}

	@Override
	public Map<String, String> setSessionTimeouts(Connection connection, Duration lockTimeout,
			Duration statementTimeout) throws SQLException {
		String saved = query(connection, "SELECT LOCK_TIMEOUT()");
		setLockTimeout(connection, millis(lockTimeout));
		return Map.of("LOCK_TIMEOUT", saved);
	}

	@Override
	public boolean restoreSessionSettings(Connection connection, Map<String, String> settings) throws SQLException {
		String value = settings.get("LOCK_TIMEOUT");
		if (value == null) {
			return true;
		}
		setLockTimeout(connection, Long.parseLong(value));
		return value.equals(query(connection, "SELECT LOCK_TIMEOUT()"));
	}

	private static void setLockTimeout(Connection connection, long millis) throws SQLException {
		try (Statement statement = connection.createStatement()) {
			statement.execute("SET LOCK_TIMEOUT " + millis);
		}
	}

	private static long millis(Duration value) {
		long millis = value.toMillis();
		return value.minusMillis(millis).isZero() ? millis : millis + 1;
	}

	@Override
	public boolean tryLock(Connection connection, TableIdentity table) throws SQLException {
		if (!tryLockSession(connection, table)) {
			return false;
		}
		TRANSACTION_LOCKS.computeIfAbsent(connection, c -> new ArrayList<>()).add(key(connection, table));
		return true;
	}

	@Override
	public boolean lock(Connection connection, TableIdentity table, Duration wait) throws SQLException {
		long end = System.nanoTime() + wait.toNanos();
		while (true) {
			if (tryLock(connection, table)) {
				return true;
			}
			if (System.nanoTime() >= end) {
				return false;
			}
			try {
				Thread.sleep(20);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				return false;
			}
		}
	}

	@Override
	public void transactionEnded(Connection connection) {
		List<String> keys = TRANSACTION_LOCKS.remove(connection);
		if (keys != null) {
			keys.forEach(key -> LOCKS.remove(key, connection));
		}
	}

	@Override
	public boolean tryLockSession(Connection connection, TableIdentity table) throws SQLException {
		String key = key(connection, table);
		Connection holder = LOCKS.putIfAbsent(key, connection);
		if (holder == null || holder == connection) {
			return true;
		}
		if (holder.isClosed()) {
			LOCKS.remove(key, holder);
			return LOCKS.putIfAbsent(key, connection) == null;
		}
		return false;
	}

	@Override
	public boolean unlockSession(Connection connection, TableIdentity table) throws SQLException {
		return LOCKS.remove(key(connection, table), connection);
	}

	private String key(Connection connection, TableIdentity table) throws SQLException {
		DatabaseIdentity identity = identify(connection);
		return identity.databaseId() + "\n" + uid(table.schemaName(), table.tableName());
	}

	@Override
	public Instant currentTime(Connection connection) throws SQLException {
		try (PreparedStatement statement = connection.prepareStatement("SELECT CURRENT_TIMESTAMP");
				ResultSet rs = statement.executeQuery()) {
			rs.next();
			return rs.getObject(1, OffsetDateTime.class).toInstant();
		}
	}

	private static String query(Connection connection, String sql) throws SQLException {
		try (PreparedStatement statement = connection.prepareStatement(sql); ResultSet rs = statement.executeQuery()) {
			return rs.next() ? rs.getString(1) : null;
		}
	}
}
