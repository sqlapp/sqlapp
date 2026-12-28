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
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.mssqlserver.MSSQLServerContainer;

import com.microsoft.sqlserver.jdbc.SQLServerDataSource;
import dev.sqlapp.data.db.command.maintenance.ApplyMaintenanceCommand;
import dev.sqlapp.data.db.command.maintenance.PlanMaintenanceCommand;
import dev.sqlapp.data.db.maintenance.MaintenanceOperation;
import dev.sqlapp.data.db.maintenance.purge.CountMode;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePlanIssue;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePolicyResult;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeTableResult;

/**
 * Row purge through the plan and apply commands on SQL Server 2017 and 2022:
 * {@code DELETE TOP (?)} batches on a regular and a partitioned table, the
 * approved plan, the cast of a {@code datetime} cutoff, the refusal of
 * {@code skipLocked}, the run lock shared with partition and index maintenance,
 * and the refusal of a referenced table and of a system-versioned temporal
 * table. See {@code docs/gradle-plugin/row-purge.md}.
 */
class SqlServerRowPurgeDockerTest {

	@TempDir
	Path directory;

	private SQLServerDataSource ds;

	private int tables;

	@ParameterizedTest
	@ValueSource(strings = { "mcr.microsoft.com/mssql/server:2017-latest",
			"mcr.microsoft.com/mssql/server:2022-latest" })
	void purgesExpiredRows(String image) throws Exception {
		try (MSSQLServerContainer container = new MSSQLServerContainer(image).acceptLicense()) {
			container.start();
			String dbName = "ROW_PURGE_" + UUID.randomUUID().toString().replace("-", "").substring(0, 8);
			try (Connection master = container.createConnection(""); Statement st = master.createStatement()) {
				st.execute("CREATE DATABASE [" + dbName + "]");
			}
			ds = new SQLServerDataSource();
			ds.setURL(container.getJdbcUrl() + ";databaseName=" + dbName);
			ds.setUser(container.getUsername());
			ds.setPassword(container.getPassword());

			deletesTheApprovedRowsOfARegularTableInBatches();
			castsTheCutoffOfADatetimeColumn();
			deletesFromAPartitionedTable();
			refusesSkipLocked();
			defersATableLockedByAnotherRun();
			refusesAReferencedTableAndATemporalTable();
		}
	}

	private void deletesTheApprovedRowsOfARegularTableInBatches() throws Exception {
		String table = regular("datetime2");
		File policies = policies(table, "    maxRowsPerRun: 10\n");
		File output = directory.resolve(table + "-plan.json").toFile();
		RowPurgePolicyResult planned = plan(policies, output).getRowPurgeResults().getFirst();
		assertEquals(RowPurgePolicyResult.Status.CHANGES, planned.status(), planned.issues().toString());
		assertEquals(25L, planned.estimate().estimatedRows());
		assertTrue(planned.sqlTemplate().startsWith("DELETE TOP (?) FROM [dbo].[" + table + "]"),
				planned.sqlTemplate());
		RowPurgeTableResult result = apply(policies, output).getRowPurgeResult().results().getFirst();
		assertEquals(RowPurgeTableResult.Status.APPLIED, result.status(), result.message());
		assertEquals(10, result.deletedRows());
		assertEquals(3, result.completedBatches());
		assertEquals(RowPurgeTableResult.StopReason.MAX_ROWS_REACHED, result.stopReason());
		assertEquals(20, count(table));
	}

	private void castsTheCutoffOfADatetimeColumn() throws Exception {
		String table = regular("datetime");
		File policies = policies(table, "");
		RowPurgePolicyResult planned = plan(policies, null).getRowPurgeResults().getFirst();
		assertTrue(planned.sqlTemplate().contains("[created_at] < CAST(? AS datetime)"), planned.sqlTemplate());
		RowPurgeTableResult result = apply(policies, null).getRowPurgeResult().results().getFirst();
		assertEquals(RowPurgeTableResult.Status.APPLIED, result.status(), result.message());
		assertEquals(25, result.deletedRows());
		assertEquals(5, count(table));
	}

	private void deletesFromAPartitionedTable() throws Exception {
		String table = next();
		execute("CREATE PARTITION FUNCTION " + table + "_pf (datetime2) AS RANGE RIGHT FOR VALUES ('2021-01-01')",
				"CREATE PARTITION SCHEME " + table + "_ps AS PARTITION " + table + "_pf ALL TO ([PRIMARY])",
				"CREATE TABLE dbo." + table + " (id bigint NOT NULL, created_at datetime2 NOT NULL, "
						+ "status varchar(10) NOT NULL, CONSTRAINT " + table + "_pk PRIMARY KEY (id, created_at)) "
						+ "ON " + table + "_ps (created_at)",
				"CREATE INDEX " + table + "_created ON dbo." + table + " (created_at) ON " + table
						+ "_ps (created_at)");
		fill(table);
		RowPurgeTableResult result = apply(
				policies(table, "    filters:\n      - column: status\n        equals: CLOSED\n"), null)
				.getRowPurgeResult().results().getFirst();
		assertEquals(RowPurgeTableResult.Status.APPLIED, result.status(), result.message());
		assertEquals(20, result.deletedRows());
		assertEquals(10, count(table));
	}

	/**
	 * READPAST skips only the locks of the index that the statement reads, so a row
	 * locked by an update of another column is not skipped: skipLocked is refused
	 * instead.
	 */
	private void refusesSkipLocked() throws Exception {
		String table = regular("datetime2");
		RowPurgePolicyResult result = plan(policies(table, "    skipLocked: true\n"), null).getRowPurgeResults()
				.getFirst();
		assertEquals(RowPurgePolicyResult.Status.UNSUPPORTED, result.status(), result.issues().toString());
		assertTrue(result.issues().stream().anyMatch(i -> i.code() == RowPurgePlanIssue.Code.UNSUPPORTED_OPTION),
				result.issues().toString());
		assertEquals(30, count(table));
	}

	private void defersATableLockedByAnotherRun() throws Exception {
		String table = regular("datetime2");
		try (Connection other = ds.getConnection()) {
			assertTrue(appLock(other, "dbo." + table));
			RowPurgeTableResult result = apply(policies(table, ""), null).getRowPurgeResult().results().getFirst();
			assertEquals(RowPurgeTableResult.Status.DEFERRED_CONCURRENT, result.status(), result.message());
		}
		assertEquals(30, count(table));
	}

	private void refusesAReferencedTableAndATemporalTable() throws Exception {
		String parent = regular("datetime2");
		execute("CREATE TABLE dbo." + parent + "_child (id bigint PRIMARY KEY, parent_id bigint REFERENCES dbo."
				+ parent + " (id))");
		RowPurgePolicyResult result = plan(policies(parent, ""), null).getRowPurgeResults().getFirst();
		assertEquals(RowPurgePolicyResult.Status.VALIDATION_FAILED, result.status());
		assertTrue(result.issues().stream().anyMatch(i -> i.code() == RowPurgePlanIssue.Code.REFERENCED_BY_FOREIGN_KEY),
				result.issues().toString());
		assertEquals(30, count(parent));

		String temporal = next();
		execute("CREATE TABLE dbo." + temporal + " (id bigint NOT NULL PRIMARY KEY, created_at datetime2 NOT NULL, "
				+ "status varchar(10) NOT NULL, " + "valid_from datetime2 GENERATED ALWAYS AS ROW START NOT NULL, "
				+ "valid_to datetime2 GENERATED ALWAYS AS ROW END NOT NULL, PERIOD FOR SYSTEM_TIME (valid_from, valid_to)) "
				+ "WITH (SYSTEM_VERSIONING = ON (HISTORY_TABLE = dbo." + temporal + "_history))",
				"CREATE INDEX " + temporal + "_created ON dbo." + temporal + " (created_at)");
		fill(temporal);
		result = plan(policies(temporal, ""), null).getRowPurgeResults().getFirst();
		assertEquals(RowPurgePolicyResult.Status.UNSUPPORTED, result.status(), result.issues().toString());
		assertEquals(30, count(temporal));
	}

	private String next() {
		return "purge_" + ++tables;
	}

	/**
	 * A table with an index on the expiry column, 25 expired rows, 20 of them
	 * closed, and 5 current rows.
	 */
	private String regular(String expiryType) throws SQLException {
		String table = next();
		execute("CREATE TABLE dbo." + table + " (id bigint NOT NULL PRIMARY KEY, created_at " + expiryType
				+ " NOT NULL, status varchar(10) NOT NULL)",
				"CREATE INDEX " + table + "_created ON dbo." + table + " (created_at)");
		fill(table);
		return table;
	}

	private void fill(String table) throws SQLException {
		execute("SET NOCOUNT ON; DECLARE @i int = 1; WHILE @i <= 30 BEGIN INSERT INTO dbo." + table
				+ " (id, created_at, status) VALUES (@i, CASE WHEN @i <= 25 THEN '2020-01-01' ELSE SYSDATETIME() END, "
				+ "CASE WHEN @i <= 20 OR @i > 25 THEN 'CLOSED' ELSE 'OPEN' END); SET @i += 1; END");
	}

	private void execute(String... sql) throws SQLException {
		try (Connection connection = ds.getConnection(); Statement statement = connection.createStatement()) {
			for (String s : sql) {
				statement.execute(s);
			}
		}
	}

	private long count(String table) throws SQLException {
		try (Connection connection = ds.getConnection();
				Statement statement = connection.createStatement();
				ResultSet rs = statement.executeQuery("SELECT COUNT_BIG(*) FROM dbo." + table)) {
			rs.next();
			return rs.getLong(1);
		}
	}

	private File policies(String table, String extra) throws Exception {
		Path file = directory.resolve(table + ".yaml");
		Files.writeString(file, """
				rowPurge:
				  - id: jobs
				    table: dbo.%s
				    column: created_at
				    timeZone: Asia/Tokyo
				    retention: { days: 90 }
				    action: DELETE
				    batchSize: 4
				""".formatted(table) + extra, StandardCharsets.UTF_8);
		return file.toFile();
	}

	private PlanMaintenanceCommand plan(File policies, File output) {
		PlanMaintenanceCommand command = new PlanMaintenanceCommand();
		command.setDataSource(ds);
		command.setCloseDataSource(false);
		command.setPolicyFile(policies);
		command.setOutputFile(output);
		command.setCountMode(CountMode.EXACT);
		command.setFailOnProblems(false);
		command.run();
		return command;
	}

	private ApplyMaintenanceCommand apply(File policies, File approved) {
		ApplyMaintenanceCommand command = new ApplyMaintenanceCommand();
		command.setDataSource(ds);
		command.setCloseDataSource(false);
		command.setPolicyFile(policies);
		command.setApprovedPlanFile(approved);
		command.setRunDirectory(directory.resolve("runs-" + UUID.randomUUID()).toFile());
		command.setAllowedOperations(Set.of(MaintenanceOperation.ROW_DELETE));
		command.run();
		return command;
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
