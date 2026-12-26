package dev.sqlapp.data.db.dialect.postgres;

import java.util.List;
import java.util.function.Supplier;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.postgres.metadata.Postgres160CatalogReader;
import dev.sqlapp.data.db.dialect.postgres.sql.Postgres170SqlFactoryRegistry;
import dev.sqlapp.data.db.metadata.CatalogReader;
import dev.sqlapp.data.db.sql.SqlFactoryRegistry;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;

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

	@Override
	public boolean supportsMergeReturningResultSet() {
		return true;
	}

	@Override
	public boolean requiresNamedConstraintForMergeReturning() {
		return false;
	}

	@Override
	public List<dev.sqlapp.jdbc.sql.node.SqlNode> createMergeReturningSqlNodes(
			final SqlFactoryRegistry registry, final Table table) {
		return registry.createSqlNodes(table, dev.sqlapp.data.db.sql.SqlType.MERGE);
	}

	@Override
	public String handleMergeReturningSql(final Table table, final List<Column> returningColumns,
			final String targetTableAlias, final String sql) {
		return sql + "\nRETURNING " + formatReturningColumns(returningColumns, targetTableAlias);
	}
}
