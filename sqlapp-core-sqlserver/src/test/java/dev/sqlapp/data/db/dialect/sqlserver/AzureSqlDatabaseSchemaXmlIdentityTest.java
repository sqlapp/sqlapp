/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlserver;

import static org.junit.jupiter.api.Assertions.*;
import java.io.StringReader;
import java.util.List;
import org.junit.jupiter.api.Test;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.SchemaUtils;
import dev.sqlapp.data.schemas.TableSpace;

class AzureSqlDatabaseSchemaXmlIdentityTest {
	private static void assertSkipped(Dialect dialect, TableSpace group) {
		assertInstanceOf(AzureSqlDatabase.class, dialect);
		for (var type : List.of(SqlType.CREATE, SqlType.DROP)) {
			var operations = dialect.createSqlFactoryRegistry().createSqlRequired(group, type);
			assertEquals(1, operations.size());
			assertEquals(SqlType.COMMENT, operations.getFirst().getSqlType());
			assertTrue(operations.getFirst().getSqlText().startsWith("-- Skipped filegroup"));
		}
	}

	@Test
	void recordsServiceIdentityWithoutChangingReportedJdbcVersion() throws Exception {
		var dialect = new AzureSqlDatabase();
		var reported = new ProductVersionInfo().setName("Microsoft SQL Server").setMajorVersion(12)
				.setMinorVersion(0).setRevision(7000);
		var recorded = dialect.getRecordedProductVersionInfo(reported);
		assertEquals("Azure SQL Database", recorded.getName());
		assertEquals(12, recorded.getMajorVersion()); assertEquals(0, recorded.getMinorVersion());
		assertEquals(7000, recorded.getRevision());
		assertEquals("Microsoft SQL Server", reported.getName());
		var schema = new Schema("sales");
		schema.setProductName(recorded.getName()).setProductMajorVersion(recorded.getMajorVersion())
				.setProductMinorVersion(recorded.getMinorVersion()).setProductRevision(recorded.getRevision());
		schema.setDialect(dialect);
		String xml = schema.asXml(); assertTrue(xml.contains("productName=\"Azure SQL Database\""), xml);
		final Schema restored = SchemaUtils.readXml(new StringReader(xml));
		assertEquals("Azure SQL Database", restored.getProductName());
		assertSkipped(restored.getDialect(), new TableSpace("PRIMARY").setDefault(true));
	}

	@Test
	void catalogAndFilegroupRestoreServiceWithoutExplicitDialectInjection() throws Exception {
		var recorded = DialectHolder.defaultAzureSqlDatabase.getRecordedProductVersionInfo(
				new ProductVersionInfo().setName("Microsoft SQL Server").setMajorVersion(12).setMinorVersion(0));
		var catalog = new Catalog("application_db");
		catalog.setProductName(recorded.getName()).setProductMajorVersion(recorded.getMajorVersion())
				.setProductMinorVersion(recorded.getMinorVersion());
		var primary = new TableSpace("PRIMARY").setDefault(true);
		primary.getSpecifics().put("type", "ROWS_FILEGROUP"); primary.getSpecifics().put("has_files", "true");
		catalog.getTableSpaces().add(primary);
		final Catalog restored = SchemaUtils.readXml(new StringReader(catalog.asXml()));
		assertSkipped(restored.getDialect(), restored.getTableSpaces().getFirst());
		assertSkipped(restored.getTableSpaces().getFirst().getDialect(), restored.getTableSpaces().getFirst());
	}

	@Test
	void explicitServiceResolutionWorksWithoutConnectionAndLegacyIdentityStaysSqlServer() {
		var resolver = DialectResolver.getInstance();
		assertInstanceOf(AzureSqlDatabase.class, resolver.getDialect("Azure SQL Database", 12, 0, 7000));
		assertInstanceOf(SqlServer2014.class, resolver.getDialect("Microsoft SQL Server", 12, 0, 7000));
		assertFalse(resolver.getDialect("Microsoft SQL Server", 12, 0, 7000) instanceof AzureSqlDatabase);
		var reported = new ProductVersionInfo().setName("Microsoft SQL Server").setMajorVersion(12).setMinorVersion(0);
		assertSame(reported, DialectHolder.defaultDialect2022.getRecordedProductVersionInfo(reported));
	}
}
