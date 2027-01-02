package dev.sqlapp.data.db.maintenance.index;

import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.maintenance.MaintenanceRun;
import dev.sqlapp.data.db.maintenance.MaintenanceSessionSupport;
import dev.sqlapp.data.db.maintenance.TableIdentity;
import dev.sqlapp.data.db.maintenance.index.IndexItemResult.Status;
import dev.sqlapp.data.db.maintenance.index.IndexPlanItem.Action;

/**
 * Applies index maintenance table by table. For each table, under the shared
 * session run lock of the table, it measures the indexes again, decides,
 * compares with the approved plan, records the start and runs each operation in
 * its own statement with the {@code statementTimeout} of the policy.
 * <ul>
 * <li>No operation starts after the deadline of the run; the rest is
 * {@code DEFERRED_BUDGET}.</li>
 * <li>A resumable rebuild gets {@code MAX_DURATION} from the smaller of the
 * remaining run budget and {@code statementTimeout}; one that is paused at it
 * is {@code DEFERRED_BUDGET}, not rolled back.</li>
 * <li>A paused resumable rebuild that sqlapp started is resumed when the index
 * still needs a rebuild and aborted otherwise. One that sqlapp did not start is
 * reported and left alone, and the index is not touched.</li>
 * <li>An offline rebuild runs only with {@code INDEX_REBUILD_OFFLINE};
 * otherwise its fallback runs, or it is {@code NOT_ALLOWED}.</li>
 * </ul>
 * Each statement runs in auto-commit mode. A failed operation does not stop the
 * other indexes and tables.
 */
public class IndexApplier {

	private final Clock clock;

	public IndexApplier() {
		this(Clock.systemUTC());
	}

	public IndexApplier(Clock clock) {
		this.clock = clock;
	}

	private static final class Context {
		Connection connection;
		IndexMaintenanceSupport support;
		MaintenanceSessionSupport session;
		IndexApplyOptions options;
		IndexRunRecorder recorder;
		IndexEnvironment environment;
		MaintenanceRun run;
		final List<IndexItemResult> results = new ArrayList<>();
		boolean recordFailed;
	}

	public IndexApplyResult apply(Connection connection, Dialect dialect, List<IndexPolicy> policies,
			IndexApplyOptions options, IndexRunRecorder recorder) throws SQLException {
		Context context = new Context();
		context.connection = connection;
		context.support = dialect.createIndexMaintenanceSupport();
		context.session = dialect.createMaintenanceSessionSupport();
		context.options = options;
		context.recorder = recorder;
		Instant startedAt = clock.instant();
		String runId = options.runId() != null ? options.runId() : UUID.randomUUID().toString();
		if (context.support == null || context.session == null) {
			MaintenanceRun run = new MaintenanceRun(runId, startedAt, startedAt,
					dev.sqlapp.data.db.maintenance.DatabaseIdentity.UNKNOWN);
			List<IndexItemResult> results = policies.stream().map(p -> new IndexItemResult(p.id(), null, null,
					Status.UNSUPPORTED, null, 0, null, dialect.getProductName() + " has no index maintenance"))
					.toList();
			return new IndexApplyResult(run, results, false);
		}
		boolean autoCommit = connection.getAutoCommit();
		try {
			connection.setAutoCommit(true);
			context.run = new MaintenanceRun(runId, startedAt, startedAt, context.session.identify(connection));
			try {
				recorder.start(context.run);
			} catch (IOException e) {
				throw new SQLException("The start of the index maintenance run cannot be recorded: " + e.getMessage(),
						e);
			}
			String problem = context.session.applyProblem(connection);
			if (problem == null && options.approved() != null
					&& !options.approved().database().isSameAs(context.run.identity())) {
				problem = "The approved plan is for another database, or the identity of the database is incomplete";
			}
			if (problem == null) {
				problem = context.support.readPermissionProblem(connection);
			}
			if (problem != null) {
				for (IndexPolicy policy : policies) {
					context.results.add(
							new IndexItemResult(policy.id(), null, null, Status.NOT_APPLIED, null, 0, null, problem));
				}
			} else {
				context.environment = context.support.environment(connection);
				Map<String, List<IndexPlanIssue>> issues = new LinkedHashMap<>();
				Map<String, List<TableIdentity>> selected = IndexPlanner.select(policies,
						context.support.tables(connection), issues);
				for (IndexPolicy policy : policies) {
					applyPolicy(context, policy, selected.getOrDefault(policy.id(), List.of()),
							IndexMaintenance.policyIssues(context.support, policy, issues.getOrDefault(policy.id(), List.of())));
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
		IndexApplyResult result = new IndexApplyResult(context.run, context.results, context.recordFailed);
		try {
			recorder.finish(result);
		} catch (IOException e) {
			result = new IndexApplyResult(context.run, context.results, true);
		}
		return result;
	}

	private void applyPolicy(Context context, IndexPolicy policy, List<TableIdentity> tables,
			List<IndexPlanIssue> issues) throws SQLException {
		String invalid = IndexPlanner.invalidSettings(policy, context.environment);
		List<String> errors = new ArrayList<>(issues.stream().filter(i -> i.severity() == IndexPlanIssue.Severity.ERROR)
				.map(IndexPlanIssue::message).toList());
		if (invalid != null) {
			errors.add(invalid);
		}
		if (!errors.isEmpty()) {
			context.results.add(new IndexItemResult(policy.id(), null, null, Status.VALIDATION_FAILED, null, 0, null,
					String.join("; ", errors)));
			return;
		}
		if (context.options.approved() != null && !context.options.approved().operations().containsKey(policy.id())) {
			context.results.add(new IndexItemResult(policy.id(), null, null, Status.NOT_APPROVED, null, 0, null,
					"the policy is not in the approved plan"));
			return;
		}
		for (TableIdentity table : tables) {
			if (budgetUsedUp(context)) {
				context.results.add(new IndexItemResult(policy.id(), table, null, Status.DEFERRED_BUDGET, null, 0, null,
						"the run budget is used up"));
				continue;
			}
			applyTable(context, policy, table);
		}
	}

	private boolean budgetUsedUp(Context context) {
		return context.options.deadline() != null && !clock.instant().isBefore(context.options.deadline());
	}

	private void applyTable(Context context, IndexPolicy policy, TableIdentity table) throws SQLException {
		Connection connection = context.connection;
		if (!context.session.tryLockSession(connection, table)) {
			context.results.add(new IndexItemResult(policy.id(), table, null, Status.DEFERRED_CONCURRENT, null, 0, null,
					"another run holds the lock of the table"));
			return;
		}
		Map<String, String> saved = null;
		try {
			saved = context.session.setSessionTimeouts(connection, context.options.lockTimeout(),
					policy.statementTimeout());
			String permission = context.support.alterPermissionProblem(connection, table);
			if (permission != null) {
				context.results.add(
						new IndexItemResult(policy.id(), table, null, Status.NOT_APPLIED, null, 0, null, permission));
				return;
			}
			List<IndexMeasurement> measurements = context.support.measure(connection, List.of(table.id()),
					policy.scanMode());
			List<IndexPlanItem> items = measurements.stream()
					.map(m -> IndexPlanner.decide(policy, context.environment, m)).toList();
			try {
				context.recorder.tableStarted(context.run, policy.id(), table, items);
			} catch (IOException e) {
				context.recordFailed = true;
				context.results.add(new IndexItemResult(policy.id(), table, null, Status.NOT_APPLIED, null, 0, null,
						"The start of the table cannot be recorded: " + e.getMessage()));
				return;
			}
			List<IndexItemResult> tableResults = new ArrayList<>();
			java.util.Set<Integer> pausedHandled = new java.util.HashSet<>();
			Map<String, IndexItemResult> ran = new java.util.HashMap<>();
			for (IndexPlanItem item : items) {
				tableResults.add(applyItem(context, policy, table, item, pausedHandled, ran));
			}
			IndexItemResult after = afterOperations(context, policy, table, tableResults);
			if (after != null) {
				tableResults.add(after);
			}
			context.results.addAll(tableResults);
			try {
				context.recorder.tableFinished(context.run, policy.id(), table, tableResults);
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

	/**
	 * Runs the closing statement of the table even when the run budget is used up:
	 * the operations it belongs to are done.
	 */
	private IndexItemResult afterOperations(Context context, IndexPolicy policy, TableIdentity table,
			List<IndexItemResult> results) {
		List<IndexPlanItem> applied = results.stream().filter(r -> r.status() == Status.APPLIED && r.item() != null)
				.map(IndexItemResult::item).toList();
		String sql = applied.isEmpty() ? null : context.support.afterOperations(table, applied);
		if (sql == null) {
			return null;
		}
		long started = System.nanoTime();
		SQLException failure = null;
		try (Statement statement = context.connection.createStatement()) {
			statement.setQueryTimeout(context.session.queryTimeoutSeconds(policy.statementTimeout()));
			statement.execute(sql);
		} catch (SQLException e) {
			failure = e;
		}
		long elapsed = (System.nanoTime() - started) / 1_000_000;
		return failure == null
				? new IndexItemResult(policy.id(), table, null, Status.APPLIED, sql, elapsed, null,
						"after the operations of the table")
				: new IndexItemResult(policy.id(), table, null, Status.FAILED, sql, elapsed, failure.getSQLState(),
						"The indexes were maintained, but the statement after the operations failed: "
								+ failure.getMessage());
	}

	private IndexItemResult applyItem(Context context, IndexPolicy policy, TableIdentity table, IndexPlanItem item,
			java.util.Set<Integer> pausedHandled, Map<String, IndexItemResult> ran) {
		IndexMeasurement m = item.measurement();
		if (m.paused() != null) {
			String key = IndexApplyOptions.pausedKey(m.tableId(), m.indexId(), m.paused().startTime());
			if (!context.options.ownPausedRebuilds().contains(key)) {
				return result(policy, table, item, Status.EXCLUDED, null,
						"a paused resumable rebuild that sqlapp did not start is left alone ("
								+ m.paused().percentComplete() + "% done)");
			}
			if (!pausedHandled.add(m.indexId())) {
				return result(policy, table, item, Status.NO_CHANGE, null,
						"the paused rebuild of the index was handled");
			}
			if (budgetUsedUp(context)) {
				return result(policy, table, item, Status.DEFERRED_BUDGET, null, "the run budget is used up");
			}
			boolean rebuild = item.action() == Action.REBUILD && item.resumable();
			String sql = rebuild ? context.support.resume(m, maxDurationMinutes(context, policy))
					: context.support.abort(m);
			return run(context, policy, table, item, sql, rebuild);
		}
		switch (item.action()) {
		case NONE:
			return result(policy, table, item, Status.NO_CHANGE, null, item.rule());
		case EXCLUDED:
			return result(policy, table, item, Status.EXCLUDED, null, String.join("; ", item.reasons()));
		case SKIPPED:
			return result(policy, table, item, Status.NO_CHANGE, null, String.join("; ", item.reasons()));
		case UNSUPPORTED:
			return result(policy, table, item, Status.UNSUPPORTED, null, String.join("; ", item.reasons()));
		case INVALID:
			return result(policy, table, item, Status.VALIDATION_FAILED, null, String.join("; ", item.reasons()));
		default:
			break;
		}
		IndexPlanItem effective = item;
		String note = null;
		if (item.offlineRebuild() && !context.options.allowOffline()) {
			if (item.fallback() == Action.REORGANIZE) {
				effective = new IndexPlanItem(m, Action.REORGANIZE, false, false, null, item.rule(), item.reasons());
				note = "INDEX_REBUILD_OFFLINE is not allowed: REORGANIZE instead";
			} else {
				return result(policy, table, item, Status.NOT_ALLOWED, null,
						"the rebuild is offline and INDEX_REBUILD_OFFLINE is not allowed");
			}
		}
		if (context.options.approved() != null) {
			String drift = context.options.approved().drift(policy.id(), m, effective.action());
			if (drift != null) {
				return result(policy, table, item, Status.NOT_APPROVED, null, drift);
			}
		}
		String sql = effective.action() == Action.REORGANIZE ? context.support.reorganize(m)
				: context.support.rebuild(effective, policy.rebuild(), maxDurationMinutes(context, policy));
		IndexItemResult same = ran.get(sql);
		if (same != null) {
			return new IndexItemResult(policy.id(), table, effective, same.status(), null, 0, same.sqlState(),
					"covered by the statement of " + same.item().measurement().key());
		}
		if (budgetUsedUp(context)) {
			return result(policy, table, item, Status.DEFERRED_BUDGET, null, "the run budget is used up");
		}
		IndexItemResult result = run(context, policy, table, effective, sql, effective.resumable());
		ran.put(sql, result);
		if (note != null && result.status() == Status.APPLIED) {
			return new IndexItemResult(result.policyId(), table, effective, result.status(), sql,
					result.elapsedMillis(), null, note);
		}
		return result;
	}

	/**
	 * @return {@code MAX_DURATION} in whole minutes: the smaller of the remaining
	 *         run budget and {@code statementTimeout}, at least 1
	 */
	long maxDurationMinutes(Context context, IndexPolicy policy) {
		Duration limit = policy.statementTimeout();
		if (context.options.deadline() != null) {
			Duration remaining = Duration.between(clock.instant(), context.options.deadline());
			if (remaining.compareTo(limit) < 0) {
				limit = remaining;
			}
		}
		return Math.max(1, limit.toMinutes());
	}

	private IndexItemResult run(Context context, IndexPolicy policy, TableIdentity table, IndexPlanItem item,
			String sql, boolean resumable) {
		long started = System.nanoTime();
		SQLException failure = null;
		try (Statement statement = context.connection.createStatement()) {
			// a resumable rebuild pauses at MAX_DURATION; the query timeout only
			// guards against a server that does not
			Duration timeout = resumable ? policy.statementTimeout().plusMinutes(5) : policy.statementTimeout();
			statement.setQueryTimeout(context.session.queryTimeoutSeconds(timeout));
			context.support.execute(context.connection, statement, item, sql, context.options.lockTimeout());
		} catch (SQLException e) {
			failure = e;
		}
		long elapsed = (System.nanoTime() - started) / 1_000_000;
		IndexMeasurement.PausedRebuild paused = resumable ? paused(context, item.measurement()) : null;
		if (paused != null) {
			// the record keeps the start time, so that a later run resumes its own rebuild
			IndexPlanItem pausedItem = new IndexPlanItem(item.measurement().withPaused(paused), item.action(),
					item.online(), item.resumable(), item.fallback(), item.rule(), item.reasons());
			return new IndexItemResult(policy.id(), table, pausedItem, Status.DEFERRED_BUDGET, sql, elapsed,
					failure == null ? null : failure.getSQLState(), "the resumable rebuild was paused"
							+ (failure == null ? " at MAX_DURATION" : ": " + failure.getMessage()));
		}
		if (failure != null) {
			return new IndexItemResult(policy.id(), table, item, Status.FAILED, sql, elapsed, failure.getSQLState(),
					failure.getMessage());
		}
		return new IndexItemResult(policy.id(), table, item, Status.APPLIED, sql, elapsed, null, null);
	}

	private static IndexMeasurement.PausedRebuild paused(Context context, IndexMeasurement measurement) {
		try {
			return context.support.paused(context.connection, measurement);
		} catch (SQLException e) {
			return null;
		}
	}

	private static IndexItemResult result(IndexPolicy policy, TableIdentity table, IndexPlanItem item, Status status,
			String sql, String message) {
		return new IndexItemResult(policy.id(), table, item, status, sql, 0, null, message);
	}
}
