/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.yugabyte;

import dev.sqlapp.data.db.dialect.postgres.Postgres110;
import dev.sqlapp.data.db.dialect.postgres.metadata.Postgres110CatalogReader;
import dev.sqlapp.data.db.dialect.postgres.metadata.Postgres110SchemaReader;
import dev.sqlapp.data.db.dialect.yugabyte.metadata.YugabyteSequenceReader;
import dev.sqlapp.data.db.metadata.CatalogReader;
import dev.sqlapp.data.db.metadata.SchemaReader;
import dev.sqlapp.data.db.metadata.SequenceReader;

import dev.sqlapp.data.db.sql.SqlFactoryRegistry;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.db.dialect.postgres.sql.Postgres110SqlFactoryRegistry;
import dev.sqlapp.data.db.dialect.yugabyte.sql.YugabyteMergeFactory;

/**
 * YSQL compatibility baseline for PostgreSQL 11. Placement metadata is
 * preserved through specifics.
 */
public class Yugabyte11 extends Postgres110 {
	private static final long serialVersionUID = 1L;

	public Yugabyte11() {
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
		return new Postgres110SqlFactoryRegistry(this) {
			@Override
			protected void initializeAllSqls() {
				super.initializeAllSqls();
				registerSqlFactory(Table.class, SqlType.CREATE,
						dev.sqlapp.data.db.dialect.yugabyte.sql.YugabyteCreateTableFactory.class);
				registerSqlFactory(dev.sqlapp.data.schemas.TableSpace.class, SqlType.CREATE,
						dev.sqlapp.data.db.dialect.yugabyte.sql.YugabyteCreateTableSpaceFactory.class);
				registerSqlFactory(dev.sqlapp.data.schemas.UniqueConstraint.class, SqlType.CREATE,
						dev.sqlapp.data.db.dialect.yugabyte.sql.Yugabyte11CreateUniqueConstraintFactory.class);
				registerSqlFactory(dev.sqlapp.data.schemas.Index.class, SqlType.CREATE,
						dev.sqlapp.data.db.dialect.yugabyte.sql.Yugabyte11CreateIndexFactory.class);
				registerSqlFactory(dev.sqlapp.data.schemas.Function.class, SqlType.ALTER,
						dev.sqlapp.data.db.dialect.yugabyte.sql.Yugabyte11AlterFunctionFactory.class);
				registerSqlFactory(Table.class, SqlType.MERGE, YugabyteMergeFactory.class);
			}
		};
	}

	@Override
	public CatalogReader getCatalogReader() {
		return new Postgres110CatalogReader(this) {
			@Override
			protected dev.sqlapp.data.db.metadata.TableSpaceReader newTableSpaceReader() {
				return new dev.sqlapp.data.db.dialect.yugabyte.metadata.YugabyteTableSpaceReader(getDialect());
			}

			@Override
			protected SchemaReader newSchemaReader() {
				return new Postgres110SchemaReader(getDialect()) {
					@Override
					protected dev.sqlapp.data.db.metadata.TableReader newTableReader() {
						return new dev.sqlapp.data.db.dialect.yugabyte.metadata.Yugabyte11TableReader(getDialect());
					}

					@Override
					protected SequenceReader newSequenceReader() {
						return new YugabyteSequenceReader(getDialect());
					}
				};
			}
		};
	}

	/**
	 * Row purge is supported on YSQL 15 ({@link Yugabyte15}) only: on YSQL 11 it
	 * is not verified, and partition maintenance, whose run lock it shares, is off.
	 */
	@Override
	public dev.sqlapp.data.db.maintenance.purge.RowPurgeSupport createRowPurgeSupport() {
		return null;
	}

	@Override
	public boolean supportsTableRename() {
		return false;
	}
}
