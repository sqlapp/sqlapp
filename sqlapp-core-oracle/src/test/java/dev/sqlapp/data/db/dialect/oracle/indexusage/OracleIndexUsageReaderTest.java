/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.oracle.indexusage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.indexusage.IndexInfo.Key;

class OracleIndexUsageReaderTest {

	@Test
	void supportedVersions() {
		for (final int major : new int[] { 12, 18, 19, 21, 23 }) {
			assertInstanceOf(OracleIndexUsageReader.class,
					DialectResolver.getInstance().getDialect("Oracle", major, 2, null).createIndexUsageReader());
		}
		assertNull(DialectResolver.getInstance().getDialect("Oracle", 11, 2, null).createIndexUsageReader());
	}

	@Test
	void descendingColumnIsAColumn() {
		assertEquals(new Key("A", "A"), OracleIndexUsageReader.key("A", null, false));
		assertEquals(new Key("A", "A DESC"), OracleIndexUsageReader.key("SYS_NC00007$", "\"A\"", true));
		assertEquals(new Key(null, "UPPER(\"C\")"), OracleIndexUsageReader.key("SYS_NC00008$", "UPPER(\"C\")", false));
		assertEquals(new Key(null, "\"A\"+\"B\""), OracleIndexUsageReader.key("SYS_NC00009$", "\"A\"+\"B\"", false));
	}

	@Test
	void aSampleDoesNotShowThatAnIndexIsUnused() {
		assertNotNull(OracleIndexUsageReader.undecided(true, true));
		assertNotNull(OracleIndexUsageReader.undecided(false, false));
		assertNull(OracleIndexUsageReader.undecided(true, false));
	}
}
