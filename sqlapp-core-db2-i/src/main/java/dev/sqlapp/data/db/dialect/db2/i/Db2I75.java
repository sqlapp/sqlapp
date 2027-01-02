/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.db2.i;

import dev.sqlapp.data.db.dialect.db2.common.AbstractDb2HostDialect;
import dev.sqlapp.data.db.metadata.CatalogReader;
import dev.sqlapp.data.db.dialect.db2.i.metadata.Db2I75CatalogReader;

/**
 * Experimental Db2 for i 7.5 support. Basic table/key/index, view, sequence and
 * scalar round trips are verified on IBM i 7.5; advanced features remain
 * experimental. {@link Db2I74} and {@link Db2I76} share the same catalog resources.
 */
public class Db2I75 extends AbstractDb2HostDialect {
	private static final long serialVersionUID = 1L;

	public Db2I75() {
		super();
	}

	@Override
	protected void registerDataType() {
		super.registerDataType();
		// QSYS2.SYSCOLUMNS uses VARG for varying graphic columns.
		getDbDataTypes().getDbTypeStrict(dev.sqlapp.data.db.datatype.DataType.NVARCHAR)
				.addColumnTypeMatcher(createColumnTypeMatcher("VARG"));
		if (supportsNativeBoolean())
			getDbDataTypes().addBoolean();
	}

	/** Native BOOLEAN was introduced in IBM i 7.5. Called during construction. */
	protected boolean supportsNativeBoolean() {
		return true;
	}

	@Override
	public Platform getPlatform() {
		return Platform.IBM_I;
	}

	@Override
	public String getProductName() {
		return "Db2 for i";
	}

	@Override
	public String getSimpleName() {
		return "db2-i";
	}

	@Override
	public CatalogReader getCatalogReader() {
		return new Db2I75CatalogReader(this);
	}

	@Override
	public dev.sqlapp.data.db.sql.SqlFactoryRegistry createSqlFactoryRegistry() {
		var registry = super.createSqlFactoryRegistry();
		registry.registerSqlFactory(dev.sqlapp.data.schemas.Table.class, dev.sqlapp.data.db.sql.SqlType.LOCK,
				dev.sqlapp.data.db.dialect.db2.i.sql.Db2ILockTableFactory.class);
		registry.registerSqlFactory(dev.sqlapp.data.schemas.Table.class, dev.sqlapp.data.db.sql.SqlType.CREATE_TEMPORARY,
				dev.sqlapp.data.db.dialect.db2.i.sql.Db2ICreateTemporaryTableFactory.class);
		registry.registerSqlFactory(dev.sqlapp.data.schemas.Table.class, dev.sqlapp.data.db.sql.SqlType.TRUNCATE_TEMPORARY,
				dev.sqlapp.data.db.dialect.db2.i.sql.Db2ITruncateTemporaryTableFactory.class);
		registry.registerSqlFactory(dev.sqlapp.data.schemas.Table.class, dev.sqlapp.data.db.sql.SqlType.OPTIMIZE,
				dev.sqlapp.data.db.dialect.db2.i.sql.Db2IOptimizeTableFactory.class);
		return registry;
	}

	/**
	 * Session operations of row purge. See
	 * {@link dev.sqlapp.data.db.dialect.db2.i.purge.Db2IMaintenanceSessionSupport}.
	 */
	@Override
	public dev.sqlapp.data.db.maintenance.MaintenanceSessionSupport createMaintenanceSessionSupport() {
		return new dev.sqlapp.data.db.dialect.db2.i.purge.Db2IMaintenanceSessionSupport();
	}

	/**
	 * Row purge by {@code DELETE ... FETCH FIRST ? ROWS ONLY}. See
	 * {@link dev.sqlapp.data.db.dialect.db2.i.purge.Db2IRowPurgeSupport}.
	 */
	@Override
	public dev.sqlapp.data.db.maintenance.purge.RowPurgeSupport createRowPurgeSupport() {
		return new dev.sqlapp.data.db.dialect.db2.i.purge.Db2IRowPurgeSupport(this);
	}

	@Override
	protected long maxCharLength() {
		return 32766;
	}

	@Override
	protected long maxVarcharLength() {
		return 32740;
	}

	@Override
	protected long maxGraphicLength() {
		return 16383;
	}

	@Override
	protected long maxVargraphicLength() {
		return 16370;
	}

	@Override
	protected int maxDecimalPrecision() {
		return 63;
	}

	@Override
	public boolean supportsExplicitUpdateRule() {
		return true;
	}

	@Override
	public boolean supportsRuleOnUpdate(dev.sqlapp.data.schemas.CascadeRule rule) {
		return rule == dev.sqlapp.data.schemas.CascadeRule.None || rule == dev.sqlapp.data.schemas.CascadeRule.Restrict;
	}

	@Override
	public boolean supportsRuleOnDelete(dev.sqlapp.data.schemas.CascadeRule rule) {
		return super.supportsRuleOnDelete(rule) || rule == dev.sqlapp.data.schemas.CascadeRule.SetDefault;
	}
}
