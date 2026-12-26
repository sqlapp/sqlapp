/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.tidb.metadata;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class TiDb75ColumnReaderTest {
	private static final String DDL = """
			CREATE TABLE `t` (
			  `id` int(11) DEFAULT NULL,
			  `token` varchar(36) DEFAULT (uuid()),
			  `s` varchar(10) DEFAULT 'uuid()',
			  `e` enum('x DEFAULT (y)','z') DEFAULT 'z',
			  `q` varchar(20) DEFAULT 'it''s DEFAULT (no)'
			) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin""";

	@Test
	void tellsExpressionDefaultsFromLiteralsInShowCreateTable() {
		assertTrue(TiDb75ColumnReader.isExpressionDefault(DDL, "token"));
		assertFalse(TiDb75ColumnReader.isExpressionDefault(DDL, "s"), "string literal uuid()");
		assertFalse(TiDb75ColumnReader.isExpressionDefault(DDL, "e"), "DEFAULT ( inside the type");
		assertFalse(TiDb75ColumnReader.isExpressionDefault(DDL, "q"), "DEFAULT ( inside the literal");
		assertThrows(IllegalStateException.class, () -> TiDb75ColumnReader.isExpressionDefault(DDL, "id2"));
	}
}
