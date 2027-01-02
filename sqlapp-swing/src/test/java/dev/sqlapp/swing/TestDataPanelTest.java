/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.swing;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;

import javax.swing.SwingUtilities;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import dev.sqlapp.data.db.command.generator.GeneratorLoadResult;
import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.swing.TestDataService.Template;

/** The screen with the real commands on HSQLDB. */
class TestDataPanelTest {
	@TempDir
	Path temporary;
	private Path directory;
	private Path folder;
	private String url;
	private TestDataPanel panel;
	private final List<String> confirmations = new ArrayList<>();
	private boolean confirm = true;

	@BeforeEach
	void screen() throws Exception {
		directory = temporary.toAbsolutePath().normalize();
		folder = directory.resolve("generator");
		url = "jdbc:hsqldb:mem:testdata" + System.nanoTime();
		sql("CREATE TABLE CUSTOMERS (ID INTEGER PRIMARY KEY, NAME VARCHAR(20) NOT NULL)");
		sql("CREATE TABLE ORDERS (ID INTEGER PRIMARY KEY, CUSTOMER_ID INTEGER NOT NULL"
				+ " CONSTRAINT FK_ORDERS REFERENCES CUSTOMERS, QUANTITY INTEGER NOT NULL)");
		sql("CREATE TABLE NOTES (ID INTEGER PRIMARY KEY)");
		sql("CREATE TABLE \"changelog\" (ID INTEGER PRIMARY KEY)");
		schema();
		swing(() -> {
			panel = new TestDataPanel();
			panel.loadConfirmation = message -> {
				confirmations.add(message);
				return confirm;
			};
			panel.replaceConfirmation = message -> confirm;
			panel.schemaFile.setText(directory.resolve("app.xml").toString());
			panel.templates.setText(folder.toString());
			panel.username.setText("SA");
			panel.newRows.setText("5");
			return null;
		});
	}

	@AfterEach
	void shutdown() throws Exception {
		sql("SHUTDOWN");
	}

	private void sql(final String... statements) throws Exception {
		try (var connection = DriverManager.getConnection(url, "SA", "");
				var statement = connection.createStatement()) {
			for (final String sql : statements)
				statement.execute(sql);
		}
	}

	private long rows(final String table) throws Exception {
		try (var connection = DriverManager.getConnection(url, "SA", "");
				var statement = connection.createStatement();
				var rows = statement.executeQuery("SELECT COUNT(*) FROM " + table)) {
			rows.next();
			return rows.getLong(1);
		}
	}

	private static Table table(final Schema schema, final String name) {
		final var table = new Table(name);
		table.getColumns().add(new Column("ID").setDataType(DataType.INT).setNotNull(true));
		schema.getTables().add(table);
		table.getConstraints().addPrimaryKeyConstraint("PK_" + name, table.getColumns().get("ID"));
		return table;
	}

	private void schema() throws Exception {
		final var schema = new Schema("PUBLIC");
		schema.setProductName("HSQL Database Engine");
		schema.setProductMajorVersion(2);
		schema.setProductMinorVersion(7);
		final var customers = table(schema, "CUSTOMERS");
		customers.getColumns().add(new Column("NAME").setDataType(DataType.VARCHAR).setLength(20).setNotNull(true));
		final var orders = table(schema, "ORDERS");
		orders.getColumns().add(new Column("CUSTOMER_ID").setDataType(DataType.INT).setNotNull(true));
		orders.getColumns().add(new Column("QUANTITY").setDataType(DataType.INT).setNotNull(true));
		orders.getConstraints().addForeignKeyConstraint("FK_ORDERS", orders.getColumns().get("CUSTOMER_ID"),
				customers.getColumns().get("ID"));
		table(schema, "NOTES");
		table(schema, "changelog");
		schema.writeXml(directory.resolve("app.xml").toFile());
	}

	private static <T> T swing(final Callable<T> action) throws Exception {
		final var task = new FutureTask<>(action);
		SwingUtilities.invokeAndWait(task);
		return task.get();
	}

	private void run(final Runnable action) throws Exception {
		swing(() -> {
			action.run();
			return null;
		});
		for (int i = 0; i < 3000 && swing(panel::isBusy); i++)
			Thread.sleep(10);
		assertFalse(swing(panel::isBusy));
	}

	private Object[] column(final int column) throws Exception {
		return swing(() -> java.util.stream.IntStream.range(0, panel.model.getRowCount())
				.mapToObj(row -> panel.model.getValueAt(row, column)).toArray());
	}

	private void select(final String... tables) throws Exception {
		swing(() -> {
			panel.model.select(row -> List.of(tables).contains(panel.model.template(row).table()));
			return null;
		});
	}

	private String status() throws Exception {
		return swing(() -> panel.statusPanel.detailsText());
	}

	private void createTemplates(final String... tables) throws Exception {
		run(panel::listTables);
		select(tables);
		run(() -> panel.create(false));
	}

	private void connect() throws Exception {
		swing(() -> {
			panel.jdbcUrl.setText(url);
			return null;
		});
	}

	@Test
	void templatesAndPreviewNeedNoConnection() throws Exception {
		run(panel::listTables);
		assertArrayEquals(new Object[] { "PUBLIC.CUSTOMERS", "PUBLIC.ORDERS", "PUBLIC.NOTES" },
				column(TestDataTableModel.TABLE), "the history table is not offered");
		assertFalse(swing(panel.load::isEnabled));

		select("CUSTOMERS", "ORDERS");
		run(() -> panel.create(false));
		assertArrayEquals(new Object[] { "CUSTOMERS.xlsx", "ORDERS.xlsx", "none" },
				column(TestDataTableModel.TEMPLATE), status());
		assertArrayEquals(new Object[] { "5", "5", null }, column(TestDataTableModel.ROWS));
		assertTrue(swing(panel.load::isEnabled));

		run(panel::preview);
		swing(() -> {
			assertEquals(2, panel.previewTable.getItemCount(), panel.statusPanel.detailsText());
			assertEquals(5, panel.previewModel.getRowCount());
			assertEquals("NAME", panel.previewModel.getColumnName(1));
			// The customers of an order come from the database.
			assertTrue(panel.notes.getText().contains("FK_ORDERS"), panel.notes.getText());
			return null;
		});
		assertEquals(0, rows("CUSTOMERS"));
	}

	@Test
	void existingTemplatesAreKeptAndReplacedOnlyWithABackup() throws Exception {
		createTemplates("CUSTOMERS");
		final Path file = folder.resolve("CUSTOMERS.xlsx");
		final byte[] edited = Files.readAllBytes(file);
		select("CUSTOMERS", "NOTES");
		run(() -> panel.create(false));
		assertArrayEquals(edited, Files.readAllBytes(file));
		assertTrue(Files.exists(folder.resolve("NOTES.xlsx")), status());

		select("CUSTOMERS");
		confirm = false;
		run(() -> panel.create(true));
		assertArrayEquals(edited, Files.readAllBytes(file));
		confirm = true;
		swing(() -> {
			panel.newRows.setText("7");
			return null;
		});
		run(() -> panel.create(true));
		assertEquals("7", column(TestDataTableModel.ROWS)[0]);
		try (var files = Files.list(folder)) {
			final var backups = files.filter(one -> one.toString().endsWith(".bak")).toList();
			assertEquals(1, backups.size());
			assertArrayEquals(edited, Files.readAllBytes(backups.getFirst()));
		}
	}

	@Test
	void loadsADesignedTableWithoutWritingConfiguration() throws Exception {
		createTemplates("CUSTOMERS", "ORDERS");
		connect();
		confirm = false;
		run(panel::load);
		assertEquals(0, rows("CUSTOMERS"));
		final String first = confirmations.getFirst();
		assertTrue(first.contains("PUBLIC.CUSTOMERS: 5 rows (CUSTOMERS.xlsx)"), first);
		assertTrue(first.indexOf("CUSTOMERS:") < first.indexOf("ORDERS:"), first);
		assertTrue(first.contains(url), first);
		assertTrue(first.contains("rows can remain"), first);
		assertFalse(first.contains("ALREADY LOADED"), first);

		confirm = true;
		run(panel::load);
		assertEquals(5, rows("CUSTOMERS"), status());
		assertEquals(5, rows("ORDERS"), status());
		assertArrayEquals(new Object[] { "Completed", "Completed", null }, column(TestDataTableModel.LOAD));
		assertArrayEquals(new Object[] { 5L, 5L, null }, column(TestDataTableModel.COMMITTED));

		// The application knows of the load, whatever its result was.
		run(panel::load);
		assertTrue(confirmations.getLast().contains("ALREADY LOADED"), confirmations.getLast());
		assertEquals(10, rows("CUSTOMERS"));
		run(panel::count);
		assertEquals(10L, column(TestDataTableModel.PRESENT)[0]);

		final Path saved = directory.resolve("result.json");
		swing(() -> {
			panel.saveResult(saved);
			return null;
		});
		assertTrue(Files.readString(saved).contains("\"COMPLETED\""), Files.readString(saved));
	}

	@Test
	void aFailedLoadShowsWhatRemainsAndTheRestCanBeLoaded() throws Exception {
		createTemplates("CUSTOMERS", "ORDERS", "NOTES");
		sql("ALTER TABLE NOTES ADD CONSTRAINT CK_NOTES CHECK (ID < -1000)");
		connect();
		run(panel::load);
		assertArrayEquals(new Object[] { "Completed", "Not started", "Failed, rows may remain" },
				column(TestDataTableModel.LOAD), status());
		assertArrayEquals(new Object[] { 5L, null, 0L }, column(TestDataTableModel.COMMITTED));
		assertEquals(5, rows("CUSTOMERS"));
		assertEquals(0, rows("NOTES"));
		assertTrue(status().contains("CK_NOTES"), status());
		assertFalse(status().contains(url), status());
		assertFalse(status().toLowerCase(java.util.Locale.ROOT).contains("rolled back"), status());

		swing(() -> {
			panel.selectNotStarted.doClick(0);
			return null;
		});
		run(panel::load);
		assertFalse(confirmations.getLast().contains("ALREADY LOADED"), confirmations.getLast());
		assertEquals(5, rows("ORDERS"), status());
		assertEquals(5, rows("CUSTOMERS"));
	}

	@Test
	void summaryNamesRowsThatWereSkipped() {
		final var entries = List.of(
				new GeneratorLoadResult.Entry("PUBLIC", "A", "A.xlsx", GeneratorLoadResult.Status.COMPLETED, 100L, 99L, null),
				new GeneratorLoadResult.Entry("PUBLIC", "B", "B.xlsx", GeneratorLoadResult.Status.COMPLETED, 100L, 100L, null));
		final String[] lines = TestDataPanel
				.summary(new TestDataService.Load(new GeneratorLoadResult(entries), null)).split("\n");
		assertTrue(lines[0].contains("99 rows committed of 100 generated"), lines[0]);
		assertTrue(lines[1].endsWith("100 rows committed"), lines[1]);
	}

	@Test
	void templatesThatDoNotFitTheDatabaseInsertNothing() throws Exception {
		createTemplates("CUSTOMERS", "NOTES");
		sql("DROP TABLE NOTES");
		connect();
		run(panel::load);
		assertTrue(confirmations.isEmpty());
		assertTrue(status().startsWith("Nothing was loaded."), status());
		assertEquals(0, rows("CUSTOMERS"));
	}

	@Test
	void readsTablesAndPreviewsFromADatabase() throws Exception {
		connect();
		swing(() -> {
			panel.fromDatabase.setSelected(true);
			return null;
		});
		createTemplates("CUSTOMERS", "ORDERS");
		assertTrue(Files.exists(folder.resolve("ORDERS.xlsx")), status());
		select("CUSTOMERS");
		run(panel::preview);
		assertEquals(5, swing(panel.previewModel::getRowCount), status());
		assertEquals(0, rows("CUSTOMERS"));
	}

	@Test
	void aBrokenTemplateIsShownAndCannotBeSelected() throws Exception {
		createTemplates("CUSTOMERS");
		Files.writeString(folder.resolve("BAD.yaml"), "name: [");
		Files.writeString(folder.resolve("~$CUSTOMERS.xlsx"), "lock file of Excel");
		run(panel::listTables);
		final int last = swing(panel.model::getRowCount) - 1;
		assertEquals("cannot be read", column(TestDataTableModel.ROWS)[last]);
		assertFalse(swing(() -> panel.model.isCellEditable(last, 0)));
		assertTrue(status().contains("BAD.yaml"), status());
		swing(() -> {
			panel.selectAll.doClick(0);
			return null;
		});
		assertTrue(swing(() -> panel.model.selected(one -> "BAD".equals(one.table())).isEmpty()));
	}

	@Test
	void textsHideSecretsAndNameTheGradleTasks() throws Exception {
		assertEquals("jdbc:sqlserver://host", TestDataPanel.database("jdbc:sqlserver://host;password=secret"));
		assertEquals("jdbc:postgresql://host/db", TestDataPanel.database("jdbc:postgresql://u:p@host/db?password=x"));
		assertEquals("3", TestDataService.rows(" iterator( 3 ) "));
		assertEquals("iterator(n)", TestDataService.rows("iterator(n)"));
		createTemplates("CUSTOMERS");
		swing(() -> {
			panel.setProjectFolder(() -> directory);
			panel.batchesPerCommit.setText("1");
			final String text = panel.gradleText();
			assertTrue(text.contains("tasks.register('generateData', GenerateDataTask)"), text);
			assertTrue(text.contains("directory.set(file('generator'))"), text);
			assertTrue(text.contains("includes.set(['CUSTOMERS.xlsx'])"), text);
			assertTrue(text.contains("batchesPerCommit.set(1L)"), text);
			panel.batchesPerCommit.setText("x");
			assertEquals(null, panel.gradleText());
			assertTrue(panel.status.getText().contains("batches per commit"), panel.status.getText());
			return null;
		});
		assertEquals("A", new Template(null, "A", null, null, null).name());
	}
}
