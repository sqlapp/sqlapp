/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.gradle.plugins;

import java.time.Duration;
import java.util.Locale;

import javax.inject.Inject;

import org.gradle.api.Action;
import org.gradle.api.file.ProjectLayout;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.Optional;
import org.gradle.api.tasks.OutputFile;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.options.Option;
import org.gradle.work.DisableCachingByDefault;

import dev.sqlapp.data.db.command.slowquery.ReportSlowQueriesCommand;
import dev.sqlapp.data.db.slowquery.SlowQueryComparisonOptions;
import dev.sqlapp.data.db.slowquery.SlowQueryReadOptions;
import dev.sqlapp.data.db.slowquery.StatementTextMode;
import dev.sqlapp.gradle.plugins.properties.OptionalDataSourceTaskProperty;

/**
 * Reads statement execution statistics from the database and writes a JSON
 * and/or HTML slow query report, optionally comparing against an earlier
 * baseline JSON report.
 *
 * <pre>
 * reportSlowQueries {
 *     dataSource { ... }
 *     reportFile = layout.buildDirectory.file("reports/slow-queries.json")
 *     htmlReportFile = layout.buildDirectory.file("reports/slow-queries.html")
 *     // schemaFile = file("schema.xml")
 *     // baselineReportFile = file("reports/baseline.json")
 *     // failOnRegression = true
 * }
 * </pre>
 */
@DisableCachingByDefault(because = "Reads live database statistics")
public abstract class ReportSlowQueriesTask extends AbstractDbTask<ReportSlowQueriesCommand>
		implements OptionalDataSourceTaskProperty {

	@Inject
	protected abstract ProjectLayout getProjectLayout();

	public ReportSlowQueriesTask() {
		getLimit().convention(20);
		getMaxStatements().convention(SlowQueryReadOptions.DEFAULT_MAX_STATEMENTS);
		getStatementText().convention(StatementTextMode.MASKED.name());
		getStatementTimeout().convention("PT60S");
		getRegressionRatio().convention(SlowQueryComparisonOptions.DEFAULT_REGRESSION_RATIO);
		getRegressionMinExecutions().convention(SlowQueryComparisonOptions.DEFAULT_REGRESSION_MIN_EXECUTIONS);
		getRegressionMinTotalTime().convention("PT1S");
		getFailOnRegression().convention(false);
		getDataSource().getApplicationName().convention("sqlapp-" + getName());
	}

	public void call(Action<ReportSlowQueriesTask> action) {
		action.execute(this);
	}

	/** JSON report file to write. At least one of {@code reportFile} or {@code htmlReportFile} is required. */
	@OutputFile
	@Optional
	public abstract RegularFileProperty getReportFile();

	/** HTML report file to write. */
	@OutputFile
	@Optional
	public abstract RegularFileProperty getHtmlReportFile();

	/**
	 * Optional Schema XML of the database, to show the row counts, indexes and
	 * partition keys of the tables that the statements use.
	 */
	@InputFile
	@Optional
	@PathSensitive(PathSensitivity.RELATIVE)
	public abstract RegularFileProperty getSchemaFile();

	/** Optional earlier JSON report to compare against. */
	@InputFile
	@Optional
	@PathSensitive(PathSensitivity.RELATIVE)
	public abstract RegularFileProperty getBaselineReportFile();

	/** Statements shown for each ranking in the HTML report and console output. */
	@Input
	public abstract Property<Integer> getLimit();

	/**
	 * ISO-8601 duration before now for interval sources (SQL Server Query Store,
	 * default {@code PT24H}). Leave unset for cumulative sources (PostgreSQL).
	 */
	@Input
	@Optional
	public abstract Property<String> getWindow();

	/** Maximum statements kept in the JSON report, ordered by total time. */
	@Input
	public abstract Property<Integer> getMaxStatements();

	/** {@code MASKED} (default) or {@code NONE}. Literals are never output. */
	@Input
	public abstract Property<String> getStatementText();

	/** ISO-8601 duration timeout for each catalog query (default {@code PT60S}). */
	@Input
	public abstract Property<String> getStatementTimeout();

	/** Mean time ratio threshold for regression detection (default {@code 1.5}). */
	@Input
	public abstract Property<Double> getRegressionRatio();

	/** Minimum executions required on both baseline and current sides (default {@code 10}). */
	@Input
	public abstract Property<Long> getRegressionMinExecutions();

	/** ISO-8601 minimum current total time for regression detection (default {@code PT1S}). */
	@Input
	public abstract Property<String> getRegressionMinTotalTime();

	/** Fail the task after writing reports if any regression is detected (default {@code false}). */
	@Input
	public abstract Property<Boolean> getFailOnRegression();

	@Option(option = "report-file", description = "JSON slow query report file to write")
	public void setReportFileOption(String path) {
		getReportFile().set(getProjectLayout().getProjectDirectory().file(path));
	}

	@Option(option = "html-report-file", description = "HTML slow query report file to write")
	public void setHtmlReportFileOption(String path) {
		getHtmlReportFile().set(getProjectLayout().getProjectDirectory().file(path));
	}

	@Option(option = "schema-file", description = "Schema XML of the database, to show the tables that statements use")
	public void setSchemaFileOption(String path) {
		getSchemaFile().set(getProjectLayout().getProjectDirectory().file(path));
	}

	@Option(option = "baseline-report-file", description = "Earlier JSON slow query report file to compare against")
	public void setBaselineReportFileOption(String path) {
		getBaselineReportFile().set(getProjectLayout().getProjectDirectory().file(path));
	}

	@Option(option = "limit", description = "Statements shown per ranking in HTML and console output")
	public void setLimitOption(String value) {
		getLimit().set(Integer.parseInt(value.trim()));
	}

	@Option(option = "window", description = "ISO-8601 period before now for interval sources (e.g. PT24H)")
	public void setWindowOption(String value) {
		getWindow().set(value);
	}

	@Option(option = "max-statements", description = "Maximum statements kept in the JSON report")
	public void setMaxStatementsOption(String value) {
		getMaxStatements().set(Integer.parseInt(value.trim()));
	}

	@Option(option = "statement-text", description = "Statement text mode: MASKED or NONE")
	public void setStatementTextOption(String value) {
		getStatementText().set(value);
	}

	@Option(option = "statement-timeout", description = "ISO-8601 timeout for each catalog query (e.g. PT60S)")
	public void setStatementTimeoutOption(String value) {
		getStatementTimeout().set(value);
	}

	@Option(option = "regression-ratio", description = "Mean time ratio threshold (default 1.5)")
	public void setRegressionRatioOption(String value) {
		getRegressionRatio().set(Double.parseDouble(value.trim()));
	}

	@Option(option = "regression-min-executions", description = "Minimum executions on both sides (default 10)")
	public void setRegressionMinExecutionsOption(String value) {
		getRegressionMinExecutions().set(Long.parseLong(value.trim()));
	}

	@Option(option = "regression-min-total-time", description = "ISO-8601 minimum current total time (default PT1S)")
	public void setRegressionMinTotalTimeOption(String value) {
		getRegressionMinTotalTime().set(value);
	}

	@Option(option = "fail-on-regression", description = "Fail after writing reports when regressions are detected")
	public void setFailOnRegressionOption(boolean value) {
		getFailOnRegression().set(value);
	}

	@Override
	protected ReportSlowQueriesCommand createCommand() {
		return new ReportSlowQueriesCommand();
	}

	@Override
	protected void beforeRun(ReportSlowQueriesCommand command) {
		if (getReportFile().isPresent()) {
			command.setReportFile(getReportFile().get().getAsFile());
		}
		if (getHtmlReportFile().isPresent()) {
			command.setHtmlReportFile(getHtmlReportFile().get().getAsFile());
		}
		if (getSchemaFile().isPresent()) {
			command.setSchemaFile(getSchemaFile().get().getAsFile());
		}
		if (getBaselineReportFile().isPresent()) {
			command.setBaselineReportFile(getBaselineReportFile().get().getAsFile());
		}
		command.setLimit(getLimit().get());
		if (getWindow().isPresent()) {
			command.setWindow(Duration.parse(getWindow().get().trim()));
		}
		command.setMaxStatements(getMaxStatements().get());
		String textMode = getStatementText().get().trim().toUpperCase(Locale.ROOT);
		try {
			command.setStatementText(StatementTextMode.valueOf(textMode));
		} catch (IllegalArgumentException e) {
			throw new IllegalArgumentException(
					"Unsupported statementText value '" + getStatementText().get() + "'. Allowed values: MASKED, NONE.",
					e);
		}
		command.setStatementTimeout(Duration.parse(getStatementTimeout().get().trim()));
		command.setRegressionRatio(getRegressionRatio().get());
		command.setRegressionMinExecutions(getRegressionMinExecutions().get());
		command.setRegressionMinTotalTime(Duration.parse(getRegressionMinTotalTime().get().trim()));
		command.setFailOnRegression(getFailOnRegression().get());
	}
}
