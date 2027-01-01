/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-command.
 */
package dev.sqlapp.data.db.command.migration.transfer;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;

import dev.sqlapp.data.db.dialect.DialectResolver;

/** Connection settings shared by the transfer services. */
final class TransferConnections {

	private TransferConnections() {
	}

	/**
	 * An explicitly nontransactional insert provider on a nontransactional
	 * database.
	 */
	static boolean nonTransactionalCopy(final Connection connection) throws SQLException {
		return !connection.getMetaData().supportsTransactions() && !dev.sqlapp.jdbc.bulk.BulkInsertResolver
				.resolve(DialectResolver.getInstance().getDialect(connection),
						dev.sqlapp.jdbc.bulk.BulkInsertMethod.AUTO)
				.supportsCallerTransactionAtomicity();
	}

	/**
	 * Requests read-only mode for a phase that only reads.
	 * <p>
	 * JDBC defines read-only mode as a hint to the driver. Some drivers fix it when
	 * the database is opened and reject the request on a connection; DuckDB is one
	 * of them. The phases using this method issue no writes themselves, so such a
	 * driver is used without the hint. Any other failure is reported.
	 * </p>
	 *
	 * @return {@code true} when the driver accepted read-only mode
	 */
	static boolean requestReadOnly(final Connection connection) throws SQLException {
		if (!DialectResolver.getInstance().getDialect(connection).supportsJdbcReadOnlyHint()) {
			return false;
		}
		try {
			connection.setReadOnly(true);
			return true;
		} catch (final SQLFeatureNotSupportedException e) {
			return false;
		}
	}

	/**
	 * Isolation level that gives verification a stable view of the database:
	 * SERIALIZABLE, or REPEATABLE READ where the dialect declares it to be snapshot
	 * isolation.
	 *
	 * @return the level, or {@code null} when the database offers neither
	 * @see dev.sqlapp.data.db.dialect.Dialect#isRepeatableReadSnapshotIsolation()
	 * @see dev.sqlapp.data.db.dialect.Dialect#isSerializableIsolation()
	 */
	static Integer stableReadIsolation(final Connection connection) throws SQLException {
		final var metadata = connection.getMetaData();
		final var dialect = DialectResolver.getInstance().getDialect(connection);
		if (metadata.supportsTransactionIsolationLevel(Connection.TRANSACTION_SERIALIZABLE)
				&& dialect.isSerializableIsolation()) {
			return Connection.TRANSACTION_SERIALIZABLE;
		}
		if (metadata.supportsTransactionIsolationLevel(Connection.TRANSACTION_REPEATABLE_READ)
				&& dialect.isRepeatableReadSnapshotIsolation()) {
			return Connection.TRANSACTION_REPEATABLE_READ;
		}
		return null;
	}

	/**
	 * Switches the connection to {@link #stableReadIsolation} and checks that the
	 * driver kept it. Call before starting the reading transaction.
	 */
	static void useStableReadIsolation(final Connection connection) throws SQLException {
		final Integer level = stableReadIsolation(connection);
		if (level == null) {
			throw new IllegalArgumentException("Target transaction/verification isolation support is insufficient.");
		}
		useIsolation(connection, level);
	}

	/** Ends the open transactions of the connections when it is closed. */
	@FunctionalInterface
	interface OpenTransactions extends AutoCloseable {
		@Override
		void close() throws SQLException;
	}

	/**
	 * Rolls the transactions of the connections back when the result is closed.
	 * Declare it after the connections, so that they are closed without an open
	 * transaction on every path. Db2 refuses to close a connection that has one,
	 * and the connection keeps its locks.
	 */
	static OpenTransactions rollbackOnClose(final Connection... connections) {
		return () -> {
			SQLException failure = null;
			for (final Connection connection : connections) {
				try {
					if (!connection.getAutoCommit()) {
						connection.rollback();
					}
				} catch (final SQLException e) {
					if (failure == null) {
						failure = e;
					} else {
						failure.addSuppressed(e);
					}
				}
			}
			if (failure != null) {
				throw failure;
			}
		};
	}

	/** Switches the connection to the level and checks that the driver kept it. */
	static void useIsolation(final Connection connection, final int level) throws SQLException {
		connection.setTransactionIsolation(level);
		if (connection.getTransactionIsolation() != level) {
			throw new IllegalArgumentException("Target did not retain requested isolation.");
		}
	}
}
