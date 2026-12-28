package dev.sqlapp.data.db.command.generator;

import static org.junit.jupiter.api.Assertions.*;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import dev.sqlapp.data.db.command.dataconfig.ConfigFileType;
import dev.sqlapp.data.db.command.generator.config.ColumnGeneratorConfig;
import dev.sqlapp.data.db.command.generator.config.FileGeneratorConfig;
import dev.sqlapp.data.db.command.generator.config.QueryGeneratorConfig;
import dev.sqlapp.data.db.command.generator.config.TableGeneratorConfig;
import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.CharacterSemantics;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.rowiterator.DataFormat;

class GeneratorOfflinePreviewAndReportTest {

	@TempDir
	Path tempDir;

	private File writeSchemaXml() throws Exception {
		Catalog catalog = new Catalog();
		catalog.setDialect(DialectResolver.getInstance().getDialect("postgres", 16, 0));
		Schema schema = new Schema("app");
		Table table = new Table("orders");
		Column id = new Column("id").setDataType(DataType.INT).setNotNull(true);
		Column code = new Column("code").setDataType(DataType.VARCHAR).setLength(4)
				.setCharacterSemantics(CharacterSemantics.Char).setNotNull(true);
		Column customerId = new Column("customer_id").setDataType(DataType.INT).setNotNull(true);
		Column country = new Column("country").setDataType(DataType.VARCHAR).setLength(10);
		Column createdAt = new Column("created_at").setDataType(DataType.TIMESTAMP);
		table.getColumns().add(id);
		table.getColumns().add(code);
		table.getColumns().add(customerId);
		table.getColumns().add(country);
		table.getColumns().add(createdAt);
		table.setPrimaryKey(id);
		schema.getTables().add(table);
		catalog.getSchemas().add(schema);
		File schemaXml = tempDir.resolve("schema.xml").toFile();
		catalog.writeXml(schemaXml);
		return schemaXml;
	}

	private TableGeneratorConfig buildConfig(String codeExpression) {
		TableGeneratorConfig config = new TableGeneratorConfig();
		config.setSchemaName("app");
		config.setName("orders");
		config.setDataSourceExpression("iterator(5)");
		config.setStartValueSql("SELECT MAX(id) AS id FROM app.orders");

		ColumnGeneratorConfig id = new ColumnGeneratorConfig();
		id.setName("id");
		id.setMinValue("1");
		id.setNextValue("_previous.id + 1");
		config.addColumn(id);

		ColumnGeneratorConfig code = new ColumnGeneratorConfig();
		code.setName("code");
		code.setNextValue(codeExpression);
		config.addColumn(code);

		QueryGeneratorConfig customerQuery = new QueryGeneratorConfig();
		customerQuery.setGenerationGroup("fk_customer");
		customerQuery.setSelectSql("SELECT id AS customer_id FROM app.customers");
		config.addQueryDefinition(customerQuery);
		ColumnGeneratorConfig customerId = new ColumnGeneratorConfig();
		customerId.setName("customer_id");
		customerId.setLookupGroup("fk_customer");
		config.addColumn(customerId);

		FileGeneratorConfig countryFile = new FileGeneratorConfig();
		countryFile.setLookupGroup("countries");
		countryFile.setDataSourceExpression("[['country':'JPN'], ['country':'USA']]");
		config.addFileDefinition(countryFile);
		ColumnGeneratorConfig country = new ColumnGeneratorConfig();
		country.setName("country");
		country.setLookupGroup("countries");
		config.addColumn(country);

		ColumnGeneratorConfig createdAt = new ColumnGeneratorConfig();
		createdAt.setName("created_at");
		createdAt.setNextValue("_baseTime.plusDays(_index)");
		config.addColumn(createdAt);
		return config;
	}

	@Test
	void offlinePreviewWritesJsonReportAndSkipsQueryLookupWithoutFalsePositive() throws Exception {
		File schemaXml = writeSchemaXml();
		File reportFile = tempDir.resolve("reports/preview.json").toFile();

		GenerateDataInsertCommand command = new GenerateDataInsertCommand();
		command.setTargetFile(schemaXml);
		command.setPreview(true);
		command.setPreviewLimit(3);
		command.setPreviewReportFile(reportFile);
		command.setRandomSeed(42L);
		command.setBaseTime(LocalDateTime.of(2026, 1, 2, 3, 4));
		command.setTableConfigs(Map.of("orders", List.of(buildConfig("'A' + _index"))));

		command.run();

		assertEquals(3, command.getPreviewRows().size());
		assertTrue(command.getPreviewDiagnostics().isEmpty(),
				() -> "Unexpected diagnostics: " + command.getPreviewDiagnostics());
		assertEquals(1, command.getPreviewRows().get(0).values().get("id"));
		assertEquals("A0", command.getPreviewRows().get(0).values().get("code"));
		assertEquals("JPN", command.getPreviewRows().get(0).values().get("country"));
		assertFalse(command.getPreviewRows().get(0).values().containsKey("customer_id"));
		assertTrue(command.getPreviewNotes().stream().anyMatch(n -> n.contains("fk_customer")));
		assertTrue(command.getPreviewNotes().stream().anyMatch(n -> n.contains("startValueSql")));

		assertTrue(reportFile.isFile());
		String json = Files.readString(reportFile.toPath(), StandardCharsets.UTF_8);
		@SuppressWarnings("unchecked")
		Map<String, Object> parsed = DataFormat.JSON.createJsonConverter().fromJsonString(json, Map.class);
		assertEquals(Boolean.TRUE, parsed.get("offline"));
		assertEquals(3, ((Number) parsed.get("rowCount")).intValue());
		assertEquals(0, ((Number) parsed.get("diagnosticCount")).intValue());
		assertEquals(42L, ((Number) parsed.get("randomSeed")).longValue());
		assertEquals("2026-01-02T03:04", parsed.get("baseTime"));
	}

	@Test
	void failOnPreviewDiagnosticsThrowsAfterWritingYamlReport() throws Exception {
		File schemaXml = writeSchemaXml();
		File reportFile = tempDir.resolve("preview.yaml").toFile();

		GenerateDataInsertCommand command = new GenerateDataInsertCommand();
		command.setTargetFile(schemaXml);
		command.setPreview(true);
		command.setPreviewLimit(2);
		command.setPreviewReportFile(reportFile);
		command.setFailOnPreviewDiagnostics(true);
		command.setBaseTime(LocalDateTime.of(2026, 1, 2, 3, 4));
		command.setTableConfigs(Map.of("orders", List.of(buildConfig("'TOO_LONG_' + _index"))));

		IllegalStateException ex = assertThrows(IllegalStateException.class, command::run);
		assertTrue(ex.getMessage().contains("CHARACTER_LENGTH_EXCEEDED"));
		assertEquals(2, command.getPreviewDiagnostics().size());

		assertTrue(reportFile.isFile());
		String yaml = Files.readString(reportFile.toPath(), StandardCharsets.UTF_8);
		@SuppressWarnings("unchecked")
		Map<String, Object> parsed = DataFormat.YAML.createJsonConverter().fromJsonString(yaml, Map.class);
		assertEquals(2, ((Number) parsed.get("diagnosticCount")).intValue());
		assertTrue(yaml.contains("CHARACTER_LENGTH_EXCEEDED"));
	}

	@Test
	void offlineModeRejectsNonPreviewRun() throws Exception {
		File schemaXml = writeSchemaXml();
		GenerateDataInsertCommand command = new GenerateDataInsertCommand();
		command.setTargetFile(schemaXml);
		command.setPreview(false);
		command.setTableConfigs(Map.of("orders", List.of(buildConfig("'A' + _index"))));

		IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, command::run);
		assertTrue(ex.getMessage().contains("preview=true"));
	}

	@Test
	void configAndInsertFacadeSupportsOfflinePreviewAndReport() throws Exception {
		File schemaXml = writeSchemaXml();
		File reportFile = tempDir.resolve("facade-preview.json").toFile();

		GenerateDataConfigAndInsertCommand command = new GenerateDataConfigAndInsertCommand();
		command.setTargetFile(schemaXml);
		command.setOutputDirectory(tempDir.resolve("out").toFile());
		command.setFileType(ConfigFileType.YAML);
		command.setPreview(true);
		command.setPreviewLimit(2);
		command.setPreviewReportFile(reportFile);
		command.setRandomSeed(7L);

		command.run();

		assertEquals(2, command.getPreviewRows().size());
		assertTrue(reportFile.isFile());
	}
}
