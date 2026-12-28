package dev.sqlapp.data.db.dialect.db2.sql;

import dev.sqlapp.data.db.sql.CreateForeignKeyConstraintFactory;
import dev.sqlapp.data.schemas.ForeignKeyConstraint;
import dev.sqlapp.util.AbstractSqlBuilder;

public class Db2CreateForeignKeyConstraintFactory extends CreateForeignKeyConstraintFactory {
	@Override
	protected void addAfter(ForeignKeyConstraint constraint, AbstractSqlBuilder<?> builder) {
		if (Boolean.FALSE.equals(constraint.getEnforced())) builder.space()._add("NOT ENFORCED");
	}
}
