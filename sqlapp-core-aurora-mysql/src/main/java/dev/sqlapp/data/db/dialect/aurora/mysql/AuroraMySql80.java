/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.aurora.mysql;

import dev.sqlapp.data.db.dialect.mysql.MySql8019;
import dev.sqlapp.data.db.dialect.mysql.MySqlTinyInt1Mapping;
import dev.sqlapp.data.db.maintenance.partition.PartitionApplySupport;
import dev.sqlapp.data.db.maintenance.partition.PartitionDdlFactory;
import dev.sqlapp.data.db.maintenance.partition.PartitionInspector;

/** Experimental Aurora MySQL 3.x / MySQL 8.0 baseline. */
public class AuroraMySql80 extends MySql8019 implements AuroraMySQL {
	private static final long serialVersionUID = 1L;

	/** Creates the experimental MySQL compatibility baseline. */
	public AuroraMySql80() {
		this(MySqlTinyInt1Mapping.BOOLEAN);
	}

	/** Creates an isolated compatibility baseline with the requested mapping. */
	public AuroraMySql80(final MySqlTinyInt1Mapping mapping) {
		super(() -> null);
		if (java.util.Objects.requireNonNull(mapping, "mapping") == MySqlTinyInt1Mapping.NUMERIC)
			useNumericTinyInt1Mapping();
	}

	@Override
	public String getProductName() {
		return "Aurora MySQL";
	}

	@Override
	public String getSimpleName() {
		return "aurora-mysql";
	}

	@Override
	public PartitionDdlFactory createPartitionDdlFactory() {
		return null;
	}

	@Override
	public PartitionInspector createPartitionInspector() {
		return null;
	}

	@Override
	public PartitionApplySupport createPartitionApplySupport() {
		return null;
	}

	/** Maintenance is not verified on Aurora MySQL, as for partitions. */
	@Override
	public dev.sqlapp.data.db.maintenance.MaintenanceSessionSupport createMaintenanceSessionSupport() {
		return null;
	}

	/** Row purge is not verified on Aurora MySQL; MySQL behavior is not assumed. */
	@Override
	public dev.sqlapp.data.db.maintenance.purge.RowPurgeSupport createRowPurgeSupport() {
		return null;
	}
}
