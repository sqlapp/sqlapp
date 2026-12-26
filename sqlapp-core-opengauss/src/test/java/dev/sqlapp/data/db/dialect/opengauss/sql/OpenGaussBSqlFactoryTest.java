/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.opengauss.sql;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.opengauss.OpenGaussB;
import dev.sqlapp.data.db.dialect.opengauss.OpenGaussSqlCompatibility;
import dev.sqlapp.data.db.dialect.opengauss.resolver.OpenGaussDialectResolver;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Table;

/** DDL of an openGauss {@code B} database, which dolphin reads as MySQL does. */
class OpenGaussBSqlFactoryTest {
	private final OpenGaussB dialect = (OpenGaussB) OpenGaussDialectResolver.dialect(7, 0, 0,
			OpenGaussSqlCompatibility.B);

	private String create(final Object object) {
		var registry = dialect.createSqlFactoryRegistry();
		registry.getOptions().setDecorateSchemaName(true);
		return registry.createSql(object, SqlType.CREATE).get(0).getSqlText();
	}

	private Table order() {
		Table table = new Table("Order").setSchemaName("s");
		table.getColumns().add("id", c -> c.setDataType(DataType.INT).setNotNull(true).setIdentity(true));
		table.getColumns().add("Name", c -> c.setDataType(DataType.VARCHAR).setLength(20L));
		table.getColumns().add("ts", c -> c.setDataType(DataType.TIMESTAMP).setLength(3L)
				.setDefaultValue("CURRENT_TIMESTAMP(3)").setOnUpdate("CURRENT_TIMESTAMP(3)"));
		table.getColumns().add("e", c -> {
			c.setDataType(DataType.ENUM).setDefaultValue("'a'");
			// The values as the reader keeps them, quoted.
			c.getValues().add("'a'");
			c.getValues().add("'it''s'");
		});
		table.getColumns().add("u", c -> c.setDataType(DataType.UINT));
		return table;
	}

	@Test
	void writesMySqlColumnsWithAutoIncrementAndOnUpdate() {
		String sql = create(order());
		assertTrue(sql.startsWith("CREATE TABLE s.`Order`"), sql);
		// AUTO_INCREMENT implies NOT NULL, as serial does in the PostgreSQL builder.
		assertTrue(sql.contains("id INT AUTO_INCREMENT"), sql);
		assertFalse(sql.toLowerCase(java.util.Locale.ROOT).contains("serial"), sql);
		assertTrue(sql.contains("`Name` VARCHAR(20)"), sql);
		assertTrue(sql.contains("ts DATETIME(3) DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3)"), sql);
		assertTrue(sql.contains("e ENUM('a', 'it''s') DEFAULT 'a'"), sql);
		assertTrue(sql.contains("u INT UNSIGNED"), sql);
	}

	@Test
	void leavesOutTheConstraintNamesThatTheServerMade() {
		Table order = order();
		order.setPrimaryKey("Order_pkey", order.getColumns().get("id"));
		order.getConstraints().addUniqueConstraint("uk_name", order.getColumns().get("Name"));
		order.getConstraints().addCheckConstraint("Order_u_check", "u > 0");
		String sql = create(order);
		// dolphin would write a given Order_pkey as order_pkey; left out, the server makes Order_pkey again.
		assertFalse(sql.contains("Order_pkey"), sql);
		assertTrue(sql.contains(", PRIMARY KEY ( id )"), sql);
		assertFalse(sql.contains("Order_u_check"), sql);
		assertTrue(sql.contains(", CHECK (u > 0 )"), sql);
		assertTrue(sql.contains("CONSTRAINT uk_name UNIQUE ( `Name` )"), sql);
		assertTrue(OpenGaussB.isServerGeneratedName("Order_pkey"));
		assertFalse(OpenGaussB.isServerGeneratedName("uk_name"));
		assertFalse(OpenGaussB.isServerGeneratedName(null));
	}

	@Test
	void keepsServerGeneratedNamesInOtherModes() {
		var pg = OpenGaussDialectResolver.dialect(7, 0, 0, OpenGaussSqlCompatibility.PG);
		Table table = new Table("Order").setSchemaName("s");
		table.getColumns().add("id", c -> c.setDataType(DataType.INT).setNotNull(true));
		table.setPrimaryKey("Order_pkey", table.getColumns().get("id"));
		var registry = pg.createSqlFactoryRegistry();
		String sql = registry.createSql(table, SqlType.CREATE).get(0).getSqlText();
		assertTrue(sql.contains("CONSTRAINT \"Order_pkey\" PRIMARY KEY"), sql);
	}
}
