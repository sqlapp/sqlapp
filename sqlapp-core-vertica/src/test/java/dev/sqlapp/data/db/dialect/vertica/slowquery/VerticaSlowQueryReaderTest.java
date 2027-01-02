/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.vertica.slowquery;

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
import dev.sqlapp.data.db.dialect.vertica.slowquery.VerticaSlowQueryReader.RequestRow;
import dev.sqlapp.data.db.dialect.vertica.slowquery.VerticaSlowQueryReader.Source;
import dev.sqlapp.data.db.maintenance.DatabaseIdentity;
import dev.sqlapp.data.db.slowquery.SlowQueryReadOptions;
import dev.sqlapp.data.db.slowquery.StatementTextMode;
import dev.sqlapp.data.db.slowquery.StatementTextStatus;

class VerticaSlowQueryReaderTest {
	private static final Instant START = Instant.parse("2027-01-01T00:00:00Z");
	private static final Instant END = Instant.parse("2027-01-02T00:00:00.123Z");
	private static final DatabaseIdentity IDENTITY = new DatabaseIdentity("vertica:n1", "c", "db");

	@Test
	void addsUpDigests() {
		var rows = List.of(new RequestRow("7", 4, 10_000, 9_000, 1, "SELECT 'secret' FROM t", 2, 11_000),
				new RequestRow("8", 1, 1_000, 1_000, 0, "SELECT 'a\\' FROM t", 2, 11_000));
		var report = VerticaSlowQueryReader.buildReport(new Source("v25", IDENTITY, true, START), START, END, rows,
				options(StatementTextMode.MASKED, 10));
		var first = report.statements().getFirst();
		assertEquals("7", first.identifier());
		assertEquals(2.5, first.meanTimeMs());
		assertEquals(9.0, first.maxTimeMs());
		assertEquals(1, first.failedExecutions());
		assertFalse(first.maskedText().contains("secret"));
		assertEquals(StatementTextStatus.NOT_MASKABLE, report.statements().getLast().textStatus());
		assertFalse(report.truncated());
		assertEquals(1, report.incompleteReasons().size());
	}

	@Test
	void tellsWhatIsMissing() {
		var rows = List.of(new RequestRow(null, 3, 5_000, 4_000, 0, null, 2, 11_000),
				new RequestRow("7", 4, 10_000, 9_000, 0, null, 2, 11_000),
				new RequestRow("8", 1, 1_000, 1_000, 0, null, 2, 11_000));
		var report = VerticaSlowQueryReader.buildReport(new Source("v25", IDENTITY, false, END), START, END, rows,
				options(StatementTextMode.NONE, 1));
		assertEquals(1, report.statements().size());
		assertTrue(report.truncated());
		assertNull(report.statements().getFirst().maskedText());
		assertEquals(3, report.incompleteReasons().size());
	}

	@Test
	void sqlAndDialect() {
		String sql = VerticaSlowQueryReader.requestsSql(true, START, END, 10);
		assertTrue(sql.contains("c.time >= TIMESTAMPTZ '2027-01-01 00:00:00.000000+00' "
				+ "AND c.time < TIMESTAMPTZ '2027-01-02 00:00:00.123000+00'"), sql);
		assertTrue(sql.endsWith("LIMIT 11"), sql);
		assertFalse(VerticaSlowQueryReader.requestsSql(false, START, END, 10).contains("i.request)"));
		assertInstanceOf(VerticaSlowQueryReader.class,
				DialectResolver.getInstance().getDialect("Vertica Database", 25, 1, 0).createSlowQueryReader());
	}

	private static SlowQueryReadOptions options(StatementTextMode mode, int max) {
		return new SlowQueryReadOptions(null, max, mode, Duration.ofSeconds(30));
	}
}
