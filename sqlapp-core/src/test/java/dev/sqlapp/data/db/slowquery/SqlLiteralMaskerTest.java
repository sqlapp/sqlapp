/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.slowquery;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.slowquery.SqlLiteralMasker.Options;
import dev.sqlapp.data.db.slowquery.SqlLiteralMasker.Result;

class SqlLiteralMaskerTest {

	@Test
	void masksStringsNumbersBinaryAndCommentsOnPostgres() {
		String sql = "SELECT col1, \"col2\", t2_a FROM orders /* outer /* nested secret_c */ still */ "
				+ "-- line secret_l\n"
				+ "WHERE name = 'Alice''s' AND code = E'esc\\'val\\\\' AND tag = $q$dollar_secret$q$ "
				+ "AND u = U&'d\\0061t' AND b = B'1010' AND x = X'CAFE' "
				+ "AND amount > 123.45 AND ratio < .5e-2 AND n = 1_000 AND h = 0x1A_2B "
				+ "AND id = $1 ORDER BY 1 LIMIT 100";
		Result r = SqlLiteralMasker.mask(sql, Options.POSTGRES);
		assertTrue(r.maskable());
		assertNotNull(r.maskedText());
		assertNotNull(r.fingerprint());
		assertEquals(64, r.fingerprint().length());

		// Identifiers and parameters preserved
		assertTrue(r.maskedText().contains("col1"));
		assertTrue(r.maskedText().contains("\"col2\""));
		assertTrue(r.maskedText().contains("t2_a"));
		assertTrue(r.maskedText().contains("$1"));

		// Every literal and comment content removed
		for (String secret : List.of("secret_c", "secret_l", "Alice", "esc", "dollar_secret", "0061", "1010", "CAFE",
				"123.45", "1_000", "1A_2B", "100")) {
			assertFalse(r.maskedText().contains(secret), "leaked: " + secret + " in " + r.maskedText());
		}
		assertTrue(r.maskedText().contains("ORDER BY ? LIMIT ?"));
	}

	@Test
	void failsClosedOnAmbiguousOrUnclosedPostgresText() {
		// Backslash in ordinary PostgreSQL string depends on standard_conforming_strings
		assertFalse(SqlLiteralMasker.mask("SELECT 'secret\\path'", Options.POSTGRES).maskable());
		// Unclosed single quote
		assertFalse(SqlLiteralMasker.mask("SELECT 'unclosed_secret", Options.POSTGRES).maskable());
		// Unclosed escape string ending with backslash
		assertFalse(SqlLiteralMasker.mask("SELECT E'unclosed\\'", Options.POSTGRES).maskable());
		// Unclosed dollar quote
		assertFalse(SqlLiteralMasker.mask("SELECT $tag$unclosed_secret", Options.POSTGRES).maskable());
		// Unclosed nested block comment
		assertFalse(SqlLiteralMasker.mask("SELECT /* outer /* inner */ still_open", Options.POSTGRES).maskable());
		// Unclosed double quote
		assertFalse(SqlLiteralMasker.mask("SELECT \"unclosed_id", Options.POSTGRES).maskable());
	}

	@Test
	void handlesSqlServerQuotedIdentifierAndBrackets() {
		String sql = "SELECT [col 1], \"double_val\", @p1, @1, @@ROWCOUNT FROM [dbo].[t1] "
				+ "WHERE a = N'secret_n' AND b = 0xDEADBEEF AND c = 42";

		Result on = SqlLiteralMasker.mask(sql, Options.SQL_SERVER_QUOTED_IDENTIFIER_ON);
		assertTrue(on.maskable());
		assertTrue(on.maskedText().contains("[col 1]"));
		assertTrue(on.maskedText().contains("\"double_val\""));
		assertTrue(on.maskedText().contains("@p1"));
		assertTrue(on.maskedText().contains("@1"));
		assertTrue(on.maskedText().contains("@@ROWCOUNT"));
		assertFalse(on.maskedText().contains("secret_n"));
		assertFalse(on.maskedText().contains("DEADBEEF"));
		assertFalse(on.maskedText().contains("42"));

		Result off = SqlLiteralMasker.mask(sql, Options.SQL_SERVER_QUOTED_IDENTIFIER_OFF_OR_UNKNOWN);
		assertTrue(off.maskable());
		assertTrue(off.maskedText().contains("[col 1]"));
		assertFalse(off.maskedText().contains("double_val"), "double-quoted literal must be masked when QUOTED_IDENTIFIER is OFF/unknown");

		// Unclosed bracket identifier fails closed
		assertFalse(SqlLiteralMasker.mask("SELECT [unclosed", Options.SQL_SERVER_QUOTED_IDENTIFIER_ON).maskable());

		// T-SQL backslash + newline line-continued binary literals must not leak second line
		Result splitLf = SqlLiteralMasker.mask("SELECT 0x0102\\\nABCDEF, 0x\\\r\nFACE01",
				Options.SQL_SERVER_QUOTED_IDENTIFIER_ON);
		assertTrue(splitLf.maskable());
		assertFalse(splitLf.maskedText().contains("ABCDEF"), "leaked hex continuation: " + splitLf.maskedText());
		assertFalse(splitLf.maskedText().contains("FACE01"), "leaked hex continuation: " + splitLf.maskedText());
		assertEquals("SELECT ?, ?", splitLf.maskedText());
	}

	@Test
	void keepsBacktickIdentifiersOfMySqlDigests() {
		Result r = SqlLiteralMasker.mask("SELECT `c 1` , `it's` , \"SECRET\" FROM `2024` WHERE `id` = 99 LIMIT ? ",
				Options.MYSQL_DIGEST);
		assertEquals("SELECT `c 1` , `it's` , ? FROM `2024` WHERE `id` = ? LIMIT ? ", r.maskedText());
		assertFalse(SqlLiteralMasker.mask("SELECT `we`ird` FROM `t`", Options.MYSQL_DIGEST).maskable());
		// 5.7 and 8.0 differ in trailing white space only
		assertEquals(SqlLiteralMasker.mask("CALL `p` ( ) ", Options.MYSQL_DIGEST).fingerprint(),
				SqlLiteralMasker.mask("CALL `p` ( )", Options.MYSQL_DIGEST).fingerprint());
	}

	@Test
	void masksOracleQuoting() {
		Result r = SqlLiteralMasker.mask("SELECT /*+ FULL(t) */ q'[it's SECRET]', nq'!SECRET'!', N'SECRET''s', 'C:\\', "
				+ "\"Col 1\", q, seq#1 FROM v$x WHERE id = :1 AND b = :b1 AND n = 42", Options.ORACLE);
		assertEquals("SELECT   ?, ?, ?, ?, \"Col 1\", q, seq#1 FROM v$x WHERE id = :? AND b = :b1 AND n = ?",
				r.maskedText());
		assertFalse(SqlLiteralMasker.mask("SELECT q'[SECRET]", Options.ORACLE).maskable());
		assertFalse(SqlLiteralMasker.mask("SELECT q'", Options.ORACLE).maskable());
	}

	@Test
	void fingerprintNormalizesWhitespaceParamsAndPlaceholderLists() {
		Result a = SqlLiteralMasker.mask("SELECT * FROM t WHERE id = $1 AND status IN (1, 2, 3)", Options.POSTGRES);
		Result b = SqlLiteralMasker.mask("SELECT   *\nFROM t WHERE  id = $2   AND status IN ( 99 , 100 )",
				Options.POSTGRES);
		assertTrue(a.maskable());
		assertTrue(b.maskable());
		assertEquals(a.fingerprint(), b.fingerprint());

		Result c = SqlLiteralMasker.mask("SELECT * FROM other_table WHERE id = $1", Options.POSTGRES);
		assertNotEquals(a.fingerprint(), c.fingerprint());
	}

	@Test
	void notMaskableResultHasNullTextAndFingerprint() {
		Result r = SqlLiteralMasker.mask("SELECT 'unclosed_SECRET_999'", Options.POSTGRES);
		assertTrue(r.maskable());

		Result bad = SqlLiteralMasker.mask("SELECT 'unclosed_SECRET_999", Options.POSTGRES);
		assertFalse(bad.maskable());
		assertNull(bad.maskedText());
		assertNull(bad.fingerprint());
	}
}
