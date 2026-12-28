/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.gradle.plugins;

import java.math.BigDecimal;
import java.time.Duration;

import org.gradle.api.Action;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.Optional;
import org.gradle.api.tasks.OutputFile;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.work.DisableCachingByDefault;

import dev.sqlapp.data.db.command.diagnostics.CheckDatabaseHealthCommand;
import dev.sqlapp.gradle.plugins.properties.OptionalDataSourceTaskProperty;

/**
 * Checks a live database for sequences and identity columns that run out of
 * values and for indexes that the database does not use. Only the catalog is
 * read. A failed policy fails the build after the reports are written.
 *
 * <pre>
 * checkDatabaseHealth {
 *     dataSource {
 *         jdbcUrl = providers.environmentVariable('SQLAPP_JDBC_URL')
 *         username = providers.environmentVariable('SQLAPP_DB_USER')
 *         password = providers.environmentVariable('SQLAPP_DB_PASSWORD')
 *     }
 *     reportFile = layout.buildDirectory.file("reports/database-health.json")
 * }
 * </pre>
 */
@DisableCachingByDefault(because = "Reads live database state")
public abstract class CheckDatabaseHealthTask extends AbstractDbTask<CheckDatabaseHealthCommand>
		implements OptionalDataSourceTaskProperty {

	public CheckDatabaseHealthTask() {
		getStatementTimeout().convention("PT60S");
		getDataSource().getApplicationName().convention("sqlapp-" + getName());
		// The database is an input that Gradle cannot see.
		getOutputs().upToDateWhen(task -> false);
	}

	public void call(final Action<CheckDatabaseHealthTask> action) {
		action.execute(this);
	}

	/** Rule IDs to check; every rule that the database supports when empty. */
	@Input
	public abstract ListProperty<String> getRules();

	/** Schema names or {@code *} patterns; every user schema when empty. */
	@Input
	public abstract ListProperty<String> getSchemas();

	/**
	 * Names or {@code *} patterns of {@code schema.sequence}, {@code schema.table},
	 * {@code schema.table.index}, {@code schema.table.column} or, for the wraparound
	 * rules, of a database to leave out.
	 */
	@Input
	public abstract ListProperty<String> getExcludeObjects();

	/** Usage in percent from which a sequence is a warning; 70 when not set. */
	@Input
	@Optional
	public abstract Property<Number> getWarnAtPercent();

	/** Usage in percent from which a sequence is an error; 85 when not set. */
	@Input
	@Optional
	public abstract Property<Number> getErrorAtPercent();

	/**
	 * Used transaction IDs in percent from which a database is a warning; 50 when
	 * not set.
	 */
	@Input
	@Optional
	public abstract Property<Number> getWraparoundWarnAtPercent();

	/**
	 * Used transaction IDs in percent from which a database is an error; 75 when not
	 * set.
	 */
	@Input
	@Optional
	public abstract Property<Number> getWraparoundErrorAtPercent();

	/** ISO-8601 timeout of each catalog query; {@code PT60S} by default. */
	@Input
	public abstract Property<String> getStatementTimeout();

	/** YAML policy with severity overrides, suppressions and failure conditions. */
	@InputFile
	@Optional
	@PathSensitive(PathSensitivity.RELATIVE)
	public abstract RegularFileProperty getPolicyFile();

	/**
	 * INFO, WARNING, ERROR or NONE; ERROR when neither this nor the policy sets it.
	 */
	@Input
	@Optional
	public abstract Property<String> getFailOnSeverity();

	/**
	 * Fails on what could not be checked; true when neither this nor the policy sets
	 * it.
	 */
	@Input
	@Optional
	public abstract Property<Boolean> getFailOnIndeterminate();

	/** JSON report. */
	@OutputFile
	@Optional
	public abstract RegularFileProperty getReportFile();

	/** Markdown report. */
	@OutputFile
	@Optional
	public abstract RegularFileProperty getMarkdownReportFile();

	@Override
	protected CheckDatabaseHealthCommand createCommand() {
		return new CheckDatabaseHealthCommand();
	}

	@Override
	protected void beforeRun(final CheckDatabaseHealthCommand command) {
		command.setRules(getRules().get());
		command.setSchemas(getSchemas().get());
		command.setExcludeObjects(getExcludeObjects().get());
		if (getWarnAtPercent().isPresent()) {
			command.setWarnAtPercent(new BigDecimal(getWarnAtPercent().get().toString()));
		}
		if (getErrorAtPercent().isPresent()) {
			command.setErrorAtPercent(new BigDecimal(getErrorAtPercent().get().toString()));
		}
		if (getWraparoundWarnAtPercent().isPresent()) {
			command.setWraparoundWarnAtPercent(new BigDecimal(getWraparoundWarnAtPercent().get().toString()));
		}
		if (getWraparoundErrorAtPercent().isPresent()) {
			command.setWraparoundErrorAtPercent(new BigDecimal(getWraparoundErrorAtPercent().get().toString()));
		}
		command.setStatementTimeout(Duration.parse(getStatementTimeout().get().trim()));
		if (getPolicyFile().isPresent()) {
			command.setPolicyFile(getPolicyFile().get().getAsFile());
		}
		if (getFailOnSeverity().isPresent()) {
			command.setFailOnSeverity(getFailOnSeverity().get());
		}
		if (getFailOnIndeterminate().isPresent()) {
			command.setFailOnIndeterminate(getFailOnIndeterminate().get());
		}
		if (getReportFile().isPresent()) {
			command.setReportFile(getReportFile().get().getAsFile());
		}
		if (getMarkdownReportFile().isPresent()) {
			command.setMarkdownReportFile(getMarkdownReportFile().get().getAsFile());
		}
	}
}
