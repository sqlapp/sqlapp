/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.sqlserver;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.CallableStatement;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.mssqlserver.MSSQLServerContainer;

import com.microsoft.sqlserver.jdbc.SQLServerDataSource;
import dev.sqlapp.data.db.command.exceptions.CommandException;
import dev.sqlapp.data.db.command.maintenance.ApplyMaintenanceCommand;
import dev.sqlapp.data.db.command.maintenance.PlanMaintenanceCommand;
import dev.sqlapp.data.db.maintenance.statistics.StatisticsItemResult;
import dev.sqlapp.data.db.maintenance.statistics.StatisticsItemResult.Status;
import dev.sqlapp.data.db.maintenance.statistics.StatisticsPlanItem;
import dev.sqlapp.data.db.maintenance.statistics.StatisticsPlanItem.Action;
import dev.sqlapp.data.db.maintenance.statistics.StatisticsPolicyResult;

/**
 * Statistics maintenance through the plan and apply commands on disposable SQL
 * Server containers: stale, fresh and never updated statistics, exclusions,
 * {@code NORECOMPUTE}, the approved plan, the shared run lock, a missing
 * permission, and statistics after index rebuilds of the same run. See
 * {@code docs/gradle-plugin/statistics-maintenance.md}.
 */
class SqlServerStatisticsMaintenanceDockerTest {

	private static final String PASSWORD = "Sm4ll_Rights!9";

	@TempDir
	Path directory;

	private int runs;

	@ParameterizedTest
	@ValueSource(strings = { "2017-latest", "2022-latest", "2025-latest" })
	void updatesOnlyStaleStatistics(String version) throws Exception {
		try (MSSQLServerContainer container = new MSSQLServerContainer("mcr.microsoft.com/mssql/server:" + version)
				.acceptLicense()) {
			container.start();
			try (Connection master = container.createConnection(""); Statement st = master.createStatement()) {
				st.execute("CREATE DATABASE STATS_MAINT");
				st.execute("ALTER DATABASE STATS_MAINT SET AUTO_UPDATE_STATISTICS OFF");
				st.execute("CREATE LOGIN limited WITH PASSWORD = '" + PASSWORD + "'");
			}
			SQLServerDataSource ds = dataSource(container, container.getUsername(), container.getPassword());
			try (Connection conn = ds.getConnection(); Statement sql = conn.createStatement()) {
				staleAndExcluded(sql);
			}
			staleStatistics(container, ds);
			try (Connection conn = ds.getConnection(); Statement sql = conn.createStatement()) {
				sql.execute("DROP TABLE dbo.orders, dbo.cs, dbo.inc, dbo.empty_table");
			}
			afterIndexRebuilds(ds);
		}
	}

	private static void staleAndExcluded(Statement sql) throws SQLException {
		sql.execute("CREATE TABLE dbo.orders (id int NOT NULL CONSTRAINT pk_orders PRIMARY KEY, a int, b int)");
		sql.execute("CREATE INDEX [ix]]a] ON dbo.orders (a)");
		sql.execute("CREATE INDEX ix_disabled ON dbo.orders (a, b)");
		insert(sql, "dbo.orders (id, a, b)", 0, 5000);
		sql.execute("CREATE STATISTICS st_no_recompute ON dbo.orders (b) WITH FULLSCAN, NORECOMPUTE");
		sql.execute("UPDATE STATISTICS dbo.orders (pk_orders)");
		insert(sql, "dbo.orders (id, a, b)", 5000, 2000);
		sql.execute("CREATE STATISTICS st_fresh ON dbo.orders (b, a)");
		sql.execute("ALTER INDEX ix_disabled ON dbo.orders DISABLE");
		sql.execute("CREATE TABLE dbo.cs (id int, a int, b int)");
		insert(sql, "dbo.cs (id, a, b)", 0, 2000);
		sql.execute("CREATE CLUSTERED COLUMNSTORE INDEX cci ON dbo.cs");
		sql.execute("CREATE PARTITION FUNCTION pf (int) AS RANGE RIGHT FOR VALUES (3000)");
		sql.execute("CREATE PARTITION SCHEME ps AS PARTITION pf ALL TO ([PRIMARY])");
		sql.execute("CREATE TABLE dbo.inc (id int NOT NULL, a int, b int) ON ps (id)");
		insert(sql, "dbo.inc (id, a, b)", 0, 5000);
		sql.execute("CREATE STATISTICS st_inc ON dbo.inc (a) WITH FULLSCAN, INCREMENTAL = ON");
		sql.execute("CREATE TABLE dbo.empty_table (id int CONSTRAINT pk_empty PRIMARY KEY)");
		sql.execute("CREATE USER limited FOR LOGIN limited");
		sql.execute("GRANT VIEW DEFINITION TO limited");
	}

	private static void insert(Statement sql, String target, int from, int count) throws SQLException {
		sql.execute("INSERT INTO " + target + " SELECT TOP (" + count + ") " + from
				+ " + ROW_NUMBER() OVER (ORDER BY (SELECT 1)), 1, 2 FROM sys.all_columns x CROSS JOIN sys.all_columns y");
	}

	private void staleStatistics(MSSQLServerContainer container, SQLServerDataSource ds) throws Exception {
		Path policy = Files.writeString(directory.resolve("maintenance.yaml"),
				"statistics:\n  - id: all\n    sample: FULLSCAN\n");
		File planFile = directory.resolve("plan.json").toFile();
		StatisticsPolicyResult plan = plan(ds, policy, planFile);
		assertEquals(StatisticsPolicyResult.Status.CHANGES, plan.status(), plan.issues().toString());
		Map<String, Action> actions = plan.items().stream()
				.collect(Collectors.toMap(i -> i.measurement().key(), StatisticsPlanItem::action));
		assertEquals(Map.of("dbo.orders.pk_orders", Action.UPDATE, // 2000 of 5000 rows
				"dbo.orders.ix]a", Action.UPDATE, // never updated
				"dbo.orders.ix_disabled", Action.EXCLUDED, //
				"dbo.orders.st_no_recompute", Action.UPDATE, //
				"dbo.orders.st_fresh", Action.NONE, //
				"dbo.cs.cci", Action.EXCLUDED, //
				"dbo.inc.st_inc", Action.EXCLUDED, //
				"dbo.empty_table.pk_empty", Action.NONE), actions);

		// a user who sees the tables but may not read the statistics
		SQLServerDataSource limited = dataSource(container, "limited", PASSWORD);
		CommandException denied = assertThrows(CommandException.class, () -> plan(limited, policy, null));
		assertTrue(denied.getMessage().contains("all=VALIDATION_FAILED"), denied.getMessage());
		try (Connection conn = ds.getConnection(); Statement sql = conn.createStatement()) {
			sql.execute("GRANT SELECT TO limited");
		}
		assertEquals(StatisticsPolicyResult.Status.CHANGES, plan(limited, policy, null).status());
		CommandException noAlter = assertThrows(CommandException.class, () -> apply(limited, policy, null));
		assertTrue(noAlter.getMessage().contains("all=NOT_APPLIED"), noAlter.getMessage());

		// another run holds the lock of the table
		try (Connection other = ds.getConnection()) {
			assertTrue(appLock(other, "dbo.orders"));
			assertEquals(List.of(Status.DEFERRED_CONCURRENT), results(apply(ds, policy, null), "orders").stream()
					.map(StatisticsItemResult::status).toList());
		}

		// statistics that became stale after the approval are not updated
		try (Connection conn = ds.getConnection(); Statement sql = conn.createStatement()) {
			insert(sql, "dbo.orders (id, a, b)", 7000, 1500);
		}
		ApplyMaintenanceCommand applied = apply(ds, policy, planFile);
		Map<String, Status> statuses = statuses(applied);
		assertEquals(Status.APPLIED, statuses.get("dbo.orders.pk_orders"));
		assertEquals(Status.APPLIED, statuses.get("dbo.orders.ix]a"));
		assertEquals(Status.APPLIED, statuses.get("dbo.orders.st_no_recompute"));
		assertEquals(Status.NOT_APPROVED, statuses.get("dbo.orders.st_fresh"));
		assertEquals(Status.EXCLUDED, statuses.get("dbo.cs.cci"));
		assertTrue(Files.list(applied.getRunRecordDirectory())
				.anyMatch(f -> f.getFileName().toString().startsWith("statistics-")));
		assertEquals(0, number(ds, "SELECT modification_counter FROM "
				+ "sys.dm_db_stats_properties(OBJECT_ID('dbo.orders'), 1)"));
		assertEquals(8500, number(ds, "SELECT rows_sampled FROM "
				+ "sys.dm_db_stats_properties(OBJECT_ID('dbo.orders'), 1)"));
		assertEquals(1, number(ds, "SELECT CAST(no_recompute AS int) FROM sys.stats WHERE name = 'st_no_recompute'"));
		assertEquals(0, number(ds, "SELECT CAST(no_recompute AS int) FROM sys.stats WHERE name = 'pk_orders'"));

		assertEquals(Status.APPLIED, statuses(apply(ds, policy, null)).get("dbo.orders.st_fresh"));
		assertFalse(statuses(apply(ds, policy, null)).containsValue(Status.APPLIED), "a second apply changes nothing");
	}

	/**
	 * A rebuild of a whole index updates its statistics; a non-resumable rebuild of
	 * one partition does not, so the statistics step of the same run does.
	 */
	private void afterIndexRebuilds(SQLServerDataSource ds) throws Exception {
		try (Connection conn = ds.getConnection(); Statement sql = conn.createStatement()) {
			sql.execute("CREATE TABLE dbo.whole (id uniqueidentifier NOT NULL DEFAULT NEWID(), "
					+ "note char(200) NOT NULL DEFAULT 'x', CONSTRAINT pk_whole PRIMARY KEY CLUSTERED (id))");
			sql.execute("CREATE TABLE dbo.parted (p int NOT NULL, id uniqueidentifier NOT NULL DEFAULT NEWID(), "
					+ "note char(200) NOT NULL DEFAULT 'x', CONSTRAINT pk_parted PRIMARY KEY CLUSTERED (id, p) ON ps (p))");
			sql.execute("SET NOCOUNT ON; DECLARE @i int = 0; WHILE @i < 5000 BEGIN "
					+ "INSERT INTO dbo.whole DEFAULT VALUES; INSERT INTO dbo.parted (p) VALUES (@i); SET @i += 1; END");
		}
		Path policy = Files.writeString(directory.resolve("both.yaml"), """
				indexes:
				  - id: indexes
				    minPageCount: 10
				    rebuild:
				      resumable: OFF
				statistics:
				  - id: statistics
				""");
		ApplyMaintenanceCommand applied = apply(ds, policy, null);
		assertEquals(3, applied.getIndexResult().summary()
				.get(dev.sqlapp.data.db.maintenance.index.IndexItemResult.Status.APPLIED),
				applied.getIndexResult().results().toString());
		assertEquals(applied.getIndexResult().run().runId(), applied.getStatisticsResult().run().runId());
		Map<String, Status> statuses = statuses(applied);
		assertEquals(Status.NO_CHANGE, statuses.get("dbo.whole.pk_whole"));
		assertEquals(Status.APPLIED, statuses.get("dbo.parted.pk_parted"));
	}

	private static SQLServerDataSource dataSource(MSSQLServerContainer container, String user, String password) {
		SQLServerDataSource ds = new SQLServerDataSource();
		ds.setURL(container.getJdbcUrl() + ";databaseName=STATS_MAINT");
		ds.setUser(user);
		ds.setPassword(password);
		return ds;
	}

	private static StatisticsPolicyResult plan(SQLServerDataSource ds, Path policy, File output) {
		PlanMaintenanceCommand command = new PlanMaintenanceCommand();
		command.setDataSource(ds);
		command.setPolicyFile(policy.toFile());
		command.setOutputFile(output);
		command.run();
		return command.getStatisticsResults().getFirst();
	}

	private ApplyMaintenanceCommand apply(SQLServerDataSource ds, Path policy, File approved) {
		ApplyMaintenanceCommand command = new ApplyMaintenanceCommand();
		command.setDataSource(ds);
		command.setPolicyFile(policy.toFile());
		command.setApprovedPlanFile(approved);
		command.setRunDirectory(directory.resolve("runs-" + ++runs).toFile());
		command.run();
		return command;
	}

	private static List<StatisticsItemResult> results(ApplyMaintenanceCommand command, String table) {
		return command.getStatisticsResult().results().stream()
				.filter(r -> r.table() != null && r.table().tableName().equals(table)).toList();
	}

	private static Map<String, Status> statuses(ApplyMaintenanceCommand command) {
		return command.getStatisticsResult().results().stream()
				.collect(Collectors.toMap(r -> r.item().measurement().key(), StatisticsItemResult::status));
	}

	private static long number(SQLServerDataSource ds, String query) throws SQLException {
		try (Connection conn = ds.getConnection();
				Statement sql = conn.createStatement();
				ResultSet rs = sql.executeQuery(query)) {
			assertTrue(rs.next(), query);
			return rs.getLong(1);
		}
	}

	/** Takes the run lock of the table for the session, as another sqlapp run would. */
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
