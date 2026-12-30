package dev.sqlapp.data.db.command.maintenance;

import java.time.Duration;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import dev.sqlapp.data.db.command.exceptions.CommandException;
import dev.sqlapp.data.db.maintenance.index.IndexPolicy;
import tools.jackson.databind.JsonNode;

/**
 * Reads the {@code indexes} section of a maintenance policy file.
 *
 * <pre>
 * indexes:
 *   - id: sales
 *     tables: [dbo.orders, dbo.order_lines]   # default: every user table
 *     excludeTables: [dbo.staging_*]
 *     minPageCount: 1000
 *     reorganizeFrom: 10
 *     rebuildFrom: 30
 *     scanMode: LIMITED
 *     rebuild:
 *       online: REQUIRED
 *       offlineFallback: REORGANIZE
 *       resumable: PREFERRED
 *       maxDop: 4
 *       sortInTempdb: false
 *       waitAtLowPriority: { maxDuration: PT5M, abortAfterWait: SELF }
 *     statementTimeout: PT2H
 * </pre>
 *
 * Unknown keys are errors; every error names its place, such as
 * {@code indexes[0].rebuildFrom}.
 */
public final class IndexPolicyFile {

	private static final Set<String> POLICY_KEYS = Set.of("id", "enabled", "tables", "excludeTables", "minPageCount",
			"reorganizeFrom", "rebuildFrom", "scanMode", "rebuild", "statementTimeout", "strategy");
	private static final Set<String> REBUILD_KEYS = Set.of("online", "offlineFallback", "resumable", "maxDop",
			"sortInTempdb", "waitAtLowPriority");
	private static final Set<String> LOW_PRIORITY_KEYS = Set.of("maxDuration", "abortAfterWait");

	private IndexPolicyFile() {
	}

	private record ParsedPolicy(IndexPolicy policy, boolean enabled) {
	}

	/**
	 * Reads the policies of an {@code indexes} section in file order. Each error
	 * is added to {@code errors}; a policy with an error is left out.
	 */
	static MaintenancePolicyFile.Section<IndexPolicy> read(JsonNode list, String path, List<String> errors) {
		if (list == null || !list.isArray() || list.isEmpty()) {
			errors.add(path + ": a non-empty list is required");
			return MaintenancePolicyFile.Section.empty();
		}
		List<IndexPolicy> enabled = new ArrayList<>();
		List<String> allIds = new ArrayList<>();
		List<String> disabledIds = new ArrayList<>();
		Set<String> ids = new HashSet<>();
		for (int i = 0; i < list.size(); i++) {
			String itemPath = path + "[" + i + "]";
			try {
				ParsedPolicy parsed = policy(list.get(i), itemPath);
				if (!ids.add(parsed.policy().id())) {
					throw new CommandException(itemPath + ".id: duplicate policy id: " + parsed.policy().id());
				}
				allIds.add(parsed.policy().id());
				if (parsed.enabled()) {
					enabled.add(parsed.policy());
				} else {
					disabledIds.add(parsed.policy().id());
				}
			} catch (CommandException e) {
				errors.add(e.getMessage());
			}
		}
		return new MaintenancePolicyFile.Section<>(List.copyOf(enabled), List.copyOf(allIds), List.copyOf(disabledIds));
	}

	private static ParsedPolicy policy(JsonNode node, String path) {
		mapping(node, path);
		keys(node, POLICY_KEYS, path);
		boolean enabled = bool(node, "enabled", path, true);
		String id = text(node, "id", path, true);
		List<String> tables = names(node, "tables", path);
		List<String> excludeTables = names(node, "excludeTables", path);
		long minPageCount = integer(node, "minPageCount", path, 0, Integer.MAX_VALUE,
				IndexPolicy.DEFAULT_MIN_PAGE_COUNT);
		double reorganizeFrom = percent(node, "reorganizeFrom", path, IndexPolicy.DEFAULT_REORGANIZE_FROM);
		double rebuildFrom = percent(node, "rebuildFrom", path, IndexPolicy.DEFAULT_REBUILD_FROM);
		if (reorganizeFrom > rebuildFrom) {
			throw new CommandException(path + ".reorganizeFrom: must not be greater than rebuildFrom");
		}
		IndexPolicy.Strategy strategy = constant(node, "strategy", path, IndexPolicy.Strategy.class);
		if (strategy == IndexPolicy.Strategy.REBUILD) {
			for (String setting : List.of("minPageCount", "reorganizeFrom", "rebuildFrom", "scanMode")) {
				if (node.has(setting)) {
					throw new CommandException(path + "." + setting + ": cannot be used with strategy REBUILD");
				}
			}
		}
		IndexPolicy.ScanMode scanMode = constant(node, "scanMode", path, IndexPolicy.ScanMode.class);
		IndexPolicy.Rebuild rebuild = rebuild(node.get("rebuild"), path + ".rebuild");
		Duration statementTimeout = duration(node, "statementTimeout", path);
		try {
			return new ParsedPolicy(new IndexPolicy(id, tables, excludeTables, minPageCount, reorganizeFrom,
					rebuildFrom, scanMode, rebuild, statementTimeout, strategy), enabled);
		} catch (IllegalArgumentException e) {
			throw new CommandException(path + "." + e.getMessage(), e);
		}
	}

	private static IndexPolicy.Rebuild rebuild(JsonNode node, String path) {
		if (node == null) {
			return IndexPolicy.Rebuild.DEFAULT;
		}
		mapping(node, path);
		keys(node, REBUILD_KEYS, path);
		Integer maxDop = node.has("maxDop") ? (int) integer(node, "maxDop", path, 0, 64, 0) : null;
		JsonNode sort = node.get("sortInTempdb");
		if (sort != null && !sort.isBoolean()) {
			throw new CommandException(path + ".sortInTempdb: a boolean is required");
		}
		IndexPolicy.LowPriority low = null;
		JsonNode lowNode = node.get("waitAtLowPriority");
		if (lowNode != null) {
			String lowPath = path + ".waitAtLowPriority";
			mapping(lowNode, lowPath);
			keys(lowNode, LOW_PRIORITY_KEYS, lowPath);
			Duration maxDuration = duration(lowNode, "maxDuration", lowPath);
			if (maxDuration == null) {
				throw new CommandException(lowPath + ".maxDuration: is required");
			}
			try {
				low = new IndexPolicy.LowPriority(maxDuration,
						constant(lowNode, "abortAfterWait", lowPath, IndexPolicy.AbortAfterWait.class));
			} catch (IllegalArgumentException e) {
				throw new CommandException(path + "." + e.getMessage(), e);
			}
		}
		return new IndexPolicy.Rebuild(constant(node, "online", path, IndexPolicy.Online.class),
				constant(node, "offlineFallback", path, IndexPolicy.OfflineFallback.class),
				constant(node, "resumable", path, IndexPolicy.Resumable.class), maxDop,
				sort != null && sort.asBoolean(), low);
	}

	private static void mapping(JsonNode node, String path) {
		if (node == null || !node.isObject()) {
			throw new CommandException(path + ": a mapping is required");
		}
	}

	private static void keys(JsonNode node, Set<String> allowed, String path) {
		for (String key : node.propertyNames()) {
			if (!allowed.contains(key)) {
				throw new CommandException(path + "." + key + ": unknown key; use one of " + new java.util.TreeSet<>(allowed));
			}
		}
	}

	private static boolean bool(JsonNode node, String key, String path, boolean fallback) {
		JsonNode value = node.get(key);
		if (value == null || value.isNull()) {
			return fallback;
		}
		if (!value.isBoolean()) {
			throw new CommandException(path + "." + key + ": a boolean is required");
		}
		return value.asBoolean();
	}

	private static String text(JsonNode node, String key, String path, boolean required) {
		JsonNode value = node.get(key);
		if (value == null && !required) {
			return null;
		}
		if (value == null || !value.isString() || value.asString().isBlank()) {
			throw new CommandException(path + "." + key + ": non-blank text is required");
		}
		return value.asString();
	}

	private static List<String> names(JsonNode node, String key, String path) {
		JsonNode value = node.get(key);
		if (value == null) {
			return List.of();
		}
		if (!value.isArray() || value.isEmpty()) {
			throw new CommandException(path + "." + key + ": a non-empty list of table names is required");
		}
		List<String> names = new ArrayList<>();
		for (int i = 0; i < value.size(); i++) {
			JsonNode name = value.get(i);
			String text = name != null && name.isString() ? name.asString().trim() : "";
			if (text.isEmpty() || text.split("\\.", -1).length > 2
					|| java.util.Arrays.stream(text.split("\\.", -1)).anyMatch(String::isBlank)) {
				throw new CommandException(path + "." + key + "[" + i + "]: table or schema.table is required");
			}
			names.add(text);
		}
		return List.copyOf(names);
	}

	private static long integer(JsonNode node, String key, String path, long min, long max, long fallback) {
		JsonNode value = node.get(key);
		if (value == null) {
			return fallback;
		}
		if (!value.isIntegralNumber() || !value.canConvertToLong() || value.asLong() < min || value.asLong() > max) {
			throw new CommandException(path + "." + key + ": an integer between " + min + " and " + max + " is required");
		}
		return value.asLong();
	}

	private static double percent(JsonNode node, String key, String path, double fallback) {
		JsonNode value = node.get(key);
		if (value == null) {
			return fallback;
		}
		if (!value.isNumber() || value.asDouble() < 0 || value.asDouble() > 100) {
			throw new CommandException(path + "." + key + ": a percentage from 0 to 100 is required");
		}
		return value.asDouble();
	}

	private static <E extends Enum<E>> E constant(JsonNode node, String key, String path, Class<E> type) {
		String value = text(node, key, path, false);
		if (value == null) {
			return null;
		}
		try {
			return Enum.valueOf(type, value.toUpperCase(Locale.ROOT));
		} catch (IllegalArgumentException e) {
			throw new CommandException(path + "." + key + ": use one of " + java.util.Arrays.toString(type.getEnumConstants()), e);
		}
	}

	private static Duration duration(JsonNode node, String key, String path) {
		String value = text(node, key, path, false);
		if (value == null) {
			return null;
		}
		try {
			return Duration.parse(value);
		} catch (DateTimeParseException e) {
			throw new CommandException(path + "." + key + ": an ISO-8601 duration such as PT2H is required", e);
		}
	}
}
