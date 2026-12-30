/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.postgres;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.LocalDate;
import java.time.ZoneOffset;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;

import dev.sqlapp.data.db.command.exceptions.CommandException;
import dev.sqlapp.data.db.command.maintenance.ApplyMaintenanceCommand;
import dev.sqlapp.data.db.command.maintenance.PlanMaintenanceCommand;
import dev.sqlapp.data.db.dialect.test.ReusableTestcontainers;
import dev.sqlapp.data.db.maintenance.partition.PartitionParentApplyResult.Status;
import dev.sqlapp.data.db.maintenance.partition.PartitionPlanIssue;
import dev.sqlapp.data.db.maintenance.partition.PartitionPolicyResult;

/**
 * Docker tests for PostgreSQL 11+ empty-table partition initialization,
 * transactional recreate/swap, {@code HASH} subpartitioning, and blockers.
 */
class PostgresPartitionInitializeDockerTest {

	@TempDir
	Path directory;

	private static PostgreSQLContainer db;

	@BeforeAll
	static void startDb() {
		db = ReusableTestcontainers.configure(new PostgreSQLContainer("postgres:16-alpine"));
		ReusableTestcontainers.start(db);
	}

	@AfterAll
	static void stopDb() {
		if (db != null) {
			ReusableTestcontainers.stop(db);
		}
	}

	private static PGSimpleDataSource dataSource() {
		PGSimpleDataSource ds = new PGSimpleDataSource();
		ds.setURL(db.getJdbcUrl());
		ds.setUser(db.getUsername());
		ds.setPassword(db.getPassword());
		return ds;
	}

	@Test
	void initializesEmptyTableWithHashSubpartitionsAndAddsAheadPeriod() throws Exception {
		PGSimpleDataSource ds = dataSource();
		LocalDate month = LocalDate.now(ZoneOffset.UTC).withDayOfMonth(1);
		try (Connection conn = ds.getConnection(); Statement st = conn.createStatement()) {
			st.execute("CREATE TABLE public.init_events ("
					+ "id BIGINT GENERATED ALWAYS AS IDENTITY,"
					+ "created_at TIMESTAMPTZ NOT NULL,"
					+ "tenant_id TEXT NOT NULL,"
					+ "PRIMARY KEY (id, created_at, tenant_id))");
			st.execute("CREATE INDEX ix_init_events_tenant ON public.init_events (tenant_id)");
		}
		File policyFile = directory.resolve("pg-init.yaml").toFile();
		Files.writeString(policyFile.toPath(), """
				partitions:
				  - id: init-events
				    table: public.init_events
				    partitionBy: created_at
				    start: %s
				    subpartitionBy:
				      type: HASH
				      column: tenant_id
				      count: 4
				    interval: MONTH
				    timeZone: UTC
				    ahead: 1
				""".formatted(month.minusMonths(1)), StandardCharsets.UTF_8);
		File planFile = directory.resolve("pg-init-plan.json").toFile();
		File runsDir = directory.resolve("pg-init-runs").toFile();

		PlanMaintenanceCommand planCmd = new PlanMaintenanceCommand();
		planCmd.setDataSource(ds);
		planCmd.setPolicyFile(policyFile);
		planCmd.setOutputFile(planFile);
		planCmd.setRunDirectory(runsDir);
		planCmd.run();
		assertEquals(PartitionPolicyResult.Status.CHANGES,
				planCmd.getPartitionResult().results().getFirst().status());

		ApplyMaintenanceCommand applyCmd = new ApplyMaintenanceCommand();
		applyCmd.setDataSource(ds);
		applyCmd.setPolicyFile(policyFile);
		applyCmd.setApprovedPlanFile(planFile);
		applyCmd.setRunDirectory(runsDir);
		applyCmd.run();
		assertEquals(Status.APPLIED, applyCmd.getPartitionResult().results().getFirst().status());

		// Subsequent ahead run creates one more period + 4 hash leaves
		Files.writeString(policyFile.toPath(), """
				partitions:
				  - id: init-events
				    table: public.init_events
				    partitionBy: created_at
				    subpartitionBy:
				      type: HASH
				      column: tenant_id
				      count: 4
				    interval: MONTH
				    timeZone: UTC
				    ahead: 2
				""", StandardCharsets.UTF_8);
		ApplyMaintenanceCommand aheadCmd = new ApplyMaintenanceCommand();
		aheadCmd.setDataSource(ds);
		aheadCmd.setPolicyFile(policyFile);
		aheadCmd.setRunDirectory(runsDir);
		aheadCmd.run();
		assertEquals(Status.APPLIED, aheadCmd.getPartitionResult().results().getFirst().status());

		try (Connection conn = ds.getConnection();
				Statement st = conn.createStatement();
				ResultSet rs = st.executeQuery("SELECT c.relkind::text FROM pg_catalog.pg_class c "
						+ "JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace "
						+ "WHERE n.nspname = 'public' AND c.relname = 'init_events'")) {
			assertTrue(rs.next());
			assertEquals("p", rs.getString(1));
		}

		// Dependent view blocks initialization cleanly during planning
		try (Connection conn = ds.getConnection(); Statement st = conn.createStatement()) {
			st.execute("CREATE TABLE public.blocked_events (id INT NOT NULL, created_at DATE NOT NULL, PRIMARY KEY (id, created_at))");
			st.execute("CREATE VIEW public.v_blocked_events AS SELECT * FROM public.blocked_events");
		}
		File blockedPolicy = directory.resolve("pg-blocked.yaml").toFile();
		Files.writeString(blockedPolicy.toPath(), """
				partitions:
				  - id: blocked-events
				    table: public.blocked_events
				    partitionBy: created_at
				    interval: MONTH
				    timeZone: UTC
				    ahead: 1
				""", StandardCharsets.UTF_8);
		PlanMaintenanceCommand blockedPlan = new PlanMaintenanceCommand();
		blockedPlan.setDataSource(ds);
		blockedPlan.setPolicyFile(blockedPolicy);
		blockedPlan.setRunDirectory(runsDir);
		assertThrows(CommandException.class, blockedPlan::run);
		assertTrue(blockedPlan.getPartitionResult().results().getFirst().issues().stream()
				.anyMatch(i -> i.code() == PartitionPlanIssue.Code.INITIALIZATION_BLOCKED));
	}
}
