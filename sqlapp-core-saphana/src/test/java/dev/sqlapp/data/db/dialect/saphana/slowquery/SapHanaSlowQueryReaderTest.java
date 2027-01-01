/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.saphana.slowquery;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.saphana.slowquery.SapHanaSlowQueryReader.Database;
import dev.sqlapp.data.db.dialect.saphana.slowquery.SapHanaSlowQueryReader.PlanRow;
import dev.sqlapp.data.db.maintenance.DatabaseIdentity;
import dev.sqlapp.data.db.slowquery.SlowQueryComparator;
import dev.sqlapp.data.db.slowquery.SlowQueryComparisonOptions;
import dev.sqlapp.data.db.slowquery.SlowQueryReadOptions;
import dev.sqlapp.data.db.slowquery.StatementTextMode;
import dev.sqlapp.data.db.slowquery.StatementTextStatus;

class SapHanaSlowQueryReaderTest {
	private static final Instant START = Instant.parse("2026-12-31T00:00:00Z");
	private static final Instant BASELINE = Instant.parse("2027-01-01T00:00:00Z");
	private static final Instant NOW = Instant.parse("2027-01-01T12:00:00Z");
	private static final SlowQueryReadOptions DEFAULTS = SlowQueryReadOptions.defaults();

	@Test
	void supportedOnThePlatformAndNotOnHanaCloud() {
		assertInstanceOf(SapHanaSlowQueryReader.class,
				DialectResolver.getInstance().getDialect("HDB", 2, 0, null).createSlowQueryReader());
		assertNull(DialectResolver.getInstance().getDialect("HDB", 4, 0, null).createSlowQueryReader());
	}

	@Test
	void leavesOutTheTextAndAMissingCpuColumn() {
		var options = new SlowQueryReadOptions(null, 10, StatementTextMode.NONE, Duration.ofSeconds(60));
		String sql = SapHanaSlowQueryReader.statementsSql(false, false, 10);
		assertFalse(sql.contains("STATEMENT_STRING") || sql.contains("CPU_TIME"));
		var report = SapHanaSlowQueryReader.buildReport(database(true), NOW, List.of(row(null, 2, 0, START)), options);
		assertTrue(report.complete());
		assertEquals(StatementTextStatus.NOT_REQUESTED, report.statements().getFirst().textStatus());
		assertNull(report.statements().getFirst().totalCpuTimeMs());
	}

	@Test
	void buildsReportWithMaskedText() {
		var report = SapHanaSlowQueryReader.buildReport(database(false), NOW,
				List.of(row("SELECT 1 /* a /* b */ FROM T#1 WHERE N = N'SECRET'", 4, 6000, START)), DEFAULTS);
		var statement = report.statements().getFirst();
		assertEquals("SELECT ?   FROM T#1 WHERE N = ?", statement.maskedText());
		assertEquals(2.0, statement.meanTimeMs());
		assertEquals(1.5, statement.meanCpuTimeMs());
		assertEquals("APP", statement.schema());
		assertTrue(report.incompleteReasons().getFirst().contains("GRANT CATALOG READ"));
	}

	@Test
	void unknownStartIsSubtractedAsAnEstimate() {
		var baseline = SapHanaSlowQueryReader.buildReport(database(true), BASELINE,
				List.of(row("SELECT 1", 10, 0, START)), DEFAULTS);
		var current = SapHanaSlowQueryReader.buildReport(database(true), NOW, List.of(row("SELECT 1", 30, 0, null)),
				DEFAULTS);
		var compared = SlowQueryComparator.compare(baseline, current, SlowQueryComparisonOptions.defaults())
				.statements().getFirst();
		assertEquals(20L, compared.currentExecutions());
		assertTrue(compared.estimate());
	}

	private static Database database(boolean allUsers) {
		return new Database(new DatabaseIdentity("hana:HXE:host", "created", "HXE"), "2.00.088.00", START, allUsers);
	}

	private static PlanRow row(String text, long executions, long cpuMicros, Instant since) {
		return new PlanRow("abc", text, executions, executions * 2000, 3000, cpuMicros, since, "APP", 1);
	}
}
