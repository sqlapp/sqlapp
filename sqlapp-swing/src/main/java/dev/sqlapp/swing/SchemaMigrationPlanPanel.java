/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.swing;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.concurrent.ExecutionException;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JPasswordField;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTextField;
import javax.swing.JToggleButton;
import javax.swing.JTextArea;
import javax.swing.SwingWorker;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;

/**
 * Builds plans and applies only the explicitly reviewed connected plan.
 */
final class SchemaMigrationPlanPanel extends JPanel {
	private static final long serialVersionUID = 1L;
	final JTextField jdbcUrl = new JTextField(40);
	final JTextField username = new JTextField();
	final JPasswordField password = new JPasswordField();
	final JTextField upDirectory = new JTextField();
	final JTextField downDirectory = new JTextField();
	final JTextField setupDirectory = new JTextField();
	final JTextField finalizeDirectory = new JTextField();
	final JTextField targetVersion = new JTextField();
	final JTextField historyTable = new JTextField("changelog");
	final JTextField driverClass = new JTextField();
	final ConnectionProfilePanel profile = new ConnectionProfilePanel(jdbcUrl, username, driverClass, password);
	/** Named connections shared with the other screens. */
	final SavedConnectionChooser saved;
	final JCheckBox checksumValidation = new JCheckBox("Record / validate checksums", true);
	final JCheckBox rejectOutOfOrder = new JCheckBox("Reject out-of-order migrations", true);
	final JCheckBox rejectNonTransactional = new JCheckBox("Reject non-transactional SQL", true);
	final JCheckBox requireDown = new JCheckBox("Require rollback SQL");
	final JCheckBox repeatables = new JCheckBox("Enable R__ repeatable migrations");
	final JCheckBox recursive = new JCheckBox("Search SQL directories recursively");
	final JButton build = new JButton("Review plan");
	final JToggleButton focusReview = new JToggleButton("Show results only");
	private final ReviewFocusControl reviewFocus;
	final JButton buildUrl = new JButton("Build URL…");
	final JButton test = new JButton("Test connection");
	final JButton save = new JButton("Save plan JSON…");
	final JButton apply = new JButton("Execute reviewed plan…");
	final JButton saveExecution = new JButton("Save last result JSON…");
	final ReportReviewView view = new ReportReviewView();
	final JLabel status = new JLabel("Connect to read migration history. Migration SQL is not executed.");
	final EditorStatusPanel statusPanel = new EditorStatusPanel(status);
	final SavedReportButton savedReport = new SavedReportButton(this::isBusy);
	private final EditorFileChooser directoryDialogs = new EditorFileChooser();
	private final EditorFileChooser outputDialogs = new EditorFileChooser();
	private final JPanel form = new JPanel(new BorderLayout(4, 4));
	private final JToggleButton advancedToggle = new JToggleButton("Advanced options");
	private final Planner planner;
	private final Saver saver;
	private final Executor executor;
	private final ExecutionSaver executionSaver;
	private final java.util.function.BiFunction<PlanningJdbc.Spec, char[], String> connectionTester;

	final JButton checkDrift = new JButton("Check drift");
	final JButton driftDetails = new JButton("Drift details\u2026");
	final JButton updateBaseline = new JButton("Update baseline\u2026");
	final JButton gradle = new JButton("Gradle settings\u2026");
	final JLabel driftStatus = new JLabel();
	/** Schema XML of the open project; null without one. */
	private java.util.function.Supplier<BaselineUpdateService.ProjectFiles> projectFiles = () -> null;
	/** What is known about the risk of the pending SQL. */
	java.util.function.Supplier<String> riskText = () -> "DDL risk: not checked, so the risk is unknown.";
	/** Receives the baseline file after it was replaced. */
	java.util.function.Consumer<Path> baselineReceiver = file -> {
	};
	/** Asks for a password that was cleared; null to cancel. */
	java.util.function.Supplier<char[]> passwordPrompt = this::askPassword;
	java.util.function.Predicate<BaselineUpdateService.Review> baselineConfirmation = this::confirmBaseline;
	private SchemaCheck drift = SchemaCheck.NOT_CHECKED;
	private Path driftBaseline;
	private String driftFingerprint;
	private boolean passwordCleared;
	private long connectionRevision;
	private SchemaMigrationPlanningService.Result result;
	private SchemaMigrationPlanningService.Request reviewedRequest;
	private PlanningJdbc.Spec reviewedConnection;
	private SchemaMigrationExecutionService.Outcome execution;
	private boolean executing;
	private boolean busy;
	private long revision;

	@FunctionalInterface
	interface Planner {
		SchemaMigrationPlanningService.Result plan(SchemaMigrationPlanningService.Request request, String jdbcUrl,
				String username, char[] password, String driverClass);

		/**
		 * Plans with a connection that may carry a settings file for its other driver
		 * settings; the default ignores that file.
		 */
		default SchemaMigrationPlanningService.Result plan(SchemaMigrationPlanningService.Request request,
				PlanningJdbc.Spec connection, char[] password) {
			return plan(request, connection.jdbcUrl(), connection.username(), password, connection.driverClass());
		}
	}

	@FunctionalInterface
	interface Saver {
		void save(SchemaMigrationPlanningService.Result result, Path destination) throws Exception;
	}

	@FunctionalInterface
	interface Executor {
		SchemaMigrationExecutionService.Outcome execute(SchemaMigrationPlanningService.Request request,
				PlanningJdbc.Spec connection, SchemaMigrationPlanningService.Result reviewed, char[] password);
	}

	@FunctionalInterface
	interface ExecutionSaver {
		void save(SchemaMigrationExecutionService.Outcome outcome, Path destination) throws Exception;
	}

	SchemaMigrationPlanPanel() {
		this(defaultPlanner(new SchemaMigrationPlanningService()), new SchemaMigrationPlanningService()::save);
	}

	private static Planner defaultPlanner(final SchemaMigrationPlanningService service) {
		return new Planner() {
			@Override
			public SchemaMigrationPlanningService.Result plan(final SchemaMigrationPlanningService.Request request,
					final String jdbcUrl, final String username, final char[] password, final String driverClass) {
				return service.plan(request, jdbcUrl, username, password, driverClass);
			}

			@Override
			public SchemaMigrationPlanningService.Result plan(final SchemaMigrationPlanningService.Request request,
					final PlanningJdbc.Spec connection, final char[] password) {
				return service.plan(request, connection, password);
			}
		};
	}

	SchemaMigrationPlanPanel(final Planner planner, final Saver saver) {
		this(planner, saver, new SchemaMigrationExecutionService()::execute,
				new SchemaMigrationExecutionService()::save);
	}

	SchemaMigrationPlanPanel(final Planner planner, final Saver saver, final Executor executor,
			final ExecutionSaver executionSaver) {
		this(planner, saver, executor, executionSaver, new JdbcConnectionTestService()::test);
	}

	SchemaMigrationPlanPanel(final Planner planner, final Saver saver,
			final java.util.function.BiFunction<PlanningJdbc.Spec, char[], String> tester) {
		this(planner, saver, new SchemaMigrationExecutionService()::execute,
				new SchemaMigrationExecutionService()::save, tester);
	}

	private SchemaMigrationPlanPanel(final Planner planner, final Saver saver, final Executor executor,
			final ExecutionSaver executionSaver,
			final java.util.function.BiFunction<PlanningJdbc.Spec, char[], String> tester) {
		super(new BorderLayout(8, 8));
		connectionTester = java.util.Objects.requireNonNull(tester);
		this.planner = java.util.Objects.requireNonNull(planner, "planner");
		this.saver = java.util.Objects.requireNonNull(saver, "saver");
		this.executor = java.util.Objects.requireNonNull(executor, "executor");
		this.executionSaver = java.util.Objects.requireNonNull(executionSaver, "executionSaver");
		setBorder(BorderFactory.createEmptyBorder(12, 12, 12, 12));
		final var common = new JPanel(new GridBagLayout());
		saved = new SavedConnectionChooser(ConnectionCatalog.SESSION, profile, jdbcUrl, username, driverClass);
		row(common, 0, "Saved connection", saved);
		row(common, 1, "JDBC URL", jdbcUrl);
		row(common, 2, "Username", username);
		row(common, 3, "Password", password);
		row(common, 4, "Connection profile", profile);
		final var connectionActions = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
		connectionActions.add(buildUrl);
		connectionActions.add(test);
		row(common, 5, "Connection", connectionActions);
		row(common, 6, "Up SQL directory", directoryField(upDirectory));
		form.add(common, BorderLayout.NORTH);
		final var advanced = new JPanel(new GridBagLayout());
		row(advanced, 0, "Down SQL directory", directoryField(downDirectory));
		row(advanced, 1, "Setup SQL directory", directoryField(setupDirectory));
		row(advanced, 2, "Finalize SQL directory", directoryField(finalizeDirectory));
		row(advanced, 3, "Target version (optional)", targetVersion);
		row(advanced, 4, "History table", historyTable);
		row(advanced, 5, "Driver class (optional)", driverClass);
		final var policies = new JPanel(new java.awt.GridLayout(3, 2));
		for (final var policy : new JCheckBox[] { checksumValidation, rejectOutOfOrder, rejectNonTransactional,
				requireDown, repeatables, recursive }) {
			policies.add(policy);
			policy.addActionListener(event -> clear());
		}
		row(advanced, 6, "Policies", policies);
		advanced.setVisible(false);
		form.add(advanced, BorderLayout.CENTER);
		final var actions = new JPanel(new FlowLayout(FlowLayout.LEFT));
		actions.add(advancedToggle);
		actions.add(focusReview);
		actions.add(build);
		actions.add(save);
		actions.add(apply);
		actions.add(saveExecution);
		final var input = new JPanel(new BorderLayout());
		final var inputViewport = new JScrollPane(form);
		input.add(inputViewport, BorderLayout.CENTER);
		input.add(actions, BorderLayout.SOUTH);
		input.setPreferredSize(new Dimension(900, 240));
		final var split = new JSplitPane(JSplitPane.VERTICAL_SPLIT, input, view);
		split.setResizeWeight(0.25);
		split.setDividerLocation(240);
		reviewFocus = new ReviewFocusControl(split, inputViewport, actions, focusReview, advancedToggle);
		add(split, BorderLayout.CENTER);
		final var footer = new JPanel(new BorderLayout(8, 0));
		footer.add(statusPanel, BorderLayout.CENTER);
		footer.add(savedReport, BorderLayout.EAST);
		final var checks = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
		checks.add(driftStatus);
		checks.add(checkDrift);
		checks.add(driftDetails);
		checks.add(updateBaseline);
		checks.add(gradle);
		footer.add(checks, BorderLayout.NORTH);
		add(footer, BorderLayout.SOUTH);
		checkDrift.setToolTipText("Compares the metadata of the database with the baseline. Nothing is changed.");
		updateBaseline.setToolTipText(
				"Exports the database to latest and, after a review, makes it the baseline of the project.");
		checkDrift.addActionListener(event -> checkDrift());
		driftDetails.addActionListener(event -> JOptionPane.showMessageDialog(this,
				new JScrollPane(EditorStatusPanel.messageArea(drift.details())), "Schema drift",
				JOptionPane.INFORMATION_MESSAGE));
		updateBaseline.addActionListener(event -> updateBaseline());
		gradle.addActionListener(event -> showGradle());
		DisabledReason.install(updateBaseline, () -> busy ? "Wait for the current operation to finish."
				: "Open a project with a design or a baseline first.");
		showDrift(SchemaCheck.NOT_CHECKED);
		updateBaseline.setEnabled(false);
		advancedToggle.addActionListener(event -> {
			advanced.setVisible(advancedToggle.isSelected());
			input.revalidate();
			split.setDividerLocation(advancedToggle.isSelected() ? 470 : 240);
		});
		final DocumentListener changed = new DocumentListener() {
			public void insertUpdate(final DocumentEvent event) {
				clear();
			}

			public void removeUpdate(final DocumentEvent event) {
				clear();
			}

			public void changedUpdate(final DocumentEvent event) {
				clear();
			}
		};
		for (final var field : new JTextField[] { jdbcUrl, username, password, upDirectory, downDirectory,
				setupDirectory, finalizeDirectory, targetVersion, historyTable, driverClass }) {
			field.getDocument().addDocumentListener(changed);
		}
		final DocumentListener otherDatabase = new DocumentListener() {
			public void insertUpdate(final DocumentEvent event) {
				forgetDrift();
			}

			public void removeUpdate(final DocumentEvent event) {
				forgetDrift();
			}

			public void changedUpdate(final DocumentEvent event) {
				forgetDrift();
			}
		};
		for (final var field : new JTextField[] { jdbcUrl, username, driverClass, historyTable })
			field.getDocument().addDocumentListener(otherDatabase);
		build.addActionListener(event -> build());
		buildUrl.addActionListener(
				event -> buildConnectionUrl(url -> JdbcUrlBuilderPanel.showDialog(this, url, "Schema migration")));
		test.addActionListener(event -> testConnection());
		save.addActionListener(event -> chooseSave());
		apply.addActionListener(event -> confirmApply());
		saveExecution.addActionListener(event -> chooseExecutionSave());
		save.setEnabled(false);
		apply.setEnabled(false);
		saveExecution.setEnabled(false);
		DisabledReason.install(save,
				() -> busy ? "Wait for the current operation to finish." : "Choose Review plan first.");
	}

	private void row(final JPanel panel, final int row, final String label, final Component field) {
		final var constraints = new GridBagConstraints();
		constraints.gridy = row;
		constraints.insets = new Insets(3, 3, 3, 3);
		constraints.anchor = GridBagConstraints.WEST;
		final var caption = new JLabel(label);
		caption.setLabelFor(field);
		panel.add(caption, constraints);
		constraints.gridx = 1;
		constraints.weightx = 1;
		constraints.fill = GridBagConstraints.HORIZONTAL;
		panel.add(field, constraints);
	}

	private JPanel directoryField(final JTextField field) {
		FileDropHandler.path(field, true, java.util.List.of(), () -> !isBusy(),
				FileDropHandler.errors(status, statusPanel));
		final var panel = new JPanel(new BorderLayout(6, 0));
		final var browse = new JButton("Browse…");
		panel.add(field, BorderLayout.CENTER);
		panel.add(browse, BorderLayout.EAST);
		browse.addActionListener(event -> {
			final var chooser = directoryChooser(field.getText());
			if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
				field.setText(chooser.getSelectedFile().getAbsolutePath());
			}
		});
		return panel;
	}

	void setProjectFiles(final java.util.function.Supplier<BaselineUpdateService.ProjectFiles> files) {
		projectFiles = java.util.Objects.requireNonNull(files);
		projectChanged();
	}

	/** Another project or Schema has another baseline. */
	void projectChanged() {
		forgetDrift();
		updateBaseline.setEnabled(!busy && hasSchema(projectFiles.get()));
	}

	private static boolean hasSchema(final BaselineUpdateService.ProjectFiles files) {
		return files != null && (Files.isRegularFile(files.design()) || Files.isRegularFile(files.baseline()));
	}

	private void forgetDrift() {
		connectionRevision++;
		passwordCleared = false;
		showDrift(SchemaCheck.NOT_CHECKED);
	}

	private void showDrift(final SchemaCheck check) {
		drift = check;
		driftStatus.setText("Drift from the baseline: " + check.text());
		driftDetails.setEnabled(check.state() != SchemaCheck.State.NOT_CHECKED);
		checkDrift.setText(check.state() == SchemaCheck.State.FAILED ? "Retry drift check" : "Check drift");
	}

	/** @return the last check, unless its baseline was replaced since */
	SchemaCheck drift() {
		if (drift.state() != SchemaCheck.State.NOT_CHECKED) {
			try {
				if (!Files.isRegularFile(driftBaseline)
						|| !SchemaXmlInput.fingerprint(Files.readAllBytes(driftBaseline)).equals(driftFingerprint))
					showDrift(SchemaCheck.NOT_CHECKED);
			} catch (final java.io.IOException e) {
				showDrift(SchemaCheck.NOT_CHECKED);
			}
		}
		return drift;
	}

	/** @return the connection of the form, or null after telling what is missing */
	private PlanningJdbc.Spec connection() {
		try {
			return new PlanningJdbc.Spec(jdbcUrl.getText().trim(), username.getText().trim(),
					driverClass.getText().trim(), profile.settingsFile());
		} catch (final IllegalArgumentException failure) {
			status.setText("Select a connection or enter a JDBC URL starting with jdbc: first.");
			jdbcUrl.requestFocusInWindow();
			return null;
		}
	}

	/** Planning clears the password field, and typing it again would discard the plan. */
	private char[] secret() {
		final char[] secret = password.getPassword();
		return secret.length > 0 || !passwordCleared ? secret : passwordPrompt.get();
	}

	private char[] askPassword() {
		final var field = new JPasswordField(24);
		final var panel = new JPanel(new BorderLayout(8, 0));
		panel.add(new JLabel("Password for " + username.getText().trim()), BorderLayout.WEST);
		panel.add(field, BorderLayout.CENTER);
		final int choice = JOptionPane.showConfirmDialog(this, panel, "Connect", JOptionPane.OK_CANCEL_OPTION,
				JOptionPane.PLAIN_MESSAGE);
		final char[] secret = field.getPassword();
		field.setText("");
		if (choice == JOptionPane.OK_OPTION)
			return secret;
		Arrays.fill(secret, '\0');
		return null;
	}

	/** Compares the database with the baseline. The result informs and blocks nothing. */
	void checkDrift() {
		if (busy || blockedByProfile())
			return;
		final var files = projectFiles.get();
		Path chosen = files == null ? null : files.baseline();
		if (files == null) {
			final var chooser = outputDialogs.forFile(
					new javax.swing.filechooser.FileNameExtensionFilter("Baseline Schema XML", "xml"), "");
			if (chooser.showOpenDialog(this) != JFileChooser.APPROVE_OPTION)
				return;
			chosen = chooser.getSelectedFile().toPath();
		}
		final Path baseline = chosen;
		final var connection = connection();
		if (connection == null)
			return;
		final char[] secret = secret();
		if (secret == null)
			return;
		final String history = historyTable.getText();
		final long requested = connectionRevision;
		busy(true);
		showDrift(SchemaCheck.NOT_CHECKED);
		status.setText("Comparing the database with " + baseline + ". Only metadata is read.");
		new SwingWorker<SchemaCheck, Void>() {
			private String fingerprint;

			@Override
			protected SchemaCheck doInBackground() throws Exception {
				try {
					if (!Files.isRegularFile(baseline))
						return SchemaCheck.failed("There is no baseline " + baseline);
					fingerprint = SchemaXmlInput.fingerprint(Files.readAllBytes(baseline));
					return new SchemaCheckService().drift(baseline, connection, secret, history);
				} finally {
					Arrays.fill(secret, '\0');
				}
			}

			@Override
			protected void done() {
				SchemaCheck check;
				try {
					check = get();
				} catch (final InterruptedException exception) {
					Thread.currentThread().interrupt();
					check = SchemaCheck.failed(EditorStatusPanel.failureDetails(exception));
				} catch (final ExecutionException exception) {
					check = SchemaCheck.failed(EditorStatusPanel.failureDetails(exception.getCause()));
				} finally {
					busy(false);
				}
				if (requested != connectionRevision) {
					status.setText("The connection or the project changed. Check the drift again.");
					return;
				}
				driftBaseline = baseline;
				driftFingerprint = fingerprint;
				showDrift(check);
				status.setText("Drift from " + baseline.getFileName() + ": " + check.text() + ".");
				statusPanel.setDetails(status.getText() + "\n\n" + check.details());
			}
		}.execute();
	}

	/** Exports the database and replaces the baseline after a confirmation. */
	void updateBaseline() {
		if (busy || blockedByProfile())
			return;
		final var files = projectFiles.get();
		final var connection = files == null ? null : connection();
		if (connection == null)
			return;
		final char[] secret = secret();
		if (secret == null)
			return;
		final String history = historyTable.getText();
		final long requested = connectionRevision;
		final var service = new BaselineUpdateService();
		busy(true);
		status.setText("Exporting the metadata of the database to " + files.latest());
		new SwingWorker<BaselineUpdateService.Review, Void>() {
			@Override
			protected BaselineUpdateService.Review doInBackground() throws Exception {
				return service.export(files, connection, secret, history);
			}

			@Override
			protected void done() {
				try {
					final var review = get();
					if (requested != connectionRevision) {
						status.setText("The connection or the project changed. The baseline was not replaced.");
						return;
					}
					if (!baselineConfirmation.test(review)) {
						status.setText("The baseline was not replaced. The export is in " + files.latest());
						return;
					}
					service.replaceBaseline(review);
					showDrift(SchemaCheck.NOT_CHECKED);
					status.setText("Replaced the baseline " + files.baseline() + ". The next change starts from it.");
					baselineReceiver.accept(files.baseline());
				} catch (final InterruptedException exception) {
					Thread.currentThread().interrupt();
					baselineFailed(exception);
				} catch (final ExecutionException exception) {
					baselineFailed(exception.getCause());
				} catch (final java.io.IOException exception) {
					baselineFailed(exception);
				} finally {
					busy(false);
				}
			}
		}.execute();
	}

	private void baselineFailed(final Throwable failure) {
		status.setText("The baseline was not replaced: " + failure.getMessage());
		statusPanel.setDetails(status.getText() + "\n\n" + EditorStatusPanel.failureDetails(failure));
	}

	private boolean confirmBaseline(final BaselineUpdateService.Review review) {
		final var panel = new JPanel(new BorderLayout(8, 8));
		panel.add(new JLabel("<html>Replace " + review.files().baseline().getFileName()
				+ " in the baseline folder with the present state of<br>" + jdbcUrl.getText().replace("<", "&lt;")
				+ "?<br><br>" + review.summary() + "</html>"), BorderLayout.NORTH);
		panel.add(new JScrollPane(EditorStatusPanel.messageArea(review.text())), BorderLayout.CENTER);
		final String[] options = { "Replace baseline", "Cancel" };
		return JOptionPane.showOptionDialog(this, panel, "Update baseline", JOptionPane.DEFAULT_OPTION,
				JOptionPane.QUESTION_MESSAGE, null, options, options[1]) == 0;
	}

	private void showGradle() {
		final var files = projectFiles.get();
		final var code = new ReadOnlyCodePanel(CodeEditors
				.create(org.fife.ui.rsyntaxtextarea.SyntaxConstants.SYNTAX_STYLE_GROOVY, false));
		code.showText(gradleText(files));
		code.setPreferredSize(new Dimension(860, 520));
		JOptionPane.showMessageDialog(this, code, "Gradle settings", JOptionPane.PLAIN_MESSAGE);
	}

	String gradleText(final BaselineUpdateService.ProjectFiles files) {
		return MigrationGradleGuide.migration(files == null ? null : files.folder(), path(upDirectory.getText().trim()),
				path(downDirectory.getText().trim()), historyTable.getText().trim(), profile.settingsFile(),
				files == null ? null : files.baseline());
	}

	/** @return the state of a step for the overview */
	String planState() {
		// The last result stays available after another plan was reviewed.
		if (result == null)
			return execution == null ? "No reviewed plan"
					: execution.successful() ? "Applied" : "Execution did not complete normally";
		final var plan = result.artifact().plan();
		final int pending = plan.pending().size() + plan.pendingRepeatables().size();
		return pending + " pending" + (plan.hasBlockers() ? ", with blockers" : "");
	}

	/** Forgets the connection, because another project or connection is used. */
	void clearConnection() {
		for (final var field : new JTextField[] { jdbcUrl, username, password, driverClass })
			if (field.getDocument().getLength() > 0)
				field.setText("");
	}

	boolean selectUpDirectory(final Path directory) {
		if (executing || !upDirectory.isEnabled())
			return false;
		reviewFocus.showInputs();
		upDirectory.setText(
				java.util.Objects.requireNonNull(directory, "directory").toAbsolutePath().normalize().toString());
		clear();
		status.setText(
				"Selected saved SQL directory. Review all SQL files and existing options, then connect and build a new plan.");
		return true;
	}

	JFileChooser directoryChooser(final String currentPath) {
		return directoryDialogs
				.forDirectory(currentPath == null || currentPath.isBlank() ? upDirectory.getText() : currentPath);
	}

	JFileChooser outputChooser(final String filename) {
		return outputDialogs.forOutputDirectory(
				new javax.swing.filechooser.FileNameExtensionFilter("Migration report JSON", "json"), filename,
				upDirectory.getText());
	}

	private void clear() {
		revision++;
		result = null;
		reviewedRequest = null;
		reviewedConnection = null;
		if (execution == null) {
			view.clear();
		}
		save.setEnabled(false);
		apply.setEnabled(false);
		status.setText("Inputs changed. Connect and build a new plan to review current migration history.");
	}

	private void busy(final boolean busy) {
		this.busy = busy;
		savedReport.refresh();
		ComponentEnablement.setTreeEnabled(form, !busy);
		reviewFocus.setBusy(busy);
		build.setEnabled(!busy);
		checkDrift.setEnabled(!busy);
		updateBaseline.setEnabled(!busy && hasSchema(projectFiles.get()));
		save.setEnabled(!busy && result != null);
		final String restriction = SchemaMigrationExecutionService.restriction(reviewedRequest, result);
		apply.setEnabled(!busy && restriction == null);
		apply.setToolTipText(restriction);
		saveExecution.setEnabled(!busy && execution != null && execution.report() != null);
	}

	void buildConnectionUrl(final java.util.function.Function<String, String> dialog) {
		if (isBusy())
			return;
		final long requested = revision;
		busy(true);
		try {
			final String url = dialog.apply(jdbcUrl.getText());
			if (requested != revision)
				status.setText("Connection inputs changed. Open Build URL again.");
			else if (url == null)
				status.setText("URL builder cancelled. Existing connection retained.");
			else {
				new PlanningJdbc.Spec(url, "", "");
				jdbcUrl.setText(url);
				status.setText(
						"JDBC URL updated. Enter credentials and use Test connection; no connection was opened.");
			}
		} catch (RuntimeException failure) {
			status.setText("Unable to build the JDBC URL. Existing connection retained.");
			statusPanel.setDetails(status.getText() + "\n" + EditorStatusPanel.failureDetails(failure));
		} finally {
			busy(false);
		}
	}

	void testConnection() {
		if (isBusy())
			return;
		final PlanningJdbc.Spec connection;
		try {
			connection = new PlanningJdbc.Spec(jdbcUrl.getText().trim(), username.getText().trim(),
					driverClass.getText().trim(), profile.settingsFile());
		} catch (IllegalArgumentException failure) {
			status.setText("Enter a JDBC URL starting with jdbc: before testing.");
			jdbcUrl.requestFocusInWindow();
			return;
		}
		final char[] secret = password.getPassword();
		final long requested = revision;
		busy(true);
		status.setText("Testing connection. No migration history or table rows are read or written.");
		new SwingWorker<String, Void>() {
			@Override
			protected String doInBackground() {
				try {
					return connectionTester.apply(connection, secret);
				} finally {
					Arrays.fill(secret, '\0');
				}
			}

			@Override
			protected void done() {
				try {
					if (requested != revision) {
						status.setText("Connection inputs changed. Test the connection again.");
						return;
					}
					status.setText("Connection succeeded: " + get());
					statusPanel.setDetails(status.getText()
							+ "\nConnection and supported dialect checked. Build a migration plan to inspect history and SQL. This test does not approve execution.");
				} catch (InterruptedException failure) {
					Thread.currentThread().interrupt();
					failed(failure);
				} catch (ExecutionException failure) {
					failed(failure.getCause());
				} finally {
					busy(false);
				}
			}

			private void failed(final Throwable failure) {
				status.setText("Connection failed. Check the URL, credentials and JDBC driver; see Details.");
				statusPanel.setDetails(status.getText() + "\n" + EditorStatusPanel.failureDetails(failure));
			}
		}.execute();
	}

	private void build() {
		if (busy || blockedByProfile())
			return;
		final String url = jdbcUrl.getText().trim();
		final String user = username.getText().trim();
		final String driver = driverClass.getText().trim();
		final Path settings = profile.settingsFile();
		final String up = upDirectory.getText().trim();
		final String down = downDirectory.getText().trim();
		final String setup = setupDirectory.getText().trim();
		final String finish = finalizeDirectory.getText().trim();
		final String target = targetVersion.getText().trim();
		final String history = historyTable.getText().trim();
		final boolean checksums = checksumValidation.isSelected();
		final boolean ordered = rejectOutOfOrder.isSelected();
		final boolean transactional = rejectNonTransactional.isSelected();
		final boolean rollback = requireDown.isSelected();
		final boolean repeated = repeatables.isSelected();
		final boolean recurse = recursive.isSelected();
		final char[] secret = password.getPassword();
		passwordCleared |= secret.length > 0;
		password.setText("");
		clear();
		final long requestedRevision = revision;
		busy(true);
		status.setText("Connecting and reading migration history…");
		new SwingWorker<Prepared, Void>() {
			@Override
			protected Prepared doInBackground() {
				try {
					final var request = new SchemaMigrationPlanningService.Request(path(up), path(down), path(setup),
							path(finish), version(target), history, checksums, ordered, transactional, rollback,
							repeated, recurse);
					final var connection = new PlanningJdbc.Spec(url, user, driver, settings);
					return new Prepared(planner.plan(request, connection, secret), request, connection);
				} finally {
					Arrays.fill(secret, '\0');
				}
			}

			@Override
			protected void done() {
				try {
					if (revision != requestedRevision) {
						return;
					}
					final var prepared = get();
					result = prepared.result();
					reviewedRequest = prepared.request();
					directoryDialogs.rememberDirectory(prepared.request().upDirectory());
					reviewedConnection = prepared.connection();
					view.showReview(result.review());
					status.setText(result.artifact().plan().hasBlockers()
							? "Plan generated with blockers. Review details; migration SQL was not executed."
							: "Plan generated. Review details; migration SQL was not executed.");
				} catch (final InterruptedException exception) {
					Thread.currentThread().interrupt();
					failure(exception);
				} catch (final ExecutionException exception) {
					failure(exception.getCause());
				} finally {
					busy(false);
				}
			}
		}.execute();
	}

	private static Path path(final String value) {
		return value.isEmpty() ? null : Path.of(value);
	}

	private record Prepared(SchemaMigrationPlanningService.Result result,
			SchemaMigrationPlanningService.Request request, PlanningJdbc.Spec connection) {
	}

	private void confirmApply() {
		if (busy || blockedByProfile())
			return;
		if (!apply.isEnabled()) {
			return;
		}
		final var confirmed = result;
		final var executionPassword = new JPasswordField(24);
		final var text = new JTextArea("This applies SQL to the selected database.\n" + "JDBC URL: "
				+ reviewedConnection.jdbcUrl() + "\nUser: " + reviewedConnection.username() + "\nPlan fingerprint: "
				+ result.artifact().planFingerprint() + "\n" + checksText() + "\n\n" + result.review().summary(), 16, 65);
		text.setEditable(false);
		text.setLineWrap(true);
		text.setWrapStyleWord(true);
		final var confirmation = new JPanel(new BorderLayout(8, 8));
		confirmation.add(new JScrollPane(text), BorderLayout.CENTER);
		final var credentials = new JPanel(new BorderLayout(8, 0));
		credentials.add(new JLabel("Re-enter password"), BorderLayout.WEST);
		credentials.add(executionPassword, BorderLayout.CENTER);
		confirmation.add(credentials, BorderLayout.SOUTH);
		final String[] options = { "Apply", "Cancel" };
		final int choice = JOptionPane.showOptionDialog(this, confirmation, "Apply reviewed Schema migration",
				JOptionPane.DEFAULT_OPTION, JOptionPane.WARNING_MESSAGE, null, options, options[1]);
		final char[] secret = executionPassword.getPassword();
		executionPassword.setText("");
		if (choice == 0 && result == confirmed) {
			applyReviewed(secret);
		} else {
			Arrays.fill(secret, '\0');
			if (choice == 0) {
				status.setText("Plan changed during confirmation. Review the current plan before applying.");
			}
		}
	}

	/** Names a state that is not known, because the checks are only offered. */
	String checksText() {
		final var check = drift();
		return "Drift from the baseline: " + check.text() + "." + (check.known() ? "" : " The drift is unknown.") + "\n"
				+ riskText.get();
	}

	void applyReviewed(final char[] secret) {
		if (!apply.isEnabled() || busy || blockedByProfile()) {
			Arrays.fill(secret, '\0');
			return;
		}
		final var snapshot = result;
		final var request = reviewedRequest;
		final var connection = reviewedConnection;
		result = null;
		reviewedRequest = null;
		reviewedConnection = null;
		execution = null;
		executing = true;
		view.clear();
		busy(true);
		status.setText("Rechecking and applying reviewed plan… Do not close the application.");
		new SwingWorker<SchemaMigrationExecutionService.Outcome, Void>() {
			@Override
			protected SchemaMigrationExecutionService.Outcome doInBackground() {
				try {
					return executor.execute(request, connection, snapshot, secret);
				} finally {
					Arrays.fill(secret, '\0');
				}
			}

			@Override
			protected void done() {
				try {
					// Execution evidence must remain visible even if inputs were changed
					// programmatically.
					execution = get();
					view.showReview(execution.review());
					status.setText(execution.successful()
							? "Execution completed. Save the result; build a new plan before applying again."
							: "Execution did not complete normally. Review the result and actual database before retrying.");
					statusPanel.setDetails(status.getText() + "\n\n" + view.summary.getText());
				} catch (final InterruptedException exception) {
					Thread.currentThread().interrupt();
					failure(exception);
				} catch (final ExecutionException exception) {
					failure(exception.getCause());
				} finally {
					executing = false;
					// The database is not the one that was checked any more.
					showDrift(SchemaCheck.NOT_CHECKED);
					busy(false);
				}
			}
		}.execute();
	}

	boolean isExecuting() {
		return executing;
	}

	boolean isBusy() {
		return busy || executing || profile.isBusy();
	}

	boolean selectDriverClass(final String name) {
		if (isBusy())
			return false;
		reviewFocus.showInputs();
		driverClass.setText(java.util.Objects.requireNonNull(name));
		if (!advancedToggle.isSelected())
			advancedToggle.doClick(0);
		return true;
	}

	private boolean blockedByProfile() {
		if (!profile.isBusy())
			return false;
		status.setText("Wait for the connection profile operation to finish, then try again.");
		return true;
	}

	private void chooseExecutionSave() {
		final var chooser = outputChooser("migration-execution.json");
		if (chooser.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) {
			return;
		}
		final Path destination = chooser.getSelectedFile().toPath();
		if (Files.exists(destination) && JOptionPane.showConfirmDialog(this, "Replace " + destination + "?",
				"Replace execution result", JOptionPane.YES_NO_OPTION) != JOptionPane.YES_OPTION) {
			return;
		}
		saveExecutionTo(destination);
	}

	void saveExecutionTo(final Path destination) {
		final var snapshot = execution;
		if (snapshot == null || snapshot.report() == null || busy || blockedByProfile()) {
			return;
		}
		busy(true);
		new SwingWorker<Void, Void>() {
			@Override
			protected Void doInBackground() throws Exception {
				executionSaver.save(snapshot, destination);
				return null;
			}

			@Override
			protected void done() {
				try {
					get();
					status.setText("Saved execution result: " + destination);
					savedReport.saved(destination, ReportReviewService.Type.SCHEMA_EXECUTION);
					outputDialogs.remember(destination);
				} catch (final InterruptedException exception) {
					Thread.currentThread().interrupt();
					failure(exception);
				} catch (final ExecutionException exception) {
					failure(exception.getCause());
				} finally {
					busy(false);
				}
			}
		}.execute();
	}

	private static Long version(final String value) {
		if (value.isEmpty()) {
			return null;
		}
		try {
			return Long.valueOf(value);
		} catch (final NumberFormatException exception) {
			throw new IllegalArgumentException("Target version must be a non-negative integer.");
		}
	}

	private void chooseSave() {
		final var chooser = outputChooser("migration-plan.json");
		if (chooser.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) {
			return;
		}
		final var destination = chooser.getSelectedFile().toPath();
		if (Files.exists(destination) && JOptionPane.showConfirmDialog(this, "Replace " + destination + "?",
				"Replace migration plan", JOptionPane.YES_NO_OPTION) != JOptionPane.YES_OPTION) {
			return;
		}
		saveTo(destination);
	}

	void saveTo(final Path destination) {
		final var snapshot = result;
		if (snapshot == null || busy || blockedByProfile()) {
			return;
		}
		busy(true);
		status.setText("Saving reviewed plan…");
		new SwingWorker<Void, Void>() {
			@Override
			protected Void doInBackground() throws Exception {
				saver.save(snapshot, destination);
				return null;
			}

			@Override
			protected void done() {
				try {
					get();
					status.setText("Saved plan: " + destination);
					savedReport.saved(destination, ReportReviewService.Type.SCHEMA_PLAN);
					outputDialogs.remember(destination);
				} catch (final InterruptedException exception) {
					Thread.currentThread().interrupt();
					failure(exception);
				} catch (final ExecutionException exception) {
					failure(exception.getCause());
				} finally {
					busy(false);
				}
			}
		}.execute();
	}

	private void failure(final Throwable failure) {
		view.summary.setText("Operation failed.\n" + EditorStatusPanel.failureDetails(failure));
		status.setText("Operation failed. Check the connection, driver and migration settings.");
		statusPanel.setDetails(status.getText() + "\n\n" + view.summary.getText());
	}
}
