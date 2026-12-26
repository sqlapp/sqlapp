/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.health;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.Objects;

import dev.sqlapp.data.diagnostics.DiagnosticConfigurationException;
import dev.sqlapp.data.diagnostics.DiagnosticPolicy;

/**
 * Options of the database health check. {@link #DEFAULT} checks every supported
 * rule on every user schema.
 *
 * @param rules            rule IDs to check; empty for every rule the database
 *                         supports. A named rule that the database does not
 *                         support fails the policy
 * @param schemas          schema names or {@code *} patterns; empty for every
 *                         user schema
 * @param excludeObjects   names or {@code *} patterns of
 *                         {@code schema.sequence}, {@code schema.table},
 *                         {@code schema.table.index} or
 *                         {@code schema.table.column}
 * @param warnAtPercent    threshold of {@code HLT001}
 * @param errorAtPercent   threshold of {@code HLT002}
 * @param wraparoundWarnAtPercent  threshold of {@code HLT006}
 * @param wraparoundErrorAtPercent threshold of {@code HLT007}
 * @param statementTimeout timeout of each catalog query
 * @param policy           failure conditions, severities and suppressions
 */
public record HealthCheckOptions(List<String> rules, List<String> schemas, List<String> excludeObjects,
		BigDecimal warnAtPercent, BigDecimal errorAtPercent, BigDecimal wraparoundWarnAtPercent,
		BigDecimal wraparoundErrorAtPercent, Duration statementTimeout, DiagnosticPolicy policy) {

	/**
	 * Policy of this check when nothing is set: unlike
	 * {@link DiagnosticPolicy#DEFAULT} it fails on an indeterminate outcome, because
	 * a monitor must not pass on what it could not see.
	 */
	public static final DiagnosticPolicy DEFAULT_POLICY = new DiagnosticPolicy(
			DiagnosticPolicy.DEFAULT.failOnSeverity(), true, DiagnosticPolicy.DEFAULT.ruleSeverities(),
			DiagnosticPolicy.DEFAULT.suppressions());

	public static final BigDecimal DEFAULT_WARN_AT_PERCENT = BigDecimal.valueOf(70);

	public static final BigDecimal DEFAULT_ERROR_AT_PERCENT = BigDecimal.valueOf(85);

	public static final BigDecimal DEFAULT_WRAPAROUND_WARN_AT_PERCENT = BigDecimal.valueOf(50);

	/** About the age at which PostgreSQL 14 and later starts its failsafe. */
	public static final BigDecimal DEFAULT_WRAPAROUND_ERROR_AT_PERCENT = BigDecimal.valueOf(75);

	public static final Duration DEFAULT_STATEMENT_TIMEOUT = Duration.ofSeconds(60);

	public static final HealthCheckOptions DEFAULT = new HealthCheckOptions(List.of(), List.of(), List.of(),
			DEFAULT_WARN_AT_PERCENT, DEFAULT_ERROR_AT_PERCENT, DEFAULT_WRAPAROUND_WARN_AT_PERCENT,
			DEFAULT_WRAPAROUND_ERROR_AT_PERCENT, DEFAULT_STATEMENT_TIMEOUT, DEFAULT_POLICY);

	/**
	 * @throws DiagnosticConfigurationException for an unknown rule, a blank pattern,
	 *                                          an invalid threshold or timeout, or
	 *                                          an invalid policy
	 */
	public HealthCheckOptions {
		rules = List.copyOf(rules);
		schemas = List.copyOf(schemas);
		excludeObjects = List.copyOf(excludeObjects);
		Objects.requireNonNull(statementTimeout, "statementTimeout");
		Objects.requireNonNull(policy, "policy");
		for (final String id : rules) {
			if (HealthCheckRules.get(id) == null) {
				throw new DiagnosticConfigurationException("Unknown rule ID in rules: " + id + ". Known rules: "
						+ String.join(", ", HealthCheckRules.ALL.stream().map(rule -> rule.id()).toList()));
			}
		}
		if (schemas.stream().anyMatch(String::isBlank) || excludeObjects.stream().anyMatch(String::isBlank)) {
			throw new DiagnosticConfigurationException("schemas and excludeObjects must not contain a blank name");
		}
		checkThresholds("warnAtPercent", warnAtPercent, "errorAtPercent", errorAtPercent);
		checkThresholds("wraparoundWarnAtPercent", wraparoundWarnAtPercent, "wraparoundErrorAtPercent",
				wraparoundErrorAtPercent);
		if (statementTimeout.isZero() || statementTimeout.isNegative()
				|| statementTimeout.compareTo(Duration.ofSeconds(Integer.MAX_VALUE)) > 0) {
			throw new DiagnosticConfigurationException("statementTimeout must be positive: " + statementTimeout);
		}
		policy.validate(HealthCheckRules.ALL);
	}

	private static void checkThresholds(final String warnName, final BigDecimal warn, final String errorName,
			final BigDecimal error) {
		Objects.requireNonNull(warn, warnName);
		Objects.requireNonNull(error, errorName);
		if (warn.signum() <= 0 || warn.compareTo(error) >= 0 || error.compareTo(BigDecimal.valueOf(100)) > 0) {
			throw new DiagnosticConfigurationException("The thresholds must satisfy 0 < " + warnName + " < " + errorName
					+ " <= 100: " + warnName + " " + warn.toPlainString() + ", " + errorName + " "
					+ error.toPlainString());
		}
	}

	/** Timeout for JDBC, rounded up to whole seconds. */
	int timeoutSeconds() {
		return Math.toIntExact(statementTimeout.plusNanos(999_999_999L).toSeconds());
	}
}
