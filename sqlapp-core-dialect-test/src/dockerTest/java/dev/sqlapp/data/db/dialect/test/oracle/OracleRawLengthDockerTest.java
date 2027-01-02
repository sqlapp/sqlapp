/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.oracle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.StringReader;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.Properties;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.AbstractNamedObject;
import dev.sqlapp.data.schemas.DefaultSchemaEqualsHandler;
import dev.sqlapp.data.schemas.Domain;
import dev.sqlapp.data.schemas.SchemaUtils;
import dev.sqlapp.data.schemas.State;
import dev.sqlapp.data.schemas.Table;

/** Reads, saves and recreates RAW columns and domains on a real Oracle. */
class OracleRawLengthDockerTest {

	@ParameterizedTest
	@ValueSource(strings = { "gvenzl/oracle-xe:18-slim-faststart", "gvenzl/oracle-free:23-slim-faststart" })
	void rawSizesSurviveTheRoundTrip(final String image) throws Exception {
		try (GenericContainer<?> container = new GenericContainer<>(image).withExposedPorts(1521)
				.withEnv("ORACLE_PASSWORD", "testpass").withEnv("APP_USER", "test").withEnv("APP_USER_PASSWORD", "test")
				.waitingFor(Wait.forLogMessage(".*DATABASE IS READY TO USE!.*", 1)
						.withStartupTimeout(Duration.ofMinutes(5)))) {
			container.start();
			final String url = "jdbc:oracle:thin:@" + container.getHost() + ":" + container.getMappedPort(1521) + "/"
					+ (image.contains("-xe:") ? "xepdb1" : "freepdb1");
			final Properties properties = new Properties();
			properties.setProperty("user", "test");
			properties.setProperty("password", "test");
			properties.setProperty("oracle.net.disableOob", "true");
			try (Connection connection = DriverManager.getConnection(url, properties)) {
				final Dialect dialect = DialectResolver.getInstance().getDialect(connection);
				execute(connection, "CREATE TABLE RAW_T (ID NUMBER PRIMARY KEY, R16 RAW(16), R2000 RAW(2000),"
						+ " N NUMBER, N5 NUMBER(5,2), V VARCHAR2(10 CHAR), NV NVARCHAR2(10))");
				// The reason for reading DATA_LENGTH.
				try (var statement = connection.createStatement();
						var rows = statement.executeQuery("SELECT CHAR_LENGTH, DATA_LENGTH FROM USER_TAB_COLUMNS"
								+ " WHERE TABLE_NAME='RAW_T' AND COLUMN_NAME='R16'")) {
					assertTrue(rows.next());
					assertEquals(0, rows.getInt(1));
					assertEquals(16, rows.getInt(2));
				}
				final Table table = table(connection, dialect);
				assertLengths(table);
				final Table restored = SchemaUtils.readXml(new StringReader(table.asXml()));
				execute(connection, "DROP TABLE RAW_T PURGE");
				create(connection, dialect, restored);
				assertLengths(table(connection, dialect));

				execute(connection, "ALTER TABLE RAW_T MODIFY (R16 RAW(32))");
				final Table changed = table(connection, dialect);
				assertEquals(32L, changed.getColumns().get("R16").getLength());
				assertEquals(State.Modified, table.getColumns().get("R16")
						.diff(changed.getColumns().get("R16"), new DefaultSchemaEqualsHandler()).getState());

				if (connection.getMetaData().getDatabaseMajorVersion() >= 23) {
					domains(connection, DialectResolver.getInstance().getDialect("Oracle", 23, 0), dialect);
				}
			}
		}
	}

	private static void domains(final Connection connection, final Dialect... dialects) throws Exception {
		execute(connection, "CREATE DOMAIN RAW_D AS RAW(16)");
		execute(connection, "CREATE DOMAIN RAW_M AS (A AS RAW(8), B AS VARCHAR2(10))");
		execute(connection, "CREATE DOMAIN NUM_D AS NUMBER(10)");
		for (final Dialect dialect : dialects) {
			for (final String name : List.of("RAW_D", "RAW_M", "NUM_D")) {
				final Domain domain = domain(connection, dialect, name);
				assertDomain(domain);
				final Domain restored = SchemaUtils.readXml(new StringReader(domain.asXml()));
				execute(connection, "DROP DOMAIN " + name);
				create(connection, dialect, restored);
				assertDomain(domain(connection, dialect, name));
			}
		}
	}

	private static void assertDomain(final Domain domain) {
		if ("RAW_D".equals(domain.getName())) {
			assertEquals(16L, domain.getLength());
		} else if ("NUM_D".equals(domain.getName())) {
			assertEquals(10L, domain.getLength());
		} else {
			assertEquals(8L, domain.getColumns().get("A").getLength());
			assertEquals(10L, domain.getColumns().get("B").getLength());
		}
	}

	private static void assertLengths(final Table table) {
		assertEquals(16L, table.getColumns().get("R16").getLength());
		assertEquals(2000L, table.getColumns().get("R2000").getLength());
		assertEquals(null, table.getColumns().get("N").getLength());
		assertEquals(5L, table.getColumns().get("N5").getLength());
		assertEquals(10L, table.getColumns().get("V").getLength());
		assertEquals(10L, table.getColumns().get("NV").getLength());
	}

	private static Table table(final Connection connection, final Dialect dialect) throws SQLException {
		final var reader = dialect.getCatalogReader().getSchemaReader().getTableReader();
		reader.setSchemaName(connection.getMetaData().getUserName());
		reader.setObjectName("RAW_T");
		return reader.getAllFull(connection).getFirst();
	}

	private static Domain domain(final Connection connection, final Dialect dialect, final String name)
			throws SQLException {
		final var reader = dialect.getCatalogReader().getSchemaReader().getDomainReader();
		reader.setSchemaName(connection.getMetaData().getUserName());
		reader.setObjectName(name);
		return reader.getAllFull(connection).getFirst();
	}

	private static void create(final Connection connection, final Dialect dialect, final AbstractNamedObject<?> object)
			throws SQLException {
		for (final var operation : dialect.createSqlFactoryRegistry().createSql(object, SqlType.CREATE)) {
			execute(connection, operation.getSqlText());
		}
	}

	private static void execute(final Connection connection, final String sql) throws SQLException {
		try (var statement = connection.createStatement()) {
			statement.execute(sql);
		} catch (final SQLException e) {
			throw new SQLException(sql, e);
		}
	}
}
