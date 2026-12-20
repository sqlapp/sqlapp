/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.jdbc.bulk;

import java.sql.Connection;
import java.sql.SQLException;

import com.sqlapp.data.schemas.Table;

/** Executes a vendor-optimized bulk insert from a Schema table's rows. */
@FunctionalInterface
public interface BulkInsertExecutor {
	/** Writes all rows and returns the number supplied to the driver. */
	long execute(Connection connection, Table table, BulkOption options) throws SQLException;

	/** Whether all inserted rows participate in a caller-owned transaction. */
	default boolean supportsCallerTransactionAtomicity() {
		return true;
	}

	/**
	 * Options with which a load has the effect of INSERT statements: NULL is stored
	 * as NULL, constraints are checked and triggers fire.
	 */
	default BulkOption insertOptions(final boolean keepIdentity) {
		return BulkOption.builder().keepIdentity(keepIdentity).keepNulls(true).build();
	}

	/**
	 * Fails when changes of the target table cannot be rolled back, as with a
	 * storage engine without transactions.
	 */
	default void verifyTransactional(final Connection connection, final Table table) throws SQLException {
	}
}
