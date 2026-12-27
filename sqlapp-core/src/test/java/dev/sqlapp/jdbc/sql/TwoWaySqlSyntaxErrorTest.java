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

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.exceptions.SqlParseException;
import dev.sqlapp.jdbc.sql.node.SqlNode;

/**
 * Syntax error diagnostics (error type, line, column, opener line/column) and
 * Phase 3 parser rules (control flow, samples, default value literals).
 */
class TwoWaySqlSyntaxErrorTest {

	private final SqlParser parser = SqlParser.getInstance();
	private final Dialect dialect = DialectResolver.getInstance().getDefaultDialect();

	private static SqlParseException assertParseError(final Dialect dialect, final String sql) {
		return assertThrows(SqlParseException.class, () -> SqlParser.getInstance().parse(dialect, sql), sql);
	}

	@Test
	void unclosedIfReportsEndAndOpenerPosition() {
		final String sql = "SELECT *\nFROM t\nWHERE /*if flag*/ a = 1";
		final SqlParseException e = assertParseError(dialect, sql);
		assertEquals(3, e.getOpenerLine());
		assertEquals(7, e.getOpenerColumn());
		assertTrue(e.getLine() >= 3);
		assertTrue(e.getMessage().contains("line 3, column 7"), e.getMessage());
	}

	@Test
	void unclosedForReportsOpenerPosition() {
		final String sql = "SELECT 1\n  /*for x : items*/\n  AND a = /*x*/1";
		final SqlParseException e = assertParseError(dialect, sql);
		assertEquals(2, e.getOpenerLine());
		assertEquals(3, e.getOpenerColumn());
	}

	@Test
	void orphanEndReportsPosition() {
		final String sql = "SELECT 1\n  /*end*/";
		final SqlParseException e = assertParseError(dialect, sql);
		assertEquals(2, e.getLine());
		assertEquals(3, e.getColumn());
		assertEquals(0, e.getOpenerLine());
	}

	@Test
	void orphanElseReportsPosition() {
		final String sql = "SELECT 1\n    /*else*/ 2";
		final SqlParseException e = assertParseError(dialect, sql);
		assertEquals(2, e.getLine());
		assertEquals(5, e.getColumn());
	}

	@Test
	void elseInsideForReportsBranchAndOpenerPosition() {
		final String sql = "SELECT 1\n/*for x : xs*/\n  /*else*/\n/*end*/";
		final SqlParseException e = assertParseError(dialect, sql);
		assertEquals(3, e.getLine());
		assertEquals(3, e.getColumn());
		assertEquals(2, e.getOpenerLine());
		assertEquals(1, e.getOpenerColumn());
	}

	@Test
	void duplicateElseAndElseIfAfterElseReportPositions() {
		final SqlParseException dup = assertParseError(dialect,
				"/*if a*/\n1\n/*else*/\n2\n/*else*/\n3\n/*end*/");
		assertEquals(5, dup.getLine());
		assertEquals(1, dup.getColumn());
		assertEquals(1, dup.getOpenerLine());
		assertEquals(1, dup.getOpenerColumn());

		final SqlParseException afterElse = assertParseError(dialect,
				"/*if a*/\n1\n-- else\n2\n/*else if b*/\n3\n/*end*/");
		assertEquals(5, afterElse.getLine());
		assertEquals(1, afterElse.getColumn());
		assertEquals(1, afterElse.getOpenerLine());
		assertEquals(1, afterElse.getOpenerColumn());
	}

	@Test
	void elseifSuggestsElseIfForBothBlockAndLineForms() {
		final SqlParseException block = assertParseError(dialect,
				"/*if a*/ 1 /*elseif b*/ 2 /*end*/");
		assertEquals(1, block.getLine());
		assertEquals(12, block.getColumn());
		assertTrue(block.getMessage().contains("else if"), block.getMessage());

		final SqlParseException line = assertParseError(dialect,
				"/*if a*/ 1\n  -- elseif b\n2\n/*end*/");
		assertEquals(2, line.getLine());
		assertEquals(3, line.getColumn());
		assertEquals(1, line.getOpenerLine());
		assertEquals(1, line.getOpenerColumn());
		assertTrue(line.getMessage().contains("else if"), line.getMessage());
	}

	@Test
	void emptyConditionsAndMalformedControlDirectivesFail() {
		final SqlParseException emptyIf = assertParseError(dialect, "SELECT /*if   */ 1 /*end*/");
		assertEquals(1, emptyIf.getLine());
		assertEquals(8, emptyIf.getColumn());

		final SqlParseException emptyElseIf = assertParseError(dialect, "/*if a*/ 1\n-- else if   \n2\n/*end*/");
		assertEquals(2, emptyElseIf.getLine());
		assertEquals(1, emptyElseIf.getColumn());
		assertEquals(1, emptyElseIf.getOpenerLine());

		final SqlParseException badFor = assertParseError(dialect, "/*for invalid*/ x /*end*/");
		assertEquals(1, badFor.getLine());
		assertEquals(1, badFor.getColumn());

		final SqlParseException badInclude = assertParseError(dialect, "/*include unquoted*/");
		assertEquals(1, badInclude.getLine());
		assertEquals(1, badInclude.getColumn());
	}

	@Test
	void unknownPercentDirectiveFailsWithPosition() {
		final SqlParseException e = assertParseError(dialect, "SELECT\n  /*%unknown*/ 1");
		assertEquals(2, e.getLine());
		assertEquals(3, e.getColumn());
	}

	@Test
	void ambiguousCommentBeforeSampleAndUnsupportedSampleTokenFail() {
		final SqlParseException spacedId = assertParseError(dialect, "SELECT /* id */0 FROM t");
		assertEquals(1, spacedId.getLine());
		assertEquals(8, spacedId.getColumn());

		final SqlParseException multiWordComment = assertParseError(dialect, "SELECT /*fix this*/0 FROM t");
		assertEquals(1, multiWordComment.getLine());
		assertEquals(8, multiWordComment.getColumn());

		final SqlParseException unsupportedSample = assertParseError(dialect, "SELECT /*name*/unknown_ident FROM t");
		assertEquals(1, unsupportedSample.getLine());
		assertEquals(16, unsupportedSample.getColumn());

		final SqlParseException unclosedParenSample = assertParseError(dialect, "SELECT * FROM t WHERE id IN /*ids*/(1, 2");
		assertEquals(1, unclosedParenSample.getLine());
		assertEquals(36, unclosedParenSample.getColumn());
	}

	@Test
	void unterminatedStringAndBlockCommentFailWithPosition() {
		final SqlParseException unterminatedStr = assertParseError(dialect, "SELECT /*a*/1\nFROM t WHERE s = 'unterminated");
		assertEquals(2, unterminatedStr.getLine());
		assertEquals(18, unterminatedStr.getColumn());

		final SqlParseException unterminatedComment = assertParseError(dialect, "SELECT 1\n/* unclosed");
		assertEquals(2, unterminatedComment.getLine());
		assertEquals(1, unterminatedComment.getColumn());
	}

	@Test
	void blockElseIfAndLineElseOutsideIfWorkCorrectly() {
		final SqlNode node = parser.parse(dialect,
				"SELECT /*if a*/ 1 /*else if b*/ 2 /*else*/ 3 /*end*/ FROM t");
		assertEquals("SELECT 1 FROM t", node.eval(Map.of("a", true, "b", false)).getSql().replaceAll("\\s+", " ").trim());
		assertEquals("SELECT 2 FROM t", node.eval(Map.of("a", false, "b", true)).getSql().replaceAll("\\s+", " ").trim());
		assertEquals("SELECT 3 FROM t", node.eval(Map.of("a", false, "b", false)).getSql().replaceAll("\\s+", " ").trim());

		// Outside /*if*/, -- else is an ordinary SQL comment.
		final String outsideElse = "SELECT 1\n-- else ordinary comment\nFROM t";
		assertEquals(outsideElse, parser.parse(dialect, outsideElse).eval(Map.of()).getSql());
	}

	@Test
	void dialectDefaultValueLiteralIsAcceptedAsBindSample() {
		final Dialect customDialect = new Dialect(() -> null) {
			@Override
			protected void registerDataType() {
				super.registerDataType();
				getDbDataTypes().getDbTypeStrict(DataType.TIMESTAMP).setDefaultValueLiteral("SYSDATETIME()");
			}
		};
		final SqlParameterCollection evaluated = parser.parse(customDialect,
				"SELECT * FROM t WHERE created_at > /*ts*/SYSDATETIME()").eval(Map.of("ts", "2026-01-01"));
		assertEquals("SELECT * FROM t WHERE created_at > ?", evaluated.getSql());
		assertEquals(List.of("2026-01-01"),
				evaluated.getBindParameters().stream().flatMap(BindParameterHolder::stream)
						.map(BindParameter::getValue).toList());
	}

	@Test
	void lineElseInlineSqlUsesOriginalPositionAndSharedBlockStack() {
		final String badSql = "SELECT\n/*if a*/\n  A\n-- else B /*%bad*/\n/*end*/\nFROM t";
		final SqlParseException e = assertParseError(dialect, badSql);
		assertEquals(4, e.getLine());
		assertEquals(11, e.getColumn());

		final String nestedSql = "SELECT\n/*if a*/\n  A\n-- else /*if f*/ B\n/*end*/\n/*end*/\nFROM t";
		final SqlNode node = parser.parse(dialect, nestedSql);
		assertEquals("SELECT A FROM t",
				node.eval(Map.of("a", true, "f", false)).getSql().replaceAll("\\s+", " ").trim());
		assertEquals("SELECT B FROM t",
				node.eval(Map.of("a", false, "f", true)).getSql().replaceAll("\\s+", " ").trim());
		assertEquals("SELECT FROM t",
				node.eval(Map.of("a", false, "f", false)).getSql().replaceAll("\\s+", " ").trim());

		// Multi-line block comment started on '-- else' line fails with position and guidance
		final String multiLineComment = "SELECT\n/*if a*/\n  A\n-- else B /* long\n comment */ C\n/*end*/\nFROM t";
		final SqlParseException commentErr = assertParseError(dialect, multiLineComment);
		assertEquals(4, commentErr.getLine());
		assertEquals(11, commentErr.getColumn());
		assertTrue(commentErr.getMessage().contains("/*else*/"), commentErr.getMessage());

		final String multiLineBind = "SELECT\n/*if a*/\n  A\n-- else c = /*x\n*/0\n/*end*/\nFROM t";
		final SqlParseException bindErr = assertParseError(dialect, multiLineBind);
		assertEquals(4, bindErr.getLine());
		assertEquals(13, bindErr.getColumn());
		assertTrue(bindErr.getMessage().contains("/*else*/"), bindErr.getMessage());

		// Single-line block comment on '-- else' line continues to work
		final String singleLineComment = "SELECT\n/*if a*/\n  A\n-- else B /* note */ C\n/*end*/\nFROM t";
		final SqlNode okNode = parser.parse(dialect, singleLineComment);
		assertEquals("SELECT B /* note */ C FROM t",
				okNode.eval(Map.of("a", false)).getSql().replaceAll("\\s+", " ").trim());
	}

	@Test
	void directiveRemovalSeparatesOnlyJoiningTokensAcrossAllZeroOutputNodes() {
		// ParameterMarkerNode and QueryNode boundaries
		assertEquals("SELECT 1 FROM t",
				parser.parse(dialect, "SELECT 1/*%param x;type=INT*/FROM t").eval(Map.of()).getSql());
		assertEquals("SELECT 1 FROM t",
				parser.parse(dialect, "SELECT 1/*%statement fetchSize=10*/FROM t").eval(Map.of()).getSql());

		// Same quotes, string prefix + quote, number + decimal point, operator-forming symbols
		assertEquals("SELECT 'a' 'b'",
				parser.parse(dialect, "SELECT 'a'/*if f*/x/*end*/'b'").eval(Map.of("f", false)).getSql());
		assertEquals("SELECT \"a\" \"b\"",
				parser.parse(dialect, "SELECT \"a\"/*if f*/x/*end*/\"b\"").eval(Map.of("f", false)).getSql());
		assertEquals("SELECT N 'b'",
				parser.parse(dialect, "SELECT N/*if f*/x/*end*/'b'").eval(Map.of("f", false)).getSql());
		assertEquals("SELECT 1 .5",
				parser.parse(dialect, "SELECT 1/*if f*/x/*end*/.5").eval(Map.of("f", false)).getSql());
		assertEquals("SELECT a < = b",
				parser.parse(dialect, "SELECT a </*if f*/x/*end*/= b").eval(Map.of("f", false)).getSql());
		assertEquals("SELECT a - - b",
				parser.parse(dialect, "SELECT a -/*if f*/x/*end*/- b").eval(Map.of("f", false)).getSql());
		assertEquals("SELECT a / * b",
				parser.parse(dialect, "SELECT a //*%param x*/* b").eval(Map.of()).getSql());

		// Non-joining pairs must NOT insert a space
		assertEquals("SELECT 0+1",
				parser.parse(dialect, "SELECT 0/*if f*/+1/*end*/").eval(Map.of("f", true)).getSql());
		assertEquals("SELECT a, b",
				parser.parse(dialect, "SELECT /*if f*/a/*end*/, b").eval(Map.of("f", true)).getSql());
		assertEquals("SELECT (a)",
				parser.parse(dialect, "SELECT (/*if f*/a/*end*/)").eval(Map.of("f", true)).getSql());
		assertEquals("SELECT t1.col",
				parser.parse(dialect, "SELECT t1/*%param x*/.col").eval(Map.of()).getSql());
	}

	@Test
	void inLookbackDoesNotBreakExpressionsWithOver1000Values() {
		final List<Integer> ids = java.util.stream.IntStream.rangeClosed(1, 1001).boxed().toList();
		for (final String expr : List.of("a::int", "a + c", "a COLLATE x")) {
			final String sql = "SELECT * FROM t WHERE " + expr + " IN /*ids*/(0)";
			final SqlParameterCollection evaluated = parser.parse(dialect, sql).eval(Map.of("ids", ids));
			assertTrue(evaluated.getSql().startsWith("SELECT * FROM t WHERE " + expr + " IN (?,"),
					evaluated.getSql());
			assertEquals(1001, evaluated.getBindParameters().stream().flatMap(BindParameterHolder::stream).count());
		}
		// Qualified column with spaces around '.' must stay intact when split
		final Dialect limited = new Dialect(null) {
			@Override
			public int getMaxInListSize() {
				return 1000;
			}
		};
		final SqlParameterCollection qualifiedSpaced = parser.parse(limited,
				"SELECT * FROM t WHERE a . c IN /*ids*/(0)").eval(Map.of("ids", ids));
		final String qSql = qualifiedSpaced.getSql().replaceAll("\\s+", " ").trim();
		assertTrue(qSql.contains("a . c IN (?,") && qSql.contains("OR a . c IN (?)"), qSql);
		assertEquals(1001, qualifiedSpaced.getBindParameters().stream().flatMap(BindParameterHolder::stream).count());
	}

	@Test
	void numericSampleFollowedImmediatelyByLettersFailsWithPosition() {
		final SqlParseException fromErr = assertParseError(dialect, "SELECT /*x*/1FROM t");
		assertEquals(1, fromErr.getLine());
		assertEquals(13, fromErr.getColumn());

		final SqlParseException suffixErr = assertParseError(dialect, "SELECT\n  /*x*/1y FROM t");
		assertEquals(2, suffixErr.getLine());
		assertEquals(8, suffixErr.getColumn());

		// Valid numeric forms supported by SqlScanner remain accepted
		for (final String sample : List.of("0x1F", "1e3", "1_000", "1.5e-2")) {
			final SqlParameterCollection evaluated = parser.parse(dialect, "SELECT /*x*/" + sample + " FROM t")
					.eval(Map.of("x", 42));
			assertEquals("SELECT ? FROM t", evaluated.getSql(), sample);
			assertEquals(List.of(42),
					evaluated.getBindParameters().stream().flatMap(BindParameterHolder::stream)
							.map(BindParameter::getValue).toList());
		}
	}
}
