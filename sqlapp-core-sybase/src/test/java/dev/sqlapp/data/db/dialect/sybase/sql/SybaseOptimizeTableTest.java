/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sybase.sql;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Table;

class SybaseOptimizeTableTest {
	@Test
	void generatesReorg() {
		var table = new Table("my table").setSchemaName("dbo");
		var factory = (SybaseOptimizeTableFactory) DialectResolver.getInstance().getDialect("ASE", 16, 0, 0)
				.createSqlFactoryRegistry().getSqlFactory(table, SqlType.OPTIMIZE);
		factory.getOptions().setDecorateSchemaName(true);
		assertEquals("REORG REBUILD [dbo].[my table]", factory.createSql(table).getFirst().getSqlText());
		factory.setMode(SybaseOptimizeTableFactory.Mode.COMPACT);
		factory.getOptions().setDecorateSchemaName(false);
		assertEquals("REORG COMPACT [my table]", factory.createSql(table).getFirst().getSqlText());
	}
}
