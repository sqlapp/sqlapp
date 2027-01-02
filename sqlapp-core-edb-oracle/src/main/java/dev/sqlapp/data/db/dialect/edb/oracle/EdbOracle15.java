/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.edb.oracle;

import dev.sqlapp.data.db.dialect.postgres.Postgres150;

/** EDB Postgres Advanced Server 15; PostgreSQL-compatible baseline. */
public class EdbOracle15 extends Postgres150 implements EdbOracle {
	private static final long serialVersionUID = 1L;

	public EdbOracle15() {
		super(() -> null);
	}

	@Override
	public String getProductName() {
		return "EDB Postgres Advanced Server";
	}

	@Override
	public String getSimpleName() {
		return "edb-oracle";
	}

	@Override
	protected void registerDataType() {
		super.registerDataType();
		EdbOracleTypes.register(this);
	}

	@Override
	public dev.sqlapp.data.db.metadata.CatalogReader getCatalogReader() {
		return new dev.sqlapp.data.db.dialect.edb.oracle.metadata.EdbOracle15CatalogReader(this);
	}

	@Override
	public dev.sqlapp.data.db.sql.SqlFactoryRegistry createSqlFactoryRegistry() {
		var registry = super.createSqlFactoryRegistry();
		registry.registerSqlFactory(dev.sqlapp.data.schemas.Package.class, dev.sqlapp.data.db.sql.SqlType.CREATE,
				dev.sqlapp.data.db.dialect.edb.oracle.sql.EdbOracleCreatePackageFactory.class);
		registry.registerSqlFactory(dev.sqlapp.data.schemas.PackageBody.class, dev.sqlapp.data.db.sql.SqlType.CREATE,
				dev.sqlapp.data.db.dialect.edb.oracle.sql.EdbOracleCreatePackageBodyFactory.class);
		registry.registerSqlFactory(dev.sqlapp.data.schemas.Package.class, dev.sqlapp.data.db.sql.SqlType.DROP,
				dev.sqlapp.data.db.dialect.edb.oracle.sql.EdbOracleDropPackageFactory.class);
		registry.registerSqlFactory(dev.sqlapp.data.schemas.PackageBody.class, dev.sqlapp.data.db.sql.SqlType.DROP,
				dev.sqlapp.data.db.dialect.edb.oracle.sql.EdbOracleDropPackageBodyFactory.class);
		registry.registerSqlFactory(dev.sqlapp.data.schemas.Synonym.class, dev.sqlapp.data.db.sql.SqlType.CREATE,
				dev.sqlapp.data.db.dialect.edb.oracle.sql.EdbOracleCreateSynonymFactory.class);
		registry.registerSqlFactory(dev.sqlapp.data.schemas.Synonym.class, dev.sqlapp.data.db.sql.SqlType.DROP,
				dev.sqlapp.data.db.dialect.edb.oracle.sql.EdbOracleDropSynonymFactory.class);
		registry.registerSqlFactory(dev.sqlapp.data.schemas.PublicSynonym.class, dev.sqlapp.data.db.sql.SqlType.CREATE,
				dev.sqlapp.data.db.dialect.edb.oracle.sql.EdbOracleCreatePublicSynonymFactory.class);
		registry.registerSqlFactory(dev.sqlapp.data.schemas.PublicSynonym.class, dev.sqlapp.data.db.sql.SqlType.DROP,
				dev.sqlapp.data.db.dialect.edb.oracle.sql.EdbOracleDropPublicSynonymFactory.class);
		registry.registerSqlFactory(dev.sqlapp.data.schemas.DbLink.class, dev.sqlapp.data.db.sql.SqlType.CREATE,
				dev.sqlapp.data.db.dialect.edb.oracle.sql.EdbOracleCreateDbLinkFactory.class);
		registry.registerSqlFactory(dev.sqlapp.data.schemas.DbLink.class, dev.sqlapp.data.db.sql.SqlType.DROP,
				dev.sqlapp.data.db.dialect.edb.oracle.sql.EdbOracleDropDbLinkFactory.class);
		registry.registerSqlFactory(dev.sqlapp.data.schemas.PublicDbLink.class, dev.sqlapp.data.db.sql.SqlType.CREATE,
				dev.sqlapp.data.db.dialect.edb.oracle.sql.EdbOracleCreatePublicDbLinkFactory.class);
		registry.registerSqlFactory(dev.sqlapp.data.schemas.PublicDbLink.class, dev.sqlapp.data.db.sql.SqlType.DROP,
				dev.sqlapp.data.db.dialect.edb.oracle.sql.EdbOracleDropPublicDbLinkFactory.class);
		return registry;
	}

	/**
	 * Experimental partition maintenance support reusing PostgreSQL 15 native
	 * declarative partitioning behavior. Real EPAS execution and EDB partition
	 * extensions remain unverified.
	 */
	@Override
	protected boolean supportsPartitionMaintenance() {
		return true;
	}

	/**
	 * Statistics maintenance with {@code ANALYZE}. Verified on EPAS 15.13.0.
	 */
	@Override
	public dev.sqlapp.data.db.maintenance.statistics.StatisticsMaintenanceSupport createStatisticsMaintenanceSupport() {
		return new dev.sqlapp.data.db.dialect.postgres.maintenance.PostgresStatisticsMaintenanceSupport("sys");
	}

	/**
	 * Index maintenance with {@code pgstattuple}. Verified on EPAS 15.13.0.
	 */
	@Override
	public dev.sqlapp.data.db.maintenance.index.IndexMaintenanceSupport createIndexMaintenanceSupport() {
		return new dev.sqlapp.data.db.dialect.edb.oracle.maintenance.EdbOracleIndexMaintenanceSupport(getProductName());
	}

	/**
	 * Slow query reporting with {@code pg_stat_statements}. Verified on EPAS
	 * 15.13.0.
	 */
	@Override
	protected boolean supportsSlowQueryReport() {
		return true;
	}

}
