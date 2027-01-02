/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.swing.project;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import dev.sqlapp.swing.project.ProjectSession.Change;
import dev.sqlapp.swing.project.SqlappProject.Item;
import dev.sqlapp.swing.project.SqlappProject.Kind;

class ProjectSessionTest {
	@TempDir
	Path temporary;
	private Path directory;
	private final ProjectStore store = new MemoryProjectStore();
	private final ProjectSession session = new ProjectSession(store);
	private final List<Change> changes = new ArrayList<>();

	@BeforeEach
	void listen() {
		directory = temporary.toAbsolutePath().normalize();
		session.addListener(changes::add);
	}

	private Path file(final String path) throws IOException {
		final Path file = directory.resolve(path);
		Files.createDirectories(file.getParent());
		return Files.writeString(file, "x");
	}

	@Test
	void anEmptyFolderOpensAndStaysEmpty() throws Exception {
		session.open(directory);
		assertNull(session.level());
		assertEquals(List.of(), session.project().sources());
		for (final Item item : Item.values())
			assertFalse(session.project().exists(item), item.name());
		try (var files = Files.list(directory)) {
			assertEquals(0, files.count());
		}
		assertEquals(List.of(Change.PROJECT), changes);
	}

	@Test
	void aMissingFolderKeepsTheOpenProject() throws Exception {
		session.open(directory);
		assertThrows(IOException.class, () -> session.open(directory.resolve("missing")));
		assertEquals(directory, session.project().folder());
	}

	@Test
	void theLevelIsChosenOnceAndRemembered() throws Exception {
		file("p/schemas/baseline/catalog.xml");
		file("p/schemas/latest/app.xml");
		file("p/schemas/design/notes.txt");
		session.open(directory.resolve("p"));
		assertEquals(List.of("app", "catalog"), session.project().levels());
		assertEquals("catalog", session.level());
		session.setLevel("app");
		session.setConnection("local");
		final var again = new ProjectSession(store);
		again.open(directory.resolve("p"));
		assertEquals("app", again.level());
		assertEquals("local", again.connection());
		Files.delete(directory.resolve("p/schemas/latest/app.xml"));
		again.refreshLevel();
		assertEquals("catalog", again.level());
	}

	@Test
	void theFirstSchemaOfAProjectIsNoticed() throws Exception {
		session.open(directory);
		file("schemas/design/app.xml");
		session.refreshLevel();
		assertEquals("app", session.level());
		assertEquals(List.of(Change.PROJECT, Change.LEVEL), changes);
	}

	@Test
	void otherFoldersAreUsedAndRemembered() throws Exception {
		final Path design = file("db/model/app.xml");
		final Path outside = Files.createDirectories(directory.resolve("sql"));
		final Path project = Files.createDirectories(directory.resolve("db"));
		session.open(project);
		session.setPaths(Map.of(Item.DESIGN, Path.of("model"), Item.MIGRATION_UP, outside, Item.LATEST,
				Path.of("schemas/latest")));
		assertEquals("app", session.level());
		assertEquals(Map.of(Item.DESIGN, project.resolve("model"), Item.MIGRATION_UP, outside),
				session.project().otherPaths());
		assertEquals("model", store.get(project, ProjectStore.PATH + "DESIGN"));
		assertEquals(Kind.DESIGN, session.project().kind(design));
		assertEquals(project.resolve("schemas/baseline/app.xml"), session.project().baselineFile(design));
		assertNull(SqlappProject.containing(design), "only the usual folders are recognized from a file");
		final var again = new ProjectSession(store);
		again.open(project);
		assertEquals(session.project(), again.project());
		again.setPaths(Map.of());
		assertNull(store.get(project, ProjectStore.PATH + "DESIGN"));
	}

	@Test
	void recentProjectsLeaveOutTheOpenAndDeletedOnes() throws Exception {
		final Path first = Files.createDirectories(directory.resolve("a"));
		final Path second = Files.createDirectories(directory.resolve("b"));
		session.open(first);
		session.open(second);
		assertEquals(List.of(first), session.recent());
		session.close();
		assertNull(session.project());
		assertEquals(List.of(second, first), session.recent());
		Files.delete(second);
		assertEquals(List.of(first), session.recent());
	}
}
