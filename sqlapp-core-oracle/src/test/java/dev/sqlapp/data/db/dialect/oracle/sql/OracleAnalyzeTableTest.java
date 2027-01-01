package dev.sqlapp.data.db.dialect.oracle.sql;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Table;

class OracleAnalyzeTableTest {
	@ParameterizedTest
	@ValueSource(ints = {10, 11, 12, 18, 19, 21, 23, 26})
	void generatesQuotedNamesAndOptionalSettings(int major) throws Exception {
		var registry = DialectResolver.getInstance().getDialect("Oracle", major, 0, 0).createSqlFactoryRegistry();
		var table = new Table("t'\".名").setSchemaName("s'\".名");
		var before = table.asXml();
		var factory = (OracleAnalyzeTableFactory) registry.getSqlFactory(table, SqlType.ANALYZE);
		factory.getOptions().setDecorateSchemaName(true);
		String prefix = "BEGIN DBMS_STATS.GATHER_TABLE_STATS(ownname => '\"s''\"\".名\"', tabname => '\"t''\"\".名\"'";
		assertEquals(prefix + "); END;", factory.createSql(table).getFirst().getSqlText());
		factory.setEstimatePercent(12.5);
		factory.setCascade(true);
		var operation = factory.createSql(table).getFirst();
		assertEquals(prefix + ", estimate_percent => 12.5, cascade => TRUE); END;", operation.getSqlText());
		assertEquals(SqlType.ANALYZE, operation.getSqlType());
		factory.setCascade(false);
		assertTrue(factory.createSql(table).getFirst().getSqlText().contains("cascade => FALSE"));
		factory.setEstimatePercent(null);
		factory.setCascade(null);
		factory.getOptions().setDecorateSchemaName(false);
		assertTrue(factory.createSql(table).getFirst().getSqlText().contains("ownname => '\"' || REPLACE(SYS_CONTEXT('USERENV', 'CURRENT_SCHEMA')"));
		factory.getOptions().setDecorateSchemaName(true);
		table.setSchemaName(null);
		assertTrue(factory.createSql(table).getFirst().getSqlText().contains("ownname => '\"' || REPLACE(SYS_CONTEXT('USERENV', 'CURRENT_SCHEMA')"));
		table.setSchemaName("s'\".名");
		assertEquals(before, table.asXml());
	}

	@Test
	void preservesOlderVersionsAndRejectsInvalidInput() {
		var registry = DialectResolver.getInstance().getDialect("Oracle", 9, 0, 0).createSqlFactoryRegistry();
		assertFalse(registry.getSqlFactory(new Table("t"), SqlType.ANALYZE) instanceof OracleAnalyzeTableFactory);
		var factory = (OracleAnalyzeTableFactory) DialectResolver.getInstance().getDialect("Oracle", 10, 0, 0)
				.createSqlFactoryRegistry().getSqlFactory(new Table("t"), SqlType.ANALYZE);
		for (double value : new double[] {0, 0.0000001, -1, 101, Double.NaN, Double.POSITIVE_INFINITY}) {
			assertThrows(IllegalArgumentException.class, () -> factory.setEstimatePercent(value));
		}
		factory.setEstimatePercent(100.0);
		factory.setEstimatePercent(0.000001);
		assertThrows(IllegalArgumentException.class, () -> factory.createSql(new Table()));
		factory.getOptions().setDecorateSchemaName(true);
		assertThrows(IllegalArgumentException.class, () -> factory.createSql(new Table("t").setSchemaName(" ")));
	}
}
