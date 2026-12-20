/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.jdbc.bulk;

import java.sql.Connection;

import com.sqlapp.data.schemas.Table;

/**
 * A bulk upsert that goes through a staging table and whose phases can be run
 * one by one, so that the caller decides where transactions end.
 */
public interface StagingBulkUpsertExecutor extends BulkUpsertExecutor {

	/**
	 * Prepares the phases. Nothing is executed yet. The useTransaction option is
	 * ignored, because the caller owns the transaction.
	 */
	StagedBulkUpsert stage(Connection connection, Table table, BulkUpsertOption options);

	/**
	 * Like {@link #stage} with a staging table that already exists, so no DDL runs.
	 *
	 * @param stagingTable table name, optionally qualified as {@code schema.table}
	 * @throws UnsupportedOperationException when this database does not support it
	 */
	StagedBulkUpsert stageInto(Connection connection, Table table, BulkUpsertOption options, String stagingTable);
}
