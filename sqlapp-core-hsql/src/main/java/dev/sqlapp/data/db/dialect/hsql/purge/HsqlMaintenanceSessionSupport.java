/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.hsql.purge;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Map;

import dev.sqlapp.data.db.maintenance.DatabaseIdentity;
import dev.sqlapp.data.db.maintenance.InJvmMaintenanceSessionSupport;
import dev.sqlapp.data.db.maintenance.InJvmRunLocks;
import dev.sqlapp.data.db.maintenance.TableIdentity;

/**
 * Session operations of maintenance on HSQLDB 2.x.
 * <ul>
 * <li>Run lock: HSQLDB has no named lock, so it is kept in this JVM by database
 * and table; runs of other processes, such as through an HSQLDB server, are
 * not excluded.</li>
 * <li>Identity: {@code DATABASE_NAME()}, a name that HSQLDB generates for each
 * database. A table has no identifier; it is identified by its schema and
 * name.</li>
 * <li>Timeouts: HSQLDB has no lock wait timeout, so the lock timeout is not
 * applied; the statement timeout is the JDBC query timeout.</li>
 * <li>Clock: {@code CURRENT_TIMESTAMP}.</li>
 * </ul>
 */
public class HsqlMaintenanceSessionSupport extends InJvmMaintenanceSessionSupport {

	private static final InJvmRunLocks LOCKS = new InJvmRunLocks();

	public HsqlMaintenanceSessionSupport() {
		super(LOCKS);
	}

	@Override
	public DatabaseIdentity identify(Connection connection) {
		try {
			String name = query(connection, "CALL DATABASE_NAME()");
			return new DatabaseIdentity("HSQLDB", name, name);
		} catch (SQLException e) {
			return DatabaseIdentity.UNKNOWN;
		}
	}

	@Override
	public TableIdentity resolveTable(Connection connection, String schemaName, String tableName) throws SQLException {
		return table(connection, schemaName, tableName);
	}

	/** @return the base table, or {@code null} */
	static TableIdentity table(Connection connection, String schemaName, String tableName) throws SQLException {
		if (schemaName == null || tableName == null) {
			return null;
		}
		try (PreparedStatement statement = connection.prepareStatement(
				"SELECT TABLE_TYPE FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_SCHEMA = ? AND TABLE_NAME = ?")) {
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

	/** HSQLDB has no lock wait timeout: nothing is set. */
	@Override
	public void setTimeouts(Connection connection, Duration lockTimeout, Duration statementTimeout) {
	}

	@Override
	public int queryTimeoutSeconds(Duration statementTimeout) {
		return seconds(statementTimeout);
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
	public Instant currentTime(Connection connection) throws SQLException {
		try (PreparedStatement statement = connection.prepareStatement("CALL CURRENT_TIMESTAMP");
				ResultSet rs = statement.executeQuery()) {
			rs.next();
			return rs.getObject(1, OffsetDateTime.class).toInstant();
		}
	}

	/** @return whole seconds, rounded up, or {@code 0} for no limit */
	static int seconds(Duration value) {
		if (value == null || value.isZero() || value.isNegative()) {
			return 0;
		}
		long seconds = value.toSeconds();
		return (int) Math.min(Integer.MAX_VALUE, value.minusSeconds(seconds).isZero() ? seconds : seconds + 1);
	}

	private static String query(Connection connection, String sql) throws SQLException {
		try (PreparedStatement statement = connection.prepareStatement(sql); ResultSet rs = statement.executeQuery()) {
			return rs.next() ? rs.getString(1) : null;
		}
	}
}
