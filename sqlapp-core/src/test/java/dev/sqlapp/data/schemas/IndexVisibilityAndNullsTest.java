/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.schemas;

import static org.junit.jupiter.api.Assertions.*;

import java.io.StringReader;

import org.junit.jupiter.api.Test;

class IndexVisibilityAndNullsTest {
	private static Table table() {
		Table table = new Table("T");
		table.getColumns().add(new Column("A"));
		table.getIndexes().add(new Index("I", table.getColumns().get("A")).setUnique(true));
		table.getConstraints().add(new UniqueConstraint("U", false, table.getColumns().get("A")));
		return table;
	}

	@Test
	void defaultsAreOmittedFromXml() throws Exception {
		Table table = table();
		String xml = table.asXml();
		assertFalse(xml.contains("visible="), xml);
		assertFalse(xml.contains("nullsDistinct="), xml);
		Table restored = SchemaUtils.readXml(new StringReader(xml));
		assertTrue(restored.getIndexes().get("I").isVisible());
		assertNull(restored.getIndexes().get("I").getNullsDistinct());
		assertEquals(table, restored);
	}

	@Test
	void valuesSurviveXmlAndCloneAndAreCompared() throws Exception {
		for (NullsDistinct value : NullsDistinct.values()) {
			Table table = table();
			Index index = table.getIndexes().get("I").setVisible(false).setNullsDistinct(value);
			UniqueConstraint unique = (UniqueConstraint) table.getConstraints().get("U");
			unique.setVisible(false).setNullsDistinct(value);
			for (Table copy : new Table[] { SchemaUtils.readXml(new StringReader(table.asXml())), table.clone() }) {
				UniqueConstraint copied = (UniqueConstraint) copy.getConstraints().get("U");
				assertFalse(copy.getIndexes().get("I").isVisible());
				assertTrue(copy.getIndexes().get("I").isEnabled());
				assertEquals(value, copy.getIndexes().get("I").getNullsDistinct());
				assertFalse(copied.isVisible());
				assertEquals(value, copied.getNullsDistinct());
				assertEquals(table, copy);
			}
			assertNotEquals(index, index.clone().setVisible(true));
			assertNotEquals(index, index.clone().setNullsDistinct(null));
			assertNotEquals(unique, ((UniqueConstraint) unique.clone()).setVisible(true));
			assertNotEquals(unique, ((UniqueConstraint) unique.clone()).setNullsDistinct(null));
		}
	}

	@Test
	void fillFactorSurvivesXmlAndCloneAndIsCompared() throws Exception {
		Table table = table();
		assertFalse(table.asXml().contains("fillFactor="), table.asXml());
		Index index = table.getIndexes().get("I").setFillFactor(70);
		UniqueConstraint unique = ((UniqueConstraint) table.getConstraints().get("U")).setFillFactor(80);
		for (Table copy : new Table[] { SchemaUtils.readXml(new StringReader(table.asXml())), table.clone() }) {
			assertEquals(70, copy.getIndexes().get("I").getFillFactor());
			assertEquals(80, ((UniqueConstraint) copy.getConstraints().get("U")).getFillFactor());
			assertEquals(table, copy);
		}
		assertNotEquals(index, index.clone().setFillFactor(null));
		assertNotEquals(unique, ((UniqueConstraint) unique.clone()).setFillFactor(null));
		assertThrows(IllegalArgumentException.class, () -> index.setFillFactor(0));
		assertThrows(IllegalArgumentException.class, () -> index.setFillFactor(101));
	}

	@Test
	void parsesNamesAndClausesAndRejectsOthers() {
		assertEquals(NullsDistinct.NotDistinct, NullsDistinct.parse("nulls not distinct"));
		assertEquals(NullsDistinct.AllDistinct, NullsDistinct.parse("ALL_DISTINCT"));
		assertEquals(NullsDistinct.Distinct, NullsDistinct.parse("Distinct"));
		assertNull(NullsDistinct.parse(" "));
		assertThrows(IllegalArgumentException.class,
				() -> SchemaProperties.NULLS_DISTINCT.setValue(new Index("I"), "maybe"));
	}
}
