/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.postgres.sql;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.postgres.DialectHolder;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Table;

/**
 * Every version from 8.2 writes the table fillfactor back. The 9.x registries
 * used to skip the 8.2 CREATE TABLE factory.
 */
class Postgres90StorageParameterTest {
	@ParameterizedTest
	@ValueSource(strings = { "82", "84", "90", "93", "96", "100" })
	void writesFillfactor(String version) throws Exception {
		Dialect dialect = (Dialect) DialectHolder.class.getField("postgreSQL" + version).get(null);
		Table table = new Table("items").setSchemaName("public");
		table.getColumns().add("id", c -> c.setDataType(DataType.INT));
		table.getSpecifics().put("fillfactor", "70");
		String sql = dialect.createSqlFactoryRegistry().createSql(table, SqlType.CREATE).getFirst().getSqlText();
		assertTrue(sql.replaceAll("\\s+", " ").contains("WITH ( FILLFACTOR = 70 )"), sql);
	}

	@ParameterizedTest
	@ValueSource(strings = { "90", "96" })
	void leavesOutTheClauseWithoutFillfactor(String version) throws Exception {
		Dialect dialect = (Dialect) DialectHolder.class.getField("postgreSQL" + version).get(null);
		Table table = new Table("items").setSchemaName("public");
		table.getColumns().add("id", c -> c.setDataType(DataType.INT));
		table.getSpecifics().put("autovacuum_enabled", "false");
		String sql = dialect.createSqlFactoryRegistry().createSql(table, SqlType.CREATE).getFirst().getSqlText();
		assertFalse(sql.contains("WITH"), sql);
	}
}
