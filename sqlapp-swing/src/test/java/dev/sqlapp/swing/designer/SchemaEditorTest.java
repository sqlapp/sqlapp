/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.swing.designer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.StringReader;
import java.io.StringWriter;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.schemas.CascadeRule;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.DbCommonObject;
import dev.sqlapp.data.schemas.Domain;
import dev.sqlapp.data.schemas.DomainReferenceSemantics;
import dev.sqlapp.data.schemas.Row;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.SchemaUtils;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.Type;
import dev.sqlapp.data.schemas.TypeStructure;
import dev.sqlapp.data.schemas.View;
import dev.sqlapp.swing.designer.SchemaEditor.CheckSpec;
import dev.sqlapp.swing.designer.SchemaEditor.ForeignKey;
import dev.sqlapp.swing.designer.SchemaEditor.IndexSpec;
import dev.sqlapp.swing.designer.SchemaEditor.UniqueSpec;

class SchemaEditorTest {
	private Catalog catalog;
	private Schema schema;
	private SchemaEditor editor;

	/** Read from XML, as in the designer. */
	@BeforeEach
	void open() throws Exception {
		final Catalog source = new Catalog("C");
		source.setProductName("PostgreSQL");
		source.setProductMajorVersion(16);
		source.setProductMinorVersion(0);
		final Schema first = DesignerFixture.schema();
		source.getSchemas().add(first);
		final Table orders = first.getTable("ORDERS");
		orders.getColumns().add(new Column("LINE").setDataType(DataType.INT));
		orders.getIndexes().add("IX_REMARK", orders.getColumns().get("REMARK"));
		orders.getConstraints().addUniqueConstraint("UQ_LINE", orders.getColumns().get("LINE"));
		final Table settings = first.getTable("SETTINGS");
		settings.getConstraints().addForeignKeyConstraint("FK_SELF", settings.getColumns().get("PARENT"),
				settings.getColumns().get("ID"));
		final Table composite = DesignerFixture.table(first, "COMPOSITE", null);
		composite.setPrimaryKey("PK_COMPOSITE", composite.getColumns().get("ID"), composite.getColumns().get("PARENT"));
		final Table part = DesignerFixture.table(first, "PART", null);
		part.getConstraints()
				.addForeignKeyConstraint("FK_PART",
						new Column[] { part.getColumns().get("ID"), part.getColumns().get("PARENT") },
						new Column[] { composite.getColumns().get("ID"), composite.getColumns().get("PARENT") })
				.setVirtual(true);
		for (int i = 0; i < 3; i++) {
			final Row row = orders.newRow();
			row.put("ID", i);
			row.put("REMARK", "text" + i);
			row.put("LINE", 10 + i);
			orders.getRows().add(row);
		}
		final View view = new View("ORDER_VIEW");
		view.setStatement("SELECT ID FROM ORDERS");
		first.getViews().add(view);
		final Schema second = new Schema("S2");
		source.getSchemas().add(second);
		final Table log = DesignerFixture.table(second, "LOG", null);
		log.getConstraints().addForeignKeyConstraint("FK_LOG", log.getColumns().get("PARENT"),
				orders.getColumns().get("ID"));
		catalog = (Catalog) read(xml(source));
		schema = catalog.getSchemas().get("S");
		editor = new SchemaEditor(catalog);
	}

	private static String xml(final DbCommonObject<?> root) throws Exception {
		final var writer = new StringWriter();
		root.writeXml(writer);
		return writer.toString();
	}

	private static DbCommonObject<?> read(final String xml) throws Exception {
		return SchemaUtils.readXml(new StringReader(xml));
	}

	private Table table(final String name) {
		return schema.getTable(name);
	}

	private Column column(final String table, final String name) {
		return table(table).getColumns().get(name);
	}

	/** Undo restores the same XML, redo repeats it, and the result can be read. */
	private String check(final Runnable change) throws Exception {
		final String before = xml(catalog);
		change.run();
		final String after = xml(catalog);
		assertNotEquals(before, after);
		assertTrue(editor.isModified());
		assertEquals(after, xml(read(after)), "save and reopen");
		for (int i = 0; i < 2; i++) {
			while (editor.canUndo())
				editor.undo();
			assertEquals(before, xml(catalog), "undo");
			assertFalse(editor.isModified());
			while (editor.canRedo())
				editor.redo();
			assertEquals(after, xml(catalog), "redo");
		}
		assertTrue(editor.problems().stream().noneMatch(problem -> problem.contains("missing")),
				editor.problems().toString());
		return after;
	}

	@Test
	void addTableWithColumnsAndKey() throws Exception {
		final String after = check(() -> {
			final Table table = editor.addTable(schema, " NEW ");
			assertEquals("NEW", table.getName());
			final Column id = editor.addColumn(table, 0, "ID");
			editor.setType(id, "bigint");
			assertEquals(DataType.BIGINT, id.getDataType());
			editor.addColumn(table, 0, "FIRST");
			editor.setPrimaryKey(table, List.of(id));
			assertTrue(id.isNotNull());
			editor.setTableTexts(table, "新規", "remarks");
		});
		assertTrue(after.contains("displayName=\"新規\""));
	}

	@Test
	void renameTableFollowsForeignKeysOfAllSchemas() throws Exception {
		final String after = check(() -> editor.renameTable(table("ORDERS"), "SALES"));
		assertFalse(after.contains("\"ORDERS\""));
		assertEquals("SALES", catalog.getSchemas().get("S2").getTable("LOG").getConstraints().getForeignKeyConstraints()
				.getFirst().getRelatedTableName());
		assertEquals(List.of("ORDER_VIEW"), editor.sqlTextWith("orders"));
		assertEquals(List.of(), editor.sqlTextWith("ORDER"));
	}

	@Test
	void renameColumnFollowsKeysAndIndexes() throws Exception {
		final String after = check(() -> {
			editor.renameColumn(column("COMPOSITE", "PARENT"), "SECOND");
			editor.renameColumn(column("ORDERS", "REMARK"), "NOTE");
			editor.renameColumn(column("SETTINGS", "ID"), "SETTING_ID");
		});
		assertTrue(after.contains("<column name=\"NOTE\"/>") || after.contains("name=\"NOTE\""));
		assertEquals("SECOND", table("PART").getConstraints().getForeignKeyConstraints().getFirst().getRelatedColumns()
				.get(1).getName());
		assertEquals("text1", table("ORDERS").getRows().get(1).get("NOTE"));
	}

	@Test
	void deleteTableRemovesForeignKeysOfOtherTables() throws Exception {
		final var dependents = editor.dependents(table("ORDERS"));
		assertEquals(2, dependents.foreignKeys().size());
		assertTrue(dependents.describe().contains("Foreign key FK_LOG of LOG"), dependents.describe().toString());
		check(() -> editor.deleteTables(List.of(table("ORDERS"))));
		assertNull(table("ORDERS"));
	}

	@Test
	void deleteTableWithSelfReference() throws Exception {
		check(() -> editor.deleteTables(List.of(table("SETTINGS"))));
	}

	@Test
	void deleteColumnsRemovesWhatUsesThemAndUndoRestoresRows() throws Exception {
		final List<Column> columns = List.of(column("ORDERS", "ID"), column("ORDERS", "REMARK"),
				column("ORDERS", "LINE"));
		final var dependents = editor.dependents(columns);
		assertEquals(2, dependents.foreignKeys().size());
		assertEquals(2, dependents.constraints().size());
		assertEquals(1, dependents.indexes().size());
		check(() -> editor.deleteColumns(columns));
	}

	@Test
	void deleteColumnOfACompositeKey() throws Exception {
		check(() -> editor.deleteColumns(List.of(column("COMPOSITE", "PARENT"))));
		assertTrue(table("PART").getConstraints().getForeignKeyConstraints().isEmpty());
	}

	@Test
	void moveColumnKeepsRowsAndReferences() throws Exception {
		check(() -> {
			editor.moveColumn(column("ORDERS", "LINE"), 0);
			editor.moveColumn(column("ORDERS", "ID"), 99);
		});
		assertEquals(List.of("LINE", "PARENT", "REMARK", "ID"),
				table("ORDERS").getColumns().stream().map(Column::getName).toList());
		assertEquals(11, ((Number) table("ORDERS").getRows().get(1).get("LINE")).intValue());
		assertTrue(column("ORDERS", "ID").isPrimaryKey());
	}

	@Test
	void changeColumnProperties() throws Exception {
		check(() -> {
			final Column column = column("ORDERS", "REMARK");
			editor.setLength(column, 200L);
			editor.setNotNull(column, true);
			editor.setDefaultValue(column, "'x'");
			editor.setDisplayName(column, "備考");
			editor.setRemarks(column, "text");
		});
	}

	@Test
	void typesAreDerivedFromTheText() throws Exception {
		check(() -> {
			final Column line = column("ORDERS", "LINE");
			editor.setType(line, "VARCHAR(10)");
			assertEquals("11", table("ORDERS").getRows().get(1).get(line));
			final Column column = column("DETAILS", "REMARK");
			editor.setType(column, "CHAR");
			assertEquals(DataType.CHAR, column.getDataType());
			assertEquals(100L, column.getLength(), "kept between character types");
			editor.setType(column, "numeric(10,2)");
			assertEquals(10L, column.getLength());
			assertEquals(2, column.getScale());
			editor.setType(column, "INT");
			assertNull(column.getLength());
			assertNull(column.getScale());
			editor.setType(column, "INT[]");
			assertEquals("INT[]", SchemaEditor.typeName(column));
			editor.setType(column, "my_type(3)");
			assertEquals("MY_TYPE(3)", SchemaEditor.typeName(column));
			assertThrows(IllegalArgumentException.class, () -> editor.setLength(column, 5L));
		});
		assertTrue(SchemaEditor.typeNames(table("ORDERS")).contains("VARCHAR"));
	}

	@Test
	void primaryKeyCanBeChangedRemovedAndCreated() throws Exception {
		check(() -> {
			editor.setPrimaryKey(table("ORDERS"), List.of(column("ORDERS", "LINE"), column("ORDERS", "ID")));
			assertTrue(column("ORDERS", "LINE").isNotNull());
			editor.setPrimaryKey(table("DETAILS"), List.of());
			editor.setPrimaryKey(table("CUSTOMERS"), List.of());
			editor.setPrimaryKey(table("CUSTOMERS"), List.of(column("CUSTOMERS", "REMARK")));
		});
		assertEquals(List.of("LINE", "ID"), table("ORDERS").getConstraints().getPrimaryKeyConstraint().getColumns()
				.stream().map(column -> column.getName()).toList());
	}

	@Test
	void foreignKeysCanBeAddedChangedAndDeleted() throws Exception {
		check(() -> {
			final Table part = table("PART");
			final Table composite = table("COMPOSITE");
			final ForeignKey proposal = editor.proposeForeignKey(part, composite);
			assertEquals(List.of("ID", "PARENT"), proposal.columns().stream().map(Column::getName).toList());
			assertNotEquals("FK_PART", proposal.name());
			final var key = editor.addForeignKey(part, composite, proposal);
			assertEquals(2, composite.getChildRelations().size());
			editor.changeForeignKey(key,
					new ForeignKey("FK_X", proposal.columns().reversed(), proposal.relatedColumns().reversed(),
							CascadeRule.Cascade, CascadeRule.SetNull, true));
			assertEquals(CascadeRule.Cascade, key.getUpdateRule());
			editor.deleteForeignKey(part.getConstraints().getForeignKeyConstraints().stream()
					.filter(other -> "FK_PART".equals(other.getName())).findFirst().orElseThrow());
			assertSame(key, composite.getChildRelations().getFirst());
		});
	}

	@Test
	void foreignKeyToItselfAndToAnotherSchema() throws Exception {
		check(() -> {
			final Table customers = table("CUSTOMERS");
			editor.addForeignKey(customers, customers, new ForeignKey("FK_A", List.of(column("CUSTOMERS", "PARENT")),
					List.of(column("CUSTOMERS", "ID")), null, null, false));
			final Table log = catalog.getSchemas().get("S2").getTable("LOG");
			editor.addForeignKey(customers, log, new ForeignKey("FK_B", List.of(column("CUSTOMERS", "PARENT")),
					List.of(log.getColumns().get("ID")), null, null, false));
		});
	}

	@Test
	void invalidInputLeavesTheModelUnchanged() throws Exception {
		final String before = xml(catalog);
		final Table orders = table("ORDERS");
		assertThrows(IllegalArgumentException.class, () -> editor.renameTable(orders, "CUSTOMERS"));
		assertThrows(IllegalArgumentException.class, () -> editor.renameTable(orders, " "));
		assertThrows(IllegalArgumentException.class, () -> editor.addColumn(orders, 0, "ID"));
		assertThrows(IllegalArgumentException.class, () -> editor.setType(column("ORDERS", "ID"), ""));
		assertThrows(IllegalArgumentException.class, () -> editor.setLength(column("ORDERS", "REMARK"), -1L));
		assertThrows(IllegalArgumentException.class, () -> editor.setNotNull(column("ORDERS", "ID"), false));
		assertThrows(IllegalArgumentException.class,
				() -> editor.addForeignKey(orders, table("CUSTOMERS"), new ForeignKey("FK_ORDERS",
						List.of(column("ORDERS", "PARENT")), List.of(column("CUSTOMERS", "ID")), null, null, false)));
		final var error = assertThrows(IllegalArgumentException.class,
				() -> editor.setType(column("ORDERS", "REMARK"), "INT"));
		assertTrue(error.getMessage().contains("cannot be converted"), error.getMessage());
		assertEquals(before, xml(catalog));
		assertFalse(editor.isModified());
		editor.renameTable(orders, "customers");
		assertTrue(editor.problems().stream().anyMatch(problem -> problem.contains("upper and lower case")));
		editor.renameTable(orders, "orders");
		assertEquals("orders", orders.getName(), "only the case may change");
	}

	@Test
	void theSavedStateIsKnownAfterUndoAndNewChanges() {
		editor.renameTable(table("ORDERS"), "A");
		editor.saved();
		assertFalse(editor.isModified());
		editor.moved("Move", () -> {
		}, () -> {
		});
		assertFalse(editor.isModified(), "positions are not part of the Schema");
		editor.undo();
		editor.undo();
		assertTrue(editor.isModified());
		editor.renameTable(table("ORDERS"), "B");
		assertTrue(editor.isModified());
		assertFalse(editor.canRedo());
	}

	@Test
	void theHistoryIsLimited() {
		for (int i = 0; i < 250; i++)
			editor.setRemarks(column("ORDERS", "ID"), "r" + i);
		editor.saved();
		while (editor.canUndo())
			editor.undo();
		assertTrue(editor.isModified());
		while (editor.canRedo())
			editor.redo();
		assertFalse(editor.isModified());
	}

	@Test
	void aSchemaWithoutProductUsesTheSharedTypes() throws Exception {
		final var plain = new Schema("P");
		final var other = new SchemaEditor(plain);
		final Table table = other.addTable(plain, "T");
		final Column column = other.addColumn(table, 0, "C");
		other.setType(column, "DECIMAL(12,3)");
		final String xml = xml(plain);
		assertEquals(xml, xml(read(xml)));
		assertEquals(3, column.getScale());
	}

	@Test
	void typeAndDomainReferencesAreShownClearedOnPlainTypeAndRestoredByUndo() throws Exception {
		final Domain email = new Domain("EMAIL");
		email.setDataType(DataType.VARCHAR);
		email.setLength(255);
		schema.getDomains().add(email);
		final Type address = new Type("ADDRESS");
		catalog.getSchemas().get("S2").getTypes().add(address);

		final Table customers = table("CUSTOMERS");
		final Column emailColumn = new Column("MAIL");
		emailColumn.setDomain(email);
		emailColumn.setDomainSchemaName("S");
		emailColumn.setDomainReferenceSemantics(DomainReferenceSemantics.TYPE_NAME);
		emailColumn.setDataType(DataType.DOMAIN);
		customers.getColumns().add(emailColumn);

		final Column addressColumn = new Column("ADDR");
		addressColumn.setDataType(DataType.STRUCT);
		addressColumn.setTypeStructure(TypeStructure.namedType("S2", "ADDRESS"));
		addressColumn.setArrayDimension(1);
		customers.getColumns().add(addressColumn);

		// Round-trip through XML before editing, as the designer does when opening a file.
		catalog = (Catalog) read(xml(catalog));
		schema = catalog.getSchemas().get("S");
		editor = new SchemaEditor(catalog);

		final Column mail = column("CUSTOMERS", "MAIL");
		final Column addr = column("CUSTOMERS", "ADDR");
		assertEquals("EMAIL", SchemaEditor.typeName(mail));
		assertEquals("S2.ADDRESS[]", SchemaEditor.typeName(addr));

		// Entering the same displayed name is a no-op and preserves the reference.
		editor.setType(mail, "EMAIL");
		editor.setType(addr, "S2.ADDRESS[]");
		assertFalse(editor.isModified());
		assertEquals("EMAIL", mail.getDomainName());
		assertEquals(TypeStructure.namedType("S2", "ADDRESS"), addr.getTypeStructure());

		// Replacing with a plain type clears the reference, survives save/reopen, and undo restores it.
		final String after = check(() -> {
			editor.setType(mail, "VARCHAR(120)");
			assertNull(mail.getDomainName());
			assertNull(mail.getDomainSchemaName());
			assertNull(mail.getDomainReferenceSemantics());
			assertEquals(DataType.VARCHAR, mail.getDataType());
			assertEquals(120L, mail.getLength());
			assertEquals("VARCHAR", SchemaEditor.typeName(mail));

			editor.setType(addr, "BIGINT");
			assertNull(addr.getTypeStructure());
			assertEquals(0, addr.getArrayDimension());
			assertEquals(DataType.BIGINT, addr.getDataType());
		});
		assertFalse(after.contains("domainName=\"EMAIL\""), after);
		assertFalse(after.contains("TYPE&lt;"), after);

		// Undo restores both references completely, and save/reopen keeps them.
		while (editor.canUndo())
			editor.undo();
		final Column restoredMail = column("CUSTOMERS", "MAIL");
		final Column restoredAddr = column("CUSTOMERS", "ADDR");
		assertEquals("EMAIL", restoredMail.getDomainName());
		assertEquals("S", restoredMail.getDomainSchemaName());
		assertEquals("EMAIL", SchemaEditor.typeName(restoredMail));
		assertEquals(TypeStructure.namedType("S2", "ADDRESS"), restoredAddr.getTypeStructure());
		assertEquals(1, restoredAddr.getArrayDimension());
		assertEquals("S2.ADDRESS[]", SchemaEditor.typeName(restoredAddr));
		final String restoredXml = xml(catalog);
		assertEquals(restoredXml, xml(read(restoredXml)));
	}

	@Test
	void indexesUniqueAndCheckConstraintsCanBeAddedChangedAndDeleted() throws Exception {
		final Table orders = table("ORDERS");
		final Column id = column("ORDERS", "ID");
		final Column line = column("ORDERS", "LINE");
		final Column remark = column("ORDERS", "REMARK");

		assertThrows(IllegalArgumentException.class,
				() -> editor.addIndex(orders, new IndexSpec("IX_EMPTY", List.of(), false, null)));
		assertThrows(IllegalArgumentException.class,
				() -> editor.addIndex(orders, new IndexSpec("IX_REMARK", List.of(id), false, null)));
		assertThrows(IllegalArgumentException.class,
				() -> editor.addUniqueConstraint(orders, new UniqueSpec("UQ_LINE", List.of(id), null)));
		assertThrows(IllegalArgumentException.class,
				() -> editor.addCheckConstraint(orders, new CheckSpec("CK_EMPTY", " ", null)));
		assertThrows(IllegalArgumentException.class,
				() -> editor.deleteUniqueConstraint(orders.getConstraints().getPrimaryKeyConstraint()));

		check(() -> {
			final var idx = editor.addIndex(orders, new IndexSpec("IX_ORDER_LINE", List.of(id, line), false, "idx"));
			editor.changeIndex(idx, new IndexSpec("IX_ORDER_LINE_UQ", List.of(line, id), true, "updated"));
			assertTrue(idx.isUnique());
			assertEquals(List.of("LINE", "ID"), idx.getColumns().stream().map(c -> c.getName()).toList());
			editor.deleteIndex(orders.getIndexes().get("IX_REMARK"));

			final var uq = editor.addUniqueConstraint(orders,
					new UniqueSpec("UQ_ORDER_REMARK", List.of(remark), "uq"));
			editor.changeUniqueConstraint(uq, new UniqueSpec("UQ_ORDER_LINE_REMARK", List.of(line, remark), "uq2"));
			assertEquals(List.of("LINE", "REMARK"), uq.getColumns().stream().map(c -> c.getName()).toList());
			editor.deleteUniqueConstraint(orders.getConstraints().getUniqueConstraints().stream()
					.filter(c -> "UQ_LINE".equals(c.getName())).findFirst().orElseThrow());

			final var ck = editor.addCheckConstraint(orders, new CheckSpec("CK_LINE_POS", "LINE > 0", "positive"));
			editor.changeCheckConstraint(ck, new CheckSpec("CK_LINE_NONNEG", "LINE >= 0", "non-negative"));
			assertEquals("LINE >= 0", ck.getExpression());
			final var tempCheck = editor.addCheckConstraint(orders, new CheckSpec("CK_TEMP", "ID > 0", null));
			editor.deleteCheckConstraint(tempCheck);
		});
	}
}
