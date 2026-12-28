/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.databricks;

import dev.sqlapp.data.db.dialect.*;
import dev.sqlapp.data.db.metadata.CatalogReader;
import dev.sqlapp.data.db.sql.NativeUpsertStrategy;
import dev.sqlapp.data.db.sql.SqlFactoryRegistry;
import dev.sqlapp.jdbc.sql.count.CountSqlSyntax;
import dev.sqlapp.data.db.dialect.databricks.metadata.DatabricksCatalogReader;
import dev.sqlapp.data.db.dialect.databricks.sql.DatabricksSqlFactoryRegistry;
import dev.sqlapp.data.db.dialect.databricks.util.DatabricksSqlBuilder;

/** Conservative Databricks SQL / Runtime 10.4 LTS+ Unity Catalog baseline. */
public class Databricks extends Dialect {
	private static final long serialVersionUID = 1L;

	public Databricks() {
		super(null);
	}

	private Integer serverMajor;
	private Integer serverMinor;
	private boolean sqlWarehouse;

	@Override
	public boolean equals(Object other) {
		if (!super.equals(other))
			return false;
		Databricks that = (Databricks) other;
		return sqlWarehouse == that.sqlWarehouse && java.util.Objects.equals(serverMajor, that.serverMajor)
				&& java.util.Objects.equals(serverMinor, that.serverMinor);
	}

	@Override
	public int hashCode() {
		return java.util.Objects.hash(getClass(), sqlWarehouse, serverMajor, serverMinor);
	}

	@Override
	public int compareTo(Dialect other) {
		if (!(other instanceof Databricks that))
			return super.compareTo(other);
		int result = Boolean.compare(sqlWarehouse, that.sqlWarehouse);
		if (result == 0)
			result = Integer.compare(identityMajor(), that.identityMajor());
		if (result == 0)
			result = Integer.compare(identityMinor(), that.identityMinor());
		if (result == 0)
			result = getClass().getName().compareTo(that.getClass().getName());
		if (result == 0)
			result = Boolean.compare(serverMajor != null, that.serverMajor != null);
		return result;
	}

	private int identityMajor() {
		return serverMajor != null ? serverMajor
				: this instanceof Databricks18_2 ? 18
						: this instanceof Databricks14_1 ? 14
								: this instanceof Databricks13_3 ? 13 : this instanceof Databricks11_3 ? 11 : 10;
	}

	private int identityMinor() {
		return serverMinor != null ? serverMinor
				: this instanceof Databricks18_2 ? 2
						: this instanceof Databricks14_1 ? 1
								: this instanceof Databricks13_3 || this instanceof Databricks11_3 ? 3 : 4;
	}

	/**
	 * Creates a connection-specific profile from current_version, never JDBC
	 * product versions.
	 */
	public static Databricks fromServerVersion(String version, boolean warehouse) {
		if (version == null)
			throw new IllegalArgumentException("Databricks server version is required");
		String text = version.strip();
		var m = java.util.regex.Pattern.compile("^(\\d+)\\.(\\d+).*").matcher(text);
		int major, minor;
		if (m.matches()) {
			major = Integer.parseInt(m.group(1));
			minor = Integer.parseInt(m.group(2));
		} else {
			var unified = java.util.regex.Pattern.compile("(?i)^(\\d+)(?:\\s+LTS|\\.x(?:-scala\\d+\\.\\d+)?)?$")
					.matcher(text);
			if (warehouse || !unified.matches())
				throw new IllegalArgumentException("Unrecognized Databricks server version: " + text);
			major = Integer.parseInt(unified.group(1));
			if (major < 18 || major >= 2000)
				throw new IllegalArgumentException("Unified Databricks Runtime versions require major 18 or later");
			// 18 LTS is API spark_version 18.3.x; 19+ uses a major-only lifecycle.
			// Canonical numeric identity preserves capabilities through existing Schema
			// XML.
			minor = major == 18 ? 3 : 0;
		}
		Databricks d;
		if (warehouse)
			d = major > 2026 || major == 2026 && minor >= 46 ? new Databricks18_2()
					: major >= 2025 ? new Databricks14_1() : new Databricks();
		else if (major > 18 || major == 18 && minor >= 2)
			d = new Databricks18_2();
		else if (major > 14 || major == 14 && minor >= 1)
			d = new Databricks14_1();
		else if (major > 13 || major == 13 && minor >= 3)
			d = new Databricks13_3();
		else if (major > 11 || major == 11 && minor >= 3)
			d = new Databricks11_3();
		else if (major > 10 || major == 10 && minor >= 4)
			d = new Databricks();
		else
			return DialectHolder.defaultDialect;
		d.serverMajor = major;
		d.serverMinor = minor;
		d.sqlWarehouse = warehouse;
		if (d.supportsTime())
			d.registerTimeDataType();
		if (d.supportsSpatial())
			d.registerSpatialDataTypes();
		return d;
	}

	/**
	 * Canonical exported identity allows offline Schema XML to resolve the same
	 * capability profile.
	 */
	public void applyProductInfo(dev.sqlapp.data.schemas.properties.ProductProperties<?> info) {
		info.setProductName(sqlWarehouse ? "Databricks SQL" : "Databricks");
		info.setProductMajorVersion(serverMajor);
		info.setProductMinorVersion(serverMinor);
		info.setProductRevision(null);
	}

	@Override
	protected void registerDataType() {
		var types = getDbDataTypes();
		types.addTinyInt(t -> {
		});
		types.addSmallInt(t -> {
		});
		types.addInt();
		types.addBigInt(t -> {
		});
		types.addBoolean();
		types.addIntervalYear(this::configureInterval);
		types.addIntervalMonth(this::configureInterval);
		types.addIntervalYearToMonth(this::configureInterval);
		types.addIntervalDay(this::configureInterval);
		types.addIntervalHour(this::configureInterval);
		types.addIntervalMinute(this::configureInterval);
		types.addIntervalSecond(this::configureInterval);
		types.addIntervalDayToHour(this::configureInterval);
		types.addIntervalDayToMinute(this::configureInterval);
		types.addIntervalDayToSecond(this::configureInterval);
		types.addIntervalHourToMinute(this::configureInterval);
		types.addIntervalHourToSecond(this::configureInterval);
		types.addIntervalMinuteToSecond(this::configureInterval);
		types.addReal("FLOAT", t -> {
		});
		types.addDouble("DOUBLE", t -> {
		});
		types.addDecimal("DECIMAL",
				t -> t.setDefaultPrecision(10).setDefaultScale(0).setMaxPrecision(38).setMaxScale(38)
						.setJdbcTypeHandler(new dev.sqlapp.data.db.dialect.databricks.util.DatabricksDecimalHandler()));
		types.addVarchar("STRING", Integer.MAX_VALUE, t -> t.setCreateFormat("STRING"));
		types.addVarBinary("BINARY", Integer.MAX_VALUE, t -> t.setCreateFormat("BINARY").setLiteral("X'", "'")
				.setJdbcTypeHandler(new dev.sqlapp.data.db.dialect.databricks.util.DatabricksBinaryHandler()));
		types.addDate(t -> t.setLiteral("DATE '", "'").setConverter(new dev.sqlapp.data.converter.DefaultConverter())
				.setJdbcTypeHandler(new dev.sqlapp.data.db.dialect.databricks.util.DatabricksTemporalHandler(
						dev.sqlapp.data.db.dialect.databricks.util.DatabricksTemporalHandler.Kind.DATE)));
		types.register(new dev.sqlapp.data.db.dialect.databricks.util.DatabricksJsonType());
		types.addTimestampWithTimeZone("TIMESTAMP",
				t -> t.setCreateFormat("TIMESTAMP").setDefaultPrecision(6).setMaxPrecision(6)
						.setConverter(new dev.sqlapp.data.converter.DefaultConverter())
						.setJdbcTypeHandler(new dev.sqlapp.data.db.dialect.databricks.util.DatabricksTemporalHandler(
								dev.sqlapp.data.db.dialect.databricks.util.DatabricksTemporalHandler.Kind.INSTANT)));
	}

	private void configureInterval(dev.sqlapp.data.db.datatype.DbDataType<?> type) {
		type.setCreateFormat(type.getDataType().name().replace('_', ' '));
		if (type instanceof dev.sqlapp.data.db.datatype.PrecisionProperties<?> precision)
			precision.setDefaultPrecision(18);
		type.setColumnTypeMatcher(new dev.sqlapp.data.db.datatype.util.RegexColumnTypeMatcher(
				type.getDataType().name().replace("_", "\\s+")));
		type.setConverter(new dev.sqlapp.data.converter.IntervalValueConverter());
		type.setJdbcTypeHandler(
				new dev.sqlapp.data.db.dialect.databricks.util.DatabricksIntervalHandler(type.getDataType()));
	}

	@Override
	public String getProductName() {
		return "Databricks";
	}

	@Override
	public String getSimpleName() {
		return "databricks";
	}

	@Override
	public boolean supportsCatalog() {
		return true;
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
				.backslashEscapes(true)
				.doubleQuoteBackslashEscapes(true)
				.dollarQuotedStrings(true)
				.backtickQuotedIdentifiers(true)
				.nestedBlockComments(true)
				.build();
	}

	@Override
	public boolean supportsValues() {
		return true;
	}

	@Override
	public boolean supportsIdentity() {
		return true;
	}

	public boolean supportsConstraintMetadata() {
		return false;
	}

	/** PK/FK catalog views predate support for generating their DDL. */
	public boolean supportsClustering() {
		return false;
	}

	public boolean supportsAutomaticClustering() {
		if (serverMajor == null)
			return false;
		return sqlWarehouse ? serverMajor > 2026 || serverMajor == 2026 && serverMinor >= 46
				: serverMajor > 15 || serverMajor == 15 && serverMinor >= 4;
	}

	/** VARIANT schema support; typed value transport is intentionally separate. */
	public boolean supportsVariantMetadata() {
		if (serverMajor == null)
			return false;
		return sqlWarehouse ? serverMajor > 2026 || serverMajor == 2026 && serverMinor >= 46
				: serverMajor > 15 || serverMajor == 15 && serverMinor >= 3;
	}

	/** Conservative numeric Runtime and live-verified SQL Warehouse boundary. */
	private void registerTimeDataType() {
		getDbDataTypes().addTime(t -> t.setDefaultPrecision(6).setMaxPrecision(6)
				.setConverter(new dev.sqlapp.data.converter.DefaultConverter())
				.setJdbcTypeHandler(new dev.sqlapp.data.db.dialect.databricks.util.DatabricksTimeHandler()));
	}

	public boolean supportsTime() {
		if (serverMajor == null)
			return false;
		return sqlWarehouse ? serverMajor > 2026 || serverMajor == 2026 && serverMinor >= 46
				: serverMajor > 18 || serverMajor == 18 && serverMinor >= 3;
	}

	public boolean supportsSpatial() {
		if (serverMajor == null)
			return false;
		return sqlWarehouse ? serverMajor > 2026 || serverMajor == 2026 && serverMinor >= 46
				: serverMajor > 17 || serverMajor == 17 && serverMinor >= 1;
	}

	private void registerSpatialDataTypes() {
		getDbDataTypes().addGeometry(t -> t
				.setColumnTypeMatcher(new dev.sqlapp.data.db.datatype.util.RegexColumnTypeMatcher(
						"GEOMETRY(?:\\s*\\(\\s*(?:[0-9]+|ANY)\\s*\\))?",
						(match, info) -> info.setDataTypeName(match.group())))
				.setConverter(new dev.sqlapp.data.converter.DefaultConverter())
				.setJdbcTypeHandler(new dev.sqlapp.data.db.dialect.databricks.util.DatabricksSpatialHandler(false)));
		getDbDataTypes().addGeography(t -> t
				.setColumnTypeMatcher(new dev.sqlapp.data.db.datatype.util.RegexColumnTypeMatcher(
						"GEOGRAPHY(?:\\s*\\(\\s*(?:[0-9]+|ANY)\\s*\\))?",
						(match, info) -> info.setDataTypeName(match.group())))
				.setConverter(new dev.sqlapp.data.converter.DefaultConverter())
				.setJdbcTypeHandler(new dev.sqlapp.data.db.dialect.databricks.util.DatabricksSpatialHandler(true)));
	}

	public boolean supportsKeyConstraints() {
		return false;
	}

	/**
	 * Informational UNIQUE constraints require Runtime 18.2+ or a verified SQL
	 * Warehouse.
	 */
	public boolean supportsUniqueConstraints() {
		return false;
	}

	public boolean supportsMaterializedViewMetadata() {
		return false;
	}

	@Override
	public boolean supportsColumnFormula() {
		return true;
	}

	@Override
	public boolean supportsSequence() {
		return false;
	}

	@Override
	public boolean isDdlRollbackable() {
		return false;
	}

	/**
	 * Backquoted names, always quoted.
	 */
	@Override
	protected IdentifierSyntax createIdentifierSyntax() {
		return new IdentifierSyntax('`', '`', DefaultCase.NonConvert, false) {
			@Override
			public boolean needQuote(final String name) {
				return name != null && !name.isEmpty() && !isQuoted(name);
			}

			/** A catalog-qualified name also needs a schema. */
			@Override
			public String getObjectFullName(final String catalog, final String schema, final String object) {
				if (catalog != null && !catalog.isEmpty() && (catalog.isBlank() || schema == null || schema.isBlank()))
					throw new IllegalArgumentException(
							"Databricks catalog-qualified objects require a schema: " + catalog + "." + object);
				return super.getObjectFullName(catalog, schema, object);
			}
		};
	}

	@Override
	public CatalogReader getCatalogReader() {
		return new DatabricksCatalogReader(this);
	}

	@Override
	public SqlFactoryRegistry createSqlFactoryRegistry() {
		return new DatabricksSqlFactoryRegistry(this);
	}

	@Override
	public DatabricksSqlBuilder createSqlBuilder() {
		return new DatabricksSqlBuilder(this);
	}

	@Override
	protected SqlScriptSyntax createSqlScriptSyntax() {
		return new SqlScriptSyntax(this,
				() -> new dev.sqlapp.data.db.dialect.databricks.util.DatabricksSqlSplitter(this));
	}

	@Override
	public dev.sqlapp.jdbc.sql.JdbcHandler createJdbcHandler(dev.sqlapp.jdbc.sql.node.SqlNode node) {
		var handler = super.createJdbcHandler(node);
		handler.setDialect(this);
		return handler;
	}

	@Override
	public dev.sqlapp.jdbc.sql.JdbcHandler createJdbcHandler(dev.sqlapp.jdbc.sql.node.SqlNode node,
			dev.sqlapp.jdbc.sql.ResultSetNext resultSetHandler) {
		var handler = super.createJdbcHandler(node, resultSetHandler);
		handler.setDialect(this);
		return handler;
	}

	@Override
	public String normalizeDataTypeName(String type) {
		return type == null ? null : type.strip();
	}

	@Override
	public boolean setDbType(String type, Long length, Integer scale,
			dev.sqlapp.data.schemas.properties.DataTypeLengthProperties<?> column) {
		if (type != null && type.stripLeading().matches("(?is)GEO(?:METRY|GRAPHY)\\b.*")) {
			if (!supportsSpatial())
				return false;
			if (length != null || scale != null)
				throw new IllegalArgumentException("Spatial SRID belongs in dataTypeName");
			column.setDataType(type.stripLeading().toUpperCase(java.util.Locale.ROOT).startsWith("GEOGRAPHY")
					? dev.sqlapp.data.db.datatype.DataType.GEOGRAPHY
					: dev.sqlapp.data.db.datatype.DataType.GEOMETRY);
			if (column instanceof dev.sqlapp.data.schemas.Column c)
				c.setDialect(this).setConverter(new dev.sqlapp.data.converter.DefaultConverter())
						.setFormatter(new dev.sqlapp.data.converter.DefaultConverter());
			column.setDataTypeName(type);
			return true;
		}
		if (type != null && type.stripLeading().toUpperCase(java.util.Locale.ROOT).startsWith("INTERVAL")) {
			var intervalType = dev.sqlapp.data.db.dialect.databricks.util.DatabricksIntervalHandler.type(type);
			if (intervalType == null || length != null
					|| scale != null && scale != (intervalType.name().endsWith("SECOND") ? 6 : 0))
				return false;
			column.setDataType(intervalType);
			column.setDataTypeName(type.strip());
			column.setLength(null);
			column.setScale(null);
			if (column instanceof dev.sqlapp.data.schemas.Column c)
				c.setDialect(this).setConverter(new dev.sqlapp.data.converter.IntervalValueConverter())
						.setFormatter(new dev.sqlapp.data.converter.IntervalValueConverter());
			return true;
		}
		if (dev.sqlapp.data.db.dialect.databricks.util.DatabricksTypes.json(type)
				|| "VARIANT".equalsIgnoreCase(type == null ? null : type.strip())) {
			dev.sqlapp.data.db.dialect.databricks.util.DatabricksTypes.validate(type);
			dev.sqlapp.data.db.dialect.databricks.util.DatabricksTypes.validate(type, this);
			if (column instanceof dev.sqlapp.data.schemas.Column c)
				c.setDialect(this);
			column.setDataType(dev.sqlapp.data.db.datatype.DataType.OTHER);
			column.setDataTypeName(type);
			return true;
		}
		if (type != null && type.strip().matches("(?i)TIME(?:\\s*\\(.*\\))?") && !supportsTime())
			return false;
		boolean matched = super.setDbType(type, length, scale, column);
		if (matched && column instanceof dev.sqlapp.data.schemas.Column c
				&& (c.getDataType() == dev.sqlapp.data.db.datatype.DataType.TIMESTAMP
						|| c.getDataType() == dev.sqlapp.data.db.datatype.DataType.TIMESTAMP_WITH_TIMEZONE
						|| c.getDataType() == dev.sqlapp.data.db.datatype.DataType.DATE
						|| c.getDataType() == dev.sqlapp.data.db.datatype.DataType.TIME))
			c.setConverter(new dev.sqlapp.data.converter.DefaultConverter())
					.setFormatter(new dev.sqlapp.data.converter.DefaultConverter());
		return matched;
	}

	/**
	 * Backslash escapes in string literals; native, spatial, temporal, interval and
	 * decimal values use their handlers' expressions.
	 */
	@Override
	protected LiteralSyntax createLiteralSyntax() {
		return new LiteralSyntax(this) {
			@Override
			public String getSqlValueDefinition(final dev.sqlapp.data.schemas.Column column, Object value) {
				if (column.getDataType() == dev.sqlapp.data.db.datatype.DataType.OTHER) {
					dev.sqlapp.data.db.dialect.databricks.util.DatabricksTypes.validate(column.getDataTypeName(),
							Databricks.this);
					String text = dev.sqlapp.data.db.dialect.databricks.util.DatabricksJsonHandler.prepareValue(value,
							column);
					return new dev.sqlapp.data.db.dialect.databricks.util.DatabricksJsonHandler()
							.writeExpression(text == null ? "NULL" : toStringLiteral(text), column);
				}
				if (column.getArrayDimension() > 0)
					throw new IllegalArgumentException("Supply a native ARRAY type expression");
				if (getDbDataType(column) == null)
					throw new IllegalArgumentException("No Databricks type mapping for " + column.getDataType());
				final var handler = getDbDataType(column).getJdbcTypeHandler();
				if (handler instanceof dev.sqlapp.data.db.dialect.databricks.util.DatabricksSpatialHandler h)
					return h.literal(value, column);
				if (handler instanceof dev.sqlapp.data.db.dialect.databricks.util.DatabricksTimeHandler h)
					return h.writeExpression(value == null ? "NULL" : toStringLiteral(h.encode(value, column)), column);
				if (handler instanceof dev.sqlapp.data.db.dialect.databricks.util.DatabricksIntervalHandler interval)
					return interval.literal(value, column);
				if (handler instanceof dev.sqlapp.data.db.dialect.databricks.util.DatabricksTemporalHandler h) {
					return h.writeExpression(value == null ? "NULL" : toStringLiteral(h.encode(value)), column);
				}
				if (handler instanceof dev.sqlapp.data.db.dialect.databricks.util.DatabricksDecimalHandler)
					value = dev.sqlapp.data.db.dialect.databricks.util.DatabricksDecimalHandler.exact(value, column);
				if (value != null && column.getDataType() != null && column.getDataType().isCharacter())
					return toStringLiteral(value.toString());
				return super.getSqlValueDefinition(column, value);
			}

			@Override
			public String toStringLiteral(final String value) {
				if (value == null)
					return null;
				return "'" + value.replace("\\", "\\\\").replace("'", "\\'").replace("\n", "\\n").replace("\r", "\\r")
						.replace("\t", "\\t").replace("\0", "\\0") + "'";
			}
		};
	}

	/**
	 * {@code STRING} has no length; {@code VARCHAR(n)} counts characters.
	 */
	@Override
	public dev.sqlapp.data.db.dialect.CharacterLengthSupport getCharacterLengthSupport(
			final dev.sqlapp.data.db.datatype.DataType dataType) {
		return dev.sqlapp.data.db.dialect.CharacterLengthSupport.CHARACTERS;
	}

	@Override
	public boolean supportsNonEnforcedConstraint(dev.sqlapp.data.schemas.Constraint constraint) {
		return constraint instanceof dev.sqlapp.data.schemas.UniqueConstraint || constraint instanceof dev.sqlapp.data.schemas.ForeignKeyConstraint;
	}
}
