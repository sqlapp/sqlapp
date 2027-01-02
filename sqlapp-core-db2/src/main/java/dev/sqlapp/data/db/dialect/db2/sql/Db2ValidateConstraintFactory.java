/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.db2.sql;

import java.util.List;

import dev.sqlapp.data.db.dialect.db2.util.Db2SqlBuilder;
import dev.sqlapp.data.db.sql.AbstractSqlFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Constraint;
import dev.sqlapp.data.schemas.Table;

/**
 * Checks the existing rows with {@code SET INTEGRITY ... IMMEDIATE CHECKED}. Db2 has
 * unchecked rows only in a table that is in the set integrity pending state, as after
 * {@code LOAD}, and checks all constraints of the table together.
 */
public class Db2ValidateConstraintFactory extends AbstractSqlFactory<Constraint, Db2SqlBuilder> {
	@Override
	public List<SqlOperation> createSql(Constraint constraint) {
		Table table = constraint == null ? null : constraint.getAncestor(Table.class);
		if (table == null || table.getName() == null || table.getName().isBlank() || constraint.getName() == null
				|| constraint.getName().isBlank()) {
			throw new IllegalArgumentException(
					"VALIDATE_CONSTRAINT requires a named constraint owned by a named Schema table.");
		}
		if (Boolean.FALSE.equals(constraint.getEnforced())) {
			throw new IllegalArgumentException("Enable constraint enforcement explicitly before validating it.");
		}
		Db2SqlBuilder builder = createSqlBuilder(getDialect());
		builder.setForceQuoteNames(true);
		builder._add("SET INTEGRITY FOR ").name(table, getOptions().isDecorateSchemaName())._add(" IMMEDIATE CHECKED");
		return List.of(new SqlOperation(builder.toString(), SqlType.VALIDATE_CONSTRAINT, constraint));
	}
}
