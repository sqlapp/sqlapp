/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-postgres.
 */
package dev.sqlapp.data.db.dialect.postgres.sql;

import static dev.sqlapp.util.CommonUtils.list;

import java.util.List;

import dev.sqlapp.data.db.sql.AbstractCreateNamedObjectFactory;
import dev.sqlapp.data.db.sql.AddTableObjectDetailFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.NotNullConstraint;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.util.AbstractSqlBuilder;

/**
 * PostgreSQL 18 named NOT NULL constraint creation.
 */
public class Postgres180CreateNotNullConstraintFactory
		extends AbstractCreateNamedObjectFactory<NotNullConstraint, AbstractSqlBuilder<?>>
		implements AddTableObjectDetailFactory<NotNullConstraint, AbstractSqlBuilder<?>>, PostgresConstraintOptions.NotValidFactory {

	@Override
	public List<SqlOperation> createSql(NotNullConstraint constraint) {
		validateConstraintEnforcement(constraint);
		List<SqlOperation> result = list();
		AbstractSqlBuilder<?> builder = createSqlBuilder();
		addCreateObject(constraint, builder);
		addSql(result, builder, SqlType.CREATE, constraint);
		return result;
	}

	@Override
	public void addCreateObject(NotNullConstraint constraint, AbstractSqlBuilder<?> builder) {
		validateConstraintEnforcement(constraint);
		builder.alter().table().name(constraint.getTable(), getOptions().isDecorateSchemaName()).add();
		addObjectDetail(constraint, constraint.getTable(), builder);
	}

	@Override
	public void addObjectDetail(NotNullConstraint constraint, Table table, AbstractSqlBuilder<?> builder) {
		validateConstraintEnforcement(constraint);
		builder.constraint().space().name(constraint.getName()).space().notNull().space()
				.name(constraint.getColumnName());
		if (constraint.isNoInherit()) {
			builder.space()._add("NO INHERIT");
		}
		if (Boolean.FALSE.equals(constraint.getValidated())) {
			builder.space()._add("NOT VALID");
		}
	}
}
