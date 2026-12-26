package dev.sqlapp.data.db.command.generator;

import static org.junit.jupiter.api.Assertions.*;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import dev.sqlapp.data.db.command.generator.GeneratorPreviewDiagnostic.Code;
import dev.sqlapp.data.db.command.generator.config.ColumnGeneratorConfig;
import dev.sqlapp.data.db.command.generator.config.TableGeneratorConfig;
import dev.sqlapp.data.db.command.generator.config.strategy.ValueSelectStrategy;
import dev.sqlapp.data.db.command.generator.factory.TableGeneratorConfigFactory;
import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.Table;

class GeneratorDeclarativeConfigTest {

	@TempDir
	Path tempDir;

	private File writeSchemaXml() throws Exception {
		Catalog catalog = new Catalog();
		catalog.setDialect(DialectResolver.getInstance().getDialect("postgres", 16, 0));
		Schema schema = new Schema("app");
		Table table = new Table("events");
		Column id = new Column("id").setDataType(DataType.INT).setNotNull(true);
		Column status = new Column("status").setDataType(DataType.VARCHAR).setLength(20).setNotNull(true);
		Column note = new Column("note").setDataType(DataType.VARCHAR).setLength(50);
		Column occurredOn = new Column("occurred_on").setDataType(DataType.DATE);
		table.getColumns().add(id);
		table.getColumns().add(status);
		table.getColumns().add(note);
		table.getColumns().add(occurredOn);
		table.setPrimaryKey(id);
		schema.getTables().add(table);
		catalog.getSchemas().add(schema);
		File xml = tempDir.resolve("schema.xml").toFile();
		catalog.writeXml(xml);
		return xml;
	}

	@Test
	void nullRateAndWeightedValuesAreRepeatableWithRandomSeed() throws Exception {
		File schemaXml = writeSchemaXml();
		File yamlFile = tempDir.resolve("events.yaml").toFile();
		String yaml = """
				schemaName: app
				name: events
				randomSeed: 12345
				dataSourceExpression: "iterator(50)"
				columns:
				  id:
				    minValue: "1"
				    nextValue: "_previous.id + 1"
				  status:
				    values: ["OPEN", "CLOSED", "CANCELLED"]
				    valueSelectionStrategy: RANDOM
				    valueWeights: [80, 19, 1]
				  note:
				    nextValue: "'n' + _index"
				    formatExpression: "'FMT-' + _value"
				    nullRate: 0.4
				  occurred_on:
				    nextValue: "java.time.LocalDate.of(2026, 1, 1).plusDays(_index)"
				""";
		Files.writeString(yamlFile.toPath(), yaml, StandardCharsets.UTF_8);

		TableGeneratorConfig loaded = new TableGeneratorConfigFactory().fromFile(yamlFile);
		assertEquals(0.4d, loaded.getColumns().get("note").getNullRate());
		assertEquals(ValueSelectStrategy.RANDOM, loaded.getColumns().get("status").getValueSelectionStrategy());
		assertEquals(List.of(80, 19, 1), loaded.getColumns().get("status").getValueWeights());

		GenerateDataInsertCommand run1 = new GenerateDataInsertCommand();
		run1.setTargetFile(schemaXml);
		run1.setFiles(List.of(yamlFile));
		run1.setPreview(true);
		run1.setPreviewLimit(50);
		run1.run();

		GenerateDataInsertCommand run2 = new GenerateDataInsertCommand();
		run2.setTargetFile(schemaXml);
		run2.setFiles(List.of(yamlFile));
		run2.setPreview(true);
		run2.setPreviewLimit(50);
		run2.run();

		assertEquals(50, run1.getPreviewRows().size());
		assertTrue(run1.getPreviewDiagnostics().isEmpty(), () -> "Unexpected: " + run1.getPreviewDiagnostics());
		assertEquals(run1.getPreviewRows(), run2.getPreviewRows());

		long nullNotes = run1.getPreviewRows().stream().filter(r -> r.values().get("note") == null).count();
		long formattedNotes = run1.getPreviewRows().stream()
				.filter(r -> r.values().get("note") instanceof String s && s.startsWith("FMT-")).count();
		assertTrue(nullNotes > 0 && nullNotes < 50, "Expected mixed nulls, got " + nullNotes);
		assertEquals(50 - nullNotes, formattedNotes);

		long openCount = run1.getPreviewRows().stream().filter(r -> "OPEN".equals(r.values().get("status"))).count();
		assertTrue(openCount > 25, "Expected weighted OPEN majority, got " + openCount);
	}

	@Test
	void invalidNullRateAndValueWeightsFailValidation() {
		TableGeneratorConfig badRate = new TableGeneratorConfig();
		badRate.setName("events");
		ColumnGeneratorConfig c1 = new ColumnGeneratorConfig();
		c1.setName("note");
		c1.setNullRate(1.5d);
		badRate.addColumn(c1);
		assertThrows(IllegalArgumentException.class, badRate::check);

		TableGeneratorConfig badSize = new TableGeneratorConfig();
		badSize.setName("events");
		ColumnGeneratorConfig c2 = new ColumnGeneratorConfig();
		c2.setName("status");
		c2.setValues(List.of("A", "B"));
		c2.setValueWeights(List.of(1));
		badSize.addColumn(c2);
		assertThrows(IllegalArgumentException.class, badSize::check);

		TableGeneratorConfig badCombo = new TableGeneratorConfig();
		badCombo.setName("events");
		ColumnGeneratorConfig c3 = new ColumnGeneratorConfig();
		c3.setName("status");
		c3.setValues(List.of("A", "B"));
		c3.setValueSelectionStrategy(ValueSelectStrategy.NEXT_VALUE);
		c3.setValueWeights(List.of(1, 2));
		badCombo.addColumn(c3);
		assertThrows(IllegalArgumentException.class, badCombo::check);
	}

	@Test
	void offlinePreviewDetectsDuplicatePkUnconfiguredRequiredAndIncompatibleType() throws Exception {
		File schemaXml = writeSchemaXml();
		TableGeneratorConfig config = new TableGeneratorConfig();
		config.setSchemaName("app");
		config.setName("events");
		config.setDataSourceExpression("iterator(2)");
		ColumnGeneratorConfig id = new ColumnGeneratorConfig();
		id.setName("id");
		id.setNextValue("1"); // duplicate PK on row 1
		config.addColumn(id);
		// status is NOT NULL without default and omitted -> UNCONFIGURED_REQUIRED_COLUMN
		ColumnGeneratorConfig occurredOn = new ColumnGeneratorConfig();
		occurredOn.setName("occurred_on");
		occurredOn.setNextValue("'not-a-date'"); // INCOMPATIBLE_VALUE_TYPE
		config.addColumn(occurredOn);

		GenerateDataInsertCommand cmd = new GenerateDataInsertCommand();
		cmd.setTargetFile(schemaXml);
		cmd.setPreview(true);
		cmd.setPreviewLimit(2);
		cmd.setTableConfigs(Map.of("events", List.of(config)));
		cmd.run();

		var codes = cmd.getPreviewDiagnostics().stream().map(GeneratorPreviewDiagnostic::code).toList();
		assertTrue(codes.contains(Code.UNCONFIGURED_REQUIRED_COLUMN), () -> "Codes: " + codes);
		assertTrue(codes.contains(Code.INCOMPATIBLE_VALUE_TYPE), () -> "Codes: " + codes);
		assertTrue(codes.contains(Code.DUPLICATE_UNIQUE_KEY), () -> "Codes: " + codes);
	}
}
