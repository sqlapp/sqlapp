/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.postgres;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Map;
import java.util.stream.Collectors;

import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;

import dev.sqlapp.data.db.command.exceptions.CommandException;
import dev.sqlapp.data.db.command.maintenance.ApplyMaintenanceCommand;
import dev.sqlapp.data.db.command.maintenance.PlanMaintenanceCommand;
import dev.sqlapp.data.db.maintenance.statistics.StatisticsItemResult;
import dev.sqlapp.data.db.maintenance.statistics.StatisticsItemResult.Status;
import dev.sqlapp.data.db.maintenance.statistics.StatisticsPlanItem;
import dev.sqlapp.data.db.maintenance.statistics.StatisticsPlanItem.Action;
import dev.sqlapp.data.db.maintenance.statistics.StatisticsPolicyResult;

/**
 * Statistics maintenance through the plan and apply commands: stale, fresh and
 * never analyzed tables, partitions and the partitioned table itself, which is
 * measured from PostgreSQL 14, a missing permission and the approved plan. See
 * {@code docs/gradle-plugin/statistics-maintenance.md}.
 */
class PostgresStatisticsMaintenanceDockerTest {

	@TempDir
	Path directory;

	private int runs;

	@ParameterizedTest
	@ValueSource(strings = { "postgres:10.23-bullseye", "postgres:13", "postgres:14", "postgres:17", "postgres:18.4" })
	void analyzesOnlyStaleTables(String image) throws Exception {
		try (PostgreSQLContainer container = new PostgreSQLContainer(image)) {
			container.withCommand("postgres", "-c", "autovacuum=off");
			container.start();
			PGSimpleDataSource ds = dataSource(container, container.getUsername(), container.getPassword());
			int version;
			try (Connection conn = ds.getConnection(); Statement sql = conn.createStatement()) {
				version = conn.getMetaData().getDatabaseMajorVersion();
				sql.execute("CREATE SCHEMA app");
				sql.execute("CREATE TABLE app.\"Stale\" (id int) WITH (autovacuum_enabled = off)");
				sql.execute("CREATE TABLE app.fresh (id int)");
				sql.execute("CREATE TABLE app.never (id int)");
				sql.execute("CREATE TABLE app.empty (id int)");
				sql.execute("CREATE TABLE app.sales (id int, y int) PARTITION BY RANGE (y)");
				sql.execute("CREATE TABLE app.sales_1 PARTITION OF app.sales FOR VALUES FROM (0) TO (10)");
				sql.execute("CREATE TABLE app.sales_2 PARTITION OF app.sales FOR VALUES FROM (10) TO (20) "
						+ "PARTITION BY RANGE (id)");
				sql.execute("CREATE TABLE app.sales_2a PARTITION OF app.sales_2 FOR VALUES FROM (0) TO (100000)");
				insert(sql, "app.\"Stale\"", 5000);
				insert(sql, "app.fresh", 5000);
				insert(sql, "app.never", 10);
				sql.execute("INSERT INTO app.sales SELECT i, i % 20 FROM generate_series(1, 20000) i");
				sql.execute("CREATE ROLE limited LOGIN PASSWORD 'limited'");
				sql.execute("GRANT USAGE ON SCHEMA app TO limited");
			}
			// a session reports its changes late, so ANALYZE in the same session would not reset them
			settle();
			execute(ds, "ANALYZE app.\"Stale\"");
			execute(ds, "ANALYZE app.fresh");
			settle();
			execute(ds, "INSERT INTO app.\"Stale\" SELECT generate_series(1, 1000)");
			execute(ds, "INSERT INTO app.fresh SELECT generate_series(1, 999)");
			settle();
			boolean parent = version >= 14;
			Path policy = Files.writeString(directory.resolve("maintenance.yaml"), "statistics:\n  - id: all\n");
			File planFile = directory.resolve("plan.json").toFile();
			StatisticsPolicyResult plan = plan(ds, policy, planFile);
			assertEquals(StatisticsPolicyResult.Status.CHANGES, plan.status(), plan.issues().toString());
			assertEquals(Map.of("app.Stale", Action.UPDATE, // 1000 of 5000 rows
					"app.fresh", Action.NONE, // 999 rows
					"app.never", Action.UPDATE, //
					"app.empty", Action.NONE, //
					"app.sales", parent ? Action.UPDATE : Action.EXCLUDED, //
					"app.sales_1", Action.UPDATE, //
					"app.sales_2a", Action.UPDATE),
					plan.items().stream()
							.collect(Collectors.toMap(i -> i.measurement().key(), StatisticsPlanItem::action)));
			assertTrue(plan.items().stream().filter(i -> i.measurement().key().equals("app.Stale")).findFirst()
					.orElseThrow().measurement().autoUpdateDisabled());

			// ANALYZE without permission would only warn
			PGSimpleDataSource limited = dataSource(container, "limited", "limited");
			CommandException denied = assertThrows(CommandException.class, () -> apply(limited, policy, null));
			assertTrue(denied.getMessage().contains("all=NOT_APPLIED"), denied.getMessage());

			// a table that became stale after the approval is not analyzed
			execute(ds, "INSERT INTO app.fresh VALUES (1)");
			settle();
			Map<String, StatisticsItemResult> applied = results(apply(ds, policy, planFile));
			assertEquals("ANALYZE \"app\".\"Stale\"", applied.get("app.Stale").executedSql());
			assertEquals(Status.APPLIED, applied.get("app.Stale").status());
			assertEquals(Status.APPLIED, applied.get("app.never").status());
			assertEquals(Status.NOT_APPROVED, applied.get("app.fresh").status());
			assertEquals(parent ? Status.APPLIED : Status.EXCLUDED, applied.get("app.sales").status());
			for (String partition : new String[] { "app.sales_1", "app.sales_2a" }) {
				assertEquals(Status.APPLIED, applied.get(partition).status());
				if (parent) {
					assertNull(applied.get(partition).executedSql(), "analyzed with the partitioned table");
				} else {
					assertTrue(applied.get(partition).executedSql().startsWith("ANALYZE"));
				}
			}
			settle();
			assertEquals(Status.APPLIED, results(apply(ds, policy, null)).get("app.fresh").status());
			settle();
			assertFalse(results(apply(ds, policy, null)).values().stream().anyMatch(r -> r.status() == Status.APPLIED),
					"a second apply changes nothing");

			// the partition was analyzed, as by autovacuum, but the partitioned table was not
			execute(ds, "INSERT INTO app.sales SELECT i, 1 FROM generate_series(1, 5000) i");
			settle();
			execute(ds, "ANALYZE app.sales_1");
			settle();
			Map<String, StatisticsItemResult> later = results(apply(ds, policy, null));
			assertEquals(Status.NO_CHANGE, later.get("app.sales_1").status());
			assertEquals(parent ? Status.APPLIED : Status.EXCLUDED, later.get("app.sales").status());

			// the role may analyze with MAINTAIN from PostgreSQL 17
			if (version >= 17) {
				execute(ds, "GRANT MAINTAIN ON ALL TABLES IN SCHEMA app TO limited");
				execute(ds, "INSERT INTO app.sales SELECT i, 1 FROM generate_series(1, 5000) i");
				settle();
				assertEquals(Status.APPLIED, results(apply(limited, policy, null)).get("app.sales").status());
				settle();
				assertEquals(Status.NO_CHANGE, results(apply(limited, policy, null)).get("app.sales").status());
			}

			Path sample = Files.writeString(directory.resolve("sample.yaml"),
					"statistics:\n  - id: all\n    sample: FULLSCAN\n");
			CommandException invalid = assertThrows(CommandException.class, () -> plan(ds, sample, null));
			assertTrue(invalid.getMessage().contains("all=VALIDATION_FAILED"), invalid.getMessage());
		}
	}

	/** The counters reach the statistics views up to a second later. */
	private static void settle() throws InterruptedException {
		Thread.sleep(1500);
	}

	private static void insert(Statement sql, String table, int rows) throws SQLException {
		sql.execute("INSERT INTO " + table + " SELECT generate_series(1, " + rows + ")");
	}

	private static void execute(PGSimpleDataSource ds, String statement) throws SQLException {
		try (Connection conn = ds.getConnection(); Statement sql = conn.createStatement()) {
			sql.execute(statement);
		}
	}

	private static PGSimpleDataSource dataSource(PostgreSQLContainer container, String user, String password) {
		PGSimpleDataSource ds = new PGSimpleDataSource();
		ds.setUrl(container.getJdbcUrl());
		ds.setUser(user);
		ds.setPassword(password);
		return ds;
	}

	private static StatisticsPolicyResult plan(PGSimpleDataSource ds, Path policy, File output) {
		PlanMaintenanceCommand command = new PlanMaintenanceCommand();
		command.setDataSource(ds);
		command.setPolicyFile(policy.toFile());
		command.setOutputFile(output);
		command.run();
		return command.getStatisticsResults().getFirst();
	}

	private ApplyMaintenanceCommand apply(PGSimpleDataSource ds, Path policy, File approved) {
		ApplyMaintenanceCommand command = new ApplyMaintenanceCommand();
		command.setDataSource(ds);
		command.setPolicyFile(policy.toFile());
		command.setApprovedPlanFile(approved);
		command.setRunDirectory(directory.resolve("runs-" + ++runs).toFile());
		command.run();
		return command;
	}

	private static Map<String, StatisticsItemResult> results(ApplyMaintenanceCommand command) {
		return command.getStatisticsResult().results().stream()
				.collect(Collectors.toMap(r -> r.item().measurement().key(), r -> r));
	}
}
