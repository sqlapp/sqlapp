/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mysql.sql;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;

/**
 * MySQL has no partial indexes: CREATE TABLE fails instead of dropping WHERE.
 */
class MySqlIndexFeatureTest {

	@Test
	void predicateIsRejectedInCreateTable() {
		final Table table = new Table("emp");
		table.getColumns().add(new Column("id").setDataType(DataType.INT));
		table.getIndexes().add("ix_emp_id", table.getColumns().get("id")).setWhere("id > 0");
		final Dialect dialect = DialectResolver.getInstance().getDialect("MySQL", 8, 0);
		final String message = assertThrows(IllegalArgumentException.class,
				() -> dialect.createSqlFactoryRegistry().createSql(table, SqlType.CREATE)).getMessage();
		assertTrue(message.contains("ix_emp_id") && message.contains("WHERE predicate"), message);
	}
}
