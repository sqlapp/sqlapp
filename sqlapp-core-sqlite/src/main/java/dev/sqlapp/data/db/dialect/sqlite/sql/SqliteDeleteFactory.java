/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlite.sql;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.sql.DeleteByRootRowsFactory;
import dev.sqlapp.data.db.sql.DeleteAllTableFactory;
import dev.sqlapp.data.db.sql.DeleteForAppFactory;
import dev.sqlapp.data.db.sql.DeleteFactory;
import dev.sqlapp.data.db.sql.SqlSignature;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.util.AbstractSqlBuilder;

/** SQLite key-based DELETE retaining shared optimistic-lock conditions. */
public class SqliteDeleteFactory extends DeleteFactory {
	@Override
	protected AbstractSqlBuilder<?> newSqlBuilder(Dialect dialect) {
		return new SqliteDmlSqlBuilder(dialect);
	}

	@Override
	protected void addDeleteConditionColumns(Table table, SqlSignature signature, AbstractSqlBuilder<?> builder) {
		SqliteKeyColumns.addWhere(table, signature, builder, this::getValueDefinitionSimple,
				this::addWhereColumnComment);
		addLockVersionColumnCondition(table, builder);
	}

	public static class ByRootRows extends DeleteByRootRowsFactory {
		@Override
		protected AbstractSqlBuilder<?> newSqlBuilder(Dialect dialect) {
			return new SqliteDmlSqlBuilder(dialect);
		}
	}

	public static class All extends DeleteAllTableFactory {
		@Override
		protected AbstractSqlBuilder<?> newSqlBuilder(Dialect dialect) {
			return new SqliteDmlSqlBuilder(dialect);
		}
	}

	public static class ForApp extends DeleteForAppFactory {
		@Override
		protected AbstractSqlBuilder<?> newSqlBuilder(Dialect dialect) {
			return new SqliteDmlSqlBuilder(dialect);
		}
	}
}
