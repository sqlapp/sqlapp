/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.db2.zos;

import dev.sqlapp.data.db.dialect.db2.common.AbstractDb2HostDialect;
import dev.sqlapp.data.db.metadata.CatalogReader;
import dev.sqlapp.data.db.dialect.db2.zos.metadata.Db2Zos13CatalogReader;

/**
 * Experimental Db2 for z/OS 13.0 basic table/key support; not verified against
 * a server.
 */
public class Db2Zos13 extends AbstractDb2HostDialect {
	private static final long serialVersionUID = 1L;

	public Db2Zos13() {
		super();
	}

	@Override
	public Platform getPlatform() {
		return Platform.ZOS;
	}

	@Override
	public String getProductName() {
		return "Db2 for z/OS";
	}

	@Override
	public String getSimpleName() {
		return "db2-zos";
	}

	/**
	 * The shared host factories, and table statistics through the RUNSTATS utility.
	 * See {@link dev.sqlapp.data.db.dialect.db2.zos.sql.Db2ZosAnalyzeTableFactory}.
	 */
	@Override
	public dev.sqlapp.data.db.sql.SqlFactoryRegistry createSqlFactoryRegistry() {
		var registry = super.createSqlFactoryRegistry();
		registry.registerSqlFactory(dev.sqlapp.data.schemas.Table.class, dev.sqlapp.data.db.sql.SqlType.ANALYZE,
				dev.sqlapp.data.db.dialect.db2.zos.sql.Db2ZosAnalyzeTableFactory.class);
		return registry;
	}

	@Override
	public CatalogReader getCatalogReader() {
		return new Db2Zos13CatalogReader(this);
	}

	/**
	 * Session operations of row purge, with {@code CURRENT LOCK TIMEOUT} on Db2 13.
	 * See {@link dev.sqlapp.data.db.dialect.db2.zos.purge.Db2ZosMaintenanceSessionSupport}.
	 */
	@Override
	public dev.sqlapp.data.db.maintenance.MaintenanceSessionSupport createMaintenanceSessionSupport() {
		return new dev.sqlapp.data.db.dialect.db2.zos.purge.Db2ZosMaintenanceSessionSupport(true);
	}

	/**
	 * Row purge by {@code DELETE ... FETCH FIRST ? ROWS ONLY}. See
	 * {@link dev.sqlapp.data.db.dialect.db2.zos.purge.Db2ZosRowPurgeSupport}.
	 */
	@Override
	public dev.sqlapp.data.db.maintenance.purge.RowPurgeSupport createRowPurgeSupport() {
		return new dev.sqlapp.data.db.dialect.db2.zos.purge.Db2ZosRowPurgeSupport(this);
	}
}
