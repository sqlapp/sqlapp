/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.phoenix.sql;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.phoenix.sql.PhoenixAnalyzeTableFactory.Scope;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Table;

class PhoenixAnalyzeTableTest {
	@ParameterizedTest
	@CsvSource({ "4,3,0", "4,9,0", "5,0,0", "5,3,0", "5,3,1", "5,3,2" })
	void generatesUpdateStatistics(int major, int minor, int revision) throws Exception {
		var factory = (PhoenixAnalyzeTableFactory) DialectResolver.getInstance()
				.getDialect("Phoenix", major, minor, revision).createSqlFactoryRegistry()
				.getSqlFactory(new Table("t"), SqlType.ANALYZE);
		factory.getOptions().setDecorateSchemaName(true);
		var table = new Table("MyTable").setSchemaName("MySchema");
		var before = table.asXml();
		var operation = factory.createSql(table).getFirst();
		assertEquals("UPDATE STATISTICS \"MySchema\".\"MyTable\"", operation.getSqlText());
		assertEquals(SqlType.ANALYZE, operation.getSqlType());
		factory.setScope(Scope.COLUMNS);
		assertEquals("UPDATE STATISTICS \"MySchema\".\"MyTable\" COLUMNS", factory.createSql(table).getFirst().getSqlText());
		factory.setScope(Scope.INDEX);
		factory.getOptions().setDecorateSchemaName(false);
		assertEquals("UPDATE STATISTICS \"MyTable\" INDEX", factory.createSql(table).getFirst().getSqlText());
		assertEquals(before, table.asXml());
		assertThrows(NullPointerException.class, () -> factory.setScope(null));
		assertThrows(IllegalArgumentException.class, () -> factory.createSql(new Table()));
	}
}
