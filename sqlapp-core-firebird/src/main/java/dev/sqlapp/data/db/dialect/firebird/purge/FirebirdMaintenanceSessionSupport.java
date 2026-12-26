/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.firebird.purge;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Map;

import org.firebirdsql.gds.TransactionParameterBuffer;
import org.firebirdsql.jaybird.fb.constants.TpbItems;
import org.firebirdsql.jdbc.FirebirdConnection;

import dev.sqlapp.data.db.maintenance.DatabaseIdentity;
import dev.sqlapp.data.db.maintenance.InJvmMaintenanceSessionSupport;
import dev.sqlapp.data.db.maintenance.InJvmRunLocks;
import dev.sqlapp.data.db.maintenance.TableIdentity;

/**
 * Session operations of maintenance on Firebird 4.0 and later, through Jaybird.
 * <ul>
 * <li>Run lock: Firebird has no named lock, so it is kept in this JVM by
 * database and table; runs of other processes are not excluded.</li>
 * <li>Identity: the file name and creation time of the database
 * ({@code MON$DATABASE}), and {@code RDB$RELATION_ID} of the table.</li>
 * <li>Lock timeout: the {@code isc_tpb_lock_timeout} of the transactions of the
 * connection, set over the run and put back after it, in whole seconds. A lock
 * wait that ends reports {@code isc_deadlock}.</li>
 * <li>Statement timeout: the JDBC query timeout, which also ends a statement
 * that waits for a lock.</li>
 * <li>Clock: {@code CURRENT_TIMESTAMP}, with its time zone. Firebird 3.0 is not
 * supported: its timestamps have no time zone, so its clock cannot be compared,
 * and it has no statement timeout.</li>
 * </ul>
 */
public class FirebirdMaintenanceSessionSupport extends InJvmMaintenanceSessionSupport {

	/** The setting that {@link #setSessionTimeouts} gives. */
	public static final String LOCK_TIMEOUT = "isc_tpb_lock_timeout";

	private static final InJvmRunLocks LOCKS = new InJvmRunLocks();

	public FirebirdMaintenanceSessionSupport() {
		super(LOCKS);
	}

	@Override
	public DatabaseIdentity identify(Connection connection) {
		try (PreparedStatement statement = connection
				.prepareStatement("SELECT MON$DATABASE_NAME, MON$CREATION_DATE FROM MON$DATABASE");
				ResultSet rs = statement.executeQuery()) {
			if (!rs.next()) {
				return DatabaseIdentity.UNKNOWN;
			}
			return new DatabaseIdentity("Firebird", rs.getString(2), rs.getString(1));
		} catch (SQLException e) {
			return DatabaseIdentity.UNKNOWN;
		}
	}

	@Override
	public TableIdentity resolveTable(Connection connection, String schemaName, String tableName) throws SQLException {
		return table(connection, tableName);
	}

	/** @return the persistent table, or {@code null} */
	static TableIdentity table(Connection connection, String tableName) throws SQLException {
		if (tableName == null) {
			return null;
		}
		try (PreparedStatement statement = connection.prepareStatement("SELECT r.RDB$RELATION_ID FROM RDB$RELATIONS r "
				+ "WHERE r.RDB$RELATION_NAME = ? AND " + FirebirdRowPurgeSupport.PERSISTENT)) {
			statement.setString(1, tableName);
			try (ResultSet rs = statement.executeQuery()) {
				return rs.next() ? new TableIdentity(rs.getLong(1), null, tableName) : null;
			}
		}
	}

	/** The lock timeout is set over the run: see {@link #setSessionTimeouts}. */
	@Override
	public void setTimeouts(Connection connection, Duration lockTimeout, Duration statementTimeout) {
	}

	@Override
	public int queryTimeoutSeconds(Duration statementTimeout) {
		return seconds(statementTimeout);
	}

	/**
	 * Sets {@code isc_tpb_lock_timeout} for the next transactions of the
	 * connection at its isolation level.
	 */
	@Override
	public Map<String, String> setSessionTimeouts(Connection connection, Duration lockTimeout,
			Duration statementTimeout) throws SQLException {
		FirebirdConnection firebird = connection.unwrap(FirebirdConnection.class);
		int isolation = connection.getTransactionIsolation();
		TransactionParameterBuffer tpb = firebird.getTransactionParameters(isolation);
		String saved = tpb.hasArgument(TpbItems.isc_tpb_lock_timeout)
				? Integer.toString(tpb.getArgumentAsInt(TpbItems.isc_tpb_lock_timeout))
				: "";
		int seconds = seconds(lockTimeout);
		if (seconds > 0) {
			TransactionParameterBuffer changed = tpb.deepCopy();
			changed.removeArgument(TpbItems.isc_tpb_lock_timeout);
			changed.addArgument(TpbItems.isc_tpb_lock_timeout, seconds);
			firebird.setTransactionParameters(isolation, changed);
		}
		return Map.of(LOCK_TIMEOUT, saved);
	}

	@Override
	public boolean restoreSessionSettings(Connection connection, Map<String, String> settings) throws SQLException {
		String saved = settings.get(LOCK_TIMEOUT);
		if (saved == null) {
			return true;
		}
		FirebirdConnection firebird = connection.unwrap(FirebirdConnection.class);
		int isolation = connection.getTransactionIsolation();
		TransactionParameterBuffer tpb = firebird.getTransactionParameters(isolation).deepCopy();
		tpb.removeArgument(TpbItems.isc_tpb_lock_timeout);
		if (!saved.isEmpty()) {
			tpb.addArgument(TpbItems.isc_tpb_lock_timeout, Integer.parseInt(saved));
		}
		firebird.setTransactionParameters(isolation, tpb);
		TransactionParameterBuffer now = firebird.getTransactionParameters(isolation);
		return saved.isEmpty() ? !now.hasArgument(TpbItems.isc_tpb_lock_timeout)
				: now.hasArgument(TpbItems.isc_tpb_lock_timeout)
						&& now.getArgumentAsInt(TpbItems.isc_tpb_lock_timeout) == Integer.parseInt(saved);
	}

	/** {@code CURRENT_TIMESTAMP}, a {@code TIMESTAMP WITH TIME ZONE}. */
	@Override
	public Instant currentTime(Connection connection) throws SQLException {
		try (PreparedStatement statement = connection.prepareStatement("SELECT CURRENT_TIMESTAMP FROM RDB$DATABASE");
				ResultSet rs = statement.executeQuery()) {
			rs.next();
			return rs.getObject(1, OffsetDateTime.class).toInstant();
		}
	}

	/** @return whole seconds, rounded up, or {@code 0} for no limit */
	static int seconds(Duration value) {
		if (value == null || value.isZero() || value.isNegative()) {
			return 0;
		}
		long seconds = value.toSeconds();
		return (int) Math.min(Integer.MAX_VALUE, value.minusSeconds(seconds).isZero() ? seconds : seconds + 1);
	}
}
