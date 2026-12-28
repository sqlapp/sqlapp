/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlite.purge;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;

import dev.sqlapp.data.db.maintenance.DatabaseIdentity;
import dev.sqlapp.data.db.maintenance.InJvmMaintenanceSessionSupport;
import dev.sqlapp.data.db.maintenance.InJvmRunLocks;
import dev.sqlapp.data.db.maintenance.TableIdentity;

/**
 * Session operations of maintenance on SQLite.
 * <ul>
 * <li>Run lock: SQLite has no named lock, so it is kept in this JVM by database
 * file and table; runs of other processes are not excluded.</li>
 * <li>Identity: the file of the {@code main} database. A table has no
 * identifier; it is identified by its schema and name.</li>
 * <li>Timeouts: {@code PRAGMA busy_timeout}, set over the run to the shorter of
 * the lock and statement timeouts and put back after it. SQLite locks the
 * whole database for a write, so a batch waits only for the database lock. No
 * JDBC query timeout is set: the SQLite driver applies it as the busy timeout
 * of the statement, which would replace the one of the run, so a batch that
 * does not wait has no time limit.</li>
 * <li>Clock: {@code 'now'}, in UTC.</li>
 * </ul>
 */
public class SqliteMaintenanceSessionSupport extends InJvmMaintenanceSessionSupport {

	/** The setting that {@link #setSessionTimeouts} gives. */
	public static final String BUSY_TIMEOUT = "busy_timeout";

	private static final InJvmRunLocks LOCKS = new InJvmRunLocks();

	public SqliteMaintenanceSessionSupport() {
		super(LOCKS);
	}

	@Override
	public DatabaseIdentity identify(Connection connection) {
		try (PreparedStatement statement = connection
				.prepareStatement("SELECT file FROM pragma_database_list WHERE name = 'main'");
				ResultSet rs = statement.executeQuery()) {
			String file = rs.next() ? rs.getString(1) : null;
			if (file == null || file.isEmpty()) {
				// an in-memory or temporary database
				return DatabaseIdentity.UNKNOWN;
			}
			return new DatabaseIdentity("SQLite", file, "main");
		} catch (SQLException e) {
			return DatabaseIdentity.UNKNOWN;
		}
	}

	@Override
	public TableIdentity resolveTable(Connection connection, String schemaName, String tableName) throws SQLException {
		return table(connection, schemaName, tableName);
	}

	/** @return the ordinary table, or {@code null} */
	static TableIdentity table(Connection connection, String schemaName, String tableName) throws SQLException {
		if (tableName == null) {
			return null;
		}
		String schema = schemaName == null ? "main" : schemaName;
		try (PreparedStatement statement = connection.prepareStatement(
				"SELECT name FROM pragma_table_list WHERE schema = ? AND lower(name) = lower(?) AND type = 'table'")) {
			statement.setString(1, schema);
			statement.setString(2, tableName);
			try (ResultSet rs = statement.executeQuery()) {
				return rs.next() ? new TableIdentity(0, schema, tableName, uid(schema, tableName)) : null;
			}
		}
	}

	/** SQLite names are not case sensitive. */
	static String uid(String schemaName, String tableName) {
		return (schemaName == null ? "main" : schemaName).toLowerCase(java.util.Locale.ROOT) + "."
				+ tableName.toLowerCase(java.util.Locale.ROOT);
	}

	/** The timeouts are set over the run: see {@link #setSessionTimeouts}. */
	@Override
	public void setTimeouts(Connection connection, Duration lockTimeout, Duration statementTimeout) {
	}

	/** @return {@code 0}: see the description of the class */
	@Override
	public int queryTimeoutSeconds(Duration statementTimeout) {
		return 0;
	}

	@Override
	public Map<String, String> setSessionTimeouts(Connection connection, Duration lockTimeout,
			Duration statementTimeout) throws SQLException {
		String saved = Long.toString(busyTimeout(connection));
		long millis = shorter(millis(lockTimeout), millis(statementTimeout));
		if (millis > 0) {
			setBusyTimeout(connection, millis);
		}
		return Map.of(BUSY_TIMEOUT, saved);
	}

	@Override
	public boolean restoreSessionSettings(Connection connection, Map<String, String> settings) throws SQLException {
		String saved = settings.get(BUSY_TIMEOUT);
		if (saved == null) {
			return true;
		}
		long value = Long.parseLong(saved);
		setBusyTimeout(connection, value);
		return busyTimeout(connection) == value;
	}

	@Override
	public Instant currentTime(Connection connection) throws SQLException {
		try (PreparedStatement statement = connection
				.prepareStatement("SELECT strftime('%Y-%m-%dT%H:%M:%fZ', 'now')");
				ResultSet rs = statement.executeQuery()) {
			rs.next();
			return Instant.parse(rs.getString(1));
		}
	}

	private static long busyTimeout(Connection connection) throws SQLException {
		try (Statement statement = connection.createStatement();
				ResultSet rs = statement.executeQuery("PRAGMA busy_timeout")) {
			return rs.next() ? rs.getLong(1) : 0;
		}
	}

	private static void setBusyTimeout(Connection connection, long millis) throws SQLException {
		try (Statement statement = connection.createStatement()) {
			statement.execute("PRAGMA busy_timeout = " + millis);
		}
	}

	/** @return the shorter positive value, or {@code 0} for neither */
	static long shorter(long a, long b) {
		if (a <= 0) {
			return Math.max(b, 0);
		}
		return b <= 0 ? a : Math.min(a, b);
	}

	static long millis(Duration value) {
		return value == null || value.isNegative() ? 0 : Math.min(Integer.MAX_VALUE, value.toMillis());
	}
}
