/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sybase.sql;

import dev.sqlapp.data.db.sql.CreateUniqueConstraintFactory;
import dev.sqlapp.data.schemas.UniqueConstraint;
import dev.sqlapp.util.AbstractSqlBuilder;

/** Writes the fill factor of the index of an SAP ASE key. */
public class SybaseCreateUniqueConstraintFactory extends CreateUniqueConstraintFactory {
	@Override
	protected void addAfter(final UniqueConstraint constraint, final AbstractSqlBuilder<?> builder) {
		if (constraint.getFillFactor() != null)
			builder.with().space()._add("FILLFACTOR = ")._add(constraint.getFillFactor());
	}
}
