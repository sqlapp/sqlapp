/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.maven;

import java.util.List;

import org.apache.maven.plugin.AbstractMojo;
import org.apache.maven.plugin.MojoExecutionException;

import dev.sqlapp.data.db.command.AbstractCommand;
import dev.sqlapp.data.db.command.ConsoleOutputLevel;

/**
 * Base of the goals. A goal only maps its parameters to a command; the
 * parameters are declared in {@code META-INF/maven/plugin.xml}, which must list
 * every field marked with {@link GoalParameter}.
 */
abstract class AbstractSqlappMojo extends AbstractMojo {

	@GoalParameter
	boolean skip;

	@Override
	public final void execute() throws MojoExecutionException {
		if (skip) {
			getLog().info("sqlapp is skipped (sqlapp.skip).");
			return;
		}
		try {
			executeGoal();
		} catch (final RuntimeException e) {
			throw new MojoExecutionException(e.getMessage() == null ? e.toString() : e.getMessage(), e);
		}
	}

	/** Maps the parameters to the command and runs it. */
	abstract void executeGoal();

	void run(final AbstractCommand command) {
		if (getLog().isDebugEnabled()) {
			command.setConsoleOutputLevel(ConsoleOutputLevel.DEBUG);
		} else if (!getLog().isInfoEnabled()) {
			command.setConsoleOutputLevel(ConsoleOutputLevel.ERROR);
		}
		command.run();
	}

	/** The values as an array, or null when there is no restriction. */
	static String[] toArray(final List<String> values) {
		return values == null || values.isEmpty() ? null : values.toArray(String[]::new);
	}
}
