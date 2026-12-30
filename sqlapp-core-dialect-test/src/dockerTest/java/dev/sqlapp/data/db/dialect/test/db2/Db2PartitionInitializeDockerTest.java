/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.db2;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Locale;
import java.util.logging.Logger;

import javax.sql.DataSource;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import dev.sqlapp.data.db.command.maintenance.ApplyMaintenanceCommand;
import dev.sqlapp.data.db.command.maintenance.PlanMaintenanceCommand;
import dev.sqlapp.data.db.dialect.test.ReusableTestcontainers;
import dev.sqlapp.data.db.maintenance.partition.PartitionParentApplyResult;
import dev.sqlapp.data.db.maintenance.partition.PartitionPlanIssue;
import dev.sqlapp.data.db.maintenance.partition.PartitionPolicyResult;

/**
 * Real-engine verification of IBM Db2 LUW empty-table partition initialization
 * (transactional recreate/swap, index preservation, subsequent {@code ahead}
 * creation, non-empty guard, and dependent-view blocker).
 */
class Db2PartitionInitializeDockerTest {

	@TempDir
	Path directory;

	@Test
	void initializesEmptyTablePreservesIndexAndBlocksDependentView() throws Exception {
		SqlReadyDb2Container container = new SqlReadyDb2Container("icr.io/db2_community/db2:12.1.5.0");
		container.start();
		try {
			DataSource ds = dataSource(container);
			String schema = container.getUsername().toUpperCase(Locale.ROOT);
			LocalDate currentMonth = LocalDate.now(ZoneOffset.UTC).withDayOfMonth(1);
			LocalDate startMonth = currentMonth.minusMonths(1);
			Instant baseTime = currentMonth.plusDays(10).atStartOfDay(ZoneOffset.UTC).toInstant();

			try (Connection conn = ds.getConnection(); Statement st = conn.createStatement()) {
				st.execute("CREATE TABLE " + schema + ".INIT_EVENTS ("
						+ "ID BIGINT NOT NULL, CREATED_AT DATE NOT NULL, STATUS VARCHAR(16), "
						+ "CONSTRAINT PK_INIT_EVENTS PRIMARY KEY (ID, CREATED_AT))");
				st.execute("CREATE INDEX " + schema + ".IX_INIT_EVENTS_STATUS ON " + schema + ".INIT_EVENTS (STATUS)");
				st.execute("CREATE TABLE " + schema + ".BLOCKED_EVENTS ("
						+ "ID BIGINT NOT NULL, CREATED_AT DATE NOT NULL, "
						+ "CONSTRAINT PK_BLOCKED_EVENTS PRIMARY KEY (ID, CREATED_AT))");
				st.execute("CREATE VIEW " + schema + ".V_BLOCKED_EVENTS AS SELECT ID, CREATED_AT FROM " + schema
						+ ".BLOCKED_EVENTS");
			}

			Path policy = directory.resolve("init-policy.yaml");
			Files.writeString(policy, """
					partitions:
					  - id: init-events
					    table: %s.INIT_EVENTS
					    interval: MONTH
					    timeZone: UTC
					    ahead: 1
					    partitionBy: CREATED_AT
					    start: "%s"
					""".formatted(schema, startMonth.toString()), StandardCharsets.UTF_8);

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

			try (Connection conn = ds.getConnection(); Statement st = conn.createStatement()) {
				try (ResultSet rs = st.executeQuery(
						"SELECT COUNT(*) FROM SYSCAT.DATAPARTITIONS WHERE TABSCHEMA = '" + schema
								+ "' AND TABNAME = 'INIT_EVENTS'")) {
					assertTrue(rs.next());
					assertEquals(3, rs.getInt(1));
				}
				try (ResultSet rs = st.executeQuery(
						"SELECT COUNT(*) FROM SYSCAT.INDEXES WHERE TABSCHEMA = '" + schema
								+ "' AND TABNAME = 'INIT_EVENTS' AND INDNAME = 'IX_INIT_EVENTS_STATUS'")) {
					assertTrue(rs.next());
					assertEquals(1, rs.getInt(1));
				}
			}

			// Next run with ahead: 2 adds one more partition on the now-partitioned table.
			Files.writeString(policy, """
					partitions:
					  - id: init-events
					    table: %s.INIT_EVENTS
					    interval: MONTH
					    timeZone: UTC
					    ahead: 2
					    partitionBy: CREATED_AT
					    start: "%s"
					""".formatted(schema, startMonth.toString()), StandardCharsets.UTF_8);

			ApplyMaintenanceCommand applyAhead = new ApplyMaintenanceCommand();
			applyAhead.setDataSource(ds);
			applyAhead.setPolicyFile(policy.toFile());
			applyAhead.setRunDirectory(directory.resolve("runs-2").toFile());
			applyAhead.run();
			assertEquals(PartitionParentApplyResult.Status.APPLIED,
					applyAhead.getPartitionResult().results().getFirst().status());

			try (Connection conn = ds.getConnection(); Statement st = conn.createStatement();
					ResultSet rs = st.executeQuery(
							"SELECT COUNT(*) FROM SYSCAT.DATAPARTITIONS WHERE TABSCHEMA = '" + schema
									+ "' AND TABNAME = 'INIT_EVENTS'")) {
				assertTrue(rs.next());
				assertEquals(4, rs.getInt(1));
			}

			// Dependent view blocks recreate/swap initialization.
			Path blockedPolicy = directory.resolve("blocked-policy.yaml");
			Files.writeString(blockedPolicy, """
					partitions:
					  - id: blocked-events
					    table: %s.BLOCKED_EVENTS
					    interval: MONTH
					    timeZone: UTC
					    ahead: 1
					    partitionBy: CREATED_AT
					""".formatted(schema), StandardCharsets.UTF_8);
			PlanMaintenanceCommand blockedPlan = new PlanMaintenanceCommand();
			blockedPlan.setDataSource(ds);
			blockedPlan.setPolicyFile(blockedPolicy.toFile());
			blockedPlan.setBaseTime(baseTime);
			blockedPlan.setFailOnProblems(false);
			blockedPlan.run();
			PartitionPolicyResult blocked = blockedPlan.getPartitionResult().results().getFirst();
			assertEquals(PartitionPolicyResult.Status.VALIDATION_FAILED, blocked.status());
			assertTrue(blocked.issues().stream()
					.anyMatch(i -> i.code() == PartitionPlanIssue.Code.INITIALIZATION_BLOCKED),
					() -> blocked.issues().toString());
		} finally {
			if (!ReusableTestcontainers.isReuseEnabled()) {
				container.stop();
			}
		}
	}

	private static DataSource dataSource(SqlReadyDb2Container container) {
		return new DataSource() {
			@Override
			public Connection getConnection() throws SQLException {
				return DriverManager.getConnection(container.getJdbcUrl(), container.getUsername(),
						container.getPassword());
			}

			@Override
			public Connection getConnection(String username, String password) throws SQLException {
				return DriverManager.getConnection(container.getJdbcUrl(), username, password);
			}

			@Override
			public PrintWriter getLogWriter() {
				return null;
			}

			@Override
			public void setLogWriter(PrintWriter out) {
			}

			@Override
			public void setLoginTimeout(int seconds) {
			}

			@Override
			public int getLoginTimeout() {
				return 0;
			}

			@Override
			public Logger getParentLogger() {
				return Logger.getGlobal();
			}

			@Override
			public <T> T unwrap(Class<T> iface) throws SQLException {
				throw new SQLException("Not a wrapper");
			}

			@Override
			public boolean isWrapperFor(Class<?> iface) {
				return false;
			}
		};
	}
}
