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

class OpenGaussBulkProviderTest {
	private final OpenGauss dialect = dev.sqlapp.data.db.dialect.opengauss.resolver.OpenGaussDialectResolver.dialect(7, 0, 0,
			dev.sqlapp.data.db.dialect.opengauss.OpenGaussSqlCompatibility.PG);

	@Test
	void resolvesCopyAndMergeProviders() {
		assertInstanceOf(PostgresBulkInsertExecutor.class, BulkInsertResolver.resolve(dialect));
		assertInstanceOf(OpenGaussBulkUpsertExecutor.class, BulkUpsertResolver.resolve(dialect));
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
