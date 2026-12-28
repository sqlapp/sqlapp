/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.slowquery;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;

import dev.sqlapp.data.db.maintenance.DatabaseIdentity;

/**
 * Options for reading slow query statistics from a database.
 *
 * @param window           period before now for interval sources (defaults to
 *                         {@link #DEFAULT_WINDOW} when {@code null}); setting
 *                         it for a cumulative source is an error
 * @param maxStatements    maximum number of statements kept in the report,
 *                         ordered by total time
 * @param statementText    whether to include masked SQL text or identifiers only
 * @param statementTimeout timeout of each catalog query
 * @param minIntervalStart optional lower bound (inclusive) for interval starts
 *                         when comparing against a baseline on the same
 *                         database
 * @param baselineIdentity optional database identity of the baseline report;
 *                         {@code minIntervalStart} is applied only when the
 *                         connected database matches this identity
 */
public record SlowQueryReadOptions(Duration window, int maxStatements, StatementTextMode statementText,
		Duration statementTimeout, Instant minIntervalStart, DatabaseIdentity baselineIdentity) {

	/** Default window for interval sources (24 hours). */
	public static final Duration DEFAULT_WINDOW = Duration.ofHours(24);
	/** Default maximum statements kept in the report. */
	public static final int DEFAULT_MAX_STATEMENTS = 5000;
	/** Default timeout for each catalog query. */
	public static final Duration DEFAULT_STATEMENT_TIMEOUT = Duration.ofSeconds(60);

	public SlowQueryReadOptions {
		if (window != null && (window.isZero() || window.isNegative())) {
			throw new IllegalArgumentException("window must be positive: " + window);
		}
		if (maxStatements < 1) {
			throw new IllegalArgumentException("maxStatements must be at least 1: " + maxStatements);
		}
		Objects.requireNonNull(statementText, "statementText");
		Objects.requireNonNull(statementTimeout, "statementTimeout");
		if (statementTimeout.isZero() || statementTimeout.isNegative()) {
			throw new IllegalArgumentException("statementTimeout must be positive: " + statementTimeout);
		}
	}

	public SlowQueryReadOptions(Duration window, int maxStatements, StatementTextMode statementText,
			Duration statementTimeout) {
		this(window, maxStatements, statementText, statementTimeout, null, null);
	}

	/**
	 * @return default options
	 */
	public static SlowQueryReadOptions defaults() {
		return new SlowQueryReadOptions(null, DEFAULT_MAX_STATEMENTS, StatementTextMode.MASKED,
				DEFAULT_STATEMENT_TIMEOUT, null, null);
	}

	/**
	 * @return effective window for an interval source
	 */
	public Duration effectiveWindow() {
		return window != null ? window : DEFAULT_WINDOW;
	}

	/**
	 * @return statement timeout in whole seconds (at least 1)
	 */
	public int statementTimeoutSeconds() {
		long seconds = statementTimeout.toSeconds();
		if (seconds <= 0) {
			return 1;
		}
		return seconds > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) seconds;
	}
}
