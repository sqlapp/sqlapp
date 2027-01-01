/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-oracle.
 */
package dev.sqlapp.data.db.dialect.oracle;

import java.util.function.Supplier;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.oracle.partition.OraclePartitionApplySupport;
import dev.sqlapp.data.db.dialect.oracle.partition.OraclePartitionDdlFactory;
import dev.sqlapp.data.db.dialect.oracle.partition.OraclePartitionInspector;
import dev.sqlapp.data.db.dialect.oracle.sql.Oracle18cSqlFactoryRegistry;
import dev.sqlapp.data.db.maintenance.partition.PartitionApplySupport;
import dev.sqlapp.data.db.maintenance.partition.PartitionDdlFactory;
import dev.sqlapp.data.db.maintenance.partition.PartitionInspector;
import dev.sqlapp.data.db.sql.SqlFactoryRegistry;

/**
 * Oracle Database 18c dialect.
 */
public class Oracle18c extends Oracle12c {

	private static final long serialVersionUID = 1L;

	protected Oracle18c(final Supplier<Dialect> nextVersionDialectSupplier) {
		super(nextVersionDialectSupplier);
	}

	protected Oracle18c(final Supplier<Dialect> nextVersionDialectSupplier, final OracleMaxStringSize maxStringSize) {
		super(nextVersionDialectSupplier, maxStringSize);
	}

	@Override
	public SqlFactoryRegistry createSqlFactoryRegistry() {
		return new Oracle18cSqlFactoryRegistry(this);
	}

	@Override
	public PartitionInspector createPartitionInspector() {
		return new OraclePartitionInspector();
	}

	@Override
	public PartitionDdlFactory createPartitionDdlFactory() {
		return new OraclePartitionDdlFactory(this);
	}

	@Override
	public PartitionApplySupport createPartitionApplySupport() {
		return new OraclePartitionApplySupport();
	}

	/**
	 * Row purge on Oracle 12.2 (18c dialect) and later, with the run lock of
	 * partition maintenance. See
	 * {@link dev.sqlapp.data.db.dialect.oracle.purge.OracleRowPurgeSupport}.
	 */
	@Override
	public dev.sqlapp.data.db.maintenance.purge.RowPurgeSupport createRowPurgeSupport() {
		return new dev.sqlapp.data.db.dialect.oracle.purge.OracleRowPurgeSupport(this);
	}

	/** Statistics maintenance with {@code DBMS_STATS}. */
	@Override
	public dev.sqlapp.data.db.maintenance.statistics.StatisticsMaintenanceSupport createStatisticsMaintenanceSupport() {
		return new dev.sqlapp.data.db.dialect.oracle.maintenance.OracleStatisticsMaintenanceSupport();
	}

	/** Index maintenance with {@code COALESCE} and {@code REBUILD ONLINE}. */
	@Override
	public dev.sqlapp.data.db.maintenance.index.IndexMaintenanceSupport createIndexMaintenanceSupport() {
		return new dev.sqlapp.data.db.dialect.oracle.maintenance.OracleIndexMaintenanceSupport();
	}
}
