/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.postgres.bulk;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.OptionalLong;
import java.util.UUID;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.bulk.AbstractStagingBulkUpsertExecutor;
import dev.sqlapp.jdbc.bulk.BulkInsertResolver;
import dev.sqlapp.jdbc.bulk.BulkOption;
import dev.sqlapp.jdbc.bulk.BulkUpsertOption;
import dev.sqlapp.jdbc.bulk.BulkUpsertPlan;
import dev.sqlapp.util.CommonUtils;

/** PostgreSQL bulk upsert using COPY, a temp table and ON CONFLICT. */
public class PostgresBulkUpsertExecutor extends AbstractStagingBulkUpsertExecutor {
	public PostgresBulkUpsertExecutor(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected boolean supportsExistingStagingTable() {
		return true;
	}

	@Override
	protected void verifyExistingStaging(final Connection connection, final String target, final String staging)
			throws SQLException {
		final String sql = """
				SELECT t.oid = s.oid, t.relkind::text, s.relkind::text,
					EXISTS (SELECT 1 FROM pg_catalog.pg_inherits i WHERE s.oid IN (i.inhrelid, i.inhparent))
				FROM pg_catalog.pg_class t, pg_catalog.pg_class s
				WHERE t.oid = CAST(CAST(? AS text) AS regclass) AND s.oid = CAST(CAST(? AS text) AS regclass)""";
		try (var statement = connection.prepareStatement(sql)) {
			statement.setString(1, target);
			statement.setString(2, staging);
			try (var result = statement.executeQuery()) {
				if (!result.next()) {
					throw new SQLException("Cannot resolve the staging table " + staging + " or the target " + target);
				}
				if (result.getBoolean(1)) {
					throw new SQLException("The staging table " + staging + " is the target " + target + " itself");
				}
				// A view or foreign table can show the rows of the other one.
				if (!List.of("r", "p").contains(result.getString(2)) || !"r".equals(result.getString(3))
						|| result.getBoolean(4)) {
					throw new SQLException("The staging table " + staging + " and the target " + target
							+ " must be ordinary tables, and the staging table must not be part of an inheritance or"
							+ " partitioning; otherwise they could share rows");
				}
			}
		}
	}

	@Override
	protected OptionalLong loadDirect(final Connection connection, final Table staging, final BulkOption option)
			throws SQLException {
		return OptionalLong.of(BulkInsertResolver.resolve(dialect).execute(connection, staging, option));
	}

	@Override
	protected long apply(final Connection connection, final Table table, final String target, final String staging,
			final BulkUpsertPlan plan) throws SQLException {
		try (var statement = connection.createStatement()) {
			return statement.executeUpdate(plan.getOption().isInsertWhenNotMatched()
					? createInsertSql(target, staging, plan.getKeyColumns(), plan.getStagingColumns(),
							plan.getUpdateColumns(), plan.getOption())
					: createUpdateSql(target, staging, plan.getKeyColumns(), plan.getUpdateColumns()));
		}
	}

	@Override
	protected String createStagingSql(final String stagingName, final String targetName, final List<Column> columns,
			final BulkUpsertOption option) {
		return "CREATE TEMPORARY TABLE " + stagingName + " AS SELECT " + columnList(columns, null) + " FROM "
				+ targetName + " WITH NO DATA";
	}

	private String createUpdateSql(final String targetName, final String stagingName, final List<Column> keys,
			final List<Column> updateColumns) {
		final StringBuilder sql = new StringBuilder("UPDATE ").append(targetName).append(" AS target SET ");
		appendAssignments(sql, updateColumns);
		sql.append(" FROM ").append(stagingName).append(" AS source WHERE ");
		appendMatch(sql, keys);
		return sql.toString();
	}

	private String createInsertSql(final String targetName, final String stagingName, final List<Column> keys,
			final List<Column> stagingColumns, final List<Column> updateColumns, final BulkUpsertOption options) {
		final boolean identityInsert = stagingColumns.stream().anyMatch(Column::isIdentity);
		final StringBuilder sql = new StringBuilder("INSERT INTO ").append(targetName).append(" (")
				.append(columnList(stagingColumns, null)).append(')');
		if (identityInsert) {
			sql.append(" OVERRIDING SYSTEM VALUE");
		}
		sql.append(" SELECT ").append(columnList(stagingColumns, "source")).append(" FROM ").append(stagingName)
				.append(" AS source").append(" ON CONFLICT (").append(columnList(keys, null)).append(')');
		if (options.isUpdateWhenMatched() && !updateColumns.isEmpty()) {
			sql.append(" DO UPDATE SET ");
			for (int i = 0; i < updateColumns.size(); i++) {
				if (i > 0) {
					sql.append(", ");
				}
				final String name = quote(updateColumns.get(i).getName());
				sql.append(name).append(" = EXCLUDED.").append(name);
			}
		} else {
			sql.append(" DO NOTHING");
		}
		return sql.toString();
	}

	private void appendAssignments(final StringBuilder sql, final List<Column> columns) {
		for (int i = 0; i < columns.size(); i++) {
			if (i > 0) {
				sql.append(", ");
			}
			final String name = quote(columns.get(i).getName());
			sql.append(name).append(" = source.").append(name);
		}
	}

	private void appendMatch(final StringBuilder sql, final List<Column> keys) {
		for (int i = 0; i < keys.size(); i++) {
			if (i > 0) {
				sql.append(" AND ");
			}
			final String name = quote(keys.get(i).getName());
			sql.append("target.").append(name).append(" = source.").append(name);
		}
	}

	@Override
	protected BulkOption stagingBulkOption(final BulkOption source) {
		final BulkOption option = source == null ? BulkOption.defaults() : source;
		return BulkOption.builder().keepIdentity(true).keepNulls(true).checkConstraints(option.isCheckConstraints())
				.build();
	}

	@Override
	protected String stagingName(final BulkUpsertOption options) {
		final String name = CommonUtils.isEmpty(options.getStagingTableName())
				? "sqlapp_upsert_" + UUID.randomUUID().toString().replace("-", "")
				: options.getStagingTableName();
		if (!name.matches("[A-Za-z_][A-Za-z0-9_]*")) {
			throw new IllegalArgumentException("Invalid PostgreSQL stagingTableName: " + name);
		}
		return name;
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
