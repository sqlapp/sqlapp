/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.schemas;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.StringReader;
import java.io.StringWriter;
import java.util.regex.Pattern;

import javax.xml.stream.XMLStreamException;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.util.StaxWriter;

class SchemaXmlFormatTest {

	private static final Pattern VERSION = Pattern.compile("formatVersion=\"1\"");

	@Test
	void writesTheVersionOnTheRootElementOnly() throws XMLStreamException {
		final Catalog catalog = new Catalog("cat");
		final Schema schema = new Schema("app");
		catalog.getSchemas().add(schema);
		final Table table = new Table("orders");
		table.getColumns().add(new Column("id").setDataType(DataType.INT));
		schema.getTables().add(table);

		final String xml = catalog.asXml();

		assertTrue(xml.contains("<catalog xml:space=\"preserve\" formatVersion=\"1\""), xml);
		assertEquals(1, VERSION.matcher(xml).results().count(), xml);
	}

	@Test
	void readsTheCurrentVersion() throws XMLStreamException {
		final Table original = new Table("orders");
		original.getColumns().add(new Column("id").setDataType(DataType.INT));

		final Table restored = new Table();
		restored.loadXml(new StringReader(original.asXml()));

		assertEquals("orders", restored.getName());
		assertEquals(1, restored.getColumns().size());
	}

	@Test
	void readsADocumentWithoutTheVersionAsTheCurrentVersion() throws XMLStreamException {
		final Table table = new Table();
		table.loadXml(new StringReader("<table name=\"orders\"><columns><column name=\"id\"/></columns></table>"));

		assertEquals("orders", table.getName());
		assertEquals(1, table.getColumns().size());
	}

	@Test
	void rejectsAnUnsupportedVersion() {
		final Table table = new Table();
		final XMLStreamException e = assertThrows(XMLStreamException.class,
				() -> table.loadXml(new StringReader("<table formatVersion=\"2\" name=\"orders\"/>")));

		assertTrue(e.getMessage().contains("formatVersion \"2\""), e.getMessage());
		assertTrue(e.getMessage().contains("reads version 1"), e.getMessage());
	}

	@Test
	void rejectsAVersionThatIsNotANumber() {
		final Table table = new Table();
		assertThrows(XMLStreamException.class,
				() -> table.loadXml(new StringReader("<table formatVersion=\"\" name=\"orders\"/>")));
	}

	@Test
	void checksOnlyTheRootElement() throws XMLStreamException {
		final Table table = new Table();
		table.loadXml(new StringReader(
				"<table formatVersion=\"1\" name=\"orders\"><columns><column formatVersion=\"9\" name=\"id\"/></columns></table>"));

		assertEquals(1, table.getColumns().size());
	}

	@Test
	void htmlModeWritesNoVersion() throws XMLStreamException {
		final StringWriter writer = new StringWriter();
		final StaxWriter stax = new StaxWriter(writer).setHtmlMode();
		stax.writeElement("div", () -> stax.writeCharacters("text"));

		assertFalse(writer.toString().contains("formatVersion"), writer.toString());
	}
}
