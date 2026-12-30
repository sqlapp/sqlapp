/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.tidb.health;

import static org.junit.jupiter.api.Assertions.*;

import java.math.BigDecimal;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.health.ColumnRange;
import dev.sqlapp.data.db.health.HealthCheckRules;

class TiDbHealthCatalogReaderTest {

	@Test
	void enabledFromTiDb75() {
		for (final int[] version : new int[][] { { 7, 5, 0 }, { 7, 6, 0 }, { 8, 5, 4 }, { 8, 5, 6 } }) {
			assertInstanceOf(TiDbHealthCatalogReader.class,
					DialectResolver.getInstance().getDialect("TiDB", version[0], version[1], version[2])
							.createHealthCatalogReader());
		}
	}

	@Test
	void supportsSequenceUsageRulesOnly() {
		final var reader = new TiDbHealthCatalogReader();
		assertEquals(Set.of(HealthCheckRules.SEQUENCE_USAGE_WARNING.id(), HealthCheckRules.SEQUENCE_USAGE_ERROR.id()),
				reader.supportedRules());
	}

	@Test
	void computesIntegerAndUnsignedColumnRanges() {
		final ColumnRange tiny = TiDbHealthCatalogReader.column("s", "t", "id", "tinyint", "tinyint");
		assertEquals(BigDecimal.valueOf(-128), tiny.min());
		assertEquals(BigDecimal.valueOf(127), tiny.max());

		final ColumnRange utiny = TiDbHealthCatalogReader.column("s", "t", "id", "tinyint", "tinyint unsigned");
		assertEquals(BigDecimal.ZERO, utiny.min());
		assertEquals(BigDecimal.valueOf(255), utiny.max());

		final ColumnRange ubig = TiDbHealthCatalogReader.column("s", "t", "id", "bigint", "bigint unsigned");
		assertEquals(BigDecimal.ZERO, ubig.min());
		assertEquals(new BigDecimal("18446744073709551615"), ubig.max());

		assertThrows(IllegalArgumentException.class,
				() -> TiDbHealthCatalogReader.column("s", "t", "id", "varchar", "varchar(10)"));
	}

	@Test
	void parsesGlobalAndSchemaGrants() {
		assertTrue(TiDbHealthCatalogReader.hasGlobalSelect(
				List.of("GRANT ALL PRIVILEGES ON *.* TO 'root'@'%' WITH GRANT OPTION"),
				false, TiDbHealthCatalogReader.SYSTEM_SCHEMAS));
		assertTrue(TiDbHealthCatalogReader.hasGlobalSelect(
				List.of("GRANT SELECT ON *.* TO 'r'@'%'", "REVOKE SELECT ON `METRICS_SCHEMA`.* FROM 'r'@'%'"),
				true, TiDbHealthCatalogReader.SYSTEM_SCHEMAS));
		assertFalse(TiDbHealthCatalogReader.hasGlobalSelect(
				List.of("GRANT SELECT ON *.* TO 'r'@'%'", "REVOKE SELECT ON `app`.* FROM 'r'@'%'"),
				true, TiDbHealthCatalogReader.SYSTEM_SCHEMAS));
		assertFalse(TiDbHealthCatalogReader.hasGlobalSelect(
				List.of("GRANT SELECT ON `app`.* TO 'r'@'%'"),
				false, TiDbHealthCatalogReader.SYSTEM_SCHEMAS));

		final var visible = new TiDbHealthCatalogReader.VisibleSchemas(
				List.of("GRANT SELECT ON `shop\\_1`.* TO 'u'@'%'", "GRANT SELECT ON `sales%`.* TO 'u'@'%'"), false);
		assertTrue(visible.includes("shop_1"));
		assertFalse(visible.includes("shopX1"));
		assertTrue(visible.includes("sales_2026"));
		assertFalse(visible.includes("other"));
	}
}
