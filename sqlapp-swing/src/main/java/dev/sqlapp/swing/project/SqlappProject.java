/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.swing.project;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Stream;

/**
 * The folders of a Gradle project that uses sqlapp. They are a convention and
 * not a requirement: each of them can be replaced, and may be missing.
 */
public final class SqlappProject {

	/** A folder or file of a project and its usual place. */
	public enum Item {
		DESIGN("Schema designs", "schemas/design"), BASELINE("Baselines", "schemas/baseline"),
		LATEST("Database exports", "schemas/latest"),
		VIEWPOINTS("Viewpoint file", "src/main/viewpoint/viewpoint.yaml"),
		CONNECTIONS("Connections", "src/main/config"), MIGRATION_UP("Up SQL", "src/main/sql/migration/up"),
		MIGRATION_DOWN("Down SQL", "src/main/sql/migration/down"),
		TEMPLATES("Test data templates", "src/main/generator"), FOREIGN_KEYS("Logical foreign keys", "src/main/foreignkey");

		private final String label;
		private final String usualPath;

		Item(final String label, final String usualPath) {
			this.label = label;
			this.usualPath = usualPath;
		}

		public String label() {
			return label;
		}

		/** @return path relative to the project folder */
		public String usualPath() {
			return usualPath;
		}

		public boolean isFile() {
			return this == VIEWPOINTS;
		}
	}

	/** Where a Schema XML file of the project comes from, in the order to offer. */
	public enum Kind {
		DESIGN(Item.DESIGN, "Schema being designed"), BASELINE(Item.BASELINE, "Reviewed current Schema"),
		LATEST(Item.LATEST, "Database export");

		private final Item item;
		private final String description;

		Kind(final Item item, final String description) {
			this.item = item;
			this.description = description;
		}
	}

	/**
	 * @param kind  origin
	 * @param level file name without {@code .xml}
	 * @param file  the file
	 */
	public record Source(Kind kind, String level, Path file) {
		@Override
		public String toString() {
			return file.getParent().getFileName() + "/" + file.getFileName() + " - " + kind.description;
		}
	}

	private final Path folder;
	private final Map<Item, Path> otherPaths;

	/** A project with the usual folders. */
	public SqlappProject(final Path folder) {
		this(folder, Map.of());
	}

	/**
	 * @param folder     project folder
	 * @param otherPaths paths that replace the usual ones, absolute or relative to
	 *                   the project folder
	 */
	public SqlappProject(final Path folder, final Map<Item, Path> otherPaths) {
		this.folder = folder.toAbsolutePath().normalize();
		this.otherPaths = new EnumMap<>(Item.class);
		otherPaths.forEach((item, path) -> {
			final Path absolute = this.folder.resolve(path).normalize();
			if (!absolute.equals(this.folder.resolve(item.usualPath())))
				this.otherPaths.put(item, absolute);
		});
	}

	/**
	 * @return the project of a file in one of the usual Schema folders, or
	 *         {@code null}
	 */
	public static SqlappProject containing(final Path file) {
		final Path schemas = ancestor(file, 2);
		final Path folder = ancestor(file, 3);
		if (folder == null || schemas.getFileName() == null)
			return null;
		final var project = new SqlappProject(folder);
		return project.kind(file) == null ? null : project;
	}

	private static Path ancestor(final Path file, final int levels) {
		Path result = file.toAbsolutePath().normalize();
		for (int i = 0; i < levels && result != null; i++)
			result = result.getParent();
		return result;
	}

	public Path folder() {
		return folder;
	}

	public String name() {
		return folder.getFileName() == null ? folder.toString() : folder.getFileName().toString();
	}

	/** @return absolute path; the file or folder may be missing */
	public Path path(final Item item) {
		final Path other = otherPaths.get(item);
		return other == null ? folder.resolve(item.usualPath()) : other;
	}

	/** @return the paths that are not the usual ones */
	public Map<Item, Path> otherPaths() {
		return Map.copyOf(otherPaths);
	}

	public boolean exists(final Item item) {
		return item.isFile() ? Files.isRegularFile(path(item)) : Files.isDirectory(path(item));
	}

	/** @return the Schema XML files, designs first */
	public List<Source> sources() throws IOException {
		final List<Source> result = new ArrayList<>();
		for (final Kind kind : Kind.values())
			for (final Path file : files(kind.item, ".xml")) {
				final String name = file.getFileName().toString();
				result.add(new Source(kind, name.substring(0, name.length() - 4), file));
			}
		return result;
	}

	/** @return the names of the Schema XML files without extension, sorted */
	public List<String> levels() throws IOException {
		return sources().stream().map(Source::level).distinct().sorted().toList();
	}

	/**
	 * @param extensions with the dot, in lower case
	 * @return the files directly in a folder of the project, sorted; empty when the
	 *         folder is missing
	 */
	public List<Path> files(final Item item, final String... extensions) throws IOException {
		final Path directory = path(item);
		if (!Files.isDirectory(directory))
			return List.of();
		try (Stream<Path> files = Files.list(directory)) {
			return files.filter(Files::isRegularFile)
					.filter(file -> Stream.of(extensions).anyMatch(
							file.getFileName().toString().toLowerCase(java.util.Locale.ROOT)::endsWith))
					.sorted().toList();
		}
	}

	/** @return the Schema XML file of a level, which may be missing */
	public Path schemaFile(final Kind kind, final String level) {
		return path(kind.item).resolve(level + ".xml");
	}

	/** @return where the design of the same level is stored */
	public Path designFile(final Source source) {
		return schemaFile(Kind.DESIGN, source.level());
	}

	/** @return where the renames since the baseline are stored */
	public Path renamesFile(final String level) {
		return path(Item.DESIGN).resolve(level + ".renames.yaml");
	}

	/**
	 * Copies a baseline or an export to the design folder, unchanged.
	 *
	 * @throws java.nio.file.FileAlreadyExistsException when the design exists
	 */
	public Path createDesign(final Source source) throws IOException {
		final Path design = designFile(source);
		Files.createDirectories(design.getParent());
		return Files.copy(source.file(), design);
	}

	/** @return the origin of a file, or {@code null} for another folder */
	public Kind kind(final Path file) {
		final Path directory = ancestor(file, 1);
		for (final Kind kind : Kind.values())
			if (path(kind.item).equals(directory))
				return kind;
		return null;
	}

	/** @return the baseline of a design, or {@code null} for another file */
	public Path baselineFile(final Path file) {
		return kind(file) == Kind.DESIGN ? path(Item.BASELINE).resolve(file.getFileName()) : null;
	}

	@Override
	public boolean equals(final Object other) {
		return other instanceof SqlappProject project && folder.equals(project.folder)
				&& otherPaths.equals(project.otherPaths);
	}

	@Override
	public int hashCode() {
		return Objects.hash(folder, otherPaths);
	}

	@Override
	public String toString() {
		return folder.toString();
	}
}
