/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.command.javaentities;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import dev.sqlapp.data.db.command.exceptions.CommandException;
import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.jdbc.client.EntityGenerationOptions;
import dev.sqlapp.jdbc.client.EntityGenerationOptions.Qualification;
import dev.sqlapp.jdbc.client.EntityGenerationOptions.TableSelector;

class EntityOverridesFileTest {

	@TempDir
	Path directory;

	private EntityGenerationOptions read(final String yaml) throws Exception {
		final Path file = directory.resolve("entities.yml");
		Files.writeString(file, yaml);
		final var builder = EntityGenerationOptions.builder("example.entity");
		EntityOverridesFile.apply(file, builder);
		return builder.build();
	}

	@Test
	void readsOverridesAndLiteralDottedNames() throws Exception {
		final var options = read("""
				typeMappings:
				  DECIMAL: java.math.BigDecimal
				qualification:
				  catalog: never
				  schema: always
				tables:
				  - table: EMPLOYEE
				    className: Employee
				    columns:
				      STATUS: {javaType: com.example.EmployeeStatus, generated: true}
				      LEGACY_PAYLOAD: {exclude: true}
				      HIDDEN_VALUE: {}
				  - table: {catalog: REPORTING, schema: ARCHIVE, name: 'employee.history'}
				    className: ArchivedEmployee
				    columns:
				      EMPLOYEE.NAME: {propertyName: employeeName, generated: false}
				""");
		assertEquals(Qualification.NEVER, options.catalog());
		assertEquals(Qualification.ALWAYS, options.schema());
		assertEquals(DataType.DECIMAL, options.typeMappings().getFirst().dataType());
		assertEquals(new TableSelector("EMPLOYEE"), options.overrides().getFirst().table());
		assertEquals("com.example.EmployeeStatus", options.overrides().getFirst().columns().get("STATUS").javaType());
		assertTrue(options.overrides().getFirst().columns().get("LEGACY_PAYLOAD").exclude());
		assertNotNull(options.overrides().getFirst().columns().get("HIDDEN_VALUE"));
		assertEquals(new TableSelector("REPORTING", "ARCHIVE", "employee.history"), options.overrides().get(1).table());
		assertEquals("employeeName", options.overrides().get(1).columns().get("EMPLOYEE.NAME").propertyName());
		assertFalse(options.hasTableSelection());
	}

	@Test
	void emptyMappingKeepsUsefulDefaults() throws Exception {
		final var options = read("{}");
		assertEquals(Qualification.AUTO, options.catalog());
		assertEquals(Qualification.AUTO, options.schema());
		assertTrue(options.overrides().isEmpty());
	}

	@ParameterizedTest
	@ValueSource(strings = { "qualification: {catalog: 1}", "qualification: {schema: ''}", "tables: [null]" })
	void reportsOneDiagnosticForEachMalformedValue(final String yaml) {
		final var error = assertThrows(CommandException.class, () -> read(yaml));
		assertEquals(2, error.getMessage().lines().count(), error.getMessage());
	}

	@ParameterizedTest
	@ValueSource(strings = { "tables: [{className: Employee}]", "tables: [{table: null}]", "tables: [{table: 123}]" })
	void malformedTableSelectorHasOneActionableDiagnostic(final String yaml) {
		final var error = assertThrows(CommandException.class, () -> read(yaml));
		assertEquals(2, error.getMessage().lines().count(), error.getMessage());
		assertTrue(error.getMessage().contains("expected a table name or mapping"), error.getMessage());
	}

	@Test
	void aggregatesIndependentYamlValidationErrors() {
		final var error = assertThrows(CommandException.class, () -> read("""
				unknown: true
				typeMappings: {NO_SUCH_TYPE: java.lang.String}
				qualification: {catalog: invalid}
				tables:
				  - table: EMP
				    columns:
				      A: {generated: 'true', exclude: 1, javaType: 123}
				"""));
		for (final String expected : new String[] { "unknown", "NO_SUCH_TYPE", "qualification.catalog",
				"generated", "exclude", "javaType" }) {
			assertTrue(error.getMessage().contains(expected), error.getMessage());
		}
	}

	@ParameterizedTest
	@ValueSource(strings = {
			"", "null", "[]", "packageName: example", "schemaFile: schema.xml", "dryRun: true",
			"typeMappings: {INT: java.lang.Integer, INT: java.lang.String}",
			"tables: [{table: EMP, columns: {A: {javaType: X, javaType: Y}}}]",
			"typeMappings: []", "typeMappings: {INT: null}", "qualification: null", "qualification: {schema: 1}",
			"tables: {}", "tables: [null]", "tables: [{className: Employee}]",
			"tables: [{table: {name: EMP, unexpected: PUBLIC}}]",
			"tables: [{table: EMP, columns: {A: null}}]",
			"tables: [{table: EMP, columns: {A: {generated: null}}}]",
			"tables: [{table: EMP, columns: {A: {unknown: true}}}]",
			"tables: [{table: EMP, columns: {A: {exclude: 'true'}}}]",
			"tables: [{table: EMP, className: 1}]", "{}\n---\n{}"
	})
	void rejectsInvalidYamlWithoutCoercion(final String yaml) {
		assertThrows(CommandException.class, () -> read(yaml), yaml);
	}
	@Test
	void readsJsonChoicesAndRejectsNonBooleanPolicies() throws Exception {
		final var options = read("""
				tables:
				  - table: DOCUMENT
				    columns:
				      BODY:
				        javaType: java.util.Map<java.lang.String, java.lang.Object>
				        json: true
				        ignoreUnknownProperties: false
				""");
		final var column = options.overrides().getFirst().columns().get("BODY");
		assertEquals(true, column.json());
		assertEquals(false, column.ignoreUnknownProperties());
		assertEquals("java.util.Map<java.lang.String, java.lang.Object>", column.javaType());
		assertThrows(CommandException.class, () -> read("""
				tables:
				  - table: DOCUMENT
				    columns:
				      BODY: {json: 'true', ignoreUnknownProperties: 1}
				"""));
	}

}
