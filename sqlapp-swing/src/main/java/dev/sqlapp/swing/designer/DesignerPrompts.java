/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.swing.designer;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.GridLayout;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import javax.swing.JComboBox;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTabbedPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.filechooser.FileNameExtensionFilter;

import dev.sqlapp.data.schemas.CheckConstraint;
import dev.sqlapp.data.schemas.ForeignKeyConstraint;
import dev.sqlapp.data.schemas.Index;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.UniqueConstraint;
import dev.sqlapp.data.schemas.viewpoint.SchemaViewpoint;
import dev.sqlapp.swing.project.SqlappProject;

/** Questions of the designer to the user; replaced in tests. */
interface DesignerPrompts {
	/** What to do with a project without Schema XML in the usual folders. */
	enum Start {
		NEW, CHOOSE_FILE
	}

	boolean confirm(String message, String title);

	void show(String title, List<String> lines);

	SqlappProject.Source chooseSource(List<SqlappProject.Source> sources);

	/** @return true to copy to the design folder, false to view, null to cancel */
	Boolean createDesign(SqlappProject.Source source, Path design);

	/** @return null to cancel */
	Start startProject(Path project);

	Path chooseFile(Path folder);

	/** @return the file to write, or null; replacing a file is confirmed */
	Path chooseSaveFile(Path proposal);

	/** @return the Schema with its product, or null */
	Schema newSchema();

	Schema chooseSchema(List<Schema> schemas);

	String tableName(String proposal);

	/** @return whether to save */
	boolean review(SaveReview review);

	/** @return entries of the rename file to remove */
	List<DesignerRenames.Entry> renames(List<String> current, List<DesignerRenames.Entry> entries);

	/**
	 * Asks for the name of a table or column in a new baseline.
	 *
	 * @return one of the names, an empty text for a new object, or null to decide
	 *         later
	 */
	String baselineName(String object, List<String> names);

	/** @return the settings, or null */
	ForeignKeyPanel.Choice foreignKey(SchemaEditor editor, Table child, Table parent, ForeignKeyConstraint existing);

	/** @return index settings, or null */
	SchemaEditor.IndexSpec index(SchemaEditor editor, Table table, Index existing);

	/** @return unique constraint settings, or null */
	SchemaEditor.UniqueSpec uniqueConstraint(SchemaEditor editor, Table table, UniqueConstraint existing);

	/** @return check constraint settings, or null */
	SchemaEditor.CheckSpec checkConstraint(SchemaEditor editor, Table table, CheckConstraint existing);

	/** @return edited viewpoints, or null */
	List<SchemaViewpoint> viewpoints(List<SchemaViewpoint> existing, List<Table> tables);

	/** Dialogs on the desktop. */
	final class Dialogs implements DesignerPrompts {
		private static final String NO_PRODUCT = "(not specified)";
		private final Component owner;

		Dialogs(final Component owner) {
			this.owner = owner;
		}

		@Override
		public boolean confirm(final String message, final String title) {
			return JOptionPane.showConfirmDialog(owner, message, title, JOptionPane.YES_NO_OPTION,
					JOptionPane.WARNING_MESSAGE) == JOptionPane.YES_OPTION;
		}

		@Override
		public void show(final String title, final List<String> lines) {
			JOptionPane.showMessageDialog(owner, text(lines, 18), title, JOptionPane.INFORMATION_MESSAGE);
		}

		private static JScrollPane text(final List<String> lines, final int rows) {
			final var area = new JTextArea(String.join("\n", lines), rows, 90);
			area.setEditable(false);
			area.setFont(new Font(Font.MONOSPACED, Font.PLAIN, area.getFont().getSize()));
			area.setCaretPosition(0);
			return new JScrollPane(area);
		}

		@Override
		public SqlappProject.Source chooseSource(final List<SqlappProject.Source> sources) {
			return (SqlappProject.Source) JOptionPane.showInputDialog(owner, "Schema to open:", "Open project",
					JOptionPane.QUESTION_MESSAGE, null, sources.toArray(), sources.getFirst());
		}

		@Override
		public Boolean createDesign(final SqlappProject.Source source, final Path design) {
			final Object[] choices = { "Create design", "View only", "Cancel" };
			final int answer = JOptionPane.showOptionDialog(owner,
					"There is no design for this Schema yet.\nCopy " + source.file().getFileName() + " to\n" + design
							+ " and open the copy?",
					"Open project", JOptionPane.DEFAULT_OPTION, JOptionPane.QUESTION_MESSAGE, null, choices, choices[0]);
			return answer == 0 ? Boolean.TRUE : answer == 1 ? Boolean.FALSE : null;
		}

		@Override
		public Start startProject(final Path project) {
			final Object[] choices = { "New Schema\u2026", "Choose file\u2026", "Cancel" };
			final int answer = JOptionPane.showOptionDialog(owner,
					"There is no Schema XML in the design, baseline and export folders of\n" + project
							+ "\nCreate a new Schema, or choose a file in another folder?"
							+ "\nThe chosen file is remembered for this project on this computer.",
					"Open project", JOptionPane.DEFAULT_OPTION, JOptionPane.QUESTION_MESSAGE, null, choices, choices[0]);
			return answer == 0 ? Start.NEW : answer == 1 ? Start.CHOOSE_FILE : null;
		}

		@Override
		public Path chooseFile(final Path folder) {
			final var chooser = new JFileChooser(folder == null ? null : folder.toFile());
			chooser.setFileFilter(new FileNameExtensionFilter("Schema XML", "xml"));
			return chooser.showOpenDialog(owner) == JFileChooser.APPROVE_OPTION ? chooser.getSelectedFile().toPath()
					: null;
		}

		@Override
		public Path chooseSaveFile(final Path proposal) {
			// The proposed folder may not exist yet; it is created when saving.
			Path folder = proposal.getParent();
			while (folder != null && !Files.isDirectory(folder))
				folder = folder.getParent();
			final var chooser = new JFileChooser(folder == null ? null : folder.toFile());
			chooser.setFileFilter(new FileNameExtensionFilter("Schema XML", "xml"));
			chooser.setSelectedFile(proposal.toFile());
			while (chooser.showSaveDialog(owner) == JFileChooser.APPROVE_OPTION) {
				Path file = chooser.getSelectedFile().toPath();
				if (!file.getFileName().toString().toLowerCase(java.util.Locale.ROOT).endsWith(".xml"))
					file = file.resolveSibling(file.getFileName() + ".xml");
				if (!Files.exists(file) || confirm(file + " already exists. Replace it?", "Save Schema XML"))
					return file;
			}
			return null;
		}

		@Override
		public Schema newSchema() {
			final var name = new JTextField(24);
			final var product = new JComboBox<>(new String[] { NO_PRODUCT, "HSQL Database Engine", "PostgreSQL",
					"MySQL", "Oracle", "Microsoft SQL Server", "SQLite", "DuckDB" });
			product.setEditable(true);
			final var version = new JTextField(8);
			final var panel = new JPanel(new GridLayout(0, 1, 0, 2));
			panel.add(new JLabel("Schema name"));
			panel.add(name);
			panel.add(new JLabel("Database product (decides the offered data types)"));
			panel.add(product);
			panel.add(new JLabel("Version, for example 16 or 8.4 (optional)"));
			panel.add(version);
			while (JOptionPane.showConfirmDialog(owner, panel, "New Schema", JOptionPane.OK_CANCEL_OPTION,
					JOptionPane.PLAIN_MESSAGE) == JOptionPane.OK_OPTION) {
				try {
					final Object selected = product.getSelectedItem();
					return schema(name.getText(),
							selected == null || NO_PRODUCT.equals(selected) ? "" : selected.toString(),
							version.getText());
				} catch (final IllegalArgumentException e) {
					JOptionPane.showMessageDialog(owner, e.getMessage(), "New Schema", JOptionPane.ERROR_MESSAGE);
				}
			}
			return null;
		}

		@Override
		public Schema chooseSchema(final List<Schema> schemas) {
			final var names = schemas.stream().map(Schema::getName).toArray();
			final Object name = JOptionPane.showInputDialog(owner, "Schema of the new table:", "Add table",
					JOptionPane.QUESTION_MESSAGE, null, names, names[0]);
			return schemas.stream().filter(schema -> name != null && name.equals(schema.getName())).findFirst()
					.orElse(null);
		}

		@Override
		public String tableName(final String proposal) {
			return (String) JOptionPane.showInputDialog(owner, "Table name:", "Add table", JOptionPane.PLAIN_MESSAGE,
					null, null, proposal);
		}

		@Override
		public boolean review(final SaveReview review) {
			final var tabs = new JTabbedPane();
			tabs.addTab("Your changes", text(review.changes(), 24));
			if (!review.rewriting().isEmpty())
				tabs.addTab("Only from rewriting", text(review.rewriting(), 24));
			if (!review.lost().isEmpty())
				tabs.addTab("Not kept", text(review.lost(), 24));
			final var panel = new JPanel(new BorderLayout(0, 8));
			panel.add(new JLabel(review.lost().isEmpty()
					? review.rewriting().isEmpty() ? "Changes to the Schema XML file:"
							: "The file is written completely, so its form can change where the contents do not."
					: "The file contains comments or items that sqlapp does not read. They are lost; see Not kept."),
					BorderLayout.NORTH);
			panel.add(tabs, BorderLayout.CENTER);
			panel.setPreferredSize(new Dimension(820, 520));
			final Object[] choices = { "Save", "Cancel" };
			return JOptionPane.showOptionDialog(owner, panel, "Review before the first save",
					JOptionPane.DEFAULT_OPTION, JOptionPane.PLAIN_MESSAGE, null, choices, choices[0]) == 0;
		}

		@Override
		public List<DesignerRenames.Entry> renames(final List<String> current,
				final List<DesignerRenames.Entry> entries) {
			final var panel = new JPanel(new BorderLayout(0, 8));
			panel.add(text(current, 10), BorderLayout.CENTER);
			if (entries.isEmpty()) {
				JOptionPane.showMessageDialog(owner, panel, "Renames since the baseline",
						JOptionPane.INFORMATION_MESSAGE);
				return List.of();
			}
			final var list = new javax.swing.JList<>(entries.toArray(DesignerRenames.Entry[]::new));
			list.setVisibleRowCount(6);
			for (int i = 0; i < entries.size(); i++)
				if (entries.get(i).done())
					list.addSelectionInterval(i, i);
			final var kept = new JPanel(new BorderLayout(0, 4));
			kept.add(new JLabel("Other entries of the rename file. Select the entries to remove:"),
					BorderLayout.NORTH);
			kept.add(new JScrollPane(list), BorderLayout.CENTER);
			panel.add(kept, BorderLayout.SOUTH);
			final Object[] choices = { "Remove selected", "Close" };
			return JOptionPane.showOptionDialog(owner, panel, "Renames since the baseline", JOptionPane.DEFAULT_OPTION,
					JOptionPane.PLAIN_MESSAGE, null, choices, choices[1]) == 0 ? list.getSelectedValuesList()
							: List.of();
		}

		@Override
		public String baselineName(final String object, final List<String> names) {
			final List<String> choices = new java.util.ArrayList<>(names);
			final String added = "(new, not in the baseline)";
			choices.add(added);
			final Object chosen = JOptionPane.showInputDialog(owner,
					object + "\n\nThe baseline was replaced and the earlier name is not certain.\nWhich name does it have"
							+ " in the new baseline?",
					"Name in the baseline", JOptionPane.QUESTION_MESSAGE, null, choices.toArray(), choices.getFirst());
			return chosen == null ? null : chosen.equals(added) ? "" : (String) chosen;
		}

		@Override
		public ForeignKeyPanel.Choice foreignKey(final SchemaEditor editor, final Table child, final Table parent,
				final ForeignKeyConstraint existing) {
			final var panel = new ForeignKeyPanel(editor, child, parent, existing);
			while (JOptionPane.showConfirmDialog(owner, panel,
					existing == null ? "Add foreign key" : "Edit foreign key", JOptionPane.OK_CANCEL_OPTION,
					JOptionPane.PLAIN_MESSAGE) == JOptionPane.OK_OPTION) {
				try {
					return panel.value();
				} catch (final IllegalArgumentException e) {
					JOptionPane.showMessageDialog(owner, e.getMessage(), "Foreign key", JOptionPane.ERROR_MESSAGE);
				}
			}
			return null;
		}

		@Override
		public SchemaEditor.IndexSpec index(final SchemaEditor editor, final Table table, final Index existing) {
			final var panel = new TableConstraintPanels.IndexPanel(editor, table, existing);
			while (JOptionPane.showConfirmDialog(owner, panel, existing == null ? "Add index" : "Edit index",
					JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE) == JOptionPane.OK_OPTION) {
				try {
					return panel.value();
				} catch (final IllegalArgumentException e) {
					JOptionPane.showMessageDialog(owner, e.getMessage(), "Index", JOptionPane.ERROR_MESSAGE);
				}
			}
			return null;
		}

		@Override
		public SchemaEditor.UniqueSpec uniqueConstraint(final SchemaEditor editor, final Table table,
				final UniqueConstraint existing) {
			final var panel = new TableConstraintPanels.UniqueConstraintPanel(editor, table, existing);
			while (JOptionPane.showConfirmDialog(owner, panel,
					existing == null ? "Add unique constraint" : "Edit unique constraint", JOptionPane.OK_CANCEL_OPTION,
					JOptionPane.PLAIN_MESSAGE) == JOptionPane.OK_OPTION) {
				try {
					return panel.value();
				} catch (final IllegalArgumentException e) {
					JOptionPane.showMessageDialog(owner, e.getMessage(), "Unique constraint",
							JOptionPane.ERROR_MESSAGE);
				}
			}
			return null;
		}

		@Override
		public SchemaEditor.CheckSpec checkConstraint(final SchemaEditor editor, final Table table,
				final CheckConstraint existing) {
			final var panel = new TableConstraintPanels.CheckConstraintPanel(editor, table, existing);
			while (JOptionPane.showConfirmDialog(owner, panel,
					existing == null ? "Add check constraint" : "Edit check constraint", JOptionPane.OK_CANCEL_OPTION,
					JOptionPane.PLAIN_MESSAGE) == JOptionPane.OK_OPTION) {
				try {
					return panel.value();
				} catch (final IllegalArgumentException e) {
					JOptionPane.showMessageDialog(owner, e.getMessage(), "Check constraint", JOptionPane.ERROR_MESSAGE);
				}
			}
			return null;
		}

		@Override
		public List<SchemaViewpoint> viewpoints(final List<SchemaViewpoint> existing, final List<Table> tables) {
			final var panel = new ViewpointsPanel(existing, tables);
			while (JOptionPane.showConfirmDialog(owner, panel, "Edit viewpoints", JOptionPane.OK_CANCEL_OPTION,
					JOptionPane.PLAIN_MESSAGE) == JOptionPane.OK_OPTION) {
				try {
					return panel.value();
				} catch (final IllegalArgumentException e) {
					JOptionPane.showMessageDialog(owner, e.getMessage(), "Viewpoints", JOptionPane.ERROR_MESSAGE);
				}
			}
			return null;
		}
	}

	/**
	 * @param product name of the product, or blank
	 * @param version major version with an optional minor version, or blank
	 */
	static Schema schema(final String name, final String product, final String version) {
		if (name == null || name.isBlank())
			throw new IllegalArgumentException("Enter a Schema name.");
		final var schema = new Schema(name.strip());
		if (product.isBlank()) {
			if (!version.isBlank())
				throw new IllegalArgumentException("Choose a database product for the version.");
			return schema;
		}
		schema.setProductName(product.strip());
		if (!version.isBlank()) {
			if (!version.strip().matches("\\d{1,6}(\\.\\d{1,6})?"))
				throw new IllegalArgumentException("Enter a version such as 16 or 8.4.");
			final String[] numbers = version.strip().split("\\.");
			schema.setProductMajorVersion(Integer.valueOf(numbers[0]));
			if (numbers.length > 1)
				schema.setProductMinorVersion(Integer.valueOf(numbers[1]));
		}
		return schema;
	}
}
