/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.oceanbase.mysql.slowquery;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.slowquery.SlowQueryAggregation;
import dev.sqlapp.data.db.slowquery.SlowQueryException;
import dev.sqlapp.data.db.slowquery.SlowQueryReadOptions;
import dev.sqlapp.data.db.slowquery.SlowQuerySource;
import dev.sqlapp.data.db.slowquery.StatementTextMode;
import dev.sqlapp.data.db.slowquery.StatementTextStatus;

class OceanBaseMySqlSlowQueryReaderTest {

	@Test
	void statementsSqlOmitsQueryTextWhenNotRequested() {
		assertTrue(OceanBaseMySqlSlowQueryReader.statementsSql(true).contains("MAX(QUERY_SQL)"));
		assertFalse(OceanBaseMySqlSlowQueryReader.statementsSql(false).contains("QUERY_SQL"));
		assertTrue(OceanBaseMySqlSlowQueryReader.statementsSql(true).contains("oceanbase.GV$OB_SQL_AUDIT"));
	}

	@Test
	void buildsSortedMaskedIncompleteReportFromAuditRows() {
		var settings = new OceanBaseMySqlSlowQueryReader.Settings("appdb", "obcluster", "test",
				"OceanBase_CE 4.3.5.6");
		Instant t1 = Instant.parse("2026-12-26T00:00:00Z");
		Instant t2 = Instant.parse("2026-12-26T00:05:00Z");
		Instant now = Instant.parse("2026-12-26T00:10:00Z");
		var rows = List.of(
				new OceanBaseMySqlSlowQueryReader.AuditRow("id_fast", "SELECT * FROM t WHERE id = 42", 2, 10.0, 6.0,
						8.0, 0, t2),
				new OceanBaseMySqlSlowQueryReader.AuditRow("id_slow", "SELECT * FROM orders WHERE code = 'secret'", 4,
						80.0, 30.0, 70.0, 1, t1));
		var report = OceanBaseMySqlSlowQueryReader.buildReport(settings, now, rows,
				new SlowQueryReadOptions(null, 10, StatementTextMode.MASKED, Duration.ofSeconds(30)));

		assertEquals("OceanBase MySQL", report.databaseProduct());
		assertEquals(SlowQuerySource.OB_SQL_AUDIT, report.source());
		assertEquals(SlowQueryAggregation.CUMULATIVE, report.aggregation());
		assertEquals(t1, report.periodStart());
		assertEquals(now, report.periodEnd());
		assertFalse(report.complete());
		assertTrue(report.incompleteReasons().getFirst().contains("ring buffer"));
		assertEquals(2, report.totalStatementCount());
		assertEquals(90.0, report.totalMeasuredTimeMs(), 0.001);
		assertEquals("id_slow", report.statements().getFirst().identifier());
		assertEquals(StatementTextStatus.SHOWN, report.statements().getFirst().textStatus());
		assertFalse(report.statements().getFirst().maskedText().contains("secret"),
				report.statements().getFirst().maskedText());
		assertEquals(1L, report.statements().getFirst().failedExecutions());

		var noText = OceanBaseMySqlSlowQueryReader.buildReport(settings, now, rows,
				new SlowQueryReadOptions(null, 1, StatementTextMode.NONE, Duration.ofSeconds(30)));
		assertTrue(noText.truncated());
		assertEquals(1, noText.statements().size());
		assertEquals(StatementTextStatus.NOT_REQUESTED, noText.statements().getFirst().textStatus());
		assertNull(noText.statements().getFirst().maskedText());
	}

	@Test
	void rejectsWindowOption() {
		var reader = new OceanBaseMySqlSlowQueryReader();
		var options = new SlowQueryReadOptions(Duration.ofMinutes(15), 10, StatementTextMode.MASKED,
				Duration.ofSeconds(30));
		assertThrows(SlowQueryException.class, () -> reader.read(
				(java.sql.Connection) java.lang.reflect.Proxy.newProxyInstance(
						java.sql.Connection.class.getClassLoader(), new Class<?>[] { java.sql.Connection.class },
						(p, m, a) -> null),
				options));
	}
}
