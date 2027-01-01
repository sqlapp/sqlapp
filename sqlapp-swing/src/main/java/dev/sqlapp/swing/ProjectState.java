/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.swing;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

import dev.sqlapp.swing.project.SqlappProject;
import dev.sqlapp.swing.project.SqlappProject.Item;
import dev.sqlapp.swing.project.SqlappProject.Kind;

/**
 * The files of a project. Nothing is read from a database, so it does not say
 * what is applied there.
 *
 * @param existing files and folders that exist
 * @param schemas  kinds of Schema XML that exist for the level
 */
record ProjectState(List<String> levels, Set<Item> existing, Set<Kind> schemas, int upFiles, int downFiles,
		int templates) {
	private static final Pattern RELATIVE = Pattern.compile("(?i)jdbc:[^?;]*?:\\.{1,2}[/\\\\].*");

	static ProjectState read(final SqlappProject project, final String level) throws IOException {
		final Set<Item> existing = EnumSet.noneOf(Item.class);
		for (final Item item : Item.values())
			if (project.exists(item))
				existing.add(item);
		final Set<Kind> schemas = EnumSet.noneOf(Kind.class);
		for (final Kind kind : Kind.values())
			if (level != null && Files.isRegularFile(project.schemaFile(kind, level)))
				schemas.add(kind);
		return new ProjectState(project.levels(), existing, schemas, project.files(Item.MIGRATION_UP, ".sql").size(),
				project.files(Item.MIGRATION_DOWN, ".sql").size(),
				project.files(Item.TEMPLATES, ".xlsx", ".yaml", ".yml", ".json", ".toml").size());
	}

	/** @return changes when one of the compared files changes */
	static String comparisonKey(final SqlappProject project, final String level) throws IOException {
		final var key = new StringBuilder();
		for (final Path file : List.of(project.schemaFile(Kind.BASELINE, level),
				project.schemaFile(Kind.DESIGN, level), project.renamesFile(level)))
			key.append(file).append('|').append(Files.isRegularFile(file)
					? Files.size(file) + "|" + Files.getLastModifiedTime(file)
					: "-").append('\n');
		return key.toString();
	}

	/** @return what the SQL generation finds between the baseline and the design */
	static String compare(final SqlappProject project, final String level) {
		final Path renames = project.renamesFile(level);
		try {
			final int statements = new SchemaComparisonService()
					.inspect(new SchemaComparisonService.Request(project.schemaFile(Kind.BASELINE, level),
							project.schemaFile(Kind.DESIGN, level), Files.isRegularFile(renames) ? renames : null,
							true))
					.statements();
			return statements == 0 ? "no SQL changes from the baseline"
					: statements + (statements == 1 ? " SQL statement" : " SQL statements") + " from the baseline";
		} catch (final IOException | RuntimeException e) {
			// Not the same as "no changes".
			return "not compared with the baseline: " + Objects.toString(e.getMessage(), e.getClass().getSimpleName());
		}
	}

	/**
	 * @return whether the URL of a file database depends on the folder in which the
	 *         program was started, which differs between Gradle and this application
	 */
	static boolean isRelative(final String jdbcUrl) {
		return jdbcUrl != null && RELATIVE.matcher(jdbcUrl.trim()).matches();
	}
}
