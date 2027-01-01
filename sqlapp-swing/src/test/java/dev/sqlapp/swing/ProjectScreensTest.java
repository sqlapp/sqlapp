/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.swing;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;

import javax.swing.SwingUtilities;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.swing.project.MemoryProjectStore;
import dev.sqlapp.swing.project.ProjectSession;
import dev.sqlapp.swing.project.SqlappProject;
import dev.sqlapp.swing.project.SqlappProject.Item;

/** The open project on the screens. */
class ProjectScreensTest {
	@TempDir
	Path temporary;
	private Path directory;
	private Path remembered;
	private final List<String> notices = new ArrayList<>();
	private final List<SqlappProject> designer = new ArrayList<>();
	private boolean busy;
	private boolean discard = true;
	private ProjectSession session;
	private ConnectionCatalog connections;
	private SchemaComparisonPanel comparison;
	private SchemaMigrationPlanPanel plan;
	private ProjectWorkspace workspace;
	private ProjectPanel panel;

	@BeforeEach
	void screens() throws Exception {
		directory = temporary.toAbsolutePath().normalize();
		remembered = Files.createDirectories(directory.resolve("remembered"));
		swing(() -> {
			session = new ProjectSession(new MemoryProjectStore());
			connections = new ConnectionCatalog(new ConnectionCatalog.FolderStore() {
				@Override
				public Path load() {
					return remembered;
				}

				@Override
				public void save(final Path folder) {
					remembered = folder;
				}
			});
			comparison = new SchemaComparisonPanel();
			plan = new SchemaMigrationPlanPanel();
			new ProjectScreens(session, connections, comparison, plan, new TestDataPanel());
			workspace = new ProjectWorkspace(session, () -> busy, () -> discard, designer::add, notices::add);
			panel = new ProjectPanel(session, workspace, connections);
			return null;
		});
	}

	private static <T> T swing(final Callable<T> action) throws Exception {
		final var task = new FutureTask<>(action);
		SwingUtilities.invokeAndWait(task);
		return task.get();
	}

	private static void await(final Callable<Boolean> condition) throws Exception {
		for (int i = 0; i < 1000 && !swing(condition); i++)
			Thread.sleep(10);
		assertTrue(swing(condition));
	}

	private Path write(final String path, final String text) throws Exception {
		final Path file = directory.resolve(path);
		Files.createDirectories(file.getParent());
		return Files.writeString(file, text);
	}

	private void schema(final String path, final String... tables) throws Exception {
		final var schema = new Schema("APP");
		schema.setProductName("PostgreSQL");
		schema.setProductMajorVersion(16);
		for (final String name : tables) {
			final var table = new dev.sqlapp.data.schemas.Table(name);
			final var column = new dev.sqlapp.data.schemas.Column("ID");
			column.setDataType(dev.sqlapp.data.db.datatype.DataType.INT);
			table.getColumns().add(column);
			schema.getTables().add(table);
		}
		final Path file = directory.resolve(path);
		Files.createDirectories(file.getParent());
		schema.writeXml(file.toFile());
	}

	private Path project(final String name) throws Exception {
		schema(name + "/schemas/baseline/app.xml", "A");
		schema(name + "/schemas/design/app.xml", "A", "B");
		write(name + "/src/main/sql/migration/up/1_a.sql", "CREATE TABLE a (id INT);");
		write(name + "/src/main/sql/migration/down/1_a.sql", "DROP TABLE a;");
		write(name + "/src/main/config/local/dataSource.properties",
				"jdbcUrl=jdbc:hsqldb:mem:" + name + "\nusername=SA\n");
		return directory.resolve(name);
	}

	private void open(final Path project) throws Exception {
		assertTrue(swing(() -> workspace.open(project)), notices.toString());
		await(() -> !plan.isBusy());
	}

	@Test
	void openingAProjectFillsTheScreensWithoutConnecting() throws Exception {
		final Path project = project("one");
		open(project);
		swing(() -> {
			assertEquals(project.resolve("schemas/baseline/app.xml").toString(), comparison.original.getText());
			assertEquals(project.resolve("schemas/design/app.xml").toString(), comparison.target.getText());
			assertEquals("", comparison.renames.getText());
			assertEquals(project.resolve("src/main/sql/migration/up").toFile(),
					comparison.outputChooser(true).getCurrentDirectory());
			assertEquals(project.resolve("src/main/sql/migration/up").toString(), plan.upDirectory.getText());
			assertEquals(project.resolve("src/main/sql/migration/down").toString(), plan.downDirectory.getText());
			assertEquals("jdbc:hsqldb:mem:one", plan.jdbcUrl.getText(), "the only connection is chosen");
			assertEquals("local", session.connection());
			assertFalse(plan.apply.isEnabled());
			return null;
		});
		await(() -> panel.values.get(Item.DESIGN).getText().endsWith("from the baseline"));
		assertEquals("1 SQL statement from the baseline", swing(() -> panel.values.get(Item.DESIGN).getText()));
		assertEquals("1 SQL file", swing(() -> panel.values.get(Item.MIGRATION_UP).getText()));
	}

	@Test
	void newFilesAreFilledInButChangedValuesStay() throws Exception {
		final Path project = project("one");
		open(project);
		final Path renames = write("one/schemas/design/app.renames.yaml", "x");
		swing(() -> {
			comparison.original.setText("mine.xml");
			for (final var listener : comparison.getComponentListeners())
				listener.componentShown(null);
			assertEquals("mine.xml", comparison.original.getText());
			assertEquals(renames.toString(), comparison.renames.getText());
			// Removed by the user, so it is not filled in again.
			comparison.renames.setText("");
			for (final var listener : comparison.getComponentListeners())
				listener.componentShown(null);
			assertEquals("", comparison.renames.getText());
			return null;
		});
	}

	@Test
	void anotherProjectNeverKeepsTheConnectionOfTheOneBefore() throws Exception {
		open(project("one"));
		final Path empty = Files.createDirectories(directory.resolve("empty"));
		swing(() -> {
			plan.password.setText("secret");
			return null;
		});
		open(empty);
		swing(() -> {
			assertEquals("", plan.jdbcUrl.getText());
			assertEquals("", plan.username.getText());
			assertEquals(0, plan.password.getPassword().length);
			assertEquals("", plan.upDirectory.getText());
			assertEquals("", comparison.target.getText());
			return null;
		});
		assertEquals(2, designer.size());
		try (var files = Files.list(empty)) {
			assertEquals(0, files.count());
		}
	}

	@Test
	void valuesEnteredBeforeTheFirstProjectStayWhenItHasNone() throws Exception {
		final Path empty = Files.createDirectories(directory.resolve("empty"));
		swing(() -> {
			plan.jdbcUrl.setText("jdbc:hsqldb:mem:typed");
			comparison.original.setText("typed.xml");
			return null;
		});
		open(empty);
		assertEquals("jdbc:hsqldb:mem:typed", swing(() -> plan.jdbcUrl.getText()));
		assertEquals("typed.xml", swing(() -> comparison.original.getText()));
	}

	@Test
	void theRememberedConnectionFolderReturnsWhenTheProjectIsClosed() throws Exception {
		final Path before = remembered;
		open(project("one"));
		assertEquals(directory.resolve("one/src/main/config"), connections.folder());
		final Path other = Files.createDirectories(directory.resolve("other"));
		connections.setFolder(other);
		assertEquals(other, connections.folder());
		assertEquals(before, remembered);
		assertTrue(swing(workspace::close));
		assertEquals(before, connections.folder());
	}

	@Test
	void theProjectIsNotChangedDuringWorkOrAgainstTheUser() throws Exception {
		open(project("one"));
		final Path two = project("two");
		busy = true;
		assertFalse(swing(() -> workspace.open(two)));
		assertFalse(swing(() -> workspace.setConnection(null)));
		assertEquals(2, notices.size());
		busy = false;
		discard = false;
		assertFalse(swing(() -> workspace.open(two)));
		assertEquals("one", session.project().name());
		discard = true;
		assertFalse(swing(() -> workspace.open(directory.resolve("missing"))));
		assertEquals("one", session.project().name());
		assertEquals(3, notices.size());
	}

	@Test
	void missingFoldersAreShownAndCreatedOnlyOnRequest() throws Exception {
		final Path empty = Files.createDirectories(directory.resolve("empty"));
		open(empty);
		swing(() -> {
			assertEquals("folder is missing", panel.values.get(Item.MIGRATION_UP).getText());
			assertFalse(panel.compare.isEnabled());
			final var create = panel.create.get(Item.MIGRATION_UP);
			assertTrue(create.isVisible());
			create.doClick(0);
			assertFalse(create.isVisible());
			assertEquals("0 SQL files", panel.values.get(Item.MIGRATION_UP).getText());
			return null;
		});
		assertTrue(Files.isDirectory(empty.resolve("src/main/sql/migration/up")));
		assertFalse(Files.exists(empty.resolve("src/main/sql/migration/down")));
	}

	@Test
	void aSchemaThatCannotBeComparedIsNotReportedAsUnchanged() throws Exception {
		project("one");
		write("one/schemas/baseline/app.xml", "broken");
		final var state = ProjectState.compare(new SqlappProject(directory.resolve("one")), "app");
		assertTrue(state.startsWith("not compared"), state);
		schema("one/schemas/baseline/app.xml", "A", "B");
		assertEquals("no SQL changes from the baseline",
				ProjectState.compare(new SqlappProject(directory.resolve("one")), "app"));
	}

	@Test
	void relativeUrlsOfFileDatabasesAreRecognized() {
		assertTrue(ProjectState.isRelative("jdbc:hsqldb:file:./hsqltestdb/sample"));
		assertTrue(ProjectState.isRelative("jdbc:h2:../db/test"));
		assertTrue(ProjectState.isRelative("jdbc:sqlite:.\\db.sqlite"));
		assertFalse(ProjectState.isRelative("jdbc:postgresql://host:5432/db?options=-c:./x"));
		assertFalse(ProjectState.isRelative("jdbc:hsqldb:file:C:/data/db"));
		assertFalse(ProjectState.isRelative(null));
	}

	@Test
	void settingsKeepOnlyPathsThatDiffer() throws Exception {
		final var project = new SqlappProject(directory, Map.of(Item.DESIGN, Path.of("model")));
		swing(() -> {
			final var settings = new ProjectSettingsPanel(project);
			assertEquals("model", settings.fields.get(Item.DESIGN).getText());
			assertEquals("", settings.fields.get(Item.LATEST).getText());
			settings.fields.get(Item.LATEST).setText(" exports ");
			assertEquals(Map.of(Item.DESIGN, Path.of("model"), Item.LATEST, Path.of("exports")), settings.value());
			settings.fields.get(Item.LATEST).setText("bad\0path");
			assertThrows(IllegalArgumentException.class, settings::value);
			return null;
		});
	}
}
