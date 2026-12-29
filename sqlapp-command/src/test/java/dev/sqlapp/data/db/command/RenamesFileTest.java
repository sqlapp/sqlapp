/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.ColumnRenameDeclaration;
import dev.sqlapp.data.schemas.RenameDeclarationException;
import dev.sqlapp.data.schemas.RenameDeclarations;
import dev.sqlapp.data.schemas.TableRenameDeclaration;
import dev.sqlapp.data.schemas.RenameDetection;
import dev.sqlapp.data.schemas.DefaultSchemaEqualsHandler;
import dev.sqlapp.data.schemas.EqualsHandler;
import dev.sqlapp.data.schemas.Table;

class RenamesFileTest {
	@TempDir
	Path dir;

	private File write(final String text) throws Exception {
		final File file = dir.resolve("renames.yaml").toFile();
		Files.writeString(file.toPath(), text, StandardCharsets.UTF_8);
		return file;
	}

	@Test
	void readsDeclarationsWithExactNames() throws Exception {
		final RenameDeclarations renames = RenamesFile.read(write("""
				formatVersion: 1
				tables:
				  - {schema: PUBLIC, from: CUSTOMER, to: CUSTOMERS, note: Plural}
				columns:
				  - table:
				      catalog: null
				      schema: PUBLIC
				      name: Customers
				    from: " Fax Number"
				    to: fax.no
				    note: Shortened
				  - table: {name: ORDERS}
				    from: A
				    to: B
				"""));
		assertEquals(
				List.of(new ColumnRenameDeclaration(null, "PUBLIC", "Customers", " Fax Number", "fax.no", "Shortened"),
						new ColumnRenameDeclaration(null, null, "ORDERS", "A", "B", null)),
				renames.columns().declarations());
		assertEquals(List.of(new TableRenameDeclaration(null, "PUBLIC", "CUSTOMER", "CUSTOMERS", "Plural")),
				renames.tables().declarations());
	}

	@Test
	void writtenDeclarationsAreReadUnchanged() throws Exception {
		final RenameDeclarations renames = new RenameDeclarations(
				dev.sqlapp.data.schemas.TableRenameDeclarations
						.of(List.of(new TableRenameDeclaration(null, "PUBLIC", "no", " 1: x", "複数形 # not a comment"),
								new TableRenameDeclaration("C", null, "null", "~", null))),
				dev.sqlapp.data.schemas.ColumnRenameDeclarations
						.of(List.of(new ColumnRenameDeclaration("C", "S", "a.b", "1", "'q\"", "two\nlines"))));
		assertEquals(renames, RenamesFile.read(write(RenamesFile.toYaml(renames))));
		final RenameDeclarations none = RenamesFile.read(write("formatVersion: 1"));
		assertEquals(none, RenamesFile.read(write(RenamesFile.toYaml(none))));
	}

	@Test
	void invalidFilesAreRejectedWithEveryError() throws Exception {
		final RenameDeclarationException e = assertThrows(RenameDeclarationException.class,
				() -> RenamesFile.read(write("""
						formatVersion: 2
						tables:
						  - {from: T, to: T}
						  - {name: T, to: U}
						extra: 1
						columns:
						  - table: {schema: PUBLIC, owner: x}
						    from: A
						  - from: A
						    to: A
						    table: {name: T}
						""")));
		for (final String expected : List.of("formatVersion", "tables[0]: A table rename needs two different names",
				"tables[1].name: unknown key", "tables[1].from: required", "extra: unknown key",
				"columns[0].table.owner: unknown key", "columns[0].table.name: required", "columns[0].to: required",
				"columns[1]: A column rename needs two different names")) {
			assertTrue(e.getMessage().contains(expected), expected + " in " + e.getMessage());
		}
		final RenameDeclarationException duplicate = assertThrows(RenameDeclarationException.class,
				() -> RenamesFile.read(write("""
						formatVersion: 1
						columns:
						  - {table: {name: T}, from: A, to: B}
						  - {table: {name: T}, from: A, to: C}
						""")));
		assertTrue(duplicate.getMessage().contains("Two renames of the same column"), duplicate.getMessage());
		assertThrows(RenameDeclarationException.class, () -> RenamesFile.read(write("columns: [")));
		assertThrows(UncheckedIOException.class, () -> RenamesFile.read(dir.resolve("none.yaml").toFile()));
	}

	@Test
	void applyCopiesTheHandlerAndNeedsExplicit() throws Exception {
		final File file = write("""
				formatVersion: 1
				columns:
				  - {table: {name: T}, from: A, to: B}
				""");
		final EqualsHandler shared = new DefaultSchemaEqualsHandler();
		final EqualsHandler applied = RenamesFile.apply(shared, RenameDetection.EXPLICIT, file);
		assertNotSame(shared, applied);
		assertEquals(RenameDetection.NONE, shared.getRenameDetection());
		assertTrue(shared.getColumnRenameDeclarations().isEmpty());
		assertEquals(1, applied.getColumnRenameDeclarations().declarations().size());
		assertThrows(RenameDeclarationException.class, () -> RenamesFile.apply(shared, null, file));
		assertThrows(RenameDeclarationException.class,
				() -> RenamesFile.apply(shared, RenameDetection.INFER, file));
		assertEquals(RenameDetection.EXPLICIT, RenamesFile.detection("explicit"));
		assertThrows(RenameDeclarationException.class, () -> RenamesFile.detection("GUESS"));
	}

	private static Table table(final String... columns) {
		final Table table = new Table("T").setDialect(dev.sqlapp.data.db.dialect.mysql.DialectHolder.mysql800Dialect);
		for (final String column : columns) {
			table.getColumns().add(new Column(column).setDataType(DataType.INT));
		}
		return table;
	}

	private static String sql(final GenerateDiffSqlCommand command) {
		command.run();
		return String.join("\n", command.getSqlOperations().stream().map(op -> op.getSqlText()).toList())
				.toUpperCase(Locale.ROOT);
	}

	@Test
	void generateDiffSqlRenamesOnlyDeclaredColumnsInBothDirections() throws Exception {
		final File file = write("""
				formatVersion: 1
				columns:
				  - {table: {name: T}, from: A, to: B}
				""");
		final Table before = table("ID", "A", "OLD");
		final Table after = table("B", "ID", "NEW");
		final GenerateDiffSqlCommand command = new GenerateDiffSqlCommand();
		command.setOriginal(before);
		command.setTarget(after);
		command.setSqlFactoryRegistry(before.getDialect().createSqlFactoryRegistry());
		command.setRenameDetection(RenameDetection.EXPLICIT);
		command.setRenamesFile(file);
		final String forward = sql(command);
		// MySQL renames with CHANGE and keeps the declared position.
		assertTrue(forward.contains("CHANGE `A` `B`"), forward);
		assertTrue(forward.contains("DROP COLUMN `OLD`") || forward.contains("DROP `OLD`"), forward);
		assertTrue(forward.contains("ADD COLUMN `NEW`") || forward.contains("ADD `NEW`"), forward);
		command.swap();
		assertTrue(command.isSwapped());
		final String backward = sql(command);
		assertTrue(backward.contains("CHANGE `B` `A`"), backward);
		assertTrue(!backward.contains("DROP `A`") && !backward.contains("DROP `B`"), backward);
		assertTrue(command.getColumnRenameCheck().warnings().isEmpty());
		command.swap();
		final GenerateDiffSqlCommand undeclared = new GenerateDiffSqlCommand();
		undeclared.setOriginal(before);
		undeclared.setTarget(after);
		undeclared.setSqlFactoryRegistry(before.getDialect().createSqlFactoryRegistry());
		undeclared.setRenameDetection(RenameDetection.EXPLICIT);
		assertNull(undeclared.getRenamesFile());
		assertTrue(!sql(undeclared).contains("RENAME"));
	}
}
