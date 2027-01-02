/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.hsql.sql;

import java.util.List;

import dev.sqlapp.data.db.dialect.hsql.util.HsqlSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractSqlFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;

/**
 * {@code CHECKPOINT DEFRAG} of the connected database: the {@code .data} file of
 * CACHED tables is written anew without unused space. Like a plain checkpoint it
 * commits the transaction of the session.
 */
public class HsqlDefragFactory extends AbstractSqlFactory<Object, HsqlSqlBuilder> {
	@Override
	public List<SqlOperation> createSql() {
		return List.of(new SqlOperation("CHECKPOINT DEFRAG", SqlType.DEFRAG));
	}

	@Override
	public List<SqlOperation> createSql(Object target) {
		throw new IllegalArgumentException(
				"CHECKPOINT DEFRAG targets the connected database; use createSqlRequired(DEFRAG).");
	}
}
