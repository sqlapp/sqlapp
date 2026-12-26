/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.health;

import java.math.BigDecimal;
import java.util.List;
import java.util.Objects;

import dev.sqlapp.data.diagnostics.DiagnosticTarget;

/**
 * How far a database is from the wraparound of its transaction counters, as
 * read from the catalog.
 *
 * @param target   the database
 * @param counters the counters
 * @param detail   what is old or holds the cleanup back, for the reason of a
 *                 finding, or {@code null}
 */
public record WraparoundState(DiagnosticTarget target, List<Counter> counters, String detail) {

	public WraparoundState {
		Objects.requireNonNull(target, "target");
		counters = List.copyOf(counters);
	}

	/**
	 * Age of the oldest ID that is still in use.
	 *
	 * @param name       what is counted, in the plural, for example
	 *                   {@code transaction IDs}
	 * @param key        prefix of the facts in the report
	 * @param age        age of the oldest ID
	 * @param limit      age at which the counter wraps around
	 * @param cleanupAge age from which the database cleans up by itself
	 */
	public record Counter(String name, String key, long age, long limit, long cleanupAge) {
		public Counter {
			Objects.requireNonNull(name, "name");
			Objects.requireNonNull(key, "key");
			if (limit <= 0) {
				throw new IllegalArgumentException("limit must be positive: " + limit);
			}
		}

		/** Usage for the comparison with a threshold and for display. */
		SequenceUsage usage() {
			final BigDecimal max = BigDecimal.valueOf(limit);
			final BigDecimal used = BigDecimal.valueOf(Math.clamp(age, 0, limit));
			return new SequenceUsage(used, max, null, used.toBigInteger(), max.toBigInteger());
		}
	}
}
