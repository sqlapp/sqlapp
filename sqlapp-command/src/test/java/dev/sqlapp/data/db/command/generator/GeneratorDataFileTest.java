package dev.sqlapp.data.db.command.generator;

import static org.junit.jupiter.api.Assertions.*;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import dev.sqlapp.data.db.command.generator.config.ColumnGeneratorConfig;
import dev.sqlapp.data.db.command.generator.config.QueryGeneratorConfig;
import dev.sqlapp.data.db.command.generator.config.TableGeneratorConfig;
import dev.sqlapp.data.db.command.generator.config.strategy.ValueSelectStrategy;
import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.rowiterator.DataFormat;

class GeneratorDataFileTest {

	@TempDir
	Path tempDir;

	private File writeSchemaXml() throws Exception {
		Catalog catalog = new Catalog();
		catalog.setDialect(DialectResolver.getInstance().getDialect("postgres", 16, 0));
		Schema schema = new Schema("app");

		Table customers = new Table("customers");
		Column custId = new Column("id").setDataType(DataType.INT).setNotNull(true);
		Column custName = new Column("name").setDataType(DataType.VARCHAR).setLength(50).setNotNull(true);
		customers.getColumns().add(custId);
		customers.getColumns().add(custName);
		customers.setPrimaryKey(custId);

		Table profiles = new Table("customer_profiles");
		Column profCustId = new Column("customer_id").setDataType(DataType.INT).setNotNull(true);
		Column bio = new Column("bio").setDataType(DataType.VARCHAR).setLength(100);
		profiles.getColumns().add(profCustId);
		profiles.getColumns().add(bio);
		profiles.setPrimaryKey(profCustId);
		profiles.getConstraints().addForeignKeyConstraint("fk_profile_customer", profCustId, custId);

		Table orders = new Table("orders");
		Column orderId = new Column("id").setDataType(DataType.INT).setNotNull(true);
		Column orderCustId = new Column("customer_id").setDataType(DataType.INT).setNotNull(true);
		Column note = new Column("note").setDataType(DataType.VARCHAR).setLength(100);
		orders.getColumns().add(orderId);
		orders.getColumns().add(orderCustId);
		orders.getColumns().add(note);
		orders.setPrimaryKey(orderId);
		orders.getConstraints().addForeignKeyConstraint("fk_orders_customer", orderCustId, custId);

		schema.getTables().add(customers);
		schema.getTables().add(profiles);
		schema.getTables().add(orders);
		catalog.getSchemas().add(schema);

		File xml = tempDir.resolve("schema.xml").toFile();
		catalog.writeXml(xml);
		return xml;
	}

	private Map<String, List<TableGeneratorConfig>> buildConfigs() {
		TableGeneratorConfig customers = new TableGeneratorConfig();
		customers.setSchemaName("app");
		customers.setName("customers");
		customers.setDataSourceExpression("iterator(3)");
		ColumnGeneratorConfig cid = new ColumnGeneratorConfig();
		cid.setName("id");
		cid.setMinValue("101");
		cid.setNextValue("_previous.id + 1");
		customers.addColumn(cid);
		ColumnGeneratorConfig cname = new ColumnGeneratorConfig();
		cname.setName("name");
		cname.setNextValue("'Customer, ' + (_index + 1)");
		customers.addColumn(cname);

		TableGeneratorConfig profiles = new TableGeneratorConfig();
		profiles.setSchemaName("app");
		profiles.setName("customer_profiles");
		profiles.setDataSourceExpression("iterator(1)");
		ColumnGeneratorConfig pcid = new ColumnGeneratorConfig();
		pcid.setName("customer_id");
		profiles.addColumn(pcid);
		ColumnGeneratorConfig bio = new ColumnGeneratorConfig();
		bio.setName("bio");
		bio.setNextValue("'bio-' + _index");
		profiles.addColumn(bio);

		TableGeneratorConfig orders = new TableGeneratorConfig();
		orders.setSchemaName("app");
		orders.setName("orders");
		orders.setDataSourceExpression("iterator(6)");
		ColumnGeneratorConfig oid = new ColumnGeneratorConfig();
		oid.setName("id");
		oid.setMinValue("1");
		oid.setNextValue("_previous.id + 1");
		orders.addColumn(oid);
		QueryGeneratorConfig custFk = new QueryGeneratorConfig();
		custFk.setGenerationGroup("fk_orders_customer");
		custFk.setSelectSql("SELECT id FROM app.customers");
		custFk.setColumnMappingExpression("['customer_id': id]");
		custFk.setSelectionStrategy(ValueSelectStrategy.RANDOM);
		orders.addQueryDefinition(custFk);
		ColumnGeneratorConfig ocid = new ColumnGeneratorConfig();
		ocid.setName("customer_id");
		ocid.setLookupGroup("fk_orders_customer");
		orders.addColumn(ocid);
		ColumnGeneratorConfig note = new ColumnGeneratorConfig();
		note.setName("note");
		note.setNextValue("'order-' + _index");
		orders.addColumn(note);

		return Map.of("customers", List.of(customers), "customer_profiles", List.of(profiles), "orders",
				List.of(orders));
	}

	@Test
	void generatesCsvFilesOfflineWithParentForeignKeyAndPkFkPropagation() throws Exception {
		File schemaXml = writeSchemaXml();
		File outDir = tempDir.resolve("csv-out").toFile();

		GenerateDataFileCommand cmd = new GenerateDataFileCommand();
		cmd.setTargetFile(schemaXml);
		cmd.setOutputDirectory(outDir);
		cmd.setOutputFileType(DataFormat.CSV);
		cmd.setRandomSeed(42L);
		cmd.setBaseTime(LocalDateTime.of(2026, 5, 1, 9, 0));
		cmd.setTableConfigs(buildConfigs());
		cmd.run();

		assertEquals(Map.of("customers", 3L, "customer_profiles", 3L, "orders", 6L), cmd.getGeneratedCountsByTable());
		assertTrue(cmd.getNotes().isEmpty(), () -> "Unexpected notes: " + cmd.getNotes());

		List<String> customerLines = Files.readAllLines(new File(outDir, "customers.csv").toPath(),
				StandardCharsets.UTF_8);
		assertEquals(4, customerLines.size());
		assertEquals("id,name", customerLines.get(0));
		assertTrue(customerLines.get(1).contains("\"Customer, 1\""), customerLines.get(1));

		List<String> profileLines = Files.readAllLines(new File(outDir, "customer_profiles.csv").toPath(),
				StandardCharsets.UTF_8);
		assertEquals(4, profileLines.size());
		assertEquals("customer_id,bio", profileLines.get(0));
		assertTrue(profileLines.get(1).startsWith("101,"));
		assertTrue(profileLines.get(2).startsWith("102,"));
		assertTrue(profileLines.get(3).startsWith("103,"));

		List<String> orderLines = Files.readAllLines(new File(outDir, "orders.csv").toPath(), StandardCharsets.UTF_8);
		assertEquals(7, orderLines.size());
		assertEquals("id,customer_id,note", orderLines.get(0));
		Set<String> validParentIds = Set.of("101", "102", "103");
		Set<String> referencedIds = orderLines.stream().skip(1).map(l -> l.split(",")[1]).collect(Collectors.toSet());
		assertTrue(validParentIds.containsAll(referencedIds), () -> "Referenced IDs: " + referencedIds);
	}

	@Test
	void convertsLongExpressionValuesBeforeFormattingIntegerColumns() throws Exception {
		File schemaXml = writeSchemaXml();
		for (DataFormat format : List.of(DataFormat.CSV, DataFormat.TSV)) {
			var config = buildConfigs().get("customers").getFirst();
			config.getColumns().get("id").setMinValue(null);
			config.getColumns().get("id").setNextValue("101L + _index");
			var command = new GenerateDataFileCommand();
			command.setTargetFile(schemaXml);
			command.setOutputDirectory(tempDir.resolve(format.name()).toFile());
			command.setOutputFileType(format);
			command.setTableConfigs(Map.of("customers", List.of(config)));
			command.run();
			var file = command.getWrittenFiles().get("customers");
			try (var reader = format.createCsvListReader(file, "UTF-8")) {
				assertArrayEquals(new String[] { "id", "name" }, reader.read());
				for (int i = 0; i < 3; i++)
					assertArrayEquals(new String[] { Integer.toString(101 + i), "Customer, " + (i + 1) }, reader.read());
				assertNull(reader.read());
			}
		}
	}

	@Test
	void outOfRangeExpressionValuesFailWithoutPublishingAPartialCsv() throws Exception {
		var config = buildConfigs().get("customers").getFirst();
		config.getColumns().get("id").setMinValue(null);
		config.getColumns().get("id").setNextValue("2147483648L");
		var command = new GenerateDataFileCommand();
		command.setTargetFile(writeSchemaXml());
		var output = tempDir.resolve("overflow");
		command.setOutputDirectory(output.toFile());
		command.setTableConfigs(Map.of("customers", List.of(config)));
		assertThrows(dev.sqlapp.data.converter.ConverterException.class, command::run);
		assertFalse(Files.exists(output.resolve("customers.csv")));
		try (var files = Files.list(output)) { assertEquals(0, files.count()); }
	}

	@Test
	void supportsTsvAndJsonlAndEnforcesMaxRowsPerTable() throws Exception {
		File schemaXml = writeSchemaXml();
		File tsvDir = tempDir.resolve("tsv-out").toFile();

		GenerateDataFileCommand tsvCmd = new GenerateDataFileCommand();
		tsvCmd.setTargetFile(schemaXml);
		tsvCmd.setOutputDirectory(tsvDir);
		tsvCmd.setOutputFileType("TSV");
		tsvCmd.setRandomSeed(7L);
		tsvCmd.setTableConfigs(Map.of("customers", buildConfigs().get("customers")));
		tsvCmd.run();
		List<String> tsvLines = Files.readAllLines(new File(tsvDir, "customers.tsv").toPath(), StandardCharsets.UTF_8);
		assertEquals("id\tname", tsvLines.get(0));
		assertEquals(4, tsvLines.size());

		File jsonlDir = tempDir.resolve("jsonl-out").toFile();
		GenerateDataFileCommand jsonlCmd = new GenerateDataFileCommand();
		jsonlCmd.setTargetFile(schemaXml);
		jsonlCmd.setOutputDirectory(jsonlDir);
		jsonlCmd.setOutputFileType("JSONL");
		jsonlCmd.setRandomSeed(7L);
		jsonlCmd.setTableConfigs(Map.of("customers", buildConfigs().get("customers")));
		jsonlCmd.run();
		List<String> jsonlLines = Files.readAllLines(new File(jsonlDir, "customers.jsonl").toPath(),
				StandardCharsets.UTF_8);
		assertEquals(3, jsonlLines.size());
		assertTrue(jsonlLines.get(0).contains("\"id\":101"));

		File cappedDir = tempDir.resolve("capped-out").toFile();
		GenerateDataFileCommand cappedCmd = new GenerateDataFileCommand();
		cappedCmd.setTargetFile(schemaXml);
		cappedCmd.setOutputDirectory(cappedDir);
		cappedCmd.setMaxRowsPerTable(2L);
		cappedCmd.setTableConfigs(Map.of("customers", buildConfigs().get("customers")));
		IllegalStateException ex = assertThrows(IllegalStateException.class, cappedCmd::run);
		assertTrue(ex.getMessage().contains("maxRowsPerTable"));
		assertFalse(new File(cappedDir, "customers.csv").exists());
	}
}
