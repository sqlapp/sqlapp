/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.oracle;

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
import org.testcontainers.oracle.OracleContainer;

import dev.sqlapp.data.db.command.exceptions.CommandException;
import dev.sqlapp.data.db.command.maintenance.ApplyMaintenanceCommand;
import dev.sqlapp.data.db.command.maintenance.PlanMaintenanceCommand;
import dev.sqlapp.data.db.dialect.test.ReusableTestcontainers;
import dev.sqlapp.data.db.maintenance.MaintenanceOperation;
import dev.sqlapp.data.db.maintenance.partition.PartitionExpiryResult;
import dev.sqlapp.data.db.maintenance.partition.PartitionParentApplyResult.Status;
import dev.sqlapp.data.db.maintenance.partition.PartitionPlanIssue;
import dev.sqlapp.data.db.maintenance.partition.PartitionPolicyResult;
import oracle.jdbc.pool.OracleDataSource;

/**
 * Docker tests for Oracle 12.2+ empty-table partition initialization
 * ({@code ALTER TABLE ... MODIFY PARTITION BY RANGE ... SUBPARTITION BY HASH})
 * and subsequent {@code ahead} partition creation.
 */
class OraclePartitionInitializeDockerTest {

	@TempDir
	Path directory;

	private static OracleContainer db;

	@BeforeAll
	static void startDb() {
		db = ReusableTestcontainers.configure(new OracleContainer("gvenzl/oracle-free:23-slim-faststart"));
		ReusableTestcontainers.start(db);
	}

	@AfterAll
	static void stopDb() {
		if (db != null) {
			ReusableTestcontainers.stop(db);
		}
	}

	private static OracleDataSource dataSource() throws Exception {
		OracleDataSource ds = new OracleDataSource();
		ds.setURL(db.getJdbcUrl());
		ds.setUser(db.getUsername());
		ds.setPassword(db.getPassword());
		return ds;
	}

	@Test
	void initializesEmptyTableWithHashSubpartitions() throws Exception {
		OracleDataSource ds = dataSource();
		String schema = db.getUsername().toUpperCase();
		LocalDate month = LocalDate.now(ZoneOffset.UTC).withDayOfMonth(1);
		try (Connection conn = ds.getConnection(); Statement st = conn.createStatement()) {
			st.execute("CREATE TABLE INIT_EVENTS ("
					+ "ID NUMBER(19) NOT NULL,"
					+ "CREATED_AT DATE NOT NULL,"
					+ "TENANT_ID VARCHAR2(36) NOT NULL,"
					+ "CONSTRAINT PK_INIT_EVENTS PRIMARY KEY (ID, CREATED_AT, TENANT_ID))");
		}
		File policyFile = directory.resolve("oracle-init.yaml").toFile();
		Files.writeString(policyFile.toPath(), """
				partitions:
				  - id: init-events
				    table: %s.INIT_EVENTS
				    partitionBy: CREATED_AT
				    start: %s
				    subpartitionBy:
				      type: HASH
				      column: TENANT_ID
				      count: 4
				    interval: MONTH
				    timeZone: UTC
				    ahead: 1
				""".formatted(schema, month.minusMonths(1)), StandardCharsets.UTF_8);
		File planFile = directory.resolve("oracle-init-plan.json").toFile();
		File runsDir = directory.resolve("oracle-init-runs").toFile();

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

		try (Connection conn = ds.getConnection();
				Statement st = conn.createStatement();
				ResultSet rs = st.executeQuery(
						"SELECT PARTITIONED FROM USER_TABLES WHERE TABLE_NAME = 'INIT_EVENTS'")) {
			assertTrue(rs.next());
			assertEquals("YES", rs.getString(1));
		}
	}

	@Test
	void dropsExpiredSubpartitionedPeriodWithDropPartitionAndRejectsDetach() throws Exception {
		OracleDataSource ds = dataSource();
		String schema = db.getUsername().toUpperCase();
		LocalDate month = LocalDate.now(ZoneOffset.UTC).withDayOfMonth(1);
		LocalDate oldMonth = month.minusMonths(2);
		try (Connection conn = ds.getConnection(); Statement st = conn.createStatement()) {
			st.execute("CREATE TABLE DROP_SUB_EVENTS ("
					+ "ID NUMBER(19) NOT NULL,"
					+ "CREATED_AT DATE NOT NULL,"
					+ "TENANT_ID VARCHAR2(36) NOT NULL,"
					+ "CONSTRAINT PK_DROP_SUB_EVENTS PRIMARY KEY (ID, CREATED_AT, TENANT_ID))");
		}
		File runsDir = directory.resolve("oracle-drop-sub-runs").toFile();
		File initPolicy = directory.resolve("oracle-drop-sub-init.yaml").toFile();
		Files.writeString(initPolicy.toPath(), """
				partitions:
				  - id: drop-sub-events
				    table: %s.DROP_SUB_EVENTS
				    partitionBy: CREATED_AT
				    start: %s
				    subpartitionBy:
				      type: HASH
				      column: TENANT_ID
				      count: 4
				    interval: MONTH
				    timeZone: UTC
				    ahead: 0
				""".formatted(schema, oldMonth), StandardCharsets.UTF_8);
		ApplyMaintenanceCommand initCmd = new ApplyMaintenanceCommand();
		initCmd.setDataSource(ds);
		initCmd.setPolicyFile(initPolicy);
		initCmd.setRunDirectory(runsDir);
		initCmd.run();
		assertEquals(Status.APPLIED, initCmd.getPartitionResult().results().getFirst().status());

		try (Connection conn = ds.getConnection(); Statement st = conn.createStatement()) {
			st.execute("INSERT INTO DROP_SUB_EVENTS VALUES (1, DATE '" + oldMonth + "', 'tenant-a')");
			st.execute("INSERT INTO DROP_SUB_EVENTS VALUES (2, DATE '" + month + "', 'tenant-b')");
		}

		// DETACH on subpartitioned table is rejected with UNSUPPORTED_OPERATION
		File detachPolicy = directory.resolve("oracle-drop-sub-detach.yaml").toFile();
		Files.writeString(detachPolicy.toPath(), """
				partitions:
				  - id: drop-sub-events
				    table: %s.DROP_SUB_EVENTS
				    partitionBy: CREATED_AT
				    subpartitionBy:
				      type: HASH
				      column: TENANT_ID
				      count: 4
				    interval: MONTH
				    timeZone: UTC
				    ahead: 0
				    retention:
				      months: 1
				    expiry:
				      action: DETACH
				      mode: NORMAL
				""".formatted(schema), StandardCharsets.UTF_8);
		PlanMaintenanceCommand detachPlan = new PlanMaintenanceCommand();
		detachPlan.setDataSource(ds);
		detachPlan.setPolicyFile(detachPolicy);
		detachPlan.setRunDirectory(runsDir);
		assertThrows(CommandException.class, detachPlan::run);
		assertTrue(detachPlan.getPartitionResult().results().getFirst().issues().stream()
				.anyMatch(i -> i.code() == PartitionPlanIssue.Code.UNSUPPORTED_OPERATION));

		// DROP_PARTITION drops the expired period + all 4 subpartitions
		File dropPolicy = directory.resolve("oracle-drop-sub-drop.yaml").toFile();
		Files.writeString(dropPolicy.toPath(), """
				partitions:
				  - id: drop-sub-events
				    table: %s.DROP_SUB_EVENTS
				    partitionBy: CREATED_AT
				    subpartitionBy:
				      type: HASH
				      column: TENANT_ID
				      count: 4
				    interval: MONTH
				    timeZone: UTC
				    ahead: 0
				    retention:
				      months: 1
				    expiry:
				      action: DROP_PARTITION
				      maxPerRun: 1
				""".formatted(schema), StandardCharsets.UTF_8);
		ApplyMaintenanceCommand dropCmd = new ApplyMaintenanceCommand();
		dropCmd.setDataSource(ds);
		dropCmd.setPolicyFile(dropPolicy);
		dropCmd.setRunDirectory(runsDir);
		dropCmd.setAllowedOperations(java.util.Set.of(MaintenanceOperation.PARTITION_DROP));
		dropCmd.run();
		assertEquals(PartitionExpiryResult.Status.APPLIED,
				dropCmd.getPartitionResult().results().getFirst().expiry().status());

		try (Connection conn = ds.getConnection(); Statement st = conn.createStatement()) {
			try (ResultSet rs = st.executeQuery(
					"SELECT COUNT(*) FROM USER_TAB_PARTITIONS WHERE TABLE_NAME = 'DROP_SUB_EVENTS'")) {
				assertTrue(rs.next());
				assertEquals(2, rs.getInt(1));
			}
			try (ResultSet rs = st.executeQuery(
					"SELECT COUNT(*) FROM USER_TAB_SUBPARTITIONS WHERE TABLE_NAME = 'DROP_SUB_EVENTS'")) {
				assertTrue(rs.next());
				assertEquals(8, rs.getInt(1));
			}
			try (ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM DROP_SUB_EVENTS")) {
				assertTrue(rs.next());
				assertEquals(1, rs.getInt(1));
			}
		}
	}
}
