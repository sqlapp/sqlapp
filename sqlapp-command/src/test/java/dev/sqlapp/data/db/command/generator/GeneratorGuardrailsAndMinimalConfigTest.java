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

import dev.sqlapp.data.db.command.dataconfig.ConfigFileType;
import dev.sqlapp.data.db.command.generator.config.ColumnGeneratorConfig;
import dev.sqlapp.data.db.command.generator.config.FileGeneratorConfig;
import dev.sqlapp.data.db.command.generator.config.TableGeneratorConfig;
import dev.sqlapp.data.db.command.generator.factory.TableGeneratorConfigFactory;
import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.Table;

class GeneratorGuardrailsAndMinimalConfigTest extends AbstractGeneratorCommandTest {

	@TempDir
	Path tempDir;

	private File writeSchemaXmlWithFk() throws Exception {
		Catalog catalog = new Catalog();
		catalog.setDialect(DialectResolver.getInstance().getDialect("hsql", 2, 7));
		Schema schema = new Schema("PUBLIC");

		Table customers = new Table("CUSTOMERS");
		Column custId = new Column("ID").setDataType(DataType.INT).setNotNull(true);
		customers.getColumns().add(custId);
		customers.setPrimaryKey(custId);
		schema.getTables().add(customers);

		Table orders = new Table("ORDERS");
		Column id = new Column("ID").setDataType(DataType.INT).setNotNull(true);
		Column customerId = new Column("CUSTOMER_ID").setDataType(DataType.INT).setNotNull(true);
		Column createdAt = new Column("CREATED_AT").setDataType(DataType.TIMESTAMP);
		orders.getColumns().add(id);
		orders.getColumns().add(customerId);
		orders.getColumns().add(createdAt);
		orders.setPrimaryKey(id);
		orders.getConstraints().addForeignKeyConstraint("FK_ORDERS_CUSTOMER", customerId, custId);
		schema.getTables().add(orders);

		catalog.getSchemas().add(schema);
		File schemaXml = tempDir.resolve("schema.xml").toFile();
		catalog.writeXml(schemaXml);
		return schemaXml;
	}

	@Test
	void minimalConfigOmitsDummyLookupsAndBoilerplateSqlButKeepsForeignKeys() throws Exception {
		File schemaXml = writeSchemaXmlWithFk();
		File outDir = tempDir.resolve("minimal-yaml").toFile();

		GenerateDataConfigCommand configCmd = new GenerateDataConfigCommand();
		configCmd.setTargetFile(schemaXml);
		configCmd.setOutputDirectory(outDir);
		configCmd.setFileType(ConfigFileType.YAML);
		configCmd.setMinimal(true);
		configCmd.setRowAmplificationFactor(t -> 3);
		configCmd.run();

		File ordersYaml = new File(outDir, "ORDERS.yaml");
		assertTrue(ordersYaml.isFile());
		String content = Files.readString(ordersYaml.toPath(), StandardCharsets.UTF_8);
		assertFalse(content.contains("Group1"), content);
		assertFalse(content.contains("FileGroup1"), content);
		assertTrue(content.contains("FK_ORDERS_CUSTOMER"), content);

		TableGeneratorConfig loaded = new TableGeneratorConfigFactory().fromFile(ordersYaml);
		assertNull(loaded.getInsertSql());
		assertNull(loaded.getStartCountSql());
		assertNull(loaded.getFinishCountSql());
		assertNull(loaded.getColumnMappingExpression());
		assertTrue(loaded.getQueries().containsKey("FK_ORDERS_CUSTOMER"));
		assertTrue(loaded.getFiles().isEmpty());

		// Minimal config works directly with allowCustomSqlHooks=false in offline preview
		GenerateDataInsertCommand previewCmd = new GenerateDataInsertCommand();
		previewCmd.setTargetFile(schemaXml);
		previewCmd.setFiles(List.of(ordersYaml));
		previewCmd.setPreview(true);
		previewCmd.setPreviewLimit(3);
		previewCmd.setAllowCustomSqlHooks(false);
		previewCmd.run();
		assertEquals(3, previewCmd.getPreviewRows().size());
	}

	@Test
	void allowCustomSqlHooksFalseRejectsInitializeFinalizeAndInsertSql() throws Exception {
		File schemaXml = writeSchemaXmlWithFk();
		TableGeneratorConfig config = new TableGeneratorConfig();
		config.setSchemaName("PUBLIC");
		config.setName("CUSTOMERS");
		config.setDataSourceExpression("iterator(1)");
		config.setInitializeSql("DELETE FROM CUSTOMERS");
		config.setInsertSql("INSERT INTO CUSTOMERS (ID) VALUES (/*ID*/1)");
		ColumnGeneratorConfig id = new ColumnGeneratorConfig();
		id.setName("ID");
		id.setMinValue("1");
		config.addColumn(id);

		GenerateDataInsertCommand command = new GenerateDataInsertCommand();
		command.setTargetFile(schemaXml);
		command.setPreview(true);
		command.setAllowCustomSqlHooks(false);
		command.setTableConfigs(Map.of("CUSTOMERS", List.of(config)));

		IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, command::run);
		assertTrue(ex.getMessage().contains("initializeSql"));
		assertTrue(ex.getMessage().contains("insertSql"));
	}

	@Test
	void maxRowsPerTableRejectsExcessiveRowsInBothCountedAndStreamingModes() throws Exception {
		url = "jdbc:hsqldb:mem:guardrail_maxrows_" + java.util.UUID.randomUUID() + ";shutdown=true";
		try (var ds = newInternalDataSource(); Connection conn = ds.getConnection(); Statement st = conn.createStatement()) {
			st.execute("CREATE TABLE ITEMS (ID INTEGER PRIMARY KEY)");

			TableGeneratorConfig config = new TableGeneratorConfig();
			config.setSchemaName("PUBLIC");
			config.setName("ITEMS");
			config.setDataSourceExpression("iterator(10)");
			config.setStartValueSql("SELECT COALESCE(MAX(ID), 0) AS ID FROM ITEMS");
			ColumnGeneratorConfig id = new ColumnGeneratorConfig();
			id.setName("ID");
			id.setMinValue("1");
			id.setNextValue("_previous.ID + 1");
			config.addColumn(id);

			// Counted mode rejects before INSERT
			GenerateDataInsertCommand counted = new GenerateDataInsertCommand();
			counted.setDataSource(ds);
			counted.setCloseDataSource(false);
			counted.setIncludeSchemas("PUBLIC");
			counted.setIncludeTables("ITEMS");
			counted.setMaxRowsPerTable(5L);
			counted.setCountRowsBeforeInsert(true);
			counted.setTableConfigs(Map.of("ITEMS", List.of(config)));
			IllegalStateException ex1 = assertThrows(IllegalStateException.class, counted::run);
			assertTrue(ex1.getMessage().contains("maxRowsPerTable"));

			// Streaming mode (countRowsBeforeInsert=false) stops during generation
			GenerateDataInsertCommand streaming = new GenerateDataInsertCommand();
			streaming.setDataSource(ds);
			streaming.setCloseDataSource(false);
			streaming.setIncludeSchemas("PUBLIC");
			streaming.setIncludeTables("ITEMS");
			streaming.setMaxRowsPerTable(5L);
			streaming.setCountRowsBeforeInsert(false);
			streaming.setTableConfigs(Map.of("ITEMS", List.of(config)));
			RuntimeException ex2 = assertThrows(RuntimeException.class, streaming::run);
			assertTrue(ex2.getMessage().contains("maxRowsPerTable")
					|| (ex2.getCause() != null && ex2.getCause().getMessage().contains("maxRowsPerTable")));

			try (ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM ITEMS")) {
				assertTrue(rs.next());
				assertEquals(0, rs.getInt(1));
			}
		}
	}

	@Test
	void allowedDataDirectoryPermitsInsideAndBlocksOutsideFileIterator() throws Exception {
		File schemaXml = writeSchemaXmlWithFk();
		Path allowedDir = tempDir.resolve("allowed");
		Files.createDirectories(allowedDir);
		Path insideCsv = allowedDir.resolve("inside.csv");
		Files.writeString(insideCsv, "ID\n10\n20\n", StandardCharsets.UTF_8);
		Path outsideCsv = tempDir.resolve("outside.csv");
		Files.writeString(outsideCsv, "ID\n99\n", StandardCharsets.UTF_8);

		TableGeneratorConfig insideConfig = new TableGeneratorConfig();
		insideConfig.setSchemaName("PUBLIC");
		insideConfig.setName("CUSTOMERS");
		insideConfig.setDataSourceExpression("iterator(2)");
		FileGeneratorConfig insideFile = new FileGeneratorConfig();
		insideFile.setLookupGroup("ids");
		insideFile.setDataSourceExpression("fileIterator('" + insideCsv.toAbsolutePath().toString().replace("\\", "/") + "')");
		insideConfig.addFileDefinition(insideFile);
		ColumnGeneratorConfig idCol = new ColumnGeneratorConfig();
		idCol.setName("ID");
		idCol.setLookupGroup("ids");
		insideConfig.addColumn(idCol);

		GenerateDataInsertCommand allowedCmd = new GenerateDataInsertCommand();
		allowedCmd.setTargetFile(schemaXml);
		allowedCmd.setPreview(true);
		allowedCmd.setAllowedDataDirectory(allowedDir.toFile());
		allowedCmd.setTableConfigs(Map.of("CUSTOMERS", List.of(insideConfig)));
		allowedCmd.run();
		assertEquals(2, allowedCmd.getPreviewRows().size());

		TableGeneratorConfig outsideConfig = new TableGeneratorConfig();
		outsideConfig.setSchemaName("PUBLIC");
		outsideConfig.setName("CUSTOMERS");
		outsideConfig.setDataSourceExpression("iterator(1)");
		FileGeneratorConfig outsideFile = new FileGeneratorConfig();
		outsideFile.setLookupGroup("ids");
		outsideFile.setDataSourceExpression("fileIterator('" + outsideCsv.toAbsolutePath().toString().replace("\\", "/") + "')");
		outsideConfig.addFileDefinition(outsideFile);
		ColumnGeneratorConfig idCol2 = new ColumnGeneratorConfig();
		idCol2.setName("ID");
		idCol2.setLookupGroup("ids");
		outsideConfig.addColumn(idCol2);

		GenerateDataInsertCommand blockedCmd = new GenerateDataInsertCommand();
		blockedCmd.setTargetFile(schemaXml);
		blockedCmd.setPreview(true);
		blockedCmd.setAllowedDataDirectory(allowedDir.toFile());
		blockedCmd.setTableConfigs(Map.of("CUSTOMERS", List.of(outsideConfig)));
		RuntimeException ex = assertThrows(RuntimeException.class, blockedCmd::run);
		assertTrue(containsMessage(ex, "allowedDataDirectory"), () -> "Unexpected exception: " + ex);
	}

	@Test
	void yamlSupportsBaseTimeLookupGroupAliasAndKeyInference() throws Exception {
		File schemaXml = writeSchemaXmlWithFk();
		File yamlFile = tempDir.resolve("ORDERS.yaml").toFile();
		String yaml = """
				schemaName: PUBLIC
				name: ORDERS
				randomSeed: 99
				baseTime: "2026-03-04T05:06:00"
				dataSourceExpression: "iterator(2)"
				columns:
				  ID:
				    minValue: "1"
				    nextValue: "_previous.ID + 1"
				  CUSTOMER_ID:
				    lookupGroup: fk_cust
				  CREATED_AT:
				    nextValue: "_baseTime.plusDays(_index)"
				queries:
				  fk_cust:
				    lookupGroup: fk_cust
				    selectSql: "SELECT ID AS CUSTOMER_ID FROM CUSTOMERS"
				""";
		Files.writeString(yamlFile.toPath(), yaml, StandardCharsets.UTF_8);

		TableGeneratorConfig loaded = new TableGeneratorConfigFactory().fromFile(yamlFile);
		assertEquals(LocalDateTime.of(2026, 3, 4, 5, 6), loaded.getBaseTime());
		assertEquals("ID", loaded.getColumns().get("ID").getName());
		assertEquals("fk_cust", loaded.getQueries().get("fk_cust").getGenerationGroup());

		GenerateDataInsertCommand previewCmd = new GenerateDataInsertCommand();
		previewCmd.setTargetFile(schemaXml);
		previewCmd.setFiles(List.of(yamlFile));
		previewCmd.setPreview(true);
		previewCmd.setPreviewLimit(2);
		previewCmd.run();

		assertEquals(2, previewCmd.getPreviewRows().size());
		assertEquals(LocalDateTime.of(2026, 3, 4, 5, 6), previewCmd.getPreviewRows().get(0).values().get("CREATED_AT"));
		assertEquals(LocalDateTime.of(2026, 3, 5, 5, 6), previewCmd.getPreviewRows().get(1).values().get("CREATED_AT"));
	}

	private static boolean containsMessage(Throwable t, String needle) {
		Throwable cur = t;
		while (cur != null) {
			if (cur.getMessage() != null && cur.getMessage().contains(needle)) {
				return true;
			}
			cur = cur.getCause();
		}
		return false;
	}
}
