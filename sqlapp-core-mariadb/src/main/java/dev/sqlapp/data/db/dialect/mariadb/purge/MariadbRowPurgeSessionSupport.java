/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mariadb.purge;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

import dev.sqlapp.data.db.dialect.mariadb.partition.MariadbPartitionApplySupport;
import dev.sqlapp.data.db.dialect.mysql.purge.MySqlRowPurgeSessionSupport;

/**
 * Session operations of maintenance on MariaDB 10.5 and later: those of
 * partition maintenance, with the same named run lock, and
 * {@code innodb_lock_wait_timeout} for the row locks of row purge. MariaDB
 * {@code max_statement_time} also limits a {@code DELETE}; the JDBC query
 * timeout is set as well.
 */
public class MariadbRowPurgeSessionSupport extends MariadbPartitionApplySupport {

	/**
	 * @param nativeConvert as for {@link MariadbPartitionApplySupport}; the session
	 *                      operations do not depend on it
	 */
	public MariadbRowPurgeSessionSupport(boolean nativeConvert) {
		super(nativeConvert);
	}

	@Override
	public Map<String, String> setSessionTimeouts(Connection connection, Duration lockTimeout,
			Duration statementTimeout) throws SQLException {
		Map<String, String> saved = new LinkedHashMap<>(
				super.setSessionTimeouts(connection, lockTimeout, statementTimeout));
		MySqlRowPurgeSessionSupport.setInnodbLockWait(connection, saved, lockTimeout);
		return saved;
	}
}
