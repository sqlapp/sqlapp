package dev.sqlapp.data.db.maintenance.purge;

import java.io.IOException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.maintenance.MaintenanceRun;
import dev.sqlapp.data.db.maintenance.MaintenanceSessionSupport;
import dev.sqlapp.data.db.maintenance.TableIdentity;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeSupport.FailureKind;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeTableResult.Status;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeTableResult.StopReason;
import dev.sqlapp.data.schemas.Table;

/**
 * Deletes expired rows in batches, one policy after another in file order.
 * <p>
 * For each table the apply checks the clock, takes the run lock of the table
 * for the session without waiting, plans again under the lock, checks the
 * table, the permissions and an approved plan, records the start and then runs
 * one transaction per batch. A batch deletes at most {@code batchSize} rows and
 * the run at most {@code maxRowsPerRun}; the time budget is checked between
 * batches. A lock timeout or deadlock is retried up to
 * {@code maxRetriesPerBatch} times; another failure rolls the batch back and
 * stops the table, keeping the batches committed before.
 * </p>
 * <p>
 * When the result of a commit is not known, the connection is aborted at once
 * and the table is {@link Status#COMMIT_UNCERTAIN}; the tables after it are not
 * applied. The predicate is the same in every run, so the next run deletes what
 * is left.
 * </p>
 */
public final class RowPurgeApplier {

	/** Reads the tables of policies with their columns, constraints and indexes. */
	@FunctionalInterface
	public interface TableLoader {
		List<Table> load(Connection connection, List<RowPurgePolicy> policies) throws SQLException;
	}

	/** Waits between batches and before a retry. */
	@FunctionalInterface
	public interface Sleeper {
		/** @return {@code false} when the wait was interrupted */
		boolean sleep(Duration duration);
	}

	private static final Sleeper THREAD_SLEEPER = duration -> {
		try {
			Thread.sleep(duration);
			return true;
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			return false;
		}
	};

	private static final long[] BACKOFF_MILLIS = { 200, 500, 1000 };

	private final Clock clock;

	private final Sleeper sleeper;

	public RowPurgeApplier() {
		this(Clock.systemUTC(), THREAD_SLEEPER);
	}

	public RowPurgeApplier(Clock clock) {
		this(clock, THREAD_SLEEPER);
	}

	public RowPurgeApplier(Clock clock, Sleeper sleeper) {
		this.clock = Objects.requireNonNull(clock, "clock");
		this.sleeper = Objects.requireNonNull(sleeper, "sleeper");
	}

	private final class Context {
		final Connection connection;
		final Dialect dialect;
		final RowPurgeSupport support;
		final MaintenanceSessionSupport session;
		final RowPurgeApplyOptions options;
		final TableLoader loader;
		final RowPurgeRunRecorder recorder;
		MaintenanceRun run;
		RowPurgeApplyResult.ConnectionState state = RowPurgeApplyResult.ConnectionState.OPEN;

		Context(Connection connection, Dialect dialect, RowPurgeApplyOptions options, TableLoader loader,
				RowPurgeRunRecorder recorder) {
			this.connection = connection;
			this.dialect = dialect;
			this.support = dialect.createRowPurgeSupport();
			this.session = dialect.createMaintenanceSessionSupport();
			this.options = options;
			this.loader = loader;
			this.recorder = recorder;
		}

		boolean discarded() {
			return state != RowPurgeApplyResult.ConnectionState.OPEN;
		}
	}

	/**
	 * @param connection connection; the apply runs its own transactions on it
	 * @param dialect    dialect of the connection
	 * @param policies   policies in file order
	 * @param options    settings
	 * @param loader     reads the tables of policies
	 * @param recorder   keeps the record of the run
	 * @return the result
	 * @throws RowPurgeApplyException when the start of the run cannot be recorded;
	 *                                nothing is deleted then
	 * @throws SQLException           when the tables cannot be read before any
	 *                                deletion
	 */
	public RowPurgeApplyResult apply(Connection connection, Dialect dialect, List<RowPurgePolicy> policies,
			RowPurgeApplyOptions options, TableLoader loader, RowPurgeRunRecorder recorder) throws SQLException {
		Context context = new Context(connection, dialect, options, loader, recorder);
		Instant startedAt = clock.instant();
		if (context.support == null || context.session == null) {
			MaintenanceRun run = new MaintenanceRun(runId(options), startedAt, startedAt,
					dev.sqlapp.data.db.maintenance.DatabaseIdentity.UNKNOWN);
			List<RowPurgeTableResult> results = new ArrayList<>();
			for (RowPurgePolicy policy : policies) {
				results.add(RowPurgeTableResult.notRun(policy.id(), Status.UNSUPPORTED, null, null, null, null,
						"Row purge is not supported by " + dialect.getProductName()));
			}
			return new RowPurgeApplyResult(run, results, RowPurgeApplyResult.ConnectionState.OPEN, false);
		}
		boolean autoCommit = connection.getAutoCommit();
		connection.setAutoCommit(false);
		try {
			context.run = new MaintenanceRun(runId(options), startedAt, startedAt,
					context.session.identify(connection));
			List<RowPurgePolicyResult> initial = RowPurgeMaintenance.plan(connection, dialect,
					loader.load(connection, policies), policies, clock.instant(), CountMode.NONE);
			String problem = context.session.applyProblem(connection);
			connection.rollback();
			try {
				recorder.start(context.run);
			} catch (IOException e) {
				throw new RowPurgeApplyException(
						"The row purge run cannot be recorded; nothing is deleted: " + e.getMessage(), e);
			}
			List<RowPurgeTableResult> results = new ArrayList<>();
			for (int i = 0; i < policies.size(); i++) {
				RowPurgePolicyResult first = initial.get(i);
				RowPurgeTableResult result;
				if (context.discarded()) {
					result = RowPurgeTableResult.notRun(first.policy().id(), Status.NOT_APPLIED, first, first.table(),
							null, null, "Not applied: the connection was discarded after an earlier table");
				} else if (problem != null) {
					result = RowPurgeTableResult.notRun(first.policy().id(), Status.NOT_APPLIED, first, first.table(),
							null, null, problem);
				} else {
					try {
						result = applyOne(context, first);
					} catch (SQLException e) {
						FailureKind kind = context.support.classify(e);
						if (!rollbackQuietly(connection) || kind == FailureKind.CONNECTION) {
							discard(context);
						}
						result = RowPurgeTableResult.notRun(first.policy().id(), Status.NOT_APPLIED, first,
								first.table(), kind, e.getSQLState(),
								"The table could not be checked: " + e.getMessage());
					}
				}
				try {
					recorder.tableFinished(context.run, result);
				} catch (IOException e) {
					result = result.withRecordFailed();
				}
				results.add(result);
			}
			if (!context.discarded()) {
				try {
					context.session.runEnded(connection);
				} catch (SQLException e) {
					discard(context);
				}
			}
			RowPurgeApplyResult result = new RowPurgeApplyResult(context.run, results, context.state, false);
			try {
				recorder.finish(result);
			} catch (IOException e) {
				result = new RowPurgeApplyResult(context.run, results, context.state, true);
			}
			return result;
		} finally {
			if (!context.discarded()) {
				try {
					connection.rollback();
					connection.setAutoCommit(autoCommit);
				} catch (SQLException e) {
					// the connection is lost; the caller sees it when closing
				}
			}
		}
	}

	private static String runId(RowPurgeApplyOptions options) {
		return options.runId() != null ? options.runId() : UUID.randomUUID().toString();
	}

	private RowPurgeTableResult applyOne(Context context, RowPurgePolicyResult first) throws SQLException {
		RowPurgePolicy policy = first.policy();
		String id = policy.id();
		if (first.status() == RowPurgePolicyResult.Status.UNSUPPORTED) {
			return RowPurgeTableResult.notRun(id, Status.UNSUPPORTED, first, first.table(), null, null, issues(first));
		}
		if (policy.action() == null) {
			return RowPurgeTableResult.notRun(id, Status.NO_CHANGE, first, first.table(), null, null,
					"Report only: the policy has no action");
		}
		if (first.hasErrors()) {
			return RowPurgeTableResult.notRun(id, Status.NOT_APPLIED, first, first.table(), null, null, issues(first));
		}
		if (!context.options.allowDelete()) {
			return RowPurgeTableResult.notRun(id, Status.NOT_ALLOWED, first, first.table(), null, null,
					"The policy asks for DELETE, which allowedOperations does not allow (ROW_DELETE)");
		}
		RowPurgeApprovedPlan.Entry approved = null;
		if (context.options.approved() != null) {
			approved = context.options.approved().policies().get(id);
			if (approved == null) {
				return RowPurgeTableResult.notRun(id, Status.NOT_APPLIED, first, first.table(), null, null,
						"The policy is not in the approved plan");
			}
			if (!context.options.approved().database().isSameAs(context.run.identity())) {
				return RowPurgeTableResult.notRun(id, Status.NOT_APPLIED, first, first.table(), null, null,
						"The approved plan is for another database, or the identity of the database is incomplete");
			}
		}
		Connection connection = context.connection;
		Instant databaseTime = context.session.currentTime(connection);
		connection.rollback();
		Duration skew = Duration.between(databaseTime, clock.instant()).abs();
		if (skew.compareTo(context.options.maxClockSkew()) > 0) {
			return RowPurgeTableResult.notRun(id, Status.NOT_APPLIED, first, first.table(), null, null,
					"CLOCK_SKEW_EXCEEDED: the clocks of the database and the apply differ by " + skew);
		}
		TableIdentity table = first.table();
		if (table == null) {
			return RowPurgeTableResult.notRun(id, Status.NOT_APPLIED, first, null, null, null,
					"The table was not found in the database catalog");
		}
		boolean locked;
		try {
			locked = context.session.tryLockSession(connection, table);
		} catch (UnsupportedOperationException e) {
			connection.rollback();
			return RowPurgeTableResult.notRun(id, Status.UNSUPPORTED, first, table, null, null,
					"The dialect has no session run lock, which row purge needs over its batches");
		}
		connection.commit();
		if (!locked) {
			return RowPurgeTableResult.notRun(id, Status.DEFERRED_CONCURRENT, first, table, null, null,
					"Another run holds the run lock of the table");
		}
		Map<String, String> saved = null;
		boolean perTransactionTimeouts = false;
		try {
			try {
				saved = context.session.setSessionTimeouts(connection, context.options.lockTimeout(),
						context.options.statementTimeout());
				connection.commit();
			} catch (UnsupportedOperationException e) {
				perTransactionTimeouts = true;
			}
			return underLock(context, first, approved, table, perTransactionTimeouts);
		} catch (SQLException e) {
			FailureKind kind = context.support.classify(e);
			if (!rollbackQuietly(connection) || kind == FailureKind.CONNECTION) {
				discard(context);
			}
			return RowPurgeTableResult.notRun(id, Status.NOT_APPLIED, first, table, kind, e.getSQLState(),
					"The table could not be checked under the run lock: " + e.getMessage());
		} finally {
			if (!context.discarded()) {
				release(context, table, saved);
			}
		}
	}

	private RowPurgeTableResult underLock(Context context, RowPurgePolicyResult first,
			RowPurgeApprovedPlan.Entry approved, TableIdentity table, boolean perTransactionTimeouts)
			throws SQLException {
		Connection connection = context.connection;
		RowPurgePolicy policy = first.policy();
		String id = policy.id();
		RowPurgePolicyResult live = RowPurgeMaintenance.plan(connection, context.dialect,
				context.loader.load(connection, List.of(policy)), List.of(policy), clock.instant(), CountMode.NONE)
				.getFirst();
		String permission = live.hasErrors() ? null : context.support.permissionProblem(connection, table);
		connection.rollback();
		if (live.hasErrors() || live.status() == RowPurgePolicyResult.Status.UNSUPPORTED) {
			return RowPurgeTableResult.notRun(id,
					live.status() == RowPurgePolicyResult.Status.UNSUPPORTED ? Status.UNSUPPORTED : Status.NOT_APPLIED,
					live, live.table(), null, null, issues(live));
		}
		if (!table.isSameTable(live.table())) {
			return RowPurgeTableResult.notRun(id, Status.NOT_APPLIED, live, live.table(), null, null,
					"The table was replaced after it was planned");
		}
		if (permission != null) {
			return RowPurgeTableResult.notRun(id, Status.NOT_APPLIED, live, table, null, null, permission);
		}
		RowPurgeCutoff effective = live.cutoff();
		RowPurgeCutoff approvedCutoff = null;
		if (approved != null) {
			String difference = difference(approved, live, table);
			if (difference != null) {
				return RowPurgeTableResult.notRun(id, Status.NOT_APPLIED, live, table, null, null,
						"The plan differs from the approved plan: " + difference);
			}
			approvedCutoff = approved.cutoff();
			try {
				effective = live.cutoff().effectiveWithApproval(approvedCutoff);
			} catch (IllegalArgumentException e) {
				return new RowPurgeTableResult(id, Status.NOT_APPLIED, live, table, 0, 0, null, false, true, 0,
						live.cutoff(), approvedCutoff, null, approved.planId(), null, null, e.getMessage(), false);
			}
		}
		RowPurgeStatement statement = context.support.deleteStatement(live.plan());
		try {
			context.recorder.tableStarted(context.run, live, table, effective, approvedCutoff);
		} catch (IOException e) {
			return new RowPurgeTableResult(id, Status.FAILED, live, table, 0, 0, null, false, true, 0, live.cutoff(),
					approvedCutoff, effective, approved == null ? null : approved.planId(), null, null,
					"The start of the table cannot be recorded; nothing is deleted: " + e.getMessage(), false);
		}
		return batches(context, live, table, statement, effective, approvedCutoff,
				approved == null ? null : approved.planId(), perTransactionTimeouts);
	}

	private static String difference(RowPurgeApprovedPlan.Entry approved, RowPurgePolicyResult live,
			TableIdentity table) {
		List<String> differences = new ArrayList<>();
		if (approved.tableId() != table.id() || !Objects.equals(approved.tableUid(), table.uid())) {
			differences.add("table");
		}
		if (!Objects.equals(approved.policyFingerprint(), live.policyFingerprint())) {
			differences.add("policyFingerprint");
		}
		if (!Objects.equals(approved.stateFingerprint(), live.stateFingerprint())) {
			differences.add("stateFingerprint");
		}
		if (approved.action() != live.policy().action()) {
			differences.add("action");
		}
		if (approved.cutoff() == null) {
			differences.add("cutoff");
		}
		return differences.isEmpty() ? null : String.join(", ", differences);
	}

	private RowPurgeTableResult batches(Context context, RowPurgePolicyResult live, TableIdentity table,
			RowPurgeStatement statement, RowPurgeCutoff effective, RowPurgeCutoff approvedCutoff, String approvedPlanId,
			boolean perTransactionTimeouts) {
		Connection connection = context.connection;
		RowPurgePolicy.Execution execution = live.policy().execution();
		long startedMillis = clock.millis();
		long deleted = 0;
		int batches = 0;
		while (true) {
			int limit = (int) Math.min(live.target().batchSize(), execution.maxRowsPerRun() - deleted);
			int attempt = 0;
			int rows;
			while (true) {
				try {
					if (perTransactionTimeouts) {
						context.session.setTimeouts(connection, context.options.lockTimeout(),
								context.options.statementTimeout());
					}
					try (PreparedStatement ps = connection.prepareStatement(statement.sql())) {
						int seconds = context.session.queryTimeoutSeconds(context.options.statementTimeout());
						if (seconds > 0) {
							ps.setQueryTimeout(seconds);
						}
						RowPurgeMaintenance.bind(ps, statement, effective, limit);
						rows = ps.executeUpdate();
					}
				} catch (SQLException e) {
					FailureKind kind = context.support.classify(e);
					boolean rolledBack = rollbackQuietly(connection);
					if (!rolledBack || kind == FailureKind.CONNECTION) {
						discard(context);
					} else if ((kind == FailureKind.LOCK_TIMEOUT || kind == FailureKind.DEADLOCK)
							&& attempt < execution.maxRetriesPerBatch()) {
						if (sleeper.sleep(
								Duration.ofMillis(BACKOFF_MILLIS[Math.min(attempt, BACKOFF_MILLIS.length - 1)]))) {
							attempt++;
							continue;
						}
					}
					return failed(live, table, deleted, batches, startedMillis, effective, approvedCutoff,
							approvedPlanId, kind, e.getSQLState(),
							"The batch failed and was rolled back: " + e.getMessage());
				}
				try {
					connection.commit();
				} catch (SQLException e) {
					FailureKind kind = context.support.classify(e);
					if (kind == FailureKind.CONNECTION || isClosed(connection)) {
						discard(context);
						return new RowPurgeTableResult(live.policy().id(), Status.COMMIT_UNCERTAIN, live, table,
								deleted, batches, StopReason.COMMIT_UNCERTAIN, false, true,
								clock.millis() - startedMillis, live.cutoff(), approvedCutoff, effective,
								approvedPlanId, kind, e.getSQLState(),
								"The commit of a batch of " + rows + " rows was sent, but its result is not known; "
										+ "the connection was discarded: " + e.getMessage(),
								false);
					}
					if (!rollbackQuietly(connection)) {
						discard(context);
					}
					return failed(live, table, deleted, batches, startedMillis, effective, approvedCutoff,
							approvedPlanId, kind, e.getSQLState(),
							"The commit of a batch was rejected: " + e.getMessage());
				}
				break;
			}
			deleted += rows;
			batches++;
			StopReason stop = null;
			if (rows == 0) {
				stop = execution.skipLocked() ? StopReason.NO_UNLOCKED_ROWS : StopReason.NO_ROWS_DELETED;
			} else if (deleted >= execution.maxRowsPerRun()) {
				stop = StopReason.MAX_ROWS_REACHED;
			} else if (clock.millis() - startedMillis >= execution.maxDurationPerTable().toMillis()) {
				stop = StopReason.MAX_DURATION_REACHED;
			} else if (!execution.pauseBetweenBatches().isZero() && !sleeper.sleep(execution.pauseBetweenBatches())) {
				stop = StopReason.MAX_DURATION_REACHED;
			}
			if (stop != null) {
				boolean deferred = stop == StopReason.MAX_ROWS_REACHED || stop == StopReason.MAX_DURATION_REACHED;
				Status status = deleted > 0 ? Status.APPLIED
						: stop == StopReason.NO_UNLOCKED_ROWS ? Status.DEFERRED_LOCKED : Status.NO_CHANGE;
				return new RowPurgeTableResult(live.policy().id(), status, live, table, deleted, batches, stop,
						deferred, true, clock.millis() - startedMillis, live.cutoff(), approvedCutoff, effective,
						approvedPlanId, null, null, null, false);
			}
		}
	}

	private RowPurgeTableResult failed(RowPurgePolicyResult live, TableIdentity table, long deleted, int batches,
			long startedMillis, RowPurgeCutoff effective, RowPurgeCutoff approvedCutoff, String approvedPlanId,
			FailureKind kind, String sqlState, String message) {
		return new RowPurgeTableResult(live.policy().id(), deleted > 0 ? Status.PARTIAL_FAILED : Status.FAILED, live,
				table, deleted, batches, StopReason.FAILED, false, true, clock.millis() - startedMillis, live.cutoff(),
				approvedCutoff, effective, approvedPlanId, kind, sqlState, message, false);
	}

	/**
	 * Puts the session settings back and releases the run lock. When either cannot
	 * be shown, the connection is discarded, because it would keep a lock or a
	 * setting of the run.
	 */
	private static void release(Context context, TableIdentity table, Map<String, String> saved) {
		Connection connection = context.connection;
		try {
			connection.rollback();
			boolean restored = saved == null || context.session.restoreSessionSettings(connection, saved);
			boolean unlocked = context.session.unlockSession(connection, table);
			connection.commit();
			if (!restored || !unlocked) {
				discard(context);
			}
		} catch (SQLException | RuntimeException e) {
			discard(context);
		}
	}

	private static boolean rollbackQuietly(Connection connection) {
		try {
			connection.rollback();
			return true;
		} catch (SQLException e) {
			return false;
		}
	}

	private static boolean isClosed(Connection connection) {
		try {
			return connection.isClosed();
		} catch (SQLException e) {
			return true;
		}
	}

	private static void discard(Context context) {
		if (context.discarded()) {
			return;
		}
		try {
			context.connection.abort(Runnable::run);
		} catch (SQLException | RuntimeException e) {
			// state is checked below
		}
		context.state = isClosed(context.connection) ? RowPurgeApplyResult.ConnectionState.DISCARDED_AND_CLOSED
				: RowPurgeApplyResult.ConnectionState.DISCARDED;
	}

	private static String issues(RowPurgePolicyResult result) {
		List<String> messages = new ArrayList<>();
		for (RowPurgePlanIssue issue : result.issues()) {
			if (issue.isError()) {
				messages.add(issue.code() + ": " + issue.message());
			}
		}
		return messages.isEmpty() ? null : String.join("; ", messages);
	}
}
