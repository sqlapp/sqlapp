/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.command.migration.transfer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.Map;
import java.util.UUID;

import javax.sql.DataSource;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.zaxxer.hikari.HikariDataSource;

import dev.sqlapp.data.db.command.migration.transfer.TransferStagedReplacement.State;

/** Staged replacement and incremental copy with a SQLite file as the target. */
class TransferSqliteStagedReplacementTest {
	@TempDir
	Path directory;
	private HikariDataSource from;
	private HikariDataSource to;

	@BeforeEach
	void create() throws SQLException {
		from = database("from.db");
		to = database("to.db");
		for (DataSource database : new DataSource[] { from, to }) {
			String check = database == to ? " CHECK (TXT <> 'bad')" : "";
			execute(database, "PRAGMA journal_mode = WAL", "CREATE TABLE PARENT (ID INTEGER PRIMARY KEY, TXT TEXT)",
					"CREATE TABLE CHILD (ID INTEGER PRIMARY KEY, PARENT_ID INTEGER REFERENCES PARENT (ID), TXT TEXT" + check
							+ ")");
		}
		execute(from,
				"WITH RECURSIVE N(X) AS (SELECT 1 UNION ALL SELECT X + 1 FROM N WHERE X < 3000) INSERT INTO PARENT SELECT X, 'p' || X FROM N",
				"INSERT INTO CHILD SELECT ID, ID, 'c' FROM PARENT");
		execute(to, "INSERT INTO PARENT VALUES (1, 'old')", "INSERT INTO CHILD VALUES (9999, 1, 'old')");
	}

	@AfterEach
	void close() {
		from.close();
		to.close();
	}

	@Test
	void replacesRelatedTablesAndThenCopiesNewerRows() throws Exception {
		var outcome = run("tables: [CHILD, PARENT]\ntargetPreparation: STAGED_REPLACE\n");
		assertEquals(State.COMMITTED, outcome.staging().state());
		assertEquals("3000/3000/0", state());
		execute(from, "INSERT INTO CHILD VALUES (9999, 1, 'new')");
		outcome = run("tables: [CHILD]\ntargetPreparation: INCREMENTAL\ncreateForeignKeys: false\n"
				+ "incremental:\n  CHILD: {cursor: ID}\n");
		assertEquals(State.COMMITTED, outcome.staging().state());
		assertEquals("3000/3001/0", state());
	}

	@Test
	void bringsTheOldRowsBackWhenARowIsRejected() throws Exception {
		execute(from, "UPDATE CHILD SET TXT = 'bad' WHERE ID = 3000");
		var failure = assertThrows(TransferJobExecutionService.ExecutionException.class,
				() -> run("tables: [CHILD, PARENT]\ntargetPreparation: STAGED_REPLACE\n"));
		assertEquals(State.ROLLED_BACK, failure.outcome().staging().state());
		assertEquals("1/1/1", state());
	}

	@Test
	void refusesADatabaseWithoutWalAndATableWithATrigger() throws Exception {
		execute(to, "CREATE TRIGGER TR AFTER DELETE ON CHILD BEGIN DELETE FROM PARENT WHERE ID = OLD.PARENT_ID; END");
		assertRefused("it has a trigger");
		assertEquals("1/1/1", state());
		to.close();
		to = database("rollback-journal.db");
		execute(to, "CREATE TABLE PARENT (ID INTEGER PRIMARY KEY, TXT TEXT)");
		assertRefused("journal_mode = WAL");
	}

	private void assertRefused(String reason) {
		Throwable failure = assertThrows(Exception.class,
				() -> run("tables: [CHILD, PARENT]\ntargetPreparation: STAGED_REPLACE\n"));
		StringBuilder messages = new StringBuilder();
		for (Throwable t = failure; t != null; t = t.getCause()) {
			messages.append(t.getMessage()).append('\n');
		}
		assertTrue(messages.toString().contains(reason), messages.toString());
	}

	private TransferJobExecutionService.Outcome run(String settings) throws Exception {
		Path job = Files.writeString(directory.resolve(UUID.randomUUID() + ".yaml"),
				"formatVersion: 1\nsource: from\ntarget: to\nschemaMode: CREATE_MISSING\n" + settings);
		Map<String, DataSource> bindings = Map.of("from", from, "to", to);
		var service = new TransferJobExecutionService();
		return service.execute(service.review(job, bindings, directory), bindings);
	}

	/** @return rows of PARENT, rows of CHILD and old rows of CHILD */
	private String state() throws SQLException {
		try (var connection = to.getConnection();
				var statement = connection.createStatement();
				var rows = statement.executeQuery("SELECT (SELECT COUNT(*) FROM PARENT), (SELECT COUNT(*) FROM CHILD), "
						+ "(SELECT COUNT(*) FROM CHILD WHERE TXT = 'old')")) {
			rows.next();
			return rows.getInt(1) + "/" + rows.getInt(2) + "/" + rows.getInt(3);
		}
	}

	private HikariDataSource database(String file) {
		var database = new HikariDataSource();
		database.setJdbcUrl("jdbc:sqlite:" + directory.resolve(file));
		database.setConnectionInitSql("PRAGMA foreign_keys = ON");
		database.setMinimumIdle(0);
		return database;
	}

	private static void execute(DataSource database, String... texts) throws SQLException {
		try (var connection = database.getConnection(); var statement = connection.createStatement()) {
			for (String text : texts) {
				statement.execute(text);
			}
		}
	}
}
