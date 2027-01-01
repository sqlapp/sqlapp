package dev.sqlapp.data.db.maintenance.statistics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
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
import dev.sqlapp.data.db.maintenance.statistics.StatisticsItemResult.Status;

class StatisticsApplierTest {

	static final TableIdentity ORDERS = StatisticsPlannerTest.ORDERS;
	static final DatabaseIdentity DATABASE = new DatabaseIdentity("server", "db-1", "sales");
	static final Instant NOW = Instant.parse("2026-12-25T01:00:00Z");

	final List<String> executed = new ArrayList<>();
	final Set<String> failing = new HashSet<>();
	final List<String> events = new ArrayList<>();
	final Set<Long> locked = new HashSet<>();
	List<StatisticsMeasurement> measurements = List.of();
	/** What the measurement under the lock returns, when it differs. */
	List<StatisticsMeasurement> underLock;
	String unsupported;
	String permission;
	String sampleProblem;
	boolean startRecordFails;

	static StatisticsMeasurement stale(String name) {
		return StatisticsPlannerTest.measured(name, 1000, 5000, Duration.ZERO);
	}

	static StatisticsMeasurement fresh(String name) {
		return StatisticsPlannerTest.measured(name, 1000, 0, Duration.ZERO);
	}

	final StatisticsMaintenanceSupport support = new StatisticsMaintenanceSupport() {
		@Override
		public String unsupportedReason(Connection connection) {
			return unsupported;
		}

		@Override
		public List<TableIdentity> tables(Connection connection) {
			return List.of(ORDERS);
		}

		@Override
		public List<StatisticsMeasurement> measure(Connection connection, Collection<Long> tableIds) {
			events.add("measure " + tableIds);
			return underLock != null && events.contains("lock 100") ? underLock : measurements;
		}

		@Override
		public String updatePermissionProblem(Connection connection, TableIdentity table) {
			return permission;
		}

		@Override
		public String sampleProblem(StatisticsPolicy.Sample sample) {
			return sampleProblem;
		}

		@Override
		public boolean covers(StatisticsMeasurement updated, StatisticsMeasurement other) {
			return updated.name().equals("parent");
		}

		@Override
		public String update(StatisticsMeasurement measurement, StatisticsPolicy.Sample sample) {
			return "UPDATE " + measurement.name() + " " + sample;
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
		public StatisticsMaintenanceSupport createStatisticsMaintenanceSupport() {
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

	final StatisticsRunRecorder recorder = new StatisticsRunRecorder() {
		@Override
		public void start(MaintenanceRun run) {
			recorded.add("start " + run.identity().databaseName());
		}

		@Override
		public void tableStarted(MaintenanceRun run, String policyId, TableIdentity table,
				List<StatisticsPlanItem> items) throws IOException {
			if (startRecordFails) {
				throw new IOException("disk full");
			}
			recorded.add("tableStarted " + items.size());
		}

		@Override
		public void tableFinished(MaintenanceRun run, String policyId, TableIdentity table,
				List<StatisticsItemResult> results) {
			recorded.add("tableFinished " + results.size());
		}

		@Override
		public void finish(StatisticsApplyResult result) {
			recorded.add("finish " + result.isSuccessful());
		}
	};

	StatisticsApplyResult apply(Instant deadline, StatisticsApprovedPlan approved) throws SQLException {
		return new StatisticsApplier(Clock.fixed(NOW, ZoneOffset.UTC)).apply(connection, dialect,
				List.of(new StatisticsPolicy("p")), new StatisticsApplyOptions("run-1", null, deadline, approved),
				recorder);
	}

	static List<Status> statuses(StatisticsApplyResult result) {
		return result.results().stream().map(StatisticsItemResult::status).toList();
	}

	@Test
	void staleStatisticsAreMeasuredAgainAndUpdatedUnderTheTableLock() throws SQLException {
		measurements = List.of(fresh("a"), stale("b"), stale("c"));
		StatisticsApplyResult result = apply(null, null);
		assertEquals(List.of(Status.NO_CHANGE, Status.APPLIED, Status.APPLIED), statuses(result));
		assertEquals(List.of("UPDATE b DEFAULT", "UPDATE c DEFAULT"), executed);
		assertEquals(List.of("measure [100]", "lock 100", "timeouts", "measure [100]", "restore", "unlock 100"),
				events);
		assertEquals(List.of("start sales", "tableStarted 3", "tableFinished 3", "finish true"), recorded);
	}

	@Test
	void aTableWithoutStaleStatisticsIsNotLocked() throws SQLException {
		measurements = List.of(fresh("a"));
		assertEquals(List.of(Status.NO_CHANGE), statuses(apply(null, null)));
		assertEquals(List.of("measure [100]"), events);
		assertEquals(List.of("start sales", "finish true"), recorded);
	}

	@Test
	void statisticsUpdatedByAnotherRunMeanwhileAreLeftAlone() throws SQLException {
		measurements = List.of(stale("a"));
		underLock = List.of(fresh("a"));
		assertEquals(List.of(Status.NO_CHANGE), statuses(apply(null, null)));
		assertEquals(List.of(), executed);
	}

	@Test
	void aFailedUpdateDoesNotStopTheOthersAndFailsTheRun() throws SQLException {
		measurements = List.of(stale("a"), stale("b"));
		failing.add("UPDATE a DEFAULT");
		StatisticsApplyResult result = apply(null, null);
		assertEquals(List.of(Status.FAILED, Status.APPLIED), statuses(result));
		assertEquals("42000", result.results().getFirst().sqlState());
		assertFalse(result.isSuccessful());
		assertTrue(events.contains("unlock 100"));
	}

	@Test
	void statisticsCoveredByAnAppliedUpdateNeedNoStatement() throws SQLException {
		measurements = List.of(stale("parent"), stale("a"), fresh("b"));
		StatisticsApplyResult result = apply(null, null);
		assertEquals(List.of(Status.APPLIED, Status.APPLIED, Status.NO_CHANGE), statuses(result));
		assertEquals(List.of("UPDATE parent DEFAULT"), executed);
		assertEquals("covered by the statement of dbo.orders.parent", result.results().get(1).message());

		executed.clear();
		failing.add("UPDATE parent DEFAULT");
		assertEquals(List.of(Status.FAILED, Status.APPLIED, Status.NO_CHANGE), statuses(apply(null, null)));
		assertEquals(List.of("UPDATE parent DEFAULT", "UPDATE a DEFAULT"), executed);
	}

	@Test
	void aSampleTheDatabaseDoesNotHaveIsAnError() throws SQLException {
		measurements = List.of(stale("a"));
		sampleProblem = "no sampling option";
		StatisticsApplyResult result = apply(null, null);
		assertEquals(List.of(Status.VALIDATION_FAILED), statuses(result));
		assertEquals("no sampling option", result.results().getFirst().message());
		assertEquals(List.of(), executed);
	}

	@Test
	void theBudgetAndALockOfAnotherRunDefer() throws SQLException {
		measurements = List.of(stale("a"));
		StatisticsApplyResult late = apply(NOW, null);
		assertEquals(List.of(Status.DEFERRED_BUDGET), statuses(late));
		assertTrue(late.isSuccessful());
		locked.add(100L);
		StatisticsApplyResult concurrent = apply(null, null);
		assertEquals(List.of(Status.DEFERRED_CONCURRENT), statuses(concurrent));
		assertTrue(concurrent.isSuccessful());
		assertEquals(List.of(), executed);
	}

	@Test
	void onlyApprovedUpdatesRun() throws SQLException {
		measurements = List.of(stale("a"), stale("b"));
		StatisticsApplyResult result = apply(null, approved(DATABASE, "p", "DEFAULT"));
		assertEquals(List.of(Status.APPLIED, Status.NOT_APPROVED), statuses(result));
		assertEquals(List.of("UPDATE a DEFAULT"), executed);
		assertTrue(result.isSuccessful());

		executed.clear();
		assertEquals(List.of(Status.NOT_APPROVED), statuses(apply(null, approved(DATABASE, "other", "DEFAULT"))));
		assertEquals(List.of(Status.NOT_APPROVED), statuses(apply(null, approved(DATABASE, "p", "FULLSCAN"))));
		assertEquals(List.of(Status.NOT_APPLIED), statuses(
				apply(null, approved(new DatabaseIdentity("server", "db-2", "other"), "p", "DEFAULT"))));
		assertEquals(List.of(), executed);
	}

	private static StatisticsApprovedPlan approved(DatabaseIdentity database, String policy, String sample) {
		return new StatisticsApprovedPlan(database,
				Map.of(policy, new StatisticsApprovedPlan.Policy(sample, Set.of("dbo.orders.a"))));
	}

	@Test
	void nothingIsUpdatedWithoutPermissionOrStartRecord() throws SQLException {
		measurements = List.of(stale("a"));
		permission = "no ALTER";
		assertEquals(List.of(Status.NOT_APPLIED), statuses(apply(null, null)));
		permission = null;
		startRecordFails = true;
		StatisticsApplyResult result = apply(null, null);
		assertEquals(List.of(Status.NOT_APPLIED), statuses(result));
		assertTrue(result.recordFailed());
		assertEquals(List.of(), executed);
	}

	@Test
	void statisticsThatCannotBeMeasuredFailWithoutStoppingTheOthers() throws SQLException {
		StatisticsMeasurement unreadable = new StatisticsMeasurement("dbo", "orders", 100, "x", 3, 5, null, null, null,
				null, false, null, "no permission");
		measurements = List.of(unreadable, stale("a"));
		StatisticsApplyResult result = apply(null, null);
		assertEquals(List.of(Status.VALIDATION_FAILED, Status.APPLIED), statuses(result));
		assertFalse(result.isSuccessful());
	}

	@Test
	void anUnsupportedServerIsReportedAndDoesNotFail() throws SQLException {
		unsupported = "too old";
		StatisticsApplyResult result = apply(null, null);
		assertEquals(List.of(Status.UNSUPPORTED), statuses(result));
		assertEquals("too old", result.results().getFirst().message());
		assertTrue(result.isSuccessful());
		assertEquals(List.of(), events);
	}
}
