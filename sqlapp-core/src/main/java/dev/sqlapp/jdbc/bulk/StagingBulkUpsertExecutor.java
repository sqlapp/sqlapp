/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.jdbc.bulk;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Optional;

import dev.sqlapp.data.schemas.Table;

/**
 * A bulk upsert that goes through a staging table and whose phases can be run
 * one by one, so that the caller decides where transactions end.
 */
public interface StagingBulkUpsertExecutor extends BulkUpsertExecutor {

	/**
	 * Why this database cannot create a staging table, or empty when nothing is
	 * known to prevent it. Reads the catalog only.
	 */
	default Optional<String> stagingUnavailable(final Connection connection) throws SQLException {
		return Optional.empty();
	}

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
