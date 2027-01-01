/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.swing.designer;

import static dev.sqlapp.swing.designer.DesignerFixture.key;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Point;
import java.awt.event.InputEvent;
import java.awt.event.MouseEvent;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.function.Consumer;

import javax.swing.JTextField;
import javax.swing.SwingUtilities;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.schemas.CascadeRule;
import dev.sqlapp.data.schemas.CheckConstraint;
import dev.sqlapp.data.schemas.ForeignKeyConstraint;
import dev.sqlapp.data.schemas.Index;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.UniqueConstraint;
import dev.sqlapp.data.schemas.viewpoint.SchemaViewpoint;
import dev.sqlapp.swing.designer.LayoutFile.Position;
import dev.sqlapp.swing.project.MemoryProjectStore;
import dev.sqlapp.swing.project.SqlappProject;

class DesignerPanelTest {
	@TempDir
	Path directory;

	private final Answers answers = new Answers();

	/** Files of projects without the usual folders. */
	private final MemoryProjectStore remembered = new MemoryProjectStore();

	private static final class Answers implements DesignerPrompts {
		boolean confirm = true;
		/** Title of a question to answer with no. */
		String declined;
		int questions;
		final List<String> messages = new ArrayList<>();
		Boolean create = Boolean.TRUE;
		Start start;
		Path file;
		Path saveFile;
		Path proposal;
		String tableName;
		String baselineName;
		SaveReview review;
		int reviews;
		/** Changes the proposal of the form; null cancels. */
		Consumer<ForeignKeyPanel> form = panel -> {
		};
		Consumer<TableConstraintPanels.IndexPanel> indexForm = panel -> {
		};
		Consumer<TableConstraintPanels.UniqueConstraintPanel> uniqueForm = panel -> {
		};
		Consumer<TableConstraintPanels.CheckConstraintPanel> checkForm = panel -> {
		};
		Consumer<ViewpointsPanel> viewpointsForm = panel -> {
		};

		@Override
		public boolean confirm(final String message, final String title) {
			questions++;
			messages.add(message);
			return confirm && !title.equals(declined);
		}

		@Override
		public void show(final String title, final List<String> lines) {
			messages.addAll(lines);
		}

		@Override
		public SqlappProject.Source chooseSource(final List<SqlappProject.Source> sources) {
			return sources.getFirst();
		}

		@Override
		public Boolean createDesign(final SqlappProject.Source source, final Path design) {
			return create;
		}

		@Override
		public Start startProject(final Path project) {
			questions++;
			return start;
		}

		@Override
		public Path chooseFile(final Path folder) {
			return file;
		}

		@Override
		public Path chooseSaveFile(final Path path) {
			proposal = path;
			return saveFile;
		}

		@Override
		public String baselineName(final String object, final List<String> names) {
			messages.add(object + names);
			return baselineName;
		}

		@Override
		public Schema newSchema() {
			return DesignerPrompts.schema("APP", "PostgreSQL", "16");
		}

		@Override
		public Schema chooseSchema(final List<Schema> schemas) {
			return schemas.getLast();
		}

		@Override
		public String tableName(final String name) {
			return tableName;
		}

		@Override
		public boolean review(final SaveReview shown) {
			review = shown;
			reviews++;
			return confirm;
		}

		@Override
		public List<DesignerRenames.Entry> renames(final List<String> current,
				final List<DesignerRenames.Entry> entries) {
			messages.addAll(current);
			return entries;
		}

		@Override
		public ForeignKeyPanel.Choice foreignKey(final SchemaEditor editor, final Table child, final Table parent,
				final ForeignKeyConstraint existing) {
			if (form == null)
				return null;
			final var panel = new ForeignKeyPanel(editor, child, parent, existing);
			form.accept(panel);
			return panel.value();
		}

		@Override
		public SchemaEditor.IndexSpec index(final SchemaEditor editor, final Table table, final Index existing) {
			if (indexForm == null)
				return null;
			final var panel = new TableConstraintPanels.IndexPanel(editor, table, existing);
			indexForm.accept(panel);
			return panel.value();
		}

		@Override
		public SchemaEditor.UniqueSpec uniqueConstraint(final SchemaEditor editor, final Table table,
				final UniqueConstraint existing) {
			if (uniqueForm == null)
				return null;
			final var panel = new TableConstraintPanels.UniqueConstraintPanel(editor, table, existing);
			uniqueForm.accept(panel);
			return panel.value();
		}

		@Override
		public SchemaEditor.CheckSpec checkConstraint(final SchemaEditor editor, final Table table,
				final CheckConstraint existing) {
			if (checkForm == null)
				return null;
			final var panel = new TableConstraintPanels.CheckConstraintPanel(editor, table, existing);
			checkForm.accept(panel);
			return panel.value();
		}

		@Override
		public List<SchemaViewpoint> viewpoints(final List<SchemaViewpoint> existing, final List<Table> tables) {
			if (viewpointsForm == null)
				return null;
			final var panel = new ViewpointsPanel(existing, tables);
			viewpointsForm.accept(panel);
			return panel.value();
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
			panel.setPrompts(answers, remembered);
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
			panel.openProject(new SqlappProject(directory), null);
			return null;
		});
		await(panel);
		final Path design = directory.resolve("schemas/design/app.xml");
		assertEquals(-1, Files.mismatch(baseline, design));
		swing(() -> {
			assertEquals(design.toAbsolutePath().normalize(), panel.document().file());
			assertEquals(2, panel.viewpoint.getItemCount());
			assertTrue(panel.status.getText().contains("broken"), panel.status.getText());
			panel.viewpoint.setSelectedItem("受注");
			assertEquals(2, panel.document().diagram().shownNodes().size());
			return null;
		});
		assertEquals(SqlappProject.Kind.DESIGN, new SqlappProject(directory).sources().getFirst().kind());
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
		assertNull(SqlappProject.containing(table));
	}

	@Test
	void searchSelectsAndTheCanvasPaints() throws Exception {
		final var panel = opened(file());
		swing(() -> {
			panel.search.setText("orders");
			panel.search.postActionEvent();
			assertEquals(Set.of(key("ORDERS")), panel.canvas.selection());
			final var image = new BufferedImage(1000, 600, BufferedImage.TYPE_INT_RGB);
			final var graphics = image.createGraphics();
			panel.canvas.paint(graphics);
			graphics.dispose();
			final var area = panel.canvas.toScreen(panel.document().diagram().node(key("ORDERS")).bounds());
			assertNotEquals(image.getRGB(0, 0), image.getRGB((int) area.getX() + 4, (int) area.getY() + 4));
			return null;
		});
	}

	private static Table table(final DesignerPanel panel, final String name) {
		return panel.document().editor().schemas().getFirst().getTable(name);
	}

	private static void select(final DesignerPanel panel, final String... names) {
		panel.canvas.select(Arrays.stream(names).map(name -> panel.document().diagram().node(table(panel, name)).key)
				.toList());
	}

	private static void cell(final DesignerPanel panel, final int row, final int column, final Object value) {
		panel.properties.grid.setValueAt(value, row, column);
	}

	private static Schema read(final Path file) throws Exception {
		return (Schema) dev.sqlapp.swing.SchemaXmlInput.read(file).root();
	}

	@Test
	void aNewSchemaIsDesignedSavedInTheProjectAndReopened() throws Exception {
		final var panel = panel();
		answers.start = DesignerPrompts.Start.NEW;
		final Path design = directory.toAbsolutePath().normalize().resolve("schemas/design/APP.xml");
		answers.saveFile = design;
		swing(() -> {
			panel.openProject(new SqlappProject(directory), null);
			assertFalse(panel.isDirty());
			answers.tableName = "customers";
			panel.addTable.doClick(0);
			assertEquals("customers", panel.properties.table().getName());
			panel.properties.addColumn.doClick(0);
			assertTrue(panel.properties.grid.isEditing(), "the name can be entered at once");
			((JTextField) panel.properties.grid.getEditorComponent()).setText("id");
			assertTrue(panel.properties.commit());
			cell(panel, 0, TablePropertiesPanel.TYPE, "bigint");
			cell(panel, 0, TablePropertiesPanel.PRIMARY_KEY, true);
			answers.tableName = "orders";
			panel.addTable.doClick(0);
			// A table without any column gets the referencing column.
			panel.canvas.connected.accept(panel.document().diagram().node(table(panel, "orders")),
					panel.document().diagram().node(table(panel, "customers")));
			assertEquals(1, panel.document().diagram().edges().size(), panel.status.getText());
			panel.save.doClick(0);
			assertEquals(design, answers.proposal);
			assertFalse(panel.isDirty(), panel.status.getText());
			return null;
		});
		assertTrue(Files.exists(LayoutFile.of(design)));
		final Schema schema = read(design);
		assertEquals("PostgreSQL", schema.getProductName());
		assertEquals(16, schema.getProductMajorVersion());
		final var key = schema.getTable("orders").getConstraints().getForeignKeyConstraints().getFirst();
		assertEquals("customers", key.getRelatedTableName());
		assertEquals(DataType.BIGINT, key.getColumns().getFirst().getDataType());
		assertTrue(schema.getTable("customers").getColumns().get("id").isPrimaryKey());
		final var again = opened(design);
		assertEquals(1, swing(() -> again.document().diagram().edges().size()));
	}

	@Test
	void theFirstSaveShowsTheUsersChangesAndWhatIsLost() throws Exception {
		final Path file = file();
		Files.writeString(file, Files.readString(file).replace("\r\n", "\n")
				.replaceFirst("<table ", "<!-- my note -->\n<table unknown=\"1\" ").replace("\n", "\r\n"));
		final String original = Files.readString(file);
		final var panel = opened(file);
		swing(() -> {
			select(panel, "SETTINGS");
			panel.properties.remarks.setText("changed here");
			return null;
		});
		answers.confirm = false;
		swing(() -> {
			panel.save.doClick(0);
			return null;
		});
		await(panel);
		assertEquals(original, Files.readString(file), "not saved without consent");
		assertTrue(answers.review.lost().contains("Comment"), answers.review.lost().toString());
		assertTrue(answers.review.lost().contains("Attribute unknown of table"), answers.review.lost().toString());
		assertTrue(answers.review.changes().stream().anyMatch(line -> line.startsWith("+") && line.contains("changed here")));
		assertTrue(answers.review.changes().stream().noneMatch(line -> line.contains("my note")));
		assertTrue(answers.review.rewriting().stream().anyMatch(line -> line.contains("my note")));
		answers.confirm = true;
		swing(() -> {
			assertTrue(panel.isDirty());
			panel.save.doClick(0);
			return null;
		});
		await(panel);
		swing(() -> {
			assertFalse(panel.isDirty());
			panel.properties.remarks.setText("second");
			panel.save.doClick(0);
			assertFalse(panel.isBusy(), "the review is shown only once");
			assertFalse(panel.isDirty());
			return null;
		});
		assertEquals(2, answers.reviews);
		assertTrue(Files.exists(LayoutFile.of(file)), "the automatic arrangement is kept");
		assertEquals("second", read(file).getTable("SETTINGS").getRemarks());
		final String saved = Files.readString(file);
		assertEquals(saved.replace("\r\n", "\n").replace("\n", "\r\n"), saved, "the line ends are kept");
	}

	@Test
	void aFileChangedOnDiskIsReplacedOnlyAfterAQuestion() throws Exception {
		final Path file = file();
		final var panel = opened(file);
		swing(() -> {
			select(panel, "ORDERS");
			panel.properties.displayName.setText("受注");
			assertTrue(panel.properties.commit());
			return null;
		});
		final String other = Files.readString(file) + "\n";
		Files.writeString(file, other);
		answers.confirm = false;
		swing(() -> {
			panel.save.doClick(0);
			return null;
		});
		assertTrue(answers.messages.getLast().contains("changed on disk"));
		assertEquals(other, Files.readString(file));
		assertTrue(swing(panel::isDirty));
	}

	@Test
	void savingInTheBaselineNeedsAConfirmation() throws Exception {
		final Path file = DesignerFixture.write(DesignerFixture.schema(),
				directory.resolve("schemas/baseline/app.xml"));
		final var panel = opened(file);
		answers.confirm = false;
		answers.saveFile = directory.resolve("schemas/design/app.xml");
		swing(() -> {
			select(panel, "ORDERS");
			panel.properties.displayName.setText("受注");
			panel.save.doClick(0);
			assertTrue(answers.messages.getLast().contains("state to compare with"));
			assertTrue(panel.isDirty());
			panel.saveAs.doClick(0);
			assertFalse(panel.isDirty(), panel.status.getText());
			assertEquals(answers.saveFile.toAbsolutePath().normalize(), panel.document().file());
			return null;
		});
		assertNull(read(file).getTable("ORDERS").getDisplayName());
		assertEquals("受注", read(answers.saveFile).getTable("ORDERS").getDisplayName());
	}

	@Test
	void renamingATableMovesItsPositionAndUpdatesTheViewpoints() throws Exception {
		final Path file = DesignerFixture.write(DesignerFixture.schema(), directory.resolve("schemas/design/app.xml"));
		final Path viewpoints = directory.resolve("src/main/viewpoint/viewpoint.yaml");
		Files.createDirectories(viewpoints.getParent());
		Files.writeString(viewpoints, """
				format: sqlapp-schema-viewpoints
				version: 1
				viewpoints:
				  - {id: order, tables: [CUSTOMERS, S.ORDERS]}
				""");
		final var panel = opened(file);
		final Position position = moveOrders(panel);
		swing(() -> {
			panel.saveLayout();
			panel.viewpoint.setSelectedItem("order");
			select(panel, "ORDERS");
			panel.properties.name.setText("SALES");
			panel.properties.name.postActionEvent();
			assertEquals(Set.of(key("SALES")), panel.canvas.selection());
			assertEquals(2, panel.document().diagram().shownNodes().size());
			panel.save.doClick(0);
			return null;
		});
		await(panel);
		assertFalse(swing(panel::isDirty));
		final var layout = LayoutFile.read(LayoutFile.of(file)).positions();
		assertEquals(position, layout.get(key("SALES")));
		assertFalse(layout.containsKey(key("ORDERS")));
		assertTrue(Files.readString(viewpoints).contains("S.SALES"), Files.readString(viewpoints));
		final var again = opened(file);
		assertTrue(swing(() -> again.document().problems()).isEmpty());
	}

	@Test
	void savingRecordsTheRenamesForTheComparison() throws Exception {
		final Path baseline = DesignerFixture.write(DesignerFixture.schema(),
				directory.resolve("schemas/baseline/app.xml"));
		final Path file = DesignerFixture.write(DesignerFixture.schema(), directory.resolve("schemas/design/app.xml"));
		final Path renames = file.resolveSibling("app.renames.yaml");
		final var panel = opened(file);
		final List<Path> compared = new ArrayList<>();
		swing(() -> {
			panel.comparison = (before, after, declared) -> {
				compared.addAll(java.util.Arrays.asList(before, after, declared));
				return true;
			};
			select(panel, "ORDERS");
			panel.properties.name.setText("SALES");
			panel.properties.name.postActionEvent();
			panel.compare.doClick(0);
			assertTrue(compared.isEmpty(), "only saved files are compared");
			panel.save.doClick(0);
			return null;
		});
		await(panel);
		assertTrue(Files.readString(renames).contains("to: \"SALES\""), Files.readString(renames));
		assertTrue(answers.messages.stream().anyMatch(message -> message.contains("app.renames.yaml")));
		swing(() -> {
			panel.compare.doClick(0);
			return null;
		});
		assertEquals(List.of(baseline, file, renames), compared);

		// The baseline catches up; the finished entry is offered for removal.
		Files.copy(file, baseline, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
		final var again = opened(file);
		assertTrue(swing(() -> again.document().problems()).getFirst().contains("finished"));
		swing(() -> {
			again.renames.doClick(0);
			assertTrue(again.isDirty());
			again.save.doClick(0);
			return null;
		});
		await(again);
		assertFalse(swing(again::isDirty));
		assertFalse(Files.readString(renames).contains("SALES"));
	}

	@Test
	void undoAndRedoOfTheSelectedTableAreNotRevertedByItsFields() throws Exception {
		final var panel = opened(DesignerFixture.write(DesignerFixture.schema(), directory.resolve("app.xml")));
		rename(panel, "ORDERS", "SALES");
		swing(() -> {
			panel.undo.doClick(0);
			assertEquals("ORDERS", panel.properties.name.getText());
			assertFalse(panel.document().editor().canUndo());
			panel.redo.doClick(0);
			assertEquals("SALES", panel.properties.name.getText());
			assertFalse(panel.document().editor().canRedo());
			return null;
		});
	}

	@Test
	void anOpenDesignFollowsAReplacedBaseline() throws Exception {
		final Path baseline = DesignerFixture.write(DesignerFixture.schema(),
				directory.resolve("schemas/baseline/app.xml"));
		final Path file = DesignerFixture.write(DesignerFixture.schema(), directory.resolve("schemas/design/app.xml"));
		final Path renames = file.resolveSibling("app.renames.yaml");
		final var panel = opened(file);
		final Table orders = swing(() -> panel.document().editor().tables().stream()
				.filter(table -> table.getName().equals("ORDERS")).findFirst().orElseThrow());
		rename(panel, "ORDERS", "SALES");
		saved(panel);
		// An unsaved change stays, and the file waits for its save.
		rename(panel, "SALES", "INVOICES");
		Files.copy(file, baseline, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
		swing(() -> {
			panel.baselineChanged();
			return null;
		});
		assertEquals("INVOICES", orders.getName());
		assertTrue(answers.messages.getLast().contains("finished"), answers.messages.getLast());
		assertTrue(Files.readString(renames).contains("ORDERS"));
		saved(panel);
		final String second = Files.readString(renames);
		assertTrue(second.contains("SALES") && second.contains("INVOICES") && !second.contains("ORDERS"), second);

		// Replaced outside the application: noticed by the next save, without a message.
		Files.copy(file, baseline, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
		swing(() -> {
			panel.undo.doClick(0);
			return null;
		});
		saved(panel);
		final String back = Files.readString(renames);
		assertTrue(back.contains("from: \"INVOICES\"") && back.contains("to: \"SALES\""), back);

		// Renames are not written for a baseline that cannot be read.
		Files.writeString(baseline, "broken");
		rename(panel, "SALES", "OTHER");
		saved(panel);
		assertEquals(back, Files.readString(renames));
		assertTrue(swing(() -> panel.status.getText()).contains("cannot be read"), panel.status.getText());
	}

	private void rename(final DesignerPanel panel, final String from, final String to) throws Exception {
		swing(() -> {
			select(panel, from);
			panel.properties.name.setText(to);
			panel.properties.name.postActionEvent();
			return null;
		});
	}

	private void saved(final DesignerPanel panel) throws Exception {
		swing(() -> {
			panel.save.doClick(0);
			return null;
		});
		await(panel);
	}

	@Test
	void catalogTableAndColumnRenamesAreRecordedAndHandedToComparison() throws Exception {
		final var catalog = new dev.sqlapp.data.schemas.Catalog();
		catalog.setProductName("HSQL Database Engine");
		catalog.setProductMajorVersion(2);
		catalog.setProductMinorVersion(7);
		final var schema = new Schema("PUBLIC");
		final var table = new Table("CUSTOMER");
		table.getColumns().add(new dev.sqlapp.data.schemas.Column("ID").setDataType(DataType.INT));
		table.getColumns().add(new dev.sqlapp.data.schemas.Column("FAX_NUMBER").setDataType(DataType.INT));
		schema.getTables().add(table);
		catalog.getSchemas().add(schema);

		final Path baseline = directory.resolve("schemas/baseline/catalog.xml");
		final Path design = directory.resolve("schemas/design/catalog.xml");
		Files.createDirectories(baseline.getParent());
		Files.createDirectories(design.getParent());
		catalog.writeXml(baseline.toFile());
		catalog.writeXml(design.toFile());
		final Path renames = design.resolveSibling("catalog.renames.yaml");

		final var panel = opened(design);
		final List<Path> compared = new ArrayList<>();
		swing(() -> {
			panel.comparison = (before, after, declared) -> {
				compared.addAll(java.util.Arrays.asList(before, after, declared));
				return true;
			};
			select(panel, "CUSTOMER");
			panel.properties.name.setText("CUSTOMERS");
			panel.properties.name.postActionEvent();
			cell(panel, 1, TablePropertiesPanel.NAME, "FAX");
			panel.save.doClick(0);
			return null;
		});
		await(panel);
		final String yaml = Files.readString(renames);
		assertTrue(yaml.contains("from: \"CUSTOMER\"") && yaml.contains("to: \"CUSTOMERS\""), yaml);
		assertTrue(yaml.contains("from: \"FAX_NUMBER\"") && yaml.contains("to: \"FAX\""), yaml);
		swing(() -> {
			panel.compare.doClick(0);
			return null;
		});
		assertEquals(List.of(baseline, design, renames), compared);
	}

	@Test
	void decliningTheRenameFileSavesTheSchemaOnlyAndAsksOnce() throws Exception {
		final Path file = file();
		final var panel = opened(file);
		swing(() -> {
			select(panel, "ORDERS");
			panel.properties.name.setText("SALES");
			panel.properties.name.postActionEvent();
			answers.declined = "Record renames";
			panel.save.doClick(0);
			return null;
		});
		await(panel);
		swing(() -> {
			panel.save.doClick(0);
			return null;
		});
		await(panel);
		assertEquals(1, answers.messages.stream().filter(message -> message.startsWith("Record the renames")).count());
		assertTrue(Files.readString(file).contains("SALES"));
		assertFalse(Files.exists(file.resolveSibling("s.renames.yaml")));
	}

	@Test
	void deletingListsTheDependentsAndUndoRestoresThePosition() throws Exception {
		final var panel = opened(file());
		final Position position = moveOrders(panel);
		swing(() -> {
			answers.confirm = false;
			select(panel, "ORDERS");
			panel.deleteTable.doClick(0);
			assertTrue(answers.messages.getLast().contains("Foreign key FK_DETAILS of DETAILS"));
			assertEquals(4, panel.document().diagram().size());
			answers.confirm = true;
			panel.deleteTable.doClick(0);
			assertEquals(3, panel.document().diagram().size());
			assertNull(panel.properties.table());
			assertTrue(panel.document().diagram().edges().isEmpty());
			panel.undo.doClick(0);
			assertEquals(position, panel.document().diagram().positions().get(key("ORDERS")));
			assertEquals(2, panel.document().diagram().edges().size());
			panel.undo.doClick(0);
			assertFalse(panel.isDirty());
			panel.redo.doClick(0);
			panel.redo.doClick(0);
			assertEquals(3, panel.document().diagram().size());
			return null;
		});
	}

	@Test
	void invalidValuesAreRefusedWithAReason() throws Exception {
		final var panel = opened(file());
		swing(() -> {
			select(panel, "ORDERS");
			cell(panel, 2, TablePropertiesPanel.LENGTH, "ten");
			assertTrue(panel.status.getText().contains("Enter a number"), panel.status.getText());
			cell(panel, 1, TablePropertiesPanel.NAME, "ID");
			assertTrue(panel.status.getText().contains("already exists"), panel.status.getText());
			panel.properties.name.setText("CUSTOMERS");
			assertFalse(panel.canDiscardChanges(), "invalid text is not dropped silently");
			assertEquals("ORDERS", panel.properties.name.getText());
			assertFalse(panel.isDirty());
			return null;
		});
	}

	@Test
	void textOfTheOldTableIsStoredWhenAnotherOneIsSelected() throws Exception {
		final var panel = opened(file());
		swing(() -> {
			select(panel, "ORDERS");
			panel.properties.name.setText("SALES");
			select(panel, "DETAILS");
			assertEquals("DETAILS", panel.properties.name.getText());
			assertEquals(Set.of(key("DETAILS")), panel.canvas.selection());
			assertNotNull(table(panel, "SALES"));
			assertNull(table(panel, "SALES").getDisplayName());
			return null;
		});
	}

	@Test
	void aRelationIsDrawnByTwoClicksOrADrag() throws Exception {
		final var panel = opened(file());
		swing(() -> {
			final Point settings = center(panel, "SETTINGS");
			final Point customers = center(panel, "CUSTOMERS");
			panel.connect.doClick(0);
			mouse(panel.canvas, MouseEvent.MOUSE_PRESSED, settings.x, settings.y);
			mouse(panel.canvas, MouseEvent.MOUSE_RELEASED, settings.x, settings.y);
			assertTrue(panel.connect.isSelected());
			mouse(panel.canvas, MouseEvent.MOUSE_PRESSED, customers.x, customers.y);
			mouse(panel.canvas, MouseEvent.MOUSE_RELEASED, customers.x, customers.y);
			assertFalse(panel.connect.isSelected());
			final var keys = table(panel, "SETTINGS").getConstraints().getForeignKeyConstraints();
			assertEquals("CUSTOMER_ID", keys.getFirst().getColumns().getFirst().getName());
			panel.connect.doClick(0);
			answers.form = form -> form.pairs.setValueAt("PARENT", 0, 0);
			drag(panel.canvas, settings, customers.x - settings.x, customers.y - settings.y);
			assertEquals(2, table(panel, "SETTINGS").getConstraints().getForeignKeyConstraints().size());
			panel.undo.doClick(0);
			panel.undo.doClick(0);
			assertFalse(panel.isDirty(), "the tables did not move");
			assertNull(table(panel, "SETTINGS").getColumns().get("CUSTOMER_ID"));
			return null;
		});
	}

	private static Point center(final DesignerPanel panel, final String name) {
		final var area = panel.canvas.toScreen(panel.document().diagram().node(table(panel, name)).bounds());
		return new Point((int) area.getCenterX(), (int) area.getCenterY());
	}

	@Test
	void aForeignKeyIsEditedInTheForm() throws Exception {
		final var panel = opened(file());
		swing(() -> {
			select(panel, "ORDERS");
			panel.properties.keys.setSelectedIndex(0);
			answers.form = form -> {
				form.name.setText("FK_NEW");
				form.pairs.setValueAt("REMARK", 0, 0);
				assertTrue(form.message.getText().contains("different types"));
				form.virtual.setSelected(true);
				form.deleteRule.setSelectedItem(CascadeRule.SetNull);
			};
			panel.properties.editKey.doClick(0);
			final var key = table(panel, "ORDERS").getConstraints().getForeignKeyConstraints().getFirst();
			assertEquals("FK_NEW: REMARK \u2192 CUSTOMERS (ID), logical", TablePropertiesPanel.describe(key));
			assertEquals(CascadeRule.SetNull, key.getDeleteRule());
			assertEquals(1, panel.properties.keyModel.size());
			answers.messages.clear();
			panel.check.doClick(0);
			assertTrue(answers.messages.toString().contains("different types"), answers.messages.toString());
			return null;
		});
	}

	@Test
	void aProjectWithOtherFoldersRemembersTheChosenFile() throws Exception {
		answers.start = DesignerPrompts.Start.CHOOSE_FILE;
		answers.file = DesignerFixture.write(DesignerFixture.schema(), directory.resolve("other/model.xml"));
		for (int i = 0; i < 2; i++) {
			final var panel = panel();
			swing(() -> {
				panel.openProject(new SqlappProject(directory), null);
				return null;
			});
			await(panel);
			assertEquals(answers.file.toAbsolutePath().normalize(), swing(() -> panel.document().file()));
		}
		assertEquals(1, answers.questions, "asked only the first time");
	}

	@Test
	void versionsAreChecked() {
		assertEquals(4, DesignerPrompts.schema("A", "MySQL", "8.4").getProductMinorVersion());
		assertNull(DesignerPrompts.schema("A", "", "").getProductName());
		assertThrows(IllegalArgumentException.class, () -> DesignerPrompts.schema(" ", "", ""));
		assertThrows(IllegalArgumentException.class, () -> DesignerPrompts.schema("A", "", "8"));
		assertThrows(IllegalArgumentException.class, () -> DesignerPrompts.schema("A", "MySQL", "eight"));
	}

	@Test
	void indexesUniqueAndCheckConstraintsAreEditedInPropertiesPanel() throws Exception {
		final var panel = opened(file());
		swing(() -> {
			select(panel, "ORDERS");
			answers.indexForm = form -> {
				form.name.setText("IX_ORDERS_REMARK");
				form.unique.setSelected(true);
				form.columns.setColumns(List.of("REMARK"));
			};
			panel.properties.addIndex.doClick(0);
			assertEquals(1, panel.properties.indexModel.size());
			assertTrue(TablePropertiesPanel.describe(panel.properties.indexModel.get(0)).contains("unique"));
			panel.properties.indexes.setSelectedIndex(0);
			answers.indexForm = form -> form.name.setText("IX_ORDERS_NOTE");
			panel.properties.editIndex.doClick(0);
			assertEquals("IX_ORDERS_NOTE", table(panel, "ORDERS").getIndexes().getFirst().getName());
			panel.properties.deleteIndex.doClick(0);
			assertEquals(0, panel.properties.indexModel.size());

			answers.uniqueForm = form -> {
				form.name.setText("UQ_ORDERS_REMARK");
				form.columns.setColumns(List.of("REMARK"));
			};
			panel.properties.addUnique.doClick(0);
			assertEquals(1, panel.properties.uniqueModel.size());
			panel.properties.uniques.setSelectedIndex(0);
			panel.properties.deleteUnique.doClick(0);
			assertEquals(0, panel.properties.uniqueModel.size());

			answers.checkForm = form -> {
				form.name.setText("CK_ORDERS_ID");
				form.expression.setText("ID > 0");
			};
			panel.properties.addCheck.doClick(0);
			assertEquals(1, panel.properties.checkModel.size());
			assertTrue(TablePropertiesPanel.describe(panel.properties.checkModel.get(0)).contains("ID > 0"));
			panel.properties.checks.setSelectedIndex(0);
			answers.checkForm = form -> form.expression.setText("ID >= 1");
			panel.properties.editCheck.doClick(0);
			assertEquals("ID >= 1",
					table(panel, "ORDERS").getConstraints().getCheckConstraints().getFirst().getExpression());
			panel.properties.deleteCheck.doClick(0);
			assertEquals(0, panel.properties.checkModel.size());

			// Undo restores the deleted check constraint.
			panel.undo.doClick(0);
			assertEquals(1, panel.properties.checkModel.size());
			return null;
		});
	}

	@Test
	void viewpointsCanBeCreatedEditedAndProtectedAgainstDiskChanges() throws Exception {
		// Outside a project, viewpoint editing is disabled.
		final var standalone = opened(file());
		assertFalse(swing(() -> standalone.editViewpoints.isEnabled()));

		final Path design = DesignerFixture.write(DesignerFixture.schema(),
				directory.resolve("schemas/design/app.xml"));
		final Path viewpointFile = directory.resolve("src/main/viewpoint/viewpoint.yaml");
		final var panel = opened(design);
		swing(() -> {
			assertTrue(panel.editViewpoints.isEnabled());
			answers.viewpointsForm = form -> {
				form.addViewpoint();
				form.id.setText("sales");
				form.name.setText("売上");
				for (int i = 0; i < form.tableModel.getRowCount(); i++) {
					final String tableName = form.tableModel.getValueAt(i, 1).toString();
					form.tableModel.setValueAt(tableName.endsWith("CUSTOMERS") || tableName.endsWith("ORDERS"), i, 0);
				}
			};
			panel.editViewpoints.doClick(0);
			assertEquals(2, panel.viewpoint.getItemCount());
			panel.viewpoint.setSelectedItem("売上");
			assertEquals(2, panel.document().diagram().shownNodes().size());
			return null;
		});
		assertTrue(Files.exists(viewpointFile));
		final String savedYaml = Files.readString(viewpointFile);
		assertTrue(savedYaml.contains("sales") && savedYaml.contains("売上"), savedYaml);

		// External modification on disk requires confirmation before replacing.
		final String externallyChanged = savedYaml + "\n# external\n";
		Files.writeString(viewpointFile, externallyChanged);
		answers.confirm = false;
		swing(() -> {
			answers.viewpointsForm = form -> form.deleteViewpoint();
			panel.editViewpoints.doClick(0);
			return null;
		});
		assertEquals(externallyChanged, Files.readString(viewpointFile));
	}

	@Test
	void aProjectWithOtherFoldersUsesThemForTheBaselineAndSaving() throws Exception {
		DesignerFixture.write(DesignerFixture.schema(), directory.resolve("old/app.xml"));
		final Path file = DesignerFixture.write(DesignerFixture.schema(), directory.resolve("model/app.xml"));
		final var project = new SqlappProject(directory, java.util.Map.of(SqlappProject.Item.DESIGN, Path.of("model"),
				SqlappProject.Item.BASELINE, Path.of("old")));
		final var panel = panel();
		swing(() -> {
			panel.openProject(project, "app");
			return null;
		});
		await(panel);
		swing(() -> {
			assertEquals(file.toAbsolutePath().normalize(), panel.document().file());
			assertEquals(directory.toAbsolutePath().normalize().resolve("old/app.xml"),
					panel.document().baselineFile());
			assertTrue(panel.showsDesign(project, "app"));
			assertFalse(panel.showsDesign(project, "other"));
			panel.saveAs.doClick(0);
			assertEquals(directory.toAbsolutePath().normalize().resolve("model/app.xml"), answers.proposal);
			return null;
		});
	}
}
