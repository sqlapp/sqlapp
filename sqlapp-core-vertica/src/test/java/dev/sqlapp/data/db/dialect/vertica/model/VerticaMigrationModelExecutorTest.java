/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.vertica.model;

import static org.junit.jupiter.api.Assertions.*;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.ServiceLoader;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.vertica.DialectHolder;
import dev.sqlapp.data.db.dialect.vertica.model.VerticaMigrationModelExecutor.Marker;
import dev.sqlapp.data.db.dialect.vertica.model.VerticaModelCatalog.Key;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.migration.MigrationModelUnitTestDefinition;
import dev.sqlapp.jdbc.transform.MigrationModelExecutorProvider;

class VerticaMigrationModelExecutorTest {
	private final VerticaMigrationModelExecutor executor = new VerticaMigrationModelExecutor(
			DialectHolder.defaultDialect25_1);

	@Test
	void providerServesVertica25_1AndLaterOnly() {
		var provider = ServiceLoader.load(MigrationModelExecutorProvider.class).stream()
				.map(ServiceLoader.Provider::get).filter(VerticaMigrationModelExecutorProvider.class::isInstance)
				.findFirst().orElseThrow();
		assertTrue(provider.supports(DialectHolder.defaultDialect25_1));
		assertFalse(provider.supports(DialectHolder.defaultDialect12_0_4));
		assertFalse(provider.supports(DialectHolder.defaultDialect));
		assertInstanceOf(VerticaMigrationModelExecutor.class, provider.create(DialectHolder.defaultDialect25_1));
		assertFalse(executor.supportsTransactions());
	}

	@Test
	void markersRoundTripAndIdentifyTheRelationInLowerCase() {
		String owner = UUID.randomUUID().toString();
		var table = new Marker(false, Marker.id(Key.of("Mart", "Order")), owner);
		var parsed = Marker.parse(table.text());
		assertEquals(table, parsed);
		assertEquals(Marker.id(Key.of("mart", "order")), parsed.id(), "Vertica names are case-insensitive");
		assertNotEquals(Marker.id(Key.of("mart", "order")), Marker.id(Key.of("mar", "torder")));
		var view = Marker.parse(new Marker(true, "x", null).text());
		assertTrue(view.view());
		assertNull(view.owner());
		for (String other : Arrays.asList(null, "", "my table", VerticaMigrationModelExecutor.TABLE_PREFIX,
				VerticaMigrationModelExecutor.TABLE_PREFIX + " id=x",
				VerticaMigrationModelExecutor.TABLE_PREFIX + " id=x owner=not-a-uuid",
				VerticaMigrationModelExecutor.VIEW_PREFIX + " id=x owner=" + owner,
				VerticaMigrationModelExecutor.VIEW_PREFIX + " id=x id=y"))
			assertNull(Marker.parse(other), String.valueOf(other));
	}

	@Test
	void lineageAndLockTimeoutBounds() {
		assertTrue(VerticaMigrationModelExecutor.LINEAGE.matcher("sha256:" + "a".repeat(64)).matches());
		assertFalse(VerticaMigrationModelExecutor.LINEAGE.matcher("has space").matches());
		assertNull(VerticaMigrationModelExecutor.lockTimeoutSeconds(null));
		assertEquals(3, VerticaMigrationModelExecutor.lockTimeoutSeconds(Duration.ofSeconds(3)));
		assertThrows(IllegalArgumentException.class,
				() -> VerticaMigrationModelExecutor.lockTimeoutSeconds(Duration.ofMillis(1500)));
		assertThrows(IllegalArgumentException.class,
				() -> VerticaMigrationModelExecutor.lockTimeoutSeconds(Duration.ofMillis(500)));
	}

	@Test
	void identifiersFit128Bytes() {
		assertEquals("\"" + "a".repeat(128) + "\"", executor.identifier("a".repeat(128)));
		assertThrows(IllegalArgumentException.class, () -> executor.identifier("a".repeat(129)));
		assertThrows(IllegalArgumentException.class, () -> executor.identifier("é".repeat(65)));
	}

	@Test
	void fixturesNeedNoValuesOrFrom() {
		String rows = executor.fixtureRelation(MigrationModelUnitTestDefinition.Fixture.rows(List.of("id", "name"),
				List.of(List.of(1, "a"), List.of(2, "b'c"))));
		assertTrue(rows.contains(" UNION ALL SELECT "), rows);
		assertTrue(rows.contains("'b''c'"), rows);
		assertFalse(rows.contains("VALUES"), rows);
		String empty = executor
				.fixtureRelation(MigrationModelUnitTestDefinition.Fixture.rows(List.of("id"), List.of()));
		assertTrue(empty.endsWith("WHERE 1=0)"), empty);
	}

	@Test
	void declaredIntegersAndFloatsUseTheVerticaTypes() {
		for (var type : List.of(DataType.TINYINT, DataType.SMALLINT, DataType.INT))
			assertEquals(DataType.BIGINT,
					VerticaMigrationModelExecutor.declared(new Column("c").setDataType(type)).getDataType());
		assertEquals(DataType.DOUBLE,
				VerticaMigrationModelExecutor.declared(new Column("c").setDataType(DataType.REAL)).getDataType());
		assertEquals(DataType.VARCHAR,
				VerticaMigrationModelExecutor.declared(new Column("c").setDataType(DataType.VARCHAR)).getDataType());
	}

	@Test
	void parametersAreTypedSoTheyCanBeDescribed() {
		assertEquals("VARCHAR(1)", VerticaMigrationModelExecutor.parameterType(null));
		assertEquals("VARCHAR(1)", VerticaMigrationModelExecutor.parameterType(""));
		assertEquals("VARCHAR(6)", VerticaMigrationModelExecutor.parameterType("ééé"), "lengths are bytes");
		assertEquals("LONG VARCHAR(65001)", VerticaMigrationModelExecutor.parameterType("a".repeat(65001)));
		assertEquals("VARBINARY(2)", VerticaMigrationModelExecutor.parameterType(new byte[2]));
		assertEquals("BOOLEAN", VerticaMigrationModelExecutor.parameterType(true));
		assertEquals("INTEGER", VerticaMigrationModelExecutor.parameterType(1));
		assertEquals("INTEGER", VerticaMigrationModelExecutor.parameterType(1L));
		assertEquals("FLOAT", VerticaMigrationModelExecutor.parameterType(1.5d));
		assertEquals("NUMERIC(5,3)", VerticaMigrationModelExecutor.parameterType(new BigDecimal("12.345")));
		assertEquals("NUMERIC(4,3)", VerticaMigrationModelExecutor.parameterType(new BigDecimal("0.001")));
		assertEquals("NUMERIC(3,0)", VerticaMigrationModelExecutor.parameterType(new java.math.BigInteger("-123")));
		assertEquals("TIMESTAMP", VerticaMigrationModelExecutor.parameterType(java.time.LocalDateTime.now()));
		assertEquals("TIMESTAMPTZ", VerticaMigrationModelExecutor.parameterType(java.time.OffsetDateTime.now()));
		assertEquals("DATE", VerticaMigrationModelExecutor.parameterType(java.time.LocalDate.now()));
		assertEquals("TIME", VerticaMigrationModelExecutor.parameterType(java.time.LocalTime.now()));
		assertThrows(IllegalArgumentException.class,
				() -> VerticaMigrationModelExecutor.parameterType(UUID.randomUUID()));
		assertThrows(IllegalArgumentException.class,
				() -> VerticaMigrationModelExecutor.parameterType(new BigDecimal("1E-1025")));
		assertThrows(IllegalArgumentException.class, () -> VerticaMigrationModelExecutor.parameterType(new Object()));
	}

	@Test
	void typesRenderForCastsAndTables() {
		assertEquals("VARCHAR(10)", executor.type(new Column("c").setDataType(DataType.VARCHAR).setLength(10)));
		assertEquals("NUMERIC(10,2)",
				executor.type(new Column("c").setDataType(DataType.NUMERIC).setLength(10).setScale(2)));
		assertEquals("BIGINT", executor.type(new Column("c").setDataType(DataType.BIGINT)));
		assertEquals("DOUBLE PRECISION", executor.type(new Column("c").setDataType(DataType.DOUBLE)),
				"Vertica has no type named DOUBLE");
	}
}
