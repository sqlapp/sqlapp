/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.tidb;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.tidb.TiDB;
import dev.sqlapp.data.db.sql.SqlType;

class TiDbTiFlashIntegrationTest {
	@Test
	void replicaConfigurationRoundTripsAndQueriesActuallyUseTiFlash() throws Exception {
		assumeTrue("tiflash".equals(System.getProperty("sqlapp.test.tidb.topology")), "requires a TiFlash node");
		String database = TiDbTestServer.createDatabase("ti_flash_");
		try (var connection = TiDbTestServer.connect(database, null); var statement = connection.createStatement()) {
			statement.execute("CREATE TABLE events (id INT PRIMARY KEY, value INT)");
			statement.executeUpdate("INSERT INTO events VALUES (1,10),(2,20)");
			statement.execute("ALTER TABLE events SET TIFLASH REPLICA 1");
			long deadline = System.nanoTime() + Duration.ofMinutes(4).toNanos();
			boolean ready = false;
			while (System.nanoTime() < deadline) {
				try (var rows = statement.executeQuery("SELECT AVAILABLE FROM information_schema.TIFLASH_REPLICA WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='events'")) {
					if (rows.next() && rows.getBoolean(1)) { ready = true; break; }
				}
				Thread.sleep(500);
			}
			assertTrue(ready, "TiFlash replica did not become available");
			var dialect = DialectResolver.getInstance().getDialect(connection.getMetaData(),
					Map.of("tidb.readExtendedTableOptions", "true"));
			var reader = dialect.getCatalogReader().getSchemaReader().getTableReader();
			reader.setSchemaName(database); reader.setObjectName("events");
			var table = reader.getAllFull(connection).getFirst();
			assertEquals("1", table.getSpecifics().get(TiDB.TIFLASH_REPLICAS));
			assertTrue(dialect.createSqlFactoryRegistry().createSql(table, SqlType.CREATE).getLast().getSqlText()
					.contains("SET TIFLASH REPLICA 1"));
			statement.execute("SET SESSION tidb_isolation_read_engines='tiflash,tidb'");
			try (var rows = statement.executeQuery("EXPLAIN SELECT SUM(value) FROM events")) {
				boolean usesTiFlash = false;
				while (rows.next()) {
					for (int i = 1; i <= rows.getMetaData().getColumnCount(); i++) {
						String value = rows.getString(i);
						usesTiFlash |= value != null && value.toLowerCase(java.util.Locale.ROOT).contains("tiflash");
					}
				}
				assertTrue(usesTiFlash, "the actual query plan must select the TiFlash store");
			}
			try (var rows = statement.executeQuery("SELECT SUM(value) FROM events")) {
				assertTrue(rows.next()); assertEquals(30, rows.getInt(1));
			}
		} finally { TiDbTestServer.dropDatabase(database); }
	}
}
