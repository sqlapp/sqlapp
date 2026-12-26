/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mysql.purge;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

import dev.sqlapp.data.db.dialect.mysql.partition.MySqlPartitionApplySupport;

/**
 * Session operations of maintenance on MySQL 8.0 and later: those of partition
 * maintenance, with the same named run lock, so that every kind of maintenance
 * excludes the others on a table.
 * <p>
 * {@link #setSessionTimeouts} also sets {@code innodb_lock_wait_timeout}, which
 * limits the wait for InnoDB row locks of a {@code DELETE};
 * {@code lock_wait_timeout} limits only metadata locks. The statement timeout
 * of a {@code DELETE} is the JDBC query timeout of the driver, because
 * {@code max_execution_time} limits only {@code SELECT}. Both settings are put
 * back by {@link #restoreSessionSettings}.
 * </p>
 */
public class MySqlRowPurgeSessionSupport extends MySqlPartitionApplySupport {

	/** Session variable of the InnoDB row lock wait, in whole seconds. */
	static final String INNODB_LOCK_WAIT_TIMEOUT = "innodb_lock_wait_timeout";

	@Override
	public Map<String, String> setSessionTimeouts(Connection connection, Duration lockTimeout,
			Duration statementTimeout) throws SQLException {
		Map<String, String> saved = new LinkedHashMap<>(
				super.setSessionTimeouts(connection, lockTimeout, statementTimeout));
		setInnodbLockWait(connection, saved, lockTimeout);
		return saved;
	}

	/**
	 * Saves {@code innodb_lock_wait_timeout} of the session in {@code saved} and
	 * sets it to {@code lockTimeout} in whole seconds, rounded up.
	 *
	 * @param saved settings to put back later; the setting is added
	 */
	public static void setInnodbLockWait(Connection connection, Map<String, String> saved, Duration lockTimeout)
			throws SQLException {
		try (Statement statement = connection.createStatement()) {
			try (ResultSet rs = statement.executeQuery("SELECT @@SESSION." + INNODB_LOCK_WAIT_TIMEOUT)) {
				saved.put(INNODB_LOCK_WAIT_TIMEOUT, rs.next() ? rs.getString(1) : null);
			}
			if (lockTimeout != null) {
				statement.execute("SET SESSION " + INNODB_LOCK_WAIT_TIMEOUT + " = " + seconds(lockTimeout));
			}
		}
	}

	/**
	 * @return whole seconds, rounded up, at least 1
	 */
	static long seconds(Duration duration) {
		long seconds = duration.getSeconds() + (duration.getNano() > 0 ? 1 : 0);
		return Math.max(1, seconds);
	}
}
