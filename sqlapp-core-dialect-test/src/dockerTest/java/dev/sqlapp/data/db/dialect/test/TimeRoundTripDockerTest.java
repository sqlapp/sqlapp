/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.containers.JdbcDatabaseContainer;
import org.testcontainers.mariadb.MariaDBContainer;
import org.testcontainers.mssqlserver.MSSQLServerContainer;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.datatype.JdbcTypeHandler;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.bulk.BulkInsertResolver;
import dev.sqlapp.jdbc.bulk.BulkOption;
import dev.sqlapp.jdbc.sql.JdbcParameterBinder;

/** Writes and reads TIME values through the type handler of each dialect. */
class TimeRoundTripDockerTest {

	@ParameterizedTest
	@ValueSource(strings = { "postgres:14", "postgres:18.4" })
	void postgres(final String image) throws Exception {
		try (var container = new PostgreSQLContainer(image); var connection = connect(container)) {
			verify(connection, "TIME", 1_000, true);
		}
	}

	@Test
	void mysql() throws Exception {
		try (var container = new MySQLContainer("mysql:8.4"); var connection = connect(container)) {
			verify(connection, "TIME(6)", 1_000, false);
			refusesTimeOutsideOneDay(connection);
		}
	}

	@ParameterizedTest
	@ValueSource(strings = { "mariadb:10.5", "mariadb:11.8" })
	void mariadb(final String image) throws Exception {
		try (var container = ReusableTestcontainers.configure(new MariaDBContainer(image)); var connection = connect(container)) {
			verify(connection, "TIME(6)", 1_000, false);
			refusesTimeOutsideOneDay(connection);
		}
	}

	@ParameterizedTest
	@ValueSource(strings = { "2017-latest", "2025-latest" })
	void sqlServer(final String tag) throws Exception {
		try (var container = new MSSQLServerContainer("mcr.microsoft.com/mssql/server:" + tag).acceptLicense();
				var connection = connect(container)) {
			verify(connection, "TIME(7)", 100, true);
		}
	}

	@Test
	void firebird() throws Exception {
		try (var server = OtherServers.firebird()) {
			server.start();
			try (var connection = OtherServers.firebirdDataSource(server).getConnection()) {
				verify(connection, "TIME", 100_000, false);
			}
		}
	}

	@Test
	void vertica() throws Exception {
		try (var server = ReusableTestcontainers
				.configure(new org.testcontainers.containers.GenericContainer<>("ratiopbc/vertica-ce:v25.1.0-0")
						.withExposedPorts(5433)
						.waitingFor(org.testcontainers.containers.wait.strategy.Wait.forLogMessage(
								".*Vertica is now running.*\\n", 1)
								.withStartupTimeout(java.time.Duration.ofMinutes(3))))) {
			server.start();
			try (var connection = java.sql.DriverManager.getConnection(
					"jdbc:vertica://localhost:" + server.getMappedPort(5433) + "/VMart", "dbadmin", "")) {
				// vertica-jdbc rejects LocalTime binds and truncates TIME reads to milliseconds.
				verify(connection, "TIME(6)", 1_000_000, false);
			}
		}
	}

	@Test
	void sybase() throws Exception {
		try (var server = OtherServers.sybase()) {
			server.start();
			try (var connection = OtherServers.sybaseDataSource(server).getConnection()) {
				final Dialect dialect = DialectResolver.getInstance().getDialect(connection);
				final JdbcTypeHandler handler = dialect.getDbDataTypes().getDbType(DataType.TIME).getJdbcTypeHandler();
				// ASE TIME has 1/300s resolution and jTDS exchanges java.sql.Time (milliseconds).
				for (final LocalTime value : new LocalTime[] { LocalTime.MIDNIGHT, LocalTime.of(3, 4),
						LocalTime.of(12, 34, 56, 123_000_000), null }) {
					final String table = createTable(connection, "TIME NULL");
					try (var insert = connection.prepareStatement("INSERT INTO " + table + " (C) VALUES (?)")) {
						JdbcParameterBinder.bind(insert, dialect, DataType.TIME, 1, value);
						insert.executeUpdate();
					}
					try (var statement = connection.createStatement();
							var rows = statement.executeQuery("SELECT C FROM " + table)) {
						assertTrue(rows.next());
						assertEquals(value, handler.getObject(rows, 1));
						assertEquals(value, handler.getObject(rows, "C"));
					}
				}
			}
		}
	}

	private static Connection connect(final JdbcDatabaseContainer<?> container) throws SQLException {
		container.start();
		return container.createConnection("");
	}

	/** @param unit nanoseconds of the last digit that the column keeps */
	private static void verify(final Connection connection, final String type, final int unit, final boolean bulk)
			throws Exception {
		final Dialect dialect = DialectResolver.getInstance().getDialect(connection);
		final JdbcTypeHandler handler = dialect.getDbDataTypes().getDbType(DataType.TIME).getJdbcTypeHandler();
		final LocalTime fraction = LocalTime.of(12, 34, 56, 123_456_789 / unit * unit);
		final List<Executable> checks = new ArrayList<>();
		for (final LocalTime value : new LocalTime[] { LocalTime.MIDNIGHT, LocalTime.of(3, 4), fraction,
				LocalTime.of(23, 59, 59, 999_999_999 / unit * unit) }) {
			checks.add(() -> {
				final String table = createTable(connection, type);
				try (var insert = connection.prepareStatement("INSERT INTO " + table + " (C) VALUES (?)")) {
					JdbcParameterBinder.bind(insert, dialect, DataType.TIME, 1, value);
					insert.executeUpdate();
				}
				assertStored(connection, handler, table, value);
			});
			if (bulk) {
				checks.add(() -> {
					final String name = createTable(connection, type);
					final Table table = new Table(name);
					table.getColumns().add(new Column(connection.getMetaData().storesLowerCaseIdentifiers() ? "c" : "C").setDataType(DataType.TIME));
					final var row = table.newRow();
					row.put(table.getColumns().get(0).getName(), value);
					table.getRows().add(row);
					BulkInsertResolver.resolve(dialect).execute(connection, table, BulkOption.defaults());
					assertStored(connection, handler, name, value);
				});
			}
		}
		checks.add(() -> {
			final String table = createTable(connection, type);
			try (var insert = connection.prepareStatement("INSERT INTO " + table + " (C) VALUES (?)")) {
				JdbcParameterBinder.bind(insert, dialect, DataType.TIME, 1, null);
				insert.executeUpdate();
			}
			assertStored(connection, handler, table, null);
		});
		assertAll(dialect.getClass().getSimpleName(), checks);
	}

	private static String createTable(final Connection connection, final String type) throws SQLException {
		final String table = "tr_" + Long.toString(System.nanoTime(), 36);
		try (var statement = connection.createStatement()) {
			statement.execute("CREATE TABLE " + table + " (C " + type + ")");
		}
		return table;
	}

	private static void assertStored(final Connection connection, final JdbcTypeHandler handler, final String table,
			final LocalTime expected) throws SQLException {
		try (var statement = connection.createStatement();
				var rows = statement.executeQuery("SELECT C, CAST(C AS CHAR(20)) AS S FROM " + table)) {
			assertTrue(rows.next());
			assertEquals(expected, handler.getObject(rows, 1));
			assertEquals(expected, handler.getObject(rows, "C"));
			// The text comes from the server, so it does not depend on the driver.
			final String text = rows.getString(2);
			if (expected == null) {
				assertNull(text);
			} else {
				assertEquals(expected, LocalTime.parse(text.trim()));
			}
		}
	}

	/** A MySQL TIME can hold a duration that is not a time of day. */
	private static void refusesTimeOutsideOneDay(final Connection connection) throws Exception {
		final Dialect dialect = DialectResolver.getInstance().getDialect(connection);
		final JdbcTypeHandler handler = dialect.getDbDataTypes().getDbType(DataType.TIME).getJdbcTypeHandler();
		for (final String value : new String[] { "838:59:59", "24:00:00", "-01:00:00" }) {
			try (var statement = connection.createStatement();
					var rows = statement.executeQuery("SELECT CAST('" + value + "' AS TIME) AS C")) {
				assertTrue(rows.next());
				assertThrows(SQLException.class, () -> handler.getObject(rows, 1), value);
			}
		}
	}
}
