package dev.sqlapp.gradle.plugins;

import java.time.Instant;

import org.gradle.api.Action;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.provider.SetProperty;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.Optional;
import org.gradle.api.tasks.OutputFile;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.work.DisableCachingByDefault;

import dev.sqlapp.data.db.command.maintenance.PlanMaintenanceCommand;

/**
 * Plans database maintenance from a maintenance policy file. The database is
 * read and not changed.
 *
 * <pre>
 * planMaintenance {
 *     dataSource { ... }
 *     policyFile = file("maintenance.yaml")
 *     outputFile = layout.buildDirectory.file("maintenance/plan.json")
 *     // only = ["partitions"]
 * }
 * </pre>
 */
@DisableCachingByDefault(because = "Reads live database state")
public abstract class PlanMaintenanceTask extends AbstractDbTask<PlanMaintenanceCommand> {

	public PlanMaintenanceTask() {
		getFailOnProblems().convention(true);
		getCountMode().convention("BOUNDED");
		getOnly().convention(java.util.Set.of());
		getBaseDirectory().convention(getProject().getLayout().getProjectDirectory());
	}

	public void call(Action<PlanMaintenanceTask> action) {
		action.execute(this);
	}

	/** YAML maintenance policy file. */
	@InputFile
	@PathSensitive(PathSensitivity.RELATIVE)
	public abstract RegularFileProperty getPolicyFile();

	/** JSON plan to write. */
	@OutputFile
	@Optional
	public abstract RegularFileProperty getOutputFile();

	/**
	 * Kinds to plan, by section name such as {@code partitions}; every section of
	 * the policy file when empty.
	 */
	@Input
	public abstract SetProperty<String> getOnly();

	/**
	 * Time to plan for, as an ISO-8601 instant such as 2026-12-05T00:00:00Z; the
	 * current time when not set.
	 */
	@Input
	@Optional
	public abstract Property<String> getBaseTime();

	/**
	 * Directory of the apply records, read to plan the archive and drop of tables
	 * detached by earlier runs; {@code <project directory>/maintenance/runs} when
	 * not set.
	 */
	@Internal
	public abstract DirectoryProperty getRunDirectory();

	/**
	 * Directory the default run directory is under; the project directory by
	 * default.
	 */
	@Internal
	public abstract DirectoryProperty getBaseDirectory();

	/**
	 * Fails when a policy is UNSUPPORTED or VALIDATION_FAILED, or the archive or
	 * drop of detached tables has an error; {@code true} by default.
	 */
	@Input
	public abstract Property<Boolean> getFailOnProblems();

	/**
	 * How row purge counts the rows to delete: {@code BOUNDED} (default) counts up
	 * to {@code maxRowsPerRun + 1}, {@code EXACT} counts all of them, and
	 * {@code NONE} does not count.
	 */
	@Input
	public abstract Property<String> getCountMode();

	@Override
	protected PlanMaintenanceCommand createCommand() {
		return new PlanMaintenanceCommand();
	}

	@Override
	protected void beforeRun(PlanMaintenanceCommand command) {
		command.setPolicyFile(getPolicyFile().get().getAsFile());
		if (getOutputFile().isPresent()) {
			command.setOutputFile(getOutputFile().get().getAsFile());
		}
		command.setOnly(MaintenanceTaskValues.kinds(getOnly().get()));
		if (getBaseTime().isPresent()) {
			command.setBaseTime(Instant.parse(getBaseTime().get()));
		}
		command.setFailOnProblems(getFailOnProblems().get());
		command.setCountMode(MaintenanceTaskValues.countMode(getCountMode().get()));
		command.setBaseDirectory(getBaseDirectory().get().getAsFile());
		if (getRunDirectory().isPresent()) {
			command.setRunDirectory(getRunDirectory().get().getAsFile());
		}
	}
}
