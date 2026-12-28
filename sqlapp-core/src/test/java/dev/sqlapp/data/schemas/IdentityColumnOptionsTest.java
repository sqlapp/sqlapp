/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.schemas;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;

class IdentityColumnOptionsTest {
	@Test
	void booleanOptionsDoNotDependOnIdentitySetterOrder() {
		Column column = new Column("ID").setIdentityOrder(true).setIdentityCycle(true).setIdentityCacheSize(0);
		assertFalse(column.isIdentity());
		column.setIdentity(true);
		assertTrue(column.isIdentityOrder());
		assertTrue(column.isIdentityCycle());
		assertEquals(0, column.getIdentityCacheSize());
	}

	@Test
	void identityOptionsSurviveXmlAndClone() throws Exception {
		Column column = new Column("ID").setIdentity(true).setIdentityOrder(true).setIdentityCycle(true)
				.setIdentityCacheSize(0);
		String xml = column.asXml();
		assertFalse(xml.contains("identityCache="), xml);
		Column restored = SchemaUtils.readXml(new java.io.StringReader(xml));
		assertTrue(restored.isIdentity());
		assertTrue(restored.isIdentityOrder());
		assertTrue(restored.isIdentityCycle());
		assertEquals(0, restored.getIdentityCacheSize());
		Column clone = restored.clone();
		clone.setIdentityOrder(false);
		assertTrue(restored.isIdentityOrder());
		assertFalse(clone.isIdentityOrder());
	}

	@Test
	void unspecifiedIdentityCacheIsTheDatabaseDefault() throws Exception {
		Column column = new Column("ID").setIdentity(true);
		assertNull(column.getIdentityCacheSize());
		assertNull(SchemaUtils.<Column>readXml(new java.io.StringReader(column.asXml())).getIdentityCacheSize());
	}

	@Test
	void removedIdentityCacheFlagFailsUnlessItStatesTheDefault() throws Exception {
		Column legacy = SchemaUtils.readXml(new java.io.StringReader(
				"<column name=\"ID\" identity=\"true\" identityCache=\"true\" identityCacheSize=\"20\"/>"));
		assertEquals(20, legacy.getIdentityCacheSize());
		var e = assertThrows(Exception.class, () -> SchemaUtils.readXml(new java.io.StringReader(
				"<column name=\"ID\" identity=\"true\" identityCache=\"false\" identityCacheSize=\"20\"/>")));
		assertTrue(String.valueOf(rootCause(e).getMessage()).contains("identityCacheSize=\"0\""), e::toString);
	}

	static Throwable rootCause(Throwable e) {
		while (e.getCause() != null && e.getCause() != e)
			e = e.getCause();
		return e;
	}
}
