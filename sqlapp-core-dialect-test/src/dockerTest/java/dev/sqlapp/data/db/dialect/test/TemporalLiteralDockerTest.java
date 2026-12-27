/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.DriverManager;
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

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.JdbcDatabaseContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.mariadb.MariaDBContainer;
import org.testcontainers.mssqlserver.MSSQLServerContainer;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.oracle.OracleContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.test.db2.SqlReadyDb2Container;
import dev.sqlapp.data.schemas.Column;

/**
 * Inserts the date and time literals of generated SQL and compares the stored
 * value with the original value.
 */
class TemporalLiteralDockerTest {

	private static final LocalDate DATE = LocalDate.of(2026, 1, 2);
	private static final LocalTime TIME = LocalTime.of(3, 4, 5);
	private static final LocalDateTime DATE_TIME = LocalDateTime.of(DATE, TIME);

	/** A native column type and a value that it can hold exactly. */
	private record Case(String type, Object value) {
	}

	private static Case of(final String type, final Object value) {
		return new Case(type, value);
	}

	@ParameterizedTest
	@ValueSource(strings = { "postgres:10.23-bullseye", "postgres:18.4" })
	void postgres(final String image) throws Exception {
		verify(new PostgreSQLContainer(image), of("DATE", DATE), of("TIME", TIME), of("TIME", TIME.withNano(123456000)),
				of("TIMESTAMP", DATE_TIME.withNano(123456000)), of("TIMESTAMPTZ", offset(123456000)));
	}

	@ParameterizedTest
	@ValueSource(strings = { "mysql:5.7", "mysql:8.4" })
	void mysql(final String image) throws Exception {
		verify(new MySQLContainer(image), mysqlCases());
	}

	@ParameterizedTest
	@ValueSource(strings = { "mariadb:10.5", "mariadb:11.8" })
	void mariadb(final String image) throws Exception {
		verify(ReusableTestcontainers.configure(new MariaDBContainer(image)), mysqlCases());
	}

	private static Case[] mysqlCases() {
		return new Case[] { of("DATE", DATE), of("TIME", TIME), of("TIME(6)", TIME.withNano(123456000)),
				of("DATETIME", DATE_TIME), of("DATETIME(6)", DATE_TIME.withNano(123456000)),
				of("TIMESTAMP NULL", DATE_TIME), of("TIMESTAMP(6) NULL", DATE_TIME.withNano(123456000)) };
	}

	@Test
	void sqlServer() throws Exception {
		verify(new MSSQLServerContainer("mcr.microsoft.com/mssql/server:2022-latest").acceptLicense(), of("DATE", DATE),
				of("TIME", TIME), of("TIME", TIME.withNano(123456700)), of("DATETIME", DATE_TIME.withNano(123000000)),
				of("SMALLDATETIME", DATE_TIME.withSecond(0)), of("DATETIME2", DATE_TIME.withNano(123456700)),
				of("DATETIMEOFFSET", offset(123456700)));
	}

	@Test
	void oracle() throws Exception {
		verify(new OracleContainer("gvenzl/oracle-free:23-slim-faststart"), of("DATE", DATE_TIME),
				of("TIMESTAMP(9)", DATE_TIME.withNano(123456789)),
				of("TIMESTAMP(9) WITH TIME ZONE", offset(123456789)));
	}

	@Test
	void db2() throws Exception {
		verify(new SqlReadyDb2Container("icr.io/db2_community/db2:12.1.5.0"), of("DATE", DATE), of("TIME", TIME),
				of("TIMESTAMP(9)", DATE_TIME.withNano(123456789)));
	}

	@Test
	void firebird() throws Exception {
		try (var server = new GenericContainer<>("jacobalberty/firebird:v5.0").withEnv("ISC_PASSWORD", "masterkey")
				.withEnv("FIREBIRD_DATABASE", "test.fdb").withExposedPorts(3050).waitingFor(Wait.forHealthcheck())) {
			server.start();
			try (var connection = DriverManager.getConnection("jdbc:firebirdsql://localhost:" + server.getMappedPort(3050)
					+ "//firebird/data/test.fdb?encoding=UTF8&enableProtocol=12", "SYSDBA", "masterkey")) {
				verify(connection, of("DATE", DATE), of("TIME", TIME), of("TIME", TIME.withNano(123400000)),
						of("TIMESTAMP", DATE_TIME.withNano(123400000)),
						of("TIMESTAMP WITH TIME ZONE", offset(123400000)));
			}
		}
	}

	private static OffsetDateTime offset(final int nano) {
		return OffsetDateTime.parse("2026-01-02T03:04:05-05:30").withNano(nano);
	}

	private static void verify(final JdbcDatabaseContainer<?> container, final Case... cases) throws Exception {
		try (container) {
			container.start();
			try (var connection = container.createConnection("")) {
				verify(connection, cases);
			}
		}
	}

	private static void verify(final Connection connection, final Case... cases) throws Exception {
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
			statement.execute("CREATE TABLE " + table + " (C " + test.type() + ")");
			final var reader = dialect.getCatalogReader().getSchemaReader().getTableReader();
			final Column column = reader.getAllFull(connection).stream()
					.filter(t -> table.equalsIgnoreCase(t.getName())).findFirst().orElseThrow().getColumns().get(0);
			final String literal = dialect.getSqlValueDefinition(column, test.value());
			final String context = test.type() + " " + column.getDataType() + " " + literal;
			System.out.println("Literal: " + context);
			try {
				assertEquals(1, statement.executeUpdate("INSERT INTO " + table + " VALUES (" + literal + ")"), context);
				try (var rows = statement.executeQuery("SELECT C FROM " + table + " WHERE C = " + literal)) {
					assertTrue(rows.next(), context + " does not find its row");
					assertEquals(comparable(test.value()), comparable(read(rows, test.value())), context);
				}
			} catch (final SQLException e) {
				throw new AssertionError(context + ": " + e.getMessage(), e);
			}
		}
	}

	private static Object read(final ResultSet rows, final Object value) throws SQLException {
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
