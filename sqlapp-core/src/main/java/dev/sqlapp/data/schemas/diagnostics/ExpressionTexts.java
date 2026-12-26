/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.schemas.diagnostics;

import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

import dev.sqlapp.data.schemas.Difference;
import dev.sqlapp.data.schemas.SchemaProperties;

/**
 * Classifies differences of SQL expression text: column defaults, CHECK
 * conditions, index predicates and view statements. The drift match check and
 * Schema generation from declarations use this one classification, so that
 * verification and generation agree on what an expression-text difference is.
 * <p>
 * Only differences that cannot change the meaning are ignored: whitespace
 * outside quoted text, whitespace next to parentheses and commas, and
 * parentheses that enclose the whole expression. Everything else, including
 * letter case, is kept, because the meaning depends on the database. A text
 * difference that remains is neither proof of a change nor of equality: the
 * database may have rewritten the same expression.
 * </p>
 * <p>
 * The normalization does not recognize comments or bracket and backtick quoted
 * identifiers; whitespace inside them is treated like any other whitespace.
 * </p>
 */
public final class ExpressionTexts {

	/** The objects whose properties can hold expression text. */
	public enum Target {
		/** Column default, ON UPDATE value, formula and column CHECK. */
		COLUMN(SchemaProperties.DEFAULT_VALUE, SchemaProperties.ON_UPDATE, SchemaProperties.FORMULA,
				SchemaProperties.CHECK),
		/** The expression of a constraint, such as a CHECK condition. */
		CONSTRAINT(SchemaProperties.EXPRESSION),
		/** The predicate of a partial or filtered index. */
		INDEX(SchemaProperties.WHERE),
		/** The statement or complete definition of a view or materialized view. */
		VIEW(SchemaProperties.STATEMENT, SchemaProperties.DEFINITION);

		private final Set<String> properties;

		Target(final SchemaProperties... properties) {
			final Set<String> names = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
			for (final SchemaProperties property : properties) {
				names.add(property.getLabel());
			}
			this.properties = Collections.unmodifiableSet(names);
		}

		/** Labels of the expression properties, compared case-insensitively. */
		public Set<String> properties() {
			return properties;
		}

		/** Whether the property label names an expression property of this target. */
		public boolean contains(final String property) {
			return property != null && properties.contains(property);
		}
	}

	/** How a property difference is judged. */
	public enum Outcome {
		/**
		 * Not an expression-text difference: the property is not an expression, or a
		 * side has no text. Judge it like any other property.
		 */
		NOT_EXPRESSION,
		/** Both texts are equal after the trivial normalization: no difference. */
		SAME_TEXT,
		/**
		 * The texts still differ. Without normalization by a database this is neither a
		 * change nor an equality.
		 */
		TEXT_DIFFERENT
	}

	/**
	 * The judgment of one property difference.
	 *
	 * @param property the property label
	 * @param outcome  how the difference is judged
	 * @param expected the expected (original) text; {@code null} for
	 *                 {@link Outcome#NOT_EXPRESSION}
	 * @param actual   the actual (target) text; {@code null} for
	 *                 {@link Outcome#NOT_EXPRESSION}
	 */
	public record Comparison(String property, Outcome outcome, String expected, String actual) {
		public Comparison {
			Objects.requireNonNull(property, "property");
			Objects.requireNonNull(outcome, "outcome");
		}
	}

	private ExpressionTexts() {
	}

	/**
	 * Judges one changed property of a schema difference.
	 *
	 * @param target     the kind of object that owns the property, or {@code null}
	 *                   for an object without expression properties
	 * @param property   the property label
	 * @param difference the difference of the property
	 * @return the judgment; {@link Outcome#NOT_EXPRESSION} unless both sides hold
	 *         text of an expression property of the target
	 */
	public static Comparison compare(final Target target, final String property, final Difference<?> difference) {
		Objects.requireNonNull(property, "property");
		Objects.requireNonNull(difference, "difference");
		if (target == null || !target.contains(property)) {
			return new Comparison(property, Outcome.NOT_EXPRESSION, null, null);
		}
		final String expected = text(difference.getOriginal());
		final String actual = text(difference.getTarget());
		if (expected == null || actual == null) {
			return new Comparison(property, Outcome.NOT_EXPRESSION, null, null);
		}
		return new Comparison(property, sameText(expected, actual) ? Outcome.SAME_TEXT : Outcome.TEXT_DIFFERENT,
				expected, actual);
	}

	/**
	 * Text of an expression value: a string, or the lines of a statement joined by
	 * line breaks. Returns {@code null} for any other value, including an empty
	 * list of lines.
	 */
	public static String text(final Object value) {
		if (value instanceof String string) {
			return string;
		}
		if (value instanceof Collection<?> lines && !lines.isEmpty()
				&& lines.stream().allMatch(String.class::isInstance)) {
			final List<String> strings = lines.stream().map(String.class::cast).toList();
			return String.join("\n", strings);
		}
		return null;
	}

	/** Whether the two texts are the same after the trivial normalization. */
	public static boolean sameText(final String left, final String right) {
		Objects.requireNonNull(left, "left");
		Objects.requireNonNull(right, "right");
		return normalize(left).equals(normalize(right));
	}

	/**
	 * The text after the trivial normalization described in the class
	 * documentation. Letter case is kept.
	 */
	public static String normalize(final String text) {
		Objects.requireNonNull(text, "text");
		String value = collapse(text);
		while (enclosed(value)) {
			value = value.substring(1, value.length() - 1).strip();
		}
		return value;
	}

	/**
	 * Collapses whitespace outside single or double quotes, and removes it next to
	 * parentheses and commas.
	 */
	private static String collapse(final String text) {
		final StringBuilder builder = new StringBuilder(text.length());
		char quote = 0;
		boolean pendingSpace = false;
		for (int i = 0; i < text.length(); i++) {
			final char c = text.charAt(i);
			if (quote != 0) {
				builder.append(c);
				if (c == quote) {
					quote = 0;
				}
				continue;
			}
			if (Character.isWhitespace(c)) {
				pendingSpace = true;
				continue;
			}
			if (pendingSpace && !builder.isEmpty() && !isTight(c) && !isTight(builder.charAt(builder.length() - 1))) {
				builder.append(' ');
			}
			pendingSpace = false;
			builder.append(c);
			if (c == '\'' || c == '"') {
				quote = c;
			}
		}
		return builder.toString();
	}

	private static boolean isTight(final char c) {
		return c == '(' || c == ')' || c == ',';
	}

	/** Whether the first parenthesis closes at the last character. */
	private static boolean enclosed(final String value) {
		if (value.length() < 2 || value.charAt(0) != '(' || value.charAt(value.length() - 1) != ')') {
			return false;
		}
		int depth = 0;
		char quote = 0;
		for (int i = 0; i < value.length(); i++) {
			final char c = value.charAt(i);
			if (quote != 0) {
				if (c == quote) {
					quote = 0;
				}
				continue;
			}
			if (c == '\'' || c == '"') {
				quote = c;
			} else if (c == '(') {
				depth++;
			} else if (c == ')') {
				depth--;
				if (depth == 0 && i < value.length() - 1) {
					return false;
				}
			}
		}
		return depth == 0;
	}
}
