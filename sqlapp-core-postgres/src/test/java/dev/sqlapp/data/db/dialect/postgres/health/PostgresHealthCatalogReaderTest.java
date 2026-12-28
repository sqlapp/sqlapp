/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.postgres.health;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.health.ColumnRange;
import dev.sqlapp.data.db.health.IndexState.Status;

class PostgresHealthCatalogReaderTest {

	@Test
	void supportedFromPostgres10() {
		for (final int major : new int[] { 10, 12, 16, 18 }) {
			assertInstanceOf(PostgresHealthCatalogReader.class,
					DialectResolver.getInstance().getDialect("PostgreSQL", major, 0, null).createHealthCatalogReader());
		}
		assertNull(DialectResolver.getInstance().getDialect("PostgreSQL", 9, 6, null).createHealthCatalogReader());
	}

	@Test
	void progressViewOnlyFrom12() {
		assertFalse(PostgresHealthCatalogReader.indexSql(11).contains("pg_stat_progress_create_index"));
		assertTrue(PostgresHealthCatalogReader.indexSql(12).contains("pg_stat_progress_create_index"));
	}

	@Test
	void indexStatus() {
		assertEquals(Status.USABLE, PostgresHealthCatalogReader.status(true, "i", false, true));
		assertEquals(Status.USABLE, PostgresHealthCatalogReader.status(false, "i", true, true));
		assertEquals(Status.UNDECIDED, PostgresHealthCatalogReader.status(false, "i", false, true));
		assertEquals(Status.INVALID, PostgresHealthCatalogReader.status(false, "i", false, false));
		assertEquals(Status.INCOMPLETE_PARTITIONED, PostgresHealthCatalogReader.status(false, "I", false, false));
	}

	@Test
	void columnRanges() {
		assertEquals("2147483647", range("integer", -1).max().toPlainString());
		// numeric(9,2) has 7 digits before the point; numeric(5,-2) has 7 too
		assertEquals("9999999", range("numeric", ((9 << 16) | 2) + 4).max().toPlainString());
		assertEquals("9999999", range("numeric", ((5 << 16) | (-2 & 0x7FF)) + 4).max().toPlainString());
		assertNull(range("numeric", -1).max());
		assertNull(range("text", -1).max());
	}

	private static ColumnRange range(final String type, final int modifier) {
		return PostgresHealthCatalogReader.column("s", "t", "c", type, type, modifier);
	}
}
