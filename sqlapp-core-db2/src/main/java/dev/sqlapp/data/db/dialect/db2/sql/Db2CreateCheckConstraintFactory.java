package dev.sqlapp.data.db.dialect.db2.sql;

import dev.sqlapp.data.db.sql.CreateCheckConstraintFactory;
import dev.sqlapp.data.schemas.CheckConstraint;
import dev.sqlapp.util.AbstractSqlBuilder;

/** LUW enforcement clauses belong to the dialect, including inline constraints. */
public class Db2CreateCheckConstraintFactory extends CreateCheckConstraintFactory {
	@Override
	protected void addCheckConstraintAfter(CheckConstraint constraint, AbstractSqlBuilder<?> builder) {
		if (Boolean.FALSE.equals(constraint.getEnforced())) builder.space()._add("NOT ENFORCED");
	}
}
