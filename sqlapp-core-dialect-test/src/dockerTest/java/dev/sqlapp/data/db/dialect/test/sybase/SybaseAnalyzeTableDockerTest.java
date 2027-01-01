/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.sybase;

import static org.junit.jupiter.api.Assertions.*;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;

import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.sybase.sql.SybaseAnalyzeTableFactory;
import dev.sqlapp.data.db.dialect.sybase.sql.SybaseAnalyzeTableFactory.Scope;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Table;

/** Disposable containers only; no configured external database. */
class SybaseAnalyzeTableDockerTest {
	@Test
	void gathersColumnStatisticsOfEachScope() throws Exception {
		try (var container = new GenericContainer<>("blieusong/ase-server:latest")
				.withCreateContainerCmdModifier(command -> command.withHostName("ase-server")
						.withEntrypoint("/home/sybase/bin/entrypoint.sh").withWorkingDir("/home/sybase"))
				.withExposedPorts(5000)
				.waitingFor(Wait.forListeningPort().withStartupTimeout(Duration.ofMinutes(4)))) {
			container.start();
			try (var connection = connect("jdbc:jtds:sybase://" + container.getHost() + ":"
					+ container.getMappedPort(5000) + "/master"); var sql = connection.createStatement()) {
				System.out.println("ASE statistics verification: "
						+ connection.getMetaData().getDatabaseProductVersion());
				sql.execute("CREATE TABLE dbo.[stats table] (id INT NOT NULL, kind INT NOT NULL, note INT NOT NULL)");
				for (int i = 1; i <= 50; i++)
					sql.execute("INSERT INTO dbo.[stats table] VALUES (" + i + ", " + i % 5 + ", 0)");
				sql.execute("CREATE INDEX stats_index ON dbo.[stats table] (id, kind)");
				sql.execute("DELETE STATISTICS dbo.[stats table]");
				assertEquals(0, columns(connection));
				var table = new Table("stats table").setSchemaName("dbo");
				var factory = (SybaseAnalyzeTableFactory) DialectResolver.getInstance().getDialect(connection)
						.createSqlFactoryRegistry().getSqlFactory(table, SqlType.ANALYZE);
				factory.getOptions().setDecorateSchemaName(true);
				sql.execute(factory.createSql(table).getFirst().getSqlText());
				assertEquals(1, columns(connection));
				factory.setScope(Scope.INDEX_COLUMNS);
				sql.execute(factory.createSql(table).getFirst().getSqlText());
				assertEquals(2, columns(connection));
				factory.setScope(Scope.ALL_COLUMNS);
				factory.setSamplePercent(20);
				factory.getOptions().setDecorateSchemaName(false);
				sql.execute(factory.createSql(table).getFirst().getSqlText());
				assertEquals(3, columns(connection));
				assertThrows(SQLException.class,
						() -> sql.execute(factory.createSql(new Table("missing")).getFirst().getSqlText()));
			}
		}
	}

	private static Connection connect(String url) throws Exception {
		SQLException last = null;
		for (int attempt = 0; attempt < 60; attempt++) {
			try {
				return DriverManager.getConnection(url, "sa", "sybase");
			} catch (SQLException e) {
				last = e;
				Thread.sleep(2000);
			}
		}
		throw last;
	}

	/** Columns with statistics: formatid 100 with one column ID; longer arrays are densities. */
	private static long columns(Connection connection) throws SQLException {
		try (var statement = connection.createStatement();
				var rows = statement.executeQuery("SELECT COUNT(DISTINCT colidarray) FROM sysstatistics"
						+ " WHERE id = OBJECT_ID('dbo.stats table') AND formatid = 100 AND DATALENGTH(colidarray) = 1")) {
			assertTrue(rows.next());
			return rows.getLong(1);
		}
	}
}
