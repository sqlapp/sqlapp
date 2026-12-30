/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.command.javaschema;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import dev.sqlapp.data.db.command.exceptions.CommandException;
import dev.sqlapp.jdbc.client.ManagedScope;
import dev.sqlapp.jdbc.client.ManagedScope.ManagedSequence;
import dev.sqlapp.jdbc.client.ManagedScope.ManagedTable;
import dev.sqlapp.jdbc.client.SchemaDrop;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.dataformat.yaml.YAMLMapper;

/**
 * The YAML files of Java schema declarations. Unknown keys are errors and names
 * are kept exactly as written. Version 2 adds schema-level sequences; version 1
 * files are still read, as having no sequences.
 *
 * <pre>
 * # Managed scope, written by the command and kept under version control
 * formatVersion: 2
 * tables:
 *   - schema: PUBLIC
 *     name: EMP
 *     columns: [ID, NAME]
 *     constraints: [PK_EMP]
 *     indexes: []
 * sequences:
 *   - schema: PUBLIC
 *     name: EMP_NO_SEQ
 *
 * # Drops, written by hand
 * formatVersion: 2
 * drops:
 *   - kind: COLUMN      # TABLE, COLUMN, CONSTRAINT, INDEX or SEQUENCE
 *     schema: PUBLIC    # optional when the table or sequence name is unique
 *     table: EMP        # not for SEQUENCE
 *     name: STATUS      # not for TABLE
 * </pre>
 */
final class JavaSchemaFiles {

	private static final YAMLMapper MAPPER = YAMLMapper.builder().build();

	/** The format version that {@link #toYaml(ManagedScope)} writes. */
	public static final int FORMAT_VERSION = 2;

	private JavaSchemaFiles() {
	}

	/** Reads a managed scope file. */
	public static ManagedScope readScope(final File file) {
		final Reader reader = new Reader(file, "Managed scope file", "tables", "sequences");
		final List<ManagedTable> tables = new ArrayList<>();
		for (final Entry entry : reader.entries("tables",
				Set.of("catalog", "schema", "name", "columns", "constraints", "indexes"), true)) {
			final String name = entry.text("name", true);
			final ManagedTable table = new ManagedTable(entry.text("catalog", false), entry.text("schema", false),
					name == null ? "" : name, entry.names("columns"), entry.names("constraints"),
					entry.names("indexes"));
			if (tables.stream().anyMatch(t -> t.displayName().equals(table.displayName()))) {
				reader.errors.add(entry.path + ": table " + table.displayName() + " is listed twice");
			}
			tables.add(table);
		}
		final List<ManagedSequence> sequences = new ArrayList<>();
		for (final Entry entry : reader.entries("sequences", Set.of("catalog", "schema", "name"),
				reader.version == 2)) {
			final String name = entry.text("name", true);
			final ManagedSequence sequence = new ManagedSequence(entry.text("catalog", false),
					entry.text("schema", false), name == null ? "" : name);
			if (sequences.stream().anyMatch(s -> s.displayName().equals(sequence.displayName()))) {
				reader.errors.add(entry.path + ": sequence " + sequence.displayName() + " is listed twice");
			}
			sequences.add(sequence);
		}
		reader.failOnErrors();
		return new ManagedScope(tables, sequences);
	}

	/** Reads a drop file. */
	public static List<SchemaDrop> readDrops(final File file) {
		final Reader reader = new Reader(file, "Drop file", "drops");
		final List<SchemaDrop> drops = new ArrayList<>();
		for (final Entry entry : reader.entries("drops", Set.of("kind", "catalog", "schema", "table", "name"), true)) {
			final String kind = entry.text("kind", true);
			if (kind == null) {
				continue;
			}
			final boolean sequence = kind.equalsIgnoreCase(SchemaDrop.Kind.SEQUENCE.name());
			if (sequence && reader.version < 2) {
				reader.errors.add(entry.path + ": kind SEQUENCE needs formatVersion: 2");
				continue;
			}
			final String table = entry.text("table", !sequence);
			final String name = entry.text("name", false);
			if (sequence ? table != null || name == null : table == null) {
				if (sequence) {
					reader.errors.add(entry.path + ": a SEQUENCE drop has a name and no table");
				}
				continue;
			}
			try {
				drops.add(new SchemaDrop(entry.text("catalog", false), entry.text("schema", false), table,
						SchemaDrop.Kind.valueOf(kind.toUpperCase(Locale.ROOT)), name));
			} catch (final IllegalArgumentException e) {
				reader.errors.add(entry.path + ": kind must be TABLE without a name, COLUMN, CONSTRAINT or INDEX"
						+ " with a name" + (reader.version < 2 ? "" : ", or SEQUENCE with a name and no table"));
			}
		}
		reader.failOnErrors();
		return drops;
	}

	/** The text of a managed scope file. */
	public static String toYaml(final ManagedScope scope) {
		final Map<String, Object> root = new LinkedHashMap<>();
		root.put("formatVersion", FORMAT_VERSION);
		root.put("tables", scope.tables().stream().map(table -> {
			final Map<String, Object> map = new LinkedHashMap<>();
			if (table.catalog() != null) {
				map.put("catalog", table.catalog());
			}
			if (table.schema() != null) {
				map.put("schema", table.schema());
			}
			map.put("name", table.name());
			map.put("columns", table.columns());
			map.put("constraints", table.constraints());
			map.put("indexes", table.indexes());
			return map;
		}).toList());
		root.put("sequences", scope.sequences().stream().map(sequence -> {
			final Map<String, Object> map = new LinkedHashMap<>();
			if (sequence.catalog() != null) {
				map.put("catalog", sequence.catalog());
			}
			if (sequence.schema() != null) {
				map.put("schema", sequence.schema());
			}
			map.put("name", sequence.name());
			return map;
		}).toList());
		return MAPPER.writeValueAsString(root).replace("\r\n", "\n");
	}

	static String maintenanceYaml(List<dev.sqlapp.data.db.maintenance.partition.PartitionPolicy> policies) {
		var entries = new ArrayList<Map<String, Object>>();
		for (var policy : policies) {
			Map<String, Object> entry = new LinkedHashMap<>();
			entry.put("id", policy.id());
			entry.put("table", policy.schemaName() == null ? policy.tableName()
					: policy.schemaName() + "." + policy.tableName());
			entry.put("partitionBy", policy.partitionBy());
			entry.put("interval", policy.interval().unit().name());
			if (policy.interval().yearStartMonth() != 1) entry.put("yearStartMonth", policy.interval().yearStartMonth());
			entry.put("timeZone", policy.timeZone().getId());
			entry.put("ahead", policy.ahead());
			if (policy.retention() != null) {
				String unit = switch (policy.interval().unit()) {
					case HOUR -> "hours"; case DAY -> "days"; case MONTH -> "months"; case YEAR -> "years";
				};
				entry.put("retention", Map.of(unit, policy.retention()));
			}
			if (policy.start() != null) entry.put("start", policy.start().toString());
			if (policy.nameTemplateExplicit()) entry.put("nameTemplate", policy.nameTemplate());
			if (policy.subpartitionBy() != null) {
				Map<String, Object> subpartition = new LinkedHashMap<>();
				subpartition.put("type", policy.subpartitionBy().type().name());
				subpartition.put("column", policy.subpartitionBy().column());
				subpartition.put("count", policy.subpartitionBy().count());
				entry.put("subpartitionBy", subpartition);
			}
			entries.add(entry);
		}
		String yaml = MAPPER.writeValueAsString(Map.of("partitions", entries)).replace("\r\n", "\n");
		dev.sqlapp.data.db.command.maintenance.MaintenancePolicyFile.read(yaml);
		return yaml;
	}

	private static final class Reader {
		private final File file;
		private final String what;
		private final JsonNode root;
		private final List<String> errors = new ArrayList<>();
		/** 1 or 2; 0 when the file states no supported version. */
		private final int version;

		Reader(final File file, final String what, final String... lists) {
			this.file = file;
			this.what = what;
			final String text;
			try {
				text = Files.readString(file.toPath(), StandardCharsets.UTF_8);
			} catch (final IOException e) {
				throw new UncheckedIOException(what + " cannot be read: " + file, e);
			}
			try {
				this.root = MAPPER.readTree(text);
			} catch (final JacksonException e) {
				throw new CommandException(what + " is not valid YAML: " + file + ": " + e.getOriginalMessage(), e);
			}
			if (root == null || !root.isObject()) {
				throw new CommandException(what + " must be a mapping: " + file);
			}
			final JsonNode stated = root.get("formatVersion");
			if (stated == null || !stated.isIntegralNumber() || stated.asInt() < 1
					|| stated.asInt() > FORMAT_VERSION) {
				errors.add("formatVersion: 1 or " + FORMAT_VERSION + " is required");
				version = 0;
			} else {
				version = stated.asInt();
			}
			final Set<String> known = Set.of(lists);
			for (final String name : root.propertyNames()) {
				if (name.equals("sequences") && known.contains(name) && version == 1) {
					errors.add(name + ": needs formatVersion: 2");
				} else if (!name.equals("formatVersion") && !known.contains(name)) {
					errors.add(name + ": unknown key");
				}
			}
		}

		List<Entry> entries(final String key, final Set<String> keys, final boolean required) {
			final JsonNode list = root.get(key);
			final List<Entry> entries = new ArrayList<>();
			if (list == null && !required) {
				return entries;
			}
			if (list == null || !list.isArray()) {
				errors.add(key + ": a list is required");
				return entries;
			}
			for (int i = 0; i < list.size(); i++) {
				final String path = key + "[" + i + "]";
				if (!list.get(i).isObject()) {
					errors.add(path + ": a mapping is required");
					continue;
				}
				for (final String name : list.get(i).propertyNames()) {
					if (!keys.contains(name)) {
						errors.add(path + "." + name + ": unknown key");
					}
				}
				entries.add(new Entry(path, list.get(i), errors));
			}
			return entries;
		}

		void failOnErrors() {
			if (!errors.isEmpty()) {
				final String separator = System.lineSeparator() + "  ";
				throw new CommandException(what + " has errors: " + file + separator + String.join(separator, errors));
			}
		}
	}

	private record Entry(String path, JsonNode node, List<String> errors) {

		String text(final String key, final boolean required) {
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

		List<String> names(final String key) {
			final JsonNode value = node.get(key);
			final List<String> names = new ArrayList<>();
			if (value == null || !value.isArray()) {
				errors.add(path + "." + key + ": a list is required");
				return names;
			}
			for (final JsonNode name : value) {
				if (!name.isString()) {
					errors.add(path + "." + key + ": a list of texts is required: " + name);
				} else {
					names.add(name.asString());
				}
			}
			return names;
		}
	}
}
