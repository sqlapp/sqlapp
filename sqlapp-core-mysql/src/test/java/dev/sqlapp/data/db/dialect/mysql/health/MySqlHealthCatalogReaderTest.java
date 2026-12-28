/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mysql.health;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.util.List;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.health.ColumnRange;

class MySqlHealthCatalogReaderTest {

	@Test
	void supportedFrom57() {
		for (final int[] version : new int[][] { { 5, 7 }, { 8, 0 }, { 8, 4 }, { 9, 0 } }) {
			assertInstanceOf(MySqlHealthCatalogReader.class, DialectResolver.getInstance()
					.getDialect("MySQL", version[0], version[1], null).createHealthCatalogReader());
		}
		assertNull(DialectResolver.getInstance().getDialect("MySQL", 5, 6, null).createHealthCatalogReader());
	}

	private static ColumnRange column(final String dataType, final String columnType) {
		return MySqlHealthCatalogReader.column("app", "t", "id", dataType, columnType);
	}

	@Test
	void columnRanges() {
		assertEquals(BigDecimal.valueOf(127), column("tinyint", "tinyint(4)").max());
		assertEquals(BigDecimal.valueOf(255), column("tinyint", "tinyint(3) unsigned").max());
		assertEquals(BigDecimal.valueOf(16777215), column("mediumint", "mediumint unsigned").max());
		assertEquals(BigDecimal.valueOf(2147483647), column("int", "int").max());
		assertEquals(new BigDecimal("18446744073709551615"),
				column("bigint", "bigint(20) unsigned zerofill").max());
		assertEquals("int unsigned", column("int", "int(10) unsigned").typeName());
		assertEquals(BigDecimal.valueOf(16777215), column("float", "float unsigned").max());
	}

	private static MySqlVisibleSchemas grants(final boolean partialRevokes, final String... grants) {
		return new MySqlVisibleSchemas(List.of(grants), partialRevokes);
	}

	@Test
	void selectOnEverything() {
		assertTrue(grants(false, "GRANT SELECT, PROCESS ON *.* TO `u`@`%`")
				.isEverySchema(MySqlHealthCatalogReader.SYSTEM_SCHEMAS));
		assertTrue(grants(false, "GRANT ALL PRIVILEGES ON *.* TO 'u'@'%' WITH GRANT OPTION")
				.isEverySchema(MySqlHealthCatalogReader.SYSTEM_SCHEMAS));
		assertFalse(grants(false, "GRANT USAGE ON *.* TO `u`@`%`", "GRANT `r`@`%` TO `u`@`%`",
				"GRANT PROXY ON ``@`` TO `u`@`%`").isEverySchema(MySqlHealthCatalogReader.SYSTEM_SCHEMAS));
	}

	@Test
	void partialRevokes() {
		final MySqlVisibleSchemas system = grants(true, "GRANT SELECT ON *.* TO `u`@`%`",
				"REVOKE SELECT ON `mysql`.* FROM `u`@`%`");
		assertTrue(system.isEverySchema(MySqlHealthCatalogReader.SYSTEM_SCHEMAS));
		final MySqlVisibleSchemas user = grants(true, "GRANT SELECT ON *.* TO `u`@`%`",
				"REVOKE SELECT ON `secret`.* FROM `u`@`%`", "REVOKE INSERT ON `app`.* FROM `u`@`%`");
		assertFalse(user.isEverySchema(MySqlHealthCatalogReader.SYSTEM_SCHEMAS));
		assertTrue(user.includes("app"));
		assertFalse(user.includes("secret"));
	}

	@Test
	void selectOnDatabases() {
		final MySqlVisibleSchemas visible = grants(false, "GRANT SELECT, INSERT ON `app`.* TO `u`@`%`",
				"GRANT ALL PRIVILEGES ON `a\\_1`.* TO `u`@`%`", "GRANT SELECT ON `team_%`.* TO `u`@`%`",
				"GRANT INSERT ON `write`.* TO `u`@`%`", "GRANT SELECT (`a`) ON `app2`.`t` TO `u`@`%`",
				"GRANT SELECT ON `app3`.`t` TO `u`@`%`", "GRANT SELECT ON `odd``x`.* TO `u`@`%`",
				"GRANT SELECT ON \"ansi\".* TO \"u\"@\"%\"");
		assertFalse(visible.isEverySchema(MySqlHealthCatalogReader.SYSTEM_SCHEMAS));
		for (final String schema : List.of("app", "a_1", "team_x", "teams1", "odd`x", "ansi")) {
			assertTrue(visible.includes(schema), schema);
		}
		for (final String schema : List.of("ab1", "write", "app2", "app3", "APP", "team")) {
			assertFalse(visible.includes(schema), schema);
		}
		final MySqlVisibleSchemas literal = grants(true, "GRANT SELECT ON `team_a`.* TO `u`@`%`");
		assertTrue(literal.includes("team_a"));
		assertFalse(literal.includes("teamxa"));
	}
}
