/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.tidb;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.mysql.MySqlTinyInt1Mapping;
import dev.sqlapp.data.db.dialect.tidb.bulk.TiDbAtomicTableReplacementProvider;
import dev.sqlapp.data.db.dialect.tidb.resolver.TiDbDialectResolver;
import dev.sqlapp.data.db.maintenance.partition.PartitionDdlFactory.DetachMode;
import dev.sqlapp.data.db.maintenance.partition.PartitionOperation;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.bulk.migration.AtomicTableReplacementProvider;

class TiDbWriteQuiescenceTest {
	@Test
	void defaultsRejectOperationsThatNeedExternalWriteQuiescence() {
		var dialect = new TiDb75();
		assertFalse(dialect.isAssumeWritesStopped());
		assertFalse(dialect.createPartitionDdlFactory().supportedOperations().contains(PartitionOperation.DETACH));
		assertThrows(IllegalArgumentException.class, () -> dialect.createPartitionDdlFactory().detachPartition(
				new Table("events").setSchemaName("app"), new Table("old"), DetachMode.NORMAL));
		var provider = AtomicTableReplacementProvider.resolve(dialect);
		var failure = assertThrows(IllegalArgumentException.class, () -> provider.lockSql(dialect, List.of()));
		assertTrue(failure.getMessage().contains("tidb.assumeWritesStopped=true"));
	}

	@Test
	void optionsAreStrictPreserveVersionAndSurviveOtherOptionChanges() {
		for (var release : List.of(List.of(7, 5, 6), List.of(8, 5, 4), List.of(8, 5, 6))) {
			var original = DialectResolver.getInstance().getDialect("TiDB", release.get(0), release.get(1), release.get(2));
			var resolver = new TiDbDialectResolver();
			var enabled = (TiDb75) resolver.applyDialectOptions(original, Map.of("tidb.assumeWritesStopped", "true"));
			assertEquals(original.getClass(), enabled.getClass());
			assertTrue(enabled.isAssumeWritesStopped());
			var numeric = (TiDb75) resolver.applyDialectOptions(enabled, Map.of("mysql.tinyInt1Mapping", "numeric"));
			assertEquals(MySqlTinyInt1Mapping.NUMERIC, numeric.getTinyInt1Mapping());
			assertTrue(numeric.isAssumeWritesStopped());
			assertFalse(((TiDb75) resolver.applyDialectOptions(numeric, Map.of("tidb.assumeWritesStopped", "false"))).isAssumeWritesStopped());
			for (String invalid : List.of("", "yes", "1"))
				assertThrows(IllegalArgumentException.class, () -> resolver.applyDialectOptions(original, Map.of("tidb.assumeWritesStopped", invalid)));
		}
	}

	@Test
	void plansRecordTheAssumptionWithoutPretendingToTakeExclusionLocks() {
		var dialect = new TiDb75(MySqlTinyInt1Mapping.BOOLEAN, "test-cluster", false, true);
		var parent = new Table("events").setSchemaName("app");
		var factory = dialect.createPartitionDdlFactory();
		assertTrue(factory.supportedOperations().containsAll(List.of(PartitionOperation.DETACH, PartitionOperation.ARCHIVE_TABLE, PartitionOperation.DROP_TABLE)));
		assertTrue(factory.finishesPendingDetaches());
		var sql = factory.detachPartition(parent, new Table("old"), DetachMode.NORMAL).stream().map(s -> s.getSqlText()).toList();
		assertEquals(TiDbWriteQuiescence.ASSERTION_SQL, sql.getFirst());
		assertTrue(sql.stream().anyMatch(s -> s.contains("EXCHANGE PARTITION `old`")));
		assertTrue(sql.stream().noneMatch(s -> s.startsWith("LOCK TABLES")));
		assertNotEquals(sql.getFirst(), factory.detachPartition(parent, new Table("old"), DetachMode.FINALIZE).getFirst().getSqlText());
		assertEquals(List.of(TiDbWriteQuiescence.ASSERTION_SQL), AtomicTableReplacementProvider.resolve(dialect).lockSql(dialect, List.of(parent)));
		assertFalse(new TiDbAtomicTableReplacementProvider().supports(new TiDb75() {
			@Override public String getProductName() { return "Different product"; }
		}));
	}
}
