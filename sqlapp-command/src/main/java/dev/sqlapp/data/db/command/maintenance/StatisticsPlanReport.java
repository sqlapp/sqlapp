package dev.sqlapp.data.db.command.maintenance;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import dev.sqlapp.data.db.command.exceptions.CommandException;
import dev.sqlapp.data.db.maintenance.DatabaseIdentity;
import dev.sqlapp.data.db.maintenance.TableIdentity;
import dev.sqlapp.data.db.maintenance.statistics.StatisticsApprovedPlan;
import dev.sqlapp.data.db.maintenance.statistics.StatisticsItemResult;
import dev.sqlapp.data.db.maintenance.statistics.StatisticsMeasurement;
import dev.sqlapp.data.db.maintenance.statistics.StatisticsPlanIssue;
import dev.sqlapp.data.db.maintenance.statistics.StatisticsPlanItem;
import dev.sqlapp.data.db.maintenance.statistics.StatisticsPolicyResult;
import tools.jackson.databind.JsonNode;

/**
 * The {@code statistics} section of a maintenance plan, as JSON and as text,
 * and the reading of an approved one. The section is measured before any other
 * kind of the apply runs, and says so; the apply measures again.
 *
 * <pre>
 * { "formatVersion": 1, "database": {...}, "measuredBeforeOtherKinds": true,
 *   "policies": [ { "id": ..., "status": "CHANGES", "sample": "DEFAULT", "issues": [...],
 *     "items": [ { "key": "dbo.orders.ix_date", "action": "UPDATE", "rows": 50000,
 *       "modifications": 9000, "rule": "...", ... } ] } ] }
 * </pre>
 */
public final class StatisticsPlanReport {

	/** Version of the section. */
	public static final int FORMAT_VERSION = 1;

	private StatisticsPlanReport() {
	}

	public static Map<String, Object> toMap(List<StatisticsPolicyResult> results, DatabaseIdentity database) {
		Map<String, Object> map = new LinkedHashMap<>();
		map.put("formatVersion", FORMAT_VERSION);
		map.put("database", IndexPlanReport.database(database));
		map.put("measuredBeforeOtherKinds", true);
		List<Map<String, Object>> policies = new ArrayList<>();
		for (StatisticsPolicyResult result : results) {
			Map<String, Object> policy = new LinkedHashMap<>();
			policy.put("id", result.policy().id());
			policy.put("status", result.status().name());
			policy.put("sample", result.policy().sample().toString());
			policy.put("tables", result.tables().stream().map(t -> t.schemaName() + "." + t.tableName()).toList());
			List<Map<String, Object>> issues = new ArrayList<>();
			for (StatisticsPlanIssue issue : result.issues()) {
				Map<String, Object> m = new LinkedHashMap<>();
				m.put("severity", issue.severity().name());
				m.put("code", issue.code().name());
				m.put("message", issue.message());
				issues.add(m);
			}
			policy.put("issues", issues);
			policy.put("items", result.items().stream().map(StatisticsPlanReport::item).toList());
			policies.add(policy);
		}
		map.put("policies", policies);
		return map;
	}

	static Map<String, Object> item(StatisticsPlanItem item) {
		StatisticsMeasurement m = item.measurement();
		Map<String, Object> map = new LinkedHashMap<>();
		map.put("key", m.key());
		map.put("schema", m.schemaName());
		map.put("table", m.tableName());
		map.put("statistics", m.name());
		map.put("action", item.action().name());
		map.put("rule", item.rule());
		map.put("tableRows", m.tableRows() < 0 ? null : m.tableRows());
		map.put("rows", m.rows());
		map.put("modifications", m.modifications() != null && m.modifications() < 0 ? null : m.modifications());
		map.put("lastUpdated", m.lastUpdated() == null ? null : m.lastUpdated().toString());
		map.put("autoUpdateDisabled", m.autoUpdateDisabled());
		return map;
	}

	static Map<String, Object> result(StatisticsItemResult result) {
		Map<String, Object> map = new LinkedHashMap<>();
		map.put("policyId", result.policyId());
		if (result.item() != null) {
			map.putAll(item(result.item()));
		}
		TableIdentity table = result.table();
		map.put("table", table == null ? null : table.schemaName() + "." + table.tableName());
		map.put("tableId", table == null ? null : table.id());
		map.put("status", result.status().name());
		map.put("executedSql", result.executedSql());
		map.put("elapsedMillis", result.elapsedMillis());
		map.put("sqlState", result.sqlState());
		map.put("message", result.message());
		return map;
	}

	/** @return the plan as text for the console */
	public static String toText(List<StatisticsPolicyResult> results) {
		StringBuilder builder = new StringBuilder();
		for (StatisticsPolicyResult result : results) {
			builder.append('[').append(result.status()).append("] ").append(result.policy().id()).append(" (")
					.append(result.tables().size()).append(" tables)\n");
			for (StatisticsPlanIssue issue : result.issues()) {
				builder.append("  ").append(issue.severity()).append(' ').append(issue.code()).append(": ")
						.append(issue.message()).append('\n');
			}
			for (StatisticsPlanItem item : result.items()) {
				if (item.action() == StatisticsPlanItem.Action.UPDATE
						|| item.action() == StatisticsPlanItem.Action.EXCLUDED) {
					builder.append("  ").append(item.action()).append(' ').append(item.measurement().key())
							.append(": ").append(item.rule()).append('\n');
				}
			}
		}
		return builder.toString();
	}

	/**
	 * Reads an approved {@code statistics} section: an allow-list of the updates of
	 * each policy.
	 */
	static StatisticsApprovedPlan readApproved(JsonNode section) {
		if (section == null || !section.isObject() || section.path("formatVersion").asInt(-1) != FORMAT_VERSION) {
			throw new CommandException("The statistics section of the approved plan is not of format version "
					+ FORMAT_VERSION + "; make the plan again");
		}
		JsonNode database = section.path("database");
		DatabaseIdentity identity = new DatabaseIdentity(text(database, "systemIdentifier"),
				text(database, "databaseId"), text(database, "databaseName"));
		Map<String, StatisticsApprovedPlan.Policy> policies = new LinkedHashMap<>();
		for (JsonNode policy : section.path("policies")) {
			String id = text(policy, "id");
			Set<String> keys = new LinkedHashSet<>();
			for (JsonNode item : policy.path("items")) {
				if (StatisticsPlanItem.Action.UPDATE.name().equals(text(item, "action"))) {
					String key = text(item, "key");
					if (key == null) {
						throw new CommandException(
								"The approved statistics plan of " + id + " cannot be read: " + item);
					}
					keys.add(key);
				}
			}
			if (id == null) {
				throw new CommandException("The approved statistics plan has a policy without id");
			}
			policies.put(id, new StatisticsApprovedPlan.Policy(text(policy, "sample"), keys));
		}
		return new StatisticsApprovedPlan(identity, policies);
	}

	private static String text(JsonNode node, String name) {
		JsonNode value = node.get(name);
		return value == null || value.isNull() ? null : value.asString();
	}
}
