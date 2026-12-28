/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Time;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.function.Executable;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.schemas.Column;

/**
 * Inserts the date and time literals of generated SQL and compares the stored
 * value with the original value.
 */
public final class TemporalLiteralAssertions {

	public static final LocalDate DATE = LocalDate.of(2026, 1, 2);
	public static final LocalTime TIME = LocalTime.of(3, 4, 5);
	public static final LocalDateTime DATE_TIME = LocalDateTime.of(DATE, TIME);

	private TemporalLiteralAssertions() {
	}

	/** A native column type and a value that it can hold exactly. */
	public record Case(String type, Object value) {
	}

	public static Case of(final String type, final Object value) {
		return new Case(type, value);
	}

	public static Case[] mysqlCases() {
		return new Case[] { of("DATE", DATE), of("TIME", TIME), of("TIME(6)", TIME.withNano(123456000)),
				of("DATETIME", DATE_TIME), of("DATETIME(6)", DATE_TIME.withNano(123456000)),
				of("TIMESTAMP NULL", DATE_TIME), of("TIMESTAMP(6) NULL", DATE_TIME.withNano(123456000)) };
	}

	public static OffsetDateTime offset(final int nano) {
		return OffsetDateTime.parse("2026-01-02T03:04:05-05:30").withNano(nano);
	}

	public static void verify(final Connection connection, final Case... cases) throws Exception {
		final Dialect dialect = DialectResolver.getInstance().getDialect(connection);
		final List<Executable> checks = new ArrayList<>();
		for (final Case test : cases) {
			checks.add(() -> verify(connection, dialect, test));
		}
		assertAll(dialect.getClass().getSimpleName(), checks);
	}

	private static void verify(final Connection connection, final Dialect dialect, final Case test) throws Exception {
		final String table = "TL_" + Long.toString(System.nanoTime(), 36);
		try (var statement = connection.createStatement()) {
			statement.execute("CREATE TABLE " + table + " (C " + test.type() + ")"
					+ (connection.getMetaData().getDatabaseProductName().contains("Spanner") ? " PRIMARY KEY ()" : ""));
			final var reader = dialect.getCatalogReader().getSchemaReader().getTableReader();
			final Column column = reader.getAllFull(connection).stream()
					.filter(t -> table.equalsIgnoreCase(t.getName())).findFirst().orElseThrow().getColumns().get(0);
			final String literal = dialect.getSqlValueDefinition(column, test.value());
			final String context = test.type() + " " + column.getDataType() + " " + literal;
			System.out.println("Literal: " + context);
			try {
				assertEquals(1, statement.executeUpdate("INSERT INTO " + table + " (C) VALUES (" + literal + ")"), context);
				if (connection.getMetaData().getDatabaseProductName().startsWith("Vertica")
						&& test.value() instanceof LocalTime) {
					// The driver returns only milliseconds, so the server returns the text.
					try (var rows = statement
							.executeQuery("SELECT CAST(C AS VARCHAR) FROM " + table + " WHERE C = " + literal)) {
						assertTrue(rows.next(), context + " does not find its row");
						assertEquals(test.value(), LocalTime.parse(rows.getString(1)), context);
					}
					return;
				}
				if (isJtds(connection) && nano(test.value()) % 1_000_000 != 0) {
					// jTDS reads no more than milliseconds, so the server returns the parts.
					try (var rows = statement.executeQuery("SELECT DATEPART(hh, C), DATEPART(mi, C), DATEPART(ss, C),"
							+ " DATEPART(us, C) FROM " + table + " WHERE C = " + literal)) {
						assertTrue(rows.next(), context + " does not find its row");
						assertEquals(TIME.withNano(nano(test.value())), LocalTime.of(rows.getInt(1), rows.getInt(2),
								rows.getInt(3), rows.getInt(4) * 1000), context);
					}
					if (test.value() instanceof LocalDateTime dateTime) {
						try (var rows = statement.executeQuery("SELECT C FROM " + table)) {
							assertTrue(rows.next(), context);
							assertEquals(dateTime.toLocalDate(), rows.getTimestamp(1).toLocalDateTime().toLocalDate(),
									context);
						}
					}
					return;
				}
				try (var rows = statement.executeQuery("SELECT C FROM " + table + " WHERE C = " + literal)) {
					assertTrue(rows.next(), context + " does not find its row");
					assertEquals(comparable(test.value()), comparable(read(rows, test.value(), isJtds(connection))), context);
				}
			} catch (final SQLException e) {
				throw new AssertionError(context + ": " + e.getMessage(), e);
			}
		}
	}

	private static boolean isJtds(final Connection connection) throws SQLException {
		return connection.getMetaData().getDriverName().startsWith("jTDS");
	}

	private static int nano(final Object value) {
		return value instanceof LocalTime time ? time.getNano()
				: value instanceof LocalDateTime dateTime ? dateTime.getNano() : 0;
	}

	private static Object read(final ResultSet rows, final Object value, final boolean jtds) throws SQLException {
		if (jtds && value instanceof LocalTime) {
			return rows.getTime(1).toLocalTime();
		}
		if (value instanceof LocalDate) {
			return rows.getDate(1).toLocalDate();
		}
		if (value instanceof LocalDateTime) {
			final Timestamp timestamp = rows.getTimestamp(1);
			return timestamp.toLocalDateTime();
		}
		return value instanceof LocalTime time && time.getNano() == 0 ? rows.getObject(1, Time.class).toLocalTime()
				: rows.getObject(1, value.getClass());
	}

	private static Object comparable(final Object value) {
		return value instanceof OffsetDateTime time ? time.toInstant() : value;
	}
}
