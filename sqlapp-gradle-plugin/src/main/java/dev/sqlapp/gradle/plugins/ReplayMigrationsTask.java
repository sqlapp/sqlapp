/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.gradle.plugins;

import org.gradle.api.Action;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputDirectory;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.Optional;
import org.gradle.api.tasks.OutputFile;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.options.Option;
import org.gradle.work.DisableCachingByDefault;
import dev.sqlapp.data.db.command.exceptions.CommandException;
import dev.sqlapp.data.db.command.migration.schema.ReplayMigrationsCommand;
import dev.sqlapp.gradle.plugins.extension.MigrationExtension;
import dev.sqlapp.gradle.plugins.properties.EncodingTaskProperty;
import dev.sqlapp.gradle.plugins.properties.FileDirectoryTaskProperty;
import dev.sqlapp.gradle.plugins.properties.PlaceholderTaskProperty;
import dev.sqlapp.gradle.plugins.properties.OptionalDataSourceTaskProperty;

/** Replays migration SQL using only the task's explicitly configured connection. */
@DisableCachingByDefault(because = "Replays SQL on a disposable database")
public abstract class ReplayMigrationsTask extends AbstractDbTask<ReplayMigrationsCommand>
		implements OptionalDataSourceTaskProperty, EncodingTaskProperty,
		FileDirectoryTaskProperty, PlaceholderTaskProperty {

	public ReplayMigrationsTask() {
		getOutputs().upToDateWhen(task -> false);
		getReplayEnabled().convention(false);
		getKeepObjects().convention(false);
		getTarget().convention("schema");
		getIncludeSchemas().convention(java.util.List.of());
		getBaselineHistoryTableName().convention("changelog");
		// Providers are wired at configuration time; the extension and its
		// connection never become task execution state.
		final MigrationExtension migration = getProject().getExtensions().findByType(MigrationExtension.class);
		if (migration != null) {
			getBaselineHistoryTableName().convention(migration.getChangeTable().getName().orElse("changelog"));
			getSqlDirectory().convention(migration.getSqlDirectory());
			getSetupSqlDirectory().convention(migration.getSetupSqlDirectory());
			getFinalizeSqlDirectory().convention(migration.getFinalizeSqlDirectory());
			getRecursive().convention(migration.getRecursive());
			getRepeatableMigrations().convention(migration.getRepeatableMigrations());
			getRejectNonTransactional().convention(migration.getRejectNonTransactional());
			getLockTimeoutSeconds().convention(migration.getLockTimeoutSeconds());
			getEncoding().convention(migration.getEncoding());
			getFileDirectory().convention(migration.getFileDirectory());
			getPlaceholders().convention(migration.getPlaceholders());
			getPlaceholderPrefix().convention(migration.getPlaceholderPrefix());
			getPlaceholderSuffix().convention(migration.getPlaceholderSuffix());
			getParameters().convention(migration.getParameters());
		}
	}

	public void call(Action<ReplayMigrationsTask> action) { action.execute(this); }

	@Input public abstract Property<Boolean> getReplayEnabled();
	@Input public abstract Property<Boolean> getKeepObjects();
	@Input public abstract Property<String> getTarget();
	@Input public abstract ListProperty<String> getIncludeSchemas();
	@Input @Optional public abstract Property<Boolean> getRecursive();
	@Input @Optional public abstract Property<Boolean> getRepeatableMigrations();
	@Input @Optional public abstract Property<Boolean> getRejectNonTransactional();
	@Input @Optional public abstract Property<Integer> getLockTimeoutSeconds();
	@InputDirectory @Optional @PathSensitive(PathSensitivity.RELATIVE)
	public abstract DirectoryProperty getSqlDirectory();
	@InputDirectory @Optional @PathSensitive(PathSensitivity.RELATIVE)
	public abstract DirectoryProperty getSetupSqlDirectory();
	@InputDirectory @Optional @PathSensitive(PathSensitivity.RELATIVE)
	public abstract DirectoryProperty getFinalizeSqlDirectory();
	@OutputFile public abstract RegularFileProperty getOutputFile();
	@InputFile @Optional @PathSensitive(PathSensitivity.RELATIVE)
	public abstract RegularFileProperty getBaselineSchemaFile();
	@Input @Optional public abstract Property<Long> getBaselineVersion();
	@Input public abstract Property<String> getBaselineHistoryTableName();

	@Option(option = "replay-enabled", description = "Confirm use of an empty, disposable database")
	public void replayEnabled(boolean enabled) { getReplayEnabled().set(enabled); }

	@Override protected ReplayMigrationsCommand createCommand() { return new ReplayMigrationsCommand(); }

	@Override protected void initializeCommand(ReplayMigrationsCommand command) {
		// Check opt-in and the input location before a task DataSource creates a pool.
		if (!getReplayEnabled().get()) throw new CommandException("Set replayEnabled = true for an empty, disposable database.");
		if (!getDataSource().isConfigured()) throw new CommandException("Configure replayMigrations.dataSource explicitly; migration's connection is never inherited.");
		if (!getSqlDirectory().isPresent() || !getSqlDirectory().get().getAsFile().isDirectory())
			throw new CommandException("sqlDirectory must name an existing directory.");
		super.initializeCommand(command); // Copies properties from this task only.
	}

	@Override protected void beforeRun(ReplayMigrationsCommand command) {
		command.setReplayEnabled(getReplayEnabled().get());
		command.setKeepObjects(getKeepObjects().get());
		command.setTarget(getTarget().get());
		command.setIncludeSchemas(getIncludeSchemas().get());
		command.setSqlDirectory(getSqlDirectory().get().getAsFile());
		command.setSetupSqlDirectory(getSetupSqlDirectory().isPresent() ? getSetupSqlDirectory().get().getAsFile() : null);
		command.setFinalizeSqlDirectory(getFinalizeSqlDirectory().isPresent() ? getFinalizeSqlDirectory().get().getAsFile() : null);
		command.setRecursive(getRecursive().getOrElse(false));
		command.setRepeatableMigrations(getRepeatableMigrations().getOrElse(false));
		command.setRejectNonTransactional(getRejectNonTransactional().getOrElse(false));
		command.setLockTimeoutSeconds(getLockTimeoutSeconds().getOrNull());
		command.setOutputFile(getOutputFile().get().getAsFile());
		command.setBaselineSchemaFile(getBaselineSchemaFile().isPresent() ? getBaselineSchemaFile().get().getAsFile() : null);
		command.setBaselineVersion(getBaselineVersion().getOrNull());
		command.setBaselineHistoryTableName(getBaselineHistoryTableName().get());
	}
}
