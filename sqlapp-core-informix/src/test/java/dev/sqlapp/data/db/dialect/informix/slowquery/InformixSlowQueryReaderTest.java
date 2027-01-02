/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.informix.slowquery;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.informix.slowquery.InformixSlowQueryReader.Entry;
import dev.sqlapp.data.db.dialect.informix.slowquery.InformixSlowQueryReader.Source;
import dev.sqlapp.data.db.dialect.informix.slowquery.InformixSlowQueryReader.TraceRow;
import dev.sqlapp.data.db.maintenance.DatabaseIdentity;
import dev.sqlapp.data.db.slowquery.SlowQueryReadOptions;
import dev.sqlapp.data.db.slowquery.SlowQueryReport;
import dev.sqlapp.data.db.slowquery.StatementTextMode;
import dev.sqlapp.data.db.slowquery.StatementTextStatus;

class InformixSlowQueryReaderTest {
	private static final Instant START = Instant.parse("2027-01-01T00:00:00Z");
	private static final Instant END = Instant.parse("2027-01-02T00:00:00Z");
	private static final DatabaseIdentity IDENTITY = new DatabaseIdentity("informix:h:s:db", "db", "db");

	@Test
	void addsUpStatementsWithoutTheirLiterals() {
		var report = report(new Source("14.10", IDENTITY, false, START, 1000, null), StatementTextMode.MASKED, 10,
				row("SELECT * FROM t WHERE v = 'secret1'", 0.5, false), row("SELECT * FROM t WHERE v = \"secret2\"", 1.5, true),
				row("SELECT 1 FROM t", 0.25, false), row("SELECT COUNT(*) FROM sysmaster:syssqltrace", 9, false));
		assertEquals(2, report.statements().size());
		var first = report.statements().getFirst();
		assertEquals(2, first.executions());
		assertEquals(2000, first.totalTimeMs());
		assertEquals(1000, first.meanTimeMs());
		assertEquals(1500, first.maxTimeMs());
		assertEquals(1, first.failedExecutions());
		assertEquals(20, first.totalLogicalReads());
		assertFalse(first.maskedText().contains("secret"), first.maskedText());
		assertEquals(2250, report.totalMeasuredTimeMs());
		assertTrue(report.incompleteReasons().isEmpty());
	}

	@Test
	void withholdsTextsWithBraces() {
		var report = report(new Source("14.10", IDENTITY, false, START, 1000, null), StatementTextMode.MASKED, 10,
				row("SELECT 1 { it's } FROM t WHERE v = 'secret'", 1, false),
				row("SELECT 1 { c } FROM t WHERE v = 'secret'", 1, false));
		assertEquals(1, report.statements().size());
		assertEquals(StatementTextStatus.NOT_MASKABLE, report.statements().getFirst().textStatus());
		assertNull(report.statements().getFirst().maskedText());
	}

	@Test
	void tellsWhatIsMissing() {
		var report = report(new Source("14.10", IDENTITY, true, START.plusSeconds(1), 3, START.plusSeconds(2)),
				StatementTextMode.NONE, 1, new TraceRow("SELECT a", 50, 1, false, 0), row("SELECT b", 2, false));
		assertEquals(4, report.incompleteReasons().size(), report.incompleteReasons().toString());
		assertTrue(report.truncated());
		assertNull(report.statements().getFirst().maskedText());
	}

	@Test
	void sqlAndDialect() {
		String sql = InformixSlowQueryReader.traceSql(7, START.plusMillis(1), END);
		assertTrue(sql.endsWith("WHERE sql_dbspartnum = 7 AND sql_finishtime >= " + (START.getEpochSecond() + 1)
				+ " AND sql_finishtime < " + END.getEpochSecond()), sql);
		assertInstanceOf(InformixSlowQueryReader.class,
				DialectResolver.getInstance().getDialect("Informix Dynamic Server", 14, 10).createSlowQueryReader());
	}

	private static TraceRow row(String text, double seconds, boolean failed) {
		return new TraceRow(text, text.length(), seconds, failed, 10);
	}

	private static SlowQueryReport report(Source source, StatementTextMode mode, int max, TraceRow... rows) {
		var entries = new LinkedHashMap<String, Entry>();
		List.of(rows).forEach(row -> InformixSlowQueryReader.add(entries, row));
		return InformixSlowQueryReader.buildReport(source, START, END, entries,
				new SlowQueryReadOptions(null, max, mode, Duration.ofSeconds(30)));
	}
}
