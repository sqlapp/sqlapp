/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.db2.i;

import static org.junit.jupiter.api.Assertions.*;

import java.io.StringReader;
import java.sql.DriverManager;
import java.util.Properties;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.SchemaUtils;

/** Read-only: no fixture objects, no changes to system values or job attributes. */
class Db2ISettingsExternalTest {
	@Test
	void readsSystemValuesFiltersAndRetainsThemInCatalogXml() throws Exception {
		String url = required("SQLAPP_DB2_I_JDBC_URL");
		if (!url.startsWith("jdbc:as400://"))
			throw new IllegalArgumentException("SQLAPP_DB2_I_JDBC_URL must use jdbc:as400://");
		var properties = new Properties();
		properties.setProperty("user", required("SQLAPP_DB2_I_USER"));
		properties.setProperty("password", required("SQLAPP_DB2_I_PASSWORD"));
		properties.setProperty("prompt", "false");
		properties.setProperty("login timeout", "20");
		properties.setProperty("socket timeout", "30000");
		try (var connection = DriverManager.getConnection(url, properties)) {
			var dialect = DialectResolver.getInstance().getDialect(connection);
			assertInstanceOf(Db2I75.class, dialect);
			var reader = dialect.getCatalogReader().getSettingReader();
			assertNotNull(reader);
			var all = reader.getAllFull(connection);
			assertFalse(all.isEmpty());
			assertEquals(all.size(), all.stream().map(setting -> setting.getName()).distinct().count());
			reader.setObjectName("QCCSID");
			var filtered = reader.getAllFull(connection);
			assertEquals(1, filtered.size());
			assertEquals("QCCSID", filtered.getFirst().getName());
			try (var statement = connection.createStatement();
					var rows = statement.executeQuery("SELECT CURRENT_NUMERIC_VALUE FROM QSYS2.SYSTEM_VALUE_INFO"
							+ " WHERE SYSTEM_VALUE_NAME='QCCSID'")) {
				assertTrue(rows.next());
				assertEquals(rows.getBigDecimal(1).toPlainString(), filtered.getFirst().getValue());
			}
			reader.setObjectName(null);
			var catalog = new Catalog();
			reader.loadFull(connection, catalog);
			Catalog copy = SchemaUtils.readXml(new StringReader(catalog.asXml()));
			assertEquals(all.size(), copy.getSettings().size());
			assertEquals(filtered.getFirst(), copy.getSettings().get("QCCSID"));
			for (var setting : catalog.getSettings())
				assertTrue(setting.equals(copy.getSettings().get(setting.getName())),
						"XML changed system value " + setting.getName());
			System.out.println("Read " + all.size() + " system values on IBM i "
					+ connection.getMetaData().getDatabaseProductVersion());
		}
	}

	private static String required(String name) {
		String value = System.getenv(name);
		if (value == null || value.isBlank()) throw new IllegalStateException("Required environment variable: " + name);
		return value;
	}
}
