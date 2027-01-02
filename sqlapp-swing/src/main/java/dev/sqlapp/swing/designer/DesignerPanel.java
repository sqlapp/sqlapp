/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.swing.designer;

import java.awt.BorderLayout;
import java.awt.event.ActionEvent;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JSplitPane;
import javax.swing.JTextField;
import javax.swing.JToggleButton;
import javax.swing.JToolBar;
import javax.swing.SwingWorker;

import dev.sqlapp.data.schemas.CheckConstraint;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.ForeignKeyConstraint;
import dev.sqlapp.data.schemas.Index;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.UniqueConstraint;
import dev.sqlapp.elk.NameMode;
import dev.sqlapp.swing.MenuShortcuts;
import dev.sqlapp.swing.designer.LayoutFile.Position;
import dev.sqlapp.swing.project.ProjectStore;
import dev.sqlapp.swing.project.SqlappProject;

/** Shows a Schema XML file as a diagram, changes it and saves it. */
final class DesignerPanel extends JPanel implements TablePropertiesPanel.Actions {
	private static final long serialVersionUID = 1L;
	private static final String ALL_TABLES = "All tables";

	/** Work outside the event thread; the argument tells whether it was cancelled. */
	@FunctionalInterface
	interface Task<T> {
		T run(BooleanSupplier cancelled) throws Exception;
	}

	final DiagramCanvas canvas = new DiagramCanvas();
	final JButton openProject = new JButton("Open project\u2026");
	final JButton openFile = new JButton("Open file\u2026");
	final JButton newSchema = new JButton("New Schema\u2026");
	final JButton save = new JButton("Save");
	final JButton saveAs = new JButton("Save as\u2026");
	final JButton addTable = new JButton("Add table\u2026");
	final JButton deleteTable = new JButton("Delete table");
	final JToggleButton connect = new JToggleButton("Connect");
	final JButton check = new JButton("Check");
	final JButton renames = new JButton("Renames");
	final JButton compare = new JButton("Compare\u2026");
	final JButton undo = new JButton("Undo");
	final JButton redo = new JButton("Redo");
	final JButton arrange = new JButton("Arrange all");
	final JButton cancel = new JButton("Cancel");
	final JButton zoomOut = new JButton("\u2212");
	final JButton zoomIn = new JButton("+");
	final JButton fit = new JButton("Fit");
	final JComboBox<String> names = new JComboBox<>(new String[] { "Physical names", "Logical names" });
	final JComboBox<String> columns = new JComboBox<>(new String[] { "All columns", "Key columns" });
	final JComboBox<String> viewpoint = new JComboBox<>(new String[] { ALL_TABLES });
	final JButton editViewpoints = new JButton("Viewpoints\u2026");
	final JTextField search = new JTextField(16);
	final JLabel status = new JLabel("Open a project folder or a Schema XML file.");
	final JLabel zoom = new JLabel("100%");

	final TablePropertiesPanel properties = new TablePropertiesPanel(this::edit, this);

	private transient DesignerPrompts prompts = new DesignerPrompts.Dialogs(this);
	private transient ProjectStore projectStore = ProjectStore.PREFERENCES;
	/** The project of the application, or {@code null}. */
	private transient SqlappProject project;
	/** Lets the application choose and open a project for all screens. */
	transient Runnable projectChooser = this::chooseProject;
	private transient DesignerDocument document;
	private transient AtomicBoolean cancelled;
	private transient Path folder;
	private int searchIndex = -1;
	private boolean updating;
	/** Opens the comparison with the baseline; {@code null} when it is not available. */
	transient SchemaDesigner.Comparison comparison;
	private boolean renamesDeclined;
	private transient List<String> shownRenameProblems = List.of();
	/** Receives the title when another file is opened or its state changes. */
	transient Consumer<String> title = text -> {
	};

	DesignerPanel() {
		super(new BorderLayout());
		final var files = bar(openProject, openFile, newSchema, save, saveAs, null, undo, redo, null, addTable,
				deleteTable, connect, check, null, renames, compare);
		final var view = bar(viewpoint, editViewpoints, names, columns, null, new JLabel("Search "), search, null,
				arrange, zoomOut, zoomIn, fit, zoom);
		final var bars = new JPanel(new BorderLayout());
		bars.add(files, BorderLayout.NORTH);
		bars.add(view, BorderLayout.SOUTH);
		add(bars, BorderLayout.NORTH);
		final var split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, canvas, properties);
		split.setResizeWeight(1);
		split.setContinuousLayout(true);
		canvas.setMinimumSize(new java.awt.Dimension(200, 200));
		add(split, BorderLayout.CENTER);
		final var bottom = new JPanel(new BorderLayout(8, 0));
		bottom.setBorder(BorderFactory.createEmptyBorder(4, 8, 4, 8));
		bottom.add(status, BorderLayout.CENTER);
		bottom.add(cancel, BorderLayout.EAST);
		add(bottom, BorderLayout.SOUTH);
		javax.swing.ToolTipManager.sharedInstance().registerComponent(canvas);

		openProject.setToolTipText("Open a Gradle project folder with schemas/design, baseline or latest");
		openFile.setToolTipText("Open one Schema XML file");
		newSchema.setToolTipText("Start with an empty Schema");
		save.setToolTipText("Save the Schema XML, and the table positions beside it");
		saveAs.setToolTipText("Save the Schema XML and the table positions as another file");
		addTable.setToolTipText("Add a table in the middle of the view");
		deleteTable.setToolTipText("Delete the selected tables");
		connect.setToolTipText(
				"Add a foreign key: click the referencing table, then the referenced table, or drag between them");
		check.setToolTipText("List incomplete definitions, such as tables without a primary key");
		arrange.setToolTipText("Arrange all shown tables again; this can be undone");
		viewpoint.setToolTipText("Show only the tables of a viewpoint of the project");
		editViewpoints.setToolTipText("Edit the viewpoints in src/main/viewpoint/viewpoint.yaml");
		search.setToolTipText("Table or column name; press Enter for the next match");
		zoomOut.setToolTipText("Zoom out (Ctrl or Cmd with the mouse wheel)");
		zoomIn.setToolTipText("Zoom in (Ctrl or Cmd with the mouse wheel)");
		fit.setToolTipText("Show the whole diagram");
		viewpoint.getAccessibleContext().setAccessibleName("Viewpoint");
		names.getAccessibleContext().setAccessibleName("Names");
		columns.getAccessibleContext().setAccessibleName("Columns");
		search.getAccessibleContext().setAccessibleName("Search");

		openProject.addActionListener(event -> projectChooser.run());
		openFile.addActionListener(event -> chooseFile());
		newSchema.addActionListener(event -> {
			if (!isBusy() && canDiscardChanges())
				createSchema(project);
		});
		save.addActionListener(event -> save());
		saveAs.addActionListener(event -> saveAs());
		undo.addActionListener(event -> undo());
		redo.addActionListener(event -> redo());
		addTable.addActionListener(event -> addTable());
		deleteTable.addActionListener(event -> deleteTables());
		connect.addActionListener(event -> canvas.setConnecting(connect.isSelected()));
		check.addActionListener(event -> check());
		renames.addActionListener(event -> showRenames());
		compare.addActionListener(event -> compareWithBaseline());
		renames.setToolTipText("Tables and columns renamed since the baseline");
		compare.setToolTipText("Compare the baseline with this Schema and see the SQL");
		arrange.addActionListener(event -> arrangeAll());
		cancel.addActionListener(event -> cancelTask());
		zoomOut.addActionListener(event -> canvas.zoom(1 / 1.25));
		zoomIn.addActionListener(event -> canvas.zoom(1.25));
		fit.addActionListener(event -> canvas.fit());
		names.addActionListener(event -> applyOptions());
		columns.addActionListener(event -> applyOptions());
		viewpoint.addActionListener(event -> applyViewpoint());
		editViewpoints.addActionListener(event -> editViewpoints());
		search.addActionListener(event -> findNext());
		search.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
			@Override
			public void insertUpdate(final javax.swing.event.DocumentEvent event) {
				searchIndex = -1;
			}

			@Override
			public void removeUpdate(final javax.swing.event.DocumentEvent event) {
				searchIndex = -1;
			}

			@Override
			public void changedUpdate(final javax.swing.event.DocumentEvent event) {
				searchIndex = -1;
			}
		});
		canvas.moved = this::record;
		canvas.viewChanged = () -> {
			zoom.setText(Math.max(1, Math.round(canvas.scale() * 100)) + "%");
			showSelection();
		};
		canvas.connected = (child, parent) -> addForeignKey(child.box.table(), parent.box.table());
		canvas.opened = properties::editName;
		canvas.connectingChanged = () -> {
			connect.setSelected(canvas.isConnecting());
			if (canvas.isConnecting())
				status.setText("Click the referencing table, then the referenced table. Press Esc to stop.");
		};
		canvas.getInputMap().put(javax.swing.KeyStroke.getKeyStroke("DELETE"), "deleteTables");
		canvas.getActionMap().put("deleteTables", new AbstractAction() {
			private static final long serialVersionUID = 1L;

			@Override
			public void actionPerformed(final ActionEvent event) {
				deleteTable.doClick(0);
			}
		});
		shortcut("S", save);
		shortcut("shift S", saveAs);
		shortcut("Z", undo);
		shortcut("shift Z", redo);
		shortcut("Y", redo);
		shortcut("O", openFile);
		shortcut("0", fit);
		for (final var stroke : MenuShortcuts.of("F")) {
			getInputMap(WHEN_ANCESTOR_OF_FOCUSED_COMPONENT).put(stroke, "find");
		}
		getActionMap().put("find", new AbstractAction() {
			private static final long serialVersionUID = 1L;

			@Override
			public void actionPerformed(final ActionEvent event) {
				search.requestFocusInWindow();
				search.selectAll();
			}
		});
		update();
	}

	private static JToolBar bar(final JComponent... components) {
		final var bar = new JToolBar();
		bar.setFloatable(false);
		for (final JComponent component : components) {
			if (component == null) {
				bar.addSeparator();
				continue;
			}
			if (component instanceof JComboBox || component instanceof JTextField)
				component.setMaximumSize(component.getPreferredSize());
			bar.add(component);
		}
		return bar;
	}

	private void shortcut(final String keys, final JButton button) {
		for (final var stroke : MenuShortcuts.of(keys))
			getInputMap(WHEN_ANCESTOR_OF_FOCUSED_COMPONENT).put(stroke, keys);
		getActionMap().put(keys, new AbstractAction() {
			private static final long serialVersionUID = 1L;

			@Override
			public void actionPerformed(final ActionEvent event) {
				button.doClick(0);
			}
		});
	}

	void setPrompts(final DesignerPrompts prompts, final ProjectStore projectStore) {
		this.prompts = Objects.requireNonNull(prompts);
		this.projectStore = Objects.requireNonNull(projectStore);
	}

	DesignerDocument document() {
		return document;
	}

	boolean isBusy() {
		return cancelled != null;
	}

	boolean isDirty() {
		return document != null && document.isModified();
	}

	/** Asks when changes are not saved. */
	boolean canDiscardChanges() {
		if (!properties.commit())
			return false;
		return !isDirty() || prompts.confirm((document.editor().isModified() ? "The changes to " : "The table positions of ")
				+ document.name() + " are not saved. Discard them?", "Unsaved changes");
	}

	private void chooseProject() {
		final var chooser = new JFileChooser(folder == null ? null : folder.toFile());
		chooser.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
		chooser.setDialogTitle("Open project folder");
		if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION)
			openProject(new SqlappProject(chooser.getSelectedFile().toPath()), null);
	}

	private void chooseFile() {
		final Path file = prompts.chooseFile(folder);
		if (file != null)
			open(file);
	}

	/** @param project used for files that are opened or saved from now on */
	void setProject(final SqlappProject project) {
		this.project = project;
	}

	/**
	 * Opens the Schema of a project.
	 *
	 * @param level the chosen level, whose design opens without a question;
	 *              {@code null} to offer all files
	 */
	void openProject(final SqlappProject project, final String level) {
		if (isBusy())
			return;
		setProject(project);
		folder = project.folder();
		try {
			final var sources = project.sources().stream()
					.filter(source -> level == null || source.level().equals(level)).toList();
			if (sources.isEmpty()) {
				startProject(project);
				return;
			}
			final boolean only = sources.size() == 1
					|| level != null && !sources.isEmpty() && sources.getFirst().kind() == SqlappProject.Kind.DESIGN;
			final var source = only ? sources.getFirst() : prompts.chooseSource(sources);
			if (source == null)
				return;
			final Path design = project.designFile(source);
			if (source.kind() == SqlappProject.Kind.DESIGN || Files.exists(design)) {
				open(source.file());
				return;
			}
			final Boolean create = prompts.createDesign(source, design);
			// Ask about the open diagram before a file is created for the next one.
			if (create == null || create && !canDiscardChanges())
				return;
			if (create)
				load(project.createDesign(source));
			else
				open(source.file());
		} catch (final IOException e) {
			fail("The project cannot be opened", e);
		}
	}

	/** A project that uses other folders, or has no Schema yet. */
	private void startProject(final SqlappProject project) {
		Path file = rememberedFile(project);
		if (file == null || !Files.isRegularFile(file)) {
			final var start = prompts.startProject(project.folder());
			if (start == DesignerPrompts.Start.NEW && canDiscardChanges())
				createSchema(project);
			if (start != DesignerPrompts.Start.CHOOSE_FILE)
				return;
			file = prompts.chooseFile(project.folder());
			if (file == null)
				return;
			projectStore.put(project.folder(), ProjectStore.SCHEMA_FILE, file.toAbsolutePath().normalize().toString());
		}
		if (canDiscardChanges())
			load(file, project);
	}

	/** @return whether the design of this level is open */
	boolean showsDesign(final SqlappProject project, final String level) {
		return level != null && document != null
				&& project.schemaFile(SqlappProject.Kind.DESIGN, level).equals(document.file());
	}

	private Path rememberedFile(final SqlappProject project) {
		final String value = projectStore.get(project.folder(), ProjectStore.SCHEMA_FILE);
		try {
			return value == null ? null : Path.of(value);
		} catch (final java.nio.file.InvalidPathException e) {
			return null;
		}
	}

	private void createSchema(final SqlappProject project) {
		final Schema schema = prompts.newSchema();
		if (schema != null) {
			show(DesignerDocument.create(schema, project, options()));
			status.setText("New Schema " + schema.getName() + ". Use Add table to start.");
			update();
		}
	}

	/** Opens a file after asking about unsaved changes. */
	void open(final Path file) {
		if (!isBusy() && canDiscardChanges())
			load(file);
	}

	private void load(final Path file) {
		load(file, project != null && project.kind(file) != null ? project : null);
	}

	private void load(final Path file, final SqlappProject project) {
		final var options = options();
		folder = file.toAbsolutePath().getParent();
		run("Opening " + file.getFileName() + "\u2026",
				isCancelled -> DesignerDocument.open(file, project, options, isCancelled), this::show, "The file cannot be opened");
	}

	private void show(final DesignerDocument opened) {
		document = opened;
		opened.editor().changed = this::changed;
		canvas.setConnecting(false);
		renamesDeclined = false;
		shownRenameProblems = List.of();
		searchIndex = -1;
		updating = true;
		viewpoint.removeAllItems();
		viewpoint.addItem(ALL_TABLES);
		opened.viewpoints().keySet().forEach(viewpoint::addItem);
		viewpoint.setMaximumSize(viewpoint.getPreferredSize());
		updating = false;
		// The names or columns may have been changed while the file was read.
		if (!opened.diagram().options().equals(options()))
			opened.diagram().setOptions(options());
		canvas.setModel(opened.diagram());
		canvas.requestFocusInWindow();
		status.setText(opened.problems().isEmpty()
				? opened.diagram().size() + " tables, " + opened.diagram().edges().size() + " relations"
				: String.join(" ", opened.problems()));
		status.setToolTipText(opened.problems().isEmpty() ? null : String.join(" ", opened.problems()));
	}

	private DiagramModel.Options options() {
		return new DiagramModel.Options(names.getSelectedIndex() == 1 ? NameMode.LOGICAL : NameMode.NORMAL,
				columns.getSelectedIndex() == 1);
	}

	private void applyOptions() {
		if (document != null) {
			document.diagram().setOptions(options());
			canvas.repaint();
		}
	}

	private void applyViewpoint() {
		if (updating || document == null)
			return;
		document.diagram().show(viewpoint.getSelectedIndex() <= 0 ? null
				: document.viewpoints().get(viewpoint.getSelectedItem()));
		searchIndex = -1;
		canvas.fit();
	}

	private void arrangeAll() {
		if (document == null || isBusy())
			return;
		final var diagram = document.diagram();
		run("Arranging\u2026", diagram::arrangement, arranged -> {
			final var before = diagram.positions();
			diagram.setPositions(arranged);
			record(before);
			canvas.fit();
			status.setText("Arranged " + arranged.size() + " tables. Use Undo to restore the positions.");
		}, "The diagram cannot be arranged");
	}

	private void record(final Map<TableKey, Position> before) {
		final var diagram = document.diagram();
		final var after = diagram.positions();
		if (!before.equals(after))
			document.editor().moved("Move tables", () -> diagram.setPositions(after),
					() -> diagram.setPositions(before));
		update();
	}

	private void undo() {
		if (document != null && !isBusy() && properties.commit() && document.editor().canUndo())
			properties.replaceValues(() -> status.setText("Undone: " + document.editor().undo().label));
	}

	private void redo() {
		if (document != null && !isBusy() && properties.commit() && document.editor().canRedo())
			properties.replaceValues(() -> status.setText("Redone: " + document.editor().redo().label));
	}

	/** Shows the model after a change, an undo or a redo. */
	private void changed(final Set<Table> tables) {
		final var diagram = document.diagram();
		// Names are the keys of the selection, so it is kept by table.
		final List<Table> selected = selectedTables();
		if (!tables.isEmpty())
			diagram.refresh(document.editor().tables(), tables,
					canvas.toDiagram(new java.awt.Point(canvas.getWidth() / 2, canvas.getHeight() / 3)));
		canvas.select(selected.stream().map(diagram::node).filter(Objects::nonNull).map(node -> node.key).toList());
		update();
	}

	private List<Table> selectedTables() {
		return canvas.selection().stream().map(document.diagram()::node).filter(Objects::nonNull)
				.map(node -> node.box.table()).toList();
	}

	private void showSelection() {
		if (document == null)
			return;
		final var selected = selectedTables();
		properties.show(document.editor(), selected.size() == 1 ? selected.getFirst() : null, selected.size());
		deleteTable.setEnabled(!selected.isEmpty() && !isBusy());
	}

	/**
	 * Runs a change of the model.
	 *
	 * @return false when it was refused; the reason is shown
	 */
	private boolean edit(final Runnable change) {
		if (document == null || isBusy())
			return false;
		try {
			status.setText(" ");
			status.setToolTipText(null);
			change.run();
			return true;
		} catch (final IllegalArgumentException e) {
			getToolkit().beep();
			fail("Not changed", e);
			return false;
		}
	}

	private void addTable() {
		if (!properties.commit())
			return;
		final var editor = document.editor();
		final var schemas = editor.schemas();
		if (schemas.isEmpty()) {
			status.setText("The Catalog has no Schema for a table.");
			return;
		}
		final var selected = selectedTables();
		final Schema schema = selected.size() == 1 ? selected.getFirst().getSchema()
				: schemas.size() == 1 ? schemas.getFirst() : prompts.chooseSchema(schemas);
		if (schema == null)
			return;
		final String name = prompts.tableName(SchemaEditor.newTableName(schema));
		if (name == null)
			return;
		edit(() -> {
			final Table table = editor.addTable(schema, name);
			canvas.select(document.diagram().node(table).key);
			status.setText("Added " + table.getName() + ". Add its columns in the panel on the right.");
		});
	}

	private void deleteTables() {
		final var selected = selectedTables();
		if (selected.isEmpty() || !properties.commit())
			return;
		edit(() -> {
			final var editor = document.editor();
			final List<String> dependents = selected.stream()
					.flatMap(table -> editor.dependents(table).describe().stream()).distinct().toList();
			if (!dependents.isEmpty() && !confirmDependents(dependents))
				return;
			editor.deleteTables(selected);
			status.setText("Deleted " + (selected.size() == 1 ? selected.getFirst().getName() : selected.size() + " tables")
					+ "." + sqlText(selected.stream().map(Table::getName).toList()));
		});
	}

	private boolean confirmDependents(final List<String> dependents) {
		final int shown = Math.min(15, dependents.size());
		return prompts.confirm("These objects use it and are deleted too:\n\n"
				+ String.join("\n", dependents.subList(0, shown))
				+ (shown < dependents.size() ? "\nand " + (dependents.size() - shown) + " more" : "") + "\n\nDelete all?",
				"Delete");
	}

	/** @return a hint about SQL that still has the names */
	private String sqlText(final Collection<String> names) {
		final List<String> objects = names.stream().flatMap(name -> document.editor().sqlTextWith(name).stream())
				.distinct().toList();
		if (objects.isEmpty())
			return "";
		return " SQL text is not changed; check " + String.join(", ", objects.subList(0, Math.min(5, objects.size())))
				+ (objects.size() > 5 ? " and " + (objects.size() - 5) + " more." : ".");
	}

	@Override
	public void renameTable(final Table table, final String name) {
		final String before = table.getName();
		edit(() -> {
			document.editor().renameTable(table, name);
			if (!before.equals(table.getName()))
				status.setText("Renamed " + before + " to " + table.getName() + "." + sqlText(List.of(before))
						+ (document.project() == null ? ""
								: " Also check logical foreign key, dictionary and generator files that name it."));
		});
	}

	@Override
	public void renameColumn(final Column column, final String name) {
		final String before = column.getName();
		document.editor().renameColumn(column, name);
		if (!before.equals(column.getName()))
			status.setText("Renamed " + before + " to " + column.getName() + "." + sqlText(List.of(before)));
	}

	@Override
	public void deleteColumns(final List<Column> columns) {
		edit(() -> {
			final var dependents = document.editor().dependents(columns);
			if (!dependents.isEmpty() && !confirmDependents(dependents.describe()))
				return;
			final List<String> names = columns.stream().map(Column::getName).toList();
			document.editor().deleteColumns(columns);
			status.setText("Deleted " + String.join(", ", names) + "." + sqlText(names));
		});
	}

	@Override
	public void addForeignKey(final Table table) {
		addForeignKey(table, null);
	}

	private void addForeignKey(final Table child, final Table parent) {
		if (isBusy() || !properties.commit())
			return;
		final var choice = prompts.foreignKey(document.editor(), child, parent, null);
		if (choice != null)
			edit(() -> document.editor().addForeignKey(child, choice.parent(), choice.key()));
	}

	@Override
	public void editForeignKey(final ForeignKeyConstraint key) {
		if (key.getRelatedTable() == null) {
			status.setText("The referenced table " + key.getRelatedTableName() + " is not in the Schema.");
			return;
		}
		final var choice = prompts.foreignKey(document.editor(), key.getTable(), key.getRelatedTable(), key);
		if (choice != null)
			edit(() -> document.editor().changeForeignKey(key, choice.key()));
	}

	@Override
	public void addIndex(final Table table) {
		if (isBusy() || !properties.commit())
			return;
		final var spec = prompts.index(document.editor(), table, null);
		if (spec != null)
			edit(() -> document.editor().addIndex(table, spec));
	}

	@Override
	public void editIndex(final Index index) {
		if (isBusy() || !properties.commit())
			return;
		final var spec = prompts.index(document.editor(), index.getTable(), index);
		if (spec != null)
			edit(() -> document.editor().changeIndex(index, spec));
	}

	@Override
	public void addUniqueConstraint(final Table table) {
		if (isBusy() || !properties.commit())
			return;
		final var spec = prompts.uniqueConstraint(document.editor(), table, null);
		if (spec != null)
			edit(() -> document.editor().addUniqueConstraint(table, spec));
	}

	@Override
	public void editUniqueConstraint(final UniqueConstraint constraint) {
		if (isBusy() || !properties.commit())
			return;
		final var spec = prompts.uniqueConstraint(document.editor(), constraint.getTable(), constraint);
		if (spec != null)
			edit(() -> document.editor().changeUniqueConstraint(constraint, spec));
	}

	@Override
	public void addCheckConstraint(final Table table) {
		if (isBusy() || !properties.commit())
			return;
		final var spec = prompts.checkConstraint(document.editor(), table, null);
		if (spec != null)
			edit(() -> document.editor().addCheckConstraint(table, spec));
	}

	@Override
	public void editCheckConstraint(final CheckConstraint constraint) {
		if (isBusy() || !properties.commit())
			return;
		final var spec = prompts.checkConstraint(document.editor(), constraint.getTable(), constraint);
		if (spec != null)
			edit(() -> document.editor().changeCheckConstraint(constraint, spec));
	}

	private void editViewpoints() {
		if (document == null || isBusy() || !properties.commit() || !document.canEditViewpoints())
			return;
		try {
			final var existing = document.viewpointDefinitions();
			final var edited = prompts.viewpoints(existing, document.editor().tables());
			if (edited == null)
				return;
			if (document.isViewpointsChangedOnDisk() && !prompts.confirm(
					"viewpoint.yaml was changed on disk since it was opened. Replace it?", "Viewpoint file changed"))
				return;
			final Object previous = viewpoint.getSelectedItem();
			document.saveViewpoints(edited);
			updating = true;
			viewpoint.removeAllItems();
			viewpoint.addItem(ALL_TABLES);
			document.viewpoints().keySet().forEach(viewpoint::addItem);
			if (previous != null && document.viewpoints().containsKey(previous))
				viewpoint.setSelectedItem(previous);
			else
				viewpoint.setSelectedIndex(0);
			viewpoint.setMaximumSize(viewpoint.getPreferredSize());
			updating = false;
			applyViewpoint();
			status.setText("Saved " + document.project().path(SqlappProject.Item.VIEWPOINTS));
		} catch (final IOException e) {
			fail("The viewpoints cannot be saved", e);
		}
	}

	private void check() {
		if (!properties.commit())
			return;
		final var problems = document.editor().problems();
		if (problems.isEmpty())
			status.setText("No incomplete definitions were found.");
		else
			prompts.show(problems.size() + " incomplete definition(s). They can still be saved.", problems);
	}

	private void findNext() {
		if (document == null)
			return;
		final var found = document.diagram().search(search.getText());
		if (found.isEmpty()) {
			status.setText("No table or column contains \"" + search.getText().strip() + "\".");
			return;
		}
		searchIndex = (searchIndex + 1) % found.size();
		canvas.reveal(found.get(searchIndex));
		status.setText("Match " + (searchIndex + 1) + " of " + found.size() + ": " + found.get(searchIndex).key);
	}

	/** Saves the Schema XML when it was changed, and the positions. */
	void save() {
		if (document == null || isBusy() || !properties.commit())
			return;
		if (document.file() == null) {
			saveAs();
			return;
		}
		if (!document.editor().isModified()) {
			if (saveLayout())
				saveRenames();
			update();
			return;
		}
		final Path file = document.file();
		try {
			if (!confirmOrigin(file) || document.isChangedOnDisk() && !prompts.confirm(
					file.getFileName() + " was changed on disk since it was opened. Replace it?", "Schema XML changed"))
				return;
			final byte[] content = document.content();
			if (document.isReviewed() || !Files.exists(file)) {
				write(file, content);
				return;
			}
			run("Comparing with " + file.getFileName() + "\u2026", isCancelled -> SaveReview.of(file, content),
					review -> {
						if (prompts.review(review))
							write(file, content);
						else
							status.setText("Not saved.");
					}, "The changes cannot be compared with the file");
		} catch (final IOException e) {
			fail("The Schema cannot be saved", e);
		}
	}

	private void saveAs() {
		if (document == null || isBusy() || !properties.commit())
			return;
		final var project = document.project();
		final Path directory = project != null ? project.path(SqlappProject.Item.DESIGN)
				: document.file() != null ? document.file().getParent()
						: folder != null ? folder : Path.of(System.getProperty("user.home"));
		final Path file = prompts.chooseSaveFile(directory.resolve(document.proposedFileName()));
		if (file == null || !confirmOrigin(file))
			return;
		try {
			write(file, document.content());
		} catch (final IOException e) {
			fail("The Schema cannot be saved", e);
		}
	}

	/** The baseline and an export have another purpose than a design. */
	private boolean confirmOrigin(final Path file) {
		final var owner = project != null && project.kind(file) != null ? project : SqlappProject.containing(file);
		final var kind = owner == null ? null : owner.kind(file);
		if (kind == SqlappProject.Kind.LATEST)
			return prompts.confirm("The next export from the database replaces " + file
					+ ".\nUse Save as to store a design in schemas/design. Save here anyway?", "Save in latest");
		return kind != SqlappProject.Kind.BASELINE || prompts.confirm(file
				+ " is the state to compare with. After saving, the changes no longer show up as a difference."
				+ "\nUse Save as to store a design in schemas/design. Save here anyway?", "Save in baseline");
	}

	private void write(final Path file, final byte[] content) {
		try {
			document.saveSchema(file, content);
		} catch (final IOException e) {
			fail("The Schema cannot be saved", e);
			return;
		}
		folder = document.file().getParent();
		boolean layoutSaved = true;
		// Without a layout file, a changed Schema could be arranged differently next time.
		if (document.isPositionsModified() || !Files.exists(LayoutFile.of(document.file())))
			layoutSaved = saveLayout();
		if (layoutSaved)
			status.setText("Saved " + document.file());
		saveRenames();
		updateViewpoints();
		update();
	}

	/** Stores what was renamed since the baseline, for the comparison and generateDiffSql. */
	private void saveRenames() {
		final String saved = status.getText();
		if (!followBaseline()) {
			status.setText(saved + ". " + status.getText());
			return;
		}
		if (!status.getText().equals(saved))
			status.setText(saved + ". " + status.getText());
		final var state = document.renames();
		if (state == null)
			return;
		if (!state.problems().isEmpty() && !state.problems().equals(shownRenameProblems))
			prompts.show("Renames that cannot be declared", state.problems());
		shownRenameProblems = state.problems();
		if (!state.storable() || renamesDeclined || !document.isRenamesFileOutdated(state.declarations()))
			return;
		final Path file = DesignerDocument.renamesFile(document.file());
		try {
			if (!Files.exists(file)) {
				final String unsupported = state.declarations().tables().isEmpty() || document.supportsTableRename() ? ""
						: "\n\nsqlapp cannot generate table renames for this database. The comparison stops with an"
								+ " error instead of dropping the table; rename it with your own SQL.";
				if (!prompts.confirm("Record the renames in " + file.getFileName()
						+ "?\nWithout it, a comparison shows a renamed table or column as DROP and ADD." + unsupported,
						"Record renames")) {
					renamesDeclined = true;
					return;
				}
			} else if (document.isRenamesFileChangedOnDisk() && !prompts.confirm(
					file.getFileName() + " was changed on disk since it was opened. Replace it?",
					"Rename file changed"))
				return;
			document.saveRenames(state.declarations());
			status.setText(status.getText() + ", and the renames in " + file.getFileName());
		} catch (final IOException e) {
			fail("The Schema was saved, but the renames were not", e);
		}
	}

	/** The baseline was replaced, for example after a migration was applied. */
	void baselineChanged() {
		// While work is running, the next save or comparison notices the new file.
		if (document != null && !isBusy())
			followBaseline();
	}

	/** @return whether the renames belong to the present baseline */
	private boolean followBaseline() {
		try {
			if (!document.isBaselineChanged())
				return true;
			final boolean modified = document.isModified();
			document.refreshBaseline();
			if (document.baselineProblem() != null) {
				status.setText(document.baselineProblem());
				status.setToolTipText(document.baselineProblem());
				return false;
			}
			askBaselineNames();
			status.setText("The baseline was replaced. Renames are now recorded from the new baseline.");
			removeFinishedRenames(modified);
			update();
			return true;
		} catch (final IOException e) {
			fail("The new baseline cannot be read", e);
			return false;
		}
	}

	private void askBaselineNames() {
		final Set<Object> asked = SchemaEditor.identitySet();
		boolean more = true;
		while (more) {
			more = false;
			for (final var question : document.renameQuestions()) {
				if (!asked.add(question.object()))
					continue;
				final String name = prompts.baselineName(question.label(), question.names());
				if (name != null)
					document.answer(question, name.isEmpty() ? null : name);
				// The name of a table decides what is asked about its columns.
				more = true;
				break;
			}
		}
	}

	private void removeFinishedRenames(final boolean modified) throws IOException {
		final var finished = document.renameEntries().stream().filter(DesignerRenames.Entry::done).toList();
		if (finished.isEmpty())
			return;
		final Path file = DesignerDocument.renamesFile(document.file());
		if (!prompts.confirm("The new baseline has these renames:\n\n"
				+ String.join("\n", finished.stream().map(DesignerRenames.Entry::toString).toList())
				+ "\n\nRemove them from " + file.getFileName() + "?", "Finished renames"))
			return;
		document.removeRenameEntries(finished);
		final var state = document.renames();
		// Unsaved changes of the Schema are not in the file yet; Save stores both.
		if (!modified && state.storable() && !document.isRenamesFileChangedOnDisk()) {
			document.saveRenames(state.declarations());
			status.setText(status.getText() + " Finished entries were removed from " + file.getFileName() + ".");
		}
	}

	private void showRenames() {
		if (!properties.commit() || !followBaseline())
			return;
		askBaselineNames();
		final var state = document.renames();
		if (state == null) {
			status.setText(document.problems().stream().filter(problem -> problem.contains("not recorded")).findFirst()
					.orElse("There is nothing to compare names with. Renames are recorded for a design with a baseline."));
			return;
		}
		final var entries = document.renameEntries();
		final List<String> current = new java.util.ArrayList<>();
		state.declarations().tables().declarations().stream()
				.filter(declaration -> entries.stream().noneMatch(entry -> entry.declaration().equals(declaration)))
				.forEach(declaration -> current.add("Table " + declaration));
		state.declarations().columns().declarations().stream()
				.filter(declaration -> entries.stream().noneMatch(entry -> entry.declaration().equals(declaration)))
				.forEach(declaration -> current.add("Column " + declaration));
		current.addAll(state.problems());
		if (current.isEmpty())
			current.add("No renames.");
		final var removed = prompts.renames(current, entries);
		if (!removed.isEmpty()) {
			document.removeRenameEntries(removed);
			status.setText("Removed " + removed.size() + " entries. Save to change the rename file.");
			update();
		}
	}

	private void compareWithBaseline() {
		if (!properties.commit() || !followBaseline())
			return;
		if (document.file() == null || document.isModified()) {
			status.setText("Save the Schema first; the comparison reads the files.");
			return;
		}
		final Path baseline = document.baselineFile();
		final Path renamesFile = DesignerDocument.renamesFile(document.file());
		if (!comparison.open(baseline != null && Files.exists(baseline) ? baseline : null, document.file(),
				Files.exists(renamesFile) ? renamesFile : null))
			status.setText("The comparison is busy. Try again after it finishes.");
	}

	private void updateViewpoints() {
		final var renames = document.renamedViewpointReferences();
		final var deleted = document.deletedViewpointReferences();
		if (!renames.isEmpty()) {
			final var lines = renames.entrySet().stream().map(entry -> entry.getKey() + " \u2192 " + entry.getValue())
					.toList();
			if (prompts.confirm("The viewpoint file of the project has the old names of renamed tables:\n\n"
					+ String.join("\n", lines) + "\n\nChange them? Comments in that file are not kept.",
					"Update viewpoints")) {
				try {
					document.renameViewpointReferences(renames);
				} catch (final IOException e) {
					fail("The Schema was saved, but the viewpoints were not updated", e);
					return;
				}
			}
		}
		if (!deleted.isEmpty())
			status.setText(status.getText() + ". The viewpoint file still names deleted tables: "
					+ String.join(", ", deleted));
	}

	/** @return whether the positions are stored */
	boolean saveLayout() {
		final Path layout = LayoutFile.of(document.file());
		try {
			if (document.isLayoutUnreadable()) {
				if (!prompts.confirm(layout.getFileName() + " could not be read. Replace it with the current positions?",
						"Replace layout file"))
					return false;
			} else if (document.isLayoutChangedOnDisk() && !prompts.confirm(
					layout.getFileName() + " was changed on disk since it was opened. Replace it?",
					"Layout file changed"))
				return false;
			document.saveLayout();
			status.setText("Saved " + layout);
			update();
			return true;
		} catch (final IOException e) {
			fail("The layout cannot be saved", e);
			return false;
		}
	}

	private <T> void run(final String message, final Task<T> task, final Consumer<T> finished, final String failure) {
		final var stop = new AtomicBoolean();
		cancelled = stop;
		status.setText(message);
		status.setToolTipText(null);
		update();
		new SwingWorker<T, Void>() {
			@Override
			protected T doInBackground() throws Exception {
				return task.run(stop::get);
			}

			@Override
			protected void done() {
				cancelled = null;
				try {
					final T result = get();
					// Cancelled after the last check: keep what is shown.
					if (stop.get())
						status.setText("Cancelled.");
					else
						finished.accept(result);
				} catch (final ExecutionException e) {
					if (e.getCause() instanceof CancellationException)
						status.setText("Cancelled.");
					else
						fail(failure, e.getCause());
				} catch (final InterruptedException e) {
					Thread.currentThread().interrupt();
				} finally {
					update();
				}
			}
		}.execute();
	}

	/** Stops the running work; the diagram stays as it was. */
	void cancelTask() {
		if (cancelled != null)
			cancelled.set(true);
	}

	private void fail(final String message, final Throwable cause) {
		final String reason = cause.getMessage() == null ? cause.getClass().getSimpleName() : cause.getMessage();
		status.setText(message + ": " + reason);
		status.setToolTipText(reason);
	}

	private void update() {
		final boolean ready = document != null && !isBusy();
		openProject.setEnabled(!isBusy());
		openFile.setEnabled(!isBusy());
		newSchema.setEnabled(!isBusy());
		for (final var component : List.of(save, saveAs, addTable, connect, check, renames, properties))
			component.setEnabled(ready);
		compare.setEnabled(ready && comparison != null);
		deleteTable.setEnabled(ready && !canvas.selection().isEmpty());
		arrange.setEnabled(ready && document.diagram().size() > 0);
		undo.setEnabled(ready && document.editor().canUndo());
		redo.setEnabled(ready && document.editor().canRedo());
		undo.setToolTipText(document == null ? null : document.editor().undoLabel());
		redo.setToolTipText(document == null ? null : document.editor().redoLabel());
		for (final var component : List.of(zoomOut, zoomIn, fit, names, columns, viewpoint, search))
			component.setEnabled(ready);
		editViewpoints.setEnabled(ready && document.canEditViewpoints());
		canvas.setEnabled(ready);
		cancel.setVisible(isBusy());
		title.accept(document == null ? null
				: (isDirty() ? "*" : "") + document.name()
						+ (document.file() == null ? "" : " - " + document.file().getParent()));
	}
}
