/*
 * Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-bigquery.
 */
package dev.sqlapp.data.db.dialect.bigquery.metadata;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.bigquery.sql.BigQueryTableProperties;
import dev.sqlapp.data.db.dialect.bigquery.util.BigQueryDdlParser;
import dev.sqlapp.data.schemas.Table;

/** Inputs are values that BigQuery reported in {@code INFORMATION_SCHEMA}. */
class BigQueryMetadataTextTest {

	@Test
	void decodesEscapesOfOptionStrings() {
		assertEquals("制御\u0001 \\ \" ' \n改行 A",
				BigQueryMetadataSupport.unquoteOptionString("\"制御\\x01 \\\\ \\\" ' \\n改行 A\""));
		assertEquals("é😀\u0007A", BigQueryMetadataSupport.unquoteOptionString("\"\\u00e9\\U0001F600\\a\\101\""));
	}

	@Test
	void removesTheTableNameFromConstraintNames() {
		assertEquals("fk1", BigQueryForeignKeyConstraintReader.constraintName("t", "t.fk1"));
		assertEquals("t2.fk1", BigQueryForeignKeyConstraintReader.constraintName("t", "t2.fk1"));
	}

	@Test
	void keepsOptionsOtherThanTheDescription() {
		final Table table = new Table("t");
		BigQueryTableReader.applyOption(table, "description", "\"it's\"");
		BigQueryTableReader.applyOption(table, "require_partition_filter", "true");
		BigQueryTableReader.applyOption(table, null, null);
		assertEquals("it's", table.getRemarks());
		assertEquals("true",
				table.getSpecifics().get(BigQueryTableProperties.OPTION_PREFIX + "require_partition_filter"));
	}

	@Test
	void recognizesViewsThatNameTheirColumns() {
		assertTrue(BigQueryDdlParser.hasViewColumnList("CREATE VIEW `p.d.v`(\n  a OPTIONS(description=\"x\"),\n  b\n)\nAS SELECT 1, 2;"));
		assertFalse(BigQueryDdlParser.hasViewColumnList("CREATE VIEW `p.d.v`\nOPTIONS(\n  description=\"v\"\n)\nAS SELECT 1, 2;"));
		assertFalse(BigQueryDdlParser.hasViewColumnList("CREATE VIEW `p.d.v`\nAS SELECT (1);"));
	}
}
