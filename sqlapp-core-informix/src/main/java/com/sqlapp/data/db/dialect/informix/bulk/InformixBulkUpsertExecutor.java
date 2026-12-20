/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.informix.bulk;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.jdbc.bulk.AbstractStagingBulkUpsertExecutor;
import com.sqlapp.jdbc.bulk.BulkOption;
import com.sqlapp.jdbc.bulk.BulkUpsertOption;
import com.sqlapp.jdbc.bulk.BulkUpsertPlan;
import com.sqlapp.util.CommonUtils;

/** Informix bulk upsert using a session temporary table and MERGE. */
public class InformixBulkUpsertExecutor extends AbstractStagingBulkUpsertExecutor {
	public InformixBulkUpsertExecutor(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected String createStagingSql(final String staging, final String target, final List<Column> columns,
			final BulkUpsertOption option) {
		return "SELECT " + list(columns, null) + " FROM " + target + " WHERE 1 = 0 INTO TEMP " + staging
				+ " WITH NO LOG";
	}

	@Override
	protected long apply(final Connection connection, final Table table, final String target, final String staging,
			final BulkUpsertPlan plan) throws SQLException {
		try (var statement = connection.createStatement()) {
			return statement.executeUpdate(mergeSql(target, staging, plan.getKeyColumns(), plan.getStagingColumns(),
					plan.getUpdateColumns(), plan.getOption()));
		}
	}

	private String mergeSql(final String target, final String stage, final List<Column> keys, final List<Column> staged,
			final List<Column> updates, final BulkUpsertOption option) {
		final StringBuilder sql = new StringBuilder("MERGE INTO ").append(target).append(" AS target USING ")
				.append(stage).append(" AS source ON (");
		for (int i = 0; i < keys.size(); i++) {
			if (i > 0)
				sql.append(" AND ");
			final String name = quote(keys.get(i).getName());
			sql.append("target.").append(name).append(" = source.").append(name);
		}
		sql.append(')');
		if (option.isUpdateWhenMatched() && !updates.isEmpty()) {
			sql.append(" WHEN MATCHED THEN UPDATE SET ");
			for (int i = 0; i < updates.size(); i++) {
				if (i > 0)
					sql.append(", ");
				final String name = quote(updates.get(i).getName());
				sql.append("target.").append(name).append(" = source.").append(name);
			}
		}
		if (option.isInsertWhenNotMatched())
			sql.append(" WHEN NOT MATCHED THEN INSERT (").append(list(staged, null)).append(") VALUES (")
					.append(list(staged, "source")).append(')');
		return sql.toString();
	}

	@Override
	protected BulkOption stagingBulkOption(final BulkOption source) {
		final BulkOption option = source == null ? BulkOption.defaults() : source;
		return BulkOption.builder().batchSize(option.getBatchSize()).bulkCopyTimeout(option.getBulkCopyTimeout())
				.keepIdentity(true).keepNulls(true).build();
	}

	@Override
	protected String stagingName(final BulkUpsertOption option) {
		final String name = CommonUtils.isEmpty(option.getStagingTableName())
				? "sqlapp_up_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16)
				: option.getStagingTableName();
		if (!name.matches("[A-Za-z][A-Za-z0-9_]{0,126}"))
			throw new IllegalArgumentException("Invalid Informix stagingTableName: " + name);
		return name;
	}

	private Set<String> names(final List<Column> columns) {
		final Set<String> result = new HashSet<>();
		columns.forEach(c -> result.add(c.getName()));
		return result;
	}

	private String list(final List<Column> columns, final String alias) {
		final StringBuilder result = new StringBuilder();
		for (int i = 0; i < columns.size(); i++) {
			if (i > 0)
				result.append(", ");
			if (alias != null)
				result.append(alias).append('.');
			result.append(quote(columns.get(i).getName()));
		}
		return result.toString();
	}

	private String quote(final String name) {
		return dialect.quote(name);
	}
}
