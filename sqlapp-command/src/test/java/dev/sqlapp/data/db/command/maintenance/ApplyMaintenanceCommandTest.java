package dev.sqlapp.data.db.command.maintenance;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.util.EnumSet;
import java.util.Set;

import javax.sql.DataSource;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import dev.sqlapp.data.db.command.test.AbstractDbCommandTest;
import dev.sqlapp.data.db.maintenance.MaintenanceKind;
import dev.sqlapp.data.db.maintenance.MaintenanceOperation;
import dev.sqlapp.data.db.maintenance.partition.PartitionExpiry;
import dev.sqlapp.data.db.maintenance.partition.PartitionParentApplyResult.Status;
import dev.sqlapp.data.db.command.exceptions.CommandException;
import com.zaxxer.hikari.HikariDataSource;

/**
 * Runs the command on HSQLDB, which cannot apply partition maintenance: the run
 * is recorded, nothing is applied, and the command fails.
 */
class ApplyMaintenanceCommandTest extends AbstractDbCommandTest {

	@TempDir
	Path directory;

	private File policies() throws Exception {
		Path file = directory.resolve("config/policies.yaml");
		Files.createDirectories(file.getParent());
		Files.writeString(file, """
				partitions:
				  - id: events
				    table: PUBLIC.PART_APPLY_EVENTS
				    interval: MONTH
				    timeZone: Asia/Tokyo
				""", StandardCharsets.UTF_8);
		return file.toFile();
	}

	@Test
	void recordsTheRunNextToThePolicyFileAndFailsWhenNothingCanBeApplied() throws Exception {
		HikariDataSource ds = newInternalDataSource();
		try {
			this.dropTables(ds, "PART_APPLY_EVENTS");
			this.executeSql(ds, "CREATE TABLE PART_APPLY_EVENTS (ID INT PRIMARY KEY, CREATED DATE)");
			ApplyMaintenanceCommand command = new ApplyMaintenanceCommand();
			command.setDataSource(newDataSource());
			command.setPolicyFile(policies());
			command.setLockTimeout(Duration.ofSeconds(5));
			CommandException e = assertThrows(CommandException.class, command::run);
			assertTrue(e.getMessage().contains("not fully applied"), e.getMessage());
			assertEquals(Status.NOT_APPLIED, command.getPartitionResult().results().getFirst().status());
			Path run = command.getRunRecordDirectory();
			assertTrue(run.startsWith(directory.resolve("config/maintenance/runs")), run.toString());
			String json = Files.readString(run.resolve("run.json"), StandardCharsets.UTF_8);
			assertTrue(json.contains("\"FINISHED\""), json);
			assertFalse(json.contains("jdbc:"), json);
		} finally {
			this.dropTables(ds, "PART_APPLY_EVENTS");
			ds.close();
		}
	}

	/**
	 * A failure to close the connection is a warning; it does not hide the result.
	 */
	@Test
	void keepsTheResultWhenTheConnectionCannotBeClosed() throws Exception {
		HikariDataSource ds = newInternalDataSource();
		try {
			this.dropTables(ds, "PART_APPLY_EVENTS");
			this.executeSql(ds, "CREATE TABLE PART_APPLY_EVENTS (ID INT PRIMARY KEY, CREATED DATE)");
			DataSource real = newDataSource();
			DataSource failingClose = (DataSource) Proxy.newProxyInstance(getClass().getClassLoader(),
					new Class<?>[] { DataSource.class }, (proxy, method, args) -> {
						Object value = invoke(method, real, args);
						if (method.getName().equals("getConnection")) {
							Connection connection = (Connection) value;
							return Proxy.newProxyInstance(getClass().getClassLoader(),
									new Class<?>[] { Connection.class }, (p, m, a) -> {
										if (m.getName().equals("close")) {
											connection.close();
											throw new SQLException("Connection is closed", "08003");
										}
										return invoke(m, connection, a);
									});
						}
						return value;
					});
			ApplyMaintenanceCommand command = new ApplyMaintenanceCommand();
			command.setDataSource(failingClose);
			command.setPolicyFile(policies());
			CommandException e = assertThrows(CommandException.class, command::run);
			assertTrue(e.getMessage().contains("not fully applied"), e.getMessage());
			assertEquals(Status.NOT_APPLIED, command.getPartitionResult().results().getFirst().status());
		} finally {
			this.dropTables(ds, "PART_APPLY_EVENTS");
			ds.close();
		}
	}

	private static Object invoke(Method method, Object target, Object[] args) throws Throwable {
		try {
			return method.invoke(target, args);
		} catch (InvocationTargetException e) {
			throw e.getCause();
		}
	}

	@Test
	void appliesNothingWhenTheRunCannotBeRecorded() throws Exception {
		Path blocked = directory.resolve("blocked");
		Files.writeString(blocked, "not a directory");
		ApplyMaintenanceCommand command = new ApplyMaintenanceCommand();
		command.setDataSource(newDataSource());
		command.setPolicyFile(policies());
		command.setRunDirectory(blocked.toFile());
		RuntimeException e = assertThrows(RuntimeException.class, command::run);
		assertTrue(String.valueOf(e.getMessage()).contains("cannot be recorded")
				|| String.valueOf(e.getCause()).contains("cannot be recorded"), String.valueOf(e));
	}

	@Test
	void usesTheRunDirectorySet() throws Exception {
		ApplyMaintenanceCommand command = new ApplyMaintenanceCommand();
		command.setPolicyFile(policies());
		assertEquals(new File(directory.resolve("config").toFile(), "maintenance/runs"),
				command.runDirectory());
		command.setRunDirectory(directory.resolve("records").toFile());
		assertEquals(directory.resolve("records").toFile(), command.runDirectory());
	}

	@Test
	void usesTheBaseDirectoryForTheDefault() throws Exception {
		ApplyMaintenanceCommand command = new ApplyMaintenanceCommand();
		command.setPolicyFile(policies());
		command.setBaseDirectory(directory.resolve("project").toFile());
		assertEquals(new File(directory.resolve("project").toFile(), "maintenance/runs"), command.runDirectory());
	}

	/**
	 * Records of the separate partition tasks may be needed to finish pending
	 * detaches; starting with an empty directory would leave them unhandled.
	 */
	@Test
	void stopsWhenTheRecordsOfTheEarlierDefaultDirectoryExist() throws Exception {
		File policies = policies();
		Path legacy = directory.resolve("config/partition-maintenance/runs");
		Files.createDirectories(legacy);
		ApplyMaintenanceCommand command = new ApplyMaintenanceCommand();
		command.setDataSource(newDataSource());
		command.setPolicyFile(policies);
		CommandException e = assertThrows(CommandException.class, command::run);
		assertTrue(e.getMessage().contains(legacy.toString()), e.getMessage());
		assertTrue(e.getMessage().contains(directory.resolve("config/maintenance/runs").toString()), e.getMessage());
		command.setRunDirectory(legacy.toFile());
		assertEquals(legacy.toFile(), command.runDirectory());
	}

	@Test
	void appliesNoKindThatTheApprovedPlanHasNoSectionFor() throws Exception {
		Path plan = directory.resolve("plan.json");
		Path summary = directory.resolve("out/summary.json");
		Files.writeString(plan, "{\"formatVersion\": 1, \"kinds\": {}}", StandardCharsets.UTF_8);
		ApplyMaintenanceCommand command = new ApplyMaintenanceCommand();
		command.setDataSource(newDataSource());
		command.setPolicyFile(policies());
		command.setApprovedPlanFile(plan.toFile());
		command.setOutputFile(summary.toFile());
		command.run();
		assertNull(command.getPartitionResult());
		assertEquals(Set.of(MaintenanceKind.PARTITIONS), command.getNotApproved());
		assertTrue(Files.isRegularFile(summary));
		String json = Files.readString(summary, StandardCharsets.UTF_8);
		assertTrue(json.contains("\"successful\" : true"), json);
		assertTrue(json.contains("\"attentionRequired\" : true"), json);
		assertTrue(json.contains("\"attentionReasons\""), json);
		assertTrue(json.contains("\"notApproved\""), json);
		assertTrue(json.contains("\"partitions\""), json);
	}

	@Test
	void rejectsConcurrentApplyWithHostRunLock() throws Exception {
		Path runs = directory.resolve("locked-runs");
		try (MaintenanceRunLock ignored = MaintenanceRunLock.tryAcquire(runs)) {
			ApplyMaintenanceCommand command = new ApplyMaintenanceCommand();
			command.setDataSource(newDataSource());
			command.setPolicyFile(policies());
			command.setRunDirectory(runs.toFile());
			CommandException e = assertThrows(CommandException.class, command::run);
			assertTrue(e.getMessage().contains("already running"), e.getMessage());
		}
	}

	@Test
	void runsHousekeepingAndReportsAttentionWhenDeletionNotAllowed() throws Exception {
		Path policyFile = directory.resolve("housekeeping.yaml");
		Files.writeString(policyFile, """
				housekeeping:
				  runRecords:
				    keep: { days: 30 }
				    keepLatest: 0
				""", StandardCharsets.UTF_8);
		Path runs = directory.resolve("runs");
		Path oldRun = Files.createDirectories(runs.resolve("20250101T000000Z-old"));
		Files.writeString(oldRun.resolve("run.json"), """
				{
				  "runId": "old",
				  "startedAt": "2025-01-01T00:00:00Z",
				  "baseTime": "2025-01-01T00:00:00Z",
				  "database": {"systemIdentifier": "s", "databaseId": "1", "databaseName": "db"},
				  "status": "FINISHED"
				}
				""", StandardCharsets.UTF_8);

		// Without RUN_RECORD_DELETE: NOT_ALLOWED and attentionRequired=true
		Path summaryBlocked = directory.resolve("out/hk-blocked.json");
		ApplyMaintenanceCommand blocked = new ApplyMaintenanceCommand();
		blocked.setPolicyFile(policyFile.toFile());
		blocked.setRunDirectory(runs.toFile());
		blocked.setOutputFile(summaryBlocked.toFile());
		blocked.run();
		assertEquals(dev.sqlapp.data.db.maintenance.housekeeping.HousekeepingApplyResult.Status.NOT_ALLOWED,
				blocked.getHousekeepingResult().status());
		assertTrue(Files.isDirectory(oldRun));
		String blockedJson = Files.readString(summaryBlocked, StandardCharsets.UTF_8);
		assertTrue(blockedJson.contains("\"attentionRequired\" : true"), blockedJson);
		assertTrue(blockedJson.contains("housekeeping=NOT_ALLOWED"), blockedJson);

		// With RUN_RECORD_DELETE: deletes oldRun and attentionRequired=false
		Path summaryApplied = directory.resolve("out/hk-applied.json");
		ApplyMaintenanceCommand applied = new ApplyMaintenanceCommand();
		applied.setPolicyFile(policyFile.toFile());
		applied.setRunDirectory(runs.toFile());
		applied.setOutputFile(summaryApplied.toFile());
		applied.setAllowedOperations(Set.of(MaintenanceOperation.RUN_RECORD_DELETE));
		applied.run();
		assertEquals(dev.sqlapp.data.db.maintenance.housekeeping.HousekeepingApplyResult.Status.APPLIED,
				applied.getHousekeepingResult().status());
		assertFalse(Files.exists(oldRun));
		String appliedJson = Files.readString(summaryApplied, StandardCharsets.UTF_8);
		assertTrue(appliedJson.contains("\"attentionRequired\" : false"), appliedJson);
		assertTrue(appliedJson.contains("\"successful\" : true"), appliedJson);
	}

	@Test
	void writesRunLogAndSummaryOutputFileOnRun() throws Exception {
		HikariDataSource ds = newInternalDataSource();
		try {
			this.dropTables(ds, "PART_APPLY_EVENTS");
			this.executeSql(ds, "CREATE TABLE PART_APPLY_EVENTS (ID INT PRIMARY KEY, CREATED DATE)");
			Path summary = directory.resolve("reports/latest-apply.json");
			ApplyMaintenanceCommand command = new ApplyMaintenanceCommand();
			command.setDataSource(newDataSource());
			command.setPolicyFile(policies());
			command.setOutputFile(summary.toFile());
			assertThrows(CommandException.class, command::run);

			Path runLog = command.getRunLogFile();
			assertTrue(runLog != null && Files.isRegularFile(runLog), "run.log should be written");
			assertEquals(command.getRunRecordDirectory().resolve("run.log"), runLog);
			String logText = Files.readString(runLog, StandardCharsets.UTF_8);
			assertTrue(logText.contains("[INFO] [partitions]"), logText);
			assertTrue(logText.contains("[ERROR] Partition maintenance was not fully applied"), logText);

			assertTrue(Files.isRegularFile(summary), "summary outputFile should be written");
			String json = Files.readString(summary, StandardCharsets.UTF_8);
			assertTrue(json.contains("\"formatVersion\" : 1"), json);
			assertTrue(json.contains("\"status\" : \"FINISHED\""), json);
			assertTrue(json.contains("\"successful\" : false"), json);
			assertTrue(json.contains("\"runDirectory\""), json);
			assertTrue(json.contains("\"logFile\""), json);
			assertTrue(json.contains("\"failures\""), json);
			assertFalse(json.contains("jdbc:"), json);
		} finally {
			this.dropTables(ds, "PART_APPLY_EVENTS");
			ds.close();
		}
	}

	@Test
	void rejectsAPlanOfTheSeparatePartitionTasks() throws Exception {
		Path plan = directory.resolve("plan.json");
		Files.writeString(plan, "{\"formatVersion\": 1, \"policies\": []}", StandardCharsets.UTF_8);
		ApplyMaintenanceCommand command = new ApplyMaintenanceCommand();
		command.setDataSource(newDataSource());
		command.setPolicyFile(policies());
		command.setApprovedPlanFile(plan.toFile());
		CommandException e = assertThrows(CommandException.class, command::run);
		assertTrue(e.getMessage().contains("Not a maintenance plan"), e.getMessage());
	}

	@Test
	void rejectsOnlyForAKindWithoutSection() throws Exception {
		ApplyMaintenanceCommand command = new ApplyMaintenanceCommand();
		command.setDataSource(newDataSource());
		command.setPolicyFile(policies());
		command.setOnly(Set.of(MaintenanceKind.INDEXES));
		CommandException e = assertThrows(CommandException.class, command::run);
		assertTrue(e.getMessage().contains("no indexes section"), e.getMessage());
	}

	@Test
	void mapsEveryPartitionOperationToItsExpiryAction() {
		assertEquals(EnumSet.allOf(PartitionExpiry.Action.class),
				ApplyMaintenanceCommand.expiryActions(EnumSet.allOf(MaintenanceOperation.class)));
		assertEquals(Set.of(PartitionExpiry.Action.DROP_PARTITION, PartitionExpiry.Action.MOVE),
				ApplyMaintenanceCommand.expiryActions(
						Set.of(MaintenanceOperation.PARTITION_DROP, MaintenanceOperation.PARTITION_MOVE)));
		assertEquals(Set.of(PartitionExpiry.Action.ARCHIVE, PartitionExpiry.Action.DROP),
				ApplyMaintenanceCommand.expiryActions(Set.of(MaintenanceOperation.DETACHED_TABLE_ARCHIVE,
						MaintenanceOperation.DETACHED_TABLE_DROP)));
		assertTrue(ApplyMaintenanceCommand
				.expiryActions(Set.of(MaintenanceOperation.PARTITION_DEFAULT_ROW_MOVE)).isEmpty());
	}

	@Test
	void skipsApplyWhenRootOrAllPoliciesAreDisabledWithoutConnecting() throws Exception {
		Path rootFile = directory.resolve("config/root-disabled.yaml");
		Files.createDirectories(rootFile.getParent());
		Files.writeString(rootFile, """
				enabled: false
				partitions:
				  - id: events
				    table: PUBLIC.PART_APPLY_EVENTS
				    interval: MONTH
				    timeZone: Asia/Tokyo
				""", StandardCharsets.UTF_8);
		Path rootSummary = directory.resolve("out/root-summary.json");
		ApplyMaintenanceCommand rootCommand = new ApplyMaintenanceCommand();
		rootCommand.setPolicyFile(rootFile.toFile());
		rootCommand.setOutputFile(rootSummary.toFile());
		rootCommand.run();
		assertNull(rootCommand.getPartitionResult());
		String rootJson = Files.readString(rootSummary, StandardCharsets.UTF_8);
		assertTrue(rootJson.contains("\"successful\" : true"), rootJson);
		assertTrue(rootJson.contains("\"disabled\" : true"), rootJson);
		assertTrue(rootJson.contains("\"disabledPolicies\""), rootJson);
		assertTrue(rootJson.contains("\"events\""), rootJson);
		assertTrue(rootJson.contains("\"attentionRequired\" : false"), rootJson);

		Path policyDisabledFile = directory.resolve("config/policy-disabled.yaml");
		Files.writeString(policyDisabledFile, """
				partitions:
				  - id: events
				    enabled: false
				    table: PUBLIC.PART_APPLY_EVENTS
				    interval: MONTH
				    timeZone: Asia/Tokyo
				housekeeping:
				  enabled: false
				  runRecords:
				    keep: { days: 30 }
				""", StandardCharsets.UTF_8);
		Path policySummary = directory.resolve("out/policy-summary.json");
		ApplyMaintenanceCommand policyCommand = new ApplyMaintenanceCommand();
		policyCommand.setPolicyFile(policyDisabledFile.toFile());
		policyCommand.setOutputFile(policySummary.toFile());
		policyCommand.run();
		assertNull(policyCommand.getPartitionResult());
		assertNull(policyCommand.getHousekeepingResult());
		String policyJson = Files.readString(policySummary, StandardCharsets.UTF_8);
		assertTrue(policyJson.contains("\"successful\" : true"), policyJson);
		assertFalse(policyJson.contains("\"disabled\" : true"), policyJson);
		assertTrue(policyJson.contains("\"disabledPolicies\""), policyJson);
		assertTrue(policyJson.contains("\"housekeeping\""), policyJson);
		assertTrue(policyJson.contains("\"attentionRequired\" : false"), policyJson);
	}
}
