/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.swing;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;

import javax.swing.SwingUtilities;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import dev.sqlapp.swing.designer.DesignerDriver;
import dev.sqlapp.swing.project.MemoryProjectStore;
import dev.sqlapp.swing.project.ProjectSession;
import dev.sqlapp.swing.project.SqlappProject;
import dev.sqlapp.swing.project.SqlappProject.Item;
import dev.sqlapp.swing.project.SqlappProject.Kind;

/** Schema changes of a project on a local HSQLDB database. */
class ProjectMigrationFlowTest {
	@TempDir
	Path directory;
	private final String url = "jdbc:hsqldb:mem:flow_" + UUID.randomUUID();
	private SqlappProject project;
	private SchemaComparisonPanel comparison;
	private SchemaMigrationPlanPanel plan;
	private final List<Path> replaced = new ArrayList<>();
	private BaselineUpdateService.Review review;
	private boolean confirm = true;

	@BeforeEach
	void screens() throws Exception {
		project = new SqlappProject(directory);
		Files.createDirectories(project.path(Item.MIGRATION_UP));
		Files.createDirectories(project.path(Item.BASELINE));
		Files.createDirectories(project.path(Item.DESIGN));
		swing(() -> {
			final var session = new ProjectSession(new MemoryProjectStore());
			final var connections = new ConnectionCatalog(new ConnectionCatalog.FolderStore() {
				@Override
				public Path load() {
					return null;
				}

				@Override
				public void save(final Path folder) {
				}
			});
			comparison = new SchemaComparisonPanel();
			plan = new SchemaMigrationPlanPanel();
			new ProjectScreens(session, connections, comparison, plan, new TestDataPanel());
			comparison.setDirectoryReceiver(plan::selectUpDirectory);
			plan.riskText = comparison::riskForApply;
			plan.baselineReceiver = file -> {
				replaced.add(file);
				comparison.filesChanged();
			};
			plan.baselineConfirmation = shown -> {
				review = shown;
				return confirm;
			};
			Files.writeString(project.path(Item.MIGRATION_UP).resolve("10_create.sql"),
					"CREATE TABLE ORDERS (ID INTEGER NOT NULL PRIMARY KEY, REMARK VARCHAR(100), AMOUNT DECIMAL(10,2) DEFAULT 0);\n"
							+ "CREATE INDEX IX_ORDERS ON ORDERS (REMARK);\n");
			// Any Schema of the same name makes the level known before the first export.
			final var empty = new dev.sqlapp.data.schemas.Schema("PUBLIC");
			empty.setProductName("HSQL Database Engine");
			empty.setProductMajorVersion(2);
			empty.setProductMinorVersion(7);
			final var catalog = new dev.sqlapp.data.schemas.Catalog("PUBLIC");
			catalog.setProductName("HSQL Database Engine");
			catalog.setProductMajorVersion(2);
			catalog.setProductMinorVersion(7);
			catalog.getSchemas().add(empty);
			catalog.writeXml(project.schemaFile(Kind.BASELINE, "catalog").toFile());
			session.open(project.folder());
			plan.jdbcUrl.setText(url);
			plan.username.setText("SA");
			return null;
		});
	}

	private static <T> T swing(final Callable<T> action) throws Exception {
		final var task = new FutureTask<>(action);
		SwingUtilities.invokeAndWait(task);
		return task.get();
	}

	private static void await(final Callable<Boolean> condition) throws Exception {
		for (int i = 0; i < 3000 && !swing(condition); i++)
			Thread.sleep(10);
		assertTrue(swing(condition));
	}

	private void run(final Runnable action) throws Exception {
		swing(() -> {
			action.run();
			return null;
		});
		await(() -> !comparison.isBusy() && !plan.isBusy());
	}

	private void apply() throws Exception {
		run(plan.build::doClick);
		assertTrue(swing(plan.apply::isEnabled), () -> plan.statusPanel.detailsText() + plan.view.summary.getText());
		run(() -> plan.applyReviewed(new char[0]));
		assertEquals("Applied", swing(plan::planState), () -> plan.view.summary.getText());
	}

	private void compare() throws Exception {
		swing(() -> comparison.selectFiles(project.schemaFile(Kind.BASELINE, "catalog"),
				project.schemaFile(Kind.DESIGN, "catalog"), project.renamesFile("catalog")));
		run(comparison.compare::doClick);
		await(() -> comparison.risk().state() != SchemaCheck.State.NOT_CHECKED);
	}

	private void saveAndHandOver() throws Exception {
		run(comparison.saveMigration::doClick);
		assertNotNull(swing(comparison::savedSql), () -> comparison.status.getText());
		run(comparison::useSavedDirectory);
	}

	private void sql(final String... statements) throws Exception {
		try (var connection = DriverManager.getConnection(url, "SA", ""); var statement = connection.createStatement()) {
			for (final String sql : statements)
				statement.execute(sql);
		}
	}

	@Test
	void twoSuccessiveRenamesReachTheDatabaseAndTheBaselineInOneDesigner() throws Exception {
		apply();
		sql("INSERT INTO ORDERS VALUES (1, 'kept', 5)");
		run(plan.updateBaseline::doClick);
		final Path baseline = project.schemaFile(Kind.BASELINE, "catalog");
		assertEquals(List.of(baseline), replaced, () -> plan.statusPanel.detailsText());
		assertFalse(Files.readString(baseline).toLowerCase().contains("changelog"), "history tables are left out");
		final Path design = Files.copy(baseline, project.schemaFile(Kind.DESIGN, "catalog"));
		final var designer = new DesignerDriver(design, project);

		designer.renameTable("ORDERS", "SALES");
		designer.renameColumn("SALES", "REMARK", "NOTE");
		designer.save();
		compare();
		final String first = comparison.sqlPreview.getText();
		assertFalse(first.contains("DROP TABLE") || first.contains("DROP COLUMN"), first);
		final String down = comparison.downPreview.getText();
		assertTrue(down.contains("RENAME") && !down.contains("DROP TABLE") && !down.contains("DROP COLUMN"), down);
		saveAndHandOver();
		final Path saved = swing(comparison::savedSql);
		assertEquals(saved.getFileName(), project.files(Item.MIGRATION_DOWN, ".sql").getFirst().getFileName());
		run(plan.checkDrift::doClick);
		assertEquals(SchemaCheck.State.NO_FINDINGS, swing(plan::drift).state(), () -> plan.drift().details());
		run(plan.build::doClick);
		assertEquals("1 pending", swing(plan::planState));
		final String checks = swing(plan::checksText);
		assertTrue(checks.contains("Checked, no findings") && checks.contains(saved.getFileName().toString()), checks);
		apply();
		assertEquals(SchemaCheck.NOT_CHECKED, swing(plan::drift), "the database has changed");
		run(plan.updateBaseline::doClick);
		assertEquals(0, review.statements(), review::text);
		assertEquals("Not compared", swing(comparison::comparisonState));
		designer.baselineChanged();

		designer.renameTable("SALES", "INVOICES");
		designer.renameColumn("INVOICES", "NOTE", "MEMO");
		designer.save();
		assertFalse(designer.renames().contains("ORDERS") || designer.renames().contains("REMARK"),
				designer.renames());
		compare();
		final String second = comparison.sqlPreview.getText();
		assertFalse(second.contains("DROP TABLE") || second.contains("PUBLIC.ORDERS") || second.contains("REMARK"), second);
		saveAndHandOver();
		apply();
		run(plan.updateBaseline::doClick);
		assertEquals(0, review.statements(), review::text);
		try (var connection = DriverManager.getConnection(url, "SA", "");
				var rows = connection.createStatement().executeQuery("SELECT MEMO FROM INVOICES")) {
			assertTrue(rows.next());
			assertEquals("kept", rows.getString(1));
		}
	}

	@Test
	void driftIsFoundAndAFailedCheckIsNotAGoodOne() throws Exception {
		apply();
		// A file with a single Schema; the other tests use a Catalog.
		final var single = new dev.sqlapp.data.schemas.Schema("PUBLIC");
		single.setProductName("HSQL Database Engine");
		single.setProductMajorVersion(2);
		single.setProductMinorVersion(7);
		single.writeXml(project.schemaFile(Kind.BASELINE, "catalog").toFile());
		run(plan.updateBaseline::doClick);
		sql("ALTER TABLE ORDERS DROP COLUMN AMOUNT");
		run(plan.checkDrift::doClick);
		final var drift = swing(plan::drift);
		assertEquals(SchemaCheck.State.FINDINGS, drift.state());
		assertTrue(drift.policyFailed() && drift.details().contains("AMOUNT"), drift::details);

		// A failed repetition does not leave the earlier result.
		final Path baseline = project.schemaFile(Kind.BASELINE, "catalog");
		final String content = Files.readString(baseline);
		Files.writeString(baseline, "broken");
		assertEquals(SchemaCheck.State.NOT_CHECKED, swing(plan::drift).state(), "the baseline was replaced");
		run(plan.checkDrift::doClick);
		assertEquals(SchemaCheck.State.FAILED, swing(plan::drift).state());
		assertEquals("Retry drift check", plan.checkDrift.getText());
		assertTrue(swing(plan::checksText).contains("The drift is unknown."));
		Files.writeString(baseline, content);

		swing(() -> {
			plan.jdbcUrl.setText("jdbc:hsqldb:hsql://127.0.0.1:1/none");
			return null;
		});
		assertEquals(SchemaCheck.State.NOT_CHECKED, swing(plan::drift).state(), "another database");
	}

	@Test
	void theBaselineStaysWithoutConfirmationAndAfterAFailure() throws Exception {
		apply();
		final Path baseline = project.schemaFile(Kind.BASELINE, "catalog");
		final String content = Files.readString(baseline);
		confirm = false;
		run(plan.updateBaseline::doClick);
		assertEquals(content, Files.readString(baseline));
		assertTrue(Files.isRegularFile(project.schemaFile(Kind.LATEST, "catalog")));
		final String latest = Files.readString(project.schemaFile(Kind.LATEST, "catalog"));
		confirm = true;
		swing(() -> {
			plan.jdbcUrl.setText("jdbc:unknown:none");
			return null;
		});
		run(plan.updateBaseline::doClick);
		assertEquals(content, Files.readString(baseline));
		assertEquals(latest, Files.readString(project.schemaFile(Kind.LATEST, "catalog")));
		assertEquals(List.of(), replaced);
		assertTrue(plan.status.getText().startsWith("The baseline was not replaced"), plan.status.getText());
	}

	@Test
	void theGradleSettingsUseThePathsOfTheProject() throws Exception {
		final String text = swing(() -> plan.gradleText(new BaselineUpdateService.ProjectFiles(project.folder(),
				project.schemaFile(Kind.BASELINE, "catalog"), null, null, null)));
		assertTrue(text.contains("sqlDirectory.set(file('src/main/sql/migration/up'))"), text);
		assertTrue(text.contains("changeTable { name.set('changelog') }"), text);
		assertTrue(text.contains("expectedSchemaFile.set(file('schemas/baseline/catalog.xml'))"), text);
	}

	@Test
	void savedVersionsAreNeverOverwrittenAndFollowTheHighestOne() throws Exception {
		final Path folder = Files.createDirectories(directory.resolve("names"));
		final var result = new SchemaComparisonService.Result(directory, directory, null, "", "UP", 1, null,
				new SchemaComparisonService.Down("DOWN", 1, null));
		final var service = new SchemaComparisonService();
		Files.writeString(folder.resolve("99990101000000000_future.sql"), "");
		final var saved = service.saveMigration(result, folder, directory.resolve("down"), " Add customer: 顧客! ");
		assertEquals("99990101000000001_Add_customer_顧客.sql", saved.up().getFileName().toString());
		assertEquals("UP", Files.readString(saved.up()));
		assertEquals("DOWN", Files.readString(saved.down()));
		assertEquals("99990101000000002_x.sql",
				service.saveMigration(result, folder, null, "x").up().getFileName().toString());
		assertThrows(IllegalArgumentException.class, () -> service.saveMigration(result, folder, null, " ! "));
	}

	@Test
	void aChangedFileIsComparedAgainBeforeSaving() throws Exception {
		apply();
		run(plan.updateBaseline::doClick);
		final Path design = Files.copy(project.schemaFile(Kind.BASELINE, "catalog"),
				project.schemaFile(Kind.DESIGN, "catalog"));
		final var designer = new DesignerDriver(design, project);
		designer.renameColumn("ORDERS", "REMARK", "NOTE");
		designer.save();
		compare();
		designer.renameColumn("ORDERS", "NOTE", "MEMO");
		designer.save();
		run(comparison.saveMigration::doClick);
		assertNull(swing(comparison::savedSql));
		assertTrue(comparison.status.getText().contains("changed after the comparison"), comparison.status.getText());
	}

	@Test
	void riskSeparatesFindingsFromAFailedCheck() throws Exception {
		apply();
		run(plan.updateBaseline::doClick);
		final Path before = project.schemaFile(Kind.BASELINE, "catalog");
		final Path after = directory.resolve("after.xml");
		sql("ALTER TABLE ORDERS ALTER COLUMN REMARK SET NOT NULL");
		new SchemaExportService().export(new PlanningJdbc.Spec(url, "SA", ""), new char[0], List.of(before), "changelog",
				after);
		final var service = new SchemaCheckService();
		final var risk = service.risk(before, after, null);
		assertEquals(SchemaCheck.State.FINDINGS, risk.state(), risk::details);
		assertTrue(risk.findings() > 0);
		assertEquals(SchemaCheck.State.NO_FINDINGS, service.risk(before, before, null).state());
		final var failed = service.risk(before, directory.resolve("missing.xml"), null);
		assertEquals("Check failed, state unknown", failed.text());
		assertFalse(failed.known());
		assertEquals("No findings, 2 could not be judged", SchemaCheck.completed(0, 2, false, "").text());
	}
}
