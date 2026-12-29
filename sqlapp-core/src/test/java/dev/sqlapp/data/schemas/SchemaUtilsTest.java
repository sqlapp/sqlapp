/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core.
 *
 * sqlapp-core is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.data.schemas;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.io.StringWriter;
import java.util.Set;

import javax.xml.stream.XMLStreamException;

import org.junit.jupiter.api.Test;

import dev.sqlapp.util.FileUtils;
import dev.sqlapp.util.SeparatedStringBuilder;

public class SchemaUtilsTest {
	@Test
	public void readsOnlyClassPathResources() throws Exception {
		Column relative = SchemaUtils.readXml(SchemaUtilsTest.class, "column.xml");
		String resource = "dev/sqlapp/data/schemas/column.xml";
		assertEquals(relative, SchemaUtils.readXml(SchemaUtilsTest.class, "/" + resource));
		assertEquals(relative, SchemaUtils.readXml(resource));
		assertEquals(relative, SchemaUtils.readXml("/" + resource));
		assertThrows(FileNotFoundException.class, () -> SchemaUtils.readXml("missing-schema.xml"));
		assertThrows(FileNotFoundException.class,
				() -> SchemaUtils.readXml(SchemaUtilsTest.class, "missing-schema.xml"));
	}

	@Test
	public void doesNotFallBackToFilesOrUrls(@org.junit.jupiter.api.io.TempDir java.nio.file.Path directory)
			throws Exception {
		Table table = new Table("日本語 table");
		java.nio.file.Path file = directory.resolve("schema.xml");
		table.writeXml(file.toFile());
		assertEquals(table, SchemaUtils.readXml(file));
		assertEquals(table, SchemaUtils.readXml(file.toFile()));
		for (String name : new String[] { file.toString(), file.toUri().toString() }) {
			assertThrows(FileNotFoundException.class, () -> SchemaUtils.readXml(name));
			assertThrows(FileNotFoundException.class, () -> SchemaUtils.readXml(SchemaUtilsTest.class, name));
		}
		try (InputStream stream = file.toUri().toURL().openStream()) {
			assertEquals(table, SchemaUtils.readXml(stream));
		}
	}

	@Test
	public void opensContextResourceOnceAndClosesIt() throws Exception {
		Table table = new Table("context resource");
		byte[] xml = table.asXml().getBytes(java.nio.charset.StandardCharsets.UTF_8);
		int[] opens = { 0 };
		boolean[] closed = { false };
		ClassLoader original = Thread.currentThread().getContextClassLoader();
		try {
			Thread.currentThread().setContextClassLoader(new ClassLoader(null) {
				@Override
				public InputStream getResourceAsStream(String name) {
					assertEquals("schema.xml", name);
					opens[0]++;
					return new java.io.ByteArrayInputStream(xml) {
						@Override
						public void close() throws IOException {
							closed[0] = true;
							super.close();
						}
					};
				}
			});
			assertEquals(table, SchemaUtils.readXml("schema.xml"));
			assertEquals(1, opens[0]);
			assertTrue(closed[0]);
			Thread.currentThread().setContextClassLoader(null);
			assertTrue(SchemaUtils.readXml("dev/sqlapp/data/schemas/column.xml") instanceof Column);
		} finally {
			Thread.currentThread().setContextClassLoader(original);
		}
	}

	@Test
	public void readsXmlFromReaderWithoutConsumingTheUnderlyingInput() throws Exception {
		Table table = new Table("日本語 table");
		table.getColumns().add("id", c -> c.setDataType(dev.sqlapp.data.db.datatype.DataType.INT));
		Table restored = SchemaUtils.readXml(new StringReader(table.asXml()));
		assertEquals(table, restored);
		Catalog catalog = new Catalog("catalog");
		Schema schema = new Schema("public");
		catalog.getSchemas().add(schema);
		schema.getTables().add(table);
		Catalog restoredCatalog = SchemaUtils.readXml(new StringReader(catalog.asXml()));
		assertEquals(catalog, restoredCatalog);
	}

	@Test
	public void testIsSameTable() {
		Catalog firstCatalog = new Catalog("CATALOG");
		Schema firstSchema = new Schema("PUBLIC");
		firstCatalog.getSchemas().add(firstSchema);
		Table first = new Table("MEMBER");
		firstSchema.getTables().add(first);

		Catalog secondCatalog = new Catalog("catalog");
		Schema secondSchema = new Schema("public");
		secondCatalog.getSchemas().add(secondSchema);
		Table second = new Table("member");
		secondSchema.getTables().add(second);

		assertTrue(SchemaUtils.isSameTable(first, second));
		assertFalse(SchemaUtils.isSameTable(first, new Table("OTHER")));
		assertFalse(SchemaUtils.isSameTable(first, null));
		assertFalse(SchemaUtils.isSameTable(null, null));
	}

	protected void testDb() throws XMLStreamException, IOException {
		final InputStream stream = FileUtils.getInputStream(this.getClass(), "catalog.xml");
		if (stream == null) {
			return;
		}
		final Catalog obj1 = SchemaUtils.readXml(this.getClass(), "catalog.xml");
		final StringWriter stringWriter = new StringWriter();
		final Catalog obj2 = new Catalog();
		obj1.writeXml(stringWriter);
		final StringReader stringReader = new StringReader(stringWriter.toString());
		obj2.loadXml(stringReader);
		assertEquals(obj1, obj2);
	}

	@Test
	public void test() throws FileNotFoundException, XMLStreamException, InterruptedException {
	}

	/**
	 * 複数形テスト
	 */
	@Test
	public void testGetPluralName() {
		assertEquals("indexes", SchemaUtils.getPluralName("index"));
		assertEquals("assemblies", SchemaUtils.getPluralName("assembly"));
		assertEquals("tables", SchemaUtils.getPluralName("table"));
		assertEquals("schemas", SchemaUtils.getPluralName("schemas"));
		assertEquals("settings", SchemaUtils.getPluralName("settings"));
	}

	/**
	 * 単数形テスト
	 */
	@Test
	public void testGetSingularName() {
		assertEquals("index", SchemaUtils.getSingularName("indexes"));
		assertEquals("assembly", SchemaUtils.getSingularName("assemblies"));
		assertEquals("table", SchemaUtils.getSingularName("tables"));
		assertEquals("schema", SchemaUtils.getSingularName("schemas"));
		assertEquals("setting", SchemaUtils.getSingularName("settings"));
	}

	/**
	 * getDroppableClassesテスト
	 */
	@Test
	public void testGetDroppableClasses() {
		System.out.println("*****************************************************");
		final Set<Class<?>> clazzes = SchemaUtils.getDroppableClasses();
		clazzes.forEach(c -> {
			System.out.println(c);
		});
	}

	/**
	 * クラス取得テスト
	 */
	@Test
	public void testgetSubClasses1() {
		final Set<Class<?>> classes = SchemaUtils.getNamedObjectClasses();
		final SeparatedStringBuilder builder = new SeparatedStringBuilder("\n ,");
		builder.setOpenQuate("\"").setCloseQuate("\"");
		System.out.println("*****************************************************");
		for (final Class<?> clazz : classes) {
			builder.add(clazz.getSimpleName());
		}
		System.out.println("*****************************************************");
		System.out.println(classes);
		System.out.println(builder.toString());
		assertEquals(63, classes.size());
		assertTrue(classes.contains(Projection.class));
		// assertTrue(classes.size()>=44, "classes.size()="+classes.size());
	}

	/**
	 * クラス取得テスト
	 */
	@Test
	public void testgetSubClasses2() {
		final Set<Class<?>> classes = SchemaUtils.getSchemaObjectClasses();
		final SeparatedStringBuilder builder = new SeparatedStringBuilder("\n ,");
		builder.setOpenQuate("\"").setCloseQuate("\"");
		System.out.println("*****************************************************");
		for (final Class<?> clazz : classes) {
			builder.add(clazz.getSimpleName());
		}
		System.out.println("*****************************************************");
		System.out.println(classes);
		System.out.println(builder.toString());
		assertEquals(45, classes.size());
		assertTrue(classes.contains(Projection.class));
		// assertTrue(classes.size() >= 32, "classes.size()=" + classes.size());
	}

	@Test
	public void testgetProductInfo() throws XMLStreamException {
		final Catalog cc = new Catalog();
		cc.setCharacterSet("utf8");
		cc.setCharacterSemantics(CharacterSemantics.Char);
		cc.setCollation("utf8_bin");
		cc.setProductName("mysql");
		cc.setProductMajorVersion(5);
		cc.setProductMinorVersion(6);
		cc.setProductRevision(7);
		assertEquals("mysql 5.6.7", SchemaUtils.getProductInfo(cc));
	}

	@Test
	public void testCreateInstance() throws XMLStreamException {
		final Object obj = SchemaUtils.createInstance("settings");
		assertTrue(obj instanceof SettingCollection);
	}

	@Test
	public void testNewInstanceAtSchemas() throws XMLStreamException {
		final SettingCollection obj = SchemaUtils.newInstanceAtSchemas(SettingCollection.class);
		assertTrue(obj instanceof SettingCollection);
	}

	@Test
	public void testNormalizeDataType() throws XMLStreamException {
		assertEquals("STRUCT(x INTEGER, \"Mixed  Case\" MAP(VARCHAR, INTEGER))",
				SchemaUtils.normalizeDataType(" STRUCT(x INTEGER, \"Mixed  Case\" MAP(VARCHAR, INTEGER)) "));
		assertEquals("MAP(VARCHAR, STRUCT(x INTEGER))[]",
				SchemaUtils.normalizeDataType("MAP(VARCHAR, STRUCT(x INTEGER))[]"));
		assertEquals("ROW(\"a.b\" INTEGER,\"low\" ROW(\"X\" INTEGER))ARRAY[3]",
				SchemaUtils.normalizeDataType(" ROW(\"a.b\" INTEGER,\"low\" ROW(\"X\" INTEGER))ARRAY[3] "));
		assertEquals("ENUM('a','b','c')", SchemaUtils.normalizeDataType("enum( 'a', 'b', 'c' )"));
		assertEquals("VARCHAR(MAX)", SchemaUtils.normalizeDataType("VARCHAR(max)"));
		assertEquals("VARCHAR(MAX)", SchemaUtils.normalizeDataType(" VARCHAR ( MAX )"));
		assertEquals("VARCHAR(MAX)", SchemaUtils.normalizeDataType("VARCHAR   (  MAX  )  "));
		assertEquals("DECIMAL(2,1)", SchemaUtils.normalizeDataType("Decimal   ( 2, 1  )  "));
		assertEquals("CHAR", SchemaUtils.normalizeDataType("\"CHAR\""));
	}

	@Test
	public void preservesQuotedQualifiedTypeNamesAndLiteralContents() {
		for (String name : new String[] { "\"Other.Schema\".\"Type \"\"Name\"\"\"", "public.\"Mixed Case\"[]",
				"\"Space  Schema\".\"Type  Name\"[][]", "\"O'Brien\".\"Type.Name\"", "`Other.Schema`.`State  Type`",
				"s.`a``b  c`[]", "`State  Type`", "`State  Type`[][]", "`a.b``c`" }) {
			assertEquals(name, SchemaUtils.normalizeDataType("  " + name + "  "));
		}
		assertEquals("ENUM('a.b','\"quoted\"')", SchemaUtils.normalizeDataType("enum('a.b','\"quoted\"')"));
		assertEquals("ENUM('a`b','x.y')", SchemaUtils.normalizeDataType("enum('a`b','x.y')"));
		assertEquals("DECIMAL(12,3)", SchemaUtils.normalizeDataType("decimal ( 12, 3 )"));
	}
}
