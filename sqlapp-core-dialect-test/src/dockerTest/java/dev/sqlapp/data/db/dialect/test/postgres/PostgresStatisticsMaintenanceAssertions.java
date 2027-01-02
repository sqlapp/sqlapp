/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.postgres;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.Map;
import java.util.stream.Collectors;

import org.postgresql.ds.PGSimpleDataSource;

import dev.sqlapp.data.db.command.maintenance.ApplyMaintenanceCommand;
import dev.sqlapp.data.db.command.maintenance.PlanMaintenanceCommand;
import dev.sqlapp.data.db.maintenance.statistics.StatisticsItemResult;
import dev.sqlapp.data.db.maintenance.statistics.StatisticsItemResult.Status;
import dev.sqlapp.data.db.maintenance.statistics.StatisticsPlanItem;
import dev.sqlapp.data.db.maintenance.statistics.StatisticsPlanItem.Action;

/**
 * Statistics maintenance of a whole database of a product built on PostgreSQL 14
 * or later, by a role that owns only the application tables.
 */
public final class PostgresStatisticsMaintenanceAssertions {

	private PostgresStatisticsMaintenanceAssertions() {
	}

	/**
	 * @param admin         a superuser, which has created the role of the owner and the
	 *                      schema {@code app} for it
	 * @param owner         the owner of the application tables
	 * @param productSchema the schema of the product that must be left out
	 * @param directory     where to write the files
	 */
	public static void assertOnlyStaleApplicationTablesAreAnalyzed(PGSimpleDataSource admin, PGSimpleDataSource owner,
			String productSchema, Path directory) throws Exception {
		try (Connection conn = admin.getConnection();
				Statement sql = conn.createStatement();
				ResultSet rs = sql.executeQuery(
						"SELECT count(*) FROM pg_catalog.pg_tables WHERE schemaname = '" + productSchema + "'")) {
			rs.next();
			assertTrue(rs.getInt(1) > 0, "the product tables that must be left out");
		}
		// autovacuum is kept away from the tables, which makes the counters predictable
		String manual = " WITH (autovacuum_enabled = off)";
		execute(owner, "CREATE TABLE app.stale (id int)" + manual, "CREATE TABLE app.fresh (id int)" + manual,
				"CREATE TABLE app.sales (id int, y int) PARTITION BY RANGE (y)",
				"CREATE TABLE app.sales_1 PARTITION OF app.sales FOR VALUES FROM (0) TO (10)" + manual,
				"INSERT INTO app.stale SELECT generate_series(1, 5000)",
				"INSERT INTO app.fresh SELECT generate_series(1, 5000)",
				"INSERT INTO app.sales SELECT i, 1 FROM generate_series(1, 5000) i");
		settle();
		execute(owner, "ANALYZE app.fresh");
		settle();
		Path policy = Files.writeString(directory.resolve("maintenance.yaml"), "statistics:\n  - id: all\n");
		File planFile = directory.resolve("plan.json").toFile();
		PlanMaintenanceCommand plan = new PlanMaintenanceCommand();
		plan.setDataSource(owner);
		plan.setPolicyFile(policy.toFile());
		plan.setOutputFile(planFile);
		plan.run();
		assertEquals(Map.of("app.stale", Action.UPDATE, "app.fresh", Action.NONE, "app.sales", Action.UPDATE,
				"app.sales_1", Action.UPDATE),
				plan.getStatisticsResults().getFirst().items().stream()
						.collect(Collectors.toMap(i -> i.measurement().key(), StatisticsPlanItem::action)));

		Map<String, StatisticsItemResult> applied = apply(owner, policy, planFile, directory.resolve("runs-1"));
		assertEquals("ANALYZE \"app\".\"stale\"", applied.get("app.stale").executedSql());
		assertEquals(Status.APPLIED, applied.get("app.sales").status());
		assertEquals(Status.APPLIED, applied.get("app.sales_1").status());
		assertNull(applied.get("app.sales_1").executedSql(), "analyzed with the partitioned table");
		assertEquals(Status.NO_CHANGE, applied.get("app.fresh").status());
		settle();
		assertTrue(apply(owner, policy, null, directory.resolve("runs-2")).values().stream()
				.allMatch(r -> r.status() == Status.NO_CHANGE), "a second apply changes nothing");
	}

	private static Map<String, StatisticsItemResult> apply(PGSimpleDataSource ds, Path policy, File approved,
			Path runs) {
		ApplyMaintenanceCommand command = new ApplyMaintenanceCommand();
		command.setDataSource(ds);
		command.setPolicyFile(policy.toFile());
		command.setApprovedPlanFile(approved);
		command.setRunDirectory(runs.toFile());
		command.run();
		return command.getStatisticsResult().results().stream()
				.collect(Collectors.toMap(r -> r.item().measurement().key(), r -> r));
	}

	/** The counters reach the statistics views up to a second later. */
	private static void settle() throws InterruptedException {
		Thread.sleep(1500);
	}

	private static void execute(PGSimpleDataSource ds, String... statements) throws Exception {
		try (Connection conn = ds.getConnection(); Statement sql = conn.createStatement()) {
			for (String statement : statements) {
				sql.execute(statement);
			}
		}
	}
}
