/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.command;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import dev.sqlapp.data.schemas.ColumnRenameDeclaration;
import dev.sqlapp.data.schemas.RenameDeclarationException;
import dev.sqlapp.data.schemas.ColumnRenameDeclarations;
import dev.sqlapp.data.schemas.RenameDetection;
import dev.sqlapp.data.schemas.EqualsHandler;
import dev.sqlapp.data.schemas.RenameDeclarations;
import dev.sqlapp.data.schemas.TableRenameDeclaration;
import dev.sqlapp.data.schemas.TableRenameDeclarations;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.dataformat.yaml.YAMLMapper;

/**
 * Reads and writes a rename declaration file and applies it to an equals handler.
 *
 * <pre>
 * formatVersion: 1
 * tables:
 *   - schema: PUBLIC
 *     from: CUSTOMER
 *     to: CUSTOMERS
 * columns:
 *   - table:
 *       catalog: null
 *       schema: PUBLIC
 *       name: CUSTOMERS
 *     from: FAX_NUMBER
 *     to: FAX
 *     note: Shortened while the fax screen was redesigned
 * </pre>
 *
 * Names are kept exactly as written, letter case and spaces included. A missing
 * or {@code null} catalog or schema means "not set", not "any". Unknown keys
 * are errors. A column rename can name its table by the old or the new name.
 */
public final class RenamesFile {

	private static final YAMLMapper MAPPER = YAMLMapper.builder().build();

	private static final Set<String> ROOT_KEYS = Set.of("formatVersion", "columns", "tables");
	private static final Set<String> TABLE_RENAME_KEYS = Set.of("catalog", "schema", "from", "to", "note");
	private static final Set<String> COLUMN_KEYS = Set.of("table", "from", "to", "note");
	private static final Set<String> TABLE_KEYS = Set.of("catalog", "schema", "name");

	private RenamesFile() {
	}

	/**
	 * @param file the declaration file
	 * @return the declarations
	 * @throws RenameDeclarationException for invalid content
	 * @throws UncheckedIOException             when the file cannot be read
	 */
	public static RenameDeclarations read(final File file) {
		final String text;
		try {
			text = Files.readString(file.toPath(), StandardCharsets.UTF_8);
		} catch (final IOException e) {
			throw new UncheckedIOException("Rename file cannot be read: " + file + ": " + e.getMessage(), e);
		}
		final JsonNode root;
		try {
			root = MAPPER.readTree(text);
		} catch (final JacksonException e) {
			throw new RenameDeclarationException(
					"Rename file is not valid YAML: " + file + ": " + e.getOriginalMessage());
		}
		if (root == null || !root.isObject()) {
			throw new RenameDeclarationException("Rename file must be a mapping: " + file);
		}
		final List<String> errors = new ArrayList<>();
		unknownKeys(root, ROOT_KEYS, "", errors);
		final JsonNode version = root.get("formatVersion");
		if (version == null || !version.isIntegralNumber() || version.asInt() != 1) {
			errors.add("formatVersion: 1 is required");
		}
		final List<TableRenameDeclaration> tableDeclarations = new ArrayList<>();
		final JsonNode tables = root.get("tables");
		if (tables != null && !tables.isNull()) {
			if (!tables.isArray()) {
				errors.add("tables: a list is required");
			} else {
				for (int i = 0; i < tables.size(); i++) {
					final TableRenameDeclaration declaration = table(tables.get(i), "tables[" + i + "]", errors);
					if (declaration != null) {
						tableDeclarations.add(declaration);
					}
				}
			}
		}
		final List<ColumnRenameDeclaration> declarations = new ArrayList<>();
		final JsonNode columns = root.get("columns");
		if (columns != null && !columns.isNull()) {
			if (!columns.isArray()) {
				errors.add("columns: a list is required");
			} else {
				for (int i = 0; i < columns.size(); i++) {
					final ColumnRenameDeclaration declaration = column(columns.get(i), "columns[" + i + "]", errors);
					if (declaration != null) {
						declarations.add(declaration);
					}
				}
			}
		}
		if (errors.isEmpty()) {
			try {
				return new RenameDeclarations(TableRenameDeclarations.of(tableDeclarations),
						ColumnRenameDeclarations.of(declarations));
			} catch (final RenameDeclarationException e) {
				errors.add(e.getMessage());
			}
		}
		throw new RenameDeclarationException("Rename file has errors: " + file + System.lineSeparator()
				+ "  " + String.join(System.lineSeparator() + "  ", errors));
	}

	/**
	 * @param renames declarations
	 * @return the text of a declaration file that {@link #read(File)} accepts
	 */
	public static String toYaml(final RenameDeclarations renames) {
		final Map<String, Object> root = new LinkedHashMap<>();
		root.put("formatVersion", 1);
		root.put("tables", renames.tables().declarations().stream().map(declaration -> {
			final Map<String, Object> table = new LinkedHashMap<>();
			put(table, "catalog", declaration.catalogName());
			put(table, "schema", declaration.schemaName());
			return names(table, declaration.from(), declaration.to(), declaration.note());
		}).toList());
		root.put("columns", renames.columns().declarations().stream().map(declaration -> {
			final Map<String, Object> table = new LinkedHashMap<>();
			put(table, "catalog", declaration.catalogName());
			put(table, "schema", declaration.schemaName());
			table.put("name", declaration.tableName());
			final Map<String, Object> column = new LinkedHashMap<>();
			column.put("table", table);
			return names(column, declaration.from(), declaration.to(), declaration.note());
		}).toList());
		return MAPPER.writeValueAsString(root).replace("\r\n", "\n");
	}

	private static Map<String, Object> names(final Map<String, Object> entry, final String from, final String to,
			final String note) {
		entry.put("from", from);
		entry.put("to", to);
		put(entry, "note", note);
		return entry;
	}

	private static void put(final Map<String, Object> entry, final String key, final String value) {
		if (value != null) {
			entry.put(key, value);
		}
	}

	private static TableRenameDeclaration table(final JsonNode node, final String path, final List<String> errors) {
		if (node == null || !node.isObject()) {
			errors.add(path + ": a mapping with from and to is required");
			return null;
		}
		final int before = errors.size();
		unknownKeys(node, TABLE_RENAME_KEYS, path, errors);
		final String catalog = text(node, "catalog", path, false, errors);
		final String schema = text(node, "schema", path, false, errors);
		final String from = text(node, "from", path, true, errors);
		final String to = text(node, "to", path, true, errors);
		final String note = text(node, "note", path, false, errors);
		if (errors.size() > before) {
			return null;
		}
		try {
			return new TableRenameDeclaration(catalog, schema, from, to, note);
		} catch (final RenameDeclarationException e) {
			errors.add(path + ": " + e.getMessage());
			return null;
		}
	}

	private static ColumnRenameDeclaration column(final JsonNode node, final String path, final List<String> errors) {
		if (node == null || !node.isObject()) {
			errors.add(path + ": a mapping with table, from and to is required");
			return null;
		}
		final int before = errors.size();
		unknownKeys(node, COLUMN_KEYS, path, errors);
		final JsonNode table = node.get("table");
		String catalog = null;
		String schema = null;
		String name = null;
		if (table == null || !table.isObject()) {
			errors.add(path + ".table: a mapping with name is required");
		} else {
			unknownKeys(table, TABLE_KEYS, path + ".table", errors);
			catalog = text(table, "catalog", path + ".table", false, errors);
			schema = text(table, "schema", path + ".table", false, errors);
			name = text(table, "name", path + ".table", true, errors);
		}
		final String from = text(node, "from", path, true, errors);
		final String to = text(node, "to", path, true, errors);
		final String note = text(node, "note", path, false, errors);
		if (errors.size() > before) {
			return null;
		}
		try {
			return new ColumnRenameDeclaration(catalog, schema, name, from, to, note);
		} catch (final RenameDeclarationException e) {
			errors.add(path + ": " + e.getMessage());
			return null;
		}
	}

	/** Exact text: letter case and surrounding spaces are kept. */
	private static String text(final JsonNode node, final String key, final String path, final boolean required,
			final List<String> errors) {
		final JsonNode value = node.get(key);
		if (value == null || value.isNull()) {
			if (required) {
				errors.add(path + "." + key + ": required");
			}
			return null;
		}
		if (!value.isString() || value.asString().isEmpty()) {
			errors.add(path + "." + key + ": a text is required: " + value);
			return null;
		}
		return value.asString();
	}

	private static void unknownKeys(final JsonNode node, final Set<String> keys, final String path,
			final List<String> errors) {
		for (final Iterator<String> names = node.propertyNames().iterator(); names.hasNext();) {
			final String name = names.next();
			if (!keys.contains(name)) {
				errors.add((path.isEmpty() ? name : path + "." + name) + ": unknown key");
			}
		}
	}

	/**
	 * @param value NONE, INFER or EXPLICIT, in any letter case
	 * @return the mode
	 */
	public static RenameDetection detection(final String value) {
		try {
			return RenameDetection.valueOf(value.strip().toUpperCase(Locale.ROOT));
		} catch (final IllegalArgumentException e) {
			throw new RenameDeclarationException(
					"renameDetection must be NONE, INFER or EXPLICIT: " + value);
		}
	}

	/**
	 * Returns a copy of the handler with the rename settings applied, so that a
	 * shared handler is never changed.
	 *
	 * @param handler   the equals handler
	 * @param detection the mode, or {@code null} to keep the handler's mode
	 * @param file      the declaration file, or {@code null} to keep the handler's
	 *                  declarations
	 * @return the handler to diff with
	 * @throws RenameDeclarationException when declarations are set without
	 *                                          EXPLICIT
	 */
	public static EqualsHandler apply(final EqualsHandler handler, final RenameDetection detection,
			final File file) {
		final EqualsHandler result = handler.clone();
		if (detection != null) {
			result.setRenameDetection(detection);
		}
		if (file != null) {
			final RenameDeclarations declarations = read(file);
			result.setTableRenameDeclarations(declarations.tables());
			result.setColumnRenameDeclarations(declarations.columns());
		}
		result.validateRenameSettings();
		return result;
	}
}
