/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.command.slowquery;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;

import dev.sqlapp.data.db.command.AbstractDataSourceCommand;
import dev.sqlapp.data.db.command.exceptions.CommandException;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.maintenance.DatabaseIdentity;
import dev.sqlapp.data.db.slowquery.SlowQueryAggregation;
import dev.sqlapp.data.db.slowquery.SlowQueryComparator;
import dev.sqlapp.data.db.slowquery.SlowQueryComparison;
import dev.sqlapp.data.db.slowquery.SlowQueryComparisonOptions;
import dev.sqlapp.data.db.slowquery.SlowQueryException;
import dev.sqlapp.data.db.slowquery.SlowQueryReadOptions;
import dev.sqlapp.data.db.slowquery.SlowQueryReader;
import dev.sqlapp.data.db.slowquery.SlowQueryReport;
import dev.sqlapp.data.db.slowquery.SlowQuerySchemaContext;
import dev.sqlapp.data.db.slowquery.SlowQueryStatement;
import dev.sqlapp.data.db.slowquery.SlowQueryStatementComparison;
import dev.sqlapp.data.db.slowquery.StatementComparisonStatus;
import dev.sqlapp.data.db.slowquery.StatementTextMode;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.DbCommonObject;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.SchemaCollection;
import dev.sqlapp.data.schemas.SchemaUtils;
import lombok.Getter;
import lombok.Setter;

/**
 * Reads statement statistics already collected by the database and writes a
 * JSON and/or HTML slow query report, optionally comparing against an earlier
 * baseline JSON report. Never changes server configuration, resets statistics
 * or executes reported statements.
 */
@Getter
@Setter
public class ReportSlowQueriesCommand extends AbstractDataSourceCommand {

	/** JSON report file to write, or {@code null}. */
	private File reportFile;
	/** HTML report file to write, or {@code null}. */
	private File htmlReportFile;
	/** Statements shown for each ranking in HTML and console output. */
	private int limit = 20;
	/**
	 * Period before now for interval sources (Query Store). Leave {@code null} for
	 * cumulative sources (PostgreSQL); setting it for a cumulative source fails.
	 */
	private Duration window;
	/** Maximum statements kept in the JSON report, ordered by total time. */
	private int maxStatements = SlowQueryReadOptions.DEFAULT_MAX_STATEMENTS;
	/** Controls masked SQL text output; never outputs raw literals. */
	private StatementTextMode statementText = StatementTextMode.MASKED;
	/** Timeout for each catalog query. */
	private Duration statementTimeout = SlowQueryReadOptions.DEFAULT_STATEMENT_TIMEOUT;

	/**
	 * Optional Schema XML of the database. When set, the reports show the row counts,
	 * indexes and partition keys of the tables that the statements use.
	 */
	private File schemaFile;

	/** Optional earlier JSON report to compare against. */
	private File baselineReportFile;
	/** Mean time ratio threshold ({@code current / baseline >= ratio}). */
	private double regressionRatio = SlowQueryComparisonOptions.DEFAULT_REGRESSION_RATIO;
	/** Minimum executions required on both baseline and current sides. */
	private long regressionMinExecutions = SlowQueryComparisonOptions.DEFAULT_REGRESSION_MIN_EXECUTIONS;
	/** Minimum total time required in the current period. */
	private Duration regressionMinTotalTime = SlowQueryComparisonOptions.DEFAULT_REGRESSION_MIN_TOTAL_TIME;
	/** When {@code true}, fails the command after writing reports if any regression is found. */
	private boolean failOnRegression = false;

	/** Last report produced by {@link #run()}. */
	private SlowQueryReport report;
	/** Last comparison produced by {@link #run()}, or {@code null} when no baseline was given. */
	private SlowQueryComparison comparison;

	/** Tables of the last report, or {@code null} when no {@link #schemaFile} was given. */
	private SlowQuerySchemaContext schemaContext;

	@Override
	protected void doRun() {
		validate();
		Catalog catalog = schemaFile != null ? readCatalog() : null;
		SlowQueryReport baseline = null;
		SlowQueryComparisonOptions comparisonOptions = null;
		if (baselineReportFile != null) {
			baseline = SlowQueryReportJsonReader.read(baselineReportFile);
			comparisonOptions = new SlowQueryComparisonOptions(regressionRatio, regressionMinExecutions,
					regressionMinTotalTime);
		}

		Instant minIntervalStart = (baseline != null && baseline.aggregation() == SlowQueryAggregation.INTERVAL)
				? baseline.periodEnd()
				: null;
		DatabaseIdentity baselineIdentity = baseline != null ? baseline.databaseIdentity() : null;
		SlowQueryReadOptions options = new SlowQueryReadOptions(window, maxStatements, statementText, statementTimeout,
				minIntervalStart, baselineIdentity);

		SlowQueryReport result;
		SlowQueryComparison comp = null;
		if (getDataSource() == null) {
			throw new CommandException("dataSource is required.");
		}
		try (Connection connection = getDataSource().getConnection()) {
			Dialect dialect = getDialect(connection);
			SlowQueryReader reader = dialect.createSlowQueryReader();
			if (reader == null) {
				throw new CommandException("Slow query reporting is not supported for dialect: " + dialect);
			}
			result = reader.read(connection, options);
			if (baseline != null) {
				comp = SlowQueryComparator.compare(baseline, result, comparisonOptions);
			}
		} catch (SlowQueryException e) {
			throw new CommandException(e.getMessage(), e);
		} catch (SQLException e) {
			throw new CommandException("Failed to read slow query statistics: " + e.getMessage(), e);
		}
		this.report = result;
		this.comparison = comp;
		this.schemaContext = catalog != null ? SlowQuerySchemaContext.create(result, catalog) : null;

		try {
			if (reportFile != null) {
				SlowQueryReportJsonWriter.write(result, comp, schemaContext, reportFile);
			}
			if (htmlReportFile != null) {
				SlowQueryReportHtmlWriter.write(result, comp, schemaContext, htmlReportFile, limit);
			}
		} catch (IOException e) {
			throw new CommandException("Failed to write slow query report: " + e.getMessage(), e);
		}
		logSummary(result, comp);

		if (failOnRegression && comp != null && comp.hasRegressions()) {
			throw new CommandException("Slow query regressions detected: " + comp.regressionCount()
					+ " statement(s) reached regression thresholds (ratio>=" + regressionRatio
					+ ", minExecutions>=" + regressionMinExecutions + ", minTotalTime>=" + regressionMinTotalTime
					+ ").");
		}
	}

	private void validate() {
		if (reportFile == null && htmlReportFile == null) {
			throw new CommandException("At least one of reportFile or htmlReportFile must be specified.");
		}
		if (limit < 1) {
			throw new CommandException("limit must be at least 1: " + limit);
		}
		if (maxStatements < 1) {
			throw new CommandException("maxStatements must be at least 1: " + maxStatements);
		}
		if (statementText == null) {
			throw new CommandException("statementText must not be null (MASKED or NONE).");
		}
		if (schemaFile != null && statementText == StatementTextMode.NONE) {
			throw new CommandException(
					"schemaFile needs statementText=MASKED, because the tables are found in the statement text.");
		}
		if (statementTimeout == null || statementTimeout.isZero() || statementTimeout.isNegative()) {
			throw new CommandException("statementTimeout must be positive: " + statementTimeout);
		}
		if (window != null && (window.isZero() || window.isNegative())) {
			throw new CommandException("window must be positive: " + window);
		}
		if (failOnRegression && baselineReportFile == null) {
			throw new CommandException("failOnRegression requires baselineReportFile.");
		}
		rejectOverwritingBaseline(reportFile, "reportFile");
		rejectOverwritingBaseline(htmlReportFile, "htmlReportFile");
		if (Double.isNaN(regressionRatio) || Double.isInfinite(regressionRatio) || regressionRatio <= 0.0) {
			throw new CommandException("regressionRatio must be finite and positive: " + regressionRatio);
		}
		if (regressionMinExecutions < 1) {
			throw new CommandException("regressionMinExecutions must be at least 1: " + regressionMinExecutions);
		}
		if (regressionMinTotalTime == null || regressionMinTotalTime.isNegative()) {
			throw new CommandException("regressionMinTotalTime must not be negative: " + regressionMinTotalTime);
		}
	}

	/**
	 * An overwritten baseline would make the next run compare against the values
	 * that regressed, so it could pass.
	 */
	private void rejectOverwritingBaseline(File output, String property) {
		if (baselineReportFile == null || output == null) {
			return;
		}
		boolean same;
		try {
			same = baselineReportFile.exists() && output.exists()
					? Files.isSameFile(baselineReportFile.toPath(), output.toPath())
					: baselineReportFile.toPath().toAbsolutePath().normalize()
							.equals(output.toPath().toAbsolutePath().normalize());
		} catch (IOException e) {
			throw new CommandException("Failed to compare " + property + " with baselineReportFile: " + e.getMessage(),
					e);
		}
		if (same) {
			throw new CommandException(property + " must not be the same file as baselineReportFile, because the baseline "
					+ "would be overwritten: " + output);
		}
	}

	private Catalog readCatalog() {
		DbCommonObject<?> object;
		try {
			object = SchemaUtils.readXml(schemaFile);
		} catch (IOException | RuntimeException e) {
			throw new CommandException("schemaFile cannot be read: " + schemaFile + ": " + e.getMessage(), e);
		}
		return switch (object) {
		case Catalog catalog -> catalog;
		case SchemaCollection schemas -> schemas.toCatalog();
		case Schema schema -> schema.toCatalog();
		case null, default -> throw new CommandException(
				"schemaFile must contain a catalog or schemas, for example the output of exportSchemaXml: " + schemaFile);
		};
	}

	/** Shows a wrong or old schema file. */
	private static String formatSchemaContext(SlowQuerySchemaContext context) {
		Set<String> notFound = new TreeSet<>();
		context.statements().forEach(s -> notFound.addAll(s.notFound()));
		return "Tables: " + context.tables().size() + " found in schemaFile, " + notFound.size()
				+ " other names not found (for example system views or temporary tables)" + System.lineSeparator();
	}

	String formatSummary(SlowQueryReport r) {
		return formatSummary(r, null);
	}

	String formatSummary(SlowQueryReport r, SlowQueryComparison comp) {
		StringBuilder sb = new StringBuilder();
		String nl = System.lineSeparator();
		sb.append("Slow query report: ").append(r.databaseProduct()).append(" (").append(r.source()).append(", ")
				.append(r.aggregation()).append(")").append(nl);
		sb.append("Period: ").append(r.periodStart() != null ? r.periodStart() : "unknown").append(" .. ")
				.append(r.periodEnd()).append(nl);
		if (!r.complete()) {
			sb.append("WARNING: Incomplete report:").append(nl);
			for (String reason : r.incompleteReasons()) {
				sb.append("  - ").append(reason).append(nl);
			}
		}
		if (r.truncated()) {
			sb.append("NOTE: Truncated to top ").append(r.statements().size()).append(" of ")
					.append(r.totalStatementCount()).append(" statements by total time.").append(nl);
		}
		if (comp != null) {
			sb.append("Comparison: regressions=").append(comp.regressionCount()).append(", belowMinimum=")
					.append(comp.belowMinimumCount()).append(", notComparable=").append(comp.notComparableCount())
					.append(", onlyInCurrent=").append(comp.onlyInCurrentCount()).append(", onlyInBaseline=")
					.append(comp.onlyInBaselineCount()).append(nl);
			for (String warning : comp.warnings()) {
				sb.append("  WARNING: ").append(warning).append(nl);
			}
			int shownReg = 0;
			for (SlowQueryStatementComparison sc : comp.statements()) {
				if (sc.status() != StatementComparisonStatus.REGRESSION) {
					continue;
				}
				if (shownReg >= limit) {
					break;
				}
				shownReg++;
				String preview = sc.maskedText() != null ? singleLinePreview(sc.maskedText(), 100)
						: "[" + sc.textStatus().name() + "]";
				sb.append(String.format(Locale.ROOT,
						"  REGRESSION %d. id=%s ratio=%.2fx mean=%.2fms->%.2fms calls=%d->%d %s", shownReg,
						sc.identifier(), sc.meanTimeRatio(), sc.baselineMeanTimeMs(), sc.currentMeanTimeMs(),
						sc.baselineExecutions(), sc.currentExecutions(), preview)).append(nl);
			}
		}
		int shown = Math.min(limit, r.statements().size());
		sb.append("Statements: ").append(r.statements().size()).append(" (showing top ").append(shown)
				.append(" by total time)").append(nl);
		for (int i = 0; i < shown; i++) {
			SlowQueryStatement s = r.statements().get(i);
			String preview = s.maskedText() != null ? singleLinePreview(s.maskedText(), 120)
					: "[" + s.textStatus().name() + "]";
			sb.append(String.format(Locale.ROOT, "  %d. id=%s calls=%d total=%.2fms mean=%.2fms %s", i + 1,
					s.identifier(), s.executions(), s.totalTimeMs(), s.meanTimeMs(), preview)).append(nl);
		}
		return sb.toString();
	}

	private void logSummary(SlowQueryReport r, SlowQueryComparison comp) {
		info(formatSummary(r, comp) + (schemaContext != null ? formatSchemaContext(schemaContext) : ""));
	}

	private static String singleLinePreview(String text, int maxLen) {
		String compact = text.replaceAll("\\s+", " ").trim();
		if (compact.length() <= maxLen) {
			return compact;
		}
		return compact.substring(0, maxLen) + "...";
	}
}
