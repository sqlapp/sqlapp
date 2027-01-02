/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.dbtest;

import java.time.Instant;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Pattern;

import dev.sqlapp.util.eval.mvel.MvelCompiledEvaluator;

/** An expected value that is a condition. {@link ColumnValues} applies it to a column. */
sealed interface ValueMatcher {

	record NotNull() implements ValueMatcher {
		@Override
		public String toString() {
			return "not null";
		}
	}

	record Matches(Pattern pattern) implements ValueMatcher {
		@Override
		public String toString() {
			return "a match of " + pattern;
		}
	}

	record Near(Object value, Object tolerance) implements ValueMatcher {
		@Override
		public String toString() {
			return value + " within " + tolerance;
		}
	}

	/** An expression on the actual value, which it calls {@code value}. */
	record Condition(String expression, MvelCompiledEvaluator evaluator, Map<String, Object> variables, ZoneId zone)
			implements ValueMatcher {

		boolean test(final Object actual) {
			final Map<String, Object> context = new HashMap<>(variables);
			// In the zone of "now", so that both can be compared.
			context.put("value", actual instanceof final Instant instant ? instant.atZone(zone).toOffsetDateTime() : actual);
			final Object result;
			try {
				result = evaluator.eval(context);
			} catch (final RuntimeException e) {
				if (actual == null) {
					// Most conditions, such as value > 0, are not written for null.
					return false;
				}
				throw new DataSetException("Cannot evaluate " + this + " for the value " + actual + " ("
						+ actual.getClass().getSimpleName() + "): " + e.getMessage(), e);
			}
			if (!(result instanceof final Boolean bool)) {
				throw new DataSetException("The condition " + this + " must be true or false, but was " + result);
			}
			return bool;
		}

		@Override
		public String toString() {
			return "${" + expression + "}";
		}
	}
}
