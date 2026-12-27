/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sybase.purge;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;

import dev.sqlapp.data.db.maintenance.DatabaseIdentity;
import dev.sqlapp.data.db.maintenance.InJvmMaintenanceSessionSupport;
import dev.sqlapp.data.db.maintenance.InJvmRunLocks;
import dev.sqlapp.data.db.maintenance.TableIdentity;

/**
 * Session operations of maintenance on SAP ASE 15.7 and later.
 * <ul>
 * <li>Run lock: ASE has no named application lock, so it is kept in this JVM by
 * server, database and table; runs of other processes are not excluded.</li>
 * <li>Identity: {@code @@servername}, {@code db_id()} and {@code db_name()}; a
 * table is identified by its object id.</li>
 * <li>Timeouts: the lock timeout is {@code set lock wait}, in whole seconds
 * rounded up, and is put back after each table; the statement timeout is the
 * JDBC query timeout.</li>
 * <li>Row count: a batch limits its rows with {@code set rowcount}, which stays
 * on the session when the batch fails, so it is set back to {@code 0} after each
 * table.</li>
 * <li>Clock: {@code getutcdate()}.</li>
 * </ul>
 */
public class SybaseMaintenanceSessionSupport extends InJvmMaintenanceSessionSupport {

	private static final InJvmRunLocks LOCKS = new InJvmRunLocks();

	/** The key of the saved lock timeout in the session settings. */
	static final String LOCK_TIMEOUT = "LOCK_TIMEOUT";

	public SybaseMaintenanceSessionSupport() {
		super(LOCKS);
	}

	@Override
	public DatabaseIdentity identify(Connection connection) {
		try (PreparedStatement statement = connection.prepareStatement("SELECT @@servername, db_id(), db_name()");
				ResultSet rs = statement.executeQuery()) {
			if (!rs.next()) {
				return DatabaseIdentity.UNKNOWN;
			}
			return new DatabaseIdentity(rs.getString(1), Integer.toString(rs.getInt(2)), rs.getString(3));
		} catch (SQLException e) {
			return DatabaseIdentity.UNKNOWN;
		}
	}

	@Override
	public TableIdentity resolveTable(Connection connection, String schemaName, String tableName) throws SQLException {
		return table(connection, schemaName, tableName);
	}

	/** @return the user table, identified by its object id, or {@code null} */
	static TableIdentity table(Connection connection, String schemaName, String tableName) throws SQLException {
		if (schemaName == null || tableName == null) {
			return null;
		}
		try (PreparedStatement statement = connection.prepareStatement("SELECT o.id, u.name, o.name "
				+ "FROM sysobjects o JOIN sysusers u ON u.uid = o.uid WHERE o.type = 'U' AND u.name = ? AND o.name = ?")) {
			statement.setString(1, schemaName);
			statement.setString(2, tableName);
			try (ResultSet rs = statement.executeQuery()) {
				return rs.next() ? new TableIdentity(rs.getLong(1), rs.getString(2), rs.getString(3)) : null;
			}
		}
	}

	@Override
	public void setTimeouts(Connection connection, Duration lockTimeout, Duration statementTimeout)
			throws SQLException {
		if (lockTimeout != null) {
			// at least one second: set lock wait 0 does not wait at all
			execute(connection, "set lock wait " + Math.max(1, seconds(lockTimeout, 1)));
		}
	}

	@Override
	public int queryTimeoutSeconds(Duration statementTimeout) {
		return seconds(statementTimeout, 0);
	}

	@Override
	public Map<String, String> setSessionTimeouts(Connection connection, Duration lockTimeout,
			Duration statementTimeout) throws SQLException {
		String saved;
		try (Statement statement = connection.createStatement();
				ResultSet rs = statement.executeQuery("SELECT @@lock_timeout")) {
			rs.next();
			saved = Integer.toString(rs.getInt(1));
		}
		setTimeouts(connection, lockTimeout, statementTimeout);
		return Map.of(LOCK_TIMEOUT, saved);
	}

	/**
	 * Sets the lock timeout back and the row count to {@code 0}, which a failed
	 * batch can leave on the session.
	 */
	@Override
	public boolean restoreSessionSettings(Connection connection, Map<String, String> settings) throws SQLException {
		execute(connection, "set rowcount 0");
		String saved = settings.get(LOCK_TIMEOUT);
		if (saved == null) {
			return true;
		}
		int value = Integer.parseInt(saved);
		execute(connection, lockWait(value));
		try (Statement statement = connection.createStatement();
				ResultSet rs = statement.executeQuery("SELECT @@lock_timeout")) {
			return rs.next() && rs.getInt(1) == (value <= 0 ? -1 : value);
		}
	}

	/**
	 * @param value {@code @@lock_timeout}, which is {@code -1} for the wait that
	 *              the server configures and also after {@code set lock nowait}
	 *              (checked on ASE 16.0 SP03), so {@code -1} is put back as the
	 *              server default
	 * @return the statement that sets it
	 */
	static String lockWait(int value) {
		return value <= 0 ? "set lock wait" : "set lock wait " + value;
	}

	/** Also sets the row count to {@code 0}, as {@link #restoreSessionSettings} does. */
	@Override
	public void runEnded(Connection connection) throws SQLException {
		try {
			execute(connection, "set rowcount 0");
		} finally {
			super.runEnded(connection);
		}
	}

	@Override
	public Instant currentTime(Connection connection) throws SQLException {
		try (PreparedStatement statement = connection.prepareStatement("SELECT getutcdate()");
				ResultSet rs = statement.executeQuery()) {
			rs.next();
			return rs.getTimestamp(1).toLocalDateTime().toInstant(ZoneOffset.UTC);
		}
	}

	/**
	 * @param minimum the result for a value under one second
	 * @return whole seconds, rounded up, or {@code 0} for no limit
	 */
	static int seconds(Duration value, int minimum) {
		if (value == null || value.isZero() || value.isNegative()) {
			return 0;
		}
		long seconds = value.toSeconds();
		long rounded = value.minusSeconds(seconds).isZero() ? seconds : seconds + 1;
		return (int) Math.max(minimum, Math.min(Integer.MAX_VALUE, rounded));
	}

	private static void execute(Connection connection, String sql) throws SQLException {
		try (Statement statement = connection.createStatement()) {
			statement.execute(sql);
		}
	}
}
