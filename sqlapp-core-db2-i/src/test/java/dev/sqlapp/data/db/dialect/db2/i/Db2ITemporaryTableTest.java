/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.db2.i;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;

class Db2ITemporaryTableTest {
	@ParameterizedTest
	@ValueSource(ints = { 4, 5, 6 })
	void declaresAndClearsSessionTableWithSharedOptions(int minor) throws Exception {
		var registry = DialectResolver.getInstance().getDialect("db2-i", 7, minor).createSqlFactoryRegistry();
		var table = new Table("A\"B").setSchemaName("APP");
		table.getColumns().add(new Column("ID").setDataType(DataType.INT));
		String before = table.asXml();
		registry.getTableOptions().setTemporaryTableNamePrefix(t -> "P_");
		registry.getTableOptions().setTemporaryTableNameSuffix(t -> "_S");
		String sql = registry.createSqlRequired(table, SqlType.CREATE_TEMPORARY).getFirst().getSqlText();
		assertTrue(sql.startsWith("DECLARE GLOBAL TEMPORARY TABLE \"SESSION\".\"P_A\"\"B_S\""), sql);
		assertTrue(sql.endsWith("ON COMMIT PRESERVE ROWS"), sql);
		assertFalse(sql.contains("WITH REPLACE"), sql);
		registry.getTableOptions().setTempTableOnCommitPreserveRows(false);
		assertFalse(registry.createSqlRequired(table, SqlType.CREATE_TEMPORARY).getFirst().getSqlText()
				.contains("ON COMMIT PRESERVE ROWS"));
		assertEquals("DELETE FROM \"SESSION\".\"P_A\"\"B_S\"",
				registry.createSqlRequired(table, SqlType.TRUNCATE_TEMPORARY).getFirst().getSqlText());
		assertEquals(before, table.asXml());
		assertThrows(IllegalArgumentException.class,
				() -> registry.createSqlRequired(new Table(), SqlType.TRUNCATE_TEMPORARY));
		assertThrows(IllegalArgumentException.class,
				() -> registry.createSqlRequired(new Table("EMPTY"), SqlType.CREATE_TEMPORARY));
		table.getConstraints().addPrimaryKeyConstraint("PK", "ID");
		assertThrows(IllegalArgumentException.class,
				() -> registry.createSqlRequired(table, SqlType.CREATE_TEMPORARY));
	}
}
