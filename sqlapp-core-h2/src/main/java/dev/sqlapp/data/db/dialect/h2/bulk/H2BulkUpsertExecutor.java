/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.h2.bulk;

import java.sql.Connection;
import java.sql.JDBCType;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.h2.sql.H2MergeFactory;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.bulk.BulkOption;
import dev.sqlapp.jdbc.bulk.BulkUpsertExecutor;
import dev.sqlapp.jdbc.bulk.BulkUpsertOption;
import dev.sqlapp.jdbc.bulk.BulkUpsertPlan;
import dev.sqlapp.jdbc.bulk.BulkUpsertTransaction;
import dev.sqlapp.jdbc.bulk.JdbcBatchBulkInsertExecutor;

/**
 * Streaming H2 2.x {@code MERGE} with JDBC batches. There is no staging table,
 * because dropping one commits the transaction of the caller.
 * <p>
 * H2 takes an untyped parameter of the source for text, which changes JSON,
 * binary and ARRAY values, so the parameters are cast. The casts have no length,
 * so that a value that is too long fails instead of being cut. The type behind a
 * domain is not known here; its values are passed as text.
 * </p>
 */
public class H2BulkUpsertExecutor implements BulkUpsertExecutor {
	private final Dialect dialect;

	public H2BulkUpsertExecutor(final Dialect dialect) {
		this.dialect = Objects.requireNonNull(dialect, "dialect");
	}

	@Override
	public long execute(final Connection connection, final Table table, final BulkUpsertOption options)
			throws SQLException {
		Objects.requireNonNull(connection, "connection");
		Objects.requireNonNull(table, "table");
		final BulkUpsertOption option = options == null ? BulkUpsertOption.defaults() : options;
		final BulkUpsertPlan plan = BulkUpsertPlan.resolve(table, option);
		final List<Column> staged = plan.getStagingColumns();
		final String sql = mergeSql(table, plan);
		final var batch = new JdbcBatchBulkInsertExecutor(dialect) {
			@Override
			protected List<Column> writableColumns(final Table ignored, final BulkOption bulkOption) {
				return staged;
			}

			@Override
			protected String createInsertSql(final Table ignored, final List<Column> columns) {
				return sql;
			}

			@Override
			protected void bindValue(final PreparedStatement statement, final int index, final Column column,
					final Object value) throws SQLException {
				if (isDomain(column) && (value instanceof byte[] || value instanceof Object[]
						|| value instanceof Collection || value instanceof java.sql.Array)) {
					throw new IllegalArgumentException("H2 bulk upsert cannot write binary or ARRAY values to the domain column "
							+ column.getName() + ". Use INSERT.");
				}
				super.bindValue(statement, index, column, value);
			}
		};
		try (var transaction = BulkUpsertTransaction.begin(connection, option.isUseTransaction())) {
			try {
				final long affected = batch.execute(connection, plan.createStagingTable(table.getName()),
						option.getBulkOption());
				transaction.commit();
				return affected;
			} catch (SQLException | RuntimeException e) {
				transaction.rollback(e);
				throw e;
			}
		}
	}

	private String mergeSql(final Table table, final BulkUpsertPlan plan) {
		final List<Column> staged = plan.getStagingColumns();
		final StringBuilder sql = new StringBuilder("MERGE INTO ")
				.append(dialect.getObjectFullName(null, table.getSchemaName(), table.getName()))
				.append(" AS target USING (VALUES (")
				.append(staged.stream().map(this::source).collect(Collectors.joining(", "))).append(")) AS source (")
				.append(list(staged, "")).append(") ON (")
				.append(plan.getKeyColumns().stream().map(this::match).collect(Collectors.joining(" AND ")))
				.append(')');
		if (plan.getOption().isUpdateWhenMatched() && !plan.getUpdateColumns().isEmpty()) {
			sql.append(" WHEN MATCHED THEN UPDATE SET ").append(plan.getUpdateColumns().stream()
					.map(column -> quote(column) + " = source." + quote(column)).collect(Collectors.joining(", ")));
		}
		if (plan.getOption().isInsertWhenNotMatched()) {
			sql.append(" WHEN NOT MATCHED THEN INSERT (").append(list(staged, "")).append(')')
					.append(H2BulkInsertExecutor.overridesIdentity(staged) ? " OVERRIDING SYSTEM VALUE" : "")
					.append(" VALUES (").append(list(staged, "source.")).append(')');
		}
		return sql.toString();
	}

	private String source(final Column column) {
		final String parameter = H2BulkInsertExecutor.parameter(dialect, column);
		return column.getDataType() == null || isDomain(column) ? parameter
				: "CAST(" + parameter + " AS " + H2MergeFactory.sourceType(dialect, column) + ")";
	}

	/** H2 pads BINARY values when they are stored, but not in a comparison. */
	private String match(final Column key) {
		final String target = "target." + quote(key);
		final String source = "source." + quote(key);
		if (isDomain(key) || key.getDataType() == null || key.getArrayDimension() > 0
				|| key.getDataType().getJdbcType() != JDBCType.BINARY) {
			return target + " = " + source;
		}
		final long length = key.getLength() == null ? 1 : key.getLength();
		return "(OCTET_LENGTH(" + source + ") <= " + length + " AND " + target + " = CAST(" + source + " AS BINARY("
				+ length + ")))";
	}

	private static boolean isDomain(final Column column) {
		return column.getDomain() != null || column.getDataType() != null && column.getDataType().isDomain();
	}

	private String list(final List<Column> columns, final String prefix) {
		return columns.stream().map(column -> prefix + quote(column)).collect(Collectors.joining(", "));
	}

	private String quote(final Column column) {
		return dialect.quote(column.getName());
	}
}
