/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mariadb.indexusage;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.DialectResolver;

class MariadbIndexUsageReaderTest {

	@Test
	void supportedVersions() {
		for (final int[] version : new int[][] { { 10, 5 }, { 10, 11 }, { 11, 4 }, { 11, 8 }, { 12, 1 } }) {
			assertInstanceOf(MariadbIndexUsageReader.class, DialectResolver.getInstance()
					.getDialect("MariaDB", version[0], version[1], null).createIndexUsageReader());
		}
		assertNull(DialectResolver.getInstance().getDialect("MariaDB", 10, 4, null).createIndexUsageReader());
	}

	@Test
	void periodRuleIsReadFromTheDefinition() {
		final String definition = """
				CREATE TABLE `t` (
				  `id` int(11) NOT NULL,
				  PRIMARY KEY (`id`,`p` WITHOUT OVERLAPS),
				  UNIQUE KEY `a``b` (`id`,`p` WITHOUT OVERLAPS),
				  UNIQUE KEY `plain` (`id`,`y`,`x`),
				  PERIOD FOR `p` (`x`, `y`)
				)""";
		assertTrue(MariadbIndexUsageReader.isWithoutOverlaps(definition, "PRIMARY"));
		assertTrue(MariadbIndexUsageReader.isWithoutOverlaps(definition, "a`b"));
		assertFalse(MariadbIndexUsageReader.isWithoutOverlaps(definition, "plain"));
		assertTrue(MariadbIndexUsageReader.isWithoutOverlaps("  UNIQUE KEY \"u\" (\"id\",\"p\" WITHOUT OVERLAPS)", "u"));
	}
}
