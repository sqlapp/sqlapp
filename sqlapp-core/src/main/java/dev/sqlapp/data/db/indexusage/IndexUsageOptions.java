/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.indexusage;

import java.time.Duration;
import java.util.List;
import java.util.Objects;

import dev.sqlapp.data.diagnostics.DiagnosticConfigurationException;

/**
 * Options of the index usage report. {@link #DEFAULT} reports every user schema.
 *
 * @param schemas              schema names or {@code *} patterns; empty for every
 *                             user schema
 * @param excludeObjects       names or {@code *} patterns of {@code schema.table}
 *                             or {@code schema.table.index}
 * @param minObservationPeriod period that the counters must cover before an index
 *                             without reads is called unused
 * @param statementTimeout     timeout of each catalog query
 */
public record IndexUsageOptions(List<String> schemas, List<String> excludeObjects, Duration minObservationPeriod,
		Duration statementTimeout) {

	public static final Duration DEFAULT_MIN_OBSERVATION_PERIOD = Duration.ofDays(30);

	public static final Duration DEFAULT_STATEMENT_TIMEOUT = Duration.ofSeconds(60);

	public static final IndexUsageOptions DEFAULT = new IndexUsageOptions(List.of(), List.of(),
			DEFAULT_MIN_OBSERVATION_PERIOD, DEFAULT_STATEMENT_TIMEOUT);

	/**
	 * @throws DiagnosticConfigurationException for a blank pattern, a negative
	 *                                          period or a timeout that is not
	 *                                          positive
	 */
	public IndexUsageOptions {
		schemas = List.copyOf(schemas);
		excludeObjects = List.copyOf(excludeObjects);
		Objects.requireNonNull(minObservationPeriod, "minObservationPeriod");
		Objects.requireNonNull(statementTimeout, "statementTimeout");
		if (schemas.stream().anyMatch(String::isBlank) || excludeObjects.stream().anyMatch(String::isBlank)) {
			throw new DiagnosticConfigurationException("schemas and excludeObjects must not contain a blank name");
		}
		if (minObservationPeriod.isNegative()) {
			throw new DiagnosticConfigurationException(
					"minObservationPeriod must not be negative: " + minObservationPeriod);
		}
		if (statementTimeout.isZero() || statementTimeout.isNegative()
				|| statementTimeout.compareTo(Duration.ofSeconds(Integer.MAX_VALUE)) > 0) {
			throw new DiagnosticConfigurationException("statementTimeout must be positive: " + statementTimeout);
		}
	}

	/** Timeout for JDBC, rounded up to whole seconds. */
	int timeoutSeconds() {
		return Math.toIntExact(statementTimeout.plusNanos(999_999_999L).toSeconds());
	}
}
