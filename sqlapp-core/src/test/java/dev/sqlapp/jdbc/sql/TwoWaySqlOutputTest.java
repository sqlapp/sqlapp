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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import dev.sqlapp.exceptions.SqlParseException;
import dev.sqlapp.exceptions.SqlSecurityException;

/** Text output: {@code /*#expr;mode*&#47;} and {@code /*$expr;mode*&#47;sample}. */
class TwoWaySqlOutputTest {

	private static String sql(final String template, final Object value) {
		final Map<String, Object> context = new HashMap<>();
		context.put("v", value);
		return SqlParser.getInstance().parse(null, template).eval(context).getSql();
	}

	private static void refused(final String template, final Object value) {
		final SqlSecurityException error = assertThrows(SqlSecurityException.class, () -> sql(template, value),
				String.valueOf(value));
		assertTrue(error.getMessage().contains("/*"), error.getMessage());
	}

	private static String parseError(final String template) {
		return assertThrows(SqlParseException.class, () -> SqlParser.getInstance().parse(null, template), template)
				.getMessage();
	}

	@Test
	void oneModeIsRequired() {
		for (final String template : List.of("SELECT /*#v*/", "SELECT /*$v*/a", "SELECT /*# v ;*/")) {
			final String message = parseError(template);
			assertTrue(message.contains("identifier, literal, orderBy, raw"), message);
		}
		parseError("SELECT /*#v;literal;raw*/");
		parseError("SELECT /*#v;quoted*/");
		parseError("SELECT /*$v;length=3*/ALL_USERS");
		parseError("SELECT /*$v;sqlKeywordCheck=true*/a");
		parseError("SELECT /*#;raw*/");
		assertEquals("SELECT 'a'", sql("SELECT /*# v ; LITERAL */", "a"));
	}

	@Test
	void identifierIsQuotedAsAWhole() {
		assertEquals("FROM \"my table\"", sql("FROM /*#v;identifier*/", "my table"));
		assertEquals("FROM \"\"\"x\"\"; DROP TABLE t; --\"", sql("FROM /*#v;identifier*/", "\"x\"; DROP TABLE t; --"));
		assertEquals("FROM \"s\".t", sql("FROM /*$v;identifier*/dbo.t", "s"));
		assertEquals("SELECT \"c\", b", sql("SELECT /*$v;identifier*/a, b", "c"));
		assertEquals("SELECT \"c\" FROM t", sql("SELECT /*$v;identifier*/ \"a b\" FROM t", "c"));
		refused("FROM /*#v;identifier*/", null);
		refused("FROM /*#v;identifier*/", "");
		refused("FROM /*#v;identifier*/", "a\0b");
		refused("FROM /*#v;identifier*/", 1);
	}

	@Test
	void literalFollowsTheValueType() {
		assertEquals("= 'O''Reilly'", sql("= /*$v;literal*/'x'", "O'Reilly"));
		assertEquals("= NULL", sql("= /*#v;literal*/", null));
		assertEquals("= ''", sql("= /*#v;literal*/", ""));
		assertEquals("= -1 AND b", sql("= /*$v;literal*/+5 AND b", -1));
		assertEquals("= 0.00000001", sql("= /*#v;literal*/", new BigDecimal("1E-8")));
		assertEquals("= 1.5", sql("= /*#v;literal*/", 1.5d));
		assertEquals("= TRUE", sql("= /*#v;literal*/", true));
		for (final Object value : new Object[] { Double.NaN, Float.POSITIVE_INFINITY, new byte[] { 1 }, List.of(1),
				LocalDate.of(2026, 1, 2), OffsetDateTime.now(), DayOfWeek.MONDAY, "a\\b", "a\0b" }) {
			refused("= /*#v;literal*/", value);
		}
	}

	@Test
	void orderByAcceptsOnlyAnOrderingList() {
		for (final String list : List.of("a", "t.a DESC, \"b c\" ASC NULLS LAST", "a nulls first,\n b", " a ")) {
			assertEquals("ORDER BY " + list, sql("ORDER BY /*$v;orderBy*/x, y", list));
		}
		for (final String list : new String[] { null, "", "1", "a b", "upper(a)", "a; DROP TABLE t", "a -- x",
				"a /* x */", "*", "t.*", "a,", ",a", "a NULLS", "a DESC ASC", "a + 1", "'a'", "\"a" }) {
			refused("ORDER BY /*$v;orderBy*/x, y", list);
		}
	}

	@Test
	void orderByReplacesTheListOnItsLine() {
		assertEquals("ORDER BY a LIMIT 10", sql("ORDER BY /*$v;orderBy*/x DESC, t.\"y\" NULLS LAST LIMIT 10", "a"));
		assertEquals("ORDER BY a\nLIMIT 10", sql("ORDER BY /*$v;orderBy*/x,y\nLIMIT 10", "a"));
		// A list that goes on to the next line cannot be replaced as a whole.
		parseError("ORDER BY /*$v;orderBy*/x,\n y");
	}

	@Test
	void rawIsUnchanged() {
		assertEquals("WHERE a = 1; --", sql("WHERE /*#v;raw*/", "a = 1; --"));
		assertEquals("use app_dev;", sql("use app/*#v;raw*/;", "_dev"));
		assertEquals("use app;", sql("use app/*#v;raw*/;", ""));
		assertEquals("FROM x y", sql("FROM /*$v;raw*/a.b.c y", "x"));
		assertEquals("IN (1, 2) AND c", sql("IN /*$v;raw*/(0) AND c", "(1, 2)"));
		assertEquals("ORDER BY a ASC", sql("ORDER BY a /*$v;raw*/DESC", "ASC"));
		refused("WHERE /*#v;raw*/", null);
		refused("WHERE /*#v;raw*/", List.of("a"));
	}

	@Test
	void aReplacementNeedsASampleOnTheSameLine() {
		for (final String template : List.of("SELECT /*$v;raw*/", "SELECT /*$v;raw*/\na", "SELECT /*$v;identifier*/ FROM t",
				"SELECT /*$v;literal*/a", "SELECT /*$v;literal*/?", "SELECT /*$v;identifier*/'a'",
				"ORDER BY /*$v;orderBy*/ LIMIT 1")) {
			final String message = parseError(template);
			assertTrue(message.contains("sample"), message);
		}
	}

	@Test
	void modelReferencesFailOutsideTransform() {
		for (final String body : List.of("$ref", "$source", "$ref('m')", "$ source(\"s\")")) {
			final String message = parseError("SELECT *\nFROM /*" + body + "*/m");
			assertTrue(message.contains("Transform"), message);
		}
		assertEquals("SELECT \"x\"", SqlParser.getInstance().parse(null, "SELECT /*$reference;identifier*/a")
				.eval(Map.of("reference", "x")).getSql());
	}
}
