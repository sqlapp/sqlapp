/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.swing.project;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.NotDirectoryException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;

import dev.sqlapp.swing.project.SqlappProject.Item;

/**
 * The project that all screens use, its Schema level and its connection.
 * Opening a project only reads the names of files; it creates nothing and does
 * not connect.
 */
public final class ProjectSession {
	/** What listeners have to update. */
	public enum Change {
		/** Another project or other folders, or no project any more. */
		PROJECT, LEVEL, CONNECTION
	}

	private static final int RECENT = 5;
	private final ProjectStore store;
	private final List<Consumer<Change>> listeners = new ArrayList<>();
	private SqlappProject project;
	private String level;
	private String connection;

	public ProjectSession(final ProjectStore store) {
		this.store = Objects.requireNonNull(store);
	}

	public ProjectStore store() {
		return store;
	}

	public void addListener(final Consumer<Change> listener) {
		listeners.add(Objects.requireNonNull(listener));
	}

	/** @return the open project, or {@code null} */
	public SqlappProject project() {
		return project;
	}

	/**
	 * @return the chosen Schema level, or {@code null} while the project has no
	 *         Schema XML
	 */
	public String level() {
		return level;
	}

	/** @return the name of the chosen connection, or {@code null} */
	public String connection() {
		return connection;
	}

	/** @return earlier projects that still exist, without the open one */
	public List<Path> recent() {
		return store.recent().stream().filter(Files::isDirectory)
				.filter(folder -> project == null || !folder.equals(project.folder())).limit(RECENT).toList();
	}

	public void open(final Path folder) throws IOException {
		final Path absolute = folder.toAbsolutePath().normalize();
		if (!Files.isDirectory(absolute))
			throw new NotDirectoryException(absolute.toString());
		final Map<Item, Path> paths = new EnumMap<>(Item.class);
		for (final Item item : Item.values()) {
			final String path = store.get(absolute, ProjectStore.PATH + item.name());
			try {
				if (path != null)
					paths.put(item, Path.of(path));
			} catch (final InvalidPathException e) {
				// The preferences were changed by hand; use the usual folder.
			}
		}
		show(new SqlappProject(absolute, paths));
		final List<Path> recent = new ArrayList<>(store.recent());
		recent.remove(absolute);
		recent.addFirst(absolute);
		store.setRecent(recent.subList(0, Math.min(recent.size(), RECENT + 1)));
	}

	private void show(final SqlappProject opened) throws IOException {
		final List<String> levels = opened.levels();
		project = opened;
		level = chooseLevel(levels);
		connection = store.get(opened.folder(), ProjectStore.CONNECTION);
		fire(Change.PROJECT);
	}

	private String chooseLevel(final List<String> levels) {
		final String remembered = store.get(project.folder(), ProjectStore.LEVEL);
		if (levels.contains(remembered))
			return remembered;
		return levels.isEmpty() ? null : levels.contains("catalog") ? "catalog" : levels.getFirst();
	}

	/**
	 * Replaces the folders of the open project and remembers them.
	 *
	 * @param paths without the items at their usual place
	 */
	public void setPaths(final Map<Item, Path> paths) throws IOException {
		final var changed = new SqlappProject(project.folder(), paths);
		for (final Item item : Item.values()) {
			final Path other = changed.otherPaths().get(item);
			store.put(project.folder(), ProjectStore.PATH + item.name(), other == null ? null
					: (other.startsWith(project.folder()) ? project.folder().relativize(other) : other).toString());
		}
		show(changed);
	}

	public void close() {
		if (project == null)
			return;
		project = null;
		level = null;
		connection = null;
		fire(Change.PROJECT);
	}

	public void setLevel(final String value) {
		if (project == null || Objects.equals(level, value))
			return;
		level = value;
		store.put(project.folder(), ProjectStore.LEVEL, value);
		fire(Change.LEVEL);
	}

	/** Uses a level when Schema XML appeared in a project that had none. */
	public void refreshLevel() throws IOException {
		if (project == null)
			return;
		final List<String> levels = project.levels();
		if (level != null && levels.contains(level))
			return;
		final String found = chooseLevel(levels);
		if (!Objects.equals(level, found)) {
			level = found;
			fire(Change.LEVEL);
		}
	}

	/** @param name {@code null} for none */
	public void setConnection(final String name) {
		if (project == null || Objects.equals(connection, name))
			return;
		connection = name;
		store.put(project.folder(), ProjectStore.CONNECTION, name);
		fire(Change.CONNECTION);
	}

	private void fire(final Change change) {
		List.copyOf(listeners).forEach(listener -> listener.accept(change));
	}
}
