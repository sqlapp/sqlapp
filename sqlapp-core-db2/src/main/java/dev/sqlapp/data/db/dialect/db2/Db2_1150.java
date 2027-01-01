/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-db2.
 */
package dev.sqlapp.data.db.dialect.db2;

import java.util.function.Supplier;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.db2.partition.Db2PartitionApplySupport;
import dev.sqlapp.data.db.dialect.db2.partition.Db2PartitionDdlFactory;
import dev.sqlapp.data.db.dialect.db2.partition.Db2PartitionInspector;
import dev.sqlapp.data.db.maintenance.partition.PartitionApplySupport;
import dev.sqlapp.data.db.maintenance.partition.PartitionDdlFactory;
import dev.sqlapp.data.db.maintenance.partition.PartitionInspector;

/**
 * Db2 LUW 11.5 dialect.
 */
public class Db2_1150 extends Db2_1110 {

	private static final long serialVersionUID = 1L;

	public Db2_1150(Supplier<Dialect> nextVersionDialectSupplier) {
		super(nextVersionDialectSupplier);
	}

	@Override
	public PartitionInspector createPartitionInspector() {
		return new Db2PartitionInspector();
	}

	@Override
	public PartitionDdlFactory createPartitionDdlFactory() {
		return new Db2PartitionDdlFactory(this);
	}

	@Override
	public PartitionApplySupport createPartitionApplySupport() {
		return new Db2PartitionApplySupport();
	}

	/**
	 * Row purge on Db2 LUW 11.5 and later, with the run lock of partition
	 * maintenance. See
	 * {@link dev.sqlapp.data.db.dialect.db2.purge.Db2RowPurgeSupport}.
	 */
	@Override
	public dev.sqlapp.data.db.maintenance.purge.RowPurgeSupport createRowPurgeSupport() {
		return new dev.sqlapp.data.db.dialect.db2.purge.Db2RowPurgeSupport(this);
	}

	/** Index maintenance with {@code REORG INDEXES} and the numbers of {@code REORGCHK}. */
	@Override
	public dev.sqlapp.data.db.maintenance.index.IndexMaintenanceSupport createIndexMaintenanceSupport() {
		return new dev.sqlapp.data.db.dialect.db2.maintenance.Db2IndexMaintenanceSupport();
	}

	/** Statistics maintenance with {@code RUNSTATS} and the counters of {@code MON_GET_TABLE}. */
	@Override
	public dev.sqlapp.data.db.maintenance.statistics.StatisticsMaintenanceSupport createStatisticsMaintenanceSupport() {
		return new dev.sqlapp.data.db.dialect.db2.maintenance.Db2StatisticsMaintenanceSupport();
	}

	/** Slow query report from the package cache. */
	@Override
	public dev.sqlapp.data.db.slowquery.SlowQueryReader createSlowQueryReader() {
		return new dev.sqlapp.data.db.dialect.db2.slowquery.Db2SlowQueryReader();
	}
}
