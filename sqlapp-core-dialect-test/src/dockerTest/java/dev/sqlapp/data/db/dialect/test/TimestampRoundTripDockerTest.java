/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDateTime;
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

/**
 * Writes and reads TIMESTAMP/DATETIME/SMALLDATETIME values through the type
 * handler of each dialect, including nonexistent DST local times.
 */
class TimestampRoundTripDockerTest {

	@ParameterizedTest
	@ValueSource(strings = { "postgres:14", "postgres:18.4" })
	void postgres(final String image) throws Exception {
		try (var container = new PostgreSQLContainer(image); var connection = connect(container)) {
			verify(connection, DataType.TIMESTAMP, "TIMESTAMP(6)", 1_000, true);
		}
	}

	@Test
	void mysql() throws Exception {
		try (var container = new MySQLContainer("mysql:8.4"); var connection = connect(container)) {
			verify(connection, DataType.TIMESTAMP, "DATETIME(6)", 1_000, false);
			verifyInstant(connection, "TIMESTAMP(6)", 1_000);
		}
	}

	@ParameterizedTest
	@ValueSource(strings = { "mariadb:10.5", "mariadb:11.8" })
	void mariadb(final String image) throws Exception {
		try (var container = ReusableTestcontainers.configure(new MariaDBContainer(image));
				var connection = connect(container)) {
			verify(connection, DataType.TIMESTAMP, "DATETIME(6)", 1_000, false);
			verifyInstant(connection, "TIMESTAMP(6)", 1_000);
		}
	}

	@ParameterizedTest
	@ValueSource(strings = { "2017-latest", "2025-latest" })
	void sqlServer(final String tag) throws Exception {
		try (var container = new MSSQLServerContainer("mcr.microsoft.com/mssql/server:" + tag).acceptLicense();
				var connection = connect(container)) {
			verify(connection, DataType.TIMESTAMP, "DATETIME2(7)", 100, true);
			verify(connection, DataType.DATETIME, "DATETIME", 0, true);
			verify(connection, DataType.SMALLDATETIME, "SMALLDATETIME", -1, true);
		}
	}

	@Test
	void firebird() throws Exception {
		try (var server = OtherServers.firebird()) {
			server.start();
			try (var connection = OtherServers.firebirdDataSource(server).getConnection()) {
				verify(connection, DataType.TIMESTAMP, "TIMESTAMP", 100_000, false);
			}
		}
	}

	@Test
	void oracle() throws Exception {
		try (var container = new org.testcontainers.oracle.OracleContainer("gvenzl/oracle-free:23-slim-faststart");
				var connection = connect(container)) {
			verify(connection, DataType.DATETIME, "DATE", 1_000_000_000, false);
			verify(connection, DataType.TIMESTAMP, "TIMESTAMP(9)", 1, false);
		}
	}

	private static Connection connect(final JdbcDatabaseContainer<?> container) throws SQLException {
		container.start();
		return container.createConnection("");
	}

	/**
	 * @param unit nanoseconds of the last digit that the column keeps; 0 for SQL
	 *             Server DATETIME (whole seconds + .123 -> 123ms exact), -1 for
	 *             SMALLDATETIME (whole minutes only)
	 */
	private static void verify(final Connection connection, final DataType dataType, final String sqlType,
			final int unit, final boolean bulk) throws Exception {
		final Dialect dialect = DialectResolver.getInstance().getDialect(connection);
		final JdbcTypeHandler handler = dialect.getDbDataTypes().getDbType(dataType).getJdbcTypeHandler();
		final LocalDateTime[] values = unit < 0
				? new LocalDateTime[] { LocalDateTime.of(2026, 1, 2, 3, 4, 0), LocalDateTime.of(2026, 3, 8, 2, 30, 0) }
				: unit == 0
						? new LocalDateTime[] { LocalDateTime.of(2026, 1, 2, 3, 4, 0),
								LocalDateTime.of(2026, 3, 8, 2, 30, 0),
								LocalDateTime.of(2026, 3, 8, 2, 30, 56, 123_000_000) }
						: new LocalDateTime[] { LocalDateTime.of(2026, 1, 2, 3, 4, 0),
								LocalDateTime.of(2026, 3, 8, 2, 30, 0),
								LocalDateTime.of(2026, 3, 8, 2, 30, 56, 123_456_789 / unit * unit) };
		final TimeZone original = TimeZone.getDefault();
		try {
			final List<Executable> checks = new ArrayList<>();
			for (final String zone : new String[] { "UTC", "Asia/Tokyo", "America/New_York" }) {
				checks.add(() -> {
					TimeZone.setDefault(TimeZone.getTimeZone(zone));
					for (final LocalDateTime value : values) {
						final String table = createTable(connection, sqlType);
						try (var insert = connection.prepareStatement("INSERT INTO " + table + " (C) VALUES (?)")) {
							JdbcParameterBinder.bind(insert, dialect, dataType, 1, value);
							insert.executeUpdate();
						}
						assertStored(connection, handler, table, value, sqlType + " " + zone);
						if (bulk) {
							final String name = createTable(connection, sqlType);
							final Table bulkTable = new Table(name);
							final Column col = new Column(
									connection.getMetaData().storesLowerCaseIdentifiers() ? "c" : "C")
									.setDataType(dataType);
							if (unit > 0) {
								col.setScale((int) Math.round(9 - Math.log10(unit)));
							} else if (unit == 0) {
								col.setScale(3);
							} else {
								col.setScale(0);
							}
							bulkTable.getColumns().add(col);
							final var row = bulkTable.newRow();
							row.put(col.getName(), value);
							bulkTable.getRows().add(row);
							BulkInsertResolver.resolve(dialect).execute(connection, bulkTable, BulkOption.defaults());
							assertStored(connection, handler, name, value, sqlType + " " + zone + " bulk");
						}
					}
					final String table = createTable(connection, sqlType);
					try (var insert = connection.prepareStatement("INSERT INTO " + table + " (C) VALUES (?)")) {
						JdbcParameterBinder.bind(insert, dialect, dataType, 1, null);
						insert.executeUpdate();
					}
					assertStored(connection, handler, table, null, sqlType + " " + zone + " null");
				});
			}
			assertAll(dialect.getClass().getSimpleName() + " " + sqlType, checks);
		} finally {
			TimeZone.setDefault(original);
		}
	}

	private static void verifyInstant(final Connection connection, final String sqlType, final int unit)
			throws Exception {
		final Dialect dialect = DialectResolver.getInstance().getDialect(connection);
		final JdbcTypeHandler handler = dialect.getDbDataTypes().getDbType(DataType.TIMESTAMPVERSION)
				.getJdbcTypeHandler();
		final java.time.Instant[] values = { java.time.Instant.parse("2026-01-02T03:04:00Z"),
				java.time.Instant.parse("2026-03-08T07:30:56Z").plusNanos(123_456_789 / unit * unit), null };
		final TimeZone original = TimeZone.getDefault();
		try {
			final List<Executable> checks = new ArrayList<>();
			for (final String zone : new String[] { "UTC", "Asia/Tokyo", "America/New_York" }) {
				checks.add(() -> {
					TimeZone.setDefault(TimeZone.getTimeZone(zone));
					for (final java.time.Instant value : values) {
						final String table = "tsr_" + Long.toString(System.nanoTime(), 36);
						try (var statement = connection.createStatement()) {
							statement.execute("CREATE TABLE " + table + " (C " + sqlType + " NULL)");
						}
						try (var insert = connection.prepareStatement("INSERT INTO " + table + " (C) VALUES (?)")) {
							JdbcParameterBinder.bind(insert, dialect, DataType.TIMESTAMPVERSION, 1, value);
							insert.executeUpdate();
						}
						try (var statement = connection.createStatement();
								var rows = statement.executeQuery("SELECT C FROM " + table)) {
							assertTrue(rows.next(), sqlType + " " + zone);
							assertEquals(value, handler.getObject(rows, 1), sqlType + " " + zone);
							assertEquals(value, handler.getObject(rows, "C"), sqlType + " " + zone);
						}
					}
				});
			}
			assertAll(dialect.getClass().getSimpleName() + " " + sqlType, checks);
		} finally {
			TimeZone.setDefault(original);
		}
	}

	private static String createTable(final Connection connection, final String sqlType) throws SQLException {
		final String table = "tsr_" + Long.toString(System.nanoTime(), 36);
		try (var statement = connection.createStatement()) {
			statement.execute("CREATE TABLE " + table + " (C " + sqlType + ")");
		}
		return table;
	}

	private static void assertStored(final Connection connection, final JdbcTypeHandler handler, final String table,
			final LocalDateTime expected, final String context) throws SQLException {
		try (var statement = connection.createStatement();
				var rows = statement.executeQuery("SELECT C, CAST(C AS CHAR(40)) AS S FROM " + table)) {
			assertTrue(rows.next(), context);
			assertEquals(expected, handler.getObject(rows, 1), context);
			assertEquals(expected, handler.getObject(rows, "C"), context);
			final String text = rows.getString(2);
			if (expected == null) {
				assertNull(text, context);
			} else {
				// SQL Server CAST(DATETIME AS VARCHAR) uses a locale format, so check the
				// typed round-trip above and verify the non-null server text is present.
				assertTrue(text != null && !text.isBlank(), context);
			}
		}
	}
}
