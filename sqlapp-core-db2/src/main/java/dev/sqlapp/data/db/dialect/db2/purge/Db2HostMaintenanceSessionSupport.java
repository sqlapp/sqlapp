/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.db2.purge;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;

import dev.sqlapp.data.db.maintenance.DatabaseIdentity;
import dev.sqlapp.data.db.maintenance.InJvmMaintenanceSessionSupport;
import dev.sqlapp.data.db.maintenance.InJvmRunLocks;

/**
 * Session operations of row purge on the Db2 host platforms, Db2 for z/OS and
 * Db2 for i.
 * <ul>
 * <li>Run lock: kept in this JVM by database and table; runs of other processes
 * are not excluded. The host platforms have no {@code DBMS_LOCK} module.</li>
 * <li>Identity: {@code CURRENT SERVER}, the location name of z/OS (one name for
 * a data sharing group) or the relational database name of IBM i.</li>
 * <li>Timeouts: the statement timeout is the JDBC query timeout, in whole
 * seconds rounded up. A subclass sets the lock timeout where the platform has
 * one for the session.</li>
 * <li>Clock: {@code CURRENT TIMESTAMP - CURRENT TIMEZONE}, read as UTC.</li>
 * </ul>
 */
public abstract class Db2HostMaintenanceSessionSupport extends InJvmMaintenanceSessionSupport {

	private final String productName;

	/**
	 * @param productName name of the product in the identity
	 * @param locks       the locks of the platform, shared by every instance
	 */
	protected Db2HostMaintenanceSessionSupport(String productName, InJvmRunLocks locks) {
		super(locks);
		this.productName = productName;
	}

	@Override
	public DatabaseIdentity identify(Connection connection) {
		try (PreparedStatement statement = connection
				.prepareStatement("SELECT RTRIM(CURRENT SERVER) FROM SYSIBM.SYSDUMMY1");
				ResultSet rs = statement.executeQuery()) {
			String server = rs.next() ? rs.getString(1) : null;
			return server == null ? DatabaseIdentity.UNKNOWN : new DatabaseIdentity(productName, server, server);
		} catch (SQLException e) {
			return DatabaseIdentity.UNKNOWN;
		}
	}

	/** Nothing is set for the transaction; see {@link #setSessionTimeouts}. */
	@Override
	public void setTimeouts(Connection connection, Duration lockTimeout, Duration statementTimeout)
			throws SQLException {
	}

	@Override
	public int queryTimeoutSeconds(Duration statementTimeout) {
		return seconds(statementTimeout);
	}

	/** No session setting is changed: the lock timeout comes from the server. */
	@Override
	public Map<String, String> setSessionTimeouts(Connection connection, Duration lockTimeout,
			Duration statementTimeout) throws SQLException {
		return Map.of();
	}

	@Override
	public boolean restoreSessionSettings(Connection connection, Map<String, String> settings) throws SQLException {
		return true;
	}

	@Override
	public Instant currentTime(Connection connection) throws SQLException {
		try (PreparedStatement statement = connection
				.prepareStatement("SELECT CURRENT TIMESTAMP - CURRENT TIMEZONE FROM SYSIBM.SYSDUMMY1");
				ResultSet rs = statement.executeQuery()) {
			if (rs.next()) {
				Timestamp value = rs.getTimestamp(1);
				if (value != null) {
					return value.toLocalDateTime().toInstant(ZoneOffset.UTC);
				}
			}
		}
		throw new SQLException("CURRENT TIMESTAMP - CURRENT TIMEZONE returned no value");
	}

	/** @return whole seconds, rounded up, or {@code 0} for no limit */
	public static int seconds(Duration value) {
		if (value == null || value.isZero() || value.isNegative()) {
			return 0;
		}
		long seconds = value.toSeconds();
		return (int) Math.min(Integer.MAX_VALUE, value.minusSeconds(seconds).isZero() ? seconds : seconds + 1);
	}
}
