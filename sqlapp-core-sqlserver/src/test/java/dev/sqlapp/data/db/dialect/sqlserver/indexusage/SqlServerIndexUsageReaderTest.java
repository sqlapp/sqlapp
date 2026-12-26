/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlserver.indexusage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.time.Instant;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.DialectResolver;

class SqlServerIndexUsageReaderTest {

	@Test
	void supportedVersions() {
		for (final int major : new int[] { 13, 14, 15, 16 }) {
			assertInstanceOf(SqlServerIndexUsageReader.class, DialectResolver.getInstance()
					.getDialect("Microsoft SQL Server", major, 0, null).createIndexUsageReader());
		}
		assertNull(DialectResolver.getInstance().getDialect("Microsoft SQL Server", 12, 0, 2000)
				.createIndexUsageReader());
	}

	@Test
	void localTimeIsMovedToUtc() {
		assertEquals(-9 * 3600, SqlServerIndexUsageReader.offset(1_000_000, 1_000_000 + 9 * 3600 + 1));
		assertEquals(19800, SqlServerIndexUsageReader.offset(1_019_800, 1_000_000));
	}

	@Test
	void countersStartWithTheLaterOfInstanceAndDatabase() {
		final Instant early = Instant.EPOCH;
		final Instant late = Instant.EPOCH.plusSeconds(1);
		assertEquals(late, SqlServerIndexUsageReader.since(early, late, false));
		assertEquals(late, SqlServerIndexUsageReader.since(late, early, false));
		assertNull(SqlServerIndexUsageReader.since(late, early, true));
		assertNull(SqlServerIndexUsageReader.since(late, null, false));
	}
}
