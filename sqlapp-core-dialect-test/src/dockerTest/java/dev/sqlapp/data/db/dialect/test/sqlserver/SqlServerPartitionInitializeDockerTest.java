/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.sqlserver;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
import org.testcontainers.mssqlserver.MSSQLServerContainer;

import com.microsoft.sqlserver.jdbc.SQLServerDataSource;

import dev.sqlapp.data.db.command.maintenance.ApplyMaintenanceCommand;
import dev.sqlapp.data.db.command.maintenance.PlanMaintenanceCommand;
import dev.sqlapp.data.db.dialect.test.ReusableTestcontainers;
import dev.sqlapp.data.db.maintenance.partition.PartitionParentApplyResult.Status;
import dev.sqlapp.data.db.maintenance.partition.PartitionPolicyResult;

/**
 * Docker tests for SQL Server empty-table partition initialization and full
 * clustered + non-clustered index alignment.
 */
class SqlServerPartitionInitializeDockerTest {

	@TempDir
	Path directory;

	private static MSSQLServerContainer db;

	@BeforeAll
	static void startDb() {
		db = ReusableTestcontainers
				.configure(new MSSQLServerContainer("mcr.microsoft.com/mssql/server:2022-latest").acceptLicense());
		ReusableTestcontainers.start(db);
	}

	@AfterAll
	static void stopDb() {
		if (db != null) {
			ReusableTestcontainers.stop(db);
		}
	}

	private static SQLServerDataSource dataSource() {
		SQLServerDataSource ds = new SQLServerDataSource();
		ds.setURL(db.getJdbcUrl() + ";encrypt=false;trustServerCertificate=true");
		ds.setUser(db.getUsername());
		ds.setPassword(db.getPassword());
		return ds;
	}

	@Test
	void initializesEmptyTableAndAlignsNonClusteredIndexes() throws Exception {
		SQLServerDataSource ds = dataSource();
		LocalDate month = LocalDate.now(ZoneOffset.UTC).withDayOfMonth(1);
		try (Connection conn = ds.getConnection(); Statement st = conn.createStatement()) {
			st.execute("CREATE TABLE dbo.init_orders ("
					+ "id BIGINT NOT NULL,"
					+ "order_date DATE NOT NULL,"
					+ "status VARCHAR(20) NULL,"
					+ "CONSTRAINT pk_init_orders PRIMARY KEY CLUSTERED (id, order_date))");
			st.execute("CREATE NONCLUSTERED INDEX ix_init_orders_status ON dbo.init_orders (status)");
		}
		File policyFile = directory.resolve("sqlserver-init.yaml").toFile();
		Files.writeString(policyFile.toPath(), """
				partitions:
				  - id: init-orders
				    table: dbo.init_orders
				    partitionBy: order_date
				    start: %s
				    interval: MONTH
				    timeZone: UTC
				    ahead: 1
				""".formatted(month.minusMonths(1)), StandardCharsets.UTF_8);
		File planFile = directory.resolve("sqlserver-init-plan.json").toFile();
		File runsDir = directory.resolve("sqlserver-init-runs").toFile();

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

		// Both clustered PK and non-clustered index are aligned on ps_dbo_init_orders
		try (Connection conn = ds.getConnection();
				Statement st = conn.createStatement();
				ResultSet rs = st.executeQuery(
						"SELECT COUNT(*) FROM sys.indexes i JOIN sys.partition_schemes ps ON ps.data_space_id = i.data_space_id "
								+ "WHERE i.object_id = OBJECT_ID('dbo.init_orders') AND ps.name = 'ps_dbo_init_orders'")) {
			assertTrue(rs.next());
			assertEquals(2, rs.getInt(1));
		}
	}
}
