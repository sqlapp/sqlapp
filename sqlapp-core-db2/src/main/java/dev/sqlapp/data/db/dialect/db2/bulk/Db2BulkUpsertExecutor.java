/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.db2.bulk;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.bulk.AbstractStagingBulkUpsertExecutor;
import dev.sqlapp.jdbc.bulk.BulkOption;
import dev.sqlapp.jdbc.bulk.BulkUpsertOption;
import dev.sqlapp.jdbc.bulk.BulkUpsertPlan;
import dev.sqlapp.util.CommonUtils;

/** DB2 bulk upsert using a declared global temporary table and MERGE. */
public class Db2BulkUpsertExecutor extends AbstractStagingBulkUpsertExecutor {
	public Db2BulkUpsertExecutor(final Dialect dialect) {
		super(dialect);
	}

	/** A new Db2 database has no tablespace for declared temporary tables. */
	@Override
	public Optional<String> stagingUnavailable(final Connection connection) throws SQLException {
		try (var statement = connection.createStatement();
				var result = statement.executeQuery("SELECT COUNT(*) FROM SYSCAT.TABLESPACES WHERE DATATYPE = 'U'")) {
			result.next();
			return result.getLong(1) > 0 ? Optional.empty()
					: Optional.of("the database has no USER TEMPORARY tablespace for a staging table");
		}
	}

	@Override
	protected String stagingSql(final String name) {
		return "SESSION." + quote(name);
	}

	@Override
	protected Table stagingTable(final BulkUpsertPlan plan, final String name) {
		return plan.createStagingTable(name).setSchemaName("SESSION");
	}

	@Override
	protected String createStagingSql(final String staging, final String target, final List<Column> columns,
			final BulkUpsertOption option) {
		return "DECLARE GLOBAL TEMPORARY TABLE " + staging + " AS (SELECT " + columnList(columns, null) + " FROM "
				+ target + " WHERE 1 = 0) WITH NO DATA ON COMMIT PRESERVE ROWS NOT LOGGED";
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
				.append(stage).append(" AS source ON ");
		for (int i = 0; i < keys.size(); i++) {
			if (i > 0)
				sql.append(" AND ");
			final String name = quote(keys.get(i).getName());
			sql.append("target.").append(name).append(" = source.").append(name);
		}
		if (option.isUpdateWhenMatched() && !updates.isEmpty()) {
			sql.append(" WHEN MATCHED THEN UPDATE SET ");
			for (int i = 0; i < updates.size(); i++) {
				if (i > 0)
					sql.append(", ");
				final String name = quote(updates.get(i).getName());
				sql.append("target.").append(name).append(" = source.").append(name);
			}
		}
		if (option.isInsertWhenNotMatched()) {
			sql.append(" WHEN NOT MATCHED THEN INSERT (").append(columnList(staged, null)).append(") VALUES (")
					.append(columnList(staged, "source")).append(')');
		}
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
				? "SQLAPP_UP_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16)
				: option.getStagingTableName();
		if (!name.matches("[A-Za-z][A-Za-z0-9_$#]{0,127}")) {
			throw new IllegalArgumentException("Invalid DB2 stagingTableName: " + name);
		}
		return name;
	}

	private String columnList(final List<Column> columns, final String alias) {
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
