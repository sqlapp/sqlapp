/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.tidb.sql;

import dev.sqlapp.data.db.dialect.mysql.sql.MySqlCreateCheckConstraintFactory;
import dev.sqlapp.data.db.dialect.mysql.util.MySqlSqlBuilder;
import dev.sqlapp.data.schemas.CheckConstraint;

/** TiDB supports CHECK enforcement independently of MySQL's version classes. */
public class TiDbCreateCheckConstraintFactory extends MySqlCreateCheckConstraintFactory {
	@Override
	protected void addCheckConstraintAfter(CheckConstraint constraint, MySqlSqlBuilder builder) {
		if (Boolean.FALSE.equals(constraint.getEnforced())) builder.space()._add("NOT ENFORCED");
	}
}
