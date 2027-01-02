/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.dbtest;

import java.io.File;
import java.io.IOException;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Supplier;

import org.mvel2.ParserContext;

import dev.sqlapp.data.schemas.rowiterator.ExpressionConverter;
import dev.sqlapp.util.eval.mvel.CachedMvelEvaluator;
import dev.sqlapp.util.eval.mvel.MvelCompiledEvaluator;
import dev.sqlapp.util.eval.mvel.SqlappParserContextFactory;

/** Evaluates the <code>${...}</code> values of the files of one call, which all see the same time. */
final class Expressions {

	private static final String PREFIX = "${";
	private static final String SUFFIX = "}";

	private final Supplier<Clock> clocks;
	private final ParserContext parserContext = SqlappParserContextFactory.getInstance().getParserContext();
	private final ExpressionConverter converter;
	private final Map<String, MvelCompiledEvaluator> compiled = new HashMap<>();
	private OffsetDateTime now;

	Expressions(final Supplier<Clock> clocks) {
		this.clocks = clocks;
		SqlappParserContextFactory.getInstance().addAllStaticMethodsImport(parserContext, Matchers.class);
		this.converter = new ExpressionConverter(new CachedMvelEvaluator(parserContext));
		this.converter.setPlaceholders(true);
	}

	/** A text that is read back as it is, also when it looks like an expression. */
	static String literal(final String text) {
		if (!isExpression(text)) {
			return text;
		}
		final StringBuilder result = new StringBuilder(PREFIX).append('\'');
		text.chars().forEach(c -> {
			if (c == '\'' || c == '\\' || c < ' ') {
				result.append(String.format("\\u%04X", c));
			} else {
				result.append((char) c);
			}
		});
		return result.append('\'').append(SUFFIX).toString();
	}

	private static boolean isExpression(final String text) {
		return text.startsWith(PREFIX) && text.endsWith(SUFFIX);
	}

	/** Returns other values as they are. */
	Object evaluate(final Object value, final File directory) throws IOException {
		if (!(value instanceof final String text) || !isExpression(text)) {
			return value;
		}
		final String expression = text.substring(PREFIX.length(), text.length() - SUFFIX.length());
		final MvelCompiledEvaluator evaluator = compiled.computeIfAbsent(expression,
				key -> new MvelCompiledEvaluator(key, parserContext));
		final Set<String> names = new TreeSet<>(evaluator.getInputNames());
		final Map<String, Object> variables = new HashMap<>();
		if (names.remove("now") | names.remove("today")) {
			if (now == null) {
				now = OffsetDateTime.now(clocks.get());
			}
			variables.put("now", now);
			variables.put("today", now.toLocalDate());
		}
		final boolean condition = names.remove("value");
		if (!names.isEmpty()) {
			throw new IllegalArgumentException("unknown name " + String.join(", ", names)
					+ "; an expression can use now, today and, when comparing, value");
		}
		if (condition) {
			return new ValueMatcher.Condition(expression, evaluator, variables,
					now == null ? ZoneId.systemDefault() : now.getOffset());
		}
		converter.setFileDirectory(directory);
		return converter.convert(text, variables);
	}
}
