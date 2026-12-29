/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.swing;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import dev.sqlapp.data.schemas.Schema;

class SchemaComparisonServiceTest {
	@TempDir
	Path directory;

	@Test
	void generatesSqlWithoutChangingInputFiles() throws Exception {
		final var before = schema();
		final var after = schema();
		final var table = new dev.sqlapp.data.schemas.Table("CUSTOMER");
		final var column = new dev.sqlapp.data.schemas.Column("ID");
		column.setDataType(dev.sqlapp.data.db.datatype.DataType.INT);
		table.getColumns().add(column);
		after.getTables().add(table);
		final Path original = write("before.xml", before);
		final Path target = write("after.xml", after);
		final String saved = Files.readString(target);
		final String result = new SchemaComparisonService().compare(original, target);
		assertTrue(result.toUpperCase().contains("CREATE TABLE"), result);
		assertTrue(result.contains("CUSTOMER"), result);
		assertEquals(saved, Files.readString(target));
	}

	@Test
	void identicalSchemasHaveNoChanges() throws Exception {
		final Path file = write("same.xml", schema());
		assertTrue(new SchemaComparisonService().compare(file, file).contains("No Schema changes"));
	}

	@Test
	void rejectsMissingMalformedAndNonSchemaFiles() throws Exception {
		final var service = new SchemaComparisonService();
		final Path valid = write("valid.xml", schema());
		assertThrows(IllegalArgumentException.class, () -> service.compare(directory.resolve("missing"), valid));
		final Path malformed = directory.resolve("bad.xml");
		Files.writeString(malformed, "<schema>");
		assertThrows(Exception.class, () -> service.compare(malformed, valid));
		Files.writeString(malformed, "<!DOCTYPE schema [<!ENTITY x SYSTEM 'file:///missing'>]><schema name='&x;'/>");
		assertThrows(IllegalArgumentException.class, () -> service.compare(malformed, valid));
		final Path table = directory.resolve("table.xml");
		new dev.sqlapp.data.schemas.Table("OTHER").writeXml(table.toFile());
		assertThrows(IllegalArgumentException.class, () -> service.compare(table, valid));
	}

	@Test
	void rejectsMissingProductAndCrossProductComparison() throws Exception {
		final var service = new SchemaComparisonService();
		final Path valid = write("valid.xml", schema());
		assertThrows(IllegalArgumentException.class,
				() -> service.compare(valid, write("unknown.xml", new Schema("PUBLIC"))));
		final var other = schema();
		other.setProductName("PostgreSQL");
		assertThrows(IllegalArgumentException.class, () -> service.compare(valid, write("other.xml", other)));
		final var unsupported = schema();
		unsupported.setProductName("Not a database product");
		assertThrows(IllegalArgumentException.class,
				() -> service.compare(valid, write("unsupported.xml", unsupported)));
	}

	@Test
	void savesExactSqlDraftWithInputFingerprintsAndSharedDelimiters() throws Exception {
		final var after = schema();
		for (final String name : new String[] { "CUSTOMER", "ORDERS" }) {
			final var table = new dev.sqlapp.data.schemas.Table(name);
			table.getColumns().add(
					new dev.sqlapp.data.schemas.Column("ID").setDataType(dev.sqlapp.data.db.datatype.DataType.INT));
			after.getTables().add(table);
		}
		final Path original = write("before.xml", schema());
		final Path target = write("after.xml", after);
		final var service = new SchemaComparisonService();
		final var result = service.inspect(original, target);
		assertEquals(2, result.statements());
		assertTrue(result.sqlDraft().contains(
				"-- Before: sha256:" + dev.sqlapp.util.MessageDigests.SHA256.checksumAsString(original.toFile())));
		assertTrue(result.sqlDraft().contains(
				"-- After: sha256:" + dev.sqlapp.util.MessageDigests.SHA256.checksumAsString(target.toFile())));
		final var dialect = dev.sqlapp.data.schemas.SchemaUtils
				.getDialect((dev.sqlapp.data.schemas.DbCommonObject<?>) after);
		final var statements = dialect.createSqlSplitter().parse(result.sqlDraft()).stream()
				.filter(part -> !part.getTextType().isComment() && !part.getText().isBlank()).toList();
		assertEquals(2, statements.size());
		// Only isolated in-memory HSQLDB; confirms statement boundaries survive export.
		try (var connection = java.sql.DriverManager
				.getConnection("jdbc:hsqldb:mem:draft_" + java.util.UUID.randomUUID(), "SA", "");
				var statement = connection.createStatement()) {
			for (final var part : statements)
				statement.execute(part.getText());
			statement.execute("INSERT INTO CUSTOMER VALUES(1)");
			statement.execute("INSERT INTO ORDERS VALUES(2)");
		}
		Files.writeString(target, "changed after comparison");
		final Path destination = directory.resolve("draft.sql");
		service.save(result, destination, true);
		assertEquals(result.sqlDraft(), Files.readString(destination));
		final Path review = directory.resolve("review.txt");
		service.save(result, review, false);
		assertEquals(result.review(), Files.readString(review));
		assertThrows(IllegalArgumentException.class, () -> service.save(result, directory.resolve("draft.txt"), true));
		assertThrows(IllegalArgumentException.class, () -> service.save(result, original, false));
		final Path alias = directory.resolve("source-alias.sql");
		Files.createLink(alias, original);
		assertThrows(IllegalArgumentException.class, () -> service.save(result, alias, true));
	}

	@Test
	void rendersTwoStatementsForEveryBundledDialectWithoutNullOrDuplicateDelimiters() throws Exception {
		int index = 0;
		for (final String product : new String[] { "HSQL Database Engine", "PostgreSQL", "MySQL", "Oracle",
				"Microsoft SQL Server", "SQLite", "DuckDB" }) {
			final var before = schema();
			final var after = schema();
			before.setProductName(product);
			after.setProductName(product);
			for (final String name : new String[] { "CUSTOMER", "ORDERS" }) {
				final var table = new dev.sqlapp.data.schemas.Table(name);
				table.getColumns().add(
						new dev.sqlapp.data.schemas.Column("ID").setDataType(dev.sqlapp.data.db.datatype.DataType.INT));
				after.getTables().add(table);
			}
			final var result = new SchemaComparisonService().inspect(write("before" + index + ".xml", before),
					write("after" + index++ + ".xml", after));
			assertEquals(2, result.statements(), product);
			assertFalse(result.sqlDraft().contains("\nnull\n"), product);
			assertFalse(result.sqlDraft().contains(";\n;"), product);
			final var dialect = dev.sqlapp.data.schemas.SchemaUtils
					.getDialect((dev.sqlapp.data.schemas.DbCommonObject<?>) after);
			final var parsed = dialect.createSqlSplitter().parse(result.sqlDraft()).stream()
					.filter(part -> !part.getTextType().isComment() && !part.getText().isBlank()).toList();
			// SQL Server's shared splitter treats semicolon-separated DDL as one batch.
			assertEquals(product.equals("Microsoft SQL Server") ? 1 : 2, parsed.size(),
					product + "\n" + result.sqlDraft());
			assertTrue(parsed.stream().anyMatch(part -> part.getText().contains("CUSTOMER")), product);
			assertTrue(parsed.stream().anyMatch(part -> part.getText().contains("ORDERS")), product);
		}
	}

	@Test
	void declaredRenamesKeepTheDataInSchemaAndCatalogFiles() throws Exception {
		final var service = new SchemaComparisonService();
		for (final boolean catalog : new boolean[] { false, true }) {
			final var before = schema();
			final var after = schema();
			table(before, "CUSTOMER", "FAX_NUMBER");
			table(after, "CUSTOMERS", "FAX");
			final Path original = write("before.xml", before, catalog);
			final Path target = write("after.xml", after, catalog);
			final Path renames = Files.writeString(directory.resolve("renames.yaml"), """
					formatVersion: 1
					tables:
					  - {schema: PUBLIC, from: CUSTOMER, to: CUSTOMERS}
					columns:
					  - {table: {schema: PUBLIC, name: CUSTOMER}, from: FAX_NUMBER, to: FAX}
					  - {table: {schema: PUBLIC, name: CUSTOMER}, from: OLD, to: OLDER}
					""");
			assertTrue(service.inspect(original, target).sqlDraft().contains("DROP TABLE"));
			final var result = service.inspect(new SchemaComparisonService.Request(original, target, renames, false));
			final String sql = result.sqlDraft();
			assertTrue(sql.contains("RENAME"), sql);
			assertFalse(sql.contains("DROP TABLE") || sql.contains("CREATE TABLE"), sql);
			assertTrue(sql.contains("-- Renames: sha256:"), sql);
			assertTrue(result.review().contains("RENAME_UNUSED"), result.review());
			assertEquals(2, result.statements(), sql);
			assertThrows(IllegalArgumentException.class, () -> service.save(result, renames, false));
		}
		assertThrows(IllegalArgumentException.class, () -> service.inspect(write("schema.xml", schema(), false),
				write("catalog.xml", schema(), true)), "different roots");
	}

	@Test
	void filesWithRowsAreComparedOnlyWithoutTheRows() throws Exception {
		final var service = new SchemaComparisonService();
		for (final boolean catalog : new boolean[] { false, true }) {
			final var before = schema();
			final var after = schema();
			table(before, "CUSTOMER", "FAX").getRows().add(row -> row.put("FAX", 1));
			table(after, "CUSTOMER", "FAX");
			final Path original = write("before.xml", before, catalog);
			final Path target = write("after.xml", after, catalog);
			assertThrows(SchemaComparisonService.RowDataException.class, () -> service.inspect(original, target));
			final var result = service.inspect(new SchemaComparisonService.Request(original, target, null, true));
			assertEquals(0, result.statements());
			assertTrue(result.review().contains("Row data in the files was left out"), result.review());
		}
	}

	private static dev.sqlapp.data.schemas.Table table(final Schema schema, final String name, final String column) {
		final var table = new dev.sqlapp.data.schemas.Table(name);
		table.getColumns().add(
				new dev.sqlapp.data.schemas.Column("ID").setDataType(dev.sqlapp.data.db.datatype.DataType.INT));
		table.getColumns().add(
				new dev.sqlapp.data.schemas.Column(column).setDataType(dev.sqlapp.data.db.datatype.DataType.INT));
		schema.getTables().add(table);
		return table;
	}

	private Path write(final String name, final Schema schema, final boolean inCatalog) throws Exception {
		if (!inCatalog)
			return write(name, schema);
		final var catalog = new dev.sqlapp.data.schemas.Catalog();
		catalog.setProductName(schema.getProductName());
		catalog.setProductMajorVersion(schema.getProductMajorVersion());
		catalog.setProductMinorVersion(schema.getProductMinorVersion());
		catalog.getSchemas().add(schema);
		final Path file = directory.resolve(name);
		catalog.writeXml(file.toFile());
		return file;
	}

	@Test
	void noChangesCannotBeSavedAsMigrationSql() throws Exception {
		final var file = write("same.xml", schema());
		final var service = new SchemaComparisonService();
		final var result = service.inspect(file, file);
		assertEquals(0, result.statements());
		assertThrows(IllegalArgumentException.class, () -> service.save(result, directory.resolve("empty.sql"), true));
	}

	@Test
	void catalogTableAndColumnRenamesReachMigrationPlanAndKeepRowsInHsqldb() throws Exception {
		final var before = schema();
		final var after = schema();
		table(before, "CUSTOMER", "FAX_NUMBER");
		table(after, "CUSTOMERS", "FAX");
		final Path baseline = write("baseline.xml", before, true);
		final Path design = write("design.xml", after, true);
		final Path renames = Files.writeString(directory.resolve("design.renames.yaml"), """
				formatVersion: 1
				tables:
				  - {schema: PUBLIC, from: CUSTOMER, to: CUSTOMERS}
				columns:
				  - {table: {schema: PUBLIC, name: CUSTOMER}, from: FAX_NUMBER, to: FAX}
				""");

		final var comparison = new SchemaComparisonService();
		final var compared = comparison.inspect(new SchemaComparisonService.Request(baseline, design, renames, false));
		assertTrue(compared.sqlDraft().contains("RENAME"), compared.sqlDraft());
		assertFalse(compared.sqlDraft().contains("DROP TABLE") || compared.sqlDraft().contains("CREATE TABLE"),
				compared.sqlDraft());

		final Path upDir = Files.createDirectories(directory.resolve("src/main/sql/migration/up"));
		final Path draftFile = upDir.resolve("1_rename_customer.sql");
		comparison.save(compared, draftFile, true);
		final Path migrationDir = comparison.migrationDirectory(compared, draftFile);
		assertEquals(upDir.toAbsolutePath().normalize(), migrationDir);

		final String jdbcUrl = "jdbc:hsqldb:mem:designer_handover_" + java.util.UUID.randomUUID();
		final var connectionSpec = new PlanningJdbc.Spec(jdbcUrl, "SA", null);
		try (var keepAlive = java.sql.DriverManager.getConnection(jdbcUrl, "SA", "");
				var statement = keepAlive.createStatement()) {
			statement.execute("CREATE TABLE PUBLIC.CUSTOMER (ID INT, FAX_NUMBER INT)");
			statement.execute("INSERT INTO PUBLIC.CUSTOMER VALUES (1, 12345)");

			final var request = new SchemaMigrationPlanningService.Request(migrationDir, null, null, null, null,
					"changelog", true, true, true, false, false, false);
			final var planning = new SchemaMigrationPlanningService();
			final var planned = planning.plan(request, connectionSpec, new char[0]);
			assertEquals(1, planned.artifact().plan().pending().size());
			assertFalse(planned.artifact().plan().hasBlockers());

			final var outcome = new SchemaMigrationExecutionService().execute(request, connectionSpec, planned,
					new char[0]);
			assertTrue(outcome.successful(), String.valueOf(outcome.failureMessage()));

			try (var rs = statement.executeQuery("SELECT ID, FAX FROM PUBLIC.CUSTOMERS")) {
				assertTrue(rs.next());
				assertEquals(1, rs.getInt(1));
				assertEquals(12345, rs.getInt(2));
				assertFalse(rs.next());
			}
		}
	}

	private Schema schema() {
		final var schema = new Schema("PUBLIC");
		schema.setProductName("HSQL Database Engine");
		schema.setProductMajorVersion(2);
		schema.setProductMinorVersion(7);
		return schema;
	}

	private Path write(final String name, final Schema schema) throws Exception {
		final Path file = directory.resolve(name);
		schema.writeXml(file.toFile());
		return file;
	}
}
