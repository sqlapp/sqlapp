/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.oceanbase;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;

import javax.sql.DataSource;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import dev.sqlapp.data.db.command.maintenance.ApplyMaintenanceCommand;
import dev.sqlapp.data.db.command.maintenance.PlanMaintenanceCommand;
import dev.sqlapp.data.db.dialect.test.RowPurgeDockerScenarios;
import dev.sqlapp.data.db.maintenance.partition.PartitionParentApplyResult;
import dev.sqlapp.data.db.maintenance.partition.PartitionPlanIssue;
import dev.sqlapp.data.db.maintenance.partition.PartitionPolicyResult;

/**
 * Real-engine verification of OceanBase 4.3 MySQL-mode empty-table RANGE
 * partition initialization, subsequent {@code ahead} creation, and non-empty
 * guard.
 */
class OceanBaseMySqlPartitionInitializeDockerTest {

	private static String database;
	private static DataSource dataSource;

	@TempDir
	Path directory;

	@BeforeAll
	static void start() throws SQLException {
		database = OceanBaseTestServer.createDatabase("sqlapp_obinit_");
		dataSource = RowPurgeDockerScenarios.dataSource(() -> OceanBaseTestServer.connect(database,
				"connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true"));
	}

	@AfterAll
	static void stop() throws SQLException {
		OceanBaseTestServer.dropDatabase(database);
	}

	@Test
	void initializesEmptyTableAndAddsAheadPeriodOnOceanBase() throws Exception {
		LocalDate currentMonth = LocalDate.now(ZoneOffset.UTC).withDayOfMonth(1);
		LocalDate startMonth = currentMonth.minusMonths(1);
		Instant baseTime = currentMonth.plusDays(10).atStartOfDay(ZoneOffset.UTC).toInstant();

		try (Connection conn = dataSource.getConnection(); Statement st = conn.createStatement()) {
			st.execute("CREATE TABLE init_events ("
					+ "id BIGINT NOT NULL, created_at DATE NOT NULL, note VARCHAR(32), "
					+ "PRIMARY KEY (id, created_at))");
			st.execute("CREATE TABLE nonempty_events ("
					+ "id BIGINT NOT NULL, created_at DATE NOT NULL, "
					+ "PRIMARY KEY (id, created_at))");
			st.execute("INSERT INTO nonempty_events VALUES (1, '2026-06-01')");
		}

		Path policy = directory.resolve("init-policy.yaml");
		Files.writeString(policy, """
				partitions:
				  - id: init-events
				    table: %s.init_events
				    interval: MONTH
				    timeZone: UTC
				    ahead: 1
				    partitionBy: created_at
				    start: "%s"
				""".formatted(database, startMonth.toString()), StandardCharsets.UTF_8);

		PlanMaintenanceCommand plan = new PlanMaintenanceCommand();
		plan.setDataSource(dataSource);
		plan.setPolicyFile(policy.toFile());
		plan.setBaseTime(baseTime);
		plan.run();
		PartitionPolicyResult planned = plan.getPartitionResult().results().getFirst();
		assertEquals(PartitionPolicyResult.Status.CHANGES, planned.status(), () -> planned.issues().toString());
		assertEquals(3, planned.plan().initialization().initialPartitions().size());

		ApplyMaintenanceCommand apply = new ApplyMaintenanceCommand();
		apply.setDataSource(dataSource);
		apply.setPolicyFile(policy.toFile());
		apply.setRunDirectory(directory.resolve("runs-1").toFile());
		apply.run();
		assertEquals(PartitionParentApplyResult.Status.APPLIED,
				apply.getPartitionResult().results().getFirst().status());

		try (Connection conn = dataSource.getConnection(); Statement st = conn.createStatement();
				ResultSet rs = st.executeQuery(
						"SELECT COUNT(*) FROM information_schema.PARTITIONS "
								+ "WHERE TABLE_SCHEMA = '" + database
								+ "' AND TABLE_NAME = 'init_events' AND PARTITION_NAME IS NOT NULL")) {
			assertTrue(rs.next());
			assertEquals(3, rs.getInt(1));
		}

		// Next run with ahead: 2 adds a 4th partition.
		Files.writeString(policy, """
				partitions:
				  - id: init-events
				    table: %s.init_events
				    interval: MONTH
				    timeZone: UTC
				    ahead: 2
				    partitionBy: created_at
				    start: "%s"
				""".formatted(database, startMonth.toString()), StandardCharsets.UTF_8);

		ApplyMaintenanceCommand applyAhead = new ApplyMaintenanceCommand();
		applyAhead.setDataSource(dataSource);
		applyAhead.setPolicyFile(policy.toFile());
		applyAhead.setRunDirectory(directory.resolve("runs-2").toFile());
		applyAhead.run();
		assertEquals(PartitionParentApplyResult.Status.APPLIED,
				applyAhead.getPartitionResult().results().getFirst().status());

		try (Connection conn = dataSource.getConnection(); Statement st = conn.createStatement();
				ResultSet rs = st.executeQuery(
						"SELECT COUNT(*) FROM information_schema.PARTITIONS "
								+ "WHERE TABLE_SCHEMA = '" + database
								+ "' AND TABLE_NAME = 'init_events' AND PARTITION_NAME IS NOT NULL")) {
			assertTrue(rs.next());
			assertEquals(4, rs.getInt(1));
		}

		// Non-empty table fails with TABLE_NOT_EMPTY.
		Path nonEmptyPolicy = directory.resolve("nonempty-policy.yaml");
		Files.writeString(nonEmptyPolicy, """
				partitions:
				  - id: nonempty-events
				    table: %s.nonempty_events
				    interval: MONTH
				    timeZone: UTC
				    ahead: 1
				    partitionBy: created_at
				""".formatted(database), StandardCharsets.UTF_8);
		PlanMaintenanceCommand nonEmptyPlan = new PlanMaintenanceCommand();
		nonEmptyPlan.setDataSource(dataSource);
		nonEmptyPlan.setPolicyFile(nonEmptyPolicy.toFile());
		nonEmptyPlan.setBaseTime(baseTime);
		nonEmptyPlan.setFailOnProblems(false);
		nonEmptyPlan.run();
		PartitionPolicyResult nonEmpty = nonEmptyPlan.getPartitionResult().results().getFirst();
		assertEquals(PartitionPolicyResult.Status.VALIDATION_FAILED, nonEmpty.status());
		assertTrue(nonEmpty.issues().stream().anyMatch(i -> i.code() == PartitionPlanIssue.Code.TABLE_NOT_EMPTY),
				() -> nonEmpty.issues().toString());
	}

	@Test
	void initializesKeySubpartitionsAddsAheadAndDropsExpiredPeriodOnOceanBase() throws Exception {
		LocalDate currentMonth = LocalDate.now(ZoneOffset.UTC).withDayOfMonth(1);
		LocalDate oldMonth = currentMonth.minusMonths(2);

		try (Connection conn = dataSource.getConnection(); Statement st = conn.createStatement()) {
			st.execute("CREATE TABLE init_sub_events ("
					+ "id BIGINT NOT NULL, created_at DATETIME NOT NULL, tenant_id VARCHAR(36) NOT NULL, "
					+ "PRIMARY KEY (id, created_at, tenant_id))");
		}

		Path policy = directory.resolve("ob-sub-policy.yaml");
		Files.writeString(policy, """
				partitions:
				  - id: init-sub-events
				    table: %s.init_sub_events
				    interval: MONTH
				    timeZone: UTC
				    ahead: 0
				    partitionBy: created_at
				    start: "%s"
				    subpartitionBy:
				      type: HASH
				      column: tenant_id
				      count: 4
				""".formatted(database, oldMonth.toString()), StandardCharsets.UTF_8);

		ApplyMaintenanceCommand initCmd = new ApplyMaintenanceCommand();
		initCmd.setDataSource(dataSource);
		initCmd.setPolicyFile(policy.toFile());
		initCmd.setRunDirectory(directory.resolve("sub-runs-1").toFile());
		initCmd.run();
		assertEquals(PartitionParentApplyResult.Status.APPLIED,
				initCmd.getPartitionResult().results().getFirst().status());

		try (Connection conn = dataSource.getConnection(); Statement st = conn.createStatement()) {
			st.execute("INSERT INTO init_sub_events VALUES (1, '" + oldMonth + " 12:00:00', 'tenant-a')");
			st.execute("INSERT INTO init_sub_events VALUES (2, '" + currentMonth + " 12:00:00', 'tenant-b')");
		}

		// Ahead + DROP_PARTITION on subpartitioned table
		Files.writeString(policy, """
				partitions:
				  - id: init-sub-events
				    table: %s.init_sub_events
				    interval: MONTH
				    timeZone: UTC
				    ahead: 1
				    retention:
				      months: 1
				    partitionBy: created_at
				    subpartitionBy:
				      type: HASH
				      column: tenant_id
				      count: 4
				    expiry:
				      action: DROP_PARTITION
				      maxPerRun: 1
				""".formatted(database), StandardCharsets.UTF_8);

		ApplyMaintenanceCommand nextCmd = new ApplyMaintenanceCommand();
		nextCmd.setDataSource(dataSource);
		nextCmd.setPolicyFile(policy.toFile());
		nextCmd.setRunDirectory(directory.resolve("sub-runs-2").toFile());
		nextCmd.setAllowedOperations(java.util.Set.of(dev.sqlapp.data.db.maintenance.MaintenanceOperation.PARTITION_DROP));
		nextCmd.run();
		assertEquals(PartitionParentApplyResult.Status.APPLIED,
				nextCmd.getPartitionResult().results().getFirst().status());
		assertEquals(dev.sqlapp.data.db.maintenance.partition.PartitionExpiryResult.Status.APPLIED,
				nextCmd.getPartitionResult().results().getFirst().expiry().status());

		try (Connection conn = dataSource.getConnection(); Statement st = conn.createStatement()) {
			try (ResultSet rs = st.executeQuery(
					"SELECT MAX(SUBPARTITION_METHOD), COUNT(DISTINCT PARTITION_NAME), COUNT(*) "
							+ "FROM information_schema.PARTITIONS WHERE TABLE_SCHEMA = '" + database
							+ "' AND TABLE_NAME = 'init_sub_events' AND SUBPARTITION_NAME IS NOT NULL")) {
				assertTrue(rs.next());
				assertEquals("KEY", rs.getString(1));
				assertEquals(3, rs.getInt(2));
				assertEquals(12, rs.getInt(3));
			}
			try (ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM init_sub_events")) {
				assertTrue(rs.next());
				assertEquals(1, rs.getInt(1));
			}
		}
	}
}
