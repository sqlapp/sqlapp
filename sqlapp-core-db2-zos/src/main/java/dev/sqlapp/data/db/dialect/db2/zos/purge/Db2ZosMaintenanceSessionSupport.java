/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.db2.zos.purge;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.Map;

import dev.sqlapp.data.db.dialect.db2.purge.Db2HostMaintenanceSessionSupport;
import dev.sqlapp.data.db.maintenance.InJvmRunLocks;
import dev.sqlapp.data.db.maintenance.TableIdentity;

/**
 * Session operations of row purge on Db2 for z/OS 12 and 13. See
 * {@link Db2HostMaintenanceSessionSupport} for the run lock, the identity and
 * the clock.
 * <p>
 * Lock timeout: Db2 13 sets {@code CURRENT LOCK TIMEOUT} for the session
 * (function level 500), in whole seconds from 0 to 32767, and puts the value
 * of before back after each table. Db2 12 has no such special register: the
 * lock timeout is the {@code IRLMRWT} subsystem parameter, and
 * {@code lockTimeout} is not applied.
 * </p>
 * <p>
 * A table is identified by {@code DBID} and {@code OBID}, which a dropped and
 * recreated table does not keep, and by its creation time.
 * </p>
 */
public class Db2ZosMaintenanceSessionSupport extends Db2HostMaintenanceSessionSupport {

	/** Name of the saved lock timeout in the session settings. */
	static final String LOCK_TIMEOUT = "CURRENT LOCK TIMEOUT";

	private static final InJvmRunLocks LOCKS = new InJvmRunLocks();

	private static final int MAX_LOCK_TIMEOUT = 32767;

	private final boolean lockTimeoutRegister;

	/**
	 * @param lockTimeoutRegister whether the server has
	 *                            {@code CURRENT LOCK TIMEOUT} (Db2 13)
	 */
	public Db2ZosMaintenanceSessionSupport(boolean lockTimeoutRegister) {
		super("Db2 for z/OS", LOCKS);
		this.lockTimeoutRegister = lockTimeoutRegister;
	}

	/** @return whether {@code lockTimeout} is applied */
	public boolean hasLockTimeout() {
		return lockTimeoutRegister;
	}

	@Override
	public TableIdentity resolveTable(Connection connection, String schemaName, String tableName) throws SQLException {
		return table(connection, schemaName, tableName);
	}

	/**
	 * @return the regular, history or archive table, or {@code null}
	 */
	static TableIdentity table(Connection connection, String schemaName, String tableName) throws SQLException {
		if (schemaName == null || tableName == null) {
			return null;
		}
		try (PreparedStatement statement = connection
				.prepareStatement("SELECT CREATOR, NAME, DBID, OBID, CREATEDTS FROM SYSIBM.SYSTABLES "
						+ "WHERE CREATOR = ? AND NAME = ? AND TYPE IN ('T', 'H', 'R')")) {
			statement.setString(1, schemaName);
			statement.setString(2, tableName);
			try (ResultSet rs = statement.executeQuery()) {
				return rs.next()
						? identity(rs.getString(1), rs.getString(2), rs.getInt(3), rs.getInt(4), rs.getObject(5))
						: null;
			}
		}
	}

	/**
	 * @param createdAt {@code CREATEDTS}
	 * @return the identity: {@code DBID} and {@code OBID} as the id, the creation
	 *         time in the uid
	 */
	static TableIdentity identity(String schema, String table, int dbid, int obid, Object createdAt) {
		return new TableIdentity(((long) dbid << 16) | (obid & 0xFFFFL), schema.stripTrailing(),
				table.stripTrailing(), createdAt == null ? null : dbid + "." + obid + "@" + createdAt);
	}

	/** Sets {@code CURRENT LOCK TIMEOUT} on Db2 13; nothing on Db2 12. */
	@Override
	public Map<String, String> setSessionTimeouts(Connection connection, Duration lockTimeout,
			Duration statementTimeout) throws SQLException {
		if (!lockTimeoutRegister || lockTimeout == null) {
			return Map.of();
		}
		int saved = currentLockTimeout(connection);
		execute(connection, "SET CURRENT LOCK TIMEOUT " + lockTimeoutSeconds(lockTimeout));
		return Map.of(LOCK_TIMEOUT, Integer.toString(saved));
	}

	@Override
	public boolean restoreSessionSettings(Connection connection, Map<String, String> settings) throws SQLException {
		String saved = settings.get(LOCK_TIMEOUT);
		if (saved == null) {
			return true;
		}
		int value = Integer.parseInt(saved);
		execute(connection, "SET CURRENT LOCK TIMEOUT " + value);
		return currentLockTimeout(connection) == value;
	}

	/** @return whole seconds, rounded up, from 0 (no wait) to 32767 */
	static int lockTimeoutSeconds(Duration value) {
		return Math.min(MAX_LOCK_TIMEOUT, seconds(value));
	}

	private static int currentLockTimeout(Connection connection) throws SQLException {
		try (PreparedStatement statement = connection
				.prepareStatement("SELECT CURRENT LOCK TIMEOUT FROM SYSIBM.SYSDUMMY1");
				ResultSet rs = statement.executeQuery()) {
			if (!rs.next()) {
				throw new SQLException("CURRENT LOCK TIMEOUT returned no row");
			}
			return rs.getInt(1);
		}
	}

	private static void execute(Connection connection, String sql) throws SQLException {
		try (Statement statement = connection.createStatement()) {
			statement.execute(sql);
		}
	}
}
