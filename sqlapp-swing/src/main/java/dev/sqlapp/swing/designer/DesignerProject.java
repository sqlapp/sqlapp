/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.swing.designer;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * The folders of a Gradle project that uses sqlapp. This is a convention, not a
 * requirement; a single file can be opened without a project.
 *
 * @param folder project folder
 */
record DesignerProject(Path folder) {

	/** Where a Schema XML file of the project comes from, in the order to offer. */
	enum Kind {
		DESIGN("design", "Schema being designed"), BASELINE("baseline", "Reviewed current Schema"),
		LATEST("latest", "Database export");

		final String directory;
		final String description;

		Kind(final String directory, final String description) {
			this.directory = directory;
			this.description = description;
		}
	}

	/**
	 * @param kind  origin
	 * @param level file name without {@code .xml}
	 * @param file  the file
	 */
	record Source(Kind kind, String level, Path file) {
		@Override
		public String toString() {
			return kind.directory + "/" + file.getFileName() + " - " + kind.description;
		}
	}

	DesignerProject {
		folder = folder.toAbsolutePath().normalize();
	}

	/** @return the project of a file in one of the known folders, or {@code null} */
	static DesignerProject containing(final Path file) {
		final Path directory = file.toAbsolutePath().normalize().getParent();
		if (directory == null || directory.getParent() == null || directory.getParent().getParent() == null
				|| directory.getFileName() == null || directory.getParent().getFileName() == null
				|| !directory.getParent().getFileName().toString().equals("schemas"))
			return null;
		for (final Kind kind : Kind.values())
			if (directory.getFileName().toString().equals(kind.directory))
				return new DesignerProject(directory.getParent().getParent());
		return null;
	}

	/** @return the Schema XML files, designs first */
	List<Source> sources() throws IOException {
		final List<Source> result = new ArrayList<>();
		for (final Kind kind : Kind.values()) {
			final Path directory = folder.resolve("schemas").resolve(kind.directory);
			if (!Files.isDirectory(directory))
				continue;
			try (var files = Files.list(directory)) {
				files.filter(file -> file.getFileName().toString().endsWith(".xml") && Files.isRegularFile(file))
						.sorted().forEach(file -> {
							final String name = file.getFileName().toString();
							result.add(new Source(kind, name.substring(0, name.length() - 4), file));
						});
			}
		}
		return result;
	}

	/** @return where the design of the same level is stored */
	Path designFile(final Source source) {
		return folder.resolve("schemas").resolve(Kind.DESIGN.directory).resolve(source.level() + ".xml");
	}

	/**
	 * Copies a baseline or an export to the design folder, unchanged.
	 *
	 * @throws java.nio.file.FileAlreadyExistsException when the design exists
	 */
	Path createDesign(final Source source) throws IOException {
		final Path design = designFile(source);
		Files.createDirectories(design.getParent());
		return Files.copy(source.file(), design);
	}

	/** @return the origin of a file, or {@code null} for another folder */
	static Kind kind(final Path file) {
		if (containing(file) == null)
			return null;
		final String directory = file.toAbsolutePath().normalize().getParent().getFileName().toString();
		for (final Kind kind : Kind.values())
			if (kind.directory.equals(directory))
				return kind;
		return null;
	}

	/** @return the baseline of a design, or {@code null} for another file */
	static Path baselineFile(final Path file) {
		return kind(file) != Kind.DESIGN ? null
				: containing(file).folder.resolve("schemas").resolve(Kind.BASELINE.directory)
						.resolve(file.getFileName());
	}

	Path designFolder() {
		return folder.resolve("schemas").resolve(Kind.DESIGN.directory);
	}

	Path viewpointFile() {
		return folder.resolve("src/main/viewpoint/viewpoint.yaml");
	}
}
