/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.db2.i;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.db2.i.sql.Db2ILockTableFactory;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.db.sql.TableLockMode;
import dev.sqlapp.data.schemas.Table;

class Db2ILockTableTest {
	@ParameterizedTest
	@ValueSource(ints = { 4, 5, 6 })
	void generatesBothModesWithQuotedNames(int minor) throws Exception {
		var registry = DialectResolver.getInstance().getDialect("db2-i", 7, minor).createSqlFactoryRegistry();
		registry.getOptions().setDecorateSchemaName(true);
		var table = new Table("A\"B").setSchemaName("My Schema");
		var before = table.asXml();
		assertInstanceOf(Db2ILockTableFactory.class, registry.getSqlFactory(table, SqlType.LOCK));
		assertEquals("LOCK TABLE \"My Schema\".\"A\"\"B\" IN EXCLUSIVE MODE",
				registry.createSqlRequired(table, SqlType.LOCK).getFirst().getSqlText());
		registry.getTableOptions().setLockMode(t -> TableLockMode.SHARE);
		assertEquals("LOCK TABLE \"My Schema\".\"A\"\"B\" IN SHARE MODE",
				registry.createSqlRequired(table, SqlType.LOCK).getFirst().getSqlText());
		registry.getOptions().setDecorateSchemaName(false);
		assertEquals("LOCK TABLE \"A\"\"B\" IN SHARE MODE",
				registry.createSqlRequired(table, SqlType.LOCK).getFirst().getSqlText());
		assertEquals(before, table.asXml());
		registry.getTableOptions().setLockMode(t -> null);
		assertThrows(IllegalArgumentException.class, () -> registry.createSqlRequired(table, SqlType.LOCK));
	}

	@ParameterizedTest
	@ValueSource(ints = { 4, 5, 6 })
	void rejectsMissingNames(int minor) {
		var registry = DialectResolver.getInstance().getDialect("db2-i", 7, minor).createSqlFactoryRegistry();
		registry.getOptions().setDecorateSchemaName(true);
		for (var table : new Table[] { new Table(), new Table(" "), new Table("T").setSchemaName(" ") })
			assertThrows(IllegalArgumentException.class, () -> registry.createSqlRequired(table, SqlType.LOCK));
	}
}
