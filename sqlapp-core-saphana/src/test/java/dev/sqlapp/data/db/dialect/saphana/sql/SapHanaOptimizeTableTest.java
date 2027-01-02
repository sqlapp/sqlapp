/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.saphana.sql;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Table;

class SapHanaOptimizeTableTest {
	@Test
	void mergesTheDelta() {
		var table = new Table("my t").setSchemaName("My Schema");
		var factory = (SapHanaOptimizeTableFactory) DialectResolver.getInstance().getDialect("HDB", 2, 0, 0)
				.createSqlFactoryRegistry().getSqlFactory(table, SqlType.OPTIMIZE);
		factory.getOptions().setDecorateSchemaName(true);
		assertEquals("MERGE DELTA OF \"My Schema\".\"my t\"", factory.createSql(table).getFirst().getSqlText());
		factory.setForced(true);
		factory.getOptions().setDecorateSchemaName(false);
		assertEquals("MERGE DELTA OF \"my t\" WITH PARAMETERS ('FORCED_MERGE' = 'ON')",
				factory.createSql(table).getFirst().getSqlText());
	}
}
