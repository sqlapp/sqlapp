/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.schemas;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.List;

import org.junit.jupiter.api.Test;

/** A clone keeps privileges that differ only in the grantor or object type. */
class CatalogClonePrivilegesTest {

	private static ObjectPrivilege objectPrivilege(final String grantor, final String type) {
		final ObjectPrivilege privilege = new ObjectPrivilege().setSchemaName("S").setObjectName("NAME");
		privilege.setGrantorName(grantor).setGranteeName("PUBLIC").setPrivilege("USAGE");
		privilege.getSpecifics().put("OBJECT_TYPE", type);
		return privilege;
	}

	private static Catalog catalog() {
		final Catalog catalog = new Catalog("C");
		catalog.getObjectPrivileges().add(objectPrivilege("A", "DOMAIN"));
		catalog.getObjectPrivileges().add(objectPrivilege("A", "CHARACTER SET"));
		catalog.getObjectPrivileges().add(objectPrivilege("B", "DOMAIN"));
		for (final String grantor : List.of("A", "B")) {
			final ColumnPrivilege column = new ColumnPrivilege();
			column.setSchemaName("S").setObjectName("T").setColumnName("ID");
			column.setGrantorName(grantor).setGranteeName("PUBLIC").setPrivilege("SELECT");
			catalog.getColumnPrivileges().add(column);
			final RoutinePrivilege routine = new RoutinePrivilege();
			routine.setSchemaName("S").setObjectName("F");
			routine.setGrantorName(grantor).setGranteeName("PUBLIC").setPrivilege("EXECUTE");
			catalog.getRoutinePrivileges().add(routine);
		}
		return catalog;
	}

	@Test
	void catalogCloneKeepsEveryPrivilege() {
		final Catalog catalog = catalog();
		final Catalog clone = catalog.clone();
		assertEquals(List.of("DOMAIN", "CHARACTER SET", "DOMAIN"), clone.getObjectPrivileges().stream()
				.map(privilege -> privilege.getSpecifics().get("OBJECT_TYPE")).toList());
		assertEquals(List.of("A", "A", "B"),
				clone.getObjectPrivileges().stream().map(ObjectPrivilege::getGrantorName).toList());
		assertEquals(2, clone.getColumnPrivileges().size());
		assertEquals(2, clone.getRoutinePrivileges().size());
		assertEquals(catalog, clone);
		assertNotSame(catalog.getObjectPrivileges().get(0), clone.getObjectPrivileges().get(0));
		for (int i = 0; i < 3; i++) {
			assertSame(clone.getObjectPrivileges(), clone.getObjectPrivileges().get(i).getParent());
			assertEquals(i, clone.getObjectPrivileges().get(i).getOrdinal());
		}
		assertEquals(3, catalog.getObjectPrivileges().size());
	}

	@Test
	void collectionCloneKeepsEveryPrivilege() {
		assertEquals(3, catalog().getObjectPrivileges().clone().size());
	}

	@Test
	void addAllStillSkipsSimilarPrivileges() {
		final Catalog catalog = new Catalog("C");
		catalog.getObjectPrivileges().addAll(List.of(objectPrivilege("A", "DOMAIN"), objectPrivilege("B", "DOMAIN")));
		assertEquals(1, catalog.getObjectPrivileges().size());
	}
}
