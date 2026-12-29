/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.yugabyte;

import java.util.List;

import dev.sqlapp.data.db.dialect.postgres.Postgres150;
import dev.sqlapp.data.db.dialect.postgres.metadata.Postgres150CatalogReader;
import dev.sqlapp.data.db.dialect.postgres.metadata.Postgres150SchemaReader;
import dev.sqlapp.data.db.dialect.yugabyte.metadata.YugabyteSequenceReader;
import dev.sqlapp.data.db.metadata.CatalogReader;
import dev.sqlapp.data.db.metadata.SchemaReader;
import dev.sqlapp.data.db.metadata.SequenceReader;

import dev.sqlapp.data.db.dialect.postgres.sql.Postgres150SqlFactoryRegistry;
import dev.sqlapp.data.db.dialect.yugabyte.sql.YugabyteMergeFactory;
import dev.sqlapp.data.db.sql.NativeUpsertStrategy;
import dev.sqlapp.data.db.sql.SqlFactoryRegistry;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;

/**
 * YSQL compatibility baseline for PostgreSQL 15. Placement metadata is
 * preserved through specifics.
 */
public class Yugabyte15 extends Postgres150 {
	private static final long serialVersionUID = 1L;

	public Yugabyte15() {
		super(() -> null);
	}

	@Override
	public String getProductName() {
		return "YugabyteDB";
	}

	@Override
	public String getSimpleName() {
		return "yugabyte";
	}

	@Override
	public SqlFactoryRegistry createSqlFactoryRegistry() {
		return new Postgres150SqlFactoryRegistry(this) {
			@Override
			protected void initializeAllSqls() {
				super.initializeAllSqls();
				registerSqlFactory(Table.class, SqlType.CREATE,
						dev.sqlapp.data.db.dialect.yugabyte.sql.YugabyteCreateTableFactory.class);
				registerSqlFactory(dev.sqlapp.data.schemas.TableSpace.class, SqlType.CREATE,
						dev.sqlapp.data.db.dialect.yugabyte.sql.YugabyteCreateTableSpaceFactory.class);
				registerSqlFactory(dev.sqlapp.data.schemas.UniqueConstraint.class, SqlType.CREATE,
						dev.sqlapp.data.db.dialect.yugabyte.sql.Yugabyte15CreateUniqueConstraintFactory.class);
				registerSqlFactory(dev.sqlapp.data.schemas.Index.class, SqlType.CREATE,
						dev.sqlapp.data.db.dialect.yugabyte.sql.Yugabyte15CreateIndexFactory.class);
				// YSQL PG15 does not implement SQL MERGE; retain INSERT ON CONFLICT.
				registerSqlFactory(Table.class, SqlType.MERGE, YugabyteMergeFactory.class);
			}
		};
	}

	/**
	 * Partition maintenance is enabled on YSQL 15 on condition: an apply checks
	 * that DDL runs in the transaction of the apply and changes nothing otherwise.
	 * A concurrent detach is not offered.
	 */
	@Override
	protected boolean supportsPartitionMaintenance() {
		return true;
	}

	@Override
	public dev.sqlapp.data.db.maintenance.partition.PartitionDdlFactory createPartitionDdlFactory() {
		return new dev.sqlapp.data.db.dialect.yugabyte.partition.YugabytePartitionDdlFactory(this);
	}

	@Override
	public dev.sqlapp.data.db.maintenance.partition.PartitionApplySupport createPartitionApplySupport() {
		return new dev.sqlapp.data.db.dialect.yugabyte.partition.YugabytePartitionApplySupport();
	}

	@Override
	public CatalogReader getCatalogReader() {
		return new Postgres150CatalogReader(this) {
			@Override
			protected dev.sqlapp.data.db.metadata.TableSpaceReader newTableSpaceReader() {
				return new dev.sqlapp.data.db.dialect.yugabyte.metadata.YugabyteTableSpaceReader(getDialect());
			}

			@Override
			protected SchemaReader newSchemaReader() {
				return new Postgres150SchemaReader(getDialect()) {
					@Override
					protected dev.sqlapp.data.db.metadata.TableReader newTableReader() {
						return new dev.sqlapp.data.db.dialect.yugabyte.metadata.Yugabyte15TableReader(getDialect());
					}

					@Override
					protected SequenceReader newSequenceReader() {
						return new YugabyteSequenceReader(getDialect());
					}
				};
			}
		};
	}

	/** YugabyteMergeFactory generates INSERT ... ON CONFLICT ON CONSTRAINT. */
	@Override
	public NativeUpsertStrategy getNativeUpsertStrategy() {
		return NativeUpsertStrategy.INSERT_ON_CONFLICT;
	}

	@Override
	public boolean supportsMergeReturningResultSet() {
		return true;
	}

	@Override
	public List<dev.sqlapp.jdbc.sql.node.SqlNode> createMergeReturningSqlNodes(
			final SqlFactoryRegistry registry, final Table table) {
		return registry.createSqlNodes(table, SqlType.MERGE);
	}

	@Override
	public String handleMergeReturningSql(final Table table, final List<Column> returningColumns,
			final String targetTableAlias, final String sql) {
		return sql + "\nRETURNING " + formatReturningColumns(returningColumns, null);
	}

	/**
	 * The session operations of partition maintenance, with the same run lock,
	 * without its check for DDL in the transaction, which row purge does not run.
	 */
	@Override
	public dev.sqlapp.data.db.maintenance.MaintenanceSessionSupport createMaintenanceSessionSupport() {
		return new dev.sqlapp.data.db.dialect.yugabyte.purge.YugabyteMaintenanceSessionSupport();
	}

	/**
	 * Row purge by a unique key, because YSQL has no {@code ctid}. See
	 * {@link dev.sqlapp.data.db.dialect.yugabyte.purge.YugabyteRowPurgeSupport}.
	 */
	@Override
	public dev.sqlapp.data.db.maintenance.purge.RowPurgeSupport createRowPurgeSupport() {
		return new dev.sqlapp.data.db.dialect.yugabyte.purge.YugabyteRowPurgeSupport(this);
	}

	@Override
	public boolean supportsTableRename() {
		return false;
	}
}
