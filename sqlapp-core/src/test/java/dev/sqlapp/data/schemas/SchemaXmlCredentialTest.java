/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.schemas;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.StringReader;
import java.io.StringWriter;

import javax.xml.stream.XMLStreamException;

import org.junit.jupiter.api.Test;

import dev.sqlapp.util.StaxWriter;

/**
 * Credentials of users and links stay out of Schema XML, equals, diff and
 * toString unless a caller asks for them.
 */
class SchemaXmlCredentialTest {

	private static final String SECRET = "s3cret-value";

	private static Catalog catalog() {
		Catalog catalog = new Catalog("C");
		catalog.getUsers().add(new User("U").setPassword(SECRET));
		catalog.getPublicDbLinks().add(new PublicDbLink("P").setUserId("pu").setPassword(SECRET)
				.setPasswordEncrypted(true));
		Schema schema = new Schema("S");
		catalog.getSchemas().add(schema);
		schema.getDbLinks().add(new DbLink("D").setUserId("du").setPassword(SECRET).setPasswordEncrypted(true));
		schema.getTableLinks().add(new TableLink("T").setUserId("tu").setPassword(SECRET));
		return catalog;
	}

	private static String xml(DbCommonObject<?> obj, boolean writeCredentials) throws XMLStreamException {
		StringWriter writer = new StringWriter();
		StaxWriter stax = new StaxWriter(writer).setWriteCredentials(writeCredentials);
		stax.writeStartDocument();
		((AbstractBaseDbObject<?>) obj).writeXml(stax);
		return writer.toString();
	}

	private static Catalog load(String xml, boolean includeCredentials) throws XMLStreamException {
		XmlReaderOptions options = new XmlReaderOptions();
		options.setIncludeCredentials(includeCredentials);
		Catalog catalog = new Catalog();
		catalog.loadXml(new StringReader(xml), options);
		return catalog;
	}

	@Test
	void writesNoCredentialsByDefault() throws XMLStreamException {
		String xml = xml(catalog(), false);
		assertFalse(xml.contains(SECRET), xml);
		assertFalse(xml.contains("password"), xml);
		Catalog read = load(xml, false);
		assertNull(read.getUsers().get("U").getPassword());
		assertNull(read.getSchemas().get("S").getDbLinks().get("D").getPassword());
		assertFalse(read.getSchemas().get("S").getDbLinks().get("D").isPasswordEncrypted());
	}

	@Test
	void rejectsCredentialsInXmlByDefaultWithoutEchoingThem() throws XMLStreamException {
		String xml = xml(catalog(), true);
		XMLStreamException e = assertThrows(XMLStreamException.class, () -> load(xml, false));
		assertTrue(e.getMessage().contains("includeCredentials"), e.getMessage());
		assertFalse(e.getMessage().contains(SECRET), e.getMessage());
		String[][] cases = { { "user", "password=\"x\"", "catalog" }, { "publicDbLink", "password=\"x\"", "catalog" },
				{ "publicDbLink", "passwordEncrypted=\"true\"", "catalog" }, { "dbLink", "password=\"x\"", "schema" },
				{ "dbLink", "passwordEncrypted=\"true\"", "schema" }, { "tableLink", "password=\"x\"", "schema" } };
		for (String[] c : cases) {
			String element = "<" + c[0] + "s><" + c[0] + " name=\"X\" " + c[1] + "/></" + c[0] + "s>";
			String input = "<catalog name=\"C\">"
					+ (c[2].equals("catalog") ? element
							: "<schemas><schema name=\"S\">" + element + "</schema></schemas>")
					+ "</catalog>";
			assertThrows(XMLStreamException.class, () -> load(input, false), input);
			load(input, true);
		}
	}

	@Test
	void roundTripsCredentialsWhenBothSidesOptIn() throws XMLStreamException {
		String xml = xml(catalog(), true);
		assertTrue(xml.contains(SECRET), xml);
		Catalog read = load(xml, true);
		assertEquals(SECRET, read.getUsers().get("U").getPassword());
		PublicDbLink publicLink = read.getPublicDbLinks().get("P");
		assertEquals(SECRET, publicLink.getPassword());
		assertTrue(publicLink.isPasswordEncrypted());
		DbLink link = read.getSchemas().get("S").getDbLinks().get("D");
		assertEquals(SECRET, link.getPassword());
		assertTrue(link.isPasswordEncrypted());
		assertEquals(SECRET, read.getSchemas().get("S").getTableLinks().get("T").getPassword());
	}

	@Test
	void equalsDiffAndToStringIgnoreCredentials() {
		Catalog original = catalog();
		Catalog changed = catalog();
		changed.getUsers().get("U").setPassword("other");
		changed.getPublicDbLinks().get("P").setPassword("other").setPasswordEncrypted(false);
		changed.getSchemas().get("S").getDbLinks().get("D").setPassword("other").setPasswordEncrypted(false);
		changed.getSchemas().get("S").getTableLinks().get("T").setPassword(null);
		assertTrue(original.equals(changed));
		assertEquals("", original.diff(changed).toString());
		String text = original.getUsers().get("U").toString() + original.getPublicDbLinks().get("P")
				+ original.getSchemas().get("S").getDbLinks().get("D")
				+ original.getSchemas().get("S").getTableLinks().get("T");
		assertFalse(text.contains(SECRET), text);
		assertFalse(text.contains("password"), text);
	}
}
