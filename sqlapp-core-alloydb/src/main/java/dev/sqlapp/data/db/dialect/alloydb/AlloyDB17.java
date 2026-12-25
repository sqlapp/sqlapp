/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.alloydb;

import dev.sqlapp.data.db.dialect.postgres.Postgres170;

/** AlloyDB PostgreSQL 17 engine baseline. */
public class AlloyDB17 extends Postgres170 implements AlloyDB {
	private static final long serialVersionUID = 1L;

	/** Creates the PostgreSQL 17 compatible dialect. */
	public AlloyDB17() {
		super(() -> null);
	}

	@Override
	public String getProductName() {
		return "AlloyDB";
	}

	@Override
	public String getSimpleName() {
		return "alloydb";
	}

	@Override
	public dev.sqlapp.data.db.metadata.CatalogReader getCatalogReader() {
		return new dev.sqlapp.data.db.dialect.alloydb.metadata.AlloyDB17CatalogReader(this);
	}

	@Override
	public dev.sqlapp.data.db.sql.SqlFactoryRegistry createSqlFactoryRegistry() {
		return new dev.sqlapp.data.db.dialect.alloydb.sql.AlloyDB17SqlFactoryRegistry(this);
	}

	/**
	 * Experimental partition maintenance support reusing PostgreSQL 17 behavior.
	 * Real AlloyDB / AlloyDB Omni partition maintenance execution remains
	 * unverified.
	 */
	@Override
	protected boolean supportsPartitionMaintenance() {
		return true;
	}

}
