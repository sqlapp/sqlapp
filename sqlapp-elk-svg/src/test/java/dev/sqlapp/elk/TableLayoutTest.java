/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.elk;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.CancellationException;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.Table;

/** Structure of the layout without SVG; no exact coordinates. */
class TableLayoutTest {

	private static Schema schema() {
		final Schema schema = new Schema("S");
		for (int i = 0; i < 6; i++) {
			final Table table = new Table("T" + i);
			schema.getTables().add(table);
			table.getColumns().add(new Column("ID").setDataType(DataType.INT));
			table.getColumns().add(new Column("P").setDataType(DataType.INT));
			table.setPrimaryKey("PK" + i, table.getColumns().get("ID"));
			final Table parent = schema.getTables().get(i / 2);
			table.getConstraints().addForeignKeyConstraint("FK" + i, table.getColumns().get("P"),
					parent.getColumns().get("ID"));
		}
		return schema;
	}

	@Test
	void everyTableGetsAFiniteBoxWithoutOverlap() {
		assertBoxes(schema());
	}

	@Test
	void manyTablesWithOneCommonParentDoNotMakeOneHighColumn() {
		final Schema schema = schema();
		final Table parent = schema.getTables().get(0);
		for (int i = 0; i < 200; i++) {
			final Table table = new Table("CHILD" + i);
			schema.getTables().add(table);
			table.getColumns().add(new Column("ID").setDataType(DataType.INT));
			table.getColumns().add(new Column("P").setDataType(DataType.INT));
			table.getConstraints().addForeignKeyConstraint("FK_CHILD" + i, table.getColumns().get("P"),
					parent.getColumns().get("ID"));
		}
		final List<TableBox> boxes = assertBoxes(schema);
		final double width = boxes.stream().mapToDouble(box -> box.x() + box.width()).max().orElseThrow();
		final double height = boxes.stream().mapToDouble(box -> box.y() + box.height()).max().orElseThrow();
		assertTrue(height < width * 2 && width < height * 5, width + " x " + height);
	}

	private static List<TableBox> assertBoxes(final Schema schema) {
		final List<TableBox> boxes = new TableSvgCreator().layout(schema.getTables(), () -> false);
		assertEquals(schema.getTables().size(), boxes.size());
		for (final TableBox a : boxes) {
			assertTrue(Double.isFinite(a.x()) && Double.isFinite(a.y()) && a.width() > 0 && a.height() > 0);
			assertEquals(2, a.rows().size());
			for (final TableBox b : boxes) {
				assertTrue(a == b || a.x() + a.width() <= b.x() || b.x() + b.width() <= a.x()
						|| a.y() + a.height() <= b.y() || b.y() + b.height() <= a.y(), a + " overlaps " + b);
			}
		}
		return boxes;
	}

	@Test
	void measureHasTheSizeOfTheLayoutAndFollowsNameModeAndColumnFilter() {
		final Table table = schema().getTables().get(0);
		table.setDisplayName("顧客マスタ");
		final TableSvgCreator creator = new TableSvgCreator(SVGDrawMode.NORMAL, NameMode.LOGICAL);
		final TableBox all = creator.measure(table);
		assertEquals("顧客マスタ", all.title());
		final TableBox arranged = creator.layout(List.of(table), () -> false).getFirst();
		assertEquals(arranged.width(), all.width());
		assertEquals(arranged.height(), all.height());
		creator.setTableNodeConsumer(node -> node.setColumnFilter(Column::isPrimaryKey));
		final TableBox keys = creator.measure(table);
		assertEquals(List.of("ID"), keys.rows().stream().map(TableBox.Row::name).toList());
		assertTrue(keys.height() < all.height());
		assertFalse(keys.rows().getFirst().type().isEmpty());
	}

	@Test
	void cancelledLayoutHasNoResult() {
		assertThrows(CancellationException.class, () -> new TableSvgCreator().layout(schema().getTables(), () -> true));
	}
}
