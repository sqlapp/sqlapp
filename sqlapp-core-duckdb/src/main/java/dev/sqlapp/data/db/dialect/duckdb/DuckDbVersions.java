/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-duckdb.
 */
package dev.sqlapp.data.db.dialect.duckdb;

import java.util.function.Supplier;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.sql.NativeUpsertStrategy;

/**
 * DuckDB capability boundaries; each version inherits its nearest supported
 * predecessor and overrides only the differences.
 */
public final class DuckDbVersions {

	private DuckDbVersions() {
	}

	/**
	 * DuckDB 1.1: named constraints and referenced tables in duckdb_constraints().
	 */
	public static class DuckDb11 extends DuckDb {
		private static final long serialVersionUID = 1L;

		protected DuckDb11(final Supplier<Dialect> next) {
			super(next);
		}

		@Override
		public boolean supportsConstraintMetadata() {
			return true;
		}
	}

	/** DuckDB 1.2: ALTER TABLE ... ADD PRIMARY KEY. */
	public static class DuckDb12 extends DuckDb11 {
		private static final long serialVersionUID = 1L;

		protected DuckDb12(final Supplier<Dialect> next) {
			super(next);
		}

		@Override
		public boolean supportsAlterTableAddPrimaryKey() {
			return true;
		}
	}

	/** DuckDB 1.4: MERGE INTO. Also used for DuckDB 1.5. */
	public static class DuckDb14 extends DuckDb12 {
		private static final long serialVersionUID = 1L;

		protected DuckDb14(final Supplier<Dialect> next) {
			super(next);
		}

		@Override
		public boolean supportsMerge() {
			return true;
		}

		@Override
		public NativeUpsertStrategy getNativeUpsertStrategy() {
			return NativeUpsertStrategy.MERGE_STATEMENT;
		}

		/** DuckDB 1.4+ supports {@code MERGE INTO ... RETURNING}. */
		@Override
		public boolean supportsMergeReturningResultSet() {
			return true;
		}

		@Override
		public String handleMergeReturningSql(final dev.sqlapp.data.schemas.Table table,
				final java.util.List<dev.sqlapp.data.schemas.Column> returningColumns, final String targetTableAlias,
				final String sql) {
			return sql + "\nRETURNING " + formatReturningColumns(returningColumns, null);
		}
	}

	/** DuckDB 2.0: ALTER TABLE ... ADD UNIQUE and setval. */
	public static class DuckDb20 extends DuckDb14 {
		private static final long serialVersionUID = 1L;

		protected DuckDb20(final Supplier<Dialect> next) {
			super(next);
		}

		@Override
		public boolean supportsAlterTableAddUnique() {
			return true;
		}

		@Override
		public boolean supportsSetval() {
			return true;
		}
	}
}
