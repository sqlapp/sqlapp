/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.vertica.sql;

import dev.sqlapp.data.db.dialect.vertica.util.VerticaSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractCreateCheckConstraintFactory;
import dev.sqlapp.data.schemas.CheckConstraint;
import dev.sqlapp.data.schemas.Table;

/** Requires a real CHECK expression and preserves enforcement state. */
public class VerticaCreateCheckConstraintFactory extends AbstractCreateCheckConstraintFactory<VerticaSqlBuilder> {
	@Override
	public void addObjectDetail(CheckConstraint constraint, Table table, VerticaSqlBuilder builder) {
		if (!(getDialect() instanceof dev.sqlapp.data.db.dialect.vertica.Vertica72))
			throw new IllegalArgumentException("Vertica CHECK constraints require version 7.2 or later");
		if (constraint.getExpression() == null || constraint.getExpression().isBlank())
			throw new IllegalArgumentException(
					"Vertica CHECK expression is required; read TABLE_CONSTRAINTS.PREDICATE or supply the expression: "
							+ constraint.getName());
		super.addObjectDetail(constraint, table, builder);
	}

	@Override
	protected void addCheckConstraintAfter(CheckConstraint constraint, VerticaSqlBuilder builder) {
		builder.space()._add(!Boolean.FALSE.equals(constraint.getEnforced()) ? "ENABLED" : "DISABLED");
	}
}
