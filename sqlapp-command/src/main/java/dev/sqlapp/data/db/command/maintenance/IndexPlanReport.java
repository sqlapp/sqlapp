package dev.sqlapp.data.db.command.maintenance;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import dev.sqlapp.data.db.command.exceptions.CommandException;
import dev.sqlapp.data.db.maintenance.DatabaseIdentity;
import dev.sqlapp.data.db.maintenance.TableIdentity;
import dev.sqlapp.data.db.maintenance.index.IndexApprovedPlan;
import dev.sqlapp.data.db.maintenance.index.IndexEnvironment;
import dev.sqlapp.data.db.maintenance.index.IndexItemResult;
import dev.sqlapp.data.db.maintenance.index.IndexMeasurement;
import dev.sqlapp.data.db.maintenance.index.IndexPlanIssue;
import dev.sqlapp.data.db.maintenance.index.IndexPlanItem;
import dev.sqlapp.data.db.maintenance.index.IndexPolicyResult;
import tools.jackson.databind.JsonNode;

/**
 * The {@code indexes} section of a maintenance plan, as JSON and as text, and
 * the reading of an approved one. The section is measured before any other kind
 * of the apply runs, and says so; the apply measures again.
 *
 * <pre>
 * { "formatVersion": 1, "database": {...}, "measuredBeforeOtherKinds": true,
 *   "policies": [ { "id": ..., "status": "CHANGES", "issues": [...],
 *     "items": [ { "key": "dbo.orders.ix#1", "action": "REBUILD", "online": true,
 *       "resumable": true, "fragmentation": 42.1, "pageCount": 5000, ... } ] } ] }
 * </pre>
 */
public final class IndexPlanReport {

	/** Version of the section. */
	public static final int FORMAT_VERSION = 1;

	private IndexPlanReport() {
	}

	public static Map<String, Object> toMap(List<IndexPolicyResult> results, DatabaseIdentity database,
			IndexEnvironment environment) {
		Map<String, Object> map = new LinkedHashMap<>();
		map.put("formatVersion", FORMAT_VERSION);
		map.put("database", database(database));
		if (environment != null) {
			Map<String, Object> env = new LinkedHashMap<>();
			env.put("product", environment.product());
			env.put("majorVersion", environment.majorVersion());
			env.put("online", environment.online());
			env.put("resumable", environment.resumable());
			map.put("environment", env);
		}
		map.put("measuredBeforeOtherKinds", true);
		List<Map<String, Object>> policies = new ArrayList<>();
		for (IndexPolicyResult result : results) {
			Map<String, Object> policy = new LinkedHashMap<>();
			policy.put("id", result.policy().id());
			policy.put("strategy", result.policy().strategy().name());
			policy.put("status", result.status().name());
			policy.put("tables", result.tables().stream().map(t -> t.schemaName() + "." + t.tableName()).toList());
			policy.put("issues", issues(result.issues()));
			policy.put("items", result.items().stream().map(IndexPlanReport::item).toList());
			policies.add(policy);
		}
		map.put("policies", policies);
		return map;
	}

	static Map<String, Object> database(DatabaseIdentity identity) {
		Map<String, Object> map = new LinkedHashMap<>();
		map.put("systemIdentifier", identity.systemIdentifier());
		map.put("databaseId", identity.databaseId());
		map.put("databaseName", identity.databaseName());
		return map;
	}

	private static List<Map<String, Object>> issues(List<IndexPlanIssue> issues) {
		List<Map<String, Object>> list = new ArrayList<>();
		for (IndexPlanIssue issue : issues) {
			Map<String, Object> m = new LinkedHashMap<>();
			m.put("severity", issue.severity().name());
			m.put("code", issue.code().name());
			m.put("message", issue.message());
			list.add(m);
		}
		return list;
	}

	static Map<String, Object> item(IndexPlanItem item) {
		IndexMeasurement m = item.measurement();
		Map<String, Object> map = new LinkedHashMap<>();
		map.put("key", m.key());
		map.put("schema", m.schemaName());
		map.put("table", m.tableName());
		map.put("index", m.indexName());
		map.put("kind", m.kind().name());
		map.put("partition", m.partitionNumber());
		map.put("partitionCount", m.partitionCount());
		map.put("action", item.action().name());
		map.put("online", item.online());
		map.put("resumable", item.resumable());
		map.put("fallback", item.fallback() == null ? null : item.fallback().name());
		map.put("fragmentation", m.measured() ? m.fragmentation() : null);
		map.put("pageCount", m.measured() ? m.pageCount() : null);
		map.put("pageDensity", m.pageDensity());
		map.put("rule", item.rule());
		map.put("reasons", item.reasons());
		if (m.paused() != null) {
			Map<String, Object> paused = new LinkedHashMap<>();
			paused.put("startTime", m.paused().startTime().toString());
			paused.put("percentComplete", m.paused().percentComplete());
			map.put("pausedRebuild", paused);
		}
		return map;
	}

	static Map<String, Object> result(IndexItemResult result) {
		Map<String, Object> map = new LinkedHashMap<>();
		map.put("policyId", result.policyId());
		TableIdentity table = result.table();
		map.put("table", table == null ? null : table.schemaName() + "." + table.tableName());
		map.put("tableId", table == null ? null : table.id());
		if (result.item() != null) {
			map.putAll(item(result.item()));
			map.put("indexId", result.item().measurement().indexId());
		}
		map.put("status", result.status().name());
		map.put("executedSql", result.executedSql());
		map.put("elapsedMillis", result.elapsedMillis());
		map.put("sqlState", result.sqlState());
		map.put("message", result.message());
		return map;
	}

	/** @return the plan as text for the console */
	public static String toText(List<IndexPolicyResult> results) {
		StringBuilder builder = new StringBuilder();
		for (IndexPolicyResult result : results) {
			builder.append('[').append(result.status()).append("] ").append(result.policy().id()).append(" (")
					.append(result.tables().size()).append(" tables)\n");
			for (IndexPlanIssue issue : result.issues()) {
				builder.append("  ").append(issue.severity()).append(' ').append(issue.code()).append(": ")
						.append(issue.message()).append('\n');
			}
			for (IndexPlanItem item : result.items()) {
				if (item.action() == IndexPlanItem.Action.NONE) {
					continue;
				}
				builder.append("  ").append(item.action());
				if (item.action() == IndexPlanItem.Action.REBUILD) {
					builder.append(item.online() ? " online" : " offline").append(item.resumable() ? " resumable" : "");
				}
				builder.append(' ').append(item.measurement().key());
				if (item.rule() != null) {
					builder.append(": ").append(item.rule());
				}
				if (!item.reasons().isEmpty()) {
					builder.append(" (").append(String.join("; ", item.reasons())).append(')');
				}
				builder.append('\n');
			}
		}
		return builder.toString();
	}

	/**
	 * Reads an approved {@code indexes} section: an allow-list of the operations
	 * of each policy.
	 */
	static IndexApprovedPlan readApproved(JsonNode section) {
		if (section == null || !section.isObject() || section.path("formatVersion").asInt(-1) != FORMAT_VERSION) {
			throw new CommandException("The indexes section of the approved plan is not of format version "
					+ FORMAT_VERSION + "; make the plan again");
		}
		JsonNode database = section.path("database");
		DatabaseIdentity identity = new DatabaseIdentity(text(database, "systemIdentifier"),
				text(database, "databaseId"), text(database, "databaseName"));
		Map<String, Map<String, IndexPlanItem.Action>> operations = new LinkedHashMap<>();
		for (JsonNode policy : section.path("policies")) {
			Map<String, IndexPlanItem.Action> items = new LinkedHashMap<>();
			for (JsonNode item : policy.path("items")) {
				try {
					items.put(text(item, "key"), IndexPlanItem.Action.valueOf(text(item, "action")));
				} catch (IllegalArgumentException | NullPointerException e) {
					throw new CommandException("The approved index plan of " + text(policy, "id")
							+ " cannot be read: " + item, e);
				}
			}
			operations.put(text(policy, "id"), items);
		}
		return new IndexApprovedPlan(identity, operations);
	}

	private static String text(JsonNode node, String name) {
		JsonNode value = node.get(name);
		return value == null || value.isNull() ? null : value.asString();
	}
}
