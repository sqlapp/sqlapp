/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.dbtest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.UUID;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MatchersTest {

	/** 03:04:05 on the next day in a zone that is probably not the one of the computer. */
	private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-01-01T13:19:05.250Z"),
			ZoneId.of("Pacific/Chatham"));

	@TempDir
	Path directory;

	private Connection keepAlive;
	private DbTest db;
	private Files files;

	@BeforeEach
	void open() throws SQLException {
		final JdbcDataSource dataSource = new JdbcDataSource();
		dataSource.setURL("jdbc:h2:mem:" + UUID.randomUUID());
		keepAlive = dataSource.getConnection();
		db = DbTest.of(dataSource).withClock(CLOCK);
		files = new Files(directory);
		execute("CREATE TABLE v (id INT PRIMARY KEY, d DECIMAL(10, 2), f DOUBLE PRECISION, s VARCHAR(20), dt DATE,"
				+ " t TIME, ts TIMESTAMP(3), tz TIMESTAMP(3) WITH TIME ZONE, j JSON, bin VARBINARY(9), b BOOLEAN)");
		execute("INSERT INTO v VALUES (1, 100.25, 0.3, 'U-12', DATE '2026-01-02', TIME '03:04:05',"
				+ " TIMESTAMP '2026-01-02 03:04:06.25', TIMESTAMP WITH TIME ZONE '2026-01-01 13:19:03.25+00:00',"
				+ " JSON '{\"k\": 1}', X'0102', TRUE), (2, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL)");
	}

	@AfterEach
	void close() throws SQLException {
		keepAlive.close();
	}

	private void execute(final String sql) throws SQLException {
		try (var statement = keepAlive.createStatement()) {
			statement.execute(sql);
		}
	}

	private void check(final String column, final String expression) throws Exception {
		check("v:\n  - { id: 1, " + column + ": \"" + expression.replace("\\", "\\\\") + "\" }\n  - { id: 2 }\n");
	}

	private void check(final String yaml) throws Exception {
		final String name = files.write("expected.yml", yaml);
		files.use(() -> {
			db.assertMatches(name);
			return null;
		});
	}

	private String difference(final String column, final String expression) {
		return assertThrows(AssertionError.class, () -> check(column, expression), expression).getMessage();
	}

	private String error(final String column, final String expression) {
		return assertThrows(DataSetException.class, () -> check(column, expression), expression).getMessage();
	}

	@Test
	void notNullAcceptsAnyValue() throws Exception {
		for (final String column : new String[] { "d", "f", "s", "dt", "t", "ts", "tz", "j", "bin", "b" }) {
			check(column, "${notNull()}");
		}
		assertTrue(assertThrows(AssertionError.class, () -> check("v:\n  - { id: 1 }\n  - { id: 2, s: '${notNull()}' }\n"))
				.getMessage().contains("ID=2  S: expected not null but was null"));
	}

	@Test
	void matchesTheWholeText() throws Exception {
		check("s", "${matches('U-\\\\d+')}");
		check("d", "${matches('100[.]25')}");
		assertTrue(difference("s", "${matches('U')}").contains("S: expected a match of U but was \"U-12\""));
		assertThrows(AssertionError.class, () -> check("v:\n  - { id: 1 }\n  - { id: 2, s: \"${matches('.*')}\" }\n"));
	}

	@Test
	void nearAcceptsATolerance() throws Exception {
		check("d", "${near(100, 0.25)}");
		check("f", "${near(0.1 + 0.2, 0.000001)}");
		check("ts", "${near(now, '1s')}");
		check("ts", "${near('2026-01-02T03:04:05', '2s')}");
		check("tz", "${near(now, 'PT2S')}");
		check("dt", "${near(today.plusDays(1), '1d')}");
		check("t", "${near(now, '250ms')}");
		assertTrue(difference("d", "${near(100, 0.24)}").contains("D: expected 100 within 0.24 but was 100.25"));
		assertTrue(difference("ts", "${near(now, '999ms')}").contains("within 999ms but was"));
		difference("tz", "${near(now, '1s')}");
		assertTrue(error("s", "${near(1, 1)}").contains("near needs a number, date or time column"));
		assertTrue(error("ts", "${near(now, 5)}").contains("must be a duration such as"));
		assertTrue(error("d", "${near(1, '5s')}").contains("must be a number"));
	}

	@Test
	void aConditionSeesTheValue() throws Exception {
		check("d", "${value > 100 && value < 101}");
		check("s", "${value.startsWith('U')}");
		check("dt", "${value == today}");
		check("ts", "${value.isAfter(now.toLocalDateTime())}");
		check("tz", "${value.isBefore(now) && value.toLocalDate() == today}");
		check("j", "${value.k == 1}");
		check("bin", "${value.length == 2}");
		assertTrue(difference("d", "${value < 0}").contains("D: expected ${value < 0} but was 100.25"));
		// Null fails most conditions instead of stopping the comparison.
		check("v:\n  - { id: 1 }\n  - { id: 2, s: '${value == null}' }\n");
		assertThrows(AssertionError.class,
				() -> check("v:\n  - { id: 1 }\n  - { id: 2, s: \"${value.startsWith('U')}\" }\n"));
		assertTrue(error("d", "${value + 1}").contains("must be true or false"));
		assertTrue(error("d", "${value.foo()}").contains("Cannot evaluate ${value.foo()}"));
	}

	@Test
	void aConditionOnTheKeyMatchesRowsInAnyOrder() throws Exception {
		check("v:\n  - { id: '${notNull()}', s: null }\n  - { id: '${value > 0}', s: U-12 }\n");
	}

	@Test
	void theClockGivesLocalValuesToColumnsWithoutAZone() throws Exception {
		final String yaml = "v:\n  - { id: 1, dt: '${today}', t: '${now}', ts: '${now}', tz: '${now.minusHours(1)}' }\n";
		final String name = files.write("load.yml", yaml);
		files.use(() -> db.load(name));
		check(yaml);
		check("v:\n  - { id: 1, dt: 2026-01-02, t: '03:04:05', ts: '2026-01-02 03:04:05.25', tz: '2026-01-01T12:19:05.25Z' }\n");
	}

	@Test
	void refusesUnknownNamesAndConditionsWhenLoading() throws Exception {
		assertTrue(error("s", "${notnull()}").contains("notnull"));
		assertTrue(error("s", "${foo}").contains("unknown name foo"));
		final String name = files.write("load.yml", "v:\n  - { id: 1, s: '${notNull()}' }\n");
		assertTrue(assertThrows(DataSetException.class, () -> files.use(() -> db.load(name))).getMessage()
				.contains("only in expected data"));
		assertEquals("a", new Expressions(Clock::systemUTC).evaluate("a", null));
	}
}
