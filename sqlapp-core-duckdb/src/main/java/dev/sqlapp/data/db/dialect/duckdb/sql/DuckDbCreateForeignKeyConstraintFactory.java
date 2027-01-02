/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.duckdb.sql;

import dev.sqlapp.data.db.dialect.duckdb.util.DuckDbSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractCreateForeignKeyConstraintFactory;
import dev.sqlapp.data.schemas.ForeignKeyConstraint;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.util.CommonUtils;

/**
 * A DuckDB foreign key references a table of its own catalog. Before 2.0 the
 * parser rejects a catalog name in REFERENCES, even the same one.
 */
public class DuckDbCreateForeignKeyConstraintFactory
		extends AbstractCreateForeignKeyConstraintFactory<DuckDbSqlBuilder> {
	@Override
	protected void addRelatedTableName(final ForeignKeyConstraint constraint, final DuckDbSqlBuilder builder,
			final boolean qualified) {
		final Table related = constraint.getRelatedTable();
		final String catalog = constraint.getTable() == null ? null : constraint.getTable().getCatalogName();
		if (!qualified || catalog != null && related.getCatalogName() != null
				&& !catalog.equals(related.getCatalogName())) {
			super.addRelatedTableName(constraint, builder, qualified);
			return;
		}
		if (!CommonUtils.isEmpty(related.getSchemaName())) {
			builder.name(related.getSchemaName())._add('.');
		}
		builder.name(related.getName());
	}
}
