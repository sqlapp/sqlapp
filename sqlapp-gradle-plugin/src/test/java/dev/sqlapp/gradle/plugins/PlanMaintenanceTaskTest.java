package dev.sqlapp.gradle.plugins;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.time.Instant;
import java.util.List;
import java.util.Set;

import org.gradle.api.Project;
import org.gradle.testfixtures.ProjectBuilder;
import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.command.maintenance.PlanMaintenanceCommand;
import dev.sqlapp.data.db.maintenance.MaintenanceKind;

class PlanMaintenanceTaskTest {

	private static PlanMaintenanceTask task() {
		final Project project = ProjectBuilder.builder().build();
		project.getPluginManager().apply(DbPlugin.class);
		return (PlanMaintenanceTask) project.getTasks().getByName("planMaintenance");
	}

	@Test
	void passesThePropertiesToTheCommand() {
		final PlanMaintenanceTask task = task();
		final File projectDir = task.getProject().getProjectDir();
		final File policies = new File(projectDir, "maintenance.yaml");
		final File output = new File(projectDir, "build/maintenance/plan.json");
		task.getPolicyFile().set(policies);
		task.getOutputFile().set(output);
		task.getOnly().set(Set.of("partitions"));
		task.getRunDirectory().set(new File(projectDir, "records"));
		task.getBaseTime().set("2026-12-05T00:00:00Z");
		task.getFailOnProblems().set(false);
		task.getCountMode().set("exact");
		final PlanMaintenanceCommand command = task.internalCommand();
		task.beforeRun(command);
		assertEquals(policies, command.getPolicyFile());
		assertEquals(output, command.getOutputFile());
		assertEquals(Set.of(MaintenanceKind.PARTITIONS), command.getOnly());
		assertEquals(new File(projectDir, "records"), command.getRunDirectory());
		assertEquals(Instant.parse("2026-12-05T00:00:00Z"), command.getBaseTime());
		assertFalse(command.isFailOnProblems());
		assertEquals(dev.sqlapp.data.db.maintenance.purge.CountMode.EXACT, command.getCountMode());
	}

	@Test
	void failsOnProblemsAndUsesTheCurrentTimeByDefault() {
		final PlanMaintenanceTask task = task();
		final File projectDir = task.getProject().getProjectDir();
		task.getPolicyFile().set(new File(projectDir, "config/maintenance.yaml"));
		final PlanMaintenanceCommand command = task.internalCommand();
		task.beforeRun(command);
		assertTrue(command.isFailOnProblems());
		assertNull(command.getBaseTime());
		assertNull(command.getOutputFile());
		assertTrue(command.getOnly().isEmpty());
		assertEquals(dev.sqlapp.data.db.maintenance.purge.CountMode.BOUNDED, command.getCountMode());
		assertEquals(new File(projectDir, "maintenance/runs"), command.runDirectory());
	}

	@Test
	void rejectsAnUnknownCountMode() {
		final PlanMaintenanceTask task = task();
		task.getPolicyFile().set(new File(task.getProject().getProjectDir(), "maintenance.yaml"));
		task.getCountMode().set("SOME");
		final PlanMaintenanceCommand command = task.internalCommand();
		org.junit.jupiter.api.Assertions.assertThrows(org.gradle.api.InvalidUserDataException.class,
				() -> task.beforeRun(command));
	}

	@Test
	void appliesCliOptionsToProperties() {
		final PlanMaintenanceTask task = task();
		final File projectDir = task.getProject().getProjectDir();
		task.setPolicyFileOption("config/maintenance.yaml");
		task.setOutputFileOption("build/plan.json");
		task.setRunDirectoryOption("var/runs");
		task.setOnlyOption(List.of("partitions,rowPurge"));
		task.setBaseTimeOption("2026-12-26T00:00:00Z");
		task.setFailOnProblemsOption(false);
		task.setCountModeOption("none");
		final PlanMaintenanceCommand command = task.internalCommand();
		task.beforeRun(command);
		assertEquals(new File(projectDir, "config/maintenance.yaml"), command.getPolicyFile());
		assertEquals(new File(projectDir, "build/plan.json"), command.getOutputFile());
		assertEquals(new File(projectDir, "var/runs"), command.getRunDirectory());
		assertEquals(Set.of(MaintenanceKind.PARTITIONS, MaintenanceKind.ROW_PURGE), command.getOnly());
		assertEquals(Instant.parse("2026-12-26T00:00:00Z"), command.getBaseTime());
		assertFalse(command.isFailOnProblems());
		assertEquals(dev.sqlapp.data.db.maintenance.purge.CountMode.NONE, command.getCountMode());
	}
}
