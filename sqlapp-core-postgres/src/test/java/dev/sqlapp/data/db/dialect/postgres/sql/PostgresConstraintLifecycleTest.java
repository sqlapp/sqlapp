package dev.sqlapp.data.db.dialect.postgres.sql;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;
import dev.sqlapp.data.db.dialect.postgres.DialectHolder;
import dev.sqlapp.data.db.sql.SqlFactory;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.*;

class PostgresConstraintLifecycleTest {
	private Table table() {
		Table table = new Table("items");
		table.getColumns().add(new Column("id").setDataType(dev.sqlapp.data.db.datatype.DataType.INT));
		table.getConstraints().add(new CheckConstraint("ck", "id > 0").setEnforced(true).setValidated(true));
		return table;
	}

	private String sql(Table before, Table after) {
		SqlFactory<Table> factory = DialectHolder.postgreSQL180.createSqlFactoryRegistry().getSqlFactory(after, SqlType.ALTER);
		return factory.createDiffSql(before.diff(after)).stream().map(o -> o.getSqlText()).collect(java.util.stream.Collectors.joining(";\n"));
	}

	@Test
	void omittedAxesDoNotRecreateAndDefinitionChangesPreserveOriginalState() throws Exception {
		Table before = table();
		Table after = before.clone();
		after.getConstraints().get("ck").setEnforced(null).setValidated(null);
		assertEquals("", sql(before, after));
		before.getConstraints().get("ck").setEnforced(false).setValidated(false);
		((CheckConstraint) after.getConstraints().get("ck")).setExpression("id > 1");
		String beforeXml = before.asXml(), afterXml = after.asXml();
		String sql = sql(before, after);
		assertTrue(sql.contains("NOT ENFORCED"), sql);
		assertTrue(sql.contains("NOT VALID"), sql);
		assertEquals(beforeXml, before.asXml());
		assertEquals(afterXml, after.asXml());
	}

	@Test
	void validatesFalseAndUnknownWithoutRecreation() {
		for (Boolean value : new Boolean[] { null, false }) {
			Table before = table();
			before.getConstraints().get("ck").setValidated(value);
			Table after = before.clone();
			after.getConstraints().get("ck").setValidated(true);
			String sql = sql(before, after);
			assertTrue(sql.contains("VALIDATE CONSTRAINT ck"), sql);
			assertFalse(sql.contains("DROP"), sql);
		}
	}

	@Test
	void checkEnforcementOn18AndValidationDemotionUseRecreation() {
		Table before = table(), after = before.clone();
		after.getConstraints().get("ck").setEnforced(false).setValidated(null);
		String sql = sql(before, after);
		assertTrue(sql.contains("DROP CONSTRAINT"), sql);
		assertTrue(sql.contains("NOT ENFORCED"), sql);
		after = before.clone();
		after.getConstraints().get("ck").setValidated(false);
		sql = sql(before, after);
		assertTrue(sql.contains("DROP CONSTRAINT"), sql);
		assertTrue(sql.contains("NOT VALID"), sql);
		assertFalse(sql.contains("ALTER CONSTRAINT ck NOT VALID"), sql);
	}

	@Test
	void rejectsExplicitNonEnforcedValidatedPair() {
		Table table = table();
		table.getConstraints().get("ck").setEnforced(false).setValidated(true);
		assertThrows(IllegalArgumentException.class, () -> DialectHolder.postgreSQL180.createSqlFactoryRegistry().createSql(table, SqlType.CREATE));
	}
}
