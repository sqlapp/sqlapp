/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.informix.sql;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.informix.sql.InformixAnalyzeTableFactory.Mode;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Table;

class InformixAnalyzeTableTest {
	@Test
	void generatesUpdateStatistics() throws Exception {
		var factory = (InformixAnalyzeTableFactory) DialectResolver.getInstance()
				.getDialect("IBM Informix Dynamic Server", 14, 10, 0).createSqlFactoryRegistry()
				.getSqlFactory(new Table("t"), SqlType.ANALYZE);
		factory.getOptions().setDecorateSchemaName(true);
		var table = new Table("T \"名").setSchemaName("own er");
		var before = table.asXml();
		String name = "\"own er\".\"T \"\"名\"";
		var operation = factory.createSql(table).getFirst();
		assertEquals("UPDATE STATISTICS FOR TABLE " + name, operation.getSqlText());
		assertEquals(SqlType.ANALYZE, operation.getSqlType());
		for (Mode mode : Mode.values()) {
			factory.setMode(mode);
			assertEquals("UPDATE STATISTICS " + mode + " FOR TABLE " + name, factory.createSql(table).getFirst().getSqlText());
		}
		factory.setForce(true);
		factory.getOptions().setDecorateSchemaName(false);
		assertEquals("UPDATE STATISTICS HIGH FOR TABLE \"T \"\"名\" FORCE", factory.createSql(table).getFirst().getSqlText());
		assertEquals(before, table.asXml());
		assertThrows(IllegalArgumentException.class, () -> factory.createSql(new Table()));
	}
}
