/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.db2.zos;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.sql.NativeUpsertStrategy;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.sql.count.CountSqlConverter;

class Db2ZosMergeAndCountSyntaxTest {

	private static Table table() {
		final Table table = new Table("ITEM");
		table.getColumns().add(new Column("ID").setDataType(DataType.BIGINT).setNotNull(true));
		table.getColumns().add(new Column("CODE").setDataType(DataType.VARCHAR).setLength(10).setNotNull(true));
		table.setPrimaryKey("PK_ITEM", table.getColumns().get("ID"));
		return table;
	}

	@Test
	void generatesMergeAndDeclaresStrategyAndCountSyntax() {
		for (final int major : new int[] { 12, 13 }) {
			final Dialect dialect = DialectResolver.getInstance().getDialect("db2-zos", major, 0);
			assertEquals(NativeUpsertStrategy.MERGE_STATEMENT, dialect.getNativeUpsertStrategy());
			assertNotNull(dialect.getCountSqlSyntax());
			assertEquals("COUNT_BIG(*)", dialect.getCountSqlSyntax().getCountExpression());

			final String sql = dialect.createSqlFactoryRegistry().createSql(table(), SqlType.MERGE).get(0).getSqlText()
					.replaceAll("\\s+", " ");
			assertTrue(sql.contains("MERGE INTO \"ITEM\""), sql);
			assertTrue(sql.contains("CAST(/*ID*/0 AS BIGINT)"), sql);
			assertTrue(sql.contains("CAST(/*CODE*/'' AS VARCHAR(10))"), sql);
			assertTrue(sql.contains("FROM SYSIBM.SYSDUMMY1"), sql);
			assertTrue(sql.contains("target_.\"ID\" = source_.\"ID\""), sql);

			assertEquals("SELECT COUNT_BIG(*) FROM (\nSELECT \"ID\" FROM \"ITEM\"\n) sqlapp_count",
					CountSqlConverter
							.convert("SELECT \"ID\" FROM \"ITEM\" ORDER BY \"ID\"", dialect.getCountSqlSyntax()).sql());
		}
	}
}
