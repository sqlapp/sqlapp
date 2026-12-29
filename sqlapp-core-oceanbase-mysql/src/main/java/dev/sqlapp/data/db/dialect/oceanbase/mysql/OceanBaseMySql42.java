/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.oceanbase.mysql;

import java.util.Objects;

import dev.sqlapp.data.db.dialect.mysql.MySql8019;
import dev.sqlapp.data.db.dialect.mysql.MySqlModernIndexSupport;
import dev.sqlapp.data.db.dialect.mysql.MySqlTinyInt1Mapping;
import dev.sqlapp.data.db.dialect.mysql.util.MySql565SqlBuilder;
import dev.sqlapp.data.db.dialect.mysql.util.MySqlSqlBuilder;
import dev.sqlapp.data.db.dialect.oceanbase.mysql.metadata.OceanBaseMySqlCatalogReader;
import dev.sqlapp.data.db.dialect.oceanbase.mysql.partition.OceanBaseMySqlPartitionApplySupport;
import dev.sqlapp.data.db.dialect.oceanbase.mysql.partition.OceanBaseMySqlPartitionDdlFactory;
import dev.sqlapp.data.db.dialect.oceanbase.mysql.partition.OceanBaseMySqlPartitionInspector;
import dev.sqlapp.data.db.dialect.oceanbase.mysql.purge.OceanBaseMySqlRowPurgeSupport;
import dev.sqlapp.data.db.dialect.oceanbase.mysql.slowquery.OceanBaseMySqlSlowQueryReader;
import dev.sqlapp.data.db.dialect.oceanbase.mysql.sql.OceanBaseMySqlSqlFactoryRegistry;
import dev.sqlapp.data.db.metadata.CatalogReader;
import dev.sqlapp.data.db.maintenance.MaintenanceSessionSupport;
import dev.sqlapp.data.db.maintenance.partition.PartitionApplySupport;
import dev.sqlapp.data.db.maintenance.partition.PartitionDdlFactory;
import dev.sqlapp.data.db.maintenance.partition.PartitionInspector;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeSupport;
import dev.sqlapp.data.db.slowquery.SlowQueryReader;
import dev.sqlapp.data.db.sql.SqlFactoryRegistry;
import dev.sqlapp.data.schemas.Column;

/**
 * OceanBase 4.2 MySQL-mode tenant.
 * <p>
 * OceanBase reports a MySQL 5.7 server version but accepts the MySQL 8.0
 * syntax used by {@link MySql8019} (CHECK constraints, invisible and
 * functional indexes, roles and {@code INSERT ... AS alias}). OceanBase 4.2 has
 * no INVISIBLE columns, which fail generation, and no MySQL-compatible
 * temporary tables, so the staging bulk upsert and Transform models need
 * {@link OceanBaseMySql43}. Sequences use
 * OceanBase's Oracle-style syntax. Partition maintenance supports adding
 * {@code RANGE} / {@code RANGE COLUMNS} partitions and dropping expired
 * partitions directly; row purge uses batched {@code DELETE ... LIMIT ?}.
 */
public class OceanBaseMySql42 extends MySql8019 implements OceanBaseMySQL, MySqlModernIndexSupport {
	private static final long serialVersionUID = 1L;

	/** Creates the OceanBase 4.2 MySQL-mode dialect. */
	public OceanBaseMySql42() {
		this(MySqlTinyInt1Mapping.BOOLEAN);
	}

	/**
	 * Creates the OceanBase 4.2 MySQL-mode dialect with the requested TINYINT(1)
	 * mapping.
	 *
	 * @param mapping TINYINT(1) mapping
	 */
	public OceanBaseMySql42(final MySqlTinyInt1Mapping mapping) {
		super(() -> null);
		if (Objects.requireNonNull(mapping, "mapping") == MySqlTinyInt1Mapping.NUMERIC)
			useNumericTinyInt1Mapping();
	}

	@Override
	public String getProductName() {
		return "OceanBase MySQL";
	}

	@Override
	public String getSimpleName() {
		return "oceanbase-mysql";
	}

	@Override
	public boolean supportsSequence() {
		return true;
	}

	/** {@code NEXT VALUE FOR} is a syntax error on OceanBase. */
	@Override
	public String getSequenceNextValString(final String sequenceName) {
		return sequenceName + ".NEXTVAL";
	}

	/** INVISIBLE columns and 4.3-only types fail: OceanBase 4.2 rejects them. */
	@Override
	public MySql565SqlBuilder createSqlBuilder() {
		return new MySql565SqlBuilder(this) {
			private static final long serialVersionUID = 1L;

			@Override
			public MySqlSqlBuilder definition(final Column column, final boolean withRemarks) {
				requireVisible(column);
				requireRelease42Type(column);
				return super.definition(column, withRemarks);
			}

			@Override
			public MySqlSqlBuilder definitionForAlterColumn(final Column column) {
				requireVisible(column);
				requireRelease42Type(column);
				return super.definitionForAlterColumn(column);
			}
		};
	}

	private static void requireVisible(final Column column) {
		if (column.isHidden())
			throw new IllegalArgumentException(
					"OceanBase 4.2 has no INVISIBLE columns; OceanBase 4.3 or later is required: " + column.getName());
	}

	private static void requireRelease42Type(final Column column) {
		if (column.getDataType() == dev.sqlapp.data.db.datatype.DataType.VECTOR)
			throw new IllegalArgumentException(
					"OceanBase 4.2 has no VECTOR type; OceanBase 4.3 or later is required: " + column.getName());
		if ("ROARINGBITMAP".equalsIgnoreCase(column.getDataTypeName()))
			throw new IllegalArgumentException(
					"OceanBase 4.2 has no ROARINGBITMAP type; OceanBase 4.3 or later is required: " + column.getName());
	}

	@Override
	public SqlFactoryRegistry createSqlFactoryRegistry() {
		return new OceanBaseMySqlSqlFactoryRegistry(this);
	}

	@Override
	public CatalogReader getCatalogReader() {
		return new OceanBaseMySqlCatalogReader(this);
	}

	@Override
	public PartitionDdlFactory createPartitionDdlFactory() {
		return new OceanBaseMySqlPartitionDdlFactory();
	}

	@Override
	public PartitionInspector createPartitionInspector() {
		return new OceanBaseMySqlPartitionInspector();
	}

	@Override
	public PartitionApplySupport createPartitionApplySupport() {
		return new OceanBaseMySqlPartitionApplySupport();
	}

	@Override
	public MaintenanceSessionSupport createMaintenanceSessionSupport() {
		return new OceanBaseMySqlPartitionApplySupport();
	}

	@Override
	public RowPurgeSupport createRowPurgeSupport() {
		return new OceanBaseMySqlRowPurgeSupport(this);
	}

	@Override
	public SlowQueryReader createSlowQueryReader() {
		return new OceanBaseMySqlSlowQueryReader();
	}

	@Override
	public boolean supportsTableRename() {
		return false;
	}
}
