package dev.sqlapp.data.db.maintenance;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;

/**
 * Database session operations that every kind of maintenance needs: the
 * identity of the database, timeouts, the run lock of a table and the clock of
 * the database. The SQL of these operations stays in the dialect.
 * <p>
 * The run lock keeps sqlapp maintenance runs on the same table apart. It does
 * not stop other programs.
 * </p>
 */
public interface MaintenanceSessionSupport {

	/**
	 * @return {@code true} when the JDBC driver supports transactions
	 *         ({@code setAutoCommit(false)}, {@code commit}, {@code rollback});
	 *         {@code false} for non-transactional drivers such as ClickHouse HTTP
	 *         JDBC
	 */
	default boolean supportsTransactions() {
		return true;
	}

	/**
	 * Tells whether a connection whose state is not known may be closed when its
	 * driver cannot abort it. Some drivers commit an open transaction on close, so
	 * the default leaves such a connection open. A database whose maintenance
	 * statements each commit on their own has nothing left for close to commit.
	 *
	 * @return {@code true} when {@code close} cannot commit an unfinished change of
	 *         the run
	 */
	default boolean isCloseSafeWithoutAbort() {
		return false;
	}

	/**
	 * @param connection connection
	 * @return identity of the database; parts that cannot be read are {@code null}
	 */
	DatabaseIdentity identify(Connection connection);

	/**
	 * Called on the connection of an apply after each of its transactions ended, by
	 * commit or rollback. A database whose run locks belong to the session rather
	 * than to the transaction (MySQL named locks) releases them here.
	 *
	 * @param connection connection of the apply
	 * @throws SQLException when the database cannot be reached
	 */
	default void transactionEnded(Connection connection) throws SQLException {
	}

	/**
	 * Called once at the end of an apply on its connection, when the connection is
	 * still in use. A database whose {@link #setTimeouts} changes the session
	 * rather than the transaction puts the settings back here.
	 *
	 * @param connection connection of the apply
	 * @throws SQLException when the database cannot be reached
	 */
	default void runEnded(Connection connection) throws SQLException {
	}

	/**
	 * Checks, once at the start of an apply, that this database can be changed
	 * safely, for example that a product built on another database runs DDL in a
	 * transaction. A problem stops every change of the run; a plan is still made.
	 * The connection is not in auto commit.
	 *
	 * @param connection connection
	 * @return why nothing can be changed, or {@code null} when the database can be
	 *         changed
	 */
	default String applyProblem(Connection connection) throws SQLException {
		return null;
	}

	/**
	 * @return the table, or {@code null} when it does not exist
	 */
	TableIdentity resolveTable(Connection connection, String schemaName, String tableName) throws SQLException;

	/**
	 * Sets the time limits of the current transaction. The connection is not in
	 * auto commit.
	 *
	 * @param lockTimeout      longest wait for one lock
	 * @param statementTimeout longest time of one statement
	 */
	void setTimeouts(Connection connection, Duration lockTimeout, Duration statementTimeout) throws SQLException;

	/**
	 * The JDBC query timeout for the maintenance statements, for a database whose
	 * session setting does not limit DDL.
	 *
	 * @param statementTimeout longest time of one statement, or {@code null}
	 * @return whole seconds for {@link java.sql.Statement#setQueryTimeout(int)}, or
	 *         {@code 0} when {@link #setTimeouts} already limits the statements
	 */
	default int queryTimeoutSeconds(Duration statementTimeout) {
		return 0;
	}

	/**
	 * Takes the lock that keeps sqlapp runs on the same table apart, for the
	 * current transaction, without waiting. It does not stop other programs.
	 *
	 * @return {@code false} when another run holds it
	 */
	boolean tryLock(Connection connection, TableIdentity table) throws SQLException;

	/**
	 * Takes the same lock as {@link #tryLock}, waiting at most {@code wait}.
	 *
	 * @return {@code false} when it was not taken in time
	 */
	boolean lock(Connection connection, TableIdentity table, Duration wait) throws SQLException;

	/**
	 * @return the clock of the database when the statement runs, not when the
	 *         transaction started
	 */
	Instant currentTime(Connection connection) throws SQLException;

	/**
	 * Takes the run lock of the table for the session, without waiting. It is the
	 * same lock as {@link #tryLock}, held until
	 * {@link #unlockSession(Connection, TableIdentity)}, so that it lasts over
	 * several transactions, such as those of a concurrent detach.
	 */
	default boolean tryLockSession(Connection connection, TableIdentity table) throws SQLException {
		throw new UnsupportedOperationException("A session run lock is not supported");
	}

	/**
	 * @return {@code true} when the session lock was held and is released
	 */
	default boolean unlockSession(Connection connection, TableIdentity table) throws SQLException {
		throw new UnsupportedOperationException("A session run lock is not supported");
	}

	/**
	 * Sets the timeouts for the session, outside a transaction.
	 *
	 * @return the settings before, to give to
	 *         {@link #restoreSessionSettings(Connection, Map)}
	 */
	default Map<String, String> setSessionTimeouts(Connection connection, Duration lockTimeout,
			Duration statementTimeout) throws SQLException {
		throw new UnsupportedOperationException("Session timeouts are not supported");
	}

	/**
	 * Puts session settings back and reads them again.
	 *
	 * @return {@code true} when every setting is back
	 */
	default boolean restoreSessionSettings(Connection connection, Map<String, String> settings) throws SQLException {
		throw new UnsupportedOperationException("Session timeouts are not supported");
	}
}
