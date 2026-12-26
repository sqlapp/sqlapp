/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-postgres.
 *
 * sqlapp-core-postgres is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-postgres is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-postgres.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.data.db.dialect.postgres;

import java.util.List;
import java.util.function.Supplier;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.postgres.metadata.Postgres95CatalogReader;
import dev.sqlapp.data.db.dialect.postgres.sql.Postgres95SqlFactoryRegistry;
import dev.sqlapp.data.db.metadata.CatalogReader;
import dev.sqlapp.data.db.sql.NativeUpsertStrategy;
import dev.sqlapp.data.db.sql.SqlFactoryRegistry;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;

public class Postgres95 extends Postgres94 {

	/**
	 * serialVersionUID
	 */
	private static final long serialVersionUID = 1L;

	protected Postgres95(final Supplier<Dialect> nextVersionDialectSupplier) {
		super(nextVersionDialectSupplier);
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see dev.sqlapp.data.db.dialect.Postgres83#registerDataType()
	 */
	@Override
	protected void registerDataType() {
		super.registerDataType();
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see dev.sqlapp.data.db.dialect.DbDialect#getCatalogReader()
	 */
	@Override
	public CatalogReader getCatalogReader() {
		return new Postgres95CatalogReader(this);
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see dev.sqlapp.data.db.dialect.Dialect#createDbOperationFactory()
	 */
	@Override
	public SqlFactoryRegistry createSqlFactoryRegistry() {
		return new Postgres95SqlFactoryRegistry(this);
	}

	/**
	 * PostgreSQL 9.5-14 {@code INSERT ... ON CONFLICT ON CONSTRAINT ... DO UPDATE};
	 * 9.4 and older have no native UPSERT.
	 */
	@Override
	public NativeUpsertStrategy getNativeUpsertStrategy() {
		return NativeUpsertStrategy.INSERT_ON_CONFLICT;
	}

	@Override
	public boolean supportsMergeReturningResultSet() {
		return true;
	}

	@Override
	public String handleMergeReturningSql(final Table table, final List<Column> returningColumns,
			final String targetTableAlias, final String sql) {
		return sql + "\nRETURNING " + formatReturningColumns(returningColumns, null);
	}
}
