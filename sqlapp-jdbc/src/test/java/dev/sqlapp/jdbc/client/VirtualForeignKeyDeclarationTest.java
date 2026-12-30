/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.jdbc.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.CascadeRule;
import dev.sqlapp.data.schemas.Index;
import dev.sqlapp.data.schemas.Table;

class VirtualForeignKeyDeclarationTest {
	@DbTable("parent")
	record Parent(@DbId int id) {}

	@DbTable("child")
	@DbForeignKey(name = "fk_child_parent", properties = "parentId", references = Parent.class, virtual = true)
	record Child(@DbId int id, int parentId) {}

	@DbTable("child")
	@DbIndex(name = "ix_existing", properties = { "parentId", "id" })
	@DbForeignKey(name = "fk_child_parent", properties = "parentId", references = Parent.class, virtual = true)
	record IndexedChild(@DbId int id, int parentId) {}

	@DbTable("child")
	@DbIndex(name = "ix_fk_child_parent", properties = { "id", "parentId" })
	@DbForeignKey(name = "fk_child_parent", properties = "parentId", references = Parent.class, virtual = true)
	record WrongOrder(@DbId int id, int parentId) {}

	@DbTable("child")
	@DbUnique(name = "uk_parent", properties = "parentId")
	@DbForeignKey(name = "fk_child_parent", properties = "parentId", references = Parent.class, virtual = true)
	record UniqueChild(@DbId int id, int parentId) {}

	@DbTable("child")
	@DbForeignKey(name = "fk_child_parent", properties = "id", references = Parent.class, virtual = true)
	record PrimaryKeyChild(@DbId int id) {}

	@DbTable("child")
	@DbForeignKey(name = "fk_child_parent", properties = "parentId", references = Parent.class)
	record PhysicalChild(@DbId int id, int parentId) {}

	@DbTable("child")
	@DbForeignKey(name = "fk_child_parent", properties = "parentId", references = Parent.class,
			virtual = true, onDelete = CascadeRule.Cascade)
	record CascadeChild(@DbId int id, int parentId) {}

	@DbTable("parent")
	record CompositeParent(@DbId int tenantId, @DbId int id) {}

	@DbTable("child")
	@DbForeignKey(name = "fk_composite", properties = { "tenantId", "parentId" },
			references = CompositeParent.class, virtual = true)
	record CompositeChild(@DbId int id, int tenantId, int parentId) {}

	private static SchemaDeclaration declaration(final Class<?> type) {
		return SchemaDeclaration.builder().declare(Parent.class, type).build();
	}

	private static Table child(final SchemaDeclarationResult result) {
		return ((Catalog) result.candidate()).getSchemas().get(0).getTables().get("child");
	}

	@Test
	void createsAndManagesIndexAndPreservesVirtualFlagOnRepeat() {
		final var declaration = declaration(Child.class);
		final var first = declaration.compile();
		assertTrue(child(first).getConstraints().getForeignKeyConstraints().get(0).isVirtual());
		assertEquals("parent_id", child(first).getIndexes().get("ix_fk_child_parent").getColumns().get(0).getName());
		assertTrue(first.notes().stream().anyMatch(n -> n.code() == SchemaDeclarationResult.Code.VIRTUAL_FOREIGN_KEY_INDEX_CREATED));
		final var second = declaration.compile(first.candidate(), first.managedScope());
		assertEquals(1, child(second).getIndexes().size());
		assertEquals(first.managedScope(), second.managedScope());
		assertFalse(second.notes().stream().anyMatch(n -> n.code() == SchemaDeclarationResult.Code.VIRTUAL_FOREIGN_KEY_INDEX_CREATED));
		final var complete = SchemaDeclaration.builder().declare(Parent.class, Child.class).completeScope().build()
				.compile(first.candidate(), first.managedScope());
		assertEquals(1, child(complete).getIndexes().size());
	}

	@Test
	void reusesLeadingIndexUniqueAndPrimaryKey() {
		assertEquals(1, child(declaration(IndexedChild.class).compile()).getIndexes().size());
		assertEquals(0, child(declaration(UniqueChild.class).compile()).getIndexes().size());
		assertEquals(0, child(declaration(PrimaryKeyChild.class).compile()).getIndexes().size());
	}

	@Test
	void trailingColumnsAndNameCollisionsDoNotPreventGeneration() {
		final Table table = child(declaration(WrongOrder.class).compile());
		assertEquals(2, table.getIndexes().size());
		assertEquals("parent_id", table.getIndexes().get("ix_fk_child_parent_2").getColumns().get(0).getName());
	}

	@Test
	void partialIndexDoesNotCoverAllRows() {
		final var baseline = declaration(PhysicalChild.class).compile();
		final Table table = child(baseline);
		final Index partial = new Index("ix_partial");
		partial.getColumns().add(table.getColumns().get("parent_id"));
		partial.setWhere("parent_id > 0");
		table.getIndexes().add(partial);
		final var result = declaration(Child.class).compile(baseline.candidate(), baseline.managedScope());
		assertEquals(2, child(result).getIndexes().size());
		assertTrue(child(result).getConstraints().getForeignKeyConstraints().get(0).isVirtual());
	}

	@Test
	void physicalKeysStayPhysicalAndCascadeIsRejectedForVirtualKeys() {
		final var physical = declaration(PhysicalChild.class).compile();
		assertFalse(child(physical).getConstraints().getForeignKeyConstraints().get(0).isVirtual());
		assertEquals(0, child(physical).getIndexes().size());
		assertThrows(SchemaDeclarationException.class, () -> declaration(CascadeChild.class).compile());
	}

	@Test
	void compositeIndexesPreserveKeyOrder() {
		final var result = SchemaDeclaration.builder().declare(CompositeParent.class, CompositeChild.class).build().compile();
		assertEquals(java.util.List.of("tenant_id", "parent_id"), child(result).getIndexes().get(0)
				.getColumns().stream().map(c -> c.getName()).toList());
	}

	@Test
	void explicitlyDroppedIndexIsReplacedByAnotherSupportingIndex() {
		final var baseline = declaration(PhysicalChild.class).compile();
		final var table = child(baseline);
		final Index existing = new Index("ix_fk_child_parent");
		existing.getColumns().add(table.getColumns().get("parent_id"));
		table.getIndexes().add(existing);
		final var result = SchemaDeclaration.builder().declare(Parent.class, Child.class)
				.drop(SchemaDrop.index("child", "ix_fk_child_parent")).build()
				.compile(baseline.candidate(), baseline.managedScope());
		assertFalse(child(result).getIndexes().contains("ix_fk_child_parent"));
		assertTrue(child(result).getIndexes().contains("ix_fk_child_parent_2"));
	}
}
