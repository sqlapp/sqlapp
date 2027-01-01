/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.swing;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

import javax.swing.table.AbstractTableModel;

import dev.sqlapp.data.db.command.generator.GeneratorLoadResult;
import dev.sqlapp.swing.TestDataService.Template;

/** Tables with their templates and the result of the last load. */
final class TestDataTableModel extends AbstractTableModel {
	private static final long serialVersionUID = 1L;
	static final int SELECTED = 0;
	static final int TABLE = 1;
	static final int TEMPLATE = 2;
	static final int ROWS = 3;
	static final int LOAD = 4;
	static final int COMMITTED = 5;
	static final int PRESENT = 6;
	private static final String[] NAMES = { "", "Table", "Template", "Rows per starting row", "Last load",
			"Loaded rows", "Rows in the database" };

	private static final class Row {
		private final Template template;
		private boolean selected;
		private GeneratorLoadResult.Entry load;
		private Long present;

		private Row(final Template template) {
			this.template = template;
		}
	}

	private transient List<Row> rows = new ArrayList<>();

	/** Keeps the selection and the last load of tables that are listed again. */
	void show(final List<Template> templates) {
		final var next = new ArrayList<Row>();
		for (final Template template : templates) {
			final var row = new Row(template);
			final Row before = rows.stream().filter(one -> same(one.template, template)).findFirst().orElse(null);
			if (before != null) {
				// A broken template cannot be used.
				row.selected = before.selected && template.problem() == null;
				row.load = before.load;
				row.present = before.present;
			} else {
				row.selected = template.file() != null && template.problem() == null;
			}
			next.add(row);
		}
		rows = next;
		fireTableDataChanged();
	}

	private static boolean same(final Template one, final Template other) {
		// A table whose template was created in between keeps its row.
		return one.file() == null || other.file() == null ? one.name().equalsIgnoreCase(other.name())
				: one.file().equals(other.file());
	}

	void clear() {
		rows = new ArrayList<>();
		fireTableDataChanged();
	}

	List<Template> selected(final Predicate<Template> condition) {
		return rows.stream().filter(row -> row.selected).map(row -> row.template).filter(condition).toList();
	}

	/** Selects the rows that the condition accepts and deselects the others. */
	void select(final Predicate<Integer> condition) {
		for (int index = 0; index < rows.size(); index++)
			rows.get(index).selected = rows.get(index).template.problem() == null && condition.test(index);
		if (!rows.isEmpty())
			fireTableRowsUpdated(0, rows.size() - 1);
	}

	Template template(final int row) {
		return rows.get(row).template;
	}

	GeneratorLoadResult.Status status(final int row) {
		final var load = rows.get(row).load;
		return load == null ? null : load.status();
	}

	/** Replaces the result of the last load; null removes it. */
	void showLoad(final GeneratorLoadResult result) {
		for (final Row row : rows)
			row.load = result == null || row.template.file() == null ? null
					: result.entries().stream()
							.filter(entry -> entry.configFile() != null
									&& Path.of(entry.configFile()).equals(row.template.file()))
							.findFirst().orElse(null);
		if (!rows.isEmpty())
			fireTableRowsUpdated(0, rows.size() - 1);
	}

	/** @param counts null removes all numbers, because they are not current */
	void showPresent(final Map<Template, Long> counts) {
		for (final Row row : rows)
			row.present = counts == null ? null : counts.get(row.template);
		if (!rows.isEmpty())
			fireTableRowsUpdated(0, rows.size() - 1);
	}

	@Override
	public int getRowCount() {
		return rows.size();
	}

	@Override
	public int getColumnCount() {
		return NAMES.length;
	}

	@Override
	public String getColumnName(final int column) {
		return NAMES[column];
	}

	@Override
	public Class<?> getColumnClass(final int column) {
		return column == SELECTED ? Boolean.class : column >= COMMITTED ? Object.class : String.class;
	}

	@Override
	public boolean isCellEditable(final int row, final int column) {
		return column == SELECTED && rows.get(row).template.problem() == null;
	}

	@Override
	public void setValueAt(final Object value, final int row, final int column) {
		rows.get(row).selected = Boolean.TRUE.equals(value);
		fireTableCellUpdated(row, column);
	}

	@Override
	public Object getValueAt(final int index, final int column) {
		final Row row = rows.get(index);
		final Template template = row.template;
		return switch (column) {
		case SELECTED -> row.selected;
		case TABLE -> template.name();
		case TEMPLATE -> template.file() == null ? "none" : template.file().getFileName().toString();
		case ROWS -> template.problem() != null ? "cannot be read" : template.rows();
		case LOAD -> row.load == null ? null : text(row.load.status());
		case COMMITTED -> committed(row.load);
		default -> row.present;
		};
	}

	private static Object committed(final GeneratorLoadResult.Entry load) {
		if (load == null)
			return null;
		return switch (load.status()) {
		case NOT_STARTED, RUNNING -> null;
		case COMPLETED, FAILED -> load.committedRows() == null ? "unknown" : load.committedRows();
		};
	}

	static String text(final GeneratorLoadResult.Status status) {
		return switch (status) {
		case NOT_STARTED -> "Not started";
		case RUNNING -> "Running";
		case COMPLETED -> "Completed";
		case FAILED -> "Failed, rows may remain";
		};
	}
}
