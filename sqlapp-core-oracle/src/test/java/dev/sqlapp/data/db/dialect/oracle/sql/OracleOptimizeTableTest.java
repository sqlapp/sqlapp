/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.oracle.sql;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Table;

class OracleOptimizeTableTest {

	@ParameterizedTest
	@ValueSource(ints = { 10, 11, 12, 18, 19, 21, 23, 26 })
	void shrinksTheTableAndItsIndexes(int major) {
		var table = new Table("t'.名").setSchemaName("s.名");
		var factory = (OracleOptimizeTableFactory) DialectResolver.getInstance().getDialect("Oracle", major, 0, 0)
				.createSqlFactoryRegistry().getSqlFactory(table, SqlType.OPTIMIZE);
		factory.getOptions().setDecorateSchemaName(true);
		String alter = "ALTER TABLE \"s.名\".\"t'.名\" ";
		SqlOperation operation = factory.createSql(table).getFirst();
		assertEquals(alter + "SHRINK SPACE CASCADE", operation.getSqlText());
		assertEquals(SqlType.OPTIMIZE, operation.getSqlType());
		factory.setCompactOnly(true);
		factory.setCascade(false);
		assertEquals(alter + "SHRINK SPACE COMPACT", factory.createSql(table).getFirst().getSqlText());
		factory.setCompactOnly(false);
		factory.setTemporaryRowMovement(true);
		assertEquals(
				List.of(alter + "ENABLE ROW MOVEMENT", alter + "SHRINK SPACE", alter + "DISABLE ROW MOVEMENT"),
				factory.createSql(table).stream().map(SqlOperation::getSqlText).toList());
		factory.getOptions().setDecorateSchemaName(false);
		assertTrue(factory.createSql(table).getFirst().getSqlText().startsWith("ALTER TABLE \"t'.名\" "));
		assertThrows(IllegalArgumentException.class, () -> factory.createSql(new Table()));
	}

	@Test
	void olderVersionsAreUnchanged() {
		assertFalse(DialectResolver.getInstance().getDialect("Oracle", 9, 0, 0).createSqlFactoryRegistry()
				.getSqlFactory(new Table("t"), SqlType.OPTIMIZE) instanceof OracleOptimizeTableFactory);
	}
}
