package dev.sqlapp.data.db.maintenance.statistics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.maintenance.TableIdentity;
import dev.sqlapp.data.db.maintenance.statistics.StatisticsPlanItem.Action;

class StatisticsPlannerTest {

	static final TableIdentity ORDERS = new TableIdentity(100, "dbo", "orders");

	static StatisticsMeasurement measured(String name, long rows, long modifications, Duration age) {
		return new StatisticsMeasurement("dbo", "orders", 100, name, 2, rows, rows, modifications,
				LocalDateTime.of(2026, 12, 25, 1, 0), age, false, null, null);
	}

	@Test
	void anUnknownNumberOfRowsIsUpdated() {
		StatisticsPlanItem item = StatisticsPlanner.decide(new StatisticsPolicy("p"), neverUpdated(-1));
		assertEquals(StatisticsPlanItem.Action.UPDATE, item.action());
		assertEquals("never updated, and the number of rows is not known", item.rule());
	}

	/** Db2 counts -1 after the rows were replaced: the table can be much larger than before. */
	@Test
	void anUnknownNumberOfModificationsIsUpdated() {
		StatisticsMeasurement replaced = new StatisticsMeasurement("dbo", "orders", 100, null, 0, -1, 10L, -1L,
				java.time.LocalDateTime.of(2027, 1, 2, 3, 0), Duration.ofHours(1), false, null, null);
		assertEquals(StatisticsPlanItem.Action.UPDATE,
				StatisticsPlanner.decide(new StatisticsPolicy("p"), replaced).action());
	}

	static StatisticsMeasurement neverUpdated(long tableRows) {
		return new StatisticsMeasurement("dbo", "orders", 100, "ix", 2, tableRows, null, null, null, null, false, null,
				null);
	}

	static StatisticsPolicy policy(long min, double ratio, Duration maxAge) {
		return new StatisticsPolicy("p", null, null, min, ratio, maxAge, null, null);
	}

	private static Action action(StatisticsPolicy policy, StatisticsMeasurement measurement) {
		return StatisticsPlanner.decide(policy, measurement).action();
	}

	@Test
	void theLargerOfMinModificationsAndTheRatioDecides() {
		StatisticsPolicy policy = new StatisticsPolicy("p");
		// 100 000 rows: 10% is 10 000
		assertEquals(Action.NONE, action(policy, measured("ix", 100_000, 9_999, Duration.ZERO)));
		assertEquals(Action.UPDATE, action(policy, measured("ix", 100_000, 10_000, Duration.ZERO)));
		// 50 rows: minModifications 1000
		assertEquals(Action.NONE, action(policy, measured("ix", 50, 999, Duration.ZERO)));
		assertEquals(Action.UPDATE, action(policy, measured("ix", 50, 1_000, Duration.ZERO)));
		// a threshold that is not whole
		assertEquals(Action.NONE, action(policy(1, 0.10, null), measured("ix", 15, 1, Duration.ZERO)));
		assertEquals(Action.UPDATE, action(policy(1, 0.10, null), measured("ix", 15, 2, Duration.ZERO)));
		// nothing modified is never stale
		assertEquals(Action.NONE, action(policy(1, 0, null), measured("ix", 15, 0, Duration.ZERO)));
	}

	@Test
	void maxAgeUpdatesWhateverWasModified() {
		StatisticsPolicy policy = policy(1000, 0.10, Duration.ofDays(7));
		assertEquals(Action.NONE, action(policy, measured("ix", 10, 0, Duration.ofDays(7).minusSeconds(1))));
		assertEquals(Action.UPDATE, action(policy, measured("ix", 10, 0, Duration.ofDays(7))));
		assertEquals(Action.NONE, action(new StatisticsPolicy("p"), measured("ix", 10, 0, Duration.ofDays(900))));
	}

	@Test
	void statisticsNeverUpdatedAreUpdatedOnlyWhenTheTableHasRows() {
		StatisticsPolicy policy = policy(1000, 0.10, Duration.ofDays(7));
		assertEquals(Action.UPDATE, action(policy, neverUpdated(1)));
		assertEquals(Action.NONE, action(policy, neverUpdated(0)));
	}

	@Test
	void exclusionsAndProblemsAreReported() {
		StatisticsMeasurement excluded = new StatisticsMeasurement("dbo", "orders", 100, "cci", 1, 5, null, null, null,
				null, false, "columnstore", "no permission");
		StatisticsMeasurement unreadable = new StatisticsMeasurement("dbo", "orders", 100, "ix", 2, 5, null, null,
				null, null, false, null, "no permission");
		StatisticsPolicyResult result = StatisticsPlanner.plan(new StatisticsPolicy("p"), List.of(ORDERS),
				List.of(excluded), List.of());
		assertEquals(StatisticsPolicyResult.Status.NO_CHANGE, result.status());
		assertEquals(Action.EXCLUDED, result.items().getFirst().action());

		result = StatisticsPlanner.plan(new StatisticsPolicy("p"), List.of(ORDERS), List.of(excluded, unreadable),
				List.of());
		assertEquals(StatisticsPolicyResult.Status.VALIDATION_FAILED, result.status());
		assertEquals("dbo.orders.ix: no permission", result.issues().getFirst().message());
	}

	@Test
	void tablesAreResolvedAsForIndexes() {
		List<TableIdentity> tables = List.of(ORDERS, new TableIdentity(101, "app", "orders"),
				new TableIdentity(102, "dbo", "staging_1"));
		Map<String, List<StatisticsPlanIssue>> issues = new LinkedHashMap<>();
		Map<String, List<TableIdentity>> selected = StatisticsPlanner.select(
				List.of(new StatisticsPolicy("all", null, List.of("staging_*", "none_*"), 1, 0, null, null, null),
						new StatisticsPolicy("bad", List.of("orders", "missing", "DBO.ORDERS"), null, 1, 0, null, null,
								null)),
				tables, issues);
		assertEquals(List.of("app.orders", "dbo.orders"),
				selected.get("all").stream().map(t -> t.schemaName() + "." + t.tableName()).toList());
		assertEquals(List.of(StatisticsPlanIssue.Code.EXCLUDE_MATCHES_NOTHING),
				issues.get("all").stream().map(StatisticsPlanIssue::code).toList());
		assertEquals(StatisticsPlanIssue.Severity.WARNING, issues.get("all").getFirst().severity());
		assertEquals(
				List.of(StatisticsPlanIssue.Code.AMBIGUOUS_TABLE, StatisticsPlanIssue.Code.TABLE_NOT_FOUND,
						StatisticsPlanIssue.Code.DUPLICATE_POLICY_TABLE),
				issues.get("bad").stream().map(StatisticsPlanIssue::code).toList());
		assertTrue(issues.get("bad").getLast().message().contains("statistics policy all"));
	}

	@Test
	void invalidSettingsAreRefused() {
		assertThrows(IllegalArgumentException.class, () -> policy(0, 0.1, null));
		assertThrows(IllegalArgumentException.class, () -> policy(1, 10, null));
		assertThrows(IllegalArgumentException.class, () -> policy(1, Double.NaN, null));
		assertThrows(IllegalArgumentException.class, () -> policy(1, 0.1, Duration.ZERO));
		assertThrows(IllegalArgumentException.class, () -> StatisticsPolicy.Sample.percent(0));
		assertThrows(IllegalArgumentException.class, () -> StatisticsPolicy.Sample.percent(101));
	}
}
