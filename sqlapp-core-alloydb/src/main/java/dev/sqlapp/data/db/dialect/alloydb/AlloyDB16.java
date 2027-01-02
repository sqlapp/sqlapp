/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.alloydb;

import dev.sqlapp.data.db.dialect.postgres.Postgres160;

/** AlloyDB PostgreSQL 16 engine baseline. */
public class AlloyDB16 extends Postgres160 implements AlloyDB {
	private static final long serialVersionUID = 1L;

	/** Creates the PostgreSQL 16 compatible dialect. */
	public AlloyDB16() {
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
		return new dev.sqlapp.data.db.dialect.alloydb.metadata.AlloyDB16CatalogReader(this);
	}

	@Override
	public dev.sqlapp.data.db.sql.SqlFactoryRegistry createSqlFactoryRegistry() {
		return new dev.sqlapp.data.db.dialect.alloydb.sql.AlloyDB16SqlFactoryRegistry(this);
	}

	/**
	 * Partition maintenance support reusing PostgreSQL 16 behavior. Verified on
	 * AlloyDB Omni 16 ({@code google/alloydbomni:16.8.0}); managed Google Cloud
	 * AlloyDB remains unverified.
	 */
	@Override
	protected boolean supportsPartitionMaintenance() {
		return true;
	}

	/**
	 * Statistics maintenance with {@code ANALYZE}. Verified on AlloyDB Omni 16
	 * ({@code google/alloydbomni:16.8.0}); managed Google Cloud AlloyDB remains
	 * unverified.
	 */
	@Override
	public dev.sqlapp.data.db.maintenance.statistics.StatisticsMaintenanceSupport createStatisticsMaintenanceSupport() {
		return new dev.sqlapp.data.db.dialect.postgres.maintenance.PostgresStatisticsMaintenanceSupport("google_ml");
	}

	/**
	 * Index maintenance with {@code pgstattuple}. Verified on AlloyDB Omni 16
	 * ({@code google/alloydbomni:16.8.0}); managed Google Cloud AlloyDB remains
	 * unverified.
	 */
	@Override
	public dev.sqlapp.data.db.maintenance.index.IndexMaintenanceSupport createIndexMaintenanceSupport() {
		return new dev.sqlapp.data.db.dialect.alloydb.maintenance.AlloyDBIndexMaintenanceSupport();
	}

	/**
	 * Slow query reporting with {@code pg_stat_statements}. Verified on AlloyDB
	 * Omni 16 ({@code google/alloydbomni:16.8.0}); managed Google Cloud AlloyDB
	 * remains unverified.
	 */
	@Override
	protected boolean supportsSlowQueryReport() {
		return true;
	}

}
