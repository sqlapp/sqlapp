/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.vertica.sql;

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

/** The generated upsert of one row. */
class VerticaMergeFactoryTest {

	private static Table table() {
		final Table table = new Table("ITEM");
		table.getColumns().add(new Column("ID").setDataType(DataType.BIGINT).setNotNull(true));
		table.getColumns().add(new Column("CODE").setDataType(DataType.VARCHAR).setLength(10).setNotNull(true));
		table.setPrimaryKey("PK_ITEM", table.getColumns().get("ID"));
		return table;
	}

	private static String merge(final Table table) {
		return DialectResolver.getInstance().getDialect("Vertica", 12, 0).createSqlFactoryRegistry()
				.createSql(table, SqlType.MERGE).get(0).getSqlText().replaceAll("\\s+", " ");
	}

	@Test
	void generatesTheUpsert() {
		final String sql = merge(table());
		assertTrue(sql.contains("MERGE INTO "), sql);
		assertTrue(sql.contains("CAST(/*ID*/0 AS BIGINT)"), sql);
		assertTrue(sql.contains("CAST(/*CODE*/'' AS VARCHAR(65000))"), sql);
		assertTrue(sql.contains("target_.ID = source_.ID"), sql);
	}

	@Test
	void usesLongVarcharCastWhenLengthExceeds65000() {
		final Table table = new Table("ITEM_LONG");
		table.getColumns().add(new Column("ID").setDataType(DataType.BIGINT).setNotNull(true));
		table.getColumns().add(new Column("BODY").setDataType(DataType.VARCHAR).setLength(70000));
		table.setPrimaryKey("PK_ITEM_LONG", table.getColumns().get("ID"));
		final String sql = merge(table);
		assertTrue(sql.contains("CAST(/*BODY*/'' AS LONG VARCHAR(32000000))"), sql);
	}

	@Test
	void declaresNativeUpsertAndCountSyntax() {
		final Dialect dialect = DialectResolver.getInstance().getDialect("Vertica", 12, 0);
		assertEquals(NativeUpsertStrategy.MERGE_STATEMENT, dialect.getNativeUpsertStrategy());
		assertNotNull(dialect.getCountSqlSyntax());
		assertEquals("COUNT(*)", dialect.getCountSqlSyntax().getCountExpression());
		assertEquals("SELECT COUNT(*) FROM (\nSELECT id FROM t WHERE a = E'x\\' ORDER BY'\n) sqlapp_count",
				CountSqlConverter
						.convert("SELECT id FROM t WHERE a = E'x\\' ORDER BY' ORDER BY id", dialect.getCountSqlSyntax())
						.sql());
		assertEquals("SELECT COUNT(*) FROM (\nSELECT id FROM t WHERE a = $$ORDER BY$$\n) sqlapp_count",
				CountSqlConverter
						.convert("SELECT id FROM t WHERE a = $$ORDER BY$$ ORDER BY id", dialect.getCountSqlSyntax())
						.sql());
	}
}
