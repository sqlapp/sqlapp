/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 */
package dev.sqlapp.data.schemas;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.io.StringReader;
import java.io.StringWriter;

import org.junit.jupiter.api.Test;

/** Logical names must survive writing and reading Schema XML. */
class DisplayNameXmlTest {

	@Test
	void logicalNamesAreStored() throws Exception {
		final Schema schema = new Schema("S");
		final Table table = new Table("ORDERS").setDisplayName("受注");
		table.getColumns().add(new Column("ID").setDisplayName("番号"));
		schema.getTables().add(table);
		schema.getTables().add(new Table("PLAIN"));
		schema.getViews().add((View) new View("V").setDisplayName("ビュー"));
		final StringWriter writer = new StringWriter();
		schema.writeXml(writer);
		assertFalse(writer.toString().contains("displayName=\"\""));
		final Schema read = (Schema) SchemaUtils.readXml(new StringReader(writer.toString()));
		assertEquals("受注", read.getTable("ORDERS").getDisplayName());
		assertEquals("番号", read.getTable("ORDERS").getColumns().get("ID").getDisplayName());
		assertEquals("ビュー", read.getViews().get("V").getDisplayName());
	}
}
