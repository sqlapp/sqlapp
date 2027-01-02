/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.swing.designer;

import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Predicate;

import javax.swing.BorderFactory;
import javax.swing.DefaultCellEditor;
import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTabbedPane;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.ListSelectionModel;
import javax.swing.SwingConstants;
import javax.swing.table.AbstractTableModel;
import javax.swing.text.JTextComponent;

import dev.sqlapp.data.schemas.CheckConstraint;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.ForeignKeyConstraint;
import dev.sqlapp.data.schemas.Index;
import dev.sqlapp.data.schemas.ReferenceColumn;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.UniqueConstraint;

/** Shows and edits the selected table. */
final class TablePropertiesPanel extends JPanel {
	private static final long serialVersionUID = 1L;
	static final int PRIMARY_KEY = 0;
	static final int NAME = 1;
	static final int TYPE = 2;
	static final int LENGTH = 3;
	static final int SCALE = 4;
	static final int NOT_NULL = 5;
	static final int DEFAULT = 6;
	static final int DISPLAY_NAME = 7;
	static final int REMARKS = 8;
	private static final String[] TITLES = { "PK", "Name", "Type", "Length", "Scale", "Not null", "Default",
			"Logical name", "Remarks" };
	private static final int[] WIDTHS = { 32, 130, 110, 55, 45, 58, 80, 110, 150 };

	/** Actions that need questions to the user. */
	interface Actions {
		void deleteColumns(List<Column> columns);

		void renameTable(Table table, String name);

		void renameColumn(Column column, String name);

		void addForeignKey(Table table);

		void editForeignKey(ForeignKeyConstraint key);

		void addIndex(Table table);

		void editIndex(Index index);

		void addUniqueConstraint(Table table);

		void editUniqueConstraint(UniqueConstraint constraint);

		void addCheckConstraint(Table table);

		void editCheckConstraint(CheckConstraint constraint);
	}

	final JTextField name = new JTextField();
	final JTextField displayName = new JTextField();
	final JTextArea remarks = new JTextArea(2, 20);
	final ColumnModel columns = new ColumnModel();
	final JTable grid = new JTable(columns);
	final JButton addColumn = new JButton("Add");
	final JButton deleteColumn = new JButton("Delete");
	final JButton up = new JButton("Up");
	final JButton down = new JButton("Down");
	final DefaultListModel<ForeignKeyConstraint> keyModel = new DefaultListModel<>();
	final JList<ForeignKeyConstraint> keys = new JList<>(keyModel);
	final JButton addKey = new JButton("Add\u2026");
	final JButton editKey = new JButton("Edit\u2026");
	final JButton deleteKey = new JButton("Delete");
	final DefaultListModel<Index> indexModel = new DefaultListModel<>();
	final JList<Index> indexes = new JList<>(indexModel);
	final JButton addIndex = new JButton("Add\u2026");
	final JButton editIndex = new JButton("Edit\u2026");
	final JButton deleteIndex = new JButton("Delete");
	final DefaultListModel<UniqueConstraint> uniqueModel = new DefaultListModel<>();
	final JList<UniqueConstraint> uniques = new JList<>(uniqueModel);
	final JButton addUnique = new JButton("Add\u2026");
	final JButton editUnique = new JButton("Edit\u2026");
	final JButton deleteUnique = new JButton("Delete");
	final DefaultListModel<CheckConstraint> checkModel = new DefaultListModel<>();
	final JList<CheckConstraint> checks = new JList<>(checkModel);
	final JButton addCheck = new JButton("Add\u2026");
	final JButton editCheck = new JButton("Edit\u2026");
	final JButton deleteCheck = new JButton("Delete");
	final JTabbedPane details = new JTabbedPane();
	private final JComboBox<String> types = new JComboBox<>();
	private final JLabel hint = new JLabel("Select a table.", SwingConstants.CENTER);
	private final CardLayout cards = new CardLayout();

	/** Runs a change and reports an error; returns whether it was made. */
	private final transient Predicate<Runnable> edit;
	private final transient Actions actions;
	private transient SchemaEditor editor;
	private transient Table table;
	private boolean committing;

	TablePropertiesPanel(final Predicate<Runnable> edit, final Actions actions) {
		this.edit = edit;
		this.actions = actions;
		setLayout(cards);
		final var content = new JPanel(new BorderLayout(0, 6));
		content.setBorder(BorderFactory.createEmptyBorder(6, 6, 6, 6));
		content.add(tableFields(), BorderLayout.NORTH);
		content.add(columnGrid(), BorderLayout.CENTER);
		content.add(detailTabs(), BorderLayout.SOUTH);
		add(hint, "hint");
		add(content, "table");
		setPreferredSize(new Dimension(520, 700));
		setMinimumSize(new Dimension(260, 200));

		commitOnFocusLost(name);
		commitOnFocusLost(displayName);
		commitOnFocusLost(remarks);
		name.addActionListener(event -> commit());
		displayName.addActionListener(event -> commit());
		addColumn.addActionListener(event -> addColumn());
		deleteColumn.addActionListener(event -> {
			if (commit() && !selectedColumns().isEmpty())
				actions.deleteColumns(selectedColumns());
		});
		up.addActionListener(event -> move(-1));
		down.addActionListener(event -> move(1));
		grid.getSelectionModel().addListSelectionListener(event -> updateButtons());
		keys.addListSelectionListener(event -> updateButtons());
		indexes.addListSelectionListener(event -> updateButtons());
		uniques.addListSelectionListener(event -> updateButtons());
		checks.addListSelectionListener(event -> updateButtons());
		addKey.addActionListener(event -> {
			if (table != null && commit())
				actions.addForeignKey(table);
		});
		editKey.addActionListener(event -> editKey());
		deleteKey.addActionListener(event -> {
			final var key = keys.getSelectedValue();
			if (commit() && key != null)
				edit.test(() -> editor.deleteForeignKey(key));
		});
		doubleClick(keys, editKey, this::editKey);
		addIndex.addActionListener(event -> {
			if (table != null && commit())
				actions.addIndex(table);
		});
		editIndex.addActionListener(event -> editIndex());
		deleteIndex.addActionListener(event -> {
			final var index = indexes.getSelectedValue();
			if (commit() && index != null)
				edit.test(() -> editor.deleteIndex(index));
		});
		doubleClick(indexes, editIndex, this::editIndex);
		addUnique.addActionListener(event -> {
			if (table != null && commit())
				actions.addUniqueConstraint(table);
		});
		editUnique.addActionListener(event -> editUnique());
		deleteUnique.addActionListener(event -> {
			final var constraint = uniques.getSelectedValue();
			if (commit() && constraint != null)
				edit.test(() -> editor.deleteUniqueConstraint(constraint));
		});
		doubleClick(uniques, editUnique, this::editUnique);
		addCheck.addActionListener(event -> {
			if (table != null && commit())
				actions.addCheckConstraint(table);
		});
		editCheck.addActionListener(event -> editCheck());
		deleteCheck.addActionListener(event -> {
			final var constraint = checks.getSelectedValue();
			if (commit() && constraint != null)
				edit.test(() -> editor.deleteCheckConstraint(constraint));
		});
		doubleClick(checks, editCheck, this::editCheck);
	}

	private static void doubleClick(final JList<?> list, final JButton button, final Runnable action) {
		list.addMouseListener(new MouseAdapter() {
			@Override
			public void mouseClicked(final MouseEvent event) {
				if (event.getClickCount() == 2 && button.isEnabled())
					action.run();
			}
		});
	}

	private JComponent tableFields() {
		final var panel = new JPanel(new GridBagLayout());
		remarks.setLineWrap(true);
		remarks.setWrapStyleWord(true);
		// Tab moves on, as in the other fields.
		remarks.setFocusTraversalKeys(java.awt.KeyboardFocusManager.FORWARD_TRAVERSAL_KEYS, null);
		remarks.setFocusTraversalKeys(java.awt.KeyboardFocusManager.BACKWARD_TRAVERSAL_KEYS, null);
		field(panel, 0, "Table", name, name);
		field(panel, 1, "Logical name", displayName, displayName);
		field(panel, 2, "Remarks", remarks, new JScrollPane(remarks));
		return panel;
	}

	private static void field(final JPanel panel, final int row, final String text, final JComponent field,
			final JComponent shown) {
		final var label = new JLabel(text);
		label.setLabelFor(field);
		final var insets = new Insets(2, 2, 2, 6);
		panel.add(label, new GridBagConstraints(0, row, 1, 1, 0, 0, GridBagConstraints.NORTHWEST,
				GridBagConstraints.NONE, insets, 0, 4));
		panel.add(shown, new GridBagConstraints(1, row, 1, 1, 1, 0, GridBagConstraints.WEST, GridBagConstraints.BOTH,
				insets, 0, 0));
	}

	private JComponent columnGrid() {
		grid.setAutoResizeMode(JTable.AUTO_RESIZE_OFF);
		grid.putClientProperty("terminateEditOnFocusLost", Boolean.TRUE);
		grid.getTableHeader().setReorderingAllowed(false);
		grid.setRowHeight(24);
		grid.getAccessibleContext().setAccessibleName("Columns");
		for (int i = 0; i < WIDTHS.length; i++)
			grid.getColumnModel().getColumn(i).setPreferredWidth(WIDTHS[i]);
		types.setEditable(true);
		types.setMaximumRowCount(16);
		grid.getColumnModel().getColumn(TYPE).setCellEditor(new DefaultCellEditor(types));
		deleteColumn.setToolTipText("Delete the selected columns");
		up.setToolTipText("Move the column up. An existing table in a database may keep its order.");
		down.setToolTipText("Move the column down. An existing table in a database may keep its order.");
		return section("Columns", new JScrollPane(grid), addColumn, deleteColumn, up, down);
	}

	private JComponent detailTabs() {
		details.addTab("Foreign keys", foreignKeys());
		details.addTab("Indexes", listSection("Indexes", indexes, TablePropertiesPanel::describe, addIndex, editIndex,
				deleteIndex));
		details.addTab("Unique", listSection("Unique constraints", uniques, TablePropertiesPanel::describe, addUnique,
				editUnique, deleteUnique));
		details.addTab("Checks", listSection("Check constraints", checks, TablePropertiesPanel::describe, addCheck,
				editCheck, deleteCheck));
		return details;
	}

	private <T> JComponent listSection(final String title, final JList<T> list,
			final java.util.function.Function<T, String> formatter, final JButton add, final JButton edit,
			final JButton delete) {
		list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
		list.setVisibleRowCount(5);
		list.getAccessibleContext().setAccessibleName(title);
		list.setCellRenderer(new javax.swing.DefaultListCellRenderer() {
			private static final long serialVersionUID = 1L;

			@Override
			@SuppressWarnings("unchecked")
			public Component getListCellRendererComponent(final JList<?> target, final Object value, final int index,
					final boolean selected, final boolean focus) {
				return super.getListCellRendererComponent(target, formatter.apply((T) value), index, selected, focus);
			}
		});
		return section(title, new JScrollPane(list), add, edit, delete);
	}

	private JComponent foreignKeys() {
		return listSection("Foreign keys", keys, TablePropertiesPanel::describe, addKey, editKey, deleteKey);
	}

	static String describe(final ForeignKeyConstraint key) {
		return (key.getName() == null ? "(without a name)" : key.getName()) + ": "
				+ String.join(", ", key.getColumns().stream().map(Column::getName).toList()) + " \u2192 "
				+ key.getRelatedTableName() + " ("
				+ String.join(", ", key.getRelatedColumns().stream().map(ReferenceColumn::getName).toList()) + ")"
				+ (key.isVirtual() ? ", logical" : "");
	}

	static String describe(final Index index) {
		return (index.getName() == null ? "(without a name)" : index.getName()) + ": ("
				+ String.join(", ", index.getColumns().stream().map(ReferenceColumn::getName).toList()) + ")"
				+ (index.isUnique() ? ", unique" : "");
	}

	static String describe(final UniqueConstraint constraint) {
		return (constraint.getName() == null ? "(without a name)" : constraint.getName()) + ": ("
				+ String.join(", ", constraint.getColumns().stream().map(ReferenceColumn::getName).toList()) + ")";
	}

	static String describe(final CheckConstraint constraint) {
		return (constraint.getName() == null ? "(without a name)" : constraint.getName()) + ": "
				+ (constraint.getExpression() == null ? "" : constraint.getExpression());
	}

	private static JComponent section(final String title, final JComponent content, final JButton... buttons) {
		final var bar = new JPanel(new FlowLayout(FlowLayout.LEADING, 4, 0));
		bar.add(new JLabel(title));
		for (final JButton button : buttons) {
			button.getAccessibleContext().setAccessibleName(title + ": " + button.getText());
			bar.add(button);
		}
		final var panel = new JPanel(new BorderLayout(0, 4));
		panel.add(bar, BorderLayout.NORTH);
		panel.add(content, BorderLayout.CENTER);
		return panel;
	}

	private void commitOnFocusLost(final JTextComponent field) {
		field.addFocusListener(new FocusAdapter() {
			@Override
			public void focusLost(final FocusEvent event) {
				if (!event.isTemporary())
					commit();
			}
		});
	}

	Table table() {
		return table;
	}

	/**
	 * Shows one table, or a hint when it is not exactly one. Entered text of the
	 * table that was shown before is stored first.
	 */
	void show(final SchemaEditor newEditor, final Table newTable, final int selected) {
		commit();
		final boolean same = newTable != null && newTable == table;
		final List<Column> selection = same ? selectedColumns() : List.of();
		final var selectedKey = same ? keys.getSelectedValue() : null;
		final var selectedIndex = same ? indexes.getSelectedValue() : null;
		final var selectedUnique = same ? uniques.getSelectedValue() : null;
		final var selectedCheck = same ? checks.getSelectedValue() : null;
		editor = newEditor;
		table = newTable;
		if (table == null) {
			hint.setText(selected == 0 ? "Select a table." : selected + " tables are selected.");
			cards.show(this, "hint");
			columns.load(List.of());
			keyModel.clear();
			indexModel.clear();
			uniqueModel.clear();
			checkModel.clear();
			return;
		}
		text(name, table.getName());
		text(displayName, table.getDisplayName());
		text(remarks, table.getRemarks());
		if (!same) {
			types.removeAllItems();
			SchemaEditor.typeNames(table).forEach(types::addItem);
		}
		columns.load(table.getColumns());
		select(selection);
		keyModel.clear();
		table.getConstraints().getForeignKeyConstraints().forEach(keyModel::addElement);
		if (selectedKey != null)
			keys.setSelectedValue(selectedKey, true);
		indexModel.clear();
		table.getIndexes().forEach(indexModel::addElement);
		if (selectedIndex != null)
			indexes.setSelectedValue(selectedIndex, true);
		uniqueModel.clear();
		table.getConstraints().getUniqueConstraints().stream().filter(constraint -> !constraint.isPrimaryKey())
				.forEach(uniqueModel::addElement);
		if (selectedUnique != null)
			uniques.setSelectedValue(selectedUnique, true);
		checkModel.clear();
		table.getConstraints().getCheckConstraints().forEach(checkModel::addElement);
		if (selectedCheck != null)
			checks.setSelectedValue(selectedCheck, true);
		cards.show(this, "table");
		updateButtons();
	}

	private static void text(final JTextComponent field, final String value) {
		final String text = value == null ? "" : value;
		if (!field.getText().equals(text)) {
			field.setText(text);
			field.setCaretPosition(0);
		}
	}

	/**
	 * Runs an undo or a redo after {@link #commit()}. The fields still have the
	 * values from before it, which must not be applied again.
	 */
	void replaceValues(final Runnable change) {
		committing = true;
		try {
			change.run();
		} finally {
			committing = false;
		}
	}

	/**
	 * Stores text that is still being entered.
	 *
	 * @return false when it was not valid; the old value is shown again
	 */
	boolean commit() {
		if (committing || table == null)
			return true;
		committing = true;
		boolean valid = true;
		try {
			if (grid.isEditing()) {
				columns.valid = true;
				if (!grid.getCellEditor().stopCellEditing())
					grid.getCellEditor().cancelCellEditing();
				valid = columns.valid;
			}
			final Table edited = table;
			// Read all fields first; a change loads the panel again.
			final String newName = name.getText();
			final String newDisplayName = displayName.getText();
			final String newRemarks = remarks.getText();
			if (!same(newDisplayName, edited.getDisplayName()) || !same(newRemarks, edited.getRemarks()))
				valid &= edit.test(() -> editor.setTableTexts(edited, newDisplayName, newRemarks));
			if (!newName.equals(edited.getName())) {
				actions.renameTable(edited, newName);
				if (!edited.getName().equals(newName.strip())) {
					valid = false;
					if (table == edited)
						text(name, edited.getName());
				}
			}
			return valid;
		} finally {
			committing = false;
		}
	}

	private static boolean same(final String text, final String value) {
		return text.isBlank() ? value == null || value.isBlank() : text.equals(value);
	}

	void editName() {
		if (table != null) {
			name.requestFocusInWindow();
			name.selectAll();
		}
	}

	List<Column> selectedColumns() {
		final List<Column> result = new ArrayList<>();
		for (final int row : grid.getSelectedRows())
			result.add(columns.rows.get(row));
		return result;
	}

	private void select(final List<Column> selection) {
		grid.clearSelection();
		for (int i = 0; i < columns.rows.size(); i++) {
			final Column column = columns.rows.get(i);
			if (selection.stream().anyMatch(other -> other == column))
				grid.addRowSelectionInterval(i, i);
		}
	}

	private void addColumn() {
		if (table == null || !commit())
			return;
		final int row = grid.getSelectedRow() < 0 ? table.getColumns().size()
				: grid.getSelectionModel().getMaxSelectionIndex() + 1;
		final Table edited = table;
		if (edit.test(() -> editor.addColumn(edited, row, SchemaEditor.newColumnName(edited)))) {
			grid.changeSelection(row, NAME, false, false);
			// Start with the name, ready to be replaced.
			if (grid.editCellAt(row, NAME) && grid.getEditorComponent() instanceof JTextField field) {
				field.requestFocusInWindow();
				field.selectAll();
			}
		}
	}

	private void move(final int offset) {
		if (!commit() || grid.getSelectedRowCount() != 1)
			return;
		final int row = grid.getSelectedRow();
		if (row + offset < 0 || row + offset >= columns.rows.size())
			return;
		final Column column = columns.rows.get(row);
		if (edit.test(() -> editor.moveColumn(column, row + offset)))
			grid.scrollRectToVisible(grid.getCellRect(row + offset, 0, true));
	}

	private void editKey() {
		final var key = keys.getSelectedValue();
		if (commit() && key != null)
			actions.editForeignKey(key);
	}

	private void editIndex() {
		final var index = indexes.getSelectedValue();
		if (commit() && index != null)
			actions.editIndex(index);
	}

	private void editUnique() {
		final var constraint = uniques.getSelectedValue();
		if (commit() && constraint != null)
			actions.editUniqueConstraint(constraint);
	}

	private void editCheck() {
		final var constraint = checks.getSelectedValue();
		if (commit() && constraint != null)
			actions.editCheckConstraint(constraint);
	}

	@Override
	public void setEnabled(final boolean enabled) {
		super.setEnabled(enabled);
		for (final var component : List.of(name, displayName, remarks, grid, keys, indexes, uniques, checks, addColumn,
				addKey, addIndex, addUnique, addCheck))
			component.setEnabled(enabled);
		updateButtons();
	}

	private void updateButtons() {
		final int count = grid.getSelectedRowCount();
		final int row = grid.getSelectedRow();
		deleteColumn.setEnabled(isEnabled() && count > 0);
		up.setEnabled(isEnabled() && count == 1 && row > 0);
		down.setEnabled(isEnabled() && count == 1 && row < columns.getRowCount() - 1);
		editKey.setEnabled(isEnabled() && !keys.isSelectionEmpty());
		deleteKey.setEnabled(isEnabled() && !keys.isSelectionEmpty());
		editIndex.setEnabled(isEnabled() && !indexes.isSelectionEmpty());
		deleteIndex.setEnabled(isEnabled() && !indexes.isSelectionEmpty());
		editUnique.setEnabled(isEnabled() && !uniques.isSelectionEmpty());
		deleteUnique.setEnabled(isEnabled() && !uniques.isSelectionEmpty());
		editCheck.setEnabled(isEnabled() && !checks.isSelectionEmpty());
		deleteCheck.setEnabled(isEnabled() && !checks.isSelectionEmpty());
	}

	/** The columns of the table; every cell is one change. */
	final class ColumnModel extends AbstractTableModel {
		private static final long serialVersionUID = 1L;
		private transient List<Column> rows = List.of();
		private boolean valid = true;

		private void load(final List<Column> newRows) {
			final int count = rows.size();
			rows = List.copyOf(newRows);
			// Keeps the selection and the widths where possible.
			if (count == rows.size())
				fireTableRowsUpdated(0, Math.max(0, count - 1));
			else
				fireTableDataChanged();
		}

		@Override
		public int getRowCount() {
			return rows.size();
		}

		@Override
		public int getColumnCount() {
			return TITLES.length;
		}

		@Override
		public String getColumnName(final int column) {
			return TITLES[column];
		}

		@Override
		public Class<?> getColumnClass(final int column) {
			return column == PRIMARY_KEY || column == NOT_NULL ? Boolean.class : String.class;
		}

		@Override
		public boolean isCellEditable(final int row, final int column) {
			return TablePropertiesPanel.this.isEnabled();
		}

		@Override
		public Object getValueAt(final int row, final int index) {
			final Column column = rows.get(row);
			return switch (index) {
			case PRIMARY_KEY -> column.isPrimaryKey();
			case NAME -> column.getName();
			case TYPE -> SchemaEditor.typeName(column);
			case LENGTH -> text(column.getLength());
			case SCALE -> text(column.getScale());
			case NOT_NULL -> column.isNotNull();
			case DEFAULT -> column.getDefaultValue();
			case DISPLAY_NAME -> column.getDisplayName();
			default -> column.getRemarks();
			};
		}

		private String text(final Object value) {
			return value == null ? "" : value.toString();
		}

		@Override
		public void setValueAt(final Object value, final int row, final int index) {
			if (row >= rows.size())
				return;
			final Column column = rows.get(row);
			final String text = value == null ? "" : value.toString();
			final Object before = getValueAt(row, index);
			if (text.equals(before == null ? "" : before.toString()))
				return;
			final Consumer<Column> change = switch (index) {
			case PRIMARY_KEY -> target -> setPrimaryKey(target, (Boolean) value);
			case NAME -> target -> actions.renameColumn(target, text);
			case TYPE -> target -> editor.setType(target, text);
			case LENGTH -> target -> editor.setLength(target, number(text));
			case SCALE -> target -> {
				final Long scale = number(text);
				if (scale != null && scale > Integer.MAX_VALUE)
					throw new IllegalArgumentException("The scale is too large.");
				editor.setScale(target, scale == null ? null : scale.intValue());
			};
			case NOT_NULL -> target -> editor.setNotNull(target, (Boolean) value);
			case DEFAULT -> target -> editor.setDefaultValue(target, text);
			case DISPLAY_NAME -> target -> editor.setDisplayName(target, text);
			default -> target -> editor.setRemarks(target, text);
			};
			if (!edit.test(() -> change.accept(column))) {
				valid = false;
				fireTableRowsUpdated(row, row);
			}
		}

		private Long number(final String text) {
			if (text.isBlank())
				return null;
			try {
				return Long.valueOf(text.strip());
			} catch (final NumberFormatException e) {
				throw new IllegalArgumentException("Enter a number, not \"" + text.strip() + "\".", e);
			}
		}

		private void setPrimaryKey(final Column column, final boolean value) {
			final UniqueConstraint key = table.getConstraints().getPrimaryKeyConstraint();
			final List<Column> result = new ArrayList<>();
			if (key != null)
				for (final ReferenceColumn reference : key.getColumns())
					if (!reference.getName().equals(column.getName()))
						result.add(table.getColumns().get(reference.getName()));
			if (value)
				result.add(column);
			editor.setPrimaryKey(table, result);
		}
	}
}
