/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.firebird.model;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.firebird.DialectHolder;
import dev.sqlapp.data.db.dialect.firebird.model.FirebirdMigrationModelExecutor.Marker;
import dev.sqlapp.data.schemas.migration.MigrationModel;
import dev.sqlapp.data.schemas.migration.MigrationModelUnitTestDefinition;
import dev.sqlapp.jdbc.transform.MigrationModelExecutorProvider;

class FirebirdMigrationModelExecutorTest {
	private final FirebirdMigrationModelExecutor executor = new FirebirdMigrationModelExecutor(
			DialectHolder.defaultDialect50);

	@Test
	void providerServesFirebird3AndLaterOnly() {
		var provider = ServiceLoader.load(MigrationModelExecutorProvider.class).stream()
				.map(ServiceLoader.Provider::get).filter(FirebirdMigrationModelExecutorProvider.class::isInstance)
				.findFirst().orElseThrow();
		assertTrue(provider.supports(DialectHolder.defaultDialect30));
		assertTrue(provider.supports(DialectHolder.defaultDialect50));
		assertFalse(provider.supports(DialectHolder.defaultDialect25));
		assertFalse(provider.supports(DialectHolder.defaultDialect));
		assertInstanceOf(FirebirdMigrationModelExecutor.class, provider.create(DialectHolder.defaultDialect40));
		assertFalse(executor.supportsTransactions());
	}

	@Test
	void markersRoundTripAndRejectOtherText() {
		String table = FirebirdMigrationModelExecutor.markerText("Order", false);
		var parsed = Marker.parse(table);
		assertNotNull(parsed);
		assertFalse(parsed.view());
		assertEquals(Marker.id("Order"), parsed.id());
		assertEquals(table, parsed.text());
		var view = Marker.parse(FirebirdMigrationModelExecutor.markerText("Summary", true));
		assertTrue(view.view());
		assertNull(view.owner());
		for (String other : Arrays.asList(null, "", "my table", FirebirdMigrationModelExecutor.TABLE_PREFIX,
				FirebirdMigrationModelExecutor.TABLE_PREFIX + " id=x",
				FirebirdMigrationModelExecutor.TABLE_PREFIX + " id=x owner=not-a-uuid",
				FirebirdMigrationModelExecutor.VIEW_PREFIX + " id=x owner=" + java.util.UUID.randomUUID(),
				FirebirdMigrationModelExecutor.VIEW_PREFIX + " id=x id=y"))
			assertNull(Marker.parse(other), String.valueOf(other));
	}

	@Test
	void lineageAcceptsRunnerFingerprints() {
		assertTrue(FirebirdMigrationModelExecutor.LINEAGE.matcher("sha256:" + "a".repeat(64)).matches());
		assertFalse(FirebirdMigrationModelExecutor.LINEAGE.matcher("has space").matches());
		assertFalse(FirebirdMigrationModelExecutor.LINEAGE.matcher("x".repeat(129)).matches());
	}

	@Test
	void relationsHaveNoSchemaAndIdentifiersFitTheVersion() {
		assertEquals("\"Order\"", executor.relation(
				new MigrationModel("Order", null, "SELECT 1", MigrationModel.Materialization.TABLE, Map.of())));
		assertThrows(IllegalArgumentException.class, () -> executor.relation(
				new MigrationModel("Order", "MART", "SELECT 1", MigrationModel.Materialization.TABLE, Map.of())));
		assertEquals("\"" + "a".repeat(63) + "\"", executor.identifier("a".repeat(63)));
		assertThrows(IllegalArgumentException.class, () -> executor.identifier("a".repeat(64)));
	}

	@Test
	void fixturesUseRdbDatabaseInsteadOfValues() {
		String rows = executor.fixtureRelation(MigrationModelUnitTestDefinition.Fixture.rows(List.of("id", "name"),
				List.of(List.of(1, "a"), List.of(2, "b'c"))));
		assertTrue(rows.contains("FROM RDB$DATABASE UNION ALL SELECT"), rows);
		assertTrue(rows.contains("'b''c'"), rows);
		assertFalse(rows.contains("VALUES"), rows);
		String empty = executor
				.fixtureRelation(MigrationModelUnitTestDefinition.Fixture.rows(List.of("id"), List.of()));
		assertTrue(empty.endsWith("FROM RDB$DATABASE WHERE 1=0)"), empty);
		assertEquals("CASE WHEN (x > 0) THEN 0 ELSE 1 END = 1", executor.predicateNotTrue("x > 0"));
	}

	@Test
	void parametersAreTypedBecauseFirebirdCannotDescribeThem() {
		assertEquals("VARCHAR(1)", executor.parameterType(null));
		assertEquals("VARCHAR(3)", executor.parameterType("abc"));
		assertEquals("INTEGER", executor.parameterType(1));
		assertEquals("BIGINT", executor.parameterType(1L));
		assertEquals("BOOLEAN", executor.parameterType(true));
		assertEquals("DECIMAL(38,2)", executor.parameterType(new java.math.BigDecimal("1.25")));
		assertEquals("VARCHAR(2) CHARACTER SET OCTETS", executor.parameterType(new byte[2]));
		assertThrows(IllegalArgumentException.class, () -> executor.parameterType("x".repeat(8192)));
		assertThrows(IllegalArgumentException.class, () -> executor.parameterType(new Object()));
	}
}
