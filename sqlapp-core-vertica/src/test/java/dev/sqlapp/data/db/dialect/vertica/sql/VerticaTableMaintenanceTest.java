/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.vertica.sql;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.sql.SqlFactoryRegistry;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.db.sql.TableLockMode;
import dev.sqlapp.data.schemas.Table;

class VerticaTableMaintenanceTest {
	private final SqlFactoryRegistry registry = DialectResolver.getInstance().getDialect("Vertica Database", 25, 1, 0)
			.createSqlFactoryRegistry();

	@Test
	void locksATable() {
		registry.getOptions().setDecorateSchemaName(true);
		var table = new Table("T 1").setSchemaName("S 1");
		assertEquals("LOCK TABLE \"S 1\".\"T 1\" IN EXCLUSIVE MODE", lock(table));
		registry.getTableOptions().setLockMode(t -> TableLockMode.SHARE);
		assertEquals("LOCK TABLE \"S 1\".\"T 1\" IN SHARE MODE", lock(table));
	}

	private String lock(Table table) {
		return registry.createSqlRequired(table, SqlType.LOCK).getFirst().getSqlText().replaceAll("\\s+", " ").trim();
	}

	@Test
	void mergesOrPurgesTheStorage() {
		var table = new Table("T'\"1").setSchemaName("S");
		var factory = (VerticaOptimizeTableFactory) registry.getSqlFactory(table, SqlType.OPTIMIZE);
		factory.getOptions().setDecorateSchemaName(true);
		assertEquals("SELECT DO_TM_TASK('mergeout', '\"S\".\"T''\"\"1\"')",
				factory.createSql(table).getFirst().getSqlText());
		factory.setMode(VerticaOptimizeTableFactory.Mode.PURGE);
		factory.getOptions().setDecorateSchemaName(false);
		assertEquals("SELECT PURGE_TABLE('\"T''\"\"1\"')", factory.createSql(table).getFirst().getSqlText());
	}
}
