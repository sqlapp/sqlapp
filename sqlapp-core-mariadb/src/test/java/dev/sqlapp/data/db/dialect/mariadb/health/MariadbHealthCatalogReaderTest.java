/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mariadb.health;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.DialectResolver;

class MariadbHealthCatalogReaderTest {

	@Test
	void supportedFrom105() {
		for (final int[] version : new int[][] { { 10, 5 }, { 10, 11 }, { 11, 4 }, { 11, 8 }, { 12, 1 } }) {
			assertInstanceOf(MariadbHealthCatalogReader.class, DialectResolver.getInstance()
					.getDialect("MariaDB", version[0], version[1], null).createHealthCatalogReader());
		}
		assertNull(DialectResolver.getInstance().getDialect("MariaDB", 10, 4, null).createHealthCatalogReader());
		assertFalse(new MariadbHealthCatalogReader().supportedRules().contains("HLT009"));
	}

	@Test
	void sequencesOfADefault() {
		assertEquals(Set.of(List.of("app", "s")), MariadbHealthCatalogReader.sequences("nextval(`app`.`s`)", "x"));
		assertEquals(Set.of(List.of("a`b", "s-1")),
				MariadbHealthCatalogReader.sequences("(nextval(`a``b`.`s-1`) + 1)", "x"));
		assertEquals(Set.of(List.of("x", "s")), MariadbHealthCatalogReader.sequences("nextval(\"s\")", "x"));
		assertEquals(Set.of(List.of("app", "s"), List.of("app", "t")),
				MariadbHealthCatalogReader.sequences("nextval(`app`.`s`) + nextval(`app`.`t`)", "x"));
		assertTrue(MariadbHealthCatalogReader.sequences("lastval(`app`.`s`)", "x").isEmpty());
	}

	@Test
	void columnRanges() {
		assertEquals(BigDecimal.valueOf(65535),
				MariadbHealthCatalogReader.range("a", "t", "c", "smallint", "smallint(5) unsigned", 5, 0).max());
		assertEquals(BigDecimal.valueOf(999),
				MariadbHealthCatalogReader.range("a", "t", "c", "decimal", "decimal(5,2)", 5, 2).max());
		assertNull(MariadbHealthCatalogReader.range("a", "t", "c", "varchar", "varchar(9)", 0, 0).max());
	}

	@Test
	void oneStatementForManySequences() {
		final String sql = MariadbHealthCatalogReader.sequenceSql(List.of(List.of("a", "s"), List.of("b`", "t")));
		assertTrue(sql.endsWith(" FROM `b```.`t`"), sql);
		assertEquals(2, sql.split(" UNION ALL ").length);
	}
}
