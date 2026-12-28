/**
 * Copyright (C) 2026-2026 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-jdbc.
 *
 * sqlapp-jdbc is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-jdbc is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-jdbc.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.jdbc.client;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.BiFunction;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Index;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.UniqueConstraint;
import dev.sqlapp.jdbc.client.EntityBinding.PropertyBinding;

/** Shared column and key semantics, resolved from an adapter's column names. */
final class ImportColumns {

	/** An input field; a null column is ignored. */
	record Field(String header, Column column, ImportValues values, boolean required) {
	}

	private final EntityBinding binding;
	private final InputSettings settings;
	private final ImportOperation operation;
	private final Table table;
	/** Column names by which rows are matched; empty for an insert. */
	private final List<String> matchKey;
	private final Set<String> primaryKey;
	private final List<String> requestedUpdates;
	private final List<Field> fields = new ArrayList<>();
	private final List<String> written = new ArrayList<>();
	private final List<String> updates = new ArrayList<>();
	private final List<String> insertOnly = new ArrayList<>();
	private final List<String> missing = new ArrayList<>();
	/** Key columns for the duplicate check in the file. */
	private List<String> checkedKey = List.of();
	private Table projection;

	/** Resolves the settings; the header follows with {@link #header}. */
	ImportColumns(final EntityBinding binding, final InputSettings settings, final ImportOperation operation) {
		this.binding = binding;
		this.settings = settings;
		this.operation = operation;
		this.table = binding.table();
		if (binding.hasApplicationAudit()) {
			throw unsupported("File import and Java bulk input do not set audit values, and " + binding.type().getName()
					+ " has audit properties "
					+ binding.audited().stream().filter(p -> p.audit().application()).map(PropertyBinding::name)
							.toList()
					+ " that the application sets; import with a type of the same table without them");
		}
		final UniqueConstraint key = table.getPrimaryKeyConstraint();
		this.primaryKey = key == null ? Set.of()
				: new java.util.LinkedHashSet<>(key.getColumns().stream().map(c -> c.getName()).toList());
		settings.rules().keySet().forEach(this::requireColumn);
		settings.headers().values().forEach(this::requireColumn);
		this.requestedUpdates = settings.updateColumns().stream().map(name -> requireColumn(name).getName()).toList();
		if (operation == ImportOperation.INSERT) {
			if (!settings.matchKey().isEmpty() || !requestedUpdates.isEmpty()) {
				throw unsupported("matchKey and updateColumns apply to update and merge only");
			}
			this.matchKey = List.of();
			return;
		}
		if (binding.version() != null) {
			throw unsupported("An import neither checks nor increments the version property " + binding.version().name()
					+ " of " + binding.type().getName() + "; only insert is supported");
		}
		if (settings.matchKey().isEmpty()) {
			if (primaryKey.isEmpty()) {
				throw unsupported("Table " + binding.tableIdentity()
						+ " has no primary key in the Schema; name a unique key with matchKey(...)");
			}
			this.matchKey = List.copyOf(primaryKey);
		} else {
			this.matchKey = settings.matchKey().stream().map(name -> requireColumn(name).getName()).distinct().toList();
			if (uniqueKeyName(matchKey) == null) {
				throw unsupported("matchKey " + matchKey + " is no primary key, unique constraint or unique index of "
						+ binding.tableIdentity());
			}
		}
		for (final String column : requestedUpdates) {
			if (primaryKey.contains(column) || matchKey.contains(column)) {
				throw unsupported("updateColumns must not name the key column " + column);
			}
		}
	}

	static ImportException unsupported(final String message) {
		return new ImportException(message, ImportException.Reason.UNSUPPORTED, null, null);
	}

	Column requireColumn(final String name) {
		final Column column = binding.inputColumn(name, "import setting");
		if (column == null) {
			throw new IllegalArgumentException(name + " is no column of " + binding.tableIdentity() + " or property of "
					+ binding.type().getName());
		}
		return column;
	}

	private Column find(final String name) {
		final Column column = EntityBinding.findColumn(table, name, "the import");
		if (column != null) {
			return column;
		}
		final List<PropertyBinding> properties = binding.properties().stream()
				.filter(property -> property.name().equalsIgnoreCase(name)).toList();
		return properties.size() == 1 ? properties.get(0).column() : null;
	}

	Column inputColumn(final String header) {
		final String name = header.strip();
		final String key = name.toLowerCase(Locale.ROOT);
		if (settings.ignored().contains(key))
			return null;
		final String mapped = settings.headers().get(key);
		return mapped == null ? find(name) : requireColumn(mapped);
	}

	/** Resolves the header and returns its errors. */
	List<ImportError> header(final ImportReader.Line line, final String file, final Dialect dialect) {
		return header(line, file, (column, rule) -> new ImportValues(column, rule, dialect));
	}

	/**
	 * Resolves one named record against the registered Schema, retaining omitted
	 * columns.
	 */
	List<ImportError> objectHeader(final ImportReader.Line line, final String file, final Dialect dialect) {
		return header(line, file, (column, rule) -> new ImportValues(column, rule, dialect), true);
	}

	/** Without the limits of a database. */
	List<ImportError> header(final ImportReader.Line line, final String file, final boolean emptyStringIsNull) {
		return header(line, file, (column, rule) -> new ImportValues(column, rule, emptyStringIsNull));
	}

	private List<ImportError> header(final ImportReader.Line line, final String file,
			final BiFunction<Column, FileImport.ColumnRule, ImportValues> values) {
		return header(line, file, values, false);
	}

	private List<ImportError> header(final ImportReader.Line line, final String file,
			final BiFunction<Column, FileImport.ColumnRule, ImportValues> values, final boolean objectRecord) {
		final List<ImportError> errors = new ArrayList<>();
		final Map<String, FileImport.ColumnRule> rules = new LinkedHashMap<>();
		settings.rules().forEach((name, rule) -> {
			final String column = requireColumn(name).getName();
			if (rules.put(column, rule) != null) {
				throw new IllegalArgumentException("Column " + column + " is named in two ways in the import settings");
			}
		});
		final Set<String> headers = new HashSet<>();
		for (final Object value : line.values()) {
			final String header = value == null ? "" : value.toString().strip();
			final String key = header.toLowerCase(Locale.ROOT);
			headers.add(key);
			if (settings.ignored().contains(key)) {
				fields.add(new Field(header, null, null, false));
				continue;
			}
			final Column column = header.isEmpty() ? null : inputColumn(header);
			if (column == null) {
				errors.add(new ImportError(file, line.number(), header, null, ImportError.Code.UNKNOWN_COLUMN,
						header.isEmpty() ? "A header name is empty"
								: "No column of " + binding.tableIdentity() + "; map or ignore it",
						header));
				fields.add(new Field(header, null, null, false));
				continue;
			}
			final String name = column.getName();
			if (written.contains(name)) {
				errors.add(error(file, line, header, name, ImportError.Code.DUPLICATE_COLUMN,
						"Another header names the same column"));
				continue;
			}
			final String refusal = refusal(column);
			if (refusal != null) {
				errors.add(error(file, line, header, name, ImportError.Code.READ_ONLY_COLUMN, refusal));
			}
			written.add(name);
			fields.add(new Field(header, column, values.apply(column, rules.get(name)), column.isNotNull()
					|| matchKey.contains(name) || binding.version() != null && binding.version().column() == column));
		}
		for (final String header : settings.headers().keySet()) {
			if (!objectRecord && !headers.contains(header)) {
				errors.add(error(file, line, header, null, ImportError.Code.MISSING_COLUMN,
						"mapColumn names a header that is not in the file"));
			}
		}
		for (final Column column : table.getColumns()) {
			final String name = column.getName();
			if (written.contains(name) || column.isHidden() || EntityBinding.isReadOnlyColumn(column)) {
				continue;
			}
			missing.add(name);
			final String reason = matchKey.contains(name) ? "The match key must be in the file"
					: operation != ImportOperation.UPDATE && isRequired(column)
							? "A new row needs it: NOT NULL without a default"
							: !objectRecord && requestedUpdates.contains(name) ? "updateColumns names it" : null;
			if (reason != null) {
				errors.add(error(file, line, null, name, ImportError.Code.MISSING_COLUMN, reason));
			}
		}
		classify();
		if (!objectRecord && errors.isEmpty() && written.isEmpty()) {
			errors.add(
					error(file, line, null, null, ImportError.Code.MISSING_COLUMN, "The file has no column to write"));
		}
		if (!objectRecord && errors.isEmpty() && operation == ImportOperation.UPDATE && updates.isEmpty()) {
			errors.add(
					error(file, line, null, null, ImportError.Code.MISSING_COLUMN, "The file has no column to update"));
		}
		return errors;
	}

	private static ImportError error(final String file, final ImportReader.Line line, final String header,
			final String column, final ImportError.Code code, final String detail) {
		return new ImportError(file, line.number(), header, column, code, detail, null);
	}

	private String refusal(final Column column) {
		final String name = column.getName();
		if (column.isHidden() || EntityBinding.isReadOnlyColumn(column)) {
			return "The database supplies this read-only column; ignore it";
		}
		final PropertyBinding property = binding.propertyForColumn(name);
		if (property != null && property.audit() != null) {
			return "The database sets this audit column; ignore it";
		}
		final boolean matched = matchKey.contains(name);
		if (operation == ImportOperation.UPDATE) {
			if (primaryKey.contains(name) && !matched) {
				return "An import never updates the primary key; ignore the column";
			}
			if (column.isIdentity() && !matched) {
				return "An identity column is not updated; ignore it";
			}
		} else if (column.isIdentity() && !settings.isKeepIdentity()) {
			return "The database generates identity values; ignore the column or use keepIdentity()";
		}
		return null;
	}

	private boolean isRequired(final Column column) {
		if (binding.version() != null && binding.version().column() == column) {
			return true;
		}
		final PropertyBinding property = binding.propertyForColumn(column.getName());
		return column.isNotNull() && column.getDefaultValue() == null && !column.isIdentity()
				&& column.getSequenceName() == null && (property == null || !property.generated())
				&& (column.getDataType() == null || !column.getDataType().isAutoIncrementable());
	}

	private void classify() {
		for (final String name : written) {
			if (operation == ImportOperation.INSERT || matchKey.contains(name)) {
				continue;
			}
			if (primaryKey.contains(name) || table.getColumns().get(name).isIdentity()
					|| !requestedUpdates.isEmpty() && !requestedUpdates.contains(name)) {
				insertOnly.add(name);
			} else {
				updates.add(name);
			}
		}
		checkedKey = operation != ImportOperation.INSERT ? matchKey
				: !primaryKey.isEmpty() && written.containsAll(primaryKey) ? List.copyOf(primaryKey) : List.of();
	}

	/**
	 * The target with only the columns of the file, so that the executors leave the
	 * others alone.
	 */
	Table projection() {
		if (projection == null) {
			final Table copy = new Table(table.getName());
			copy.setSchemaName(table.getSchemaName());
			copy.setCatalogName(table.getCatalogName());
			for (final Column column : table.getColumns()) {
				if (written.contains(column.getName())) {
					copy.getColumns().add(column.clone());
				}
			}
			projection = copy;
		}
		return projection;
	}

	/** Name of the primary key, unique constraint or unique index, or null. */
	private String uniqueKeyName(final List<String> columns) {
		final Set<String> names = new HashSet<>(columns);
		for (final UniqueConstraint constraint : table.getConstraints().getUniqueConstraints()) {
			if (names.equals(new HashSet<>(constraint.getColumns().stream().map(c -> c.getName()).toList()))) {
				return String.valueOf(constraint.getName());
			}
		}
		for (final Index index : table.getIndexes()) {
			if (index.isUnique() && (index.getWhere() == null || index.getWhere().isBlank())
					&& names.equals(new HashSet<>(index.getColumns().stream().map(c -> c.getName()).toList()))) {
				return String.valueOf(index.getName());
			}
		}
		return null;
	}

	UniqueConstraint matchConstraint() {
		return EntityWriter.matchingConstraint(table, new HashSet<>(matchKey));
	}

	EntityBinding binding() {
		return binding;
	}

	/** The complete target table. */
	Table table() {
		return table;
	}

	List<Field> fields() {
		return fields;
	}

	List<String> matchKey() {
		return matchKey;
	}

	List<String> checkedKey() {
		return checkedKey;
	}

	List<String> written() {
		return written;
	}

	List<String> updates() {
		return updates;
	}

	List<String> insertOnly() {
		return insertOnly;
	}

	List<String> missing() {
		return missing;
	}

	boolean writesIdentity() {
		return written.stream().anyMatch(name -> table.getColumns().get(name).isIdentity());
	}
}
