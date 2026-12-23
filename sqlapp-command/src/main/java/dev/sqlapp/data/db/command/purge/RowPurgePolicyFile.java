package dev.sqlapp.data.db.command.purge;

import java.io.File;
import java.io.IOException;
import java.io.Reader;
import java.io.StringReader;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import dev.sqlapp.data.db.purge.BoundaryAlignment;
import dev.sqlapp.data.db.purge.ForeignKeyPolicy;
import dev.sqlapp.data.db.purge.RowPurgeAction;
import dev.sqlapp.data.db.purge.RowPurgeFilter;
import dev.sqlapp.data.db.purge.RowPurgePolicy;
import dev.sqlapp.data.db.purge.RowPurgeRetention;
import dev.sqlapp.data.db.command.exceptions.CommandException;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.dataformat.yaml.YAMLMapper;

/**
 * Strict UTF-8 policy reader. Parsing performs no JDBC access; target identity,
 * column conversion, indexes, FKs and strategy prerequisites need later
 * planning. Errors identify the configuration path and never silently enable
 * deletion.
 */
public final class RowPurgePolicyFile {

	private static final Set<String> POLICY_KEYS = Set.of("id", "table", "column", "timeZone", "retention",
			"boundaryAlignment", "filters", "action", "batchSize", "maxRowsPerRun", "maxDurationPerTable",
			"pauseBetweenBatches", "requireIndex", "foreignKeyPolicy", "skipLocked", "maxRetriesPerBatch");
	private static final Set<String> RETENTION_KEYS = Set.of("hours", "days", "months", "years");
	private static final Set<String> FILTER_KEYS = Set.of("column", "equals", "notEquals", "in", "isNull");
	private static final YAMLMapper MAPPER = YAMLMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
			.enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
			.enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();

	private RowPurgePolicyFile() {
	}

	/** Reads UTF-8 policies in file order. */
	public static List<RowPurgePolicy> read(File file) {
		try (Reader reader = Files.newBufferedReader(file.toPath(), StandardCharsets.UTF_8)) {
			return read(reader, file.getPath());
		} catch (IOException e) {
			throw new CommandException("Row purge policy file cannot be read: " + file, e);
		}
	}

	/** Reads policies in text order, without connecting to a database. */
	public static List<RowPurgePolicy> read(String yaml) {
		return read(new StringReader(yaml), "policy text");
	}

	private static List<RowPurgePolicy> read(Reader reader, String source) {
		JsonNode root;
		try {
			root = MAPPER.readTree(reader);
		} catch (JacksonException e) {
			throw new CommandException(
					"Row purge policy file is not valid YAML: " + source + ": " + e.getOriginalMessage(), e);
		}
		mapping(root, "root");
		keys(root, Set.of("policies"), "");
		JsonNode list = root.get("policies");
		if (list == null || !list.isArray() || list.isEmpty()) {
			throw error("policies", "a non-empty list is required");
		}
		List<RowPurgePolicy> policies = new ArrayList<>();
		Set<String> ids = new HashSet<>();
		for (int i = 0; i < list.size(); i++) {
			String path = "policies[" + i + "]";
			RowPurgePolicy policy = policy(list.get(i), path);
			if (!ids.add(policy.id())) {
				throw error(path + ".id", "duplicate policy id: " + policy.id());
			}
			policies.add(policy);
		}
		return List.copyOf(policies);
	}

	private static RowPurgePolicy policy(JsonNode node, String path) {
		mapping(node, path);
		keys(node, POLICY_KEYS, path);
		String id = text(node, "id", path, true);
		String table = text(node, "table", path, true);
		String[] names = table.split("\\.", -1);
		if (names.length > 2 || java.util.Arrays.stream(names).anyMatch(String::isBlank)) {
			throw error(path + ".table", "use 'table' or 'schema.table'");
		}
		String column = text(node, "column", path, true);
		String zoneText = text(node, "timeZone", path, true);
		ZoneId zone;
		try {
			if (!ZoneId.getAvailableZoneIds().contains(zoneText)) {
				throw error(path + ".timeZone", "an IANA time zone is required");
			}
			zone = ZoneId.of(zoneText);
		} catch (DateTimeException e) {
			throw error(path + ".timeZone", "unknown time zone");
		}
		RowPurgeRetention retention = retention(node.get("retention"), path + ".retention");
		BoundaryAlignment alignment = enumeration(node, "boundaryAlignment", path, BoundaryAlignment.class, null);
		RowPurgeAction action = enumeration(node, "action", path, RowPurgeAction.class, null);
		RowPurgePolicy.Execution defaults = RowPurgePolicy.Execution.DEFAULT;
		try {
			RowPurgePolicy.Execution execution = new RowPurgePolicy.Execution(
					(int) integer(node, "batchSize", path, 1, 100000, defaults.batchSize()),
					integer(node, "maxRowsPerRun", path, 1, Long.MAX_VALUE, defaults.maxRowsPerRun()),
					duration(node, "maxDurationPerTable", path, defaults.maxDurationPerTable()),
					duration(node, "pauseBetweenBatches", path, defaults.pauseBetweenBatches()),
					bool(node, "requireIndex", path, defaults.requireIndex()),
					enumeration(node, "foreignKeyPolicy", path, ForeignKeyPolicy.class, defaults.foreignKeyPolicy()),
					bool(node, "skipLocked", path, defaults.skipLocked()),
					(int) integer(node, "maxRetriesPerBatch", path, 0, 5, defaults.maxRetriesPerBatch()));
			return new RowPurgePolicy(id, null, names.length == 2 ? names[0] : null, names[names.length - 1], column,
					zone, retention, alignment, filters(node.get("filters"), path + ".filters"), action, execution);
		} catch (IllegalArgumentException e) {
			throw new CommandException(path + "." + e.getMessage(), e);
		}
	}

	private static RowPurgeRetention retention(JsonNode node, String path) {
		mapping(node, path);
		keys(node, RETENTION_KEYS, path);
		if (node.size() != 1) {
			throw error(path, "exactly one of hours, days, months or years is required");
		}
		String key = node.propertyNames().iterator().next();
		int amount = (int) integer(node, key, path, 0, Integer.MAX_VALUE, 0);
		RowPurgeRetention.Unit unit = switch (key) {
		case "hours" -> RowPurgeRetention.Unit.HOUR;
		case "days" -> RowPurgeRetention.Unit.DAY;
		case "months" -> RowPurgeRetention.Unit.MONTH;
		case "years" -> RowPurgeRetention.Unit.YEAR;
		default -> throw error(path, "unsupported retention unit");
		};
		return new RowPurgeRetention(unit, amount);
	}

	private static List<RowPurgeFilter> filters(JsonNode node, String path) {
		if (node == null) {
			return List.of();
		}
		if (!node.isArray()) {
			throw error(path, "a list is required");
		}
		List<RowPurgeFilter> filters = new ArrayList<>();
		for (int i = 0; i < node.size(); i++) {
			String itemPath = path + "[" + i + "]";
			JsonNode item = node.get(i);
			mapping(item, itemPath);
			keys(item, FILTER_KEYS, itemPath);
			String column = text(item, "column", itemPath, true);
			if (item.size() != 2) {
				throw error(itemPath, "column and exactly one filter operator are required");
			}
			String key = item.propertyNames().stream().filter(name -> !name.equals("column")).findFirst().orElseThrow();
			JsonNode value = item.get(key);
			RowPurgeFilter.Operator operator;
			List<Object> values;
			if (key.equals("isNull")) {
				operator = bool(item, key, itemPath, false) ? RowPurgeFilter.Operator.IS_NULL
						: RowPurgeFilter.Operator.IS_NOT_NULL;
				values = List.of();
			} else if (key.equals("in")) {
				if (!value.isArray() || value.isEmpty() || value.size() > 100) {
					throw error(itemPath + ".in", "a list of 1 to 100 non-null scalars is required");
				}
				operator = RowPurgeFilter.Operator.IN;
				values = new ArrayList<>();
				for (int j = 0; j < value.size(); j++) {
					values.add(scalar(value.get(j), itemPath + ".in[" + j + "]"));
				}
			} else {
				operator = key.equals("equals") ? RowPurgeFilter.Operator.EQUALS : RowPurgeFilter.Operator.NOT_EQUALS;
				values = List.of(scalar(value, itemPath + "." + key));
			}
			filters.add(new RowPurgeFilter(column, operator, values));
		}
		return List.copyOf(filters);
	}

	private static Object scalar(JsonNode node, String path) {
		if (node.isString()) {
			return node.asString();
		}
		if (node.isBoolean()) {
			return node.asBoolean();
		}
		try {
			if (node.isIntegralNumber()) {
				return new BigInteger(node.toString());
			}
			if (node.isNumber()) {
				return new BigDecimal(node.toString());
			}
		} catch (NumberFormatException e) {
			throw error(path, "a finite number is required");
		}
		throw error(path, "a non-null scalar is required; use isNull for NULL predicates");
	}

	private static String text(JsonNode node, String key, String path, boolean required) {
		JsonNode value = node.get(key);
		if (value == null && !required) {
			return null;
		}
		if (value == null || !value.isString() || value.asString().isBlank()) {
			throw error(path + "." + key, "non-blank text is required");
		}
		return value.asString();
	}

	private static long integer(JsonNode node, String key, String path, long min, long max, long fallback) {
		JsonNode value = node.get(key);
		if (value == null) {
			return fallback;
		}
		if (!value.isIntegralNumber() || !value.canConvertToLong() || value.asLong() < min || value.asLong() > max) {
			throw error(path + "." + key, "an integer between " + min + " and " + max + " is required");
		}
		return value.asLong();
	}

	private static boolean bool(JsonNode node, String key, String path, boolean fallback) {
		JsonNode value = node.get(key);
		if (value == null) {
			return fallback;
		}
		if (!value.isBoolean()) {
			throw error(path + "." + key, "a boolean is required");
		}
		return value.asBoolean();
	}

	private static Duration duration(JsonNode node, String key, String path, Duration fallback) {
		String value = text(node, key, path, false);
		if (value == null) {
			return fallback;
		}
		try {
			return Duration.parse(value);
		} catch (DateTimeException e) {
			throw error(path + "." + key, "an ISO-8601 duration is required");
		}
	}

	private static <E extends Enum<E>> E enumeration(JsonNode node, String key, String path, Class<E> type,
			E fallback) {
		String value = text(node, key, path, false);
		if (value == null) {
			return fallback;
		}
		try {
			return Enum.valueOf(type, value);
		} catch (IllegalArgumentException e) {
			throw error(path + "." + key,
					"one of " + java.util.Arrays.toString(type.getEnumConstants()) + " is required");
		}
	}

	private static void mapping(JsonNode node, String path) {
		if (node == null || !node.isObject()) {
			throw error(path, "a mapping is required");
		}
	}

	private static void keys(JsonNode node, Set<String> allowed, String path) {
		for (String key : node.propertyNames()) {
			if (!allowed.contains(key)) {
				throw error((path.isEmpty() ? "" : path + ".") + key, "unknown key");
			}
		}
	}

	private static CommandException error(String path, String message) {
		return new CommandException("Row purge policy " + path + ": " + message);
	}
}
