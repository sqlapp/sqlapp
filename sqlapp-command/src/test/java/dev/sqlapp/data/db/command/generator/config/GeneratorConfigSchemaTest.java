package dev.sqlapp.data.db.command.generator.config;

import static org.junit.jupiter.api.Assertions.*;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.schemas.rowiterator.DataFormat;

class GeneratorConfigSchemaTest {

	@Test
	void bundledJsonSchemaIsValidAndCoversAllConfigProperties() throws Exception {
		final String resource = "/dev/sqlapp/data/db/command/generator/table-generator-config.schema.json";
		final String json;
		try (InputStream is = TableGeneratorConfig.class.getResourceAsStream(resource)) {
			assertNotNull(is, "Missing schema resource: " + resource);
			json = new String(is.readAllBytes(), StandardCharsets.UTF_8);
		}
		@SuppressWarnings("unchecked")
		Map<String, Object> root = DataFormat.JSON.createJsonConverter().fromJsonString(json, Map.class);
		assertEquals("object", root.get("type"));

		@SuppressWarnings("unchecked")
		Map<String, Object> tableProps = (Map<String, Object>) root.get("properties");
		assertTrue(tableProps.keySet().containsAll(Set.of("schemaName", "name", "randomSeed", "baseTime", "locale", "filter",
				"startCountSql", "dataSourceExpression", "columnMappingExpression", "startValueSql", "initializeSql",
				"insertSql", "finalizeSql", "finishCountSql", "columns", "queries", "files")));

		@SuppressWarnings("unchecked")
		Map<String, Object> defs = (Map<String, Object>) root.get("$defs");
		@SuppressWarnings("unchecked")
		Map<String, Object> colProps = (Map<String, Object>) ((Map<String, Object>) defs.get("ColumnGeneratorConfig"))
				.get("properties");
		assertTrue(colProps.keySet().containsAll(Set.of("name", "dataType", "lookupGroup", "generator", "minValue", "maxValue",
				"nextValue", "formatExpression", "values", "nullRate", "valueSelectionStrategy", "valueWeights")));

		@SuppressWarnings("unchecked")
		Map<String, Object> queryProps = (Map<String, Object>) ((Map<String, Object>) defs.get("QueryGeneratorConfig"))
				.get("properties");
		assertTrue(queryProps.keySet().containsAll(Set.of("generationGroup", "lookupGroup", "selectSql",
				"columnMappingExpression", "limit", "offset", "selectionStrategy",
				"selectionStrategyWeightExpression")));

		@SuppressWarnings("unchecked")
		Map<String, Object> fileProps = (Map<String, Object>) ((Map<String, Object>) defs.get("FileGeneratorConfig"))
				.get("properties");
		assertTrue(fileProps.keySet().containsAll(Set.of("lookupGroup", "dataSourceExpression",
				"columnMappingExpression", "limit", "offset", "selectionStrategy",
				"selectionStrategyWeightExpression")));
	}
}
