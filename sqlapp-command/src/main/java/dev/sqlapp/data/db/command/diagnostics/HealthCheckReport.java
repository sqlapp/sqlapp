/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.command.diagnostics;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import dev.sqlapp.data.db.health.HealthCheckResult;
import dev.sqlapp.data.db.health.HealthCheckRules;
import dev.sqlapp.data.db.health.HealthRuleCoverage;
import dev.sqlapp.data.diagnostics.ConfigurationDiagnostic;
import dev.sqlapp.data.diagnostics.DiagnosticFinding;
import dev.sqlapp.data.diagnostics.DiagnosticRule;
import dev.sqlapp.data.diagnostics.DiagnosticSeverity;
import dev.sqlapp.data.diagnostics.ExecutionStatus;
import dev.sqlapp.data.diagnostics.FailureKind;
import dev.sqlapp.data.diagnostics.RuleEvaluation;

/**
 * JSON, Markdown and console forms of a database health check. The JSON report
 * uses the envelope and fingerprint rules of {@link DdlRiskReport}. The
 * connection URL and credentials are never recorded.
 */
public final class HealthCheckReport {
	/** Artifact type of the JSON report. */
	public static final String ARTIFACT_TYPE = "sqlapp.database-health-report";
	/** Current JSON format version. */
	public static final int FORMAT_VERSION = 1;
	/** Statement printed in every form of the report. */
	public static final String NOTICE = "This report is not a guarantee that the database is healthy. It lists what "
			+ "the rules found in the catalog at the time of the check, and what they could not check.";

	private HealthCheckReport() {
	}

	// ------------------------------------------------------------------ JSON

	public static String toJson(final HealthCheckResult result, final Instant generatedAt) {
		return DdlRiskReport.write(toMap(result, generatedAt));
	}

	/** Report of a run that failed before the check completed. */
	public static String failureJson(final FailureKind kind, final String stage, final String message,
			final Instant generatedAt) {
		final Map<String, Object> map = envelope(generatedAt);
		map.put("execution", DdlRiskReport.execution(ExecutionStatus.FAILED, kind, stage, message));
		map.put("policyPassed", null);
		return DdlRiskReport.write(DdlRiskReport.withFingerprint(map));
	}

	public static Map<String, Object> toMap(final HealthCheckResult result, final Instant generatedAt) {
		final Map<String, Object> map = envelope(generatedAt);
		map.put("execution", DdlRiskReport.execution(ExecutionStatus.COMPLETED,
				result.policyPassed() ? null : FailureKind.POLICY_FAILED, null, null));
		map.put("policyPassed", result.policyPassed());
		map.put("policyReasons", result.policyResult().reasons());
		final Map<String, Object> database = new LinkedHashMap<>();
		database.put("product", result.productName());
		database.put("version", result.productVersion());
		database.put("name", result.databaseName());
		map.put("database", database);
		map.put("ruleset", ruleset());
		final Map<String, Object> settings = new LinkedHashMap<>();
		settings.put("rules", result.options().rules());
		settings.put("schemas", result.options().schemas());
		settings.put("excludeObjects", result.options().excludeObjects());
		settings.put("warnAtPercent", result.options().warnAtPercent().toPlainString());
		settings.put("errorAtPercent", result.options().errorAtPercent().toPlainString());
		settings.put("wraparoundWarnAtPercent", result.options().wraparoundWarnAtPercent().toPlainString());
		settings.put("wraparoundErrorAtPercent", result.options().wraparoundErrorAtPercent().toPlainString());
		settings.put("statementTimeout", result.options().statementTimeout().toString());
		map.put("settings", settings);
		map.put("policy", DdlRiskReport.policy(result.options().policy()));
		final Map<String, Object> summary = new LinkedHashMap<>();
		summary.put("findings", result.findings().size());
		final Map<String, Object> severities = new LinkedHashMap<>();
		for (final DiagnosticSeverity severity : DiagnosticSeverity.values()) {
			severities.put(severity.name(), result.unsuppressed(severity));
		}
		summary.put("unsuppressedFindingsBySeverity", severities);
		summary.put("suppressedFindings", result.suppressed());
		summary.put("indeterminate", result.indeterminate().size());
		summary.put("configurationDiagnostics", result.configurationDiagnostics().size());
		map.put("summary", summary);
		final List<Object> coverage = new ArrayList<>();
		for (final HealthRuleCoverage item : result.coverage()) {
			final Map<String, Object> value = new LinkedHashMap<>();
			value.put("ruleId", item.ruleId());
			value.put("status", item.status().name());
			value.put("checkedObjects", item.checkedObjects());
			value.put("excludedObjects", item.excludedObjects());
			value.put("sources", item.sources());
			value.put("incompleteReason", item.incompleteReason());
			coverage.add(value);
		}
		map.put("coverage", coverage);
		final List<Object> findings = new ArrayList<>();
		final Set<String> suggestedIds = suppressionIds(result);
		for (final DiagnosticFinding finding : result.findings()) {
			final Map<String, Object> value = new LinkedHashMap<>();
			value.put("findingId", finding.id());
			value.put("ruleId", finding.ruleId());
			value.put("subjectId", finding.changeId());
			value.put("target", DdlRiskReport.target(finding.target()));
			value.put("defaultSeverity", finding.defaultSeverity().name());
			value.put("effectiveSeverity", finding.effectiveSeverity().name());
			value.put("evidence", finding.evidence().name());
			value.put("reason", finding.reason());
			value.put("action", finding.action());
			value.put("facts", new TreeMap<>(finding.provenance()));
			value.put("suppressed", finding.isSuppressed());
			value.put("suppressionId", finding.isSuppressed() ? finding.suppression().id() : null);
			value.put("suppressionReason", finding.isSuppressed() ? finding.suppression().reason() : null);
			value.put("suppressionSnippet",
					finding.isSuppressed() ? null : DdlRiskReport.suppressionYaml(finding, suggestedIds));
			findings.add(value);
		}
		map.put("findings", findings);
		final List<Object> indeterminate = new ArrayList<>();
		for (final RuleEvaluation evaluation : result.indeterminate()) {
			final Map<String, Object> value = new LinkedHashMap<>();
			value.put("ruleId", evaluation.ruleId());
			value.put("subjectId", evaluation.changeId());
			value.put("target", DdlRiskReport.target(result.subjects().get(evaluation.changeId())));
			value.put("note", evaluation.note());
			indeterminate.add(value);
		}
		map.put("indeterminate", indeterminate);
		final List<Object> diagnostics = new ArrayList<>();
		for (final ConfigurationDiagnostic diagnostic : result.configurationDiagnostics()) {
			final Map<String, Object> value = new LinkedHashMap<>();
			value.put("code", diagnostic.code());
			value.put("severity", diagnostic.severity().name());
			value.put("message", diagnostic.message());
			value.put("suppressionId", diagnostic.suppressionId());
			diagnostics.add(value);
		}
		map.put("configurationDiagnostics", diagnostics);
		return DdlRiskReport.withFingerprint(map);
	}

	private static Map<String, Object> envelope(final Instant generatedAt) {
		final Map<String, Object> map = new LinkedHashMap<>();
		map.put("artifactType", ARTIFACT_TYPE);
		map.put("formatVersion", FORMAT_VERSION);
		map.put("generatedAt", generatedAt.toString());
		map.put("producerVersion", DdlRiskReport.producerVersion());
		map.put("notice", NOTICE);
		return map;
	}

	private static Map<String, Object> ruleset() {
		final Map<String, Object> map = new LinkedHashMap<>();
		map.put("id", HealthCheckRules.RULESET_ID);
		map.put("version", HealthCheckRules.RULESET_VERSION);
		final List<Object> rules = new ArrayList<>();
		for (final DiagnosticRule rule : HealthCheckRules.ALL) {
			final Map<String, Object> item = new LinkedHashMap<>();
			item.put("id", rule.id());
			item.put("version", rule.version());
			item.put("defaultSeverity", rule.defaultSeverity().name());
			item.put("title", rule.title());
			rules.add(item);
		}
		map.put("rules", rules);
		return map;
	}

	private static Set<String> suppressionIds(final HealthCheckResult result) {
		final Set<String> ids = new HashSet<>();
		result.options().policy().suppressions().forEach(suppression -> ids.add(suppression.id()));
		return ids;
	}

	// ------------------------------------------------------------------ text

	/** Console summary. */
	public static String toText(final HealthCheckResult result) {
		final String nl = System.lineSeparator();
		final StringBuilder text = new StringBuilder();
		text.append("Database health check (").append(HealthCheckRules.RULESET_ID).append(" v")
				.append(HealthCheckRules.RULESET_VERSION).append(", ").append(result.productName()).append(' ')
				.append(result.productVersion()).append(')').append(nl);
		text.append("  policy: ").append(result.policyPassed() ? "PASSED" : "FAILED");
		if (!result.policyPassed()) {
			text.append(" - ").append(String.join("; ", result.policyResult().reasons()));
		}
		text.append(nl);
		for (final HealthRuleCoverage item : result.coverage()) {
			text.append("  ").append(item.ruleId()).append(' ').append(item.status()).append(": ")
					.append(HealthCheckRules.get(item.ruleId()).title());
			if (item.status() != HealthRuleCoverage.Status.UNSUPPORTED) {
				text.append(" (checked ").append(item.checkedObjects()).append(", excluded ")
						.append(item.excludedObjects()).append(')');
			}
			text.append(nl);
		}
		text.append("  findings: ").append(result.findings().size()).append(" (error ")
				.append(result.unsuppressed(DiagnosticSeverity.ERROR)).append(", warning ")
				.append(result.unsuppressed(DiagnosticSeverity.WARNING)).append(", info ")
				.append(result.unsuppressed(DiagnosticSeverity.INFO)).append(", suppressed ")
				.append(result.suppressed()).append("), indeterminate ").append(result.indeterminate().size())
				.append(nl);
		for (final DiagnosticFinding finding : result.findings()) {
			text.append("  ").append(finding.isSuppressed() ? "suppressed " : "").append(finding.effectiveSeverity())
					.append(' ').append(finding.ruleId()).append(' ').append(finding.target().displayName())
					.append(": ").append(finding.reason()).append(nl);
		}
		for (final RuleEvaluation evaluation : result.indeterminate()) {
			text.append("  INDETERMINATE ").append(evaluation.ruleId()).append(' ')
					.append(result.subjects().get(evaluation.changeId()).displayName().strip()).append(": ")
					.append(evaluation.note()).append(nl);
		}
		for (final ConfigurationDiagnostic diagnostic : result.configurationDiagnostics()) {
			text.append("  ").append(diagnostic.severity()).append(' ').append(diagnostic.code()).append(": ")
					.append(diagnostic.message()).append(nl);
		}
		return text.append("  ").append(NOTICE).append(nl).toString();
	}

	/** Markdown report for review. */
	public static String toMarkdown(final HealthCheckResult result) {
		final String nl = "\n";
		final StringBuilder md = new StringBuilder();
		md.append("# Database health check").append(nl).append(nl);
		md.append("> ").append(NOTICE).append(nl).append(nl);
		md.append("- Policy: **").append(result.policyPassed() ? "PASSED" : "FAILED").append("**");
		if (!result.policyPassed()) {
			md.append(" — ").append(DdlRiskReport.escape(String.join("; ", result.policyResult().reasons())));
		}
		md.append(nl);
		md.append("- Database: ")
				.append(DdlRiskReport.escape(result.productName() + " " + result.productVersion()
						+ (result.databaseName() == null ? "" : ", " + result.databaseName())))
				.append(nl);
		md.append("- Policy settings: failOnSeverity ").append(result.options().policy().failOnSeverity())
				.append(", failOnIndeterminate ").append(result.options().policy().failOnIndeterminate()).append(nl);
		md.append(nl).append("## Coverage").append(nl).append(nl);
		md.append("| Rule | Status | Checked | Excluded | Read from |").append(nl).append("|---|---|---:|---:|---|")
				.append(nl);
		for (final HealthRuleCoverage item : result.coverage()) {
			md.append("| ").append(item.ruleId()).append(' ')
					.append(DdlRiskReport.escape(HealthCheckRules.get(item.ruleId()).title())).append(" | ")
					.append(item.status()).append(" | ").append(item.checkedObjects()).append(" | ")
					.append(item.excludedObjects()).append(" | ")
					.append(DdlRiskReport.escape(String.join(", ", item.sources()))).append(" |").append(nl);
		}
		md.append(nl).append("## Findings").append(nl).append(nl);
		if (result.findings().isEmpty()) {
			md.append("The checked rules found nothing.").append(nl).append(nl);
		}
		final Set<String> usedIds = suppressionIds(result);
		for (final DiagnosticFinding finding : result.findings()) {
			md.append("### ").append(finding.id()).append(' ').append(finding.ruleId()).append(' ')
					.append(finding.effectiveSeverity());
			if (finding.effectiveSeverity() != finding.defaultSeverity()) {
				md.append(" (default ").append(finding.defaultSeverity()).append(')');
			}
			md.append(nl).append(nl);
			md.append("- Target: ").append(DdlRiskReport.escape(finding.target().displayName())).append(nl);
			md.append("- Reason: ").append(DdlRiskReport.escape(finding.reason())).append(nl);
			md.append("- Action: ").append(DdlRiskReport.escape(finding.action())).append(nl);
			if (finding.isSuppressed()) {
				md.append("- Suppressed by ").append(DdlRiskReport.escape(finding.suppression().id())).append(": ")
						.append(DdlRiskReport.escape(finding.suppression().reason())).append(nl);
			} else {
				md.append(nl)
						.append("To accept this state, add under `suppressions` of the policy file and fill in the reason:")
						.append(nl).append(nl);
				DdlRiskReport.fence(md, "yaml", DdlRiskReport.suppressionYaml(finding, usedIds));
			}
			md.append(nl);
		}
		md.append("## Could not be checked").append(nl).append(nl);
		if (result.indeterminate().isEmpty()) {
			md.append("None.").append(nl);
		}
		for (final RuleEvaluation evaluation : result.indeterminate()) {
			md.append("- ").append(evaluation.ruleId()).append(' ')
					.append(DdlRiskReport
							.escape(result.subjects().get(evaluation.changeId()).displayName().strip()))
					.append(": ").append(DdlRiskReport.escape(evaluation.note())).append(nl);
		}
		if (!result.configurationDiagnostics().isEmpty()) {
			md.append(nl).append("## Configuration diagnostics").append(nl).append(nl);
			for (final ConfigurationDiagnostic diagnostic : result.configurationDiagnostics()) {
				md.append("- ").append(diagnostic.severity()).append(' ')
						.append(DdlRiskReport.escape(diagnostic.code())).append(": ")
						.append(DdlRiskReport.escape(diagnostic.message())).append(nl);
			}
		}
		return md.toString();
	}
}
