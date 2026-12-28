/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.oceanbase.mysql.sql;

import static dev.sqlapp.data.db.dialect.oceanbase.mysql.sql.OceanBaseMySqlTableOptions.*;

import dev.sqlapp.data.db.dialect.mysql.sql.MySqlCreateTableFactory;
import dev.sqlapp.data.db.dialect.mysql.util.MySqlSqlBuilder;
import dev.sqlapp.data.db.dialect.oceanbase.mysql.OceanBaseMySql43;
import dev.sqlapp.data.schemas.Table;

/**
 * MySQL CREATE TABLE plus the OceanBase storage options of
 * {@link OceanBaseMySqlTableOptions}. {@code WITH COLUMN GROUP} follows the
 * partition clause, as OceanBase requires.
 */
public class OceanBaseMySqlCreateTableFactory extends MySqlCreateTableFactory {
	/** Creates the factory. */
	public OceanBaseMySqlCreateTableFactory() {
	}

	@Override
	protected void addOption(final Table table, final MySqlSqlBuilder builder) {
		if (!(getDialect() instanceof OceanBaseMySql43))
			requireRelease43(table);
		super.addOption(table, builder);
		final String columnGroup = columnGroup(value(table, COLUMN_GROUP));
		if (columnGroup != null)
			builder.space()._add("WITH COLUMN GROUP(" + columnGroup + ")");
	}

	@Override
	protected void addTableOption(final Table table, final MySqlSqlBuilder builder) {
		super.addTableOption(table, builder);
		if ("HEAP".equals(organization(value(table, ORGANIZATION))))
			builder.space()._add("ORGANIZATION HEAP");
		final String compression = compression(value(table, COMPRESSION));
		if (compression != null)
			builder.space()._add("COMPRESSION = " + literal(compression));
		final Integer blockSize = blockSize(value(table, BLOCK_SIZE));
		if (blockSize != null)
			builder.space()._add("BLOCK_SIZE = " + blockSize);
		final String tablegroup = value(table, TABLEGROUP);
		if (tablegroup != null && !tablegroup.isEmpty())
			builder.space()._add("TABLEGROUP = " + getDialect().quote(tablegroup));
		final String mode = tableMode(value(table, TABLE_MODE));
		if (mode != null && !DEFAULT_TABLE_MODE.equals(mode))
			builder.space()._add("TABLE_MODE = " + literal(mode));
		final String scope = duplicateScope(value(table, DUPLICATE_SCOPE));
		if (scope != null && !DEFAULT_DUPLICATE_SCOPE.equals(scope))
			builder.space()._add("DUPLICATE_SCOPE = " + literal(scope));
	}
}
