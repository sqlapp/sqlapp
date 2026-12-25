/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.tidb;

import java.util.Objects;

import dev.sqlapp.data.db.dialect.defaultvalue.DefaultExpressionSupport;
import dev.sqlapp.data.db.dialect.mysql.MySql801;
import dev.sqlapp.data.db.dialect.mysql.MySqlDefaultExpressionSupport;
import dev.sqlapp.data.db.dialect.mysql.MySqlIndexRestrictions;
import dev.sqlapp.data.db.dialect.mysql.MySqlModernIndexSupport;
import dev.sqlapp.data.db.dialect.mysql.MySqlTinyInt1Mapping;
import dev.sqlapp.data.db.dialect.mysql.util.MySql565SqlBuilder;
import dev.sqlapp.data.db.dialect.tidb.metadata.TiDbCatalogReader;
import dev.sqlapp.data.db.dialect.tidb.sql.TiDbSqlFactoryRegistry;
import dev.sqlapp.data.db.dialect.tidb.util.TiDbSqlBuilder;
import dev.sqlapp.data.db.metadata.CatalogReader;
import dev.sqlapp.data.db.maintenance.partition.PartitionApplySupport;
import dev.sqlapp.data.db.maintenance.partition.PartitionDdlFactory;
import dev.sqlapp.data.db.maintenance.partition.PartitionInspector;
import dev.sqlapp.data.db.sql.SqlFactoryRegistry;
import dev.sqlapp.data.schemas.Index;
import dev.sqlapp.data.schemas.IndexType;
import dev.sqlapp.data.schemas.Order;
import dev.sqlapp.data.schemas.ReferenceColumn;
import dev.sqlapp.data.schemas.Table;

/**
 * TiDB 7.5 LTS and later 7.x and 8.x releases.
 * <p>
 * TiDB reports MySQL 8.0.11 and accepts the MySQL 8.0 syntax of
 * {@link MySql801}: CHECK constraints, invisible and functional index key
 * parts, roles and expression defaults (TiDB restricts the functions both may
 * use and rejects other ones). It does not accept {@code INSERT ... AS alias},
 * so the MySQL 8.0.19 row alias is not used.
 * <p>
 * TiDB has no stored functions, procedures, triggers or events, no INVISIBLE
 * columns and no spatial types; generating any of them fails. It accepts and
 * then ignores FULLTEXT, HASH and descending index definitions, so those fail
 * generation too, instead of producing a different index. Sequences use the
 * TiDB {@code CREATE SEQUENCE} syntax. Partition maintenance and row purge are
 * disabled: they rely on {@code INFORMATION_SCHEMA.INNODB_TABLES} and
 * {@code sql_log_bin}, which TiDB does not have.
 */
public class TiDb75 extends MySql801 implements TiDB, MySqlModernIndexSupport, MySqlIndexRestrictions {
	private static final long serialVersionUID = 1L;

	/** Creates the TiDB dialect. */
	public TiDb75() {
		this(MySqlTinyInt1Mapping.BOOLEAN);
	}

	/**
	 * Creates the TiDB dialect with the requested TINYINT(1) mapping.
	 *
	 * @param mapping TINYINT(1) mapping
	 */
	public TiDb75(final MySqlTinyInt1Mapping mapping) {
		super(() -> null);
		if (Objects.requireNonNull(mapping, "mapping") == MySqlTinyInt1Mapping.NUMERIC)
			useNumericTinyInt1Mapping();
	}

	@Override
	public String getProductName() {
		return "TiDB";
	}

	@Override
	public String getSimpleName() {
		return "tidb";
	}

	@Override
	public boolean supportsSequence() {
		return true;
	}

	@Override
	public String getSequenceNextValString(final String sequenceName) {
		return "NEXT VALUE FOR " + sequenceName;
	}

	/** TiDB accepts parenthesized expression defaults, like MySQL 8.0.13. */
	@Override
	public DefaultExpressionSupport getDefaultExpressionSupport() {
		return new MySqlDefaultExpressionSupport(this) {
			@Override
			protected boolean supportsExpressionDefaults() {
				return true;
			}
		};
	}

	@Override
	public MySql565SqlBuilder createSqlBuilder() {
		return new TiDbSqlBuilder(this);
	}

	@Override
	public SqlFactoryRegistry createSqlFactoryRegistry() {
		return new TiDbSqlFactoryRegistry(this);
	}

	@Override
	public CatalogReader getCatalogReader() {
		return new TiDbCatalogReader(this);
	}

	/**
	 * TiDB indexes are B-trees: TiDB accepts {@code USING HASH} and ignores it, so
	 * other index types from another product are dropped and FULLTEXT, SPATIAL and
	 * HASH fail generation.
	 */
	@Override
	public boolean keepsIndexType(final Table table, final Index index, final IndexType indexType) {
		return switch (indexType) {
		case BTree, FullText, Spatial, RTree -> true;
		default -> false;
		};
	}

	@Override
	public void validateIndex(final Index index, final Table table, final boolean primary, final boolean constraint) {
		final IndexType type = index.getIndexType();
		if (type == IndexType.FullText || type == IndexType.Spatial || type == IndexType.RTree
				|| type == IndexType.Hash) {
			throw new IllegalArgumentException("TiDB would ignore the " + type
					+ " index type and create a B-tree index; remove the type or the index: " + index.getName());
		}
		for (final ReferenceColumn column : index.getColumns()) {
			if (column.getOrder() == Order.Desc) {
				throw new IllegalArgumentException("TiDB would ignore DESC and create an ascending key part "
						+ column.getName() + "; remove DESC from index " + index.getName());
			}
		}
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

	/**
	 * Maintenance sessions are not verified on TiDB; MySQL behavior is not assumed.
	 */
	@Override
	public dev.sqlapp.data.db.maintenance.MaintenanceSessionSupport createMaintenanceSessionSupport() {
		return null;
	}

	/** Row purge is not verified on TiDB; MySQL behavior is not assumed. */
	@Override
	public dev.sqlapp.data.db.maintenance.purge.RowPurgeSupport createRowPurgeSupport() {
		return null;
	}
}
