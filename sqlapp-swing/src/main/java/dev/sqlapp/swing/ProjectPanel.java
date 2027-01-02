/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.swing;

import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ExecutionException;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.SwingWorker;

import dev.sqlapp.swing.project.ProjectSession;
import dev.sqlapp.swing.project.SqlappProject;
import dev.sqlapp.swing.project.SqlappProject.Item;
import dev.sqlapp.swing.project.SqlappProject.Kind;

/**
 * Opens a project and shows the state of its files. It connects to no database
 * and creates a folder only when the user asks for it.
 */
final class ProjectPanel extends JPanel {
	private static final long serialVersionUID = 1L;
	private static final String NO_CONNECTION = "(none)";

	final JButton open = new JButton("Open project\u2026");
	final JPanel recent = leftRow();
	final JButton change = new JButton("Change project\u2026");
	final JButton settings = new JButton("Project settings\u2026");
	final JButton refresh = new JButton("Refresh");
	final JButton close = new JButton("Close project");
	final JComboBox<String> level = new JComboBox<>();
	final JComboBox<String> connection = new JComboBox<>();
	final JButton design = new JButton("Open design");
	final JButton compare = new JButton("Compare with baseline");
	final JButton migrations = new JButton("Review migrations");
	final JButton testData = new JButton("Test data");
	final Map<Item, JLabel> values = new EnumMap<>(Item.class);
	final Map<Item, JButton> create = new EnumMap<>(Item.class);
	final JLabel connectionNote = new JLabel(" ");
	final JLabel message = new JLabel(" ");
	private final JLabel name = new JLabel();
	private final JLabel folder = new JLabel();
	private final JPanel closed = new JPanel(new BorderLayout(0, 8));
	private final JPanel opened = new JPanel(new BorderLayout(0, 8));
	private final transient ProjectSession session;
	private final transient ProjectWorkspace workspace;
	private final transient ConnectionCatalog connections;
	private boolean updating;
	private long revision;
	private transient List<Path> shownRecent = List.of();
	private String comparedKey;
	private String compared;

	ProjectPanel(final ProjectSession session, final ProjectWorkspace workspace,
			final ConnectionCatalog connections) {
		super(new BorderLayout());
		this.session = session;
		this.workspace = workspace;
		this.connections = connections;
		setBorder(BorderFactory.createCompoundBorder(BorderFactory.createEtchedBorder(),
				BorderFactory.createEmptyBorder(16, 16, 16, 16)));
		buildClosed();
		buildOpened();
		open.addActionListener(event -> choose());
		change.addActionListener(event -> choose());
		close.addActionListener(event -> workspace.close());
		refresh.addActionListener(event -> refresh());
		settings.addActionListener(event -> editSettings());
		level.addActionListener(event -> {
			if (!updating && level.getSelectedItem() != null && !workspace.setLevel((String) level.getSelectedItem()))
				refresh();
		});
		connection.addActionListener(event -> {
			if (!updating && !workspace.setConnection(
					connection.getSelectedIndex() <= 0 ? null : (String) connection.getSelectedItem()))
				refresh();
		});
		session.addListener(change -> refresh());
		refresh();
	}

	private void buildClosed() {
		closed.add(title(new JLabel("Work on a Gradle project")), BorderLayout.NORTH);
		closed.add(new JLabel("<html>Open the project folder to edit its ER diagram, compare it with the baseline and"
				+ " review its migrations.<br>Gradle is not started, nothing is created and no database is"
				+ " connected.</html>"), BorderLayout.CENTER);
		final var actions = leftRow();
		actions.add(open);
		actions.add(recent);
		closed.add(actions, BorderLayout.SOUTH);
	}

	private void buildOpened() {
		final var heading = new JPanel(new BorderLayout(0, 4));
		heading.add(title(name), BorderLayout.NORTH);
		heading.add(folder, BorderLayout.CENTER);
		opened.add(heading, BorderLayout.NORTH);
		final var table = new JPanel(new GridBagLayout());
		int row = 0;
		row(table, row++, "Schema", level, null);
		for (final Item item : Item.values()) {
			if (item == Item.CONNECTIONS) {
				row(table, row++, "Connection", connection, null);
				row(table, row++, "", connectionNote, null);
			}
			final var value = new JLabel(" ");
			values.put(item, value);
			JButton action = null;
			if (!item.isFile()) {
				action = new JButton("Create folder");
				action.addActionListener(event -> createFolder(item));
				create.put(item, action);
			}
			row(table, row++, item.label(), value, action);
		}
		opened.add(table, BorderLayout.CENTER);
		final var actions = leftRow();
		for (final var button : List.of(design, compare, migrations, testData, settings, refresh, change, close))
			actions.add(button);
		final var bottom = new JPanel(new BorderLayout(0, 4));
		bottom.add(actions, BorderLayout.NORTH);
		bottom.add(message, BorderLayout.SOUTH);
		opened.add(bottom, BorderLayout.SOUTH);
		level.setToolTipText("File name of the Schema XML used by all screens");
		connection.setToolTipText("Filled in on the migration plan and test data screens; choosing it does not connect");
		PrimaryAction.highlight(design, design);
	}

	/** A row of buttons that starts at the left edge of the texts. */
	private static JPanel leftRow() {
		final var row = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
		row.setBorder(BorderFactory.createEmptyBorder(0, -8, 0, 0));
		return row;
	}

	private static String count(final int number, final String unit) {
		return number + " " + unit + (number == 1 ? "" : "s");
	}

	private static JLabel title(final JLabel label) {
		label.setFont(label.getFont().deriveFont(Font.BOLD, 17f));
		return label;
	}

	private static void row(final JPanel table, final int row, final String label, final java.awt.Component value,
			final JButton action) {
		final var constraints = new GridBagConstraints();
		constraints.gridy = row;
		constraints.insets = new Insets(2, 0, 2, 16);
		constraints.anchor = GridBagConstraints.WEST;
		final var caption = new JLabel(label);
		caption.setLabelFor(value);
		table.add(caption, constraints);
		constraints.gridx = 1;
		constraints.weightx = action == null ? 1 : 0;
		table.add(value, constraints);
		if (action != null) {
			constraints.gridx = 2;
			constraints.weightx = 1;
			table.add(action, constraints);
		}
	}

	/** Lets the user choose a project folder. */
	boolean choose() {
		final Path current = session.project() == null ? null : session.project().folder();
		final var chooser = new JFileChooser(current == null ? null : current.toFile());
		chooser.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
		chooser.setDialogTitle("Open project folder");
		return chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION
				&& workspace.open(chooser.getSelectedFile().toPath());
	}

	private void editSettings() {
		final var panel = new ProjectSettingsPanel(session.project());
		while (JOptionPane.showConfirmDialog(this, panel, "Project settings", JOptionPane.OK_CANCEL_OPTION,
				JOptionPane.PLAIN_MESSAGE) == JOptionPane.OK_OPTION) {
			try {
				workspace.setPaths(panel.value());
				return;
			} catch (final IllegalArgumentException e) {
				JOptionPane.showMessageDialog(this, e.getMessage(), "Project settings", JOptionPane.WARNING_MESSAGE);
			}
		}
	}

	private void createFolder(final Item item) {
		try {
			Files.createDirectories(session.project().path(item));
			message.setText("Created " + session.project().path(item));
		} catch (final IOException e) {
			message.setText("The folder cannot be created: " + e.getMessage());
		}
		refresh();
	}

	/** Reads the files again. The comparison runs only when one of them changed. */
	void refresh() {
		final long requested = ++revision;
		final SqlappProject project = session.project();
		// Replacing a component while the mouse is pressed on it would lose the click.
		final JPanel shown = project == null ? closed : opened;
		if (shown.getParent() != this) {
			removeAll();
			add(shown, BorderLayout.CENTER);
		}
		if (project == null) {
			showRecent();
		} else {
			name.setText(project.name());
			folder.setText(project.folder().toString());
			try {
				session.refreshLevel();
				if (requested != revision)
					return;
				show(project, ProjectState.read(project, session.level()));
			} catch (final IOException e) {
				message.setText("The project cannot be read: " + e.getMessage());
			}
		}
		revalidate();
		repaint();
	}

	private void showRecent() {
		final List<Path> paths = session.recent();
		if (paths.equals(shownRecent))
			return;
		shownRecent = paths;
		recent.removeAll();
		for (final Path path : paths) {
			final var button = new JButton(String.valueOf(path.getFileName()));
			button.setToolTipText(path.toString());
			button.addActionListener(event -> workspace.open(path));
			recent.add(button);
		}
	}

	private void show(final SqlappProject project, final ProjectState state) throws IOException {
		updating = true;
		try {
			level.removeAllItems();
			state.levels().forEach(level::addItem);
			level.setSelectedItem(session.level());
			level.setEnabled(state.levels().size() > 1);
			connection.removeAllItems();
			connection.addItem(NO_CONNECTION);
			connections.entries().forEach(entry -> connection.addItem(entry.name()));
			connection.setSelectedIndex(0);
			if (session.connection() != null)
				connection.setSelectedItem(session.connection());
		} finally {
			updating = false;
		}
		final boolean hasDesign = state.schemas().contains(Kind.DESIGN);
		final boolean hasBaseline = state.schemas().contains(Kind.BASELINE);
		values.get(Item.DESIGN).setText(hasDesign ? "exists" : "no design yet");
		values.get(Item.BASELINE).setText(hasBaseline ? "exists" : "no baseline yet");
		values.get(Item.LATEST)
				.setText(state.schemas().contains(Kind.LATEST) ? "exists" : "no export yet (exportSchemaXml)");
		values.get(Item.VIEWPOINTS).setText(state.existing().contains(Item.VIEWPOINTS) ? "exists" : "none");
		values.get(Item.CONNECTIONS).setText(connections.entries().size() + " saved");
		values.get(Item.MIGRATION_UP).setText(count(state.upFiles(), "SQL file"));
		values.get(Item.MIGRATION_DOWN).setText(count(state.downFiles(), "SQL file"));
		values.get(Item.TEMPLATES).setText(count(state.templates(), "file"));
		values.get(Item.FOREIGN_KEYS).setText("folder exists");
		values.forEach((item, label) -> {
			final boolean missing = !item.isFile() && !state.existing().contains(item);
			label.setToolTipText(project.path(item).toString());
			if (missing)
				label.setText("folder is missing");
			final var button = create.get(item);
			if (button != null)
				button.setVisible(missing);
		});
		design.setText(hasDesign ? "Open design" : state.levels().isEmpty() ? "Start design" : "Create design");
		compare.setEnabled(hasDesign && hasBaseline);
		compare.setToolTipText(compare.isEnabled() ? null : "Needs a baseline and a design of the same name.");
		showConnectionNote();
		if (hasDesign && hasBaseline)
			compareInBackground(project, session.level());
	}

	private void showConnectionNote() {
		connectionNote.setText(" ");
		final var entry = connections.entries().stream().filter(one -> one.name().equals(session.connection()))
				.findFirst().orElse(null);
		if (entry == null)
			return;
		final long requested = revision;
		new SwingWorker<Boolean, Void>() {
			@Override
			protected Boolean doInBackground() throws Exception {
				final var loaded = new ConnectionProfileService().readAny(entry.file());
				if (loaded.password() != null)
					java.util.Arrays.fill(loaded.password(), '\0');
				return ProjectState.isRelative(loaded.profile().jdbcUrl());
			}

			@Override
			protected void done() {
				if (requested != revision)
					return;
				try {
					if (get())
						connectionNote.setText("The URL has a relative path. This application resolves it from "
								+ Path.of("").toAbsolutePath() + ", not from the project folder.");
				} catch (final InterruptedException e) {
					Thread.currentThread().interrupt();
				} catch (final ExecutionException e) {
					connectionNote.setText("The connection settings cannot be read: "
							+ Objects.toString(e.getCause().getMessage(), e.getCause().getClass().getSimpleName()));
				}
			}
		}.execute();
	}

	private void compareInBackground(final SqlappProject project, final String chosenLevel) throws IOException {
		final String key = ProjectState.comparisonKey(project, chosenLevel);
		final var label = values.get(Item.DESIGN);
		if (key.equals(comparedKey)) {
			label.setText(compared);
			return;
		}
		label.setText("comparing with the baseline\u2026");
		final long requested = revision;
		new SwingWorker<String, Void>() {
			@Override
			protected String doInBackground() {
				return ProjectState.compare(project, chosenLevel);
			}

			@Override
			protected void done() {
				if (requested != revision)
					return;
				try {
					compared = get();
					comparedKey = key;
					label.setText(compared);
				} catch (final InterruptedException e) {
					Thread.currentThread().interrupt();
				} catch (final ExecutionException e) {
					label.setText("not compared with the baseline: " + e.getCause());
				}
			}
		}.execute();
	}
}
