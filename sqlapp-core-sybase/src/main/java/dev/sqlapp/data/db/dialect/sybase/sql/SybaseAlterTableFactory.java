/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sybase.sql;

import java.util.List;

import dev.sqlapp.data.db.sql.AlterTableFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.DbObjectDifference;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.util.AbstractSqlBuilder;

/** Generates ASE's {@code ALTER TABLE ... ADD column definition} syntax. */
public class SybaseAlterTableFactory extends AlterTableFactory {
	@Override
	protected void addAddColumn(final Table originalTable, final Table table, final DbObjectDifference difference,
			final List<SqlOperation> result) {
		final Column column = difference.getTarget(Column.class);
		final AbstractSqlBuilder<?> builder = createSqlBuilder();
		builder.alter().table().name(table, this.getOptions().isDecorateSchemaName());
		builder.add();
		builder.name(column).space().definition(column, this.getTableOptions().getWithColumnRemarks().test(column));
		if (!column.isNotNull() && !column.isIdentity() && column.getFormula() == null) {
			builder.space().null_();
		}
		add(result, createOperation(builder.toString(), SqlType.ALTER, null, column));
	}
}
