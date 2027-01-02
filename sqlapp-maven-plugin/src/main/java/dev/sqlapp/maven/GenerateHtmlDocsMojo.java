/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.maven;

import java.io.File;
import java.util.Locale;

import dev.sqlapp.data.db.command.html.GenerateHtmlDocsCommand;

/**
 * Goal {@code generateHtmlDocs}: generates HTML documentation and ER diagrams
 * from Schema XML, without a database connection.
 */
public class GenerateHtmlDocsMojo extends AbstractSqlappMojo {

	@GoalParameter
	File targetFile;
	@GoalParameter
	File outputDirectory;
	@GoalParameter
	String locale;
	@GoalParameter
	File viewpointsFile;
	@GoalParameter
	String viewpointId;
	@GoalParameter
	File dictionaryFileDirectory;
	@GoalParameter
	File foreignKeyDefinitionDirectory;

	@Override
	void executeGoal() {
		if (!targetFile.isFile()) {
			throw new IllegalArgumentException("Schema XML file not found: " + targetFile
					+ ". Run the exportSchemaXml goal first, or set targetFile (-Dsqlapp.targetFile=...).");
		}
		final var command = new GenerateHtmlDocsCommand();
		command.setTargetFile(targetFile);
		command.setOutputDirectory(outputDirectory);
		if (locale != null) {
			command.setLocale(new Locale.Builder().setLanguageTag(locale).build());
		}
		command.setViewpointsFile(viewpointsFile);
		command.setViewpointId(viewpointId);
		command.setDictionaryFileDirectory(dictionaryFileDirectory);
		command.setForeignKeyDefinitionDirectory(foreignKeyDefinitionDirectory);
		run(command);
		getLog().info("HTML documentation: " + new File(outputDirectory, "index.html"));
	}
}
