package dev.sqlapp.data.db.dialect.postgres;

import java.util.function.Supplier;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.postgres.metadata.Postgres160CatalogReader;
import dev.sqlapp.data.db.dialect.postgres.sql.Postgres170SqlFactoryRegistry;
import dev.sqlapp.data.db.metadata.CatalogReader;
import dev.sqlapp.data.db.sql.SqlFactoryRegistry;

public class Postgres170 extends Postgres160 {
	private static final long serialVersionUID = 1L;

	protected Postgres170(Supplier<Dialect> nextVersionDialectSupplier) {
		super(nextVersionDialectSupplier);
	}

	/**
	 * There is no PostgreSQL 17 specific catalog reader; the 16 reader is reused.
	 */
	@Override
	public CatalogReader getCatalogReader() {
		return new Postgres160CatalogReader(this);
	}

	@Override
	public SqlFactoryRegistry createSqlFactoryRegistry() {
		return new Postgres170SqlFactoryRegistry(this);
	}
}
