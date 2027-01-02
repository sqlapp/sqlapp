/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sybase.sql;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.sybase.sql.SybaseAnalyzeTableFactory.Scope;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Table;

class SybaseAnalyzeTableTest {
	@ParameterizedTest
	@CsvSource({ "15,0", "15,7", "16,0" })
	void generatesUpdateStatistics(int major, int minor) throws Exception {
		var factory = (SybaseAnalyzeTableFactory) DialectResolver.getInstance().getDialect("ASE", major, minor, 0)
				.createSqlFactoryRegistry().getSqlFactory(new Table("t"), SqlType.ANALYZE);
		factory.getOptions().setDecorateSchemaName(true);
		var table = new Table("my table").setSchemaName("dbo");
		var before = table.asXml();
		var operation = factory.createSql(table).getFirst();
		assertEquals("UPDATE STATISTICS [dbo].[my table]", operation.getSqlText());
		assertEquals(SqlType.ANALYZE, operation.getSqlType());
		factory.setScope(Scope.INDEX_COLUMNS);
		assertEquals("UPDATE INDEX STATISTICS [dbo].[my table]", factory.createSql(table).getFirst().getSqlText());
		factory.setScope(Scope.ALL_COLUMNS);
		factory.setSamplePercent(20);
		factory.getOptions().setDecorateSchemaName(false);
		assertEquals("UPDATE ALL STATISTICS [my table] WITH SAMPLING = 20 PERCENT",
				factory.createSql(table).getFirst().getSqlText());
		assertEquals(before, table.asXml());
		for (int value : new int[] { 0, -1, 101 })
			assertThrows(IllegalArgumentException.class, () -> factory.setSamplePercent(value));
		assertThrows(IllegalArgumentException.class, () -> factory.createSql(new Table()));
	}
}
