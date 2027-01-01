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
import dev.sqlapp.data.db.dialect.postgres.partition.PostgresPartitionApplySupport;
import dev.sqlapp.data.db.dialect.test.ReusableTestcontainers;
import dev.sqlapp.data.db.maintenance.MaintenanceOperation;
import dev.sqlapp.data.db.maintenance.partition.PartitionApplySupport;
import dev.sqlapp.data.db.maintenance.partition.PartitionExpiryResult;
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
	void preservesForeignKeysOwnerAndAclWithoutLeakingDefaultPrivileges() throws Exception {
		PGSimpleDataSource ds = dataSource();
		String suffix = java.util.UUID.randomUUID().toString().replace("-", "").substring(0, 12);
		String schema = "init_acl_" + suffix;
		String owner = "init_owner_" + suffix;
		String app = "init_app_" + suffix;
		String defaults = "init_default_" + suffix;
		LocalDate month = LocalDate.now(ZoneOffset.UTC).withDayOfMonth(1);
		try {
			try (Connection conn = ds.getConnection(); Statement st = conn.createStatement()) {
				st.execute("CREATE ROLE " + owner);
				st.execute("CREATE ROLE " + app);
				st.execute("CREATE ROLE " + defaults);
				st.execute("CREATE SCHEMA " + schema + " AUTHORIZATION " + owner);
				st.execute("GRANT USAGE ON SCHEMA " + schema + " TO " + app + ", " + defaults);
				st.execute("SET ROLE " + owner);
				st.execute("CREATE TABLE " + schema + ".tenants (id INT PRIMARY KEY)");
				st.execute("INSERT INTO " + schema + ".tenants VALUES (1)");
				st.execute("CREATE TABLE " + schema + ".events (id BIGINT NOT NULL, created_at DATE NOT NULL, "
						+ "tenant_id INT NOT NULL, payload TEXT, PRIMARY KEY(id, created_at, tenant_id), "
						+ "CONSTRAINT fk_tenant FOREIGN KEY (tenant_id) REFERENCES " + schema + ".tenants(id))");
				st.execute("GRANT SELECT, INSERT ON " + schema + ".events TO " + app + " WITH GRANT OPTION");
				st.execute("GRANT UPDATE(payload) ON " + schema + ".events TO " + app + " WITH GRANT OPTION");
				st.execute("RESET ROLE");
				st.execute("ALTER DEFAULT PRIVILEGES IN SCHEMA " + schema + " GRANT DELETE ON TABLES TO " + defaults);
			}
			File policyFile = directory.resolve("pg-init-acl.yaml").toFile();
			Files.writeString(policyFile.toPath(), """
					partitions:
					  - id: init-acl
					    table: %s.events
					    partitionBy: created_at
					    subpartitionBy:
					      type: HASH
					      column: tenant_id
					      count: 4
					    interval: MONTH
					    timeZone: UTC
					    ahead: 1
					""".formatted(schema), StandardCharsets.UTF_8);
			ApplyMaintenanceCommand command = new ApplyMaintenanceCommand();
			command.setDataSource(ds);
			command.setPolicyFile(policyFile);
			command.setRunDirectory(directory.resolve("acl-runs").toFile());
			command.run();
			assertEquals(Status.APPLIED, command.getPartitionResult().results().getFirst().status());
			try (Connection conn = ds.getConnection(); Statement st = conn.createStatement()) {
				try (ResultSet rs = st.executeQuery("SELECT pg_get_userbyid(c.relowner), "
						+ "has_table_privilege('" + app + "', c.oid, 'SELECT WITH GRANT OPTION'), "
						+ "has_table_privilege('" + app + "', c.oid, 'INSERT WITH GRANT OPTION'), "
						+ "has_column_privilege('" + app + "', c.oid, 'payload', 'UPDATE WITH GRANT OPTION'), "
						+ "has_column_privilege('" + app + "', c.oid, 'tenant_id', 'UPDATE'), "
						+ "has_table_privilege('" + defaults + "', c.oid, 'DELETE') "
						+ "FROM pg_class c WHERE c.oid = '" + schema + ".events'::regclass")) {
					assertTrue(rs.next());
					assertEquals(owner, rs.getString(1));
					assertTrue(rs.getBoolean(2));
					assertTrue(rs.getBoolean(3));
					assertTrue(rs.getBoolean(4));
					assertTrue(!rs.getBoolean(5));
					assertTrue(!rs.getBoolean(6));
				}
				try (ResultSet rs = st.executeQuery("WITH RECURSIVE tree(id) AS ("
						+ "SELECT '" + schema + ".events'::regclass::oid UNION ALL "
						+ "SELECT i.inhrelid FROM pg_inherits i JOIN tree t ON i.inhparent = t.id) "
						+ "SELECT COUNT(*) FROM tree t JOIN pg_class c ON c.oid = t.id "
						+ "WHERE pg_get_userbyid(c.relowner) <> '" + owner + "' "
						+ "OR has_table_privilege('" + defaults + "', c.oid, 'DELETE')")) {
					assertTrue(rs.next());
					assertEquals(0, rs.getInt(1));
				}
				var failure = assertThrows(java.sql.SQLException.class, () -> st.execute("INSERT INTO " + schema
						+ ".events VALUES (1, '" + month + "', 999, 'invalid reference')"));
				assertEquals("23503", failure.getSQLState());
				st.execute("SET ROLE " + app);
				st.execute("INSERT INTO " + schema + ".events VALUES (1, '" + month + "', 1, 'valid reference')");
				try (ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM " + schema + ".events")) {
					assertTrue(rs.next());
					assertEquals(1, rs.getInt(1));
				}
			}
		} finally {
			try (Connection conn = ds.getConnection(); Statement st = conn.createStatement()) {
				st.execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
				st.execute("DROP ROLE IF EXISTS " + defaults);
				st.execute("DROP ROLE IF EXISTS " + app);
				st.execute("DROP ROLE IF EXISTS " + owner);
			}
		}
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

	@Test
	void detachesAndDropsExpiredSubpartitionedPeriodAndRejectsArchive() throws Exception {
		PGSimpleDataSource ds = dataSource();
		LocalDate month = LocalDate.now(ZoneOffset.UTC).withDayOfMonth(1);
		LocalDate oldMonth = month.minusMonths(2);
		String oldPartition = "sub_exp_p" + java.time.format.DateTimeFormatter.ofPattern("yyyyMM").format(oldMonth);
		try (Connection conn = ds.getConnection(); Statement st = conn.createStatement()) {
			st.execute("CREATE TABLE public.sub_exp (id BIGINT NOT NULL, created_at TIMESTAMPTZ NOT NULL,"
					+ " tenant_id TEXT NOT NULL, PRIMARY KEY (id, created_at, tenant_id))");
		}
		File runsDir = directory.resolve("pg-sub-exp-runs").toFile();
		File initPolicy = directory.resolve("pg-sub-exp-init.yaml").toFile();
		Files.writeString(initPolicy.toPath(), """
				partitions:
				  - id: sub-exp
				    table: public.sub_exp
				    partitionBy: created_at
				    start: %s
				    subpartitionBy:
				      type: HASH
				      column: tenant_id
				      count: 4
				    interval: MONTH
				    timeZone: UTC
				    ahead: 0
				    retention:
				      months: 2
				    expiry:
				      action: DETACH
				      mode: CONCURRENTLY
				      maxPerRun: 1
				""".formatted(oldMonth), StandardCharsets.UTF_8);

		ApplyMaintenanceCommand initCmd = new ApplyMaintenanceCommand();
		initCmd.setDataSource(ds);
		initCmd.setPolicyFile(initPolicy);
		initCmd.setRunDirectory(runsDir);
		initCmd.setAllowedOperations(java.util.Set.of(MaintenanceOperation.PARTITION_DETACH));
		initCmd.run();
		assertEquals(Status.APPLIED, initCmd.getPartitionResult().results().getFirst().status());

		// Insert a row into the oldest period so we confirm data stays intact on detach
		try (Connection conn = ds.getConnection(); Statement st = conn.createStatement()) {
			st.execute("INSERT INTO public.sub_exp VALUES (1, '" + oldMonth + " 12:00:00+00', 'tenant-a')");
		}

		// Archive on a subpartitioned table is rejected with UNSUPPORTED_OPERATION
		File archivePolicy = directory.resolve("pg-sub-exp-archive.yaml").toFile();
		Files.writeString(archivePolicy.toPath(), """
				partitions:
				  - id: sub-exp
				    table: public.sub_exp
				    partitionBy: created_at
				    subpartitionBy:
				      type: HASH
				      column: tenant_id
				      count: 4
				    interval: MONTH
				    timeZone: UTC
				    ahead: 0
				    retention:
				      months: 1
				    expiry:
				      action: DETACH
				      mode: NORMAL
				      archive:
				        schema: archive
				""", StandardCharsets.UTF_8);
		PlanMaintenanceCommand archPlan = new PlanMaintenanceCommand();
		archPlan.setDataSource(ds);
		archPlan.setPolicyFile(archivePolicy);
		archPlan.setRunDirectory(runsDir);
		assertThrows(CommandException.class, archPlan::run);
		assertTrue(archPlan.getPartitionResult().results().getFirst().issues().stream()
				.anyMatch(i -> i.code() == PartitionPlanIssue.Code.UNSUPPORTED_OPERATION));

		// Tighten retention to 1 month so oldMonth is expired; detach CONCURRENTLY
		File detachPolicy = directory.resolve("pg-sub-exp-detach.yaml").toFile();
		Files.writeString(detachPolicy.toPath(), """
				partitions:
				  - id: sub-exp
				    table: public.sub_exp
				    partitionBy: created_at
				    subpartitionBy:
				      type: HASH
				      column: tenant_id
				      count: 4
				    interval: MONTH
				    timeZone: UTC
				    ahead: 0
				    retention:
				      months: 1
				    expiry:
				      action: DETACH
				      mode: CONCURRENTLY
				      maxPerRun: 1
				      drop:
				        after:
				          days: 1
				""", StandardCharsets.UTF_8);
		ApplyMaintenanceCommand detachCmd = new ApplyMaintenanceCommand();
		detachCmd.setDataSource(ds);
		detachCmd.setPolicyFile(detachPolicy);
		detachCmd.setRunDirectory(runsDir);
		detachCmd.setAllowedOperations(java.util.Set.of(MaintenanceOperation.PARTITION_DETACH,
				MaintenanceOperation.DETACHED_TABLE_DROP));
		detachCmd.run();
		assertEquals(PartitionExpiryResult.Status.APPLIED,
				detachCmd.getPartitionResult().results().getFirst().expiry().status());

		// Detached period table is now standalone partitioned table with its 4 leaves and row intact
		long detachedOid;
		try (Connection conn = ds.getConnection(); Statement st = conn.createStatement()) {
			try (ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM public." + oldPartition)) {
				assertTrue(rs.next());
				assertEquals(1, rs.getInt(1));
			}
			try (ResultSet rs = st.executeQuery("SELECT oid FROM pg_catalog.pg_class "
					+ "WHERE relnamespace = 'public'::regnamespace AND relname = '" + oldPartition + "'")) {
				assertTrue(rs.next());
				detachedOid = rs.getLong(1);
			}
			// Verify tablesById distinguishes detached partitioned table (droppable, not standalone)
			PostgresPartitionApplySupport support = new PostgresPartitionApplySupport();
			PartitionApplySupport.TableState state = support.tablesById(conn, java.util.List.of(detachedOid))
					.get(detachedOid);
			assertTrue(state.partitionedTable());
			assertTrue(state.isDroppable());
			assertTrue(!state.isStandalone());
		}

		// Backdate confirmedAt in the run record by 2 days so drop.after (1 day) is due
		String past = java.time.Instant.now().minus(java.time.Duration.ofDays(2)).toString();
		try (var stream = Files.walk(runsDir.toPath())) {
			for (Path file : stream.filter(p -> p.toString().endsWith(".json")).toList()) {
				String content = Files.readString(file, StandardCharsets.UTF_8);
				if (content.contains("\"confirmedAt\"")) {
					Files.writeString(file,
							content.replaceAll("\"confirmedAt\"\\s*:\\s*\"[^\"]+\"", "\"confirmedAt\" : \"" + past + "\""),
							StandardCharsets.UTF_8);
				}
			}
		}

		// Run apply with DETACHED_TABLE_DROP -> drops detached period table and its 4 hash leaves
		ApplyMaintenanceCommand dropCmd = new ApplyMaintenanceCommand();
		dropCmd.setDataSource(ds);
		dropCmd.setPolicyFile(detachPolicy);
		dropCmd.setRunDirectory(runsDir);
		dropCmd.setAllowedOperations(java.util.Set.of(MaintenanceOperation.PARTITION_DETACH,
				MaintenanceOperation.DETACHED_TABLE_DROP));
		dropCmd.run();
		assertEquals(PartitionExpiryResult.Status.APPLIED,
				dropCmd.getPartitionResult().results().getFirst().drop().status());

		try (Connection conn = ds.getConnection();
				Statement st = conn.createStatement();
				ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM pg_catalog.pg_class "
						+ "WHERE relnamespace = 'public'::regnamespace AND relname LIKE '" + oldPartition + "%'")) {
			assertTrue(rs.next());
			assertEquals(0, rs.getInt(1));
		}
	}
}
