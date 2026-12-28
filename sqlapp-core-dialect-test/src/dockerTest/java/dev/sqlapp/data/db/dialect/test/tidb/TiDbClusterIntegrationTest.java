/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.tidb;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.maintenance.TableIdentity;

class TiDbClusterIntegrationTest {
	@Test
	void maintenanceLocksExcludeRunsOnAnotherSqlNodeAndReleaseAfterTheTransaction() throws Exception {
		assumeTrue(TiDbTestServer.distributed(), "requires a PD/TiKV topology");
		String database = TiDbTestServer.createDatabase("ti_lock_");
		try (var first = TiDbTestServer.connect(database, null); var second = TiDbTestServer.secondaryConnection(database)) {
			first.setAutoCommit(false);
			second.setAutoCommit(false);
			var dialect = DialectResolver.getInstance().getDialect(first.getMetaData(),
					Map.of("tidb.maintenanceClusterId", "cluster-lock-fixture"));
			var support = dialect.createMaintenanceSessionSupport();
			var table = new TableIdentity(0, database, "lock_target");
			try {
				assertTrue(support.tryLock(first, table));
				assertFalse(support.tryLock(second, table));
				first.commit();
				support.transactionEnded(first);
				assertTrue(support.tryLock(second, table));
			} finally {
				support.runEnded(first);
				support.runEnded(second);
			}
			String before;
			try (var statement = first.createStatement(); var rows = statement.executeQuery("SELECT @@innodb_lock_wait_timeout")) {
				assertTrue(rows.next()); before = rows.getString(1);
			}
			support.setTimeouts(first, Duration.ofSeconds(2), Duration.ofSeconds(3));
			support.runEnded(first);
			try (var statement = first.createStatement(); var rows = statement.executeQuery("SELECT @@innodb_lock_wait_timeout")) {
				assertTrue(rows.next()); assertEquals(before, rows.getString(1));
			}
		} finally { TiDbTestServer.dropDatabase(database); }
	}
}
