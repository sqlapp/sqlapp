/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.oracle;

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
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;

import dev.sqlapp.data.db.command.migration.transfer.TransferJobExecutionService;
import dev.sqlapp.data.db.command.migration.transfer.TransferStagedReplacement.State;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.test.CountingJdbc;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.bulk.migration.AtomicTableReplacementProvider;
import oracle.jdbc.pool.OracleDataSource;

/** Staged replacement ({@code targetPreparation: STAGED_REPLACE}) on real Oracle databases. */
class OracleAtomicTableReplacementDockerTest {

	private static final String PASSWORD = "testpass";

	@TempDir
	Path directory;

	@ParameterizedTest
	@CsvSource({ "gvenzl/oracle-xe:18-slim-faststart, XEPDB1", "gvenzl/oracle-free:23-slim-faststart, FREEPDB1" })
	@Timeout(value = 6, unit = TimeUnit.MINUTES, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
	void replacesRowsInOneTransaction(String image, String service) throws Exception {
		try (GenericContainer<?> container = new GenericContainer<>(image).withExposedPorts(1521)
				.withEnv("ORACLE_PASSWORD", PASSWORD).waitingFor(Wait
						.forLogMessage(".*DATABASE IS READY TO USE!.*", 1).withStartupTimeout(Duration.ofMinutes(5)))) {
			container.start();
			try (Connection sys = dataSource(container, service, "sys as sysdba").getConnection();
					Statement admin = sys.createStatement()) {
				for (String user : List.of("src", "tgt", "other")) {
					admin.execute("CREATE USER " + user + " IDENTIFIED BY " + PASSWORD + " QUOTA UNLIMITED ON users");
					admin.execute("GRANT CREATE SESSION, CREATE TABLE, CREATE TRIGGER, CREATE SEQUENCE, CREATE PROCEDURE TO " + user);
				}
				admin.execute("GRANT CREATE ANY TRIGGER TO other");
				admin.execute("GRANT EXECUTE ON dbms_rls TO tgt");
			}
			OracleDataSource source = dataSource(container, service, "src");
			OracleDataSource target = dataSource(container, service, "tgt");
			try (Connection connection = target.getConnection(); Statement sql = connection.createStatement()) {
				System.out.println("Oracle staged replacement verification: "
						+ connection.getMetaData().getDatabaseProductVersion());
				rejectsTablesWithSideEffects(connection, sql, dataSource(container, service, "other"));
			}
			replaces(source, target);
			copiesNewerRows(source, target);
		}
	}

	private static void rejectsTablesWithSideEffects(Connection connection, Statement sql, OracleDataSource other)
			throws SQLException {
		var provider = AtomicTableReplacementProvider.resolve(DialectResolver.getInstance().getDialect(connection));
		provider.validate(connection);
		sql.execute("CREATE TABLE \"plain 表\" (id NUMBER PRIMARY KEY, x NUMBER)");
		// an index on an expression adds a hidden virtual column, which is harmless
		sql.execute("CREATE INDEX plain_f ON \"plain 表\" (x + 1)");
		sql.execute("CREATE TABLE trg (id NUMBER)");
		sql.execute("CREATE TRIGGER trg_t BEFORE INSERT ON trg FOR EACH ROW BEGIN NULL; END;");
		sql.execute("CREATE TABLE foreign_trg (id NUMBER)");
		try (Connection c = other.getConnection(); Statement s = c.createStatement()) {
			s.execute("CREATE TRIGGER other_t BEFORE INSERT ON tgt.foreign_trg FOR EACH ROW BEGIN NULL; END;");
		}
		sql.execute("CREATE TABLE secured (id NUMBER)");
		sql.execute("CREATE FUNCTION pol(s VARCHAR2, o VARCHAR2) RETURN VARCHAR2 IS BEGIN RETURN 'id > 10'; END;");
		sql.execute("BEGIN DBMS_RLS.ADD_POLICY(USER, 'SECURED', 'P1', USER, 'POL'); END;");
		sql.execute("CREATE TABLE always_id (id NUMBER GENERATED ALWAYS AS IDENTITY)");
		sql.execute("CREATE TABLE virt (id NUMBER, v NUMBER GENERATED ALWAYS AS (id + 1) VIRTUAL)");
		sql.execute("CREATE GLOBAL TEMPORARY TABLE temp (id NUMBER)");
		sql.execute("CREATE TABLE ro (id NUMBER)");
		sql.execute("ALTER TABLE ro READ ONLY");
		Map<String, String> expected = Map.of("TRG", "trigger", "FOREIGN_TRG", "trigger", "SECURED", "policy",
				"ALWAYS_ID", "GENERATED ALWAYS", "VIRT", "virtual column", "TEMP", "temporary", "RO", "read-only",
				"plain", "not found");
		for (var entry : expected.entrySet()) {
			var e = assertThrows(IllegalArgumentException.class,
					() -> provider.validateTables(connection, List.of(table(entry.getKey()))));
			assertTrue(e.getMessage().contains(entry.getValue()), e.getMessage());
		}
		sql.execute("ALTER TRIGGER trg_t DISABLE");
		List<Table> accepted = new ArrayList<>(List.of(table("plain 表"), table("TRG")));
		for (int i = 0; i < 5; i++) {
			sql.execute("CREATE TABLE batch_" + i + " (id NUMBER)");
			accepted.add(table("BATCH_" + i));
		}
		AtomicInteger count = new AtomicInteger();
		provider.validateTables(CountingJdbc.wrap(connection, text -> true, count), accepted);
		assertEquals(1, count.get());
	}

	private void replaces(OracleDataSource source, OracleDataSource target) throws Exception {
		try (Connection from = source.getConnection(); Connection to = target.getConnection()) {
			for (Connection connection : List.of(from, to)) {
				try (Statement s = connection.createStatement()) {
					s.execute("CREATE TABLE parent (id NUMBER(9) PRIMARY KEY, txt VARCHAR2(40))");
					s.execute("CREATE TABLE child (id NUMBER(9) PRIMARY KEY, parent_id NUMBER(9) REFERENCES parent, "
							+ "txt VARCHAR2(40)" + (connection == to ? ", CHECK (txt <> 'bad')" : "") + ")");
					s.execute("CREATE INDEX child_t ON child (txt, parent_id)");
				}
			}
			try (Statement s = from.createStatement(); Statement t = to.createStatement()) {
				// enough rows to split index blocks, which ends a SERIALIZABLE transaction
				s.execute("INSERT INTO parent SELECT LEVEL, RAWTOHEX(STANDARD_HASH(LEVEL, 'MD5')) FROM dual CONNECT BY LEVEL <= 10000");
				s.execute("INSERT INTO child SELECT id, id, txt FROM parent");
				s.execute("UPDATE child SET txt = 'bad' WHERE id = 10000");
				t.execute("INSERT INTO parent VALUES (99999, 'old')");
				t.execute("INSERT INTO child VALUES (1, 99999, 'old')");
			}
		}
		String tables = "tables: [CHILD, PARENT]\ntargetPreparation: STAGED_REPLACE\nchunkSize: 1000\n";

		// 1. A rejected row brings every old row back. The failure is in the staging copy when the
		// staging table has the constraint too, and in the final transaction otherwise
		Path rejected = job("rejected", tables);
		var bindings = Map.of("from", source, "to", target);
		var serviceApi = new TransferJobExecutionService();
		var review = serviceApi.review(rejected, bindings, directory);
		var failure = assertThrows(TransferJobExecutionService.ExecutionException.class,
				() -> serviceApi.execute(review, bindings));
		assertEquals(State.ROLLED_BACK, failure.outcome().staging().state());
		assertEquals("1/1", state(target));

		// 2. The replacement waits for a writer and then replaces its rows too; readers are not blocked
		try (Connection c = source.getConnection(); Statement s = c.createStatement()) {
			s.execute("UPDATE child SET txt = 'good' WHERE id = 10000");
		}
		drop(target, failure.outcome().staging().targets().stream().map(t -> t.stageTable()).toList());
		var second = serviceApi.review(job("accepted", tables), bindings, directory);
		try (Connection writer = target.getConnection(); Statement w = writer.createStatement()) {
			writer.setAutoCommit(false);
			w.execute("INSERT INTO parent VALUES (88888, 'late')");
			Thread commit = new Thread(() -> {
				try {
					// until the replacement waits for the lock
					for (int i = 0; i < 600 && !waiting(target); i++) {
						Thread.sleep(100);
					}
					writer.commit();
				} catch (Exception e) {
					throw new IllegalStateException(e);
				}
			});
			commit.start();
			var result = serviceApi.execute(second, bindings);
			commit.join();
			assertEquals(State.COMMITTED, result.staging().state());
			assertTrue(result.verificationResult().isMatch());
		}
		assertEquals("10000/10000", state(target));
		try (Connection c = target.getConnection(); Statement s = c.createStatement();
				var rows = s.executeQuery("SELECT COUNT(*) FROM user_tables WHERE table_name LIKE 'SQLAPP\\_STG%' ESCAPE '\\'")) {
			assertTrue(rows.next());
			assertEquals(0, rows.getInt(1));
		}
	}

	private void copiesNewerRows(OracleDataSource source, OracleDataSource target) throws Exception {
		try (Connection c = source.getConnection(); Statement s = c.createStatement()) {
			s.execute("INSERT INTO child VALUES (10001, 1, 'new')");
		}
		var bindings = Map.of("from", source, "to", target);
		var service = new TransferJobExecutionService();
		var result = service.execute(service.review(job("newer", "tables: [CHILD]\ntargetPreparation: INCREMENTAL\n"
				+ "createForeignKeys: false\nincremental:\n  CHILD: {cursor: ID}\n"), bindings, directory), bindings);
		assertEquals(State.COMMITTED, result.staging().state());
		assertEquals("10000/10001", state(target));
	}

	private Path job(String name, String settings) throws Exception {
		return Files.writeString(directory.resolve(name + ".yaml"),
				"formatVersion: 1\nsource: from\ntarget: to\nsourceSchema: SRC\ntargetSchema: TGT\n"
						+ "schemaMode: CREATE_MISSING\n" + settings);
	}

	/** @return whether the locks are requested, which the lock itself shows without V$ views */
	private static boolean waiting(OracleDataSource target) throws SQLException {
		try (Connection c = target.getConnection(); Statement s = c.createStatement();
				var rows = s.executeQuery("SELECT COUNT(*) FROM user_tables WHERE table_name LIKE 'SQLAPP\\_STG%' ESCAPE '\\'")) {
			rows.next();
			if (rows.getInt(1) < 2) {
				return false;
			}
		}
		// CHILD is locked first, so a refused lock on it means that PARENT is waited for
		try (Connection c = target.getConnection(); Statement s = c.createStatement()) {
			c.setAutoCommit(false);
			s.execute("LOCK TABLE child IN ROW EXCLUSIVE MODE NOWAIT");
			c.rollback();
			return false;
		} catch (SQLException e) {
			if (e.getErrorCode() != 54) {
				throw e;
			}
			assertEquals("1/1", state(target), "other sessions still read the old rows");
			return true;
		}
	}

	/** @return the committed row counts, as {@code parent/child} */
	private static String state(OracleDataSource source) throws SQLException {
		try (Connection c = source.getConnection(); Statement s = c.createStatement();
				var rows = s.executeQuery("SELECT (SELECT COUNT(*) FROM parent), (SELECT COUNT(*) FROM child) FROM dual")) {
			rows.next();
			return rows.getInt(1) + "/" + rows.getInt(2);
		}
	}

	private static void drop(OracleDataSource source, List<String> tables) throws SQLException {
		try (Connection c = source.getConnection(); Statement s = c.createStatement()) {
			for (String table : tables) {
				s.execute("DROP TABLE \"" + table + "\" PURGE");
			}
		}
	}

	private static Table table(String name) {
		return new Table(name).setSchemaName("TGT");
	}

	private static OracleDataSource dataSource(GenericContainer<?> container, String service, String user)
			throws SQLException {
		OracleDataSource source = new OracleDataSource();
		source.setURL("jdbc:oracle:thin:@//" + container.getHost() + ":" + container.getMappedPort(1521) + "/" + service);
		source.setUser(user);
		source.setPassword(PASSWORD);
		return source;
	}
}
