/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sybase.sql;

import dev.sqlapp.data.db.sql.CreateTableFactory;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.util.AbstractSqlBuilder;

/**
 * Emits explicit NULL because ASE may default unspecified columns to NOT NULL.
 */
public class SybaseCreateTableFactory extends CreateTableFactory {
	@Override
	protected void addColumnDefinition(final Column column, final AbstractSqlBuilder<?> builder) {
		super.addColumnDefinition(column, builder);
		if (!column.isNotNull() && !column.isIdentity() && column.getFormula() == null) {
			builder.space().null_();
		}
	}
}
