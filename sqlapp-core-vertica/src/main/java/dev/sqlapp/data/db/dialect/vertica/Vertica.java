/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-virtica.
 *
 * sqlapp-core-virtica is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-virtica is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-virtica.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.data.db.dialect.vertica;

import static dev.sqlapp.data.db.datatype.DataType.LONGVARBINARY;
import static dev.sqlapp.data.db.datatype.DataType.UUID;

import java.util.function.Supplier;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.LiteralSyntax;
import dev.sqlapp.data.db.dialect.SqlScriptSyntax;
import dev.sqlapp.data.db.dialect.vertica.metadata.VerticaCatalogReader;
import dev.sqlapp.data.db.dialect.vertica.sql.VerticaSqlFactoryRegistry;
import dev.sqlapp.data.db.dialect.vertica.util.VerticaSqlBuilder;
import dev.sqlapp.data.db.dialect.vertica.util.VerticaSqlSplitter;
import dev.sqlapp.data.db.metadata.CatalogReader;
import dev.sqlapp.data.db.sql.NativeUpsertStrategy;
import dev.sqlapp.data.db.sql.SqlFactoryRegistry;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.sql.count.CountSqlSyntax;
import dev.sqlapp.util.CommonUtils;

/**
 * Virtica固有情報クラス
 * 
 * @author SATOH
 * 
 */
public class Vertica extends Dialect {
	@Override
	protected dev.sqlapp.data.db.dialect.ColumnMigration.Result convertColumnForMigration(
			final dev.sqlapp.data.schemas.Column source) {
		return migrateNativeTimestamp(source, 6, false, null);
	}

	/**
	 * serialVersionUID
	 */
	private static final long serialVersionUID = -8635862003765087520L;
	private static final long SIZE_MAX = 65000;
	private static final long SIZE_MAX2 = 32000000;

	protected Vertica(final Supplier<Dialect> nextVersionDialectSupplier) {
		super(nextVersionDialectSupplier);
	}

	/**
	 * データ型の登録
	 */
	@Override
	protected void registerDataType() {
		// CHAR
		getDbDataTypes().addChar(SIZE_MAX, type -> {
			type.setDefaultLength(1);
		});
		// VARCHAR
		getDbDataTypes().addVarchar(SIZE_MAX, type -> {
			type.setDefaultLength(1);
		});
		// LONGVARCHAR(非推奨)
		getDbDataTypes().addLongVarchar("LONG VARCHAR", SIZE_MAX2, type -> {
			type.setDefaultLength(1048576);
		});
		// BOOLEAN
		getDbDataTypes().addBoolean();
		// BINARY
		getDbDataTypes().addBinary("BINARY", SIZE_MAX, type -> {
			type.setLiteral("X'", "'").setDefaultValueLiteral("X'0'").setSizeSarrogation(16, UUID);
		});
		// VARBINARY
		getDbDataTypes().addVarBinary("VARBINARY", SIZE_MAX, type -> {
			type.setLiteral("X'", "'").setDefaultValueLiteral("X'0'");
		});
		getDbDataTypes().addLongVarBinary("LONG VARBINARY", SIZE_MAX2, type -> {
			type.setDefaultLength(1048576).setLiteral("X'", "'").setDefaultValueLiteral("X'0'");
		});
		// Legacy compatibility alias
		getDbDataTypes().addVarBinary("LONG VARCHAR FOR BIT DATA", 32700, type -> {
			type.setDefaultLength(32700).setCreateFormat("LONG VARCHAR FOR BIT DATA").setLiteral("X'", "'")
					.setDefaultValueLiteral("X'0'").setDeprecated(getDbDataTypes().getDbType(LONGVARBINARY));
		});
		// BIGINT
		getDbDataTypes().addBigInt(type -> {
			type.setColumnTypeMatcher("BIGINT", "INTEGER", "INT", "INT8", "SMALLINT");
		});
		// Double
		getDbDataTypes().addDouble("DOUBLE PRECISION", type -> {
			type.setColumnTypeMatcher("DOUBLE", "DOUBLE PRECISION", "FLOAT", "REAL");
		});
		// Date
		getDbDataTypes().addDate(type -> {
			type.useSqlDate();
			type.setLiteral("'", "'").setDefaultValueLiteral(getCurrentDateFunction());
		});
		// Time
		getDbDataTypes().addTime(type -> {
			type.useSqlTime();
			type.setDefaultPrecision(6).setMaxPrecision(6);
			type.setLiteral("'", "'").setDefaultValueLiteral(getCurrentTimeFunction());
		});
		// Time WITH TIMEZONE
		getDbDataTypes().addTimeWithTimeZone(type -> {
			type.setDefaultPrecision(6).setMaxPrecision(6);
			type.setLiteral("'", "'").setDefaultValueLiteral(getCurrentTimeFunction());
		});
		// Timestamp
		getDbDataTypes().addTimestamp(type -> {
			type.useSqlTimestamp();
			type.setDefaultPrecision(6).setMaxPrecision(6);
			type.addColumnTypeMatcher(
					new dev.sqlapp.data.db.datatype.util.SimpleColumnTypeMatcher("DATETIME", "SMALLDATETIME"));
			type.setLiteral("'", "'").setDefaultValueLiteral(getCurrentTimestampFunction());
		});
		// Timestamp WITH TIMEZONE
		getDbDataTypes().addTimestampWithTimeZone(type -> {
			type.setDefaultPrecision(6).setMaxPrecision(6);
			type.setLiteral("'", "'").setDefaultValueLiteral(getCurrentTimestampFunction());
		});
		// Decimal
		getDbDataTypes().addDecimal(type -> {
			type.setDefaultPrecision(37).setDefaultScale(15).setMaxPrecision(1024).setMaxScale(1024);
		});
		// Numeric
		getDbDataTypes().addNumeric(type -> {
			type.setDefaultPrecision(37).setDefaultScale(15).setMaxPrecision(1024).setMaxScale(1024);
		});
		getDbDataTypes().addInterval(type -> configureInterval(type));
		for (var type : dev.sqlapp.data.db.datatype.DataType.values()) {
			if (type.getMetaTtype() == dev.sqlapp.data.db.datatype.MetaType.INTERVAL
					&& type != dev.sqlapp.data.db.datatype.DataType.INTERVAL
					&& type != dev.sqlapp.data.db.datatype.DataType.INTERVAL_YEAR_TO_DAY) {
				getDbDataTypes().addStandardInterval(type, 6, 6, 0);
				configureInterval(getDbDataTypes().getDbTypeStrict(type));
			}
		}
	}

	/**
	 * DB名
	 */
	@Override
	public String getProductName() {
		return "Vertica";
	}

	@Override
	public String getSelectDummyTableName() {
		return null;
	}

	/**
	 * DB製品名(シンプル名)
	 */
	@Override
	public String getSimpleName() {
		return "virtica";
	}

	@Override
	public boolean supportsMerge() {
		return true;
	}

	@Override
	public NativeUpsertStrategy getNativeUpsertStrategy() {
		return NativeUpsertStrategy.MERGE_STATEMENT;
	}

	@Override
	public CountSqlSyntax getCountSqlSyntax() {
		return CountSqlSyntax.builder().lexicalSettings(getSqlLexicalSettings()).build();
	}

	@Override
	public dev.sqlapp.jdbc.sql.SqlLexicalSettings getSqlLexicalSettings() {
		return dev.sqlapp.jdbc.sql.SqlLexicalSettings.builder()
				.dollarQuotedStrings(true)
				.build();
	}

	@Override
	public boolean supportsIdentity() {
		return true;
	}

	@Override
	public boolean supportsSequencePreallocation() {
		return true;
	}

	/** The JDBC driver refuses {@code RETURN_GENERATED_KEYS}. */
	@Override
	public boolean supportsGeneratedKeys() {
		return false;
	}

	@Override
	public boolean requiresExplicitIdentityValuesForGeneratedKeys() {
		return true;
	}

	/**
	 * 現在日付の取得関数
	 */
	@Override
	public String getCurrentDateFunction() {
		return "CURRENT_DATE";
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see dev.sqlapp.data.db.dialect.DbDialect#getCatalogReader()
	 */
	@Override
	public CatalogReader getCatalogReader() {
		return new VerticaCatalogReader(this);
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see dev.sqlapp.data.db.dialect.DbDialect#hashCode()
	 */
	@Override
	public int hashCode() {
		return this.getProductName().hashCode();
	}

	/**
	 * 同値判定
	 */
	@Override
	public boolean equals(final Object obj) {
		if (!super.equals(obj)) {
			return false;
		}
		return true;
	}

	@Override
	public SqlFactoryRegistry createSqlFactoryRegistry() {
		return new VerticaSqlFactoryRegistry(this);
	}

	@Override
	public VerticaSqlBuilder createSqlBuilder() {
		return new VerticaSqlBuilder(this);
	}

	@Override
	protected SqlScriptSyntax createSqlScriptSyntax() {
		return new SqlScriptSyntax(this, () -> new VerticaSqlSplitter(this));
	}

	@Override
	public String getTemporaryTableName(final Table table, String prefix, String suffix, boolean withSchema) {
		String name = null;
		if (!CommonUtils.isEmpty(prefix)) {
			name = prefix + table.getName();
		} else {
			name = table.getName();
		}
		if (!CommonUtils.isEmpty(suffix)) {
			name = name + suffix;
		}
		return getObjectFullName(table.getSchemaName(), name);
	}

	@Override
	public boolean isTemporaryTableSessionDrop() {
		return false;
	}

	private void configureInterval(dev.sqlapp.data.db.datatype.DbDataType<?> type) {
		String name = type.getDataType() == dev.sqlapp.data.db.datatype.DataType.INTERVAL ? "INTERVAL"
				: type.getDataType().name().replace('_', ' ');
		boolean seconds = type.getDataType() == dev.sqlapp.data.db.datatype.DataType.INTERVAL
				|| name.endsWith("SECOND");
		if (type instanceof dev.sqlapp.data.db.datatype.PrecisionProperties<?> precision) {
			precision.setDefaultPrecision(seconds ? 6 : 0);
			precision.setMaxPrecision(6);
		}
		type.setCreateFormat(
				name + (seconds ? "(" + dev.sqlapp.data.db.datatype.DbDataType.PRECISION_REPLACE + ")" : ""));
		type.setColumnTypeMatcher(new dev.sqlapp.data.db.datatype.util.RegexColumnTypeMatcher(
				name.replace(" ", "\\s+") + "(?:\\((?<fraction>[0-6])\\))?", (match, info) -> {
					info.setLength(match.group("fraction") == null ? 6 : Integer.parseInt(match.group("fraction")));
					info.setDataTypeName(name);
				}));
		var handler = new VerticaIntervalJdbcTypeHandler(type.getDataType());
		type.setJdbcTypeHandler(handler);
		var converter = new dev.sqlapp.data.converter.AbstractConverter<dev.sqlapp.data.interval.IntervalValue>() {
			private static final long serialVersionUID = 1L;

			@Override
			public dev.sqlapp.data.interval.IntervalValue convertObject(Object value) {
				return value == null || "".equals(value) ? getDefaultValue() : handler.decode(value);
			}

			@Override
			public dev.sqlapp.data.interval.IntervalValue copy(Object value) {
				return convertObject(value);
			}

			@Override
			public String format(dev.sqlapp.data.interval.IntervalValue value) {
				return value == null ? null
						: new dev.sqlapp.data.db.datatype.StandardIntervalCodec(
								type.getDataType() == dev.sqlapp.data.db.datatype.DataType.INTERVAL
										? dev.sqlapp.data.db.datatype.DataType.INTERVAL_DAY_TO_SECOND
										: type.getDataType(),
								18, 6).convert(value).text();
			}
		};
		type.setConverter(converter).setFormatter(converter).setLiteral("INTERVAL '",
				"' " + name.substring("INTERVAL".length()).strip());
	}

	/**
	 * A string containing a backslash is written as an {@code E'...'} literal;
	 * interval values use the interval handler's literal.
	 */
	@Override
	protected LiteralSyntax createLiteralSyntax() {
		return new LiteralSyntax(this) {
			@Override
			public String getSqlValueDefinition(final dev.sqlapp.data.schemas.Column column, final Object value) {
				if (column.getDataType() != null
						&& column.getDataType().getMetaTtype() == dev.sqlapp.data.db.datatype.MetaType.INTERVAL)
					return value == null ? "NULL"
							: new VerticaIntervalJdbcTypeHandler(column.getDataType()).literal(value, column);
				return super.getSqlValueDefinition(column, value);
			}

			@Override
			public String toStringLiteral(final String value) {
				if (value == null) {
					return null;
				}
				checkStringLiteral(value);
				if (value.indexOf('\\') >= 0) {
					return "E'" + value.replace("\\", "\\\\").replace("'", "''") + "'";
				}
				return toStandardStringLiteral(value);
			}
		};
	}

	/**
	 * {@code CHAR(n)} and {@code VARCHAR(n)} count UTF-8 bytes.
	 */
	@Override
	public dev.sqlapp.data.db.dialect.CharacterLengthSupport getCharacterLengthSupport(
			final dev.sqlapp.data.db.datatype.DataType dataType) {
		return dev.sqlapp.data.db.dialect.CharacterLengthSupport.BYTES;
	}

	@Override
	public boolean supportsNonEnforcedConstraint(dev.sqlapp.data.schemas.Constraint constraint) {
		return true;
	}

	/** Slow query report from the request history of the Data Collector. */
	@Override
	public dev.sqlapp.data.db.slowquery.SlowQueryReader createSlowQueryReader() {
		return new dev.sqlapp.data.db.dialect.vertica.slowquery.VerticaSlowQueryReader();
	}
}
