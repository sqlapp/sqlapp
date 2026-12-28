/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.oceanbase.mysql.bulk;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Objects;
import java.util.OptionalLong;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.mysql.bulk.MySqlBulkUpsertExecutor;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.bulk.BulkOption;
import dev.sqlapp.jdbc.bulk.BulkUpsertOption;

/**
 * MySQL staging upsert whose staging rows are inserted with JDBC batches.
 * <p>
 * OceanBase rejects the {@code SET} clause of {@code LOAD DATA}, which the
 * MySQL loader needs for binary/BIT decoding and its abort guard, so no native
 * load is attempted.
 * <p>
 * OceanBase implicitly commits the open transaction on
 * {@code DROP TEMPORARY TABLE}. {@link #execute} therefore refuses a
 * connection with auto-commit off, where dropping the staging table would
 * commit the caller's work; on an auto-commit connection the upsert owns its
 * transaction and drops the staging table only after it has committed or
 * rolled back. With the staged API, {@code drop()} likewise commits any open
 * transaction.
 */
public class OceanBaseMySqlBulkUpsertExecutor extends MySqlBulkUpsertExecutor {
	/**
	 * Creates the executor.
	 *
	 * @param dialect OceanBase MySQL-mode dialect
	 */
	public OceanBaseMySqlBulkUpsertExecutor(final Dialect dialect) {
		super(dialect);
	}

	@Override
	public long execute(final Connection connection, final Table table, final BulkUpsertOption options)
			throws SQLException {
		Objects.requireNonNull(connection, "connection");
		if (!connection.getAutoCommit()) {
			throw new IllegalStateException("OceanBase bulk upsert cannot run inside a caller-owned transaction: "
					+ "DROP TEMPORARY TABLE for its staging table implicitly commits the open transaction. "
					+ "Commit or roll back first and use an auto-commit connection; the upsert then manages "
					+ "its own transaction.");
		}
		return super.execute(connection, table, options);
	}

	@Override
	protected OptionalLong loadDirect(final Connection connection, final Table staging, final BulkOption option)
			throws SQLException {
		return OptionalLong.empty();
	}
}
