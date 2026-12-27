/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.DriverManager;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.OffsetTime;
import java.time.ZoneId;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.schemas.Column;

/** Date and time literals of generated SQL. */
class TemporalLiteralTest {

	private static final LocalDate DATE = LocalDate.of(2026, 1, 2);
	private static final LocalTime TIME = LocalTime.of(3, 4, 5, 123456000);
	private static final LocalDateTime DATE_TIME = LocalDateTime.of(DATE, TIME);
	private static final OffsetDateTime OFFSET = OffsetDateTime.parse("2026-01-02T03:04:05.123456-05:30");

	@Test
	void timeKeepsItsFraction() {
		final Dialect dialect = dialect("PostgreSQL", 18, 0);
		assertEquals("TIME '03:04:05.123456'", literal(dialect, DataType.TIME, TIME));
		assertEquals("TIME '03:04:05'", literal(dialect, DataType.TIME, LocalTime.of(3, 4, 5)));
		assertEquals("TIME '03:04:05.000000001'", literal(dialect, DataType.TIME, "03:04:05.000000001"));
		assertEquals("TIME '03:04:05.123'", literal(dialect, DataType.TIME,
				new java.sql.Time(java.sql.Time.valueOf("03:04:05").getTime() + 123)));
		assertEquals("TIME '03:04:05.123456'", literal(dialect, DataType.TIME, java.sql.Timestamp.valueOf(DATE_TIME)));
		assertEquals("DATE '2026-01-02'", literal(dialect, DataType.DATE, DATE));
	}

	@Test
	void oracle() {
		final Dialect dialect = dialect("Oracle", 19, 0);
		assertEquals("TO_DATE('2026-01-02 03:04:05', 'YYYY-MM-DD HH24:MI:SS')",
				literal(dialect, DataType.DATETIME, DATE_TIME));
		assertEquals("TIMESTAMP '2026-01-02 03:04:05.123456 -05:30'",
				literal(dialect, DataType.TIMESTAMP_WITH_TIMEZONE, OFFSET));
	}

	@Test
	void sqlServer() {
		final Dialect dialect = dialect("Microsoft SQL Server", 16, 0);
		assertEquals("'2026-01-02'", literal(dialect, DataType.DATE, DATE));
		assertEquals("'03:04:05.123456'", literal(dialect, DataType.TIME, TIME));
		assertEquals("{ts '2026-01-02 03:04:05.123'}", literal(dialect, DataType.DATETIME, DATE_TIME));
		assertEquals("'2026-01-02 03:04:05.123456'", literal(dialect, DataType.TIMESTAMP, DATE_TIME));
		assertEquals("'2026-01-02 03:04:05.123456 -05:30'",
				literal(dialect, DataType.TIMESTAMP_WITH_TIMEZONE, OFFSET));
	}

	@Test
	void mySqlWithoutFractionalSeconds() {
		assertEquals("'2026-01-02 03:04:05'",
				literal(dialect("MySQL", 5, 5), DataType.TIMESTAMP, DATE_TIME.withNano(0)));
	}

	/** A Spanner TIMESTAMP is an instant, so the literal must name its zone. */
	@Test
	void spannerWritesUtc() {
		final Dialect dialect = dialect("Google Cloud Spanner", 1, 0);
		assertEquals("'2026-01-02T08:34:05.123456Z'", literal(dialect, DataType.TIMESTAMP, OFFSET));
		assertEquals("'" + DATE_TIME.atZone(ZoneId.systemDefault()).toInstant() + "'",
				literal(dialect, DataType.TIMESTAMP, DATE_TIME));
	}

	/** Like a bind value, a value with an offset becomes local in the JVM zone. */
	@Test
	void columnWithoutZoneUsesTheDefaultZone() {
		final LocalDateTime local = OFFSET.atZoneSameInstant(ZoneId.systemDefault()).toLocalDateTime();
		assertEquals("'" + local.toString().replace('T', ' ') + "'",
				literal(dialect("MySQL", 8, 4), DataType.TIMESTAMP, OFFSET));
	}

	@Test
	void hsqldb() throws Exception {
		insert("jdbc:hsqldb:mem:temporal", "TIME(6)", DataType.TIME, TIME);
		insert("jdbc:hsqldb:mem:temporal", "DATE", DataType.DATE, DATE);
		insert("jdbc:hsqldb:mem:temporal", "TIMESTAMP(6)", DataType.TIMESTAMP, DATE_TIME);
		insert("jdbc:hsqldb:mem:temporal", "TIMESTAMP(6) WITH TIME ZONE", DataType.TIMESTAMP_WITH_TIMEZONE, OFFSET);
		insert("jdbc:hsqldb:mem:temporal", "TIME(6) WITH TIME ZONE", DataType.TIME_WITH_TIMEZONE,
				OFFSET.toOffsetTime());
	}

	@Test
	void duckDb() throws Exception {
		insert("jdbc:duckdb:", "TIME", DataType.TIME, TIME);
		insert("jdbc:duckdb:", "DATE", DataType.DATE, DATE);
		insert("jdbc:duckdb:", "TIMESTAMP", DataType.TIMESTAMP, DATE_TIME);
		insert("jdbc:duckdb:", "TIMESTAMPTZ", DataType.TIMESTAMP_WITH_TIMEZONE, OFFSET);
	}

	private static void insert(final String url, final String type, final DataType dataType, final Object value)
			throws Exception {
		try (var connection = DriverManager.getConnection(url); var statement = connection.createStatement()) {
			final String literal = literal(DialectResolver.getInstance().getDialect(connection), dataType, value);
			statement.execute("CREATE TABLE temporal_literal (c " + type + ")");
			statement.execute("INSERT INTO temporal_literal VALUES (" + literal + ")");
			try (var rows = statement.executeQuery("SELECT c FROM temporal_literal WHERE c = " + literal)) {
				assertTrue(rows.next(), literal);
				assertEquals(comparable(value), comparable(rows.getObject(1, value.getClass())), literal);
			}
			statement.execute("DROP TABLE temporal_literal");
		}
	}

	private static Object comparable(final Object value) {
		return value instanceof OffsetDateTime time ? time.toInstant()
				: value instanceof OffsetTime time ? time.withOffsetSameInstant(java.time.ZoneOffset.UTC) : value;
	}

	private static String literal(final Dialect dialect, final DataType type, final Object value) {
		return dialect.getSqlValueDefinition(new Column("c").setDataType(type), value);
	}

	private static Dialect dialect(final String product, final int major, final int minor) {
		return DialectResolver.getInstance().getDialect(product, major, minor);
	}
}
