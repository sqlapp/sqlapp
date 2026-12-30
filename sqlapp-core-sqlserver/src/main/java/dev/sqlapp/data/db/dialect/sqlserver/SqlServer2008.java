/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-sqlserver.
 *
 * sqlapp-core-sqlserver is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-sqlserver is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-sqlserver.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.data.db.dialect.sqlserver;

import static dev.sqlapp.data.db.datatype.DataType.DATETIME;
import static dev.sqlapp.data.db.datatype.DataType.TIMESTAMP;

import java.util.function.Supplier;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.sqlserver.metadata.SqlServer2008CatalogReader;
import dev.sqlapp.data.db.dialect.sqlserver.sql.SqlServer2008SqlFactoryRegistry;
import dev.sqlapp.data.db.dialect.sqlserver.util.SqlServer2008SqlBuilder;
import dev.sqlapp.data.db.dialect.util.GeometryUtils;
import dev.sqlapp.data.db.metadata.CatalogReader;
import dev.sqlapp.data.db.sql.NativeUpsertStrategy;
import dev.sqlapp.data.db.sql.SqlFactoryRegistry;
import dev.sqlapp.jdbc.sql.CorrelationStrategy;

/**
 * SQL Server2008
 * 
 * @author satoh
 * 
 */
public class SqlServer2008 extends SqlServer2005 {
	@Override
	protected dev.sqlapp.data.db.dialect.ColumnMigration.Result convertColumnForMigration(
			final dev.sqlapp.data.schemas.Column source) {
		return migrateNativeTimestamp(source, 6, false, "SYSDATETIMEOFFSET()");
	}

	/**
	 * serialVersionUID
	 */
	private static final long serialVersionUID = -5751173741801001354L;

	protected SqlServer2008(final Supplier<Dialect> nextVersionDialectSupplier) {
		super(nextVersionDialectSupplier);
	}

	/**
	 * データ型の登録
	 */
	@Override
	protected void registerDataType() {
		super.registerDataType();
		// JDBC escapes are DATETIME, which has no more than three fractional digits and
		// no offset and cannot be compared with TIME, so these types use a string.
		// Date
		getDbDataTypes().addDate(type -> {
			type.setLiteral("'", "'").setDefaultValueLiteral(getCurrentDateFunction());
		});
		// Time
		getDbDataTypes().addTime(type -> {
			type.setJdbcTypeHandler(new SqlServerTimeJdbcTypeHandler());
			type.setLiteral("'", "'")
					.setDefaultValueLiteral("CONVERT (time, " + getCurrentTimestampFunction() + ")")
					.setDefaultPrecision(7).setMaxPrecision(7);
		});
		// DateTimeOffset
		getDbDataTypes().addTimestampWithTimeZone("DATETIMEOFFSET", type -> {
			type.clearColumnTypeMatchers().addColumnTypeMatcher("DATETIMEOFFSET");
			type.setLiteral("'", "'").setDefaultPrecision(7).setMaxPrecision(7)
					.setCreateFormat("DATETIMEOFFSET(", ")")
					.setDefaultValueLiteral(getCurrentTimestampWithTimeZoneFunction());
		});
		// Timestamp
		getDbDataTypes().addTimestamp("DATETIME2", type -> {
			type.clearColumnTypeMatchers().addColumnTypeMatcher("DATETIME2");
			type.setLiteral("'", "'").setDefaultValueLiteral(getCurrentTimestampFunction())
					.setDefaultPrecision(7).setMaxPrecision(7).setCreateFormat("DATETIME2(", ")");
		});
		GeometryUtils.run(new Runnable() {
			@Override
			public void run() {
				// GEOGRAPHY
				getDbDataTypes().addGeography(type -> {
					type.setJdbcTypeHandler(new SqlServerGeometryJdbcTypeHandler());
				});
				// GEOMETRY
				getDbDataTypes().addGeometry(type -> {
					type.setJdbcTypeHandler(new SqlServerGeometryJdbcTypeHandler());
				});
			}
		});
		getDbDataTypes().registerRecommend(DATETIME, TIMESTAMP);
	}

	@Override
	public String getCurrentDateFunction() {
		return "CONVERT (date, " + getCurrentTimestampFunction() + ")";
	}

	@Override
	public boolean supportsMerge() {
		return true;
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see dev.sqlapp.data.db.dialect.DbDialect#getCatalogReader()
	 */
	@Override
	public CatalogReader getCatalogReader() {
		return new SqlServer2008CatalogReader(this);
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see
	 * dev.sqlapp.data.db.dialect.SqlServer2005#createOperationFactoryRegistry()
	 */
	@Override
	public SqlFactoryRegistry createSqlFactoryRegistry() {
		return new SqlServer2008SqlFactoryRegistry(this);
	}

	@Override
	public SqlServer2008SqlBuilder createSqlBuilder() {
		return new SqlServer2008SqlBuilder(this);
	}

	@Override
	public boolean supportsValues() {
		return true;
	}

	@Override
	public CorrelationStrategy getCorrelationStrategy() {
		return CorrelationStrategy.BY_SOURCE_ROWID;
	}

	/**
	 * 現在日時(Timestamp)の取得関数。DATETIME2(7)の精度で取得します。
	 */
	@Override
	public String getCurrentTimestampFunction() {
		return "SYSDATETIME()";
	}

	/**
	 * 現在日時(Timestamp)タイムゾーン付きの取得関数
	 */
	@Override
	public String getCurrentTimestampWithTimeZoneFunction() {
		return "SYSDATETIMEOFFSET()";
	}

	/** Filtered indexes since SQL Server 2008. */
	@Override
	public boolean supportsPartialIndexes() {
		return true;
	}

	/**
	 * SQL Server 2008+ {@code MERGE ... WITH (HOLDLOCK)}.
	 */
	@Override
	public NativeUpsertStrategy getNativeUpsertStrategy() {
		return NativeUpsertStrategy.MERGE_STATEMENT;
	}

	/**
	 * SQL Server 2008+ {@code MERGE ... OUTPUT INSERTED.<cols> INTO @sqlapp_out}.
	 * Capturing into a table variable inside the same statement works both on
	 * tables without triggers and on tables with enabled {@code AFTER} triggers
	 * (which reject an {@code OUTPUT} clause without {@code INTO}, Msg 334).
	 */
	@Override
	public boolean supportsMergeReturningResultSet() {
		return true;
	}

	@Override
	public String handleMergeReturningSql(final dev.sqlapp.data.schemas.Table table,
			final java.util.List<dev.sqlapp.data.schemas.Column> returningColumns, final String targetTableAlias,
			final String sql) {
		final String trimmed = sql.stripTrailing();
		final String base = trimmed.endsWith(";") ? trimmed.substring(0, trimmed.length() - 1).stripTrailing()
				: trimmed;
		final dev.sqlapp.data.db.dialect.sqlserver.util.SqlServerSqlBuilder builder = new dev.sqlapp.data.db.dialect.sqlserver.util.SqlServerSqlBuilder(
				this);
		builder._add("SET NOCOUNT ON;\nDECLARE @sqlapp_out TABLE (");
		for (int i = 0; i < returningColumns.size(); i++) {
			if (i > 0) {
				builder._add(", ");
			}
			final dev.sqlapp.data.schemas.Column column = returningColumns.get(i);
			builder._add(getObjectFullName(column.getName())).space();
			builder.typeDefinition(column.getDataType(), column.getDataTypeName(), column.getLength(),
					column.getScale());
		}
		builder._add(");\n")._add(base);
		builder._add("\nOUTPUT ")._add(formatReturningColumns(returningColumns, "INSERTED"))
				._add(" INTO @sqlapp_out;");
		builder._add("\nSELECT ")._add(formatReturningColumns(returningColumns, null))._add(" FROM @sqlapp_out;");
		return builder.toString();
	}
}
