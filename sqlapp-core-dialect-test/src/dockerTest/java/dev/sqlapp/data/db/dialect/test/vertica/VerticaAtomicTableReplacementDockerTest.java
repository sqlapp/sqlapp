/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.vertica;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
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
import dev.sqlapp.data.db.dialect.test.RowPurgeDockerScenarios;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.bulk.migration.AtomicTableReplacementProvider;

/** Staged replacement ({@code targetPreparation: STAGED_REPLACE}) on a disposable Vertica server. */
class VerticaAtomicTableReplacementDockerTest {

	@TempDir
	Path directory;

	@Test
	@Timeout(value = 13, unit = TimeUnit.MINUTES, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
	void replacesRowsInOneTransaction() throws Exception {
		try (var container = new GenericContainer<>("ratiopbc/vertica-ce:v25.1.0-0").withExposedPorts(5433).waitingFor(
				Wait.forLogMessage(".*Vertica is now running.*\\n", 1).withStartupTimeout(Duration.ofMinutes(10)))) {
			container.start();
			DataSource from = source(container, "src");
			DataSource to = source(container, "tgt");
			try (Connection admin = connect(container, "public"); Statement s = admin.createStatement()) {
				s.execute("CREATE SCHEMA src");
				s.execute("CREATE SCHEMA tgt");
			}
			try (Connection connection = to.getConnection(); Statement sql = connection.createStatement()) {
				System.out.println("Vertica staged replacement verification: "
						+ connection.getMetaData().getDatabaseProductVersion());
				rejectsTablesWithSideEffects(connection, sql);
			}
			replaces(from, to);
			copiesNewerRows(from, to);
		}
	}

	private static void rejectsTablesWithSideEffects(Connection connection, Statement sql) throws SQLException {
		var provider = AtomicTableReplacementProvider.resolve(DialectResolver.getInstance().getDialect(connection));
		provider.validate(connection);
		sql.execute("CREATE TABLE \"plain 表\" (id INT PRIMARY KEY, x INT)");
		sql.execute("CREATE TABLE computed (id INT, x INT DEFAULT id + 1)");
		sql.execute("CREATE TABLE auto_id (id IDENTITY(1, 1), x INT)");
		sql.execute("CREATE GLOBAL TEMPORARY TABLE temp (id INT)");
		sql.execute("CREATE FLEX TABLE flex (id INT)");
		sql.execute("CREATE EXTERNAL TABLE ext (id INT) AS COPY FROM '/tmp/none'");
		sql.execute("CREATE TABLE secured (id INT)");
		sql.execute("CREATE ACCESS POLICY ON secured FOR ROWS WHERE id > 10 ENABLE");
		sql.execute("CREATE TABLE unsecured (id INT)");
		sql.execute("CREATE ACCESS POLICY ON unsecured FOR ROWS WHERE id > 10 DISABLE");
		sql.execute("CREATE VIEW v AS SELECT id FROM secured");
		Map<String, String> expected = Map.of("auto_id", "IDENTITY", "temp", "temporary", "flex", "flex table", "ext",
				"external", "secured", "access policy", "v", "not a table", "plain", "not a table");
		for (var entry : expected.entrySet()) {
			var e = assertThrows(IllegalArgumentException.class,
					() -> provider.validateTables(connection, List.of(table(entry.getKey()))));
			assertTrue(e.getMessage().contains(entry.getValue()), e.getMessage());
		}
		List<Table> accepted = new ArrayList<>(List.of(table("plain 表"), table("computed"), table("unsecured")));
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
				s.execute("CREATE TABLE parent (id INT PRIMARY KEY, txt VARCHAR(40))");
				s.execute("CREATE TABLE child (id INT PRIMARY KEY, parent_id INT "
						+ "REFERENCES parent (id), txt VARCHAR(40)" + (database == to ? ", CONSTRAINT child_c CHECK (txt <> 'bad') ENABLED" : "")
						+ ")");
			}
		}
		try (Connection connection = from.getConnection(); Statement s = connection.createStatement()) {
			s.execute("INSERT INTO parent SELECT n, 'row ' || n FROM (SELECT ROW_NUMBER() OVER () AS n "
					+ "FROM v_catalog.columns a CROSS JOIN v_catalog.columns b LIMIT 2000) s");
			s.execute("INSERT INTO child SELECT id, id, txt FROM parent");
			s.execute("UPDATE child SET txt = 'bad' WHERE id = 2000");
		}
		try (Connection connection = to.getConnection(); Statement s = connection.createStatement()) {
			s.execute("INSERT INTO parent VALUES (99999, 'old')");
			s.execute("INSERT INTO child VALUES (1, 99999, 'old')");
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
				s.execute("DROP TABLE \"" + target.stageTable() + "\"");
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
						waited.set(parentRequested(to));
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
		assertTrue(waited.get(), "the replacement waits for the writer");
		assertEquals("2000/2000", state(to));
		assertEquals(0, number(to, "SELECT COUNT(*) FROM v_catalog.tables WHERE table_name ILIKE 'sqlapp!_stg%' ESCAPE '!'"));
	}

	private void copiesNewerRows(DataSource from, DataSource to) throws Exception {
		try (Connection connection = from.getConnection(); Statement s = connection.createStatement()) {
			s.execute("INSERT INTO child VALUES (2001, 1, 'new')");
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
				"formatVersion: 1\nsource: from\ntarget: to\nsourceSchema: src\ntargetSchema: tgt\n"
						+ "schemaMode: CREATE_MISSING\n" + settings);
	}

	/** The job requests a lock on the parent, which the writer has changed. */
	private static boolean parentRequested(DataSource database) throws SQLException {
		if (number(database, "SELECT COUNT(*) FROM v_monitor.locks WHERE object_name = 'Table:tgt.parent' "
				+ "AND lock_scope = 'REQUESTED'") == 0) {
			return false;
		}
		assertEquals("1/1", state(database), "other sessions still read the old rows");
		return true;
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
		return new Table(name).setSchemaName("tgt");
	}

	private static DataSource source(GenericContainer<?> container, String schema) {
		return RowPurgeDockerScenarios.dataSource(() -> connect(container, schema));
	}

	private static Connection connect(GenericContainer<?> container, String schema) throws SQLException {
		return DriverManager.getConnection("jdbc:vertica://" + container.getHost() + ":" + container.getMappedPort(5433)
				+ "/VMart?ConnSettings=SET+SEARCH_PATH+TO+" + schema, "dbadmin", "");
	}
}
