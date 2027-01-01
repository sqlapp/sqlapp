/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.alloydb;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import dev.sqlapp.data.db.command.maintenance.ApplyMaintenanceCommand;
import dev.sqlapp.data.db.command.maintenance.PlanMaintenanceCommand;
import dev.sqlapp.data.db.maintenance.index.IndexItemResult;
import dev.sqlapp.data.db.maintenance.index.IndexPlanItem;
import dev.sqlapp.data.db.maintenance.index.IndexPolicyResult;

/**
 * Index maintenance of a whole AlloyDB Omni database by a role that owns only
 * the application tables.
 */
class AlloyDBIndexMaintenanceDockerTest {

	@TempDir
	Path directory;

	@ParameterizedTest
	@ValueSource(strings = { "google/alloydbomni:15.17.0", "google/alloydbomni:16.8.0", "google/alloydbomni:17.9.0" })
	void rebuildsFragmentedIndexesAsTheOwnerOfTheTables(String image) throws Exception {
		try (PostgreSQLContainer container = new PostgreSQLContainer(
				DockerImageName.parse(image).asCompatibleSubstituteFor("postgres"))
				.withSharedMemorySize(256L * 1024 * 1024).withStartupTimeout(Duration.ofMinutes(3))) {
			container.start();
			PGSimpleDataSource admin = dataSource(container, container.getUsername(), container.getPassword());
			PGSimpleDataSource owner = dataSource(container, "app_owner", "owner_pass");
			try (Connection conn = admin.getConnection(); Statement sql = conn.createStatement()) {
				sql.execute("CREATE ROLE app_owner LOGIN PASSWORD 'owner_pass'");
				sql.execute("CREATE SCHEMA app AUTHORIZATION app_owner");
				// installed by default in the database "postgres" only, on some versions
				sql.execute("CREATE EXTENSION IF NOT EXISTS google_ml_integration CASCADE");
				try (ResultSet rs = sql.executeQuery(
						"SELECT count(*) FROM pg_catalog.pg_tables WHERE schemaname = 'google_ml'")) {
					rs.next();
					assertTrue(rs.getInt(1) > 0, "the product tables that must be left out");
				}
			}
			try (Connection conn = owner.getConnection(); Statement sql = conn.createStatement()) {
				sql.execute("CREATE TABLE app.orders (id text CONSTRAINT \"PK orders\" PRIMARY KEY, tags text[])");
				sql.execute("CREATE INDEX ix_tags ON app.orders USING gin (tags)");
				sql.execute("CREATE TABLE app.sales (id text NOT NULL, y int NOT NULL) PARTITION BY RANGE (y)");
				sql.execute("CREATE TABLE app.sales_1 PARTITION OF app.sales FOR VALUES FROM (0) TO (10)");
				sql.execute("CREATE INDEX ix_sales ON app.sales (id)");
				sql.execute("INSERT INTO app.orders SELECT md5(i::text), '{a}' FROM generate_series(1, 20000) i");
				sql.execute("INSERT INTO app.sales SELECT md5(i::text), 1 FROM generate_series(1, 20000) i");
			}
			Path policy = directory.resolve("maintenance.yaml");
			Files.writeString(policy, """
					indexes:
					  - id: all
					    minPageCount: 10
					""");
			File plan = directory.resolve("plan.json").toFile();

			assertValidationFailure(owner, policy, plan, "CREATE EXTENSION pgstattuple");
			execute(admin, "CREATE EXTENSION pgstattuple");
			assertValidationFailure(owner, policy, plan, "pg_stat_scan_tables");
			execute(admin, "GRANT pg_stat_scan_tables TO app_owner");

			PlanMaintenanceCommand planner = planner(owner, policy, plan);
			planner.run();
			IndexPolicyResult planned = planner.getIndexResults().getFirst();
			assertEquals(IndexPolicyResult.Status.CHANGES, planned.status());
			assertTrue(planned.items().stream().allMatch(i -> "app".equals(i.measurement().schemaName())));
			for (String name : List.of("PK orders", "sales_1_id_idx")) {
				IndexPlanItem item = item(planned, name);
				assertEquals(IndexPlanItem.Action.REBUILD, item.action());
				assertTrue(item.online());
			}
			assertEquals(IndexPlanItem.Action.EXCLUDED, item(planned, "ix_tags").action());
			assertTrue(Files.readString(plan.toPath()).contains("\"AlloyDB\""));

			ApplyMaintenanceCommand apply = new ApplyMaintenanceCommand();
			apply.setDataSource(owner);
			apply.setPolicyFile(policy.toFile());
			apply.setApprovedPlanFile(plan);
			apply.setRunDirectory(directory.resolve("runs").toFile());
			apply.run();
			for (String name : List.of("PK orders", "sales_1_id_idx")) {
				IndexItemResult result = apply.getIndexResult().results().stream()
						.filter(r -> r.item() != null && name.equals(r.item().measurement().indexName())).findFirst()
						.orElseThrow();
				assertEquals(IndexItemResult.Status.APPLIED, result.status(), result.message());
				assertEquals("REINDEX INDEX CONCURRENTLY \"app\".\"" + name + "\"", result.executedSql());
				assertTrue(fragmentation(admin, name) < 10);
			}
			assertTrue(apply.getIndexResult().results().stream()
					.noneMatch(r -> r.status() == IndexItemResult.Status.NOT_APPLIED));
		}
	}

	private static void assertValidationFailure(PGSimpleDataSource ds, Path policy, File plan, String message) {
		PlanMaintenanceCommand command = planner(ds, policy, plan);
		command.setFailOnProblems(false);
		command.run();
		IndexPolicyResult result = command.getIndexResults().getFirst();
		assertEquals(IndexPolicyResult.Status.VALIDATION_FAILED, result.status());
		assertTrue(result.issues().stream().anyMatch(i -> i.message().contains(message)), result.issues().toString());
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
				ResultSet rs = sql
						.executeQuery("SELECT leaf_fragmentation FROM pgstatindex('app.\"" + index + "\"')")) {
			rs.next();
			return rs.getDouble(1);
		}
	}

	private static void execute(PGSimpleDataSource ds, String statement) throws Exception {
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
}
