/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sybase;

import java.util.function.Supplier;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.sql.NativeUpsertStrategy;

/**
 * SAP ASE 15.7 and later (adds {@code MERGE}, and row purge).
 */
public class Sybase15_7 extends Sybase {
	private static final long serialVersionUID = 1L;

	protected Sybase15_7(final Supplier<Dialect> nextVersionDialectSupplier) {
		super(nextVersionDialectSupplier);
	}

	@Override
	public boolean supportsMerge() {
		return true;
	}

	@Override
	public NativeUpsertStrategy getNativeUpsertStrategy() {
		return NativeUpsertStrategy.MERGE_STATEMENT;
	}

	/**
	 * The run lock is kept in this JVM, as ASE has no named application lock.
	 */
	@Override
	public dev.sqlapp.data.db.maintenance.MaintenanceSessionSupport createMaintenanceSessionSupport() {
		return new dev.sqlapp.data.db.dialect.sybase.purge.SybaseMaintenanceSessionSupport();
	}

	/**
	 * Batches limited by {@code set rowcount}; see
	 * {@link dev.sqlapp.data.db.dialect.sybase.purge.SybaseRowPurgeSupport}.
	 */
	@Override
	public dev.sqlapp.data.db.maintenance.purge.RowPurgeSupport createRowPurgeSupport() {
		return new dev.sqlapp.data.db.dialect.sybase.purge.SybaseRowPurgeSupport(this);
	}

	/** Slow query report from the statement cache. */
	@Override
	public dev.sqlapp.data.db.slowquery.SlowQueryReader createSlowQueryReader() {
		return new dev.sqlapp.data.db.dialect.sybase.slowquery.SybaseSlowQueryReader();
	}

	/** Index maintenance with {@code REORG REBUILD}. */
	@Override
	public dev.sqlapp.data.db.maintenance.index.IndexMaintenanceSupport createIndexMaintenanceSupport() {
		return new dev.sqlapp.data.db.dialect.sybase.maintenance.SybaseIndexMaintenanceSupport();
	}
}
