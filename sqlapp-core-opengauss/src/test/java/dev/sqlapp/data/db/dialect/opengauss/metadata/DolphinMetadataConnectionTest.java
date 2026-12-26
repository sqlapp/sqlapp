/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.opengauss.metadata;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class DolphinMetadataConnectionTest {
	@Test
	void writesDoubleQuotedNamesWithBackquotes() {
		assertEquals("SELECT `a`, `Mixed Case` FROM t", DolphinMetadataConnection.rewrite("SELECT \"a\", \"Mixed Case\" FROM t"));
		// An escaped double quote stays in the name; a backquote in it is doubled.
		assertEquals("SELECT `a\"b`, `c``d`", DolphinMetadataConnection.rewrite("SELECT \"a\"\"b\", \"c`d\""));
		assertEquals("SELECT `x` FROM `t`", DolphinMetadataConnection.rewrite("SELECT `x` FROM `t`"));
	}

	@Test
	void keepsLiteralsAndComments() {
		String sql = "SELECT '\"no\"', 'it''s \"x\"', 'back\\'slash \"y\"' -- \"comment\"\n/* \"block\" */ FROM t";
		assertEquals(sql, DolphinMetadataConnection.rewrite(sql));
	}

	@Test
	void callsThePostgresFormatForQuoteIdentAndFormat() {
		assertEquals("SELECT pg_catalog.format('%I', n.nspname) FROM n",
				DolphinMetadataConnection.rewrite("SELECT quote_ident(n.nspname) FROM n"));
		assertEquals("SELECT pg_catalog.format('%I', x)",
				DolphinMetadataConnection.rewrite("SELECT pg_catalog.quote_ident(x)"));
		assertEquals("SELECT pg_catalog.format('%s', x), pg_catalog.format('%s', y)",
				DolphinMetadataConnection.rewrite("SELECT format('%s', x), pg_catalog.format('%s', y)"));
		// Only calls are rewritten.
		assertEquals("SELECT format_type(t.oid, NULL), quote_ident_x, t.format FROM t",
				DolphinMetadataConnection.rewrite("SELECT format_type(t.oid, NULL), quote_ident_x, t.format FROM t"));
		assertNull(DolphinMetadataConnection.rewrite(null));
	}

	@Test
	void findsSqlModes() {
		assertTrue(DolphinMetadataConnection.hasMode("sql_mode_strict, PIPES_AS_CONCAT", "pipes_as_concat"));
		assertFalse(DolphinMetadataConnection.hasMode("sql_mode_strict,ansi_quotes", "pipes_as_concat"));
		assertFalse(DolphinMetadataConnection.hasMode("", "pipes_as_concat"));
	}
}
