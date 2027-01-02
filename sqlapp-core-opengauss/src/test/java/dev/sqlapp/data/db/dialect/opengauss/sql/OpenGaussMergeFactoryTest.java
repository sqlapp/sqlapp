/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.opengauss.sql;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.opengauss.OpenGauss;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;

class OpenGaussMergeFactoryTest {
	@Test
	void takesTheSourceRowFromASelect() {
		var table = new Table("T");
		table.getColumns().add(new Column("ID").setDataType(DataType.INT).setNotNull(true));
		table.getColumns().add(new Column("CODE").setDataType(DataType.VARCHAR).setLength(5));
		table.getColumns().add(new Column("AMOUNT").setDataType(DataType.DECIMAL).setLength(10).setScale(2));
		table.setPrimaryKey("PK", table.getColumns().get("ID"));
		String sql = new OpenGauss(7, 0, 0).createSqlFactoryRegistry().createSqlRequired(table, SqlType.MERGE)
				.getFirst().getSqlText();
		assertTrue(sql.startsWith("MERGE INTO "), sql);
		assertTrue(sql.contains("SELECT"), sql);
		assertTrue(sql.contains("AS VARCHAR)"), sql);
		assertTrue(sql.contains("AS DECIMAL(10,2))") || sql.contains("AS DECIMAL(10, 2))"), sql);
		assertFalse(sql.contains("VALUES ("), sql.substring(0, sql.indexOf("WHEN")));
	}
}
