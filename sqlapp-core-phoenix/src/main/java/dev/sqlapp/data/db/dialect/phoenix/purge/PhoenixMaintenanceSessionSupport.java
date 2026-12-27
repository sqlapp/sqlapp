/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.phoenix.purge;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;

import dev.sqlapp.data.db.maintenance.DatabaseIdentity;
import dev.sqlapp.data.db.maintenance.InJvmMaintenanceSessionSupport;
import dev.sqlapp.data.db.maintenance.InJvmRunLocks;
import dev.sqlapp.data.db.maintenance.TableIdentity;

/**
 * Session operations of row purge on Apache Phoenix 4.7 and later.
 * <ul>
 * <li>Run lock: Phoenix has no named lock, so it is kept in this JVM by cluster
 * and table; runs of other processes are not excluded.</li>
 * <li>Identity: the cluster of the JDBC URL, its ZooKeeper quorum, port and root
 * node, or the URL of the query server; a principal, a keytab and properties
 * after {@code ;} are left out. A table is identified by its schema and
 * name.</li>
 * <li>Timeouts: Phoenix takes no row lock, so there is no lock timeout; the
 * statement timeout is the JDBC query timeout.</li>
 * <li>Clock: {@code CURRENT_DATE()}, which Phoenix takes from the region server
 * when the query starts, in milliseconds since the epoch.</li>
 * </ul>
 */
public class PhoenixMaintenanceSessionSupport extends InJvmMaintenanceSessionSupport {

	private static final InJvmRunLocks LOCKS = new InJvmRunLocks();

	public PhoenixMaintenanceSessionSupport() {
		super(LOCKS);
	}

	@Override
	public DatabaseIdentity identify(Connection connection) {
		try {
			String cluster = cluster(connection.getMetaData().getURL());
			return cluster == null ? DatabaseIdentity.UNKNOWN : new DatabaseIdentity("Apache Phoenix", cluster, cluster);
		} catch (SQLException e) {
			return DatabaseIdentity.UNKNOWN;
		}
	}

	/**
	 * @param url JDBC URL, such as {@code jdbc:phoenix:zk1,zk2:2181:/hbase:user@REALM:/keytab}
	 *            or {@code jdbc:phoenix:thin:url=http://host:8765;serialization=PROTOBUF}
	 * @return the cluster without credentials, such as {@code zk1,zk2:2181:/hbase},
	 *         or {@code null}
	 */
	static String cluster(String url) {
		if (url == null) {
			return null;
		}
		String rest = url.replaceFirst("(?i)^jdbc:phoenix(\\+\\w+)?:", "");
		if (rest.regionMatches(true, 0, "thin:", 0, 5)) {
			for (String part : rest.substring(5).split(";")) {
				if (part.regionMatches(true, 0, "url=", 0, 4)) {
					return part.substring(4).replaceFirst("//[^/@]*@", "//");
				}
			}
			return null;
		}
		int semicolon = rest.indexOf(';');
		String[] parts = (semicolon >= 0 ? rest.substring(0, semicolon) : rest).split(":", -1);
		if (parts[0].isBlank()) {
			return null;
		}
		// quorum[:port][:rootNode][:principal[:keytab]]
		StringBuilder cluster = new StringBuilder(parts[0]);
		int i = 1;
		if (i < parts.length && !parts[i].isEmpty() && parts[i].chars().allMatch(Character::isDigit)) {
			cluster.append(':').append(parts[i++]);
		}
		if (i < parts.length && parts[i].startsWith("/")) {
			cluster.append(':').append(parts[i]);
		}
		return cluster.toString();
	}

	@Override
	public TableIdentity resolveTable(Connection connection, String schemaName, String tableName) throws SQLException {
		return table(connection, schemaName, tableName);
	}

	/** @return the user table, or {@code null} */
	static TableIdentity table(Connection connection, String schemaName, String tableName) throws SQLException {
		if (tableName == null) {
			return null;
		}
		String sql = "SELECT TABLE_TYPE FROM SYSTEM.CATALOG WHERE TENANT_ID IS NULL AND COLUMN_NAME IS NULL "
				+ "AND COLUMN_FAMILY IS NULL AND TABLE_TYPE = 'u' AND "
				+ (schemaName == null ? "TABLE_SCHEM IS NULL AND TABLE_NAME = ?" : "TABLE_SCHEM = ? AND TABLE_NAME = ?");
		try (PreparedStatement statement = connection.prepareStatement(sql)) {
			int index = 1;
			if (schemaName != null) {
				statement.setString(index++, schemaName);
			}
			statement.setString(index, tableName);
			try (ResultSet rs = statement.executeQuery()) {
				return rs.next() ? identity(schemaName, tableName) : null;
			}
		}
	}

	static TableIdentity identity(String schemaName, String tableName) {
		return new TableIdentity(0, schemaName, tableName, (schemaName == null ? "" : schemaName) + "." + tableName);
	}

	/** Phoenix takes no row lock: nothing is set. */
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
	public Instant currentTime(Connection connection) throws SQLException {
		try (PreparedStatement statement = connection
				.prepareStatement("SELECT CURRENT_DATE() FROM SYSTEM.CATALOG LIMIT 1");
				ResultSet rs = statement.executeQuery()) {
			if (rs.next()) {
				Timestamp value = rs.getTimestamp(1);
				if (value != null) {
					return Instant.ofEpochMilli(value.getTime());
				}
			}
		}
		throw new SQLException("CURRENT_DATE() returned no value");
	}
}
