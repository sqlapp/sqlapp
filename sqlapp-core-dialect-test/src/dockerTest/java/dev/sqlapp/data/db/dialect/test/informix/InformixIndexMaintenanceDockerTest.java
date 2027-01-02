/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.informix;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.Objects;

import javax.sql.DataSource;

import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;

import com.informix.jdbcx.IfxDataSource;

import dev.sqlapp.data.db.command.maintenance.ApplyMaintenanceCommand;
import dev.sqlapp.data.db.command.maintenance.PlanMaintenanceCommand;
import dev.sqlapp.data.db.maintenance.index.IndexItemResult;
import dev.sqlapp.data.db.maintenance.index.IndexPlanItem;
import dev.sqlapp.data.db.maintenance.index.IndexPlanItem.Action;
import dev.sqlapp.data.db.maintenance.index.IndexPolicyResult;

/** Index maintenance through the commands. Disposable containers only. */
class InformixIndexMaintenanceDockerTest {
	private static final String REPACK = "EXECUTE FUNCTION sysadmin:task('index repack shrink', '%s', DBINFO('dbname'), 'informix')";

	@TempDir
	Path directory;

	@ParameterizedTest
	@ValueSource(strings = { "ibmcom/informix-developer-database:12.10.FC12W1DE",
			"icr.io/informix/informix-developer-database:14.10.FC9W1DE",
			"icr.io/informix/informix-developer-database:15.0.1.0.3" })
	void maintainsIndexes(String image) throws Exception {
		try (var container = new GenericContainer<>(image).withPrivilegedMode(true).withEnv("LICENSE", "accept")
				.withEnv("STORAGE", "local").withEnv("SIZE", "small").withExposedPorts(9088)
				.waitingFor(Wait.forListeningPort().withStartupTimeout(Duration.ofMinutes(5)))) {
			container.start();
			String endpoint = "jdbc:informix-sqli://" + container.getHost() + ":" + container.getMappedPort(9088) + "/";
			createDatabase(endpoint);
			DataSource admin = source(container, "informix", "in4mix");
			try (var connection = admin.getConnection()) {
				create(connection);
				// a partition keeps the pages of its first extent
				Path policy = Files.writeString(directory.resolve("maintenance.yaml"),
						"indexes:\n  - id: all\n    minPageCount: 60\n");
				File plan = directory.resolve("plan.json").toFile();

				// 1. Plan: a fragmented index is one item, and the numbers are live
				IndexPolicyResult planned = plan(admin, policy, plan);
				assertEquals(IndexPolicyResult.Status.CHANGES, planned.status(), planned.issues().toString());
				for (String index : List.of("T_Id", "t_mixed", "fr_id")) {
					assertEquals(Action.REBUILD, item(planned, index).action(), item(planned, index).toString());
					assertTrue(item(planned, index).online());
				}
				assertEquals(Action.NONE, item(planned, "full_id").action(), item(planned, "full_id").toString());
				assertTrue(item(planned, "off_id").measurement().disabled());
				assertEquals(List.of("other index: different maintenance rules"), item(planned, "t_func").reasons());

				// 2. An open transaction stops the repack after the lock timeout
				Path onlyT = Files.writeString(directory.resolve("t.yaml"),
						"indexes:\n  - id: all\n    minPageCount: 60\n    tables: [informix.t]\n");
				try (var writer = admin.getConnection()) {
					writer.setAutoCommit(false);
					execute(writer, "INSERT INTO t VALUES (90000001, 'x', 1)");
					ApplyMaintenanceCommand waiting = apply(admin, onlyT, null);
					long start = System.nanoTime();
					assertThrows(RuntimeException.class, waiting::run);
					assertTrue(System.nanoTime() - start < 60_000_000_000L);
					assertTrue(waiting.getIndexResult().results().toString().contains("could not be locked"),
							waiting.getIndexResult().results().toString());
					writer.rollback();
				}
				ApplyMaintenanceCommand apply = apply(admin, policy, plan);
				apply.run();
				List<String> executed = executed(apply);
				assertTrue(executed.contains(REPACK.formatted("T_Id")), executed.toString());
				assertTrue(executed.contains(REPACK.formatted("fr_id")), executed.toString());

				// 3. Nothing is left to do, after the server has removed the deleted entries
				File next = directory.resolve("again.json").toFile();
				IndexPolicyResult again = plan(admin, policy, next);
				for (int i = 0; i < 20 && again.status() == IndexPolicyResult.Status.CHANGES; i++) {
					Thread.sleep(3000);
					apply(admin, policy, null).run();
					again = plan(admin, policy, next);
				}
				assertEquals(IndexPolicyResult.Status.NO_CHANGE, again.status(), again.items().toString());
				assertTrue(item(again, "T_Id").measurement().pageCount() * 4 < item(planned, "T_Id").measurement()
						.pageCount());

				// 4. A rebuild regardless of the numbers
				Path forced = Files.writeString(directory.resolve("forced.yaml"),
						"indexes:\n  - id: all\n    tables: [informix.t]\n    strategy: REBUILD\n");
				ApplyMaintenanceCommand rebuild = apply(admin, forced, null);
				rebuild.run();
				assertTrue(executed(rebuild).contains(REPACK.formatted("T_Id")), executed(rebuild).toString());

				// 5. A user without the administration API can plan only
				container.execInContainer("bash", "-c",
						"sudo useradd -m limited; echo limited:Limited9x | sudo chpasswd");
				execute(connection, "GRANT CONNECT TO limited");
				DataSource limited = source(container, "limited", "Limited9x");
				plan(limited, policy, directory.resolve("limited.json").toFile());
				ApplyMaintenanceCommand denied = apply(limited, forced, null);
				assertThrows(RuntimeException.class, denied::run);
				assertTrue(denied.getIndexResult().results().toString().contains("administration API"),
						denied.getIndexResult().results().toString());
				try (var sysadmin = DriverManager.getConnection(
						endpoint + "sysadmin:INFORMIXSERVER=informix;DELIMIDENT=Y", "informix", "in4mix")) {
					execute(sysadmin, "GRANT CONNECT TO limited");
				}
				ApplyMaintenanceCommand unprivileged = apply(limited, forced, null);
				assertThrows(RuntimeException.class, unprivileged::run);
				assertTrue(unprivileged.getIndexResult().results().toString().contains("Not authorized"),
						unprivileged.getIndexResult().results().toString());
			}
		}
	}

	private static void create(Connection connection) throws SQLException {
		for (String sql : new String[] { "CREATE TABLE t (id INT NOT NULL, v VARCHAR(40), n INT) LOCK MODE ROW",
				"CREATE FUNCTION plus_one(x INT) RETURNING INT WITH (NOT VARIANT); RETURN x + 1; END FUNCTION",
				"CREATE INDEX \"T_Id\" ON t (id)", "CREATE INDEX t_mixed ON t (v, n DESC)",
				"CREATE INDEX t_func ON t (plus_one(n))",
				"INSERT INTO t SELECT a.tabid * 1000 + b.tabid, 'value' || (a.tabid * 1000 + b.tabid), b.tabid "
						+ "FROM systables a, systables b WHERE a.tabid < 90 AND b.tabid < 90",
				"INSERT INTO t SELECT id + 100000, v || 'a', n FROM t",
				"INSERT INTO t SELECT id + 200000, v || 'b', n FROM t",
				"CREATE TABLE fr (id INT NOT NULL) FRAGMENT BY ROUND ROBIN PARTITION p1 IN rootdbs, "
						+ "PARTITION p2 IN rootdbs",
				"CREATE INDEX fr_id ON fr (id)", "INSERT INTO fr SELECT id FROM t",
				"CREATE TABLE full_t (id INT NOT NULL)", "CREATE INDEX full_id ON full_t (id)",
				"INSERT INTO full_t SELECT id FROM t", "CREATE TABLE off_t (id INT NOT NULL)",
				"CREATE INDEX off_id ON off_t (id)", "SET INDEXES off_id DISABLED",
				"DELETE FROM t WHERE MOD(id, 16) <> 0", "DELETE FROM fr WHERE MOD(id, 16) <> 0" }) {
			execute(connection, sql);
		}
	}

	private static List<String> executed(ApplyMaintenanceCommand command) {
		return command.getIndexResult().results().stream().map(IndexItemResult::executedSql).filter(Objects::nonNull)
				.toList();
	}

	private static IndexPolicyResult plan(DataSource source, Path policy, File output) {
		PlanMaintenanceCommand command = new PlanMaintenanceCommand();
		command.setDataSource(source);
		command.setPolicyFile(policy.toFile());
		command.setOutputFile(output);
		command.run();
		return command.getIndexResults().getFirst();
	}

	private ApplyMaintenanceCommand apply(DataSource source, Path policy, File plan) {
		ApplyMaintenanceCommand command = new ApplyMaintenanceCommand();
		command.setDataSource(source);
		command.setPolicyFile(policy.toFile());
		command.setApprovedPlanFile(plan);
		command.setRunDirectory(directory.resolve("runs").toFile());
		return command;
	}

	private static IndexPlanItem item(IndexPolicyResult result, String index) {
		return result.items().stream().filter(i -> index.equals(i.measurement().indexName())).findFirst()
				.orElseThrow(() -> new AssertionError(index + ": " + result.items()));
	}

	private static void createDatabase(String endpoint) throws Exception {
		SQLException last = null;
		for (int attempt = 0; attempt < 90; attempt++) {
			try (var setup = DriverManager.getConnection(endpoint + "sysmaster:INFORMIXSERVER=informix", "informix",
					"in4mix");
					var admin = DriverManager.getConnection(endpoint + "sysadmin:INFORMIXSERVER=informix", "informix",
							"in4mix")) {
				execute(setup, "CREATE DATABASE index_test WITH LOG");
				return;
			} catch (SQLException e) {
				last = e;
				Thread.sleep(2000);
			}
		}
		throw last;
	}

	private static DataSource source(GenericContainer<?> container, String user, String password) throws SQLException {
		var source = new IfxDataSource();
		source.setIfxIFXHOST(container.getHost());
		source.setPortNumber(container.getMappedPort(9088));
		source.setServerName("informix");
		source.setDatabaseName("index_test");
		source.setIfxDELIMIDENT(true);
		source.setUser(user);
		source.setPassword(password);
		return source;
	}

	private static void execute(Connection connection, String sql) throws SQLException {
		try (var statement = connection.createStatement()) {
			statement.execute(sql);
		}
	}
}
