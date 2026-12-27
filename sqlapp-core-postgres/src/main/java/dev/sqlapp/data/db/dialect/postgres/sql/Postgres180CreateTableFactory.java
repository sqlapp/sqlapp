/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-postgres.
 */
package dev.sqlapp.data.db.dialect.postgres.sql;

import dev.sqlapp.data.db.dialect.postgres.util.PostgresSqlBuilder;
import dev.sqlapp.data.schemas.NotNullConstraint;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.util.CommonUtils;

/**
 * PostgreSQL 18 table creation, including named NOT NULL constraints.
 */
public class Postgres180CreateTableFactory extends Postgres100CreateTableFactory {
	@Override
	protected void addColumnDefinition(Column column, PostgresSqlBuilder builder) {
		NotNullConstraint constraint = findNotNullConstraint(column);
		if (constraint == null || !column.isNotNull()) {
			super.addColumnDefinition(column, builder);
			return;
		}
		column.setNotNull(false);
		try {
			super.addColumnDefinition(column, builder);
		} finally {
			column.setNotNull(true);
		}
	}

	private NotNullConstraint findNotNullConstraint(Column column) {
		Table table = column.getTable();
		if (table == null) {
			return null;
		}
		for (NotNullConstraint constraint : table.getConstraints().getNotNullConstraints()) {
			if (CommonUtils.eqIgnoreCase(column.getName(), constraint.getColumnName())) {
				return constraint;
			}
		}
		return null;
	}

	@Override
	protected void addConstraintDefinitions(Table table, PostgresSqlBuilder builder) {
		super.addConstraintDefinitions(table, builder);
		for (NotNullConstraint constraint : table.getConstraints().getNotNullConstraints()) {
			if (Boolean.FALSE.equals(constraint.getValidated())) {
				continue; // Added afterwards by ALTER TABLE, like unvalidated CHECK/FK.
			}
			if (isPartition(table) && isInherited(constraint)) {
				continue;
			}
			builder.lineBreak().comma().constraint().space().name(constraint.getName()).space().notNull().space()
					.name(constraint.getColumnName());
			if (constraint.isNoInherit()) {
				builder.space()._add("NO INHERIT");
			}
		}
	}
}
