/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlserver.sql;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.sqlserver.resolver.SqlServerDialectResolver;
import dev.sqlapp.data.db.dialect.sqlserver.util.SqlServerSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractDropNamedObjectFactory;
import dev.sqlapp.data.schemas.Index;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.util.CommonUtils;

/**
 * SQL Server identifies an index within its owning table:
 * {@code DROP INDEX name ON table}, or {@code DROP INDEX table.name} on SQL
 * Server 2000.
 */
public class SqlServerDropIndexFactory extends AbstractDropNamedObjectFactory<Index, SqlServerSqlBuilder> {

	@Override
	protected void addDropObject(final Index index, final SqlServerSqlBuilder builder) {
		final Table table = index.getTable();
		final boolean decorateSchemaName = getOptions().isDecorateSchemaName();
		if (getOptions().isDropIfExists() && table != null) {
			final SqlServerSqlBuilder tableName = builder.newInstance();
			tableName.name(table, decorateSchemaName);
			final boolean legacy = isLegacy(getDialect());
			builder._add("IF EXISTS (SELECT 1 FROM ")._add(legacy ? "sysindexes WHERE id" : "sys.indexes WHERE object_id")
					._add(" = OBJECT_ID(N'")._add(tableName.toString().trim().replace("'", "''"))
					._add("') AND name = N'")._add(index.getName().replace("'", "''"))._add("') ");
		}
		appendDrop(index, table, getDialect(), decorateSchemaName, builder);
	}

	/** Writes the DROP INDEX statement. Shared with the table difference. */
	static void appendDrop(final Index index, final Table table, final Dialect dialect,
			final boolean decorateSchemaName, final SqlServerSqlBuilder builder) {
		if (table == null || CommonUtils.isEmpty(table.getName())) {
			throw new IllegalArgumentException("SQL Server DROP INDEX requires its owning table: " + index.getName());
		}
		builder.drop().index().space();
		if (isLegacy(dialect)) {
			builder.name(table, decorateSchemaName)._add(".").name(index, false);
		} else {
			builder.name(index, false).on().space().name(table, decorateSchemaName);
		}
	}

	private static boolean isLegacy(final Dialect dialect) {
		return dialect.compareTo(SqlServerDialectResolver.getInstance().getDialect(9, 0)) < 0;
	}
}
