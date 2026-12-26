/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.spanner.sql;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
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
class SpannerMergeFactoryTest {

	private static Table table() {
		final Table table = new Table("ITEM");
		table.getColumns().add(new Column("ID").setDataType(DataType.BIGINT).setNotNull(true));
		table.getColumns().add(new Column("CODE").setDataType(DataType.VARCHAR).setLength(10).setNotNull(true));
		table.setPrimaryKey("PK_ITEM", table.getColumns().get("ID"));
		return table;
	}

	private static String merge(final Table table) {
		return DialectResolver.getInstance().getDialect("Google Cloud Spanner", 1, 0).createSqlFactoryRegistry()
				.createSql(table, SqlType.MERGE).get(0).getSqlText().replaceAll("\\s+", " ");
	}

	@Test
	void generatesTheUpsert() {
		final String sql = merge(table());
		assertTrue(sql.contains("INSERT OR UPDATE INTO "), sql);
		assertTrue(sql.contains("/*CODE*/"), sql);
	}

	@Test
	void aTableWithoutAPrimaryKeyIsRejected() {
		final Table table = new Table("ITEM");
		table.getColumns().add(new Column("ID").setDataType(DataType.BIGINT));
		assertThrows(RuntimeException.class, () -> merge(table));
	}

	@Test
	void anIdentityPrimaryKeyIsRejected() {
		final Table table = new Table("ITEM");
		table.getColumns().add(new Column("ID").setDataType(DataType.BIGINT).setIdentity(true).setNotNull(true));
		table.getColumns().add(new Column("CODE").setDataType(DataType.VARCHAR).setLength(10));
		table.setPrimaryKey("PK_ITEM", table.getColumns().get("ID"));
		assertThrows(UnsupportedOperationException.class, () -> merge(table));
	}

	@Test
	void declaresInsertOrUpdateStrategyAndCountSyntax() {
		final Dialect dialect = DialectResolver.getInstance().getDialect("Google Cloud Spanner", 1, 0);
		assertEquals(NativeUpsertStrategy.INSERT_OR_UPDATE, dialect.getNativeUpsertStrategy());
		assertNotNull(dialect.getCountSqlSyntax());
		assertEquals("COUNT(*)", dialect.getCountSqlSyntax().getCountExpression());
		assertEquals("SELECT COUNT(*) FROM (\nSELECT `id` FROM `t` WHERE a = 'x\\' ORDER BY' # ORDER BY\n) sqlapp_count",
				CountSqlConverter
						.convert("SELECT `id` FROM `t` WHERE a = 'x\\' ORDER BY' # ORDER BY\nORDER BY `id`",
								dialect.getCountSqlSyntax())
						.sql());
	}
}
