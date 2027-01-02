package dev.sqlapp.data.db.maintenance.index;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.maintenance.DatabaseIdentity;
import dev.sqlapp.data.db.maintenance.MaintenanceRun;
import dev.sqlapp.data.db.maintenance.MaintenanceSessionSupport;
import dev.sqlapp.data.db.maintenance.TableIdentity;
import dev.sqlapp.data.db.maintenance.index.IndexItemResult.Status;
import dev.sqlapp.data.db.maintenance.index.IndexMeasurement.IndexKind;
import dev.sqlapp.data.db.maintenance.index.IndexMeasurement.PausedRebuild;
import dev.sqlapp.data.db.maintenance.index.IndexPlanItem.Action;

class IndexApplierTest {

	static final TableIdentity ORDERS = new TableIdentity(100, "dbo", "orders");
	static final DatabaseIdentity DATABASE = new DatabaseIdentity("server", "db-1", "sales");
	static final Instant NOW = Instant.parse("2026-12-25T01:00:00Z");

	final List<String> executed = new ArrayList<>();
	final Set<String> failing = new HashSet<>();
	final List<String> events = new ArrayList<>();
	final Set<Long> locked = new HashSet<>();
	List<IndexMeasurement> measurements = new ArrayList<>();
	IndexEnvironment environment = IndexPlannerTest.ENTERPRISE_2022;
	/** the database rebuilds all indexes of a table together */
	boolean rebuildsTogether;
	String after;
	/** paused rebuilds after a statement, by index ID */
	final Map<Integer, PausedRebuild> pausedAfter = new HashMap<>();

	static IndexMeasurement index(String name, int indexId, double fragmentation) {
		return new IndexMeasurement("dbo", "orders", 100, name, indexId, IndexKind.NONCLUSTERED, 1, 1, true,
				fragmentation, 5000, null, 1, false, false, true, false, false, false, null, null);
	}

	final IndexMaintenanceSupport support = new IndexMaintenanceSupport() {
		@Override
		public IndexEnvironment environment(Connection connection) {
			return environment;
		}

		@Override
		public List<TableIdentity> tables(Connection connection) {
			return List.of(ORDERS);
		}

		@Override
		public List<IndexMeasurement> measure(Connection connection, Collection<Long> tableIds,
				IndexPolicy.ScanMode mode) {
			events.add("measure " + tableIds);
			return measurements;
		}

		@Override
		public String readPermissionProblem(Connection connection) {
			return null;
		}

		@Override
		public String alterPermissionProblem(Connection connection, TableIdentity table) {
			return null;
		}

		@Override
		public String reorganize(IndexMeasurement m) {
			return "REORGANIZE " + m.indexName();
		}

		@Override
		public String rebuild(IndexPlanItem item, IndexPolicy.Rebuild settings, long maxDurationMinutes) {
			return rebuildsTogether ? "REBUILD ALL" : "REBUILD " + item.measurement().indexName() + (item.online() ? " ONLINE" : " OFFLINE")
					+ (item.resumable() ? " RESUMABLE " + maxDurationMinutes : "");
		}

		@Override
		public String afterOperations(TableIdentity table, List<IndexPlanItem> applied) {
			return after == null ? null : after + " " + applied.size();
		}

		@Override
		public String resume(IndexMeasurement m, long maxDurationMinutes) {
			return "RESUME " + m.indexName() + " " + maxDurationMinutes;
		}

		@Override
		public String abort(IndexMeasurement m) {
			return "ABORT " + m.indexName();
		}

		@Override
		public PausedRebuild paused(Connection connection, IndexMeasurement m) {
			return pausedAfter.get(m.indexId());
		}
	};

	final MaintenanceSessionSupport session = new MaintenanceSessionSupport() {
		@Override
		public DatabaseIdentity identify(Connection connection) {
			return DATABASE;
		}

		@Override
		public TableIdentity resolveTable(Connection connection, String schemaName, String tableName) {
			return ORDERS;
		}

		@Override
		public void setTimeouts(Connection connection, Duration lockTimeout, Duration statementTimeout) {
		}

		@Override
		public boolean tryLock(Connection connection, TableIdentity table) {
			return true;
		}

		@Override
		public boolean lock(Connection connection, TableIdentity table, Duration wait) {
			return true;
		}

		@Override
		public Instant currentTime(Connection connection) {
			return NOW;
		}

		@Override
		public boolean tryLockSession(Connection connection, TableIdentity table) {
			events.add("lock " + table.id());
			return !locked.contains(table.id());
		}

		@Override
		public boolean unlockSession(Connection connection, TableIdentity table) {
			events.add("unlock " + table.id());
			return true;
		}

		@Override
		public Map<String, String> setSessionTimeouts(Connection connection, Duration lockTimeout,
				Duration statementTimeout) {
			events.add("timeouts");
			return Map.of("LOCK_TIMEOUT", "-1");
		}

		@Override
		public boolean restoreSessionSettings(Connection connection, Map<String, String> settings) {
			events.add("restore");
			return true;
		}
	};

	final Dialect dialect = new Dialect(null) {
		private static final long serialVersionUID = 1L;

		@Override
		public IndexMaintenanceSupport createIndexMaintenanceSupport() {
			return support;
		}

		@Override
		public MaintenanceSessionSupport createMaintenanceSessionSupport() {
			return session;
		}
	};

	final Connection connection = (Connection) Proxy.newProxyInstance(getClass().getClassLoader(),
			new Class<?>[] { Connection.class }, (proxy, method, args) -> switch (method.getName()) {
			case "getAutoCommit" -> false;
			case "createStatement" -> statement();
			default -> null;
			});

	private Statement statement() {
		return (Statement) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] { Statement.class },
				(proxy, method, args) -> {
					if (method.getName().equals("execute")) {
						String sql = (String) args[0];
						executed.add(sql);
						if (failing.contains(sql)) {
							throw new SQLException("failed: " + sql, "42000");
						}
						return false;
					}
					return null;
				});
	}

	final List<String> recorded = new ArrayList<>();

	final IndexRunRecorder recorder = new IndexRunRecorder() {
		@Override
		public void start(MaintenanceRun run) {
			recorded.add("start " + run.identity().databaseName());
		}

		@Override
		public void tableStarted(MaintenanceRun run, String policyId, TableIdentity table, List<IndexPlanItem> items) {
			recorded.add("tableStarted " + items.size());
		}

		@Override
		public void tableFinished(MaintenanceRun run, String policyId, TableIdentity table,
				List<IndexItemResult> results) {
			recorded.add("tableFinished " + results.size());
		}

		@Override
		public void finish(IndexApplyResult result) {
			recorded.add("finish " + result.isSuccessful());
		}
	};

	IndexApplyResult apply(IndexPolicy policy, IndexApplyOptions options) throws SQLException {
		return new IndexApplier(Clock.fixed(NOW, ZoneOffset.UTC)).apply(connection, dialect, List.of(policy), options,
				recorder);
	}

	static IndexApplyOptions options(boolean allowOffline, Instant deadline) {
		return new IndexApplyOptions("run-1", null, deadline, allowOffline, null, Set.of());
	}

	static Status status(IndexApplyResult result, String index) {
		return result.results().stream()
				.filter(r -> r.item() != null && index.equals(r.item().measurement().indexName())).findFirst()
				.orElseThrow().status();
	}

	@Test
	void eachIndexRunsInItsOwnStatementUnderTheTableLock() throws SQLException {
		measurements = List.of(index("ix_small", 2, 5), index("ix_mid", 3, 20), index("ix_big", 4, 60));
		IndexApplyResult result = apply(new IndexPolicy("p"), options(false, null));
		assertTrue(result.isSuccessful(), result.results().toString());
		assertEquals(List.of("REORGANIZE ix_mid", "REBUILD ix_big ONLINE RESUMABLE 120"), executed);
		assertEquals(Status.NO_CHANGE, status(result, "ix_small"));
		assertEquals(Status.APPLIED, status(result, "ix_mid"));
		assertEquals(Status.APPLIED, status(result, "ix_big"));
		assertEquals(List.of("lock 100", "timeouts", "measure [100]", "restore", "unlock 100"), events);
		assertEquals(List.of("start sales", "tableStarted 3", "tableFinished 3", "finish true"), recorded);
	}

	@Test
	void aFailureDoesNotStopTheOtherIndexesAndFailsTheRun() throws SQLException {
		measurements = List.of(index("ix_a", 2, 20), index("ix_b", 3, 20));
		failing.add("REORGANIZE ix_a");
		IndexApplyResult result = apply(new IndexPolicy("p"), options(false, null));
		assertFalse(result.isSuccessful());
		assertEquals(Status.FAILED, status(result, "ix_a"));
		assertEquals(Status.APPLIED, status(result, "ix_b"));
		assertEquals("42000", result.results().getFirst().sqlState());
	}

	@Test
	void aStatementForSeveralIndexesRunsOnce() throws SQLException {
		rebuildsTogether = true;
		measurements = List.of(index("ix_a", 2, 60), index("ix_b", 3, 20), index("ix_c", 4, 60));
		IndexApplyResult result = apply(new IndexPolicy("p"), options(false, null));
		assertEquals(List.of("REBUILD ALL", "REORGANIZE ix_b"), executed);
		assertEquals(Status.APPLIED, status(result, "ix_c"));
		assertEquals("covered by the statement of dbo.orders.ix_a#1", result.results().getLast().message());

		executed.clear();
		failing.add("REBUILD ALL");
		result = apply(new IndexPolicy("p"), options(false, null));
		assertEquals(List.of("REBUILD ALL", "REORGANIZE ix_b"), executed);
		assertEquals(Status.FAILED, status(result, "ix_c"));
	}

	@Test
	void theClosingStatementRunsOnceAfterAppliedOperations() throws SQLException {
		after = "RUNSTATS";
		measurements = List.of(index("ix_a", 2, 20), index("ix_b", 3, 20), index("ix_c", 4, 5));
		failing.add("REORGANIZE ix_b");
		IndexApplyResult result = apply(new IndexPolicy("p"), options(false, null));
		assertEquals(List.of("REORGANIZE ix_a", "REORGANIZE ix_b", "RUNSTATS 1"), executed);
		assertEquals(Status.APPLIED, result.results().getLast().status());

		executed.clear();
		failing.clear();
		failing.add("RUNSTATS 2");
		result = apply(new IndexPolicy("p"), options(false, null));
		assertEquals(Status.FAILED, result.results().getLast().status());
		assertEquals(Status.APPLIED, status(result, "ix_a"));
		assertFalse(result.isSuccessful());

		executed.clear();
		measurements = List.of(index("ix_c", 4, 5));
		assertTrue(apply(new IndexPolicy("p"), options(false, null)).isSuccessful());
		assertEquals(List.of(), executed);
	}

	@Test
	void offlineRebuildNeedsTheOperationOrFallsBack() throws SQLException {
		environment = IndexPlannerTest.STANDARD_2022;
		measurements = List.of(index("ix", 2, 60));
		IndexPolicy preferred = new IndexPolicy("p", List.of(), List.of(), 1000, 10, 30, null,
				new IndexPolicy.Rebuild(IndexPolicy.Online.PREFERRED, null, null, null, false, null), null);
		IndexApplyResult fallback = apply(preferred, options(false, null));
		assertEquals(List.of("REORGANIZE ix"), executed);
		assertEquals(Status.APPLIED, fallback.results().getFirst().status());
		assertTrue(fallback.results().getFirst().message().contains("INDEX_REBUILD_OFFLINE"));

		executed.clear();
		apply(preferred, options(true, null));
		assertEquals(List.of("REBUILD ix OFFLINE"), executed);

		executed.clear();
		IndexPolicy skip = new IndexPolicy("p", List.of(), List.of(), 1000, 10, 30, null, new IndexPolicy.Rebuild(
				IndexPolicy.Online.PREFERRED, IndexPolicy.OfflineFallback.SKIP, null, null, false, null), null);
		IndexApplyResult notAllowed = apply(skip, options(false, null));
		assertEquals(List.of(), executed);
		assertEquals(Status.NOT_ALLOWED, notAllowed.results().getFirst().status());
		assertTrue(notAllowed.isSuccessful());
	}

	@Test
	void theBudgetLimitsMaxDurationAndDefersTheRest() throws SQLException {
		measurements = List.of(index("ix", 2, 60));
		IndexApplyResult result = apply(new IndexPolicy("p"), options(false, NOW.plus(Duration.ofMinutes(25))));
		assertEquals(List.of("REBUILD ix ONLINE RESUMABLE 25"), executed);
		assertTrue(result.isSuccessful());

		executed.clear();
		IndexApplyResult late = apply(new IndexPolicy("p"), options(false, NOW));
		assertEquals(List.of(), executed);
		assertEquals(Status.DEFERRED_BUDGET, late.results().getFirst().status());
		assertTrue(late.isSuccessful());
	}

	@Test
	void aRebuildPausedAtMaxDurationIsDeferredWithItsStartTime() throws SQLException {
		measurements = List.of(index("ix", 2, 60));
		PausedRebuild paused = new PausedRebuild(NOW, 35);
		pausedAfter.put(2, paused);
		IndexApplyResult result = apply(new IndexPolicy("p"), options(false, null));
		IndexItemResult item = result.results().getFirst();
		assertEquals(Status.DEFERRED_BUDGET, item.status());
		assertEquals(paused, item.item().measurement().paused());
		assertTrue(result.isSuccessful());
	}

	@Test
	void pausedRebuildsAreResumedOrAbortedOnlyWhenSqlappStartedThem() throws SQLException {
		PausedRebuild paused = new PausedRebuild(Instant.parse("2026-12-24T01:00:00Z"), 40);
		measurements = List.of(index("ix", 2, 60).withPaused(paused));
		String key = IndexApplyOptions.pausedKey(100, 2, paused.startTime());

		IndexApplyResult foreign = apply(new IndexPolicy("p"), options(false, null));
		assertEquals(List.of(), executed);
		assertEquals(Status.EXCLUDED, foreign.results().getFirst().status());

		IndexApplyResult resumed = apply(new IndexPolicy("p"),
				new IndexApplyOptions("run-2", null, null, false, null, Set.of(key)));
		assertEquals(List.of("RESUME ix 120"), executed);
		assertEquals(Status.APPLIED, resumed.results().getFirst().status());

		executed.clear();
		measurements = List.of(index("ix", 2, 5).withPaused(paused));
		apply(new IndexPolicy("p"), new IndexApplyOptions("run-3", null, null, false, null, Set.of(key)));
		assertEquals(List.of("ABORT ix"), executed);
	}

	@Test
	void anotherRunOnTheTableDefersIt() throws SQLException {
		measurements = List.of(index("ix", 2, 60));
		locked.add(100L);
		IndexApplyResult result = apply(new IndexPolicy("p"), options(false, null));
		assertEquals(List.of(), executed);
		assertEquals(Status.DEFERRED_CONCURRENT, result.results().getFirst().status());
		assertEquals(List.of("lock 100"), events);
	}

	@Test
	void theApprovedPlanStopsHeavierOperations() throws SQLException {
		IndexMeasurement ix = index("ix", 2, 60);
		measurements = List.of(ix);
		IndexApprovedPlan approved = new IndexApprovedPlan(DATABASE, Map.of("p", Map.of(ix.key(), Action.REORGANIZE)));
		IndexApplyResult result = apply(new IndexPolicy("p"),
				new IndexApplyOptions("run-1", null, null, false, approved, Set.of()));
		assertEquals(List.of(), executed);
		assertEquals(Status.NOT_APPROVED, result.results().getFirst().status());

		IndexApprovedPlan other = new IndexApprovedPlan(new DatabaseIdentity("x", "y", "z"), Map.of());
		IndexApplyResult wrongDatabase = apply(new IndexPolicy("p"),
				new IndexApplyOptions("run-1", null, null, false, other, Set.of()));
		assertEquals(Status.NOT_APPLIED, wrongDatabase.results().getFirst().status());
		assertFalse(wrongDatabase.isSuccessful());
	}

	@Test
	void aDialectWithoutIndexMaintenanceIsUnsupported() throws SQLException {
		Dialect plain = new Dialect(null) {
			private static final long serialVersionUID = 1L;
		};
		IndexApplyResult result = new IndexApplier().apply(connection, plain, List.of(new IndexPolicy("p")),
				options(false, null), recorder);
		assertEquals(Status.UNSUPPORTED, result.results().getFirst().status());
		assertTrue(result.isSuccessful());
		assertEquals(List.of(), recorded);
	}
}
