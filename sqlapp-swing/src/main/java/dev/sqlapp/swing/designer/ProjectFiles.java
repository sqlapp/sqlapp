/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.swing.designer;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.prefs.BackingStoreException;
import java.util.prefs.Preferences;

import dev.sqlapp.swing.SchemaXmlInput;

/**
 * Remembers on this computer which file the user chose for a project that has no
 * Schema XML in the usual folders.
 */
interface ProjectFiles {
	/** @return the file, or {@code null} */
	Path get(Path project);

	void put(Path project, Path file);

	/** Without usable preferences, the user only has to choose the file again. */
	ProjectFiles PREFERENCES = new ProjectFiles() {
		@Override
		public Path get(final Path project) {
			try {
				final String value = node().get(key(project), null);
				return value == null ? null : Path.of(value);
			} catch (final IllegalStateException | IllegalArgumentException | SecurityException e) {
				return null;
			}
		}

		@Override
		public void put(final Path project, final Path file) {
			try {
				final String value = file.toAbsolutePath().normalize().toString();
				if (value.length() > Preferences.MAX_VALUE_LENGTH)
					return;
				node().put(key(project), value);
				node().flush();
			} catch (final BackingStoreException | IllegalStateException | SecurityException e) {
				// Only the convenience is lost.
			}
		}

		private Preferences node() {
			return Preferences.userNodeForPackage(ProjectFiles.class).node("projects");
		}

		private String key(final Path project) {
			return SchemaXmlInput.fingerprint(
					project.toAbsolutePath().normalize().toString().getBytes(StandardCharsets.UTF_8));
		}
	};
}
