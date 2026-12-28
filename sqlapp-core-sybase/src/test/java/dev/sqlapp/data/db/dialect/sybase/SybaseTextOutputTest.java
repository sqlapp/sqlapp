/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sybase;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Map;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.jdbc.sql.SqlParser;

/** SQL text output of two-way SQL. */
class SybaseTextOutputTest {

	private static String sql(final Dialect dialect, final String template, final Object value) {
		return SqlParser.getInstance().parse(dialect, template).eval(Map.of("v", value)).getSql();
	}

	@Test
	void booleansOfABitTypeAreNumbers() {
		assertEquals("1", sql(DialectHolder.defaultDialect, "/*#v;literal*/", true));
		assertEquals("0", sql(DialectHolder.defaultDialect, "/*#v;literal*/", false));
	}
}
