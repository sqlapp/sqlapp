/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.TimeZone;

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

/** Writes and reads DATE values through the type handler of each dialect. */
class DateRoundTripDockerTest {

	@ParameterizedTest
	@ValueSource(strings = { "postgres:14", "postgres:18.4" })
	void postgres(final String image) throws Exception {
		try (var container = new PostgreSQLContainer(image); var connection = connect(container)) {
			verify(connection, true);
		}
	}

	@Test
	void mysql() throws Exception {
		try (var container = new MySQLContainer("mysql:8.4"); var connection = connect(container)) {
			verify(connection, false);
		}
	}

	@ParameterizedTest
	@ValueSource(strings = { "mariadb:10.5", "mariadb:11.8" })
	void mariadb(final String image) throws Exception {
		try (var container = ReusableTestcontainers.configure(new MariaDBContainer(image));
				var connection = connect(container)) {
			verify(connection, false);
		}
	}

	@ParameterizedTest
	@ValueSource(strings = { "2017-latest", "2025-latest" })
	void sqlServer(final String tag) throws Exception {
		try (var container = new MSSQLServerContainer("mcr.microsoft.com/mssql/server:" + tag).acceptLicense();
				var connection = connect(container)) {
			verify(connection, true);
		}
	}

	@Test
	void firebird() throws Exception {
		try (var server = OtherServers.firebird()) {
			server.start();
			try (var connection = OtherServers.firebirdDataSource(server).getConnection()) {
				verify(connection, false);
			}
		}
	}

	private static Connection connect(final JdbcDatabaseContainer<?> container) throws SQLException {
		container.start();
		return container.createConnection("");
	}

	private static void verify(final Connection connection, final boolean bulk) throws Exception {
		final Dialect dialect = DialectResolver.getInstance().getDialect(connection);
		final JdbcTypeHandler handler = dialect.getDbDataTypes().getDbType(DataType.DATE).getJdbcTypeHandler();
		final TimeZone original = TimeZone.getDefault();
		try {
			final List<Executable> checks = new ArrayList<>();
			for (final String zone : new String[] { "UTC", "Asia/Tokyo", "America/New_York" }) {
				checks.add(() -> {
					TimeZone.setDefault(TimeZone.getTimeZone(zone));
					for (final LocalDate value : new LocalDate[] { LocalDate.of(1970, 1, 1), LocalDate.of(2024, 2, 29),
							LocalDate.of(2026, 3, 8) }) {
						final String table = createTable(connection);
						try (var insert = connection.prepareStatement("INSERT INTO " + table + " (C) VALUES (?)")) {
							JdbcParameterBinder.bind(insert, dialect, DataType.DATE, 1, value);
							insert.executeUpdate();
						}
						assertStored(connection, handler, table, value, zone);
						if (bulk) {
							final String name = createTable(connection);
							final Table bulkTable = new Table(name);
							bulkTable.getColumns().add(
									new Column(connection.getMetaData().storesLowerCaseIdentifiers() ? "c" : "C")
											.setDataType(DataType.DATE));
							final var row = bulkTable.newRow();
							row.put(bulkTable.getColumns().get(0).getName(), value);
							bulkTable.getRows().add(row);
							BulkInsertResolver.resolve(dialect).execute(connection, bulkTable, BulkOption.defaults());
							assertStored(connection, handler, name, value, zone + " bulk");
						}
					}
					final String table = createTable(connection);
					try (var insert = connection.prepareStatement("INSERT INTO " + table + " (C) VALUES (?)")) {
						JdbcParameterBinder.bind(insert, dialect, DataType.DATE, 1, null);
						insert.executeUpdate();
					}
					assertStored(connection, handler, table, null, zone + " null");
				});
			}
			assertAll(dialect.getClass().getSimpleName(), checks);
		} finally {
			TimeZone.setDefault(original);
		}
	}

	private static String createTable(final Connection connection) throws SQLException {
		final String table = "dr_" + Long.toString(System.nanoTime(), 36);
		try (var statement = connection.createStatement()) {
			statement.execute("CREATE TABLE " + table + " (C DATE)");
		}
		return table;
	}

	private static void assertStored(final Connection connection, final JdbcTypeHandler handler, final String table,
			final LocalDate expected, final String context) throws SQLException {
		try (var statement = connection.createStatement();
				var rows = statement.executeQuery("SELECT C, CAST(C AS CHAR(10)) AS S FROM " + table)) {
			assertTrue(rows.next(), context);
			assertEquals(expected, handler.getObject(rows, 1), context);
			assertEquals(expected, handler.getObject(rows, "C"), context);
			final String text = rows.getString(2);
			if (expected == null) {
				assertNull(text, context);
			} else {
				assertEquals(expected, LocalDate.parse(text.trim()), context);
			}
		}
	}
}
