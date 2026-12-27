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

	@Test
	void domainChecksUseAlterForValidationAndKeepOmittedAxesOnRecreation() {
		Domain before = new Domain("positive").setDataType(dev.sqlapp.data.db.datatype.DataType.INT);
		before.getChecks().add(new DomainCheckConstraint("ck", "VALUE > 0").setEnforced(true).setValidated(false));
		var registry = DialectHolder.postgreSQL180.createSqlFactoryRegistry();
		var create = registry.createSql(before, SqlType.CREATE);
		assertEquals(2, create.size());
		assertFalse(create.getFirst().getSqlText().contains("NOT VALID"));
		assertTrue(create.getLast().getSqlText().endsWith("CHECK (VALUE > 0) NOT VALID"));
		Domain target = before.clone();
		target.getChecks().get("ck").setEnforced(null).setValidated(null);
		SqlFactory<Domain> factory = registry.getSqlFactory(target, SqlType.ALTER);
		assertTrue(factory.createDiffSql(before.diff(target)).isEmpty());
		target.getChecks().get("ck").setValidated(true);
		var validate = factory.createDiffSql(before.diff(target));
		assertEquals(1, validate.size());
		assertTrue(validate.getFirst().getSqlText().contains("VALIDATE CONSTRAINT ck"));
		target.getChecks().get("ck").setValidated(null).setExpression("VALUE > 1");
		var recreate = factory.createDiffSql(before.diff(target));
		assertEquals(2, recreate.size());
		assertTrue(recreate.getLast().getSqlText().endsWith("CHECK (VALUE > 1) NOT VALID"));
	}

	@Test
	void enforcedOnlyVersionsAndKindsDoNotEmitUnsupportedAlterSyntax() {
		for (int minor : new int[] { 0, 1, 2 }) {
			var registry = dev.sqlapp.data.db.dialect.DialectResolver.getInstance().getDialect("PostgreSQL", 9, minor, null).createSqlFactoryRegistry();
			Table before = table();
			before.getConstraints().get("ck").setEnforced(null).setValidated(null);
			Table after = before.clone();
			after.getConstraints().get("ck").setEnforced(true);
			SqlFactory<Table> factory = registry.getSqlFactory(after, SqlType.ALTER);
			assertTrue(factory.createDiffSql(before.diff(after)).isEmpty());
		}
		Table before = table();
		before.getConstraints().clear();
		before.getConstraints().add(new UniqueConstraint("pk", true, before.getColumns().get("id")));
		Table after = before.clone();
		after.getConstraints().get("pk").setEnforced(true).setValidated(true);
		assertEquals("", sql(before, after));
	}

	@Test
	void unvalidatedNamedNotNullIsAddedAfterTableCreation() {
		Table table = table();
		table.getConstraints().clear();
		table.getConstraints().add(new NotNullConstraint("nn", table.getColumns().get("id"))
				.setEnforced(true).setValidated(false).setNoInherit(true));
		var operations = DialectHolder.postgreSQL180.createSqlFactoryRegistry().createSql(table, SqlType.CREATE);
		assertEquals(2, operations.size());
		assertFalse(operations.getFirst().getSqlText().contains("NOT VALID"));
		assertFalse(operations.getFirst().getSqlText().contains("NOT NULL"));
		assertTrue(operations.getLast().getSqlText().contains("ADD CONSTRAINT nn NOT NULL id NO INHERIT NOT VALID"));
		assertTrue(table.getColumns().get("id").isNotNull());
		assertThrows(UnsupportedOperationException.class, () -> DialectHolder.postgreSQL180.createSqlFactoryRegistry().createSql(table, SqlType.CREATE_TEMPORARY));
	}
}
