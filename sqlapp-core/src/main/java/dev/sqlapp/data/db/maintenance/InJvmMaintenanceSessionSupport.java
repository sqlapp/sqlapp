/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.maintenance;

import java.sql.Connection;
import java.time.Duration;

/**
 * The run lock of maintenance kept in this JVM, for a database without a named
 * server lock: the lock of a table is named by the identity of the database
 * ({@link #identify}) and the table, its {@link TableIdentity#uid()} when the
 * table has one, otherwise its id. Runs of other processes are not excluded,
 * which row purge reports with {@code IN_JVM_RUN_LOCK}.
 * <p>
 * A subclass gives the identity, the tables, the timeouts and the clock of its
 * database, and the locks that it shares, usually one static instance for the
 * database product.
 * </p>
 */
public abstract class InJvmMaintenanceSessionSupport implements MaintenanceSessionSupport {

	private final InJvmRunLocks locks;

	/**
	 * @param locks the locks of the database product, shared by every instance
	 */
	protected InJvmMaintenanceSessionSupport(InJvmRunLocks locks) {
		this.locks = locks;
	}

	/**
	 * @param connection connection
	 * @param table      table
	 * @return the name of the run lock of the table
	 */
	protected String lockKey(Connection connection, TableIdentity table) {
		DatabaseIdentity database = identify(connection);
		return database.systemIdentifier() + "\n" + database.databaseId() + "\n" + database.databaseName() + "\n"
				+ (table.uid() != null ? table.uid() : Long.toString(table.id()));
	}

	@Override
	public boolean tryLock(Connection connection, TableIdentity table) {
		return locks.tryLock(connection, lockKey(connection, table));
	}

	@Override
	public boolean lock(Connection connection, TableIdentity table, Duration wait) {
		return locks.lock(connection, lockKey(connection, table), wait);
	}

	@Override
	public boolean tryLockSession(Connection connection, TableIdentity table) {
		return locks.tryLockSession(connection, lockKey(connection, table));
	}

	@Override
	public boolean unlockSession(Connection connection, TableIdentity table) {
		return locks.unlockSession(connection, lockKey(connection, table));
	}

	@Override
	public void transactionEnded(Connection connection) {
		locks.transactionEnded(connection);
	}

	/** Releases every run lock of the connection; a subclass that overrides this calls it. */
	@Override
	public void runEnded(Connection connection) throws java.sql.SQLException {
		locks.runEnded(connection);
	}
}
