/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.swing.designer;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import dev.sqlapp.swing.SchemaXmlInput;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.dataformat.yaml.YAMLMapper;
import tools.jackson.dataformat.yaml.YAMLWriteFeature;

/** Table positions stored in YAML beside the Schema XML file. */
final class LayoutFile {
	private static final int FORMAT_VERSION = 1;
	private static final YAMLMapper MAPPER = YAMLMapper.builder().disable(YAMLWriteFeature.WRITE_DOC_START_MARKER)
			.enable(YAMLWriteFeature.MINIMIZE_QUOTES).enable(YAMLWriteFeature.ALWAYS_QUOTE_NUMBERS_AS_STRINGS).build();

	/** Upper-left corner of a table. */
	record Position(int x, int y) {
	}

	/**
	 * @param positions   positions in file order; empty when there is no file
	 * @param fingerprint hash of the file, or {@code null} when there is no file
	 */
	record Content(Map<TableKey, Position> positions, String fingerprint) {
	}

	private LayoutFile() {
	}

	/** {@code catalog.xml} has the layout file {@code catalog.layout.yaml}. */
	static Path of(final Path schemaXml) {
		final String name = schemaXml.getFileName().toString();
		final int dot = name.lastIndexOf('.');
		return schemaXml.resolveSibling((dot > 0 ? name.substring(0, dot) : name) + ".layout.yaml");
	}

	static Content read(final Path file) throws IOException {
		if (!Files.exists(file))
			return new Content(Map.of(), null);
		final byte[] bytes = Files.readAllBytes(file);
		final JsonNode root;
		try {
			root = MAPPER.readTree(bytes);
		} catch (final JacksonException e) {
			throw new IOException("Invalid YAML in " + file.getFileName() + ": " + e.getOriginalMessage(), e);
		}
		final List<String> errors = new ArrayList<>();
		final Map<TableKey, Position> positions = new LinkedHashMap<>();
		if (root == null || !root.isObject()) {
			errors.add("a mapping with formatVersion and tables is required");
		} else {
			unknownKeys(root, Set.of("formatVersion", "tables"), "", errors);
			final JsonNode version = root.get("formatVersion");
			if (version == null || !version.isInt() || version.intValue() != FORMAT_VERSION)
				errors.add("formatVersion: " + FORMAT_VERSION + " is required");
			final JsonNode tables = root.get("tables");
			if (tables != null && !tables.isNull() && !tables.isArray())
				errors.add("tables: a list is required");
			for (int i = 0; tables != null && tables.isArray() && i < tables.size(); i++)
				table(tables.get(i), "tables[" + i + "]", positions, errors);
		}
		if (!errors.isEmpty())
			throw new IOException("Invalid layout file " + file.getFileName() + ": " + String.join("; ", errors));
		return new Content(positions, SchemaXmlInput.fingerprint(bytes));
	}

	private static void table(final JsonNode node, final String path, final Map<TableKey, Position> positions,
			final List<String> errors) {
		if (!node.isObject()) {
			errors.add(path + ": a mapping is required");
			return;
		}
		unknownKeys(node, Set.of("catalog", "schema", "name", "x", "y"), path + ".", errors);
		final String name = text(node, "name", path, errors);
		final JsonNode x = node.get("x");
		final JsonNode y = node.get("y");
		if (name == null)
			errors.add(path + ".name: required");
		else if (x == null || y == null || !x.isInt() || !y.isInt())
			errors.add(path + ": x and y must be whole numbers");
		else if (positions.putIfAbsent(
				new TableKey(text(node, "catalog", path, errors), text(node, "schema", path, errors), name),
				new Position(x.intValue(), y.intValue())) != null)
			errors.add(path + ": the table is listed twice");
	}

	private static String text(final JsonNode node, final String key, final String path, final List<String> errors) {
		final JsonNode value = node.get(key);
		if (value == null || value.isNull())
			return null;
		if (!value.isValueNode()) {
			errors.add(path + "." + key + ": a text is required");
			return null;
		}
		return value.asString();
	}

	private static void unknownKeys(final JsonNode node, final Set<String> allowed, final String path,
			final List<String> errors) {
		for (final String key : node.propertyNames())
			if (!allowed.contains(key))
				errors.add(path + key + ": unknown key");
	}

	/**
	 * Replaces the file with the positions in name order, so that version control
	 * shows small differences.
	 *
	 * @return the hash of the new content
	 */
	static String write(final Path file, final Map<TableKey, Position> positions) throws IOException {
		final List<Map<String, Object>> tables = new ArrayList<>();
		new TreeMap<>(positions).forEach((key, position) -> {
			final Map<String, Object> table = new LinkedHashMap<>();
			if (key.catalog() != null)
				table.put("catalog", key.catalog());
			if (key.schema() != null)
				table.put("schema", key.schema());
			table.put("name", key.name());
			table.put("x", position.x());
			table.put("y", position.y());
			tables.add(table);
		});
		final Map<String, Object> root = new LinkedHashMap<>();
		root.put("formatVersion", FORMAT_VERSION);
		root.put("tables", tables);
		// The writer quotes the key y, which is a boolean in YAML 1.1.
		final byte[] bytes = MAPPER.writeValueAsString(root).replace("\r\n", "\n")
				.replaceAll("(?m)^  \"y\": (-?\\d+)$", "  y: $1").getBytes(StandardCharsets.UTF_8);
		final Path target = file.toAbsolutePath();
		final Path temporary = Files.createTempFile(target.getParent(), ".sqlapp-layout-", ".tmp");
		try {
			Files.write(temporary, bytes);
			try {
				Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
			} catch (final AtomicMoveNotSupportedException e) {
				Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
			}
		} finally {
			Files.deleteIfExists(temporary);
		}
		return SchemaXmlInput.fingerprint(bytes);
	}

	/** @return the hash of the current file, or {@code null} when there is none */
	static String fingerprint(final Path file) throws IOException {
		return Files.exists(file) ? SchemaXmlInput.fingerprint(Files.readAllBytes(file)) : null;
	}
}
