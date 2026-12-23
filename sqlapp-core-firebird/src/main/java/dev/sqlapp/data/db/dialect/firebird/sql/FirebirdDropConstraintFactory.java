/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.firebird.sql;

import java.util.List;
import dev.sqlapp.data.db.dialect.firebird.util.FirebirdSqlBuilder;
import dev.sqlapp.data.db.sql.SimpleSqlFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Constraint;

/** Named Firebird constraints are dropped through their owning table. */
public class FirebirdDropConstraintFactory extends SimpleSqlFactory<Constraint, FirebirdSqlBuilder> {
	@Override
	public List<SqlOperation> createSql(Constraint constraint) {
		var builder = createSqlBuilder();
		FirebirdConstraintSql.drop(constraint, builder);
		return List.of(new SqlOperation(builder.toString(), SqlType.DROP, constraint));
	}
}
