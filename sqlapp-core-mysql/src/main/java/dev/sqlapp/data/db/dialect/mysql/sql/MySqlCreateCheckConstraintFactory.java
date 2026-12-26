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
	protected void addCheckConstraintAfter(CheckConstraint constraint, MySqlSqlBuilder builder) {
		if (!constraint.isEnabled() && "MySQL".equalsIgnoreCase(getDialect().getProductName())) {
			builder.space().not().space()._add("ENFORCED");
		}
	}
}
