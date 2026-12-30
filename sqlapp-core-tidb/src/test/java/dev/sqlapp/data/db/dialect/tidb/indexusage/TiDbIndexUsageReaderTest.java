/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.tidb.indexusage;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.DialectResolver;

class TiDbIndexUsageReaderTest {

	@Test
	void enabledFromTiDb75() {
		for (final int[] version : new int[][] { { 7, 5, 0 }, { 7, 6, 0 }, { 8, 5, 4 }, { 8, 5, 6 } }) {
			assertInstanceOf(TiDbIndexUsageReader.class,
					DialectResolver.getInstance().getDialect("TiDB", version[0], version[1], version[2])
							.createIndexUsageReader());
		}
	}

	@Test
	void formatsIndexKeyText() {
		assertEquals("a", TiDbIndexUsageReader.keyText("a", null, null, "A"));
		assertEquals("a(10)", TiDbIndexUsageReader.keyText("a", null, "10", "A"));
		assertEquals("a DESC", TiDbIndexUsageReader.keyText("a", null, null, "D"));
		assertEquals("lower(`a`)", TiDbIndexUsageReader.keyText(null, "lower(`a`)", null, "A"));
	}
}
