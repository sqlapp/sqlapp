/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.sqlserver;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.CallableStatement;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.mssqlserver.MSSQLServerContainer;

import com.microsoft.sqlserver.jdbc.SQLServerDataSource;
import dev.sqlapp.data.db.command.maintenance.ApplyMaintenanceCommand;
import dev.sqlapp.data.db.command.maintenance.PlanMaintenanceCommand;
import dev.sqlapp.data.db.maintenance.index.IndexItemResult;
import dev.sqlapp.data.db.maintenance.index.IndexPlanItem;
import dev.sqlapp.data.db.maintenance.index.IndexPolicyResult;

/**
 * Index maintenance through the plan and apply commands on SQL Server 2017 and
 * 2022 (Developer edition, so online rebuilds are available): measurement with
 * {@code sys.dm_db_index_physical_stats}, an online resumable rebuild of a
 * fragmented index, the approved plan, exclusions and the shared run lock. See
 * {@code docs/gradle-plugin/index-maintenance.md}.
 */
class SqlServerIndexMaintenanceDockerTest {

	@TempDir
	Path directory;

	@ParameterizedTest
	@ValueSource(strings = { "mcr.microsoft.com/mssql/server:2017-latest",
			"mcr.microsoft.com/mssql/server:2022-latest" })
	void rebuildsAFragmentedIndexOnlineAndResumably(String image) throws Exception {
		try (MSSQLServerContainer container = new MSSQLServerContainer(image).acceptLicense()) {
			container.start();
			String dbName = "IDX_MAINT_" + UUID.randomUUID().toString().replace("-", "").substring(0, 8);
			try (Connection master = container.createConnection(""); Statement st = master.createStatement()) {
				st.execute("CREATE DATABASE [" + dbName + "]");
			}
			SQLServerDataSource ds = new SQLServerDataSource();
			ds.setURL(container.getJdbcUrl() + ";databaseName=" + dbName);
			ds.setUser(container.getUsername());
			ds.setPassword(container.getPassword());
			try (Connection conn = ds.getConnection(); Statement sql = conn.createStatement()) {
				// random GUID keys split pages all over the index
				sql.execute("CREATE TABLE dbo.orders (id uniqueidentifier NOT NULL DEFAULT NEWID(), "
						+ "note char(200) NOT NULL DEFAULT 'x', CONSTRAINT pk_orders PRIMARY KEY CLUSTERED (id))");
				sql.execute("CREATE TABLE dbo.heap_log (id int NOT NULL, note char(200) NOT NULL)");
				sql.execute("SET NOCOUNT ON; DECLARE @i int = 0; WHILE @i < 20000 BEGIN "
						+ "INSERT INTO dbo.orders DEFAULT VALUES; INSERT INTO dbo.heap_log VALUES (@i, 'x'); "
						+ "SET @i += 1; END");
			}
			Path policy = directory.resolve(dbName + ".yaml");
			Files.writeString(policy, """
					indexes:
					  - id: all
					    minPageCount: 10
					""", StandardCharsets.UTF_8);
			double before = fragmentation(ds);
			assertTrue(before >= 30, "fragmentation " + before);

			File plan = directory.resolve(dbName + "-plan.json").toFile();
			PlanMaintenanceCommand planner = new PlanMaintenanceCommand();
			planner.setDataSource(ds);
			planner.setPolicyFile(policy.toFile());
			planner.setOutputFile(plan);
			planner.run();
			IndexPolicyResult planned = planner.getIndexResults().getFirst();
			assertEquals(IndexPolicyResult.Status.CHANGES, planned.status());
			IndexPlanItem pk = planned.items().stream().filter(i -> "pk_orders".equals(i.measurement().indexName()))
					.findFirst().orElseThrow();
			assertEquals(IndexPlanItem.Action.REBUILD, pk.action());
			assertTrue(pk.online());
			assertTrue(pk.resumable());
			assertTrue(
					planned.items().stream().anyMatch(
							i -> i.measurement().indexName() == null && i.action() == IndexPlanItem.Action.EXCLUDED),
					"the heap is excluded");

			// another run holds the lock of the table
			try (Connection other = ds.getConnection()) {
				assertTrue(appLock(other, "dbo.orders"));
				ApplyMaintenanceCommand locked = apply(ds, policy, plan, directory.resolve(dbName + "-runs-1"));
				assertEquals(List.of(IndexItemResult.Status.DEFERRED_CONCURRENT),
						locked.getIndexResult().results().stream()
								.filter(r -> r.table() != null && r.table().tableName().equals("orders"))
								.map(IndexItemResult::status).toList());
			}

			ApplyMaintenanceCommand applied = apply(ds, policy, plan, directory.resolve(dbName + "-runs-2"));
			IndexItemResult rebuilt = applied.getIndexResult().results().stream()
					.filter(r -> r.item() != null && "pk_orders".equals(r.item().measurement().indexName())).findFirst()
					.orElseThrow();
			assertEquals(IndexItemResult.Status.APPLIED, rebuilt.status(), rebuilt.message());
			assertTrue(
					rebuilt.executedSql().contains("ONLINE = ON") && rebuilt.executedSql().contains("RESUMABLE = ON")
							&& rebuilt.executedSql().matches(".*MAX_DURATION = (59|60) MINUTES.*"),
					rebuilt.executedSql());
			double after = fragmentation(ds);
			assertTrue(after < 10, "fragmentation after the rebuild " + after);
			assertTrue(Files.list(applied.getRunRecordDirectory())
					.anyMatch(f -> f.getFileName().toString().startsWith("indexes-")));
		}
	}

	private static ApplyMaintenanceCommand apply(SQLServerDataSource ds, Path policy, File plan, Path runs) {
		ApplyMaintenanceCommand command = new ApplyMaintenanceCommand();
		command.setDataSource(ds);
		command.setPolicyFile(policy.toFile());
		command.setApprovedPlanFile(plan);
		command.setRunDirectory(runs.toFile());
		command.setMaxDuration(java.time.Duration.ofHours(1));
		command.run();
		return command;
	}

	private static double fragmentation(SQLServerDataSource ds) throws SQLException {
		try (Connection conn = ds.getConnection();
				Statement sql = conn.createStatement();
				ResultSet rs = sql.executeQuery("SELECT avg_fragmentation_in_percent FROM "
						+ "sys.dm_db_index_physical_stats(DB_ID(), OBJECT_ID('dbo.orders'), 1, NULL, 'LIMITED') "
						+ "WHERE index_level = 0 AND alloc_unit_type_desc = 'IN_ROW_DATA'")) {
			rs.next();
			return rs.getDouble(1);
		}
	}

	/**
	 * Takes the run lock of the table for the session, as another sqlapp run would.
	 */
	private static boolean appLock(Connection connection, String table) throws SQLException {
		long id;
		try (Statement st = connection.createStatement();
				ResultSet rs = st.executeQuery("SELECT OBJECT_ID('" + table + "')")) {
			rs.next();
			id = rs.getLong(1);
		}
		try (CallableStatement cs = connection.prepareCall(
				"{? = call sp_getapplock(@Resource = ?, @LockMode = 'Exclusive', @LockOwner = 'Session', @LockTimeout = 0)}")) {
			cs.registerOutParameter(1, Types.INTEGER);
			cs.setString(2, "sqlapp:partition:" + id);
			cs.execute();
			return cs.getInt(1) >= 0;
		}
	}
}
