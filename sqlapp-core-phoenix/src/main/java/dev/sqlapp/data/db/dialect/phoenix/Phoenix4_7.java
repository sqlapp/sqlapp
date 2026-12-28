/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.phoenix;

import java.util.function.Supplier;
import dev.sqlapp.data.db.dialect.Dialect;

/** Apache Phoenix 4.7 introduces per-table metadata cache frequency. */
public class Phoenix4_7 extends Phoenix4_3 {
	private static final long serialVersionUID = 1L;

	protected Phoenix4_7(Supplier<Dialect> next) {
		super(next);
	}

	@Override
	public boolean supportsUpdateCacheFrequency() {
		return true;
	}

	@Override
	public boolean supportsTransactionalTables() {
		return true;
	}

	/**
	 * Session operations of row purge. See
	 * {@link dev.sqlapp.data.db.dialect.phoenix.purge.PhoenixMaintenanceSessionSupport}.
	 */
	@Override
	public dev.sqlapp.data.db.maintenance.MaintenanceSessionSupport createMaintenanceSessionSupport() {
		return new dev.sqlapp.data.db.dialect.phoenix.purge.PhoenixMaintenanceSessionSupport();
	}

	/**
	 * Row purge by {@code DELETE ... LIMIT ?}, from 4.7, which has transactional
	 * tables. See {@link dev.sqlapp.data.db.dialect.phoenix.purge.PhoenixRowPurgeSupport}.
	 */
	@Override
	public dev.sqlapp.data.db.maintenance.purge.RowPurgeSupport createRowPurgeSupport() {
		return new dev.sqlapp.data.db.dialect.phoenix.purge.PhoenixRowPurgeSupport(this);
	}
}
