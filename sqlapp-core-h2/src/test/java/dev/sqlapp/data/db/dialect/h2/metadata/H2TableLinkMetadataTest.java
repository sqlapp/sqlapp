/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.h2.metadata;

import static dev.sqlapp.data.db.dialect.h2.metadata.H2DialectRoundTripTest.read;
import static org.junit.jupiter.api.Assertions.*;

import java.sql.DriverManager;

import org.junit.jupiter.api.Test;

class H2TableLinkMetadataTest {
	@Test
	void doesNotReadLinkedTablesAsOrdinaryOrTemporaryTables() throws Exception {
		try (var connection = DriverManager.getConnection("jdbc:h2:mem:");
				var statement = connection.createStatement()) {
			statement.execute("CREATE TABLE T(ID INT)");
			statement.execute("CREATE LINKED TABLE LNK('org.h2.Driver', 'jdbc:h2:mem:', '', '', '(SELECT 1 AS X)')");
			var schema = read(connection, "PUBLIC");
			assertNotNull(schema.getTables().get("T"));
			assertNull(schema.getTables().get("LNK"));
			assertNotNull(schema.getTableLinks().get("LNK"));
		}
	}

	@Test
	void doesNotReadTheLinkPassword() throws Exception {
		try (var connection = DriverManager.getConnection("jdbc:h2:mem:");
				var statement = connection.createStatement()) {
			statement.execute(
					"CREATE LINKED TABLE LNK('org.h2.Driver', 'jdbc:h2:mem:', 'sa', 'Link5ecret', '(SELECT 1 AS X)')");
			var schema = read(connection, "PUBLIC");
			var link = schema.getTableLinks().get("LNK");
			assertNotNull(link);
			// H2 2.x exposes no link definition; 1.4 parses it but skips the password.
			assertNull(link.getPassword());
			var writer = new java.io.StringWriter();
			var stax = new dev.sqlapp.util.StaxWriter(writer).setWriteCredentials(true);
			stax.writeStartDocument();
			schema.writeXml(stax);
			String text = writer + schema.toString() + link;
			assertFalse(text.contains("Link5ecret"), text);
		}
	}
}
