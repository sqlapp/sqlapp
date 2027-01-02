package dev.sqlapp.gradle.plugins;

import java.time.Duration;
import java.util.List;
import java.util.Set;

import javax.inject.Inject;

import org.gradle.api.Action;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.ProjectLayout;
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
import org.gradle.api.tasks.options.Option;
import org.gradle.work.DisableCachingByDefault;

import dev.sqlapp.data.db.command.maintenance.ApplyMaintenanceCommand;
import dev.sqlapp.gradle.plugins.properties.OptionalDataSourceTaskProperty;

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
public abstract class ApplyMaintenanceTask extends AbstractDbTask<ApplyMaintenanceCommand>
		implements OptionalDataSourceTaskProperty {

	@Inject
	protected abstract ProjectLayout getProjectLayout();

	public ApplyMaintenanceTask() {
		getOnly().convention(Set.of());
		getBaseDirectory().convention(getProjectLayout().getProjectDirectory());
		getLockTimeout().convention(Duration.ofSeconds(3).toString());
		getStatementTimeout().convention(Duration.ofSeconds(30).toString());
		getAllowedOperations().convention(Set.of());
		getMaxClockSkew().convention(Duration.ofMinutes(5).toString());
		getDataSource().getApplicationName().convention("sqlapp-" + getName());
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

	/** Optional fixed JSON summary output file for monitoring or notifications. */
	@OutputFile
	@Optional
	public abstract RegularFileProperty getOutputFile();

	@Option(option = "policy-file", description = "YAML maintenance policy file")
	public void setPolicyFileOption(String path) {
		getPolicyFile().set(getProjectLayout().getProjectDirectory().file(path));
	}

	@Option(option = "approved-plan-file", description = "Approved plan JSON file written by planMaintenance")
	public void setApprovedPlanFileOption(String path) {
		getApprovedPlanFile().set(getProjectLayout().getProjectDirectory().file(path));
	}

	@Option(option = "output-file", description = "Fixed JSON summary output file for monitoring or notifications")
	public void setOutputFileOption(String path) {
		getOutputFile().set(getProjectLayout().getProjectDirectory().file(path));
	}

	@Option(option = "run-directory", description = "Directory where run records and run.log are stored")
	public void setRunDirectoryOption(String path) {
		getRunDirectory().set(getProjectLayout().getProjectDirectory().dir(path));
	}

	@Option(option = "only", description = "Maintenance sections to apply (repeatable or comma-separated, e.g. partitions,rowPurge)")
	public void setOnlyOption(List<String> kinds) {
		getOnly().set(MaintenanceTaskValues.splitOptionValues(kinds));
	}

	@Option(option = "allowed-operations", description = "Allowed destructive or blocking operations (repeatable or comma-separated)")
	public void setAllowedOperationsOption(List<String> operations) {
		getAllowedOperations().set(MaintenanceTaskValues.splitOptionValues(operations));
	}

	@Option(option = "lock-timeout", description = "Longest wait for one lock, as an ISO-8601 duration such as PT3S")
	public void setLockTimeoutOption(String duration) {
		getLockTimeout().set(duration);
	}

	@Option(option = "statement-timeout", description = "Longest time of one statement, as an ISO-8601 duration such as PT30S")
	public void setStatementTimeoutOption(String duration) {
		getStatementTimeout().set(duration);
	}

	@Option(option = "max-clock-skew", description = "Largest clock skew for expiry operations, as an ISO-8601 duration such as PT5M")
	public void setMaxClockSkewOption(String duration) {
		getMaxClockSkew().set(duration);
	}

	@Option(option = "max-duration", description = "Longest time of the whole apply for index and statistics maintenance, as an ISO-8601 duration such as PT2H")
	public void setMaxDurationOption(String duration) {
		getMaxDuration().set(duration);
	}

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
	 * ROW_DELETE, INDEX_REBUILD_OFFLINE and RUN_RECORD_DELETE; none by default.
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
	 * Longest time of the whole apply for index and statistics maintenance, as an ISO-8601
	 * duration such as PT2H: no operation of these kinds starts after it, and a
	 * resumable rebuild pauses at it. No limit by default.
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
		if (getOutputFile().isPresent()) {
			command.setOutputFile(getOutputFile().get().getAsFile());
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
