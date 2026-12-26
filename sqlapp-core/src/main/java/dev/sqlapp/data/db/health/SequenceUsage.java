/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.health;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;

/**
 * How much of its values a sequence or identity column has used. See the
 * section "Sequence and identity usage" of
 * {@code docs/development/database-health-check-design.md}.
 *
 * @param next      next value to be issued
 * @param limit     last value that can be issued: the narrowest of the generator
 *                  and its columns
 * @param limitedBy the column that sets the limit, or {@code null} when the
 *                  generator itself does
 * @param used      number of values from the origin that were issued
 * @param total     number of values from the origin to the limit
 */
public record SequenceUsage(BigDecimal next, BigDecimal limit, ColumnRange limitedBy, BigInteger used,
		BigInteger total) {

	private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

	/**
	 * Calculates the usage.
	 *
	 * @return the usage, or {@code null} when the generator cycles within what its
	 *         columns can hold and so never runs out
	 */
	public static SequenceUsage of(final SequenceState state) {
		if (state.next() == null) {
			throw new IllegalArgumentException("The next value is not known: " + state.target().displayName());
		}
		final boolean ascending = state.increment().signum() > 0;
		BigDecimal low = state.min();
		BigDecimal high = state.max();
		ColumnRange lowBy = null;
		ColumnRange highBy = null;
		for (final ColumnRange column : state.columns()) {
			if (column.min() != null && column.min().compareTo(low) > 0) {
				low = column.min();
				lowBy = column;
			}
			if (column.max() != null && column.max().compareTo(high) < 0) {
				high = column.max();
				highBy = column;
			}
		}
		if (state.cycle() && lowBy == null && highBy == null) {
			return null;
		}
		final BigDecimal limit = ascending ? high : low;
		final BigDecimal origin = origin(state, ascending, low, high);
		final BigDecimal step = state.increment().abs();
		final BigInteger total = steps(ascending ? limit.subtract(origin) : origin.subtract(limit), step)
				.add(BigInteger.ONE).max(BigInteger.ONE);
		final boolean exhausted = ascending ? state.next().compareTo(limit) > 0 : state.next().compareTo(limit) < 0;
		final BigInteger used = exhausted ? total
				: steps(ascending ? state.next().subtract(origin) : origin.subtract(state.next()), step)
						.max(BigInteger.ZERO).min(total);
		return new SequenceUsage(state.next(), limit, ascending ? highBy : lowBy, used, total);
	}

	private static BigDecimal origin(final SequenceState state, final boolean ascending, final BigDecimal low,
			final BigDecimal high) {
		if (ascending) {
			return state.cycle() ? low : state.start().min(BigDecimal.ONE).max(low);
		}
		return state.cycle() ? high : state.start().max(BigDecimal.ONE.negate()).min(high);
	}

	/** Whole steps in a distance; 0 for a negative distance. */
	private static BigInteger steps(final BigDecimal distance, final BigDecimal step) {
		return distance.signum() <= 0 ? BigInteger.ZERO : distance.divideToIntegralValue(step).toBigInteger();
	}

	/** Whether no value is left. */
	public boolean exhausted() {
		return remaining().signum() == 0;
	}

	/** Number of values left. */
	public BigInteger remaining() {
		return total.subtract(used);
	}

	/** Compares exactly, without rounding: {@code used / total >= percent}. */
	public boolean isAtLeast(final BigDecimal percent) {
		return new BigDecimal(used).multiply(HUNDRED).compareTo(percent.multiply(new BigDecimal(total))) >= 0;
	}

	/**
	 * Percentage for display, rounded down to two decimals so that 100 always means
	 * that no value is left.
	 */
	public BigDecimal percent() {
		return new BigDecimal(used).multiply(HUNDRED).divide(new BigDecimal(total), 2, RoundingMode.DOWN);
	}
}
