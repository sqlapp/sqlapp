/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.command.javaentities;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import javax.tools.ToolProvider;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import dev.sqlapp.data.db.command.exceptions.CommandException;
import dev.sqlapp.data.db.command.javaentities.GenerateJavaEntitiesResult.ActionKind;
import dev.sqlapp.data.db.command.viewpoint.SchemaViewpointsIO;
import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.DbCommonObject;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.View;
import dev.sqlapp.data.schemas.viewpoint.SchemaViewpoint;
import dev.sqlapp.data.schemas.viewpoint.SchemaViewpoints;
import dev.sqlapp.jdbc.client.EntityGenerationException;
import dev.sqlapp.jdbc.client.EntityGenerationOptions.TableSelector;
import dev.sqlapp.jdbc.client.EntityGenerationResult.Code;

class GenerateJavaEntitiesCommandTest {

	@TempDir
	Path directory;

	private static Table table(final String name) {
		final Table table = new Table(name);
		table.getColumns().add(new Column("ID").setDataType(DataType.BIGINT).setNotNull(true));
		table.getColumns().add(new Column("NAME").setDataType(DataType.VARCHAR).setLength(40));
		table.setPrimaryKey("PK_" + name, table.getColumns().getFirst());
		return table;
	}

	private static Catalog catalog(final String... names) {
		final Catalog catalog = new Catalog("SOURCE");
		final Schema schema = new Schema("APP");
		catalog.getSchemas().add(schema);
		for (final String name : names) {
			schema.getTables().add(table(name));
		}
		return catalog;
	}

	private void schema(final DbCommonObject<?> schema) throws Exception {
		schema.writeXml(directory.resolve("schema.xml").toFile());
	}

	private <T extends GenerateJavaEntitiesCommand> T configure(final T command) {
		command.setSchemaFile(directory.resolve("schema.xml").toFile());
		command.setPackageName("generated");
		command.setOutputDirectory(directory.resolve("out").toFile());
		return command;
	}

	private GenerateJavaEntitiesCommand command() {
		return configure(new GenerateJavaEntitiesCommand());
	}

	private Path output(final String name) {
		return directory.resolve("out").resolve(name);
	}

	private Path config(final String yaml) throws IOException {
		return Files.writeString(directory.resolve("entities.yml"), yaml);
	}

	private Path viewpoint(final String... references) {
		final SchemaViewpoints definitions = new SchemaViewpoints();
		final SchemaViewpoint viewpoint = new SchemaViewpoint();
		viewpoint.setId("chosen");
		viewpoint.setTables(List.of(references));
		definitions.setViewpoints(List.of(viewpoint));
		final Path file = directory.resolve("viewpoints.yml");
		new SchemaViewpointsIO().write(file.toFile(), definitions);
		return file;
	}

	private void selectViewpoint(final GenerateJavaEntitiesCommand command, final String... references) {
		command.setViewpointsFile(viewpoint(references).toFile());
		command.setViewpointId("chosen");
	}

	@Test
	void ordinaryUseRequiresOnlyThreePropertiesAndRerunsAreByteIdentical() throws Exception {
		final Catalog catalog = catalog("EMPLOYEE", "DEPARTMENT");
		final View view = new View("EMPLOYEE_VIEW");
		view.getColumns().add(new Column("ID").setDataType(DataType.BIGINT));
		catalog.getSchemas().getFirst().getViews().add(view);
		schema(catalog);
		final byte[] input = Files.readAllBytes(directory.resolve("schema.xml"));
		final GenerateJavaEntitiesCommand command = command();
		assertNull(command.getTables());
		assertNull(command.getResult());
		assertFalse(command.isDryRun());
		command.run();
		final var result = command.getResult();
		assertFalse(result.dryRun());
		assertEquals(2, result.generation().sources().size());
		assertTrue(result.generation().diagnostics().stream().anyMatch(d -> d.code() == Code.EXCLUDED_TABLE));
		assertTrue(result.actions().stream().allMatch(a -> a.kind() == ActionKind.CREATE));
		assertEquals(3, result.completedPaths().size());
		assertTrue(result.pendingPaths().isEmpty());
		final Map<String, byte[]> before = snapshot();
		command.run();
		assertTrue(command.getResult().actions().stream().allMatch(a -> a.kind() == ActionKind.UNCHANGED));
		assertTrue(command.getResult().completedPaths().isEmpty());
		command.setDryRun(true);
		command.run();
		assertTrue(command.getResult().dryRun());
		assertTrue(command.getResult().pendingPaths().isEmpty());
		assertTrue(command.getResult().completedPaths().isEmpty());
		assertSnapshot(before);
		assertArrayEquals(input, Files.readAllBytes(directory.resolve("schema.xml")));
		assertThrows(UnsupportedOperationException.class, () -> result.actions().clear());
		assertThrows(UnsupportedOperationException.class, () -> result.completedPaths().clear());
	}

	@ParameterizedTest
	@ValueSource(strings = { "catalog", "schema", "schemas" })
	void acceptsAllSchemaXmlRootsWithViewpointSelection(final String kind) throws Exception {
		final Catalog catalog = catalog("EMPLOYEE", "DEPARTMENT");
		final DbCommonObject<?> input;
		if (kind.equals("catalog")) {
			input = catalog;
		} else if (kind.equals("schema")) {
			input = catalog.getSchemas().getFirst();
		} else {
			input = catalog.getSchemas();
		}
		schema(input);
		final var command = command();
		selectViewpoint(command, "APP.EMPLOYEE");
		command.run();
		assertEquals(List.of("EMPLOYEE"), command.getResult().generation().sources().stream()
				.map(source -> source.table().name()).toList());
		assertEquals(kind.equals("catalog") ? "SOURCE" : null,
				command.getResult().generation().sources().getFirst().table().catalog());
		assertFalse(Files.exists(output("generated/Department.java")));
	}

	@Test
	void nullAndExplicitEmptySelectionDifferAndFailureClearsPreviousResult() throws Exception {
		schema(catalog("EMPLOYEE"));
		final var command = command();
		command.run();
		final Map<String, byte[]> before = snapshot();
		command.setTables(List.of());
		final var error = assertThrows(EntityGenerationException.class, command::run);
		assertTrue(error.getErrors().stream().anyMatch(d -> d.code() == Code.NO_TABLES));
		assertNull(command.getResult());
		assertSnapshot(before);
		command.setTables(null);
		command.run();
		assertNotNull(command.getResult());
	}

	@ParameterizedTest
	@ValueSource(strings = { "HISTORY", "ARCHIVE.HISTORY", "FIRST.ARCHIVE.HISTORY" })
	void viewpointRetainsCatalogAndSchemaNamesInSchemaCollections(final String reference) throws Exception {
		Files.writeString(directory.resolve("schema.xml"), """
				<schemas>
				  <schema name="APP" catalogName="FIRST">
				    <tables><table name="EMPLOYEE"><columns><column name="ID" dataType="BIGINT"/></columns></table></tables>
				  </schema>
				  <schema name="ARCHIVE" catalogName="FIRST">
				    <tables><table name="HISTORY"><columns><column name="ID" dataType="BIGINT"/></columns></table></tables>
				  </schema>
				</schemas>
				""");
		final dev.sqlapp.data.schemas.SchemaCollection input = dev.sqlapp.data.schemas.SchemaUtils
				.readXml(directory.resolve("schema.xml"));
		assertEquals("FIRST", input.getFirst().getCatalogName());
		assertEquals("FIRST", input.get(1).getCatalogName());
		final byte[] before = Files.readAllBytes(directory.resolve("schema.xml"));
		final var command = command();
		selectViewpoint(command, "FIRST.APP.EMPLOYEE", reference);
		command.run();
		assertEquals(List.of("FIRST", "FIRST"), command.getResult().generation().sources().stream()
				.map(source -> source.table().catalog()).toList());
		assertArrayEquals(before, Files.readAllBytes(directory.resolve("schema.xml")));
	}

	@Test
	void supportsLiteralStructuredSelectorsAndConvenienceMethods() throws Exception {
		final Catalog catalog = catalog("EMPLOYEE", "employee.history");
		final Schema other = new Schema("ARCHIVE");
		other.getTables().add(table("EMPLOYEE"));
		catalog.getSchemas().add(other);
		schema(catalog);
		final var command = command();
		command.addTable("employee.history");
		command.addTable("SOURCE", "ARCHIVE", "EMPLOYEE");
		command.run();
		assertEquals(2, command.getResult().generation().sources().size());
		assertTrue(Files.isRegularFile(output("generated/EmployeeHistory.java")));
		command.setTables(List.of(new TableSelector("EMPLOYEE")));
		assertThrows(EntityGenerationException.class, command::run);
		command.setTables(List.of());
		command.addTable("employee.history");
		assertEquals(List.of(new TableSelector("employee.history")), command.getTables());
	}

	@Test
	void differentCatalogsGenerateFromSeparateCatalogXmlAndOutputDirectories() throws Exception {
		for (final String catalogName : List.of("FIRST", "SECOND")) {
			final Catalog catalog = catalog("EMPLOYEE");
			catalog.setName(catalogName);
			catalog.writeXml(directory.resolve(catalogName + "-catalog.xml").toFile());
			final var command = command();
			command.setSchemaFile(directory.resolve(catalogName + "-catalog.xml").toFile());
			command.setPackageName("generated." + catalogName.toLowerCase(java.util.Locale.ROOT));
			command.setOutputDirectory(directory.resolve("out-" + catalogName).toFile());
			selectViewpoint(command, catalogName + ".APP.EMPLOYEE");
			command.run();
			assertEquals(catalogName, command.getResult().generation().sources().getFirst().table().catalog());
			command.run();
			assertTrue(command.getResult().completedPaths().isEmpty());
		}
		assertTrue(Files.isRegularFile(directory.resolve("out-FIRST/generated/first/Employee.java")));
		assertTrue(Files.isRegularFile(directory.resolve("out-SECOND/generated/second/Employee.java")));
	}

	@Test
	void invalidGeneratedPathSuggestsAnOverrideRatherThanManifestRecovery() throws Exception {
		schema(catalog("EMPLOYEE"));
		final var command = command();
		command.setPackageName("con.generated");
		final var error = assertThrows(CommandException.class, command::run);
		assertTrue(error.getMessage().contains("Invalid generated source path"), error.getMessage());
		assertTrue(error.getMessage().contains("packageName"), error.getMessage());
		assertFalse(error.getMessage().contains("restore a valid manifest"), error.getMessage());
		assertFalse(Files.exists(output("")));
	}

	@Test
	void viewpointKeepsUnselectedTablesForQualificationAndHasNoForeignKeyClosure() throws Exception {
		final Catalog catalog = catalog("EMPLOYEE", "DEPARTMENT");
		final Schema archive = new Schema("ARCHIVE");
		archive.getTables().add(table("EMPLOYEE"));
		catalog.getSchemas().add(archive);
		catalog.getSchemas().getFirst().getTables().get("EMPLOYEE")
				.getConstraints().addForeignKeyConstraint("FK_DEPT",
						catalog.getSchemas().getFirst().getTables().get("EMPLOYEE").getColumns().get("ID"),
						catalog.getSchemas().getFirst().getTables().get("DEPARTMENT").getColumns().get("ID"));
		schema(catalog);
		final var command = command();
		selectViewpoint(command, "APP.EMPLOYEE");
		command.run();
		assertEquals(1, command.getResult().generation().sources().size());
		assertEquals("APP", command.getResult().generation().sources().getFirst().mapping().schema());
		assertFalse(Files.exists(output("generated/Department.java")));
	}

	@Test
	void dryRunNeverCreatesAnythingAndPerformsTheSameConflictChecks() throws Exception {
		schema(catalog("EMPLOYEE"));
		final var command = command();
		command.setDryRun(true);
		command.run();
		assertTrue(command.getResult().dryRun());
		assertEquals(ActionKind.CREATE, command.getResult().actions().getFirst().kind());
		assertTrue(command.getResult().completedPaths().isEmpty());
		assertTrue(command.getResult().pendingPaths().contains(GenerateJavaEntitiesCommand.MANIFEST_FILE));
		assertFalse(Files.exists(output("")));
		command.setDryRun(false);
		command.run();
		Files.writeString(output("generated/Employee.java"), "handwritten");
		final Map<String, byte[]> before = snapshot();
		command.setDryRun(true);
		assertThrows(CommandException.class, command::run);
		assertNull(command.getResult());
		assertSnapshot(before);
	}

	@Test
	void handlesCrLfEditsMissingFilesAndSelectionChangesThroughCommand() throws Exception {
		schema(catalog("EMPLOYEE", "DEPARTMENT"));
		final var command = command();
		command.run();
		final Path employee = output("generated/Employee.java");
		Files.writeString(employee, Files.readString(employee).replace("\n", "\r\n"));
		Files.writeString(output("Handwritten.java"), "keep");
		command.run();
		assertTrue(command.getResult().actions().stream().allMatch(a -> a.kind() == ActionKind.UNCHANGED));
		Files.writeString(employee, "edited");
		final var conflict = assertThrows(CommandException.class, command::run);
		assertTrue(conflict.getMessage().contains("delete this file, then rerun"));
		assertNull(command.getResult());
		Files.delete(employee);
		command.run();
		assertTrue(command.getResult().actions().stream().anyMatch(a -> a.kind() == ActionKind.RECOVER));
		command.addTable("EMPLOYEE");
		command.run();
		assertTrue(command.getResult().actions().stream().anyMatch(a -> a.kind() == ActionKind.DELETE));
		assertFalse(Files.exists(output("generated/Department.java")));
		assertEquals("keep", Files.readString(output("Handwritten.java")));
	}

	@Test
	void appliesYamlAndKeepsGeneratorValidationExceptionsUnwrapped() throws Exception {
		schema(catalog("EMPLOYEE"));
		final var command = command();
		command.setConfigFile(config("""
				typeMappings: {BIGINT: java.lang.Long}
				tables:
				  - table: {catalog: SOURCE, schema: APP, name: EMPLOYEE}
				    className: Staff
				    columns:
				      NAME: {javaType: com.example.Status, propertyName: status}
				""").toFile());
		command.run();
		assertTrue(Files.readString(output("generated/Staff.java")).contains("com.example.Status status"));
		assertTrue(command.getResult().generation().diagnostics().stream().anyMatch(d -> d.code() == Code.UNVERIFIED_TYPE));
		config("tables: [{table: EMPLOYEE, columns: {MISSING: {}, ID: {exclude: true}}}]");
		final var error = assertThrows(EntityGenerationException.class, command::run);
		assertTrue(error.getErrors().size() >= 2);
		assertNull(command.getResult());
		config("tables: [{table: MISSING}]");
		assertThrows(EntityGenerationException.class, command::run);
		config("tables: [{table: EMPLOYEE}, {table: EMPLOYEE}]");
		assertThrows(EntityGenerationException.class, command::run);
		config("tables: [{table: EMPLOYEE, columns: {NAME: {exclude: true, javaType: X}}}]");
		assertThrows(EntityGenerationException.class, command::run);
		config("unknown: true");
		assertThrows(CommandException.class, command::run);
	}

	@Test
	void rejectsOverridesOutsideSelection() throws Exception {
		schema(catalog("EMPLOYEE", "DEPARTMENT"));
		final var command = command();
		command.addTable("EMPLOYEE");
		command.setConfigFile(config("tables: [{table: DEPARTMENT, className: Department}]").toFile());
		assertThrows(EntityGenerationException.class, command::run);
		assertFalse(Files.exists(output("")));
	}

	@ParameterizedTest
	@ValueSource(booleans = { false, true })
	void acceptsDirectoryAndJarValidationClasspathWithoutInitializingTypes(final boolean jar) throws Exception {
		schema(catalog("EMPLOYEE"));
		final Path source = Files.writeString(directory.resolve("Status.java"), """
				package custom;
				public enum Status {
				    ACTIVE;
				    static {
				        if (Boolean.parseBoolean("true")) throw new Error("must not initialize");
				    }
				}
				""");
		final Path classes = Files.createDirectories(directory.resolve("classes"));
		assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null,
				"--release", "25", "-d", classes.toString(), source.toString()));
		Path classpath = classes;
		if (jar) {
			classpath = directory.resolve("types.jar");
			try (var archive = new JarOutputStream(Files.newOutputStream(classpath))) {
				archive.putNextEntry(new JarEntry("custom/Status.class"));
				archive.write(Files.readAllBytes(classes.resolve("custom/Status.class")));
				archive.closeEntry();
			}
		}
		final var command = command();
		command.setConfigFile(config("tables: [{table: EMPLOYEE, columns: {NAME: {javaType: custom.Status}}}]").toFile());
		command.run();
		assertTrue(command.getResult().generation().diagnostics().stream().anyMatch(d -> d.code() == Code.UNVERIFIED_TYPE));
		final String before = Files.readString(output(GenerateJavaEntitiesCommand.MANIFEST_FILE));
		command.setValidationClasspath(List.of(classpath.toFile()));
		command.run();
		assertFalse(command.getResult().generation().diagnostics().stream().anyMatch(d -> d.code() == Code.UNVERIFIED_TYPE));
		assertNotEquals(before, Files.readString(output(GenerateJavaEntitiesCommand.MANIFEST_FILE)));
		assertFalse(Files.readString(output(GenerateJavaEntitiesCommand.MANIFEST_FILE)).contains(directory.toString()));
	}

	@Test
	void reportsCompletedAndPendingPathsForEveryInterruptedPublication() throws Exception {
		for (int stop = 0; stop < 4; stop++) {
			schema(catalog("EMPLOYEE", "OBSOLETE"));
			command().run();
			final Catalog updated = catalog("EMPLOYEE", "NEW_TABLE");
			updated.getSchemas().getFirst().getTables().get("EMPLOYEE").getColumns()
					.add(new Column("ADDED").setDataType(DataType.INT));
			schema(updated);
			final int failAt = stop;
			final List<String> steps = new ArrayList<>();
			final var command = configure(new GenerateJavaEntitiesCommand() {
				@Override
				void publicationCompleted(final String path) throws IOException {
					steps.add(path);
					if (steps.size() == failAt + 1) {
						throw new IOException("injected I/O failure");
					}
				}
			});
			final var error = assertThrows(CommandException.class, command::run);
			assertInstanceOf(IOException.class, error.getCause());
			assertTrue(error.getMessage().contains("completed paths=" + steps));
			assertTrue(error.getMessage().contains("pending paths="));
			assertNull(command.getResult());
			command().run();
			assertTrue(Files.isRegularFile(output("generated/NewTable.java")));
			assertFalse(Files.exists(output("generated/Obsolete.java")));
		}
	}

	@Test
	void commandLayerFailuresAreCommandExceptionsAndDoNotSetResult() throws Exception {
		schema(catalog("EMPLOYEE"));
		final var command = command();
		command.run();
		command.setSchemaFile(directory.resolve("missing.xml").toFile());
		assertThrows(CommandException.class, command::run);
		assertNull(command.getResult());
		command.setSchemaFile(directory.resolve("schema.xml").toFile());
		command.setViewpointId("chosen");
		assertThrows(CommandException.class, command::run);
		selectViewpoint(command, "MISSING");
		assertThrows(CommandException.class, command::run);
		Files.writeString(directory.resolve("viewpoints.yml"), "{broken");
		assertThrows(CommandException.class, command::run);
		selectViewpoint(command, "EMPLOYEE");
		command.setTables(List.of());
		assertThrows(CommandException.class, command::run);
		command.setTables(null);
		command.setViewpointsFile(null);
		command.setViewpointId(null);
		Files.writeString(output(GenerateJavaEntitiesCommand.MANIFEST_FILE), "{broken");
		assertThrows(CommandException.class, command::run);
		assertNull(command.getResult());
	}

	@Test
	void rejectsInvalidInputsAndOutputOverlapWithoutWriting() throws Exception {
		schema(catalog("EMPLOYEE"));
		final var command = command();
		command.setOutputDirectory(directory.toFile());
		assertThrows(CommandException.class, command::run);
		command.setOutputDirectory(output("").toFile());
		command.setConfigFile(directory.resolve("missing.yml").toFile());
		assertThrows(CommandException.class, command::run);
		command.setConfigFile(null);
		command.setValidationClasspath(List.of(directory.resolve("missing.jar").toFile()));
		assertThrows(CommandException.class, command::run);
		command.setValidationClasspath(null);
		assertThrows(CommandException.class, command::run);
		command.setValidationClasspath(List.of());
		Files.writeString(directory.resolve("schema.xml"), "<invalid>");
		assertThrows(CommandException.class, command::run);
		schema(new Table("WRONG_ROOT"));
		assertThrows(CommandException.class, command::run);
		schema(new Schema("EMPTY"));
		assertThrows(EntityGenerationException.class, command::run);
		assertFalse(Files.exists(output("")));
	}

	@Test
	void invalidOutputPathIsACommandLayerFailure() throws Exception {
		schema(catalog("EMPLOYEE"));
		final var command = command();
		command.setOutputDirectory(new java.io.File(directory.toFile(), "invalid" + (char) 0 + "output"));
		final var error = assertThrows(CommandException.class, command::run);
		assertInstanceOf(java.nio.file.InvalidPathException.class, error.getCause());
		assertNull(command.getResult());
		assertFalse(Files.exists(output("")));
	}

	private Map<String, byte[]> snapshot() throws IOException {
		final Map<String, byte[]> files = new LinkedHashMap<>();
		try (var paths = Files.walk(output(""))) {
			for (final Path file : paths.filter(Files::isRegularFile).toList()) {
				files.put(output("").relativize(file).toString(), Files.readAllBytes(file));
			}
		}
		return files;
	}

	private void assertSnapshot(final Map<String, byte[]> expected) throws IOException {
		final Map<String, byte[]> actual = snapshot();
		assertEquals(expected.keySet(), actual.keySet());
		expected.forEach((name, bytes) -> assertArrayEquals(bytes, actual.get(name), name));
	}
	@Test
	void jsonOverridesRegenerateSourcesAndInvalidTypesPreservePublishedFiles() throws Exception {
		final Catalog input = catalog("DOCUMENT");
		input.getSchemas().getFirst().getTables().getFirst().getColumns().get("NAME").setDataType(DataType.JSON);
		schema(input);
		final Path yaml = config("""
				tables:
				  - table: DOCUMENT
				    columns:
				      NAME:
				        javaType: java.util.Map<java.lang.String, java.lang.Object>
				        json: true
				        ignoreUnknownProperties: true
				""");
		final var first = command();
		first.setConfigFile(yaml.toFile());
		first.run();
		final String source = Files.readString(output("generated/Document.java"));
		assertTrue(source.contains("@dev.sqlapp.jdbc.client.DbJson(ignoreUnknownProperties = true)"));
		assertTrue(source.contains("java.util.Map<java.lang.String, java.lang.Object>"));
		final var before = snapshot();
		final var again = command();
		again.setConfigFile(yaml.toFile());
		again.run();
		assertSnapshot(before);
		Files.writeString(yaml, Files.readString(yaml).replace("java.lang.String, java.lang.Object", "java.lang.Integer, java.lang.Object"));
		final var invalid = command();
		invalid.setConfigFile(yaml.toFile());
		assertThrows(EntityGenerationException.class, invalid::run);
		assertNull(invalid.getResult());
		assertSnapshot(before);
	}

}
