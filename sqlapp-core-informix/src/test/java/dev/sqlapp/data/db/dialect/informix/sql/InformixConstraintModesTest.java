/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.informix.sql;

import static org.junit.jupiter.api.Assertions.*;
import java.io.StringReader;
import org.junit.jupiter.api.Test;
import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.informix.DialectHolder;
import dev.sqlapp.data.db.dialect.informix.util.InformixConstraintModes;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.CheckConstraint;
import dev.sqlapp.data.schemas.SchemaUtils;
import dev.sqlapp.data.schemas.Table;

class InformixConstraintModesTest {
	private String sql(Object object) {
		return DialectHolder.defaultDialect.createSqlFactoryRegistry().createSql(object, SqlType.CREATE).get(0)
				.getSqlText();
	}

	@Test
	void preservesDisabledPrimaryUniqueCheckAndForeignKeysInCreateAndAlter() throws Exception {
		final Table table = new Table("items");
		table.getColumns().add("id", c -> c.setDataType(DataType.INT));
		table.getColumns().add("value", c -> c.setDataType(DataType.INT));
		table.setPrimaryKey("items_pk", table.getColumns().get("id"));
		table.getConstraints().getPrimaryKeyConstraint().setEnforced(false);
		final var unique = new dev.sqlapp.data.schemas.UniqueConstraint("items_uq", false);
		unique.getColumns().add(table.getColumns().get("value"));
		unique.setEnforced(false);
		table.getConstraints().add(unique);
		final var check = new CheckConstraint("items_ck", "value>0");
		check.setEnforced(false);
		table.getConstraints().add(check);
		final Table restored = SchemaUtils.readXml(new StringReader(table.asXml()));
		final String create = sql(restored).replace("\"", "");
		for (String name : java.util.List.of("items_pk", "items_uq", "items_ck"))
			assertTrue(create.contains("CONSTRAINT " + name + " DISABLED"), create);
		assertTrue(sql(restored.getConstraints().get("items_ck")).contains("DISABLED"));
		assertTrue(sql(restored.getConstraints().get("items_uq")).contains("DISABLED"));
		final Table child = new Table("child");
		child.getColumns().add("id", c -> c.setDataType(DataType.INT));
		child.getConstraints()
				.addForeignKeyConstraint("child_fk", child.getColumns().get("id"), restored.getColumns().get("id"))
				.setEnforced(false);
		assertTrue(
				sql(child.getConstraints().get("child_fk")).replace("\"", "").contains("CONSTRAINT child_fk DISABLED"));
	}

	@Test
	void retainsFilteringModesThroughXml() throws Exception {
		for (String state : java.util.List.of("E", "D", "F", "G")) {
			final Table table = new Table("items");
			table.getColumns().add("value", c -> c.setDataType(DataType.INT));
			final var check = new CheckConstraint("ck", "value>0");
			InformixConstraintModes.apply(check, state);
			table.getConstraints().add(check);
			final Table restored = SchemaUtils.readXml(new StringReader(table.asXml()));
			assertEquals(!"D".equals(state), restored.getConstraints().get("ck").getEnforced());
			if (!"E".equals(state))
				assertTrue(sql(restored).contains(InformixConstraintModes.decode(state)));
		}
	}

	@Test
	void preservesNamedDisabledNotNullOnNullableColumns() throws Exception {
		final Table table = new Table("items");
		table.getColumns().add("value", c -> {
			c.setDataType(DataType.INT).setNullable(true);
			c.getSpecifics().put(InformixConstraintModes.NOT_NULL_NAME, "quoted\"nn");
			c.getSpecifics().put(InformixConstraintModes.NOT_NULL_OWNER, "other");
			c.getSpecifics().put(InformixConstraintModes.NOT_NULL_MODE, "DISABLED");
		});
		final Table restored = SchemaUtils.readXml(new StringReader(table.asXml()));
		assertFalse(restored.getColumns().get(0).isNotNull());
		assertTrue(sql(restored).contains("NOT NULL CONSTRAINT \"other\".\"quoted\"\"nn\" DISABLED"), sql(restored));
		final var constraint = new dev.sqlapp.data.schemas.NotNullConstraint("named_nn");
		constraint.setEnforced(false);
		constraint.setColumn(restored.getColumns().get(0));
		constraint.getSpecifics().put(dev.sqlapp.data.db.dialect.informix.Informix.OBJECT_OWNER, "other");
		restored.getConstraints().add(constraint);
		final Table canonical = SchemaUtils.readXml(new StringReader(restored.asXml()));
		assertFalse(canonical.getColumns().get(0).isNotNull());
		assertTrue(sql(canonical).contains("NOT NULL CONSTRAINT \"other\".\"named_nn\" DISABLED"), sql(canonical));
	}

	@Test
	void createsStandaloneNotNullWithCompleteColumnDefinition() {
		final Table table = new Table("items");
		table.getColumns().add("value", c -> c.setDataType(DataType.INT).setDefaultValue("42"));
		final var constraint = new dev.sqlapp.data.schemas.NotNullConstraint("nn");
		constraint.setEnforced(false);
		constraint.setColumn(table.getColumns().get(0));
		table.getConstraints().add(constraint);
		assertEquals("ALTER TABLE items MODIFY ( value INTEGER DEFAULT 42 NOT NULL CONSTRAINT nn DISABLED)",
				sql(constraint).replace("\"", ""));
		assertThrows(IllegalArgumentException.class,
				() -> sql(new dev.sqlapp.data.schemas.NotNullConstraint("unresolved")));
	}

	@Test
	void rejectsUnknownAndContradictoryModes() {
		final var check = new CheckConstraint("ck", "value>0");
		assertThrows(IllegalStateException.class, () -> InformixConstraintModes.apply(check, "?"));
		check.getSpecifics().put(InformixConstraintModes.MODE, "invalid");
		assertThrows(IllegalArgumentException.class, () -> InformixConstraintModes.sql(check));
		InformixConstraintModes.apply(check, "F");
		check.setEnforced(false);
		assertThrows(IllegalArgumentException.class, () -> InformixConstraintModes.sql(check));
		assertEquals("ENABLED", InformixConstraintModes.decode(null));
	}
}
