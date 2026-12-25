/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.converter;

import java.time.Duration;
import java.time.Period;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.datatype.StandardIntervalCodec;
import dev.sqlapp.data.interval.IntervalValue;

/**
 * Converts to {@link IntervalValue}. Text is either the canonical sqlapp format
 * ({@code P1Y2M}) or a qualified SQL literal ({@code INTERVAL '1-2' YEAR TO
 * MONTH}; the quotes may be omitted). The complete form
 * {@code [+-]years-months-days
 * hours:minutes:seconds[.fraction]}, with one sign for every field, is also
 * read. Other unqualified SQL payloads such as {@code 1-2} need the column
 * qualifier and are read by {@link IntervalColumnConverter}. Output is always
 * the canonical format.
 */
public class IntervalValueConverter extends AbstractConverter<IntervalValue> {
	private static final long serialVersionUID = 1L;
	private static final Pattern LITERAL = Pattern
			.compile("INTERVAL\\s+([+-]?)(?:'([^']*)'|([^'\\s]+))\\s+([A-Z]+)(?:\\s*\\([0-9\\s,]+\\))?"
					+ "(?:\\s+TO\\s+([A-Z]+)(?:\\s*\\([0-9\\s]+\\))?)?", Pattern.CASE_INSENSITIVE);
	private static final Pattern COMPLETE = Pattern
			.compile("([+-]?)([0-9]+)-([0-9]+)-([0-9]+)\\s+([0-9]+):([0-9]+):([0-9]+(?:\\.[0-9]{1,9})?)");

	@Override
	public IntervalValue convertObject(final Object value) {
		if (value == null || "".equals(value))
			return getDefaultValue();
		if (isSupplier(value))
			return convertObject(getSupplierValue(value));
		if (value instanceof IntervalValue interval)
			return interval;
		if (value instanceof Duration duration)
			return new IntervalValue(0, 0, duration);
		if (value instanceof Period period) {
			return new IntervalValue(period.toTotalMonths(), period.getDays(), Duration.ZERO);
		}
		if (value instanceof String text)
			return parse(text.trim());
		throw new IllegalArgumentException("Unsupported interval value: " + value.getClass().getName());
	}

	/** Parses canonical text or a qualified SQL INTERVAL literal. */
	static IntervalValue parse(final String text) {
		final Matcher literal = LITERAL.matcher(text);
		if (literal.matches()) {
			final String qualifier = literal.group(4).toUpperCase(Locale.ROOT)
					+ (literal.group(5) == null ? "" : "_TO_" + literal.group(5).toUpperCase(Locale.ROOT));
			final DataType type;
			try {
				type = DataType.valueOf("INTERVAL_" + qualifier);
			} catch (final IllegalArgumentException e) {
				throw new IllegalArgumentException("Unknown interval qualifier: " + text, e);
			}
			final String payload = literal.group(2) != null ? literal.group(2) : literal.group(3);
			final IntervalValue value = new StandardIntervalCodec(type, 18, 9).parse(payload.trim());
			return "-".equals(literal.group(1)) ? value.negated() : value;
		}
		final Matcher complete = COMPLETE.matcher(text);
		if (complete.matches()) {
			final long months = Math.addExact(Math.multiplyExact(Long.parseLong(complete.group(2)), 12),
					Long.parseLong(complete.group(3)));
			final java.math.BigDecimal seconds = new java.math.BigDecimal(complete.group(7));
			final Duration time = Duration.ofHours(Long.parseLong(complete.group(5)))
					.plusMinutes(Long.parseLong(complete.group(6))).plusSeconds(seconds.longValue())
					.plusNanos(seconds.remainder(java.math.BigDecimal.ONE).movePointRight(9).longValueExact());
			final IntervalValue value = new IntervalValue(months, Long.parseLong(complete.group(4)), time);
			return "-".equals(complete.group(1)) ? value.negated() : value;
		}
		return IntervalValue.parse(text);
	}

	@Override
	public String format(final IntervalValue value) {
		return value == null ? null : value.toString();
	}

	@Override
	public IntervalValue copy(final Object value) {
		return convertObject(value);
	}
}
