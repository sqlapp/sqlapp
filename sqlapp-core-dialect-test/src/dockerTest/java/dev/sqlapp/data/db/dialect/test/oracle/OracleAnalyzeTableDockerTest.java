package dev.sqlapp.data.db.dialect.test.oracle;

import static org.junit.jupiter.api.Assertions.*;

import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.oracle.sql.OracleAnalyzeTableFactory;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Table;

/** Disposable containers only; no configured external database. */
class OracleAnalyzeTableDockerTest {
	@ParameterizedTest
	@ValueSource(strings = {"gvenzl/oracle-xe:18-slim-faststart", "gvenzl/oracle-free:23-slim-faststart"})
	void gathersStatisticsAndPropagatesPrivilegeAndLockedStatisticsFailures(String image) throws Exception {
		try (var container = new GenericContainer<>(image).withExposedPorts(1521)
				.withEnv("ORACLE_PASSWORD", "testpass").withEnv("APP_USER", "test")
				.withEnv("APP_USER_PASSWORD", "test")
				.waitingFor(Wait.forLogMessage(".*DATABASE IS READY TO USE!.*", 1)
						.withStartupTimeout(Duration.ofMinutes(5)))) {
			container.start();
			String service = image.contains("oracle-xe") ? "XEPDB1" : "FREEPDB1";
			String url = "jdbc:oracle:thin:@//" + container.getHost() + ":" + container.getMappedPort(1521) + "/" + service;
			try (var connection = DriverManager.getConnection(url, "test", "test"); var sql = connection.createStatement()) {
				String name = "Stats'.名";
				sql.execute("CREATE TABLE \"" + name + "\" (id NUMBER)");
				sql.execute("INSERT INTO \"" + name + "\" SELECT LEVEL FROM dual CONNECT BY LEVEL <= 20");
				connection.commit();
				var registry = DialectResolver.getInstance().getDialect(connection).createSqlFactoryRegistry();
				var table = new Table(name).setSchemaName("TEST");
				var factory = (OracleAnalyzeTableFactory) registry.getSqlFactory(table, SqlType.ANALYZE);
				factory.getOptions().setDecorateSchemaName(true);
				factory.setEstimatePercent(100.0);
				factory.setCascade(true);
				sql.execute(factory.createSql(table).getFirst().getSqlText());
				try (var query = connection.prepareStatement("SELECT num_rows, last_analyzed FROM user_tables WHERE table_name = ?")) {
					query.setString(1, name);
					try (var rows = query.executeQuery()) {
						assertTrue(rows.next());
						assertEquals(20, rows.getInt(1));
						assertNotNull(rows.getTimestamp(2));
					}
				}
				factory.getOptions().setDecorateSchemaName(false);
				sql.execute(factory.createSql(table).getFirst().getSqlText());
				factory.getOptions().setDecorateSchemaName(true);
				assertThrows(SQLException.class, () -> sql.execute(factory.createSql(
						new Table("OBJ$").setSchemaName("SYS")).getFirst().getSqlText()));
				sql.execute("BEGIN DBMS_STATS.LOCK_TABLE_STATS('" + table.getSchemaName()
						+ "', '\"" + name.replace("'", "''") + "\"'); END;");
				assertThrows(SQLException.class, () -> sql.execute(factory.createSql(table).getFirst().getSqlText()));
			}
		}
	}
}
