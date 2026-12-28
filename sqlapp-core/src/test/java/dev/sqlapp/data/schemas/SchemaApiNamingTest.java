package dev.sqlapp.data.schemas;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.StringReader;
import java.io.StringWriter;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Comparator;
import java.util.List;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;

class SchemaApiNamingTest {

	@Test
	void writesAndReadsRenamedSchemaXmlNames() throws Exception {
		final Catalog catalog = new Catalog();
		final Schema schema = new Schema("APP");
		final Table table = new Table("T").setReadOnly(true);
		final Column id = new Column("ID").setDataType(DataType.INT);
		final Column note = new Column("NOTE").setDataType(DataType.VARCHAR).setLength(10);
		final Index index = new Index("IX_T", id).setEnabled(false);
		catalog.getSchemas().add(schema);
		schema.getTables().add(table);
		table.getColumns().add(id);
		table.getColumns().add(note);
		table.getIndexes().add(index);
		index.getIncludedColumns().add("NOTE");

		final StringWriter writer = new StringWriter();
		catalog.writeXml(writer);
		final String xml = writer.toString();
		assertTrue(xml.contains("readOnly=\"true\""), xml);
		assertTrue(xml.contains("enabled=\"false\""), xml);
		assertTrue(xml.contains("<includedColumns>"), xml);
		assertFalse(xml.contains("readonly="), xml);
		assertFalse(xml.contains(" enable="), xml);

		final Catalog restored = new Catalog();
		restored.loadXml(new StringReader(xml));
		final Table restoredTable = restored.getSchemas().get("APP").getTables().get("T");
		assertEquals(Boolean.TRUE, restoredTable.getReadOnly());
		final Index restoredIndex = restoredTable.getIndexes().get("IX_T");
		assertFalse(restoredIndex.isEnabled());
		assertEquals("NOTE", restoredIndex.getIncludedColumns().get(0).getName());
	}

	@Test
	void equalsHandlersHaveNoPublicSharedInstances() {
		for (final Class<?> type : List.of(EqualsHandler.class, DefaultSchemaEqualsHandler.class,
				ExcludeFilterEqualsHandler.class, IncludeFilterEqualsHandler.class)) {
			for (final Field field : type.getDeclaredFields()) {
				final int modifiers = field.getModifiers();
				assertFalse(Modifier.isStatic(modifiers) && Modifier.isPublic(modifiers)
						&& EqualsHandler.class.isAssignableFrom(field.getType()), type + "." + field.getName());
			}
		}
	}

	@Test
	void sortsRowsWithComparator() {
		final Table table = new Table("T");
		table.getColumns().add(new Column("ID").setDataType(DataType.INT));
		for (final int value : new int[] { 3, 1, 2 }) {
			final Row row = table.newRow();
			row.put("ID", value);
			table.getRows().add(row);
		}
		table.getRows().sort(Comparator.comparing(row -> (Integer) row.get("ID")));
		assertEquals(List.of(1, 2, 3), table.getRows().stream().map(row -> row.get("ID")).toList());
	}

	@Test
	void sortsEveryCollectionOfSchemaWithTypedComparator() {
		final Schema schema = new Schema("APP");
		schema.getTables().add(new Table("A"));
		schema.getTables().add(new Table("B"));
		final Comparator<DbObject<?>> reversed = Comparator
				.comparing((DbObject<?> object) -> ((Table) object).getName()).reversed();
		schema.sort(reversed);
		assertEquals("B", schema.getTables().get(0).getName());
	}
}
