/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.db2.i.purge;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

import dev.sqlapp.data.db.dialect.db2.purge.Db2HostMaintenanceSessionSupport;
import dev.sqlapp.data.db.maintenance.InJvmRunLocks;
import dev.sqlapp.data.db.maintenance.TableIdentity;

/**
 * Session operations of row purge on Db2 for i 7.4 to 7.6. See
 * {@link Db2HostMaintenanceSessionSupport} for the run lock, the identity and
 * the clock.
 * <p>
 * Db2 for i has no lock timeout for the session: a row lock is waited for as
 * long as the record wait time of the file ({@code WAITRCD} of
 * {@code CHGPF}, 60 seconds by default), so {@code lockTimeout} is not applied.
 * {@code statementTimeout} is the JDBC query timeout. A table is identified by
 * its schema and name.
 * </p>
 */
public class Db2IMaintenanceSessionSupport extends Db2HostMaintenanceSessionSupport {

	private static final InJvmRunLocks LOCKS = new InJvmRunLocks();

	public Db2IMaintenanceSessionSupport() {
		super("Db2 for i", LOCKS);
	}

	@Override
	public TableIdentity resolveTable(Connection connection, String schemaName, String tableName) throws SQLException {
		return table(connection, schemaName, tableName);
	}

	/** @return the SQL table, or {@code null} */
	static TableIdentity table(Connection connection, String schemaName, String tableName) throws SQLException {
		if (schemaName == null || tableName == null) {
			return null;
		}
		try (PreparedStatement statement = connection.prepareStatement(
				"SELECT TABLE_SCHEMA, TABLE_NAME FROM QSYS2.SYSTABLES WHERE TABLE_SCHEMA = ? AND TABLE_NAME = ? "
						+ "AND TABLE_TYPE = 'T'")) {
			statement.setString(1, schemaName);
			statement.setString(2, tableName);
			try (ResultSet rs = statement.executeQuery()) {
				return rs.next() ? identity(rs.getString(1), rs.getString(2)) : null;
			}
		}
	}

	/** @return the identity of the table, by schema and name */
	static TableIdentity identity(String schema, String table) {
		String s = schema.stripTrailing();
		String t = table.stripTrailing();
		return new TableIdentity(0, s, t, s + "." + t);
	}
}
