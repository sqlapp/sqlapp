/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.swing.designer;

import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.GridLayout;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import javax.swing.DefaultListCellRenderer;
import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.ListSelectionModel;
import javax.swing.table.AbstractTableModel;

import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.viewpoint.SchemaViewpoint;

/** Edits the viewpoints of a project. */
final class ViewpointsPanel extends JPanel {
	private static final long serialVersionUID = 1L;

	final DefaultListModel<SchemaViewpoint> model = new DefaultListModel<>();
	final JList<SchemaViewpoint> list = new JList<>(model);
	final JButton add = new JButton("Add");
	final JButton delete = new JButton("Delete");
	final JTextField id = new JTextField(24);
	final JTextField name = new JTextField(24);
	final JTextField description = new JTextField(24);
	final TableSelectionModel tableModel;
	final JTable tables;
	private final transient List<Table> allTables;
	private final boolean multipleSchemas;
	private transient SchemaViewpoint current;
	private boolean loading;

	ViewpointsPanel(final List<SchemaViewpoint> existing, final List<Table> allTables) {
		super(new BorderLayout(8, 8));
		this.allTables = List.copyOf(allTables);
		this.multipleSchemas = allTables.stream().map(table -> table.getSchemaName() == null ? "" : table.getSchemaName())
				.distinct().count() > 1;
		for (final SchemaViewpoint source : existing)
			model.addElement(copy(source));
		tableModel = new TableSelectionModel();
		tables = new JTable(tableModel);

		list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
		list.setCellRenderer(new DefaultListCellRenderer() {
			private static final long serialVersionUID = 1L;

			@Override
			public java.awt.Component getListCellRendererComponent(final JList<?> target, final Object value,
					final int index, final boolean selected, final boolean focus) {
				final var vp = (SchemaViewpoint) value;
				final String label = vp.getName() != null && !vp.getName().isBlank()
						? vp.getName() + " (" + vp.getId() + ")"
						: vp.getId();
				return super.getListCellRendererComponent(target, label, index, selected, focus);
			}
		});
		final var leftButtons = new JPanel(new FlowLayout(FlowLayout.LEADING, 4, 0));
		leftButtons.add(add);
		leftButtons.add(delete);
		final var left = new JPanel(new BorderLayout(0, 4));
		left.add(new JLabel("Viewpoints"), BorderLayout.NORTH);
		final var listScroll = new JScrollPane(list);
		listScroll.setPreferredSize(new Dimension(200, 260));
		left.add(listScroll, BorderLayout.CENTER);
		left.add(leftButtons, BorderLayout.SOUTH);

		final var fields = new JPanel(new GridLayout(0, 1, 0, 2));
		fields.add(new JLabel("ID"));
		fields.add(id);
		fields.add(new JLabel("Name (optional)"));
		fields.add(name);
		fields.add(new JLabel("Description (optional)"));
		fields.add(description);
		fields.add(new JLabel("Tables"));

		tables.setRowHeight(22);
		tables.getTableHeader().setReorderingAllowed(false);
		tables.getColumnModel().getColumn(0).setMaxWidth(48);
		final var tableScroll = new JScrollPane(tables);
		tableScroll.setPreferredSize(new Dimension(360, 200));

		final var right = new JPanel(new BorderLayout(0, 6));
		right.add(fields, BorderLayout.NORTH);
		right.add(tableScroll, BorderLayout.CENTER);

		add(left, BorderLayout.WEST);
		add(right, BorderLayout.CENTER);
		add(new JLabel("Saving rewrites src/main/viewpoint/viewpoint.yaml; comments in that file are not kept."),
				BorderLayout.SOUTH);

		list.addListSelectionListener(event -> {
			if (!event.getValueIsAdjusting()) {
				storeCurrent();
				load(list.getSelectedValue());
			}
		});
		add.addActionListener(event -> addViewpoint());
		delete.addActionListener(event -> deleteViewpoint());

		if (!model.isEmpty())
			list.setSelectedIndex(0);
		else
			load(null);
	}

	private static SchemaViewpoint copy(final SchemaViewpoint source) {
		final var target = new SchemaViewpoint();
		target.setId(source.getId());
		target.setName(source.getName());
		target.setDescription(source.getDescription());
		target.setColor(source.getColor());
		target.setTables(new ArrayList<>(source.getTables()));
		return target;
	}

	void addViewpoint() {
		storeCurrent();
		final var vp = new SchemaViewpoint();
		vp.setId(nextId());
		if (!allTables.isEmpty())
			vp.setTables(new ArrayList<>(List.of(reference(allTables.getFirst()))));
		model.addElement(vp);
		list.setSelectedValue(vp, true);
	}

	private String nextId() {
		for (int n = 1;; n++) {
			final String candidate = "viewpoint_" + n;
			boolean used = false;
			for (int i = 0; i < model.size(); i++)
				if (candidate.equalsIgnoreCase(model.get(i).getId()))
					used = true;
			if (!used)
				return candidate;
		}
	}

	void deleteViewpoint() {
		final int index = list.getSelectedIndex();
		if (index < 0)
			return;
		current = null;
		model.remove(index);
		if (!model.isEmpty())
			list.setSelectedIndex(Math.min(index, model.size() - 1));
		else
			load(null);
	}

	private void load(final SchemaViewpoint viewpoint) {
		loading = true;
		try {
			current = viewpoint;
			final boolean has = viewpoint != null;
			id.setEnabled(has);
			name.setEnabled(has);
			description.setEnabled(has);
			tables.setEnabled(has);
			delete.setEnabled(has);
			if (!has) {
				id.setText("");
				name.setText("");
				description.setText("");
				tableModel.load(Set.of());
				return;
			}
			id.setText(viewpoint.getId() == null ? "" : viewpoint.getId());
			name.setText(viewpoint.getName() == null ? "" : viewpoint.getName());
			description.setText(viewpoint.getDescription() == null ? "" : viewpoint.getDescription());
			final Set<Table> selected = SchemaEditor.identitySet();
			for (final String ref : viewpoint.getTables()) {
				final Table match = match(ref);
				if (match != null)
					selected.add(match);
			}
			tableModel.load(selected);
		} finally {
			loading = false;
		}
	}

	private void storeCurrent() {
		if (loading || current == null)
			return;
		current.setId(id.getText().strip());
		current.setName(blankToNull(name.getText()));
		current.setDescription(blankToNull(description.getText()));
		final Set<String> refs = new LinkedHashSet<>();
		for (int i = 0; i < allTables.size(); i++)
			if (tableModel.selected[i])
				refs.add(reference(allTables.get(i)));
		current.setTables(new ArrayList<>(refs));
		list.repaint();
	}

	private String reference(final Table table) {
		if (multipleSchemas && table.getSchemaName() != null && !table.getSchemaName().isEmpty())
			return table.getSchemaName() + "." + table.getName();
		return table.getName();
	}

	private Table match(final String ref) {
		if (ref == null || ref.isBlank())
			return null;
		final String trimmed = ref.strip();
		for (final Table table : allTables) {
			if (TableKey.of(table).toString().equalsIgnoreCase(trimmed))
				return table;
		}
		final List<Table> byName = allTables.stream()
				.filter(table -> table.getName() != null && table.getName().equalsIgnoreCase(trimmed)).toList();
		return byName.size() == 1 ? byName.getFirst() : null;
	}

	private static String blankToNull(final String text) {
		return text == null || text.isBlank() ? null : text.strip();
	}

	/**
	 * @return validated viewpoints
	 * @throws IllegalArgumentException when an entry is incomplete or duplicated
	 */
	List<SchemaViewpoint> value() {
		if (tables.isEditing())
			tables.getCellEditor().stopCellEditing();
		storeCurrent();
		final List<SchemaViewpoint> result = new ArrayList<>();
		final Set<String> ids = new HashSet<>();
		for (int i = 0; i < model.size(); i++) {
			final SchemaViewpoint vp = copy(model.get(i));
			if (vp.getId() == null || vp.getId().isBlank())
				throw new IllegalArgumentException("Enter an ID for every viewpoint.");
			if (!ids.add(vp.getId().toLowerCase(Locale.ROOT)))
				throw new IllegalArgumentException("Viewpoint ID " + vp.getId() + " is used more than once.");
			if (vp.getTables().isEmpty())
				throw new IllegalArgumentException("Select at least one table for viewpoint " + vp.getId() + ".");
			result.add(vp);
		}
		return result;
	}

	final class TableSelectionModel extends AbstractTableModel {
		private static final long serialVersionUID = 1L;
		private final boolean[] selected = new boolean[allTables.size()];

		void load(final Set<Table> chosen) {
			for (int i = 0; i < allTables.size(); i++)
				selected[i] = chosen.contains(allTables.get(i));
			fireTableDataChanged();
		}

		@Override
		public int getRowCount() {
			return allTables.size();
		}

		@Override
		public int getColumnCount() {
			return 2;
		}

		@Override
		public String getColumnName(final int column) {
			return column == 0 ? "Use" : "Table";
		}

		@Override
		public Class<?> getColumnClass(final int column) {
			return column == 0 ? Boolean.class : String.class;
		}

		@Override
		public boolean isCellEditable(final int row, final int column) {
			return column == 0 && current != null;
		}

		@Override
		public Object getValueAt(final int row, final int column) {
			return column == 0 ? selected[row] : TableKey.of(allTables.get(row)).toString();
		}

		@Override
		public void setValueAt(final Object value, final int row, final int column) {
			if (column == 0 && row < selected.length) {
				selected[row] = Boolean.TRUE.equals(value);
				fireTableCellUpdated(row, column);
			}
		}
	}
}
