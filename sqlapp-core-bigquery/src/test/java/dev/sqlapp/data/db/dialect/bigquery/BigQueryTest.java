/*
 * Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-bigquery.
 */
package dev.sqlapp.data.db.dialect.bigquery;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.bigquery.metadata.BigQueryColumnReader;
import dev.sqlapp.data.db.dialect.bigquery.sql.BigQueryCreateTableFactory;
import dev.sqlapp.data.db.sql.SqlFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.DbObjectDifference;
import dev.sqlapp.data.schemas.ForeignKeyConstraint;
import dev.sqlapp.data.schemas.Function;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.UniqueConstraint;
import dev.sqlapp.data.schemas.View;

class BigQueryTest {

	private final Dialect dialect = DialectHolder.defaultDialect;

	@Test
	void resolvesBigQueryByProductName() {
		assertInstanceOf(BigQuery.class, DialectResolver.getInstance().getDialect("BigQuery", 1, 0));
		assertInstanceOf(BigQuery.class, DialectResolver.getInstance().getDialect("Google BigQuery", 2, 0));
		assertEquals("BigQuery", dialect.getProductName());
		assertEquals("bigquery", dialect.getSimpleName());
	}

	@Test
	void quotesIdentifiersAndStringLiterals() {
		assertEquals("`orders`", dialect.quote("orders"));
		assertEquals("'O\\'Brien\\\\line\\n2'", dialect.toStringLiteral("O'Brien\\line\n2"));
	}

	@Test
	void mapsScalarArrayAndStructDataTypes() {
		assertType("INT64", DataType.BIGINT, 0, "INT64");
		assertType("FLOAT64", DataType.DOUBLE, 0, "FLOAT64");
		assertType("NUMERIC", DataType.NUMERIC, 0, "NUMERIC");
		assertType("NUMERIC(10)", DataType.NUMERIC, 0, "NUMERIC(10)");
		assertType("NUMERIC(10, 2)", DataType.NUMERIC, 0, "NUMERIC(10, 2)");
		assertType("BIGNUMERIC", DataType.DECIMAL, 0, "BIGNUMERIC");
		assertType("BIGNUMERIC(48, 10)", DataType.DECIMAL, 0, "BIGNUMERIC(48, 10)");
		assertType("BOOL", DataType.BOOLEAN, 0, "BOOL");
		assertType("STRING", DataType.VARCHAR, 0, "STRING");
		assertType("STRING(64)", DataType.VARCHAR, 0, "STRING(64)");
		assertType("BYTES", DataType.VARBINARY, 0, "BYTES");
		assertType("BYTES(32)", DataType.VARBINARY, 0, "BYTES(32)");
		assertType("DATE", DataType.DATE, 0, "DATE");
		assertType("TIME", DataType.TIME, 0, "TIME");
		assertType("DATETIME", DataType.DATETIME, 0, "DATETIME");
		assertType("TIMESTAMP", DataType.TIMESTAMP, 0, "TIMESTAMP");
		assertType("INTERVAL", DataType.INTERVAL, 0, "INTERVAL");
		assertType("JSON", DataType.JSON, 0, "JSON");
		assertType("GEOGRAPHY", DataType.GEOGRAPHY, 0, "GEOGRAPHY");
		assertType("ARRAY<STRING>", DataType.VARCHAR, 1, "ARRAY<STRING>");
		assertType("ARRAY<STRING(32)>", DataType.VARCHAR, 1, "ARRAY<STRING(32)>");
		assertType("ARRAY<INT64>", DataType.BIGINT, 1, "ARRAY<INT64>");
		assertType("ARRAY<NUMERIC(10, 2)>", DataType.NUMERIC, 1, "ARRAY<NUMERIC(10, 2)>");

		final Column rangeCol = new Column("period");
		rangeCol.setDataType(DataType.OTHER);
		rangeCol.setDataTypeName("RANGE<DATE>");
		assertEquals("RANGE<DATE>", dialect.createSqlBuilder().typeDefinition(rangeCol).toString());

		final Column structCol = new Column("payload");
		structCol.setDataType(DataType.STRUCT);
		structCol.setDataTypeName("STRUCT<id INT64, label STRING>");
		structCol.getSpecifics().put(BigQueryColumnReader.RAW_DATA_TYPE, "STRUCT<id INT64, label STRING>");
		assertEquals("STRUCT<id INT64, label STRING>", dialect.createSqlBuilder().typeDefinition(structCol).toString());

		final Column arrNotNull = new Column("tags");
		dialect.setDbType("ARRAY<INT64>", null, null, arrNotNull);
		arrNotNull.setNotNull(true);
		assertEquals("ARRAY<INT64>", dialect.createSqlBuilder().definition(arrNotNull, true).toString());

		final Table arrBefore = new Table("t_arr").setSchemaName("test_ds");
		arrBefore.getColumns().add(arrNotNull);
		final Table arrAfter = arrBefore.clone();
		arrAfter.getColumns().get("tags").setNotNull(false);
		assertEquals(0, dialect.createSqlFactoryRegistry().createSql(arrBefore.diff(arrAfter)).size());

		final Column ciCol = new Column("name").setDataType(DataType.VARCHAR).setCollation("und:ci")
				.setDefaultValue("'a'").setNotNull(true);
		assertEquals("STRING COLLATE 'und:ci' DEFAULT 'a' NOT NULL",
				dialect.createSqlBuilder().definition(ciCol, true).toString());
	}

	private void assertType(final String dbType, final DataType expectedType, final int expectedDim,
			final String expectedSql) {
		final Column col = new Column("c");
		dialect.setDbType(dbType, null, null, col);
		assertEquals(expectedType, col.getDataType(), () -> "DataType mismatch for " + dbType);
		assertEquals(expectedDim, col.getArrayDimension(), () -> "Array dimension mismatch for " + dbType);
		final String sql = dialect.createSqlBuilder().typeDefinition(col).toString();
		assertEquals(expectedSql, sql, () -> "DDL mismatch for " + dbType);
	}

	@Test
	void generatesCreateTableWithConstraintsPartitionClusterAndOptions() {
		final Table parent = new Table("customers");
		parent.setSchemaName("test_ds");
		final Column parentId = new Column("id").setDataType(DataType.BIGINT).setNotNull(true);
		parent.getColumns().add(parentId);

		final Table table = new Table("orders");
		table.setSchemaName("test_ds");
		table.setRemarks("Order records");

		final Column id = new Column("id").setDataType(DataType.BIGINT).setNotNull(true).setRemarks("Order ID");
		final Column customerId = new Column("customer_id").setDataType(DataType.BIGINT).setNotNull(true);
		final Column orderDate = new Column("order_date").setDataType(DataType.DATE).setNotNull(true);
		orderDate.getSpecifics().put(BigQueryColumnReader.IS_PARTITIONING_COLUMN, "YES");
		final Column tags = new Column("tags").setDataType(DataType.VARCHAR).setArrayDimension(1);
		final Column status = new Column("status").setDataType(DataType.VARCHAR).setDefaultValue("'NEW'");
		status.getSpecifics().put(BigQueryColumnReader.CLUSTERING_ORDINAL_POSITION, "1");
		customerId.getSpecifics().put(BigQueryColumnReader.CLUSTERING_ORDINAL_POSITION, "2");

		table.getColumns().add(id);
		table.getColumns().add(customerId);
		table.getColumns().add(orderDate);
		table.getColumns().add(tags);
		table.getColumns().add(status);

		final UniqueConstraint pk = new UniqueConstraint("pk_orders", true);
		pk.getColumns().add(id);
		table.getConstraints().add(pk);

		final ForeignKeyConstraint fk = new ForeignKeyConstraint("fk_orders_customer", customerId, parentId);
		table.getConstraints().add(fk);

		table.getSpecifics().put(BigQueryCreateTableFactory.PARTITION_BY, "order_date");

		final SqlFactory<Table> factory = dialect.createSqlFactoryRegistry().getSqlFactory(table, SqlType.CREATE);
		final List<SqlOperation> ops = factory.createSql(table);
		assertEquals(1, ops.size());
		final String sql = ops.get(0).getSqlText();
		assertTrue(sql.contains("CREATE TABLE"), sql);
		assertTrue(sql.contains("`orders`"), sql);
		assertTrue(sql.contains("`id` INT64 NOT NULL OPTIONS(description='Order ID')"), sql);
		assertTrue(sql.contains("`tags` ARRAY<STRING>"), sql);
		assertTrue(sql.contains("`status` STRING DEFAULT 'NEW'"), sql);
		assertTrue(sql.contains("PRIMARY KEY (`id`) NOT ENFORCED"), sql);
		assertTrue(sql.contains("FOREIGN KEY (`customer_id`) REFERENCES"), sql);
		assertTrue(sql.contains("NOT ENFORCED"), sql);
		assertTrue(sql.contains("PARTITION BY order_date"), sql);
		assertTrue(sql.contains("CLUSTER BY `status`, `customer_id`"), sql);
		assertTrue(sql.contains("OPTIONS(description='Order records')"), sql);
	}

	@Test
	void generatesAlterTableStatements() {
		final Table before = new Table("events");
		before.setSchemaName("test_ds");
		before.setRemarks("Old");
		before.getColumns().add(new Column("id").setDataType(DataType.BIGINT).setNotNull(true));
		before.getColumns().add(new Column("note").setDataType(DataType.VARCHAR).setNotNull(true));
		before.getColumns().add(new Column("legacy").setDataType(DataType.VARCHAR));

		final Table after = before.clone();
		after.setRemarks("Updated");
		after.getColumns().get("note").setNotNull(false).setDefaultValue("'n/a'").setRemarks("Event note");
		after.getColumns().remove("legacy");
		after.getColumns().add(new Column("payload").setDataType(DataType.JSON));

		final DbObjectDifference diff = before.diff(after);
		final List<SqlOperation> ops = dialect.createSqlFactoryRegistry().createSql(diff);
		final String allSql = String.join("\n", ops.stream().map(SqlOperation::getSqlText).toList());
		assertTrue(allSql.contains("ADD COLUMN `payload` JSON"), allSql);
		assertTrue(allSql.contains("DROP COLUMN"), allSql);
		assertTrue(allSql.contains("`legacy`"), allSql);
		assertTrue(allSql.contains("ALTER COLUMN `note` DROP NOT NULL"), allSql);
		assertTrue(allSql.contains("ALTER COLUMN `note` SET DEFAULT 'n/a'"), allSql);
		assertTrue(allSql.contains("ALTER COLUMN `note` SET OPTIONS(description='Event note')"), allSql);
		assertTrue(allSql.contains("SET OPTIONS(description='Updated')"), allSql);
	}

	@Test
	void generatesSchemaViewAndFunctionDdl() {
		final Schema schema = new Schema("analytics");
		schema.setRemarks("Analytics dataset");
		final List<SqlOperation> schemaOps = dialect.createSqlFactoryRegistry().createSql(schema, SqlType.CREATE);
		assertEquals(1, schemaOps.size());
		final String schemaSql = schemaOps.get(0).getSqlText();
		assertTrue(schemaSql.contains("CREATE SCHEMA") && schemaSql.contains("`analytics`")
				&& schemaSql.contains("OPTIONS(description='Analytics dataset')"), schemaSql);

		final View view = new View("v_orders");
		view.setSchemaName("analytics");
		view.setStatement("SELECT 1 AS id");
		view.setRemarks("Sample view");
		final List<SqlOperation> viewOps = dialect.createSqlFactoryRegistry().createSql(view, SqlType.CREATE);
		assertEquals(1, viewOps.size());
		assertTrue(viewOps.get(0).getSqlText().contains("CREATE VIEW"));
		assertTrue(viewOps.get(0).getSqlText().contains("OPTIONS(description='Sample view')"));
		assertTrue(viewOps.get(0).getSqlText().contains("SELECT 1 AS id"));

		final Function fn = new Function("add_one");
		fn.setDefinition("CREATE FUNCTION `analytics`.`add_one`(x INT64) RETURNS INT64 AS (x + 1)");
		final List<SqlOperation> fnOps = dialect.createSqlFactoryRegistry().createSql(fn, SqlType.CREATE);
		assertEquals(1, fnOps.size());
		assertEquals(String.join("\n", fn.getDefinition()), fnOps.get(0).getSqlText());
	}

	@Test
	void generatesTemporaryTableDdl() {
		final Table temp = new Table("staging_events");
		temp.setSchemaName("test_ds");
		temp.getColumns().add(new Column("id").setDataType(DataType.BIGINT).setNotNull(true));
		temp.getColumns().add(new Column("name").setDataType(DataType.VARCHAR));

		final List<SqlOperation> ops = dialect.createSqlFactoryRegistry().createSql(temp, SqlType.CREATE_TEMPORARY);
		assertEquals(1, ops.size());
		final String sql = ops.get(0).getSqlText();
		assertTrue(sql.contains("CREATE TEMP TABLE"), sql);
		assertTrue(sql.contains("`staging_events`"), sql);
		assertTrue(!sql.contains("`test_ds`"), sql);
		assertTrue(sql.contains("`id` INT64 NOT NULL"), sql);
	}

	@Test
	void generatesMergeSql() {
		final Table table = new Table("items");
		table.setSchemaName("test_ds");
		final Column id = new Column("id").setDataType(DataType.BIGINT).setNotNull(true);
		final Column label = new Column("label").setDataType(DataType.VARCHAR);
		table.getColumns().add(id);
		table.getColumns().add(label);
		final UniqueConstraint pk = new UniqueConstraint("pk_items", true);
		pk.getColumns().add(id);
		table.getConstraints().add(pk);

		final List<SqlOperation> ops = dialect.createSqlFactoryRegistry().createSql(table, SqlType.MERGE);
		assertEquals(1, ops.size());
		final String sql = ops.get(0).getSqlText();
		assertTrue(sql.contains("MERGE"), sql);
		assertTrue(sql.contains("USING"), sql);
		assertTrue(sql.contains("AS `id`"), sql);
		assertTrue(sql.contains("AS `label`"), sql);
		assertTrue(sql.contains("WHEN MATCHED"), sql);
		assertTrue(sql.contains("THEN UPDATE"), sql);
		assertTrue(sql.contains("WHEN NOT MATCHED"), sql);
		assertTrue(sql.contains("THEN INSERT"), sql);
	}

	@Test
	void generatesAlterTableRenameAndConstraints() {
		final Table before = new Table("old_items");
		before.setSchemaName("test_ds");
		final Column id = new Column("id").setDataType(DataType.BIGINT).setNotNull(true);
		before.getColumns().add(id);
		final UniqueConstraint pk = new UniqueConstraint("pk_items", true);
		pk.getColumns().add(id);
		before.getConstraints().add(pk);

		final Table renamed = before.clone();
		renamed.setName("new_items");
		final List<SqlOperation> renameOps = dialect.createSqlFactoryRegistry().createSql(before.diff(renamed));
		final String renameSql = String.join("\n", renameOps.stream().map(SqlOperation::getSqlText).toList());
		assertTrue(renameSql.contains("RENAME TO `new_items`"), renameSql);

		final Table dropPk = before.clone();
		dropPk.getConstraints().clear();
		final List<SqlOperation> dropPkOps = dialect.createSqlFactoryRegistry().createSql(before.diff(dropPk));
		final String dropPkSql = String.join("\n", dropPkOps.stream().map(SqlOperation::getSqlText).toList());
		assertTrue(dropPkSql.contains("DROP PRIMARY KEY"), dropPkSql);

		final List<SqlOperation> addPkOps = dialect.createSqlFactoryRegistry().createSql(dropPk.diff(before));
		final String addPkSql = String.join("\n", addPkOps.stream().map(SqlOperation::getSqlText).toList());
		assertTrue(addPkSql.contains("ADD PRIMARY KEY (`id`) NOT ENFORCED"), addPkSql);

		// BigQuery synthesizes '<table_name>.pk$'; PK name-only diff on identical columns must be a no-op
		final Table samePkDifferentName = before.clone();
		samePkDifferentName.getConstraints().clear();
		final UniqueConstraint renamedPk = new UniqueConstraint("old_items.pk$", true);
		renamedPk.getColumns().add(samePkDifferentName.getColumns().get("id"));
		samePkDifferentName.getConstraints().add(renamedPk);
		assertEquals(0, dialect.createSqlFactoryRegistry().createSql(before.diff(samePkDifferentName)).size());
	}

	@Test
	void extractsPartitionByExpressionsFromDdl() {
		assertEquals("DATE(created_at)", dev.sqlapp.data.db.dialect.bigquery.util.BigQueryDdlParser.extractPartitionBy(
				"CREATE TABLE `p`.`ds`.`t` (id INT64, created_at TIMESTAMP) PARTITION BY DATE(created_at) CLUSTER BY id OPTIONS(description='PARTITION BY ignored')"));
		assertEquals("RANGE_BUCKET(customer_id, GENERATE_ARRAY(0, 100, 10))",
				dev.sqlapp.data.db.dialect.bigquery.util.BigQueryDdlParser.extractPartitionBy(
						"CREATE TABLE `p`.`ds`.`t` (customer_id INT64) PARTITION BY RANGE_BUCKET(customer_id, GENERATE_ARRAY(0, 100, 10));"));
		assertEquals("event_date", dev.sqlapp.data.db.dialect.bigquery.util.BigQueryDdlParser.extractPartitionBy(
				"CREATE TABLE `p`.`ds`.`t` (event_date DATE) PARTITION BY event_date OPTIONS(description='test')"));
	}

	@Test
	void roundTripsTableThroughSchemaXml() throws Exception {
		final Table table = new Table("xml_orders");
		table.setSchemaName("test_ds");
		table.setRemarks("XML round-trip table");
		final Column id = new Column("id").setDataType(DataType.BIGINT).setNotNull(true).setRemarks("PK");
		final Column createdAt = new Column("created_at").setDataType(DataType.TIMESTAMP).setNotNull(true);
		final Column tags = new Column("tags").setDataType(DataType.VARCHAR).setArrayDimension(1);
		tags.getSpecifics().put(BigQueryColumnReader.CLUSTERING_ORDINAL_POSITION, "1");
		table.getColumns().add(id);
		table.getColumns().add(createdAt);
		table.getColumns().add(tags);
		final UniqueConstraint pk = new UniqueConstraint("pk_xml_orders", true);
		pk.setEnforced(false);
		pk.getColumns().add(id);
		table.getConstraints().add(pk);
		table.getSpecifics().put(BigQueryCreateTableFactory.PARTITION_BY, "DATE(created_at)");

		final java.io.StringWriter writer = new java.io.StringWriter();
		table.writeXml(writer);
		final Table loaded = new Table();
		loaded.loadXml(new java.io.StringReader(writer.toString()));

		assertEquals(table.getName(), loaded.getName());
		assertEquals(table.getRemarks(), loaded.getRemarks());
		assertEquals(1, loaded.getColumns().get("tags").getArrayDimension());
		assertEquals("DATE(created_at)", loaded.getSpecifics().get(BigQueryCreateTableFactory.PARTITION_BY));
		final String origDdl = dialect.createSqlFactoryRegistry().createSql(table, SqlType.CREATE).get(0).getSqlText();
		final String loadedDdl = dialect.createSqlFactoryRegistry().createSql(loaded, SqlType.CREATE).get(0).getSqlText();
		assertEquals(origDdl, loadedDdl);
	}

	@Test
	void splitsGoogleSqlScriptsWithTripleQuotesHashCommentsAndProcedures() {
		final String script = """
				# Header comment with ; semicolon
				CREATE PROCEDURE `ds`.`p_demo`(IN x INT64)
				BEGIN
				  DECLARE msg STRING DEFAULT \"\"\"hello; world\"\"\";
				  SELECT CASE WHEN x > 0 THEN 'pos;1' ELSE 'neg;2' END;
				END;
				SELECT 1 AS ok;
				""";
		final var parts = dialect.createSqlSplitter().parse(script);
		assertEquals(2, parts.size(), () -> "Unexpected split: " + parts);
		assertTrue(parts.get(0).getText().contains("CREATE PROCEDURE"), parts.get(0).getText());
		assertTrue(parts.get(0).getText().contains("END"), parts.get(0).getText());
		assertEquals("SELECT 1 AS ok", parts.get(1).getText());
	}

	@Test
	void generatesAlterViewAndAlterSchemaDdl() {
		final View beforeView = new View("v_items");
		beforeView.setSchemaName("test_ds");
		beforeView.setRemarks("Old view");
		beforeView.setStatement("SELECT 1 AS id");

		final View remarksOnly = (View) beforeView.clone();
		remarksOnly.setRemarks("New view");
		final var remarkOps = dialect.createSqlFactoryRegistry().createSql(beforeView.diff(remarksOnly));
		assertEquals(1, remarkOps.size());
		assertTrue(remarkOps.get(0).getSqlText().contains("ALTER VIEW")
				&& remarkOps.get(0).getSqlText().contains("SET OPTIONS(description='New view')"),
				remarkOps.get(0).getSqlText());

		final View queryChanged = (View) beforeView.clone();
		queryChanged.setStatement("SELECT 2 AS id");
		final var replaceOps = dialect.createSqlFactoryRegistry().createSql(beforeView.diff(queryChanged));
		assertEquals(1, replaceOps.size());
		assertTrue(replaceOps.get(0).getSqlText().contains("CREATE OR REPLACE VIEW")
				&& replaceOps.get(0).getSqlText().contains("SELECT 2 AS id"),
				replaceOps.get(0).getSqlText());

		final Schema beforeSchema = new Schema("analytics");
		beforeSchema.setRemarks("Old");
		final Schema afterSchema = beforeSchema.clone();
		afterSchema.setRemarks("Updated dataset");
		final var schemaOps = dialect.createSqlFactoryRegistry().createSql(beforeSchema.diff(afterSchema));
		assertEquals(1, schemaOps.size());
		assertTrue(schemaOps.get(0).getSqlText().contains("ALTER SCHEMA `analytics` SET OPTIONS(description='Updated dataset')"),
				schemaOps.get(0).getSqlText());
	}

	@Test
	void preservesParameterizedStringAndBytesLengthAndRejectsUnsupportedConstraints() {
		final Column s100 = new Column("code");
		dialect.setDbType("STRING(100)", null, null, s100);
		assertEquals("STRING(100)", dialect.createSqlBuilder().typeDefinition(s100).toString());

		final Column b32 = new Column("digest");
		dialect.setDbType("BYTES(32)", null, null, b32);
		assertEquals("BYTES(32)", dialect.createSqlBuilder().typeDefinition(b32).toString());

		final Table withCheck = new Table("t_check").setSchemaName("test_ds");
		withCheck.getColumns().add(new Column("id").setDataType(DataType.BIGINT));
		withCheck.getConstraints().addCheckConstraint("ck_pos", "id > 0");
		org.junit.jupiter.api.Assertions.assertThrows(UnsupportedOperationException.class,
				() -> dialect.createSqlFactoryRegistry().createSql(withCheck, SqlType.CREATE));

		final Table withUnique = new Table("t_uniq").setSchemaName("test_ds");
		final Column email = new Column("email").setDataType(DataType.VARCHAR);
		withUnique.getColumns().add(email);
		final UniqueConstraint uq = new UniqueConstraint("uq_email", false);
		uq.getColumns().add(email);
		withUnique.getConstraints().add(uq);
		org.junit.jupiter.api.Assertions.assertThrows(UnsupportedOperationException.class,
				() -> dialect.createSqlFactoryRegistry().createSql(withUnique, SqlType.CREATE));

		final Table nullableBefore = new Table("t_null").setSchemaName("test_ds");
		nullableBefore.getColumns().add(new Column("name").setDataType(DataType.VARCHAR).setNotNull(false));
		final Table notNullAfter = nullableBefore.clone();
		notNullAfter.getColumns().get("name").setNotNull(true);
		org.junit.jupiter.api.Assertions.assertThrows(UnsupportedOperationException.class,
				() -> dialect.createSqlFactoryRegistry().createSql(nullableBefore.diff(notNullAfter)));
	}

	@Test
	void splitsProcedureWithEndIfLoopAndRawString() {
		final String script = """
				CREATE PROCEDURE `ds`.`p_complex`(IN x INT64)
				BEGIN
				  IF x > 0 THEN
				    SELECT r'trailing\\';
				  END IF;
				  LOOP
				    LEAVE;
				  END LOOP;
				END;
				SELECT 2 AS done;
				""";
		final var parts = dialect.createSqlSplitter().parse(script);
		assertEquals(2, parts.size(), () -> "Unexpected split: " + parts);
		assertTrue(parts.get(0).getText().contains("END LOOP;"), parts.get(0).getText());
		assertEquals("SELECT 2 AS done", parts.get(1).getText());
	}
}
