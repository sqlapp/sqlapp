/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sybase.sql;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;

class SybaseCreateTableFactoryTest extends AbstractSybaseSqlFactoryRegistryTest {
	@Test
	void explicitlyMarksNullableColumns() {
		final Table table = new Table("CHECKPOINT");
		table.getColumns().add(new Column("ID").setDataType(DataType.INT).setNotNull(true));
		table.getColumns().add(new Column("VALUE").setDataType(DataType.VARCHAR).setLength(100).setNotNull(false));

		final String sql = sqlFactoryRegistry.createSql(table, SqlType.CREATE).get(0).getSqlText()
				.replaceAll("\\s+", " ").toUpperCase();

		assertTrue(sql.contains("VALUE VARCHAR(100) NULL"), sql);
	}

	@Test
	void addsNullableColumnWithoutColumnKeyword() {
		final Table original = new Table("CHECKPOINT");
		original.getColumns().add(new Column("ID").setDataType(DataType.INT).setNotNull(true));
		final Table target = original.clone();
		target.getColumns()
				.add(new Column("RESUME_TOKEN").setDataType(DataType.VARCHAR).setLength(4000).setNotNull(false));

		final String sql = sqlFactoryRegistry.createSql(original.diff(target), SqlType.ALTER).get(0).getSqlText()
				.replaceAll("\\s+", " ").toUpperCase();

		assertTrue(sql.contains("ALTER TABLE CHECKPOINT ADD RESUME_TOKEN VARCHAR(4000) NULL"), sql);
		assertFalse(sql.contains("ADD COLUMN"), sql);
	}
}
