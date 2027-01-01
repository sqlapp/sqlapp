/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.db2.sql;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Table;

class Db2AnalyzeTableTest {
	private static Db2AnalyzeTableFactory factory(int major, int minor, int revision) {
		var factory = (Db2AnalyzeTableFactory) DialectResolver.getInstance().getDialect("DB2/LINUXX8664", major, minor, revision)
				.createSqlFactoryRegistry().getSqlFactory(new Table("t"), SqlType.ANALYZE);
		factory.getOptions().setDecorateSchemaName(true);
		return factory;
	}

	@ParameterizedTest
	@CsvSource({ "9,1,0", "9,5,0", "9,7,0", "10,1,0", "10,5,0", "11,1,0", "11,5,8", "12,1,0", "12,1,5" })
	void generatesRunstatsWithQuotedNamesAndOptions(int major, int minor, int revision) throws Exception {
		var factory = factory(major, minor, revision);
		var table = new Table("t'\".名").setSchemaName("S'\".名");
		var before = table.asXml();
		String prefix = "CALL SYSPROC.ADMIN_CMD('RUNSTATS ON TABLE \"S''\"\".名\".\"t''\"\".名\"";
		var operation = factory.createSql(table).getFirst();
		assertEquals(prefix + " WITH DISTRIBUTION AND SAMPLED DETAILED INDEXES ALL')", operation.getSqlText());
		assertEquals(SqlType.ANALYZE, operation.getSqlType());
		factory.setSamplePercent(0.0001);
		assertEquals(prefix + " WITH DISTRIBUTION AND SAMPLED DETAILED INDEXES ALL TABLESAMPLE BERNOULLI(0.00010)')",
				factory.createSql(table).getFirst().getSqlText());
		factory.setSamplePercent(null);
		factory.setDistribution(false);
		assertEquals(prefix + " AND SAMPLED DETAILED INDEXES ALL')", factory.createSql(table).getFirst().getSqlText());
		factory.setIndexes(false);
		assertEquals(prefix + "')", factory.createSql(table).getFirst().getSqlText());
		assertEquals(before, table.asXml());
	}

	@Test
	void usesTheCurrentSchemaWithoutASchemaName() {
		var factory = factory(11, 5, 8);
		factory.setIndexes(false);
		factory.setDistribution(false);
		String expected = "CALL SYSPROC.ADMIN_CMD('RUNSTATS ON TABLE \"' || REPLACE(CURRENT SCHEMA, '\"', '\"\"') || '\".\"T\"')";
		assertEquals(expected, factory.createSql(new Table("T")).getFirst().getSqlText());
		factory.getOptions().setDecorateSchemaName(false);
		assertEquals(expected, factory.createSql(new Table("T").setSchemaName("S")).getFirst().getSqlText());
	}

	@Test
	void rejectsInvalidInput() {
		var factory = factory(11, 5, 8);
		for (double value : new double[] { 0, -1, 100.1, Double.NaN, Double.POSITIVE_INFINITY })
			assertThrows(IllegalArgumentException.class, () -> factory.setSamplePercent(value));
		factory.setSamplePercent(100.0);
		assertThrows(IllegalArgumentException.class, () -> factory.createSql(new Table()));
		assertThrows(IllegalArgumentException.class, () -> factory.createSql(new Table("t").setSchemaName(" ")));
	}
}
