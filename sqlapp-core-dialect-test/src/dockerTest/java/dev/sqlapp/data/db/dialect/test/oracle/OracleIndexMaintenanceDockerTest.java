/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.oracle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;

import dev.sqlapp.data.db.command.exceptions.CommandException;
import dev.sqlapp.data.db.command.maintenance.ApplyMaintenanceCommand;
import dev.sqlapp.data.db.command.maintenance.PlanMaintenanceCommand;
import dev.sqlapp.data.db.maintenance.MaintenanceOperation;
import dev.sqlapp.data.db.maintenance.index.IndexItemResult;
import dev.sqlapp.data.db.maintenance.index.IndexItemResult.Status;
import dev.sqlapp.data.db.maintenance.index.IndexPlanItem;
import dev.sqlapp.data.db.maintenance.index.IndexPlanItem.Action;
import dev.sqlapp.data.db.maintenance.index.IndexPolicyResult;
import oracle.jdbc.pool.OracleDataSource;

/**
 * Index maintenance through the plan and apply commands on disposable Oracle
 * containers: estimates from statistics, online rebuilds, {@code COALESCE},
 * partitions and a blocked rebuild.
 */
class OracleIndexMaintenanceDockerTest {

	private static final String PASSWORD = "testpass";

	@TempDir
	Path directory;

	@ParameterizedTest
	@Timeout(value = 8, unit = TimeUnit.MINUTES, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
	@CsvSource({ "gvenzl/oracle-xe:18-slim-faststart, XEPDB1", "gvenzl/oracle-free:23-slim-faststart, FREEPDB1" })
	void maintainsIndexes(String image, String service) throws Exception {
		try (GenericContainer<?> container = new GenericContainer<>(image).withExposedPorts(1521)
				.withEnv("ORACLE_PASSWORD", PASSWORD).withEnv("APP_USER", "test").withEnv("APP_USER_PASSWORD", PASSWORD)
				.waitingFor(Wait.forLogMessage(".*DATABASE IS READY TO USE!.*", 1)
						.withStartupTimeout(Duration.ofMinutes(5)))) {
			container.start();
			OracleDataSource test = dataSource(container, service, "test");
			try (Connection connection = test.getConnection(); Statement sql = connection.createStatement()) {
				System.out.println("Oracle index maintenance verification: "
						+ connection.getMetaData().getDatabaseProductVersion());
				sql.execute("CREATE TABLE src AS SELECT LEVEL id, RAWTOHEX(STANDARD_HASH(LEVEL, 'MD5')) r, "
						+ "MOD(LEVEL, 20) d FROM dual CONNECT BY LEVEL <= 30000");
				sql.execute("CREATE TABLE \"my t\" (id NUMBER CONSTRAINT \"my pk\" PRIMARY KEY, r VARCHAR2(40), d NUMBER)");
				sql.execute("CREATE INDEX \"i x\" ON \"my t\" (r)");
				sql.execute("CREATE INDEX i_fn ON \"my t\" (LOWER(r), d DESC)");
				sql.execute("CREATE INDEX i_comp ON \"my t\" (d, r) COMPRESS 1");
				sql.execute("CREATE TABLE healthy (id NUMBER, r VARCHAR2(40), d NUMBER)");
				sql.execute("CREATE INDEX healthy_r ON healthy (r)");
				sql.execute("CREATE TABLE locked AS SELECT * FROM src");
				sql.execute("CREATE INDEX locked_r ON locked (r)");
				sql.execute("CREATE TABLE broken AS SELECT * FROM src");
				sql.execute("CREATE INDEX broken_r ON broken (r)");
				sql.execute("CREATE TABLE pt (id NUMBER, r VARCHAR2(40), d NUMBER) PARTITION BY RANGE (d) "
						+ "(PARTITION p1 VALUES LESS THAN (10), PARTITION p2 VALUES LESS THAN (20))");
				sql.execute("CREATE INDEX pt_l ON pt (r) LOCAL");
				sql.execute("CREATE INDEX pt_g ON pt (id)");
				sql.execute("CREATE TABLE st (id NUMBER, r VARCHAR2(40), d NUMBER) PARTITION BY RANGE (d) "
						+ "SUBPARTITION BY HASH (id) SUBPARTITIONS 2 (PARTITION p1 VALUES LESS THAN (20))");
				sql.execute("CREATE INDEX st_l ON st (r) LOCAL");
				for (String table : List.of("\"my t\"", "healthy", "pt", "st")) {
					sql.execute("INSERT INTO " + table + " SELECT * FROM src");
				}
				sql.execute("DELETE FROM \"my t\" WHERE MOD(id, 4) <> 0");
				sql.execute("DELETE FROM pt WHERE MOD(id, 4) <> 0 AND d < 10");
				sql.execute("DELETE FROM st WHERE MOD(id, 4) <> 0");
				sql.execute("DROP TABLE src PURGE");
				// Oracle gathers no statistics of hash subpartitions unless asked
				for (String table : List.of("\"my t\"", "HEALTHY", "LOCKED", "BROKEN", "PT", "ST")) {
					sql.execute("BEGIN DBMS_STATS.GATHER_TABLE_STATS(USER, '" + table + "', CASCADE => TRUE, GRANULARITY => 'ALL'); END;");
				}
				sql.execute("BEGIN DBMS_STATS.LOCK_TABLE_STATS(USER, 'LOCKED'); END;");
				sql.execute("ALTER INDEX broken_r UNUSABLE");

				// 1. Plan of every table
				Path policy = policy("all", "minPageCount: 10");
				File plan = directory.resolve("plan.json").toFile();
				IndexPolicyResult planned = plan(test, policy, plan);
				assertEquals(IndexPolicyResult.Status.CHANGES, planned.status(), planned.issues().toString());
				for (String name : List.of("my pk", "i x", "I_FN")) {
					IndexPlanItem item = item(planned, name);
					assertEquals(Action.REBUILD, item.action(), item.toString());
					assertTrue(item.online());
					assertEquals(75, item.measurement().fragmentation(), 10);
				}
				IndexPlanItem healthy = item(planned, "HEALTHY_R");
				assertEquals(Action.NONE, healthy.action(), healthy.toString());
				assertTrue(healthy.measurement().pageDensity() > 55 && healthy.measurement().pageDensity() < 90,
						healthy.toString());
				assertEquals(List.of("not measured"), item(planned, "I_COMP").reasons());
				assertEquals(List.of("not measured"), item(planned, "LOCKED_R").reasons());
				assertTrue(item(planned, "BROKEN_R").reasons().getFirst().startsWith("disabled or invalid"));
				assertEquals(List.of(Action.REBUILD, Action.NONE), actions(planned, "PT_L"));
				assertEquals(List.of(Action.REBUILD, Action.REBUILD), actions(planned, "ST_L"));
				assertEquals(List.of(Action.NONE), actions(planned, "PT_G"), "37 percent deleted");

				// 2. An open transaction blocks an online rebuild only until the lock timeout
				Path one = policy("one", "minPageCount: 10\n    tables: [\"my t\"]");
				try (Connection other = test.getConnection(); Statement open = other.createStatement()) {
					other.setAutoCommit(false);
					open.execute("UPDATE \"my t\" SET d = d WHERE ROWNUM = 1");
					ApplyMaintenanceCommand blocked = apply(test, one, null);
					assertThrows(CommandException.class, blocked::run);
					assertEquals(Status.FAILED, result(blocked, "i x").status());
					assertTrue(result(blocked, "i x").message().contains("ORA-00054"), result(blocked, "i x").message());
					other.rollback();
				}
				try (var rs = sql.executeQuery("SELECT INDEX_NAME, STATUS FROM USER_INDEXES WHERE TABLE_NAME = 'my t'")) {
					while (rs.next()) {
						assertEquals("VALID", rs.getString(2), rs.getString(1));
					}
				}

				// 3. Approved apply, which succeeds after the blocked one
				ApplyMaintenanceCommand apply = apply(test, policy, plan);
				apply.run();
				assertEquals("ALTER INDEX \"TEST\".\"i x\" REBUILD ONLINE", result(apply, "i x").executedSql());
				assertEquals("ALTER INDEX \"TEST\".\"PT_L\" REBUILD PARTITION \"P1\" ONLINE",
						result(apply, "PT_L").executedSql());
				assertTrue(result(apply, "ST_L").executedSql().startsWith("ALTER INDEX \"TEST\".\"ST_L\" REBUILD SUBPARTITION"));
				assertEquals(IndexPolicyResult.Status.NO_CHANGE,
						plan(test, policy, directory.resolve("again.json").toFile()).status());

				// 4. COALESCE of an index and a partition, and the statistics after it
				sql.execute("DELETE FROM healthy WHERE MOD(id, 4) <> 0");
				sql.execute("DELETE FROM pt WHERE MOD(id, 4) <> 0");
				sql.execute("DELETE FROM st WHERE MOD(id, 20) <> 0");
				for (String table : List.of("HEALTHY", "PT", "ST")) {
					sql.execute("BEGIN DBMS_STATS.GATHER_TABLE_STATS(USER, '" + table + "', CASCADE => TRUE, GRANULARITY => 'ALL'); END;");
				}
				Path coalesce = policy("coalesce", "minPageCount: 10\n    rebuildFrom: 100");
				ApplyMaintenanceCommand merged = apply(test, coalesce, null);
				merged.run();
				assertEquals("ALTER INDEX \"TEST\".\"HEALTHY_R\" COALESCE", result(merged, "HEALTHY_R").executedSql());
				List<String> executed = executed(merged);
				assertTrue(executed.contains("ALTER INDEX \"TEST\".\"PT_L\" MODIFY PARTITION \"P2\" COALESCE"),
						executed.toString());
				assertTrue(executed.stream().anyMatch(s -> s.contains("\"ST_L\" MODIFY SUBPARTITION")), executed.toString());
				assertTrue(executed.stream().anyMatch(s -> s.contains("GATHER_INDEX_STATS('\"TEST\"', '\"PT_L\"', "
						+ "partname => '\"P2\"', granularity => 'PARTITION')")), executed.toString());
				assertEquals(IndexPolicyResult.Status.NO_CHANGE,
						plan(test, coalesce, directory.resolve("merged.json").toFile()).status());

				// 5. An explicit rebuild needs no measurement
				Path offline = policy("offline",
						"tables: [locked]\n    strategy: REBUILD\n    rebuild:\n      online: OFF");
				ApplyMaintenanceCommand rebuild = apply(test, offline, null);
				rebuild.setAllowedOperations(Set.of(MaintenanceOperation.INDEX_REBUILD_OFFLINE));
				rebuild.run();
				assertEquals(List.of("ALTER INDEX \"TEST\".\"LOCKED_R\" REBUILD"), executed(rebuild));

				// 6. The server refuses a user who may only read the table
				try (Connection system = dataSource(container, service, "system").getConnection();
						Statement admin = system.createStatement()) {
					admin.execute("CREATE USER reader IDENTIFIED BY " + PASSWORD);
					admin.execute("GRANT CREATE SESSION TO reader");
				}
				sql.execute("GRANT SELECT ON locked TO reader");
				ApplyMaintenanceCommand denied = apply(dataSource(container, service, "reader"),
						policy("denied", "tables: [TEST.LOCKED]\n    strategy: REBUILD"), null);
				assertThrows(CommandException.class, denied::run);
				assertEquals(Status.FAILED, result(denied, "LOCKED_R").status());
				assertTrue(result(denied, "LOCKED_R").message().contains("ORA-"), result(denied, "LOCKED_R").message());
			}
		}
	}

	private Path policy(String id, String settings) throws Exception {
		return Files.writeString(directory.resolve(id + ".yaml"), "indexes:\n  - id: all\n    " + settings + "\n");
	}

	private static IndexPolicyResult plan(OracleDataSource source, Path policy, File output) {
		PlanMaintenanceCommand command = new PlanMaintenanceCommand();
		command.setDataSource(source);
		command.setPolicyFile(policy.toFile());
		command.setOutputFile(output);
		command.run();
		return command.getIndexResults().getFirst();
	}

	private ApplyMaintenanceCommand apply(OracleDataSource source, Path policy, File plan) {
		ApplyMaintenanceCommand command = new ApplyMaintenanceCommand();
		command.setDataSource(source);
		command.setPolicyFile(policy.toFile());
		command.setApprovedPlanFile(plan);
		command.setRunDirectory(directory.resolve("runs").toFile());
		return command;
	}

	private static IndexPlanItem item(IndexPolicyResult result, String index) {
		return result.items().stream().filter(i -> index.equals(i.measurement().indexName())).findFirst()
				.orElseThrow(() -> new AssertionError(index + " not in " + result.items()));
	}

	private static List<Action> actions(IndexPolicyResult result, String index) {
		return result.items().stream().filter(i -> index.equals(i.measurement().indexName()))
				.map(IndexPlanItem::action).toList();
	}

	private static IndexItemResult result(ApplyMaintenanceCommand command, String index) {
		return command.getIndexResult().results().stream()
				.filter(r -> r.item() != null && index.equals(r.item().measurement().indexName())).findFirst()
				.orElseThrow(() -> new AssertionError(command.getIndexResult().results().toString()));
	}

	private static List<String> executed(ApplyMaintenanceCommand command) {
		return command.getIndexResult().results().stream().map(IndexItemResult::executedSql).filter(Objects::nonNull)
				.toList();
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
