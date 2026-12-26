/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlserver.slowquery;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.sqlserver.slowquery.SqlServerSlowQueryReader.AggregatedTextRow;
import dev.sqlapp.data.db.dialect.sqlserver.slowquery.SqlServerSlowQueryReader.IntervalBounds;
import dev.sqlapp.data.db.dialect.sqlserver.slowquery.SqlServerSlowQueryReader.QueryStoreOptions;
import dev.sqlapp.data.db.maintenance.DatabaseIdentity;
import dev.sqlapp.data.db.slowquery.SlowQueryAggregation;
import dev.sqlapp.data.db.slowquery.SlowQueryException;
import dev.sqlapp.data.db.slowquery.SlowQueryReadOptions;
import dev.sqlapp.data.db.slowquery.SlowQueryReport;
import dev.sqlapp.data.db.slowquery.SlowQuerySource;
import dev.sqlapp.data.db.slowquery.SlowQueryStatement;
import dev.sqlapp.data.db.slowquery.StatementTextStatus;

class SqlServerSlowQueryReaderTest {

	@Test
	void dialectEnablementBoundaries() {
		assertNull(DialectResolver.getInstance().getDialect("Microsoft SQL Server", 12, 0, 2000).createSlowQueryReader());
		for (int major : List.of(13, 14, 15, 16, 17)) {
			assertNotNull(DialectResolver.getInstance().getDialect("Microsoft SQL Server", major, 0, 0)
					.createSlowQueryReader(), "SQL Server major " + major);
		}
	}

	@Test
	void computesWeightedMeansIncludesAbortedAndFailedAndGroupsByHashAndModule() {
		Instant reportedAt = Instant.parse("2026-12-26T12:30:00Z");
		Instant windowStart = Instant.parse("2026-12-25T12:30:00Z");
		Instant intervalStart = Instant.parse("2026-12-26T12:00:00Z");
		Instant intervalEnd = Instant.parse("2026-12-26T13:00:00Z");

		QueryStoreOptions qs = new QueryStoreOptions("READ_WRITE", 0, "AUTO", 60, "16.0.1000.6", reportedAt);
		IntervalBounds bounds = new IntervalBounds(intervalStart, intervalStart, intervalEnd);

		// Two per-text aggregated rows for same query_hash in ad-hoc (object_id = 0):
		// Text 1: 11 executions (10 regular + 1 failed), total 160,000 us (160 ms), 2 plans
		// Text 2: 2 executions (2 aborted), total 200,000 us (200 ms), 1 plan
		// Total = 360 ms, executions = 13, weighted mean = 360 / 13 ms
		// Best text must be textId=2 (200 ms > 160 ms)
		List<AggregatedTextRow> rows = List.of(
				new AggregatedTextRow("0x0102", 0L, null, null, 1L, null, false, false, true, 2, 11, 160_000.0,
						60_000.0, 70_000.0, 1300.0, 0, 1),
				new AggregatedTextRow("0x0102", 0L, null, null, 2L, "SELECT * FROM dbo.orders WHERE id = 222", false,
						false, true, 1, 2, 200_000.0, 120_000.0, 100_000.0, 1000.0, 2, 0),
				// Resolved module with QUOTED_IDENTIFIER OFF
				new AggregatedTextRow("0x0102", 500L, "dbo", "usp_get_orders", 3L,
						"SELECT * FROM dbo.orders WHERE \"col\" = 'x'", false, false, false, 1, 5, 100_000.0, 25_000.0,
						50_000.0, 200.0, 0, 0),
				// Unresolved (dropped or lacking VIEW DEFINITION) modules stay separate by object_id
				new AggregatedTextRow("0x0102", 901L, null, null, 4L, "SELECT 1", false, false, true, 1, 1, 5_000.0,
						5_000.0, 1_000.0, 10.0, 0, 0),
				new AggregatedTextRow("0x0102", 902L, null, null, 5L, "SELECT 2", false, false, true, 1, 1, 4_000.0,
						4_000.0, 1_000.0, 10.0, 0, 0));

		SlowQueryReport report = SqlServerSlowQueryReader.buildReport(qs, bounds, windowStart, reportedAt,
				new DatabaseIdentity("sqlserver-db:guid:sales", "srv", "sqlserver"), rows,
				SlowQueryReadOptions.defaults());

		assertEquals(SlowQuerySource.QUERY_STORE, report.source());
		assertEquals(SlowQueryAggregation.INTERVAL, report.aggregation());
		assertEquals(intervalStart, report.periodStart());
		assertEquals(reportedAt, report.periodEnd());
		assertFalse(report.complete());
		assertTrue(report.incompleteReasons().stream().anyMatch(s -> s.contains("unresolved modules")));
		assertEquals(4, report.statements().size());

		SlowQueryStatement adhoc = report.statements().getFirst();
		assertEquals("0x0102", adhoc.identifier());
		assertNull(adhoc.module());
		assertEquals(13, adhoc.executions());
		assertEquals(360.0, adhoc.totalTimeMs(), 0.001);
		assertEquals(360.0 / 13.0, adhoc.meanTimeMs(), 0.001);
		assertEquals(120.0, adhoc.maxTimeMs(), 0.001);
		assertEquals(2L, adhoc.abortedExecutions());
		assertEquals(1L, adhoc.failedExecutions());
		assertEquals(2, adhoc.textCount());
		assertEquals(3, adhoc.planCount());
		assertEquals(2300L, adhoc.totalLogicalReads());
		assertEquals(StatementTextStatus.SHOWN, adhoc.textStatus());
		assertFalse(adhoc.maskedText().contains("222"));

		// Module row with quotedIdentifierOn=false: "col" must be masked
		SlowQueryStatement mod = report.statements().get(1);
		assertNotNull(mod.module());
		assertTrue(mod.module().resolved());
		assertEquals("dbo.usp_get_orders", mod.module().displayName());
		assertFalse(mod.maskedText().contains("col"));

		long unresolvedCount = report.statements().stream()
				.filter(s -> s.module() != null && !s.module().resolved()).count();
		assertEquals(2, unresolvedCount);
	}

	@Test
	void startsWindowAtBaselineEndOnlyForTheSameDatabase() {
		DatabaseIdentity db = new DatabaseIdentity("sqlserver-db:guid:sales", "srv", "sqlserver");
		DatabaseIdentity other = new DatabaseIdentity("sqlserver-db:guid2:sales", "srv", "sqlserver");
		Instant now = Instant.parse("2026-12-26T12:00:00Z");
		Instant windowStart = Instant.parse("2026-12-25T12:00:00Z"); // default 24 hours
		Instant recent = Instant.parse("2026-12-26T06:00:00Z");

		assertEquals(windowStart, SqlServerSlowQueryReader.windowStart(SlowQueryReadOptions.defaults(), db, now));
		assertEquals(recent, SqlServerSlowQueryReader.windowStart(withBaseline(recent, db), db, now));
		// A baseline that ended before the window does not extend the window
		assertEquals(windowStart,
				SqlServerSlowQueryReader.windowStart(withBaseline(windowStart.minusSeconds(60), db), db, now));
		assertEquals(windowStart, SqlServerSlowQueryReader.windowStart(withBaseline(recent, other), db, now));
		assertEquals(windowStart, SqlServerSlowQueryReader.windowStart(withBaseline(recent, DatabaseIdentity.UNKNOWN),
				DatabaseIdentity.UNKNOWN, now));
		// Nothing is left when the baseline ends now
		assertThrows(SlowQueryException.class,
				() -> SqlServerSlowQueryReader.windowStart(withBaseline(now, db), db, now));
	}

	private static SlowQueryReadOptions withBaseline(Instant periodEnd, DatabaseIdentity identity) {
		SlowQueryReadOptions d = SlowQueryReadOptions.defaults();
		return new SlowQueryReadOptions(d.window(), d.maxStatements(), d.statementText(), d.statementTimeout(),
				periodEnd, identity);
	}

	@Test
	void marksReadOnlyEncryptedRestrictedAndUnresolvedAsIncomplete() {
		Instant now = Instant.parse("2026-12-26T12:00:00Z");
		QueryStoreOptions qs = new QueryStoreOptions("READ_ONLY", 65536, "ALL", 60, "16.0.1000.6", now);
		IntervalBounds bounds = new IntervalBounds(now.minusSeconds(7200), now.minusSeconds(3600), now);

		List<AggregatedTextRow> rows = List.of(
				// Encrypted module whose text is "** Encrypted Text **" must be ENCRYPTED, never SHOWN
				new AggregatedTextRow("0xaa", 10L, null, null, 1L, "** Encrypted Text **", false, true, true, 1, 1,
						2000.0, 2000.0, 500.0, 10.0, 0, 0),
				new AggregatedTextRow("0xbb", 0L, null, null, 2L, "SELECT 'secret_res'", true, false, true, 1, 1,
						1000.0, 1000.0, 500.0, 10.0, 0, 0));

		SlowQueryReport report = SqlServerSlowQueryReader.buildReport(qs, bounds, now.minusSeconds(3600), now,
				DatabaseIdentity.UNKNOWN, rows, SlowQueryReadOptions.defaults());

		assertFalse(report.complete());
		assertTrue(report.incompleteReasons().stream().anyMatch(s -> s.contains("READ_ONLY")));
		assertTrue(report.incompleteReasons().stream().anyMatch(s -> s.contains("unresolved modules")));
		assertEquals(StatementTextStatus.ENCRYPTED, report.statements().get(0).textStatus());
		assertNull(report.statements().get(0).maskedText());
		assertEquals(StatementTextStatus.RESTRICTED, report.statements().get(1).textStatus());
		assertNull(report.statements().get(1).maskedText());
	}
}
