/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.command.diagnostics;

import java.io.File;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;

import dev.sqlapp.data.db.command.AbstractDataSourceCommand;
import dev.sqlapp.data.db.command.exceptions.CommandException;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.indexusage.IndexUsageAnalysis;
import dev.sqlapp.data.db.indexusage.IndexUsageOptions;
import dev.sqlapp.data.db.indexusage.IndexUsageReport;
import dev.sqlapp.data.diagnostics.DiagnosticConfigurationException;

import lombok.Getter;
import lombok.Setter;

/**
 * Reports indexes of a live database that may not be needed: duplicates, indexes
 * covered by a longer one, and indexes without reads. Only catalog views and
 * statistics are read. Candidates never fail the command, and no statement that
 * drops an index is written.
 * <p>
 * Only the {@link #getDataSource() data source} is required.
 * </p>
 */
@Getter
@Setter
public class ReportIndexUsageCommand extends AbstractDataSourceCommand {
	/** Schema names or {@code *} patterns; empty for every user schema. */
	private List<String> schemas = List.of();
	/**
	 * Names or {@code *} patterns of {@code schema.table} or
	 * {@code schema.table.index} to leave out.
	 */
	private List<String> excludeObjects = List.of();
	/** Period that the counters must cover before an index is called unused. */
	private Duration minObservationPeriod = IndexUsageOptions.DEFAULT_MIN_OBSERVATION_PERIOD;
	/** Timeout of each catalog query. */
	private Duration statementTimeout = IndexUsageOptions.DEFAULT_STATEMENT_TIMEOUT;
	/** JSON report to write, or {@code null}. */
	private File reportFile;
	/** Markdown report to write, or {@code null}. */
	private File markdownReportFile;

	/** Report of the last completed run, or {@code null}. */
	private IndexUsageReport report;

	@Override
	protected void doRun() {
		report = null;
		final IndexUsageOptions options;
		try {
			DiagnoseDdlRiskCommand.checkOutputFiles(Set.of(),
					DiagnoseDdlRiskCommand.outputs(reportFile, markdownReportFile, null));
			options = new IndexUsageOptions(schemas, excludeObjects, minObservationPeriod, statementTimeout);
		} catch (final DiagnosticConfigurationException e) {
			throw new CommandException("Invalid index usage report setting: " + e.getMessage(), e);
		}
		if (getDataSource() == null) {
			throw new CommandException("dataSource is required.");
		}
		final IndexUsageReport[] read = new IndexUsageReport[1];
		executeNoTranAndClose(getDataSource(), connection -> {
			final Dialect dialect = DialectResolver.getInstance().getDialect(connection);
			read[0] = IndexUsageAnalysis.report(connection, dialect, options);
			if (read[0] == null) {
				throw new CommandException("The index usage report is not supported for dialect: " + dialect);
			}
		});
		final Instant generatedAt = Instant.now();
		if (reportFile != null) {
			DiagnoseDdlRiskCommand.write(reportFile, IndexUsageReportWriter.toJson(read[0], generatedAt));
		}
		if (markdownReportFile != null) {
			DiagnoseDdlRiskCommand.write(markdownReportFile, IndexUsageReportWriter.toMarkdown(read[0]));
		}
		info(IndexUsageReportWriter.toText(read[0]));
		report = read[0];
	}
}
