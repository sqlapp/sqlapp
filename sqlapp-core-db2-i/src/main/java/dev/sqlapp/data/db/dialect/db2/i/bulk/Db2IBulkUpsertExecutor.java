/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.db2.i.bulk;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.db2.bulk.Db2BulkUpsertExecutor;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.bulk.BulkUpsertOption;
import dev.sqlapp.jdbc.bulk.BulkUpsertPlan;

/** SESSION staging + the shared Db2 MERGE and bulk execution lifecycle. */
public class Db2IBulkUpsertExecutor extends Db2BulkUpsertExecutor {
	public Db2IBulkUpsertExecutor(Dialect dialect) {
		super(dialect);
	}

	@Override
	public Optional<String> stagingUnavailable(Connection connection) throws SQLException {
		return connection.getTransactionIsolation() == Connection.TRANSACTION_NONE
				? Optional.of("IBM i bulk upsert requires commitment control: select a transactional isolation level "
						+ "such as READ_COMMITTED and journal the target table.")
				: Optional.empty();
	}

	private void requireCommitmentControl(Connection connection) throws SQLException {
		var reason = stagingUnavailable(connection);
		if (reason.isPresent()) throw new SQLException(reason.get(), "25000");
	}

	@Override
	public long execute(Connection connection, Table table, BulkUpsertOption options) throws SQLException {
		// Reject NC before the shared lifecycle changes autocommit or creates objects.
		requireCommitmentControl(connection);
		return super.execute(connection, table, options);
	}

	@Override
	protected String createStagingSql(Connection connection, Table table, String staging, String target,
			List<Column> columns, BulkUpsertOption option) throws SQLException {
		requireCommitmentControl(connection);
		return createStagingSql(staging, target, columns, option);
	}

	@Override
	protected String createStagingSql(String staging, String target, List<Column> columns, BulkUpsertOption option) {
		String names = columns.stream().map(column -> dialect.quote(column.getName())).collect(Collectors.joining(", "));
		// IBM i has QTEMP; neither a LUW tablespace nor the LUW NOT LOGGED clause is needed.
		return "DECLARE GLOBAL TEMPORARY TABLE " + staging + " AS (SELECT " + names + " FROM " + target
				+ " WHERE 1 = 0) WITH NO DATA ON COMMIT PRESERVE ROWS";
	}

	@Override
	protected List<String> dropStagingSql(String staging) {
		// IBM i rolls back the declaration itself. Only an already absent stage is harmless.
		return List.of("BEGIN NOT ATOMIC DECLARE CONTINUE HANDLER FOR SQLSTATE '42704' BEGIN END; "
				+ "DROP TABLE " + staging + "; END");
	}

	@Override
	protected long apply(Connection connection, Table table, String target, String staging, BulkUpsertPlan plan)
			throws SQLException {
		requireCommitmentControl(connection);
		if (!plan.getOption().isInsertWhenNotMatched() && plan.getUpdateColumns().isEmpty())
			throw new IllegalArgumentException("Update-only bulk upsert requires a writable non-key update column.");
		return super.apply(connection, table, target, staging, plan);
	}
}
