/*
 * Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-bigquery.
 */
package dev.sqlapp.data.db.dialect.bigquery.bulk;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import dev.sqlapp.data.converter.DefaultConverter;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Row;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.bulk.BulkInsertMethod;
import dev.sqlapp.jdbc.bulk.BulkOption;
import dev.sqlapp.jdbc.bulk.JdbcBatchBulkInsertExecutor;
import dev.sqlapp.jdbc.sql.BindParameter;
import dev.sqlapp.jdbc.sql.SqlEvaluationOptions;
import dev.sqlapp.util.iterator.IteratorCloseUtils;

/**
 * Bounded multi-row {@code INSERT} bulk executor for Google BigQuery.
 */
public final class BigQueryBulkInsertExecutor extends JdbcBatchBulkInsertExecutor {

	private static final int MAX_ROWS = 500;
	private static final int PARAMETER_BUDGET = 2000;
	private final Dialect dialect;

	public BigQueryBulkInsertExecutor(final Dialect dialect) {
		super(dialect);
		this.dialect = dialect;
	}

	@Override
	public boolean supportsCallerTransactionAtomicity() {
		return false;
	}

	@Override
	public long execute(final Connection connection, final Table table, final BulkOption options) throws SQLException {
		Objects.requireNonNull(connection, "connection");
		Objects.requireNonNull(table, "table");
		final BulkOption effective = options == null ? BulkOption.defaults() : options;
		validateOptions(effective);
		if (effective.getInsertMethod() == BulkInsertMethod.JDBC_BATCH) {
			return super.execute(connection, table, effective);
		}
		final List<Column> selected = writableColumns(table, effective);
		if (selected.isEmpty()) {
			return 0;
		}
		if (selected.size() > PARAMETER_BUDGET) {
			if (effective.getInsertMethod() == BulkInsertMethod.AUTO) {
				return super.execute(connection, table, effective);
			}
			throw new IllegalArgumentException(
					"BigQuery native multi-row bulk supports at most " + PARAMETER_BUDGET
							+ " writable columns; select JDBC_BATCH for wider rows");
		}
		final Table render = new Table(table.getName()).setDialect(dialect).setCatalogName(table.getCatalogName())
				.setSchemaName(table.getSchemaName());
		final Table values = new Table(table.getName()).setDialect(dialect);
		final Map<String, String> aliases = new LinkedHashMap<>();
		final Map<String, Column> bindings = new HashMap<>();
		for (Column source : selected) {
			if (source.getDataType() == null) {
				throw new IllegalArgumentException("Bulk column needs a data type: " + source.getName());
			}
			final Column physical = source.clone().setIdentity(false).setDefaultValue(null);
			render.getColumns().add(physical);
			final String alias = "_sqlapp_bq_" + aliases.size();
			aliases.put(source.getName(), alias);
			bindings.put(alias, physical);
			values.getColumns().add(physical.clone().setName(alias).setConverter(new DefaultConverter())
					.setFormatter(new DefaultConverter()));
		}
		final var registry = dialect.createSqlFactoryRegistry();
		registry.getTableOptions().setCreatedAtColumn(c -> false);
		registry.getTableOptions().setUpdatedAtColumn(c -> false);
		registry.getTableOptions().setOptimisticLockColumn(c -> false);
		registry.getTableOptions().setInsertableColumn(c -> true);
		registry.getTableOptions()
				.setParameterExpression((column, ignored) -> "/*" + aliases.get(column.getName()) + "*/NULL");
		final var nodes = registry.createSqlNodes(render, SqlType.INSERT_ROWS);
		if (nodes.size() != 1) {
			throw new IllegalStateException("BigQuery native bulk requires one INSERT_ROWS operation");
		}
		final int requested = effective.getBatchSize() == null ? MAX_ROWS : effective.getBatchSize();
		final int limit = Math.max(1, Math.min(requested, Math.min(MAX_ROWS, PARAMETER_BUDGET / selected.size())));
		final Iterator<Row> rows = table.getRows().iterator();
		Throwable failure = null;
		long total = 0;
		try {
			while (rows.hasNext()) {
				values.getRows().clear();
				while (values.getRows().size() < limit && rows.hasNext()) {
					final Row source = rows.next();
					final Row row = values.newRow();
					for (int i = 0; i < selected.size(); i++) {
						row.put(i, source.get(selected.get(i)));
					}
					values.getRows().add(row);
				}
				final var parameters = nodes.getFirst().eval(values, SqlEvaluationOptions.of(dialect));
				for (var holder : parameters.getBindParameters()) {
					final List<BindParameter> list = holder.getBindParameter() == null ? holder.getBindParameters()
							: List.of(holder.getBindParameter());
					for (BindParameter parameter : list) {
						final String alias = parameter.getName();
						final Column physical = bindings.get(alias);
						if (physical != null) {
							parameter.setColumn(physical);
							parameter.setName(alias);
						}
					}
				}
				try (PreparedStatement ps = connection.prepareStatement(parameters.getSql())) {
					if (effective.getBulkCopyTimeout() != null) {
						ps.setQueryTimeout(effective.getBulkCopyTimeout());
					}
					parameters.setBind(ps);
					final int affected = ps.executeUpdate();
					final java.sql.SQLWarning warning = ps.getWarnings();
					if (warning != null) {
						throw new SQLException("BigQuery native INSERT reported a JDBC warning", warning);
					}
					if (affected != values.getRows().size()) {
						throw new SQLException("BigQuery native INSERT row count mismatch: expected "
								+ values.getRows().size() + ", got " + affected);
					}
					total = Math.addExact(total, affected);
				}
			}
			return total;
		} catch (SQLException | RuntimeException | Error ex) {
			failure = ex;
			throw ex;
		} finally {
			try {
				IteratorCloseUtils.close(failure, rows);
			} catch (RuntimeException ex) {
				throw new SQLException("Failed to close BigQuery bulk rows", ex);
			}
		}
	}
}
