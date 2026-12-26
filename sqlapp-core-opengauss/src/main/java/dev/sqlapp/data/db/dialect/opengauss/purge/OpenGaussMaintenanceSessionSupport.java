/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.opengauss.purge;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Savepoint;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import dev.sqlapp.data.db.dialect.postgres.partition.PostgresPartitionApplySupport;
import dev.sqlapp.data.db.maintenance.DatabaseIdentity;
import dev.sqlapp.data.db.maintenance.MaintenanceSessionSupport;
import dev.sqlapp.data.db.maintenance.TableIdentity;

/**
 * Session operations of maintenance on openGauss, for row purge. Partition
 * maintenance is not supported on openGauss.
 * <ul>
 * <li>Run lock: the advisory lock of PostgreSQL,
 * {@code pg_try_advisory_xact_lock(int, int)} or
 * {@code pg_try_advisory_lock(int, int)} with
 * {@link PostgresPartitionApplySupport#LOCK_KEY} and the OID of the table. It
 * excludes other sessions.</li>
 * <li>Timeouts: openGauss has no {@code lock_timeout}. A wait for a row lock
 * ends after {@code update_lockwait_timeout}, and a wait for any other lock,
 * such as a table or advisory lock, after {@code lockwait_timeout}; both are
 * set to the lock timeout. {@code statement_timeout} cancels a statement with
 * {@code 57014}.</li>
 * <li>Identity: {@code system_identifier} of {@code pg_control_system()}, the
 * database OID and the database name.</li>
 * <li>Clock: {@code clock_timestamp()}.</li>
 * </ul>
 */
public class OpenGaussMaintenanceSessionSupport implements MaintenanceSessionSupport {

	/** The settings that the timeouts change, the lock settings first. */
	static final List<String> SETTINGS = List.of("lockwait_timeout", "update_lockwait_timeout", "statement_timeout");

	@Override
	public DatabaseIdentity identify(Connection connection) {
		return new DatabaseIdentity(queryQuietly(connection, "SELECT system_identifier::text FROM pg_control_system()"),
				queryQuietly(connection, "SELECT oid::text FROM pg_database WHERE datname = current_database()"),
				queryQuietly(connection, "SELECT current_database()"));
	}

	/** An ordinary or partitioned table: openGauss gives both {@code relkind = 'r'}. */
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
		String lock = millis(lockTimeout) + "ms";
		setConfig(connection, "lockwait_timeout", lock, true);
		setConfig(connection, "update_lockwait_timeout", lock, true);
		setConfig(connection, "statement_timeout", millis(statementTimeout) + "ms", true);
	}

	@Override
	public boolean tryLock(Connection connection, TableIdentity table) throws SQLException {
		return lockFunction(connection, "pg_try_advisory_xact_lock", table);
	}

	/**
	 * Waits for the run lock with {@code lockwait_timeout} set to {@code wait}
	 * inside a savepoint, so that rolling back to it after a timeout also puts the
	 * setting back.
	 */
	@Override
	public boolean lock(Connection connection, TableIdentity table, Duration wait) throws SQLException {
		String previous = currentSetting(connection, "lockwait_timeout");
		Savepoint savepoint = connection.getAutoCommit() ? null : connection.setSavepoint();
		setConfig(connection, "lockwait_timeout", millis(wait) + "ms", true);
		try (PreparedStatement statement = connection.prepareStatement("SELECT pg_catalog.pg_advisory_xact_lock(?, ?)")) {
			statement.setInt(1, PostgresPartitionApplySupport.LOCK_KEY);
			statement.setInt(2, PostgresPartitionApplySupport.lockKey(table.id()));
			try (ResultSet rs = statement.executeQuery()) {
				rs.next();
			}
			if (savepoint != null) {
				connection.releaseSavepoint(savepoint);
			}
		} catch (SQLException e) {
			if (OpenGaussRowPurgeSupport.LOCK_WAIT_TIMEOUT.equals(e.getSQLState()) && savepoint != null) {
				connection.rollback(savepoint);
				return false;
			}
			throw e;
		}
		setConfig(connection, "lockwait_timeout", previous, true);
		return true;
	}

	@Override
	public Instant currentTime(Connection connection) throws SQLException {
		try (PreparedStatement statement = connection.prepareStatement("SELECT pg_catalog.clock_timestamp()");
				ResultSet rs = statement.executeQuery()) {
			rs.next();
			return rs.getObject(1, OffsetDateTime.class).toInstant();
		}
	}

	@Override
	public boolean tryLockSession(Connection connection, TableIdentity table) throws SQLException {
		return lockFunction(connection, "pg_try_advisory_lock", table);
	}

	@Override
	public boolean unlockSession(Connection connection, TableIdentity table) throws SQLException {
		return lockFunction(connection, "pg_advisory_unlock", table);
	}

	@Override
	public Map<String, String> setSessionTimeouts(Connection connection, Duration lockTimeout,
			Duration statementTimeout) throws SQLException {
		Map<String, String> saved = new LinkedHashMap<>();
		for (String name : SETTINGS) {
			saved.put(name, currentSetting(connection, name));
		}
		String lock = millis(lockTimeout) + "ms";
		setConfig(connection, "lockwait_timeout", lock, false);
		setConfig(connection, "update_lockwait_timeout", lock, false);
		setConfig(connection, "statement_timeout", millis(statementTimeout) + "ms", false);
		return saved;
	}

	@Override
	public boolean restoreSessionSettings(Connection connection, Map<String, String> settings) throws SQLException {
		for (Map.Entry<String, String> setting : settings.entrySet()) {
			setConfig(connection, setting.getKey(), setting.getValue(), false);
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
	 * @return whole milliseconds, rounded up, so that a positive time never
	 *         becomes 0, which openGauss reads as no limit
	 */
	static long millis(Duration value) {
		if (value.isNegative() || value.isZero()) {
			throw new IllegalArgumentException("A time limit must be positive: " + value);
		}
		long millis = value.toMillis();
		return value.minusMillis(millis).isZero() ? millis : millis + 1;
	}

	private static boolean lockFunction(Connection connection, String function, TableIdentity table)
			throws SQLException {
		try (PreparedStatement statement = connection.prepareStatement("SELECT pg_catalog." + function + "(?, ?)")) {
			statement.setInt(1, PostgresPartitionApplySupport.LOCK_KEY);
			statement.setInt(2, PostgresPartitionApplySupport.lockKey(table.id()));
			try (ResultSet rs = statement.executeQuery()) {
				return rs.next() && dev.sqlapp.data.db.dialect.postgres.purge.PostgresRowPurgeSupport.bool(rs, 1);
			}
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

	private static void setConfig(Connection connection, String name, String value, boolean local)
			throws SQLException {
		try (PreparedStatement statement = connection
				.prepareStatement("SELECT pg_catalog.set_config(?, ?, " + local + ")")) {
			statement.setString(1, name);
			statement.setString(2, value);
			try (ResultSet rs = statement.executeQuery()) {
				rs.next();
			}
		}
	}

	/** Reads one value, or {@code null}; a failure is rolled back to a savepoint. */
	private static String queryQuietly(Connection connection, String sql) {
		Savepoint savepoint = null;
		try {
			savepoint = connection.getAutoCommit() ? null : connection.setSavepoint();
			String value;
			try (PreparedStatement statement = connection.prepareStatement(sql);
					ResultSet rs = statement.executeQuery()) {
				value = rs.next() ? rs.getString(1) : null;
			}
			if (savepoint != null) {
				connection.releaseSavepoint(savepoint);
			}
			return value;
		} catch (SQLException e) {
			if (savepoint != null) {
				try {
					connection.rollback(savepoint);
				} catch (SQLException ignore) {
					// the connection is lost
				}
			}
			return null;
		}
	}
}
