/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.jdbc.bulk;

import java.sql.SQLException;

/**
 * The phases of one bulk upsert through a staging table, in the order of the
 * methods. No method begins or ends a transaction, except {@link #load} with a
 * commit interval. Creating and dropping the staging table commits on databases
 * where {@link BulkUpsertExecutor#supportsCallerTransactionAtomicity()} is
 * false.
 */
public interface StagedBulkUpsert {

	/** How the staging table was loaded. */
	record Load(boolean direct, long commits) {
	}

	/** The staging table as it is written in SQL. */
	String stagingTable();

	/** Whether the staging table existed before and is not created or dropped. */
	boolean isExisting();

	/**
	 * Creates the staging table, or checks that the existing one has the columns
	 * and is empty.
	 */
	void create() throws SQLException;

	/**
	 * Loads every row: with the direct load of the database when it can be used,
	 * otherwise with JDBC batches.
	 *
	 * @param commitRows rows after which a JDBC batch load is committed, or null to
	 *                   commit nothing. A direct load is never split or committed.
	 */
	Load load(Integer commitRows) throws SQLException;

	/** Number of rows in the staging table. */
	long count() throws SQLException;

	/** Whether two staged rows have the same match key for the database. */
	boolean hasDuplicateKeys() throws SQLException;

	/** Changes the target and returns the affected rows the driver reported. */
	long apply() throws SQLException;

	/** Deletes the staged rows without DDL. */
	void clear() throws SQLException;

	/** Drops the staging table; does nothing for an existing one. */
	void drop() throws SQLException;
}
