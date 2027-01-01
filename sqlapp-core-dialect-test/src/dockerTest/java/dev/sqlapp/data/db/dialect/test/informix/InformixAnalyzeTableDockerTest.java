/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.informix;

import static org.junit.jupiter.api.Assertions.*;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.informix.sql.InformixAnalyzeTableFactory;
import dev.sqlapp.data.db.dialect.informix.sql.InformixAnalyzeTableFactory.Mode;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Table;

/** Disposable containers only; no configured external database. */
class InformixAnalyzeTableDockerTest {
	private static final String ENVIRONMENT = "for candidate in /opt/ibm/informix /opt/ibm/informix/v*; do "
			+ "if [ -x \"$candidate/bin/dbaccess\" ]; then export INFORMIXDIR=\"$candidate\"; break; fi; done; "
			+ "test -n \"$INFORMIXDIR\" || exit 1; "
			+ "export INFORMIXSERVER=informix LD_LIBRARY_PATH=\"$INFORMIXDIR/lib:$INFORMIXDIR/lib/esql\"; ";
	private static final String NAME = "Stats \"T";

	@ParameterizedTest
	@ValueSource(strings = { "ibmcom/informix-developer-database:12.10.FC12W1DE",
			"icr.io/informix/informix-developer-database:14.10.FC9W1DE",
			"icr.io/informix/informix-developer-database:15.0.1.0.3" })
	void gathersTableStatisticsAndDistributions(String image) throws Exception {
		try (var container = new GenericContainer<>(image).withEnv("LICENSE", "accept").withEnv("STORAGE", "local")
				.withEnv("SIZE", "small").withExposedPorts(9088)
				.waitingFor(Wait.forSuccessfulCommand(
						"sh -c '" + ENVIRONMENT + "\"$INFORMIXDIR/bin/dbaccess\" sysmaster - </dev/null'")
						.withStartupTimeout(Duration.ofMinutes(5)))) {
			container.start();
			String endpoint = "jdbc:informix-sqli://" + container.getHost() + ":" + container.getMappedPort(9088) + "/";
			createDatabase(endpoint);
			try (var connection = open(endpoint, "stats_test"); var sql = connection.createStatement()) {
				System.out.println("Informix statistics verification: "
						+ connection.getMetaData().getDatabaseProductVersion());
				String target = "\"informix\".\"Stats \"\"T\"";
				sql.execute("CREATE TABLE " + target + " (id INTEGER NOT NULL PRIMARY KEY, kind INTEGER)");
				for (int i = 1; i <= 50; i++)
					sql.execute("INSERT INTO " + target + " VALUES (" + i + ", " + i % 5 + ")");
				var table = new Table(NAME).setSchemaName("informix");
				var factory = (InformixAnalyzeTableFactory) DialectResolver.getInstance().getDialect(connection)
						.createSqlFactoryRegistry().getSqlFactory(table, SqlType.ANALYZE);
				factory.getOptions().setDecorateSchemaName(true);

				sql.execute(factory.createSql(table).getFirst().getSqlText());
				assertEquals(50, number(connection, "SELECT nrows FROM systables WHERE tabname = ?"));
				assertEquals(0, distributions(connection, "%"));
				factory.setMode(Mode.MEDIUM);
				sql.execute(factory.createSql(table).getFirst().getSqlText());
				assertEquals(2, distributions(connection, "M"));
				factory.setMode(Mode.HIGH);
				factory.setForce(true);
				factory.getOptions().setDecorateSchemaName(false);
				sql.execute(factory.createSql(table).getFirst().getSqlText());
				assertEquals(2, distributions(connection, "H"));
				// LOW keeps the data distributions
				factory.setMode(Mode.LOW);
				sql.execute(factory.createSql(table).getFirst().getSqlText());
				assertEquals(2, distributions(connection, "H"));
				assertThrows(SQLException.class,
						() -> sql.execute(factory.createSql(new Table("missing")).getFirst().getSqlText()));
			}
		}
	}

	private static void createDatabase(String endpoint) throws Exception {
		SQLException last = null;
		for (int attempt = 0; attempt < 60; attempt++) {
			try (var setup = open(endpoint, "sysmaster"); var statement = setup.createStatement()) {
				statement.execute("CREATE DATABASE stats_test WITH LOG");
				return;
			} catch (SQLException e) {
				last = e;
				Thread.sleep(2000);
			}
		}
		throw last;
	}

	private static Connection open(String endpoint, String database) throws SQLException {
		return DriverManager.getConnection(endpoint + database + ":INFORMIXSERVER=informix;DELIMIDENT=Y", "informix",
				"in4mix");
	}

	private static long distributions(Connection connection, String mode) throws SQLException {
		return number(connection, "SELECT COUNT(DISTINCT d.colno) FROM sysdistrib d, systables t"
				+ " WHERE d.tabid = t.tabid AND t.tabname = ? AND d.mode LIKE '" + mode + "'");
	}

	private static long number(Connection connection, String query) throws SQLException {
		try (var statement = connection.prepareStatement(query)) {
			statement.setString(1, NAME);
			try (var rows = statement.executeQuery()) {
				assertTrue(rows.next());
				return rows.getLong(1);
			}
		}
	}
}
