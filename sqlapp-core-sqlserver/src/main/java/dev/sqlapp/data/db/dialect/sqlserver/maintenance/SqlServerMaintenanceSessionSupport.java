/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlserver.maintenance;

import java.sql.CallableStatement;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;

import dev.sqlapp.data.db.dialect.sqlserver.partition.SqlServerPartitionApplySupport;
import dev.sqlapp.data.db.maintenance.DatabaseIdentity;
import dev.sqlapp.data.db.maintenance.MaintenanceSessionSupport;
import dev.sqlapp.data.db.maintenance.TableIdentity;

/**
 * Session operations of maintenance on SQL Server 2005 and later and Azure SQL.
 * <p>
 * The run lock of a table is the application lock
 * {@code sqlapp:partition:<object id>}, the one partition maintenance takes
 * for a transaction; kinds that work in several statements take it for the
 * session ({@code @LockOwner = 'Session'}), so every kind excludes the others
 * on the same table. Session timeouts are {@code SET LOCK_TIMEOUT}, restored
 * afterwards. A read-only database, such as a readable secondary replica, is
 * refused.
 * </p>
 */
public class SqlServerMaintenanceSessionSupport implements MaintenanceSessionSupport {

	private final SqlServerPartitionApplySupport partition = new SqlServerPartitionApplySupport();

	@Override
	public DatabaseIdentity identify(Connection connection) {
		return partition.identify(connection);
	}

	@Override
	public String applyProblem(Connection connection) throws SQLException {
		try (Statement st = connection.createStatement();
				ResultSet rs = st.executeQuery(
						"SELECT CAST(DATABASEPROPERTYEX(DB_NAME(), 'Updateability') AS nvarchar(32))")) {
			if (rs.next() && "READ_ONLY".equalsIgnoreCase(rs.getString(1))) {
				return "The database is read-only; maintenance needs a writable database";
			}
		}
		return null;
	}

	@Override
	public TableIdentity resolveTable(Connection connection, String schemaName, String tableName)
			throws SQLException {
		if (schemaName == null || tableName == null) {
			return null;
		}
		try (PreparedStatement ps = connection.prepareStatement("SELECT t.object_id, s.name, t.name FROM sys.tables t"
				+ " JOIN sys.schemas s ON s.schema_id = t.schema_id WHERE s.name = ? AND t.name = ?")) {
			ps.setString(1, schemaName);
			ps.setString(2, tableName);
			try (ResultSet rs = ps.executeQuery()) {
				return rs.next() ? new TableIdentity(rs.getLong(1), rs.getString(2), rs.getString(3)) : null;
			}
		}
	}

	@Override
	public void setTimeouts(Connection connection, Duration lockTimeout, Duration statementTimeout)
			throws SQLException {
		partition.setTimeouts(connection, lockTimeout, statementTimeout);
	}

	@Override
	public int queryTimeoutSeconds(Duration statementTimeout) {
		return partition.queryTimeoutSeconds(statementTimeout);
	}

	@Override
	public void runEnded(Connection connection) throws SQLException {
		partition.runEnded(connection);
	}

	@Override
	public boolean tryLock(Connection connection, TableIdentity table) throws SQLException {
		return partition.tryLock(connection, table);
	}

	@Override
	public boolean lock(Connection connection, TableIdentity table, Duration wait) throws SQLException {
		return partition.lock(connection, table, wait);
	}

	@Override
	public Instant currentTime(Connection connection) throws SQLException {
		return partition.currentTime(connection);
	}

	/** @return the resource of the run lock of the table */
	static String resource(TableIdentity table) {
		return "sqlapp:partition:" + table.id();
	}

	@Override
	public boolean tryLockSession(Connection connection, TableIdentity table) throws SQLException {
		try (CallableStatement cs = connection.prepareCall(
				"{? = call sp_getapplock(@Resource = ?, @LockMode = 'Exclusive', @LockOwner = 'Session', @LockTimeout = 0)}")) {
			cs.registerOutParameter(1, Types.INTEGER);
			cs.setString(2, resource(table));
			cs.execute();
			return cs.getInt(1) >= 0;
		}
	}

	@Override
	public boolean unlockSession(Connection connection, TableIdentity table) throws SQLException {
		try (CallableStatement cs = connection
				.prepareCall("{? = call sp_releaseapplock(@Resource = ?, @LockOwner = 'Session')}")) {
			cs.registerOutParameter(1, Types.INTEGER);
			cs.setString(2, resource(table));
			cs.execute();
			return cs.getInt(1) >= 0;
		}
	}

	@Override
	public Map<String, String> setSessionTimeouts(Connection connection, Duration lockTimeout,
			Duration statementTimeout) throws SQLException {
		String saved;
		try (Statement st = connection.createStatement(); ResultSet rs = st.executeQuery("SELECT @@LOCK_TIMEOUT")) {
			rs.next();
			saved = Integer.toString(rs.getInt(1));
		}
		if (lockTimeout != null) {
			try (Statement st = connection.createStatement()) {
				st.execute("SET LOCK_TIMEOUT " + Math.max(1, Math.min(Integer.MAX_VALUE, lockTimeout.toMillis())));
			}
		}
		return Map.of("LOCK_TIMEOUT", saved);
	}

	@Override
	public boolean restoreSessionSettings(Connection connection, Map<String, String> settings) throws SQLException {
		String saved = settings.get("LOCK_TIMEOUT");
		if (saved == null) {
			return true;
		}
		int value = Integer.parseInt(saved);
		try (Statement st = connection.createStatement()) {
			st.execute("SET LOCK_TIMEOUT " + value);
		}
		try (Statement st = connection.createStatement(); ResultSet rs = st.executeQuery("SELECT @@LOCK_TIMEOUT")) {
			return rs.next() && rs.getInt(1) == value;
		}
	}
}
