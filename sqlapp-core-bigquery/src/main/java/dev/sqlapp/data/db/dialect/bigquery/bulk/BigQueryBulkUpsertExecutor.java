/*
 * Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-bigquery.
 */
package dev.sqlapp.data.db.dialect.bigquery.bulk;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.bulk.BulkUpsertExecutor;
import dev.sqlapp.jdbc.bulk.BulkUpsertOption;
import dev.sqlapp.jdbc.bulk.BulkUpsertPlan;
import dev.sqlapp.util.CommonUtils;

/**
 * Loads an owned BigQuery staging table via {@link BigQueryBulkInsertProvider},
 * then applies one {@code MERGE} statement into the target table.
 */
public class BigQueryBulkUpsertExecutor implements BulkUpsertExecutor {

	private final Dialect dialect;

	public BigQueryBulkUpsertExecutor(final Dialect dialect) {
		this.dialect = Objects.requireNonNull(dialect, "dialect");
	}

	@Override
	public boolean supportsCallerTransactionAtomicity() {
		return false;
	}

	@Override
	public long execute(final Connection connection, final Table table, final BulkUpsertOption options)
			throws SQLException {
		Objects.requireNonNull(connection, "connection");
		Objects.requireNonNull(table, "table");
		final BulkUpsertOption option = options == null ? BulkUpsertOption.defaults() : options;
		if (option.isUseTransaction() || option.getBulkOption().isUseTransaction()) {
			throw new IllegalArgumentException(
					"BigQuery bulk upsert requires useTransaction=false; staging DDL and MERGE run outside multi-statement transactions");
		}
		if (!connection.getAutoCommit()) {
			throw new IllegalArgumentException("BigQuery bulk upsert requires an auto-commit connection");
		}
		if (CommonUtils.isEmpty(table.getSchemaName()) || CommonUtils.isEmpty(table.getName())) {
			throw new IllegalArgumentException("BigQuery bulk upsert requires dataset (schemaName) and tableName");
		}
		final BulkUpsertPlan plan = BulkUpsertPlan.resolve(table, option);
		String stageName = option.getStagingTableName();
		if (stageName == null) {
			stageName = "sqlapp_stage_" + UUID.randomUUID().toString().replace("-", "");
		}
		if (!stageName.matches("[A-Za-z_][A-Za-z0-9_]*") || stageName.equalsIgnoreCase(table.getName())) {
			throw new IllegalArgumentException("Staging name must be a simple identifier distinct from the target");
		}
		final Table staging = plan.createStagingTable(stageName).setCatalogName(table.getCatalogName())
				.setSchemaName(table.getSchemaName());
		final Table ddl = new Table(stageName).setCatalogName(table.getCatalogName())
				.setSchemaName(table.getSchemaName());
		for (Column column : plan.getStagingColumns()) {
			ddl.getColumns()
					.add(column.clone().setIdentity(false).setFormula(null).setDefaultValue(null).setNotNull(false));
		}
		final var registry = dialect.createSqlFactoryRegistry();
		registry.getOptions().setCreateIfNotExists(false);
		final var create = registry.createSql(ddl, SqlType.CREATE);
		boolean created = false;
		Throwable failure = null;
		try (Statement statement = connection.createStatement()) {
			for (var operation : create) {
				statement.execute(operation.getSqlText());
			}
			created = true;
			new BigQueryBulkInsertProvider().create(dialect).execute(connection, staging, option.getBulkOption());
			return statement.executeLargeUpdate(mergeSql(table, staging, plan));
		} catch (SQLException | RuntimeException | Error e) {
			failure = e;
			throw e;
		} finally {
			if (created) {
				try (Statement cleanup = connection.createStatement()) {
					cleanup.execute("DROP TABLE " + qualifiedName(staging));
				} catch (SQLException | RuntimeException e) {
					if (failure != null) {
						failure.addSuppressed(e);
					} else {
						throw e;
					}
				}
			}
		}
	}

	String mergeSql(final Table table, final Table staging, final BulkUpsertPlan plan) {
		final StringBuilder sql = new StringBuilder("MERGE INTO ").append(qualifiedName(table))
				.append(" AS t USING ").append(qualifiedName(staging)).append(" AS s ON ");
		sql.append(plan.getKeyColumns().stream()
				.map(c -> "t." + dialect.quote(c.getName()) + " = s." + dialect.quote(c.getName()))
				.collect(Collectors.joining(" AND ")));
		if (plan.getOption().isUpdateWhenMatched() && !plan.getUpdateColumns().isEmpty()) {
			sql.append(" WHEN MATCHED THEN UPDATE SET ").append(plan.getUpdateColumns().stream()
					.map(c -> dialect.quote(c.getName()) + " = s." + dialect.quote(c.getName()))
					.collect(Collectors.joining(", ")));
		}
		if (plan.getOption().isInsertWhenNotMatched()) {
			sql.append(" WHEN NOT MATCHED THEN INSERT (")
					.append(plan.getStagingColumns().stream().map(c -> dialect.quote(c.getName()))
							.collect(Collectors.joining(", ")))
					.append(") VALUES (")
					.append(plan.getStagingColumns().stream().map(c -> "s." + dialect.quote(c.getName()))
							.collect(Collectors.joining(", ")))
					.append(')');
		}
		return sql.toString();
	}

	private String qualifiedName(final Table table) {
		return dialect.quote(table.getSchemaName()) + "." + dialect.quote(table.getName());
	}
}
