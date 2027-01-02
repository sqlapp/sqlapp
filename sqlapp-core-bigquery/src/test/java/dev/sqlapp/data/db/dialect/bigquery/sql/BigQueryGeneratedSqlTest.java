/*
 * Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-bigquery.
 */
package dev.sqlapp.data.db.dialect.bigquery.sql;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Locale;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.bigquery.metadata.BigQueryColumnReader;
import dev.sqlapp.data.db.dialect.bigquery.metadata.BigQueryFunctionReader;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Function;
import dev.sqlapp.data.schemas.MaterializedView;
import dev.sqlapp.data.schemas.NamedArgument;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.UniqueConstraint;
import dev.sqlapp.data.schemas.View;

/** SQL that BigQuery rejected, or that lost a property, before it was verified on Google Cloud. */
class BigQueryGeneratedSqlTest {

	private final Dialect dialect = DialectResolver.getInstance().getDialect("BigQuery", 1, 0);

	private String sql(final Table table, final SqlType type) {
		return join(dialect.createSqlFactoryRegistry().createSql(table, type));
	}

	private String alter(final Table before, final Table after) {
		return join(dialect.createSqlFactoryRegistry().createSql(before.diff(after)));
	}

	private static String join(final List<SqlOperation> operations) {
		return String.join("; ", operations.stream().map(SqlOperation::getSqlText).toList()).replaceAll("\\s+", " ")
				.trim();
	}

	private static Table table() {
		final Table table = new Table("t").setSchemaName("ds");
		table.getColumns().add(new Column("id").setDataType(DataType.BIGINT).setNotNull(true));
		table.getColumns().add(new Column("s").setDataType(DataType.VARCHAR));
		final UniqueConstraint pk = new UniqueConstraint("pk", true);
		pk.getColumns().add(table.getColumns().get("id"));
		table.getConstraints().add(pk);
		return table;
	}

	@Test
	void statementsOnAllRowsHaveAWhereClause() {
		assertEquals("DELETE FROM `ds`.`t` WHERE TRUE", sql(table(), SqlType.DELETE_ALL));
		assertTrue(sql(table(), SqlType.UPDATE_TABLE).endsWith(" WHERE TRUE"), sql(table(), SqlType.UPDATE_TABLE));
	}

	@Test
	void doesNotUseAValuesTableConstructor() {
		assertTrue(dialect.supportsValues());
		final String sql = sql(table(), SqlType.INSERT_SELECT_NOT_EXISTS);
		assertTrue(sql.contains("FROM UNNEST([0]) WHERE NOT EXISTS"), sql);
	}

	@Test
	void temporaryTablePrimaryKeyIsNotEnforced() {
		final String sql = sql(table(), SqlType.CREATE_TEMPORARY);
		assertTrue(sql.contains("PRIMARY KEY (`id`) NOT ENFORCED"), sql);
		assertFalse(sql.contains("CONSTRAINT"), sql);
	}

	@Test
	void dropsEachKindOfObjectWithItsOwnStatement() {
		final Table table = table();
		assertEquals("DROP TABLE IF EXISTS `ds`.`t`", sql(table, SqlType.DROP));
		table.getSpecifics().put(BigQueryTableProperties.TABLE_TYPE, "SNAPSHOT");
		assertEquals("DROP SNAPSHOT TABLE IF EXISTS `ds`.`t`", sql(table, SqlType.DROP));
		table.getSpecifics().put(BigQueryTableProperties.TABLE_TYPE, "EXTERNAL");
		assertEquals("DROP EXTERNAL TABLE IF EXISTS `ds`.`t`", sql(table, SqlType.DROP));

		final MaterializedView mv = new MaterializedView("mv");
		mv.setSchemaName("ds");
		assertEquals("DROP MATERIALIZED VIEW IF EXISTS `ds`.`mv`",
				join(dialect.createSqlFactoryRegistry().createSql(mv, SqlType.DROP)));

		final Function function = new Function("f");
		function.setSchemaName("ds");
		assertEquals("DROP FUNCTION IF EXISTS `ds`.`f`",
				join(dialect.createSqlFactoryRegistry().createSql(function, SqlType.DROP)));
		function.getSpecifics().put(BigQueryFunctionReader.ROUTINE_TYPE, BigQueryFunctionReader.TABLE_FUNCTION);
		assertEquals("DROP TABLE FUNCTION IF EXISTS `ds`.`f`",
				join(dialect.createSqlFactoryRegistry().createSql(function, SqlType.DROP)));
	}

	@Test
	void externalTableAndSnapshotAreCreatedFromTheirDefinition() {
		final Table table = table();
		table.getSpecifics().put(BigQueryTableProperties.TABLE_TYPE, "EXTERNAL");
		assertThrows(UnsupportedOperationException.class, () -> sql(table, SqlType.CREATE));
		table.setDefinition("CREATE EXTERNAL TABLE `ds`.`t` OPTIONS(format='CSV')");
		assertEquals("CREATE EXTERNAL TABLE `ds`.`t` OPTIONS(format='CSV')", sql(table, SqlType.CREATE));
	}

	@Test
	void createsAFunctionFromItsModel() {
		final Function function = new Function("f");
		function.setSchemaName("ds");
		function.getReturning().setDataType(DataType.BIGINT);
		function.getArguments().add(new NamedArgument("p").setDataType(DataType.VARCHAR));
		function.setStatement("LENGTH(p)");
		assertEquals("CREATE FUNCTION `ds`.`f`(`p` STRING) RETURNS INT64 AS (LENGTH(p))",
				join(dialect.createSqlFactoryRegistry().createSql(function, SqlType.CREATE)));
		function.setLanguage("JAVASCRIPT");
		assertThrows(UnsupportedOperationException.class,
				() -> dialect.createSqlFactoryRegistry().createSql(function, SqlType.CREATE));
	}

	@Test
	void escapesRemarksAsGoogleSqlStrings() {
		final Table table = table();
		table.setRemarks("it's a \\ path\nline 2");
		table.getColumns().get("s").setRemarks("'quoted'");
		final String sql = sql(table, SqlType.CREATE);
		assertTrue(sql.contains("OPTIONS(description='it\\'s a \\\\ path\\nline 2')"), sql);
		assertTrue(sql.contains("OPTIONS(description='\\'quoted\\'')"), sql);
	}

	@Test
	void addsAColumnWithDefaultInTwoStatementsAndRejectsNotNull() {
		final Table after = table();
		after.getColumns().add(new Column("n").setDataType(DataType.BIGINT).setDefaultValue("0"));
		assertEquals("ALTER TABLE `ds`.`t` ADD COLUMN `n` INT64; ALTER TABLE `ds`.`t` ALTER COLUMN `n` SET DEFAULT 0",
				alter(table(), after));
		after.getColumns().get("n").setNotNull(true);
		assertThrows(UnsupportedOperationException.class, () -> alter(table(), after));
	}

	@Test
	void reportsChangesThatBigQueryCannotMake() {
		final Table collation = table();
		collation.getColumns().get("s").setCollation("und:ci");
		assertThrows(UnsupportedOperationException.class, () -> alter(table(), collation));

		final Table partition = table();
		partition.getSpecifics().put(BigQueryCreateTableFactory.PARTITION_BY, "DATE(ts)");
		assertThrows(UnsupportedOperationException.class, () -> alter(table(), partition));
		final Table sameExpression = partition.clone();
		sameExpression.getSpecifics().put(BigQueryCreateTableFactory.PARTITION_BY, "date( `ts` )");
		assertEquals("", alter(partition, sameExpression));

		final Table cluster = table();
		cluster.getColumns().get("s").getSpecifics().put(BigQueryColumnReader.CLUSTERING_ORDINAL_POSITION, "1");
		assertThrows(UnsupportedOperationException.class, () -> alter(table(), cluster));
	}

	@Test
	void recreatesAndAltersTableOptionsAndRoundingMode() {
		final Table table = table();
		table.setRemarks("r");
		table.getSpecifics().put("bigquery.option.partition_expiration_days", "30.0");
		table.getSpecifics().put("bigquery.option.labels", "[STRUCT(\"k\", \"v\")]");
		table.getColumns().get("s").getSpecifics().put(BigQueryColumnReader.ROUNDING_MODE, "ROUND_HALF_EVEN");
		final String create = sql(table, SqlType.CREATE);
		assertTrue(create.contains(
				"OPTIONS(description='r', labels=[STRUCT(\"k\", \"v\")], partition_expiration_days=30)"), create);
		assertTrue(create.contains("OPTIONS(rounding_mode='ROUND_HALF_EVEN')"), create);

		final Table after = table.clone();
		after.getSpecifics().put("bigquery.option.partition_expiration_days", "30");
		assertEquals("", alter(table, after));
		after.getSpecifics().remove("bigquery.option.labels");
		after.getSpecifics().put("bigquery.option.partition_expiration_days", "7");
		assertEquals("ALTER TABLE `ds`.`t` SET OPTIONS(partition_expiration_days=7, labels=NULL)", alter(table, after));
	}

	@Test
	void keepsViewColumnNamesAndDescriptions() {
		final View view = new View("v");
		view.setSchemaName("ds");
		view.setStatement("SELECT 1, 2");
		view.getColumns().add(new Column("a").setDataType(DataType.BIGINT));
		view.getColumns().add(new Column("b").setDataType(DataType.BIGINT));
		final var registry = dialect.createSqlFactoryRegistry();
		assertFalse(join(registry.createSql(view, SqlType.CREATE)).contains("`a`"));
		view.getSpecifics().put(BigQueryCreateViewFactory.COLUMN_LIST, "YES");
		final String create = join(registry.createSql(view, SqlType.CREATE));
		assertTrue(create.contains("`v`(`a`, `b`) AS SELECT 1, 2"), create);
		final View described = (View) view.clone();
		described.getColumns().get("a").setRemarks("first");
		assertEquals("CREATE OR REPLACE VIEW `ds`.`v`(`a` OPTIONS(description='first'), `b`) AS SELECT 1, 2",
				join(registry.createSql(view.diff(described))));
	}

	@ParameterizedTest
	@CsvSource(delimiter = '|', value = { "FLOAT|53||FLOAT64", "MONEY|||NUMERIC", "BLOB|||BYTES",
			"LONGVARBINARY|||BYTES", "ENUM|||STRING", "NUMERIC|38|9|NUMERIC(38, 9)", "NUMERIC|29||NUMERIC(29)",
			"NUMERIC|30||BIGNUMERIC(30)", "NUMERIC|38|20|BIGNUMERIC(38, 20)", "DECIMAL|76|38|BIGNUMERIC(76, 38)" })
	void mapsTypesOfOtherDatabases(final DataType type, final Long length, final Integer scale,
			final String expected) {
		final Column column = new Column("c").setDataType(type);
		if (length != null) {
			column.setLength(length);
		}
		if (scale != null) {
			column.setScale(scale);
		}
		assertEquals(expected, dialect.createSqlBuilder().typeDefinition(column).toString());
	}

	@Test
	void rejectsNumbersThatBigNumericCannotHold() {
		final Column column = new Column("c").setDataType(DataType.DECIMAL).setLength(50L).setScale(45);
		assertThrows(UnsupportedOperationException.class, () -> dialect.createSqlBuilder().typeDefinition(column));
	}

	@Test
	void reportedTypeTextDoesNotHideAChangeOfTheModel() {
		final Column column = new Column("c").setDataType(DataType.STRUCT);
		column.setDataTypeName("STRUCT<a INT64>");
		column.getSpecifics().put(BigQueryColumnReader.RAW_DATA_TYPE, "STRUCT<a INT64>");
		assertEquals("STRUCT<a INT64>", dialect.createSqlBuilder().typeDefinition(column).toString());
		column.setDataTypeName("STRUCT<a INT64, b BOOL>");
		final String changed = dialect.createSqlBuilder().typeDefinition(column).toString();
		assertTrue(changed.toUpperCase(Locale.ROOT).contains("B BOOL"), changed);
		column.setDataType(DataType.BIGINT);
		assertEquals("INT64", dialect.createSqlBuilder().typeDefinition(column).toString());
	}

	@Test
	void writesValuesAsGoogleSqlLiterals() {
		assertEquals("FROM_HEX('000a27ff')", literal(DataType.VARBINARY, new byte[] { 0, 10, 39, (byte) 255 }));
		assertEquals("'it\\'s'", literal(DataType.VARCHAR, "it's"));
		assertEquals("TRUE", literal(DataType.BOOLEAN, true));
		assertEquals("PARSE_JSON('{\"a\":\"it\\'s\"}')", literal(DataType.JSON, "{\"a\":\"it's\"}"));
		assertEquals("CAST('1-2 -3 4:5:6.5' AS INTERVAL)", literal(DataType.INTERVAL, "P1Y2M-3DT4H5M6.5S"));
	}

	private String literal(final DataType type, final Object value) {
		return dialect.getSqlValueDefinition(new Column("c").setDataType(type), value);
	}
}
