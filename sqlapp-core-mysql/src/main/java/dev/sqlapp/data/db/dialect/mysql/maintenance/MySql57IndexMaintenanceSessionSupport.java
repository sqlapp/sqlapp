/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mysql.maintenance;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.util.Map;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.mysql.partition.MySqlPartitionApplySupport;

/**
 * Index-only sessions on MySQL 5.7: existing server identity and cooperative run
 * locks, metadata lock timeout and JDBC statement timeout. No atomic DDL promise.
 * It does not use max_execution_time, which never limits the rebuild DDL.
 */
public class MySql57IndexMaintenanceSessionSupport extends MySqlPartitionApplySupport {
	@Override
	public String applyProblem(Connection connection) throws SQLException {
		var dialect = DialectResolver.getInstance().getDialect(connection);
		return "MySQL".equalsIgnoreCase(dialect.getProductName())
				&& connection.getMetaData().getDatabaseMajorVersion() == 5
				&& connection.getMetaData().getDatabaseMinorVersion() == 7 ? null
				: "MySQL 5.7 index maintenance sessions require a MySQL 5.7 server";
	}

	@Override
	public Map<String, String> setSessionTimeouts(Connection connection, Duration lockTimeout,
			Duration statementTimeout) throws SQLException {
		try (var statement = connection.createStatement();
				var rows = statement.executeQuery("SELECT @@SESSION.lock_wait_timeout")) {
			if (!rows.next()) throw new SQLException("MySQL metadata lock timeout is unavailable");
			final var saved = Map.of("lock_wait_timeout", rows.getString(1));
			if (lockTimeout != null) {
				try (var set = connection.createStatement()) {
					set.execute("SET SESSION lock_wait_timeout = " + Math.max(1,
							lockTimeout.getSeconds() + (lockTimeout.getNano() > 0 ? 1 : 0)));
				}
			}
			return saved;
		}
	}
}
