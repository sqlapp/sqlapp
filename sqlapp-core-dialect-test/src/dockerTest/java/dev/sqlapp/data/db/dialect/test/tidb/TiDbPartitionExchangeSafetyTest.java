/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.tidb;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;

/** Documents the write-fencing gap that keeps exchange-based detach unsupported. */
class TiDbPartitionExchangeSafetyTest {
	@Test
	void aMaintenanceNamedLockDoesNotFenceWritesBetweenExchangeAndPartitionDrop() throws Exception {
		String database = TiDbTestServer.createDatabase("ti_exchange_");
		try (var connection = TiDbTestServer.connect(database, null); var statement = connection.createStatement();
				var other = TiDbTestServer.connect(database, null); var writer = other.createStatement()) {
			statement.execute("CREATE TABLE parent_rows (k INT NOT NULL) PARTITION BY RANGE(k) "
					+ "(PARTITION p_old VALUES LESS THAN(10), PARTITION p_future VALUES LESS THAN(MAXVALUE))");
			statement.execute("CREATE TABLE detached_rows (k INT NOT NULL)");
			statement.execute("INSERT INTO parent_rows VALUES(1)");
			try (var rows = statement.executeQuery("SELECT GET_LOCK('" + database + "',1)")) {
				assertTrue(rows.next()); assertEquals(1, rows.getInt(1));
			}
			try {
				statement.execute("ALTER TABLE parent_rows EXCHANGE PARTITION p_old WITH TABLE detached_rows");
				assertEquals(1, writer.executeUpdate("INSERT INTO parent_rows VALUES(2)"));
				try (var rows = writer.executeQuery("SELECT COUNT(*) FROM parent_rows WHERE k=2")) {
					assertTrue(rows.next()); assertEquals(1, rows.getInt(1));
				}
				statement.execute("ALTER TABLE parent_rows DROP PARTITION p_old");
				try (var rows = statement.executeQuery("SELECT k FROM detached_rows")) {
					assertTrue(rows.next()); assertEquals(1, rows.getInt(1)); assertFalse(rows.next());
				}
				try (var rows = statement.executeQuery("SELECT COUNT(*) FROM parent_rows WHERE k=2")) {
					assertTrue(rows.next()); assertEquals(0, rows.getInt(1));
				}
			} finally { statement.executeQuery("SELECT RELEASE_LOCK('" + database + "')").close(); }
		} finally { TiDbTestServer.dropDatabase(database); }
	}
}
