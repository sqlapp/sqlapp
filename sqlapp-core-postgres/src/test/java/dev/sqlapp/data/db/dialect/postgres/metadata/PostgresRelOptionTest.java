/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.postgres.metadata;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

class PostgresRelOptionTest {
	@Test
	void parsesTheArrayLiteralTheDriverReturns() {
		Map<String, String> options = PostgresUtils.parseRelOption("{fillfactor=70,autovacuum_enabled=false}");
		assertEquals(Map.of("fillfactor", "70", "autovacuum_enabled", "false"), options);
		assertEquals(List.of("fillfactor", "autovacuum_enabled"), List.copyOf(options.keySet()));
	}

	@Test
	void unquotesElementsAndKeepsEverythingAfterTheFirstEquals() {
		assertEquals(Map.of("a", "x, \"y\"=z", "b", "1"),
				PostgresUtils.parseRelOption("{\"a=x, \\\"y\\\"=z\",b=1}"));
	}

	@Test
	void treatsMissingAndEmptyValuesAsNoOptions() {
		assertTrue(PostgresUtils.parseRelOption(null).isEmpty());
		assertTrue(PostgresUtils.parseRelOption("").isEmpty());
		assertTrue(PostgresUtils.parseRelOption("{}").isEmpty());
	}

	@Test
	void rejectsValuesThatAreNotNameValueArrays() {
		assertThrows(IllegalArgumentException.class, () -> PostgresUtils.parseRelOption("fillfactor=70"));
		assertThrows(IllegalArgumentException.class, () -> PostgresUtils.parseRelOption("{fillfactor}"));
		assertThrows(IllegalArgumentException.class, () -> PostgresUtils.parseRelOption("{\"a=1}"));
	}
}
