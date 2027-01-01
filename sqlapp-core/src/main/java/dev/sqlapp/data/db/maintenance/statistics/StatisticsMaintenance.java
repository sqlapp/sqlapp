package dev.sqlapp.data.db.maintenance.statistics;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.maintenance.TableIdentity;

/**
 * Plans statistics maintenance on a connection: resolves the tables of the
 * policies, measures their statistics together and decides with
 * {@link StatisticsPlanner}. It changes nothing.
 */
public final class StatisticsMaintenance {

	private StatisticsMaintenance() {
	}

	/** @return the plan of each policy, in policy order */
	public static List<StatisticsPolicyResult> plan(Connection connection, Dialect dialect,
			List<StatisticsPolicy> policies) throws SQLException {
		StatisticsMaintenanceSupport support = dialect.createStatisticsMaintenanceSupport();
		String unsupported = support == null ? dialect.getProductName() + " has no statistics maintenance"
				: support.unsupportedReason(connection);
		if (unsupported != null) {
			return policies.stream().map(p -> StatisticsPlanner.unsupported(p, unsupported)).toList();
		}
		return plan(connection, support, policies);
	}

	/** Plans on a server that {@code support} was asked about. */
	static List<StatisticsPolicyResult> plan(Connection connection, StatisticsMaintenanceSupport support,
			List<StatisticsPolicy> policies) throws SQLException {
		Map<String, List<StatisticsPlanIssue>> issues = new LinkedHashMap<>();
		Map<String, List<TableIdentity>> selected = StatisticsPlanner.select(policies, support.tables(connection),
				issues);
		for (StatisticsPolicy policy : policies) {
			String problem = support.sampleProblem(policy.sample());
			if (problem != null) {
				issues.computeIfAbsent(policy.id(), k -> new ArrayList<>())
						.add(StatisticsPlanIssue.error(StatisticsPlanIssue.Code.SAMPLE_NOT_SUPPORTED, problem));
			}
		}
		Set<Long> ids = new LinkedHashSet<>();
		selected.values().forEach(tables -> tables.forEach(t -> ids.add(t.id())));
		Map<Long, List<StatisticsMeasurement>> byTable = new HashMap<>();
		if (!ids.isEmpty()) {
			support.measure(connection, ids)
					.forEach(m -> byTable.computeIfAbsent(m.tableId(), k -> new ArrayList<>()).add(m));
		}
		List<StatisticsPolicyResult> results = new ArrayList<>();
		for (StatisticsPolicy policy : policies) {
			List<TableIdentity> tables = selected.getOrDefault(policy.id(), List.of());
			List<StatisticsMeasurement> measurements = new ArrayList<>();
			tables.forEach(t -> measurements.addAll(byTable.getOrDefault(t.id(), List.of())));
			results.add(StatisticsPlanner.plan(policy, tables, measurements,
					issues.getOrDefault(policy.id(), List.of())));
		}
		return results;
	}
}
