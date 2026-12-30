/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.yugabyte;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

import dev.sqlapp.data.db.command.maintenance.ApplyMaintenanceCommand;
import dev.sqlapp.data.db.command.maintenance.PlanMaintenanceCommand;
import dev.sqlapp.data.db.maintenance.partition.PartitionParentApplyResult;
import dev.sqlapp.data.db.maintenance.partition.PartitionPlanIssue;
import dev.sqlapp.data.db.maintenance.partition.PartitionPolicyResult;

/**
 * Real-engine verification of YugabyteDB YSQL 15 empty-table RANGE + HASH
 * subpartition initialization, subsequent {@code ahead} leaf creation, and
 * non-empty guard.
 */
class YugabytePartitionInitializeDockerTest {

	private static final String IMAGE = System.getProperty("sqlapp.test.yugabyte.image",
			"yugabytedb/yugabyte:2026.1.2.0-b137");
	private static final String DDL_FLAG = "ysql_yb_ddl_transaction_block_enabled=true";
	private static final String LOCK_FLAG = "enable_object_locking_for_table_locks=true";

	@TempDir
	Path directory;

	private static GenericContainer<?> cluster(String... flags) {
		String names = String.join(",", Stream.of(flags).map(f -> f.substring(0, f.indexOf('='))).toList());
		String all = String.join(",", flags) + ",allowed_preview_flags_csv={" + names + "}";
		return new GenericContainer<>(DockerImageName.parse(IMAGE)).withExposedPorts(5433)
				.withCommand("bin/yugabyted", "start", "--background=false", "--tserver_flags=" + all,
						"--master_flags=" + all)
				.waitingFor(Wait.forListeningPort().withStartupTimeout(Duration.ofMinutes(3)));
	}

	@Test
	void initializesEmptyTableWithHashSubpartitionsAndAddsAheadPeriodOnYugabyte() throws Exception {
		try (GenericContainer<?> container = cluster(DDL_FLAG, LOCK_FLAG)) {
			container.start();
			PGSimpleDataSource ds = new PGSimpleDataSource();
			ds.setUrl("jdbc:postgresql://" + container.getHost() + ":" + container.getMappedPort(5433) + "/yugabyte");
			ds.setUser("yugabyte");
			ds.setPassword("yugabyte");

			// Wait briefly for YSQL to accept connections.
			long deadline = System.nanoTime() + Duration.ofMinutes(2).toNanos();
			while (true) {
				try (Connection c = ds.getConnection(); Statement s = c.createStatement()) {
					s.execute("SELECT 1");
					break;
				} catch (Exception e) {
					if (System.nanoTime() > deadline) {
						throw e;
					}
					Thread.sleep(500);
				}
			}

			LocalDate currentMonth = LocalDate.now(ZoneOffset.UTC).withDayOfMonth(1);
			LocalDate startMonth = currentMonth.minusMonths(1);
			Instant baseTime = currentMonth.plusDays(10).atStartOfDay(ZoneOffset.UTC).toInstant();

			try (Connection conn = ds.getConnection(); Statement st = conn.createStatement()) {
				st.execute("CREATE TABLE public.init_events ("
						+ "id BIGINT NOT NULL, created_at TIMESTAMPTZ NOT NULL, tenant_id INT NOT NULL, "
						+ "PRIMARY KEY (id, created_at, tenant_id))");
				st.execute("CREATE TABLE public.nonempty_events ("
						+ "id BIGINT NOT NULL, created_at TIMESTAMPTZ NOT NULL, "
						+ "PRIMARY KEY (id, created_at))");
				st.execute("INSERT INTO public.nonempty_events VALUES (1, '2026-06-01T00:00:00Z')");
			}

			Path policy = directory.resolve("init-policy.yaml");
			Files.writeString(policy, """
					partitions:
					  - id: init-events
					    table: public.init_events
					    interval: MONTH
					    timeZone: UTC
					    ahead: 1
					    partitionBy: created_at
					    start: "%s"
					    subpartitionBy:
					      type: HASH
					      column: tenant_id
					      count: 4
					""".formatted(startMonth.toString()), StandardCharsets.UTF_8);

			PlanMaintenanceCommand plan = new PlanMaintenanceCommand();
			plan.setDataSource(ds);
			plan.setPolicyFile(policy.toFile());
			plan.setBaseTime(baseTime);
			plan.run();
			PartitionPolicyResult planned = plan.getPartitionResult().results().getFirst();
			assertEquals(PartitionPolicyResult.Status.CHANGES, planned.status(), () -> planned.issues().toString());
			assertEquals(3, planned.plan().initialization().initialPartitions().size());

			ApplyMaintenanceCommand apply = new ApplyMaintenanceCommand();
			apply.setDataSource(ds);
			apply.setPolicyFile(policy.toFile());
			apply.setRunDirectory(directory.resolve("runs-1").toFile());
			apply.run();
			assertEquals(PartitionParentApplyResult.Status.APPLIED,
					apply.getPartitionResult().results().getFirst().status());

			try (Connection conn = ds.getConnection(); Statement st = conn.createStatement();
					ResultSet rs = st.executeQuery(
							"SELECT count(*) FROM pg_inherits WHERE inhparent = 'public.init_events'::regclass")) {
				assertTrue(rs.next());
				assertEquals(3, rs.getInt(1));
			}

			// Next run with ahead: 2 adds a 4th period with 4 HASH leaves.
			Files.writeString(policy, """
					partitions:
					  - id: init-events
					    table: public.init_events
					    interval: MONTH
					    timeZone: UTC
					    ahead: 2
					    partitionBy: created_at
					    start: "%s"
					    subpartitionBy:
					      type: HASH
					      column: tenant_id
					      count: 4
					""".formatted(startMonth.toString()), StandardCharsets.UTF_8);

			ApplyMaintenanceCommand applyAhead = new ApplyMaintenanceCommand();
			applyAhead.setDataSource(ds);
			applyAhead.setPolicyFile(policy.toFile());
			applyAhead.setRunDirectory(directory.resolve("runs-2").toFile());
			applyAhead.run();
			assertEquals(PartitionParentApplyResult.Status.APPLIED,
					applyAhead.getPartitionResult().results().getFirst().status());

			try (Connection conn = ds.getConnection(); Statement st = conn.createStatement();
					ResultSet rs = st.executeQuery(
							"SELECT count(*) FROM pg_inherits WHERE inhparent = 'public.init_events'::regclass")) {
				assertTrue(rs.next());
				assertEquals(4, rs.getInt(1));
			}

			// Non-empty table fails with TABLE_NOT_EMPTY.
			Path nonEmptyPolicy = directory.resolve("nonempty-policy.yaml");
			Files.writeString(nonEmptyPolicy, """
					partitions:
					  - id: nonempty-events
					    table: public.nonempty_events
					    interval: MONTH
					    timeZone: UTC
					    ahead: 1
					    partitionBy: created_at
					""", StandardCharsets.UTF_8);
			PlanMaintenanceCommand nonEmptyPlan = new PlanMaintenanceCommand();
			nonEmptyPlan.setDataSource(ds);
			nonEmptyPlan.setPolicyFile(nonEmptyPolicy.toFile());
			nonEmptyPlan.setBaseTime(baseTime);
			nonEmptyPlan.setFailOnProblems(false);
			nonEmptyPlan.run();
			PartitionPolicyResult nonEmpty = nonEmptyPlan.getPartitionResult().results().getFirst();
			assertEquals(PartitionPolicyResult.Status.VALIDATION_FAILED, nonEmpty.status());
			assertTrue(nonEmpty.issues().stream().anyMatch(i -> i.code() == PartitionPlanIssue.Code.TABLE_NOT_EMPTY),
					() -> nonEmpty.issues().toString());
		}
	}
}
