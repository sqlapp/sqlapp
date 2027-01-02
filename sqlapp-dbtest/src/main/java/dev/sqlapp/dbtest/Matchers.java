/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.dbtest;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Functions for the expressions of an expected data set, for values that the test
 * does not know exactly:
 *
 * <pre>
 * users:
 *   - { id: '${notNull()}', code: '${matches("U-[0-9]+")}', created_at: '${near(now, "5s")}' }
 * </pre>
 *
 * An expression that uses {@code value} is a condition on the actual value, such as
 * {@code ${value > 0}}.
 */
public final class Matchers {

	private static final Pattern SHORT_DURATION = Pattern.compile("(\\d+)\\s*(ms|s|m|h|d)");

	private Matchers() {
	}

	/** Any value except {@code NULL}. */
	public static Object notNull() {
		return new ValueMatcher.NotNull();
	}

	/** A value whose whole text matches a regular expression. */
	public static Object matches(final String regex) {
		return new ValueMatcher.Matches(Pattern.compile(Objects.requireNonNull(regex, "regex")));
	}

	/**
	 * A number, date or time that differs from the given one by at most the tolerance.
	 *
	 * @param value     the expected value
	 * @param tolerance a number for a numeric column; for a date or time a
	 *                  {@link Duration} or a text such as {@code 500ms}, {@code 5s},
	 *                  {@code 2m}, {@code 1h}, {@code 1d} or {@code PT1M30S}
	 */
	public static Object near(final Object value, final Object tolerance) {
		return new ValueMatcher.Near(Objects.requireNonNull(value, "value"),
				Objects.requireNonNull(tolerance, "tolerance"));
	}

	static Duration duration(final Object value) {
		if (value instanceof final Duration duration) {
			return duration.abs();
		}
		final String text = String.valueOf(value).strip();
		final Matcher matcher = SHORT_DURATION.matcher(text);
		try {
			if (!matcher.matches()) {
				return Duration.parse(text).abs();
			}
			final long amount = Long.parseLong(matcher.group(1));
			return switch (matcher.group(2)) {
			case "ms" -> Duration.ofMillis(amount);
			case "s" -> Duration.ofSeconds(amount);
			case "m" -> Duration.ofMinutes(amount);
			case "h" -> Duration.ofHours(amount);
			default -> Duration.ofDays(amount);
			};
		} catch (final RuntimeException e) {
			throw new IllegalArgumentException(
					"the tolerance of a date or time must be a duration such as 500ms, 5s, 2m, 1h or 1d, not " + text, e);
		}
	}

	static BigDecimal number(final Object value) {
		try {
			return new BigDecimal(String.valueOf(value).strip()).abs();
		} catch (final NumberFormatException e) {
			throw new IllegalArgumentException("the tolerance of a number must be a number, not " + value, e);
		}
	}
}
