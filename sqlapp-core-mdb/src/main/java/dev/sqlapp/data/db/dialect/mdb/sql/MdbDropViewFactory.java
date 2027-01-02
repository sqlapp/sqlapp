/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mdb.sql;

import java.util.List;

import dev.sqlapp.data.db.dialect.mdb.MdbConnectionObjects;
import dev.sqlapp.data.db.dialect.mdb.util.MdbSqlBuilder;
import dev.sqlapp.data.db.sql.SimpleSqlFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.View;

/** DROP VIEW for an Access saved query, executed on the file by sqlapp. */
public class MdbDropViewFactory extends SimpleSqlFactory<View, MdbSqlBuilder> {

	@Override
	public List<SqlOperation> createSql(final View view) {
		final MdbSqlBuilder builder = createSqlBuilder();
		builder.drop().view().name(view, false);
		return List.of(createOperation(builder.toString(), SqlType.DROP, view)
				.setDirectExecution(connection -> MdbConnectionObjects.dropSavedQuery(connection, view.getName())));
	}
}
