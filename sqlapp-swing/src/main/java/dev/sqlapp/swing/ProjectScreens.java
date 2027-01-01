/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.swing;

import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.nio.file.Files;
import java.nio.file.Path;

import javax.swing.JComponent;

import dev.sqlapp.swing.project.ProjectSession;
import dev.sqlapp.swing.project.ProjectSession.Change;
import dev.sqlapp.swing.project.SqlappProject;
import dev.sqlapp.swing.project.SqlappProject.Item;
import dev.sqlapp.swing.project.SqlappProject.Kind;

/** Fills the migration and test data screens from the open project. Nothing connects. */
final class ProjectScreens {
	private final ProjectSession session;
	private final ConnectionCatalog connections;
	private final SchemaMigrationPlanPanel plan;
	private final SchemaComparisonPanel comparison;
	private final TestDataPanel testData;
	private final ProjectDefaults testSchema = new ProjectDefaults();
	private final ProjectDefaults testFolders = new ProjectDefaults();
	private final ProjectDefaults comparisonFiles = new ProjectDefaults();
	private final ProjectDefaults planFolders = new ProjectDefaults();
	private boolean projectOpened;

	ProjectScreens(final ProjectSession session, final ConnectionCatalog connections,
			final SchemaComparisonPanel comparison, final SchemaMigrationPlanPanel plan, final TestDataPanel testData) {
		this.session = session;
		this.connections = connections;
		this.plan = plan;
		this.comparison = comparison;
		this.testData = testData;
		comparisonFiles.add(comparison.original, () -> schemaFile(Kind.BASELINE));
		comparisonFiles.add(comparison.target, () -> schemaFile(Kind.DESIGN));
		comparisonFiles.add(comparison.renames, () -> session.project() == null || session.level() == null ? null
				: existing(session.project().renamesFile(session.level())));
		planFolders.add(plan.upDirectory, () -> folder(Item.MIGRATION_UP));
		planFolders.add(plan.downDirectory, () -> folder(Item.MIGRATION_DOWN));
		comparison.setDraftDirectory(() -> folder(Item.MIGRATION_UP));
		comparison.setMigrationFolders(() -> session.project() == null ? null
				: new SchemaComparisonPanel.MigrationFolders(session.project().folder(),
						session.project().path(Item.MIGRATION_UP), session.project().path(Item.MIGRATION_DOWN)));
		plan.setProjectFiles(this::schemaFiles);
		testSchema.add(testData.schemaFile, () -> {
			final Path design = schemaFile(Kind.DESIGN);
			return design == null ? schemaFile(Kind.BASELINE) : design;
		});
		// The folder is created with the first template.
		testFolders.add(testData.templates,
				() -> session.project() == null ? null : session.project().path(Item.TEMPLATES));
		testFolders.add(testData.foreignKeys, () -> folder(Item.FOREIGN_KEYS));
		testData.setProjectFolder(() -> session.project() == null ? null : session.project().folder());
		whenShown(testData, () -> {
			testSchema.refresh();
			testFolders.refresh();
			testData.listFiles();
		});
		whenShown(comparison, comparisonFiles::refresh);
		whenShown(plan, planFolders::refresh);
		session.addListener(this::changed);
	}

	private static void whenShown(final JComponent screen, final Runnable action) {
		screen.addComponentListener(new ComponentAdapter() {
			@Override
			public void componentShown(final ComponentEvent event) {
				action.run();
			}
		});
	}

	private BaselineUpdateService.ProjectFiles schemaFiles() {
		final SqlappProject project = session.project();
		final String level = session.level();
		return project == null || level == null ? null
				: new BaselineUpdateService.ProjectFiles(project.folder(), project.schemaFile(Kind.BASELINE, level),
						project.schemaFile(Kind.LATEST, level), project.schemaFile(Kind.DESIGN, level),
						project.renamesFile(level));
	}

	private void changed(final Change change) {
		fill(change);
		comparison.projectChanged();
		plan.projectChanged();
		testData.projectChanged();
	}

	private void fill(final Change change) {
		final SqlappProject project = session.project();
		if (change == Change.PROJECT) {
			connections.setProjectFolder(project == null ? null : project.path(Item.CONNECTIONS));
			if (project == null) {
				comparisonFiles.release();
				planFolders.release();
				testSchema.release();
				testFolders.release();
				projectOpened = false;
				return;
			}
			comparisonFiles.replace();
			planFolders.replace();
			testSchema.replace();
			testFolders.replace();
			// The SQL of this project must not meet the database of the one before.
			if (projectOpened) {
				plan.clearConnection();
				testData.clearConnection();
			}
			projectOpened = true;
			final var entries = connections.entries();
			if (session.connection() == null && entries.size() == 1)
				session.setConnection(entries.getFirst().name());
			else
				selectConnection();
		} else if (change == Change.LEVEL) {
			comparisonFiles.replace();
			testSchema.replace();
		} else {
			plan.clearConnection();
			testData.clearConnection();
			selectConnection();
		}
	}

	private void selectConnection() {
		connections.entries().stream().filter(entry -> entry.name().equals(session.connection())).findFirst()
				.ifPresent(entry -> {
					plan.profile.loadFrom(entry.file());
					testData.profile.loadFrom(entry.file());
				});
	}

	private Path schemaFile(final Kind kind) {
		return session.project() == null || session.level() == null ? null
				: existing(session.project().schemaFile(kind, session.level()));
	}

	private static Path existing(final Path file) {
		return Files.isRegularFile(file) ? file : null;
	}

	private Path folder(final Item item) {
		return session.project() == null || !session.project().exists(item) ? null : session.project().path(item);
	}
}
