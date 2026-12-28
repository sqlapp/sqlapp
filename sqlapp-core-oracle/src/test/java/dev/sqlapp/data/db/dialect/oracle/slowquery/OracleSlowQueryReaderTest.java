/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.oracle.slowquery;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.oracle.slowquery.OracleSlowQueryReader.CursorRow;
import dev.sqlapp.data.db.dialect.oracle.slowquery.OracleSlowQueryReader.Database;
import dev.sqlapp.data.db.maintenance.DatabaseIdentity;
import dev.sqlapp.data.db.slowquery.SlowQueryComparator;
import dev.sqlapp.data.db.slowquery.SlowQueryComparisonOptions;
import dev.sqlapp.data.db.slowquery.SlowQueryReadOptions;
import dev.sqlapp.data.db.slowquery.SlowQueryReport;
import dev.sqlapp.data.db.slowquery.SlowQueryStatement;
import dev.sqlapp.data.db.slowquery.SlowQueryStatementComparison;
import dev.sqlapp.data.db.slowquery.StatementTextMode;
import dev.sqlapp.data.db.slowquery.StatementTextStatus;

class OracleSlowQueryReaderTest {

	/** Local time of the server is nine hours ahead of UTC. */
	private static final long OFFSET = -9 * 3600L;
	private static final Instant START = Instant.parse("2026-12-25T00:00:00Z");
	private static final Instant BASELINE = Instant.parse("2026-12-26T00:00:00Z");
	private static final Instant NOW = Instant.parse("2026-12-26T12:00:00Z");

	@Test
	void supportedVersions() {
		for (int[] version : new int[][] { { 12, 1 }, { 12, 2 }, { 18, 0 }, { 19, 0 }, { 21, 0 }, { 23, 0 }, { 23, 26 } }) {
			assertInstanceOf(OracleSlowQueryReader.class, DialectResolver.getInstance()
					.getDialect("Oracle", version[0], version[1], null).createSlowQueryReader());
		}
		assertNull(DialectResolver.getInstance().getDialect("Oracle", 11, 2, null).createSlowQueryReader());
	}

	@Test
	void readsNoViewOfTheDiagnosticsPack() {
		for (boolean text : new boolean[] { true, false }) {
			for (boolean lastUser : new boolean[] { true, false }) {
				String sql = OracleSlowQueryReader.statementsSql(text, lastUser);
				assertFalse(sql.contains("DBA_HIST") || sql.contains("ACTIVE_SESSION_HISTORY"));
				assertEquals(text, sql.contains("SQL_FULLTEXT"));
				assertEquals(lastUser, sql.contains("LAST_EXEC_USER_ID"));
			}
		}
	}

	@Test
	void buildsReport() {
		SlowQueryReport report = report(false, NOW, SlowQueryReadOptions.defaults(),
				row("77", "a1", "SELECT id FROM t WHERE note = q'[SECRET]'", 4, 8000, START, 3),
				row("b2", "b2", null, 1, 5000, START, 3));
		assertTrue(report.truncated());
		assertEquals(3, report.totalStatementCount());
		assertNull(report.totalMeasuredTimeMs());
		assertEquals(START, report.periodStart());
		assertFalse(report.complete(), "one text is missing");

		SlowQueryStatement first = report.statements().getFirst();
		assertEquals("77", first.identifier());
		assertEquals("a1", first.sqlId());
		assertEquals("APP", first.schema());
		assertEquals("SELECT id FROM t WHERE note = ?", first.maskedText());
		assertEquals(8.0, first.totalTimeMs(), 0.0001);
		assertEquals(2.0, first.meanTimeMs(), 0.0001);
		assertEquals(1.0, first.meanCpuTimeMs(), 0.0001);
		assertEquals(10.0, first.meanLogicalReads(), 0.0001);
		assertEquals(START, first.statsSince());
		assertNull(first.maxTimeMs());
		assertEquals(StatementTextStatus.DISCARDED, report.statements().getLast().textStatus());
	}

	@Test
	void statementWithoutCursorHasNoStartAndNoSchema() {
		CursorRow gone = new CursorRow("77", "a1", "SELECT 1 FROM t", 30, 50_000, 0, 300, 1, 1, null, null, 1, 1);
		SlowQueryReport report = report(false, NOW, SlowQueryReadOptions.defaults(), gone);
		assertNull(report.statements().getFirst().statsSince());
		assertNull(report.statements().getFirst().schema());
		assertTrue(report.sourceDetails().get("statementsWithUnknownSchema").toString().startsWith("1 "));
		assertTrue(report.complete());

		SlowQueryReport baseline = report(false, BASELINE, SlowQueryReadOptions.defaults(),
				row("77", "a1", "SELECT 1 FROM t", 10, 10_000, START, 1));
		assertFalse(baseline.sourceDetails().containsKey("statementsWithUnknownSchema"));
		SlowQueryStatementComparison grown = compare(baseline, gone);
		assertEquals(20L, grown.currentExecutions());
		assertTrue(grown.estimate());
	}

	@Test
	void namesTheSchemas() {
		assertNull(OracleSlowQueryReader.schema(0, null, null));
		assertEquals("APP", OracleSlowQueryReader.schema(1, "APP", "APP"));
		assertEquals("APP, SHOP", OracleSlowQueryReader.schema(2, "APP", "SHOP"));
		assertEquals("APP, SHOP and 3 more", OracleSlowQueryReader.schema(5, "APP", "SHOP"));
	}

	@Test
	void clusterIsIncompleteAndTextCanBeOmitted() {
		SlowQueryReadOptions options = new SlowQueryReadOptions(null, 10, StatementTextMode.NONE, Duration.ofSeconds(60));
		SlowQueryReport report = report(true, NOW, options, row("77", "a1", null, 1, 1000, START, 1));
		assertEquals(StatementTextStatus.NOT_REQUESTED, report.statements().getFirst().textStatus());
		assertEquals(1, report.incompleteReasons().size());
		assertTrue(report.incompleteReasons().getFirst().contains("RAC"));
		assertTrue(report(false, NOW, options).complete());
	}

	@Test
	void comparesWithEstimatesAndReloads() {
		SlowQueryReport baseline = report(false, BASELINE, SlowQueryReadOptions.defaults(),
				row("77", "a1", "SELECT 1 FROM t", 10, 10_000, START, 1));

		SlowQueryStatementComparison grown = compare(baseline, row("77", "a1", "SELECT 1 FROM t", 30, 50_000, START, 1));
		assertEquals(20L, grown.currentExecutions());
		assertTrue(grown.estimate());
		assertFalse(grown.resetOccurred());

		// More executions than in the baseline, so only the load time shows the restart
		SlowQueryStatementComparison reloaded = compare(baseline,
				row("77", "a1", "SELECT 1 FROM t", 30, 50_000, BASELINE.plusSeconds(60), 1));
		assertEquals(30L, reloaded.currentExecutions());
		assertTrue(reloaded.resetOccurred());
		assertFalse(reloaded.estimate());
	}

	private static SlowQueryStatementComparison compare(SlowQueryReport baseline, CursorRow row) {
		return SlowQueryComparator.compare(baseline, report(false, NOW, SlowQueryReadOptions.defaults(), row),
				SlowQueryComparisonOptions.defaults()).statements().getFirst();
	}

	private static SlowQueryReport report(boolean cluster, Instant at, SlowQueryReadOptions options, CursorRow... rows) {
		return OracleSlowQueryReader.buildReport(new Database(new DatabaseIdentity("oracle:1:DB:1", "2", "PDB1"),
				"19.0.0.0.0", "DB1", cluster, local(START), 8192), at, OFFSET, List.of(rows), options);
	}

	private static CursorRow row(String id, String sqlId, String text, long executions, long micros, Instant since,
			int count) {
		return new CursorRow(id, sqlId, text, executions, micros, micros / 2, executions * 10, 1, 1, local(since),
				"APP", count, 0);
	}

	private static long local(Instant instant) {
		return instant.getEpochSecond() - OFFSET;
	}
}
