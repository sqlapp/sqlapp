/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-mdb.
 */
package dev.sqlapp.data.db.dialect.mdb.purge;

import java.io.File;
import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Map;

import io.github.spannm.jackcess.Database;
import io.github.spannm.jackcess.TableMetaData;
import dev.sqlapp.data.db.maintenance.DatabaseIdentity;
import dev.sqlapp.data.db.maintenance.InJvmMaintenanceSessionSupport;
import dev.sqlapp.data.db.maintenance.InJvmRunLocks;
import dev.sqlapp.data.db.maintenance.TableIdentity;
import net.ucanaccess.jdbc.UcanaccessConnection;

/**
 * Session operations of row purge on Microsoft Access files through UCanAccess.
 * <ul>
 * <li>Run lock: kept in this JVM by file and table. Runs of other processes are
 * not excluded.</li>
 * <li>Identity: the absolute path of the file, without the options of the JDBC
 * URL, such as a password. A table is identified by its name; Access has no
 * schemas.</li>
 * <li>Timeouts: UCanAccess has no lock wait timeout. Connections of one JVM to
 * the same file share one SQL mirror, whose row locks they wait for; the
 * statement timeout is the JDBC query timeout.</li>
 * <li>Clock: the clock of this JVM, which is also the clock of {@code NOW()},
 * as an Access file has no server.</li>
 * </ul>
 */
public class MdbMaintenanceSessionSupport extends InJvmMaintenanceSessionSupport {

	private static final InJvmRunLocks LOCKS = new InJvmRunLocks();

	public MdbMaintenanceSessionSupport() {
		super(LOCKS);
	}

	/**
	 * @return the Access file of the connection, as UCanAccess keeps it open, or
	 *         {@code null} when the connection is not a UCanAccess connection
	 */
	static Database database(Connection connection) throws SQLException {
		UcanaccessConnection access;
		// UCanAccess delegates Wrapper methods to HSQLDB, even for its own class.
		if (connection instanceof UcanaccessConnection direct) {
			access = direct;
		} else if (connection.isWrapperFor(UcanaccessConnection.class)) {
			access = connection.unwrap(UcanaccessConnection.class);
		} else {
			return null;
		}
		return access.getDbIO();
	}

	@Override
	public DatabaseIdentity identify(Connection connection) {
		try {
			Database database = database(connection);
			File file = database == null ? null : database.getFile();
			if (file == null) {
				return DatabaseIdentity.UNKNOWN;
			}
			String path = file.toPath().toAbsolutePath().normalize().toString();
			return new DatabaseIdentity("Microsoft Access", path, file.getName());
		} catch (SQLException e) {
			return DatabaseIdentity.UNKNOWN;
		}
	}

	@Override
	public TableIdentity resolveTable(Connection connection, String schemaName, String tableName) throws SQLException {
		if (tableName == null) {
			return null;
		}
		Database database = database(connection);
		if (database == null) {
			return null;
		}
		try {
			TableMetaData metadata = database.getTableMetaData(tableName);
			if (metadata == null || metadata.isLinked() || metadata.isSystem()) {
				return null;
			}
			return identity(schemaName, metadata.getName());
		} catch (IOException e) {
			throw new SQLException("The Access tables cannot be read: " + e.getMessage(), e);
		}
	}

	/** @return the identity of a table by its name, which Access compares without case */
	static TableIdentity identity(String schemaName, String tableName) {
		return new TableIdentity(0, schemaName, tableName, tableName.toUpperCase(Locale.ROOT));
	}

	/** UCanAccess has no lock wait timeout: nothing is set. */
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
	public Instant currentTime(Connection connection) {
		return Instant.now();
	}
}
