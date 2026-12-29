/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.swing.designer;

import java.awt.BorderLayout;
import java.awt.event.ActionEvent;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Objects;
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
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.JToolBar;
import javax.swing.SwingWorker;
import javax.swing.filechooser.FileNameExtensionFilter;

import dev.sqlapp.elk.NameMode;
import dev.sqlapp.swing.MenuShortcuts;
import dev.sqlapp.swing.designer.LayoutFile.Position;

/** Opens a Schema XML file as a diagram and stores the table positions. */
final class DesignerPanel extends JPanel {
	private static final long serialVersionUID = 1L;
	private static final int HISTORY = 100;
	private static final String ALL_TABLES = "All tables";

	/** Work outside the event thread; the argument tells whether it was cancelled. */
	@FunctionalInterface
	interface Task<T> {
		T run(BooleanSupplier cancelled) throws Exception;
	}

	/** Questions to the user; replaced in tests. */
	interface Prompts {
		boolean confirm(String message, String title);

		DesignerProject.Source chooseSource(List<DesignerProject.Source> sources);

		/** @return true to copy to the design folder, false to view, null to cancel */
		Boolean createDesign(DesignerProject.Source source, Path design);
	}

	final DiagramCanvas canvas = new DiagramCanvas();
	final JButton openProject = new JButton("Open project\u2026");
	final JButton openFile = new JButton("Open file\u2026");
	final JButton save = new JButton("Save layout");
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
	final JTextField search = new JTextField(16);
	final JLabel status = new JLabel("Open a project folder or a Schema XML file.");
	final JLabel zoom = new JLabel("100%");

	private transient Prompts prompts = new Dialogs();
	private transient DesignerDocument document;
	private transient String layoutFingerprint;
	private transient boolean overwriteUnreadable;
	private transient Map<TableKey, Position> savedPositions = Map.of();
	private final transient Deque<Map<TableKey, Position>> undoStack = new ArrayDeque<>();
	private final transient Deque<Map<TableKey, Position>> redoStack = new ArrayDeque<>();
	private transient AtomicBoolean cancelled;
	private transient Path folder;
	private int searchIndex = -1;
	private boolean updating;
	/** Receives the title when another file is opened or its state changes. */
	transient Consumer<String> title = text -> {
	};

	DesignerPanel() {
		super(new BorderLayout());
		final var files = bar(openProject, openFile, save, null, undo, redo, arrange, null, zoomOut, zoomIn, fit, zoom);
		final var view = bar(viewpoint, names, columns, null, new JLabel("Search "), search);
		final var bars = new JPanel(new BorderLayout());
		bars.add(files, BorderLayout.NORTH);
		bars.add(view, BorderLayout.SOUTH);
		add(bars, BorderLayout.NORTH);
		add(canvas, BorderLayout.CENTER);
		final var bottom = new JPanel(new BorderLayout(8, 0));
		bottom.setBorder(BorderFactory.createEmptyBorder(4, 8, 4, 8));
		bottom.add(status, BorderLayout.CENTER);
		bottom.add(cancel, BorderLayout.EAST);
		add(bottom, BorderLayout.SOUTH);
		javax.swing.ToolTipManager.sharedInstance().registerComponent(canvas);

		openProject.setToolTipText("Open a Gradle project folder with schemas/design, baseline or latest");
		openFile.setToolTipText("Open one Schema XML file");
		save.setToolTipText("Save the table positions beside the Schema XML file");
		arrange.setToolTipText("Arrange all shown tables again; this can be undone");
		viewpoint.setToolTipText("Show only the tables of a viewpoint of the project");
		search.setToolTipText("Table or column name; press Enter for the next match");
		zoomOut.setToolTipText("Zoom out (Ctrl or Cmd with the mouse wheel)");
		zoomIn.setToolTipText("Zoom in (Ctrl or Cmd with the mouse wheel)");
		fit.setToolTipText("Show the whole diagram");
		viewpoint.getAccessibleContext().setAccessibleName("Viewpoint");
		names.getAccessibleContext().setAccessibleName("Names");
		columns.getAccessibleContext().setAccessibleName("Columns");
		search.getAccessibleContext().setAccessibleName("Search");

		openProject.addActionListener(event -> chooseProject());
		openFile.addActionListener(event -> chooseFile());
		save.addActionListener(event -> saveLayout());
		undo.addActionListener(event -> undo(undoStack, redoStack));
		redo.addActionListener(event -> undo(redoStack, undoStack));
		arrange.addActionListener(event -> arrangeAll());
		cancel.addActionListener(event -> cancelTask());
		zoomOut.addActionListener(event -> canvas.zoom(1 / 1.25));
		zoomIn.addActionListener(event -> canvas.zoom(1.25));
		fit.addActionListener(event -> canvas.fit());
		names.addActionListener(event -> applyOptions());
		columns.addActionListener(event -> applyOptions());
		viewpoint.addActionListener(event -> applyViewpoint());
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
		canvas.viewChanged = () -> zoom.setText(Math.max(1, Math.round(canvas.scale() * 100)) + "%");
		shortcut("S", save);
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

	void setPrompts(final Prompts prompts) {
		this.prompts = Objects.requireNonNull(prompts);
	}

	DesignerDocument document() {
		return document;
	}

	boolean isBusy() {
		return cancelled != null;
	}

	boolean isDirty() {
		return document != null && !document.diagram().positions().equals(savedPositions);
	}

	/** Asks when positions are not saved. */
	boolean canDiscardChanges() {
		return !isDirty() || prompts.confirm("The table positions of " + document.input().file().getFileName()
				+ " are not saved. Discard them?", "Unsaved layout");
	}

	private void chooseProject() {
		final var chooser = new JFileChooser(folder == null ? null : folder.toFile());
		chooser.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
		chooser.setDialogTitle("Open project folder");
		if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION)
			openProject(chooser.getSelectedFile().toPath());
	}

	private void chooseFile() {
		final var chooser = new JFileChooser(folder == null ? null : folder.toFile());
		chooser.setFileFilter(new FileNameExtensionFilter("Schema XML", "xml"));
		if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION)
			open(chooser.getSelectedFile().toPath());
	}

	void openProject(final Path directory) {
		if (isBusy())
			return;
		folder = directory;
		final var project = new DesignerProject(directory);
		try {
			final var sources = project.sources();
			if (sources.isEmpty()) {
				status.setText("No Schema XML in schemas/design, schemas/baseline or schemas/latest of " + directory
						+ ". Use Open file for another location.");
				return;
			}
			final var source = sources.size() == 1 ? sources.getFirst() : prompts.chooseSource(sources);
			if (source == null)
				return;
			final Path design = project.designFile(source);
			if (source.kind() == DesignerProject.Kind.DESIGN || Files.exists(design)) {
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

	/** Opens a file after asking about unsaved positions. */
	void open(final Path file) {
		if (!isBusy() && canDiscardChanges())
			load(file);
	}

	private void load(final Path file) {
		final var options = options();
		folder = file.toAbsolutePath().getParent();
		run("Opening " + file.getFileName() + "\u2026",
				isCancelled -> DesignerDocument.open(file, options, isCancelled), this::show, "The file cannot be opened");
	}

	private void show(final DesignerDocument opened) {
		document = opened;
		layoutFingerprint = opened.layoutFingerprint();
		overwriteUnreadable = false;
		savedPositions = opened.diagram().positions();
		undoStack.clear();
		redoStack.clear();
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
		if (!before.equals(document.diagram().positions())) {
			undoStack.push(before);
			if (undoStack.size() > HISTORY)
				undoStack.removeLast();
			redoStack.clear();
		}
		update();
	}

	private void undo(final Deque<Map<TableKey, Position>> from, final Deque<Map<TableKey, Position>> to) {
		if (from.isEmpty())
			return;
		to.push(document.diagram().positions());
		document.diagram().setPositions(from.pop());
		canvas.repaint();
		update();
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

	/** @return whether the positions are stored */
	boolean saveLayout() {
		if (document == null || isBusy())
			return false;
		final Path file = document.layoutFile();
		try {
			if (document.layoutUnreadable() && !overwriteUnreadable) {
				if (!prompts.confirm(file.getFileName() + " could not be read. Replace it with the current positions?",
						"Replace layout file"))
					return false;
			} else if (!Objects.equals(layoutFingerprint, LayoutFile.fingerprint(file)) && !prompts.confirm(
					file.getFileName() + " was changed on disk since it was opened. Replace it?", "Layout file changed"))
				return false;
			layoutFingerprint = LayoutFile.write(file, document.diagram().storedPositions());
			overwriteUnreadable = true;
			savedPositions = document.diagram().positions();
			status.setText("Saved " + file);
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
		save.setEnabled(ready);
		arrange.setEnabled(ready && document.diagram().size() > 0);
		undo.setEnabled(ready && !undoStack.isEmpty());
		redo.setEnabled(ready && !redoStack.isEmpty());
		for (final var component : List.of(zoomOut, zoomIn, fit, names, columns, viewpoint, search))
			component.setEnabled(ready);
		canvas.setEnabled(ready);
		cancel.setVisible(isBusy());
		title.accept(document == null ? null
				: (isDirty() ? "*" : "") + document.input().file().getFileName() + " - "
						+ document.input().file().getParent());
	}

	private final class Dialogs implements Prompts {
		@Override
		public boolean confirm(final String message, final String title) {
			return JOptionPane.showConfirmDialog(DesignerPanel.this, message, title, JOptionPane.YES_NO_OPTION,
					JOptionPane.WARNING_MESSAGE) == JOptionPane.YES_OPTION;
		}

		@Override
		public DesignerProject.Source chooseSource(final List<DesignerProject.Source> sources) {
			return (DesignerProject.Source) JOptionPane.showInputDialog(DesignerPanel.this, "Schema to open:",
					"Open project", JOptionPane.QUESTION_MESSAGE, null, sources.toArray(), sources.getFirst());
		}

		@Override
		public Boolean createDesign(final DesignerProject.Source source, final Path design) {
			final Object[] choices = { "Create design", "View only", "Cancel" };
			final int answer = JOptionPane.showOptionDialog(DesignerPanel.this,
					"There is no design for this Schema yet.\nCopy " + source.file().getFileName() + " to\n" + design
							+ " and open the copy?",
					"Open project", JOptionPane.DEFAULT_OPTION, JOptionPane.QUESTION_MESSAGE, null, choices, choices[0]);
			return answer == 0 ? Boolean.TRUE : answer == 1 ? Boolean.FALSE : null;
		}
	}
}
