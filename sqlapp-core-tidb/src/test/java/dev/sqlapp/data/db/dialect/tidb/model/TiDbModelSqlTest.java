/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.tidb.model;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;

class TiDbModelSqlTest {
	@Test
	void refusesStatefulExpressionsWithoutRejectingOrdinaryQuotedText() {
		assertTrue(TiDbModelSql.isPure("SELECT 'GET_LOCK(' AS note, 1 AS id /* GET_LOCK() */"));
		assertFalse(TiDbModelSql.isPure("SELECT get_lock /* comment */ ('x', 1)"));
		assertFalse(TiDbModelSql.isPure("SELECT `GET_LOCK`('x', 1)"));
		assertFalse(TiDbModelSql.isPure("SELECT \"GET_LOCK\"('x', 1)"));
		assertFalse(TiDbModelSql.isPure("SELECT NEXT VALUE FOR sequence_name"));
		assertFalse(TiDbModelSql.isPure("SELECT @x := 1"));
		assertFalse(TiDbModelSql.isPure("SELECT /*! GET_LOCK('x', 1) */ 1"));
		assertTrue(TiDbModelSql.isPure("SELECT SUM(value) FROM source_table"));
	}
}
