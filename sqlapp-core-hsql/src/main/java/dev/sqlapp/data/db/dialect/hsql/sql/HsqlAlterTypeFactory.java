/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.hsql.sql;

import java.util.List;
import dev.sqlapp.data.db.dialect.hsql.util.HsqlSqlBuilder;
import dev.sqlapp.data.db.sql.SimpleSqlFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.schemas.DbObjectDifference;
import dev.sqlapp.data.schemas.Type;

/** HSQLDB 2.7.4 has no executable ALTER TYPE, including rename. */
public class HsqlAlterTypeFactory extends SimpleSqlFactory<Type, HsqlSqlBuilder> {
	@Override
	public List<SqlOperation> createSql(Type type) {
		throw new IllegalArgumentException("HSQLDB type ALTER requires original.diff(target)");
	}

	@Override
	public List<SqlOperation> createDiffSql(DbObjectDifference difference) {
		if (!(difference.getOriginal() instanceof Type original) || !(difference.getTarget() instanceof Type target)) {
			throw new IllegalArgumentException("HSQLDB type ALTER requires two types");
		}
		if (original.equals(target))
			return List.of();
		throw new IllegalArgumentException(
				"HSQLDB distinct type changes require HsqlTableMigration.plan for the dependent table; ALTER TYPE is unsupported by the bundled engine");
	}
}
