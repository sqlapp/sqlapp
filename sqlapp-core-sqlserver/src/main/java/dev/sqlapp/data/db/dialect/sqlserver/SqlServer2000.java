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

import static dev.sqlapp.data.db.datatype.DataType.CHAR;
import static dev.sqlapp.data.db.datatype.DataType.DATETIME;
import static dev.sqlapp.data.db.datatype.DataType.NCHAR;
import static dev.sqlapp.data.db.datatype.DataType.NVARCHAR;
import static dev.sqlapp.data.db.datatype.DataType.SMALLDATETIME;
import static dev.sqlapp.data.db.datatype.DataType.VARCHAR;
import static dev.sqlapp.util.CommonUtils.LEN_1GB;
import static dev.sqlapp.util.CommonUtils.LEN_2GB;
import static dev.sqlapp.util.CommonUtils.isEmpty;
import static dev.sqlapp.util.CommonUtils.size;

import java.util.function.Function;
import java.util.function.Supplier;

import dev.sqlapp.data.converter.BooleanConverter;
import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.datatype.FloatType;
import dev.sqlapp.data.db.datatype.util.ColumnTypeMatcher;
import dev.sqlapp.data.db.dialect.DefaultCase;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.IdentifierSyntax;
import dev.sqlapp.data.db.dialect.LiteralSyntax;
import dev.sqlapp.data.db.dialect.SqlScriptSyntax;
import dev.sqlapp.data.db.dialect.sqlserver.db.datatype.util.SqlServerNumberColumnTypeMatcher;
import dev.sqlapp.data.db.dialect.sqlserver.metadata.SqlServer2000CatalogReader;
import dev.sqlapp.data.db.dialect.sqlserver.sql.SqlServerSqlFactoryRegistry;
import dev.sqlapp.data.db.dialect.sqlserver.util.SqlServerSqlBuilder;
import dev.sqlapp.data.db.dialect.sqlserver.util.SqlServerSqlSplitter;
import dev.sqlapp.data.db.dialect.util.SqlTerminator;
import dev.sqlapp.data.db.metadata.CatalogReader;
import dev.sqlapp.data.db.sql.SqlFactoryRegistry;
import dev.sqlapp.data.schemas.CascadeRule;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.sql.count.CountSqlSyntax;
import dev.sqlapp.util.CommonUtils;

/**
 * SqlServer2000固有情報クラス
 * 
 * @author SATOH
 * 
 */
public class SqlServer2000 extends Dialect {
	/**
	 * serialVersionUID
	 */
	private static final long serialVersionUID = 3840025482658828284L;

	/**
	 * A static server cursor. With a forward-only result, the driver loads all
	 * remaining rows into memory before the next statement on the connection. The
	 * driver-specific forward-only server cursor is not used: it is dynamic, so
	 * updating an ORDER BY column returns the same row again.
	 */
	@Override
	public dev.sqlapp.jdbc.sql.ResultSetType getTreeRootResultSetType() {
		return dev.sqlapp.jdbc.sql.ResultSetType.TYPE_SCROLL_INSENSITIVE;
	}

	protected SqlServer2000(final Supplier<Dialect> nextVersionDialectSupplier) {
		super(nextVersionDialectSupplier);
	}

	protected static final Function<ColumnTypeMatcher, ColumnTypeMatcher> numberColumnTypeMatcherConverter = (
			matcher) -> new SqlServerNumberColumnTypeMatcher(matcher);

	/**
	 * データ型の登録
	 */
	@Override
	protected void registerDataType() {
		// CHAR
		getDbDataTypes().addChar(8000);
		// VARCHAR
		getDbDataTypes().addVarchar(8000);
		// LONGVARCHAR
		getDbDataTypes().addLongVarchar("TEXT", LEN_2GB - 1, type -> {
			type.setCreateFormat("TEXT").setDefaultLength(LEN_2GB - 1).setFixedLength(false);
		});
		// NCHAR
		getDbDataTypes().addNChar(4000);
		// NVARCHAR
		getDbDataTypes().addNVarchar(4000);
		// LONGVARCHAR
		getDbDataTypes().addLongNVarchar("NTEXT", LEN_1GB - 1, type -> {
			type.setColumnTypeMatcher(new String[] { "NTEXT", "NATIONAL TEXT" });
			type.setCreateFormat("NTEXT").setDefaultLength(LEN_1GB - 1).setFixedLength(false);
		});
		// BINARY
		getDbDataTypes().addBinary(8000, type -> {
			type.setLiteral("0x", "");
		});
		// VARBINARY
		getDbDataTypes().addVarBinary(8000, type -> {
			type.setLiteral("0x", "");
		});
		// BLOB
		getDbDataTypes().addBlob("IMAGE", LEN_2GB - 1, type -> {
			type.setCreateFormat("IMAGE").setLiteral("0x", "");
		});
		// Bit
		getDbDataTypes().addBoolean("BIT", type -> {
			final BooleanConverter booleanConverter = new BooleanConverter();
			booleanConverter.setFalseString("0");
			booleanConverter.setTrueString("1");
			type.setConverter(booleanConverter);
		});
		// SByte
		getDbDataTypes().addTinyInt("SMALLINT", type -> {
			type.clearColumnTypeMatchers();
		});
		getDbDataTypes().addUTinyInt("TINYINT", type -> {
			type.convertColumnTypeMatchers(numberColumnTypeMatcherConverter);
		});
		// SMALLINT
		getDbDataTypes().addSmallInt(type -> {
			type.convertColumnTypeMatchers(numberColumnTypeMatcherConverter);
		});
		// INT
		getDbDataTypes().addInt(type -> {
			type.convertColumnTypeMatchers(numberColumnTypeMatcherConverter);
		});
		// Int64
		getDbDataTypes().addBigInt(type -> {
			type.convertColumnTypeMatchers(numberColumnTypeMatcherConverter);
		});
		// GUID
		getDbDataTypes().addUUID("UNIQUEIDENTIFIER", type -> {
			type.setLiteral("'", "'").setDefaultValueLiteral("NEWID()");
		});
		// Single
		getDbDataTypes().addReal(type -> {
		});
		// Single
		getDbDataTypes().addFloat(53);
		FloatType.class.cast(getDbDataTypes().getDbType(DataType.FLOAT)).setDefaultPrecision(53);
		// SmallDateTime
		getDbDataTypes().addSmallDateTime(type -> {
			type.setLiteral("{ts '", "'}").setCreateFormat("SMALLDATETIME")
					.setDefaultValueLiteral(getCurrentDateTimeFunction());
		});
		// DateTime
		getDbDataTypes().addDateTime(type -> {
			// Legacy DATETIME holds at most milliseconds (1/300 s); {ts '...'} rejects more than 3 fractional digits.
			final java.time.format.DateTimeFormatter millis = new java.time.format.DateTimeFormatterBuilder()
					.appendPattern("uuuu-MM-dd HH:mm:ss")
					.appendFraction(java.time.temporal.ChronoField.MILLI_OF_SECOND, 0, 3, true)
					.toFormatter(java.util.Locale.ROOT);
			type.setLiteral("{ts '", "'}").setCreateFormat("DATETIME")
					.setFormatter(dev.sqlapp.data.converter.LocalDateTimeConverter.newInstance().setFormat(millis))
					.setDefaultValueLiteral(getCurrentDateTimeFunction());
		});
		// SmallMoney
		getDbDataTypes().addSmallMoney("SMALLMONEY", type -> {
		});
		// Money
		getDbDataTypes().addMoney("MONEY", type -> {
		});
		// Decimal
		getDbDataTypes().addDecimal(type -> {
			type.addColumnTypeMatcher("DEC");
			type.setMaxPrecision(38).setDefaultPrecision(18).setDefaultScale(0);
		});
		// Numeric
		getDbDataTypes().addNumeric(type -> {
			type.setMaxPrecision(38).setDefaultPrecision(18).setDefaultScale(0);
		});
		// 行バージョン型
		getDbDataTypes().addRowVersion("TIMESTAMP", type -> {
			type.setColumnTypeMatcher("TIMESTAMP", "ROWVERSION");
			type.setLiteral("0x", "");
		});
		// SYSNAME型
		getDbDataTypes().addSqlIdentifierType("SYSNAME");
		// ANYDATA
		getDbDataTypes().addAnyData("SQL_VARIANT");
		// 推奨される型の登録
		getDbDataTypes().registerRecommend(CHAR, NVARCHAR);
		getDbDataTypes().registerRecommend(NCHAR, NVARCHAR);
		getDbDataTypes().registerRecommend(VARCHAR, NVARCHAR);
		getDbDataTypes().registerRecommend(SMALLDATETIME, DATETIME);
	}

	/**
	 * DB製品名
	 */
	@Override
	public String getProductName() {
		return "Microsoft SQL Server";
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see dev.sqlapp.data.db.dialect.DbDialect#getSimpleName()
	 */
	@Override
	public String getSimpleName() {
		return "sqlserver";
	}

	@Override
	public String getIdentitySelectString() {
		return "select SCOPE_IDENTITY()";
	}

	@Override
	public boolean supportsIdentity() {
		return true;
	}

	@Override
	public String getIdentityColumnString() {
		return "IDENTITY NOT NULL";
	}

	/**
	 * DBカタログのサポート
	 */
	@Override
	public boolean supportsCatalog() {
		return true;
	}

	@Override
	public boolean recommendsNTypeChar() {
		return true;
	}

	/**
	 * Bracketed names that keep their case. Qualified names join the parts as they
	 * are given, without quoting them.
	 */
	@Override
	protected IdentifierSyntax createIdentifierSyntax() {
		return new IdentifierSyntax('[', ']', DefaultCase.NonConvert, true) {
			@Override
			public String getObjectFullName(final String catalogName, final String schemaName,
					final String objectName) {
				final StringBuilder builder = new StringBuilder(
						size(catalogName) + size(schemaName) + size(objectName) + 2);
				if (!isEmpty(catalogName)) {
					builder.append(catalogName);
					builder.append('.');
					if (!isEmpty(schemaName)) {
						builder.append(schemaName);
					}
					builder.append('.');
				} else {
					if (!isEmpty(schemaName)) {
						builder.append(schemaName);
						builder.append('.');
					}
				}
				builder.append(objectName);
				return builder.toString();
			}
		};
	}

	@Override
	public String getCurrentDateFunction() {
		return "CAST(CONVERT(VARCHAR(10),CURRENT_TIMESTAMP,121) AS DATETIME)";
	}

	/**
	 * 現在日時の取得関数
	 */
	@Override
	public String getCurrentDateTimeFunction() {
		return "CURRENT_TIMESTAMP";
	}

	/**
	 * 現在日時(Timestamp)の取得関数
	 */
	@Override
	public String getCurrentTimestampFunction() {
		return "CURRENT_TIMESTAMP";
	}

	/**
	 * 現在日時(Timestamp)タイムゾーン付きの取得関数
	 */
	@Override
	public String getCurrentTimestampWithTimeZoneFunction() {
		return "CURRENT_TIMESTAMP";
	}

	@Override
	public String defaultSchema() {
		return "dbo";
	}

	@Override
	public dev.sqlapp.data.db.dialect.defaultvalue.DefaultExpressionSupport getDefaultExpressionSupport() {
		return new SqlServerDefaultExpressionSupport(this);
	}

	/**
	 * 計算列(col AS (expr))のサポート
	 */
	@Override
	public boolean supportsColumnFormula() {
		return true;
	}

	/**
	 * SQL ServerのDROP TABLEにはCASCADE CONSTRAINTSが無い
	 */
	@Override
	public boolean supportsDropCascade() {
		return false;
	}

	/**
	 * SQL Server 2000はNO ACTIONとCASCADEのみ(SET NULL/SET DEFAULTは2005以降)
	 */
	@Override
	public boolean supportsRuleOnDelete(final CascadeRule rule) {
		return rule == CascadeRule.None || rule == CascadeRule.Cascade;
	}

	/**
	 * SQL Server 2000はNO ACTIONとCASCADEのみ(SET NULL/SET DEFAULTは2005以降)
	 */
	@Override
	public boolean supportsRuleOnUpdate(final CascadeRule rule) {
		return rule == CascadeRule.None || rule == CascadeRule.Cascade;
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see
	 * dev.sqlapp.data.db.dialect.Dialect#isOptimisticLockColumn(dev.sqlapp.data.
	 * schemas.Column)
	 */
	@Override
	public boolean isOptimisticLockColumn(final Column column) {
		if (column.getDataType() == DataType.ROWVERSION) {
			return true;
		}
		if (column.getDataType().isBinary() && column.getName().equalsIgnoreCase("TIMESTAMP")) {
			return true;
		}
		return super.isOptimisticLockColumn(column);
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see dev.sqlapp.data.db.dialect.DbDialect#getCatalogReader()
	 */
	@Override
	public CatalogReader getCatalogReader() {
		return new SqlServer2000CatalogReader(this);
	}

	@Override
	public SqlFactoryRegistry createSqlFactoryRegistry() {
		return new SqlServerSqlFactoryRegistry(this);
	}

	@Override
	public SqlServerSqlBuilder createSqlBuilder() {
		return new SqlServerSqlBuilder(this);
	}

	/**
	 * Statements containing ';' end with the {@code GO} batch separator.
	 */
	@Override
	protected SqlScriptSyntax createSqlScriptSyntax() {
		return new SqlScriptSyntax(this, () -> new SqlServerSqlSplitter(this)) {
			@Override
			public void setChangeAndResetSqlDelimiter(final String sql, final SqlTerminator sqlTerminator) {
				if (!sql.contains(";")) {
					return;
				}
				sqlTerminator.setTerminator("GO");
				sqlTerminator.setEndStatementTerminator("GO");
			}
		};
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
		// SQL Serverの一時テーブルは#(ローカル)または##(グローバル)で始まる必要がある
		if (!name.startsWith("#")) {
			name = "#" + name;
		}
		return getObjectFullName(name);
	}

	@Override
	public String getSelectDummyTableName() {
		return null;
	}

	@Override
	public boolean isDdlRollbackable() {
		return true;
	}

	@Override
	protected LiteralSyntax createLiteralSyntax() {
		return new LiteralSyntax(this, LiteralSyntax.Backslash.ORDINARY);
	}

	/**
	 * A computed column is {@code name AS (expression)}; its type follows the
	 * expression.
	 */
	@Override
	public boolean declaresComputedColumnType() {
		return false;
	}

	/**
	 * {@code VARCHAR(n)} counts bytes, also with UTF-8 collations;
	 * {@code NVARCHAR(n)} counts UTF-16 code units.
	 */
	@Override
	public dev.sqlapp.data.db.dialect.CharacterLengthSupport getCharacterLengthSupport(
			final dev.sqlapp.data.db.datatype.DataType dataType) {
		return dev.sqlapp.data.db.dialect.CharacterLengthSupport.NATIONAL_TYPES;
	}

	/**
	 * SQL Server: COUNT_BIG(*) returns a bigint count; ORDER BY is illegal in a
	 * derived table without TOP/OFFSET and derived columns must be named; bracket
	 * identifiers are recognized.
	 */
	@Override
	public CountSqlSyntax getCountSqlSyntax() {
		return CountSqlSyntax.builder().countExpression("COUNT_BIG(*)").orderByAllowedInDerivedTable(false)
				.unnamedColumnsAllowed(false).lexicalSettings(getSqlLexicalSettings()).build();
	}

	@Override
	public dev.sqlapp.jdbc.sql.SqlLexicalSettings getSqlLexicalSettings() {
		return dev.sqlapp.jdbc.sql.SqlLexicalSettings.builder()
				.bracketQuotedIdentifiers(true)
				.nestedBlockComments(true)
				.build();
	}

	/**
	 * Explicit identity values need {@code SET IDENTITY_INSERT table ON}.
	 */
	@Override
	public boolean requiresSessionSettingForExplicitIdentityValues() {
		return true;
	}

	@Override
	public boolean supportsNonEnforcedConstraint(dev.sqlapp.data.schemas.Constraint constraint) {
		return constraint instanceof dev.sqlapp.data.schemas.CheckConstraint || constraint instanceof dev.sqlapp.data.schemas.ForeignKeyConstraint;
	}

	@Override
	public boolean supportsUnvalidatedConstraint(dev.sqlapp.data.schemas.Constraint constraint) {
		return this instanceof SqlServer2005 && (constraint instanceof dev.sqlapp.data.schemas.CheckConstraint || constraint instanceof dev.sqlapp.data.schemas.ForeignKeyConstraint);
	}

	@Override
	public boolean validatesOnEnablingConstraint(dev.sqlapp.data.schemas.Constraint original,
			dev.sqlapp.data.schemas.Constraint requested) {
		return false;
	}

	/**
	 * A request accepts 2,100 procedure parameters. The driver runs a prepared
	 * statement through a system procedure that uses up to three of them.
	 */
	@Override
	public int getMaxStatementParameterCount() {
		return 2097;
	}
}
