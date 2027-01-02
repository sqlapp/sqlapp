/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core.
 *
 * sqlapp-core is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.data.db.dialect;

import static dev.sqlapp.data.db.datatype.DataType.BIGINT;
import static dev.sqlapp.data.db.datatype.DataType.DECIMAL;
import static dev.sqlapp.data.db.datatype.DataType.INT;
import static dev.sqlapp.data.db.datatype.DataType.SMALLINT;
import static dev.sqlapp.data.db.datatype.DataType.TINYINT;
import static dev.sqlapp.util.CommonUtils.LEN_2GB;
import static dev.sqlapp.util.CommonUtils.cast;
import static dev.sqlapp.util.CommonUtils.trim;
import static dev.sqlapp.util.DateUtils.truncateMillisecond;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;

import dev.sqlapp.config.SqlappConfig;
import dev.sqlapp.data.converter.ConvertObject;
import dev.sqlapp.data.converter.Converters;
import dev.sqlapp.data.converter.Converter;
import dev.sqlapp.data.converter.Formatter;
import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.datatype.DbDataType;
import dev.sqlapp.data.db.datatype.DbDataTypeCollection;
import dev.sqlapp.data.db.datatype.DefaultJdbcTypeHandler;
import dev.sqlapp.data.db.datatype.util.ColumnTypeMatcher;
import dev.sqlapp.data.db.datatype.util.RegexColumnTypeMatcher;
import dev.sqlapp.data.db.datatype.util.RegexColumnTypeMatcher.MatcherColumn;
import dev.sqlapp.data.db.datatype.util.SimpleColumnTypeMatcher;
import dev.sqlapp.data.db.datatype.util.TypeInformation;
import dev.sqlapp.data.db.dialect.jdbc.metadata.JdbcCatalogReader;
import dev.sqlapp.data.db.dialect.util.SqlSplitter;
import dev.sqlapp.data.db.metadata.CatalogReader;
import dev.sqlapp.data.db.metadata.MetadataReaderUtils;
import dev.sqlapp.data.db.sql.SimpleSqlFactoryRegistry;
import dev.sqlapp.data.db.sql.SqlFactoryRegistry;
import dev.sqlapp.data.db.sql.NativeUpsertStrategy;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.CascadeRule;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.DbCommonObject;
import dev.sqlapp.data.schemas.Domain;
import dev.sqlapp.data.schemas.Index;
import dev.sqlapp.data.schemas.IndexType;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.Sequence;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.properties.DataTypeLengthProperties;
import dev.sqlapp.jdbc.sql.CorrelationStrategy;
import dev.sqlapp.jdbc.sql.JdbcHandler;
import dev.sqlapp.jdbc.sql.ResultSetNext;
import dev.sqlapp.jdbc.sql.node.SqlNode;
import dev.sqlapp.util.AbstractSqlBuilder;
import dev.sqlapp.jdbc.sql.SqlLexicalSettings;
import dev.sqlapp.jdbc.sql.count.CountSqlSyntax;
import dev.sqlapp.util.CaseInsensitiveMap;
import dev.sqlapp.util.CommonUtils;
import dev.sqlapp.util.SqlBuilder;

/**
 * 標準的なDBのDialiect
 * 
 * @author satoh
 * 
 */
public class Dialect implements Comparable<Dialect> {
	/**
	 * Maps native MySQL-family TIMESTAMP to this dialect's registered instant type.
	 * A null default expression leaves current-time defaults for manual review.
	 */
	protected final ColumnMigration.Result migrateNativeTimestamp(final Column source, final int maxPrecision,
			final boolean fixedPrecision, final String currentTimeDefault) {
		if (source.getDataType() != DataType.TIMESTAMPVERSION
				|| !"TIMESTAMP".equalsIgnoreCase(source.getDataTypeName())) {
			return ColumnMigration.noRule(source, this);
		}
		return ColumnMigration.mapNativeTimestamp(source, this, maxPrecision, fixedPrecision, currentTimeDefault);
	}

	/**
	 * Whether declared table renames are generated for this database. A dialect
	 * returns true only when its rename SQL was run on a database or checked against
	 * the vendor documentation; a declared rename is an error everywhere else.
	 */
	public boolean supportsTableRename() {
		return false;
	}

	/**
	 * Default table conversion retains the remapped Schema without vendor changes.
	 */
	public boolean supportsTableMigration() {
		return false;
	}

	/**
	 * Default table conversion retains the remapped Schema without vendor changes.
	 */
	protected TableMigration.Result convertTableForMigration(final dev.sqlapp.data.schemas.Table source,
			final dev.sqlapp.data.schemas.Table remapped, final Dialect sourceDialect,
			final java.util.Map<String, String> settings) {
		if (!settings.isEmpty())
			throw new IllegalArgumentException("Table migration settings are unsupported by " + getProductName());
		return new TableMigration.Result(remapped.clone(), java.util.List.of());
	}

	/**
	 * Projects an explicitly configured source column without changing Reader
	 * defaults.
	 */
	public Column projectMigrationSourceColumn(final Column source, final java.util.Map<String, String> settings) {
		if (!settings.isEmpty())
			throw new IllegalArgumentException("Source migration settings are unsupported by " + getProductName());
		return source.clone();
	}

	/**
	 * Target-specific type rules used only by explicit column migration. Without a
	 * rule the result reports that no rule exists.
	 */
	protected ColumnMigration.Result convertColumnForMigration(final Column source) {
		return ColumnMigration.noRule(source, this);
	}

	/**
	 * How this dialect keeps a length of the character type that counts characters
	 * ({@link dev.sqlapp.data.schemas.CharacterSemantics#Char}). Dialects override
	 * this to state the unit of their lengths; {@link CharacterLengths} uses it
	 * when a Schema is created on another product.
	 *
	 * @param dataType {@link DataType#CHAR} or {@link DataType#VARCHAR}
	 * @return the support; {@link CharacterLengthSupport#UNKNOWN} by default
	 */
	public CharacterLengthSupport getCharacterLengthSupport(final DataType dataType) {
		return CharacterLengthSupport.UNKNOWN;
	}

	/**
	 * Unit of a length declared without a unit on this dialect.
	 *
	 * @param dataType {@link DataType#CHAR} or {@link DataType#VARCHAR}
	 * @return {@code Char} when lengths count characters, {@code Byte} when they
	 *         count bytes, {@code null} when a database setting decides or the unit
	 *         is not known
	 */
	public dev.sqlapp.data.schemas.CharacterSemantics getDefaultCharacterSemantics(final DataType dataType) {
		switch (getCharacterLengthSupport(dataType)) {
		case CHARACTERS:
			return dev.sqlapp.data.schemas.CharacterSemantics.Char;
		case NATIONAL_TYPES:
		case BYTES:
			return dev.sqlapp.data.schemas.CharacterSemantics.Byte;
		default:
			return null;
		}
	}

	/**
	 * Marks a {@code CHAR} or {@code VARCHAR} column so that this dialect declares
	 * its length in characters. Called only when
	 * {@link #getCharacterLengthSupport(DataType)} is
	 * {@link CharacterLengthSupport#DECLARED_UNIT}. The default records
	 * {@code Char} semantics, which the SQL builder writes when the data type
	 * supports both units.
	 *
	 * @param column the column to change
	 */
	public void declareCharacterLength(final Column column) {
		column.setCharacterSemantics(dev.sqlapp.data.schemas.CharacterSemantics.Char);
	}

	/**
	 * Recognition and rendering of column default expressions for migration between
	 * dialects.
	 *
	 * @return default expression support of this dialect
	 */
	public dev.sqlapp.data.db.dialect.defaultvalue.DefaultExpressionSupport getDefaultExpressionSupport() {
		return new dev.sqlapp.data.db.dialect.defaultvalue.StandardDefaultExpressionSupport(this);
	}

	public static final String COLUMN_SIZE = "SIZE";
	public static final String COLUMN_PRECISION = "PRECISION";
	public static final String COLUMN_SCALE = "SCALE";
	public static final String COLUMN_DEFAULT_VALUE = "DEFAULT_VALUE";

	/**
	 * システム予約スキーマ
	 */
	private final String[] SYSTEM_SCHEMA = new String[] {};

	/**
	 * デフォルトのDBの製品名
	 */
	public static final String DefaultDbType = "Standard";
	/**
	 * データ型のコレクション
	 */
	private final DbDataTypeCollection dbDataTypes = new DbDataTypeCollection();

	/**
	 * インデックスタイプ名のコレクション
	 */
	private final Map<String, IndexType> indexTypeNameMap = new CaseInsensitiveMap<IndexType>();

	/**
	 * コンストラクタ
	 */
	protected Dialect(final Supplier<Dialect> nextVersionDialectSupplier) {
		registerDataType();
		this.nextVersionDialectSupplier = nextVersionDialectSupplier;
	}

	/**
	 * Options required to recreate this dialect from a persisted Schema model. The
	 * default dialect has no options.
	 */
	public Map<String, String> getDialectOptions() {
		return Map.of();
	}

	/**
	 * Runs one catalog query of a metadata reader. The default runs it on the
	 * connection as it is. A dialect whose catalog queries need a session setting
	 * or a different spelling on some databases overrides this: it may give the
	 * query a wrapping connection, and must leave the caller's connection as it
	 * found it.
	 *
	 * @param connection the connection the reader was given
	 * @param query      the query, run on the connection it is passed
	 * @return the result of the query
	 */
	public <T> T withMetadataConnection(final java.sql.Connection connection,
			final java.util.function.Function<java.sql.Connection, T> query) {
		return query.apply(connection);
	}

	/**
	 * The JDBC metadata of a connection, for callers that read tables, columns
	 * and keys through {@link java.sql.DatabaseMetaData}. The default is
	 * {@link java.sql.Connection#getMetaData()}. A dialect whose driver's
	 * metadata queries fail on some databases overrides this to run them with
	 * the session settings they need.
	 *
	 * @param connection the connection
	 * @return its metadata
	 * @throws java.sql.SQLException when the driver gives no metadata
	 */
	public java.sql.DatabaseMetaData getJdbcMetaData(final java.sql.Connection connection)
			throws java.sql.SQLException {
		return connection.getMetaData();
	}

	/**
	 * The product identity a Schema model read through this dialect records, so
	 * that Schema XML resolves back to this dialect without a connection. Metadata
	 * readers keep using the reported identity.
	 * <p>
	 * The default records the identity the JDBC driver reports when it resolves
	 * back to this dialect. A derived product whose driver reports its upstream
	 * database (for example {@code PostgreSQL} for YugabyteDB) does not; the
	 * default then records {@link #getProductName()} with the reported version when
	 * that resolves back to this dialect. A product whose explicit resolution takes
	 * a release that the driver does not report overrides this.
	 *
	 * @param reported the identity the JDBC driver reports
	 * @return the identity to record
	 */
	public dev.sqlapp.data.schemas.ProductVersionInfo getRecordedProductVersionInfo(
			final dev.sqlapp.data.schemas.ProductVersionInfo reported) {
		if (reported == null || reported.getName() == null || reported.getMajorVersion() == null
				|| getProductName() == null || getProductName().equalsIgnoreCase(reported.getName())
				|| sameDialect(resolveExplicitly(reported))) {
			return reported;
		}
		final dev.sqlapp.data.schemas.ProductVersionInfo own = new dev.sqlapp.data.schemas.ProductVersionInfo()
				.setName(getProductName()).setMajorVersion(reported.getMajorVersion())
				.setMinorVersion(reported.getMinorVersion()).setRevision(reported.getRevision());
		return sameDialect(resolveExplicitly(own)) ? own : reported;
	}

	/**
	 * Whether a dialect resolved from an identity is this dialect. Classes are
	 * compared: dialect options are stored and restored separately.
	 */
	private boolean sameDialect(final Dialect resolved) {
		return resolved != null && resolved.getClass() == getClass();
	}

	private static Dialect resolveExplicitly(final dev.sqlapp.data.schemas.ProductVersionInfo version) {
		try {
			return DialectResolver.getInstance().getDialect(version.getName(), version.getMajorVersion(),
					version.getMinorVersion() == null ? 0 : version.getMinorVersion(), version.getRevision());
		} catch (final IllegalArgumentException e) {
			// The explicit form rejects this version; the identity is not usable.
			return null;
		}
	}

	/** Register the supported data types. */
	protected void registerDataType() {
		// CHAR
		getDbDataTypes().addChar(254);
		// VARCHAR
		getDbDataTypes().addVarchar(2000);
		// LONGVARCHAR
		getDbDataTypes().addLongVarchar(2000);
		// CLOB
		getDbDataTypes().addClob("CLOB", LEN_2GB);
		// NCHAR
		getDbDataTypes().addNChar(254);
		// NVARCHAR
		getDbDataTypes().addNVarchar(2000);
		// LONGNVARCHAR
		getDbDataTypes().addLongNVarchar(2000, type -> {
		});
		// NCLOB
		getDbDataTypes().addNClob(LEN_2GB, type -> {
		});
		// Blob
		getDbDataTypes().addBlob("BLOB", LEN_2GB, type -> {
		});
		// TINYINT
		getDbDataTypes().addTinyInt(type -> {
		});
		// SMALLINT
		getDbDataTypes().addSmallInt(type -> {
		});
		// INT
		getDbDataTypes().addInt();
		// BIGINT
		getDbDataTypes().addBigInt(type -> {
		});
		// REAL
		getDbDataTypes().addReal(type -> {
		});
		// Double
		getDbDataTypes().addDouble(type -> {
		});
		// Date
		getDbDataTypes().addDate(type -> {
			type.setDefaultValueLiteral(getCurrentDateFunction());
		});
		// Time
		getDbDataTypes().addTime(type -> {
			type.setDefaultValueLiteral(getCurrentTimeFunction());
		});
		// Timestamp
		getDbDataTypes().addTimestamp(type -> {
			type.setDefaultValueLiteral(getCurrentTimestampFunction());
		});
		// Decimal
		getDbDataTypes().addDecimal(type -> {
		});
		// Numeric
		getDbDataTypes().addNumeric(type -> {
		});
	}

	/**
	 * カラムに対応したDBのデータ型の詳細情報を取得します。型が見つからない場合は最も近い型を返します。
	 * 
	 * @param column カラム
	 * @return カラムに対応したDBのデータ型の詳細情報
	 */
	public DbDataType<?> getDbDataType(final DataTypeLengthProperties<?> column) {
		if (column.getDataType() != null && (column.getDataType().isOther() || column.getDataType().isDomain())) {
			if (column instanceof DbCommonObject) {
				final Schema schema = ((DbCommonObject<?>) column).getAncestor(Schema.class);
				if (schema != null) {
					final Domain domain = schema.getDomains().get(column.getDataTypeName());
					if (domain != null) {
						return getDbDataTypes().getDbType(domain.getDataType(), domain.getLength());
					}
				}
			}
		}
		return getDbDataTypes().getDbType(column.getDataType(), column.getLength());
	}

	/**
	 * Optional default row converter/formatter for a dialect's value
	 * representation. Explicit Column converters take precedence. Null preserves
	 * the shared default.
	 */
	public dev.sqlapp.data.converter.Converter<?> getColumnValueConverter(final Column column) {
		return null;
	}

	/**
	 * Returns the dialect's default usage semantics for a column or type-attribute
	 * Domain reference, or {@code null} when unknown or not established.
	 */
	public dev.sqlapp.data.schemas.DomainReferenceSemantics getDefaultDomainReferenceSemantics() {
		return null;
	}

	public boolean setDbType(final int sqlType, final String productDataType, final Long lengthOrPrecision,
			final Integer scale, final DataTypeLengthProperties<?> column) {
		return setDbType(DataType.valueOf(sqlType), productDataType, lengthOrPrecision, scale, column);
	}

	/**
	 * 最重要
	 * 
	 * @param productDataType
	 * @param lengthOrPrecision
	 * @param scale
	 * @param column
	 * @return
	 */
	public boolean setDbType(final String productDataType, final Long lengthOrPrecision, final Integer scale,
			final DataTypeLengthProperties<?> column) {
		return setDbType(null, productDataType, lengthOrPrecision, scale, column);
	}

	/**
	 * Normalizes a Schema column's native type expression. Override when type
	 * expressions contain case-sensitive identifiers or function names. Existing
	 * dialects retain the historical Schema normalization.
	 * 
	 * @param typeName native type expression
	 * @return normalized expression
	 */
	public String normalizeDataTypeName(final String typeName) {
		return typeName == null ? null : dev.sqlapp.data.schemas.SchemaUtils.normalizeDataType(typeName);
	}

	public boolean setDbType(final DataType dataType, final String productDataType, final Long lengthOrPrecision,
			final Integer scale, final DataTypeLengthProperties<?> column) {
		Optional<TypeInformation> op = matchDbType(dataType, productDataType, lengthOrPrecision, scale);
		if (op.isPresent()) {
			if (lengthOrPrecision != null) {
				op.get().setLength(lengthOrPrecision);
			}
			if (scale != null) {
				op.get().setScale(scale);
			}
			op.get().set(column);
		}
		return op.isPresent();
	}

	/**
	 * 条件と一致した型情報をかえします
	 * 
	 * @param productDataType   製品型情報
	 * @param lengthOrPrecision Length or Precision
	 * @param scale             Scale
	 * @return 条件と一致した型情報
	 */
	public Optional<TypeInformation> matchDbType(String productDataType, Long lengthOrPrecision, Integer scale) {
		return matchDbType(null, productDataType, lengthOrPrecision, scale);
	}

	/**
	 * 条件と一致した型情報をかえします
	 * 
	 * @param dataType          DataType
	 * @param productDataType   製品型情報
	 * @param lengthOrPrecision Length or Precision
	 * @param scale             Scale
	 * @return 条件と一致した型情報
	 */
	/**
	 * A precision taken from elsewhere (metadata, another database) that the type
	 * cannot hold, such as 14 for DATETIME2 (at most 7), becomes the type's
	 * maximum, which keeps as much of the value as the type allows during a
	 * migration. Length types are not limited here: they are replaced by a larger
	 * type instead.
	 */
	private static Long limitToMaxPrecision(final DbDataType<?> dbDataType, final Long precision) {
		if (precision != null && dbDataType instanceof dev.sqlapp.data.db.datatype.PrecisionProperties<?> properties) {
			final Integer max = properties.getMaxPrecision();
			if (max != null && precision > max) {
				return max.longValue();
			}
		}
		return precision;
	}

	public Optional<TypeInformation> matchDbType(final DataType dataType, String productDataType,
			Long lengthOrPrecision, Integer scale) {
		productDataType = normalize(productDataType);
		if (dataType != null && (dataType.isType() || dataType.isDomain() || dataType.isOther())) {
			DbDataType<?> dbDataType = this.getDbDataTypes().getDbType(dataType);
			TypeInformation typeInformation = new TypeInformation();
			typeInformation.setDbDataType(dbDataType);
			typeInformation.setDataTypeName(productDataType);
			return Optional.of(typeInformation);
		}
		Optional<TypeInformation> optional = getDbDataTypes().matchTypeInformation(productDataType, lengthOrPrecision);
		if (optional.isPresent()) {
			TypeInformation typeInformation = optional.get();
			if (typeInformation.getLength().isEmpty()
					|| (lengthOrPrecision != null && typeInformation.isSetDefaultLength())) {
				typeInformation.setLength(limitToMaxPrecision(typeInformation.getDbDataType(), lengthOrPrecision));
			}
			if (typeInformation.getScale().isEmpty() || (scale != null && typeInformation.isSetDefaultScale())) {
				typeInformation.setScale(scale);
			}
			return optional;
		}
		if (dataType == null) {
			TypeInformation typeInformation = createTypeInformation(DataType.OTHER, productDataType, lengthOrPrecision,
					scale);
			return Optional.of(typeInformation);
		}
		DbDataType<?> dbDataType = getDbDataTypes().getDbType(dataType);
		if (dbDataType == null) {
			TypeInformation typeInformation = createTypeInformation(DataType.OTHER, productDataType, lengthOrPrecision,
					scale);
			return Optional.of(typeInformation);
		}
		DataType sarrogation = dbDataType.getSizeSarrogation(lengthOrPrecision);
		if (sarrogation == null) {
			TypeInformation typeInformation = createTypeInformation(DataType.OTHER, productDataType, lengthOrPrecision,
					scale);
			return Optional.of(typeInformation);
		}
		dbDataType = getDbDataTypes().getDbType(sarrogation, lengthOrPrecision);
		TypeInformation typeInformation = new TypeInformation();
		typeInformation.setDbDataType(dbDataType);
		typeInformation.setDataTypeName(productDataType);
		return Optional.of(typeInformation);
	}

	private TypeInformation createTypeInformation(final DataType dataType, String productDataType,
			Long lengthOrPrecision, Integer scale) {
		TypeInformation typeInformation = new TypeInformation();
		typeInformation.setDataType(DataType.OTHER);
		typeInformation.setDataTypeName(productDataType);
		if (typeInformation.getLength().isEmpty()) {
			typeInformation.setLength(lengthOrPrecision);
		}
		if (typeInformation.getScale().isEmpty()) {
			typeInformation.setScale(scale);
		}
		return typeInformation;
	}

	protected ColumnTypeMatcher createColumnTypeMatcher(String... patterns) {
		return new SimpleColumnTypeMatcher(patterns);
	}

	protected ColumnTypeMatcher createRegexColumnTypeMatcher(String pattern, MatcherColumn... matcherColumns) {
		return new RegexColumnTypeMatcher(pattern, matcherColumns);
	}

	private String normalize(String dataTypeName) {
		String text = trim(dataTypeName);
		if (dev.sqlapp.data.schemas.SchemaUtils.isStructuredTypeExpression(text))
			return text;
		if (dev.sqlapp.data.schemas.SchemaUtils.isQuotedQualifiedTypeName(text)
				|| dev.sqlapp.data.schemas.SchemaUtils.isQuotedUserTypeName(text))
			return text;
		text = CommonUtils.unwrap(text, '"');
		return text.replaceAll("\s+", " ");
	}

	/**
	 * インデックスタイプ名とインデックスタイプの設定
	 * 
	 * @param name
	 * @param indexType
	 */
	protected void setIndexTypeName(final String name, final IndexType indexType) {
		indexTypeNameMap.put(name, indexType);
	}

	/**
	 * インデックスタイプ名とインデックスタイプの設定
	 * 
	 * @param name
	 * @param indexType
	 */
	protected void setIndexTypeName(final IndexType indexType) {
		indexTypeNameMap.put(indexType.getSqlValue(), indexType);
	}

	/**
	 * DB製品名
	 */
	public String getProductName() {
		return DefaultDbType;
	}

	/**
	 * 文字列の文字数（バイト数ではない）を返すSQL関数名。DDLリスク診断の実データ検査で使用します。
	 * 文字数を返すことを確認できたDialectだけがオーバーライドします。
	 * 
	 * @return 関数名。不明な場合は {@code null}
	 */
	public String getCharacterLengthFunction() {
		return null;
	}

	/**
	 * Character count SQL for a column, or {@code null} when it cannot be verified.
	 * The column is the source declaration; the expression is already quoted.
	 * Existing dialects retain their function-name implementation by default.
	 *
	 * @param column     source column, or null when its declaration is unavailable
	 * @param expression quoted column expression
	 * @return SQL that counts characters, never bytes
	 */
	public String getCharacterLengthExpression(final Column column, final String expression) {
		final String function = getCharacterLengthFunction();
		return function == null ? null : function + "(" + expression + ")";
	}

	/**
	 * DB製品名(シンプル名)
	 */
	public String getSimpleName() {
		return DefaultDbType.toLowerCase();
	}

	/**
	 * Offset句のサポート
	 */
	public boolean supportsLimitOffset() {
		return false;
	}

	/**
	 * Identityのサポート
	 */
	public boolean supportsIdentity() {
		return false;
	}

	/**
	 * IDENTITYカラム作成時の構文
	 * 
	 * @return IDENTITYカラム作成時の構文
	 */
	public String getIdentityColumnString() {
		return null;
	}

	/**
	 * SEQUENCEのサポート
	 */
	public boolean supportsSequence() {
		return false;
	}

	/**
	 * TABLE_NAME AS alias
	 */
	public boolean supportsTableNameAlias() {
		return true;
	}

	/**
	 * Syntax for automatic count conversion of an evaluated read query.
	 * <p>
	 * Returns null by default, meaning the dialect has no tested derived-table
	 * count wrapper and callers must supply an explicit count query. A dialect
	 * overrides this only after its wrapper, alias and count result type are
	 * verified.
	 * </p>
	 *
	 * @return the syntax, or null when automatic conversion is unsupported
	 */
	public CountSqlSyntax getCountSqlSyntax() {
		return null;
	}

	/**
	 * Lexical settings for SQL scanning (quotes, escapes and comments),
	 * independent of whether automatic count conversion is supported.
	 *
	 * @return non-null lexical settings; standard SQL by default
	 */
	public SqlLexicalSettings getSqlLexicalSettings() {
		return SqlLexicalSettings.standard();
	}

	/**
	 * Native UPSERT syntax generated by this dialect's {@link SqlType#MERGE}
	 * factory, for single-row insert-or-update by object mappings.
	 * <p>
	 * Returns null by default: the dialect has no verified native strategy, and
	 * callers must refuse UPSERT rather than emulate it. A dialect overrides this
	 * only after its MERGE factory output and version range have been checked.
	 * </p>
	 *
	 * @return the strategy, or null when native UPSERT is unsupported
	 */
	public NativeUpsertStrategy getNativeUpsertStrategy() {
		return null;
	}

	/**
	 * Whether inserting explicit values into an identity column requires a session
	 * setting (for example SQL Server {@code SET IDENTITY_INSERT}). Callers that
	 * cannot manage that setting must refuse explicit identity values.
	 */
	public boolean requiresSessionSettingForExplicitIdentityValues() {
		return false;
	}

	/**
	 * DOMAINのサポート
	 */
	public boolean supportsDomain() {
		return false;
	}

	/**
	 * VALUES句のサポート
	 * 
	 * @return VALUES句のサポート
	 */
	public boolean supportsValues() {
		return false;
	}

	/**
	 * DOMAIN制約時にカラムを示すキーワード
	 * 
	 * @return DOMAIN制約時にカラムを示すキーワード
	 */
	public String domainCheckConstraintColumnName() {
		return null;
	}

	/**
	 * Returns the default value expression used when an identity column is part of
	 * an INSERT. Dialects may vary this by the column's generation type.
	 *
	 * @param column identity column
	 * @return identity value expression, or {@code null} when the column must be
	 *         omitted
	 */
	public String getIdentityInsertDefaultValue(Column column) {
		return null;
	}

	/**
	 * IDENTITYのINSERT時のSELECT文
	 * 
	 * @return IDENTITYのINSERT時のSELECT文
	 */
	public String getIdentitySelectString() {
		return null;
	}

	public String getSequenceNextValString(final String sequenceName) {
		return null;
	}

	/**
	 * Merge文のサポート
	 * 
	 * @return Merge文のサポート
	 */
	public boolean supportsMerge() {
		return false;
	}

	/**
	 * CHAR,VARCHARよりもNCHAR,NVARCHARを推奨するか SQL Server対策
	 * 
	 * @return CHAR,VARCHARよりもNCHAR,NVARCHARを推奨するか
	 */
	public boolean recommendsNTypeChar() {
		return false;
	}

	/**
	 * Returns whether identity values may be allocated from the sequence associated
	 * with the identity column before a multi-row INSERT.
	 */
	public boolean supportsIdentitySequencePreallocation() {
		return false;
	}

	/**
	 * Returns whether values for a non-identity sequence-backed column may be
	 * allocated before a multi-row INSERT.
	 */
	public boolean supportsSequencePreallocation() {
		return false;
	}

	/** Maximum number of sequence values requested by a single JDBC query. */
	public int getSequenceQueryBatchSize() {
		return Integer.MAX_VALUE;
	}

	/** Expands values returned by a dialect-specific sequence reservation. */
	public List<Object> expandSequenceValues(final Sequence sequence, final List<Object> values, final int count) {
		return values;
	}

	/**
	 * Returns whether generated identity values require an explicitly associated
	 * sequence because the dialect cannot return all generated keys.
	 */
	public boolean requiresIdentitySequenceForGeneratedKeys() {
		return false;
	}

	/**
	 * Returns whether INSERT rows requiring generated identity values must be
	 * rejected because the dialect cannot return every generated value safely in
	 * input order.
	 */
	public boolean requiresExplicitIdentityValuesForGeneratedKeys() {
		return false;
	}

	/**
	 * Whether the rows of a multi-row INSERT accept parameters without a type. When
	 * false, a tree session inserts rows that already have their sequence values
	 * with a JDBC batch of the ordinary single-row INSERT.
	 */
	public boolean supportsInsertRowsParameters() {
		return true;
	}

	/**
	 * Whether the JDBC driver returns generated keys at all, also for one row.
	 */
	public boolean supportsGeneratedKeys() {
		return true;
	}

	/**
	 * Whether the JDBC driver accepts {@code prepareStatement(sql, String[])} to
	 * request specific generated key columns instead of
	 * {@link java.sql.Statement#RETURN_GENERATED_KEYS}.
	 */
	public boolean supportsGeneratedKeyColumnNames() {
		return true;
	}

	/**
	 * カラムでの式をサポートするかを返します
	 * 
	 * @return カラムでの式をサポート
	 */
	public boolean supportsColumnFormula() {
		return false;
	}

	/**
	 * 現在日付の取得関数
	 */
	public String getCurrentDateFunction() {
		return "TO_DATE(TO_CHAR(CURRENT_TIMESTAMP, 'YYYY-MM-DD'), 'YYYY-MM-DD')";
	}

	/**
	 * 現在日時の取得関数
	 * 
	 * @return 現在日時の取得関数
	 */
	public String getCurrentDateTimeFunction() {
		return "CURRENT_DATETIME";
	}

	/**
	 * 現在時刻(Time)タイムゾーンなしの取得関数
	 * 
	 * @return 現在時刻(Time)タイムゾーンなしの取得関数
	 */
	public String getCurrentTimeFunction() {
		return "CURRENT_TIME";
	}

	/**
	 * 現在時刻(Timestamp)タイムゾーン付きの取得関数
	 * 
	 * @return 現在時刻(Timestamp)タイムゾーン付きの取得関数
	 */
	public String getCurrentTimeWithTimeZoneFunction() {
		return null;
	}

	/**
	 * 現在日時(Timestamp)の取得関数
	 * 
	 * @return 現在日時(Timestamp)の取得関数
	 */
	public String getCurrentTimestampFunction() {
		return "CURRENT_TIMESTAMP";
	}

	/**
	 * 現在日時(Timestamp)タイムゾーン付きの取得関数
	 * 
	 * @return 現在日時(Timestamp)タイムゾーン付きの取得関数
	 */
	public String getCurrentTimestampWithTimeZoneFunction() {
		return "CURRENT_TIMESTAMP";
	}

	/**
	 * 既定のスキーマ
	 * 
	 * @return 既定のスキーマ
	 */
	public String defaultSchema() {
		return null;
	}

	/**
	 * DROPの制約のカスケード削除のサポート
	 */
	public boolean supportsDropCascade() {
		return false;
	}

	/**
	 * サポートしているDELETE時のカスケードのルールの判定
	 * 
	 * @param rule
	 * @return サポートしているDELETE時のカスケードのルールの判定
	 */
	public boolean supportsRuleOnDelete(final CascadeRule rule) {
		if (rule == CascadeRule.None) {
			return true;
		}
		return false;
	}

	/**
	 * DBカタログのサポート
	 */
	public boolean supportsCatalog() {
		return false;
	}

	/**
	 * サポートしているUPDATE時のカスケードのルールの判定
	 * 
	 * @param rule
	 */
	public boolean supportsRuleOnUpdate(final CascadeRule rule) {
		if (rule == CascadeRule.None) {
			return true;
		}
		return false;
	}

	/**
	 * Result set type of the root query of a tree session, whose cursor stays open
	 * while child reads and writes run on the same connection. A dialect whose
	 * driver would load the remaining rows into memory at the next statement can
	 * select a server cursor. The rows must not change through updates made during
	 * the traversal, so a dynamic cursor is not suitable.
	 */
	public dev.sqlapp.jdbc.sql.ResultSetType getTreeRootResultSetType() {
		return dev.sqlapp.jdbc.sql.ResultSetType.TYPE_FORWARD_ONLY;
	}

	/**
	 * executeBatch実行時に生成されたキーを戻すことが出来るか?
	 */
	public boolean supportsBatchExecuteGeneratedKeys() {
		return false;
	}

	/**
	 * Maximum number of rows for which a generated-key result can be mapped back to
	 * input rows safely. The data session splits only generated-key batches to this
	 * size. Dialects whose drivers return only the final key from a JDBC batch
	 * should return {@code 1}.
	 */
	public int getMaxGeneratedKeysBatchSize() {
		return Integer.MAX_VALUE;
	}

	/**
	 * Returns the metadata of a generated-key result. Dialects override this when
	 * their driver cannot report it through {@link ResultSet#getMetaData()}.
	 *
	 * @param generatedKeys result of
	 *                      {@link java.sql.Statement#getGeneratedKeys()}
	 */
	public ResultSetMetaData getGeneratedKeysMetaData(final ResultSet generatedKeys) throws SQLException {
		return generatedKeys.getMetaData();
	}

	/**
	 * Returns column names to pass to
	 * {@link Connection#prepareStatement(String, String[])} when generated keys
	 * must be requested by name.
	 */
	public String[] getGeneratedKeyColumnNames(final Table table, final Column identityColumn) {
		return null;
	}

	/**
	 * Returns whether generated keys can be captured by a dialect-specific
	 * mechanism while retaining {@link java.sql.Statement#executeBatch()}.
	 */
	public boolean supportsBatchExecuteGeneratedKeysCapture() {
		return false;
	}

	/** Prepares dialect-specific generated-key capture for the next batch. */
	public void prepareBatchExecuteGeneratedKeys(Connection connection, Table table, Column identityColumn)
			throws SQLException {
	}

	/** Adds dialect-specific generated-key capture to an INSERT statement. */
	public String handleBatchExecuteGeneratedKeysSql(Table table, Column identityColumn, String sql) {
		return sql;
	}

	/** Returns the keys captured by the most recently executed batch. */
	public List<Object> getBatchExecuteGeneratedKeys(Connection connection, Table table, Column identityColumn)
			throws SQLException {
		return Collections.emptyList();
	}

	/**
	 * Returns whether a multi-row INSERT can expose its changed rows as a result
	 * set. This avoids JDBC batch generated-key limitations without executing rows
	 * individually.
	 */
	public boolean supportsInsertReturningResultSet() {
		return false;
	}

	/**
	 * Wraps a multi-row INSERT so that its generated identity values are returned.
	 */
	public String handleInsertReturningSql(Table table, Column identityColumn, String sql) {
		return sql;
	}

	/**
	 * Returns whether a single-row native UPSERT ({@link SqlType#MERGE}) can return
	 * column values for both insert and update branches as a JDBC result set.
	 */
	public boolean supportsMergeReturningResultSet() {
		return false;
	}

	/**
	 * Returns whether the merge-returning SQL requires the match-key constraint to
	 * be named in the Schema (for example {@code ON CONFLICT ON CONSTRAINT}).
	 */
	public boolean requiresNamedConstraintForMergeReturning() {
		return getNativeUpsertStrategy() == NativeUpsertStrategy.INSERT_ON_CONFLICT;
	}

	/**
	 * Creates the base SQL nodes for a single-row {@link SqlType#MERGE} that will
	 * be rewritten by {@link #handleMergeReturningSql}. By default this delegates
	 * to {@code registry.createSqlNodes(table, SqlType.MERGE)}; dialects whose
	 * default {@code MERGE} syntax cannot return values (such as PostgreSQL 15–16)
	 * may substitute an alternative native upsert factory.
	 */
	public List<dev.sqlapp.jdbc.sql.node.SqlNode> createMergeReturningSqlNodes(
			final SqlFactoryRegistry registry, final Table table) {
		return registry.createSqlNodes(table, dev.sqlapp.data.db.sql.SqlType.MERGE);
	}

	/**
	 * Rewrites a single-row {@link SqlType#MERGE} statement so that it returns the
	 * requested columns as a JDBC result set (one row per merged input).
	 *
	 * @param table            the full target table
	 * @param returningColumns non-empty ordered list of columns to return
	 * @param targetTableAlias target table alias used by {@code MERGE_STATEMENT},
	 *                         or {@code null} for {@code INSERT}-based upserts
	 * @param sql              the base MERGE/UPSERT SQL
	 */
	public String handleMergeReturningSql(final Table table, final List<Column> returningColumns,
			final String targetTableAlias, final String sql) {
		throw new UnsupportedOperationException(this + " does not support returning values from MERGE");
	}

	/**
	 * Formats returning column names with dialect quoting and an optional table
	 * alias qualifier.
	 */
	protected String formatReturningColumns(final List<Column> returningColumns, final String qualifier) {
		if (returningColumns == null || returningColumns.isEmpty()) {
			throw new IllegalArgumentException("returningColumns must not be empty");
		}
		final StringBuilder sb = new StringBuilder();
		for (int i = 0; i < returningColumns.size(); i++) {
			if (i > 0) {
				sb.append(", ");
			}
			if (qualifier != null && !qualifier.isEmpty()) {
				sb.append(qualifier).append('.');
			}
			sb.append(getObjectFullName(returningColumns.get(i).getName()));
		}
		return sb.toString();
	}

	/**
	 * Element type name for <code>Connection.createArrayOf</code>, or null when
	 * this dialect does not convert Java arrays and collections of the column to an
	 * SQL array.
	 *
	 * @param column a column whose array dimension is not zero
	 */
	public String getJdbcArrayElementType(final Column column) {
		return null;
	}

	/** Maximum parameter markers accepted in one prepared statement. */
	public int getMaxStatementParameterCount() {
		return Integer.MAX_VALUE;
	}

	/**
	 * Maximum elements of one <code>IN (...)</code> list. A longer list bind is
	 * written as several predicates. Override it only for a documented limit of the
	 * database.
	 */
	public int getMaxInListSize() {
		return Integer.MAX_VALUE;
	}

	/**
	 * Returns whether a forward-only, read-only cursor can remain open across a
	 * commit for the current connection. Dialects may override this when a driver
	 * does not report its capability correctly.
	 *
	 * @param connection JDBC connection
	 * @return whether holdable cursors are supported
	 * @throws SQLException if metadata cannot be read
	 */
	public boolean supportsHoldCursorsOverCommit(Connection connection) throws SQLException {
		return connection.getMetaData().supportsResultSetHoldability(ResultSet.HOLD_CURSORS_OVER_COMMIT);
	}

	/**
	 * Quotes a name when it needs quoting; see
	 * {@link IdentifierSyntax#quote(String)}.
	 *
	 * @param target name
	 * @return the name for SQL
	 */
	public final String quote(final String target) {
		return getIdentifierSyntax().quote(target);
	}

	/**
	 * Always quotes the whole value as one identifier; see
	 * {@link IdentifierSyntax#quoteIdentifier(String)}.
	 *
	 * @param target identifier
	 * @return quoted identifier, or {@code null} for {@code null}
	 */
	public final String quoteIdentifier(final String target) {
		return getIdentifierSyntax().quoteIdentifier(target);
	}

	/**
	 * Renders a value as an SQL string literal; see
	 * {@link LiteralSyntax#toStringLiteral(String)}.
	 *
	 * @param value value
	 * @return string literal, or {@code null} for {@code null}
	 */
	public final String toStringLiteral(final String value) {
		return getLiteralSyntax().toStringLiteral(value);
	}

	/**
	 * Literal rules of this dialect, created on first use by
	 * {@link #createLiteralSyntax()}.
	 *
	 * @return literal rules
	 */
	public final LiteralSyntax getLiteralSyntax() {
		LiteralSyntax syntax = literalSyntax;
		if (syntax == null) {
			syntax = createLiteralSyntax();
			literalSyntax = syntax;
		}
		return syntax;
	}

	/**
	 * Creates the literal rules of this dialect on first use. Concurrent first uses
	 * may call it more than once, so it must not have side effects. Dialects whose
	 * string literals treat a backslash as an ordinary character, use other escapes
	 * or render some column values differently override it.
	 *
	 * @return literal rules
	 */
	protected LiteralSyntax createLiteralSyntax() {
		return new LiteralSyntax(this);
	}

	private transient volatile LiteralSyntax literalSyntax;

	/**
	 * Removes one pair of outer quotes; see
	 * {@link IdentifierSyntax#unquote(String)}.
	 *
	 * @param target name
	 * @return the name without quotes
	 */
	public final String unquote(final String target) {
		return getIdentifierSyntax().unquote(target);
	}

	/**
	 * Identifier rules of this dialect, created on first use by
	 * {@link #createIdentifierSyntax()}.
	 *
	 * @return identifier rules
	 */
	public final IdentifierSyntax getIdentifierSyntax() {
		IdentifierSyntax syntax = identifierSyntax;
		if (syntax == null) {
			syntax = createIdentifierSyntax();
			identifierSyntax = syntax;
		}
		return syntax;
	}

	/**
	 * Creates the identifier rules of this dialect on first use. Concurrent first
	 * uses may call it more than once, so it must not have side effects. Dialects
	 * with other quote characters, case or quoting rules override it.
	 *
	 * @return identifier rules
	 */
	protected IdentifierSyntax createIdentifierSyntax() {
		return new IdentifierSyntax();
	}

	private transient volatile IdentifierSyntax identifierSyntax;

	/**
	 * 楽観的ロックに使用するカラムの判定
	 * 
	 * @param column 判定対象のDataColumn
	 * @return <code>true</code>楽観的ロックカラム
	 */
	public boolean isOptimisticLockColumn(final Column column) {
		if (column.getDataType().isNumeric()) {
			if ("LOCK_VERSION".equalsIgnoreCase(column.getName()) || "LockVersion".equalsIgnoreCase(column.getName())) {
				return true;
			}
		}
		return false;
	}

	/**
	 * 数値型の設定
	 * 
	 * @param col
	 */
	protected void setDecimalType(final Column column) {
		if (column.getScale() != 0) {
			return;
		}
		// NUMBER(1) holds -9..9: it is a small integer, not a boolean or a bit string.
		if (column.getLength() < 3) {
			column.setDataType(TINYINT);
		} else if (column.getLength() < 5) {
			column.setDataType(SMALLINT);
		} else if (column.getLength() < 10) {
			column.setDataType(INT);
		} else if (column.getLength() < 20) {
			column.setDataType(BIGINT);
		} else {
			column.setDataType(DECIMAL);
		}
	}

	/**
	 * Renders a column value as an SQL literal; see
	 * {@link LiteralSyntax#getSqlValueDefinition(Column, Object)}.
	 *
	 * @param column column
	 * @param value  value
	 * @return SQL literal
	 */
	public final String getSqlValueDefinition(final Column column, final Object value) {
		return getLiteralSyntax().getSqlValueDefinition(column, value);
	}

	/**
	 * カラムと値の定義から表示用の値を取得します。
	 * 
	 * @param column カラム
	 * @param value  値
	 */
	@SuppressWarnings({ "rawtypes", "unchecked" })
	public String getValueForDisplay(final Column column, final Object value) {
		final DbDataType<?> dbDataType = getDbDataType(column);
		if (value == null) {
			return "<NULL>";
		}
		final Converters configured = SqlappConfig.getDefault().getConverters();
		final boolean useDbDataType = column.getArrayDimension() == 0 && dbDataType != null
				&& (dbDataType.isCustomConverter() || dbDataType.isCustomFormatter());
		final ConvertObject converter = (useDbDataType && dbDataType.getConverter() != null)
				? dbDataType.getConverter()
				: column.getConverter(configured);
		final Formatter formatter = (useDbDataType && dbDataType.getFormatter() != null)
				? dbDataType.getFormatter()
				: column.getFormatter(configured);
		final Object obj = converter.convertObject(value);
		if (obj == null) {
			return "<NULL>";
		}
		return formatter.format(obj);
	}

	/**
	 * table定義からTEMPテーブル名を取得します。
	 * 
	 * @param table      テーブル定義からTEMPテーブル名を取得します
	 * @param prefix     TEMPテーブル名のPREFIX
	 * @param suffix     TEMPテーブル名のSUFFIX
	 * @param withSchema SCHEMA名の付与
	 * @return TEMPテーブル名
	 */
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
		return getObjectFullName(name);
	}

	public boolean isTemporaryTableSessionDrop() {
		return true;
	}

	/**
	 * SELECT 1 FROM DUALのようなダミーテーブル名
	 * 
	 */
	public String getSelectDummyTableName() {
		return "(VALUES(0))";
	}

	/**
	 * システム予約しているスキーマ
	 * 
	 */
	public String[] getSystemSchema() {
		return SYSTEM_SCHEMA;
	}

	public DbDataTypeCollection getDbDataTypes() {
		return dbDataTypes;
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see java.lang.Object#equals(java.lang.Object)
	 */
	@Override
	public boolean equals(final Object obj) {
		if (obj == null) {
			return false;
		}
		if (this == obj) {
			return true;
		}
		if (!this.getClass().equals(obj.getClass())) {
			return false;
		}
		return true;
	}

	/**
	 * 名称からindexタイプの取得
	 * 
	 * @param indexTypeName
	 */
	public IndexType getIndexType(final String indexTypeName) {
		if (indexTypeNameMap.containsKey(indexTypeName)) {
			return indexTypeNameMap.get(indexTypeName);
		}
		return IndexType.parse(indexTypeName);
	}

	/**
	 * 指定されたインデックスタイプをサポートしているかを返します。
	 * 
	 * @param indexType インデックスタイプ
	 * @return サポートしている場合、<code>true</code>
	 */
	public boolean supportsIndexType(final Table table, final Index obj, final IndexType indexType) {
		return indexTypeNameMap.containsValue(indexType);
	}

	/**
	 * Whether CREATE statements of this dialect keep the index type. Index types
	 * this returns {@code false} for are dropped when tables from another product
	 * are created, so the target's default type is used. The default follows
	 * {@link #supportsIndexType}; dialects whose generators reject unknown types
	 * instead of ignoring them override it.
	 *
	 * @param table     table of the index
	 * @param index     the index or constraint index
	 * @param indexType its type
	 */
	public boolean keepsIndexType(final Table table, final Index index, final IndexType indexType) {
		return supportsIndexType(table, index, indexType);
	}

	/**
	 * Whether CREATE INDEX of this dialect can state NULLS FIRST or NULLS LAST for
	 * a key column. When it cannot, the NULLS order of indexes from another product
	 * is dropped and the target's own order is used.
	 */
	public boolean supportsIndexNullsOrder() {
		return false;
	}

	/**
	 * カタログメタデータ読み込みクラスの取得
	 * 
	 */
	public CatalogReader getCatalogReader() {
		return new JdbcCatalogReader(this);
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see java.lang.Object#hashCode()
	 */
	@Override
	public int hashCode() {
		return getProductName().hashCode();
	}

	/**
	 * 次のバージョンのDialect
	 */
	private final Supplier<Dialect> nextVersionDialectSupplier;

	/**
	 * 次のバージョンのDialectを取得します
	 * 
	 */
	public Dialect getNextVersionDialect() {
		if (nextVersionDialectSupplier == null) {
			return null;
		}
		return nextVersionDialectSupplier.get();
	}

	/**
	 * @param objectName object name
	 * @return the name for SQL; see
	 *         {@link IdentifierSyntax#getObjectFullName(String)}
	 */
	public final String getObjectFullName(final String objectName) {
		return getIdentifierSyntax().getObjectFullName(objectName);
	}

	/**
	 * @param schemaName schema name, may be empty
	 * @param objectName object name
	 * @return the qualified name for SQL
	 */
	public final String getObjectFullName(final String schemaName, final String objectName) {
		return getIdentifierSyntax().getObjectFullName(schemaName, objectName);
	}

	/**
	 * @param catalogName catalog name, may be empty
	 * @param schemaName  schema name, may be empty
	 * @param objectName  object name
	 * @return the qualified name for SQL; see
	 *         {@link IdentifierSyntax#getObjectFullName(String, String, String)}
	 */
	public final String getObjectFullName(final String catalogName, final String schemaName, final String objectName) {
		return getIdentifierSyntax().getObjectFullName(catalogName, schemaName, objectName);
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see java.lang.Object#toString()
	 */
	@Override
	public String toString() {
		return this.getClass().getSimpleName();
	}

	/**
	 * ミリ秒を除いたDateTimeをJDBCで扱うためのハンドラー
	 * 
	 * @author satoh
	 * 
	 */
	public static class DateTimeTypeHandler extends DefaultJdbcTypeHandler {
		public DateTimeTypeHandler(final java.sql.JDBCType jdbcType, final Converter<?> converter) {
			super(jdbcType, converter);
		}

		public DateTimeTypeHandler(final java.sql.JDBCType jdbcType, final Converter<?> statementConverter,
				final Converter<?> resultSetConverter) {
			super(jdbcType, statementConverter, resultSetConverter);
		}

		/** serialVersionUID */

		@Override
		public void setObject(final PreparedStatement stmt, final int parameterIndex, final Object x)
				throws SQLException {
			if (x == null) {
				stmt.setNull(parameterIndex, java.sql.JDBCType.TIMESTAMP.getVendorTypeNumber());
				return;
			}
			final java.util.Date val = cast(this.resolveStatementConverter().convertObject(x));
			stmt.setObject(parameterIndex, truncateMillisecond(val), java.sql.JDBCType.TIMESTAMP);
		}
	}

	public SqlFactoryRegistry createSqlFactoryRegistry() {
		return new SimpleSqlFactoryRegistry(this);
	}

	/**
	 * Creates the SQL factory of partition maintenance.
	 *
	 * @return the factory, or {@code null} when partition maintenance is not
	 *         supported by this dialect
	 */
	public dev.sqlapp.data.db.maintenance.partition.PartitionDdlFactory createPartitionDdlFactory() {
		return null;
	}

	/**
	 * Creates the reader of existing partitions for partition maintenance.
	 *
	 * @return the inspector, or {@code null} when partition maintenance is not
	 *         supported by this dialect
	 */
	public dev.sqlapp.data.db.maintenance.partition.PartitionInspector createPartitionInspector() {
		return null;
	}

	/**
	 * Creates the database operations of applying partition maintenance.
	 *
	 * @return the operations, or {@code null} when applying is not supported by
	 *         this dialect
	 */
	public dev.sqlapp.data.db.maintenance.partition.PartitionApplySupport createPartitionApplySupport() {
		return null;
	}

	/**
	 * Creates the session operations every kind of maintenance needs: identity,
	 * timeouts, the run lock of a table and the clock. The run lock is the one of
	 * partition maintenance, so that every kind excludes the others on a table.
	 *
	 * @return the operations of {@link #createPartitionApplySupport()}, or
	 *         {@code null} when this dialect has none
	 */
	public dev.sqlapp.data.db.maintenance.MaintenanceSessionSupport createMaintenanceSessionSupport() {
		return createPartitionApplySupport();
	}

	/**
	 * Creates the database operations of row purge.
	 *
	 * @return the operations, or {@code null} when row purge is not supported by
	 *         this dialect
	 */
	public dev.sqlapp.data.db.maintenance.purge.RowPurgeSupport createRowPurgeSupport() {
		return null;
	}

	/**
	 * Creates the database operations of index maintenance.
	 *
	 * @return the operations, or {@code null} when index maintenance is not
	 *         supported by this dialect
	 */
	public dev.sqlapp.data.db.maintenance.index.IndexMaintenanceSupport createIndexMaintenanceSupport() {
		return null;
	}

	/**
	 * Creates the dialect operations of statistics maintenance.
	 *
	 * @return the operations, or {@code null} when statistics maintenance is not
	 *         supported by this dialect
	 */
	public dev.sqlapp.data.db.maintenance.statistics.StatisticsMaintenanceSupport createStatisticsMaintenanceSupport() {
		return null;
	}

	/**
	 * Creates the catalog reader of the database health check.
	 *
	 * @return the reader, or {@code null} when the check is not supported by this
	 *         dialect
	 */
	public dev.sqlapp.data.db.health.HealthCatalogReader createHealthCatalogReader() {
		return null;
	}

	/**
	 * Creates the reader of index definitions and usage statistics.
	 *
	 * @return the reader, or {@code null} when the index usage report is not
	 *         supported by this dialect
	 */
	public dev.sqlapp.data.db.indexusage.IndexUsageReader createIndexUsageReader() {
		return null;
	}

	/**
	 * Creates the slow query statistics reader for this dialect.
	 *
	 * @return the reader, or {@code null} when slow query reporting is not
	 *         supported by this dialect
	 */
	public dev.sqlapp.data.db.slowquery.SlowQueryReader createSlowQueryReader() {
		return null;
	}

	/**
	 * サポートされた型のセットを返します
	 * 
	 */
	public Set<Class<?>> supportedSchemaTypes() {
		return MetadataReaderUtils.supportedSchemaTypes(this.getCatalogReader());
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see java.lang.Comparable#compareTo(java.lang.Object)
	 */
	@Override
	public int compareTo(final Dialect o) {
		if (this.equals(o)) {
			return 0;
		}
		Set<Dialect> set = getNexts(this);
		if (set.contains(o)) {
			return -1;
		} else {
			set = getNexts(o);
			if (set.contains(this)) {
				return 1;
			} else {
				return 0;
			}
		}
	}

	private Set<Dialect> getNexts(Dialect o) {
		final Set<Dialect> set = CommonUtils.linkedSet();
		while (true) {
			if (o.getNextVersionDialect() == null || o == o.getNextVersionDialect()) {
				break;
			} else {
				set.add(o.getNextVersionDialect());
				o = o.getNextVersionDialect();
			}
		}
		return set;
	}

	/**
	 * SQL標準のOffset rows onlyをサポートしているか?
	 */
	public boolean supportsStandardOffsetFetchRows() {
		return false;
	}

	public AbstractSqlBuilder<?> createSqlBuilder() {
		return new SqlBuilder(this);
	}

	/**
	 * @return a new splitter of this dialect's scripts; see
	 *         {@link SqlScriptSyntax#createSqlSplitter()}
	 */
	public final SqlSplitter createSqlSplitter() {
		return getSqlScriptSyntax().createSqlSplitter();
	}

	/**
	 * SQL script rules of this dialect, created on first use by
	 * {@link #createSqlScriptSyntax()}.
	 *
	 * @return script rules
	 */
	public final SqlScriptSyntax getSqlScriptSyntax() {
		SqlScriptSyntax syntax = sqlScriptSyntax;
		if (syntax == null) {
			syntax = createSqlScriptSyntax();
			sqlScriptSyntax = syntax;
		}
		return syntax;
	}

	/**
	 * Creates the SQL script rules of this dialect on first use. Concurrent first
	 * uses may call it more than once, so it must not have side effects. Dialects
	 * with their own splitter, delimiter switching or script rendering override it.
	 *
	 * @return script rules
	 */
	protected SqlScriptSyntax createSqlScriptSyntax() {
		return new SqlScriptSyntax(this);
	}

	private transient volatile SqlScriptSyntax sqlScriptSyntax;

	/**
	 * SqlNodeからJDBCハンドラーを生成します
	 * 
	 * @param sqlNode SQL
	 * @return JdbcHandler
	 */
	public JdbcHandler createJdbcHandler(final SqlNode sqlNode) {
		final JdbcHandler jdbcHandler = new JdbcHandler(sqlNode);
		return jdbcHandler;
	}

	/**
	 * SqlNodeからJDBCハンドラーを生成します
	 * 
	 * @param sqlNode          SQL
	 * @param resultSetHandler ResultSet Handler
	 * @return JdbcHandler
	 */
	public JdbcHandler createJdbcHandler(final SqlNode sqlNode, ResultSetNext resultSetHandler) {
		final JdbcHandler jdbcHandler = new JdbcHandler(sqlNode, resultSetHandler);
		return jdbcHandler;
	}

	public boolean isDdlRollbackable() {
		return false;
	}

	/**
	 * Whether a REPEATABLE READ transaction reads one consistent snapshot of the
	 * whole database, without phantom rows (snapshot isolation).
	 * <p>
	 * Consistency checks that read a database while nothing else may change it,
	 * such as migration verification, otherwise require SERIALIZABLE. A database
	 * that provides snapshot isolation but does not offer SERIALIZABLE through JDBC
	 * can return {@code true} so that these checks use REPEATABLE READ.
	 * </p>
	 *
	 * @return {@code true} when REPEATABLE READ is snapshot isolation
	 */
	public boolean isRepeatableReadSnapshotIsolation() {
		return false;
	}

	/**
	 * Whether a SERIALIZABLE transaction is serializable.
	 * <p>
	 * Some databases accept SERIALIZABLE and the JDBC driver reports it as
	 * supported, but the transaction runs at a weaker level. Such a dialect returns
	 * {@code false}, so that consistency checks do not request SERIALIZABLE and
	 * then find it was not kept; with {@link #isRepeatableReadSnapshotIsolation()}
	 * they use REPEATABLE READ instead.
	 * </p>
	 *
	 * @return {@code false} when SERIALIZABLE is only an alias of a weaker level
	 */
	public boolean isSerializableIsolation() {
		return true;
	}

	/**
	 * Whether standard JDBC table/schema metadata is usable for transfer
	 * validation. When false, callers use the dialect's native Schema reader
	 * instead.
	 */
	public boolean supportsJdbcTableMetadata() {
		return true;
	}

	/**
	 * Validates dialect-specific JDBC batch transaction prerequisites before any
	 * row is written. The default imposes no additional requirement.
	 *
	 * @param connection caller-owned destination connection
	 * @param table      canonical destination table
	 * @throws SQLException if the target cannot meet the requested connection
	 *                      semantics
	 */
	public void validateJdbcBatchInsert(final Connection connection, final Table table) throws SQLException {
	}

	public boolean matchDataTypeName(final DataType dataType, final String dataTypeName) {
		if (dataType == null) {
			return false;
		}
		if (dataTypeName == null) {
			return false;
		}
		if (dataType.matchName(dataTypeName)) {
			return true;
		}
		if ((dataType == DataType.VARCHAR) && CommonUtils.eqIgnoreCase("VARCHAR2", dataTypeName)) {
			return true;// Oracleむかつく
		}
		if ((dataType == DataType.NVARCHAR) && CommonUtils.eqIgnoreCase("NVARCHAR2", dataTypeName)) {
			return true;// Oracleむかつく
		}
		return false;
	}

	public CorrelationStrategy getCorrelationStrategy() {
		return CorrelationStrategy.BY_KEY;
	}

	public List<Object> getNextSequenceValues(Connection con, Sequence sequence, int count) throws SQLException {
		return getNextSequenceValues(con, sequence.getName(), count);
	}

	public List<Object> getNextSequenceValues(Connection con, String sequenceName, int count) throws SQLException {
		return Collections.emptyList();
	}

	public boolean supportsRowValueComparison() {
		return false;
	}

	public boolean supportsRowValueComparisonIn() {
		return false;
	}

	public boolean supportsRowValueComparisonWithParameters() {
		return true;
	}

	/**
	 * Maximum JDBC fetch-size hint accepted by this dialect's driver. This limits
	 * a transport hint, not the number of rows returned by a query. Zero and
	 * driver-specific negative hints retain their existing meaning.
	 *
	 * @return maximum fetch size; unrestricted unless the dialect documents a limit
	 */
	public int getMaxFetchSize() {
		return Integer.MAX_VALUE;
	}

	public void setFetchSizeForStream(PreparedStatement statement, int fetchSize) throws SQLException {
		statement.setFetchSize(Math.min(fetchSize, getMaxFetchSize()));
	}

	/** Native stream COPY support, when supplied by this dialect. */
	public dev.sqlapp.jdbc.CopyExecutor getCopyExecutor() {
		throw new UnsupportedOperationException("Stream COPY is unsupported on " + this);
	}

	/**
	 * Whether CREATE INDEX of this dialect writes a WHERE predicate (a partial or
	 * filtered index). When it does not, a predicate in the Schema is not written.
	 */
	public boolean supportsPartialIndexes() {
		return false;
	}

	/**
	 * Whether a generated column can be computed on read (not stored). When it
	 * cannot, a computed column of another product is created as stored.
	 */
	public boolean supportsVirtualGeneratedColumns() {
		return true;
	}

	/**
	 * Whether a computed column is created with a declared type. When it is not,
	 * the expression decides the type.
	 */
	public boolean declaresComputedColumnType() {
		return true;
	}

	/** Whether JDBC setReadOnly can be used as a read-only connection hint. */
	public boolean supportsJdbcReadOnlyHint() {
		return true;
	}

	/** Whether this dialect can render a non-enforced constraint of this kind. */
	public boolean supportsNonEnforcedConstraint(dev.sqlapp.data.schemas.Constraint constraint) {
		return false;
	}

	/** Whether this dialect can retain an unvalidated constraint of this kind. */
	public boolean supportsUnvalidatedConstraint(dev.sqlapp.data.schemas.Constraint constraint) {
		return false;
	}

	/** Defaults conservatively to unknown when non-enforcement is unsupported. */
	public ConstraintStateSupport getConstraintEnforcementSupport(dev.sqlapp.data.schemas.Constraint constraint) {
		return supportsNonEnforcedConstraint(constraint) ? ConstraintStateSupport.MUTABLE : ConstraintStateSupport.UNKNOWN;
	}

	/** Defaults conservatively to unknown when unvalidated state is unsupported. */
	public ConstraintStateSupport getConstraintValidationSupport(dev.sqlapp.data.schemas.Constraint constraint) {
		return supportsUnvalidatedConstraint(constraint) ? ConstraintStateSupport.MUTABLE : ConstraintStateSupport.UNKNOWN;
	}

	/** A write restriction caused by the resolved target state, or null. */
	public String getConstraintWriteRestriction(dev.sqlapp.data.schemas.Constraint original,
			dev.sqlapp.data.schemas.Constraint requested) {
		return null;
	}

	/** Whether NO INHERIT is supported for this constraint kind. */
	public boolean supportsConstraintNoInherit(dev.sqlapp.data.schemas.Constraint constraint) {
		return false;
	}

	/** Whether enabling a constraint without a validation request checks existing rows. */
	public boolean validatesOnEnablingConstraint(dev.sqlapp.data.schemas.Constraint original,
			dev.sqlapp.data.schemas.Constraint requested) {
		return !Boolean.FALSE.equals(requested.getValidated() == null ? original.getValidated() : requested.getValidated());
	}
}
