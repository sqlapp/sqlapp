package dev.sqlapp.data.db.maintenance.statistics;

import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.maintenance.DatabaseIdentity;
import dev.sqlapp.data.db.maintenance.MaintenanceRun;
import dev.sqlapp.data.db.maintenance.MaintenanceSessionSupport;
import dev.sqlapp.data.db.maintenance.TableIdentity;
import dev.sqlapp.data.db.maintenance.statistics.StatisticsItemResult.Status;
import dev.sqlapp.data.db.maintenance.statistics.StatisticsPlanItem.Action;

/**
 * Applies statistics maintenance. It measures the statistics of every table
 * together, after the kinds that ran before. Only a table with stale statistics
 * is locked: under the shared session run lock of the table it measures again,
 * compares with the approved plan, records the start and updates each
 * statistics object in its own statement with the {@code statementTimeout} of
 * the policy.
 * <p>
 * No update starts after the deadline of the run; the rest is
 * {@code DEFERRED_BUDGET}. Each statement runs in auto-commit mode. A failed
 * update does not stop the others.
 * </p>
 */
public class StatisticsApplier {

	private final Clock clock;

	public StatisticsApplier() {
		this(Clock.systemUTC());
	}

	public StatisticsApplier(Clock clock) {
		this.clock = clock;
	}

	private static final class Context {
		Connection connection;
		StatisticsMaintenanceSupport support;
		MaintenanceSessionSupport session;
		StatisticsApplyOptions options;
		StatisticsRunRecorder recorder;
		MaintenanceRun run;
		final List<StatisticsItemResult> results = new ArrayList<>();
		boolean recordFailed;
	}

	public StatisticsApplyResult apply(Connection connection, Dialect dialect, List<StatisticsPolicy> policies,
			StatisticsApplyOptions options, StatisticsRunRecorder recorder) throws SQLException {
		Context context = new Context();
		context.connection = connection;
		context.support = dialect.createStatisticsMaintenanceSupport();
		context.session = dialect.createMaintenanceSessionSupport();
		context.options = options;
		context.recorder = recorder;
		Instant startedAt = clock.instant();
		String runId = options.runId() != null ? options.runId() : UUID.randomUUID().toString();
		String unsupported = context.support == null || context.session == null
				? dialect.getProductName() + " has no statistics maintenance"
				: context.support.unsupportedReason(connection);
		if (unsupported != null) {
			return new StatisticsApplyResult(new MaintenanceRun(runId, startedAt, startedAt, DatabaseIdentity.UNKNOWN),
					policies.stream().map(p -> policyResult(p, Status.UNSUPPORTED, unsupported)).toList(), false);
		}
		boolean autoCommit = connection.getAutoCommit();
		try {
			connection.setAutoCommit(true);
			context.run = new MaintenanceRun(runId, startedAt, startedAt, context.session.identify(connection));
			try {
				recorder.start(context.run);
			} catch (IOException e) {
				throw new SQLException(
						"The start of the statistics maintenance run cannot be recorded: " + e.getMessage(), e);
			}
			String problem = context.session.applyProblem(connection);
			if (problem == null && options.approved() != null
					&& !options.approved().database().isSameAs(context.run.identity())) {
				problem = "The approved plan is for another database, or the identity of the database is incomplete";
			}
			if (problem != null) {
				for (StatisticsPolicy policy : policies) {
					context.results.add(policyResult(policy, Status.NOT_APPLIED, problem));
				}
			} else {
				for (StatisticsPolicyResult plan : StatisticsMaintenance.plan(connection, context.support, policies)) {
					applyPolicy(context, plan);
				}
			}
			context.session.runEnded(connection);
		} finally {
			try {
				connection.setAutoCommit(autoCommit);
			} catch (SQLException e) {
				// the connection is reported by the caller
			}
		}
		StatisticsApplyResult result = new StatisticsApplyResult(context.run, context.results, context.recordFailed);
		try {
			recorder.finish(result);
		} catch (IOException e) {
			result = new StatisticsApplyResult(context.run, context.results, true);
		}
		return result;
	}

	private void applyPolicy(Context context, StatisticsPolicyResult plan) throws SQLException {
		StatisticsPolicy policy = plan.policy();
		// statistics that cannot be measured fail on their own, not the whole policy
		List<String> errors = plan.issues().stream()
				.filter(i -> i.severity() == StatisticsPlanIssue.Severity.ERROR
						&& i.code() != StatisticsPlanIssue.Code.NOT_MEASURED)
				.map(StatisticsPlanIssue::message).toList();
		if (!errors.isEmpty()) {
			context.results.add(policyResult(policy, Status.VALIDATION_FAILED, String.join("; ", errors)));
			return;
		}
		if (context.options.approved() != null) {
			String drift = context.options.approved().policyDrift(policy);
			if (drift != null) {
				context.results.add(policyResult(policy, Status.NOT_APPROVED, drift));
				return;
			}
		}
		Map<Long, List<StatisticsPlanItem>> byTable = new HashMap<>();
		plan.items().forEach(
				i -> byTable.computeIfAbsent(i.measurement().tableId(), k -> new ArrayList<>()).add(i));
		for (TableIdentity table : plan.tables()) {
			List<StatisticsPlanItem> items = byTable.getOrDefault(table.id(), List.of());
			if (items.stream().noneMatch(i -> i.action() == Action.UPDATE)) {
				items.forEach(i -> context.results.add(applyItem(context, policy, table, i)));
			} else if (budgetUsedUp(context)) {
				context.results.add(new StatisticsItemResult(policy.id(), table, null, Status.DEFERRED_BUDGET, null, 0,
						null, "the run budget is used up"));
			} else {
				applyTable(context, policy, table);
			}
		}
	}

	private boolean budgetUsedUp(Context context) {
		return context.options.deadline() != null && !clock.instant().isBefore(context.options.deadline());
	}

	private void applyTable(Context context, StatisticsPolicy policy, TableIdentity table) throws SQLException {
		Connection connection = context.connection;
		if (!context.session.tryLockSession(connection, table)) {
			context.results.add(new StatisticsItemResult(policy.id(), table, null, Status.DEFERRED_CONCURRENT, null, 0,
					null, "another run holds the lock of the table"));
			return;
		}
		Map<String, String> saved = null;
		try {
			saved = context.session.setSessionTimeouts(connection, context.options.lockTimeout(),
					policy.statementTimeout());
			String permission = context.support.updatePermissionProblem(connection, table);
			if (permission != null) {
				context.results.add(new StatisticsItemResult(policy.id(), table, null, Status.NOT_APPLIED, null, 0,
						null, permission));
				return;
			}
			List<StatisticsPlanItem> items = context.support.measure(connection, List.of(table.id())).stream()
					.map(m -> StatisticsPlanner.decide(policy, m)).toList();
			try {
				context.recorder.tableStarted(context.run, policy.id(), table, items);
			} catch (IOException e) {
				context.recordFailed = true;
				context.results.add(new StatisticsItemResult(policy.id(), table, null, Status.NOT_APPLIED, null, 0,
						null, "The start of the table cannot be recorded: " + e.getMessage()));
				return;
			}
			List<StatisticsItemResult> results = new ArrayList<>();
			for (StatisticsPlanItem item : items) {
				StatisticsMeasurement covering = item.action() != Action.UPDATE ? null
						: results.stream().filter(r -> r.status() == Status.APPLIED).map(r -> r.item().measurement())
								.filter(m -> context.support.covers(m, item.measurement())).findFirst().orElse(null);
				results.add(covering == null ? applyItem(context, policy, table, item)
						: new StatisticsItemResult(policy.id(), table, item, Status.APPLIED, null, 0, null,
								"covered by the statement of " + covering.key()));
			}
			context.results.addAll(results);
			try {
				context.recorder.tableFinished(context.run, policy.id(), table, results);
			} catch (IOException e) {
				context.recordFailed = true;
			}
		} finally {
			try {
				if (saved != null) {
					context.session.restoreSessionSettings(connection, saved);
				}
			} finally {
				context.session.unlockSession(connection, table);
			}
		}
	}

	private StatisticsItemResult applyItem(Context context, StatisticsPolicy policy, TableIdentity table,
			StatisticsPlanItem item) {
		Status status = switch (item.action()) {
		case NONE -> Status.NO_CHANGE;
		case EXCLUDED -> Status.EXCLUDED;
		case INVALID -> Status.VALIDATION_FAILED;
		case UPDATE -> null;
		};
		if (status != null) {
			return new StatisticsItemResult(policy.id(), table, item, status, null, 0, null, item.rule());
		}
		if (context.options.approved() != null) {
			String drift = context.options.approved().drift(policy, item.measurement());
			if (drift != null) {
				return new StatisticsItemResult(policy.id(), table, item, Status.NOT_APPROVED, null, 0, null, drift);
			}
		}
		if (budgetUsedUp(context)) {
			return new StatisticsItemResult(policy.id(), table, item, Status.DEFERRED_BUDGET, null, 0, null,
					"the run budget is used up");
		}
		String sql = context.support.update(item.measurement(), policy.sample());
		long started = System.nanoTime();
		SQLException failure = null;
		try (Statement statement = context.connection.createStatement()) {
			statement.setQueryTimeout(context.session.queryTimeoutSeconds(policy.statementTimeout()));
			statement.execute(sql);
		} catch (SQLException e) {
			failure = e;
		}
		long elapsed = (System.nanoTime() - started) / 1_000_000;
		return new StatisticsItemResult(policy.id(), table, item, failure == null ? Status.APPLIED : Status.FAILED,
				sql, elapsed, failure == null ? null : failure.getSQLState(),
				failure == null ? item.rule() : failure.getMessage());
	}

	private static StatisticsItemResult policyResult(StatisticsPolicy policy, Status status, String message) {
		return new StatisticsItemResult(policy.id(), null, null, status, null, 0, null, message);
	}
}
