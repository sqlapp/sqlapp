/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test;

import static org.junit.jupiter.api.Assertions.*;
import java.util.List;
import org.junit.jupiter.api.Test;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.alloydb.AlloyDB15;
import dev.sqlapp.data.db.dialect.alloydb.AlloyDB17;
import dev.sqlapp.data.db.dialect.aurora.postgres.AuroraPostgres14;
import dev.sqlapp.data.db.dialect.aurora.postgres.AuroraPostgres17;
import dev.sqlapp.data.db.dialect.edb.oracle.EdbOracle14;
import dev.sqlapp.data.db.dialect.edb.oracle.EdbOracle18;
import dev.sqlapp.data.db.dialect.opengauss.OpenGauss;
import dev.sqlapp.data.db.dialect.yugabyte.Yugabyte11;
import dev.sqlapp.data.db.dialect.yugabyte.Yugabyte15;

/** Inherited namespace protection is intentional; this does not verify server replay. */
class DerivedProductSchemaScopeTest {
	@Test void postgresMetadataReadersRetainSystemNamespaceProtection() {
		for (Dialect dialect : List.of(new AuroraPostgres14(), new AuroraPostgres17(), new AlloyDB15(),
				new AlloyDB17(), new EdbOracle14(), new EdbOracle18(), new Yugabyte11(), new Yugabyte15(),
				new OpenGauss(7, 0, 0))) {
			var reader = dialect.getCatalogReader().getSchemaReader();
			assertTrue(reader.isSystemSchema("pg_temp_3"), dialect.getProductName());
			assertTrue(reader.isSystemSchema("information_schema"), dialect.getProductName());
			assertFalse(reader.isSystemSchema("application"), dialect.getProductName());
		}
	}
}
