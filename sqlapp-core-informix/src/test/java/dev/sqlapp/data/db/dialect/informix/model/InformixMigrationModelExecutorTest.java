/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.informix.model;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Duration;
import java.util.List;
import java.util.ServiceLoader;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.informix.DialectHolder;
import dev.sqlapp.data.schemas.migration.MigrationModelUnitTestDefinition;
import dev.sqlapp.jdbc.transform.MigrationModelExecutorProvider;

class InformixMigrationModelExecutorTest {
	private final InformixMigrationModelExecutor executor = new InformixMigrationModelExecutor(
			DialectHolder.defaultDialect);

	@Test
	void providerServesTheInformixDialect() {
		var provider = ServiceLoader.load(MigrationModelExecutorProvider.class).stream()
				.map(ServiceLoader.Provider::get).filter(InformixMigrationModelExecutorProvider.class::isInstance)
				.findFirst().orElseThrow();
		assertTrue(provider.supports(DialectHolder.defaultDialect));
		assertInstanceOf(InformixMigrationModelExecutor.class, provider.create(DialectHolder.defaultDialect));
		assertTrue(executor.supportsTransactions());
	}

	@Test
	void lineageAndLockTimeoutsAreBounded() {
		assertTrue(InformixMigrationModelExecutor.LINEAGE.matcher("sha256:" + "a".repeat(64)).matches());
		assertFalse(InformixMigrationModelExecutor.LINEAGE.matcher("has space").matches());
		assertEquals(3, InformixMigrationModelExecutor.lockTimeoutSeconds(null));
		assertEquals(10, InformixMigrationModelExecutor.lockTimeoutSeconds(Duration.ofSeconds(10)));
		assertThrows(IllegalArgumentException.class,
				() -> InformixMigrationModelExecutor.lockTimeoutSeconds(Duration.ofMillis(1500)));
		assertThrows(IllegalArgumentException.class,
				() -> InformixMigrationModelExecutor.lockTimeoutSeconds(Duration.ZERO));
	}

	@Test
	void lockConflictsAreRecognizedThroughCauses() {
		var lock = new java.sql.SQLException("locked", "IX000", -244);
		assertTrue(InformixMigrationModelExecutor.lockConflict(lock));
		assertTrue(InformixMigrationModelExecutor.lockConflict(new java.sql.SQLException("wrapped", lock)));
		assertFalse(InformixMigrationModelExecutor.lockConflict(new java.sql.SQLException("dup", "23000", -268)));
	}

	@Test
	void identifiersAreQuotedAndBounded() {
		assertEquals("\"" + "a".repeat(128) + "\"", executor.identifier("a".repeat(128)));
		assertThrows(IllegalArgumentException.class, () -> executor.identifier("a".repeat(129)));
	}

	@Test
	void fixturesUseSystablesInsteadOfValues() {
		String rows = executor.fixtureRelation(MigrationModelUnitTestDefinition.Fixture
				.rows(List.of("id", "flag", "name"), List.of(List.of(1, true, "a"), List.of(2, false, "b'c"))));
		assertTrue(rows.contains("FROM SYSTABLES WHERE TABID = 1 UNION ALL SELECT"), rows);
		assertTrue(rows.contains("'t'::BOOLEAN") && rows.contains("'f'::BOOLEAN"), rows);
		assertTrue(rows.contains("'b''c'"), rows);
		assertFalse(rows.contains("VALUES"), rows);
		String empty = executor
				.fixtureRelation(MigrationModelUnitTestDefinition.Fixture.rows(List.of("id"), List.of()));
		assertTrue(empty.endsWith("WHERE TABID = 1 AND 1=0)"), empty);
		assertEquals("CASE WHEN (x > 0) THEN 0 ELSE 1 END = 1", executor.predicateNotTrue("x > 0"));
	}

	@Test
	void parametersAreTypedBecauseInformixCannotDescribeThem() {
		assertEquals("VARCHAR(1)", InformixMigrationModelExecutor.parameterType(null));
		assertEquals("VARCHAR(3)", InformixMigrationModelExecutor.parameterType("abc"));
		assertEquals("LVARCHAR(256)", InformixMigrationModelExecutor.parameterType("x".repeat(256)));
		assertEquals("INTEGER", InformixMigrationModelExecutor.parameterType(1));
		assertEquals("BIGINT", InformixMigrationModelExecutor.parameterType(1L));
		assertEquals("FLOAT", InformixMigrationModelExecutor.parameterType(1.5d));
		assertEquals("DECIMAL(32,2)", InformixMigrationModelExecutor.parameterType(new java.math.BigDecimal("1.25")));
		assertEquals("DATETIME YEAR TO FRACTION(5)",
				InformixMigrationModelExecutor.parameterType(java.time.LocalDateTime.now()));
		assertThrows(IllegalArgumentException.class,
				() -> InformixMigrationModelExecutor.parameterType("x".repeat(32740)));
		assertThrows(IllegalArgumentException.class, () -> InformixMigrationModelExecutor.parameterType(new byte[1]));
	}
}
