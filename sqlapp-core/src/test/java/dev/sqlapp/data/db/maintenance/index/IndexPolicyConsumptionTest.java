package dev.sqlapp.data.db.maintenance.index;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.maintenance.index.IndexMeasurement.IndexKind;

/** Compiles representative API consumers against the complete record and enum. */
class IndexPolicyConsumptionTest {

	@Test
	void recordPatternsConsumeBothDefaultAndExplicitStrategies() {
		assertEquals("default:0:FRAGMENTATION", describe(new IndexPolicy("default")));
		assertEquals("selected:1:REBUILD",
				describe(new IndexPolicy("selected", List.of("app.orders"), IndexPolicy.Strategy.REBUILD)));
		IndexPolicy originalConstructor = new IndexPolicy("legacy", List.of("app.orders"), List.of(),
				1000, 10, 30, null, null, null);
		assertEquals("legacy:1:FRAGMENTATION", describe(originalConstructor));
	}

	private static String describe(IndexPolicy policy) {
		return switch (policy) {
		case IndexPolicy(var id, var tables, var excludeTables, var minPageCount,
				var reorganizeFrom, var rebuildFrom, var scanMode, var rebuild,
				var statementTimeout, var strategy) -> id + ":" + tables.size() + ":" + strategy;
		};
	}

	@Test
	void exhaustiveKindConsumersRecognizeWholeTableRebuilds() {
		assertEquals("table", scope(IndexKind.TABLE));
		assertTrue(IndexPlanner.maintainable(IndexKind.TABLE));
		assertEquals("index", scope(IndexKind.NONCLUSTERED));
		assertTrue(IndexPlanner.maintainable(IndexKind.NONCLUSTERED));
		assertEquals("excluded", scope(IndexKind.HEAP));
		assertFalse(IndexPlanner.maintainable(IndexKind.HEAP));
		assertEquals("excluded", scope(IndexKind.OTHER));
	}

	private static String scope(IndexKind kind) {
		return switch (kind) {
		case TABLE -> "table";
		case CLUSTERED, NONCLUSTERED -> "index";
		case HEAP, COLUMNSTORE, XML, SPATIAL, HASH, OTHER -> "excluded";
		};
	}
}
