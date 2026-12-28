/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sybase.sql;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.sybase.Sybase;
import dev.sqlapp.data.db.dialect.sybase.Sybase15_7;
import dev.sqlapp.data.db.sql.NativeUpsertStrategy;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.sql.count.CountSqlConverter;
import dev.sqlapp.jdbc.sql.count.UnsupportedCountSqlException;
import dev.sqlapp.jdbc.sql.count.UnsupportedCountStructure;

/** The generated upsert of one row. */
class SybaseMergeFactoryTest {

	private static Table table() {
		final Table table = new Table("ITEM");
		table.getColumns().add(new Column("ID").setDataType(DataType.BIGINT).setNotNull(true));
		table.getColumns().add(new Column("CODE").setDataType(DataType.VARCHAR).setLength(10).setNotNull(true));
		table.setPrimaryKey("PK_ITEM", table.getColumns().get("ID"));
		return table;
	}

	private static String merge(final Table table) {
		return DialectResolver.getInstance().getDialect("Adaptive Server Enterprise", 16, 0).createSqlFactoryRegistry()
				.createSql(table, SqlType.MERGE).get(0).getSqlText().replaceAll("\\s+", " ");
	}

	@Test
	void generatesTheUpsert() {
		final String sql = merge(table());
		assertTrue(sql.contains("MERGE INTO "), sql);
		assertTrue(sql.contains("CAST(/*ID*/0 AS BIGINT)"), sql);
		assertTrue(sql.contains("/*CODE*/'' AS CODE"), sql);
		assertTrue(sql.contains("target_.ID = source_.ID"), sql);
	}

	@Test
	void resolvesMergeStrategyAtVersion15_7Boundary() {
		final Dialect older = DialectResolver.getInstance().getDialect("Adaptive Server Enterprise", 15, 6);
		assertInstanceOf(Sybase.class, older);
		assertFalse(older instanceof Sybase15_7);
		assertFalse(older.supportsMerge());
		assertNull(older.getNativeUpsertStrategy());
		assertTrue(older.requiresSessionSettingForExplicitIdentityValues());

		final Dialect ase157 = DialectResolver.getInstance().getDialect("Adaptive Server Enterprise", 15, 7);
		assertInstanceOf(Sybase15_7.class, ase157);
		assertTrue(ase157.supportsMerge());
		assertEquals(NativeUpsertStrategy.MERGE_STATEMENT, ase157.getNativeUpsertStrategy());
		assertTrue(ase157.requiresSessionSettingForExplicitIdentityValues());

		final Dialect ase16 = DialectResolver.getInstance().getDialect("Adaptive Server Enterprise", 16, 0);
		assertInstanceOf(Sybase15_7.class, ase16);
		assertEquals(NativeUpsertStrategy.MERGE_STATEMENT, ase16.getNativeUpsertStrategy());
	}

	@Test
	void declaresCountSyntax() {
		final Dialect dialect = DialectResolver.getInstance().getDialect("Adaptive Server Enterprise", 16, 0);
		assertNotNull(dialect.getCountSqlSyntax());
		assertEquals("COUNT_BIG(*)", dialect.getCountSqlSyntax().getCountExpression());
		assertEquals("SELECT COUNT_BIG(*) FROM (\nSELECT [id] FROM [t]\n) sqlapp_count",
				CountSqlConverter.convert("SELECT [id] FROM [t] ORDER BY [id]", dialect.getCountSqlSyntax()).sql());
		assertEquals(UnsupportedCountStructure.UNNAMED_COLUMN,
				assertThrows(UnsupportedCountSqlException.class,
						() -> CountSqlConverter.convert("SELECT COUNT(*) FROM t", dialect.getCountSqlSyntax()))
						.getStructure());
		assertEquals(UnsupportedCountStructure.ORDER_BY_NOT_REMOVABLE,
				assertThrows(UnsupportedCountSqlException.class,
						() -> CountSqlConverter.convert("SELECT id FROM t ORDER BY CASE WHEN id = ? THEN 0 END",
								dialect.getCountSqlSyntax()))
						.getStructure());
	}
}
