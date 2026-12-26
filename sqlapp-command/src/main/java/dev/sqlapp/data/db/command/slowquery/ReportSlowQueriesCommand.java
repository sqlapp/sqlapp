/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.command.slowquery;

import java.io.File;
import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.util.Locale;

import dev.sqlapp.data.db.command.AbstractDataSourceCommand;
import dev.sqlapp.data.db.command.exceptions.CommandException;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.slowquery.SlowQueryException;
import dev.sqlapp.data.db.slowquery.SlowQueryReadOptions;
import dev.sqlapp.data.db.slowquery.SlowQueryReader;
import dev.sqlapp.data.db.slowquery.SlowQueryReport;
import dev.sqlapp.data.db.slowquery.SlowQueryStatement;
import dev.sqlapp.data.db.slowquery.StatementTextMode;
import lombok.Getter;
import lombok.Setter;

/**
 * Reads statement statistics already collected by the database and writes a
 * JSON and/or HTML slow query report. Never changes server configuration,
 * resets statistics or executes reported statements.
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

	/** Last report produced by {@link #run()}. */
	private SlowQueryReport report;

	@Override
	protected void doRun() {
		validate();
		SlowQueryReadOptions options = new SlowQueryReadOptions(window, maxStatements, statementText, statementTimeout);
		SlowQueryReport result;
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
		} catch (SlowQueryException e) {
			throw new CommandException(e.getMessage(), e);
		} catch (SQLException e) {
			throw new CommandException("Failed to read slow query statistics: " + e.getMessage(), e);
		}
		this.report = result;

		try {
			if (reportFile != null) {
				SlowQueryReportJsonWriter.write(result, reportFile);
			}
			if (htmlReportFile != null) {
				SlowQueryReportHtmlWriter.write(result, htmlReportFile, limit);
			}
		} catch (IOException e) {
			throw new CommandException("Failed to write slow query report: " + e.getMessage(), e);
		}
		logSummary(result);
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
		if (statementTimeout == null || statementTimeout.isZero() || statementTimeout.isNegative()) {
			throw new CommandException("statementTimeout must be positive: " + statementTimeout);
		}
		if (window != null && (window.isZero() || window.isNegative())) {
			throw new CommandException("window must be positive: " + window);
		}
	}

	String formatSummary(SlowQueryReport r) {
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

	private void logSummary(SlowQueryReport r) {
		info(formatSummary(r));
	}

	private static String singleLinePreview(String text, int maxLen) {
		String compact = text.replaceAll("\\s+", " ").trim();
		if (compact.length() <= maxLen) {
			return compact;
		}
		return compact.substring(0, maxLen) + "...";
	}
}
