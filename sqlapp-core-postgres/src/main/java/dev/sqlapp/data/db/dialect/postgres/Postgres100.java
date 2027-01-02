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

import java.util.function.Supplier;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.postgres.metadata.Postgres100CatalogReader;
import dev.sqlapp.data.db.dialect.postgres.sql.Postgres100SqlFactoryRegistry;
import dev.sqlapp.data.db.metadata.CatalogReader;
import dev.sqlapp.data.db.sql.SqlFactoryRegistry;

public class Postgres100 extends Postgres96 {

	/**
	 * serialVersionUID
	 */
	private static final long serialVersionUID = 1L;

	protected Postgres100(final Supplier<Dialect> nextVersionDialectSupplier) {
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
		return new Postgres100CatalogReader(this);
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see dev.sqlapp.data.db.dialect.Dialect#createDbOperationFactory()
	 */
	@Override
	public SqlFactoryRegistry createSqlFactoryRegistry() {
		return new Postgres100SqlFactoryRegistry(this);
	}

	/**
	 * Dialects where partition maintenance is supported. Products built on
	 * PostgreSQL are not enabled by inheritance; each product and version is added
	 * here once it is checked, or enables it in its own dialect (for example
	 * YugabyteDB 15, or experimental Aurora PostgreSQL, AlloyDB and EDB).
	 */
	private static final java.util.Set<Class<?>> PARTITION_MAINTENANCE_DIALECTS = java.util.Set.of(Postgres100.class,
			Postgres110.class, Postgres120.class, Postgres130.class, Postgres140.class, Postgres150.class,
			Postgres160.class, Postgres170.class, Postgres180.class, Postgres190.class);

	/**
	 * @return {@code true} when partition maintenance is supported by this product
	 *         and version
	 */
	protected boolean supportsPartitionMaintenance() {
		return PARTITION_MAINTENANCE_DIALECTS.contains(getClass());
	}

	@Override
	public dev.sqlapp.data.db.maintenance.partition.PartitionDdlFactory createPartitionDdlFactory() {
		if (!supportsPartitionMaintenance()) {
			return null;
		}
		return new dev.sqlapp.data.db.dialect.postgres.partition.PostgresPartitionDdlFactory(this);
	}

	@Override
	public dev.sqlapp.data.db.maintenance.partition.PartitionInspector createPartitionInspector() {
		if (!supportsPartitionMaintenance()) {
			return null;
		}
		return new dev.sqlapp.data.db.dialect.postgres.partition.PostgresPartitionInspector(this);
	}

	@Override
	public dev.sqlapp.data.db.maintenance.partition.PartitionApplySupport createPartitionApplySupport() {
		if (!supportsPartitionMaintenance()) {
			return null;
		}
		return new dev.sqlapp.data.db.dialect.postgres.partition.PostgresPartitionApplySupport();
	}

	/**
	 * Row purge, where partition maintenance is supported: it uses the same run
	 * lock. See
	 * {@link dev.sqlapp.data.db.dialect.postgres.purge.PostgresRowPurgeSupport}.
	 */
	@Override
	public dev.sqlapp.data.db.maintenance.purge.RowPurgeSupport createRowPurgeSupport() {
		if (!supportsPartitionMaintenance()) {
			return null;
		}
		return new dev.sqlapp.data.db.dialect.postgres.purge.PostgresRowPurgeSupport(this);
	}

	/**
	 * Index maintenance of PostgreSQL itself; products built on it do not inherit
	 * it.
	 */
	@Override
	public dev.sqlapp.data.db.maintenance.index.IndexMaintenanceSupport createIndexMaintenanceSupport() {
		if (!PARTITION_MAINTENANCE_DIALECTS.contains(getClass())) {
			return null;
		}
		return new dev.sqlapp.data.db.dialect.postgres.maintenance.PostgresIndexMaintenanceSupport(getProductName());
	}

	/**
	 * Statistics maintenance of PostgreSQL itself; products built on it do not
	 * inherit it.
	 */
	@Override
	public dev.sqlapp.data.db.maintenance.statistics.StatisticsMaintenanceSupport createStatisticsMaintenanceSupport() {
		if (!PARTITION_MAINTENANCE_DIALECTS.contains(getClass())) {
			return null;
		}
		return new dev.sqlapp.data.db.dialect.postgres.maintenance.PostgresStatisticsMaintenanceSupport();
	}

	/**
	 * Health check of PostgreSQL itself; products built on it do not inherit it.
	 */
	@Override
	public dev.sqlapp.data.db.health.HealthCatalogReader createHealthCatalogReader() {
		if (!PARTITION_MAINTENANCE_DIALECTS.contains(getClass())) {
			return null;
		}
		return new dev.sqlapp.data.db.dialect.postgres.health.PostgresHealthCatalogReader();
	}

	/**
	 * Index usage report of PostgreSQL itself; products built on it do not inherit
	 * it.
	 */
	@Override
	public dev.sqlapp.data.db.indexusage.IndexUsageReader createIndexUsageReader() {
		if (!PARTITION_MAINTENANCE_DIALECTS.contains(getClass())) {
			return null;
		}
		return new dev.sqlapp.data.db.dialect.postgres.indexusage.PostgresIndexUsageReader();
	}

	/**
	 * PostgreSQL dialects where slow query reporting is enabled. Derived products
	 * do not inherit this support automatically.
	 */
	private static final java.util.Set<Class<?>> SLOW_QUERY_DIALECTS = java.util.Set.of(Postgres100.class,
			Postgres110.class, Postgres120.class, Postgres130.class, Postgres140.class, Postgres150.class,
			Postgres160.class, Postgres170.class, Postgres180.class, Postgres190.class);

	/**
	 * @return {@code true} when slow query reporting is supported by this product
	 *         and version. Products built on PostgreSQL enable it in their own
	 *         dialect once it is checked.
	 */
	protected boolean supportsSlowQueryReport() {
		return SLOW_QUERY_DIALECTS.contains(getClass());
	}

	@Override
	public dev.sqlapp.data.db.slowquery.SlowQueryReader createSlowQueryReader() {
		if (!supportsSlowQueryReport()) {
			return null;
		}
		return new dev.sqlapp.data.db.dialect.postgres.slowquery.PostgresSlowQueryReader(this);
	}
}
