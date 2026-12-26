/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.jdbc.sql.node;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;
import java.util.Random;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;

import dev.sqlapp.jdbc.sql.SqlParser;

/**
 * The search for bind comments skips text that cannot start a match, and must
 * find exactly what the patterns find from every position.
 */
class ColumnNodeSearchTest {

	private final BindVariableNodeFactory scalar = new BindVariableNodeFactory();
	private final BindVariableArrayNodeFactory array = new BindVariableArrayNodeFactory();
	private final BindVariableNodeFactory plainScalar = new BindVariableNodeFactory() {
		@Override
		protected MatchFinder matchFinder(final Pattern pattern, final String sql) {
			return Matcher::find;
		}
	};
	private final BindVariableArrayNodeFactory plainArray = new BindVariableArrayNodeFactory() {
		@Override
		protected MatchFinder matchFinder(final Pattern pattern, final String sql) {
			return Matcher::find;
		}
	};

	private static String describe(final AbstractColumnNodeFactory<?> factory, final String sql) {
		final StringBuilder builder = new StringBuilder();
		factory.parseSql(sql)
				.forEach((index, node) -> builder.append(index).append('|').append(node.getColumn()).append('|')
						.append(node.getOperator()).append('|').append(node.getExpression()).append('|')
						.append(node.getSql()).append('\n'));
		return builder.toString();
	}

	private int check(final String sql) {
		final String expected = describe(plainScalar, sql);
		assertEquals(expected, describe(scalar, sql), () -> "scalar: " + sql);
		final String expectedArray = describe(plainArray, sql);
		assertEquals(expectedArray, describe(array, sql), () -> "array: " + sql);
		return expected.length() + expectedArray.length();
	}

	@Test
	void findsTheSameMatchesInBoundaryCases() {
		for (final String sql : List.of("", "/*", "/**/", "/*a*/1", "a=/*a*/1", "SELECT a,b FROM t",
				// A bind directly followed by the next condition.
				"f(a,b)=/*z*/1,c=/*q*/2",
				// Names that end like an operator, and operators without a column.
				"colin /*x*/1", "unlike/*x*/'a'", "col in/*x*/(1)", "in /*x*/(1)", "=/*x*/1", "a b=/*x*/1",
				// Two-character operators.
				"a>=/*x*/1", "a<>/*x*/1", "a!=/*x*/1", "a^=/*x*/1", "^=/*x*/1", "a> =/*x*/1", "a REGEXP /*x*/'b'",
				// A comment can be part of the column text.
				"b/*x*/1=/*y*/2", "b /*x*/1=/*y*/2", "/*if a*/b=/*c*/1/*end*/", "a/*+hint*/=/*b*/1",
				// Whitespace, line breaks and unfinished comments.
				"a\n =\r\n\t/*x*/1", "a \u000b=\f/*x*/1", "a=/*x", "a=/*x y*/1", "a=/*x*/", "a=/*x*/ 1", "a=/*x*/(1",
				"a = /*x*/DATE '2020-01-01' and b = /*y*/INTERVAL '1' DAY", "\uD83D\uDE00=/*x*/1", "a\u3000=/*x*/1")) {
			check(sql);
		}
	}

	@Test
	void findsTheSameMatchesInRandomText() {
		final String[] tokens = { " ", " ", "\n", "\t", "a", "b.c", "col", "in", "IN", "like", "Like", "regexp", "=",
				">", "<", "!", "^", "!=", ">=", "<=", "<>", ",", "(", ")", "'", "'x'", "N'y'", "1", "true", "%", "{",
				"}", "/*", "*/", "/*p*/", "/*q*/1", "/*r*/(1,2)", "/*s*/'v'", "/*#t*/", "/*$u*/w", "/*if x*/",
				"/*end*/", "--", "date '2020'", "interval '1' day", "/", "*", "+", "\uD83D\uDE00" };
		final Random random = new Random(20261220);
		int matched = 0;
		for (int i = 0; i < 60_000; i++) {
			final String sql = IntStream.range(0, 1 + random.nextInt(14))
					.mapToObj(n -> tokens[random.nextInt(tokens.length)]).collect(Collectors.joining());
			if (check(sql) > 0) {
				matched++;
			}
		}
		assertTrue(matched > 10_000, "inputs with a match: " + matched);
	}

	@Test
	void parsesLongTextWithoutWhitespaceQuickly() {
		// Trying every start takes minutes for this text.
		final String columns = IntStream.range(0, 3000).mapToObj(i -> "e.column_" + i).collect(Collectors.joining(","));
		final String conditions = IntStream.range(0, 300).mapToObj(i -> " AND e.c" + i + "=/*p" + i + "*/0")
				.collect(Collectors.joining());
		final String sql = "SELECT " + columns + " FROM e WHERE 1=1" + conditions;
		assertTimeoutPreemptively(Duration.ofSeconds(20), () -> {
			assertEquals(300, scalar.parseSql(sql).size());
			SqlParser.getInstance().parse(null, sql);
		});
	}
}
