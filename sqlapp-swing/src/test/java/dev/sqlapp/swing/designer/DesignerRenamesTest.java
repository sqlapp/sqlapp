/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.swing.designer;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.BooleanSupplier;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import dev.sqlapp.data.db.command.RenamesFile;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.ColumnRenameDeclaration;
import dev.sqlapp.data.schemas.ColumnRenameDeclarations;
import dev.sqlapp.data.schemas.RenameDeclarations;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.TableRenameDeclaration;
import dev.sqlapp.data.schemas.TableRenameDeclarations;

class DesignerRenamesTest {
	private static final DiagramModel.Options OPTIONS = DiagramModel.Options.DEFAULT;
	private static final BooleanSupplier RUNNING = () -> false;

	@TempDir
	Path directory;

	private final Schema design = DesignerFixture.schema();
	private final Schema baseline = DesignerFixture.schema();

	private static RenameDeclarations file(final Object... entries) {
		return new RenameDeclarations(
				TableRenameDeclarations.of(java.util.Arrays.stream(entries)
						.filter(TableRenameDeclaration.class::isInstance).map(TableRenameDeclaration.class::cast)
						.toList()),
				ColumnRenameDeclarations.of(java.util.Arrays.stream(entries)
						.filter(ColumnRenameDeclaration.class::isInstance).map(ColumnRenameDeclaration.class::cast)
						.toList()));
	}

	private static TableRenameDeclaration table(final String from, final String to, final String note) {
		return new TableRenameDeclaration(null, "S", from, to, note);
	}

	private static ColumnRenameDeclaration column(final String table, final String from, final String to) {
		return new ColumnRenameDeclaration(null, "S", table, from, to, null);
	}

	private DesignerRenames renames(final Object... entries) {
		return new DesignerRenames(design.getTables(), baseline.getTables(), file(entries));
	}

	private DesignerRenames.State state(final DesignerRenames renames) {
		return renames.state(design.getTables());
	}

	private Column column(final String table, final String name) {
		return design.getTable(table).getColumns().get(name);
	}

	@Test
	void repeatedRenamesAreOneAndRevertedRenamesNone() {
		final var renames = renames();
		final Table orders = design.getTable("ORDERS");
		final Column remark = column("ORDERS", "REMARK");
		orders.setName("ORDERS_2");
		remark.setName("NOTE");
		orders.setName("SALES");
		remark.setName("MEMO");
		assertEquals(file(table("ORDERS", "SALES", null), column("ORDERS", "REMARK", "MEMO")),
				state(renames).declarations());
		orders.setName("ORDERS");
		remark.setName("REMARK");
		assertEquals(file(), state(renames).declarations());
	}

	@Test
	void newTablesAndColumnsAreNotRenames() {
		design.getTable("ORDERS").getColumns().add(new Column("ADDED"));
		final var renames = renames();
		column("ORDERS", "ADDED").setName("ADDED_2");
		final Table table = DesignerFixture.table(design, "NEW_TABLE", null);
		table.setName("NEW_TABLE_2");
		table.getColumns().get("REMARK").setName("NOTE");
		assertEquals(file(), state(renames).declarations());
		assertEquals(List.of(), state(renames).problems());
	}

	@Test
	void anotherSessionContinuesTheRenamesAndKeepsNotes() {
		final Table orders = design.getTable("ORDERS");
		orders.setName("SALES");
		orders.getColumns().get("REMARK").setName("NOTE");
		// The hand-written column entry names its table by the new name.
		final var renames = renames(table("ORDERS", "SALES", "Better name"), column("SALES", "REMARK", "NOTE"));
		assertEquals(List.of(), renames.entries());
		orders.setName("SALES_ORDERS");
		orders.getColumns().get("NOTE").setName("MEMO");
		assertEquals(
				file(table("ORDERS", "SALES_ORDERS", "Better name"), column("ORDERS", "REMARK", "MEMO")),
				state(renames).declarations());
		orders.setName("ORDERS");
		assertEquals(file(column("ORDERS", "REMARK", "MEMO")), state(renames).declarations());
	}

	private SavedNames saved() {
		final var names = new SavedNames();
		names.record(design.getTables());
		return names;
	}

	@Test
	void aNewBaselineFinishesARenameAndTheNextOneStartsThere() {
		final Table orders = design.getTable("ORDERS");
		final var renames = renames();
		final var names = saved();
		orders.setName("SALES");
		orders.getColumns().get("REMARK").setName("NOTE");
		names.record(design.getTables());
		final var first = state(renames).declarations();
		// Renamed again before the first rename was applied and exported.
		orders.setName("SALES_2");
		orders.getColumns().get("NOTE").setName("MEMO");
		baseline.getTable("ORDERS").setName("SALES");
		baseline.getTable("SALES").getColumns().get("REMARK").setName("NOTE");
		renames.rebase(design.getTables(), baseline.getTables(), first, names);
		assertEquals(List.of(), renames.questions());
		assertEquals(2, renames.entries().size());
		assertTrue(renames.entries().stream().allMatch(DesignerRenames.Entry::finished), renames.entries()::toString);
		renames.remove(renames.entries());
		assertEquals(file(table("SALES", "SALES_2", null), column("SALES", "NOTE", "MEMO")),
				state(renames).declarations());
		// Undoing the applied rename is a rename back.
		orders.setName("ORDERS");
		orders.getColumns().get("MEMO").setName("REMARK");
		assertEquals(file(table("SALES", "ORDERS", null), column("SALES", "NOTE", "REMARK")),
				state(renames).declarations());
	}

	@Test
	void aBaselineWithoutTheRenameFinishesNothing() {
		final Table orders = design.getTable("ORDERS");
		final var renames = renames();
		final var names = saved();
		orders.setName("SALES");
		orders.getColumns().get("REMARK").setName("NOTE");
		names.record(design.getTables());
		final var first = state(renames).declarations();
		renames.rebase(design.getTables(), baseline.getTables(), first, names);
		assertEquals(List.of(), renames.entries());
		assertEquals(first, state(renames).declarations());
		// Only the table was renamed in the database.
		baseline.getTable("ORDERS").setName("SALES");
		renames.rebase(design.getTables(), baseline.getTables(), first, names);
		assertTrue(renames.entries().stream().allMatch(DesignerRenames.Entry::done), renames.entries()::toString);
		renames.remove(renames.entries());
		assertEquals(file(column("SALES", "REMARK", "NOTE")), state(renames).declarations());
	}

	@Test
	void anIntermediateNameReplacesTheEntry() {
		final Table orders = design.getTable("ORDERS");
		final var renames = renames();
		final var names = saved();
		orders.setName("B");
		names.record(design.getTables());
		orders.setName("C");
		names.record(design.getTables());
		final var first = state(renames).declarations();
		baseline.getTable("ORDERS").setName("B");
		renames.rebase(design.getTables(), baseline.getTables(), first, names);
		assertEquals(List.of(new DesignerRenames.Entry(table("ORDERS", "C", null), false, true)), renames.entries());
		renames.remove(renames.entries());
		assertEquals(file(table("B", "C", null)), state(renames).declarations());
	}

	@Test
	void anUncertainNameIsAskedAndNotGuessed() {
		final Table orders = design.getTable("ORDERS");
		final var renames = renames();
		final var names = saved();
		orders.setName("SALES");
		names.record(design.getTables());
		final var first = state(renames).declarations();
		// The old and the new name exist, so either can be the table.
		DesignerFixture.table(baseline, "SALES", null);
		renames.rebase(design.getTables(), baseline.getTables(), first, names);
		assertEquals(List.of("ORDERS", "SALES"), renames.questions().getFirst().names());
		assertFalse(state(renames).storable());
		assertEquals(List.of(new DesignerRenames.Entry(table("ORDERS", "SALES", null), false)), renames.entries());
		renames.answer(renames.questions().getFirst(), "SALES", names);
		assertEquals(List.of(), renames.questions());
		assertTrue(state(renames).problems().isEmpty());
	}

	@Test
	void undoBringsBackTheNameOfADeletedColumn() throws Exception {
		DesignerFixture.write(baseline, directory.resolve("schemas/baseline/catalog.xml"));
		final Path file = DesignerFixture.write(design, directory.resolve("schemas/design/catalog.xml"));
		final var document = DesignerDocument.open(file, null, OPTIONS, RUNNING);
		final var editor = document.editor();
		final Table orders = editor.tables().stream().filter(table -> table.getName().equals("ORDERS")).findFirst()
				.orElseThrow();
		editor.renameTable(orders, "SALES");
		editor.renameColumn(orders.getColumns().get("REMARK"), "NOTE");
		document.saveSchema(file, document.content());
		editor.renameColumn(orders.getColumns().get("NOTE"), "MEMO");
		editor.deleteColumns(List.of(orders.getColumns().get("MEMO")));
		final Table details = editor.tables().stream().filter(table -> table.getName().equals("DETAILS")).findFirst()
				.orElseThrow();
		editor.deleteTables(List.of(details));
		// The saved design was applied meanwhile.
		Files.copy(file, directory.resolve("schemas/baseline/catalog.xml"),
				java.nio.file.StandardCopyOption.REPLACE_EXISTING);
		assertTrue(document.isBaselineChanged());
		document.refreshBaseline();
		assertFalse(document.isBaselineChanged());
		assertEquals(file(), document.renames().declarations());
		editor.undo();
		editor.undo();
		assertEquals(file(column("SALES", "NOTE", "MEMO")), document.renames().declarations());
		editor.renameTable(details, "LINES");
		assertEquals(file(table("DETAILS", "LINES", null), column("SALES", "NOTE", "MEMO")),
				document.renames().declarations());
	}

	@Test
	void anUnreadableBaselineStoresNothingUntilItCanBeRead() throws Exception {
		final Path baselineFile = DesignerFixture.write(baseline, directory.resolve("schemas/baseline/catalog.xml"));
		final Path file = DesignerFixture.write(design, directory.resolve("schemas/design/catalog.xml"));
		final var document = DesignerDocument.open(file, null, OPTIONS, RUNNING);
		Files.writeString(baselineFile, "broken");
		document.refreshBaseline();
		assertNotNull(document.baselineProblem());
		assertTrue(document.isBaselineChanged(), "tried again later");
		DesignerFixture.write(baseline, baselineFile);
		document.refreshBaseline();
		assertNull(document.baselineProblem());
	}

	@Test
	void swapsAndReusedNamesAreExplained() {
		final var renames = renames();
		final Column parent = column("ORDERS", "PARENT");
		final Column remark = column("ORDERS", "REMARK");
		parent.setName("X");
		remark.setName("PARENT");
		parent.setName("REMARK");
		final var state = state(renames);
		assertEquals(file(), state.declarations());
		assertEquals(2, state.problems().size());
		assertTrue(state.problems().getFirst().contains("temporary name"), state.problems()::toString);
	}

	@Test
	void entriesThatAreFinishedOrDoNotFitAreKeptUntilRemoved() {
		baseline.getTable("ORDERS").setName("SALES");
		design.getTable("ORDERS").setName("SALES");
		final var finished = table("ORDERS", "SALES", null);
		final var unknown = column("NOWHERE", "A", "B");
		final var renames = renames(finished, unknown);
		assertEquals(List.of(new DesignerRenames.Entry(finished, true), new DesignerRenames.Entry(unknown, false)),
				renames.entries());
		column("SALES", "REMARK").setName("NOTE");
		assertEquals(file(finished, unknown, column("SALES", "REMARK", "NOTE")).columns().declarations().size(),
				state(renames).declarations().columns().declarations().size());
		renames.remove(renames.entries());
		assertEquals(file(column("SALES", "REMARK", "NOTE")), state(renames).declarations());
	}

	@Test
	void aContradictingEntryStopsStoringInsteadOfBeingDropped() {
		final var renames = renames(column("ORDERS", "REMARK", "GONE"));
		assertEquals(1, renames.entries().size());
		column("ORDERS", "REMARK").setName("NOTE");
		assertFalse(state(renames).storable());
		renames.remove(renames.entries());
		assertTrue(state(renames).storable());
	}

	@Test
	void aDeletedColumnIsNoRenameAndUndoBringsTheRenameBack() throws Exception {
		final Path file = DesignerFixture.write(design, directory.resolve("single.xml"));
		final var document = DesignerDocument.open(file, null, OPTIONS, RUNNING);
		final var editor = document.editor();
		final Table orders = editor.tables().stream().filter(table -> table.getName().equals("ORDERS")).findFirst()
				.orElseThrow();
		editor.renameColumn(orders.getColumns().get("REMARK"), "NOTE");
		final var expected = file(column("ORDERS", "REMARK", "NOTE"));
		assertEquals(expected, document.renames().declarations());
		editor.deleteColumns(List.of(orders.getColumns().get("NOTE")));
		assertEquals(file(), document.renames().declarations());
		editor.undo();
		assertEquals(expected, document.renames().declarations());
		editor.undo();
		assertEquals(file(), document.renames().declarations());
		assertFalse(document.isRenamesFileOutdated(document.renames().declarations()), "no file for no renames");
	}

	@Test
	void aSingleFileContinuesFromItsRenameFile() throws Exception {
		design.getTable("ORDERS").setName("SALES");
		final Path file = DesignerFixture.write(design, directory.resolve("single.xml"));
		final Path renamesFile = DesignerDocument.renamesFile(file);
		Files.writeString(renamesFile, RenamesFile.toYaml(file(table("ORDERS", "SALES", null))));
		final var document = DesignerDocument.open(file, null, OPTIONS, RUNNING);
		assertFalse(document.isRenamesFileOutdated(document.renames().declarations()));
		final Table sales = document.editor().tables().stream().filter(table -> table.getName().equals("SALES"))
				.findFirst().orElseThrow();
		document.editor().renameTable(sales, "SALES_2");
		assertEquals(file(table("ORDERS", "SALES_2", null)), document.renames().declarations());
		document.saveRenames(document.renames().declarations());
		assertEquals(file(table("ORDERS", "SALES_2", null)), RenamesFile.read(renamesFile.toFile()));
	}

	@Test
	void anUnreadableRenameFileIsReportedAndNotReplaced() throws Exception {
		final Path file = DesignerFixture.write(design, directory.resolve("single.xml"));
		Files.writeString(DesignerDocument.renamesFile(file), "formatVersion: 9");
		final var document = DesignerDocument.open(file, null, OPTIONS, RUNNING);
		assertNull(document.renames());
		assertTrue(document.problems().getFirst().contains("Renames are not recorded"));
	}

	@Test
	void aDesignIsComparedWithItsBaseline() throws Exception {
		DesignerFixture.write(baseline, directory.resolve("schemas/baseline/catalog.xml"));
		// Renamed outside the designer and not declared: a new table and a deleted one.
		design.getTable("SETTINGS").setName("OPTIONS");
		final Path file = DesignerFixture.write(design, directory.resolve("schemas/design/catalog.xml"));
		final var document = DesignerDocument.open(file, null, OPTIONS, RUNNING);
		for (final Table table : document.editor().tables())
			if (!table.getName().equals("CUSTOMERS"))
				document.editor().renameTable(table, table.getName() + "_X");
		assertEquals(java.util.Set.of(table("ORDERS", "ORDERS_X", null), table("DETAILS", "DETAILS_X", null)),
				java.util.Set.copyOf(document.renames().declarations().tables().declarations()));
		assertNull(DesignerDocument.open(directory.resolve("schemas/baseline/catalog.xml"), null, OPTIONS, RUNNING)
				.renames());
	}
}
