/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.command.html;

import static org.junit.jupiter.api.Assertions.*;

import java.io.File;
import java.nio.file.Files;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.schemas.*;

class IndexVisibilityHtmlDocsTest {
	private static final String VISIBLE = java.util.ResourceBundle
			.getBundle("dev.sqlapp.data.db.command.html.resources.messages").getString("Visible") + "</th>";

	private static final String FILL_FACTOR = java.util.ResourceBundle
			.getBundle("dev.sqlapp.data.db.command.html.resources.messages").getString("FillFactor") + "</th>";

	@TempDir
	File directory;

	@Test
	void columnsAppearOnlyWhenAnIndexUsesThem() throws Exception {
		Catalog catalog = new Catalog("db");
		Schema schema = new Schema("s");
		catalog.getSchemas().add(schema);
		Table plain = table("plain");
		Table special = table("special");
		special.getIndexes().get("i").setUnique(true).setVisible(false).setNullsDistinct(NullsDistinct.NotDistinct)
				.setFillFactor(73);
		schema.getTables().add(plain);
		schema.getTables().add(special);
		var command = new GenerateHtmlDocsCommand();
		command.setCatalog(catalog);
		command.setOutputDirectory(directory);
		command.setMultiThread(false);
		command.run();
		String html = detail(special);
		assertTrue(html.contains("NULLS NOT DISTINCT"), html);
		assertTrue(html.contains(VISIBLE), html);
		assertTrue(html.contains(FILL_FACTOR), html);
		assertTrue(html.contains(">73</td>"), html);
		String other = detail(plain);
		assertFalse(other.contains(VISIBLE), other);
		assertFalse(other.contains(FILL_FACTOR), other);
		assertFalse(other.contains("NULLS "), other);
	}

	private static Table table(String name) {
		Table table = new Table(name);
		table.getColumns().add("a", c -> c.setDataType(DataType.INT));
		table.getIndexes().add(new Index("i", table.getColumns().get("a")));
		return table;
	}

	private String detail(Table table) throws Exception {
		return Files.readString(directory.toPath().resolve("tables/" + HtmlUtils.objectFullPath(table) + ".html"));
	}
}
