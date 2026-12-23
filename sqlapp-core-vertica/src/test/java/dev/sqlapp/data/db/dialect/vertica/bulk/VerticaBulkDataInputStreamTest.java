/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.vertica.bulk;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.vertica.DialectHolder;
import dev.sqlapp.data.db.dialect.vertica.bulk.VerticaBulkDataInputStream;
import dev.sqlapp.data.db.dialect.vertica.bulk.VerticaBulkInsertExecutor;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.bulk.BulkInsertResolver;
import dev.sqlapp.jdbc.bulk.BulkOption;

class VerticaBulkDataInputStreamTest {
	@Test
	void streamsUtf8CsvAndOmitsGeneratedColumns() throws Exception {
		final Table table = createTable();
		try (VerticaBulkDataInputStream input = new VerticaBulkDataInputStream(table, BulkOption.defaults())) {
			assertEquals(4, input.getColumns().size());
			assertEquals("name", input.getColumns().get(0).getName());
			assertEquals("山田,\"太郎\"\nline\u001f\u001d\u001f\u001f\\\\000\\\\377\u001e",
					new String(input.readAllBytes(), StandardCharsets.UTF_8));
			assertEquals(1, input.getRowCount());
		}
	}

	@Test
	void includesIdentityOnlyWhenRequestedAndResolvesProvider() throws Exception {
		final Table table = createTable();
		try (VerticaBulkDataInputStream omitted = new VerticaBulkDataInputStream(table, BulkOption.defaults());
				VerticaBulkDataInputStream included = new VerticaBulkDataInputStream(table,
						BulkOption.builder().keepIdentity(true).build())) {
			assertFalse(omitted.getColumns().stream().anyMatch(column -> "id".equals(column.getName())));
			assertTrue(included.getColumns().stream().anyMatch(column -> "id".equals(column.getName())));
		}
		assertTrue(BulkInsertResolver.resolve(DialectHolder.defaultDialect12_0_4) instanceof VerticaBulkInsertExecutor);
	}

	private Table createTable() {
		final Table table = new Table("copy_target");
		table.setDialect(DialectHolder.defaultDialect12_0_4);
		table.getColumns().add(new Column("id").setDataType(DataType.BIGINT).setIdentity(true));
		table.getColumns().add(new Column("name").setDataType(DataType.NVARCHAR));
		table.getColumns().add(new Column("nullable_value").setDataType(DataType.NVARCHAR));
		table.getColumns().add(new Column("empty_value").setDataType(DataType.NVARCHAR));
		table.getColumns().add(new Column("payload").setDataType(DataType.VARBINARY));
		table.getColumns().add(new Column("calculated").setDataType(DataType.INT).setFormula("id + 1"));
		table.getRows().add(row -> {
			row.put("id", 10L);
			row.put("name", "山田,\"太郎\"\nline");
			row.put("nullable_value", null);
			row.put("empty_value", "");
			row.put("payload", new byte[] { 0, (byte) 0xff });
			row.put("calculated", 11);
		});
		return table;
	}
}
