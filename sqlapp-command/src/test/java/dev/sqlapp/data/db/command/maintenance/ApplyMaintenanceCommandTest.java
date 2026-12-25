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
		Files.writeString(plan, "{\"formatVersion\": 1, \"kinds\": {}}", StandardCharsets.UTF_8);
		ApplyMaintenanceCommand command = new ApplyMaintenanceCommand();
		command.setDataSource(newDataSource());
		command.setPolicyFile(policies());
		command.setApprovedPlanFile(plan.toFile());
		command.run();
		assertNull(command.getPartitionResult());
		assertEquals(Set.of(MaintenanceKind.PARTITIONS), command.getNotApproved());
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
}
