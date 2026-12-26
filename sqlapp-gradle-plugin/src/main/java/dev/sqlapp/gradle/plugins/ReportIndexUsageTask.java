/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.gradle.plugins;

import java.time.Duration;

import org.gradle.api.Action;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.Optional;
import org.gradle.api.tasks.OutputFile;
import org.gradle.work.DisableCachingByDefault;

import dev.sqlapp.data.db.command.diagnostics.ReportIndexUsageCommand;
import dev.sqlapp.gradle.plugins.properties.OptionalDataSourceTaskProperty;

/**
 * Reports indexes of a live database that may not be needed: duplicates, indexes
 * covered by a longer one, and indexes without reads. Only the catalog and
 * statistics are read, and candidates never fail the build.
 *
 * <pre>
 * reportIndexUsage {
 *     dataSource {
 *         jdbcUrl = providers.environmentVariable('SQLAPP_JDBC_URL')
 *         username = providers.environmentVariable('SQLAPP_DB_USER')
 *         password = providers.environmentVariable('SQLAPP_DB_PASSWORD')
 *     }
 *     markdownReportFile = layout.buildDirectory.file("reports/index-usage.md")
 * }
 * </pre>
 */
@DisableCachingByDefault(because = "Reads live database state")
public abstract class ReportIndexUsageTask extends AbstractDbTask<ReportIndexUsageCommand>
		implements OptionalDataSourceTaskProperty {

	public ReportIndexUsageTask() {
		getMinObservationPeriod().convention("P30D");
		getStatementTimeout().convention("PT60S");
		getDataSource().getApplicationName().convention("sqlapp-" + getName());
		// The database is an input that Gradle cannot see.
		getOutputs().upToDateWhen(task -> false);
	}

	public void call(final Action<ReportIndexUsageTask> action) {
		action.execute(this);
	}

	/** Schema names or {@code *} patterns; every user schema when empty. */
	@Input
	public abstract ListProperty<String> getSchemas();

	/**
	 * Names or {@code *} patterns of {@code schema.table} or
	 * {@code schema.table.index} to leave out.
	 */
	@Input
	public abstract ListProperty<String> getExcludeObjects();

	/**
	 * ISO-8601 period that the counters must cover before an index without reads is
	 * called unused; {@code P30D} by default.
	 */
	@Input
	public abstract Property<String> getMinObservationPeriod();

	/** ISO-8601 timeout of each catalog query; {@code PT60S} by default. */
	@Input
	public abstract Property<String> getStatementTimeout();

	/** JSON report. */
	@OutputFile
	@Optional
	public abstract RegularFileProperty getReportFile();

	/** Markdown report. */
	@OutputFile
	@Optional
	public abstract RegularFileProperty getMarkdownReportFile();

	@Override
	protected ReportIndexUsageCommand createCommand() {
		return new ReportIndexUsageCommand();
	}

	@Override
	protected void beforeRun(final ReportIndexUsageCommand command) {
		command.setSchemas(getSchemas().get());
		command.setExcludeObjects(getExcludeObjects().get());
		command.setMinObservationPeriod(Duration.parse(getMinObservationPeriod().get().trim()));
		command.setStatementTimeout(Duration.parse(getStatementTimeout().get().trim()));
		if (getReportFile().isPresent()) {
			command.setReportFile(getReportFile().get().getAsFile());
		}
		if (getMarkdownReportFile().isPresent()) {
			command.setMarkdownReportFile(getMarkdownReportFile().get().getAsFile());
		}
	}
}
