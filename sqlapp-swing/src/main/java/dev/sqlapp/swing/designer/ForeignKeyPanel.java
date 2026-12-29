/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.swing.designer;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.GridLayout;
import java.util.ArrayList;
import java.util.List;

import javax.swing.DefaultCellEditor;
import javax.swing.DefaultListCellRenderer;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.table.AbstractTableModel;

import dev.sqlapp.data.schemas.CascadeRule;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.ForeignKeyConstraint;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.swing.designer.SchemaEditor.ForeignKey;

/** Form for a new or existing foreign key. */
final class ForeignKeyPanel extends JPanel {
	private static final long serialVersionUID = 1L;
	private static final String NEW_COLUMN = "(new column)";
	private static final String DEFAULT_RULE = "(not specified)";

	/**
	 * @param parent referenced table
	 * @param key    settings
	 */
	record Choice(Table parent, ForeignKey key) {
	}

	final JComboBox<Table> parent = new JComboBox<>();
	final JTextField name = new JTextField(30);
	final Pairs pairs;
	final JTable grid;
	final JButton addPair = new JButton("Add column pair");
	final JButton removePair = new JButton("Remove column pair");
	final JComboBox<Object> updateRule = rules();
	final JComboBox<Object> deleteRule = rules();
	final JCheckBox virtual = new JCheckBox("Logical only: documents the relation, no constraint in the database");
	final JLabel message = new JLabel(" ");
	private final JComboBox<String> childColumns = new JComboBox<>();
	private final JComboBox<String> parentColumns = new JComboBox<>();
	private final transient SchemaEditor editor;
	private final transient Table child;
	private final transient ForeignKeyConstraint existing;

	/**
	 * @param related  proposed referenced table, or {@code null}
	 * @param existing the key to change, or {@code null} for a new one
	 */
	ForeignKeyPanel(final SchemaEditor editor, final Table child, final Table related,
			final ForeignKeyConstraint existing) {
		super(new BorderLayout(0, 8));
		this.editor = editor;
		this.child = child;
		this.existing = existing;
		pairs = new Pairs();
		grid = new JTable(pairs);
		editor.tables().forEach(parent::addItem);
		parent.setRenderer(new DefaultListCellRenderer() {
			private static final long serialVersionUID = 1L;

			@Override
			public Component getListCellRendererComponent(final JList<?> list, final Object value, final int index,
					final boolean selected, final boolean focus) {
				return super.getListCellRendererComponent(list,
						value == null ? "" : TableKey.of((Table) value).toString(), index, selected, focus);
			}
		});
		final var top = new JPanel(new GridLayout(0, 1, 0, 2));
		top.add(new JLabel("From table " + TableKey.of(child) + " to"));
		top.add(parent);
		top.add(label("Name", name));
		top.add(name);
		add(top, BorderLayout.NORTH);

		grid.putClientProperty("terminateEditOnFocusLost", Boolean.TRUE);
		grid.setRowHeight(24);
		grid.getTableHeader().setReorderingAllowed(false);
		grid.getAccessibleContext().setAccessibleName("Column pairs");
		grid.getColumnModel().getColumn(0).setCellEditor(new DefaultCellEditor(childColumns));
		grid.getColumnModel().getColumn(1).setCellEditor(new DefaultCellEditor(parentColumns));
		final var scroll = new JScrollPane(grid);
		scroll.setPreferredSize(new Dimension(520, 120));
		final var buttons = new JPanel(new java.awt.FlowLayout(java.awt.FlowLayout.LEADING, 4, 0));
		buttons.add(addPair);
		buttons.add(removePair);
		final var middle = new JPanel(new BorderLayout(0, 4));
		middle.add(scroll, BorderLayout.CENTER);
		middle.add(buttons, BorderLayout.SOUTH);
		add(middle, BorderLayout.CENTER);

		final var rules = new JPanel(new GridLayout(0, 2, 8, 2));
		rules.add(label("On update", updateRule));
		rules.add(label("On delete", deleteRule));
		rules.add(updateRule);
		rules.add(deleteRule);
		final var bottom = new JPanel(new BorderLayout(0, 4));
		bottom.add(rules, BorderLayout.NORTH);
		bottom.add(virtual, BorderLayout.CENTER);
		bottom.add(message, BorderLayout.SOUTH);
		add(bottom, BorderLayout.SOUTH);

		if (existing == null)
			childColumns.addItem(NEW_COLUMN);
		child.getColumns().forEach(column -> childColumns.addItem(column.getName()));
		parent.setSelectedItem(null);
		parent.addActionListener(event -> propose());
		addPair.addActionListener(event -> pairs.add(null, null));
		removePair.addActionListener(event -> {
			if (grid.getSelectedRow() >= 0)
				pairs.remove(grid.getSelectedRow());
		});
		if (existing != null) {
			parent.setSelectedItem(existing.getRelatedTable());
			// Another table is a different relation; delete and add instead.
			parent.setEnabled(false);
			load(SchemaEditor.settings(existing));
		} else if (related != null) {
			parent.setSelectedItem(related);
		}
	}

	private static JLabel label(final String text, final java.awt.Component field) {
		final var label = new JLabel(text);
		label.setLabelFor(field);
		return label;
	}

	private static JComboBox<Object> rules() {
		final var result = new JComboBox<>();
		result.addItem(DEFAULT_RULE);
		for (final CascadeRule rule : CascadeRule.values())
			result.addItem(rule);
		result.setRenderer(new DefaultListCellRenderer() {
			private static final long serialVersionUID = 1L;

			@Override
			public Component getListCellRendererComponent(final JList<?> list, final Object value, final int index,
					final boolean selected, final boolean focus) {
				return super.getListCellRendererComponent(list,
						value instanceof CascadeRule rule ? rule.getDisplayName() : value, index, selected, focus);
			}
		});
		return result;
	}

	private Table selected() {
		return (Table) parent.getSelectedItem();
	}

	private void propose() {
		parentColumns.removeAllItems();
		if (selected() == null)
			return;
		selected().getColumns().forEach(column -> parentColumns.addItem(column.getName()));
		if (existing == null)
			load(editor.proposeForeignKey(child, selected()));
	}

	private void load(final ForeignKey key) {
		name.setText(key.name());
		pairs.load(key);
		updateRule.setSelectedItem(key.updateRule() == null ? DEFAULT_RULE : key.updateRule());
		deleteRule.setSelectedItem(key.deleteRule() == null ? DEFAULT_RULE : key.deleteRule());
		virtual.setSelected(key.virtual());
		warn();
	}

	private void warn() {
		final List<String> warnings = SchemaEditor.warnings(key());
		message.setText(warnings.isEmpty()
				? pairs.getRowCount() == 0 ? "The table has no primary key. Add the column pairs." : " "
				: "Warning: " + String.join(" ", warnings));
	}

	private ForeignKey key() {
		return new ForeignKey(name.getText(), new ArrayList<>(pairs.columns), new ArrayList<>(pairs.related),
				updateRule.getSelectedItem() instanceof CascadeRule rule ? rule : null,
				deleteRule.getSelectedItem() instanceof CascadeRule rule ? rule : null, virtual.isSelected());
	}

	/**
	 * @return the settings
	 * @throws IllegalArgumentException when they are incomplete
	 */
	Choice value() {
		if (grid.isEditing())
			grid.getCellEditor().stopCellEditing();
		if (selected() == null)
			throw new IllegalArgumentException("Choose the referenced table.");
		final ForeignKey key = key();
		SchemaEditor.check(child, existing, key);
		return new Choice(selected(), key);
	}

	/** Referencing and referenced columns; {@code null} is not chosen or new. */
	final class Pairs extends AbstractTableModel {
		private static final long serialVersionUID = 1L;
		private final transient List<Column> columns = new ArrayList<>();
		private final transient List<Column> related = new ArrayList<>();

		private void load(final ForeignKey key) {
			columns.clear();
			columns.addAll(key.columns());
			related.clear();
			related.addAll(key.relatedColumns());
			fireTableDataChanged();
		}

		private void add(final Column column, final Column relatedColumn) {
			columns.add(column);
			related.add(relatedColumn);
			fireTableDataChanged();
			warn();
		}

		private void remove(final int row) {
			columns.remove(row);
			related.remove(row);
			fireTableDataChanged();
			warn();
		}

		@Override
		public int getRowCount() {
			return columns.size();
		}

		@Override
		public int getColumnCount() {
			return 2;
		}

		@Override
		public String getColumnName(final int column) {
			return column == 0 ? "Column of " + child.getName() : "Referenced column";
		}

		@Override
		public boolean isCellEditable(final int row, final int column) {
			return true;
		}

		@Override
		public Object getValueAt(final int row, final int column) {
			final Column value = (column == 0 ? columns : related).get(row);
			if (value != null)
				return value.getName();
			return column == 0 && existing == null ? NEW_COLUMN : "";
		}

		@Override
		public void setValueAt(final Object value, final int row, final int column) {
			if (value == null || row >= columns.size())
				return;
			if (column == 0)
				columns.set(row, NEW_COLUMN.equals(value) ? null : child.getColumns().get(value.toString()));
			else
				related.set(row, selected().getColumns().get(value.toString()));
			fireTableRowsUpdated(row, row);
			warn();
		}
	}
}
