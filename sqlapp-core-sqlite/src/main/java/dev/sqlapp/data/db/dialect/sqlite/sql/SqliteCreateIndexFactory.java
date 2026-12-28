/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlite.sql;

import dev.sqlapp.data.db.dialect.sqlite.util.SqliteSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractCreateIndexFactory;
import dev.sqlapp.data.schemas.Index;
import dev.sqlapp.data.schemas.Table;

/** SQLite qualifies the index name, while ON uses an unqualified table name. */
public class SqliteCreateIndexFactory extends AbstractCreateIndexFactory<SqliteSqlBuilder> {

	@Override
	public boolean handlesWhere(final Index index) {
		return true;
	}

	@Override
	protected boolean createIndex(Index index) {
		return !index.getName().toLowerCase(java.util.Locale.ROOT).startsWith("sqlite_autoindex_")
				&& super.createIndex(index);
	}

	@Override
	public void addObjectDetail(Index index, Table table, SqliteSqlBuilder builder) {
		checkFeatures(index);
		String storedKeys = dev.sqlapp.data.db.dialect.sqlite.util.SqliteDdl.retainedIndexKeys(index);
		if (getDialect() instanceof dev.sqlapp.data.db.dialect.sqlite.Sqlite sqlite) {
			if (index.getWhere() != null && !index.getWhere().isBlank() && !sqlite.supportsPartialIndexes())
				throw new IllegalArgumentException("SQLite partial indexes require SQLite 3.8.0 or later");
			if (storedKeys != null && dev.sqlapp.data.db.dialect.sqlite.util.SqliteDdl.hasIndexExpressions(storedKeys)
					&& !sqlite.supportsExpressionIndexes())
				throw new IllegalArgumentException("SQLite expression indexes require SQLite 3.9 or later");
		}
		addUnique(index, table, builder);
		// An unqualified index can bind to a TEMP table shadowing main. The
		// index qualifier selects the database; ON must remain unqualified.
		boolean qualify = getOptions().isDecorateSchemaName() || index.getSchemaName() != null;
		builder.name(index, qualify).on().name(table, false).space()._add("(");
		String keys = dev.sqlapp.data.db.dialect.sqlite.util.SqliteDdl.retainedIndexKeys(index);
		if (keys != null && !keys.isBlank()) {
			builder._add(keys);
		} else {
			int position = 0;
			for (var column : index.getColumns()) {
				builder.comma(position++ > 0);
				addColumn(column, builder);
			}
		}
		builder._add(")");
		if (index.getWhere() != null && !index.getWhere().isBlank())
			builder.where().space()._add(index.getWhere());
	}
}
