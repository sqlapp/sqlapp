package dev.sqlapp.data.db.dialect.postgres;

import java.util.function.Supplier;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.postgres.metadata.Postgres180CatalogReader;
import dev.sqlapp.data.db.dialect.postgres.sql.Postgres180SqlFactoryRegistry;
import dev.sqlapp.data.db.metadata.CatalogReader;
import dev.sqlapp.data.db.sql.SqlFactoryRegistry;

public class Postgres180 extends Postgres170 {
	private static final long serialVersionUID = 1L;

	protected Postgres180(Supplier<Dialect> nextVersionDialectSupplier) {
		super(nextVersionDialectSupplier);
	}

	@Override
	public CatalogReader getCatalogReader() {
		return new Postgres180CatalogReader(this);
	}

	@Override
	public SqlFactoryRegistry createSqlFactoryRegistry() {
		return new Postgres180SqlFactoryRegistry(this);
	}

	/** VIRTUAL generated columns since PostgreSQL 18. */
	@Override
	public boolean supportsVirtualGeneratedColumns() {
		return true;
	}
}
