/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-hirdb.
 *
 * sqlapp-core-hirdb is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-hirdb is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-hirdb.  If not, see <http://www.gnu.org/licenses/>.
 */
package dev.sqlapp.data.db.dialect.hirdb;

import java.util.function.Supplier;
import java.nio.charset.Charset;
import java.util.Map;
import java.util.Objects;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.LiteralSyntax;
import dev.sqlapp.data.db.dialect.SqlScriptSyntax;
import dev.sqlapp.data.db.dialect.hirdb.metadata.HiRDBCatalogReader;
import dev.sqlapp.data.db.dialect.hirdb.sql.HiRDBSqlFactoryRegistry;
import dev.sqlapp.data.db.metadata.CatalogReader;
import dev.sqlapp.data.db.sql.SqlFactoryRegistry;

/**
 * Experimental HiRDB Version 10 dialect, based on the SQL reference
 * (3020-6-561-90). Selected behavior is verified on server/driver 10-00.
 * Earlier major versions are not claimed supported.
 */
public class HiRDB extends Dialect {
	private static final long serialVersionUID = 1L;
	/**
	 * Actual server charset for XML writes and BINARY reads; no inferred default.
	 */
	public static final String XML_JDBC_CHARSET_OPTION = "hirdb.xmlJdbcCharset";
	/** Maximum encoded XML transport length; above 32000 selects BINARY. */
	public static final String XML_JDBC_LIMIT_OPTION = "hirdb.xmlJdbcMaxBytes";
	/** Encoding of binary SQL_CHECKS source; no inferred default. */
	public static final String METADATA_CHARSET_OPTION = "hirdb.metadataCharset";
	/** Placement matching PDCNSTRNTNAME / pd_constraint_name. */
	public static final String CONSTRAINT_NAME_POSITION_OPTION = "hirdb.constraintNamePosition";

	/**
	 * HiRDB's normal default is LEADING; TRAILING enables XDM/RD-compatible syntax.
	 */
	public enum ConstraintNamePosition {
		/** SQL-standard placement before the constraint definition. */
		LEADING,
		/** XDM/RD-compatible placement after the constraint definition. */
		TRAILING
	}

	/** Canonical charset name retained with serialized dialect settings. */
	private final String metadataCharsetName;
	/** Actual server charset for bounded XML transport. */
	private final String xmlJdbcCharsetName;
	/** Maximum encoded XML transport length in bytes. */
	private final int xmlJdbcMaxBytes;
	/** Named-constraint placement retained with serialized dialect settings. */
	private final ConstraintNamePosition constraintNamePosition;

	/**
	 * Creates this HiRDB component.
	 *
	 * @param nextVersionDialectSupplier next dialect version
	 */
	protected HiRDB(Supplier<Dialect> nextVersionDialectSupplier) {
		this(nextVersionDialectSupplier, null, ConstraintNamePosition.LEADING, null, 32000);
	}

	private HiRDB(Supplier<Dialect> nextVersionDialectSupplier, String metadataCharsetName,
			ConstraintNamePosition constraintNamePosition, String xmlJdbcCharsetName, int xmlJdbcMaxBytes) {
		super(nextVersionDialectSupplier);
		this.metadataCharsetName = metadataCharsetName;
		this.xmlJdbcCharsetName = xmlJdbcCharsetName;
		this.xmlJdbcMaxBytes = xmlJdbcMaxBytes;
		getDbDataTypes().getDbType(dev.sqlapp.data.db.datatype.DataType.SQLXML)
				.setJdbcTypeHandler(new HiRDBXmlJdbcTypeHandler(xmlJdbcCharsetName, xmlJdbcMaxBytes));
		this.constraintNamePosition = constraintNamePosition;
	}

	/**
	 * Returns a configured copy without changing the shared default dialect.
	 *
	 * @param options optional HiRDB dialect options
	 * @return configured dialect
	 */
	public HiRDB withOptions(Map<String, String> options) {
		if (options == null || options.isEmpty())
			return this;
		String charset = metadataCharsetName;
		String xmlCharset = xmlJdbcCharsetName;
		int xmlLimit = xmlJdbcMaxBytes;
		ConstraintNamePosition position = constraintNamePosition;
		for (var entry : options.entrySet()) {
			String value = entry.getValue();
			if (value == null || value.isBlank())
				throw new IllegalArgumentException("HiRDB option requires a value: " + entry.getKey());
			if (METADATA_CHARSET_OPTION.equals(entry.getKey())) {
				try {
					charset = Charset.forName(value.strip()).name();
				} catch (IllegalArgumentException ex) {
					throw new IllegalArgumentException("Invalid " + METADATA_CHARSET_OPTION + ": " + value, ex);
				}
			} else if (XML_JDBC_CHARSET_OPTION.equals(entry.getKey())) {
				xmlCharset = Charset.forName(value.strip()).name();
				if (!java.util.Arrays.equals("<?xml".getBytes(Charset.forName(xmlCharset)),
						"<?xml".getBytes(java.nio.charset.StandardCharsets.US_ASCII)))
					throw new IllegalArgumentException("HiRDB XML JDBC charset must be ASCII compatible");
			} else if (XML_JDBC_LIMIT_OPTION.equals(entry.getKey())) {
				try {
					xmlLimit = Integer.parseInt(value);
				} catch (NumberFormatException ex) {
					throw new IllegalArgumentException("Invalid XML JDBC byte limit", ex);
				}
				if (xmlLimit < 1 || xmlLimit > 5_000_000)
					throw new IllegalArgumentException("HiRDB XML JDBC byte limit must be 1..5000000");
			} else if (CONSTRAINT_NAME_POSITION_OPTION.equals(entry.getKey())) {
				try {
					position = ConstraintNamePosition.valueOf(value.strip().toUpperCase(java.util.Locale.ROOT));
				} catch (IllegalArgumentException ex) {
					throw new IllegalArgumentException(CONSTRAINT_NAME_POSITION_OPTION + " must be LEADING or TRAILING",
							ex);
				}
			} else
				throw new IllegalArgumentException("Unsupported HiRDB option: " + entry.getKey());
		}
		return new HiRDB(() -> null, charset, position, xmlCharset, xmlLimit);
	}

	/**
	 * Gets the binary CHECK source encoding.
	 *
	 * @return configured encoding, or null when unspecified
	 */
	public Charset getMetadataCharset() {
		return metadataCharsetName == null ? null : Charset.forName(metadataCharsetName);
	}

	/**
	 * Gets the named-constraint placement.
	 *
	 * @return configured placement of named CHECK and FOREIGN KEY constraints
	 */
	public ConstraintNamePosition getConstraintNamePosition() {
		return constraintNamePosition;
	}

	@Override
	public boolean equals(Object obj) {
		return super.equals(obj) && obj instanceof HiRDB other
				&& Objects.equals(metadataCharsetName, other.metadataCharsetName)
				&& constraintNamePosition == other.constraintNamePosition
				&& Objects.equals(xmlJdbcCharsetName, other.xmlJdbcCharsetName)
				&& xmlJdbcMaxBytes == other.xmlJdbcMaxBytes;
	}

	@Override
	public int hashCode() {
		return Objects.hash(super.hashCode(), metadataCharsetName, constraintNamePosition, xmlJdbcCharsetName,
				xmlJdbcMaxBytes);
	}

	@Override
	protected void registerDataType() {
		getDbDataTypes().addChar(30000, t -> t.addColumnTypeMatcher("MCHAR"));
		getDbDataTypes().addVarchar(32000, t -> t.addColumnTypeMatcher("MVARCHAR"));
		getDbDataTypes().addNChar(15000);
		getDbDataTypes().addNVarchar(16000);
		getDbDataTypes().addSmallInt(t -> {
		});
		getDbDataTypes().addInt();
		getDbDataTypes().addDecimal(t -> {
			t.setMaxPrecision(38).setMaxScale(38).setDefaultPrecision(15).setDefaultScale(0);
			t.addColumnTypeMatcher("LARGE DECIMAL");
			t.addColumnTypeMatcher("LARGE DEC");
		});
		getDbDataTypes()
				.addNumeric(t -> t.setMaxPrecision(38).setMaxScale(38).setDefaultPrecision(15).setDefaultScale(0));
		getDbDataTypes().addReal(t -> {
			t.addColumnTypeMatcher("SMALLFLT");
			t.setCreateFormat("SMALLFLT");
		});
		getDbDataTypes().addDouble(t -> {
			t.addColumnTypeMatcher("FLOAT");
			t.setCreateFormat("FLOAT");
		});
		getDbDataTypes().addDate(t -> t.useSqlDate().setLiteral("DATE('", "')"));
		getDbDataTypes().addTime(t -> t.useSqlTime().setLiteral("TIME('", "')").setCreateFormat("TIME"));
		getDbDataTypes().addTimestamp(
				t -> t.useSqlTimestamp().setDefaultPrecision(0).setMaxPrecision(6).setLiteral("TIMESTAMP('", "')"));
		getDbDataTypes().addVarBinary("BINARY", Integer.MAX_VALUE, t -> t.setLiteral("X'", "'"));
		getDbDataTypes().addBlob(Integer.MAX_VALUE, t -> t.setLiteral("X'", "'"));
		getDbDataTypes().addSqlXml("XML", t -> {
			t.addColumnTypeMatcher("MASTER\\.XML");
			t.setCreateFormat("MASTER.XML");
			t.setJdbcTypeHandler(new HiRDBXmlJdbcTypeHandler(null, 32000));
		});
		getDbDataTypes().addIntervalYearToDay(t -> {
			t.setCreateFormat("INTERVAL YEAR TO DAY");
			t.setJdbcTypeHandler(
					new HiRDBIntervalJdbcTypeHandler(dev.sqlapp.data.db.datatype.DataType.INTERVAL_YEAR_TO_DAY));
			// YEAR TO DAY is not a standard qualifier, so it has no standard text.
			var converter = new dev.sqlapp.data.converter.IntervalColumnConverter(t.getDataType());
			t.setConverter(converter).setFormatter(converter);
		});
		getDbDataTypes().addIntervalHourToSecond(t -> {
			t.setCreateFormat("INTERVAL HOUR TO SECOND");
			t.setJdbcTypeHandler(
					new HiRDBIntervalJdbcTypeHandler(dev.sqlapp.data.db.datatype.DataType.INTERVAL_HOUR_TO_SECOND));
			var converter = new dev.sqlapp.data.converter.StandardIntervalConverter(t.getDataType());
			t.setConverter(converter).setFormatter(converter);
		});
		for (var type : java.util.List.of(dev.sqlapp.data.db.datatype.DataType.INT,
				dev.sqlapp.data.db.datatype.DataType.SMALLINT, dev.sqlapp.data.db.datatype.DataType.DECIMAL,
				dev.sqlapp.data.db.datatype.DataType.NUMERIC, dev.sqlapp.data.db.datatype.DataType.CHAR,
				dev.sqlapp.data.db.datatype.DataType.VARCHAR, dev.sqlapp.data.db.datatype.DataType.NCHAR,
				dev.sqlapp.data.db.datatype.DataType.NVARCHAR, dev.sqlapp.data.db.datatype.DataType.REAL,
				dev.sqlapp.data.db.datatype.DataType.DOUBLE, dev.sqlapp.data.db.datatype.DataType.DATE,
				dev.sqlapp.data.db.datatype.DataType.TIME, dev.sqlapp.data.db.datatype.DataType.TIMESTAMP)) {
			var dbType = getDbDataTypes().getDbType(type);
			if (dbType != null && !(dbType.getJdbcTypeHandler() instanceof HiRDBArrayJdbcTypeHandler)) {
				int jdbcType = switch (type) {
				case DOUBLE -> java.sql.Types.FLOAT;
				case NCHAR -> java.sql.Types.CHAR;
				case NVARCHAR -> java.sql.Types.VARCHAR;
				case NUMERIC -> java.sql.Types.DECIMAL;
				default -> type.getJdbcType().getVendorTypeNumber();
				};
				dbType.setJdbcTypeHandler(new HiRDBArrayJdbcTypeHandler(dbType.getJdbcTypeHandler(), jdbcType));
			}
		}

	}

	@Override
	public String getProductName() {
		return "HiRDB";
	}

	@Override
	protected dev.sqlapp.data.db.dialect.ColumnMigration.Result convertColumnForMigration(
			dev.sqlapp.data.schemas.Column source) {
		var result = HiRDBColumnMigration.convert(source);
		return result == null ? super.convertColumnForMigration(source) : result;
	}

	@Override
	public void validateJdbcBatchInsert(java.sql.Connection connection, dev.sqlapp.data.schemas.Table table)
			throws java.sql.SQLException {
		HiRDBBatchInsertSupport.validate(connection, table);
	}

	@Override
	public dev.sqlapp.jdbc.sql.SqlLexicalSettings getSqlLexicalSettings() {
		return dev.sqlapp.jdbc.sql.SqlLexicalSettings.builder()
				.nestedBlockComments(true)
				.build();
	}

	/**
	 * Creates a table privilege with options supported by HiRDB's GRANT/REVOKE.
	 *
	 * @param schema    table owner
	 * @param table     table name
	 * @param grantee   user or PUBLIC
	 * @param privilege SELECT, INSERT, UPDATE, DELETE or ALL
	 * @return canonical privilege model for the SQL factory
	 */
	public dev.sqlapp.data.schemas.ObjectPrivilege createTablePrivilege(String schema, String table, String grantee,
			String privilege) {
		return new dev.sqlapp.data.schemas.ObjectPrivilege().setSchemaName(schema).setObjectName(table)
				.setGranteeName(grantee).setPrivilege(privilege).setHierarchy(false)
				.setState(dev.sqlapp.data.schemas.PrivilegeState.Grant);
	}

	/**
	 * Creates an RD-area privilege using the canonical object privilege model.
	 *
	 * @param area    native RD-area name
	 * @param grantee user or PUBLIC
	 * @return privilege model for GRANT or REVOKE
	 */
	public dev.sqlapp.data.schemas.ObjectPrivilege createRdAreaPrivilege(String area, String grantee) {
		if (area == null || area.isBlank() || grantee == null || grantee.isBlank())
			throw new IllegalArgumentException("HiRDB RD-area privilege requires area and grantee");
		return new dev.sqlapp.data.schemas.ObjectPrivilege().setObjectName(area).setGranteeName(grantee)
				.setPrivilege("RDAREA").setHierarchy(false).setState(dev.sqlapp.data.schemas.PrivilegeState.Grant);
	}

	/**
	 * Plans a destructive RANGE split/merge without executing it. Unload affected
	 * data before execution, then reload and verify referential integrity.
	 *
	 * @param original complete current table model
	 * @param target   desired model, differing only in partition layout
	 * @return SQL, exact affected areas and required product/data-reload conditions
	 */
	public HiRDBRangePartitionChangePlan planRangePartitionChange(dev.sqlapp.data.schemas.Table original,
			dev.sqlapp.data.schemas.Table target) {
		return dev.sqlapp.data.db.dialect.hirdb.sql.HiRDBRangePartitionPlanner.plan(this, original, target);
	}

	/**
	 * Prepares explicit append-only local pdload files. Native execution is outside
	 * JDBC transactions and requires the server's actual encoding and environment.
	 *
	 * @param table         destination model and input rows
	 * @param directory     new package directory
	 * @param serverCharset actual local server character encoding
	 * @return reviewable one-shot native load package
	 * @throws java.io.IOException on file, encoding or value validation errors
	 */
	public HiRDBNativeLoad.Plan prepareNativeLoad(dev.sqlapp.data.schemas.Table table, java.nio.file.Path directory,
			java.nio.charset.Charset serverCharset) throws java.io.IOException {
		return HiRDBNativeLoad.prepare(table, directory, serverCharset);
	}

	/**
	 * Plans general table replacement, preserving the original as a named backup.
	 *
	 * @param original    current complete table
	 * @param target      desired complete table
	 * @param stagingName unused staging name in the same schema
	 * @param backupName  unused name for the retained original
	 * @return phased SQL with mandatory verification prerequisites
	 */
	public dev.sqlapp.data.db.dialect.hirdb.sql.HiRDBTableRebuildPlan planTableRebuild(
			dev.sqlapp.data.schemas.Table original, dev.sqlapp.data.schemas.Table target, String stagingName,
			String backupName) {
		return planTableRebuild(original, target, stagingName, backupName, java.util.Map.of());
	}

	/**
	 * Adds explicit native expressions for changed/new copy columns. Never executes
	 * the plan.
	 *
	 * @param original    current complete table
	 * @param target      desired complete table
	 * @param stagingName unused staging name in the same schema
	 * @param backupName  unused name for the retained original
	 * @param expressions explicitly reviewed expressions keyed by target column
	 * @return phased SQL with mandatory verification prerequisites
	 */
	public dev.sqlapp.data.db.dialect.hirdb.sql.HiRDBTableRebuildPlan planTableRebuild(
			dev.sqlapp.data.schemas.Table original, dev.sqlapp.data.schemas.Table target, String stagingName,
			String backupName, java.util.Map<String, String> expressions) {
		return dev.sqlapp.data.db.dialect.hirdb.sql.HiRDBTableRebuildPlan.prepare(this, original, target, stagingName,
				backupName, expressions);
	}

	/**
	 * Plans replacement including explicit ordered views and grants.
	 * 
	 * @param original     complete current table and owning Schema (for trigger/FK
	 *                     inventory)
	 * @param target       desired table with canonical constraints
	 * @param stagingName  new staging name
	 * @param backupName   retained original name
	 * @param expressions  explicit conversion expressions
	 * @param dependencies complete ordered views and grants
	 * @return reviewable copy and dependency-aware cutover SQL
	 */
	public dev.sqlapp.data.db.dialect.hirdb.sql.HiRDBTableRebuildPlan planTableRebuild(
			dev.sqlapp.data.schemas.Table original, dev.sqlapp.data.schemas.Table target, String stagingName,
			String backupName, java.util.Map<String, String> expressions,
			dev.sqlapp.data.db.dialect.hirdb.sql.HiRDBTableRebuildPlan.Dependencies dependencies) {
		return dev.sqlapp.data.db.dialect.hirdb.sql.HiRDBTableRebuildPlan.prepare(this, original, target, stagingName,
				backupName, expressions, dependencies);
	}

	/**
	 * Advances a noncycling sequence past a required imported-key/source-next
	 * bound.
	 * 
	 * @param connection   exclusively owned idle auto-commit connection
	 * @param sequence     qualified sequence identity
	 * @param requiredNext inclusive bound in the actual increment direction
	 * @return next-value observation after consuming at most 1000 values
	 * @throws java.sql.SQLException on synchronization, budget or cleanup failure
	 */
	public HiRDBSequenceSynchronization.Result synchronizeSequence(java.sql.Connection connection,
			dev.sqlapp.data.schemas.Sequence sequence, java.math.BigInteger requiredNext) throws java.sql.SQLException {
		return synchronizeSequence(connection, sequence, requiredNext, 1000);
	}

	/**
	 * Advances with an explicit consumption budget; consumers must be quiesced.
	 * 
	 * @param connection    exclusively owned idle auto-commit connection
	 * @param sequence      qualified sequence identity
	 * @param requiredNext  inclusive required bound, not the last issued value
	 * @param maximumValues positive bound on consumed sequence values
	 * @return actual observed next value; sequence consumption cannot be rolled
	 *         back
	 * @throws java.sql.SQLException on synchronization, budget or cleanup failure
	 */
	public HiRDBSequenceSynchronization.Result synchronizeSequence(java.sql.Connection connection,
			dev.sqlapp.data.schemas.Sequence sequence, java.math.BigInteger requiredNext, int maximumValues)
			throws java.sql.SQLException {
		return HiRDBSequenceSynchronization.synchronize(this, connection, sequence, requiredNext, maximumValues);
	}

	/**
	 * Copies public SQL-defined UDT rows in an owned destination transaction.
	 *
	 * @param source      connection whose consistent read is owned by the caller
	 * @param destination separate idle auto-commit connection
	 * @param sourceTable complete source model
	 * @param targetTable complete distinct destination model with a scalar PK
	 * @param types       canonical UDTs including inherited and nested dependencies
	 * @return committed counts; no independent value fingerprint is implied
	 * @throws java.sql.SQLException on read, bind, verification or transaction
	 *                               failure
	 */
	public HiRDBUdtTransfer.Result copyUdtRows(java.sql.Connection source, java.sql.Connection destination,
			dev.sqlapp.data.schemas.Table sourceTable, dev.sqlapp.data.schemas.Table targetTable,
			java.util.Collection<dev.sqlapp.data.schemas.Type> types) throws java.sql.SQLException {
		return HiRDBUdtTransfer.copy(this, source, destination, sourceTable, targetTable, types);
	}

	/**
	 * Reads provider registrations and reports manual runtime/licensing
	 * prerequisites.
	 *
	 * @param connection explicitly selected HiRDB connection
	 * @param schema     canonical target schema
	 * @return read-only assessment; registration is not execution compatibility
	 * @throws java.sql.SQLException on JDBC/catalog failure
	 */
	public HiRDBEnvironmentAssessment.Result assessEnvironment(java.sql.Connection connection,
			dev.sqlapp.data.schemas.Schema schema) throws java.sql.SQLException {
		return HiRDBEnvironmentAssessment.inspect(connection, schema);
	}

	/**
	 * Prepares lazy native input, including bounded-memory BLOB/XML streams.
	 *
	 * @param table         canonical destination model
	 * @param rows          raw rows keyed by canonical column names; consumed
	 *                      streams close
	 * @param directory     new package directory
	 * @param serverCharset actual server charset
	 * @return reviewable one-shot plan
	 * @throws java.io.IOException on input or file failures
	 */
	public HiRDBNativeLoad.Plan prepareNativeLoad(dev.sqlapp.data.schemas.Table table,
			Iterable<? extends java.util.Map<String, ?>> rows, java.nio.file.Path directory,
			java.nio.charset.Charset serverCharset) throws java.io.IOException {
		return HiRDBNativeLoad.prepare(table, rows, directory, serverCharset);
	}

	/**
	 * Plans HASH RD-area append and coordinated index/key/BLOB/UDT attribute
	 * storage.
	 *
	 * @param original complete current table
	 * @param target   complete desired table
	 * @return SQL with an explicit pdrbal requirement for rebalancing hashes
	 */
	public HiRDBHashPartitionChangePlan planHashPartitionChange(dev.sqlapp.data.schemas.Table original,
			dev.sqlapp.data.schemas.Table target) {
		return dev.sqlapp.data.db.dialect.hirdb.sql.HiRDBHashPartitionPlanner.plan(this, original, target);
	}

	/**
	 * Prepares an explicit native rebalancing operation after HASH append.
	 *
	 * @param table     complete target table with HASHA..HASHF
	 * @param directory new plan directory
	 * @return one-shot pdrbal plan, outside JDBC transactions
	 * @throws java.io.IOException on preparation failure
	 */
	public HiRDBNativeRebalance.Plan prepareNativeRebalance(dev.sqlapp.data.schemas.Table table,
			java.nio.file.Path directory) throws java.io.IOException {
		return HiRDBNativeRebalance.prepare(table, directory);
	}

	@Override
	public String getSimpleName() {
		return "hirdb";
	}

	@Override
	public String getCharacterLengthExpression(dev.sqlapp.data.schemas.Column column, String expression) {
		if (column == null || column.getDataType() == null || column.getArrayDimension() != 0)
			return null;
		return switch (column.getDataType()) {
		case NCHAR, NVARCHAR -> "LENGTH(" + expression + ")";
		case CHAR, VARCHAR -> {
			if (column.getCharacterSet() != null)
				yield null; // No implicit conversion between configured character sets.
			if ("MCHAR".equals(column.getDataTypeName()) || "MVARCHAR".equals(column.getDataTypeName()))
				yield "LENGTH(" + expression + ")";
			yield "LENGTH(CAST(" + expression + " AS MVARCHAR(32000)))";
		}
		default -> null;
		};
	}

	@Override
	public dev.sqlapp.data.db.dialect.defaultvalue.DefaultExpressionSupport getDefaultExpressionSupport() {
		return new HiRDBDefaultExpressionSupport(this);
	}

	@Override
	public boolean isTemporaryTableSessionDrop() {
		return false; // GLOBAL TEMPORARY definitions survive disconnect.
	}

	@Override
	public String getTemporaryTableName(dev.sqlapp.data.schemas.Table table, String prefix, String suffix,
			boolean withSchema) {
		if (table.getName() == null || table.getName().isBlank())
			throw new IllegalArgumentException("HiRDB temporary table requires a name");
		String name = (prefix == null ? "" : prefix) + table.getName() + (suffix == null ? "" : suffix);
		return getObjectFullName(withSchema ? table.getSchemaName() : null, name);
	}

	@Override
	public boolean supportsLimitOffset() {
		return true;
	}

	@Override
	public dev.sqlapp.data.db.dialect.hirdb.util.HiRDBSqlBuilder createSqlBuilder() {
		return new dev.sqlapp.data.db.dialect.hirdb.util.HiRDBSqlBuilder(this);
	}

	@Override
	public boolean supportsSequence() {
		return true;
	}

	/** Type4 JDBC 10-00 accepts 0..4096 for Statement and ResultSet hints. */
	@Override
	public int getMaxFetchSize() {
		return 4096;
	}

	/** The 10-00 Type4 driver rejects RETURN_GENERATED_KEYS. */
	@Override
	public boolean supportsGeneratedKeys() {
		return false;
	}

	@Override
	public String getSequenceNextValString(String sequenceName) {
		throw new UnsupportedOperationException(
				"Use HiRDB NEXT VALUE FOR in a table query or DML; a standalone dummy-table query is not implemented");
	}

	@Override
	protected SqlScriptSyntax createSqlScriptSyntax() {
		return new SqlScriptSyntax(this, () -> new dev.sqlapp.data.db.dialect.hirdb.util.HiRDBSqlSplitter(this));
	}

	@Override
	public boolean supportsRuleOnDelete(dev.sqlapp.data.schemas.CascadeRule rule) {
		return rule == dev.sqlapp.data.schemas.CascadeRule.None || rule == dev.sqlapp.data.schemas.CascadeRule.Cascade
				|| rule == dev.sqlapp.data.schemas.CascadeRule.Restrict;
	}

	@Override
	public boolean supportsRuleOnUpdate(dev.sqlapp.data.schemas.CascadeRule rule) {
		return supportsRuleOnDelete(rule);
	}

	@Override
	public boolean supportsVirtualGeneratedColumns() {
		return false;
	}

	@Override
	public String getCurrentDateFunction() {
		return "CURRENT_DATE";
	}

	@Override
	public String getCurrentTimestampWithTimeZoneFunction() {
		return null;
	}

	@Override
	public String getSelectDummyTableName() {
		throw new UnsupportedOperationException("HiRDB dummy-table SELECT is not implemented");
	}

	@Override
	public CatalogReader getCatalogReader() {
		return new HiRDBCatalogReader(this);
	}

	@Override
	public SqlFactoryRegistry createSqlFactoryRegistry() {
		return new HiRDBSqlFactoryRegistry(this);
	}

	/**
	 * Standard string literals; arrays, XML, intervals and {@code MCHAR} values
	 * have their own literals, and SQL-defined UDT values are refused.
	 */
	@Override
	protected LiteralSyntax createLiteralSyntax() {
		return new LiteralSyntax(this, LiteralSyntax.Backslash.ORDINARY) {
			@Override
			public String getSqlValueDefinition(final dev.sqlapp.data.schemas.Column column, final Object value) {
				if (value != null
						&& (column.getDataType() == dev.sqlapp.data.db.datatype.DataType.OTHER
								|| column.getDataType() == dev.sqlapp.data.db.datatype.DataType.STRUCT)
						&& column.getSpecifics().containsKey("hirdb.UDT_NAME"))
					throw new UnsupportedOperationException(
							"Use copyUdtRows for public SQL-defined UDT transfer; generic scalar SQL literals cannot represent UDT values");
				if (value != null && column.getArrayDimension() > 0) {
					int bound = column.getArrayDimensionUpperBound();
					if (column.getArrayDimension() != 1 || column.getArrayDimensionLowerBound() != 1 || bound < 2
							|| bound > 30000)
						throw new IllegalArgumentException(
								"HiRDB array literals require inclusive bounds 1..N, N=2..30000");
					var values = new java.util.ArrayList<Object>();
					if (value instanceof java.util.Collection<?> collection) {
						if (collection.size() > bound)
							throw new IllegalArgumentException("HiRDB array exceeds its maximum element count");
						values.addAll(collection);
					} else if (value.getClass().isArray()) {
						int length = java.lang.reflect.Array.getLength(value);
						if (length > bound)
							throw new IllegalArgumentException("HiRDB array exceeds its maximum element count");
						for (int i = 0; i < length; i++)
							values.add(java.lang.reflect.Array.get(value, i));
					} else
						throw new IllegalArgumentException("HiRDB array literals require an array or Collection");
					if (values.isEmpty())
						return "NULL"; // Native HiRDB arrays represent zero elements as NULL.
					var scalar = column.clone().setArrayDimension(0).setArrayDimensionLowerBound(0)
							.setArrayDimensionUpperBound(0);
					var literals = new java.util.StringJoiner(",", "ARRAY[", "]");
					for (Object element : values) {
						if (element != null
								&& (element instanceof java.util.Collection<?> || element.getClass().isArray()))
							throw new IllegalArgumentException("HiRDB arrays cannot contain nested arrays");
						literals.add(getSqlValueDefinition(scalar, element));
					}
					return literals.toString();
				}
				if (value != null && column.getDataType() == dev.sqlapp.data.db.datatype.DataType.SQLXML) {
					if (!(value instanceof String text))
						throw new IllegalArgumentException(
								"HiRDB XML literals require XML text; direct XML JDBC values are not supported");
					return "XMLPARSE(DOCUMENT " + toStringLiteral(text) + " PRESERVE WHITESPACE)";
				}
				if (value != null && (column.getDataType() == dev.sqlapp.data.db.datatype.DataType.INTERVAL_YEAR_TO_DAY
						|| column.getDataType() == dev.sqlapp.data.db.datatype.DataType.INTERVAL_HOUR_TO_SECOND))
					return new HiRDBIntervalJdbcTypeHandler(column.getDataType()).literal(value);
				if (value instanceof String text
						&& ("MCHAR".equals(column.getDataTypeName()) || "MVARCHAR".equals(column.getDataTypeName())))
					return "M" + toStringLiteral(text);
				if (value != null && column.getDataType() != null) {
					// Character constants also work in DEFAULT, unlike DATE/TIME/TIMESTAMP calls.
					// Validate before formatting so neither the server nor a formatter loses digits.
					switch (column.getDataType()) {
					case DATE:
						var date = (java.time.LocalDate) getDbDataType(column).getConverter().convertObject(value);
						return date == null ? "NULL" : toStringLiteral(date.toString());
					case TIME:
						var time = (java.time.LocalTime) getDbDataType(column).getConverter().convertObject(value);
						if (time == null)
							return "NULL";
						if (time.getNano() != 0)
							throw new IllegalArgumentException("HiRDB TIME cannot represent fractional seconds: column="
									+ column.getName() + ", value=" + value + ", precision=0");
						return toStringLiteral(time.format(java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss")));
					case TIMESTAMP:
						long precision = column.getLength() == null ? 0 : column.getLength();
						if (precision != 0 && precision != 2 && precision != 4 && precision != 6)
							throw new IllegalArgumentException("HiRDB TIMESTAMP precision must be 0, 2, 4 or 6: column="
									+ column.getName() + ", value=" + value + ", precision=" + precision);
						var timestamp = (java.time.LocalDateTime) getDbDataType(column).getConverter()
								.convertObject(value);
						if (timestamp == null)
							return "NULL";
						int unit = switch ((int) precision) {
						case 0 -> 1_000_000_000;
						case 2 -> 10_000_000;
						case 4 -> 100_000;
						default -> 1_000;
						};
						if (timestamp.getNano() % unit != 0)
							throw new IllegalArgumentException("HiRDB TIMESTAMP(" + precision
									+ ") cannot represent the value without losing fractional seconds: column="
									+ column.getName() + ", value=" + value + ", precision=" + precision);
						String text = timestamp.format(java.time.format.DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss"));
						if (precision != 0)
							text += "." + String.format(java.util.Locale.ROOT, "%09d", timestamp.getNano())
									.substring(0, (int) precision);
						return toStringLiteral(text);
					default:
						break;
					}
				}
				return super.getSqlValueDefinition(column, value);
			}
		};
	}

	@Override
	public boolean setDbType(dev.sqlapp.data.db.datatype.DataType type, String nativeType, Long length, Integer scale,
			dev.sqlapp.data.schemas.properties.DataTypeLengthProperties<?> column) {
		boolean matched = super.setDbType(type, nativeType, length, scale, column);
		if (matched && nativeType != null && nativeType.strip().matches("(?i)M(?:VAR)?CHAR(?:\\s*\\(.*\\))?")) {
			column.setDataTypeName(nativeType.strip().toUpperCase(java.util.Locale.ROOT).replaceFirst("\\s*\\(.*", ""));
		}
		return matched;
	}

	/**
	 * {@code CHAR(n)} and {@code VARCHAR(n)} count bytes; {@code NCHAR} holds only
	 * double-byte national characters.
	 */
	@Override
	public dev.sqlapp.data.db.dialect.CharacterLengthSupport getCharacterLengthSupport(
			final dev.sqlapp.data.db.datatype.DataType dataType) {
		return dev.sqlapp.data.db.dialect.CharacterLengthSupport.BYTES;
	}

	/**
	 * HiRDB Version 10 permits 30,000 row value expressions in one IN predicate.
	 * Verified with literals and binds on server/Type4 JDBC 10-00 (2026-12-28).
	 * The driver/server also limits a statement to 30,000 parameters.
	 */
	@Override
	public int getMaxInListSize() {
		return 30000;
	}
}
