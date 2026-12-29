/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.swing.designer;

import static dev.sqlapp.swing.designer.DesignerFixture.key;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Point;
import java.awt.event.InputEvent;
import java.awt.event.MouseEvent;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;

import javax.swing.SwingUtilities;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import dev.sqlapp.swing.designer.LayoutFile.Position;

class DesignerPanelTest {
	@TempDir
	Path directory;

	private final Answers answers = new Answers();

	private static final class Answers implements DesignerPanel.Prompts {
		boolean confirm = true;
		int questions;
		Boolean create = Boolean.TRUE;

		@Override
		public boolean confirm(final String message, final String title) {
			questions++;
			return confirm;
		}

		@Override
		public DesignerProject.Source chooseSource(final List<DesignerProject.Source> sources) {
			return sources.getFirst();
		}

		@Override
		public Boolean createDesign(final DesignerProject.Source source, final Path design) {
			return create;
		}
	}

	private static <T> T swing(final Callable<T> action) throws Exception {
		final var task = new FutureTask<>(action);
		SwingUtilities.invokeAndWait(task);
		return task.get();
	}

	private DesignerPanel panel() throws Exception {
		return swing(() -> {
			final var panel = new DesignerPanel();
			panel.setPrompts(answers);
			panel.setSize(1000, 700);
			panel.canvas.setSize(1000, 600);
			return panel;
		});
	}

	private static void await(final DesignerPanel panel) throws Exception {
		for (int i = 0; i < 1000 && swing(panel::isBusy); i++)
			Thread.sleep(10);
		assertFalse(swing(panel::isBusy), "the work ends");
	}

	private DesignerPanel opened(final Path file) throws Exception {
		final var panel = panel();
		swing(() -> {
			panel.open(file);
			return null;
		});
		await(panel);
		return panel;
	}

	private Path file() throws Exception {
		return DesignerFixture.write(DesignerFixture.schema(), directory.resolve("s.xml"));
	}

	private static void drag(final DiagramCanvas canvas, final Point from, final int dx, final int dy) {
		mouse(canvas, MouseEvent.MOUSE_PRESSED, from.x, from.y);
		mouse(canvas, MouseEvent.MOUSE_DRAGGED, from.x + dx, from.y + dy);
		mouse(canvas, MouseEvent.MOUSE_RELEASED, from.x + dx, from.y + dy);
	}

	private static void mouse(final DiagramCanvas canvas, final int id, final int x, final int y) {
		canvas.dispatchEvent(
				new MouseEvent(canvas, id, 0, InputEvent.BUTTON1_DOWN_MASK, x, y, 1, false, MouseEvent.BUTTON1));
	}

	private static Position moveOrders(final DesignerPanel panel) throws Exception {
		return swing(() -> {
			final Rectangle2D area = panel.canvas
					.toScreen(panel.document().diagram().node(key("ORDERS")).bounds());
			drag(panel.canvas, new Point((int) area.getCenterX(), (int) area.getCenterY()), 40, 30);
			return panel.document().diagram().positions().get(key("ORDERS"));
		});
	}

	@Test
	void movingATableCanBeUndoneSavedAndReopened() throws Exception {
		final Path file = file();
		final byte[] xml = Files.readAllBytes(file);
		final var panel = opened(file);
		final var original = swing(() -> panel.document().diagram().positions());
		assertFalse(swing(panel::isDirty));
		final Position moved = moveOrders(panel);
		assertNotEquals(original.get(key("ORDERS")), moved);
		swing(() -> {
			assertTrue(panel.isDirty());
			panel.undo.doClick(0);
			assertEquals(original, panel.document().diagram().positions());
			assertFalse(panel.isDirty());
			panel.redo.doClick(0);
			assertEquals(moved, panel.document().diagram().positions().get(key("ORDERS")));
			panel.save.doClick(0);
			assertFalse(panel.isDirty());
			return null;
		});
		assertEquals(0, answers.questions);
		final var again = opened(file);
		assertEquals(moved, swing(() -> again.document().diagram().positions().get(key("ORDERS"))));
		org.junit.jupiter.api.Assertions.assertArrayEquals(xml, Files.readAllBytes(file), "the Schema is not written");
	}

	@Test
	void draggingTheBackgroundMovesTheViewOnly() throws Exception {
		final var panel = opened(file());
		swing(() -> {
			final var before = panel.canvas.toDiagram(new Point(0, 0));
			drag(panel.canvas, new Point(2, 2), 50, 20);
			assertNotEquals(before, panel.canvas.toDiagram(new Point(0, 0)));
			assertFalse(panel.isDirty());
			return null;
		});
	}

	@Test
	void unsavedPositionsAreNotLostWithoutAQuestion() throws Exception {
		final Path file = file();
		final var panel = opened(file);
		final Position moved = moveOrders(panel);
		answers.confirm = false;
		swing(() -> {
			assertFalse(panel.canDiscardChanges());
			panel.open(file);
			assertFalse(panel.isBusy());
			assertEquals(moved, panel.document().diagram().positions().get(key("ORDERS")));
			return null;
		});
		assertEquals(2, answers.questions);
	}

	@Test
	void aLayoutChangedOnDiskOrUnreadableIsReplacedOnlyAfterAQuestion() throws Exception {
		final Path file = file();
		final Path layout = LayoutFile.of(file);
		final var panel = opened(file);
		answers.confirm = false;
		Files.writeString(layout, "formatVersion: 1\n");
		assertFalse(swing(panel::saveLayout));
		assertEquals("formatVersion: 1\n", Files.readString(layout));
		Files.writeString(layout, "broken: [");
		final var unreadable = opened(file);
		assertTrue(swing(() -> unreadable.status.getText()).contains("arranged automatically"));
		assertFalse(swing(unreadable::saveLayout));
		assertEquals("broken: [", Files.readString(layout));
		answers.confirm = true;
		assertTrue(swing(unreadable::saveLayout));
		assertEquals(4, LayoutFile.read(layout).positions().size());
	}

	@Test
	void aProjectCreatesTheDesignOnceAndOffersItsViewpoints() throws Exception {
		final Path baseline = DesignerFixture.write(DesignerFixture.schema(),
				directory.resolve("schemas/baseline/app.xml"));
		Files.createDirectories(directory.resolve("src/main/viewpoint"));
		Files.writeString(directory.resolve("src/main/viewpoint/viewpoint.yaml"), """
				format: sqlapp-schema-viewpoints
				version: 1
				viewpoints:
				  - {id: order, name: 受注, tables: [CUSTOMERS, S.ORDERS]}
				  - {id: broken, tables: [MISSING]}
				""");
		final var panel = panel();
		swing(() -> {
			panel.openProject(directory);
			return null;
		});
		await(panel);
		final Path design = directory.resolve("schemas/design/app.xml");
		assertEquals(-1, Files.mismatch(baseline, design));
		swing(() -> {
			assertEquals(design.toAbsolutePath().normalize(), panel.document().input().file());
			assertEquals(2, panel.viewpoint.getItemCount());
			assertTrue(panel.status.getText().contains("broken"), panel.status.getText());
			panel.viewpoint.setSelectedItem("受注");
			assertEquals(2, panel.document().diagram().shownNodes().size());
			return null;
		});
		assertEquals(DesignerProject.Kind.DESIGN, new DesignerProject(directory).sources().getFirst().kind());
	}

	@Test
	void aFailedOpenKeepsTheDiagramAndNamesTheReason() throws Exception {
		final var panel = opened(file());
		final var document = swing(panel::document);
		final Path table = directory.resolve("table.xml");
		DesignerFixture.schema().getTable("ORDERS").writeXml(table.toFile());
		swing(() -> {
			panel.open(table);
			return null;
		});
		await(panel);
		assertEquals(document, swing(panel::document));
		assertTrue(swing(() -> panel.status.getText()).contains("Catalog or Schema root"));
		assertNull(DesignerProject.containing(table));
	}

	@Test
	void searchSelectsAndTheCanvasPaints() throws Exception {
		final var panel = opened(file());
		swing(() -> {
			panel.search.setText("orders");
			panel.search.postActionEvent();
			assertEquals(java.util.Set.of(key("ORDERS")), panel.canvas.selection());
			final var image = new BufferedImage(1000, 600, BufferedImage.TYPE_INT_RGB);
			final var graphics = image.createGraphics();
			panel.canvas.paint(graphics);
			graphics.dispose();
			final var area = panel.canvas.toScreen(panel.document().diagram().node(key("ORDERS")).bounds());
			assertNotEquals(image.getRGB(0, 0), image.getRGB((int) area.getX() + 4, (int) area.getY() + 4));
			return null;
		});
	}
}
