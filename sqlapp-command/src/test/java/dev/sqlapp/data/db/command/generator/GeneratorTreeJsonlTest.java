package dev.sqlapp.data.db.command.generator;

import static org.junit.jupiter.api.Assertions.*;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import dev.sqlapp.data.db.command.generator.config.ColumnGeneratorConfig;
import dev.sqlapp.data.db.command.generator.config.TableGeneratorConfig;
import dev.sqlapp.data.db.command.generator.config.strategy.ValueSelectStrategy;
import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.rowiterator.DataFormat;
import dev.sqlapp.jdbc.sql.JdbcTreeDataExecutionResult.TransactionOutcome;

class GeneratorTreeJsonlTest extends AbstractGeneratorCommandTest {

	@TempDir
	Path tempDir;

	private File writeThreeLevelSchemaXml() throws Exception {
		Catalog catalog = new Catalog();
		catalog.setDialect(DialectResolver.getInstance().getDialect("hsql", 2, 7));
		Schema schema = new Schema("PUBLIC");

		Table orders = new Table("ORDERS");
		Column orderId = new Column("ORDER_ID").setDataType(DataType.BIGINT).setNotNull(true).setIdentity(true);
		Column customer = new Column("CUSTOMER").setDataType(DataType.VARCHAR).setLength(50).setNotNull(true);
		Column orderedAt = new Column("ORDERED_AT").setDataType(DataType.TIMESTAMP);
		orders.getColumns().add(orderId);
		orders.getColumns().add(customer);
		orders.getColumns().add(orderedAt);
		orders.setPrimaryKey(orderId);

		Table details = new Table("ORDER_DETAILS");
		Column detailId = new Column("DETAIL_ID").setDataType(DataType.BIGINT).setNotNull(true).setIdentity(true);
		Column detailOrderId = new Column("ORDER_ID").setDataType(DataType.BIGINT).setNotNull(true);
		Column product = new Column("PRODUCT").setDataType(DataType.VARCHAR).setLength(50).setNotNull(true);
		Column qty = new Column("QTY").setDataType(DataType.INT).setNotNull(true);
		details.getColumns().add(detailId);
		details.getColumns().add(detailOrderId);
		details.getColumns().add(product);
		details.getColumns().add(qty);
		details.setPrimaryKey(detailId);
		details.getConstraints().addForeignKeyConstraint("FK_DETAILS_ORDER", detailOrderId, orderId);

		Table notes = new Table("DETAIL_NOTES");
		Column noteId = new Column("NOTE_ID").setDataType(DataType.BIGINT).setNotNull(true).setIdentity(true);
		Column noteDetailId = new Column("DETAIL_ID").setDataType(DataType.BIGINT).setNotNull(true);
		Column body = new Column("BODY").setDataType(DataType.VARCHAR).setLength(100);
		notes.getColumns().add(noteId);
		notes.getColumns().add(noteDetailId);
		notes.getColumns().add(body);
		notes.setPrimaryKey(noteId);
		notes.getConstraints().addForeignKeyConstraint("FK_NOTES_DETAIL", noteDetailId, detailId);

		schema.getTables().add(orders);
		schema.getTables().add(details);
		schema.getTables().add(notes);
		catalog.getSchemas().add(schema);

		File xml = tempDir.resolve("three-level-schema.xml").toFile();
		catalog.writeXml(xml);
		return xml;
	}

	private Map<String, List<TableGeneratorConfig>> threeLevelConfigs() {
		TableGeneratorConfig orders = new TableGeneratorConfig();
		orders.setSchemaName("PUBLIC");
		orders.setName("ORDERS");
		orders.setDataSourceExpression("iterator(3)");
		ColumnGeneratorConfig cust = new ColumnGeneratorConfig();
		cust.setName("CUSTOMER");
		cust.setNextValue("'cust-' + (_index + 1)");
		orders.addColumn(cust);
		ColumnGeneratorConfig orderedAt = new ColumnGeneratorConfig();
		orderedAt.setName("ORDERED_AT");
		orderedAt.setNextValue("_baseTime.plusDays(_index)");
		orders.addColumn(orderedAt);

		TableGeneratorConfig details = new TableGeneratorConfig();
		details.setSchemaName("PUBLIC");
		details.setName("ORDER_DETAILS");
		details.setDataSourceExpression("iterator(2)");
		ColumnGeneratorConfig prod = new ColumnGeneratorConfig();
		prod.setName("PRODUCT");
		prod.setValues(List.of("pen", "book", "ink"));
		prod.setValueSelectionStrategy(ValueSelectStrategy.RANDOM);
		details.addColumn(prod);
		ColumnGeneratorConfig qty = new ColumnGeneratorConfig();
		qty.setName("QTY");
		qty.setMinValue("1");
		qty.setNextValue("_previous.QTY + 1");
		details.addColumn(qty);

		TableGeneratorConfig notes = new TableGeneratorConfig();
		notes.setSchemaName("PUBLIC");
		notes.setName("DETAIL_NOTES");
		notes.setDataSourceExpression("iterator(1)");
		ColumnGeneratorConfig body = new ColumnGeneratorConfig();
		body.setName("BODY");
		body.setNextValue("'note-' + _index");
		notes.addColumn(body);

		return Map.of("ORDERS", List.of(orders), "ORDER_DETAILS", List.of(details), "DETAIL_NOTES", List.of(notes));
	}

	@Test
	void generatesThreeLevelTreeJsonlOfflineAndInsertsViaTreeInsertWithKeyPropagation() throws Exception {
		File schemaXml = writeThreeLevelSchemaXml();
		File jsonlFile = tempDir.resolve("orders-tree.jsonl").toFile();

		// 1. Offline generation without a database connection
		GenerateDataTreeJsonlCommand gen = new GenerateDataTreeJsonlCommand();
		gen.setTargetFile(schemaXml);
		gen.setOutputFile(jsonlFile);
		gen.setRandomSeed(42L);
		gen.setBaseTime(LocalDateTime.of(2026, 5, 1, 9, 0));
		gen.setTableConfigs(threeLevelConfigs());
		gen.run();

		assertEquals(3L, gen.getGeneratedRootCount());
		assertEquals(Map.of("ORDERS", 3L, "ORDER_DETAILS", 6L, "DETAIL_NOTES", 6L), gen.getGeneratedCountsByTable());
		assertTrue(jsonlFile.isFile());

		List<String> lines = Files.readAllLines(jsonlFile.toPath(), StandardCharsets.UTF_8);
		assertEquals(3, lines.size());
		@SuppressWarnings("unchecked")
		Map<String, Object> first = DataFormat.JSON.createJsonConverter().fromJsonString(lines.get(0), Map.class);
		// IDENTITY and tree FK columns are omitted by default
		assertFalse(first.containsKey("ORDER_ID"));
		assertEquals("cust-1", first.get("CUSTOMER"));
		@SuppressWarnings("unchecked")
		List<Map<String, Object>> firstDetails = (List<Map<String, Object>>) first.get("ORDER_DETAILS");
		assertEquals(2, firstDetails.size());
		assertFalse(firstDetails.get(0).containsKey("DETAIL_ID"));
		assertFalse(firstDetails.get(0).containsKey("ORDER_ID"));

		// 2. Insert generated JSONL into HSQLDB using JdbcTreeDataSession
		url = "jdbc:hsqldb:mem:tree_jsonl_" + java.util.UUID.randomUUID() + ";shutdown=true";
		try (var ds = newInternalDataSource(); Connection conn = ds.getConnection(); Statement st = conn.createStatement()) {
			st.execute("CREATE TABLE ORDERS (ORDER_ID BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, CUSTOMER VARCHAR(50) NOT NULL, ORDERED_AT TIMESTAMP)");
			st.execute("CREATE TABLE ORDER_DETAILS (DETAIL_ID BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, ORDER_ID BIGINT NOT NULL, PRODUCT VARCHAR(50) NOT NULL, QTY INT NOT NULL, CONSTRAINT FK_DETAILS_ORDER FOREIGN KEY (ORDER_ID) REFERENCES ORDERS(ORDER_ID))");
			st.execute("CREATE TABLE DETAIL_NOTES (NOTE_ID BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, DETAIL_ID BIGINT NOT NULL, BODY VARCHAR(100), CONSTRAINT FK_NOTES_DETAIL FOREIGN KEY (DETAIL_ID) REFERENCES ORDER_DETAILS(DETAIL_ID))");

			InsertDataTreeJsonlCommand insertCmd = new InsertDataTreeJsonlCommand();
			insertCmd.setDataSource(ds);
			insertCmd.setCloseDataSource(false);
			insertCmd.setIncludeSchemas("PUBLIC");
			insertCmd.setInputFile(jsonlFile);
			insertCmd.setRootTableName("ORDERS");
			insertCmd.setRootBatchSize(2);
			insertCmd.run();

			assertEquals(TransactionOutcome.COMMITTED, insertCmd.getExecutionResult().remainingTransaction());
			assertEquals(3L, insertCmd.getInsertedRootCount());
			assertEquals(Map.of("ORDERS", 3L, "ORDER_DETAILS", 6L, "DETAIL_NOTES", 6L),
					insertCmd.getInsertedCountsByTable());

			// Verify every child FK matches an actual generated parent IDENTITY key
			try (ResultSet rs = st.executeQuery(
					"SELECT COUNT(*) FROM DETAIL_NOTES n JOIN ORDER_DETAILS d ON n.DETAIL_ID = d.DETAIL_ID JOIN ORDERS o ON d.ORDER_ID = o.ORDER_ID")) {
				assertTrue(rs.next());
				assertEquals(6, rs.getInt(1));
			}
		}
	}

	@Test
	void enforcesMaxRootRowsGuardrail() throws Exception {
		File schemaXml = writeThreeLevelSchemaXml();
		File jsonlFile = tempDir.resolve("capped.jsonl").toFile();

		GenerateDataTreeJsonlCommand gen = new GenerateDataTreeJsonlCommand();
		gen.setTargetFile(schemaXml);
		gen.setOutputFile(jsonlFile);
		gen.setBaseTime(LocalDateTime.of(2026, 5, 1, 9, 0));
		gen.setMaxRootRows(2L);
		gen.setTableConfigs(threeLevelConfigs());

		IllegalStateException ex = assertThrows(IllegalStateException.class, gen::run);
		assertTrue(ex.getMessage().contains("maxRootRows"));
		assertFalse(jsonlFile.exists());
	}
}
