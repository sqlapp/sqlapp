package dev.sqlapp.gradle.plugins;

import java.time.Duration;
import java.util.Set;

import org.gradle.api.Action;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.provider.SetProperty;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.Optional;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.work.DisableCachingByDefault;

import dev.sqlapp.data.db.command.maintenance.ApplyMaintenanceCommand;

/**
 * Applies database maintenance from a maintenance policy file. For partitions
 * it creates the missing partitions of the current and the coming periods.
 * Operations that remove data or block a table, such as detaching expired
 * partitions, run only when the policy asks for them and
 * {@code allowedOperations} allows them; otherwise they are reported.
 *
 * <pre>
 * applyMaintenance {
 *     dataSource { ... }
 *     policyFile = file("maintenance.yaml")
 *     // approvedPlanFile = file("build/maintenance/plan.json")
 *     // only = ["partitions"]
 *     // allowedOperations = ["PARTITION_DETACH", "DETACHED_TABLE_ARCHIVE", "DETACHED_TABLE_DROP"]
 * }
 * </pre>
 *
 * The run is recorded under {@code runDirectory}, by default
 * {@code <project directory>/maintenance/runs}.
 */
@DisableCachingByDefault(because = "Changes live database state")
public abstract class ApplyMaintenanceTask extends AbstractDbTask<ApplyMaintenanceCommand> {

	public ApplyMaintenanceTask() {
		getOnly().convention(Set.of());
		getBaseDirectory().convention(getProject().getLayout().getProjectDirectory());
		getLockTimeout().convention(Duration.ofSeconds(3).toString());
		getStatementTimeout().convention(Duration.ofSeconds(30).toString());
		getAllowedOperations().convention(Set.of());
		getMaxClockSkew().convention(Duration.ofMinutes(5).toString());
	}

	public void call(Action<ApplyMaintenanceTask> action) {
		action.execute(this);
	}

	/** YAML maintenance policy file. */
	@InputFile
	@PathSensitive(PathSensitivity.RELATIVE)
	public abstract RegularFileProperty getPolicyFile();

	/** Plan written by planMaintenance to check the apply against. */
	@InputFile
	@Optional
	@PathSensitive(PathSensitivity.RELATIVE)
	public abstract RegularFileProperty getApprovedPlanFile();

	/**
	 * Kinds to apply, by section name such as {@code partitions}; every section of
	 * the policy file when empty.
	 */
	@Input
	public abstract SetProperty<String> getOnly();

	/**
	 * Directory of the run records; {@code <project directory>/maintenance/runs}
	 * when not set.
	 */
	@Internal
	public abstract DirectoryProperty getRunDirectory();

	/**
	 * Directory the default run directory is under; the project directory by
	 * default.
	 */
	@Internal
	public abstract DirectoryProperty getBaseDirectory();

	/** Longest wait for one lock, as an ISO-8601 duration such as PT3S. */
	@Input
	public abstract Property<String> getLockTimeout();

	/**
	 * Longest time of one statement of partition maintenance, as an ISO-8601
	 * duration such as PT30S.
	 */
	@Input
	public abstract Property<String> getStatementTimeout();

	/**
	 * Operations the apply may run that remove data or block a table:
	 * PARTITION_DETACH, PARTITION_FINALIZE, PARTITION_DROP, PARTITION_MOVE,
	 * DETACHED_TABLE_ARCHIVE, DETACHED_TABLE_DROP, PARTITION_DEFAULT_ROW_MOVE,
	 * ROW_DELETE and INDEX_REBUILD_OFFLINE; none by default.
	 */
	@Input
	public abstract SetProperty<String> getAllowedOperations();

	/**
	 * Largest difference of the clocks of the database and the apply for expiry
	 * operations to run, as an ISO-8601 duration; PT5M by default.
	 */
	@Input
	public abstract Property<String> getMaxClockSkew();

	/**
	 * Longest time of the whole apply for index maintenance, as an ISO-8601
	 * duration such as PT2H: no index operation starts after it, and a resumable
	 * rebuild pauses at it. No limit by default.
	 */
	@Input
	@Optional
	public abstract Property<String> getMaxDuration();

	@Override
	protected ApplyMaintenanceCommand createCommand() {
		return new ApplyMaintenanceCommand();
	}

	@Override
	protected void beforeRun(ApplyMaintenanceCommand command) {
		command.setPolicyFile(getPolicyFile().get().getAsFile());
		if (getApprovedPlanFile().isPresent()) {
			command.setApprovedPlanFile(getApprovedPlanFile().get().getAsFile());
		}
		command.setOnly(MaintenanceTaskValues.kinds(getOnly().get()));
		command.setBaseDirectory(getBaseDirectory().get().getAsFile());
		if (getRunDirectory().isPresent()) {
			command.setRunDirectory(getRunDirectory().get().getAsFile());
		}
		command.setLockTimeout(Duration.parse(getLockTimeout().get()));
		command.setStatementTimeout(Duration.parse(getStatementTimeout().get()));
		command.setAllowedOperations(MaintenanceTaskValues.operations(getAllowedOperations().get()));
		command.setMaxClockSkew(Duration.parse(getMaxClockSkew().get()));
		if (getMaxDuration().isPresent()) {
			command.setMaxDuration(Duration.parse(getMaxDuration().get()));
		}
	}
}
