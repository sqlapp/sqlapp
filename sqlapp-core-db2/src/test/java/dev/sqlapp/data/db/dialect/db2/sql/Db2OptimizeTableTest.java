/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.db2.sql;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.db2.sql.Db2OptimizeTableFactory.Mode;
import dev.sqlapp.data.db.sql.SqlFactoryRegistry;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.CheckConstraint;
import dev.sqlapp.data.schemas.Table;

class Db2OptimizeTableTest {

	private static SqlFactoryRegistry registry(int major, int minor, int revision) {
		var registry = DialectResolver.getInstance().getDialect("DB2/LINUXX8664", major, minor, revision)
				.createSqlFactoryRegistry();
		registry.getOptions().setDecorateSchemaName(true);
		return registry;
	}

	@ParameterizedTest
	@CsvSource({ "9,1,0", "9,7,0", "10,1,0", "10,5,0", "11,1,0", "11,5,8", "12,1,0", "12,1,5" })
	void reorganizesTheTable(int major, int minor, int revision) {
		var table = new Table("t'\".名").setSchemaName("S.名");
		var factory = (Db2OptimizeTableFactory) registry(major, minor, revision).getSqlFactory(table, SqlType.OPTIMIZE);
		factory.getOptions().setDecorateSchemaName(true);
		String start = "CALL SYSPROC.ADMIN_CMD('REORG TABLE \"S.名\".\"t''\"\".名\"";
		var operation = factory.createSql(table).getFirst();
		assertEquals(start + "')", operation.getSqlText());
		assertEquals(SqlType.OPTIMIZE, operation.getSqlType());
		factory.setMode(Mode.INPLACE);
		assertEquals(start + " INPLACE ALLOW WRITE ACCESS START')", factory.createSql(table).getFirst().getSqlText());
		factory.setMode(Mode.RECLAIM_EXTENTS);
		if (major < 10) {
			assertThrows(IllegalArgumentException.class, () -> factory.createSql(table));
		} else {
			assertEquals(start + " RECLAIM EXTENTS ALLOW WRITE ACCESS')",
					factory.createSql(table).getFirst().getSqlText());
		}
		assertThrows(NullPointerException.class, () -> factory.setMode(null));
		assertThrows(IllegalArgumentException.class, () -> factory.createSql(new Table()));
	}

	@Test
	void validatesTheTableOfAConstraint() {
		var table = new Table("t 1").setSchemaName("S");
		var check = new CheckConstraint("C", "A > 0");
		table.getConstraints().add(check);
		var operation = registry(11, 5, 8).createSqlRequired(check, SqlType.VALIDATE_CONSTRAINT).getFirst();
		assertEquals("SET INTEGRITY FOR \"S\".\"t 1\" IMMEDIATE CHECKED", operation.getSqlText());
		assertEquals(SqlType.VALIDATE_CONSTRAINT, operation.getSqlType());
		check.setEnforced(false);
		assertThrows(IllegalArgumentException.class,
				() -> registry(11, 5, 8).createSqlRequired(check, SqlType.VALIDATE_CONSTRAINT));
	}
}
