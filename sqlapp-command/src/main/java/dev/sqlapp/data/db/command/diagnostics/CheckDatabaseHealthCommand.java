/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.command.diagnostics;

import java.io.File;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;

import dev.sqlapp.data.db.command.AbstractDataSourceCommand;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.health.DatabaseHealthCheck;
import dev.sqlapp.data.db.health.HealthCheckOptions;
import dev.sqlapp.data.db.health.HealthCheckResult;
import dev.sqlapp.data.diagnostics.DiagnosticConfigurationException;
import dev.sqlapp.data.diagnostics.DiagnosticPolicy;
import dev.sqlapp.data.diagnostics.FailureKind;

import lombok.Getter;
import lombok.Setter;

/**
 * Checks a live database for states that tend to become an outage: sequences
 * and identity columns that run out of values, indexes that the database does
 * not use, constraints that are not validated, and transaction ID wraparound. Only catalog views are read; nothing is changed.
 * <p>
 * Only the {@link #getDataSource() data source} is required. The reports are
 * written before the command fails. A failed policy throws a
 * {@link HealthCheckCommandException} of kind {@link FailureKind#POLICY_FAILED}
 * that carries the result. By default the policy also fails on what could not be
 * checked, see {@link HealthCheckOptions#DEFAULT_POLICY}.
 * </p>
 */
@Getter
@Setter
public class CheckDatabaseHealthCommand extends AbstractDataSourceCommand {
	/** Rule IDs to check; empty for every rule that the database supports. */
	private List<String> rules = List.of();
	/** Schema names or {@code *} patterns; empty for every user schema. */
	private List<String> schemas = List.of();
	/**
	 * Names or {@code *} patterns of {@code schema.sequence}, {@code schema.table},
	 * {@code schema.table.index}, {@code schema.table.column} or, for the wraparound
	 * rules, of a database to leave out.
	 */
	private List<String> excludeObjects = List.of();
	/** Usage in percent from which a sequence is a warning. */
	private BigDecimal warnAtPercent = HealthCheckOptions.DEFAULT_WARN_AT_PERCENT;
	/** Usage in percent from which a sequence is an error. */
	private BigDecimal errorAtPercent = HealthCheckOptions.DEFAULT_ERROR_AT_PERCENT;
	/** Used transaction IDs in percent from which a database is a warning. */
	private BigDecimal wraparoundWarnAtPercent = HealthCheckOptions.DEFAULT_WRAPAROUND_WARN_AT_PERCENT;
	/** Used transaction IDs in percent from which a database is an error. */
	private BigDecimal wraparoundErrorAtPercent = HealthCheckOptions.DEFAULT_WRAPAROUND_ERROR_AT_PERCENT;
	/** Timeout of each catalog query. */
	private Duration statementTimeout = HealthCheckOptions.DEFAULT_STATEMENT_TIMEOUT;
	/** YAML policy file with the keys of {@code policy} at its root. */
	private File policyFile;
	/** INFO, WARNING, ERROR or NONE; conflicts with the same policy setting. */
	private String failOnSeverity;
	/**
	 * Fails on what could not be checked, {@code true} when neither this nor the
	 * policy sets it; conflicts with the same policy setting.
	 */
	private Boolean failOnIndeterminate;
	/** JSON report to write, or {@code null}. */
	private File reportFile;
	/** Markdown report to write, or {@code null}. */
	private File markdownReportFile;

	/** Result of the last completed run, or {@code null}. */
	private HealthCheckResult result;

	@Override
	protected void doRun() {
		result = null;
		final Instant generatedAt = Instant.now();
		String stage = "configuration";
		boolean outputsChecked = false;
		try {
			DiagnoseDdlRiskCommand.checkOutputFiles(
					policyFile == null ? Set.of() : Set.<Path>of(DiagnoseDdlRiskCommand.normalize(policyFile)),
					DiagnoseDdlRiskCommand.outputs(reportFile, markdownReportFile, null));
			outputsChecked = true;
			if (getDataSource() == null) {
				throw new DiagnosticConfigurationException("Set the data source of the database to check.");
			}
			final HealthCheckOptions options = new HealthCheckOptions(rules, schemas, excludeObjects, warnAtPercent,
					errorAtPercent, wraparoundWarnAtPercent, wraparoundErrorAtPercent, statementTimeout, policy());
			stage = "check";
			final HealthCheckResult[] checked = new HealthCheckResult[1];
			executeNoTranAndClose(getDataSource(), connection -> checked[0] = DatabaseHealthCheck.check(connection,
					DialectResolver.getInstance().getDialect(connection), options));
			stage = "report";
			if (reportFile != null) {
				DiagnoseDdlRiskCommand.write(reportFile, HealthCheckReport.toJson(checked[0], generatedAt));
			}
			if (markdownReportFile != null) {
				DiagnoseDdlRiskCommand.write(markdownReportFile, HealthCheckReport.toMarkdown(checked[0]));
			}
			info(HealthCheckReport.toText(checked[0]));
			result = checked[0];
		} catch (final DiagnosticConfigurationException e) {
			throw failure(FailureKind.CONFIGURATION_ERROR, stage, e, outputsChecked, generatedAt);
		} catch (final DdlRiskFileException e) {
			throw failure("report".equals(stage) ? FailureKind.IO_ERROR : FailureKind.INPUT_ERROR, stage, e,
					outputsChecked, generatedAt);
		} catch (final RuntimeException e) {
			throw failure("check".equals(stage) ? FailureKind.DATABASE_ERROR : FailureKind.INTERNAL_ERROR, stage, e,
					outputsChecked, generatedAt);
		}
		if (!result.policyPassed()) {
			throw new HealthCheckCommandException(FailureKind.POLICY_FAILED,
					"Database health policy failed: " + String.join("; ", result.policyResult().reasons()), result,
					null);
		}
	}

	private DiagnosticPolicy policy() {
		DiagnosticPolicy policy = HealthCheckOptions.DEFAULT_POLICY;
		if (policyFile != null) {
			final DdlRiskConfigurationFile.PolicySettings file = DdlRiskConfigurationFile.readPolicy(policyFile);
			if (failOnSeverity != null && file.failOnSeveritySet()) {
				throw new DiagnosticConfigurationException(
						"failOnSeverity is set both in policyFile and on the command; set it once.");
			}
			if (failOnIndeterminate != null && file.failOnIndeterminateSet()) {
				throw new DiagnosticConfigurationException(
						"failOnIndeterminate is set both in policyFile and on the command; set it once.");
			}
			policy = new DiagnosticPolicy(file.policy().failOnSeverity(),
					file.failOnIndeterminateSet() ? file.policy().failOnIndeterminate() : policy.failOnIndeterminate(),
					file.policy().ruleSeverities(), file.policy().suppressions());
		}
		return new DiagnosticPolicy(
				failOnSeverity != null ? DdlRiskConfigurationFile.threshold(failOnSeverity) : policy.failOnSeverity(),
				failOnIndeterminate != null ? failOnIndeterminate : policy.failOnIndeterminate(),
				policy.ruleSeverities(), policy.suppressions());
	}

	private HealthCheckCommandException failure(final FailureKind kind, final String stage, final RuntimeException e,
			final boolean outputsChecked, final Instant generatedAt) {
		final HealthCheckCommandException failure = new HealthCheckCommandException(kind,
				"Database health check failed (" + kind + ", " + stage + "): " + e.getMessage(), null, e);
		if (reportFile != null && outputsChecked && kind != FailureKind.IO_ERROR) {
			try {
				DiagnoseDdlRiskCommand.write(reportFile,
						HealthCheckReport.failureJson(kind, stage, e.getMessage(), generatedAt));
			} catch (final RuntimeException writeFailure) {
				failure.addSuppressed(writeFailure);
			}
		}
		return failure;
	}
}
