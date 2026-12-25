/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.schemas;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.StringReader;

import javax.xml.stream.XMLStreamException;

import org.junit.jupiter.api.Test;

class RenamedSchemaXmlNamesTest {

	@Test
	void writesAndReadsNewNames() throws Exception {
		final Table table = new Table("t").setReadOnly(true);
		table.getColumns().add(new Column("a"));
		table.getColumns().add(new Column("b"));
		final Index index = new Index("ix").setEnabled(false);
		index.getColumns().add("a");
		index.getIncludedColumns().add("b");
		table.getIndexes().add(index);

		final String xml = table.asXml();
		assertTrue(xml.contains("readOnly=\"true\""), xml);
		assertTrue(xml.contains("enabled=\"false\""), xml);
		assertTrue(xml.contains("<includedColumns"), xml);

		final Table read = new Table();
		read.loadXml(new StringReader(xml));
		assertEquals(Boolean.TRUE, read.getReadOnly());
		final Index readIndex = read.getIndexes().get("ix");
		assertFalse(readIndex.isEnabled());
		assertEquals(1, readIndex.getIncludedColumns().size());
		assertEquals(table, read);
	}

	@Test
	void rejectsOldEnableAttribute() {
		final XMLStreamException enable = assertThrows(XMLStreamException.class,
				() -> new Index().loadXml(new StringReader("<index name=\"ix\" enable=\"false\"/>")));
		assertTrue(enable.getMessage().contains("'enable' was renamed to 'enabled'"), enable.getMessage());
	}

	@Test
	void readsOldReadonlyAttributeBecauseNamesMatchWithoutCase() throws Exception {
		final Table table = new Table();
		table.loadXml(new StringReader("<table name=\"t\" readonly=\"true\"/>"));
		assertEquals(Boolean.TRUE, table.getReadOnly());
	}

	@Test
	void rejectsOldIncludedColumnsElement() {
		final XMLStreamException e = assertThrows(XMLStreamException.class, () -> new Index().loadXml(new StringReader(
				"<index name=\"ix\"><columns><column name=\"a\"/></columns><includes><column name=\"b\"/></includes></index>")));
		assertTrue(e.getMessage().contains("'includes' was renamed to 'includedColumns'"), e.getMessage());
	}
}
