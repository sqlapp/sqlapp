/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.sybase;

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

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;

import dev.sqlapp.data.db.command.maintenance.ApplyMaintenanceCommand;
import dev.sqlapp.data.db.command.maintenance.PlanMaintenanceCommand;
import dev.sqlapp.data.db.maintenance.index.IndexItemResult;
import dev.sqlapp.data.db.maintenance.index.IndexPlanItem;
import dev.sqlapp.data.db.maintenance.index.IndexPlanItem.Action;
import dev.sqlapp.data.db.maintenance.index.IndexPolicyResult;
import net.sourceforge.jtds.jdbcx.JtdsDataSource;

/** Index maintenance through the commands. Disposable container only. */
class SybaseIndexMaintenanceDockerTest {

	@TempDir
	Path directory;

	@Test
	void maintainsIndexes() throws Exception {
		try (var container = new GenericContainer<>("blieusong/ase-server:latest")
				.withCreateContainerCmdModifier(command -> command.withHostName("ase-server")
						.withEntrypoint("/home/sybase/bin/entrypoint.sh").withWorkingDir("/home/sybase"))
				.withExposedPorts(5000)
				.waitingFor(Wait.forListeningPort().withStartupTimeout(Duration.ofMinutes(4)))) {
			container.start();
			try (var master = connect(container)) {
				execute(master, "CREATE DATABASE index_test ON master = 30");
				execute(master, "EXEC sp_addlogin limited, 'Passw0rd1'");
			}
			DataSource admin = source(container, "sa", "sybase");
			DataSource limited = source(container, "limited", "Passw0rd1");
			try (var connection = admin.getConnection()) {
				create(connection);
				Path policy = Files.writeString(directory.resolve("maintenance.yaml"),
						"indexes:\n  - id: all\n    minPageCount: 5\n");
				File plan = directory.resolve("plan.json").toFile();

				// 1. Plan: one item for each index partition
				IndexPolicyResult planned = plan(admin, policy, plan);
				assertEquals(IndexPolicyResult.Status.CHANGES, planned.status(), planned.issues().toString());
				assertEquals(Action.REBUILD, only(planned, "i x").action());
				assertTrue(only(planned, "i x").online());
				assertEquals(Action.REBUILD, only(planned, "pk x").action());
				assertEquals(Action.NONE, only(planned, "full_i").action(), only(planned, "full_i").toString());
				assertEquals(Action.NONE, only(planned, "ff_i").action(), only(planned, "ff_i").toString());
				assertEquals(List.of("other index: different maintenance rules"), only(planned, "apl_i").reasons());
				List<IndexPlanItem> local = items(planned, "rr_l");
				assertEquals(3, local.size());
				assertEquals(1, local.stream().filter(i -> i.action() == Action.REBUILD).count(), local.toString());
				assertEquals(Action.REBUILD, only(planned, "rr_g").action());

				// 2. The approved apply runs while a transaction changes a table
				try (var writer = admin.getConnection()) {
					writer.setAutoCommit(false);
					execute(writer, "UPDATE rr SET v = 'changed' WHERE id = 4");
					ApplyMaintenanceCommand apply = apply(admin, policy, plan);
					apply.run();
					List<String> executed = apply.getIndexResult().results().stream().map(IndexItemResult::executedSql)
							.filter(Objects::nonNull).sorted().toList();
					assertEquals(4, executed.size(), executed.toString());
					assertEquals("REORG REBUILD [dbo].[my ]]t] [i x]", executed.getFirst());
					assertTrue(executed.getLast().startsWith("REORG REBUILD [dbo].[rr] [rr_l] PARTITION [rr_l_"),
							executed.toString());
					writer.rollback();
				}

				// 3. Nothing is left to do
				IndexPolicyResult again = plan(admin, policy, directory.resolve("again.json").toFile());
				assertEquals(IndexPolicyResult.Status.NO_CHANGE, again.status(), again.items().toString());
				assertTrue(only(again, "i x").measurement().pageCount() * 2 < only(planned, "i x").measurement()
						.pageCount());

				// 4. A rebuild regardless of the numbers, and the refused setting
				Path forced = Files.writeString(directory.resolve("forced.yaml"),
						"indexes:\n  - id: all\n    tables: [dbo.full_t]\n    strategy: REBUILD\n");
				ApplyMaintenanceCommand rebuild = apply(admin, forced, null);
				rebuild.run();
				assertEquals(List.of("REORG REBUILD [dbo].[full_t] [full_i]"), rebuild.getIndexResult().results()
						.stream().map(IndexItemResult::executedSql).filter(Objects::nonNull).toList());
				Path offline = Files.writeString(directory.resolve("offline.yaml"),
						"indexes:\n  - id: all\n    rebuild:\n      online: OFF\n");
				assertThrows(RuntimeException.class,
						() -> plan(admin, offline, directory.resolve("offline.json").toFile()));

				// 5. A user without sa_role maintains only the own tables
				IndexPolicyResult own = plan(limited, policy, directory.resolve("own.json").toFile());
				assertEquals(List.of("not measured"), only(own, "i x").reasons());
				assertTrue(only(own, "own_i").measurement().measured());
				Path ownPolicy = Files.writeString(directory.resolve("own.yaml"),
						"indexes:\n  - id: all\n    tables: [limited.own]\n    strategy: REBUILD\n");
				ApplyMaintenanceCommand granted = apply(limited, ownPolicy, null);
				granted.run();
				assertEquals("REORG REBUILD [limited].[own] [own_i]",
						granted.getIndexResult().results().getFirst().executedSql());
				ApplyMaintenanceCommand denied = apply(limited, forced, null);
				assertThrows(RuntimeException.class, denied::run);
				assertTrue(denied.getIndexResult().results().toString().contains("sa_role"),
						denied.getIndexResult().results().toString());
			}
		}
	}

	private static void create(Connection connection) throws SQLException {
		execute(connection, "EXEC sp_adduser limited");
		execute(connection, "CREATE TABLE [my ]]t] (id INT NOT NULL, v VARCHAR(100) NOT NULL, "
				+ "CONSTRAINT [pk x] PRIMARY KEY NONCLUSTERED (id)) LOCK DATAROWS");
		execute(connection, "CREATE INDEX [i x] ON [my ]]t] (v)");
		execute(connection, "INSERT INTO [my ]]t] SELECT a.number * 100 + b.number, "
				+ "REPLICATE(CHAR(65 + b.number % 26), 60) + CONVERT(VARCHAR(10), a.number * 100 + b.number) "
				+ "FROM master..spt_values a, master..spt_values b "
				+ "WHERE a.type = 'P' AND b.type = 'P' AND a.number < 100 AND b.number < 100");
		execute(connection, "DUMP TRANSACTION index_test WITH TRUNCATE_ONLY");
		for (String sql : new String[] {
				"CREATE TABLE rr (id INT NOT NULL, v VARCHAR(100) NOT NULL) LOCK DATAROWS PARTITION BY ROUNDROBIN 3",
				"CREATE INDEX rr_l ON rr (v) LOCAL INDEX", "CREATE INDEX rr_g ON rr (id)",
				"INSERT INTO rr SELECT * FROM [my ]]t]",
				"CREATE TABLE apl (id INT NOT NULL, v VARCHAR(100) NOT NULL) LOCK ALLPAGES",
				"INSERT INTO apl SELECT * FROM [my ]]t]", "CREATE INDEX apl_i ON apl (v)",
				"CREATE TABLE full_t (id INT NOT NULL, v VARCHAR(100) NOT NULL) LOCK DATAPAGES",
				"INSERT INTO full_t SELECT * FROM [my ]]t]", "CREATE INDEX full_i ON full_t (v)",
				"CREATE TABLE ff (id INT NOT NULL, v VARCHAR(100) NOT NULL) LOCK DATAROWS",
				"INSERT INTO ff SELECT * FROM [my ]]t]", "CREATE INDEX ff_i ON ff (id)",
				"EXEC sp_chgattribute 'ff.ff_i', 'fillfactor', 30", "REORG REBUILD ff ff_i",
				"DELETE FROM [my ]]t] WHERE id % 4 <> 0", "DELETE FROM rr WHERE id % 4 <> 0",
				"CREATE TABLE limited.own (id INT NOT NULL) LOCK DATAROWS", "CREATE INDEX own_i ON limited.own (id)" }) {
			execute(connection, sql);
			// the log of the small database would fill up, and the server then waits
			execute(connection, "DUMP TRANSACTION index_test WITH TRUNCATE_ONLY");
		}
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

	private static List<IndexPlanItem> items(IndexPolicyResult result, String index) {
		return result.items().stream().filter(i -> index.equals(i.measurement().indexName())).toList();
	}

	private static IndexPlanItem only(IndexPolicyResult result, String index) {
		List<IndexPlanItem> items = items(result, index);
		assertEquals(1, items.size(), result.items().toString());
		return items.getFirst();
	}

	private static DataSource source(GenericContainer<?> container, String user, String password) {
		var source = new JtdsDataSource();
		source.setServerType(2);
		source.setServerName(container.getHost());
		source.setPortNumber(container.getMappedPort(5000));
		source.setDatabaseName("index_test");
		source.setUser(user);
		source.setPassword(password);
		return source;
	}

	private static Connection connect(GenericContainer<?> container) throws Exception {
		for (int i = 0;; i++) {
			try {
				return DriverManager.getConnection("jdbc:jtds:sybase://" + container.getHost() + ":"
						+ container.getMappedPort(5000) + "/master", "sa", "sybase");
			} catch (SQLException e) {
				if (i == 60)
					throw e;
				Thread.sleep(2000);
			}
		}
	}

	private static void execute(Connection connection, String sql) throws SQLException {
		try (var statement = connection.createStatement()) {
			statement.execute(sql);
		}
	}
}
