/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-mdb.
 *
 * sqlapp-core-mdb is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-mdb is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-mdb.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.data.db.dialect.mdb;

import static dev.sqlapp.util.CommonUtils.LEN_1GB;
import static dev.sqlapp.util.CommonUtils.LEN_2GB;

import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.util.function.Supplier;

import dev.sqlapp.data.converter.Converters;
import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.DefaultCase;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.IdentifierSyntax;
import dev.sqlapp.data.db.dialect.mdb.metadata.MdbCatalogReader;
import dev.sqlapp.data.db.dialect.mdb.sql.MdbSqlFactoryRegistry;
import dev.sqlapp.data.db.dialect.mdb.util.MdbSqlBuilder;
import dev.sqlapp.data.db.metadata.CatalogReader;
import dev.sqlapp.data.db.sql.SqlFactoryRegistry;
import dev.sqlapp.data.schemas.CascadeRule;
import net.ucanaccess.jdbc.UcanaccessResultSet;

/**
 * Microsoft JET固有情報クラス
 * 
 * @author SATOH
 *
 */
public class Mdb extends Dialect {
	/**
	 * serialVersionUID
	 */
	private static final long serialVersionUID = -6002159179591648985L;

	/**
	 * コンストラクタ
	 */
	protected Mdb(Supplier<Dialect> nextVersionDialectSupplier) {
		super(nextVersionDialectSupplier);
	}

	/**
	 * データ型の登録
	 */
	@Override
	protected void registerDataType() {
		// CHAR
		getDbDataTypes().addChar("TEXT", 255, type -> {
			type.setLiteral("'", "'");
		});
		// VARCHAR
		getDbDataTypes().addVarchar("TEXT", 255, type -> {
			// UCanAccess JDBC metadata exposes Access short text as VARCHAR.
			type.addColumnTypeMatcher("VARCHAR");
			type.addColumnTypeMatcher("CHARACTER VARYING");
			type.setLiteral("'", "'");
		});
		// LONGVARCHAR
		getDbDataTypes().addLongVarchar("MEMO", LEN_1GB, type -> {
			type.setColumnTypeMatcher("LONGTEXT", "MEMO");
			type.setLiteral("'", "'").setCreateFormat("MEMO");
		});
		// NCHAR
		getDbDataTypes().addNChar("TEXT", 255, type -> {
			type.setLiteral("'", "'").setDefaultValueLiteral("''");
		});
		// NVARCHAR
		getDbDataTypes().addNVarchar("TEXT", 255, type -> {
			type.setLiteral("'", "'").setDefaultValueLiteral("''");
		});
		// LONGNVARCHAR
		getDbDataTypes().addLongNVarchar("MEMO", LEN_1GB, type -> {
			type.setColumnTypeMatcher("LONGTEXT", "MEMO");
			type.setLiteral("'", "'").setCreateFormat("MEMO").setDefaultValueLiteral("''");
		});
		// NCLOB
		getDbDataTypes().addNClob("MEMO", LEN_1GB, type -> {
			type.setCreateFormat("MEMO").setDefaultValueLiteral("''");
		});
		// Access Binary(n) is stored with variable length; UCanAccess reports it as
		// BINARY or VARBINARY.
		getDbDataTypes().addVarBinary("BINARY", 510, type -> {
			type.addColumnTypeMatcher("VARBINARY");
			type.setLiteral("0x", "");
		});
		// BLOB
		getDbDataTypes().addBlob("OLE", LEN_2GB, type -> {
			type.setColumnTypeMatcher("OLE", "OLEOBJECT");
			type.setCreateFormat("OLE").setLiteral("0x", "");
		});
		// Boolean
		getDbDataTypes().addBoolean(type -> {
			type.addColumnTypeMatcher("LOGICAL", "LOGICAL1", "YESNO");
		});
		// Access Byte is unsigned (0-255). Signed TINYINT is not registered, so it
		// falls back to SHORT through its upper surrogate.
		getDbDataTypes().addUTinyInt("BYTE", type -> {
		});
		// Int16
		// UCanAccess rejects SHORT in DDL; SMALLINT creates Access Integer.
		getDbDataTypes().addSmallInt("SMALLINT", type -> {
			type.addColumnTypeMatcher("SHORT", "INTEGER2");
		});
		// Int32
		getDbDataTypes().addInt("LONG", type -> {
			type.addColumnTypeMatcher("INTEGER", "INT", "INTEGER4");
		});
		// Int64
		getDbDataTypes().addBigInt(type -> {
			type.setPetternColumnTypeMatcher("DECIMAL\\s*\\(\\s*19\\s*,\\s*0\\s*\\)");
			type.setCreateFormat("DECIMAL(19,0)");
		});
		// Serial
		getDbDataTypes().addSerial("COUNTER", type -> {
			type.addColumnTypeMatcher("AUTOINCREMENT");
		});
		// GUID
		// UCanAccess rejects UNIQUEIDENTIFIER in DDL; GUID is the Access name.
		getDbDataTypes().addUUID("GUID", type -> {
			type.addColumnTypeMatcher("UNIQUEIDENTIFIER");
			type.setLiteral("'", "'").setDefaultValueLiteral("GenGUID()");
		});
		// Single
		getDbDataTypes().addReal("SINGLE", type -> {
			type.addColumnTypeMatcher("FLOAT4", "IEEESINGLE", "REAL");
		});
		// Double
		getDbDataTypes().addDouble(type -> {
			// Jet DDL treats NUMERIC as a DOUBLE synonym, but UCanAccess reports Access
			// Decimal columns as NUMERIC. Matching NUMERIC here would lose precision.
			type.addColumnTypeMatcher("FLOAT", "FLOAT8", "IEEEDOUBLE", "NUMBER");
		});
		// Date
		getDbDataTypes().addDateTime("DATETIME", type -> {
			// UCanAccess exposes Access Date/Time columns as JDBC TIMESTAMP.
			type.addColumnTypeMatcher("TIMESTAMP");
			type.setLiteral("#", "#").setJdbcTypeHandler(new DateTimeTypeHandler(DataType.DATETIME.getJdbcType(),
					Converters.standard().getConverter(java.util.Date.class),
					Converters.standard().getConverter(java.time.LocalDateTime.class)));
		});
		// Time
		getDbDataTypes().addTime("TIME", type -> {
			type.useSqlTime();
			type.setLiteral("#", "#");
		});
		// Money
		getDbDataTypes().addMoney("CURRENCY", type -> {
			type.addColumnTypeMatcher("MONEY");
		});
		// Decimal
		getDbDataTypes().addDecimal(type -> {
			type.setMaxPrecision(28).setDefaultPrecision(15).setDefaultScale(0);
		});
		// Numeric
		getDbDataTypes().addNumeric(type -> {
			type.setMaxPrecision(28).setDefaultPrecision(15).setDefaultScale(0);
		});
	}

	/**
	 * DB名
	 */
	@Override
	public String getProductName() {
		return "MS Jet";
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see dev.sqlapp.data.db.dialect.DbDialect#getSimpleName()
	 */
	@Override
	public String getSimpleName() {
		return "msjet";
	}

	@Override
	public String getIdentitySelectString() {
		return "select @@IDENTITY";
	}

	@Override
	public boolean supportsIdentity() {
		return true;
	}

	@Override
	public int getMaxGeneratedKeysBatchSize() {
		return 1;
	}

	/**
	 * UCanAccess 5.5.0 closes the HSQLDB statement of a generated-key result, and
	 * its {@code getMetaData()} then fails with "statement is closed". The wrapped
	 * HSQLDB result stays open and reports the same column.
	 */
	@Override
	public ResultSetMetaData getGeneratedKeysMetaData(final ResultSet generatedKeys) throws SQLException {
		if (generatedKeys instanceof final UcanaccessResultSet direct) {
			return direct.getWrapped().getMetaData();
		}
		if (generatedKeys.isWrapperFor(UcanaccessResultSet.class)) {
			return generatedKeys.unwrap(UcanaccessResultSet.class).getWrapped().getMetaData();
		}
		return super.getGeneratedKeysMetaData(generatedKeys);
	}

	@Override
	public String getIdentityColumnString() {
		return "COUNTER";
	}

	@Override
	public String getCurrentDateFunction() {
		return "DATE()";
	}

	@Override
	public String getCurrentDateTimeFunction() {
		return "NOW()";
	}

	@Override
	public String getCurrentTimestampFunction() {
		return "NOW()";
	}

	@Override
	public String getCurrentTimeFunction() {
		return "TIME()";
	}

	@Override
	public String getSelectDummyTableName() {
		return null;
	}

	@Override
	public boolean supportsValues() {
		return true;
	}

	@Override
	protected IdentifierSyntax createIdentifierSyntax() {
		return new IdentifierSyntax('[', ']', DefaultCase.UpperCase, true);
	}

	@Override
	public boolean supportsDropCascade() {
		return false;
	}

	@Override
	public boolean supportsRuleOnDelete(final CascadeRule rule) {
		return rule == CascadeRule.None || rule == CascadeRule.Cascade || rule == CascadeRule.SetNull;
	}

	@Override
	public boolean supportsRuleOnUpdate(final CascadeRule rule) {
		return rule == CascadeRule.None || rule == CascadeRule.Cascade;
	}

	@Override
	public CatalogReader getCatalogReader() {
		return new MdbCatalogReader(this);
	}

	@Override
	public SqlFactoryRegistry createSqlFactoryRegistry() {
		return new MdbSqlFactoryRegistry(this);
	}

	/**
	 * Session operations of row purge. See
	 * {@link dev.sqlapp.data.db.dialect.mdb.purge.MdbMaintenanceSessionSupport}.
	 */
	@Override
	public dev.sqlapp.data.db.maintenance.MaintenanceSessionSupport createMaintenanceSessionSupport() {
		return new dev.sqlapp.data.db.dialect.mdb.purge.MdbMaintenanceSessionSupport();
	}

	/**
	 * Row purge by {@code DELETE ... LIMIT ?} through UCanAccess. See
	 * {@link dev.sqlapp.data.db.dialect.mdb.purge.MdbRowPurgeSupport}.
	 */
	@Override
	public dev.sqlapp.data.db.maintenance.purge.RowPurgeSupport createRowPurgeSupport() {
		return new dev.sqlapp.data.db.dialect.mdb.purge.MdbRowPurgeSupport(this);
	}

	@Override
	public MdbSqlBuilder createSqlBuilder() {
		return new MdbSqlBuilder(this);
	}

	/**
	 * {@code TEXT(n)} counts characters.
	 */
	@Override
	public dev.sqlapp.data.db.dialect.CharacterLengthSupport getCharacterLengthSupport(
			final dev.sqlapp.data.db.datatype.DataType dataType) {
		return dev.sqlapp.data.db.dialect.CharacterLengthSupport.CHARACTERS;
	}

	@Override
	public boolean supportsNonEnforcedConstraint(dev.sqlapp.data.schemas.Constraint constraint) {
		return constraint instanceof dev.sqlapp.data.schemas.ForeignKeyConstraint;
	}
}
