/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.swing.designer;

import static dev.sqlapp.swing.designer.DesignerFixture.key;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Domain;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.TypeStructure;
import dev.sqlapp.elk.NameMode;
import dev.sqlapp.swing.designer.DiagramModel.Node;
import dev.sqlapp.swing.designer.DiagramModel.Options;
import dev.sqlapp.swing.designer.LayoutFile.Position;

class DiagramModelTest {

	private static DiagramModel model(final Schema schema, final Map<TableKey, Position> positions) {
		return DiagramModel.create(DiagramModel.tables(schema), positions, Options.DEFAULT, () -> false);
	}

	private static void assertNoOverlap(final DiagramModel model) {
		for (final Node a : model.shownNodes())
			for (final Node b : model.shownNodes())
				assertTrue(a == b || !a.bounds().intersects(b.bounds()), a.key + " overlaps " + b.key);
	}

	@Test
	void withoutPositionsTheDiagramIsArranged() {
		final var model = model(DesignerFixture.schema(), Map.of());
		assertEquals(4, model.size());
		assertEquals(2, model.edges().size());
		assertNoOverlap(model);
	}

	@Test
	void storedTablesStayAndNewTablesArePlacedNearTheirRelation() {
		final Schema schema = DesignerFixture.schema();
		final Map<TableKey, Position> positions = new HashMap<>(model(schema, Map.of()).positions());
		positions.remove(key("SETTINGS"));
		positions.put(key("CUSTOMERS"), new Position(5000, 4000));
		final Table customers = schema.getTable("CUSTOMERS");
		for (int i = 0; i < 12; i++)
			DesignerFixture.table(schema, "NEW" + i, customers);
		final var model = model(schema, positions);
		positions.forEach((table, position) -> assertEquals(position, model.positions().get(table)));
		assertNoOverlap(model);
		for (int i = 0; i < 12; i++) {
			final Node node = model.node(key("NEW" + i));
			assertTrue(Math.hypot(node.x - 5000, node.y - 4000) < 1500, node.key + " is far away");
		}
	}

	@Test
	void entriesWithoutATableAreKept() {
		final Map<TableKey, Position> positions = Map.of(key("GONE"), new Position(1, 2), key("ORDERS"),
				new Position(3, 4));
		final var model = model(DesignerFixture.schema(), positions);
		assertFalse(model.positions().containsKey(key("GONE")));
		assertEquals(new Position(1, 2), model.storedPositions().get(key("GONE")));
		assertEquals(5, model.storedPositions().size());
	}

	@Test
	void aViewpointHidesTablesAndCountsTheirRelations() {
		final var model = model(DesignerFixture.schema(), Map.of());
		model.show(Set.of(model.node(key("ORDERS")).box.table()));
		assertEquals(1, model.shownNodes().size());
		assertEquals(0, model.edges().size());
		assertEquals(2, model.node(key("ORDERS")).hiddenRelations);
		assertTrue(model.search("CUSTOMERS").isEmpty());
		assertEquals(4, model.positions().size(), "hidden tables keep their positions");
		assertEquals(Set.of(key("ORDERS")), model.arrangement(() -> false).keySet());
		model.show(null);
		assertEquals(0, model.node(key("ORDERS")).hiddenRelations);
	}

	@Test
	void namesAndKeyColumnsChangeOnlyTheContent() {
		final var model = model(DesignerFixture.schema(), Map.of());
		final var before = model.positions();
		model.setOptions(new Options(NameMode.LOGICAL, true));
		assertEquals("顧客", model.node(key("CUSTOMERS")).box.title());
		assertEquals(List.of("ID", "PARENT"),
				model.node(key("ORDERS")).box.rows().stream().map(row -> row.name()).toList());
		assertEquals(before, model.positions());
	}

	@Test
	void searchFindsLogicalNamesAndTablesBeforeColumns() {
		final Schema schema = DesignerFixture.schema();
		DesignerFixture.table(schema, "PARENTS", null);
		final var model = model(schema, Map.of());
		assertEquals(key("CUSTOMERS"), model.search("顧").getFirst().key);
		assertEquals(key("PARENTS"), model.search("parent").getFirst().key);
		assertEquals(5, model.search("parent").size());
		assertTrue(model.search(" ").isEmpty());
	}

	@Test
	void relationsEndAtTheTablesAlsoForASelfReferenceAndAMovedTable() {
		final Schema schema = DesignerFixture.schema();
		final Table settings = schema.getTable("SETTINGS");
		settings.getConstraints().addForeignKeyConstraint("FK_SELF", settings.getColumns().get("PARENT"),
				settings.getColumns().get("ID"));
		final var model = model(schema, Map.of());
		assertEquals(3, model.edges().size());
		for (final int x : new int[] { -2000, 0, 2000 }) {
			model.node(key("ORDERS")).x = x;
			for (final var edge : model.edges()) {
				final var points = edge.points();
				assertOnSide(edge.parent(), points.getFirst().getX(), points.getFirst().getY());
				assertOnSide(edge.child(), points.getLast().getX(), points.getLast().getY());
			}
		}
	}

	private static void assertOnSide(final Node node, final double x, final double y) {
		assertTrue(x == node.x || x == node.x + node.box.width(), "left or right side");
		assertTrue(y > node.y && y < node.y + node.box.height(), "inside the height");
	}

	@Test
	void cancellingStopsTheArrangement() {
		final Schema schema = DesignerFixture.schema();
		assertThrows(CancellationException.class,
				() -> DiagramModel.create(DiagramModel.tables(schema), Map.of(), Options.DEFAULT, () -> true));
	}

	@Test
	void diagramShowsReferencedTypeAndDomainNames() {
		final Schema schema = DesignerFixture.schema();
		final Domain email = new Domain("EMAIL");
		email.setDataType(DataType.VARCHAR);
		schema.getDomains().add(email);
		final Table customers = schema.getTable("CUSTOMERS");
		final Column mail = new Column("MAIL");
		mail.setDomain(email);
		mail.setDomainSchemaName("S");
		mail.setNotNull(true);
		customers.getColumns().add(mail);
		final Column addr = new Column("ADDR");
		addr.setDataType(DataType.STRUCT);
		addr.setTypeStructure(TypeStructure.namedType("OTHER", "ADDRESS"));
		addr.setArrayDimension(1);
		customers.getColumns().add(addr);

		final var model = model(schema, Map.of());
		final var rows = model.node(key("CUSTOMERS")).box.rows();
		final String mailType = rows.stream().filter(r -> "MAIL".equals(r.column().getName())).findFirst()
				.orElseThrow().type();
		final String addrType = rows.stream().filter(r -> "ADDR".equals(r.column().getName())).findFirst()
				.orElseThrow().type();
		assertEquals("EMAIL (NN)", mailType);
		assertEquals("OTHER.ADDRESS[]", addrType);
	}
}
