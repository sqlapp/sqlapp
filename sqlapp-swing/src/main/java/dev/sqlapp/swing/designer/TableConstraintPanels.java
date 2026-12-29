/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.swing.designer;

import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.GridLayout;
import java.util.ArrayList;
import java.util.List;

import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.ListSelectionModel;

import dev.sqlapp.data.schemas.CheckConstraint;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Index;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.UniqueConstraint;
import dev.sqlapp.swing.designer.SchemaEditor.CheckSpec;
import dev.sqlapp.swing.designer.SchemaEditor.IndexSpec;
import dev.sqlapp.swing.designer.SchemaEditor.UniqueSpec;

/** Forms for indexes, unique constraints and check constraints. */
final class TableConstraintPanels {

	private TableConstraintPanels() {
	}

	/** Form for a new or existing index. */
	static final class IndexPanel extends JPanel {
		private static final long serialVersionUID = 1L;
		final JTextField name = new JTextField(30);
		final JCheckBox unique = new JCheckBox("Unique index");
		final ColumnSelector columns;
		final JTextField remarks = new JTextField(30);
		private final transient Table table;
		private final transient Index existing;

		IndexPanel(final SchemaEditor editor, final Table table, final Index existing) {
			super(new BorderLayout(0, 8));
			this.table = table;
			this.existing = existing;
			final IndexSpec spec = existing == null ? editor.proposeIndex(table) : SchemaEditor.settings(existing);
			name.setText(spec.name() == null ? "" : spec.name());
			unique.setSelected(spec.unique());
			remarks.setText(spec.remarks() == null ? "" : spec.remarks());
			columns = new ColumnSelector(table, spec.columns());

			final var top = new JPanel(new GridLayout(0, 1, 0, 2));
			top.add(new JLabel("Table " + TableKey.of(table)));
			top.add(label("Name", name));
			top.add(name);
			top.add(unique);
			add(top, BorderLayout.NORTH);
			add(columns, BorderLayout.CENTER);
			final var bottom = new JPanel(new GridLayout(0, 1, 0, 2));
			bottom.add(label("Remarks", remarks));
			bottom.add(remarks);
			add(bottom, BorderLayout.SOUTH);
		}

		IndexSpec value() {
			final var spec = new IndexSpec(name.getText(), columns.selected(), unique.isSelected(), remarks.getText());
			SchemaEditor.check(table, existing, spec);
			return spec;
		}
	}

	/** Form for a new or existing non-primary unique constraint. */
	static final class UniqueConstraintPanel extends JPanel {
		private static final long serialVersionUID = 1L;
		final JTextField name = new JTextField(30);
		final ColumnSelector columns;
		final JTextField remarks = new JTextField(30);
		private final transient Table table;
		private final transient UniqueConstraint existing;

		UniqueConstraintPanel(final SchemaEditor editor, final Table table, final UniqueConstraint existing) {
			super(new BorderLayout(0, 8));
			this.table = table;
			this.existing = existing;
			final UniqueSpec spec = existing == null ? editor.proposeUniqueConstraint(table)
					: SchemaEditor.settings(existing);
			name.setText(spec.name() == null ? "" : spec.name());
			remarks.setText(spec.remarks() == null ? "" : spec.remarks());
			columns = new ColumnSelector(table, spec.columns());

			final var top = new JPanel(new GridLayout(0, 1, 0, 2));
			top.add(new JLabel("Table " + TableKey.of(table)));
			top.add(label("Name", name));
			top.add(name);
			add(top, BorderLayout.NORTH);
			add(columns, BorderLayout.CENTER);
			final var bottom = new JPanel(new GridLayout(0, 1, 0, 2));
			bottom.add(label("Remarks", remarks));
			bottom.add(remarks);
			add(bottom, BorderLayout.SOUTH);
		}

		UniqueSpec value() {
			final var spec = new UniqueSpec(name.getText(), columns.selected(), remarks.getText());
			SchemaEditor.check(table, existing, spec);
			return spec;
		}
	}

	/** Form for a new or existing check constraint. */
	static final class CheckConstraintPanel extends JPanel {
		private static final long serialVersionUID = 1L;
		final JTextField name = new JTextField(30);
		final JTextArea expression = new JTextArea(4, 36);
		final JTextField remarks = new JTextField(30);
		private final transient Table table;
		private final transient CheckConstraint existing;

		CheckConstraintPanel(final SchemaEditor editor, final Table table, final CheckConstraint existing) {
			super(new BorderLayout(0, 8));
			this.table = table;
			this.existing = existing;
			final CheckSpec spec = existing == null ? editor.proposeCheckConstraint(table)
					: SchemaEditor.settings(existing);
			name.setText(spec.name() == null ? "" : spec.name());
			expression.setText(spec.expression() == null ? "" : spec.expression());
			expression.setLineWrap(true);
			expression.setWrapStyleWord(true);
			remarks.setText(spec.remarks() == null ? "" : spec.remarks());

			final var top = new JPanel(new GridLayout(0, 1, 0, 2));
			top.add(new JLabel("Table " + TableKey.of(table)));
			top.add(label("Name", name));
			top.add(name);
			top.add(label("Expression", expression));
			add(top, BorderLayout.NORTH);
			add(new JScrollPane(expression), BorderLayout.CENTER);
			final var bottom = new JPanel(new GridLayout(0, 1, 0, 2));
			bottom.add(label("Remarks", remarks));
			bottom.add(remarks);
			add(bottom, BorderLayout.SOUTH);
		}

		CheckSpec value() {
			final var spec = new CheckSpec(name.getText(), expression.getText(), remarks.getText());
			SchemaEditor.check(table, existing, spec);
			return spec;
		}
	}

	/** Ordered list of columns of one table. */
	static final class ColumnSelector extends JPanel {
		private static final long serialVersionUID = 1L;
		final JComboBox<String> available = new JComboBox<>();
		final DefaultListModel<String> model = new DefaultListModel<>();
		final JList<String> list = new JList<>(model);
		final JButton add = new JButton("Add");
		final JButton remove = new JButton("Remove");
		final JButton up = new JButton("Up");
		final JButton down = new JButton("Down");
		private final transient Table table;

		ColumnSelector(final Table table, final List<Column> initial) {
			super(new BorderLayout(0, 4));
			this.table = table;
			table.getColumns().forEach(column -> available.addItem(column.getName()));
			initial.forEach(column -> model.addElement(column.getName()));
			list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
			list.setVisibleRowCount(5);
			final var scroll = new JScrollPane(list);
			scroll.setPreferredSize(new Dimension(380, 110));

			final var bar = new JPanel(new FlowLayout(FlowLayout.LEADING, 4, 0));
			bar.add(new JLabel("Columns"));
			bar.add(available);
			bar.add(add);
			bar.add(remove);
			bar.add(up);
			bar.add(down);
			add(bar, BorderLayout.NORTH);
			add(scroll, BorderLayout.CENTER);

			add.addActionListener(event -> {
				final Object selected = available.getSelectedItem();
				if (selected != null && !model.contains(selected.toString()))
					model.addElement(selected.toString());
			});
			remove.addActionListener(event -> {
				final int row = list.getSelectedIndex();
				if (row >= 0)
					model.remove(row);
			});
			up.addActionListener(event -> move(-1));
			down.addActionListener(event -> move(1));
		}

		private void move(final int offset) {
			final int row = list.getSelectedIndex();
			final int next = row + offset;
			if (row < 0 || next < 0 || next >= model.size())
				return;
			final String item = model.remove(row);
			model.add(next, item);
			list.setSelectedIndex(next);
		}

		void setColumns(final List<String> names) {
			model.clear();
			names.forEach(model::addElement);
		}

		List<Column> selected() {
			final List<Column> result = new ArrayList<>();
			for (int i = 0; i < model.size(); i++) {
				final Column column = table.getColumns().get(model.get(i));
				if (column != null)
					result.add(column);
			}
			return result;
		}
	}

	private static JLabel label(final String text, final JComponent field) {
		final var label = new JLabel(text);
		label.setLabelFor(field);
		return label;
	}
}
