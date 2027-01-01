/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.swing;

import java.nio.file.Path;

/** Gradle settings that correspond to the migration screens. */
final class MigrationGradleGuide {
	private static final String NOTE = """
			// The application does not read or start the Gradle build. These settings give the
			// same work with the same commands. Compare them with your build script, because a
			// task that is already configured can have other options.
			// Apply dev.sqlapp.db and add the JDBC driver and the sqlapp dialect to the project.

			""";

	private MigrationGradleGuide() {
	}

	/** @param folder project folder, or {@code null} for absolute paths */
	static String comparison(final Path folder, final Path before, final Path after, final Path renames) {
		final String renamed = renames == null ? ""
				: "    renameDetection.set('EXPLICIT')\n    renamesFile.set(" + file(folder, renames) + ")\n";
		return NOTE + "// SQL between the two files. This application writes the down SQL to its own file.\n"
				+ "tasks.named('generateDiffSql') {\n    originalFile.set(" + file(folder, before)
				+ ")\n    targetFile.set(" + file(folder, after) + ")\n" + renamed
				+ "    outputAsMultiFiles.set(false)\n    withVersionDown.set(true)\n"
				+ "    outputDirectory.set(file('src/main/sql/generated'))\n}\n\n"
				+ "// Risk of the changes, with the default policy.\ntasks.named('diagnoseDdlRisk') {\n"
				+ "    beforeSchemaFile.set(" + file(folder, before) + ")\n    afterSchemaFile.set("
				+ file(folder, after) + ")\n" + renamed + "}\n";
	}

	/**
	 * @param settings data source settings of a saved connection, or {@code null}
	 * @param baseline {@code null} without a project
	 */
	static String migration(final Path folder, final Path up, final Path down, final String historyTable,
			final Path settings, final Path baseline) {
		final String source = settings == null
				? "    // Set dataSource { properties(file('src/main/config/<name>/dataSource.properties')) }\n"
				: "    dataSource { properties(" + file(folder, settings) + ") }\n";
		return NOTE + "// Used by migrationPlan, migration and migrationValidate.\nmigration {\n" + source
				+ "    sqlDirectory.set(" + (up == null ? "file('src/main/sql/migration/up')" : file(folder, up)) + ")\n"
				+ (down == null ? "" : "    downSqlDirectory.set(" + file(folder, down) + ")\n")
				+ "    changeTable { name.set('" + quote(historyTable.isBlank() ? "changelog" : historyTable)
				+ "') }\n}\n\n"
				+ "// This screen records checksums and rejects out-of-order and non-transactional SQL.\n"
				+ "// The Gradle defaults differ; see the versioned migration guide.\n"
				+ (baseline == null ? ""
						: "\n// Differences between the database and the baseline. The application leaves out the\n"
								+ "// history tables; the task reports them as extra tables.\n"
								+ "tasks.named('checkSchemaDrift') {\n" + source + "    expectedSchemaFile.set("
								+ file(folder, baseline) + ")\n}\n\n"
								+ "// The export that becomes the baseline after a review.\n"
								+ "tasks.named('exportSchemaXml') {\n" + source
								+ "    outputDirectory.set(file('schemas/latest'))\n    dumpRows.set(false)\n}\n");
	}

	private static String file(final Path folder, final Path path) {
		final Path absolute = path.toAbsolutePath().normalize();
		final Path shown = folder != null && absolute.startsWith(folder) ? folder.relativize(absolute) : absolute;
		return "file('" + quote(shown.toString().replace('\\', '/')) + "')";
	}

	private static String quote(final String text) {
		return text.replace("\\", "\\\\").replace("'", "\\'");
	}
}
