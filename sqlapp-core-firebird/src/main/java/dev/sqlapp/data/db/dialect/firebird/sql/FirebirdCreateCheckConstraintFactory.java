/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.firebird.sql;

import dev.sqlapp.data.db.dialect.firebird.util.FirebirdSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractCreateCheckConstraintFactory;
import dev.sqlapp.data.schemas.CheckConstraint;
import dev.sqlapp.data.schemas.Table;

public class FirebirdCreateCheckConstraintFactory extends AbstractCreateCheckConstraintFactory<FirebirdSqlBuilder> {
	@Override
	public void addCreateObject(CheckConstraint constraint, FirebirdSqlBuilder builder) {
		FirebirdConstraintSql.validate(constraint);
		if (constraint.getTable() == null)
			throw new IllegalArgumentException("Firebird CHECK requires an owning table");
		super.addCreateObject(constraint, builder);
	}

	@Override
	public void addObjectDetail(CheckConstraint constraint, Table table, FirebirdSqlBuilder builder) {
		FirebirdConstraintSql.validate(constraint);
		super.addObjectDetail(constraint, table, builder);
	}
}
