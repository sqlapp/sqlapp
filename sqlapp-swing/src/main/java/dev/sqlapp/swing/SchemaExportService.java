/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.swing;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;

import dev.sqlapp.data.db.command.ExportSchemaXmlCommand;
import dev.sqlapp.data.db.command.migration.internal.AtomicMigrationFile;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.DbCommonObject;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.Table;

/** Exports the metadata of a database in the form of existing Schema XML files. */
final class SchemaExportService {
	/**
	 * Writes the Schemas that the given files have, without row data. The history
	 * tables of the migration are left out unless one of the files has them;
	 * otherwise the next comparison with a design would drop them.
	 *
	 * @param references existing Schema XML files with the same root
	 * @param output     replaced only after a complete export
	 */
	void export(final PlanningJdbc.Spec connection, final char[] password, final List<Path> references,
			final String historyTable, final Path output) throws IOException {
		final Set<String> schemas = new LinkedHashSet<>();
		final Set<String> tables = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
		Class<?> type = null;
		boolean unnamed = false;
		for (final Path reference : references) {
			final DbCommonObject<?> root = SchemaXmlInput.read(reference).root();
			if (type != null && type != root.getClass())
				throw new IllegalArgumentException(
						"One file has a Catalog and the other a single Schema: " + reference);
			type = root.getClass();
			for (final Schema schema : schemas(root)) {
				if (schema.getName() == null || schema.getName().isBlank())
					unnamed = true;
				else
					schemas.add(schema.getName());
				schema.getTables().forEach(table -> tables.add(table.getName()));
			}
		}
		final Path folder = Files.createTempDirectory("sqlapp-export-");
		try {
			final var command = new ExportSchemaXmlCommand() {
				@Override
				public Dialect getDialect(final java.sql.Connection value) {
					return PlanningJdbc.requireDialect(value);
				}
			};
			command.setTarget(type == Catalog.class ? "catalog" : "schema");
			command.setDumpRows(false);
			if (unnamed || schemas.isEmpty())
				command.setOnlyCurrentSchema(type == Schema.class);
			else
				command.setIncludeSchemas(schemas.toArray(String[]::new));
			command.setOutputDirectory(folder.toFile());
			command.setOutputFileName("export.xml");
			// Only reads, like the Gradle task. HSQLDB refuses the SCRIPT statement that
			// reads the privileges of a catalog on a read-only connection.
			try (var pool = PlanningJdbc.openForExecution(connection, password)) {
				command.setDataSource(pool);
				command.run();
			}
			final Path exported = folder.resolve("export.xml");
			final DbCommonObject<?> root = read(exported, schemas);
			if (removeHistory(root, historyTable, tables)) {
				try (var writer = Files.newBufferedWriter(exported)) {
					if (root instanceof Catalog catalog)
						catalog.writeXml(writer);
					else
						((Schema) root).writeXml(writer);
				} catch (final javax.xml.stream.XMLStreamException e) {
					throw new IOException("The exported Schema XML cannot be written.", e);
				}
			}
			replace(exported, output);
		} finally {
			Files.deleteIfExists(folder.resolve("export.xml"));
			Files.deleteIfExists(folder);
		}
	}

	private static DbCommonObject<?> read(final Path exported, final Set<String> schemas) throws IOException {
		final DbCommonObject<?> root;
		try {
			root = SchemaXmlInput.read(exported).root();
		} catch (final IOException | RuntimeException e) {
			throw new IOException("The database returned no single Schema for " + schemas + ".", e);
		}
		if (schemas(root).isEmpty())
			throw new IOException("The database has none of the Schemas " + schemas + ".");
		return root;
	}

	private static boolean removeHistory(final DbCommonObject<?> root, final String historyTable,
			final Set<String> known) {
		final String name = historyTable == null || historyTable.isBlank() ? "changelog" : historyTable.trim();
		final String history = name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
		final Set<String> names = Set.of(history, history + "_repeatable");
		boolean removed = false;
		for (final Schema schema : schemas(root))
			for (final Table table : List.copyOf(schema.getTables()))
				if (names.contains(table.getName().toLowerCase(Locale.ROOT)) && !known.contains(table.getName())) {
					schema.getTables().remove(table);
					removed = true;
				}
		return removed;
	}

	private static List<Schema> schemas(final DbCommonObject<?> root) {
		if (root instanceof Catalog catalog)
			return List.copyOf(catalog.getSchemas());
		if (root instanceof Schema schema)
			return List.of(schema);
		throw new IllegalArgumentException("Use Schema XML with a Catalog or Schema root.");
	}

	/** Replaces a file with the complete content of another one. */
	static void replace(final Path source, final Path target) throws IOException {
		Files.createDirectories(target.toAbsolutePath().getParent());
		AtomicMigrationFile.write(target,
				temporary -> Files.copy(source, temporary, StandardCopyOption.REPLACE_EXISTING));
	}
}
