/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.vertica.sql;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Table;

class VerticaAnalyzeTableTest {
	@ParameterizedTest
	@CsvSource({ "7,2", "9,0", "11,1", "12,0", "25,1" })
	void generatesAnalyzeStatistics(int major, int minor) throws Exception {
		var factory = (VerticaAnalyzeTableFactory) DialectResolver.getInstance()
				.getDialect("Vertica Database", major, minor, 0).createSqlFactoryRegistry()
				.getSqlFactory(new Table("t"), SqlType.ANALYZE);
		factory.getOptions().setDecorateSchemaName(true);
		var table = new Table("t'\".名").setSchemaName("S'\".名");
		var before = table.asXml();
		var operation = factory.createSql(table).getFirst();
		assertEquals("SELECT ANALYZE_STATISTICS('\"S''\"\".名\".\"t''\"\".名\"')", operation.getSqlText());
		assertEquals(SqlType.ANALYZE, operation.getSqlType());
		factory.setSamplePercent(50.0);
		factory.getOptions().setDecorateSchemaName(false);
		assertEquals("SELECT ANALYZE_STATISTICS('\"t''\"\".名\"', 50.0)", factory.createSql(table).getFirst().getSqlText());
		assertEquals(before, table.asXml());
		for (double value : new double[] { 0, -1, 100.1, Double.NaN })
			assertThrows(IllegalArgumentException.class, () -> factory.setSamplePercent(value));
		assertThrows(IllegalArgumentException.class, () -> factory.createSql(new Table()));
	}
}
