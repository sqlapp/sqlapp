/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.sqlserver.bulk;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.HashSet;
import java.util.List;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.jdbc.bulk.AbstractStagingBulkUpsertExecutor;
import com.sqlapp.jdbc.bulk.BulkInsertResolver;
import com.sqlapp.jdbc.bulk.BulkOption;
import com.sqlapp.jdbc.bulk.BulkUpsertOption;
import com.sqlapp.jdbc.bulk.BulkUpsertPlan;
import com.sqlapp.util.CommonUtils;

/** SQL Server bulk upsert using SQLServerBulkCopy and a local temp table. */
public class SqlServerBulkUpsertExecutor extends AbstractStagingBulkUpsertExecutor {
	public SqlServerBulkUpsertExecutor(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected OptionalLong loadDirect(final Connection connection, final Table staging, final BulkOption option)
			throws SQLException {
		return OptionalLong.of(BulkInsertResolver.resolve(dialect).execute(connection, staging, option));
	}

	@Override
	protected long apply(final Connection connection, final Table table, final String target, final String staging,
			final BulkUpsertPlan plan) throws SQLException {
		return executeMerge(connection, table, target, staging, plan.getKeyColumns(), plan.getStagingColumns(),
				plan.getUpdateColumns(), plan.getOption());
	}

	private long executeMerge(final Connection connection, final Table table, final String targetName,
			final String stagingName, final List<Column> keys, final List<Column> stagingColumns,
			final List<Column> updateColumns, final BulkUpsertOption options) throws SQLException {
		final boolean identityInsert = options.isInsertWhenNotMatched()
				&& stagingColumns.stream().anyMatch(Column::isIdentity);
		SQLException failure = null;
		try (var statement = connection.createStatement()) {
			if (identityInsert) {
				statement.execute("SET IDENTITY_INSERT " + targetName + " ON");
			}
			return statement.executeUpdate(
					createMergeSql(targetName, stagingName, keys, stagingColumns, updateColumns, options));
		} catch (SQLException e) {
			failure = e;
			throw e;
		} finally {
			if (identityInsert) {
				try (var statement = connection.createStatement()) {
					statement.execute("SET IDENTITY_INSERT " + targetName + " OFF");
				} catch (SQLException offFailure) {
					if (failure != null) {
						failure.addSuppressed(offFailure);
					} else {
						throw offFailure;
					}
				}
			}
		}
	}

	@Override
	protected String createStagingSql(final String stagingName, final String targetName, final List<Column> columns,
			final BulkUpsertOption option) {
		final String columnList = columnList(columns, null);
		return "SELECT TOP (0) " + columnList + " INTO " + stagingName + " FROM " + targetName
				+ " UNION ALL SELECT TOP (0) " + columnList + " FROM " + targetName;
	}

	private String createMergeSql(final String targetName, final String stagingName, final List<Column> keys,
			final List<Column> stagingColumns, final List<Column> updateColumns, final BulkUpsertOption options) {
		final StringBuilder sql = new StringBuilder("MERGE INTO ").append(targetName)
				.append(" WITH (HOLDLOCK) AS target USING ").append(stagingName).append(" AS source ON ");
		for (int i = 0; i < keys.size(); i++) {
			if (i > 0) {
				sql.append(" AND ");
			}
			sql.append("target.").append(quote(keys.get(i).getName())).append(" = source.")
					.append(quote(keys.get(i).getName()));
		}
		if (options.isUpdateWhenMatched() && !updateColumns.isEmpty()) {
			sql.append(" WHEN MATCHED THEN UPDATE SET ");
			for (int i = 0; i < updateColumns.size(); i++) {
				if (i > 0) {
					sql.append(", ");
				}
				final String name = quote(updateColumns.get(i).getName());
				sql.append("target.").append(name).append(" = source.").append(name);
			}
		}
		if (options.isInsertWhenNotMatched()) {
			sql.append(" WHEN NOT MATCHED BY TARGET THEN INSERT (").append(columnList(stagingColumns, null))
					.append(") VALUES (").append(columnList(stagingColumns, "source")).append(')');
		}
		return sql.append(';').toString();
	}

	@Override
	protected BulkOption stagingBulkOption(final BulkOption source) {
		final BulkOption option = source == null ? BulkOption.defaults() : source;
		return BulkOption.builder().batchSize(option.getBatchSize()).bulkCopyTimeout(option.getBulkCopyTimeout())
				.keepIdentity(true).keepNulls(true).tableLock(option.isTableLock()).build();
	}

	@Override
	protected String stagingName(final BulkUpsertOption options) {
		final String name = CommonUtils.isEmpty(options.getStagingTableName())
				? "#sqlapp_upsert_" + UUID.randomUUID().toString().replace("-", "")
				: options.getStagingTableName();
		if (!name.matches("#[A-Za-z0-9_]+")) {
			throw new IllegalArgumentException("SQL Server stagingTableName must be a local temp table: " + name);
		}
		return name;
	}

	private Set<String> names(final List<Column> columns) {
		final Set<String> names = new HashSet<>();
		columns.forEach(column -> names.add(column.getName()));
		return names;
	}

	private String columnList(final List<Column> columns, final String alias) {
		final StringBuilder builder = new StringBuilder();
		for (int i = 0; i < columns.size(); i++) {
			if (i > 0) {
				builder.append(", ");
			}
			if (alias != null) {
				builder.append(alias).append('.');
			}
			builder.append(quote(columns.get(i).getName()));
		}
		return builder.toString();
	}

	private String quote(final String name) {
		return dialect.quote(name);
	}
}
