/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.schemas;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;

class SchemaCollectionOrderDiffTest {
	private Catalog catalog(String... names) {
		Catalog catalog = new Catalog("DB");
		for (String name : names) {
			Schema schema = new Schema(name);
			schema.getTables().add(new Table(name + "_TABLE"));
			catalog.getSchemas().add(schema);
		}
		return catalog;
	}

	@Test void reorderingSchemasIsNotAnAddOrDropInEitherDirection() {
		Catalog before = catalog("PUBLIC", "APP");
		Catalog after = catalog("APP", "PUBLIC");
		assertFalse(before.diff(after, new DefaultSchemaEqualsHandler()).getState().isChanged());
		assertFalse(after.diff(before, new DefaultSchemaEqualsHandler()).getState().isChanged());
	}

	@Test void changedAndAddedSchemasAreStillReportedByIdentity() {
		Catalog before = catalog("PUBLIC", "APP", "REMOVED");
		Catalog after = catalog("NEW", "APP", "PUBLIC");
		after.getSchemas().get("APP").getTables().add(new Table("ADDED_TABLE"));
		var diff = (DbObjectDifferenceCollection) before.diff(after, new DefaultSchemaEqualsHandler())
				.getProperties().get("schemas");
		assertEquals(1, diff.getList(State.Added).size());
		assertEquals("NEW", ((Schema) diff.getList(State.Added).getFirst().getTarget()).getName());
		assertEquals(1, diff.getList(State.Deleted).size());
		assertEquals("REMOVED", ((Schema) diff.getList(State.Deleted).getFirst().getOriginal()).getName());
		assertEquals(1, diff.getList(State.Modified).size());
		assertEquals("APP", ((Schema) diff.getList(State.Modified).getFirst().getTarget()).getName());
	}
}
