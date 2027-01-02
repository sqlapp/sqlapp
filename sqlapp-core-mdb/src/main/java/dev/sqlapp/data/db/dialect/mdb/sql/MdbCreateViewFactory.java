/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mdb.sql;

import java.util.List;

import dev.sqlapp.data.db.dialect.mdb.MdbConnectionObjects;
import dev.sqlapp.data.db.dialect.mdb.util.MdbSqlBuilder;
import dev.sqlapp.data.db.sql.SimpleSqlFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.View;

/**
 * CREATE VIEW for an Access saved query. UCanAccess rejects the statement, so sqlapp
 * writes the query to the file when it executes the operation.
 */
public class MdbCreateViewFactory extends SimpleSqlFactory<View, MdbSqlBuilder> {

	@Override
	public List<SqlOperation> createSql(final View view) {
		final List<String> lines = view.getStatement().isEmpty() ? view.getDefinition() : view.getStatement();
		if (lines.isEmpty()) {
			throw new IllegalArgumentException("An Access view requires its query: " + view.getName());
		}
		final String query = String.join(System.lineSeparator(), lines);
		final MdbSqlBuilder builder = createSqlBuilder();
		builder.create().view().name(view, false).as().lineBreak()._add(query);
		return List.of(createOperation(builder.toString(), SqlType.CREATE, view).setDirectExecution(
				connection -> MdbConnectionObjects.createSavedQuery(connection, view.getName(), query)));
	}
}
