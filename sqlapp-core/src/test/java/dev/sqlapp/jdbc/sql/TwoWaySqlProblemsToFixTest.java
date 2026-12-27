/**
 * Copyright (C) 2026-2026 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core.
 *
 * sqlapp-core is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.jdbc.sql;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.exceptions.SqlParseException;
import dev.sqlapp.exceptions.SqlSecurityException;
import dev.sqlapp.jdbc.sql.node.SqlNode;

/**
 * Phase 1 specification tests for every row of "Problems to fix" in
 * {@code docs/development/two-way-sql-v1-spec.md}.
 * <p>
 * Each test asserts the corrected v1.0 behavior and is disabled until the phase
 * that fixes it.
 */
class TwoWaySqlProblemsToFixTest {

	private final SqlParser parser = SqlParser.getInstance();
	private final Dialect dialect = DialectResolver.getInstance().getDefaultDialect();

	private static String normalize(final String sql) {
		return sql.replaceAll("\\s+", " ").replaceAll(",\\s*", ", ").trim();
	}

	private static List<Object> bindValues(final SqlParameterCollection evaluated) {
		return evaluated.getBindParameters().stream().flatMap(BindParameterHolder::stream).map(BindParameter::getValue)
				.toList();
	}

	@Test
	@Disabled("Phase 3: reserved /*end*/ must take precedence over bind and separate adjacent tokens")
	void endFollowedImmediatelyByKeywordDoesNotBecomeBind() {
		final SqlNode node = parser.parse(dialect, "SELECT * FROM t WHERE 1 = 1 /*if f*/ AND x=1 /*end*/AND y=2");

		final SqlParameterCollection whenTrue = node.eval(Map.of("f", true));
		assertEquals("SELECT * FROM t WHERE 1 = 1 AND x=1 AND y=2", normalize(whenTrue.getSql()));
		assertEquals(List.of(), bindValues(whenTrue));

		final SqlParameterCollection whenFalse = node.eval(Map.of("f", false));
		assertEquals("SELECT * FROM t WHERE 1 = 1 AND y=2", normalize(whenFalse.getSql()));
		assertEquals(List.of(), bindValues(whenFalse));
	}

	@Test
	@Disabled("Phase 3: reserved /*if(f)*/ must not require whitespace after the comment")
	void ifWithParenthesizedConditionAndNoFollowingWhitespaceWorks() {
		final SqlNode node = parser.parse(dialect, "SELECT 0/*if(f)*/+1/*end*/ FROM t");

		final SqlParameterCollection whenTrue = node.eval(Map.of("f", true));
		assertEquals("SELECT 0+1 FROM t", normalize(whenTrue.getSql()));
		assertEquals(List.of(), bindValues(whenTrue));

		final SqlParameterCollection whenFalse = node.eval(Map.of("f", false));
		assertEquals("SELECT 0 FROM t", normalize(whenFalse.getSql()));
		assertEquals(List.of(), bindValues(whenFalse));
	}

	@Test
	@Disabled("Phase 3: scanner must not parse directives inside string literals or line comments")
	void directivesInsideStringLiteralsAndLineCommentsArePreservedVerbatim() {
		final String sql = "SELECT '/*a*/1' AS s -- /*a*/1\nFROM t";
		final SqlParameterCollection evaluated = parser.parse(dialect, sql).eval(Map.of("a", 99));
		assertEquals(sql, evaluated.getSql());
		assertEquals(List.of(), bindValues(evaluated));
	}

	@Test
	@Disabled("Phase 3: string literal sample must consume doubled single quotes")
	void escapedSingleQuoteSampleIsConsumedWhole() {
		final SqlParameterCollection evaluated = parser.parse(dialect, "SELECT /*x*/'O''Brien' FROM t")
				.eval(Map.of("x", "Alice"));
		assertEquals("SELECT ? FROM t", normalize(evaluated.getSql()));
		assertEquals(List.of("Alice"), bindValues(evaluated));
	}

	@Test
	@Disabled("Phase 3: numeric sample must stop before semicolon, arithmetic operator and cast")
	void numericSampleStopsBeforeSemicolonOperatorAndCast() {
		final SqlParameterCollection semi = parser.parse(dialect, "SELECT /*x*/1;").eval(Map.of("x", 10));
		assertEquals("SELECT ?;", normalize(semi.getSql()));
		assertEquals(List.of(10), bindValues(semi));

		final SqlParameterCollection plus = parser.parse(dialect, "SELECT /*x*/1+2").eval(Map.of("x", 10));
		assertEquals("SELECT ?+2", normalize(plus.getSql()));
		assertEquals(List.of(10), bindValues(plus));

		final SqlParameterCollection cast = parser.parse(dialect, "SELECT /*x*/1::int").eval(Map.of("x", 10));
		assertEquals("SELECT ?::int", normalize(cast.getSql()));
		assertEquals(List.of(10), bindValues(cast));
	}

	@Test
	@Disabled("Phase 3: parenthesized sample list must respect quoted parentheses")
	void parenthesizedSampleListWithQuotedClosingParenIsConsumedWhole() {
		final SqlParameterCollection evaluated = parser.parse(dialect, "SELECT * FROM t WHERE name IN /*ids*/('a)b','c')")
				.eval(Map.of("ids", List.of("x", "y")));
		assertEquals("SELECT * FROM t WHERE name IN (?, ?)", normalize(evaluated.getSql()));
		assertEquals(List.of("x", "y"), bindValues(evaluated));
	}

	@Test
	@Disabled("Phase 3: operator lookback must require word boundaries and never split identifiers")
	void identifierEndingWithInIsNotSplitByListBind() {
		final SqlParameterCollection evaluated = parser.parse(dialect, "SELECT domain /*ids*/(1,2) FROM t")
				.eval(Map.of("ids", List.of(10, 20)));
		assertEquals("SELECT domain (?, ?) FROM t", normalize(evaluated.getSql()));
		assertEquals(List.of(10, 20), bindValues(evaluated));
	}

	@Test
	@Disabled("Phase 4: long NOT IN list must retain column, keep NOT IN and join chunks with AND")
	void notInListOver1000ValuesSplitsWithColumnAndAnd() {
		final List<Integer> ids = new ArrayList<>(1001);
		for (int i = 1; i <= 1001; i++) {
			ids.add(i);
		}
		final SqlParameterCollection evaluated = parser.parse(dialect, "SELECT * FROM t WHERE c NOT IN /*ids*/(0)")
				.eval(Map.of("ids", ids));
		final String sql = normalize(evaluated.getSql());
		assertTrue(sql.startsWith("SELECT * FROM t WHERE ( c NOT IN (?"), sql);
		assertTrue(sql.contains(") AND c NOT IN (?) )"), sql);
		assertEquals(ids, bindValues(evaluated));
	}

	@Test
	@Disabled("Phase 4: byte[] must be treated as one scalar bind even inside IN list")
	void byteArrayIsBoundAsSingleScalarElementInList() {
		final byte[] payload = new byte[] { 1, 2, 3 };
		final SqlParameterCollection evaluated = parser.parse(dialect, "SELECT * FROM t WHERE data IN /*x*/(0)")
				.eval(Map.of("x", payload));
		assertEquals("SELECT * FROM t WHERE data IN (?)", normalize(evaluated.getSql()));
		final List<Object> values = bindValues(evaluated);
		assertEquals(1, values.size());
		assertArrayEquals(payload, assertInstanceOf(byte[].class, values.get(0)));
	}

	@Test
	@Disabled("Phase 3: /*id*/ 0 must bind and /* id */0 must fail as ambiguous")
	void spacedSampleBindsAndLeadingSpaceBeforeSampleFails() {
		final SqlParameterCollection spacedSample = parser.parse(dialect, "SELECT /*id*/ 0 FROM t")
				.eval(Map.of("id", 7));
		assertEquals("SELECT ? FROM t", normalize(spacedSample.getSql()));
		assertEquals(List.of(7), bindValues(spacedSample));

		assertThrows(SqlParseException.class, () -> parser.parse(dialect, "SELECT /* id */0 FROM t"));
	}

	@Test
	@Disabled("Phase 3: block /*else*/ must work as branch and -- elseif must fail with guidance")
	void blockElseBranchWorksAndLineElseifFails() {
		final SqlNode node = parser.parse(dialect, "SELECT /*if flag*/ 1 /*else*/ 2 /*end*/ FROM t");
		assertEquals("SELECT 1 FROM t", normalize(node.eval(Map.of("flag", true)).getSql()));
		assertEquals("SELECT 2 FROM t", normalize(node.eval(Map.of("flag", false)).getSql()));

		assertThrows(SqlParseException.class,
				() -> parser.parse(dialect, "SELECT /*if a*/ 1\n-- elseif b\n 2\n/*end*/ FROM t"));
	}

	@Test
	@Disabled("Phase 5: text output must require an explicit mode and reject unsafe values without stripping")
	void replaceOutputRequiresModeAndRejectsUnsafeValue() {
		assertThrows(SqlParseException.class, () -> parser.parse(dialect, "SELECT /*$x*/z FROM t"));

		final SqlNode orderBy = parser.parse(dialect, "SELECT * FROM t ORDER BY /*$x;orderBy*/z");
		assertThrows(SqlSecurityException.class, () -> orderBy.eval(Map.of("x", "a; DROP TABLE t")));
	}

	@Test
	@Disabled("Phase 5: /*query(...)*/ is removed and unknown/removed directives must fail at parse time")
	void queryDirectiveWithUnknownKeyFailsAtParseTime() {
		assertThrows(SqlParseException.class, () -> parser.parse(dialect, "/*query(fetchSzie=10)*/\nSELECT 1"));
	}
}
