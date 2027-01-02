/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.sybase;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import javax.sql.DataSource;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;

import dev.sqlapp.data.db.command.migration.transfer.TransferJobExecutionService;
import dev.sqlapp.data.db.command.migration.transfer.TransferStagedReplacement.State;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.test.CountingJdbc;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.bulk.migration.AtomicTableReplacementProvider;
import net.sourceforge.jtds.jdbcx.JtdsDataSource;

/** Staged replacement ({@code targetPreparation: STAGED_REPLACE}) on a disposable SAP ASE server. */
class SybaseAtomicTableReplacementDockerTest {

	@TempDir
	Path directory;

	@Test
	@Timeout(value = 9, unit = TimeUnit.MINUTES, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
	void replacesRowsInOneTransaction() throws Exception {
		try (var container = new GenericContainer<>("blieusong/ase-server:latest")
				.withCreateContainerCmdModifier(command -> command.withHostName("ase-server")
						.withEntrypoint("/home/sybase/bin/entrypoint.sh").withWorkingDir("/home/sybase"))
				.withExposedPorts(5000)
				.waitingFor(Wait.forListeningPort().withStartupTimeout(Duration.ofMinutes(4)))) {
			container.start();
			try (Connection master = first(source(container, "master")); Statement s = master.createStatement()) {
				for (String database : List.of("src_db", "tgt_db")) {
					s.execute("CREATE DATABASE " + database + " ON master = 20");
				}
			}
			DataSource from = source(container, "src_db");
			DataSource to = source(container, "tgt_db");
			try (Connection connection = to.getConnection(); Statement sql = connection.createStatement()) {
				rejectsTablesWithSideEffects(connection, sql);
			}
			replaces(from, to);
			copiesNewerRows(from, to);
		}
	}

	private static void rejectsTablesWithSideEffects(Connection connection, Statement sql) throws SQLException {
		var provider = AtomicTableReplacementProvider.resolve(DialectResolver.getInstance().getDialect(connection));
		provider.validate(connection);
		sql.execute("CREATE TABLE [plain ]]t] (id INT PRIMARY KEY, x INT)");
		sql.execute("CREATE TABLE trg (id INT)");
		sql.execute("CREATE TRIGGER trg_t ON trg FOR DELETE AS PRINT 'deleted'");
		sql.execute("CREATE TABLE computed (id INT, x AS id + 1)");
		sql.execute("CREATE TABLE versioned (id INT, ts timestamp)");
		sql.execute("CREATE TABLE auto_id (id NUMERIC(10) IDENTITY, x INT)");
		sql.execute("CREATE VIEW v AS SELECT id FROM trg");
		Map<String, String> expected = Map.of("trg", "trigger", "computed", "computed column", "versioned",
				"timestamp column", "v", "not an ordinary table", "PLAIN", "not found");
		for (var entry : expected.entrySet()) {
			var e = assertThrows(IllegalArgumentException.class,
					() -> provider.validateTables(connection, List.of(table(entry.getKey()))));
			assertTrue(e.getMessage().contains(entry.getValue()), e.getMessage());
		}
		List<Table> accepted = new ArrayList<>(List.of(table("plain ]t"), table("auto_id")));
		for (int i = 0; i < 5; i++) {
			sql.execute("CREATE TABLE batch_" + i + " (id INT)");
			accepted.add(table("batch_" + i));
		}
		AtomicInteger count = new AtomicInteger();
		provider.validateTables(CountingJdbc.wrap(connection, text -> true, count), accepted);
		assertEquals(1, count.get());
		connection.setAutoCommit(false);
		for (String lock : provider.lockSql(DialectResolver.getInstance().getDialect(connection), accepted)) {
			sql.execute(lock);
		}
		connection.rollback();
		connection.setAutoCommit(true);
	}

	private void replaces(DataSource from, DataSource to) throws Exception {
		for (DataSource database : List.of(from, to)) {
			try (Connection connection = database.getConnection(); Statement s = connection.createStatement()) {
				s.execute("CREATE TABLE parent (id INT NOT NULL PRIMARY KEY, txt VARCHAR(40) NULL)");
				s.execute("CREATE TABLE child (id NUMERIC(10) IDENTITY PRIMARY KEY, parent_id INT NULL "
						+ "REFERENCES parent (id), txt VARCHAR(40) NULL" + (database == to ? ", CHECK (txt <> 'bad')" : "")
						+ ")");
				s.execute("CREATE INDEX child_t ON child (txt, parent_id)");
			}
		}
		try (Connection connection = from.getConnection(); Statement s = connection.createStatement()) {
			s.execute("INSERT INTO parent SELECT a.number * 50 + b.number, 'row ' + CONVERT(VARCHAR(10), b.number) "
					+ "FROM master..spt_values a, master..spt_values b "
					+ "WHERE a.type = 'P' AND b.type = 'P' AND a.number < 40 AND b.number < 50");
			s.execute("INSERT INTO child (parent_id, txt) SELECT id, txt FROM parent ORDER BY id");
			s.execute("UPDATE child SET txt = 'bad' WHERE id = 2000");
		}
		try (Connection connection = to.getConnection(); Statement s = connection.createStatement()) {
			s.execute("INSERT INTO parent VALUES (99999, 'old')");
			s.execute("INSERT INTO child (parent_id, txt) VALUES (99999, 'old')");
		}
		String tables = "tables: [child, parent]\ntargetPreparation: STAGED_REPLACE\nchunkSize: 1000\n";
		var bindings = Map.of("from", from, "to", to);
		var service = new TransferJobExecutionService();

		// 1. A rejected row brings every old row back
		var review = service.review(job("rejected", tables), bindings, directory);
		var failure = assertThrows(TransferJobExecutionService.ExecutionException.class,
				() -> service.execute(review, bindings));
		assertEquals(State.ROLLED_BACK, failure.outcome().staging().state(), () -> failure.outcome().toString());
		assertEquals("1/1", state(to));

		// 2. The replacement waits for a writer and then replaces its rows too
		try (Connection connection = from.getConnection(); Statement s = connection.createStatement()) {
			s.execute("UPDATE child SET txt = 'good' WHERE id = 2000");
		}
		try (Connection connection = to.getConnection(); Statement s = connection.createStatement()) {
			for (var target : failure.outcome().staging().targets()) {
				s.execute("DROP TABLE [" + target.stageTable() + "]");
			}
		}
		var second = service.review(job("accepted", tables), bindings, directory);
		AtomicBoolean waited = new AtomicBoolean();
		try (Connection writer = to.getConnection(); Statement w = writer.createStatement()) {
			writer.setAutoCommit(false);
			w.execute("INSERT INTO parent VALUES (88888, 'late')");
			Thread commit = new Thread(() -> {
				try {
					for (int i = 0; i < 1200 && !waited.get(); i++) {
						Thread.sleep(100);
						waited.set(childLocked(to));
					}
					writer.commit();
				} catch (Exception e) {
					throw new IllegalStateException(e);
				}
			});
			commit.start();
			var result = service.execute(second, bindings);
			commit.join();
			assertEquals(State.COMMITTED, result.staging().state());
			assertTrue(result.verificationResult().isMatch());
		}
		assertTrue(waited.get(), "readers wait while the tables are locked");
		assertEquals("2000/2000", state(to));
		assertEquals(0, number(to, "SELECT COUNT(*) FROM sysobjects WHERE name LIKE 'SQLAPP!_STG%' ESCAPE '!'"));
	}

	private void copiesNewerRows(DataSource from, DataSource to) throws Exception {
		try (Connection connection = from.getConnection(); Statement s = connection.createStatement()) {
			s.execute("INSERT INTO child (parent_id, txt) VALUES (1, 'new')");
		}
		var bindings = Map.of("from", from, "to", to);
		var service = new TransferJobExecutionService();
		var result = service.execute(service.review(job("newer", "tables: [child]\ntargetPreparation: INCREMENTAL\n"
				+ "createForeignKeys: false\nincremental:\n  child: {cursor: id}\n"), bindings, directory), bindings);
		assertEquals(State.COMMITTED, result.staging().state());
		assertEquals("2000/2001", state(to));
	}

	private Path job(String name, String settings) throws Exception {
		return Files.writeString(directory.resolve(name + ".yaml"),
				"formatVersion: 1\nsource: from\ntarget: to\nsourceSchema: dbo\ntargetSchema: dbo\n"
						+ "schemaMode: CREATE_MISSING\n" + settings);
	}

	/** The child table is locked first, so a refused read of it means that the job waits for the parent. */
	private static boolean childLocked(DataSource database) throws SQLException {
		try (Connection connection = database.getConnection(); Statement s = connection.createStatement()) {
			s.execute("SET LOCK NOWAIT");
			try (var rows = s.executeQuery("SELECT COUNT(*) FROM child")) {
				rows.next();
				return false;
			}
		} catch (SQLException e) {
			if (e.getErrorCode() != 12205) {
				throw e;
			}
			return true;
		}
	}

	/** @return the committed row counts, as {@code parent/child} */
	private static String state(DataSource database) throws SQLException {
		return number(database, "SELECT COUNT(*) FROM parent") + "/" + number(database, "SELECT COUNT(*) FROM child");
	}

	private static int number(DataSource database, String sql) throws SQLException {
		try (Connection connection = database.getConnection();
				Statement s = connection.createStatement();
				var rows = s.executeQuery(sql)) {
			rows.next();
			return rows.getInt(1);
		}
	}

	private static Table table(String name) {
		return new Table(name).setSchemaName("dbo");
	}

	private static DataSource source(GenericContainer<?> container, String database) {
		var source = new JtdsDataSource();
		source.setServerType(2);
		source.setServerName(container.getHost());
		source.setPortNumber(container.getMappedPort(5000));
		source.setDatabaseName(database);
		source.setUser("sa");
		source.setPassword("sybase");
		return source;
	}

	private static Connection first(DataSource source) throws Exception {
		for (int i = 0;; i++) {
			try {
				return source.getConnection();
			} catch (SQLException e) {
				if (i == 60)
					throw e;
				Thread.sleep(2000);
			}
		}
	}
}
