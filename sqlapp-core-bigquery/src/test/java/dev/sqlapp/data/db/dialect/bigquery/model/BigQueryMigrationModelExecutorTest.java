/*
 * Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-bigquery.
 */
package dev.sqlapp.data.db.dialect.bigquery.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.ServiceLoader;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.bigquery.DialectHolder;
import dev.sqlapp.data.schemas.migration.MigrationModelUnitTestDefinition;
import dev.sqlapp.jdbc.transform.MigrationModelExecutorProvider;

class BigQueryMigrationModelExecutorTest {

	@Test
	void serviceLoaderRegistersBigQueryExecutor() {
		final var provider = ServiceLoader.load(MigrationModelExecutorProvider.class).stream()
				.map(ServiceLoader.Provider::get)
				.filter(p -> p.supports(DialectHolder.defaultDialect))
				.findFirst()
				.orElseThrow();
		final var executor = provider.create(DialectHolder.defaultDialect);
		assertInstanceOf(BigQueryMigrationModelExecutor.class, executor);
		assertFalse(executor.supportsTransactions());
	}

	@Test
	void formatsUnionFixturesAndIncrementalMergeSql() {
		final var executor = new BigQueryMigrationModelExecutor(DialectHolder.defaultDialect);
		final var fixture = new MigrationModelUnitTestDefinition.Fixture(
				List.of("id", "name"),
				List.of(List.of(1, "Alice"), List.of(2, "O'Brien")),
				null);
		final String rel = executor.fixtureRelation(fixture);
		assertTrue(rel.contains("UNION ALL"), rel);
		assertTrue(rel.contains("1 AS `id`"), rel);
		assertTrue(rel.contains("'O\\'Brien' AS `name`"), rel);

		final String merge = executor.buildIncrementalMergeSql("`ds`.`orders`", "SELECT 1 AS id, 'ok' AS status",
				List.of("id"), List.of("id", "status"));
		assertTrue(merge.contains("MERGE `ds`.`orders` AS target_"), merge);
		assertTrue(merge.contains("ON target_.`id` = source_.`id`"), merge);
		assertTrue(merge.contains("WHEN MATCHED THEN UPDATE SET `status` = source_.`status`"), merge);
		assertTrue(merge.contains("WHEN NOT MATCHED THEN INSERT (`id`, `status`) VALUES (source_.`id`, source_.`status`)"),
				merge);
	}

	@Test
	void extractsLineageFingerprintFromOptionValue() {
		assertEquals("abc123", BigQueryMigrationModelExecutor.extractFingerprint("\"sqlapp_lineage_fp:abc123\""));
		assertEquals("xyz", BigQueryMigrationModelExecutor.extractFingerprint("'sqlapp_lineage_fp:xyz'"));
		assertNull(BigQueryMigrationModelExecutor.extractFingerprint("\"ordinary description\""));
		assertNull(BigQueryMigrationModelExecutor.extractFingerprint(null));
	}
}
