package dev.sqlapp.gradle.plugins;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.time.Duration;
import java.util.List;
import java.util.Set;

import org.gradle.api.InvalidUserDataException;
import org.gradle.api.Project;
import org.gradle.testfixtures.ProjectBuilder;
import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.command.maintenance.ApplyMaintenanceCommand;
import dev.sqlapp.data.db.maintenance.MaintenanceKind;
import dev.sqlapp.data.db.maintenance.MaintenanceOperation;

class ApplyMaintenanceTaskTest {

	private static ApplyMaintenanceTask task() {
		final Project project = ProjectBuilder.builder().build();
		project.getPluginManager().apply(DbPlugin.class);
		return (ApplyMaintenanceTask) project.getTasks().getByName("applyMaintenance");
	}

	@Test
	void recordsUnderTheProjectDirectoryByDefault() {
		final ApplyMaintenanceTask task = task();
		final File projectDir = task.getProject().getProjectDir();
		task.getPolicyFile().set(new File(projectDir, "config/maintenance.yaml"));
		final ApplyMaintenanceCommand command = task.internalCommand();
		task.beforeRun(command);
		assertNull(command.getRunDirectory());
		assertEquals(projectDir, command.getBaseDirectory());
		assertEquals(new File(projectDir, "maintenance/runs"), command.runDirectory());
		assertEquals(Duration.ofSeconds(3), command.getLockTimeout());
		assertEquals(Duration.ofSeconds(30), command.getStatementTimeout());
		assertEquals(Duration.ofMinutes(5), command.getMaxClockSkew());
		assertNull(command.getMaxDuration());
		assertTrue(command.getAllowedOperations().isEmpty());
		assertTrue(command.getOnly().isEmpty());
		assertNull(command.getApprovedPlanFile());
		assertNull(command.getOutputFile());
		assertEquals("sqlapp-applyMaintenance", task.getDataSource().getApplicationName().get());
		task.getDataSource().getJdbcUrl().set("jdbc:postgresql://localhost:5432/app");
		assertEquals("sqlapp-applyMaintenance",
				task.getDataSource().toConfig().getDataSourceProperties().getProperty("ApplicationName"));
	}

	@Test
	void passesThePropertiesToTheCommand() {
		final ApplyMaintenanceTask task = task();
		final File projectDir = task.getProject().getProjectDir();
		task.getPolicyFile().set(new File(projectDir, "maintenance.yaml"));
		task.getApprovedPlanFile().set(new File(projectDir, "build/plan.json"));
		task.getOutputFile().set(new File(projectDir, "build/apply-summary.json"));
		task.getRunDirectory().set(new File(projectDir, "records"));
		task.getOnly().set(Set.of("partitions"));
		task.getAllowedOperations()
				.set(Set.of("PARTITION_DETACH", " DETACHED_TABLE_DROP", "ROW_DELETE", "INDEX_REBUILD_OFFLINE"));
		task.getLockTimeout().set("PT1S");
		task.getStatementTimeout().set("PT2M");
		task.getMaxClockSkew().set("PT1M");
		task.getMaxDuration().set("PT2H");
		final ApplyMaintenanceCommand command = task.internalCommand();
		task.beforeRun(command);
		assertEquals(new File(projectDir, "build/plan.json"), command.getApprovedPlanFile());
		assertEquals(new File(projectDir, "build/apply-summary.json"), command.getOutputFile());
		assertEquals(new File(projectDir, "records"), command.getRunDirectory());
		assertEquals(Set.of(MaintenanceKind.PARTITIONS), command.getOnly());
		assertEquals(
				Set.of(MaintenanceOperation.PARTITION_DETACH, MaintenanceOperation.DETACHED_TABLE_DROP,
						MaintenanceOperation.ROW_DELETE, MaintenanceOperation.INDEX_REBUILD_OFFLINE),
				command.getAllowedOperations());
		assertEquals(Duration.ofSeconds(1), command.getLockTimeout());
		assertEquals(Duration.ofMinutes(2), command.getStatementTimeout());
		assertEquals(Duration.ofMinutes(1), command.getMaxClockSkew());
		assertEquals(Duration.ofHours(2), command.getMaxDuration());
	}

	@Test
	void rejectsAnOperationOfTheEarlierPartitionTask() {
		final ApplyMaintenanceTask task = task();
		task.getPolicyFile().set(new File(task.getProject().getProjectDir(), "maintenance.yaml"));
		task.getAllowedOperations().set(Set.of("DETACH"));
		final InvalidUserDataException e = assertThrows(InvalidUserDataException.class,
				() -> task.beforeRun(task.internalCommand()));
		assertTrue(e.getMessage().contains("PARTITION_DETACH"), e.getMessage());
	}

	@Test
	void rejectsAnUnknownKind() {
		final ApplyMaintenanceTask task = task();
		task.getPolicyFile().set(new File(task.getProject().getProjectDir(), "maintenance.yaml"));
		task.getOnly().set(Set.of("partition"));
		assertThrows(InvalidUserDataException.class, () -> task.beforeRun(task.internalCommand()));
	}

	@Test
	void rejectsADurationThatIsNotIso8601() {
		final ApplyMaintenanceTask task = task();
		task.getPolicyFile().set(new File(task.getProject().getProjectDir(), "maintenance.yaml"));
		task.getLockTimeout().set("3s");
		assertThrows(RuntimeException.class, () -> task.beforeRun(task.internalCommand()));
	}

	@Test
	void appliesCliOptionsToProperties() {
		final ApplyMaintenanceTask task = task();
		final File projectDir = task.getProject().getProjectDir();
		task.setPolicyFileOption("config/maintenance.yaml");
		task.setApprovedPlanFileOption("build/plan.json");
		task.setOutputFileOption("build/apply-summary.json");
		task.setRunDirectoryOption("var/runs");
		task.setOnlyOption(List.of("partitions,rowPurge", "indexes", "housekeeping"));
		task.setAllowedOperationsOption(List.of("ROW_DELETE, PARTITION_DETACH, RUN_RECORD_DELETE"));
		task.setLockTimeoutOption("PT2S");
		task.setStatementTimeoutOption("PT45S");
		task.setMaxClockSkewOption("PT3M");
		task.setMaxDurationOption("PT30M");
		final ApplyMaintenanceCommand command = task.internalCommand();
		task.beforeRun(command);
		assertEquals(new File(projectDir, "config/maintenance.yaml"), command.getPolicyFile());
		assertEquals(new File(projectDir, "build/plan.json"), command.getApprovedPlanFile());
		assertEquals(new File(projectDir, "build/apply-summary.json"), command.getOutputFile());
		assertEquals(new File(projectDir, "var/runs"), command.getRunDirectory());
		assertEquals(
				Set.of(MaintenanceKind.PARTITIONS, MaintenanceKind.ROW_PURGE, MaintenanceKind.INDEXES,
						MaintenanceKind.HOUSEKEEPING),
				command.getOnly());
		assertEquals(Set.of(MaintenanceOperation.ROW_DELETE, MaintenanceOperation.PARTITION_DETACH,
				MaintenanceOperation.RUN_RECORD_DELETE), command.getAllowedOperations());
		assertEquals(Duration.ofSeconds(2), command.getLockTimeout());
		assertEquals(Duration.ofSeconds(45), command.getStatementTimeout());
		assertEquals(Duration.ofMinutes(3), command.getMaxClockSkew());
		assertEquals(Duration.ofMinutes(30), command.getMaxDuration());
	}
}
