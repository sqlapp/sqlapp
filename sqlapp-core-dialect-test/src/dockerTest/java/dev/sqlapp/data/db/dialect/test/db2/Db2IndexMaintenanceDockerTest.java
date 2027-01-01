/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.db2;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

import javax.sql.DataSource;

import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.ibm.db2.jcc.DB2SimpleDataSource;

import dev.sqlapp.data.db.command.exceptions.CommandException;
import dev.sqlapp.data.db.command.maintenance.ApplyMaintenanceCommand;
import dev.sqlapp.data.db.command.maintenance.PlanMaintenanceCommand;
import dev.sqlapp.data.db.dialect.db2.partition.Db2PartitionApplySupport;
import dev.sqlapp.data.db.maintenance.MaintenanceOperation;
import dev.sqlapp.data.db.maintenance.index.IndexItemResult;
import dev.sqlapp.data.db.maintenance.index.IndexItemResult.Status;
import dev.sqlapp.data.db.maintenance.index.IndexPlanItem;
import dev.sqlapp.data.db.maintenance.index.IndexPlanItem.Action;
import dev.sqlapp.data.db.maintenance.index.IndexPolicyResult;

/**
 * Index maintenance through the plan and apply commands on disposable Db2
 * containers: REORGCHK numbers, cleanup, rebuilds of a table and of data
 * partitions, and the statistics after them.
 */
class Db2IndexMaintenanceDockerTest {

	private static final String POLICY = """
			indexes:
			  - id: all
			    minPageCount: 20
			    excludeTables: ["%s"]
			""";

	@TempDir
	Path directory;

	@ParameterizedTest
	@ValueSource(strings = { "icr.io/db2_community/db2:11.5.8.0", "icr.io/db2_community/db2:12.1.5.0" })
	void maintainsIndexes(String image) throws Exception {
		try (var container = new SqlReadyDb2Container(image)) {
			container.start();
			// The image accepts connections before it has configured the database
			for (int i = 0; i < 300 && !container.getLogs().contains("Setup has completed"); i++) {
				Thread.sleep(1000L);
			}
			DataSource admin = source(container, container.getUsername(), container.getPassword());
			try (var connection = admin.getConnection(); var sql = connection.createStatement()) {
				System.out.println("Db2 index maintenance verification: "
						+ connection.getMetaData().getDatabaseProductVersion());
				sql.execute("CALL SYSPROC.ADMIN_CMD('UPDATE DB CFG USING AUTO_MAINT OFF')");
				sql.execute("CREATE SCHEMA \"my s\"");
				sql.execute("CREATE TABLE \"my s\".\"T \"\"1\" (ID INT NOT NULL PRIMARY KEY, B VARCHAR(60))");
				sql.execute("CREATE INDEX APP.\"i x\" ON \"my s\".\"T \"\"1\" (B)");
				sql.execute("CREATE TABLE APP.LIGHT (ID INT NOT NULL PRIMARY KEY, B VARCHAR(60))");
				sql.execute("CREATE INDEX APP.LIGHT_B ON APP.LIGHT (B)");
				sql.execute("CREATE TABLE APP.PT (ID INT NOT NULL, D INT NOT NULL, B VARCHAR(60)) "
						+ "PARTITION BY RANGE (D) (STARTING 1 ENDING 30 EVERY 10)");
				sql.execute("CREATE INDEX APP.PT_P ON APP.PT (B) PARTITIONED");
				sql.execute("CREATE INDEX APP.PT_G ON APP.PT (ID) NOT PARTITIONED");
				sql.execute("CREATE TABLE APP.MDC (ID INT NOT NULL, D INT) ORGANIZE BY DIMENSIONS (D)");
				sql.execute("CREATE INDEX APP.MDC_I ON APP.MDC (ID)");
				sql.execute("CREATE TABLE APP.NO_INDEX (ID INT)");
				sql.execute("CREATE TABLE \"q\"\"s\".T (ID INT NOT NULL PRIMARY KEY)");
				sql.execute("CREATE TABLE APP.NO_STATS (ID INT NOT NULL PRIMARY KEY)");
				sql.execute("INSERT INTO APP.LIGHT WITH N(I) AS (VALUES BIGINT(1) UNION ALL SELECT I + 1 FROM N "
						+ "WHERE I < 30000) SELECT I, HEX(MOD(I * 104729, 30000)) CONCAT REPEAT('y', 30) FROM N");
				sql.execute("INSERT INTO \"my s\".\"T \"\"1\" SELECT * FROM APP.LIGHT");
				sql.execute("INSERT INTO APP.PT SELECT ID, MOD(ID, 30) + 1, B FROM APP.LIGHT");
				sql.execute("DELETE FROM APP.LIGHT WHERE MOD(ID, 6) = 0");
				sql.execute("DELETE FROM \"my s\".\"T \"\"1\" WHERE MOD(ID, 4) <> 0");
				// two of the three data partitions
				sql.execute("DELETE FROM APP.PT WHERE MOD(ID, 4) <> 0 AND D <= 20");
				for (String table : List.of("\"my s\".\"T \"\"1\"", "APP.LIGHT", "APP.PT", "APP.MDC")) {
					sql.execute("CALL SYSPROC.ADMIN_CMD('RUNSTATS ON TABLE " + table + " AND INDEXES ALL')");
				}

				// 1. Plan of every table. The first use of REORGCHK creates a table space
				container.execInContainer("bash", "-c", "useradd limited && echo limited:Limited9x | chpasswd");
				sql.execute("GRANT CONNECT ON DATABASE TO USER LIMITED");
				DataSource limited = source(container, "limited", "Limited9x");
				Path policy = Files.writeString(directory.resolve("maintenance.yaml"), POLICY.formatted("none.*"));
				File plan = directory.resolve("plan.json").toFile();
				RuntimeException first = assertThrows(RuntimeException.class, () -> plan(limited, policy, plan));
				assertTrue(first.getMessage().contains("SYSTOOLSTMPSPACE"), first.getMessage());
				IndexPolicyResult planned = plan(admin, policy, plan);
				assertEquals(IndexPolicyResult.Status.CHANGES, planned.status(), planned.issues().toString());
				assertEquals(Action.REBUILD, item(planned, "i x", 1).action());
				assertTrue(item(planned, "i x", 1).online());
				assertEquals(Action.REORGANIZE, item(planned, "LIGHT_B", 1).action(),
						item(planned, "LIGHT_B", 1).toString());
				assertEquals(Action.REBUILD, item(planned, "PT_P", 1).action());
				assertEquals(Action.REBUILD, item(planned, "PT_P", 2).action());
				assertEquals(Action.NONE, item(planned, "PT_P", 3).action(), item(planned, "PT_P", 3).toString());
				assertEquals(Action.REBUILD, item(planned, "PT_G", 1).action());
				assertEquals(Action.EXCLUDED, item(planned, "MDC_I", 1).action());
				assertEquals(List.of("not measured"), planned.items().stream()
						.filter(i -> i.measurement().tableName().equals("NO_STATS")).findFirst().orElseThrow()
						.reasons());

				// 2. A user without CONTROL: the server refuses, and the run fails
				if (connection.getMetaData().getDatabaseMajorVersion() >= 12) {
					// the first use of DBMS_LOCK creates SYSTOOLSPACE
					sql.execute("BEGIN DECLARE H VARCHAR(128); CALL DBMS_LOCK.ALLOCATE_UNIQUE('first', H); END");
				}
				Path light = Files.writeString(directory.resolve("light.yaml"),
						"indexes:\n  - id: all\n    minPageCount: 20\n    tables: [APP.LIGHT]\n");
				ApplyMaintenanceCommand denied = apply(limited, light, null);
				assertThrows(CommandException.class, denied::run);
				IndexItemResult refused = result(denied, "LIGHT_B", 1);
				assertEquals(Status.FAILED, refused.status());
				assertTrue(refused.message().contains("-2214") || refused.message().contains("SQL2214N"),
						refused.message());
				assertFalse(denied.getIndexResult().results().stream().anyMatch(
						r -> r.executedSql() != null && r.executedSql().contains("RUNSTATS")), "nothing was changed");

				// 3. CONTROL is enough
				sql.execute("GRANT CONTROL ON TABLE APP.LIGHT TO USER LIMITED");
				ApplyMaintenanceCommand granted = apply(limited, light, null);
				granted.run();
				assertEquals("CALL SYSPROC.ADMIN_CMD('REORG INDEX \"APP\".\"LIGHT_B\" FOR TABLE \"APP\".\"LIGHT\" "
						+ "ALLOW WRITE ACCESS CLEANUP ALL')", result(granted, "LIGHT_B", 1).executedSql());

				// 4. Approved apply of the rest
				ApplyMaintenanceCommand apply = apply(admin, policy, plan);
				apply.run();
				List<IndexItemResult> results = apply.getIndexResult().results();
				assertEquals(Status.APPLIED, result(apply, "i x", 1).status());
				assertEquals(Status.APPLIED, result(apply, "PT_G", 1).status());
				List<String> executed = results.stream().map(IndexItemResult::executedSql)
						.filter(s -> s != null).toList();
				assertEquals(1, executed.stream().filter(s -> s.contains("REORG INDEXES ALL") && s.contains("my s"))
						.count(), "one rebuild for all indexes of the table: " + executed);
				assertTrue(executed.contains("CALL SYSPROC.ADMIN_CMD('REORG INDEXES ALL FOR TABLE \"APP\".\"PT\" "
						+ "ALLOW WRITE ACCESS ON DATA PARTITION \"PART1\"')"), executed.toString());
				assertFalse(executed.stream().anyMatch(s -> s.contains("PART2")), executed.toString());
				assertEquals(1, executed.stream().filter(s -> s.contains("RUNSTATS ON TABLE \"APP\".\"PT\"")).count());

				// 5. The statistics are fresh: nothing is left to do
				IndexPolicyResult again = plan(admin, policy, directory.resolve("again.json").toFile());
				assertEquals(IndexPolicyResult.Status.NO_CHANGE, again.status(), again.items().toString());
				assertTrue(item(again, "i x", 1).measurement().pageCount() * 2 < item(planned, "i x", 1).measurement()
						.pageCount());

				// 6. Without write access, regardless of the numbers
				Path offline = Files.writeString(directory.resolve("offline.yaml"), "indexes:\n  - id: all\n"
						+ "    tables: [APP.LIGHT]\n    strategy: REBUILD\n    rebuild:\n      online: OFF\n");
				ApplyMaintenanceCommand rebuild = apply(admin, offline, null);
				rebuild.setAllowedOperations(java.util.Set.of(MaintenanceOperation.INDEX_REBUILD_OFFLINE));
				rebuild.run();
				assertEquals(List.of("CALL SYSPROC.ADMIN_CMD('REORG INDEXES ALL FOR TABLE \"APP\".\"LIGHT\" "
						+ "ALLOW NO ACCESS')",
						"CALL SYSPROC.ADMIN_CMD('RUNSTATS ON TABLE \"APP\".\"LIGHT\" FOR SAMPLED DETAILED INDEXES ALL "
								+ "ALLOW WRITE ACCESS')"),
						rebuild.getIndexResult().results().stream().map(IndexItemResult::executedSql)
								.filter(s -> s != null).toList());

				// 7. The lock timeout of the session comes back
				var session = new Db2PartitionApplySupport();
				for (String before : List.of("NULL", "WAIT", "NOT WAIT", "7")) {
					sql.execute("SET CURRENT LOCK TIMEOUT " + before);
					var saved = session.setSessionTimeouts(connection, Duration.ofSeconds(3), null);
					try (var rs = sql.executeQuery("VALUES CURRENT LOCK TIMEOUT")) {
						assertTrue(rs.next());
						assertEquals(3, rs.getInt(1));
					}
					assertTrue(session.restoreSessionSettings(connection, saved), before);
				}
			}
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

	private static IndexPlanItem item(IndexPolicyResult result, String index, int partition) {
		return result.items().stream().filter(i -> index.equals(i.measurement().indexName())
				&& i.measurement().partitionNumber() == partition).findFirst().orElseThrow();
	}

	private static IndexItemResult result(ApplyMaintenanceCommand command, String index, int partition) {
		return command.getIndexResult().results().stream()
				.filter(r -> r.item() != null && index.equals(r.item().measurement().indexName())
						&& r.item().measurement().partitionNumber() == partition)
				.findFirst().orElseThrow(() -> new AssertionError(command.getIndexResult().results().toString()));
	}

	private static DataSource source(SqlReadyDb2Container container, String user, String password) {
		var source = new DB2SimpleDataSource();
		source.setDriverType(4);
		source.setServerName(container.getHost());
		source.setPortNumber(container.getMappedPort(50000));
		source.setDatabaseName(container.getDatabaseName());
		source.setUser(user);
		source.setPassword(password);
		return source;
	}
}
