/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.util.iterator;

import java.sql.Timestamp;
import java.time.temporal.Temporal;
import java.util.Calendar;
import java.util.Date;
import java.util.Objects;

import dev.sqlapp.data.interval.IntervalValue;

/**
 * Applies an {@link IntervalValue} step: total months, then calendar days, then
 * the exact time part. Steps must be nonzero and have a single sign.
 */
final class IntervalSteps {
	private IntervalSteps() {
	}

	/** @throws IllegalArgumentException for a zero or mixed-sign step */
	static boolean isPositive(final IntervalValue step) {
		Objects.requireNonNull(step, "step");
		final int sign;
		try {
			sign = step.signum();
		} catch (final ArithmeticException e) {
			throw new IllegalArgumentException("step must not mix signs: " + step, e);
		}
		if (sign == 0) {
			throw new IllegalArgumentException("step must not be 0.");
		}
		return sign > 0;
	}

	@SuppressWarnings("unchecked")
	static <T extends Temporal> T add(final T start, final IntervalValue step, final long count) {
		return (T) step.multipliedBy(count).addTo(start);
	}

	/** Calendar arithmetic at Calendar's millisecond precision. */
	static Calendar add(final Calendar start, final IntervalValue step, final long count) {
		final IntervalValue value = step.multipliedBy(count);
		final Calendar result = (Calendar) start.clone();
		addDateParts(result, value);
		final long millis = value.timePart().toMillis();
		result.add(Calendar.SECOND, Math.toIntExact(millis / 1000));
		result.add(Calendar.MILLISECOND, (int) (millis % 1000));
		return result;
	}

	static Date add(final Date start, final IntervalValue step, final long count) {
		final Calendar calendar = Calendar.getInstance();
		calendar.setTime(start);
		return add(calendar, step, count).getTime();
	}

	/** Months and days in the default calendar, then the exact time part. */
	static Timestamp add(final Timestamp start, final IntervalValue step, final long count) {
		final IntervalValue value = step.multipliedBy(count);
		final Calendar calendar = Calendar.getInstance();
		calendar.setTimeInMillis(start.getTime());
		calendar.set(Calendar.MILLISECOND, 0);
		addDateParts(calendar, value);
		return Timestamp.from(calendar.toInstant().plusNanos(start.getNanos()).plus(value.timePart()));
	}

	private static void addDateParts(final Calendar calendar, final IntervalValue value) {
		calendar.add(Calendar.MONTH, Math.toIntExact(value.months()));
		calendar.add(Calendar.DATE, Math.toIntExact(value.days()));
	}
}
