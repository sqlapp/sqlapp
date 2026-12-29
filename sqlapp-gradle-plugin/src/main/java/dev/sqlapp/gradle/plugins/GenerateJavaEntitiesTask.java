/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.gradle.plugins;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.Directory;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.provider.Provider;
import org.gradle.api.tasks.Classpath;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.Optional;
import org.gradle.api.tasks.OutputDirectory;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.options.Option;
import org.gradle.work.DisableCachingByDefault;

import dev.sqlapp.data.db.command.javaentities.GenerateJavaEntitiesCommand;
import dev.sqlapp.jdbc.client.EntityGenerationOptions.TableSelector;

/** Generates protected Entity sources without connecting them to a source set. */
@DisableCachingByDefault(because = "Existing managed files must be checked before publication")
public abstract class GenerateJavaEntitiesTask extends AbstractTask<GenerateJavaEntitiesCommand> {

	public GenerateJavaEntitiesTask() {
		getOutputDirectory().convention(getProject().getLayout().getBuildDirectory()
				.dir("generated/sources/sqlapp/entities"));
		getDryRun().convention(false);
		getTables().unsetConvention();
	}

	@InputFile
	@PathSensitive(PathSensitivity.RELATIVE)
	public abstract RegularFileProperty getSchemaFile();

	@Input
	@Option(option = "package-name", description = "Package of the generated Entity classes")
	public abstract Property<String> getPackageName();

	@InputFile
	@Optional
	@PathSensitive(PathSensitivity.RELATIVE)
	public abstract RegularFileProperty getConfigFile();

	/** Unset selects all ordinary tables; an explicitly empty list is an error. */
	@Internal
	public abstract ListProperty<TableSelector> getTables();

	/** Primitive snapshots preserve null qualifiers without requiring serializable selectors. */
	@Input
	@Optional
	public Provider<List<List<String>>> getTableIdentities() {
		return getTables().map(tables -> {
			final List<List<String>> identities = new ArrayList<>();
			for (final TableSelector table : tables) {
				identities.add(Arrays.asList(table.catalog(), table.schema(), table.name()));
			}
			return identities;
		});
	}

	public void addTable(final String name) {
		getTables().add(new TableSelector(name));
	}

	public void addTable(final String catalog, final String schema, final String name) {
		getTables().add(new TableSelector(catalog, schema, name));
	}

	@InputFile
	@Optional
	@PathSensitive(PathSensitivity.RELATIVE)
	public abstract RegularFileProperty getViewpointsFile();

	@Input
	@Optional
	public abstract Property<String> getViewpointId();

	/** Opt-in class lookup only; never includes the consuming project's compiled output by default. */
	@Classpath
	public abstract ConfigurableFileCollection getValidationClasspath();

	@Input
	@Option(option = "preview", description = "Validate and plan without writing files")
	public abstract Property<Boolean> getDryRun();

	/** Location only: a dry run must not let Gradle create this directory. */
	@Internal
	public abstract DirectoryProperty getOutputDirectory();

	@Input
	public Provider<String> getOutputLocation() {
		return getOutputDirectory().map(directory -> directory.getAsFile().getAbsolutePath());
	}

	@OutputDirectory
	@Optional
	public Provider<Directory> getPublishedOutputDirectory() {
		return getOutputDirectory().zip(getDryRun(), (directory, dryRun) -> dryRun ? null : directory);
	}

	@Override
	protected GenerateJavaEntitiesCommand createCommand() {
		return new GenerateJavaEntitiesCommand();
	}

	@Override
	protected void beforeRun(final GenerateJavaEntitiesCommand command) {
		command.setSchemaFile(getSchemaFile().get().getAsFile());
		command.setPackageName(getPackageName().get());
		command.setOutputDirectory(getOutputDirectory().get().getAsFile());
		command.setConfigFile(file(getConfigFile()));
		command.setTables(getTables().getOrNull());
		command.setViewpointsFile(file(getViewpointsFile()));
		command.setViewpointId(getViewpointId().getOrNull());
		command.setValidationClasspath(List.copyOf(getValidationClasspath().getFiles()));
		command.setDryRun(getDryRun().get());
	}

	private static File file(final RegularFileProperty property) {
		return property.isPresent() ? property.get().getAsFile() : null;
	}
}
