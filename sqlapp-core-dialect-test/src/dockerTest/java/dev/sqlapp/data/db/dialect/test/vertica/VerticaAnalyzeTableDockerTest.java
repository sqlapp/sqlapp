/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.vertica;

import static org.junit.jupiter.api.Assertions.*;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;
import java.util.Set;
import java.util.TreeSet;

import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.vertica.sql.VerticaAnalyzeTableFactory;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Table;

/** Disposable containers only; no configured external database. */
class VerticaAnalyzeTableDockerTest {
	private static final String NAME = "t'\".名";

	@Test
	void gathersStatisticsOfAllProjections() throws Exception {
		try (var container = new GenericContainer<>("ratiopbc/vertica-ce:v25.1.0-0").withExposedPorts(5433).waitingFor(
				Wait.forLogMessage(".*Vertica is now running.*\\n", 1).withStartupTimeout(Duration.ofMinutes(5)))) {
			container.start();
			try (var connection = DriverManager.getConnection("jdbc:vertica://" + container.getHost() + ":"
					+ container.getMappedPort(5433) + "/", "dbadmin", ""); var sql = connection.createStatement()) {
				System.out.println("Vertica statistics verification: "
						+ connection.getMetaData().getDatabaseProductVersion());
				String schema = "\"S'\"\".名\"";
				String target = schema + ".\"t'\"\".名\"";
				sql.execute("CREATE SCHEMA " + schema);
				sql.execute("CREATE TABLE " + target + " (id INT, kind INT)");
				sql.execute("INSERT INTO " + target + " SELECT 1, 1 UNION ALL SELECT 2, 1 UNION ALL SELECT 3, 2");
				var table = new Table(NAME).setSchemaName("S'\".名");
				var factory = (VerticaAnalyzeTableFactory) DialectResolver.getInstance().getDialect(connection)
						.createSqlFactoryRegistry().getSqlFactory(table, SqlType.ANALYZE);
				factory.getOptions().setDecorateSchemaName(true);
				assertFalse(statistics(connection).contains("FULL"));
				assertSucceeds(connection, factory.createSql(table).getFirst().getSqlText());
				assertEquals(Set.of("FULL"), statistics(connection));
				factory.setSamplePercent(100.0);
				assertSucceeds(connection, factory.createSql(table).getFirst().getSqlText());
				factory.setSamplePercent(12.5);
				sql.execute("SET SEARCH_PATH TO " + schema);
				factory.getOptions().setDecorateSchemaName(false);
				assertSucceeds(connection, factory.createSql(table).getFirst().getSqlText());
				assertThrows(SQLException.class,
						() -> sql.execute(factory.createSql(new Table("missing")).getFirst().getSqlText()));
			}
		}
	}

	private static void assertSucceeds(Connection connection, String text) throws SQLException {
		try (var statement = connection.createStatement(); var rows = statement.executeQuery(text)) {
			assertTrue(rows.next());
			assertEquals(0, rows.getInt(1));
		}
	}

	private static Set<String> statistics(Connection connection) throws SQLException {
		var result = new TreeSet<String>();
		try (var statement = connection.prepareStatement(
				"SELECT statistics_type FROM v_catalog.projection_columns WHERE table_name = ?")) {
			statement.setString(1, NAME);
			try (var rows = statement.executeQuery()) {
				while (rows.next())
					result.add(rows.getString(1));
			}
		}
		assertFalse(result.isEmpty());
		return result;
	}
}
