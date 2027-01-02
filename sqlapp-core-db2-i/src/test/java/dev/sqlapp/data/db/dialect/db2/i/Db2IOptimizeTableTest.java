/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.db2.i;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.db2.i.sql.Db2IOptimizeTableFactory;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Partitioning;
import dev.sqlapp.data.schemas.Table;

class Db2IOptimizeTableTest {
	@ParameterizedTest
	@ValueSource(ints = { 4, 5, 6 })
	void resolvesNamesAndKeepsCancellableExclusiveDefaults(int minor) throws Exception {
		var registry = DialectResolver.getInstance().getDialect("db2-i", 7, minor).createSqlFactoryRegistry();
		registry.getOptions().setDecorateSchemaName(true);
		var table = new Table("It'em").setSchemaName("My Schema");
		String before = table.asXml();
		var factory = (Db2IOptimizeTableFactory) registry.getSqlFactory(table, SqlType.OPTIMIZE);
		var operation = factory.createSql(table).getFirst();
		assertEquals(SqlType.OPTIMIZE, operation.getSqlType());
		String sql = operation.getSqlText();
		assertTrue(sql.contains("t.TABLE_NAME='It''em'"), sql);
		assertTrue(sql.contains("'My Schema'"), sql);
		assertTrue(sql.contains("SQLAPP_COUNT <> 1"), sql);
		assertTrue(sql.contains("REGEXP_LIKE(SQLAPP_MEMBER"), sql);
		assertTrue(sql.contains("ALWCANCEL(*YES) LOCK(*EXCL)"), sql);
		String script = operation.getStartStatementTerminator() + "\n" + sql + operation.getTerminator()
				+ "\n" + operation.getEndStatementTerminator();
		var statements = registry.getDialect().createSqlSplitter().parse(script);
		assertEquals(1, statements.size(), "The compound operation must remain one statement in a SQL script");
		assertEquals(sql, statements.getFirst().getText().strip());
		factory.setAllowRead(true);
		assertTrue(factory.createSql(table).getFirst().getSqlText().contains("*EXCLRD)"));
		registry.getOptions().setDecorateSchemaName(false);
		assertTrue(factory.createSql(table).getFirst().getSqlText().contains("CURRENT SCHEMA"));
		assertEquals(before, table.asXml());
		assertThrows(IllegalArgumentException.class, () -> factory.createSql(new Table()));
		assertThrows(IllegalArgumentException.class,
				() -> factory.createSql(new Table("T").setPartitioning(new Partitioning())));
	}
}
