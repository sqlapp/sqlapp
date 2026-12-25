/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.oceanbase.mysql;

import java.util.Objects;

import dev.sqlapp.data.db.dialect.mysql.MySql8019;
import dev.sqlapp.data.db.dialect.mysql.MySqlModernIndexSupport;
import dev.sqlapp.data.db.dialect.mysql.MySqlTinyInt1Mapping;
import dev.sqlapp.data.db.dialect.mysql.util.MySql565SqlBuilder;
import dev.sqlapp.data.db.dialect.mysql.util.MySqlSqlBuilder;
import dev.sqlapp.data.db.dialect.oceanbase.mysql.metadata.OceanBaseMySqlCatalogReader;
import dev.sqlapp.data.db.dialect.oceanbase.mysql.sql.OceanBaseMySqlSqlFactoryRegistry;
import dev.sqlapp.data.db.metadata.CatalogReader;
import dev.sqlapp.data.db.maintenance.partition.PartitionApplySupport;
import dev.sqlapp.data.db.maintenance.partition.PartitionDdlFactory;
import dev.sqlapp.data.db.maintenance.partition.PartitionInspector;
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
 * OceanBase's Oracle-style syntax. Partition maintenance and row purge are
 * disabled: OceanBase cannot split a partition whose key is not a primary key
 * prefix, has no {@code EXCHANGE ... WITHOUT VALIDATION}, no
 * {@code INNODB_TABLES} and no {@code sql_log_bin}, and limits row-lock waits
 * with {@code ob_trx_lock_timeout} rather than
 * {@code innodb_lock_wait_timeout}.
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

	/** INVISIBLE columns fail: OceanBase 4.2 rejects the clause. */
	@Override
	public MySql565SqlBuilder createSqlBuilder() {
		return new MySql565SqlBuilder(this) {
			private static final long serialVersionUID = 1L;

			@Override
			public MySqlSqlBuilder definition(final Column column, final boolean withRemarks) {
				requireVisible(column);
				return super.definition(column, withRemarks);
			}

			@Override
			public MySqlSqlBuilder definitionForAlterColumn(final Column column) {
				requireVisible(column);
				return super.definitionForAlterColumn(column);
			}
		};
	}

	private static void requireVisible(final Column column) {
		if (column.isHidden())
			throw new IllegalArgumentException(
					"OceanBase 4.2 has no INVISIBLE columns; OceanBase 4.3 or later is required: " + column.getName());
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

	/** Maintenance sessions are not verified on OceanBase; MySQL behavior is not assumed. */
	@Override
	public dev.sqlapp.data.db.maintenance.MaintenanceSessionSupport createMaintenanceSessionSupport() {
		return null;
	}

	/** Row purge is not verified on OceanBase; MySQL behavior is not assumed. */
	@Override
	public dev.sqlapp.data.db.maintenance.purge.RowPurgeSupport createRowPurgeSupport() {
		return null;
	}
}
