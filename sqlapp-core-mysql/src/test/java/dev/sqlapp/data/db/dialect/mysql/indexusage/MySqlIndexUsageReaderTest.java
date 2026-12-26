/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mysql.indexusage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.DialectResolver;

class MySqlIndexUsageReaderTest {

	@Test
	void supportedVersions() {
		for (final int[] version : new int[][] { { 5, 7, 44 }, { 8, 0, 0 }, { 8, 0, 46 }, { 8, 4, 0 }, { 9, 5, 0 } }) {
			assertInstanceOf(MySqlIndexUsageReader.class, DialectResolver.getInstance()
					.getDialect("MySQL", version[0], version[1], version[2]).createIndexUsageReader());
		}
		assertNull(DialectResolver.getInstance().getDialect("MySQL", 5, 6, 40).createIndexUsageReader());
	}

	@Test
	void keyShowsWhatDiffersFromAPlainColumn() {
		assertEquals("a", MySqlIndexUsageReader.keyText("a", null, null, "A"));
		assertEquals("a(10) DESC", MySqlIndexUsageReader.keyText("a", null, "10", "D"));
		assertEquals("(`a` + 1)", MySqlIndexUsageReader.keyText(null, "(`a` + 1)", null, "A"));
	}

	@Test
	void onlyColumnsOfTheVersionAreRead() {
		assertFalse(MySqlIndexUsageReader.indexSql(Set.of()).contains("IS_VISIBLE"));
		assertTrue(MySqlIndexUsageReader.indexSql(Set.of("IS_VISIBLE", "EXPRESSION")).contains("EXPRESSION AS"));
		assertTrue(MySqlIndexUsageReader.indexSql(Set.of("IGNORED")).contains("CASE IGNORED"));
	}

	@Test
	void partitionsBelongToTheirTable() {
		assertEquals("t", MySqlIndexUsageReader.withoutPartition("t#P#p0#SP#s1"));
		assertEquals("t", MySqlIndexUsageReader.withoutPartition("t#p#p0"));
		assertEquals("t#1", MySqlIndexUsageReader.withoutPartition("t#1"));
	}
}
