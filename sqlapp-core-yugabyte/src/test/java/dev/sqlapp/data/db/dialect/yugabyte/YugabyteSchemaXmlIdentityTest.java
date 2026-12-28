/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.yugabyte;

import static org.junit.jupiter.api.Assertions.*;

import java.io.StringReader;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.SchemaUtils;

/**
 * The JDBC driver reports PostgreSQL, so a Schema model read through this
 * dialect records YugabyteDB instead; otherwise Schema XML would resolve to the
 * upstream dialect and SQL generated without a connection would lose this
 * product's behavior.
 */
class YugabyteSchemaXmlIdentityTest {
	private static void assertResolvesBack(final Dialect dialect, final String jdbcName, final int major,
			final int minor) throws Exception {
		ProductVersionInfo recorded = dialect.getRecordedProductVersionInfo(
				new ProductVersionInfo().setName(jdbcName).setMajorVersion(major).setMinorVersion(minor));
		assertEquals(dialect.getProductName(), recorded.getName());
		Schema schema = new Schema("s");
		schema.setProductName(recorded.getName()).setProductMajorVersion(recorded.getMajorVersion())
				.setProductMinorVersion(recorded.getMinorVersion()).setProductRevision(recorded.getRevision());
		schema.setDialect(dialect);
		Dialect restored = ((Schema) SchemaUtils.readXml(new StringReader(schema.asXml()))).getDialect();
		// Options are restored from what the dialect stores; compare the dialect itself.
		assertEquals(dialect.getClass(), restored.getClass());
		assertEquals(dialect.getDialectOptions(), restored.getDialectOptions());
	}

	@Test
	void schemaXmlResolvesBackToThisDialect() throws Exception {
		var resolver = DialectResolver.getInstance();
		assertResolvesBack(resolver.getDialect("YugabyteDB", 11, 2, null), "PostgreSQL", 11, 2);
		assertResolvesBack(resolver.getDialect("YugabyteDB", 15, 2, null), "PostgreSQL", 15, 2);
	}
}
