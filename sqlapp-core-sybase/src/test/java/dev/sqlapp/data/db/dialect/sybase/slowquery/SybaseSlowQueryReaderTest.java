/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sybase.slowquery;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.sybase.slowquery.SybaseSlowQueryReader.CachedStatement;
import dev.sqlapp.data.db.dialect.sybase.slowquery.SybaseSlowQueryReader.Entry;
import dev.sqlapp.data.db.maintenance.DatabaseIdentity;
import dev.sqlapp.data.db.slowquery.SlowQueryException;
import dev.sqlapp.data.db.slowquery.SlowQueryReadOptions;
import dev.sqlapp.data.db.slowquery.SlowQueryReport;
import dev.sqlapp.data.db.slowquery.StatementTextMode;
import dev.sqlapp.data.db.slowquery.StatementTextStatus;

class SybaseSlowQueryReaderTest {
	private static final Instant CACHED = Instant.parse("2027-01-01T00:00:00Z");

	@Test
	void addsUpStatementsWithoutTheirLiterals() {
		var report = report(StatementTextMode.MASKED, 10, row(1, 3, 30, "select v from t where v = 'secret'", false),
				row(2, 1, 50, "select v from t where v = 'other'", false),
				row(3, 2, 10, "select v from t where i = @@@V0_INT(@@@V0_INT INT)", false),
				row(4, 1, 900, "select * from master..monCachedStatement", false));
		assertEquals(2, report.statements().size());
		var first = report.statements().getFirst();
		assertEquals(4, first.executions());
		assertEquals(80, first.totalTimeMs());
		assertEquals(20, first.meanTimeMs());
		assertEquals(50, first.maxTimeMs());
		assertEquals(8, first.totalCpuTimeMs());
		assertEquals(40, first.totalLogicalReads());
		assertEquals(2, first.textCount());
		assertEquals(CACHED, first.statsSince());
		assertFalse(first.maskedText().contains("secret"));
		assertEquals("select v from t where i = @@@V0_INT", report.statements().getLast().maskedText());
		assertTrue(report.incompleteReasons().isEmpty());
	}

	@Test
	void hidesDoubleQuotedStringsUnlessTheyAreIdentifiers() {
		var report = report(StatementTextMode.MASKED, 10, row(1, 1, 2, "select v from t where v = \"secret\"", false),
				row(2, 1, 1, "select \"v\" from t", true));
		assertFalse(report.statements().getFirst().maskedText().contains("secret"));
		assertTrue(report.statements().getLast().maskedText().contains("\"v\""));
	}

	@Test
	void tellsAboutMissingTexts() {
		var report = report(StatementTextMode.MASKED, 1, row(-1, 1, 2, null, false), row(5, 1, 1, "select 'a", false));
		assertEquals("hashkey:4294967295", report.statements().getFirst().identifier());
		assertEquals(StatementTextStatus.DISCARDED, report.statements().getFirst().textStatus());
		assertTrue(report.truncated());
		assertEquals(1, report.incompleteReasons().size());
		var none = report(StatementTextMode.NONE, 1, row(1, 1, 2, "select 1", false));
		assertNull(none.statements().getFirst().maskedText());
	}

	@Test
	void settingsAndDialect() {
		assertDoesNotThrow(() -> SybaseSlowQueryReader.checkSettings(Map.of("enable monitoring", 1)));
		var error = assertThrows(SlowQueryException.class, () -> SybaseSlowQueryReader
				.checkSettings(Map.of("enable monitoring", 0, "enable stmt cache monitoring", 1, "statement cache size", 0)));
		assertTrue(error.getMessage().contains("'enable monitoring', 1; sp_configure 'statement cache size'"),
				error.getMessage());
		assertInstanceOf(SybaseSlowQueryReader.class, DialectResolver.getInstance()
				.getDialect("Adaptive Server Enterprise", 16, 0).createSlowQueryReader());
	}

	private static CachedStatement row(int hashkey, long executions, long elapsed, String text, boolean quoted) {
		return new CachedStatement(hashkey, executions, elapsed, elapsed, elapsed / 10, 10 * executions, quoted, CACHED, text);
	}

	private static SlowQueryReport report(StatementTextMode mode, int max, CachedStatement... rows) {
		var entries = new LinkedHashMap<String, Entry>();
		List.of(rows).forEach(row -> SybaseSlowQueryReader.add(entries, row));
		return SybaseSlowQueryReader.buildReport(new DatabaseIdentity("sybase:s", "1", "db"), "16", CACHED, entries,
				new SlowQueryReadOptions(null, max, mode, Duration.ofSeconds(30)));
	}
}
