/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-mysql.
 */
package dev.sqlapp.data.db.dialect.mysql.sql;

import dev.sqlapp.data.db.dialect.mysql.util.MySqlSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractCreateCheckConstraintFactory;
import dev.sqlapp.data.schemas.CheckConstraint;

/**
 * MySQL check-constraint SQL generator.
 */
public class MySqlCreateCheckConstraintFactory extends AbstractCreateCheckConstraintFactory<MySqlSqlBuilder> {
	@Override
	protected void validateConstraintEnforcement(dev.sqlapp.data.schemas.Constraint constraint) {
		super.validateConstraintEnforcement(constraint);
		if (Boolean.TRUE.equals(constraint.getEnforced()) && "MySQL".equalsIgnoreCase(getDialect().getProductName())
				&& !(getDialect() instanceof dev.sqlapp.data.db.dialect.mysql.MySql8016))
			throw new UnsupportedOperationException("Enforced CHECK constraints require MySQL 8.0.16 or later");
	}

	@Override
	protected void addCheckConstraintAfter(CheckConstraint constraint, MySqlSqlBuilder builder) {
		if (Boolean.FALSE.equals(constraint.getEnforced()) && "MySQL".equalsIgnoreCase(getDialect().getProductName())) {
			builder.space().not().space()._add("ENFORCED");
		}
	}
}
