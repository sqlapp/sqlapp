/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.schemas;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.ByteArrayOutputStream;
import java.io.NotSerializableException;
import java.io.ObjectOutputStream;
import java.io.Serializable;

import org.junit.jupiter.api.Test;

/**
 * The Schema model is not Java-serializable; Schema XML is its persistence
 * format and clone() its copy mechanism.
 */
class SchemaModelSerializationTest {

	@Test
	void schemaModelTypesAreNotSerializable() {
		for (final Class<?> type : new Class<?>[] { DbCommonObject.class, Catalog.class, Schema.class, Table.class,
				Column.class, Index.class, Row.class, RowCollection.class, ColumnCollection.class,
				ColumnPrivilegeCollection.class, DbInfo.class, DbInfoEntry.class, ProductVersionInfo.class,
				TypeStructure.class, AbstractDifference.class }) {
			assertFalse(Serializable.class.isAssignableFrom(type), type.getName());
		}
	}

	@Test
	void writingATableFailsInsteadOfProducingAStream() throws Exception {
		final Table table = new Table("T");
		table.getColumns().add(new Column("C"));
		try (var output = new ObjectOutputStream(new ByteArrayOutputStream())) {
			assertThrows(NotSerializableException.class, () -> output.writeObject(table));
		}
	}
}
