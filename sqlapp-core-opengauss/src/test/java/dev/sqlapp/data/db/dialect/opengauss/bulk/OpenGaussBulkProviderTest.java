/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.opengauss.bulk;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.opengauss.OpenGauss;
import dev.sqlapp.data.db.dialect.postgres.bulk.PostgresBulkInsertExecutor;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.jdbc.bulk.BulkInsertResolver;
import dev.sqlapp.jdbc.bulk.BulkUpsertResolver;
import dev.sqlapp.jdbc.bulk.GeneratedKeyCounterProvider;
import dev.sqlapp.jdbc.snapshot.SetBasedMigrationSnapshotProvider;

class OpenGaussBulkProviderTest {
	private final OpenGauss dialect = dev.sqlapp.data.db.dialect.opengauss.resolver.OpenGaussDialectResolver.dialect(7, 0, 0,
			dev.sqlapp.data.db.dialect.opengauss.OpenGaussSqlCompatibility.PG);

	@Test
	void resolvesCopyAndMergeProviders() {
		assertInstanceOf(PostgresBulkInsertExecutor.class, BulkInsertResolver.resolve(dialect));
		assertInstanceOf(OpenGaussBulkUpsertExecutor.class, BulkUpsertResolver.resolve(dialect));
	}

	@Test
	void resolvesTheCounterAndSnapshotProvidersForBothCompatibilityModes() {
		for (var mode : List.of(dev.sqlapp.data.db.dialect.opengauss.OpenGaussSqlCompatibility.PG,
				dev.sqlapp.data.db.dialect.opengauss.OpenGaussSqlCompatibility.A)) {
			var target = dev.sqlapp.data.db.dialect.opengauss.resolver.OpenGaussDialectResolver.dialect(5, 0, 0, mode);
			var counter = GeneratedKeyCounterProvider.find(target).orElseThrow();
			assertInstanceOf(OpenGaussGeneratedKeyCounterProvider.class, counter);
			assertTrue(counter.supportsSequences(target));
			var snapshots = java.util.ServiceLoader.load(SetBasedMigrationSnapshotProvider.class).stream()
					.map(java.util.ServiceLoader.Provider::get).filter(p -> p.supports(target)).toList();
			assertEquals(1, snapshots.size(), snapshots.toString());
			assertInstanceOf(OpenGaussSetBasedMigrationSnapshotExecutor.class, snapshots.get(0).create(target));
		}
	}

	/**
	 * dolphin rejects {@code CREATE TABLE ... AS SELECT} for a backquoted name with
	 * an upper-case letter, so the SCD2 stage of a {@code B} database needs none.
	 */
	@Test
	void namesTheSnapshotStageInLowerCaseInABDatabase() {
		var bDialect = dev.sqlapp.data.db.dialect.opengauss.resolver.OpenGaussDialectResolver.dialect(7, 0, 0,
				dev.sqlapp.data.db.dialect.opengauss.OpenGaussSqlCompatibility.B);
		final String name = new OpenGaussSetBasedMigrationSnapshotExecutor(bDialect).stageName();
		assertTrue(name.matches("sqlapp_scd2_[0-9a-f]{32}"), name);
		assertEquals(name, bDialect.quote(name));
		assertTrue(new OpenGaussSetBasedMigrationSnapshotExecutor(dialect).stageName().startsWith("SQLAPP_SCD2_"));
	}

	@Test
	void mergesOnTheRequestedKeyOnly() {
		var executor = new OpenGaussBulkUpsertExecutor(dialect);
		var code = new Column("code");
		var label = new Column("label");
		assertEquals("MERGE INTO s.t AS target USING stage AS source ON (target.code = source.code)"
				+ " WHEN MATCHED THEN UPDATE SET label = source.label"
				+ " WHEN NOT MATCHED THEN INSERT (code, label) VALUES (source.code, source.label)",
				executor.mergeSql("s.t", "stage", List.of(code), List.of(code, label), List.of(label), true));
		assertEquals("MERGE INTO s.t AS target USING stage AS source ON (target.code = source.code)"
				+ " WHEN NOT MATCHED THEN INSERT (code, label) VALUES (source.code, source.label)",
				executor.mergeSql("s.t", "stage", List.of(code), List.of(code, label), List.of(), true));
		assertFalse(executor.mergeSql("s.t", "stage", List.of(code), List.of(code, label), List.of(label), false)
				.contains("NOT MATCHED"));
	}
}
