/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.h2.sql;

import dev.sqlapp.data.db.dialect.h2.util.H2SqlBuilder;
import dev.sqlapp.data.db.sql.AbstractCreateUniqueConstraintFactory;
import dev.sqlapp.data.schemas.NullsDistinct;
import dev.sqlapp.data.schemas.UniqueConstraint;

/** Preserve explicit null treatment for inline and standalone UNIQUE DDL. */
public class H2CreateUniqueConstraintFactory extends AbstractCreateUniqueConstraintFactory<H2SqlBuilder> {
	@Override
	protected void addOption(UniqueConstraint constraint, H2SqlBuilder builder) {
		NullsDistinct policy = constraint.getNullsDistinct();
		if (policy != null && constraint.isPrimaryKey()) {
			throw new IllegalArgumentException("nullsDistinct applies only to UNIQUE constraints");
		}
		String clause = H2NullsDistinct.clause(getDialect(), policy);
		if (clause != null) {
			builder.space()._add(clause);
		}
	}
}
