/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.db2;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

import javax.sql.DataSource;

import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.ibm.db2.jcc.DB2SimpleDataSource;

import dev.sqlapp.data.db.command.exceptions.CommandException;
import dev.sqlapp.data.db.command.maintenance.ApplyMaintenanceCommand;
import dev.sqlapp.data.db.command.maintenance.PlanMaintenanceCommand;
import dev.sqlapp.data.db.maintenance.statistics.StatisticsItemResult;
import dev.sqlapp.data.db.maintenance.statistics.StatisticsItemResult.Status;
import dev.sqlapp.data.db.maintenance.statistics.StatisticsPlanItem;
import dev.sqlapp.data.db.maintenance.statistics.StatisticsPlanItem.Action;
import dev.sqlapp.data.db.maintenance.statistics.StatisticsPolicyResult;

/**
 * Statistics maintenance through the plan and apply commands on disposable Db2
 * containers: stale and fresh tables, data partitions, a restart that hides the
 * counters, replaced rows, a statistics profile and missing privileges.
 */
class Db2StatisticsMaintenanceDockerTest {

	private static final String OPTIONS = " WITH DISTRIBUTION AND SAMPLED DETAILED INDEXES ALL ALLOW WRITE ACCESS";

	@TempDir
	Path directory;

	private int runs;

	@ParameterizedTest
	@ValueSource(strings = { "icr.io/db2_community/db2:11.5.8.0", "icr.io/db2_community/db2:12.1.5.0" })
	void collectsOnlyStaleStatistics(String image) throws Exception {
		try (var container = new SqlReadyDb2Container(image)) {
			container.start();
			// The image accepts connections before it has configured the database
			for (int i = 0; i < 300 && !container.getLogs().contains("Setup has completed"); i++) {
				Thread.sleep(1000L);
			}
			DataSource admin = source(container, container.getUsername(), container.getPassword());
			try (var connection = admin.getConnection(); var sql = connection.createStatement()) {
				sql.execute("CALL SYSPROC.ADMIN_CMD('UPDATE DB CFG USING AUTO_MAINT OFF SORTHEAP 10000 "
						+ "SHEAPTHRES_SHR 100000')");
			}
			container.execInContainer("bash", "-c",
					"useradd limited && echo limited:Limited9x | chpasswd; echo 1 > /tmp/ext.csv; chmod 666 /tmp/ext.csv");
			// column-organized tables need parallelism
			restart(container, "db2 update dbm cfg using INTRA_PARALLEL YES SHEAPTHRES 0");
			Path policy = policy("all", "");
			File plan = directory.resolve("plan.json").toFile();

			try (var connection = admin.getConnection(); var sql = connection.createStatement()) {
				sql.execute("CREATE TABLE APP.\"stale ' t\" (ID INT)");
				sql.execute("CREATE INDEX APP.STALE_I ON APP.\"stale ' t\" (ID)");
				for (String table : List.of("FRESH", "EMPTY", "PROFILED", "SMALL")) {
					sql.execute("CREATE TABLE APP." + table + " (ID INT)");
				}
				sql.execute("CREATE TABLE APP.COL (ID INT) ORGANIZE BY COLUMN");
				sql.execute("CREATE TABLE APP.MDC (ID INT, D INT) ORGANIZE BY DIMENSIONS (D)");
				sql.execute("CREATE TABLE APP.PT (ID INT, D INT) PARTITION BY RANGE (D) (STARTING 0 ENDING 59 EVERY 10)");
				sql.execute("CREATE EXTERNAL TABLE APP.EXT (ID INT) USING (DATAOBJECT '/tmp/ext.csv' DELIMITER ',')");
				for (String table : List.of("\"stale ' t\"", "FRESH", "PROFILED", "COL")) {
					insert(sql, table, "I", 5000);
				}
				insert(sql, "SMALL", "I", 10);
				insert(sql, "MDC", "I, MOD(I, 5)", 5000);
				insert(sql, "PT", "I, MOD(I, 50)", 20000);
				runstats(sql, "FRESH", "");
				runstats(sql, "SMALL", "");
				runstats(sql, "PROFILED", " WITH DISTRIBUTION ON ALL COLUMNS SET PROFILE ONLY");

				// 1. Plan and approved apply of every table
				Map<String, Action> expected = new TreeMap<>(Map.of("APP.stale ' t", Action.UPDATE, "APP.FRESH",
						Action.NONE, "APP.EMPTY", Action.NONE, "APP.PROFILED", Action.UPDATE, "APP.SMALL", Action.NONE,
						"APP.COL", Action.UPDATE, "APP.MDC", Action.UPDATE, "APP.PT", Action.UPDATE, "APP.EXT",
						Action.EXCLUDED));
				assertEquals(expected, actions(plan(admin, policy, plan)));
				Map<String, StatisticsItemResult> applied = apply(admin, policy, plan);
				assertEquals("CALL SYSPROC.ADMIN_CMD('RUNSTATS ON TABLE \"APP\".\"stale '' t\"" + OPTIONS + "')",
						applied.get("APP.stale ' t").executedSql());
				assertEquals("CALL SYSPROC.ADMIN_CMD('RUNSTATS ON TABLE \"APP\".\"PROFILED\" USE PROFILE')",
						applied.get("APP.PROFILED").executedSql());
				assertEquals(20000, number(sql, "SELECT CARD FROM SYSCAT.TABLES WHERE TABNAME = 'PT'"));
				assertEquals(5000, number(sql, "SELECT CARD FROM SYSCAT.TABLES WHERE TABNAME = 'COL'"));
				assertEquals(5000, number(sql, "SELECT INDCARD FROM SYSCAT.INDEXES WHERE INDNAME = 'STALE_I'"));
				assertNothingToDo(apply(admin, policy, null));

				// 2. Statistics of the indexes only, as after index maintenance, leave the table stale
				insert(sql, "\"stale ' t\"", "I", 2000);
				sql.execute("CALL SYSPROC.ADMIN_CMD('RUNSTATS ON TABLE \"APP\".\"stale '' t\" "
						+ "FOR SAMPLED DETAILED INDEXES ALL ALLOW WRITE ACCESS')");
				assertEquals(Action.UPDATE, actions(plan(admin, policy, plan)).get("APP.stale ' t"));

				// 3. Changes before a restart, of one data partition only, and replaced rows
				insert(sql, "PT", "I, 45", 3000);
				sql.execute("TRUNCATE TABLE APP.SMALL IMMEDIATE");
				insert(sql, "SMALL", "I", 20);
			}
			restart(container, "true");
			StatisticsPolicyResult restarted = plan(admin, policy, plan);
			assertEquals(Map.of("APP.stale ' t", Action.UPDATE, "APP.FRESH", Action.NONE, "APP.EMPTY", Action.NONE,
					"APP.PROFILED", Action.NONE, "APP.SMALL", Action.UPDATE, "APP.COL", Action.NONE, "APP.MDC",
					Action.NONE, "APP.PT", Action.UPDATE, "APP.EXT", Action.EXCLUDED), actions(restarted),
					restarted.items().toString());
			assertEquals(3, executed(apply(admin, policy, plan)).size());
			assertNothingToDo(apply(admin, policy, null));

			// 4. Samples
			try (var connection = admin.getConnection(); var sql = connection.createStatement()) {
				insert(sql, "PROFILED", "I", 2000);
				assertEquals(
						List.of("CALL SYSPROC.ADMIN_CMD('RUNSTATS ON TABLE \"APP\".\"PROFILED\"" + OPTIONS
								+ " TABLESAMPLE BERNOULLI(50)')"),
						executed(apply(admin, policy("sampled", "\n    sample: 50"), null)));
				assertNothingToDo(apply(admin, policy, null));
				assertEquals(StatisticsPolicyResult.Status.VALIDATION_FAILED,
						plan(admin, policy("resample", "\n    sample: RESAMPLE"), plan).status());

				// 5. A user without privileges
				insert(sql, "FRESH", "I", 2000);
				sql.execute("GRANT CONNECT ON DATABASE TO USER LIMITED");
			}
			restart(container, "true");
			DataSource limited = source(container, "limited", "Limited9x");
			Path fresh = policy("fresh", "\n    tables: [APP.FRESH]");
			assertProblem(plan(limited, fresh, plan), "GRANT EXECUTE ON FUNCTION SYSPROC.MON_GET_TABLE");
			grant(admin, "EXECUTE ON FUNCTION SYSPROC.MON_GET_TABLE");
			assertProblem(plan(limited, fresh, plan), "the user needs SELECT on the table");
			grant(admin, "SELECT ON TABLE APP.FRESH");
			assertEquals(Map.of("APP.FRESH", Action.UPDATE), actions(plan(limited, fresh, plan)));
			ApplyMaintenanceCommand denied = command(limited, fresh, null);
			assertThrows(CommandException.class, denied::run);
			StatisticsItemResult refused = denied.getStatisticsResult().results().getFirst();
			assertEquals(Status.FAILED, refused.status());
			assertTrue(refused.message().contains("-2311") || refused.message().contains("SQL2311N"),
					refused.message());
			grant(admin, "CONTROL ON TABLE APP.FRESH");
			assertEquals(Status.APPLIED, apply(limited, fresh, null).get("APP.FRESH").status());
		}
	}

	private static void restart(SqlReadyDb2Container container, String before) throws Exception {
		var result = container.execInContainer("su", "-", "db2inst1", "-c", before
				+ "; db2 force applications all; db2 deactivate db " + container.getDatabaseName()
				+ "; db2stop force && db2start && db2 activate db " + container.getDatabaseName());
		assertEquals(0, result.getExitCode(), result.getStdout() + result.getStderr());
	}

	private static void insert(Statement sql, String table, String columns, int rows) throws Exception {
		sql.execute("INSERT INTO APP." + table + " WITH N(I) AS (VALUES BIGINT(1) UNION ALL SELECT I + 1 FROM N WHERE I < "
				+ rows + ") SELECT " + columns + " FROM N");
	}

	private static void runstats(Statement sql, String table, String options) throws Exception {
		sql.execute("CALL SYSPROC.ADMIN_CMD('RUNSTATS ON TABLE APP." + table + options + "')");
	}

	private static void grant(DataSource admin, String privilege) throws Exception {
		try (var connection = admin.getConnection(); var sql = connection.createStatement()) {
			sql.execute("GRANT " + privilege + " TO USER LIMITED");
		}
	}

	private static long number(Statement sql, String query) throws Exception {
		try (var rs = sql.executeQuery(query)) {
			assertTrue(rs.next());
			return rs.getLong(1);
		}
	}

	private static void assertProblem(StatisticsPolicyResult result, String message) {
		assertEquals(StatisticsPolicyResult.Status.VALIDATION_FAILED, result.status());
		assertTrue(result.issues().getFirst().message().contains(message), result.issues().toString());
	}

	private static void assertNothingToDo(Map<String, StatisticsItemResult> results) {
		assertFalse(results.isEmpty());
		assertEquals(List.of(), executed(results), results.toString());
	}

	private static List<String> executed(Map<String, StatisticsItemResult> results) {
		return results.values().stream().map(StatisticsItemResult::executedSql).filter(Objects::nonNull).toList();
	}

	private Path policy(String id, String settings) throws Exception {
		return Files.writeString(directory.resolve(id + ".yaml"), "statistics:\n  - id: all" + settings + "\n");
	}

	private static StatisticsPolicyResult plan(DataSource source, Path policy, File output) {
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

	private ApplyMaintenanceCommand command(DataSource source, Path policy, File approved) {
		ApplyMaintenanceCommand command = new ApplyMaintenanceCommand();
		command.setDataSource(source);
		command.setPolicyFile(policy.toFile());
		command.setApprovedPlanFile(approved);
		command.setRunDirectory(directory.resolve("runs-" + ++runs).toFile());
		return command;
	}

	private Map<String, StatisticsItemResult> apply(DataSource source, Path policy, File approved) {
		ApplyMaintenanceCommand command = command(source, policy, approved);
		command.run();
		Map<String, StatisticsItemResult> results = new TreeMap<>();
		command.getStatisticsResult().results().forEach(r -> results.put(r.item().measurement().key(), r));
		return results;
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
