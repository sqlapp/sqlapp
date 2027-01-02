/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.informix.sql;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.sql.SqlFactoryRegistry;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.db.sql.TableLockMode;
import dev.sqlapp.data.schemas.Partitioning;
import dev.sqlapp.data.schemas.Table;

class InformixTableMaintenanceTest {
	private final SqlFactoryRegistry registry = DialectResolver.getInstance()
			.getDialect("IBM Informix Dynamic Server", 14, 10, 0).createSqlFactoryRegistry();

	private String sql(Table table, SqlType type) {
		return registry.createSqlRequired(table, type).getFirst().getSqlText().replaceAll("\\s+", " ").trim();
	}

	@Test
	void locksATable() {
		registry.getOptions().setDecorateSchemaName(true);
		var table = new Table("T 1").setSchemaName("informix");
		assertEquals("LOCK TABLE \"informix\".\"T 1\" IN EXCLUSIVE MODE", sql(table, SqlType.LOCK));
		registry.getTableOptions().setLockMode(t -> TableLockMode.SHARE);
		assertEquals("LOCK TABLE \"informix\".\"T 1\" IN SHARE MODE", sql(table, SqlType.LOCK));
	}

	@Test
	void rebuildsATableInItsDbspace() {
		registry.getOptions().setDecorateSchemaName(true);
		var table = new Table("T 1").setSchemaName("informix");
		assertThrows(IllegalArgumentException.class, () -> sql(table, SqlType.OPTIMIZE));
		table.setTableSpaceName("rootdbs");
		assertEquals("ALTER FRAGMENT ON TABLE \"informix\".\"T 1\" INIT IN \"rootdbs\"", sql(table, SqlType.OPTIMIZE));
		table.setPartitioning(new Partitioning());
		assertThrows(IllegalArgumentException.class, () -> sql(table, SqlType.OPTIMIZE));
	}
}
