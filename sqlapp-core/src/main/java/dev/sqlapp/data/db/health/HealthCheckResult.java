/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.health;

import java.util.List;
import java.util.Map;
import java.util.Objects;

import dev.sqlapp.data.diagnostics.ConfigurationDiagnostic;
import dev.sqlapp.data.diagnostics.DiagnosticFinding;
import dev.sqlapp.data.diagnostics.DiagnosticPolicy.PolicyEvaluation;
import dev.sqlapp.data.diagnostics.DiagnosticSeverity;
import dev.sqlapp.data.diagnostics.DiagnosticTarget;
import dev.sqlapp.data.diagnostics.RuleEvaluation;
import dev.sqlapp.data.diagnostics.RuleOutcome;

/**
 * Result of {@link DatabaseHealthCheck}. A failed policy is reported by
 * {@link #policyPassed()}, never by an exception.
 *
 * @param productName              database product
 * @param productVersion           database version
 * @param databaseName             name of the connected database, or {@code null}
 * @param coverage                 what each requested rule covered
 * @param subjects                 objects with a finding or an undecided state,
 *                                 by subject ID; healthy objects are only counted
 *                                 in the coverage
 * @param evaluations              detected and indeterminate outcomes;
 *                                 {@code changeId} is the subject ID
 * @param findings                 findings with the policy applied
 * @param configurationDiagnostics problems of the settings
 * @param options                  options of the run
 * @param policyResult             policy result
 */
public record HealthCheckResult(String productName, String productVersion, String databaseName,
		List<HealthRuleCoverage> coverage, Map<String, DiagnosticTarget> subjects, List<RuleEvaluation> evaluations,
		List<DiagnosticFinding> findings, List<ConfigurationDiagnostic> configurationDiagnostics,
		HealthCheckOptions options, PolicyEvaluation policyResult) {

	public HealthCheckResult {
		coverage = List.copyOf(coverage);
		subjects = java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(subjects));
		evaluations = List.copyOf(evaluations);
		findings = List.copyOf(findings);
		configurationDiagnostics = List.copyOf(configurationDiagnostics);
		Objects.requireNonNull(options, "options");
		Objects.requireNonNull(policyResult, "policyResult");
	}

	public boolean policyPassed() {
		return policyResult.passed();
	}

	/** Indeterminate outcomes. */
	public List<RuleEvaluation> indeterminate() {
		return evaluations.stream().filter(evaluation -> evaluation.outcome() == RuleOutcome.INDETERMINATE).toList();
	}

	/** Number of unsuppressed findings of an effective severity. */
	public int unsuppressed(final DiagnosticSeverity severity) {
		return (int) findings.stream()
				.filter(finding -> !finding.isSuppressed() && finding.effectiveSeverity() == severity).count();
	}

	/** Number of suppressed findings. */
	public int suppressed() {
		return (int) findings.stream().filter(DiagnosticFinding::isSuppressed).count();
	}
}
