/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.duckdb.purge;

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
 * Session operations of maintenance on DuckDB.
 * <ul>
 * <li>Run lock: DuckDB has no named lock, so it is kept in this JVM by database
 * file and table. A database file that one process writes cannot be opened by
 * another, so the lock excludes every other writer.</li>
 * <li>Identity: the path of the current database file; an in-memory database
 * has no identity.</li>
 * <li>Timeouts: DuckDB does not wait for a lock (a conflicting write fails at
 * once), so the lock timeout is not applied; the statement timeout is the JDBC
 * query timeout, which interrupts the statement.</li>
 * <li>Clock: {@code current_timestamp}.</li>
 * </ul>
 */
public class DuckDbMaintenanceSessionSupport extends InJvmMaintenanceSessionSupport {

	private static final InJvmRunLocks LOCKS = new InJvmRunLocks();

	public DuckDbMaintenanceSessionSupport() {
		super(LOCKS);
	}

	@Override
	public DatabaseIdentity identify(Connection connection) {
		try (PreparedStatement statement = connection.prepareStatement(
				"SELECT path FROM duckdb_databases() WHERE database_name = current_database()");
				ResultSet rs = statement.executeQuery()) {
			String path = rs.next() ? rs.getString(1) : null;
			return path == null || path.isEmpty() ? DatabaseIdentity.UNKNOWN
					: new DatabaseIdentity("DuckDB", path, path);
		} catch (SQLException e) {
			return DatabaseIdentity.UNKNOWN;
		}
	}

	@Override
	public TableIdentity resolveTable(Connection connection, String schemaName, String tableName) throws SQLException {
		return table(connection, schemaName, tableName);
	}

	/** @return the permanent table of the current database, or {@code null} */
	static TableIdentity table(Connection connection, String schemaName, String tableName) throws SQLException {
		if (schemaName == null || tableName == null) {
			return null;
		}
		try (PreparedStatement statement = connection.prepareStatement("SELECT table_oid FROM duckdb_tables() "
				+ "WHERE database_name = current_database() AND schema_name = ? AND table_name = ? AND NOT temporary")) {
			statement.setString(1, schemaName);
			statement.setString(2, tableName);
			try (ResultSet rs = statement.executeQuery()) {
				return rs.next() ? new TableIdentity(rs.getLong(1), schemaName, tableName, uid(schemaName, tableName))
						: null;
			}
		}
	}

	static String uid(String schemaName, String tableName) {
		return schemaName + "." + tableName;
	}

	/** DuckDB does not wait for a lock: nothing is set. */
	@Override
	public void setTimeouts(Connection connection, Duration lockTimeout, Duration statementTimeout) {
	}

	@Override
	public int queryTimeoutSeconds(Duration statementTimeout) {
		if (statementTimeout == null || statementTimeout.isZero() || statementTimeout.isNegative()) {
			return 0;
		}
		long seconds = statementTimeout.toSeconds();
		return (int) Math.min(Integer.MAX_VALUE,
				statementTimeout.minusSeconds(seconds).isZero() ? seconds : seconds + 1);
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
		try (PreparedStatement statement = connection.prepareStatement("SELECT current_timestamp");
				ResultSet rs = statement.executeQuery()) {
			rs.next();
			return rs.getObject(1, OffsetDateTime.class).toInstant();
		}
	}
}
