/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.postgres.indexusage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.DialectResolver;

class PostgresIndexUsageReaderTest {

	@Test
	void supportedVersions() {
		for (int major = 10; major <= 18; major++) {
			assertInstanceOf(PostgresIndexUsageReader.class,
					DialectResolver.getInstance().getDialect("PostgreSQL", major, 0, null).createIndexUsageReader());
		}
		assertNull(DialectResolver.getInstance().getDialect("PostgreSQL", 9, 6, null).createIndexUsageReader());
	}

	@Test
	void columnsOfNewerVersionsAreNotReadBefore() {
		assertFalse(PostgresIndexUsageReader.indexSql(10).contains("indnkeyatts"));
		assertTrue(PostgresIndexUsageReader.indexSql(11).contains("indnkeyatts"));
		assertFalse(PostgresIndexUsageReader.indexSql(14).contains("indnullsnotdistinct"));
		assertTrue(PostgresIndexUsageReader.indexSql(15).contains("indnullsnotdistinct"));
		assertFalse(PostgresIndexUsageReader.indexSql(15).contains("lastscan"));
		assertTrue(PostgresIndexUsageReader.indexSql(16).contains("lastscan"));
		assertFalse(PostgresIndexUsageReader.environmentSql(14).contains("pg_stat_archiver"));
		assertTrue(PostgresIndexUsageReader.environmentSql(15).contains("pg_stat_archiver"));
	}

	@Test
	void keyText() {
		assertEquals("a", PostgresIndexUsageReader.keyText("a", null, null, null, 0));
		assertEquals("a DESC", PostgresIndexUsageReader.keyText("a", null, null, null, 3));
		assertEquals("a DESC NULLS LAST", PostgresIndexUsageReader.keyText("a", null, null, null, 1));
		assertEquals("a COLLATE x text_pattern_ops {y=1} NULLS FIRST",
				PostgresIndexUsageReader.keyText("a", "x", "text_pattern_ops", "{y=1}", 2));
	}
}
