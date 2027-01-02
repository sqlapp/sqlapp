/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.db2.i;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Table;

/** IBM i uses native Statistics Manager APIs, not the LUW RUNSTATS SQL wrapper. */
class Db2IAnalyzeTableTest {
	@ParameterizedTest
	@ValueSource(ints = { 4, 5, 6 })
	void doesNotInheritAnotherProductsStatisticsCommand(int minor) {
		var dialect = DialectResolver.getInstance().getDialect("db2-i", 7, minor);
		var registry = dialect.createSqlFactoryRegistry();
		var table = new Table("T").setSchemaName("S");
		assertTrue(registry.createSql(table, SqlType.ANALYZE).isEmpty());
		assertThrows(UnsupportedOperationException.class, () -> registry.createSqlRequired(table, SqlType.ANALYZE));
	}
}
