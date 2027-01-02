/*
 * Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-bigquery.
 */
package dev.sqlapp.data.db.dialect.bigquery.slowquery;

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
import dev.sqlapp.data.db.maintenance.DatabaseIdentity;
import dev.sqlapp.data.db.slowquery.SlowQueryReadOptions;
import dev.sqlapp.data.db.slowquery.SlowQueryReport;
import dev.sqlapp.data.db.slowquery.SlowQuerySource;
import dev.sqlapp.data.db.slowquery.StatementTextMode;
import dev.sqlapp.data.db.slowquery.StatementTextStatus;

class BigQuerySlowQueryReaderTest {

	@Test
	void dialectProvidesBigQuerySlowQueryReader() {
		assertInstanceOf(BigQuerySlowQueryReader.class,
				DialectResolver.getInstance().getDialect("BigQuery", 1, 0).createSlowQueryReader());
	}

	@Test
	void masksLiteralsAndFailsClosedOnAmbiguousGoogleSql() {
		final var masked = BigQuerySlowQueryReader
				.maskQuery("SELECT `id`, name FROM `ds`.`orders` WHERE status = 'OPEN' AND amount > 100");
		assertTrue(masked.maskable());
		assertTrue(masked.maskedText().contains("`ds`.`orders`"));
		assertFalse(masked.maskedText().contains("OPEN"));
		assertFalse(masked.maskedText().contains("100"));

		assertFalse(BigQuerySlowQueryReader.maskQuery("SELECT \"\"\"secret\"\"\"").maskable());
		assertFalse(BigQuerySlowQueryReader.maskQuery("SELECT 1 # comment 'secret'").maskable());
		assertFalse(BigQuerySlowQueryReader.maskQuery("SELECT 'O\\'Brien'").maskable());
	}

	@Test
	void leavesOutScriptJobsButKeepsJobsWithoutStatementType() {
		for (final boolean includeText : new boolean[] { true, false }) {
			// A plain <> would also drop failed jobs whose statement_type is NULL.
			assertTrue(BigQuerySlowQueryReader.jobsQuerySql("us", includeText)
					.contains(" AND statement_type IS DISTINCT FROM 'SCRIPT' "));
		}
	}

	@Test
	void buildsOrderedReportAndHonorsTextModeAndLimit() {
		final DatabaseIdentity id = new DatabaseIdentity("proj-1", "proj-1", "proj-1");
		final Instant end = Instant.parse("2027-01-02T07:00:00Z");
		final Instant start = end.minus(Duration.ofHours(1));
		final List<BigQuerySlowQueryReader.JobRow> rows = List.of(
				new BigQuerySlowQueryReader.JobRow("h_fast", 2, 20.0, 12.0, 0, "SELECT 1"),
				new BigQuerySlowQueryReader.JobRow("h_slow", 3, 150.0, 80.0, 1,
						"SELECT `id` FROM `ds`.`t` WHERE k = 'abc'"),
				new BigQuerySlowQueryReader.JobRow("h_secret", 1, 50.0, 50.0, 0, "SELECT \"\"\"secret\"\"\""));

		final SlowQueryReport masked = BigQuerySlowQueryReader.buildReport(id, start, end, rows,
				new SlowQueryReadOptions(Duration.ofHours(1), 2, StatementTextMode.MASKED, Duration.ofSeconds(30)));
		assertEquals(SlowQuerySource.BIGQUERY_JOBS, masked.source());
		assertFalse(masked.complete());
		assertTrue(masked.truncated());
		assertEquals(3, masked.totalStatementCount());
		assertEquals(2, masked.statements().size());
		assertEquals("h_slow", masked.statements().get(0).identifier());
		assertEquals(StatementTextStatus.SHOWN, masked.statements().get(0).textStatus());
		assertFalse(masked.statements().get(0).maskedText().contains("abc"));
		assertEquals("h_secret", masked.statements().get(1).identifier());
		assertEquals(StatementTextStatus.NOT_MASKABLE, masked.statements().get(1).textStatus());
		assertNull(masked.statements().get(1).maskedText());

		final SlowQueryReport none = BigQuerySlowQueryReader.buildReport(id, start, end, rows,
				new SlowQueryReadOptions(Duration.ofHours(1), 10, StatementTextMode.NONE, Duration.ofSeconds(30)));
		assertEquals(StatementTextStatus.NOT_REQUESTED, none.statements().get(0).textStatus());
		assertNull(none.statements().get(0).maskedText());
	}
}
