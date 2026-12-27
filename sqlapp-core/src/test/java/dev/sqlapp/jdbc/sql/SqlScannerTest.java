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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.jdbc.sql.SqlScanner.Kind;
import dev.sqlapp.jdbc.sql.SqlScanner.TokenBuffer;

/**
 * Unit tests for {@link SqlScanner} and {@link SqlLexicalSettings}.
 */
class SqlScannerTest {

	private record Token(Kind kind, int start, int end, boolean unterminated) {
		String text(final String sql) {
			return sql.substring(start, end);
		}

		boolean matchesKeyword(final CharSequence sql, final String upperAsciiKeyword) {
			return kind == Kind.WORD && SqlScanner.matchesAsciiIgnoreCase(sql, start, end, upperAsciiKeyword);
		}

		boolean isSymbol(final CharSequence sql, final char c) {
			return kind == Kind.SYMBOL && end - start == 1 && sql.charAt(start) == c;
		}
	}

	private static List<Token> nonWhitespace(final String sql, final SqlLexicalSettings settings) {
		final TokenBuffer buf = SqlScanner.scan(sql, settings);
		final List<Token> result = new ArrayList<>();
		for (int i = 0; i < buf.size(); i++) {
			if (buf.kind(i) != Kind.WHITESPACE) {
				result.add(new Token(buf.kind(i), buf.start(i), buf.end(i), buf.isUnterminated(i)));
			}
		}
		return result;
	}

	@Test
	void preservesExactStartAndEndOffsetsAcrossTokenKinds() {
		final String sql = "SELECT 123, 1.5e-2, 'a''b', \"col\" -- note\n/*blk*/ +";
		final TokenBuffer buf = SqlScanner.scan(sql, SqlLexicalSettings.standard());

		// Contiguous non-overlapping coverage of the whole input.
		int cursor = 0;
		for (int i = 0; i < buf.size(); i++) {
			assertEquals(cursor, buf.start(i), "token " + i);
			assertTrue(buf.end(i) > buf.start(i), "token " + i);
			assertFalse(buf.isUnterminated(i), "token " + i);
			cursor = buf.end(i);
		}
		assertEquals(sql.length(), cursor);

		final List<Token> tokens = nonWhitespace(sql, SqlLexicalSettings.standard());
		assertEquals(11, tokens.size());
		assertEquals(Kind.WORD, tokens.get(0).kind());
		assertTrue(tokens.get(0).matchesKeyword(sql, "SELECT"));
		assertEquals(0, tokens.get(0).start());
		assertEquals(6, tokens.get(0).end());

		assertEquals(Kind.NUMBER, tokens.get(1).kind());
		assertEquals("123", tokens.get(1).text(sql));
		assertEquals(Kind.SYMBOL, tokens.get(2).kind());
		assertTrue(tokens.get(2).isSymbol(sql, ','));

		assertEquals(Kind.NUMBER, tokens.get(3).kind());
		assertEquals("1.5e-2", tokens.get(3).text(sql));

		assertEquals(Kind.STRING_LITERAL, tokens.get(5).kind());
		assertEquals("'a''b'", tokens.get(5).text(sql));

		assertEquals(Kind.QUOTED_IDENTIFIER, tokens.get(7).kind());
		assertEquals("\"col\"", tokens.get(7).text(sql));

		assertEquals(Kind.LINE_COMMENT, tokens.get(8).kind());
		assertEquals("-- note", tokens.get(8).text(sql));

		assertEquals(Kind.BLOCK_COMMENT, tokens.get(9).kind());
		assertEquals("/*blk*/", tokens.get(9).text(sql));

		assertEquals(Kind.SYMBOL, tokens.get(10).kind());
		assertTrue(tokens.get(10).isSymbol(sql, '+'));
	}

	@Test
	void supportsPrefixedStringsAndDialectQuotingSettings() {
		// Standard SQL: N'...', X'...', B'...', doubled quotes; backslash is literal.
		final String stdSql = "SELECT N'a''b', X'0A', B'101', 'c\\'";
		final List<Token> std = nonWhitespace(stdSql, SqlLexicalSettings.standard());
		assertEquals(Kind.STRING_LITERAL, std.get(1).kind());
		assertEquals("N'a''b'", std.get(1).text(stdSql));
		assertEquals("X'0A'", std.get(3).text(stdSql));
		assertEquals("B'101'", std.get(5).text(stdSql));
		assertEquals("'c\\'", std.get(7).text(stdSql));

		// MySQL-style: backslash escapes, backtick identifiers, # line comments.
		final SqlLexicalSettings mysql = SqlLexicalSettings.builder()
				.backslashEscapes(true)
				.backtickQuotedIdentifiers(true)
				.hashLineComments(true)
				.build();
		final String mysqlSql = "SELECT `a``b`, 'x\\'y' # hash comment\nFROM t";
		final List<Token> myTokens = nonWhitespace(mysqlSql, mysql);
		assertEquals(Kind.QUOTED_IDENTIFIER, myTokens.get(1).kind());
		assertEquals("`a``b`", myTokens.get(1).text(mysqlSql));
		assertEquals(Kind.STRING_LITERAL, myTokens.get(3).kind());
		assertEquals("'x\\'y'", myTokens.get(3).text(mysqlSql));
		assertEquals(Kind.LINE_COMMENT, myTokens.get(4).kind());
		assertEquals("# hash comment", myTokens.get(4).text(mysqlSql));

		// With hashLineComments=false, # is a symbol.
		final List<Token> stdHash = nonWhitespace("SELECT # 1", SqlLexicalSettings.standard());
		assertEquals(Kind.SYMBOL, stdHash.get(1).kind());
		assertTrue(stdHash.get(1).isSymbol("SELECT # 1", '#'));

		// SQL Server-style: bracket identifiers.
		final SqlLexicalSettings mssql = SqlLexicalSettings.builder().bracketQuotedIdentifiers(true).build();
		final String mssqlSql = "SELECT [a]]b] FROM [t]";
		final List<Token> msTokens = nonWhitespace(mssqlSql, mssql);
		assertEquals(Kind.QUOTED_IDENTIFIER, msTokens.get(1).kind());
		assertEquals("[a]]b]", msTokens.get(1).text(mssqlSql));
		assertEquals(Kind.QUOTED_IDENTIFIER, msTokens.get(3).kind());
		assertEquals("[t]", msTokens.get(3).text(mssqlSql));

		// PostgreSQL-style: $tag$...$tag$, E'...', $1 remains a word.
		final SqlLexicalSettings pg = SqlLexicalSettings.builder().dollarQuotedStrings(true).build();
		final String pgSql = "SELECT $$a'b$$, $tag$c$$d$tag$, E'e\\'f', $1";
		final List<Token> pgTokens = nonWhitespace(pgSql, pg);
		assertEquals(Kind.STRING_LITERAL, pgTokens.get(1).kind());
		assertEquals("$$a'b$$", pgTokens.get(1).text(pgSql));
		assertEquals(Kind.STRING_LITERAL, pgTokens.get(3).kind());
		assertEquals("$tag$c$$d$tag$", pgTokens.get(3).text(pgSql));
		assertEquals(Kind.STRING_LITERAL, pgTokens.get(5).kind());
		assertEquals("E'e\\'f'", pgTokens.get(5).text(pgSql));
		assertEquals(Kind.WORD, pgTokens.get(7).kind());
		assertEquals("$1", pgTokens.get(7).text(pgSql));

		// Oracle-style: q'[...]', nq'{...}', q'!...!'.
		final SqlLexicalSettings ora = SqlLexicalSettings.builder().alternativeQuoting(true).build();
		final String oraSql = "SELECT q'[a'b]', nq'{c}d}', q'!e'f!'";
		final List<Token> oraTokens = nonWhitespace(oraSql, ora);
		assertEquals(Kind.STRING_LITERAL, oraTokens.get(1).kind());
		assertEquals("q'[a'b]'", oraTokens.get(1).text(oraSql));
		assertEquals(Kind.STRING_LITERAL, oraTokens.get(3).kind());
		assertEquals("nq'{c}d}'", oraTokens.get(3).text(oraSql));
		assertEquals(Kind.STRING_LITERAL, oraTokens.get(5).kind());
		assertEquals("q'!e'f!'", oraTokens.get(5).text(oraSql));
	}

	@Test
	void distinguishesNestedAndNonNestedBlockCommentsAndOpaqueComments() {
		final String sql = "SELECT /* outer /* inner */ still outer */ 1";

		final List<Token> nested = nonWhitespace(sql,
				SqlLexicalSettings.builder().nestedBlockComments(true).build());
		assertEquals(3, nested.size());
		assertEquals(Kind.BLOCK_COMMENT, nested.get(1).kind());
		assertEquals("/* outer /* inner */ still outer */", nested.get(1).text(sql));
		assertEquals(Kind.NUMBER, nested.get(2).kind());

		final List<Token> flat = nonWhitespace(sql, SqlLexicalSettings.standard());
		assertEquals(Kind.BLOCK_COMMENT, flat.get(1).kind());
		assertEquals("/* outer /* inner */", flat.get(1).text(sql));
		assertEquals(Kind.WORD, flat.get(2).kind());
		assertEquals("still", flat.get(2).text(sql));

		// Opaque block comments helper.
		assertTrue(SqlScanner.isOpaqueBlockComment("/*+ HINT */", 0, 11));
		assertTrue(SqlScanner.isOpaqueBlockComment("/*!50000 SELECT 1 */", 0, 20));
		assertTrue(SqlScanner.isOpaqueBlockComment("/*M!100000 SELECT 1 */", 0, 22));
		assertTrue(SqlScanner.isOpaqueBlockComment("/*T! SELECT 1 */", 0, 16));
		assertTrue(SqlScanner.isOpaqueBlockComment("/** doc */", 0, 10));
		assertFalse(SqlScanner.isOpaqueBlockComment("/*if x*/", 0, 8));
		assertFalse(SqlScanner.isOpaqueBlockComment("/*id*/", 0, 6));
	}

	@Test
	void marksUnterminatedQuotesAndCommentsWithoutThrowingOrLooping() {
		final List<Token> quote = nonWhitespace("SELECT 'unterminated", SqlLexicalSettings.standard());
		assertEquals(2, quote.size());
		assertEquals(Kind.STRING_LITERAL, quote.get(1).kind());
		assertTrue(quote.get(1).unterminated());
		assertEquals(7, quote.get(1).start());
		assertEquals(20, quote.get(1).end());

		final List<Token> ident = nonWhitespace("SELECT \"unterminated", SqlLexicalSettings.standard());
		assertEquals(Kind.QUOTED_IDENTIFIER, ident.get(1).kind());
		assertTrue(ident.get(1).unterminated());

		final List<Token> block = nonWhitespace("SELECT /* unterminated", SqlLexicalSettings.standard());
		assertEquals(Kind.BLOCK_COMMENT, block.get(1).kind());
		assertTrue(block.get(1).unterminated());

		final List<Token> nestedBlock = nonWhitespace("SELECT /* a /* b */",
				SqlLexicalSettings.builder().nestedBlockComments(true).build());
		assertEquals(Kind.BLOCK_COMMENT, nestedBlock.get(1).kind());
		assertTrue(nestedBlock.get(1).unterminated());

		final List<Token> dollar = nonWhitespace("SELECT $tag$unterminated",
				SqlLexicalSettings.builder().dollarQuotedStrings(true).build());
		assertEquals(Kind.STRING_LITERAL, dollar.get(1).kind());
		assertTrue(dollar.get(1).unterminated());

		final List<Token> alt = nonWhitespace("SELECT q'[unterminated",
				SqlLexicalSettings.builder().alternativeQuoting(true).build());
		assertEquals(Kind.STRING_LITERAL, alt.get(1).kind());
		assertTrue(alt.get(1).unterminated());
	}

	@Test
	void allowsUnbalancedParenthesesForUnevaluatedTemplates() {
		final String sql = "SELECT /*if a*/ (1 /*else*/ (2 /*end*/ )";
		final List<Token> tokens = nonWhitespace(sql, SqlLexicalSettings.standard());
		assertEquals(9, tokens.size());
		assertTrue(tokens.stream().noneMatch(Token::unterminated));
	}

	@Test
	void defaultDialectProvidesStandardLexicalSettingsAndNullSettingsFallsBackToStandard() {
		final Dialect defaultDialect = DialectResolver.getInstance().getDefaultDialect();
		assertEquals(SqlLexicalSettings.standard(), defaultDialect.getSqlLexicalSettings());

		final TokenBuffer buf = SqlScanner.scan("SELECT 1", null);
		assertEquals(3, buf.size());
		assertTrue(buf.matchesKeyword(0, "SELECT"));
	}

	@Test
	void supportsDoubleQuoteAndBacktickBackslashEscapes() {
		final SqlLexicalSettings dq = SqlLexicalSettings.builder().doubleQuoteBackslashEscapes(true).build();
		final String dqSql = "SELECT \"a\\\"b\" FROM t";
		final List<Token> dqTokens = nonWhitespace(dqSql, dq);
		assertEquals(Kind.QUOTED_IDENTIFIER, dqTokens.get(1).kind());
		assertEquals("\"a\\\"b\"", dqTokens.get(1).text(dqSql));

		// With default false, \" closes the double-quoted identifier at the quote.
		final List<Token> stdDq = nonWhitespace(dqSql, SqlLexicalSettings.standard());
		assertEquals("\"a\\\"", stdDq.get(1).text(dqSql));

		final SqlLexicalSettings bt = SqlLexicalSettings.builder()
				.backtickQuotedIdentifiers(true)
				.backtickBackslashEscapes(true)
				.build();
		final String btSql = "SELECT `a\\`b` FROM t";
		final List<Token> btTokens = nonWhitespace(btSql, bt);
		assertEquals(Kind.QUOTED_IDENTIFIER, btTokens.get(1).kind());
		assertEquals("`a\\`b`", btTokens.get(1).text(btSql));

		final SqlLexicalSettings btNoEsc = SqlLexicalSettings.builder().backtickQuotedIdentifiers(true).build();
		final List<Token> btPlain = nonWhitespace(btSql, btNoEsc);
		assertEquals("`a\\`", btPlain.get(1).text(btSql));
	}

	@Test
	void supportsDashLineCommentWhitespaceRequirement() {
		final SqlLexicalSettings mysql = SqlLexicalSettings.builder().dashLineCommentRequiresWhitespace(true).build();

		// Without whitespace after --, dashes are symbols (e.g. MySQL 1--2 or --foo).
		final List<Token> noWs = nonWhitespace("SELECT 1--2", mysql);
		assertEquals(5, noWs.size());
		assertEquals(Kind.NUMBER, noWs.get(1).kind());
		assertEquals(Kind.SYMBOL, noWs.get(2).kind());
		assertEquals(Kind.SYMBOL, noWs.get(3).kind());
		assertEquals(Kind.NUMBER, noWs.get(4).kind());

		final List<Token> dashWord = nonWhitespace("SELECT --foo", mysql);
		assertEquals(4, dashWord.size());
		assertEquals(Kind.SYMBOL, dashWord.get(1).kind());
		assertEquals(Kind.SYMBOL, dashWord.get(2).kind());
		assertEquals(Kind.WORD, dashWord.get(3).kind());

		// Space, tab, newline, or EOF after -- starts a line comment.
		final List<Token> space = nonWhitespace("SELECT -- comment\n1", mysql);
		assertEquals(Kind.LINE_COMMENT, space.get(1).kind());
		assertEquals("-- comment", space.get(1).text("SELECT -- comment\n1"));

		final List<Token> tab = nonWhitespace("SELECT --\tcomment", mysql);
		assertEquals(Kind.LINE_COMMENT, tab.get(1).kind());

		final List<Token> nl = nonWhitespace("SELECT --\n1", mysql);
		assertEquals(Kind.LINE_COMMENT, nl.get(1).kind());
		assertEquals(Kind.NUMBER, nl.get(2).kind());

		final List<Token> eof = nonWhitespace("SELECT --", mysql);
		assertEquals(Kind.LINE_COMMENT, eof.get(1).kind());
		assertEquals("--", eof.get(1).text("SELECT --"));
	}

	@Test
	void scansHexNumbersAndDigitUnderscoresAccurately() {
		final String hexSql = "SELECT 0x1E+5, 0X1a_2F-1";
		final List<Token> hex = nonWhitespace(hexSql, SqlLexicalSettings.standard());
		assertEquals(Kind.NUMBER, hex.get(1).kind());
		assertEquals("0x1E", hex.get(1).text(hexSql));
		assertEquals(Kind.SYMBOL, hex.get(2).kind());
		assertTrue(hex.get(2).isSymbol(hexSql, '+'));
		assertEquals(Kind.NUMBER, hex.get(3).kind());
		assertEquals("5", hex.get(3).text(hexSql));

		assertEquals(Kind.NUMBER, hex.get(5).kind());
		assertEquals("0X1a_2F", hex.get(5).text(hexSql));
		assertEquals(Kind.SYMBOL, hex.get(6).kind());
		assertTrue(hex.get(6).isSymbol(hexSql, '-'));
		assertEquals(Kind.NUMBER, hex.get(7).kind());
		assertEquals("1", hex.get(7).text(hexSql));

		final String numSql = "SELECT 1_000, 1_000.25_0e+1_0, 1_";
		final List<Token> nums = nonWhitespace(numSql, SqlLexicalSettings.standard());
		assertEquals(Kind.NUMBER, nums.get(1).kind());
		assertEquals("1_000", nums.get(1).text(numSql));
		assertEquals(Kind.NUMBER, nums.get(3).kind());
		assertEquals("1_000.25_0e+1_0", nums.get(3).text(numSql));
		// Trailing underscore is not between digits.
		assertEquals(Kind.NUMBER, nums.get(5).kind());
		assertEquals("1", nums.get(5).text(numSql));
		assertEquals(Kind.WORD, nums.get(6).kind());
		assertEquals("_", nums.get(6).text(numSql));
	}

	@Test
	void countSqlSyntaxBuilderCopiesAllLexicalSettings() {
		final SqlLexicalSettings custom = SqlLexicalSettings.builder()
				.backslashEscapes(true)
				.doubleQuoteBackslashEscapes(true)
				.backtickBackslashEscapes(true)
				.dollarQuotedStrings(true)
				.alternativeQuoting(true)
				.bracketQuotedIdentifiers(true)
				.backtickQuotedIdentifiers(true)
				.hashLineComments(true)
				.dashLineCommentRequiresWhitespace(true)
				.nestedBlockComments(true)
				.build();
		final dev.sqlapp.jdbc.sql.count.CountSqlSyntax syntax = dev.sqlapp.jdbc.sql.count.CountSqlSyntax.builder()
				.lexicalSettings(custom)
				.build();
		assertEquals(custom, syntax.toLexicalSettings());
	}

	@Test
	void scanRangeNeverReadsPastEndOffsetWhenCloserIsOutsideRange() {
		final SqlLexicalSettings nested = SqlLexicalSettings.builder().nestedBlockComments(true).build();
		final SqlLexicalSettings pg = SqlLexicalSettings.builder().dollarQuotedStrings(true).build();
		final SqlLexicalSettings oracle = SqlLexicalSettings.builder().alternativeQuoting(true).build();

		assertRangeBounded("SELECT /* open\n close */", "\n", SqlLexicalSettings.standard(), Kind.BLOCK_COMMENT);
		assertRangeBounded("SELECT /* outer /* inner */\n close */", "\n", nested, Kind.BLOCK_COMMENT);
		assertRangeBounded("SELECT 'open\n close'", "\n", SqlLexicalSettings.standard(), Kind.STRING_LITERAL);
		assertRangeBounded("SELECT \"open\n close\"", "\n", SqlLexicalSettings.standard(), Kind.QUOTED_IDENTIFIER);
		assertRangeBounded("SELECT $tag$open\n close$tag$", "\n", pg, Kind.STRING_LITERAL);
		assertRangeBounded("SELECT q'[open\n close]'", "\n", oracle, Kind.STRING_LITERAL);
	}

	private static void assertRangeBounded(final String sql, final String cutMarker,
			final SqlLexicalSettings settings, final Kind expectedLastKind) {
		final int endOffset = sql.indexOf(cutMarker);
		final TokenBuffer buf = SqlScanner.scanRange(sql, 0, endOffset, settings);
		assertTrue(buf.size() > 0, sql);
		for (int i = 0; i < buf.size(); i++) {
			final int idx = i;
			assertTrue(buf.end(idx) <= endOffset, () -> "token " + idx + " exceeded endOffset in: " + sql);
		}
		final int last = buf.size() - 1;
		assertEquals(expectedLastKind, buf.kind(last), sql);
		assertEquals(endOffset, buf.end(last), sql);
		assertTrue(buf.isUnterminated(last), sql);
	}
}
