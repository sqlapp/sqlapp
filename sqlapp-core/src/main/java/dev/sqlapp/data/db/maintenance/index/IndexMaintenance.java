package dev.sqlapp.data.db.maintenance.index;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.maintenance.TableIdentity;

/**
 * Plans index maintenance on a connection: resolves the tables of the policies,
 * measures their indexes with one statement for each scan mode, and decides
 * with {@link IndexPlanner}. It changes nothing.
 */
public final class IndexMaintenance {

	private IndexMaintenance() {
	}

	/**
	 * A plan.
	 *
	 * @param environment the features of the database, or {@code null} when the
	 *                    dialect has no index maintenance
	 * @param results     the plan of each policy, in policy order
	 */
	public record Plan(IndexEnvironment environment, List<IndexPolicyResult> results) {

		public Plan {
			results = List.copyOf(results);
		}
	}

	public static Plan plan(Connection connection, Dialect dialect, List<IndexPolicy> policies) throws SQLException {
		IndexMaintenanceSupport support = dialect.createIndexMaintenanceSupport();
		if (support == null) {
			return new Plan(null,
					policies.stream().map(
							p -> IndexPlanner.unsupported(p, dialect.getProductName() + " has no index maintenance"))
							.toList());
		}
		IndexEnvironment environment = support.environment(connection);
		String permission = support.readPermissionProblem(connection);
		Map<String, List<IndexPlanIssue>> issues = new LinkedHashMap<>();
		Map<String, List<TableIdentity>> selected = permission == null
				? IndexPlanner.select(policies, support.tables(connection), issues) : Map.of();
		if (permission != null) {
			for (IndexPolicy policy : policies) {
				issues.computeIfAbsent(policy.id(), k -> new ArrayList<>())
						.add(IndexPlanIssue.error(IndexPlanIssue.Code.PERMISSION_DENIED, permission));
			}
		}
		Map<IndexPolicy.ScanMode, Map<Long, List<IndexMeasurement>>> measured = permission == null
				? measure(connection, support, policies, selected)
				: Map.of();
		List<IndexPolicyResult> results = new ArrayList<>();
		for (IndexPolicy policy : policies) {
			List<TableIdentity> tables = selected.getOrDefault(policy.id(), List.of());
			Map<Long, List<IndexMeasurement>> byTable = measured.getOrDefault(policy.scanMode(), Map.of());
			List<IndexMeasurement> measurements = new ArrayList<>();
			tables.forEach(t -> measurements.addAll(byTable.getOrDefault(t.id(), List.of())));
			results.add(IndexPlanner.plan(policy, environment, tables, measurements,
					policyIssues(support, policy, issues.getOrDefault(policy.id(), List.of()))));
		}
		return new Plan(environment, results);
	}

	static List<IndexPlanIssue> policyIssues(IndexMaintenanceSupport support, IndexPolicy policy,
			List<IndexPlanIssue> existing) {
		String problem = support.policyProblem(policy);
		if (problem == null) {
			return existing;
		}
		List<IndexPlanIssue> result = new ArrayList<>(existing);
		result.add(IndexPlanIssue.error(IndexPlanIssue.Code.INVALID_COMBINATION, problem));
		return result;
	}

	private static Map<IndexPolicy.ScanMode, Map<Long, List<IndexMeasurement>>> measure(Connection connection,
			IndexMaintenanceSupport support, List<IndexPolicy> policies, Map<String, List<TableIdentity>> selected)
			throws SQLException {
		Map<IndexPolicy.ScanMode, Set<Long>> ids = new EnumMap<>(IndexPolicy.ScanMode.class);
		for (IndexPolicy policy : policies) {
			selected.getOrDefault(policy.id(), List.of())
					.forEach(t -> ids.computeIfAbsent(policy.scanMode(), k -> new LinkedHashSet<>()).add(t.id()));
		}
		Map<IndexPolicy.ScanMode, Map<Long, List<IndexMeasurement>>> result = new EnumMap<>(IndexPolicy.ScanMode.class);
		for (Map.Entry<IndexPolicy.ScanMode, Set<Long>> entry : ids.entrySet()) {
			result.put(entry.getKey(), byTable(support.measure(connection, entry.getValue(), entry.getKey())));
		}
		return result;
	}

	static Map<Long, List<IndexMeasurement>> byTable(List<IndexMeasurement> measurements) {
		Map<Long, List<IndexMeasurement>> map = new HashMap<>();
		measurements.forEach(m -> map.computeIfAbsent(m.tableId(), k -> new ArrayList<>()).add(m));
		return map;
	}
}
