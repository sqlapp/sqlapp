package dev.sqlapp.data.db.command.maintenance;

import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.Period;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import dev.sqlapp.data.db.maintenance.partition.DefaultRowMovePolicy;
import dev.sqlapp.data.db.maintenance.partition.PartitionInterval;
import dev.sqlapp.data.db.maintenance.partition.PartitionExpiry;
import dev.sqlapp.data.db.maintenance.partition.PartitionPolicy;
import dev.sqlapp.data.db.maintenance.partition.SubpartitionPolicy;

import tools.jackson.databind.JsonNode;

/**
 * Reads the {@code partitions} section of a maintenance policy file; see
 * {@code dev.sqlapp.data.db.command.maintenance.MaintenancePolicyFile}.
 *
 * <pre>
 * partitions:
 *   - id: events-monthly
 *     table: public.events
 *     interval: MONTH
 *     timeZone: Asia/Tokyo
 *     ahead: 3
 *     retention:
 *       months: 12
 *     expiry:
 *       action: DETACH
 *       mode: NORMAL
 *       maxPerRun: 1
 *       finalizePending: false
 *     defaultPartition:
 *       moveRows: true
 *       maxRows: 100000
 * </pre>
 *
 * {@code expiry} needs {@code retention}; without it expired partitions are
 * only reported. {@code mode} is {@code NORMAL} or {@code CONCURRENTLY}
 * (PostgreSQL 14 or later, not with a default partition). With
 * {@code finalizePending: true} a concurrent detach that sqlapp started and
 * that was interrupted is finished first, when the apply allows
 * {@code FINALIZE} and its start record matches. {@code defaultPartition} moves
 * the rows of a new partition out of the default partition, at most
 * {@code maxRows} (required) for one partition, when the apply allows it.
 * {@code interval} is {@code HOUR}, {@code DAY}, {@code MONTH} or {@code YEAR};
 * a {@code YEAR} may start in another month with {@code yearStartMonth} (1 to
 * 12). {@code retention} is in {@code hours}, {@code days}, {@code months} or
 * {@code years}, the unit of the interval. {@code maxPartitions} stops a table
 * that keeps more periods.
 *
 * Unknown keys, values of the wrong type and missing values are errors; every
 * error is reported with its place, such as {@code partitions[1].retention}.
 * Nothing is guessed.
 */
public final class PartitionPolicyFile {

	private static final Set<String> POLICY_KEYS = Set.of("id", "enabled", "table", "partitionBy", "start",
			"subpartitionBy", "interval", "yearStartMonth", "timeZone", "ahead", "retention", "maxPartitions",
			"nameTemplate", "fileGroup", "expiry", "defaultPartition");
	private static final Set<String> SUBPARTITION_BY_KEYS = Set.of("type", "column", "count");
	private static final Set<String> DEFAULT_PARTITION_KEYS = Set.of("moveRows", "maxRows");
	private static final Set<String> EXPIRY_KEYS = Set.of("action", "mode", "maxPerRun", "finalizePending", "archive",
			"drop", "targetTable");

	private static final Set<String> ARCHIVE_KEYS = Set.of("schema", "maxPerRun");

	private static final Set<String> DROP_KEYS = Set.of("after", "maxPerRun");
	private static final Set<String> RETENTION_KEYS = Set.of("hours", "days", "months", "years");

	/** Keys of the time after a detach before the drop. */
	private static final Set<String> AFTER_KEYS = Set.of("days", "months");

	private PartitionPolicyFile() {
	}

	private record ParsedPolicy(PartitionPolicy policy, boolean enabled) {
	}

	/**
	 * Reads the {@code partitions} section of a maintenance policy file.
	 *
	 * @param list   the section
	 * @param path   place of the section in the file, such as {@code partitions}
	 * @param errors errors found, with their places; added to
	 * @return the policies, in the order of the section
	 */
	static MaintenancePolicyFile.Section<PartitionPolicy> read(JsonNode list, String path, List<String> errors) {
		List<PartitionPolicy> enabled = new ArrayList<>();
		List<String> allIds = new ArrayList<>();
		List<String> disabledIds = new ArrayList<>();
		if (list == null || !list.isArray() || list.isEmpty()) {
			errors.add(path + ": a list with at least one policy is required");
			return MaintenancePolicyFile.Section.empty();
		}
		for (int i = 0; i < list.size(); i++) {
			ParsedPolicy parsed = policy(list.get(i), path + "[" + i + "]", errors);
			if (parsed != null) {
				allIds.add(parsed.policy().id());
				if (parsed.enabled()) {
					enabled.add(parsed.policy());
				} else {
					disabledIds.add(parsed.policy().id());
				}
			}
		}
		return new MaintenancePolicyFile.Section<>(List.copyOf(enabled), List.copyOf(allIds), List.copyOf(disabledIds));
	}

	private static ParsedPolicy policy(JsonNode node, String path, List<String> errors) {
		if (node == null || !node.isObject()) {
			errors.add(path + ": a policy must be a mapping");
			return null;
		}
		int before = errors.size();
		unknownKeys(node, POLICY_KEYS, path, errors);
		boolean enabled = true;
		JsonNode enabledNode = node.get("enabled");
		if (enabledNode != null && !enabledNode.isNull()) {
			if (!enabledNode.isBoolean()) {
				errors.add(path + ".enabled: a boolean is required: " + enabledNode);
			} else {
				enabled = enabledNode.asBoolean();
			}
		}
		String id = text(node, "id", path, true, errors);
		String table = text(node, "table", path, true, errors);
		String schemaName = null;
		String tableName = table;
		if (table != null) {
			String[] parts = table.split("\\.", -1);
			if (parts.length > 2 || java.util.Arrays.stream(parts).anyMatch(String::isBlank)) {
				errors.add(path + ".table: use 'table' or 'schema.table': " + table);
			} else if (parts.length == 2) {
				schemaName = parts[0];
				tableName = parts[1];
			}
		}
		PartitionInterval interval = null;
		String intervalText = text(node, "interval", path, true, errors);
		if (intervalText != null) {
			try {
				interval = new PartitionInterval(PartitionInterval.Unit.valueOf(intervalText.toUpperCase(Locale.ROOT)));
			} catch (IllegalArgumentException e) {
				errors.add(path + ".interval: HOUR, DAY, MONTH or YEAR is supported: " + intervalText);
			}
		}
		JsonNode startMonth = node.get("yearStartMonth");
		if (startMonth != null && !startMonth.isNull()) {
			if (!startMonth.isIntegralNumber() || !startMonth.canConvertToInt() || startMonth.asInt() < 1
					|| startMonth.asInt() > 12) {
				errors.add(path + ".yearStartMonth: a month of 1 to 12 is required: " + startMonth);
			} else if (interval != null && interval.unit() != PartitionInterval.Unit.YEAR) {
				errors.add(path + ".yearStartMonth: only a YEAR policy has a first month, not " + interval);
			} else if (interval != null) {
				interval = PartitionInterval.year(startMonth.asInt());
			}
		}
		ZoneId timeZone = null;
		String zoneText = text(node, "timeZone", path, true, errors);
		if (zoneText != null) {
			try {
				timeZone = ZoneId.of(zoneText);
			} catch (DateTimeException e) {
				errors.add(path + ".timeZone: unknown time zone: " + zoneText);
			}
		}
		Integer ahead = null;
		JsonNode aheadNode = node.get("ahead");
		if (aheadNode != null && !aheadNode.isNull()) {
			if (!aheadNode.isIntegralNumber() || !aheadNode.canConvertToInt() || aheadNode.asInt() < 0) {
				errors.add(path + ".ahead: a number of 0 or more is required: " + aheadNode);
			} else {
				ahead = aheadNode.asInt();
			}
		}
		Integer retention = retention(node.get("retention"), path + ".retention", interval, errors);
		Integer maxPartitions = null;
		JsonNode maxNode = node.get("maxPartitions");
		if (maxNode != null && !maxNode.isNull()) {
			if (!maxNode.isIntegralNumber() || !maxNode.canConvertToInt() || maxNode.asInt() < 1) {
				errors.add(path + ".maxPartitions: a number of 1 or more is required: " + maxNode);
			} else {
				maxPartitions = maxNode.asInt();
			}
		}
		String nameTemplate = text(node, "nameTemplate", path, false, errors);
		String fileGroup = text(node, "fileGroup", path, false, errors);
		String partitionBy = text(node, "partitionBy", path, false, errors);
		LocalDateTime start = parseStart(node.get("start"), path + ".start", errors);
		SubpartitionPolicy subpartitionBy = subpartitionBy(node.get("subpartitionBy"), path + ".subpartitionBy", errors);
		if (start != null && partitionBy == null) {
			errors.add(path + ".start: requires partitionBy");
		}
		if (subpartitionBy != null && partitionBy == null) {
			errors.add(path + ".subpartitionBy: requires partitionBy");
		}
		PartitionExpiry expiry = expiry(node.get("expiry"), path + ".expiry", errors);
		if (expiry != null && retention == null && node.get("retention") == null) {
			errors.add(path + ".expiry: an expiry operation needs a retention");
		}
		DefaultRowMovePolicy defaultPartition = defaultPartition(node.get("defaultPartition"),
				path + ".defaultPartition", errors);
		if (errors.size() > before || interval == null || timeZone == null) {
			return null;
		}
		try {
			return new ParsedPolicy(new PartitionPolicy(id, schemaName, tableName, interval, timeZone, ahead,
					retention, nameTemplate, expiry, defaultPartition, maxPartitions, fileGroup, partitionBy, start,
					subpartitionBy), enabled);
		} catch (IllegalArgumentException e) {
			errors.add(path + ": " + e.getMessage());
			return null;
		}
	}

	private static LocalDateTime parseStart(JsonNode node, String path, List<String> errors) {
		if (node == null || node.isNull()) {
			return null;
		}
		if (!node.isString()) {
			errors.add(path + ": an ISO date or date-time string (such as 2026-01-01) is required: " + node);
			return null;
		}
		String raw = node.asString().trim();
		if (raw.isEmpty()) {
			errors.add(path + ": an ISO date or date-time string is required");
			return null;
		}
		try {
			return raw.contains("T") || raw.contains(" ") ? LocalDateTime.parse(raw.replace(' ', 'T'))
					: LocalDate.parse(raw).atStartOfDay();
		} catch (DateTimeException e) {
			errors.add(path + ": invalid ISO date or date-time: " + raw);
			return null;
		}
	}

	private static SubpartitionPolicy subpartitionBy(JsonNode node, String path, List<String> errors) {
		if (node == null || node.isNull()) {
			return null;
		}
		if (!node.isObject()) {
			errors.add(path + ": a mapping with 'type', 'column' and 'count' is required");
			return null;
		}
		int before = errors.size();
		unknownKeys(node, SUBPARTITION_BY_KEYS, path, errors);
		SubpartitionPolicy.Type type = enumValue(SubpartitionPolicy.Type.class,
				text(node, "type", path, true, errors), path + ".type", errors);
		String column = text(node, "column", path, true, errors);
		Integer count = null;
		JsonNode countNode = node.get("count");
		if (countNode == null || countNode.isNull()) {
			errors.add(path + ".count: required (2 or more)");
		} else if (!countNode.isIntegralNumber() || !countNode.canConvertToInt() || countNode.asInt() < 2) {
			errors.add(path + ".count: an integer of 2 or more is required: " + countNode);
		} else {
			count = countNode.asInt();
		}
		if (errors.size() > before || type == null || column == null || count == null) {
			return null;
		}
		return new SubpartitionPolicy(type, column, count);
	}

	private static PartitionExpiry expiry(JsonNode node, String path, List<String> errors) {
		if (node == null || node.isNull()) {
			return null;
		}
		if (!node.isObject()) {
			errors.add(path + ": a map with 'action' and 'mode' is required");
			return null;
		}
		int before = errors.size();
		unknownKeys(node, EXPIRY_KEYS, path, errors);
		PartitionExpiry.Action action = enumValue(PartitionExpiry.Action.class,
				text(node, "action", path, true, errors), path + ".action", errors);
		boolean modeRequired = action == null || action == PartitionExpiry.Action.DETACH;
		String modeText = text(node, "mode", path, modeRequired, errors);
		PartitionExpiry.Mode mode = modeText == null ? (modeRequired ? null : PartitionExpiry.Mode.NORMAL)
				: enumValue(PartitionExpiry.Mode.class, modeText, path + ".mode", errors);
		Integer maxPerRun = maxPerRun(node, path, errors);
		PartitionExpiry.Archive archive = archive(node.get("archive"), path + ".archive", errors);
		PartitionExpiry.Drop drop = drop(node.get("drop"), path + ".drop", errors);
		String targetTable = text(node, "targetTable", path, false, errors);
		boolean finalizePending = false;
		JsonNode finalize = node.get("finalizePending");
		if (finalize != null && !finalize.isNull()) {
			if (!finalize.isBoolean()) {
				errors.add(path + ".finalizePending: true or false is required: " + finalize);
			} else {
				finalizePending = finalize.asBoolean();
			}
		}
		if (action == PartitionExpiry.Action.FINALIZE) {
			errors.add(path + ".action: FINALIZE is allowed by the apply only; use finalizePending");
		} else if (action == PartitionExpiry.Action.ARCHIVE || action == PartitionExpiry.Action.DROP) {
			errors.add(path + ".action: " + action + " is allowed by the apply only; use expiry."
					+ action.name().toLowerCase(Locale.ROOT));
		}
		if (action == PartitionExpiry.Action.MOVE && targetTable == null) {
			errors.add(path + ".targetTable: required with MOVE");
		} else if (action != null && action != PartitionExpiry.Action.MOVE && targetTable != null) {
			errors.add(path + ".targetTable: only valid with MOVE");
		} else if (targetTable != null) {
			try {
				PartitionExpiry.splitTargetTable("default", targetTable);
			} catch (IllegalArgumentException e) {
				errors.add(path + ".targetTable: use 'table' or 'schema.table': " + targetTable);
			}
		}
		if (errors.size() > before) {
			return null;
		}
		try {
			return new PartitionExpiry(action, mode, maxPerRun, finalizePending, archive, drop, targetTable);
		} catch (IllegalArgumentException e) {
			errors.add(path + ": " + e.getMessage());
			return null;
		}
	}

	private static DefaultRowMovePolicy defaultPartition(JsonNode node, String path, List<String> errors) {
		if (node == null || node.isNull()) {
			return null;
		}
		if (!node.isObject()) {
			errors.add(path + ": a map with 'moveRows' and 'maxRows' is required");
			return null;
		}
		int before = errors.size();
		unknownKeys(node, DEFAULT_PARTITION_KEYS, path, errors);
		boolean moveRows = false;
		JsonNode move = node.get("moveRows");
		if (move == null || move.isNull()) {
			errors.add(path + ".moveRows: required");
		} else if (!move.isBoolean()) {
			errors.add(path + ".moveRows: true or false is required: " + move);
		} else {
			moveRows = move.asBoolean();
		}
		Long maxRows = null;
		JsonNode max = node.get("maxRows");
		if (max != null && !max.isNull()) {
			if (!max.isIntegralNumber() || !max.canConvertToLong() || max.asLong() < 1) {
				errors.add(path + ".maxRows: a number of 1 or more is required: " + max);
			} else {
				maxRows = max.asLong();
			}
		} else if (moveRows) {
			errors.add(path + ".maxRows: required with moveRows");
		}
		if (errors.size() > before) {
			return null;
		}
		try {
			return new DefaultRowMovePolicy(moveRows, maxRows);
		} catch (IllegalArgumentException e) {
			errors.add(path + ": " + e.getMessage());
			return null;
		}
	}

	private static Integer maxPerRun(JsonNode node, String path, List<String> errors) {
		JsonNode max = node.get("maxPerRun");
		if (max == null || max.isNull()) {
			return null;
		}
		if (!max.isIntegralNumber() || !max.canConvertToInt() || max.asInt() < 1) {
			errors.add(path + ".maxPerRun: a number of 1 or more is required: " + max);
			return null;
		}
		return max.asInt();
	}

	private static PartitionExpiry.Archive archive(JsonNode node, String path, List<String> errors) {
		if (node == null || node.isNull()) {
			return null;
		}
		if (!node.isObject()) {
			errors.add(path + ": a map with 'schema' is required");
			return null;
		}
		int before = errors.size();
		unknownKeys(node, ARCHIVE_KEYS, path, errors);
		String schema = text(node, "schema", path, true, errors);
		Integer maxPerRun = maxPerRun(node, path, errors);
		if (errors.size() > before) {
			return null;
		}
		return new PartitionExpiry.Archive(schema, maxPerRun);
	}

	private static PartitionExpiry.Drop drop(JsonNode node, String path, List<String> errors) {
		if (node == null || node.isNull()) {
			return null;
		}
		if (!node.isObject()) {
			errors.add(path + ": a map with 'after' is required");
			return null;
		}
		int before = errors.size();
		unknownKeys(node, DROP_KEYS, path, errors);
		Period after = null;
		JsonNode afterNode = node.get("after");
		if (afterNode == null || afterNode.isNull()) {
			errors.add(path + ".after: required");
		} else {
			after = period(afterNode, path + ".after", errors);
		}
		Integer maxPerRun = maxPerRun(node, path, errors);
		if (errors.size() > before || after == null) {
			return null;
		}
		return new PartitionExpiry.Drop(after, maxPerRun);
	}

	/** One of {@code days} or {@code months}, a positive number. */
	private static Period period(JsonNode node, String path, List<String> errors) {
		if (!node.isObject() || node.size() != 1) {
			errors.add(path + ": one of 'days' or 'months' is required");
			return null;
		}
		unknownKeys(node, AFTER_KEYS, path, errors);
		String key = node.propertyNames().iterator().next();
		JsonNode value = node.get(key);
		if (!AFTER_KEYS.contains(key)) {
			return null;
		}
		if (!value.isIntegralNumber() || !value.canConvertToInt() || value.asInt() <= 0) {
			errors.add(path + "." + key + ": a number of 1 or more is required: " + value);
			return null;
		}
		return "days".equals(key) ? Period.ofDays(value.asInt()) : Period.ofMonths(value.asInt());
	}

	private static <E extends Enum<E>> E enumValue(Class<E> type, String text, String path, List<String> errors) {
		if (text == null) {
			return null;
		}
		for (E value : type.getEnumConstants()) {
			if (value.name().equals(text)) {
				return value;
			}
		}
		errors.add(path + ": one of " + java.util.Arrays.toString(type.getEnumConstants()) + " is required: " + text);
		return null;
	}

	private static Integer retention(JsonNode node, String path, PartitionInterval interval, List<String> errors) {
		if (node == null || node.isNull()) {
			return null;
		}
		if (!node.isObject() || node.size() != 1) {
			errors.add(path + ": one of 'hours', 'days', 'months' or 'years' is required");
			return null;
		}
		unknownKeys(node, RETENTION_KEYS, path, errors);
		String key = node.propertyNames().iterator().next();
		JsonNode value = node.get(key);
		if (!value.isIntegralNumber() || !value.canConvertToInt() || value.asInt() <= 0) {
			errors.add(path + "." + key + ": a number of 1 or more is required: " + value);
			return null;
		}
		String expected = interval == null ? null : interval.retentionKey();
		if (expected != null && !expected.equals(key)) {
			errors.add(
					path + ": a " + interval.unit() + " policy keeps its partitions in " + expected + ", not " + key);
			return null;
		}
		return value.asInt();
	}

	private static String text(JsonNode node, String key, String path, boolean required, List<String> errors) {
		JsonNode value = node.get(key);
		if (value == null || value.isNull()) {
			if (required) {
				errors.add(path + "." + key + ": required");
			}
			return null;
		}
		if (!value.isString() || value.asString().isBlank()) {
			errors.add(path + "." + key + ": a text is required: " + value);
			return null;
		}
		return value.asString().trim();
	}

	private static void unknownKeys(JsonNode node, Set<String> keys, String path, List<String> errors) {
		for (Iterator<String> names = node.propertyNames().iterator(); names.hasNext();) {
			String name = names.next();
			if (!keys.contains(name)) {
				errors.add((path.isEmpty() ? "" : path + ".") + name + ": unknown key");
			}
		}
	}
}
