/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.saphana;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.Transferable;
import org.testcontainers.utility.DockerImageName;

import com.sap.db.jdbcext.DataSourceSAP;

import dev.sqlapp.data.db.command.maintenance.ApplyMaintenanceCommand;
import dev.sqlapp.data.db.command.maintenance.PlanMaintenanceCommand;
import dev.sqlapp.data.db.dialect.test.ReusableTestcontainers;
import dev.sqlapp.data.db.maintenance.partition.PartitionParentApplyResult;
import dev.sqlapp.data.db.maintenance.partition.PartitionPlanIssue;
import dev.sqlapp.data.db.maintenance.partition.PartitionPolicyResult;

/**
 * Real-engine verification of SAP HANA 2.0 empty-table RANGE partition
 * initialization ({@code ALTER TABLE ... PARTITION BY RANGE (...) (...)}),
 * subsequent {@code ahead} creation, and non-empty guard.
 */
class SapHanaPartitionInitializeDockerTest {

	private static final String PASSWORD = "HxeTest9xA";
	private static final String PASSWORD_JSON = "{\"master_password\":\"" + PASSWORD + "\"}";
	private static final GenericContainer<?> HANA = ReusableTestcontainers
			.configure(new GenericContainer<>(DockerImageName.parse("saplabs/hanaexpress:2.00.088.00.20251110.1"))
					.withCopyToContainer(Transferable.of(PASSWORD_JSON), "/hana/password.json")
					.withCommand("--passwords-url", "file:///hana/password.json", "--agree-to-sap-license",
							"--dont-check-system")
					.withExposedPorts(39041)
					.withCreateContainerCmdModifier(
							command -> command.withHostName("hxehost").getHostConfig().withShmSize(1L << 30))
					.waitingFor(
							Wait.forLogMessage(".*Startup finished.*", 1).withStartupTimeout(Duration.ofMinutes(30))));

	@TempDir
	Path directory;

	@BeforeAll
	static void startContainer() {
		ReusableTestcontainers.start(HANA);
	}

	@AfterAll
	static void stopContainer() {
		ReusableTestcontainers.stop(HANA);
	}

	@Test
	void initializesEmptyColumnTableAndAddsAheadPeriodOnSapHana2() throws Exception {
		DataSourceSAP ds = dataSource();
		LocalDate currentMonth = LocalDate.now(ZoneOffset.UTC).withDayOfMonth(1);
		LocalDate startMonth = currentMonth.minusMonths(1);
		Instant baseTime = currentMonth.plusDays(10).atStartOfDay(ZoneOffset.UTC).toInstant();

		try (Connection conn = ds.getConnection(); Statement st = conn.createStatement()) {
			dropQuietly(st, "DROP SCHEMA HANA_PART_INIT CASCADE");
			st.execute("CREATE SCHEMA HANA_PART_INIT");
			st.execute("CREATE COLUMN TABLE HANA_PART_INIT.INIT_EVENTS ("
					+ "ID BIGINT NOT NULL, CREATED_AT DATE NOT NULL, STATUS NVARCHAR(16), "
					+ "PRIMARY KEY (ID, CREATED_AT))");
			st.execute("CREATE COLUMN TABLE HANA_PART_INIT.NONEMPTY_EVENTS ("
					+ "ID BIGINT NOT NULL, CREATED_AT DATE NOT NULL, "
					+ "PRIMARY KEY (ID, CREATED_AT))");
			st.execute("INSERT INTO HANA_PART_INIT.NONEMPTY_EVENTS VALUES (1, '2026-06-01')");
		}

		try {
			Path policy = directory.resolve("init-policy.yaml");
			Files.writeString(policy, """
					partitions:
					  - id: init-events
					    table: HANA_PART_INIT.INIT_EVENTS
					    interval: MONTH
					    timeZone: UTC
					    ahead: 1
					    partitionBy: CREATED_AT
					    start: "%s"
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
							"SELECT COUNT(*) FROM TABLE_PARTITIONS "
									+ "WHERE SCHEMA_NAME = 'HANA_PART_INIT' AND TABLE_NAME = 'INIT_EVENTS'")) {
				assertTrue(rs.next());
				assertEquals(3, rs.getInt(1));
			}

			// Next run with ahead: 2 adds a 4th partition.
			Files.writeString(policy, """
					partitions:
					  - id: init-events
					    table: HANA_PART_INIT.INIT_EVENTS
					    interval: MONTH
					    timeZone: UTC
					    ahead: 2
					    partitionBy: CREATED_AT
					    start: "%s"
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
							"SELECT COUNT(*) FROM TABLE_PARTITIONS "
									+ "WHERE SCHEMA_NAME = 'HANA_PART_INIT' AND TABLE_NAME = 'INIT_EVENTS'")) {
				assertTrue(rs.next());
				assertEquals(4, rs.getInt(1));
			}

			// Non-empty table fails with TABLE_NOT_EMPTY.
			Path nonEmptyPolicy = directory.resolve("nonempty-policy.yaml");
			Files.writeString(nonEmptyPolicy, """
					partitions:
					  - id: nonempty-events
					    table: HANA_PART_INIT.NONEMPTY_EVENTS
					    interval: MONTH
					    timeZone: UTC
					    ahead: 1
					    partitionBy: CREATED_AT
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
		} finally {
			try (Connection conn = ds.getConnection(); Statement st = conn.createStatement()) {
				dropQuietly(st, "DROP SCHEMA HANA_PART_INIT CASCADE");
			}
		}
	}

	@Test
	void initializesHashSubpartitionedTableAndAddsAheadPeriodOnSapHana2() throws Exception {
		DataSourceSAP ds = dataSource();
		LocalDate currentMonth = LocalDate.now(ZoneOffset.UTC).withDayOfMonth(1);
		LocalDate startMonth = currentMonth.minusMonths(1);

		try (Connection conn = ds.getConnection(); Statement st = conn.createStatement()) {
			dropQuietly(st, "DROP SCHEMA HANA_SUB_INIT CASCADE");
			st.execute("CREATE SCHEMA HANA_SUB_INIT");
			st.execute("CREATE COLUMN TABLE HANA_SUB_INIT.SUB_EVENTS ("
					+ "ID BIGINT NOT NULL, CREATED_AT DATE NOT NULL, TENANT_ID NVARCHAR(36) NOT NULL, "
					+ "PRIMARY KEY (ID, CREATED_AT, TENANT_ID))");
		}

		try {
			Path policy = directory.resolve("hana-sub-policy.yaml");
			Files.writeString(policy, """
					partitions:
					  - id: sub-events
					    table: HANA_SUB_INIT.SUB_EVENTS
					    interval: MONTH
					    timeZone: UTC
					    ahead: 1
					    partitionBy: CREATED_AT
					    start: "%s"
					    subpartitionBy:
					      type: HASH
					      column: TENANT_ID
					      count: 4
					""".formatted(startMonth.toString()), StandardCharsets.UTF_8);

			ApplyMaintenanceCommand initCmd = new ApplyMaintenanceCommand();
			initCmd.setDataSource(ds);
			initCmd.setPolicyFile(policy.toFile());
			initCmd.setRunDirectory(directory.resolve("hana-sub-runs-1").toFile());
			initCmd.run();
			assertEquals(PartitionParentApplyResult.Status.APPLIED,
					initCmd.getPartitionResult().results().getFirst().status());

			// Next run with ahead: 2 adds a 4th period with 4 hash subpartitions.
			Files.writeString(policy, """
					partitions:
					  - id: sub-events
					    table: HANA_SUB_INIT.SUB_EVENTS
					    interval: MONTH
					    timeZone: UTC
					    ahead: 2
					    partitionBy: CREATED_AT
					    subpartitionBy:
					      type: HASH
					      column: TENANT_ID
					      count: 4
					""", StandardCharsets.UTF_8);

			ApplyMaintenanceCommand aheadCmd = new ApplyMaintenanceCommand();
			aheadCmd.setDataSource(ds);
			aheadCmd.setPolicyFile(policy.toFile());
			aheadCmd.setRunDirectory(directory.resolve("hana-sub-runs-2").toFile());
			aheadCmd.run();
			assertEquals(PartitionParentApplyResult.Status.APPLIED,
					aheadCmd.getPartitionResult().results().getFirst().status());

			try (Connection conn = ds.getConnection(); Statement st = conn.createStatement();
					ResultSet rs = st.executeQuery(
							"SELECT COUNT(DISTINCT LEVEL_1_PARTITION), COUNT(*) FROM TABLE_PARTITIONS "
									+ "WHERE SCHEMA_NAME = 'HANA_SUB_INIT' AND TABLE_NAME = 'SUB_EVENTS' "
									+ "AND LEVEL_2_PARTITION > 0")) {
				assertTrue(rs.next());
				assertEquals(4, rs.getInt(1));
				assertEquals(16, rs.getInt(2));
			}
		} finally {
			try (Connection conn = ds.getConnection(); Statement st = conn.createStatement()) {
				dropQuietly(st, "DROP SCHEMA HANA_SUB_INIT CASCADE");
			}
		}
	}

	private static DataSourceSAP dataSource() {
		DataSourceSAP ds = new DataSourceSAP();
		ds.setUrl("jdbc:sap://" + HANA.getHost() + ":" + HANA.getMappedPort(39041) + "/?databaseName=HXE");
		ds.setUser("SYSTEM");
		ds.setPassword(PASSWORD);
		return ds;
	}

	private static void dropQuietly(Statement st, String sql) {
		try {
			st.execute(sql);
		} catch (SQLException ignored) {
		}
	}
}
