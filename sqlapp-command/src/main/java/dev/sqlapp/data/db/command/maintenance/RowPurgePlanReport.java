package dev.sqlapp.data.db.command.maintenance;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import dev.sqlapp.data.db.command.exceptions.CommandException;
import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.maintenance.DatabaseIdentity;
import dev.sqlapp.data.db.maintenance.purge.CountMode;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeAction;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeApprovedPlan;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeCutoff;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeFilter;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeMaintenance;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePlanIssue;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePolicy;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePolicyResult;
import tools.jackson.databind.JsonNode;

/**
 * The {@code rowPurge} section of a maintenance plan, as JSON and as text, and
 * the reading of an approved one.
 *
 * <pre>
 * { "formatVersion": 1, "baseTime": ..., "countMode": "BOUNDED", "database": {...},
 *   "policies": [ { "policy": {...}, "status": "CHANGES", "policyFingerprint": ...,
 *     "stateFingerprint": ..., "planId": ..., "target": {...},
 *     "cutoff": { "type": "TIMESTAMP", "value": "2026-09-01T00:00" },
 *     "estimate": {...}, "operation": {...}, "issues": [...] } ],
 *   "summary": {...} }
 * </pre>
 */
public final class RowPurgePlanReport {

	/** Version of the section. */
	public static final int FORMAT_VERSION = 1;

	private RowPurgePlanReport() {
	}

	/**
	 * @return the section
	 */
	public static Map<String, Object> toMap(List<RowPurgePolicyResult> results, DatabaseIdentity database,
			Instant baseTime, CountMode countMode) {
		Map<String, Object> map = new LinkedHashMap<>();
		map.put("formatVersion", FORMAT_VERSION);
		map.put("baseTime", baseTime.toString());
		map.put("countMode", countMode.name());
		Map<String, Object> identity = new LinkedHashMap<>();
		identity.put("systemIdentifier", database.systemIdentifier());
		identity.put("databaseId", database.databaseId());
		identity.put("databaseName", database.databaseName());
		map.put("database", identity);
		List<Map<String, Object>> policies = new ArrayList<>();
		for (RowPurgePolicyResult result : results) {
			policies.add(policyMap(result));
		}
		map.put("policies", policies);
		map.put("summary", summary(results));
		return map;
	}

	private static Map<String, Object> policyMap(RowPurgePolicyResult result) {
		Map<String, Object> map = new LinkedHashMap<>();
		map.put("policy", policy(result.policy()));
		map.put("status", result.status().name());
		map.put("policyFingerprint", result.policyFingerprint());
		map.put("stateFingerprint", result.stateFingerprint());
		map.put("planId", result.planId());
		if (result.target() != null) {
			Map<String, Object> target = new LinkedHashMap<>();
			target.put("catalog", result.target().catalogName());
			target.put("schema", result.target().schemaName());
			target.put("table", result.target().tableName());
			target.put("tableId", result.table() == null ? null : result.table().id());
			target.put("tableUid", result.table() == null ? null : result.table().uid());
			target.put("expiryColumn", result.target().expiryColumn());
			target.put("expiryType", result.target().expiryType() == null ? null : result.target().expiryType().name());
			target.put("batchStrategy", result.target().batchStrategy());
			target.put("rowIdentityColumns", result.target().rowIdentityColumns());
			map.put("target", target);
		}
		map.put("cutoff", cutoff(result.cutoff()));
		if (!result.executionSettings().isEmpty()) {
			map.put("executionSettings", new java.util.TreeMap<>(result.executionSettings()));
		}
		Map<String, Object> estimate = new LinkedHashMap<>();
		estimate.put("countMode", result.estimate().countMode().name());
		estimate.put("estimatedRows", result.estimate().estimatedRows());
		estimate.put("moreRowsExist", result.estimate().moreRowsExist());
		map.put("estimate", estimate);
		Map<String, Object> operation = new LinkedHashMap<>();
		operation.put("action", result.policy().action() == null ? null : result.policy().action().name());
		operation.put("sqlTemplate", result.sqlTemplate());
		operation.put("batchSize",
				result.target() != null ? result.target().batchSize() : result.policy().execution().batchSize());
		operation.put("maxRowsPerRun", result.policy().execution().maxRowsPerRun());
		operation.put("ready", result.status() == RowPurgePolicyResult.Status.CHANGES);
		map.put("operation", operation);
		List<Map<String, Object>> issues = new ArrayList<>();
		for (RowPurgePlanIssue issue : result.issues()) {
			Map<String, Object> m = new LinkedHashMap<>();
			m.put("severity", issue.severity().name());
			m.put("code", issue.code().name());
			m.put("message", issue.message());
			issues.add(m);
		}
		map.put("issues", issues);
		return map;
	}

	/** The policy with its defaults resolved. */
	static Map<String, Object> policy(RowPurgePolicy policy) {
		Map<String, Object> map = new LinkedHashMap<>();
		map.put("id", policy.id());
		map.put("catalog", policy.catalogName());
		map.put("schema", policy.schemaName());
		map.put("table", policy.tableName());
		map.put("column", policy.column());
		map.put("timeZone", policy.timeZone().getId());
		map.put("retention", Map.of(policy.retention().unit().name(), policy.retention().amount()));
		map.put("boundaryAlignment", policy.boundaryAlignment().name());
		List<Map<String, Object>> filters = new ArrayList<>();
		for (RowPurgeFilter filter : policy.filters()) {
			Map<String, Object> m = new LinkedHashMap<>();
			m.put("column", filter.column());
			m.put("operator", filter.operator().name());
			m.put("values", filter.values().stream().map(String::valueOf).toList());
			filters.add(m);
		}
		map.put("filters", filters);
		map.put("action", policy.action() == null ? null : policy.action().name());
		RowPurgePolicy.Execution execution = policy.execution();
		map.put("batchSize", execution.batchSize() == null ? "AUTO" : execution.batchSize());
		map.put("maxRowsPerRun", execution.maxRowsPerRun());
		map.put("maxDurationPerTable", execution.maxDurationPerTable().toString());
		map.put("pauseBetweenBatches", execution.pauseBetweenBatches().toString());
		map.put("requireIndex", execution.requireIndex());
		map.put("foreignKeyPolicy", execution.foreignKeyPolicy().name());
		map.put("skipLocked", execution.skipLocked());
		map.put("maxRetriesPerBatch", execution.maxRetriesPerBatch());
		return map;
	}

	/** @return the typed cutoff, or {@code null} */
	public static Map<String, Object> cutoff(RowPurgeCutoff cutoff) {
		if (cutoff == null) {
			return null;
		}
		Map<String, Object> map = new LinkedHashMap<>();
		map.put("type", cutoff.dataType().name());
		map.put("value", cutoff.value().toString());
		return map;
	}

	private static Map<String, Integer> summary(List<RowPurgePolicyResult> results) {
		Map<RowPurgePolicyResult.Status, Integer> counts = new EnumMap<>(RowPurgePolicyResult.Status.class);
		for (RowPurgePolicyResult.Status status : RowPurgePolicyResult.Status.values()) {
			counts.put(status, 0);
		}
		results.forEach(r -> counts.merge(r.status(), 1, Integer::sum));
		Map<String, Integer> map = new LinkedHashMap<>();
		counts.forEach((k, v) -> map.put(k.name(), v));
		return map;
	}

	/**
	 * @return the plan as text for the console
	 */
	public static String toText(List<RowPurgePolicyResult> results) {
		StringBuilder builder = new StringBuilder();
		for (RowPurgePolicyResult result : results) {
			builder.append('[').append(result.status()).append("] ").append(result.policy().id());
			if (result.target() != null) {
				builder.append(" (").append(result.target().schemaName()).append('.').append(result.target().tableName())
						.append(')');
			}
			builder.append('\n');
			if (result.cutoff() != null) {
				builder.append("  ").append(result.target().expiryColumn()).append(" < ")
						.append(result.cutoff().value()).append('\n');
			}
			if (result.estimate().estimatedRows() != null) {
				builder.append("  rows: ").append(result.estimate().estimatedRows())
						.append(Boolean.TRUE.equals(result.estimate().moreRowsExist())
								? " (more than maxRowsPerRun; the rest is left for later runs)"
								: "")
						.append('\n');
			}
			if (result.sqlTemplate() != null) {
				builder.append("  ").append(result.sqlTemplate()).append('\n');
			}
			for (RowPurgePlanIssue issue : result.issues()) {
				builder.append("  ").append(issue.severity()).append(' ').append(issue.code()).append(": ")
						.append(issue.message()).append('\n');
			}
		}
		return builder.toString();
	}

	/**
	 * Reads an approved {@code rowPurge} section.
	 *
	 * @param section the section of an approved maintenance plan
	 * @return the approved plan
	 * @throws CommandException when the section cannot be read
	 */
	static RowPurgeApprovedPlan readApproved(JsonNode section) {
		if (section == null || !section.isObject() || section.path("formatVersion").asInt(-1) != FORMAT_VERSION) {
			throw new CommandException("The rowPurge section of the approved plan is not of format version "
					+ FORMAT_VERSION + "; make the plan again");
		}
		JsonNode database = section.path("database");
		DatabaseIdentity identity = new DatabaseIdentity(text(database, "systemIdentifier"),
				text(database, "databaseId"), text(database, "databaseName"));
		Map<String, RowPurgeApprovedPlan.Entry> entries = new LinkedHashMap<>();
		for (JsonNode policy : section.path("policies")) {
			String id = text(policy.path("policy"), "id");
			JsonNode target = policy.path("target");
			String action = text(policy.path("operation"), "action");
			try {
				entries.put(id, new RowPurgeApprovedPlan.Entry(text(policy, "planId"),
						target.path("tableId").asLong(-1), text(target, "tableUid"), text(policy, "policyFingerprint"),
						text(policy, "stateFingerprint"), action == null ? null : RowPurgeAction.valueOf(action),
						parseCutoff(policy.path("cutoff"))));
			} catch (IllegalArgumentException | java.time.DateTimeException e) {
				throw new CommandException("The approved row purge plan of " + id + " cannot be read: "
						+ e.getMessage(), e);
			}
		}
		return new RowPurgeApprovedPlan(identity, entries);
	}

	/** @return the cutoff, or {@code null} when the node has none */
	static RowPurgeCutoff parseCutoff(JsonNode node) {
		if (node == null || !node.isObject()) {
			return null;
		}
		DataType type = DataType.valueOf(node.path("type").asString());
		String value = node.path("value").asString();
		return switch (type) {
		case DATE -> new RowPurgeCutoff(type, LocalDate.parse(value));
		case TIMESTAMP_WITH_TIMEZONE -> new RowPurgeCutoff(type, OffsetDateTime.parse(value));
		default -> new RowPurgeCutoff(type, LocalDateTime.parse(value));
		};
	}

	private static String text(JsonNode node, String name) {
		JsonNode value = node.get(name);
		return value == null || value.isNull() ? null : value.asString();
	}

	/** @return the canonical cutoff text, for messages */
	static String canonical(RowPurgeCutoff cutoff) {
		return RowPurgeMaintenance.canonical(cutoff);
	}
}
