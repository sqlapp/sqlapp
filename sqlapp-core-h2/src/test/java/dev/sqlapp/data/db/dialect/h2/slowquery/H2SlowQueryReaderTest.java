/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.h2.slowquery;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.DriverManager;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.maintenance.DatabaseIdentity;
import dev.sqlapp.data.db.slowquery.SlowQueryException;
import dev.sqlapp.data.db.slowquery.SlowQueryReadOptions;
import dev.sqlapp.data.db.slowquery.StatementTextMode;
import dev.sqlapp.data.db.slowquery.StatementTextStatus;

class H2SlowQueryReaderTest {
	private static final SlowQueryReadOptions OPTIONS = SlowQueryReadOptions.defaults();

	@Test
	void addsUpTextsThatDifferInLiterals() throws Exception {
		try (var connection = DriverManager.getConnection("jdbc:h2:mem:slow_query", "SA", "");
				var statement = connection.createStatement()) {
			var reader = DialectResolver.getInstance().getDialect(connection).createSlowQueryReader();
			assertNull(DialectResolver.getInstance().getDialect("H2", 1, 4).createSlowQueryReader());
			statement.execute("CREATE TABLE T (ID INT PRIMARY KEY, V VARCHAR(20))");
			assertTrue(assertThrows(SlowQueryException.class, () -> reader.read(connection, OPTIONS)).getMessage()
					.contains("SET QUERY_STATISTICS TRUE"));
			statement.execute("SET QUERY_STATISTICS TRUE");
			for (int i = 0; i < 3; i++) {
				statement.executeQuery("SELECT V FROM T WHERE V = 'secret" + i + "' /* c" + i + " */");
			}
			statement.execute("CREATE USER READER PASSWORD 'hidden-password'");
			try (var other = DriverManager.getConnection("jdbc:h2:mem:slow_query", "READER", "hidden-password")) {
				assertFalse(reader.read(other, OPTIONS).statements().isEmpty());
			}
			var report = reader.read(connection, OPTIONS);
			var query = report.statements().stream().filter(s -> s.maskedText().startsWith("SELECT V FROM T")).toList();
			assertEquals(1, query.size());
			assertEquals(3, query.getFirst().executions());
			assertEquals(3, query.getFirst().textCount());
			assertTrue(query.getFirst().totalTimeMs() >= query.getFirst().maxTimeMs());
			assertFalse(report.toString().contains("secret"), report.toString());
			assertFalse(report.toString().contains("hidden-password"), report.toString());
			assertFalse(report.toString().contains("INFORMATION_SCHEMA.QUERY_STATISTICS"), report.toString());
			assertNull(report.periodStart());
			assertTrue(report.complete());
			assertTrue(report.databaseIdentity().isComplete());
			assertTrue(report.databaseVersion().startsWith("2."));
			assertThrows(SlowQueryException.class, () -> reader.read(connection,
					new SlowQueryReadOptions(Duration.ofHours(1), 10, StatementTextMode.MASKED, Duration.ofSeconds(5))));
		}
	}

	@Test
	void withholdsTextsThatCannotBeMaskedAndTellsAboutTheLimit() {
		var rows = new java.util.ArrayList<>(List.of(
				new H2SlowQueryReader.StatisticsRow("SELECT 1 // it's\n, 'secret' // isn't", 1, 50, 50),
				new H2SlowQueryReader.StatisticsRow("SELECT 'open", 2, 4, 3),
				new H2SlowQueryReader.StatisticsRow("SELECT $$sec'ret$$, 'http://x', `a` FROM \"T\"", 4, 8, 5)));
		var report = report(rows, OPTIONS);
		assertEquals(2, report.statements().size());
		var withheld = report.statements().getFirst();
		assertEquals(StatementTextStatus.NOT_MASKABLE, withheld.textStatus());
		assertEquals(3, withheld.executions());
		assertEquals(54, withheld.totalTimeMs());
		assertEquals("SELECT ?, ?, `a` FROM \"T\"", report.statements().get(1).maskedText());
		assertEquals(62, report.totalMeasuredTimeMs());
		assertFalse(report.complete());
		assertFalse(report.toString().contains("sec"), report.toString());

		var limited = report(rows, new SlowQueryReadOptions(null, 1, StatementTextMode.NONE, Duration.ofSeconds(5)));
		assertTrue(limited.truncated());
		assertTrue(limited.complete());
		assertNotNull(limited.statements().getFirst().identifier());

		for (int i = 0; i < H2SlowQueryReader.DEFAULT_MAX_ENTRIES; i++) {
			rows.add(new H2SlowQueryReader.StatisticsRow("SELECT A" + i + " FROM T", 1, 1, 1));
		}
		assertTrue(report(rows, OPTIONS).incompleteReasons().getFirst().contains("QUERY_STATISTICS_MAX_ENTRIES"));
	}

	private static dev.sqlapp.data.db.slowquery.SlowQueryReport report(List<H2SlowQueryReader.StatisticsRow> rows,
			SlowQueryReadOptions options) {
		return H2SlowQueryReader.buildReport(new DatabaseIdentity("H2", "mem:x", "X"), "2.5.252", Instant.EPOCH, rows,
				options);
	}
}
