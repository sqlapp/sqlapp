/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.oracle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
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
import dev.sqlapp.data.db.maintenance.statistics.StatisticsItemResult;
import dev.sqlapp.data.db.maintenance.statistics.StatisticsItemResult.Status;
import dev.sqlapp.data.db.maintenance.statistics.StatisticsPlanItem;
import dev.sqlapp.data.db.maintenance.statistics.StatisticsPlanItem.Action;
import dev.sqlapp.data.db.maintenance.statistics.StatisticsPolicyResult;
import oracle.jdbc.pool.OracleDataSource;

/**
 * Statistics maintenance through the plan and apply commands on disposable
 * Oracle containers: stale, fresh, locked and deleted statistics, partitions, and
 * users who do not own the tables.
 */
class OracleStatisticsMaintenanceDockerTest {

	private static final String PASSWORD = "testpass";

	@TempDir
	Path directory;

	private int runs;

	@ParameterizedTest
	@Timeout(value = 8, unit = TimeUnit.MINUTES, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
	@CsvSource({ "gvenzl/oracle-xe:18-slim-faststart, XEPDB1", "gvenzl/oracle-free:23-slim-faststart, FREEPDB1" })
	void gathersOnlyStaleStatistics(String image, String service) throws Exception {
		try (GenericContainer<?> container = new GenericContainer<>(image).withExposedPorts(1521)
				.withEnv("ORACLE_PASSWORD", PASSWORD).withEnv("APP_USER", "test").withEnv("APP_USER_PASSWORD", PASSWORD)
				.waitingFor(Wait.forLogMessage(".*DATABASE IS READY TO USE!.*", 1)
						.withStartupTimeout(Duration.ofMinutes(5)))) {
			container.start();
			OracleDataSource test = dataSource(container, service, "test");
			try (Connection connection = test.getConnection(); Statement sql = connection.createStatement()) {
				sql.execute("CREATE TABLE \"stale t\" (id NUMBER)");
				sql.execute("CREATE INDEX stale_i ON \"stale t\" (id)");
				sql.execute("CREATE TABLE fresh (id NUMBER)");
				sql.execute("CREATE TABLE empty (id NUMBER)");
				sql.execute("CREATE TABLE locked (id NUMBER)");
				sql.execute("CREATE TABLE deleted AS SELECT LEVEL id FROM dual CONNECT BY LEVEL <= 10");
				sql.execute("CREATE TABLE iot (id NUMBER PRIMARY KEY, a VARCHAR2(10), b VARCHAR2(2000)) "
						+ "ORGANIZATION INDEX INCLUDING a OVERFLOW");
				sql.execute("CREATE GLOBAL TEMPORARY TABLE temp (id NUMBER)");
				sql.execute("CREATE TABLE pt (id NUMBER, d NUMBER) PARTITION BY RANGE (d) (PARTITION p1 VALUES LESS THAN (10), "
						+ "PARTITION p2 VALUES LESS THAN (20), PARTITION p3 VALUES LESS THAN (30))");
				sql.execute("CREATE TABLE st (id NUMBER, d NUMBER) PARTITION BY RANGE (d) SUBPARTITION BY HASH (id) "
						+ "SUBPARTITIONS 2 (PARTITION p1 VALUES LESS THAN (20))");
				for (String table : List.of("\"stale t\"", "fresh", "locked", "iot")) {
					sql.execute("INSERT INTO " + table + (table.equals("iot") ? " (id)" : "")
							+ " SELECT LEVEL FROM dual CONNECT BY LEVEL <= 5000");
				}
				for (String table : List.of("pt", "st")) {
					sql.execute("INSERT INTO " + table + " SELECT LEVEL, MOD(LEVEL, 20) FROM dual CONNECT BY LEVEL <= 20000");
				}
				gather(sql, "FRESH");
				sql.execute("BEGIN DBMS_STATS.LOCK_TABLE_STATS(USER, 'LOCKED'); "
						+ "DBMS_STATS.DELETE_TABLE_STATS(USER, 'DELETED'); END;");
				pause();

				// 1. Plan and approved apply of every table
				Path policy = policy("all", "");
				File plan = directory.resolve("plan.json").toFile();
				Map<String, Action> expected = new TreeMap<>(Map.of("TEST.stale t", Action.UPDATE, "TEST.FRESH",
						Action.NONE, "TEST.EMPTY", Action.NONE, "TEST.LOCKED", Action.EXCLUDED, "TEST.DELETED",
						Action.UPDATE, "TEST.IOT", Action.UPDATE, "TEST.PT", Action.UPDATE, "TEST.PT.P1", Action.UPDATE,
						"TEST.PT.P2", Action.UPDATE, "TEST.PT.P3", Action.NONE));
				expected.putAll(Map.of("TEST.ST", Action.UPDATE, "TEST.ST.P1", Action.UPDATE));
				assertEquals(expected, actions(plan(test, policy, plan)));
				Map<String, StatisticsItemResult> applied = apply(test, policy, plan);
				assertEquals("BEGIN DBMS_STATS.GATHER_TABLE_STATS(ownname => '\"TEST\"', tabname => '\"stale t\"'); END;",
						applied.get("TEST.stale t").executedSql());
				assertEquals(Status.APPLIED, applied.get("TEST.PT.P1").status());
				assertEquals("covered by the statement of TEST.PT", applied.get("TEST.PT.P1").message());
				assertEquals(5000, number(sql, "SELECT NUM_ROWS FROM USER_TABLES WHERE TABLE_NAME = 'stale t'"));
				assertEquals(5000, number(sql, "SELECT NUM_ROWS FROM USER_INDEXES WHERE INDEX_NAME = 'STALE_I'"));
				pause();
				assertNothingToDo(apply(test, policy, null));

				// 2. Only one partition is stale
				sql.execute("INSERT INTO pt SELECT LEVEL, 3 FROM dual CONNECT BY LEVEL <= 1500");
				Map<String, StatisticsItemResult> one = apply(test, policy, null);
				assertEquals(List.of("BEGIN DBMS_STATS.GATHER_TABLE_STATS(ownname => '\"TEST\"', tabname => '\"PT\"', "
						+ "partname => '\"P1\"', granularity => 'PARTITION'); END;"), executed(one));
				assertEquals(1500, one.get("TEST.PT").item().measurement().modifications());
				assertEquals(21500, one.get("TEST.PT").item().measurement().tableRows());
				pause();
				assertNothingToDo(apply(test, policy, null));

				// 3. A locked partition is left alone and does not keep the table stale
				sql.execute("BEGIN DBMS_STATS.LOCK_PARTITION_STATS(USER, 'PT', 'P2'); END;");
				sql.execute("INSERT INTO pt SELECT LEVEL, 13 FROM dual CONNECT BY LEVEL <= 9000");
				pause();
				Map<String, StatisticsItemResult> locked = apply(test, policy, null);
				assertEquals(Status.APPLIED, locked.get("TEST.PT").status());
				assertEquals(Status.EXCLUDED, locked.get("TEST.PT.P2").status());
				pause();
				assertNothingToDo(apply(test, policy, null));

				// 4. Composite partitions, samples and the GRANULARITY preference
				sql.execute("DELETE FROM st WHERE MOD(id, 2) = 0");
				sql.execute("BEGIN DBMS_STATS.SET_TABLE_PREFS(USER, 'ST', 'GRANULARITY', 'GLOBAL'); END;");
				Path sampled = policy("sampled", "\n    sample: 50");
				Map<String, StatisticsItemResult> global = apply(test, sampled, null);
				assertEquals(List.of("BEGIN DBMS_STATS.GATHER_TABLE_STATS(ownname => '\"TEST\"', tabname => '\"ST\"', "
						+ "estimate_percent => 50); END;"), executed(global));
				assertEquals(Status.EXCLUDED, global.get("TEST.ST.P1").status());
				assertEquals(StatisticsPolicyResult.Status.VALIDATION_FAILED,
						plan(test, policy("resample", "\n    sample: RESAMPLE"), plan).status());

				// 5. Users who do not own the tables
				OracleDataSource system = dataSource(container, service, "system");
				try (Connection conn = system.getConnection(); Statement admin = conn.createStatement()) {
					for (String user : List.of("reader", "viewer", "gatherer")) {
						admin.execute("CREATE USER " + user + " IDENTIFIED BY " + PASSWORD);
						admin.execute("GRANT CREATE SESSION TO " + user);
						sql.execute("GRANT SELECT ON fresh TO " + user);
					}
					admin.execute("GRANT SELECT_CATALOG_ROLE TO viewer, gatherer");
					admin.execute("GRANT ANALYZE ANY TO gatherer");
				}
				sql.execute("INSERT INTO fresh SELECT LEVEL FROM dual CONNECT BY LEVEL <= 2000");
				Path fresh = policy("fresh", "\n    tables: [TEST.FRESH]");
				StatisticsPolicyResult unread = plan(dataSource(container, service, "reader"), fresh, plan);
				assertEquals(StatisticsPolicyResult.Status.VALIDATION_FAILED, unread.status());
				assertTrue(unread.issues().getFirst().message().contains("DBA_TAB_MODIFICATIONS"),
						unread.issues().toString());
				OracleDataSource viewer = dataSource(container, service, "viewer");
				assertEquals(Map.of("TEST.FRESH", Action.UPDATE), actions(plan(viewer, fresh, plan)));
				ApplyMaintenanceCommand denied = command(viewer, fresh, null);
				assertThrows(CommandException.class, denied::run);
				assertEquals(Status.NOT_APPLIED, denied.getStatisticsResult().results().getFirst().status());
				if (service.startsWith("FREE")) {
					try (Connection conn = system.getConnection(); Statement admin = conn.createStatement()) {
						admin.execute("GRANT ANALYZE ANY ON SCHEMA test TO viewer");
					}
					assertEquals(Status.APPLIED, apply(viewer, fresh, null).get("TEST.FRESH").status());
					sql.execute("INSERT INTO fresh SELECT LEVEL FROM dual CONNECT BY LEVEL <= 2000");
				}
				assertEquals(Status.APPLIED,
						apply(dataSource(container, service, "gatherer"), fresh, null).get("TEST.FRESH").status());
			}
		}
	}

	private static void assertNothingToDo(Map<String, StatisticsItemResult> results) {
		assertFalse(results.isEmpty());
		assertEquals(List.of(), executed(results), results.toString());
	}

	/** Oracle records the times of statistics and modifications in seconds. */
	private static void pause() throws InterruptedException {
		Thread.sleep(1100);
	}

	private static void gather(Statement sql, String table) throws SQLException {
		sql.execute("BEGIN DBMS_STATS.GATHER_TABLE_STATS(USER, '" + table + "'); END;");
	}

	private static long number(Statement sql, String query) throws SQLException {
		try (ResultSet rs = sql.executeQuery(query)) {
			rs.next();
			return rs.getLong(1);
		}
	}

	private Path policy(String id, String settings) throws Exception {
		return Files.writeString(directory.resolve(id + ".yaml"), "statistics:\n  - id: all" + settings + "\n");
	}

	private static StatisticsPolicyResult plan(OracleDataSource source, Path policy, File output) {
		PlanMaintenanceCommand command = new PlanMaintenanceCommand();
		command.setDataSource(source);
		command.setPolicyFile(policy.toFile());
		command.setOutputFile(output);
		command.setFailOnProblems(false);
		command.run();
		return command.getStatisticsResults().getFirst();
	}

	private static Map<String, Action> actions(StatisticsPolicyResult result) {
		Map<String, Action> actions = new TreeMap<>();
		for (StatisticsPlanItem item : result.items()) {
			actions.put(item.measurement().key(), item.action());
		}
		return actions;
	}

	private ApplyMaintenanceCommand command(OracleDataSource source, Path policy, File approved) {
		ApplyMaintenanceCommand command = new ApplyMaintenanceCommand();
		command.setDataSource(source);
		command.setPolicyFile(policy.toFile());
		command.setApprovedPlanFile(approved);
		command.setRunDirectory(directory.resolve("runs-" + ++runs).toFile());
		return command;
	}

	private Map<String, StatisticsItemResult> apply(OracleDataSource source, Path policy, File approved) {
		ApplyMaintenanceCommand command = command(source, policy, approved);
		command.run();
		Map<String, StatisticsItemResult> results = new TreeMap<>();
		command.getStatisticsResult().results().forEach(r -> results.put(r.item().measurement().key(), r));
		return results;
	}

	private static List<String> executed(Map<String, StatisticsItemResult> results) {
		return results.values().stream().map(StatisticsItemResult::executedSql).filter(Objects::nonNull).toList();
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
