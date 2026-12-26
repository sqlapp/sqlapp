/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.tidb.sql;

import java.util.List;

import dev.sqlapp.data.db.dialect.mysql.util.MySqlSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractSqlFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.schemas.properties.NameGetter;

/**
 * Fails for an object TiDB cannot create, such as a stored function, procedure,
 * trigger or event, instead of producing no SQL for it.
 */
public class TiDbUnsupportedObjectFactory extends AbstractSqlFactory<Object, MySqlSqlBuilder> {
	@Override
	public List<SqlOperation> createSql(final Object obj) {
		final String name = obj instanceof NameGetter<?> named ? " " + named.getName() : "";
		throw new UnsupportedOperationException(
				"TiDB has no " + obj.getClass().getSimpleName().toLowerCase(java.util.Locale.ROOT) + "s; cannot create"
						+ name + ". Remove it from the schema or implement it in the application.");
	}
}
