/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.swing.project;

import java.nio.charset.StandardCharsets;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.prefs.BackingStoreException;
import java.util.prefs.Preferences;

import dev.sqlapp.util.MessageDigests;

/** What this computer remembers about projects. Nothing is written in them. */
public interface ProjectStore {
	/** File chosen for a project without Schema XML in its folders. */
	String SCHEMA_FILE = "schemaFile";
	String LEVEL = "level";
	String CONNECTION = "connection";
	/** Followed by the name of a {@link SqlappProject.Item}. */
	String PATH = "path.";

	/** @return the value, or {@code null} */
	String get(Path project, String key);

	/** @param value {@code null} to forget it */
	void put(Path project, String key, String value);

	/** @return project folders, the last one first */
	List<Path> recent();

	void setRecent(List<Path> projects);

	/** Without usable preferences, the user only has to choose again. */
	ProjectStore PREFERENCES = new ProjectStore() {
		private static final int MAX_RECENT = 20;

		@Override
		public String get(final Path project, final String key) {
			try {
				return node(project).get(key, null);
			} catch (final IllegalStateException | SecurityException e) {
				return null;
			}
		}

		@Override
		public void put(final Path project, final String key, final String value) {
			store(node(project), key, value);
		}

		@Override
		public List<Path> recent() {
			final List<Path> result = new ArrayList<>();
			try {
				for (int i = 0; i < MAX_RECENT; i++) {
					final String value = root().get("recent" + i, null);
					if (value == null)
						break;
					result.add(Path.of(value));
				}
			} catch (final IllegalStateException | SecurityException | InvalidPathException e) {
				// Offer those that were read.
			}
			return result;
		}

		@Override
		public void setRecent(final List<Path> projects) {
			for (int i = 0; i < MAX_RECENT; i++)
				store(root(), "recent" + i, i < projects.size() ? projects.get(i).toString() : null);
		}

		private void store(final Preferences node, final String key, final String value) {
			try {
				if (value == null)
					node.remove(key);
				else if (value.length() <= Preferences.MAX_VALUE_LENGTH)
					node.put(key, value);
				node.flush();
			} catch (final BackingStoreException | IllegalStateException | SecurityException e) {
				// Only the convenience is lost.
			}
		}

		private Preferences root() {
			return Preferences.userNodeForPackage(ProjectStore.class);
		}

		private Preferences node(final Path project) {
			return root().node("projects").node(MessageDigests.SHA256.checksumAsString(
					project.toAbsolutePath().normalize().toString().getBytes(StandardCharsets.UTF_8)));
		}
	};
}
