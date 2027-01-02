/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.swing;

import java.awt.Component;
import java.awt.GraphicsEnvironment;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiPredicate;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

import javax.swing.JFrame;
import javax.swing.JOptionPane;
import javax.swing.JTabbedPane;
import javax.swing.SwingUtilities;

import dev.sqlapp.swing.designer.SchemaDesigner;
import dev.sqlapp.swing.project.ProjectSession;
import dev.sqlapp.swing.project.ProjectStore;
import dev.sqlapp.swing.project.SqlappProject;

/** Desktop entry point for the work on a Gradle project and for data transfer. */
public final class DesktopApplication {
	static final String NAME = "sqlapp Desktop";

	private DesktopApplication() {
	}

	public static void main(final String[] args) {
		// Name in the macOS application menu; it is read when AWT starts.
		System.setProperty("apple.awt.application.name", NAME);
		if (GraphicsEnvironment.isHeadless()) {
			throw new IllegalStateException(NAME + " requires a graphical desktop.");
		}
		// A folder opens as a project, a Schema XML file in the designer.
		final Path argument = args.length == 0 ? null : Path.of(args[0]);
		SwingUtilities.invokeLater(() -> show(argument));
	}

	private static void show(final Path argument) {
		DesktopAppearance.install();
		final var frame = new JFrame(NAME);
		ApplicationIcon.install(frame);
		// One row: wrapped rows reorder themselves on selection, which moves tabs under
		// the pointer.
		final var tabs = new JTabbedPane(JTabbedPane.TOP, JTabbedPane.SCROLL_TAB_LAYOUT);

		final var comparison = new SchemaComparisonPanel();
		final var schemaPlan = new SchemaMigrationPlanPanel();
		final Predicate<Path> useSchemaDirectory = select(tabs, schemaPlan, schemaPlan::selectUpDirectory);
		final var sqlEditor = new SqlEditorPanel(useSchemaDirectory);
		final Predicate<Path> openSql = select(tabs, sqlEditor, sqlEditor::requestOpen);
		final var dataPlan = new DataMigrationPlanPanel();
		final var directTransfer = new DirectTransferPanel();
		final var jobEditor = new JobConfigurationEditorPanel(snapshot -> {
			if (!dataPlan.configurationFile.isEnabled()) {
				JOptionPane.showMessageDialog(frame,
						"Wait for the current data operation before selecting another job.");
				return;
			}
			dataPlan.showInputs();
			dataPlan.configurationFile.setText(snapshot.file().toString());
			dataPlan.expectedFingerprint.setText(snapshot.fingerprint());
			NestedTabs.select(tabs, dataPlan);
		});
		final var reports = new ReportReviewPanel();
		final var drivers = new JdbcDriverPanel();
		final var fileTransfer = new FileTransferPanel();
		final var mdbTransfer = new MdbTransferPanel();

		final var steps = new MigrationStepsPanel();
		final var migrations = new JTabbedPane(JTabbedPane.LEFT, JTabbedPane.SCROLL_TAB_LAYOUT);
		migrations.addTab("Steps", steps);
		migrations.addTab("Schema comparison", comparison);
		migrations.addTab("Schema migration plan", schemaPlan);
		tabs.addTab("Migrations", null, migrations, "Design, compare, review and apply Schema changes");
		final var testData = new TestDataPanel();
		tabs.addTab("Test data", null, testData, "Create templates, preview rows and load them into a test database");
		final var transfers = new JTabbedPane(JTabbedPane.LEFT, JTabbedPane.SCROLL_TAB_LAYOUT);
		transfers.addTab("Direct JDBC transfer", null, directTransfer,
				"Copy directly between source and target connections, or create tables only");
		transfers.addTab("File transfer", null, fileTransfer, "Create a job, export, review and import CSV");
		transfers.addTab("Access file migration", null, mdbTransfer, "Move an MDB / ACCDB file into a database");
		tabs.addTab("Transfer", null, transfers, "Move schemas and data between databases, without a project");
		tabs.addTab("Reports", null, reports, "Open saved migration and verification reports");
		final var tools = new JTabbedPane(JTabbedPane.LEFT, JTabbedPane.SCROLL_TAB_LAYOUT);
		tools.addTab("SQL editor", sqlEditor);
		tools.addTab("Job YAML editor", jobEditor);
		tools.addTab("JDBC drivers", drivers);
		tools.addTab("Advanced Data Job", dataPlan);
		tabs.addTab("Tools", null, tools, "Editors, JDBC drivers and advanced data jobs");

		comparison.setDirectoryReceiver(useSchemaDirectory);
		comparison.setSqlEditor(openSql);
		directTransfer.setSqlEditor(openSql);
		fileTransfer.setSqlEditor(openSql);
		mdbTransfer.transfer.setSqlEditor(openSql);
		mdbTransfer.csv.setSqlEditor(openSql);
		dataPlan.setJobEditor(select(tabs, jobEditor, jobEditor::requestOpen));

		final BiPredicate<Path, ReportReviewService.Type> openReport = (path, type) -> {
			if (!reports.requestOpen(path, type))
				return false;
			NestedTabs.select(tabs, reports);
			return true;
		};
		schemaPlan.savedReport.setReceiver(openReport);
		dataPlan.savedReport.setReceiver(openReport);
		directTransfer.savedComparison.setReceiver(openReport);
		fileTransfer.savedComparison.setReceiver(openReport);
		mdbTransfer.transfer.savedComparison.setReceiver(openReport);
		mdbTransfer.csv.savedComparison.setReceiver(openReport);

		final BooleanSupplier activity = () -> comparison.isBusy() || schemaPlan.isBusy() || dataPlan.isBusy()
				|| jobEditor.isBusy() || sqlEditor.isBusy() || reports.isBusy() || drivers.isBusy()
				|| testData.isBusy() || fileTransfer.isBusy() || directTransfer.isBusy() || mdbTransfer.isBusy();
		drivers.setBlockedSupplier(activity);
		MissingJdbcDriver.install(entry -> {
			final int answer = JOptionPane.showOptionDialog(frame,
					"No JDBC driver is available for " + entry.urlPrefix() + " URLs.\n"
							+ "Open JDBC drivers to download " + entry.name() + " (" + entry.groupId() + ":"
							+ entry.artifactId() + ") from Maven?\nNothing is downloaded until you choose Download.",
					"JDBC driver not found", JOptionPane.YES_NO_OPTION, JOptionPane.QUESTION_MESSAGE, null,
					new Object[] { "Open JDBC drivers", "Not now" }, "Open JDBC drivers");
			if (answer == 0 && NestedTabs.select(tabs, drivers))
				drivers.prepareDownload(entry);
		});
		drivers.setConnectionReceivers(select(tabs, schemaPlan, schemaPlan::selectDriverClass),
				select(tabs, directTransfer, name -> directTransfer.selectDriverClass(name, true)),
				select(tabs, directTransfer, name -> directTransfer.selectDriverClass(name, false)));

		final var session = new ProjectSession(ProjectStore.PREFERENCES);
		new ProjectScreens(session, ConnectionCatalog.SESSION, comparison, schemaPlan, testData);
		final var projectPanel = new AtomicReference<ProjectPanel>();
		final var designerRef = new AtomicReference<SchemaDesigner>();
		final var designer = new SchemaDesigner((before, after, renames) -> {
			if (!comparison.selectFiles(before, after, renames))
				return false;
			NestedTabs.select(tabs, comparison);
			frame.setExtendedState(frame.getExtendedState() & ~JFrame.ICONIFIED);
			frame.toFront();
			return true;
		}, () -> {
			if (projectPanel.get().choose())
				designerRef.get().openProject(session.level());
		});
		designerRef.set(designer);
		final var workspace = new ProjectWorkspace(session, activity, designer::canDiscardChanges, designer::setProject,
				message -> JOptionPane.showMessageDialog(frame, message, "Project", JOptionPane.INFORMATION_MESSAGE));
		final var project = new ProjectPanel(session, workspace, ConnectionCatalog.SESSION);
		projectPanel.set(project);
		session.addListener(change -> frame
				.setTitle(session.project() == null ? NAME : session.project().name() + " - " + NAME));
		project.compare.addActionListener(event -> NestedTabs.select(tabs, comparison));
		project.migrations.addActionListener(event -> NestedTabs.select(tabs, schemaPlan));
		project.testData.addActionListener(event -> NestedTabs.select(tabs, testData));
		project.design.addActionListener(event -> designer.openProject(session.level()));
		final var start = ProjectStartPanel.install(tabs, project, Map.ofEntries(
				Map.entry(ProjectStartPanel.Destination.DATA, directTransfer),
				Map.entry(ProjectStartPanel.Destination.LEGACY_DATA, dataPlan),
				Map.entry(ProjectStartPanel.Destination.FILE, fileTransfer),
				Map.entry(ProjectStartPanel.Destination.MDB, mdbTransfer),
				Map.entry(ProjectStartPanel.Destination.COMPARE, comparison),
				Map.entry(ProjectStartPanel.Destination.REPORTS, reports),
				Map.entry(ProjectStartPanel.Destination.SCHEMA_PLAN, schemaPlan),
				Map.entry(ProjectStartPanel.Destination.TEST_DATA, testData),
				Map.entry(ProjectStartPanel.Destination.SQL_EDITOR, sqlEditor),
				Map.entry(ProjectStartPanel.Destination.JOB_EDITOR, jobEditor),
				Map.entry(ProjectStartPanel.Destination.DRIVERS, drivers)));
		frame.setContentPane(tabs);
		// The designer and Gradle change the files while this window is in the
		// background.
		tabs.addChangeListener(event -> {
			if (tabs.getSelectedComponent() == start)
				project.refresh();
		});
		frame.addWindowFocusListener(new WindowAdapter() {
			@Override
			public void windowGainedFocus(final WindowEvent event) {
				if (tabs.getSelectedComponent() == start)
					project.refresh();
			}
		});
		start.designer.addActionListener(event -> designer.open());
		steps.add("Design", "Change the ER diagram of the project, or one Schema XML file, in its own window.",
				() -> session.project() == null ? "No project" : session.project().name(), "Open Schema designer", () -> {
					if (session.project() == null)
						designer.open();
					else
						designer.openProject(session.level());
				});
		steps.add("Compare", "Generate the SQL between the baseline and the design.", comparison::comparisonState,
				"Open comparison", () -> NestedTabs.select(tabs, comparison));
		steps.add("Check risk", "Runs after each comparison. Findings inform; they block nothing.",
				() -> comparison.risk().text(), "Show risk", () -> {
					NestedTabs.select(tabs, comparison);
					comparison.showRiskTab();
				});
		steps.add("Save SQL", "Save the next version with its down SQL, and edit it before it is applied.",
				() -> comparison.savedSql() == null ? "Not saved" : comparison.savedSql().getFileName().toString(),
				"Open comparison", () -> NestedTabs.select(tabs, comparison));
		steps.add("Plan and apply", "Check the drift, review the pending versions and apply them.",
				() -> "Drift: " + schemaPlan.drift().text() + ". Plan: " + schemaPlan.planState(), "Open migration plan",
				() -> NestedTabs.select(tabs, schemaPlan));
		steps.add("Update baseline", "Make the changed database the start of the next change.",
				() -> session.project() == null ? "Needs a project" : " ", "Open migration plan",
				() -> NestedTabs.select(tabs, schemaPlan));
		steps.addComponentListener(new java.awt.event.ComponentAdapter() {
			@Override
			public void componentShown(final java.awt.event.ComponentEvent event) {
				steps.refresh();
			}
		});
		session.addListener(change -> steps.refresh());
		testData.historyTables = () -> {
			final String name = schemaPlan.historyTable.getText().trim();
			final String history = name.isEmpty() ? "changelog" : name.substring(name.lastIndexOf('.') + 1);
			return java.util.Set.of(history, history + "_repeatable");
		};
		schemaPlan.riskText = comparison::riskForApply;
		schemaPlan.baselineReceiver = file -> {
			comparison.filesChanged();
			designer.baselineChanged();
		};
		final var close = new ApplicationClose(activity,
				() -> JOptionPane.showMessageDialog(frame,
						"An operation is running. Wait for its result before closing.", "Operation running",
						JOptionPane.INFORMATION_MESSAGE),
				List.of(sqlEditor::canDiscardChanges, jobEditor::canDiscardChanges, designer::canDiscardChanges));
		close.installQuitHandler();
		frame.setDefaultCloseOperation(JFrame.DO_NOTHING_ON_CLOSE);
		frame.addWindowListener(new WindowAdapter() {
			@Override
			public void windowClosing(final WindowEvent event) {
				if (!close.request())
					return;
				frame.dispose();
				System.exit(0);
			}
		});
		frame.setSize(1200, 840);
		frame.setLocationRelativeTo(null);
		frame.setVisible(true);
		final boolean folder = argument != null && Files.isDirectory(argument);
		final var containing = argument == null || folder ? null : SqlappProject.containing(argument);
		// Before the drivers, because a project is not opened while they are loaded.
		if (folder)
			workspace.open(argument);
		else if (containing != null)
			workspace.open(containing.folder());
		// Drivers downloaded earlier are loaded again; this reads only local files.
		drivers.loadInstalled();
		if (argument != null && !folder)
			designer.open(argument);
	}

	/**
	 * Runs an action that accepts or rejects a value, then shows its tab when
	 * accepted.
	 */
	private static <T> Predicate<T> select(final JTabbedPane tabs, final Component tab, final Predicate<T> action) {
		return value -> {
			if (!action.test(value))
				return false;
			NestedTabs.select(tabs, tab);
			return true;
		};
	}
}
