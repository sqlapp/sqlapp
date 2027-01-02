/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.clickhouse.slowquery;

import static org.junit.jupiter.api.Assertions.*;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.maintenance.DatabaseIdentity;
import dev.sqlapp.data.db.slowquery.*;

class ClickHouseSlowQueryReaderTest {
	private static final DatabaseIdentity ID = new DatabaseIdentity("server", "uuid", "db");
	private static final Instant END = Instant.parse("2027-01-02T00:00:00Z");

	@Test
	void emitsOnlyMaskedRepresentativesAndNoneDoesNotRequestSql() {
		var rows = List.of(new ClickHouseSlowQueryReader.LogRow("1", 2, 20, 10, 0, "SELECT 'private-value', 123"),
				new ClickHouseSlowQueryReader.LogRow("2", 1, 5, 5, 0, "INSERT INTO t FORMAT CSV\nprivate-value"));
		var report = ClickHouseSlowQueryReader.buildReport(ID, "24.8", END.minusSeconds(60), END, rows, SlowQueryReadOptions.defaults());
		assertEquals(StatementTextStatus.SHOWN, report.statements().getFirst().textStatus());
		assertFalse(report.statements().getFirst().maskedText().contains("private-value"));
		assertEquals(StatementTextStatus.NOT_MASKABLE, report.statements().getLast().textStatus());
		assertNull(report.statements().getLast().maskedText());
		var noText = ClickHouseSlowQueryReader.buildReport(ID, "24.8", END.minusSeconds(60), END, rows,
				new SlowQueryReadOptions(null, 10, StatementTextMode.NONE, Duration.ofSeconds(1)));
		assertTrue(noText.statements().stream().allMatch(s -> s.textStatus() == StatementTextStatus.NOT_REQUESTED && s.maskedText() == null));
	}

	@Test
	void resolvesTheBaselineAndRejectsOlderServers() {
		assertInstanceOf(ClickHouseSlowQueryReader.class,
				DialectResolver.getInstance().getDialect("ClickHouse", 24, 8, null).createSlowQueryReader());
		assertThrows(UnsupportedOperationException.class,
				() -> DialectResolver.getInstance().getDialect("ClickHouse", 24, 7, null));
	}

	@Test
	void reportsMillisecondsFailuresUnknownMetricsAndTotalsBeforeTruncation() {
		var options = new SlowQueryReadOptions(null, 1, StatementTextMode.MASKED, Duration.ofSeconds(5));
		var report = ClickHouseSlowQueryReader.buildReport(ID, "24.8", END.minusSeconds(60), END, List.of(
				new ClickHouseSlowQueryReader.LogRow("18446744073709551615", 2, 120, 100, 1),
				new ClickHouseSlowQueryReader.LogRow("2", 3, 90, 50, 0)), options);
		assertEquals(SlowQuerySource.CLICKHOUSE_QUERY_LOG, report.source());
		assertEquals(SlowQueryAggregation.INTERVAL, report.aggregation());
		assertFalse(report.complete());
		assertTrue(report.truncated());
		assertEquals(2, report.totalStatementCount());
		assertEquals(210, report.totalMeasuredTimeMs());
		var first = report.statements().getFirst();
		assertEquals("18446744073709551615", first.identifier());
		assertEquals(60, first.meanTimeMs());
		assertEquals(1L, first.failedExecutions());
		assertNull(first.totalLogicalReads());
		assertNull(first.totalCpuTimeMs());
		assertNull(first.maskedText());
		assertEquals(StatementTextStatus.NOT_MASKABLE, first.textStatus());
		assertFalse(ClickHouseSlowQueryReader.sql(false).contains("argMax(query"));
		assertTrue(ClickHouseSlowQueryReader.sql(true).contains("argMax(query"));
	}

	@Test
	void baselineBoundsApplyOnlyToTheSameDatabase() {
		var options = new SlowQueryReadOptions(Duration.ofHours(1), 5, StatementTextMode.NONE,
				Duration.ofSeconds(1), END.minusSeconds(30), ID);
		assertEquals(END.minusSeconds(30), ClickHouseSlowQueryReader.intervalStart(ID, END, options));
		assertEquals(END.minusSeconds(30).plusMillis(1), ClickHouseSlowQueryReader.intervalStart(ID, END,
				new SlowQueryReadOptions(null, 5, StatementTextMode.NONE, Duration.ofSeconds(1),
						END.minusSeconds(30).plusNanos(1), ID)));
		assertEquals(END.minusSeconds(3600), ClickHouseSlowQueryReader.intervalStart(DatabaseIdentity.UNKNOWN, END, options));
		assertThrows(SlowQueryException.class, () -> ClickHouseSlowQueryReader.intervalStart(ID, END,
				new SlowQueryReadOptions(null, 5, StatementTextMode.NONE, Duration.ofSeconds(1), END.plusSeconds(1), ID)));
		var empty = ClickHouseSlowQueryReader.buildReport(ID, "24.8", END.minusSeconds(60), END, List.of(), options);
		assertTrue(empty.statements().isEmpty());
		assertFalse(empty.complete(), "Empty/disabled logging must not imply a complete zero workload");
	}
}
