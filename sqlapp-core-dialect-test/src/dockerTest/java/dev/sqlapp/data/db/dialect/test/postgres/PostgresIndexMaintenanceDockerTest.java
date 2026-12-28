/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.postgres;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;

import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;

import dev.sqlapp.data.db.command.maintenance.ApplyMaintenanceCommand;
import dev.sqlapp.data.db.command.maintenance.PlanMaintenanceCommand;
import dev.sqlapp.data.db.maintenance.index.IndexItemResult;
import dev.sqlapp.data.db.maintenance.index.IndexPlanItem;
import dev.sqlapp.data.db.maintenance.index.IndexPolicyResult;

/**
 * Index maintenance through the plan and apply commands: measurement with
 * {@code pgstattuple}, {@code REINDEX INDEX CONCURRENTLY} from PostgreSQL 12,
 * partitions and exclusions.
 */
class PostgresIndexMaintenanceDockerTest {

	@TempDir
	Path directory;

	@ParameterizedTest
	@ValueSource(strings = { "postgres:11.22-bullseye", "postgres:18.4" })
	void rebuildsFragmentedIndexes(String image) throws Exception {
		try (PostgreSQLContainer container = new PostgreSQLContainer(image)) {
			container.start();
			PGSimpleDataSource ds = new PGSimpleDataSource();
			ds.setUrl(container.getJdbcUrl());
			ds.setUser(container.getUsername());
			ds.setPassword(container.getPassword());
			boolean online;
			try (Connection conn = ds.getConnection(); Statement sql = conn.createStatement()) {
				online = conn.getMetaData().getDatabaseMajorVersion() >= 12;
				sql.execute("CREATE SCHEMA app");
				// random keys split pages all over the index
				sql.execute("CREATE TABLE app.orders (id text CONSTRAINT \"PK orders\" PRIMARY KEY, tags text[])");
				sql.execute("CREATE INDEX ix_tags ON app.orders USING gin (tags)");
				sql.execute("CREATE TABLE app.sales (id text NOT NULL, y int NOT NULL) PARTITION BY RANGE (y)");
				sql.execute("CREATE TABLE app.sales_1 PARTITION OF app.sales FOR VALUES FROM (0) TO (10)");
				sql.execute("CREATE INDEX ix_sales ON app.sales (id)");
				sql.execute("CREATE TABLE app.empty (id int PRIMARY KEY)");
				sql.execute("INSERT INTO app.orders SELECT md5(i::text), '{a}' FROM generate_series(1, 20000) i");
				sql.execute("INSERT INTO app.sales SELECT md5(i::text), 1 FROM generate_series(1, 20000) i");
			}
			Path policy = directory.resolve("maintenance.yaml");
			Files.writeString(policy, """
					indexes:
					  - id: all
					    minPageCount: 10
					    rebuild:
					      online: PREFERRED
					""");
			File plan = directory.resolve("plan.json").toFile();
			PlanMaintenanceCommand missing = planner(ds, policy, plan);
			missing.setFailOnProblems(false);
			missing.run();
			assertEquals(IndexPolicyResult.Status.VALIDATION_FAILED, missing.getIndexResults().getFirst().status());
			assertTrue(missing.getIndexResults().getFirst().issues().stream()
					.anyMatch(i -> i.message().contains("CREATE EXTENSION pgstattuple")));
			try (Connection conn = ds.getConnection(); Statement sql = conn.createStatement()) {
				sql.execute("CREATE SCHEMA \"Ext\"");
				sql.execute("CREATE EXTENSION pgstattuple SCHEMA \"Ext\"");
			}

			PlanMaintenanceCommand planner = planner(ds, policy, plan);
			planner.run();
			IndexPolicyResult planned = planner.getIndexResults().getFirst();
			assertEquals(IndexPolicyResult.Status.CHANGES, planned.status());
			for (String name : List.of("PK orders", "sales_1_id_idx")) {
				IndexPlanItem item = item(planned, name);
				assertEquals(IndexPlanItem.Action.REBUILD, item.action());
				assertEquals(online, item.online());
				assertTrue(item.measurement().pageDensity() > 0);
			}
			assertEquals(IndexPlanItem.Action.EXCLUDED, item(planned, "ix_tags").action());
			assertEquals(IndexPlanItem.Action.NONE, item(planned, "empty_pkey").action());

			// an offline rebuild needs an explicit permission
			ApplyMaintenanceCommand apply = new ApplyMaintenanceCommand();
			apply.setDataSource(ds);
			apply.setPolicyFile(policy.toFile());
			apply.setApprovedPlanFile(plan);
			apply.setRunDirectory(directory.resolve("runs").toFile());
			apply.run();
			for (String name : List.of("PK orders", "sales_1_id_idx")) {
				IndexItemResult result = apply.getIndexResult().results().stream()
						.filter(r -> r.item() != null && name.equals(r.item().measurement().indexName())).findFirst()
						.orElseThrow();
				if (online) {
					assertEquals(IndexItemResult.Status.APPLIED, result.status(), result.message());
					assertEquals("REINDEX INDEX CONCURRENTLY \"app\".\"" + name + "\"", result.executedSql());
					assertTrue(fragmentation(ds, name) < 10);
				} else {
					assertEquals(IndexItemResult.Status.NOT_ALLOWED, result.status(), result.message());
				}
			}
		}
	}

	private static PlanMaintenanceCommand planner(PGSimpleDataSource ds, Path policy, File plan) {
		PlanMaintenanceCommand command = new PlanMaintenanceCommand();
		command.setDataSource(ds);
		command.setPolicyFile(policy.toFile());
		command.setOutputFile(plan);
		return command;
	}

	private static IndexPlanItem item(IndexPolicyResult result, String index) {
		return result.items().stream().filter(i -> index.equals(i.measurement().indexName())).findFirst().orElseThrow();
	}

	private static double fragmentation(PGSimpleDataSource ds, String index) throws Exception {
		try (Connection conn = ds.getConnection();
				Statement sql = conn.createStatement();
				ResultSet rs = sql.executeQuery(
						"SELECT leaf_fragmentation FROM \"Ext\".pgstatindex('app.\"" + index + "\"')")) {
			rs.next();
			return rs.getDouble(1);
		}
	}
}
