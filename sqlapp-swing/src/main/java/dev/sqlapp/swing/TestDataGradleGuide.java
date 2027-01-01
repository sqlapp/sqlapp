/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.swing;

import java.nio.file.Path;
import java.util.List;
import java.util.stream.Collectors;

/** Gradle tasks that correspond to the test data screen. */
final class TestDataGradleGuide {
	private TestDataGradleGuide() {
	}

	/**
	 * @param folder     project folder, or null for absolute paths
	 * @param schemaFile null when the templates are created from a database
	 * @param settings   data source settings of a saved connection, or null
	 * @param files      selected templates; empty for all
	 */
	static String text(final Path folder, final Path schemaFile, final Path templates, final Path foreignKeys,
			final Path settings, final List<Path> files, final TestDataService.Options options) {
		final String source = settings == null
				? "    // Set dataSource { properties(file('src/main/config/<name>/dataSource.properties')) }\n"
				: "    dataSource { properties(" + file(folder, settings) + ") }\n";
		final String keys = foreignKeys == null ? ""
				: "    foreignKeyDefinitionDirectory.set(" + file(folder, foreignKeys) + ")\n";
		final String locale = options.dataLocale() == null ? ""
				: "    dataLocale.set('" + quote(options.dataLocale()) + "')\n";
		return """
				// The application does not read or start the Gradle build. These tasks give the same
				// work with the same commands.
				// The plugin has the task types but registers no such tasks. If your build already
				// has tasks with these names, as examples/gradle has, compare their settings instead
				// of adding these. Functions that your build adds to the evaluator are not available
				// in the application.

				import dev.sqlapp.gradle.plugins.GenerateDataConfigTask
				import dev.sqlapp.gradle.plugins.GenerateDataTask

				// Templates of all tables. The application keeps existing files; the task default
				// replaces them. Select tables with includeTables.
				tasks.register('generateDataConfig', GenerateDataConfigTask) {
				""" + (schemaFile == null ? source : "    targetFile.set(" + file(folder, schemaFile) + ")\n")
				+ "    outputDirectory.set(" + file(folder, templates) + ")\n" + keys + locale
				+ "    fileType.set('EXCEL')\n    overwriteMode.set('SKIP')\n}\n\n"
				+ "// Inserts rows. Running it again adds rows.\n"
				+ "tasks.register('generateData', GenerateDataTask) {\n" + source + "    directory.set("
				+ file(folder, templates) + ")\n    includes.set([" + includes(files) + "])\n" + keys + locale
				+ (options.randomSeed() == null ? "" : "    randomSeed.set(" + options.randomSeed() + "L)\n")
				+ (options.batchesPerCommit() == null ? ""
						: "    batchesPerCommit.set(" + options.batchesPerCommit() + "L)\n")
				+ "}\n";
	}

	private static String includes(final List<Path> files) {
		return files.isEmpty() ? "'**/*.xlsx'"
				: files.stream().map(file -> "'" + quote(file.getFileName().toString()) + "'")
						.collect(Collectors.joining(", "));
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
