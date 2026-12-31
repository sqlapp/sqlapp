/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.tidb;

import static org.junit.jupiter.api.Assertions.*;

import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.test.CountingJdbc;
import dev.sqlapp.data.db.dialect.tidb.TiDb76;

/** Pins the documented per-table metadata exceptions on each TiDB release. */
class TiDbMetadataQueryCountTest {
	@Test
	void extendedOptionsUseOneShowPerRequestedTableAndOneReplicaBatch() throws Exception {
		String database = TiDbTestServer.createDatabase("ti_extended_");
		try (var connection = TiDbTestServer.connect(database, null); var statement = connection.createStatement()) {
			statement.execute("CREATE TABLE first_table (id INT)");
			statement.execute("CREATE TABLE second_table (id INT)");
			var shows = new AtomicInteger();
			var replicas = new AtomicInteger();
			var counted = CountingJdbc.wrap(connection, sql -> {
				if (sql.contains("information_schema.TIFLASH_REPLICA")) replicas.incrementAndGet();
				return sql.startsWith("SHOW CREATE TABLE");
			}, shows);
			var dialect = DialectResolver.getInstance().getDialect(connection.getMetaData(),
					java.util.Map.of("tidb.readExtendedTableOptions", "true"));
			var reader = dialect.getCatalogReader().getSchemaReader().getTableReader();
			reader.setSchemaName(database);
			assertEquals(2, reader.getAllFull(counted).size());
			assertEquals(2, shows.get());
			assertEquals(1, replicas.get());
			reader.setObjectName("first_table");
			shows.set(0);
			replicas.set(0);
			assertEquals(1, reader.getAllFull(counted).size());
			assertEquals(1, shows.get());
			assertEquals(1, replicas.get());
		} finally {
			TiDbTestServer.dropDatabase(database);
		}
	}

	@Test
	void onlyAmbiguousDefaultsNeedOneShowPerTableAndReaderCanBeReused() throws Exception {
		String database = TiDbTestServer.createDatabase("ti_counts_");
		try (var connection = TiDbTestServer.connect(database, null); var statement = connection.createStatement()) {
			statement.execute("CREATE TABLE plain (id INT, value VARCHAR(40) DEFAULT 'plain')");
			statement.execute("CREATE TABLE ambiguous (id INT, a VARCHAR(40) DEFAULT (uuid()), b VARCHAR(40) DEFAULT 'uuid()')");
			var count = new AtomicInteger();
			var counted = CountingJdbc.wrap(connection, sql -> sql.startsWith("SHOW CREATE TABLE"), count);
			var dialect = DialectResolver.getInstance().getDialect(connection);
			var reader = dialect.getCatalogReader().getSchemaReader().getTableReader().getColumnReader();
			reader.setSchemaName(database);
			assertEquals(5, reader.getAllFull(counted).size());
			int expected = dialect instanceof TiDb76 ? 0 : 1;
			assertEquals(expected, count.get());
			reader.setObjectName("plain");
			count.set(0);
			assertEquals(2, reader.getAllFull(counted).size());
			assertEquals(0, count.get(), "no stale ambiguous defaults from the previous read");
		} finally {
			TiDbTestServer.dropDatabase(database);
		}
	}

	@Test
	void checkFallbackIsAbsentWithoutChecksAndScansEachBaseTableOnce() throws Exception {
		String database = TiDbTestServer.createDatabase("ti_checks_");
		try (var connection = TiDbTestServer.connect(database, null); var statement = connection.createStatement()) {
			statement.execute("CREATE TABLE first_table (id INT)");
			statement.execute("CREATE TABLE second_table (id INT)");
			var count = new AtomicInteger();
			var counted = CountingJdbc.wrap(connection, sql -> sql.startsWith("SHOW CREATE TABLE"), count);
			var dialect = DialectResolver.getInstance().getDialect(connection);
			var reader = dialect.getCatalogReader().getSchemaReader().getTableReader().getCheckConstraintReader();
			reader.setSchemaName(database);
			assertTrue(reader.getAllFull(counted).isEmpty());
			assertEquals(0, count.get());
			statement.execute("ALTER TABLE first_table ADD CONSTRAINT positive CHECK (id > 0)");
			statement.execute("ALTER TABLE second_table ADD CONSTRAINT "
					+ (dialect instanceof TiDb76 ? "positive_second" : "positive") + " CHECK (id > 1) NOT ENFORCED");
			count.set(0);
			var checks = reader.getAllFull(counted);
			assertEquals(2, checks.size());
			assertEquals(2, checks.stream().map(c -> c.getTableName()).distinct().count());
			assertEquals(2, count.get());
			assertEquals(Boolean.TRUE, checks.stream().filter(c -> c.getTableName().equals("first_table")).findFirst().orElseThrow().getEnforced());
			assertEquals(Boolean.FALSE, checks.stream().filter(c -> c.getTableName().equals("second_table")).findFirst().orElseThrow().getEnforced());
		} finally {
			TiDbTestServer.dropDatabase(database);
		}
	}
}
