/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.swing;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Desktop;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;

import javax.swing.BorderFactory;
import javax.swing.ButtonGroup;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JPasswordField;
import javax.swing.JRadioButton;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTabbedPane;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.JToggleButton;
import javax.swing.SwingWorker;
import javax.swing.Timer;
import javax.swing.filechooser.FileNameExtensionFilter;
import javax.swing.table.DefaultTableModel;

import dev.sqlapp.data.db.command.generator.GeneratorLoadResult;
import dev.sqlapp.data.db.command.generator.GeneratorLoadResult.Entry;
import dev.sqlapp.data.db.command.generator.GeneratorLoadResult.Status;
import dev.sqlapp.data.db.command.generator.GeneratorPreviewReport;
import dev.sqlapp.swing.TestDataService.Load;
import dev.sqlapp.swing.TestDataService.Options;
import dev.sqlapp.swing.TestDataService.Source;
import dev.sqlapp.swing.TestDataService.Template;

/**
 * Creates templates, previews rows and loads them. Rows are inserted only after
 * a confirmation.
 */
final class TestDataPanel extends JPanel {
	private static final long serialVersionUID = 1L;
	final JTextField jdbcUrl = new JTextField(40);
	final JTextField username = new JTextField(14);
	final JPasswordField password = new JPasswordField(14);
	final JTextField driverClass = new JTextField();
	final ConnectionProfilePanel profile = new ConnectionProfilePanel(jdbcUrl, username, driverClass, password);
	final SavedConnectionChooser saved;
	final JButton test = new JButton("Test connection");
	final JTextField schemaFile = new JTextField();
	final JTextField templates = new JTextField();
	final JTextField foreignKeys = new JTextField();
	final JRadioButton fromFile = new JRadioButton("Schema XML, without a connection", true);
	final JRadioButton fromDatabase = new JRadioButton("Database");
	final JCheckBox currentSchema = new JCheckBox("Only the current schema of the connection", true);
	final JTextField newRows = new JTextField("100", 6);
	final JTextField previewRows = new JTextField("10", 6);
	final JTextField batchesPerCommit = new JTextField(8);
	final JTextField randomSeed = new JTextField(8);
	final JTextField dataLocale = new JTextField(8);
	final JButton list = new JButton("List tables");
	final JButton selectAll = new JButton("All");
	final JButton selectNone = new JButton("None");
	final JButton selectNotStarted = new JButton("Not started");
	final JButton create = new JButton("Create templates");
	final JButton replace = new JButton("Replace templates\u2026");
	final JButton openTemplate = new JButton("Open template");
	final JButton preview = new JButton("Preview");
	final JButton load = new JButton("Load rows\u2026");
	final JButton count = new JButton("Count rows");
	final JButton saveResult = new JButton("Save last result\u2026");
	final JButton gradle = new JButton("Gradle settings\u2026");
	final TestDataTableModel model = new TestDataTableModel();
	final JTable table = new JTable(model);
	private JTable values;
	final JTabbedPane results = new JTabbedPane();
	final JComboBox<String> previewTable = new JComboBox<>();
	final DefaultTableModel previewModel = readOnly();
	final DefaultTableModel diagnostics = readOnly("Table", "Column", "Row", "Problem");
	final javax.swing.JTextArea notes = new javax.swing.JTextArea();
	final JLabel status = new JLabel("Choose Schema XML and a template folder, or open a project.");
	final EditorStatusPanel statusPanel = new EditorStatusPanel(status);
	private final JPanel form = new JPanel(new BorderLayout(4, 4));
	private final JToggleButton advancedToggle = new JToggleButton("Advanced options");
	private final EditorFileChooser dialogs = new EditorFileChooser();
	private final transient TestDataService service;
	private transient Supplier<Path> projectFolder = () -> null;
	/** Names of the migration history tables, which must not be filled. */
	transient Supplier<Set<String>> historyTables = () -> Set.of("changelog", "changelog_repeatable");
	transient Predicate<String> loadConfirmation = this::confirmLoad;
	transient Predicate<String> replaceConfirmation = message -> JOptionPane.showConfirmDialog(this, message,
			"Replace templates", JOptionPane.OK_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE) == JOptionPane.OK_OPTION;
	transient Consumer<Path> opener = this::openFile;
	private transient GeneratorPreviewReport report;
	private transient LastLoad lastLoad;
	/** Tables that were filled, completely or not, by database. */
	private final transient Map<String, Set<String>> loaded = new LinkedHashMap<>();
	private boolean busy;
	private String listedFor;

	/** Saved as JSON. The URL has no options, because they can contain secrets. */
	record LastLoad(String database, String username, String startedAt, String failure, List<Entry> tables) {
	}

	TestDataPanel() {
		this(new TestDataService());
	}

	TestDataPanel(final TestDataService service) {
		super(new BorderLayout(8, 8));
		this.service = Objects.requireNonNull(service);
		saved = new SavedConnectionChooser(ConnectionCatalog.SESSION, profile, jdbcUrl, username, driverClass);
		setBorder(BorderFactory.createEmptyBorder(12, 12, 12, 12));
		buildForm();
		buildResults();
		final var actions = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
		for (final var button : List.of(preview, load, count, saveResult, gradle))
			actions.add(button);
		final var footer = new JPanel(new BorderLayout(8, 4));
		footer.add(actions, BorderLayout.NORTH);
		footer.add(statusPanel, BorderLayout.CENTER);
		add(footer, BorderLayout.SOUTH);
		installActions();
		explainDisabled();
		refreshActions();
	}

	private void buildForm() {
		final var common = new JPanel(new GridBagLayout());
		int row = 0;
		row(common, row++, "Saved connection", saved);
		final var url = new JPanel(new BorderLayout(6, 0));
		url.add(jdbcUrl, BorderLayout.CENTER);
		url.add(test, BorderLayout.EAST);
		row(common, row++, "JDBC URL", url);
		final var user = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
		user.add(username);
		final var secret = new JLabel("  Password  ");
		secret.setLabelFor(password);
		user.add(secret);
		user.add(password);
		row(common, row++, "Username", user);
		row(common, row++, "Connection profile", profile);
		row(common, row++, "Schema XML", pathField(schemaFile, false));
		row(common, row++, "Template folder", pathField(templates, true));
		final var source = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
		final var group = new ButtonGroup();
		for (final var choice : List.of(fromFile, fromDatabase)) {
			group.add(choice);
			source.add(choice);
		}
		source.add(new JLabel("   "));
		source.add(advancedToggle);
		row(common, row, "Tables and preview from", source);
		form.add(common, BorderLayout.NORTH);
		final var advanced = new JPanel(new GridBagLayout());
		row(advanced, 0, "Driver class (optional)", driverClass);
		row(advanced, 1, "Logical foreign keys (optional)", pathField(foreignKeys, true));
		row(advanced, 2, "Read from the database", currentSchema);
		final var values = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
		pair(values, previewRows, "rows in a preview");
		pair(values, batchesPerCommit, "batches per commit (empty: each table at its end)");
		row(advanced, 3, "Limits", values);
		final var random = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
		pair(random, randomSeed, "random seed (empty: other values each time)");
		pair(random, dataLocale, "data locale, such as ja-JP");
		row(advanced, 4, "Values", random);
		advanced.setVisible(false);
		form.add(advanced, BorderLayout.CENTER);
		advancedToggle.addActionListener(event -> {
			advanced.setVisible(advancedToggle.isSelected());
			revalidate();
		});
		add(form, BorderLayout.NORTH);
	}

	private static void pair(final JPanel panel, final JTextField field, final String caption) {
		final var label = new JLabel(" " + caption + "     ");
		label.setLabelFor(field);
		panel.add(field);
		panel.add(label);
	}

	private void buildResults() {
		final var tables = new JPanel(new BorderLayout(4, 4));
		final var bar = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
		bar.add(list);
		bar.add(new JLabel("Select:"));
		bar.add(selectAll);
		bar.add(selectNone);
		bar.add(selectNotStarted);
		bar.add(create);
		final var rows = new JLabel("with rows:");
		rows.setLabelFor(newRows);
		bar.add(rows);
		bar.add(newRows);
		bar.add(replace);
		bar.add(openTemplate);
		tables.add(bar, BorderLayout.NORTH);
		table.setAutoCreateRowSorter(false);
		table.getTableHeader().setReorderingAllowed(false);
		final int[] widths = { 28, 240, 220, 150, 170, 90, 130 };
		for (int column = 0; column < widths.length; column++)
			table.getColumnModel().getColumn(column).setPreferredWidth(widths[column]);
		table.getColumnModel().getColumn(0).setMaxWidth(36);
		tables.add(new JScrollPane(table), BorderLayout.CENTER);
		final var sample = new JPanel(new BorderLayout(4, 4));
		sample.add(previewTable, BorderLayout.NORTH);
		values = new JTable(previewModel);
		values.setAutoResizeMode(JTable.AUTO_RESIZE_OFF);
		sample.add(new JScrollPane(values), BorderLayout.CENTER);
		results.addTab("Preview rows", sample);
		results.addTab("Problems", new JScrollPane(new JTable(diagnostics)));
		notes.setEditable(false);
		notes.setLineWrap(true);
		notes.setWrapStyleWord(true);
		results.addTab("Notes", new JScrollPane(notes));
		final var split = new JSplitPane(JSplitPane.VERTICAL_SPLIT, tables, results);
		split.setResizeWeight(0.6);
		split.setDividerLocation(260);
		tables.setMinimumSize(new Dimension(200, 120));
		add(split, BorderLayout.CENTER);
	}

	private static DefaultTableModel readOnly(final String... columns) {
		return new DefaultTableModel(columns, 0) {
			private static final long serialVersionUID = 1L;

			@Override
			public boolean isCellEditable(final int row, final int column) {
				return false;
			}
		};
	}

	private void installActions() {
		list.addActionListener(event -> listTables());
		selectAll.addActionListener(event -> model.select(row -> true));
		selectNone.addActionListener(event -> model.select(row -> false));
		selectNotStarted.addActionListener(event -> model.select(row -> model.status(row) == Status.NOT_STARTED));
		create.addActionListener(event -> create(false));
		replace.addActionListener(event -> create(true));
		openTemplate.addActionListener(event -> openTemplate());
		preview.addActionListener(event -> preview());
		load.addActionListener(event -> load());
		count.addActionListener(event -> count());
		saveResult.addActionListener(event -> saveResult());
		gradle.addActionListener(event -> showGradle());
		test.addActionListener(event -> testConnection());
		previewTable.addActionListener(event -> showPreviewTable());
		model.addTableModelListener(event -> refreshActions());
		table.getSelectionModel().addListSelectionListener(event -> refreshActions());
	}

	private void explainDisabled() {
		final Supplier<String> reason = () -> busy ? "Wait for the current operation to finish." : null;
		for (final var button : List.of(preview, load))
			DisabledReason.install(button, () -> busy ? reason.get() : "Select tables with a template first.");
		DisabledReason.install(create, () -> busy ? reason.get() : "Select tables without a template first.");
		DisabledReason.install(replace, () -> busy ? reason.get() : "Select tables with a template first.");
		DisabledReason.install(count, () -> busy ? reason.get() : "Select tables first.");
		DisabledReason.install(openTemplate, () -> busy ? reason.get() : "Click the row of a template first.");
		DisabledReason.install(saveResult, () -> busy ? reason.get() : "Nothing was loaded yet.");
		DisabledReason.install(selectNotStarted,
				() -> busy ? reason.get() : "Available after a load that did not start all tables.");
	}

	private void refreshActions() {
		final boolean templated = !model.selected(one -> one.file() != null).isEmpty();
		preview.setEnabled(!busy && templated);
		load.setEnabled(!busy && templated);
		replace.setEnabled(!busy && templated);
		create.setEnabled(!busy && !model.selected(one -> one.file() == null).isEmpty());
		count.setEnabled(!busy && !model.selected(one -> true).isEmpty());
		final int row = table.getSelectedRow();
		openTemplate.setEnabled(!busy && row >= 0 && row < model.getRowCount() && model.template(row).file() != null);
		saveResult.setEnabled(!busy && lastLoad != null);
		boolean notStarted = false;
		for (int index = 0; index < model.getRowCount(); index++)
			notStarted |= model.status(index) == Status.NOT_STARTED;
		selectNotStarted.setEnabled(!busy && notStarted);
		for (final var button : List.of(list, selectAll, selectNone, test, gradle))
			button.setEnabled(!busy);
		table.setEnabled(!busy);
		newRows.setEnabled(!busy);
	}

	private void row(final JPanel panel, final int row, final String label, final Component field) {
		final var constraints = new GridBagConstraints();
		constraints.gridy = row;
		constraints.insets = new Insets(2, 3, 2, 3);
		constraints.anchor = GridBagConstraints.WEST;
		final var caption = new JLabel(label);
		caption.setLabelFor(field);
		panel.add(caption, constraints);
		constraints.gridx = 1;
		constraints.weightx = 1;
		constraints.fill = GridBagConstraints.HORIZONTAL;
		panel.add(field, constraints);
	}

	private JPanel pathField(final JTextField field, final boolean directory) {
		FileDropHandler.path(field, directory, directory ? List.of() : List.of("xml"), () -> !isBusy(),
				FileDropHandler.errors(status, statusPanel));
		final var panel = new JPanel(new BorderLayout(6, 0));
		final var browse = new JButton("Browse\u2026");
		panel.add(field, BorderLayout.CENTER);
		panel.add(browse, BorderLayout.EAST);
		browse.addActionListener(event -> {
			final var chooser = directory ? dialogs.forDirectory(field.getText())
					: dialogs.forFile(new FileNameExtensionFilter("Schema XML", "xml"), field.getText());
			if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION)
				field.setText(chooser.getSelectedFile().getAbsolutePath());
		});
		return panel;
	}

	void setProjectFolder(final Supplier<Path> folder) {
		projectFolder = Objects.requireNonNull(folder);
	}

	/** Another project or connection: the tables of the one before do not apply. */
	void projectChanged() {
		if (busy)
			return;
		model.clear();
		clearPreview();
		listedFor = null;
		if (isShowing())
			listFiles();
	}

	/** Lists again when a file or folder changed. Nothing connects. */
	void listFiles() {
		if (isBusy() || fromDatabase.isSelected() || path(schemaFile) == null && path(templates) == null)
			return;
		if (!Objects.equals(listedFor, fileState()))
			listTables();
	}

	private String fileState() {
		final var state = new StringBuilder(schemaFile.getText()).append('|').append(templates.getText());
		for (final Path path : new Path[] { path(schemaFile), path(templates) }) {
			try {
				state.append('|').append(path == null || !Files.exists(path) ? "-" : Files.getLastModifiedTime(path));
			} catch (final IOException e) {
				state.append("|?");
			}
		}
		return state.toString();
	}

	void clearConnection() {
		for (final var field : new JTextField[] { jdbcUrl, username, password, driverClass })
			if (field.getDocument().getLength() > 0)
				field.setText("");
	}

	boolean isBusy() {
		return busy || profile.isBusy();
	}

	// ---- actions

	void listTables() {
		listTables(null, null);
	}

	/** @param message shown instead of the number of tables, or null */
	private void listTables(final String message, final String details) {
		if (isBusy())
			return;
		final Source source = source(fromDatabase.isSelected() || path(schemaFile) != null);
		if (source == null && (fromDatabase.isSelected() || path(templates) == null)) {
			if (!fromDatabase.isSelected())
				status.setText("Choose Schema XML or a template folder first.");
			return;
		}
		final Path folder = path(templates);
		final Set<String> hidden = historyTables.get();
		final String state = fileState();
		run("Reading the tables. Only metadata is read.", secret -> service.list(source, secret, folder, hidden),
				found -> {
					listedFor = state;
					model.show(found);
					if (lastLoad != null)
						model.showLoad(new GeneratorLoadResult(lastLoad.tables()));
					if (message != null) {
						status.setText(message);
						statusPanel.setDetails(details);
						return;
					}
					final long without = found.stream().filter(one -> one.file() == null).count();
					final var broken = found.stream().filter(one -> one.problem() != null).toList();
					status.setText(found.size() + " tables, " + without + " without a template."
							+ (broken.isEmpty() ? "" : " " + broken.size() + " templates cannot be read; see Details."));
					if (!broken.isEmpty())
						statusPanel.setDetails(String.join("\n\n",
								broken.stream().map(one -> one.file() + "\n" + one.problem()).toList()));
				});
	}

	void create(final boolean replaceExisting) {
		if (isBusy())
			return;
		final List<Template> tables = model.selected(one -> (one.file() != null) == replaceExisting);
		final Path folder = path(templates);
		final Source source = source(true);
		if (source == null || tables.isEmpty())
			return;
		if (folder == null) {
			status.setText("Choose a template folder first.");
			templates.requestFocusInWindow();
			return;
		}
		final Long rows = number(newRows, "rows of new templates", 1, Integer.MAX_VALUE);
		if (rows == null)
			return;
		if (replaceExisting && !replaceConfirmation.test("Replace the templates of these tables with new ones?\n"
				+ "The present files are kept next to them as .bak files; your rules are not taken over.\n\n"
				+ names(tables, 20)))
			return;
		final String locale = text(dataLocale);
		run(replaceExisting ? "Replacing templates." : "Creating templates.",
				secret -> service.createTemplates(source, secret, folder, tables, replaceExisting, rows.intValue(),
						locale),
				created -> {
					final String message = created.files().size()
							+ (replaceExisting ? " templates replaced, " + created.backups().size() + " backups kept."
									: " templates created.")
							+ " Review them, then choose Preview.";
					listTables(message, message + "\n\n" + String.join("\n",
							java.util.stream.Stream.concat(created.files().stream(), created.backups().stream())
									.map(Path::toString).toList()));
				});
	}

	private void openTemplate() {
		final int row = table.getSelectedRow();
		if (row >= 0 && model.template(row).file() != null)
			opener.accept(model.template(row).file());
	}

	private void openFile(final Path file) {
		try {
			if (!Desktop.isDesktopSupported() || !Desktop.getDesktop().isSupported(Desktop.Action.OPEN))
				throw new IOException("This system cannot open files from an application.");
			Desktop.getDesktop().open(file.toFile());
			status.setText("Opened " + file.getFileName() + ". Save and close it before the next preview.");
		} catch (final IOException | RuntimeException e) {
			status.setText("The template cannot be opened. Open " + file + " yourself.");
			statusPanel.setDetails(status.getText() + "\n" + EditorStatusPanel.failureDetails(e));
		}
	}

	void preview() {
		if (isBusy())
			return;
		final List<Template> selected = model.selected(one -> one.file() != null);
		final Source source = source(true);
		final Options options = options();
		if (source == null || options == null || selected.isEmpty())
			return;
		clearPreview();
		run("Generating a few rows. Nothing is inserted.",
				secret -> service.preview(source, secret, selected, options), result -> {
					showPreview(result.report());
					final int problems = result.report().diagnosticCount();
					if (result.failure() == null) {
						status.setText(result.report().rowCount() + " rows generated, "
								+ (problems == 0 ? "no problems found." : problems + " problems found.")
								+ (result.report().notes().isEmpty() ? "" : " Read the notes."));
						if (problems > 0)
							results.setSelectedIndex(1);
					} else {
						failed("The preview failed. Rows before the failure are shown.", result.failure());
					}
				});
	}

	private void clearPreview() {
		showPreview(null);
	}

	private void showPreview(final GeneratorPreviewReport next) {
		report = next;
		previewTable.removeAllItems();
		diagnostics.setRowCount(0);
		notes.setText("");
		if (next != null) {
			final var names = new LinkedHashSet<String>();
			next.rows().forEach(row -> names.add(name(row.schemaName(), row.tableName())));
			names.forEach(previewTable::addItem);
			for (final var entry : next.diagnostics())
				diagnostics.addRow(new Object[] { name(entry.schemaName(), entry.tableName()), entry.columnName(),
						entry.iterateIndex() + 1, entry.message() });
			notes.setText(String.join("\n\n", next.notes()));
			notes.setCaretPosition(0);
		}
		results.setTitleAt(1, next == null ? "Problems" : "Problems (" + next.diagnosticCount() + ")");
		results.setTitleAt(2, next == null ? "Notes" : "Notes (" + next.notes().size() + ")");
		showPreviewTable();
	}

	private void showPreviewTable() {
		final Object selected = previewTable.getSelectedItem();
		final var rows = report == null || selected == null ? List.<GeneratorPreviewReport.RowEntry>of()
				: report.rows().stream().filter(row -> selected.equals(name(row.schemaName(), row.tableName())))
						.toList();
		final var columns = new LinkedHashSet<String>();
		rows.forEach(row -> columns.addAll(row.values().keySet()));
		previewModel.setRowCount(0);
		previewModel.setColumnIdentifiers(columns.toArray());
		for (final var row : rows)
			previewModel.addRow(columns.stream()
					.map(column -> row.values().get(column) == null ? "(null)" : row.values().get(column)).toArray());
		fitColumns(values);
	}

	/** Shows whole values up to a limit; longer ones can be widened by hand. */
	private static void fitColumns(final JTable table) {
		for (int column = 0; column < table.getColumnCount(); column++) {
			final var header = table.getTableHeader();
			int width = header.getDefaultRenderer()
					.getTableCellRendererComponent(table, table.getColumnName(column), false, false, -1, column)
					.getPreferredSize().width;
			for (int row = 0; row < table.getRowCount(); row++)
				width = Math.max(width, table.prepareRenderer(table.getCellRenderer(row, column), row, column)
						.getPreferredSize().width);
			table.getColumnModel().getColumn(column).setPreferredWidth(Math.min(width + 12, 320));
		}
	}

	/** Counts first, so that the confirmation can name the rows. */
	void load() {
		if (isBusy())
			return;
		final List<Template> selected = model.selected(one -> one.file() != null);
		final var connection = connection();
		final Options options = options();
		if (connection == null || options == null || selected.isEmpty())
			return;
		final var source = new Source(null, connection, currentSchema.isSelected(), path(foreignKeys));
		run("Checking the templates and counting the rows. Nothing is inserted yet.",
				secret -> service.plan(source, secret, selected, options), plan -> {
					if (plan.failure() != null) {
						failed("Nothing was loaded. The templates do not fit the database.", plan.failure());
						return;
					}
					if (!loadConfirmation.test(confirmation(connection, plan.result()))) {
						status.setText("Nothing was loaded.");
						return;
					}
					execute(source, selected, options);
				});
	}

	private void execute(final Source source, final List<Template> selected, final Options options) {
		final var running = new java.util.concurrent.atomic.AtomicReference<Supplier<GeneratorLoadResult>>(
				() -> GeneratorLoadResult.EMPTY);
		final String started = OffsetDateTime.now().truncatedTo(ChronoUnit.SECONDS).toString();
		model.showPresent(null);
		model.showLoad(null);
		final var timer = new Timer(500, event -> model.showLoad(running.get().get()));
		timer.start();
		run("Loading. Do not close the application.",
				secret -> service.load(source, secret, selected, options, running::set), result -> {
					timer.stop();
					loaded(source.connection(), started, result);
				}, timer::stop);
	}

	private void loaded(final PlanningJdbc.Spec connection, final String started, final Load result) {
		final var entries = result.result().entries();
		lastLoad = new LastLoad(database(connection.jdbcUrl()), connection.username(), started, result.failure(),
				entries);
		model.showLoad(result.result());
		final Set<String> filled = loaded.computeIfAbsent(key(connection), key -> new LinkedHashSet<>());
		entries.stream().filter(entry -> entry.status() != Status.NOT_STARTED)
				.forEach(entry -> filled.add(name(entry.schemaName(), entry.tableName())));
		if (result.failure() == null) {
			final long shorter = entries.stream().filter(TestDataPanel::shorter).count();
			status.setText(entries.size() + " tables loaded."
					+ (shorter == 0 ? "" : " " + shorter + " with fewer rows than generated; see Details."));
			statusPanel.setDetails(summary(result));
		} else {
			failed(entries.isEmpty() ? "Nothing was loaded."
					: "The load failed. Completed tables keep their rows; see the table.", summary(result));
		}
	}

	/** A table with a unique key skips rows that exist, without an error. */
	private static boolean shorter(final Entry entry) {
		return entry.status() == Status.COMPLETED && entry.plannedRows() != null && entry.committedRows() != null
				&& entry.committedRows() < entry.plannedRows();
	}

	static String summary(final Load result) {
		final var text = new StringBuilder();
		for (final Entry entry : result.result().entries()) {
			text.append(name(entry.schemaName(), entry.tableName())).append(": ")
					.append(TestDataTableModel.text(entry.status()));
			if (entry.status() != Status.NOT_STARTED)
				text.append(entry.committedRows() == null ? ", number of rows unknown"
						: ", " + entry.committedRows() + " rows committed");
			if (shorter(entry))
				text.append(" of ").append(entry.plannedRows())
						.append(" generated; rows whose unique key already exists are skipped");
			text.append('\n');
		}
		if (result.failure() != null)
			text.append("\nThe result covers these tables only, not changes by SQL of a template.")
					.append(" Check the failed table before you load again.\n\n").append(result.failure());
		return text.toString();
	}

	String confirmation(final PlanningJdbc.Spec connection, final GeneratorLoadResult plan) {
		final var text = new StringBuilder("Insert rows into this database?\n\nDatabase: ")
				.append(database(connection.jdbcUrl())).append("\nUser: ").append(connection.username())
				.append("\n\nTables in load order:\n");
		for (final Entry entry : plan.entries())
			text.append("  ").append(name(entry.schemaName(), entry.tableName())).append(": ")
					.append(entry.plannedRows() == null ? "number of rows depends on the tables before it"
							: entry.plannedRows() + " rows")
					.append(" (").append(Path.of(entry.configFile()).getFileName()).append(")\n");
		final var names = plan.entries().stream().map(entry -> name(entry.schemaName(), entry.tableName())).toList();
		final var twice = new LinkedHashSet<>(names);
		twice.removeIf(one -> names.stream().filter(one::equals).count() < 2);
		if (!twice.isEmpty())
			text.append("\nSeveral templates are selected for ").append(String.join(", ", twice))
					.append(". All of them are loaded.\n");
		final var again = new ArrayList<>(new LinkedHashSet<>(names));
		again.retainAll(loaded.getOrDefault(key(connection), Set.of()));
		if (!again.isEmpty())
			text.append("\nALREADY LOADED since the application was started: ").append(String.join(", ", again))
					.append(".\nTo start over, clear or recreate the test database yourself. After a failure, check the")
					.append(" failed table and select only the tables that were not started.\n");
		return text.append("\nThe load is not one transaction: after a failure, rows can remain.\n")
				.append("Loading the same templates again adds rows; it does not replace them.\n")
				.append("SQL in the templates is run too.").toString();
	}

	private boolean confirmLoad(final String message) {
		final String[] options = { "Load", "Cancel" };
		return JOptionPane.showOptionDialog(this, new JScrollPane(EditorStatusPanel.messageArea(message)),
				"Load test data", JOptionPane.DEFAULT_OPTION, JOptionPane.WARNING_MESSAGE, null, options,
				options[1]) == 0;
	}

	void count() {
		if (isBusy())
			return;
		final var connection = connection();
		final List<Template> selected = model.selected(one -> true);
		if (connection == null || selected.isEmpty())
			return;
		final var source = new Source(null, connection, currentSchema.isSelected(), null);
		run("Counting rows.", secret -> service.countRows(source, secret, selected), counts -> {
			model.showPresent(counts);
			status.setText("Counted the rows of " + counts.size()
					+ " tables. The numbers include rows from before a load.");
		});
	}

	void testConnection() {
		final var connection = isBusy() ? null : connection();
		if (connection == null)
			return;
		run("Testing the connection.", secret -> new JdbcConnectionTestService().test(connection, secret.clone()),
				product -> status.setText("Connection succeeded: " + product));
	}

	private void saveResult() {
		final var chooser = dialogs.forOutputDirectory(new FileNameExtensionFilter("Load result JSON", "json"),
				"test-data-load.json", projectFolder.get() == null ? "" : projectFolder.get().toString());
		if (chooser.showSaveDialog(this) != JFileChooser.APPROVE_OPTION)
			return;
		final Path file = chooser.getSelectedFile().toPath();
		if (Files.exists(file) && JOptionPane.showConfirmDialog(this, "Replace " + file + "?", "Save result",
				JOptionPane.OK_CANCEL_OPTION) != JOptionPane.OK_OPTION)
			return;
		saveResult(file);
	}

	void saveResult(final Path file) {
		try {
			final var converter = new dev.sqlapp.util.JsonConverter();
			converter.setIndentOutput(true);
			new ReviewFileWriter().write(file, converter.toJsonString(lastLoad), List.of());
			status.setText("Saved " + file);
		} catch (final IOException | RuntimeException e) {
			failed("The result was not saved.", EditorStatusPanel.failureDetails(e));
		}
	}

	private void showGradle() {
		final String text = gradleText();
		if (text == null)
			return;
		final var code = new ReadOnlyCodePanel(
				CodeEditors.create(org.fife.ui.rsyntaxtextarea.SyntaxConstants.SYNTAX_STYLE_GROOVY, false));
		code.showText(text);
		code.setPreferredSize(new Dimension(860, 520));
		JOptionPane.showMessageDialog(this, code, "Gradle settings", JOptionPane.PLAIN_MESSAGE);
	}

	String gradleText() {
		final Options options = options();
		if (options == null)
			return null;
		final Path folder = path(templates);
		if (folder == null) {
			status.setText("Choose a template folder first.");
			return null;
		}
		return TestDataGradleGuide.text(projectFolder.get(), fromFile.isSelected() ? path(schemaFile) : null, folder,
				path(foreignKeys), profile.settingsFile(),
				model.selected(one -> one.file() != null).stream().map(Template::file).toList(), options);
	}

	// ---- inputs

	/** @return where tables are read from, or null after saying what is missing */
	private Source source(final boolean required) {
		if (!required)
			return null;
		if (fromDatabase.isSelected()) {
			final var connection = connection();
			return connection == null ? null
					: new Source(null, connection, currentSchema.isSelected(), path(foreignKeys));
		}
		final Path file = path(schemaFile);
		if (file == null || !Files.isRegularFile(file)) {
			status.setText(file == null ? "Choose Schema XML first, or read from the database."
					: "The Schema XML does not exist: " + file);
			return null;
		}
		return new Source(file, null, false, path(foreignKeys));
	}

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

	private Options options() {
		final Long rows = number(previewRows, "rows in a preview", 1, 1000);
		if (rows == null)
			return null;
		final Long commits = text(batchesPerCommit) == null ? null
				: number(batchesPerCommit, "batches per commit", 1, Long.MAX_VALUE);
		final Long seed = text(randomSeed) == null ? null
				: number(randomSeed, "random seed", Long.MIN_VALUE, Long.MAX_VALUE);
		if (commits == null && text(batchesPerCommit) != null || seed == null && text(randomSeed) != null)
			return null;
		return new Options(seed, text(dataLocale), commits, rows.intValue());
	}

	private Long number(final JTextField field, final String name, final long minimum, final long maximum) {
		try {
			final long value = Long.parseLong(field.getText().trim());
			if (value >= minimum && value <= maximum)
				return value;
		} catch (final NumberFormatException e) {
			// Reported below.
		}
		status.setText("Enter a whole number for " + name
				+ (minimum == Long.MIN_VALUE ? "." : maximum < Integer.MAX_VALUE ? " from " + minimum + " to " + maximum
						+ "." : ", " + minimum + " or more."));
		if (!advancedToggle.isSelected() && field != newRows)
			advancedToggle.doClick(0);
		field.requestFocusInWindow();
		return null;
	}

	private static String text(final JTextField field) {
		final String value = field.getText().trim();
		return value.isEmpty() ? null : value;
	}

	private static Path path(final JTextField field) {
		final String value = text(field);
		return value == null ? null : Path.of(value).toAbsolutePath().normalize();
	}

	private static String name(final String schema, final String table) {
		return schema == null || schema.isBlank() ? table : schema + "." + table;
	}

	private static String names(final Collection<Template> tables, final int limit) {
		return String.join("\n", tables.stream().limit(limit).map(Template::name).toList())
				+ (tables.size() > limit ? "\n\u2026 and " + (tables.size() - limit) + " more" : "");
	}

	/** Options of a URL can contain a password. */
	static String database(final String url) {
		final int end = url.chars().anyMatch(c -> c == '?' || c == ';') ? url.split("[?;]", 2)[0].length()
				: url.length();
		return url.substring(0, end).replaceAll("//[^/@]*@", "//");
	}

	private static String key(final PlanningJdbc.Spec connection) {
		return connection.jdbcUrl().toLowerCase(Locale.ROOT);
	}

	// ---- background work

	private interface Work<T> {
		T run(char[] secret) throws Exception;
	}

	private <T> void run(final String message, final Work<T> work, final Consumer<T> done) {
		run(message, work, done, () -> {
		});
	}

	private <T> void run(final String message, final Work<T> work, final Consumer<T> done, final Runnable failed) {
		if (profile.isBusy()) {
			status.setText("Wait for the connection profile operation to finish, then try again.");
			failed.run();
			return;
		}
		final char[] secret = password.getPassword();
		// Only for the messages of this operation.
		final var connection = jdbcUrl.getText().trim().startsWith("jdbc:") ? connection() : null;
		busy(true);
		status.setText(message);
		final Callable<T> task = () -> work.run(secret);
		new SwingWorker<T, Void>() {
			@Override
			protected T doInBackground() throws Exception {
				return task.call();
			}

			@Override
			protected void done() {
				busy(false);
				try {
					done.accept(get());
				} catch (final InterruptedException e) {
					Thread.currentThread().interrupt();
					failed.run();
				} catch (final ExecutionException e) {
					failed.run();
					TestDataPanel.this.failed("The operation failed; see Details.",
							TestDataService.failure(e.getCause(), connection, secret));
				} finally {
					TestDataService.clear(secret);
				}
			}
		}.execute();
	}

	private void failed(final String message, final String details) {
		status.setText(message);
		statusPanel.setDetails(message + "\n\n" + details);
	}

	private void busy(final boolean value) {
		busy = value;
		ComponentEnablement.setTreeEnabled(form, !value);
		refreshActions();
	}
}
