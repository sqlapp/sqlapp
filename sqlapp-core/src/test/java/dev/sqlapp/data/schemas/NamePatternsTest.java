/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.schemas;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class NamePatternsTest {

	@Test
	void nameWithoutWildcardHasNoPattern() {
		assertNull(NamePatterns.compile(null));
		assertNull(NamePatterns.compile("BIN$1"));
	}

	@Test
	void regularExpressionCharactersMatchThemselves() {
		final ObjectNameHolder holder = new ObjectNameHolder();
		holder.setObjectName("BIN$*");
		assertTrue(holder.match(null, null, "BIN$ABC"));
		assertTrue(holder.match(null, null, "BIN$"));
		assertFalse(holder.match(null, null, "BINX"));

		holder.setObjectName("T.A+(1)*");
		assertTrue(holder.match(null, null, "T.A+(1)_x"));
		assertFalse(holder.match(null, null, "TXAA(1)_x"));
	}

	@Test
	void wildcardMatchesAnywhere() {
		final ObjectNameHolder holder = new ObjectNameHolder();
		holder.setObjectName("*_LOG*");
		assertTrue(holder.match(null, null, "_LOG"));
		assertTrue(holder.match(null, null, "APP_LOG_2026"));
		assertFalse(holder.match(null, null, "APPLOG"));
	}

	@Test
	void constructorAppliesWildcard() {
		assertTrue(new ObjectNameHolder("T*").match(null, null, "TABLE1"));
		assertTrue(new ObjectNameHolder("APP.T*").match(null, null, "TABLE1"));
		assertFalse(new ObjectNameHolder("T*").match(null, null, "X"));
	}

	@Test
	void schemaObjectNameHolderQuotesEveryPart() {
		final SchemaObjectNameHolder holder = new SchemaObjectNameHolder("A$*.B$*");
		assertTrue(holder.match(null, "A$1", "B$2"));
		assertFalse(holder.match(null, "A1", "B$2"));
		holder.setCatalogName("C.*");
		assertTrue(holder.match("C.1", "A$1", "B$2"));
		assertFalse(holder.match("CX1", "A$1", "B$2"));
	}
}
