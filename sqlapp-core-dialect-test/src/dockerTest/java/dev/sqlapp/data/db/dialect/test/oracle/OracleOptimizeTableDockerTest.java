/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.oracle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.oracle.sql.OracleOptimizeTableFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Table;

/** Disposable containers only; no configured external database. */
class OracleOptimizeTableDockerTest {

	@ParameterizedTest
	@CsvSource({ "gvenzl/oracle-xe:18-slim-faststart, XEPDB1", "gvenzl/oracle-free:23-slim-faststart, FREEPDB1" })
	void releasesTheSpaceOfDeletedRows(String image, String service) throws Exception {
		try (var container = new GenericContainer<>(image).withExposedPorts(1521).withEnv("ORACLE_PASSWORD", "testpass")
				.withEnv("APP_USER", "test").withEnv("APP_USER_PASSWORD", "test")
				.waitingFor(Wait.forLogMessage(".*DATABASE IS READY TO USE!.*", 1)
						.withStartupTimeout(Duration.ofMinutes(5)))) {
			container.start();
			String url = "jdbc:oracle:thin:@//" + container.getHost() + ":" + container.getMappedPort(1521) + "/"
					+ service;
			try (var connection = DriverManager.getConnection(url, "test", "test");
					var sql = connection.createStatement()) {
				sql.execute("CREATE TABLE \"shrink t\" (id NUMBER, d NUMBER, f CHAR(200))");
				sql.execute("CREATE INDEX shrink_i ON \"shrink t\" (id)");
				sql.execute("CREATE TABLE PT (id NUMBER, d NUMBER, f CHAR(200)) PARTITION BY RANGE (d) "
						+ "(PARTITION p1 VALUES LESS THAN (5), PARTITION p2 VALUES LESS THAN (10))");
				for (String table : new String[] { "\"shrink t\"", "PT" }) {
					sql.execute("INSERT INTO " + table
							+ " SELECT LEVEL, MOD(LEVEL, 10), 'x' FROM dual CONNECT BY LEVEL <= 50000");
					sql.execute("DELETE FROM " + table + " WHERE MOD(id, 10) <> 0 OR id > 25000");
				}
				var table = new Table("shrink t").setSchemaName("TEST");
				var factory = (OracleOptimizeTableFactory) DialectResolver.getInstance().getDialect(connection)
						.createSqlFactoryRegistry().getSqlFactory(table, SqlType.OPTIMIZE);
				factory.getOptions().setDecorateSchemaName(true);

				// Row movement is disabled by default
				var refused = assertThrows(SQLException.class, () -> run(sql, factory, table));
				assertEquals(10636, refused.getErrorCode(), refused.getMessage());

				long before = blocks(sql, "shrink t");
				factory.setTemporaryRowMovement(true);
				run(sql, factory, table);
				assertTrue(blocks(sql, "shrink t") * 2 < before, before + " blocks before");
				assertEquals("DISABLED",
						text(sql, "SELECT row_movement FROM user_tables WHERE table_name = 'shrink t'"));
				assertEquals("VALID", text(sql, "SELECT status FROM user_indexes WHERE index_name = 'SHRINK_I'"));
				assertEquals("2500", text(sql, "SELECT COUNT(*) FROM \"shrink t\""));

				// Compact first, then release, on a partitioned table with row movement
				sql.execute("ALTER TABLE pt ENABLE ROW MOVEMENT");
				var partitioned = new Table("PT").setSchemaName("TEST");
				factory.setTemporaryRowMovement(false);
				before = blocks(sql, "PT");
				factory.setCompactOnly(true);
				run(sql, factory, partitioned);
				assertEquals(before, blocks(sql, "PT"));
				factory.setCompactOnly(false);
				run(sql, factory, partitioned);
				assertTrue(blocks(sql, "PT") < before, before + " blocks before");
			}
		}
	}

	private static void run(Statement sql, OracleOptimizeTableFactory factory, Table table) throws SQLException {
		for (SqlOperation operation : factory.createSql(table)) {
			sql.execute(operation.getSqlText());
		}
	}

	private static long blocks(Statement sql, String table) throws SQLException {
		return Long.parseLong(text(sql, "SELECT SUM(blocks) FROM user_segments WHERE segment_name = '" + table + "'"));
	}

	private static String text(Statement sql, String query) throws SQLException {
		try (var rows = sql.executeQuery(query)) {
			assertTrue(rows.next());
			return rows.getString(1);
		}
	}
}
