/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.saphana;

import static org.junit.jupiter.api.Assertions.*;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;

import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.Transferable;

import com.sap.db.jdbcext.DataSourceSAP;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.saphana.sql.SapHanaAnalyzeTableFactory;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Table;

/** Disposable containers only; no configured external database. */
class SapHanaAnalyzeTableDockerTest {
	private static final String PASSWORD = "HxeTest9xA";
	private static final String NAME = "t \"名";

	@Test
	void refreshesEveryExistingStatisticsObject() throws Exception {
		try (var container = new GenericContainer<>("saplabs/hanaexpress:2.00.088.00.20251110.1")
				.withCopyToContainer(Transferable.of("{\"master_password\":\"" + PASSWORD + "\"}"), "/hana/password.json")
				.withCommand("--passwords-url", "file:///hana/password.json", "--agree-to-sap-license",
						"--dont-check-system")
				.withExposedPorts(39041)
				.withCreateContainerCmdModifier(
						command -> command.withHostName("hxehost").getHostConfig().withShmSize(1L << 30))
				.waitingFor(Wait.forLogMessage(".*Startup finished.*", 1).withStartupTimeout(Duration.ofMinutes(15)))) {
			container.start();
			var source = new DataSourceSAP();
			source.setUrl("jdbc:sap://" + container.getHost() + ":" + container.getMappedPort(39041)
					+ "/?databaseName=HXE");
			source.setUser("SYSTEM");
			source.setPassword(PASSWORD);
			try (var connection = source.getConnection(); var sql = connection.createStatement()) {
				System.out.println("HANA statistics verification: "
						+ connection.getMetaData().getDatabaseProductVersion());
				String target = "\"Stats Schema\".\"t \"\"名\"";
				sql.execute("CREATE SCHEMA \"Stats Schema\"");
				sql.execute("CREATE COLUMN TABLE " + target + " (ID INTEGER PRIMARY KEY, KIND INTEGER)");
				var table = new Table(NAME).setSchemaName("Stats Schema");
				var factory = (SapHanaAnalyzeTableFactory) DialectResolver.getInstance().getDialect(connection)
						.createSqlFactoryRegistry().getSqlFactory(table, SqlType.ANALYZE);
				factory.getOptions().setDecorateSchemaName(true);
				String refresh = factory.createSql(table).getFirst().getSqlText();

				// HANA creates no statistics by itself
				assertEquals(1089, assertThrows(SQLException.class, () -> sql.execute(refresh)).getErrorCode());
				sql.execute("CREATE STATISTICS ON " + target + " (KIND) TYPE HISTOGRAM REFRESH TYPE MANUAL");
				sql.execute("CREATE STATISTICS ON " + target + " (ID) TYPE SIMPLE REFRESH TYPE MANUAL");
				sql.execute("INSERT INTO " + target + " SELECT ELEMENT_NUMBER, MOD(ELEMENT_NUMBER, 5)"
						+ " FROM SERIES_GENERATE_INTEGER(1, 1, 101)");
				var before = lastRefresh(connection, "MAX");
				Thread.sleep(50);
				sql.execute(refresh);
				assertTrue(lastRefresh(connection, "MIN").after(before), "every object is refreshed");
				assertEquals(100, simpleCount(connection));

				// Deleted rows stay in the count until a delta merge, so the change is an insert
				sql.execute("INSERT INTO " + target + " SELECT ELEMENT_NUMBER + 1000, 7"
						+ " FROM SERIES_GENERATE_INTEGER(1, 1, 61)");
				sql.execute("SET SCHEMA \"Stats Schema\"");
				factory.getOptions().setDecorateSchemaName(false);
				sql.execute(factory.createSql(table).getFirst().getSqlText());
				assertEquals(160, simpleCount(connection));
				assertThrows(SQLException.class,
						() -> sql.execute(factory.createSql(new Table("MISSING")).getFirst().getSqlText()));
			}
		}
	}

	private static Timestamp lastRefresh(Connection connection, String function) throws SQLException {
		try (var statement = connection.createStatement();
				var rows = statement.executeQuery("SELECT " + function + "(LAST_REFRESH_TIME), COUNT(*)"
						+ " FROM DATA_STATISTICS WHERE DATA_SOURCE_SCHEMA_NAME = 'Stats Schema'")) {
			assertTrue(rows.next());
			assertEquals(2, rows.getInt(2));
			return rows.getTimestamp(1);
		}
	}

	private static long simpleCount(Connection connection) throws SQLException {
		try (var statement = connection.createStatement();
				var rows = statement.executeQuery("SELECT COUNT FROM DATA_STATISTICS"
						+ " WHERE DATA_SOURCE_SCHEMA_NAME = 'Stats Schema' AND DATA_STATISTICS_TYPE = 'SIMPLE'")) {
			assertTrue(rows.next());
			return rows.getLong(1);
		}
	}
}
