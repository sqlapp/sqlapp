/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.postgres.sql;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.CheckConstraint;

class PostgresNotValidConstraintTest {
	@Test
	void separatesNotValidConstraintsAndCommentsAfterTableCreation() {
		for (int major : new int[] { 11, 15, 18 }) {
			var registry = DialectResolver.getInstance().getDialect("postgres", major, 0, null)
					.createSqlFactoryRegistry();
			var parent = new Table("parent");
			parent.getColumns().add("id", c -> c.setDataType(DataType.INT));
			var child = new Table("child");
			child.getColumns().add("id", c -> c.setDataType(DataType.INT));
			var fk = child.getConstraints().addForeignKeyConstraint("parent_fk", child.getColumns().get("id"),
					parent.getColumns().get("id"));
			var check = new CheckConstraint("positive", "id > 0");
			child.getConstraints().add(check);
			for (var constraint : child.getConstraints()) {
				constraint.setValidated(false);
				constraint.setRemarks("retained");
				assertTrue(registry.createSql(constraint, SqlType.CREATE).get(0).getSqlText().endsWith("NOT VALID"));
			}
			var operations = registry.createSql(child, SqlType.CREATE);
			assertEquals(5, operations.size());
			assertFalse(operations.get(0).getSqlText().contains("CONSTRAINT"));
			assertTrue(operations.get(1).getSqlText().endsWith("NOT VALID"));
			assertTrue(operations.get(2).getSqlText().endsWith("NOT VALID"));
			assertTrue(operations.get(3).getSqlText().startsWith("COMMENT"));
			assertEquals(2, child.getConstraints().size());
			assertEquals(Boolean.FALSE, fk.getValidated());
		}
	}

	@Test
	void respectsVersionBoundariesAndRejectsMalformedFlags() {
		for (int minor : new int[] { 0, 1, 2 }) {
			var registry = DialectResolver.getInstance().getDialect("postgres", 9, minor, null)
					.createSqlFactoryRegistry();
			var parent = new Table("parent");
			parent.getColumns().add("id", c -> c.setDataType(DataType.INT));
			var child = new Table("child");
			child.getColumns().add("id", c -> c.setDataType(DataType.INT));
			var fk = child.getConstraints().addForeignKeyConstraint("fk", child.getColumns().get("id"),
					parent.getColumns().get("id"));
			var check = new CheckConstraint("positive", "id > 0");
			child.getConstraints().add(check);
			fk.setValidated(false);
			if (minor >= 1)
				assertTrue(registry.createSql(fk, SqlType.CREATE).get(0).getSqlText().contains("NOT VALID"));
			else
				assertThrows(UnsupportedOperationException.class, () -> registry.createSql(fk, SqlType.CREATE));
			fk.setValidated(null);
			check.setValidated(false);
			if (minor >= 2)
				assertEquals(2, registry.createSql(child, SqlType.CREATE).size());
			else
				assertThrows(UnsupportedOperationException.class, () -> registry.createSql(child, SqlType.CREATE));
			assertThrows(IllegalArgumentException.class, () -> dev.sqlapp.data.schemas.SchemaProperties.VALIDATED.setValue(check, "invalid"));
			check.setValidated(true);
			assertEquals(1, registry.createSql(child, SqlType.CREATE).size());
		}
	}
}
