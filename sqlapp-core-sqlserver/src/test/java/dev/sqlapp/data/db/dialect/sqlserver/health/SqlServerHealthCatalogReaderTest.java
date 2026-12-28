/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlserver.health;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.health.SequenceUsage;

class SqlServerHealthCatalogReaderTest {

	private static final String PRODUCT = "Microsoft SQL Server";

	@Test
	void supportedFrom2016() {
		for (final int major : new int[] { 13, 14, 15, 16, 17 }) {
			assertInstanceOf(SqlServerHealthCatalogReader.class,
					DialectResolver.getInstance().getDialect(PRODUCT, major, 0, null).createHealthCatalogReader());
		}
		assertNull(DialectResolver.getInstance().getDialect(PRODUCT, 12, 0, 2000).createHealthCatalogReader());
	}

	@Test
	void lastUsedValueOnlyWhereItExists() {
		assertTrue(SqlServerHealthCatalogReader.sequenceSql(true).contains("last_used_value"));
		assertFalse(SqlServerHealthCatalogReader.sequenceSql(false).contains("last_used_value"));
	}

	@Test
	void identityRangeFollowsTheType() {
		final SequenceUsage last = usage("tinyint", 3, 0, "254");
		assertFalse(last.exhausted());
		assertEquals(1, last.remaining().intValueExact());
		assertTrue(usage("tinyint", 3, 0, "255").exhausted());
		assertTrue(usage("bigint", 19, 0, "9223372036854775807").exhausted());
		assertTrue(usage("numeric", 5, 0, "99999").exhausted());
		assertEquals(0, usage("int", 10, 0, null).used().signum());
	}

	private static SequenceUsage usage(final String type, final int precision, final int scale, final String last) {
		return SequenceUsage.of(SqlServerHealthCatalogReader.identity(
				SqlServerHealthCatalogReader.column("dbo", "t", "id", type, precision, scale), BigDecimal.ONE,
				BigDecimal.ONE, last == null ? null : new BigDecimal(last)));
	}
}
