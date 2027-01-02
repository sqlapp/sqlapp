/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.maven;

import java.io.File;
import java.util.List;

import org.apache.maven.project.MavenProject;

import dev.sqlapp.data.db.command.javaentities.GenerateJavaEntitiesCommand;

/**
 * Goal {@code generateJavaEntities}: generates sqlapp-jdbc entities from Schema
 * XML, without a database connection, and compiles them with the project.
 */
public class GenerateJavaEntitiesMojo extends AbstractSqlappMojo {

	/** Set by Maven, not by the user. */
	@GoalParameter
	MavenProject project;
	@GoalParameter
	File schemaFile;
	@GoalParameter
	String packageName;
	@GoalParameter
	File outputDirectory;
	@GoalParameter
	File configFile;
	@GoalParameter
	List<TableName> tables;
	@GoalParameter
	File viewpointsFile;
	@GoalParameter
	String viewpointId;
	@GoalParameter
	List<File> validationClasspath;
	@GoalParameter
	boolean dryRun;
	@GoalParameter
	boolean addCompileSourceRoot;

	@Override
	void executeGoal() {
		final var command = new GenerateJavaEntitiesCommand();
		command.setSchemaFile(schemaFile);
		command.setPackageName(packageName);
		command.setOutputDirectory(outputDirectory);
		command.setConfigFile(configFile);
		if (tables != null) {
			command.setTables(tables.stream().map(TableName::toSelector).toList());
		}
		command.setViewpointsFile(viewpointsFile);
		command.setViewpointId(viewpointId);
		if (validationClasspath != null) {
			command.setValidationClasspath(validationClasspath);
		}
		command.setDryRun(dryRun);
		run(command);
		if (addCompileSourceRoot && !dryRun) {
			project.addCompileSourceRoot(outputDirectory.getPath());
		}
	}
}
