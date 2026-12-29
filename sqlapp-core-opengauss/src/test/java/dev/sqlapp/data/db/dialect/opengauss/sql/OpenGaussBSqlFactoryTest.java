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

	private java.util.List<String> alter(final Table original, final Table target) {
		var registry = dialect.createSqlFactoryRegistry();
		registry.getOptions().setDecorateSchemaName(true);
		return registry.createSql(original.diff(target)).stream().map(o -> o.getSqlText().replace("\n", " "))
				.toList();
	}

	@Test
	void changesEnumLabelOrderThroughText() {
		Table original = order();
		Table target = original.clone();
		var labels = target.getColumns().get("e").getValues();
		labels.clear();
		labels.add("'it''s'");
		labels.add("'a'");
		var sql = alter(original, target);
		int text = sql.indexOf("ALTER TABLE s.`Order` MODIFY COLUMN e TEXT");
		int values = sql.indexOf("ALTER TABLE s.`Order` MODIFY COLUMN e ENUM('it''s', 'a') DEFAULT 'a'");
		assertTrue(text >= 0 && values > text, sql.toString());
	}

	@Test
	void changesColumnsWithTheirCompleteMySqlDefinition() {
		Table original = order();
		original.getColumns().get("Name").setNotNull(true).setDefaultValue("'x'").setRemarks("the name");
		Table target = original.clone();
		// ALTER COLUMN ... TYPE would drop NOT NULL and the comment.
		target.getColumns().get("Name").setLength(40L);
		target.getColumns().get("ts").setOnUpdate(null);
		target.getColumns().get("e").getValues().add("'c'");
		target.getColumns().get("u").setNotNull(true).setDefaultValue("0");
		target.getColumns().get("id").setDataType(DataType.BIGINT);
		var sql = alter(original, target);
		assertTrue(sql.contains("ALTER TABLE s.`Order` MODIFY COLUMN `Name` VARCHAR(40) DEFAULT 'x' NOT NULL"
				+ " COMMENT 'the name'"), sql.toString());
		assertTrue(sql.contains("ALTER TABLE s.`Order` MODIFY COLUMN ts DATETIME(3) DEFAULT CURRENT_TIMESTAMP(3)"),
				sql.toString());
		// dolphin cannot cast one anonymous enum type to another.
		int text = sql.indexOf("ALTER TABLE s.`Order` MODIFY COLUMN e TEXT");
		int values = sql.indexOf("ALTER TABLE s.`Order` MODIFY COLUMN e ENUM('a', 'it''s', 'c') DEFAULT 'a'");
		assertTrue(text >= 0 && values > text, sql.toString());
		// Rows are filled with the default before the column becomes NOT NULL.
		int fill = sql.indexOf("UPDATE s.`Order` SET u = 0 WHERE u IS NULL");
		int modify = sql.indexOf("ALTER TABLE s.`Order` MODIFY COLUMN u INT UNSIGNED DEFAULT 0 NOT NULL");
		assertTrue(fill >= 0 && modify > fill, sql.toString());
		assertTrue(sql.contains("ALTER TABLE s.`Order` MODIFY COLUMN id BIGINT AUTO_INCREMENT"), sql.toString());
		assertFalse(sql.stream().anyMatch(s -> s.contains("ALTER COLUMN")), sql.toString());
	}

	@Test
	void addsAColumnInOneStatementAndChangesACommentAlone() {
		Table original = order();
		Table target = original.clone();
		target.getColumns().add("changed_at", c -> c.setDataType(DataType.TIMESTAMP).setLength(3L).setNotNull(true)
				.setDefaultValue("CURRENT_TIMESTAMP(3)").setOnUpdate("CURRENT_TIMESTAMP(3)").setRemarks("when"));
		target.getColumns().get("u").setRemarks("unsigned");
		var sql = alter(original, target);
		assertTrue(sql.contains("ALTER TABLE s.`Order` ADD COLUMN changed_at DATETIME(3) DEFAULT CURRENT_TIMESTAMP(3)"
				+ " NOT NULL ON UPDATE CURRENT_TIMESTAMP(3) COMMENT 'when'"), sql.toString());
		assertTrue(sql.contains("COMMENT ON COLUMN s.`Order`.u IS'unsigned'"), sql.toString());
		assertFalse(sql.stream().anyMatch(s -> s.contains("MODIFY")), sql.toString());
	}
}
