/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.jdbcclient;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import dev.sqlapp.data.db.dialect.test.tidb.TiDbTestServer;
import dev.sqlapp.jdbc.client.ImportException;
import dev.sqlapp.jdbc.client.ImportRoute;
import dev.sqlapp.jdbc.client.StagingMode;
import dev.sqlapp.jdbc.client.WriteException;
import dev.sqlapp.jdbc.client.WriteOptions;
import dev.sqlapp.jdbc.client.IsolationLevel;

/** Shared client, generated-key, tree, transaction, audit and file-import contract on TiDB. */
class SqlappJdbcTiDbTest extends FileImportServerTest {
	private String database;

	@BeforeAll
	void startTiDb() throws Exception {
		database = TiDbTestServer.createDatabase("ti_client_");
		start(TiDbTestServer.url(database,
				"useCursorFetch=true&connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true"),
				TiDbTestServer.username(), TiDbTestServer.password());
	}

	@AfterAll
	void dropTiDbDatabase() throws Exception {
		stop();
		TiDbTestServer.dropDatabase(database);
	}

	@Override
	@Test
	void mergeOnAUniqueKeyWithNullValues() {
		var failure = assertThrows(WriteException.class,
				() -> client.merge(new Emp(null, "U1", "a"), WriteOptions.defaults().matchKey("code")));
		assertEquals(WriteException.Reason.UNSUPPORTED, failure.getReason());
	}

	@Override
	ImportRoute defaultRoute() { return ImportRoute.STAGING; }
	@Override
	boolean directLoad() { return false; }
	@Override
	boolean ignoresCase() { return false; }

	@Test
	void normalInsertEnforcesTheDeclaredForeignKey() throws Exception {
		try (var connection = dataSource.getConnection(); var statement = connection.createStatement()) {
			assertThrows(java.sql.SQLException.class,
					() -> statement.executeUpdate("INSERT INTO JC_EMP (CODE,DEPT_ID) VALUES ('BADFK',999)"));
		}
	}

	@Override
	@Test
	void theIsolationLevelIsAppliedAndRestored() throws java.sql.SQLException {
		final int before;
		try (var connection = dataSource.getConnection()) {
			before = connection.getTransactionIsolation();
		}
		assertThrows(WriteException.class,
				() -> client.inTransaction(IsolationLevel.SERIALIZABLE, tx -> null));
		int actual = client.inTransaction(IsolationLevel.READ_COMMITTED, tx ->
				tx.sql("SELECT 1").query((row, n) -> row.getStatement().getConnection().getTransactionIsolation()).single());
		assertEquals(java.sql.Connection.TRANSACTION_READ_COMMITTED, actual);
		try (var connection = dataSource.getConnection()) {
			assertEquals(before, connection.getTransactionIsolation());
		}
	}

	@Override
	@Test
	void importWithoutAStagingTable() {
		var failure = assertThrows(ImportException.class,
				() -> importing(client, "code,name\nFH1,new\n").matchKey("code").staging(StagingMode.NONE).merge());
		assertEquals(ImportException.Reason.UNSUPPORTED, failure.getReason());
	}
}
