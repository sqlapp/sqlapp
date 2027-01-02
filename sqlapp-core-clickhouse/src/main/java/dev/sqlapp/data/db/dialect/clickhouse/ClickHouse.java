/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.clickhouse;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.function.Supplier;
import java.util.Optional;

import dev.sqlapp.data.converter.DefaultConverter;
import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.datatype.DbDataType;
import dev.sqlapp.data.db.datatype.util.TypeInformation;
import dev.sqlapp.data.db.dialect.DefaultCase;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.IdentifierSyntax;
import dev.sqlapp.data.db.dialect.LiteralSyntax;
import dev.sqlapp.data.db.dialect.SqlScriptSyntax;
import dev.sqlapp.data.db.dialect.clickhouse.metadata.ClickHouseCatalogReader;
import dev.sqlapp.data.db.dialect.clickhouse.sql.ClickHouseSqlFactoryRegistry;
import dev.sqlapp.data.db.dialect.clickhouse.util.ClickHouseNativeType;
import dev.sqlapp.data.db.dialect.clickhouse.util.ClickHouseSqlBuilder;
import dev.sqlapp.data.db.dialect.clickhouse.util.ClickHouseSqlSplitter;
import dev.sqlapp.data.db.dialect.clickhouse.util.ClickHouseTypes;
import dev.sqlapp.data.db.dialect.clickhouse.util.ClickHouseLiterals;
import dev.sqlapp.data.db.metadata.CatalogReader;
import dev.sqlapp.data.db.sql.SqlFactoryRegistry;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.SchemaProperties;
import dev.sqlapp.data.schemas.properties.DataTypeLengthProperties;

/**
 * ClickHouse 24.8 LTS baseline. A ClickHouse database is a Schema, not a
 * catalog.
 */
public class ClickHouse extends Dialect {

	private static final long serialVersionUID = 1L;

	protected ClickHouse(final Supplier<Dialect> nextVersionDialectSupplier) {
		super(nextVersionDialectSupplier);
	}

	@Override
	protected void registerDataType() {
		var types = getDbDataTypes();
		types.addVarchar("String", Integer.MAX_VALUE, t -> t.setCreateFormat("String"));
		types.addChar("FixedString", Integer.MAX_VALUE, t -> t.setCreateFormat("FixedString(", ")"));
		types.addVarBinary("String", Integer.MAX_VALUE, t -> t.setCreateFormat("String"));
		types.addBoolean("Bool", t -> {
		});
		types.addTinyInt("Int8", t -> {
		});
		types.addSmallInt("Int16", t -> {
		});
		types.addInt("Int32", t -> {
		});
		types.addBigInt("Int64", t -> {
		});
		types.addHugeIntType("Int128", t -> {
		});
		types.addUTinyInt("UInt8", t -> {
		});
		types.addUSmallInt("UInt16", t -> {
		});
		types.addUInt("UInt32", t -> {
		});
		types.addUBigInt("UInt64", t -> {
		});
		types.addReal("Float32", t -> {
		});
		types.addDouble("Float64", t -> {
		});
		types.addDecimal("Decimal", t -> t.setMaxPrecision(76));
		types.register(new dev.sqlapp.data.db.datatype.DateType("Date"));
		types.addTimestamp("DateTime64", t -> t.setCreateFormat("DateTime64(9)"));
		types.addTimestampWithTimeZone("DateTime64", t -> t.setCreateFormat("DateTime64(9, 'UTC')"));
		types.addUUID("UUID", t -> {
		});
		types.register(new ClickHouseNativeType());
		for (DataType type : java.util.List.of(DataType.VARCHAR, DataType.CHAR, DataType.VARBINARY, DataType.BOOLEAN,
				DataType.TINYINT, DataType.SMALLINT, DataType.INT, DataType.BIGINT, DataType.HUGEINT, DataType.UTINYINT,
				DataType.USMALLINT, DataType.UINT, DataType.UBIGINT, DataType.REAL, DataType.DOUBLE, DataType.DECIMAL,
				DataType.DATE, DataType.TIMESTAMP, DataType.TIMESTAMP_WITH_TIMEZONE, DataType.UUID)) {
			types.getDbType(type)
					.setJdbcTypeHandler(new dev.sqlapp.data.db.dialect.clickhouse.util.ClickHouseJdbcTypeHandler());
		}
	}

	@Override
	public boolean setDbType(final DataType hint, final String nativeType, final Long length, final Integer scale,
			final DataTypeLengthProperties<?> column) {
		if (nativeType == null || nativeType.isBlank()) {
			return super.setDbType(hint, nativeType, length, scale, column);
		}
		if (column instanceof Column c)
			c.setDialect(this);
		matchDbType(hint, nativeType, length, scale).orElseThrow().set(column);
		// Wrappers, tuple field names, enum values, time zones and decimal widths
		// are part of the physical type and must survive Schema XML round trips.
		SchemaProperties.DATA_TYPE_NAME.setValue(column, nativeType);
		if (column instanceof Column c) {
			c.setNullable(ClickHouseTypes.nullable(nativeType));
			var structure = dev.sqlapp.data.db.dialect.clickhouse.util.ClickHouseTypeStructures.parse(nativeType);
			c.setTypeStructure(
					structure.kind() == dev.sqlapp.data.schemas.TypeStructure.Kind.SCALAR ? null : structure);
			var converter = getColumnValueConverter(c);
			c.setConverter(converter).setFormatter(converter);
		}
		return true;
	}

	@Override
	public String normalizeDataTypeName(final String typeName) {
		return typeName == null ? null : typeName.strip();
	}

	@Override
	public String getSelectDummyTableName() {
		// Literal SELECTs need no FROM clause, including per-row UNION branches.
		return null;
	}

	@Override
	public Optional<TypeInformation> matchDbType(final DataType hint, final String expression, final Long length,
			final Integer scale) {
		if (expression == null || expression.isBlank())
			return super.matchDbType(hint, expression, length, scale);
		ClickHouseTypes.validate(expression);
		String base = ClickHouseTypes.scalarType(expression);
		DataType type = switch (base) {
		case "String" -> DataType.VARBINARY;
		case "Bool" -> DataType.BOOLEAN;
		case "Int8" -> DataType.TINYINT;
		case "Int16" -> DataType.SMALLINT;
		case "Int32" -> DataType.INT;
		case "Int64" -> DataType.BIGINT;
		case "Int128" -> DataType.HUGEINT;
		case "UInt8" -> DataType.UTINYINT;
		case "UInt16" -> DataType.USMALLINT;
		case "UInt32" -> DataType.UINT;
		case "UInt64" -> DataType.UBIGINT;
		case "Float32" -> DataType.REAL;
		case "Float64" -> DataType.DOUBLE;
		case "Date" -> DataType.DATE;
		case "DateTime64" -> DataType.TIMESTAMP_WITH_TIMEZONE;
		case "Decimal" -> DataType.DECIMAL;
		case "UUID" -> DataType.UUID;
		default -> DataType.OTHER;
		};
		TypeInformation info = new TypeInformation();
		info.setDbDataType(getDbDataTypes().getDbType(type));
		info.setDataTypeName(expression);
		var decimal = java.util.regex.Pattern
				.compile(".*Decimal\\(\\s*(\\d+)\\s*,\\s*(\\d+)\\s*\\).*", java.util.regex.Pattern.DOTALL)
				.matcher(expression);
		if (type == DataType.DECIMAL && decimal.matches()) {
			info.setLength(Long.valueOf(decimal.group(1)));
			info.setScale(Integer.valueOf(decimal.group(2)));
		}
		if (length != null)
			info.setLength(length);
		if (scale != null)
			info.setScale(scale);
		return Optional.of(info);
	}

	@Override
	public DbDataType<?> getDbDataType(final DataTypeLengthProperties<?> column) {
		// Keep native JDBC values (BigInteger, arrays, maps, temporal objects)
		// intact rather than narrowing them through a broad JDBC type.
		if (column.getDataTypeName() != null)
			return getDbDataTypes().getDbType(DataType.OTHER);
		return super.getDbDataType(column);
	}

	@Override
	public dev.sqlapp.data.converter.Converter<?> getColumnValueConverter(final Column column) {
		if (column.getDataType() == DataType.OTHER)
			return new dev.sqlapp.data.db.dialect.clickhouse.util.ClickHouseNativeBinaryConverter(
					column.getDataTypeName());
		if (column.getDataType() == DataType.VARBINARY)
			return new dev.sqlapp.data.converter.HexBinaryConverter();
		return new dev.sqlapp.data.db.dialect.clickhouse.util.ClickHouseScalarConverter(column.getDataType());
	}

	/** Reads one database without changing the connection's current database. */
	public Schema readSchema(final Connection connection, final String database) throws SQLException {
		String name = database;
		if (name == null || name.isBlank()) {
			try (var statement = connection.createStatement();
					var rs = statement.executeQuery("SELECT currentDatabase()")) {
				if (!rs.next())
					throw new SQLException("ClickHouse currentDatabase() returned no row");
				name = rs.getString(1);
			}
		}
		final var reader = getCatalogReader().getSchemaReader();
		reader.setSchemaName(name);
		final var schemas = reader.getAllFull(connection);
		if (schemas.size() != 1)
			throw new SQLException("Expected one ClickHouse database: " + name + "; found " + schemas.size());
		return schemas.getFirst();
	}

	@Override
	public String getProductName() {
		return "ClickHouse";
	}

	@Override
	public String getSimpleName() {
		return "clickhouse";
	}

	@Override
	public dev.sqlapp.jdbc.sql.SqlLexicalSettings getSqlLexicalSettings() {
		return dev.sqlapp.jdbc.sql.SqlLexicalSettings.builder()
				.backslashEscapes(true)
				.doubleQuoteBackslashEscapes(true)
				.backtickBackslashEscapes(true)
				.backtickQuotedIdentifiers(true)
				.hashLineComments(true)
				.build();
	}

	@Override
	protected dev.sqlapp.data.db.dialect.TableMigration.Result convertTableForMigration(
			dev.sqlapp.data.schemas.Table source, dev.sqlapp.data.schemas.Table remapped, Dialect sourceDialect,
			java.util.Map<String, String> settings) {
		return dev.sqlapp.data.db.dialect.clickhouse.util.ClickHouseTableMigration.convert(source, remapped,
				sourceDialect, this, settings);
	}

	@Override
	public boolean supportsTableMigration() {
		return true;
	}

	@Override
	public Column projectMigrationSourceColumn(Column source, java.util.Map<String, String> settings) {
		if (!settings.keySet().stream().allMatch("stringType"::equals))
			throw new IllegalArgumentException("Unknown ClickHouse source option");
		String mode = settings.getOrDefault("stringType", "BINARY");
		if (!java.util.Set.of("BINARY", "TEXT").contains(mode))
			throw new IllegalArgumentException("stringType must be BINARY or TEXT");
		Column result = source.clone();
		String nativeType = source.getDataTypeName();
		if (mode.equals("TEXT") && java.util.Set
				.of("String", "Nullable(String)", "LowCardinality(String)", "LowCardinality(Nullable(String))")
				.contains(java.util.Objects.toString(nativeType, ""))) {
			result.setDataType(DataType.LONGVARCHAR).setLength((Long) null);
			SchemaProperties.DATA_TYPE_NAME.setValue(result, nativeType);
			result.getSpecifics().put("clickhouse.string_text", "true");
			var converter = getColumnValueConverter(result);
			result.setConverter(converter).setFormatter(converter);
		}
		return result;
	}

	@Override
	public CatalogReader getCatalogReader() {
		return new ClickHouseCatalogReader(this);
	}

	@Override
	public SqlFactoryRegistry createSqlFactoryRegistry() {
		return new ClickHouseSqlFactoryRegistry(this);
	}

	@Override
	public ClickHouseSqlBuilder createSqlBuilder() {
		return new ClickHouseSqlBuilder(this);
	}

	@Override
	protected SqlScriptSyntax createSqlScriptSyntax() {
		return new SqlScriptSyntax(this, () -> new ClickHouseSqlSplitter(this));
	}

	/**
	 * Backquoted names, always quoted, with backslash escapes; unquoted names keep
	 * their case.
	 */
	@Override
	protected IdentifierSyntax createIdentifierSyntax() {
		return new IdentifierSyntax('`', '`', DefaultCase.NonConvert, true) {
			@Override
			public boolean needQuote(final String name) {
				return name != null && !isQuoted(name);
			}

			@Override
			protected String doQuote(final String name) {
				return "`" + name.replace("\\", "\\\\").replace("`", "\\`") + "`";
			}

			@Override
			public String unquote(final String name) {
				return isQuoted(name) ? name.substring(1, name.length() - 1).replace("\\`", "`").replace("\\\\", "\\")
						: name;
			}
		};
	}

	@Override
	public boolean supportsCatalog() {
		return false;
	}

	@Override
	public String defaultSchema() {
		return "default";
	}

	@Override
	public String[] getSystemSchema() {
		return new String[] { "system", "information_schema", "INFORMATION_SCHEMA" };
	}

	/**
	 * Backslash escapes in string literals; column values use ClickHouse typed
	 * literals, and native binary values are read through {@code RowBinary}.
	 */
	@Override
	protected LiteralSyntax createLiteralSyntax() {
		return new LiteralSyntax(this) {
			@Override
			public String toStringLiteral(final String value) {
				return "'" + value.replace("\\", "\\\\").replace("'", "\\'").replace("\n", "\\n").replace("\r", "\\r")
						.replace("\t", "\\t").replace("\0", "\\0") + "'";
			}

			@Override
			public String getSqlValueDefinition(final Column column, final Object value) {
				String type = createSqlBuilder().addTypeDefinition(column).toString();
				if (column.getDataType() == DataType.OTHER && value instanceof byte[] bytes) {
					var codec = dev.sqlapp.data.db.dialect.clickhouse.util.ClickHouseNativeBinaryCodec.payload(type,
							bytes);
					return "(SELECT _sqlapp_native_value FROM format('RowBinary', "
							+ dev.sqlapp.data.db.dialect.clickhouse.util.ClickHouseNativeBinaryCodec.structure(type)
							+ ", unhex('" + java.util.HexFormat.of().formatHex(codec) + "')))";
				}
				return ClickHouseLiterals.literal(value, type, ClickHouse.this);
			}
		};
	}

	@Override
	public boolean supportsLimitOffset() {
		return true;
	}

	@Override
	public boolean supportsIdentity() {
		return false;
	}

	@Override
	public boolean supportsSequence() {
		return false;
	}

	@Override
	public boolean supportsMerge() {
		return false;
	}

	@Override
	public boolean supportsDropCascade() {
		return false;
	}

	@Override
	public boolean supportsColumnFormula() {
		return true;
	}

	@Override
	public boolean isDdlRollbackable() {
		return false;
	}

	@Override
	public boolean isRepeatableReadSnapshotIsolation() {
		return false;
	}

	@Override
	public boolean supportsJdbcTableMetadata() {
		return false;
	}

	@Override
	public String getCurrentDateFunction() {
		return "today()";
	}

	@Override
	public String getCurrentDateTimeFunction() {
		return "now64(9)";
	}

	@Override
	public String getCurrentTimestampFunction() {
		return "now64(9)";
	}

	@Override
	public String getCurrentTimestampWithTimeZoneFunction() {
		return "now64(9, 'UTC')";
	}

	@Override
	public dev.sqlapp.data.db.maintenance.partition.PartitionInspector createPartitionInspector() {
		return new dev.sqlapp.data.db.dialect.clickhouse.partition.ClickHousePartitionInspector();
	}

	@Override
	public dev.sqlapp.data.db.slowquery.SlowQueryReader createSlowQueryReader() {
		return new dev.sqlapp.data.db.dialect.clickhouse.slowquery.ClickHouseSlowQueryReader();
	}

	@Override
	public dev.sqlapp.data.db.maintenance.partition.PartitionDdlFactory createPartitionDdlFactory() {
		return new dev.sqlapp.data.db.dialect.clickhouse.partition.ClickHousePartitionDdlFactory(this);
	}

	@Override
	public dev.sqlapp.data.db.maintenance.partition.PartitionApplySupport createPartitionApplySupport() {
		return new dev.sqlapp.data.db.dialect.clickhouse.partition.ClickHousePartitionApplySupport();
	}

	/**
	 * {@code String} has no length; {@code FixedString(n)}, used for
	 * {@code CHAR(n)}, counts bytes.
	 */
	@Override
	public dev.sqlapp.data.db.dialect.CharacterLengthSupport getCharacterLengthSupport(
			final dev.sqlapp.data.db.datatype.DataType dataType) {
		return dataType == dev.sqlapp.data.db.datatype.DataType.CHAR
				? dev.sqlapp.data.db.dialect.CharacterLengthSupport.BYTES
				: dev.sqlapp.data.db.dialect.CharacterLengthSupport.CHARACTERS;
	}
}
