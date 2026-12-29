/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.command.javaentities;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import dev.sqlapp.data.db.command.exceptions.CommandException;
import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.jdbc.client.EntityGenerationOptions.Builder;
import dev.sqlapp.jdbc.client.EntityGenerationOptions.ColumnOverride;
import dev.sqlapp.jdbc.client.EntityGenerationOptions.Qualification;
import dev.sqlapp.jdbc.client.EntityGenerationOptions.TableOverride;
import dev.sqlapp.jdbc.client.EntityGenerationOptions.TableSelector;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.dataformat.yaml.YAMLMapper;

/** Strict, overrides-only YAML boundary; names are never split on dots. */
final class EntityOverridesFile {

	private static final YAMLMapper YAML = YAMLMapper.builder()
			.enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
			.enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();

	private final List<String> errors = new ArrayList<>();

	private EntityOverridesFile() {
	}

	static void apply(final Path file, final Builder builder) throws IOException {
		try {
			final JsonNode root = YAML.readTree(Files.readString(file));
			final EntityOverridesFile reader = new EntityOverridesFile();
			reader.read(root, builder);
			if (!reader.errors.isEmpty()) {
				throw new CommandException("Invalid configFile " + file + ":\n" + String.join("\n", reader.errors));
			}
		} catch (final tools.jackson.core.JacksonException e) {
			throw new CommandException("Invalid configFile " + file + ": " + e.getMessage(), e);
		}
	}

	private void read(final JsonNode root, final Builder builder) {
		object(root, "configFile", Set.of("typeMappings", "qualification", "tables"));
		if (root == null || !root.isObject()) {
			return;
		}
		if (root.has("typeMappings")) {
			final JsonNode mappings = root.get("typeMappings");
			object(mappings, "typeMappings", null);
			if (mappings.isObject()) {
				mappings.properties().forEach(entry -> {
					final String type = text(entry.getValue(), "typeMappings." + entry.getKey(), true);
					try {
						builder.typeMapping(DataType.valueOf(entry.getKey()), type);
					} catch (final IllegalArgumentException e) {
						errors.add("typeMappings: unknown DataType " + entry.getKey() + "; use a DataType enum name");
					}
				});
			}
		}
		if (root.has("qualification")) {
			final JsonNode qualification = root.get("qualification");
			object(qualification, "qualification", Set.of("catalog", "schema"));
			for (final String key : List.of("catalog", "schema")) {
				if (!qualification.has(key)) {
					continue;
				}
				final String value = text(qualification.get(key), "qualification." + key, true);
				if (value == null) {
					continue;
				}
				try {
					final Qualification policy = Qualification.valueOf(value.toUpperCase(Locale.ROOT));
					if (key.equals("catalog")) {
						builder.catalog(policy);
					} else {
						builder.schema(policy);
					}
				} catch (final IllegalArgumentException e) {
					errors.add("qualification." + key + ": use auto, always or never");
				}
			}
		}
		if (root.has("tables")) {
			final JsonNode tables = root.get("tables");
			if (!tables.isArray()) {
				errors.add("tables: expected a list of overrides");
				return;
			}
			for (int i = 0; i < tables.size(); i++) {
				readTable(tables.get(i), "tables[" + i + "]", builder);
			}
		}
	}

	private void readTable(final JsonNode node, final String path, final Builder builder) {
		object(node, path, Set.of("table", "className", "columns"));
		if (node == null || !node.isObject()) {
			return;
		}
		final TableSelector selector = selector(node.path("table"), path + ".table");
		final var columns = new LinkedHashMap<String, ColumnOverride>();
		if (node.has("columns")) {
			final JsonNode choices = node.get("columns");
			object(choices, path + ".columns", null);
			if (choices.isObject()) {
				choices.properties().forEach(entry -> {
					final JsonNode column = entry.getValue();
					final String location = path + ".columns." + entry.getKey();
					object(column, location, Set.of("propertyName", "javaType", "generated", "exclude",
							"json", "ignoreUnknownProperties"));
					final Boolean generated = bool(column.get("generated"), location + ".generated");
					final Boolean exclude = bool(column.get("exclude"), location + ".exclude");
					columns.put(entry.getKey(), new ColumnOverride(
							text(column.get("propertyName"), location + ".propertyName", false),
							text(column.get("javaType"), location + ".javaType", false), generated,
							Boolean.TRUE.equals(exclude), bool(column.get("json"), location + ".json"),
							bool(column.get("ignoreUnknownProperties"), location + ".ignoreUnknownProperties")));
				});
			}
		}
		builder.override(new TableOverride(selector, text(node.get("className"), path + ".className", false), columns));
	}

	private TableSelector selector(final JsonNode node, final String path) {
		if (node == null || !node.isString() && !node.isObject()) {
			errors.add(path + ": expected a table name or mapping");
			return null;
		}
		if (node.isString()) {
			return new TableSelector(text(node, path, true));
		}
		object(node, path, Set.of("catalog", "schema", "name"));
		return new TableSelector(text(node.get("catalog"), path + ".catalog", false),
				text(node.get("schema"), path + ".schema", false), text(node.get("name"), path + ".name", true));
	}

	private void object(final JsonNode node, final String path, final Set<String> keys) {
		if (node == null || !node.isObject()) {
			errors.add(path + ": expected a mapping");
			return;
		}
		if (keys != null) {
			node.properties().forEach(entry -> {
				if (!keys.contains(entry.getKey())) {
					errors.add(path + ": unknown key " + entry.getKey());
				}
			});
		}
	}

	private String text(final JsonNode node, final String path, final boolean required) {
		if (node == null && !required) {
			return null;
		}
		if (node == null || !node.isString() || node.asString().isBlank()) {
			errors.add(path + ": expected a nonblank string");
			return null;
		}
		return node.asString();
	}

	private Boolean bool(final JsonNode node, final String path) {
		if (node == null) {
			return null;
		}
		if (!node.isBoolean()) {
			errors.add(path + ": expected true or false");
			return null;
		}
		return node.asBoolean();
	}
}
