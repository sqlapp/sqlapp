/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.opengauss.slowquery;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.opengauss.OpenGaussA;
import dev.sqlapp.data.db.dialect.opengauss.OpenGaussB;
import dev.sqlapp.data.db.dialect.opengauss.slowquery.OpenGaussSlowQueryReader.Server;
import dev.sqlapp.data.db.dialect.opengauss.slowquery.OpenGaussSlowQueryReader.UniqueSql;
import dev.sqlapp.data.db.maintenance.DatabaseIdentity;
import dev.sqlapp.data.db.slowquery.SlowQueryComparator;
import dev.sqlapp.data.db.slowquery.SlowQueryComparisonOptions;
import dev.sqlapp.data.db.slowquery.SlowQueryException;
import dev.sqlapp.data.db.slowquery.SlowQueryReadOptions;
import dev.sqlapp.data.db.slowquery.StatementTextMode;
import dev.sqlapp.data.db.slowquery.StatementTextStatus;

class OpenGaussSlowQueryReaderTest {
	private static final Instant START = Instant.parse("2026-12-31T00:00:00Z");
	private static final Instant BASELINE = Instant.parse("2027-01-01T00:00:00Z");
	private static final Instant NOW = Instant.parse("2027-01-01T12:00:00Z");
	private static final SlowQueryReadOptions DEFAULTS = SlowQueryReadOptions.defaults();

	@Test
	void everyReleaseAndModeIsSupported() {
		for (int major : new int[] { 5, 6, 7 }) {
			assertInstanceOf(OpenGaussSlowQueryReader.class,
					DialectResolver.getInstance().getDialect("openGauss", major, 0, 0).createSlowQueryReader());
		}
		assertInstanceOf(OpenGaussSlowQueryReader.class, new OpenGaussA(7, 0, 0).createSlowQueryReader());
		assertInstanceOf(OpenGaussSlowQueryReader.class, new OpenGaussB(7, 0, 0).createSlowQueryReader());
	}

	@Test
	void parsesVersionAndSettings() {
		assertEquals("7.0.0-RC3", OpenGaussSlowQueryReader.version("(openGauss 7.0.0-RC3 build 01b7e318) compiled"));
		assertNull(OpenGaussSlowQueryReader.version("PostgreSQL 9.2.4"));
		assertDoesNotThrow(() -> OpenGaussSlowQueryReader.requireTracking("on", 100));
		assertTrue(assertThrows(SlowQueryException.class, () -> OpenGaussSlowQueryReader.requireTracking("off", 100))
				.getMessage().contains("enable_resource_track=on"));
		assertTrue(assertThrows(SlowQueryException.class, () -> OpenGaussSlowQueryReader.requireTracking("on", 0))
				.getMessage().contains("instr_unique_sql_count="));
	}

	@Test
	void masksWhatTheServerLeaves() {
		assertEquals("DO ?", masked("DO $$ BEGIN PERFORM 'SECRET'; END $$", false));
		assertEquals("SELECT \"ID\" FROM `t` WHERE a = $1", masked("SELECT \"ID\" FROM `t` WHERE a = $1", false));
		// A MySQL-compatible database on the server
		assertEquals("SELECT ? FROM `t`", masked("SELECT \"SECRET\" FROM `t`", true));
		assertNull(masked("SELECT \"a\\\"SECRET\" FROM t", true));
		assertNull(masked("SELECT 1 # it's SECRET 'x", true));
	}

	@Test
	void buildsReport() {
		var report = OpenGaussSlowQueryReader.buildReport(server(START, "top"), NOW,
				List.of(row("select id from t where n=?", 4, 6000)), DEFAULTS);
		assertTrue(report.complete());
		assertEquals(8192, report.pageSizeBytes());
		assertEquals(6.0, report.totalMeasuredTimeMs());
		assertEquals(1.5, report.statements().getFirst().meanTimeMs());
		assertEquals(10.0, report.statements().getFirst().meanLogicalReads());
		assertNull(OpenGaussSlowQueryReader.buildReport(server(START, "all"), NOW, List.of(row("select ?", 1, 1)),
				DEFAULTS).totalMeasuredTimeMs(), "nested statements are counted twice");
	}

	@Test
	void fullStatisticsAreIncomplete() {
		var full = new UniqueSql("1", null, 1, 1, 1, 1, 1, 99, 1, 1);
		var options = new SlowQueryReadOptions(null, 10, StatementTextMode.NONE, Duration.ofSeconds(60));
		var report = OpenGaussSlowQueryReader.buildReport(server(START, "top"), NOW, List.of(full), options);
		assertEquals(1, report.incompleteReasons().size());
		assertTrue(report.incompleteReasons().getFirst().contains("instr_unique_sql_count = 100"));
		assertEquals(StatementTextStatus.NOT_REQUESTED, report.statements().getFirst().textStatus());
		assertFalse(OpenGaussSlowQueryReader.statementsSql(false, 10).contains("query,"));
	}

	@Test
	void subtractsTheBaselineUnlessTheServerRestarted() {
		var baseline = OpenGaussSlowQueryReader.buildReport(server(START, "top"), BASELINE,
				List.of(row("select ?", 10, 1000)), DEFAULTS);
		for (var expected : Map.of(START, 20L, BASELINE.plusSeconds(1), 30L).entrySet()) {
			var current = OpenGaussSlowQueryReader.buildReport(server(expected.getKey(), "top"), NOW,
					List.of(row("select ?", 30, 5000)), DEFAULTS);
			var compared = SlowQueryComparator.compare(baseline, current, SlowQueryComparisonOptions.defaults())
					.statements().getFirst();
			assertEquals(expected.getValue(), compared.currentExecutions());
			assertEquals(expected.getValue() == 30L, compared.resetOccurred());
			assertEquals(expected.getValue() == 20L, compared.estimate());
		}
	}

	private static String masked(String text, boolean mysqlCompatible) {
		return OpenGaussSlowQueryReader.mask(text, mysqlCompatible).maskedText();
	}

	private static Server server(Instant started, String trackType) {
		return new Server(new DatabaseIdentity("1", "2", "test"), "7.0.0", started, 100, trackType, 8192, false);
	}

	private static UniqueSql row(String text, long executions, long micros) {
		return new UniqueSql("42", text, executions, micros, micros, micros, executions * 10, 5, 1, micros);
	}
}
