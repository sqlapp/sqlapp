/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.spanner.sql;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.spanner.DialectHolder;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.Table;

class SpannerAnalyzeCatalogTest {
	@Test
	void analyzesTheWholeDatabase() {
		var registry = DialectHolder.defaultDialect.createSqlFactoryRegistry();
		registry.getOptions().setDecorateSchemaName(true);
		for (var catalog : new Catalog[] { new Catalog("test-db"), new Catalog() }) {
			var operations = registry.createSqlRequired(catalog, SqlType.ANALYZE);
			assertEquals(1, operations.size());
			assertEquals("ANALYZE", operations.getFirst().getSqlText());
			assertEquals(SqlType.ANALYZE, operations.getFirst().getSqlType());
		}
	}

	@Test
	void rejectsATableBecauseAnalyzeHasNoTableForm() {
		var registry = DialectHolder.defaultDialect.createSqlFactoryRegistry();
		assertThrows(RuntimeException.class, () -> registry.createSqlRequired(new Table("t"), SqlType.ANALYZE));
	}
}
