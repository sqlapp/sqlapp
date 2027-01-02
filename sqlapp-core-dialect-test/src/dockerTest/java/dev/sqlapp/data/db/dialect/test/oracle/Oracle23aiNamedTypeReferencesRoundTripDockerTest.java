/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.oracle;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.oracle.OracleContainer;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.sql.ConnectionSqlExecutor;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Domain;
import dev.sqlapp.data.schemas.DomainReferenceSemantics;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.SchemaUtils;
import dev.sqlapp.data.schemas.Table;

/**
 * Real-database round-trip verification for Oracle 23ai ASSOCIATION domain
 * references: metadata read, physical type preservation, XML persistence,
 * Domain and DomainColumn rename + recreate, and physical-type diff retention.
 */
class Oracle23aiNamedTypeReferencesRoundTripDockerTest {

	@TempDir
	Path tempDir;

	@Test
	void roundTripsOracle23aiAssociationDomainsXmlRenameRecreateAndPhysicalDiff() throws Exception {
		try (OracleContainer container = new OracleContainer(OracleTestEnvironment.image())) {
			container.start();
			try (Connection connection = DriverManager.getConnection(container.getJdbcUrl(), container.getUsername(),
					container.getPassword())) {
				final Dialect dialect = DialectResolver.getInstance().getDialect(connection);
				OracleTestEnvironment.assertExpectedDialect(dialect);
				final String schemaName = container.getUsername().toUpperCase(java.util.Locale.ROOT);

				try (var stmt = connection.createStatement()) {
					stmt.execute("CREATE DOMAIN email_dom AS VARCHAR2(100)");
					stmt.execute("CREATE DOMAIN addr_dom AS (city AS VARCHAR2(30), zip AS VARCHAR2(10))");
					stmt.execute("CREATE TABLE customers ("
							+ "id NUMBER(10) PRIMARY KEY, "
							+ "email VARCHAR2(100) DOMAIN email_dom, "
							+ "city VARCHAR2(30), "
							+ "zip VARCHAR2(10), "
							+ "DOMAIN addr_dom (city, zip))");
				}

				// 1. Read schema from real Oracle 23ai
				final Schema readSchema = readSchema(dialect, connection, schemaName);
				final Table customers = readSchema.getTables().get("CUSTOMERS");
				assertNotNull(customers);
				final Column email = customers.getColumns().get("EMAIL");
				assertEquals("EMAIL_DOM", email.getDomainName());
				assertEquals(DomainReferenceSemantics.ASSOCIATION, email.getDomainReferenceSemantics());
				assertEquals(100L, email.getLength(), "ASSOCIATION must retain physical column length");

				final Column city = customers.getColumns().get("CITY");
				final Column zip = customers.getColumns().get("ZIP");
				assertEquals("ADDR_DOM", city.getDomainName());
				assertEquals("CITY", city.getDomainColumnName());
				assertEquals(DomainReferenceSemantics.ASSOCIATION, city.getDomainReferenceSemantics());
				assertEquals(30L, city.getLength());
				assertEquals("ADDR_DOM", zip.getDomainName());
				assertEquals("ZIP", zip.getDomainColumnName());
				assertEquals(10L, zip.getLength());

				// 2. Physical length change must still produce a diff under ASSOCIATION semantics
				final Table modifiedCustomers = customers.clone();
				modifiedCustomers.getColumns().get("EMAIL").setLength(120L);
				assertFalse(customers.diff(modifiedCustomers).toDifference().getChangedProperties(dialect).isEmpty(),
						"Physical length change on ASSOCIATION column must produce a diff");

				// 3. Schema XML round-trip
				final Path xmlFile = tempDir.resolve("oracle-schema.xml");
				readSchema.writeXml(xmlFile.toFile());
				final Schema xmlSchema = (Schema) SchemaUtils.readXml(xmlFile.toFile());
				xmlSchema.setDialect(dialect);
				final Column xmlEmail = xmlSchema.getTables().get("CUSTOMERS").getColumns().get("EMAIL");
				assertEquals("EMAIL_DOM", xmlEmail.getDomainName());
				assertEquals(100L, xmlEmail.getLength());

				// 4. Rename Domain and DomainColumn component, drop originals, recreate on real Oracle 23ai
				final Domain emailDom = xmlSchema.getDomains().get("EMAIL_DOM");
				emailDom.setName("EMAIL_DOM_V2");
				final Domain addrDom = xmlSchema.getDomains().get("ADDR_DOM");
				addrDom.getColumns().get("ZIP").setName("POSTAL_CODE");
				// The 26ai reader also keeps the complete DDL, which has the old names and
				// takes precedence over the model.
				emailDom.setDefinition((String) null);
				addrDom.setDefinition((String) null);

				assertEquals("EMAIL_DOM_V2", xmlEmail.getDomainName());
				assertEquals("POSTAL_CODE",
						xmlSchema.getTables().get("CUSTOMERS").getColumns().get("ZIP").getDomainColumnName());

				try (var stmt = connection.createStatement()) {
					stmt.execute("DROP TABLE customers PURGE");
					stmt.execute("DROP DOMAIN email_dom");
					stmt.execute("DROP DOMAIN addr_dom");
				}
				final List<SqlOperation> createOps = dialect.createSqlFactoryRegistry().createDdlSql(
						List.of(emailDom, addrDom, xmlSchema.getTables().get("CUSTOMERS")), SqlType.CREATE);
				assertFalse(createOps.isEmpty());
				new ConnectionSqlExecutor(connection).execute(createOps);

				// 5. Re-read recreated objects from real Oracle 23ai
				final Schema recreated = readSchema(dialect, connection, schemaName);
				assertNotNull(recreated.getDomains().get("EMAIL_DOM_V2"));
				final Table recreatedCustomers = recreated.getTables().get("CUSTOMERS");
				assertEquals("EMAIL_DOM_V2", recreatedCustomers.getColumns().get("EMAIL").getDomainName());
				assertEquals("POSTAL_CODE", recreatedCustomers.getColumns().get("ZIP").getDomainColumnName());
				assertEquals(100L, recreatedCustomers.getColumns().get("EMAIL").getLength());
			}
		}
	}

	private static Schema readSchema(final Dialect dialect, final Connection connection, final String name) {
		final var reader = dialect.getCatalogReader().getSchemaReader();
		reader.setSchemaName(name);
		return reader.getAllFull(connection).stream().filter(s -> name.equalsIgnoreCase(s.getName())).findFirst()
				.orElseThrow();
	}
}
