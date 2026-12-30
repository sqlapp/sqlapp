/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-mariadb.
 */
package dev.sqlapp.data.db.dialect.mariadb;

import java.util.function.Supplier;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;

/**
 * MariaDB 10.5 dialect.
 */
public class Mariadb10_50 extends Mariadb10_35 {

	private static final long serialVersionUID = 1L;

	protected Mariadb10_50(final Supplier<Dialect> nextVersionDialectSupplier) {
		super(nextVersionDialectSupplier);
	}

	@Override
	public dev.sqlapp.data.db.maintenance.index.IndexMaintenanceSupport createIndexMaintenanceSupport() {
		return new dev.sqlapp.data.db.dialect.mariadb.maintenance.MariadbIndexMaintenanceSupport();
	}

	@Override
	public boolean supportsInsertReturningResultSet() {
		return true;
	}

	@Override
	public boolean supportsValues() {
		return true;
	}

	@Override
	public String handleInsertReturningSql(final Table table, final Column identityColumn, final String sql) {
		return sql + "\nRETURNING " + getObjectFullName(identityColumn.getName());
	}

	@Override
	public boolean supportsMergeReturningResultSet() {
		return true;
	}

	@Override
	public String handleMergeReturningSql(final Table table, final java.util.List<Column> returningColumns,
			final String targetTableAlias, final String sql) {
		return sql + "\nRETURNING " + formatReturningColumns(returningColumns, null);
	}

	@Override
	public dev.sqlapp.data.db.health.HealthCatalogReader createHealthCatalogReader() {
		return new dev.sqlapp.data.db.dialect.mariadb.health.MariadbHealthCatalogReader();
	}

	@Override
	public dev.sqlapp.data.db.indexusage.IndexUsageReader createIndexUsageReader() {
		return new dev.sqlapp.data.db.dialect.mariadb.indexusage.MariadbIndexUsageReader();
	}

	@Override
	public dev.sqlapp.data.db.slowquery.SlowQueryReader createSlowQueryReader() {
		return new dev.sqlapp.data.db.dialect.mariadb.slowquery.MariadbSlowQueryReader();
	}

	@Override
	public dev.sqlapp.data.db.maintenance.partition.PartitionDdlFactory createPartitionDdlFactory() {
		return new dev.sqlapp.data.db.dialect.mariadb.partition.MariadbPartitionDdlFactory(false);
	}

	@Override
	public dev.sqlapp.data.db.maintenance.partition.PartitionInspector createPartitionInspector() {
		return new dev.sqlapp.data.db.dialect.mariadb.partition.MariadbPartitionInspector(false);
	}

	@Override
	public dev.sqlapp.data.db.maintenance.partition.PartitionApplySupport createPartitionApplySupport() {
		return new dev.sqlapp.data.db.dialect.mariadb.partition.MariadbPartitionApplySupport(false);
	}

	/**
	 * The session operations of partition maintenance, with the same run lock, and
	 * {@code innodb_lock_wait_timeout} for the row locks of row purge.
	 */
	@Override
	public dev.sqlapp.data.db.maintenance.MaintenanceSessionSupport createMaintenanceSessionSupport() {
		return new dev.sqlapp.data.db.dialect.mariadb.purge.MariadbRowPurgeSessionSupport(false);
	}

	/**
	 * Row purge on MariaDB 10.5 and later. See
	 * {@link dev.sqlapp.data.db.dialect.mariadb.purge.MariadbRowPurgeSupport}.
	 */
	@Override
	public dev.sqlapp.data.db.maintenance.purge.RowPurgeSupport createRowPurgeSupport() {
		return new dev.sqlapp.data.db.dialect.mariadb.purge.MariadbRowPurgeSupport(this);
	}
}
