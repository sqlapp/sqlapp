/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sybase.sql;

import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;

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
}
