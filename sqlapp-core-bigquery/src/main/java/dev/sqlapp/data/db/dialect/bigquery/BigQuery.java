/*
 * Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-bigquery.
 */
package dev.sqlapp.data.db.dialect.bigquery;

import java.time.ZoneId;
import java.util.function.Function;
import java.util.function.Supplier;

import dev.sqlapp.data.converter.BooleanConverter;
import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.datatype.util.ColumnTypeMatcher;
import dev.sqlapp.data.db.dialect.CharacterLengthSupport;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.IdentifierSyntax;
import dev.sqlapp.data.db.dialect.LiteralSyntax;
import dev.sqlapp.data.db.dialect.bigquery.db.datatype.util.BigQueryArrayColumnTypeMatcher;
import dev.sqlapp.data.db.dialect.bigquery.metadata.BigQueryCatalogReader;
import dev.sqlapp.data.db.dialect.bigquery.sql.BigQuerySqlFactoryRegistry;
import dev.sqlapp.data.db.dialect.bigquery.util.BigQueryDateTimeTypeHandler;
import dev.sqlapp.data.db.dialect.bigquery.util.BigQuerySqlBuilder;
import dev.sqlapp.data.db.dialect.bigquery.util.BigQueryTextTypeHandler;
import dev.sqlapp.data.db.metadata.CatalogReader;
import dev.sqlapp.data.db.sql.NativeUpsertStrategy;
import dev.sqlapp.data.db.sql.SqlFactoryRegistry;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Constraint;
import dev.sqlapp.data.schemas.ForeignKeyConstraint;
import dev.sqlapp.data.schemas.UniqueConstraint;
import dev.sqlapp.jdbc.sql.SqlLexicalSettings;
import dev.sqlapp.jdbc.sql.count.CountSqlSyntax;

/**
 * Google Cloud BigQuery (GoogleSQL) Dialect.
 */
public class BigQuery extends Dialect {

	private static final long serialVersionUID = 1L;

	protected static Function<ColumnTypeMatcher, ColumnTypeMatcher> columnTypeMatcherConverter = matcher -> new BigQueryArrayColumnTypeMatcher(
			matcher);

	protected BigQuery(final Supplier<Dialect> nextVersionDialectSupplier) {
		super(nextVersionDialectSupplier);
	}

	@Override
	protected void registerDataType() {
		// STRING (unbounded by default; STRING(L) also supported)
		getDbDataTypes().addVarchar("STRING", Long.MAX_VALUE, type -> {
			type.setCreateFormat("STRING");
			type.convertColumnTypeMatchers(columnTypeMatcherConverter);
		});
		// BYTES (unbounded by default; BYTES(L) also supported)
		getDbDataTypes().addVarBinary("BYTES", Long.MAX_VALUE, type -> {
			type.setCreateFormat("BYTES");
			type.setLiteral("FROM_HEX('", "')").setDefaultValueLiteral("b''");
			type.convertColumnTypeMatchers(columnTypeMatcherConverter);
		});
		// BOOL
		getDbDataTypes().addBoolean("BOOL", type -> {
			type.addColumnTypeMatcher("BOOLEAN");
			type.convertColumnTypeMatchers(columnTypeMatcherConverter);
		});
		// INT64
		getDbDataTypes().addBigInt("INT64", type -> {
			type.addColumnTypeMatcher("INT");
			type.addColumnTypeMatcher("INTEGER");
			type.addColumnTypeMatcher("BIGINT");
			type.addColumnTypeMatcher("SMALLINT");
			type.addColumnTypeMatcher("TINYINT");
			type.addColumnTypeMatcher("BYTEINT");
			type.convertColumnTypeMatchers(columnTypeMatcherConverter);
		});
		// FLOAT64
		getDbDataTypes().addDouble("FLOAT64", type -> {
			type.addColumnTypeMatcher("DOUBLE");
			type.convertColumnTypeMatchers(columnTypeMatcherConverter);
		});
		// NUMERIC (unbounded precision/scale by default; NUMERIC(P) and NUMERIC(P, S) also supported)
		getDbDataTypes().addNumeric("NUMERIC", type -> {
			type.addColumnTypeMatcher("DECIMAL");
			type.setMaxPrecision(38).setMaxScale(9);
			type.convertColumnTypeMatchers(columnTypeMatcherConverter);
		});
		// BIGNUMERIC (unbounded precision/scale by default; BIGNUMERIC(P) and BIGNUMERIC(P, S) also supported)
		getDbDataTypes().addDecimal("BIGNUMERIC", type -> {
			type.addColumnTypeMatcher("BIGDECIMAL");
			type.setMaxPrecision(76).setMaxScale(38);
			type.setJdbcTypeHandler(new BigQueryTextTypeHandler(DataType.DECIMAL));
			type.convertColumnTypeMatchers(columnTypeMatcherConverter);
		});
		// DATE
		getDbDataTypes().addDate(type -> {
			type.setLiteral("DATE '", "'").setDefaultValueLiteral(getCurrentDateFunction());
			type.convertColumnTypeMatchers(columnTypeMatcherConverter);
		});
		// TIME
		getDbDataTypes().addTime(type -> {
			type.setLiteral("TIME '", "'").setDefaultValueLiteral(getCurrentTimeFunction());
			type.setCreateFormat("TIME");
			type.convertColumnTypeMatchers(columnTypeMatcherConverter);
		});
		// DATETIME (civil date-time without timezone)
		getDbDataTypes().addDateTime("DATETIME", type -> {
			type.setLiteral("DATETIME '", "'").setDefaultValueLiteral(getCurrentDateTimeFunction());
			type.setCreateFormat("DATETIME");
			type.setJdbcTypeHandler(new BigQueryDateTimeTypeHandler(DataType.DATETIME));
			type.convertColumnTypeMatchers(columnTypeMatcherConverter);
		});
		// TIMESTAMP (instant in UTC)
		getDbDataTypes().addTimestamp("TIMESTAMP", type -> {
			type.setFormatter((java.time.LocalDateTime value) -> value.atZone(ZoneId.systemDefault())
					.toInstant().toString());
			type.setLiteral("TIMESTAMP '", "'").setDefaultValueLiteral(getCurrentTimestampFunction());
			type.setCreateFormat("TIMESTAMP");
			type.setJdbcTypeHandler(new BigQueryDateTimeTypeHandler(DataType.TIMESTAMP));
			type.convertColumnTypeMatchers(columnTypeMatcherConverter);
		});
		// INTERVAL
		getDbDataTypes().addInterval(type -> {
			type.setCreateFormat("INTERVAL");
			type.setDefaultValueLiteral("NULL");
			type.setJdbcTypeHandler(new BigQueryTextTypeHandler(DataType.INTERVAL));
			type.convertColumnTypeMatchers(columnTypeMatcherConverter);
		});
		// JSON
		getDbDataTypes().addJsonType(type -> {
			type.setDefaultValueLiteral("NULL");
			type.setJdbcTypeHandler(new BigQueryTextTypeHandler(DataType.JSON));
			type.convertColumnTypeMatchers(columnTypeMatcherConverter);
		});
		// GEOGRAPHY
		getDbDataTypes().addGeography(type -> {
			type.setDefaultValueLiteral("NULL");
			type.setJdbcTypeHandler(new BigQueryTextTypeHandler(DataType.GEOGRAPHY));
			type.convertColumnTypeMatchers(columnTypeMatcherConverter);
		});
	}

	@Override
	public String getProductName() {
		return "BigQuery";
	}

	@Override
	public String getSimpleName() {
		return "bigquery";
	}

	@Override
	public String getCurrentDateFunction() {
		return "CURRENT_DATE()";
	}

	@Override
	public String getCurrentTimeFunction() {
		return "CURRENT_TIME()";
	}

	@Override
	public String getCurrentDateTimeFunction() {
		return "CURRENT_DATETIME()";
	}

	@Override
	public String getCurrentTimestampFunction() {
		return "CURRENT_TIMESTAMP()";
	}

	@Override
	public CatalogReader getCatalogReader() {
		return new BigQueryCatalogReader(this);
	}

	@Override
	public SqlFactoryRegistry createSqlFactoryRegistry() {
		return new BigQuerySqlFactoryRegistry(this);
	}

	@Override
	public BigQuerySqlBuilder createSqlBuilder() {
		return new BigQuerySqlBuilder(this);
	}

	@Override
	protected dev.sqlapp.data.db.dialect.SqlScriptSyntax createSqlScriptSyntax() {
		return new dev.sqlapp.data.db.dialect.SqlScriptSyntax(this,
				() -> new dev.sqlapp.data.db.dialect.bigquery.util.BigQuerySqlSplitter(this));
	}

	@Override
	protected IdentifierSyntax createIdentifierSyntax() {
		return new IdentifierSyntax('`', '`');
	}

	@Override
	public dev.sqlapp.data.db.slowquery.SlowQueryReader createSlowQueryReader() {
		return new dev.sqlapp.data.db.dialect.bigquery.slowquery.BigQuerySlowQueryReader();
	}

	@Override
	public dev.sqlapp.data.db.maintenance.partition.PartitionInspector createPartitionInspector() {
		return new dev.sqlapp.data.db.dialect.bigquery.partition.BigQueryPartitionInspector();
	}

	@Override
	public dev.sqlapp.data.db.maintenance.partition.PartitionDdlFactory createPartitionDdlFactory() {
		return new dev.sqlapp.data.db.dialect.bigquery.partition.BigQueryPartitionDdlFactory(this);
	}

	@Override
	public boolean supportsValues() {
		return true;
	}

	/** GoogleSQL has no {@code VALUES} table constructor; this relation has one row. */
	@Override
	public String getSelectDummyTableName() {
		return "UNNEST([0])";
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
	public SqlLexicalSettings getSqlLexicalSettings() {
		return SqlLexicalSettings.builder()
				.backslashEscapes(true)
				.backtickQuotedIdentifiers(true)
				.hashLineComments(true)
				.build();
	}

	@Override
	public CountSqlSyntax getCountSqlSyntax() {
		return CountSqlSyntax.builder().lexicalSettings(getSqlLexicalSettings()).build();
	}

	@Override
	public CharacterLengthSupport getCharacterLengthSupport(final DataType dataType) {
		return CharacterLengthSupport.CHARACTERS;
	}

	@Override
	public boolean supportsNonEnforcedConstraint(final Constraint constraint) {
		return constraint instanceof UniqueConstraint || constraint instanceof ForeignKeyConstraint;
	}

	@Override
	public String getTemporaryTableName(final dev.sqlapp.data.schemas.Table table, final String prefix,
			final String suffix, final boolean withSchema) {
		String name = table.getName();
		if (prefix != null && !prefix.isEmpty()) {
			name = prefix + name;
		}
		if (suffix != null && !suffix.isEmpty()) {
			name = name + suffix;
		}
		return quote(name);
	}

	@Override
	public boolean isTemporaryTableSessionDrop() {
		return true;
	}

	/**
	 * GoogleSQL string literals with backslash escapes; control characters are
	 * written as {@code \\uXXXX}.
	 */
	@Override
	protected LiteralSyntax createLiteralSyntax() {
		return new LiteralSyntax(this) {
			@Override
			public String getSqlValueDefinition(final Column column, final Object value) {
				if (value == null || column.getArrayDimension() > 0 || getDbDataType(column) == null) {
					return super.getSqlValueDefinition(column, value);
				}
				if (getDbDataType(column).getJdbcTypeHandler() instanceof BigQueryTextTypeHandler handler) {
					return handler.writeExpression(toStringLiteral(handler.encode(value)), column);
				}
				if (column.getDataType().isCharacter()) {
					return toStringLiteral(value.toString());
				}
				if (column.getDataType() == DataType.BOOLEAN) {
					return Boolean.TRUE.equals(new BooleanConverter().convertObject(value)) ? "TRUE" : "FALSE";
				}
				return super.getSqlValueDefinition(column, value);
			}

			@Override
			public String toStringLiteral(final String value) {
				if (value == null) {
					return null;
				}
				checkStringLiteral(value);
				final StringBuilder builder = new StringBuilder(value.length() + 2).append('\'');
				for (int i = 0; i < value.length(); i++) {
					final char c = value.charAt(i);
					switch (c) {
					case '\\':
						builder.append("\\\\");
						break;
					case '\'':
						builder.append("\\'");
						break;
					case '\n':
						builder.append("\\n");
						break;
					case '\r':
						builder.append("\\r");
						break;
					case '\t':
						builder.append("\\t");
						break;
					default:
						if (c < 0x20 || c == 0x7f) {
							builder.append(String.format("\\u%04x", (int) c));
						} else {
							builder.append(c);
						}
					}
				}
				return builder.append('\'').toString();
			}
		};
	}

	@Override
	public int hashCode() {
		return this.getProductName().hashCode();
	}

	@Override
	public boolean equals(final Object obj) {
		return super.equals(obj);
	}
}
