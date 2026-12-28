/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.vertica.sql;

import dev.sqlapp.data.db.dialect.vertica.util.VerticaSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractCreateUniqueConstraintFactory;
import dev.sqlapp.data.schemas.UniqueConstraint;

/**
 * Preserves explicit Vertica PK/UNIQUE enforcement independently of server
 * defaults.
 */
public class VerticaCreateUniqueConstraintFactory extends AbstractCreateUniqueConstraintFactory<VerticaSqlBuilder> {
	@Override
	protected void addAfter(UniqueConstraint constraint, VerticaSqlBuilder builder) {
		if (getDialect() instanceof dev.sqlapp.data.db.dialect.vertica.Vertica72)
			builder.space()._add(!Boolean.FALSE.equals(constraint.getEnforced()) ? "ENABLED" : "DISABLED");
	}
}
