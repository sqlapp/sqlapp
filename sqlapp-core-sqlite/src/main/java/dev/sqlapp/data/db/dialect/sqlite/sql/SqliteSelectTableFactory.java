/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlite.sql;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.sql.SelectTableFactory;
import dev.sqlapp.util.AbstractSqlBuilder;

/**
 * Uses shared whole-table conditions with an explicit SQLite database identity.
 */
public class SqliteSelectTableFactory extends SelectTableFactory {
	@Override
	protected AbstractSqlBuilder<?> newSqlBuilder(Dialect dialect) {
		return new SqliteDmlSqlBuilder(dialect);
	}
}
