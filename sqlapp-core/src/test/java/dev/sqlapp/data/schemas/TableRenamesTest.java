/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.schemas;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.function.Consumer;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;

class TableRenamesTest {

	private static Schema schema(final String customer) {
		final Schema schema = new Schema("S");
		final Table parent = table(schema, customer);
		parent.getColumns().add(new Column("PARENT_ID").setDataType(DataType.INT));
		final Table orders = table(schema, "ORDERS");
		orders.getColumns().add(new Column("CUSTOMER_ID").setDataType(DataType.INT));
		orders.getConstraints().addForeignKeyConstraint("FK_ORDERS", orders.getColumns().get("CUSTOMER_ID"),
				parent.getColumns().get("ID"));
		parent.getConstraints().addForeignKeyConstraint("FK_SELF", parent.getColumns().get("PARENT_ID"),
				parent.getColumns().get("ID"));
		return schema;
	}

	private static Table table(final Schema schema, final String name) {
		final Table table = new Table(name);
		schema.getTables().add(table);
		table.getColumns().add(new Column("ID").setDataType(DataType.INT).setNotNull(true));
		table.setPrimaryKey("PK_" + name.charAt(0), table.getColumns().get("ID"));
		return table;
	}

	private static TableRenameDeclaration rename(final String from, final String to) {
		return new TableRenameDeclaration(null, "S", from, to, null);
	}

	private static EqualsHandler handler(final TableRenameDeclaration... declarations) {
		return new DefaultSchemaEqualsHandler().setRenameDetection(RenameDetection.EXPLICIT)
				.setTableRenameDeclarations(TableRenameDeclarations.of(List.of(declarations)));
	}

	@Test
	void renamedTableAndItsForeignKeysHaveNoOtherDifference() {
		final Schema before = schema("CUSTOMER");
		final Schema after = schema("CUSTOMERS");
		final TableRenames renames = TableRenames.apply(before, after, handler(rename("CUSTOMER", "CUSTOMERS")));
		assertEquals(1, renames.renamed().size());
		assertEquals("CUSTOMER", renames.renamed().getFirst().original().getName());
		assertEquals("CUSTOMERS", renames.renamed().getFirst().table().getName());
		assertEquals(State.Unchanged,
				((Schema) renames.before()).diff(after, renames.equalsHandler()).getState());
		assertNotNull(before.getTable("CUSTOMER"), "the input is not changed");
		assertNull(before.getTable("CUSTOMERS"));
		assertEquals(List.of(), renames.warnings());
	}

	@Test
	void appliesToACollectionAndToOneTable() {
		final Schema before = schema("CUSTOMER");
		final Schema after = schema("CUSTOMERS");
		final EqualsHandler handler = handler(rename("CUSTOMER", "CUSTOMERS"));
		assertEquals(1, TableRenames.apply(before.getTables(), after.getTables(), handler).renamed().size());
		assertEquals(1, TableRenames.apply(before.getTable("CUSTOMER"), after.getTable("CUSTOMERS"), handler).renamed()
				.size());
	}

	@Test
	void staleDeclarationsAreWarnings() {
		final Schema same = schema("CUSTOMERS");
		final TableRenames renames = TableRenames.apply(same, schema("CUSTOMERS"),
				handler(rename("CUSTOMER", "CUSTOMERS"), rename("X", "Y")));
		assertSame(same, renames.before());
		assertEquals(
				List.of(ColumnRenameDeclarations.RENAME_ALREADY_APPLIED, ColumnRenameDeclarations.RENAME_UNUSED),
				renames.warnings().stream().map(TableRenames.Warning::code).toList());
	}

	@Test
	void contradictionsAreErrors() {
		error("still exists", schema("CUSTOMER"), schema("CUSTOMERS"), s -> table(s, "CUSTOMER"));
		error("is not in the changed schema", schema("CUSTOMER"), new Schema("S"), s -> {
		});
		final Schema both = schema("CUSTOMER");
		table(both, "CUSTOMERS");
		error("already exists before", both, schema("CUSTOMERS"), s -> {
		});
	}

	private static void error(final String message, final Schema before, final Schema after,
			final Consumer<Schema> change) {
		change.accept(after);
		final RenameDeclarationException e = assertThrows(RenameDeclarationException.class,
				() -> TableRenames.apply(before, after, handler(rename("CUSTOMER", "CUSTOMERS"))));
		assertTrue(e.getMessage().contains(message), e.getMessage());
	}

	@Test
	void duplicatesChainsAndSwapsAreRejected() {
		for (final List<TableRenameDeclaration> invalid : List.of(List.of(rename("A", "B"), rename("A", "C")),
				List.of(rename("A", "C"), rename("B", "C")), List.of(rename("A", "B"), rename("B", "C")),
				List.of(rename("A", "B"), rename("B", "A")))) {
			assertThrows(RenameDeclarationException.class, () -> TableRenameDeclarations.of(invalid));
		}
		assertThrows(RenameDeclarationException.class, () -> rename("A", "A"));
	}

	@Test
	void columnRenamesCanUseEitherTableName() {
		final TableRenameDeclarations tables = TableRenameDeclarations.of(List.of(rename("CUSTOMER", "CUSTOMERS")));
		final ColumnRenameDeclaration old = new ColumnRenameDeclaration(null, "S", "CUSTOMER", "A", "B", null);
		final ColumnRenameDeclaration current = new ColumnRenameDeclaration(null, "S", "CUSTOMERS", "A", "B", null);
		assertEquals(List.of(current), tables.resolve(ColumnRenameDeclarations.of(List.of(old))).declarations());
		assertEquals(List.of(current), tables.resolve(ColumnRenameDeclarations.of(List.of(current))).declarations());
		assertThrows(RenameDeclarationException.class,
				() -> new RenameDeclarations(tables, ColumnRenameDeclarations.of(List.of(old, current))));
	}

	@Test
	void aDiffNeverIgnoresDeclarations() {
		final EqualsHandler handler = handler(rename("CUSTOMER", "CUSTOMERS"));
		assertThrows(RenameDeclarationException.class, () -> schema("CUSTOMER").diff(schema("CUSTOMERS"), handler));
		handler.setRenameDetection(RenameDetection.INFER);
		assertThrows(RenameDeclarationException.class,
				() -> TableRenames.apply(schema("CUSTOMER"), schema("CUSTOMERS"), handler));
	}

	@Test
	void aSynonymWithTheOldNameIsAWarning() {
		final Schema after = schema("CUSTOMERS");
		after.getSynonyms().add(new Synonym("CLIENT").setObjectName("CUSTOMER"));
		final TableRenames renames = TableRenames.apply(schema("CUSTOMER"), after,
				handler(rename("CUSTOMER", "CUSTOMERS")));
		assertEquals(TableRenames.RENAME_SYNONYM, renames.warnings().getFirst().code());
	}
}
