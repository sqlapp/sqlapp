package dev.sqlapp.data.db.dialect.test.health;

import static org.junit.jupiter.api.Assertions.*;
import java.util.List;
import org.junit.jupiter.api.Test;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.aurora.mysql.AuroraMySql80;
import dev.sqlapp.data.db.dialect.oceanbase.mysql.OceanBaseMySql43;
import dev.sqlapp.data.db.dialect.tidb.TiDb75;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.*;

class ConstraintLifecycleDialectTest {
	@Test
	void compatibleProductsDoNotSilentlyInheritMySqlNonEnforcedChecks() {
		Table table = new Table("items");
		table.getConstraints().add(new CheckConstraint("ck", "id > 0").setEnforced(false));
		for (Dialect dialect : List.of(new AuroraMySql80(), new OceanBaseMySql43(),
				DialectResolver.getInstance().getDialect("MariaDB", 10, 11, null))) {
			assertFalse(dialect.supportsNonEnforcedConstraint(table.getConstraints().get("ck")), dialect.getClass().getName());
			assertThrows(UnsupportedOperationException.class, () -> dialect.createSqlFactoryRegistry().createSql(table, SqlType.CREATE), dialect.getClass().getName());
		}
	}

	@Test
	void tidbUsesItsOwnNonEnforcedCheckSupport() {
		var table = new Table("items");
		table.getColumns().add("id", c -> c.setDataType(dev.sqlapp.data.db.datatype.DataType.INT));
		table.getConstraints().add(new CheckConstraint("ck", "id > 0").setEnforced(false));
		var dialect = new TiDb75();
		assertTrue(dialect.supportsNonEnforcedConstraint(table.getConstraints().get("ck")));
		assertTrue(dialect.createSqlFactoryRegistry().createSql(table, SqlType.CREATE).getFirst()
				.getSqlText().contains("NOT ENFORCED"));
	}

	private Table check(Boolean enforced, Boolean validated) {
		Table table = new Table("items");
		table.getConstraints().add(new CheckConstraint("ck", "id > 0").setEnforced(enforced).setValidated(validated));
		return table;
	}

	@Test
	void fixedTrueAxesNeedNoSqlButUnknownValidationRemainsUnfulfilled() {
		for (String product : List.of("H2", "HSQL Database Engine", "SQLite", "MySQL", "DB2")) {
			int major = product.equals("MySQL") ? 8 : product.equals("DB2") ? 12 : product.equals("SQLite") ? 3 : 2;
			Dialect dialect = DialectResolver.getInstance().getDialect(product, major, 0, null);
			assertNotNull(dialect, product);
			Table before = check(true, null), after = check(true, true);
			var operations = dialect.createSqlFactoryRegistry().getSqlFactory(after, SqlType.ALTER).createDiffSql(before.diff(after));
			boolean unknown = true;
			assertEquals(unknown ? 1 : 0, operations.size(), product + operations);
			assertTrue(operations.stream().allMatch(op -> op.getSqlType() == SqlType.COMMENT), product);
			if (unknown) {
				assertTrue(operations.getFirst().getSqlText().contains("cannot be guaranteed"));
				var options = dev.sqlapp.data.schemas.diagnostics.DdlRiskOptions.defaults().withDatabase(product, major + ".0");
				var result = dev.sqlapp.data.schemas.diagnostics.DdlRiskAnalyzer.analyze(before, after, options);
				assertTrue(result.evaluations().stream().anyMatch(e -> e.ruleId().equals("DDL013")
						&& e.outcome() == dev.sqlapp.data.diagnostics.RuleOutcome.INDETERMINATE), result.toString());
				assertTrue(result.findings().stream().anyMatch(f -> f.reason().contains("cannot be guaranteed")));
				assertEquals(operations.getFirst().getSqlText(), dialect.createSqlFactoryRegistry().getSqlFactory(after, SqlType.ALTER)
						.createDiffSql(before.diff(after)).getFirst().getSqlText());
			}
			Table uniqueBefore = new Table("items");
			uniqueBefore.getColumns().add(new Column("id").setDataType(dev.sqlapp.data.db.datatype.DataType.INT));
			uniqueBefore.getConstraints().addUniqueConstraint("uq", uniqueBefore.getColumns().get("id"));
			Table uniqueAfter = uniqueBefore.clone();
			uniqueAfter.getConstraints().get("uq").setEnforced(true).setValidated(true);
			// Db2 >=10.5 can change UK enforcement, so only its validation axis is fixed.
			if (product.equals("DB2")) uniqueBefore.getConstraints().get("uq").setEnforced(true);
			assertTrue(dialect.createSqlFactoryRegistry().getSqlFactory(uniqueAfter, SqlType.ALTER)
					.createDiffSql(uniqueBefore.diff(uniqueAfter)).isEmpty(), product);
			assertNull(before.getConstraints().get("ck").getValidated());
			assertEquals(true, after.getConstraints().get("ck").getValidated());
		}
	}

	@Test
	void oracleExplicitAndImplicitWriteRestrictionsRemainInDiagnostics() {
		for (Boolean validated : new Boolean[] { null, true }) {
			Table before = check(true, true), after = check(false, validated);
			var result = dev.sqlapp.data.schemas.diagnostics.DdlRiskAnalyzer.analyze(before, after,
					dev.sqlapp.data.schemas.diagnostics.DdlRiskOptions.defaults().withDatabase("Oracle", "23"));
			assertTrue(result.findings().stream().anyMatch(f -> f.ruleId().equals("DDL012") && f.reason().contains("ORA-25128")));
		}
	}

	@Test
	void unconfirmedStateDoesNotHideARealDefinitionChangeOrPassStrictPolicy() {
		Dialect dialect = DialectResolver.getInstance().getDialect("DB2", 12, 1, null);
		Table before = check(true, null), after = check(true, true);
		((CheckConstraint) after.getConstraints().get("ck")).setExpression("id > 1");
		var operations = dialect.createSqlFactoryRegistry().getSqlFactory(after, SqlType.ALTER).createDiffSql(before.diff(after));
		assertTrue(operations.stream().anyMatch(op -> op.getSqlType() == SqlType.COMMENT));
		assertTrue(operations.stream().anyMatch(op -> op.getSqlText().contains("DROP")));
		assertTrue(operations.stream().anyMatch(op -> op.getSqlText().contains("id > 1")));
		var options = dev.sqlapp.data.schemas.diagnostics.DdlRiskOptions.defaults().withDatabase("DB2", "12.1")
				.withPolicy(new dev.sqlapp.data.diagnostics.DiagnosticPolicy(dev.sqlapp.data.diagnostics.SeverityThreshold.ERROR,
						true, java.util.Map.of(), List.of()));
		var result = dev.sqlapp.data.schemas.diagnostics.DdlRiskAnalyzer.analyze(before, after, options);
		assertFalse(result.policyPassed());
		assertTrue(result.findings().stream().anyMatch(f -> f.ruleId().equals("DDL013")));
	}

	@Test
	void unknownForeignKeyAxesAreWarningsWithoutRecreation() {
		for (String product : List.of("H2", "HSQL Database Engine", "SQLite", "MySQL")) {
			int major = product.equals("MySQL") ? 8 : product.equals("SQLite") ? 3 : 2;
			Dialect dialect = DialectResolver.getInstance().getDialect(product, major, 0, null);
			Table parent = new Table("parent"), before = new Table("items");
			parent.getColumns().add(new Column("id").setDataType(dev.sqlapp.data.db.datatype.DataType.INT));
			before.getColumns().add(new Column("id").setDataType(dev.sqlapp.data.db.datatype.DataType.INT));
			before.getConstraints().addForeignKeyConstraint("fk", before.getColumns().get("id"), parent.getColumns().get("id"));
			Table after = before.clone();
			after.getConstraints().get("fk").setEnforced(true).setValidated(true);
			var operations = dialect.createSqlFactoryRegistry().getSqlFactory(after, SqlType.ALTER).createDiffSql(before.diff(after));
			assertEquals(2, operations.size(), product + operations);
			assertTrue(operations.stream().allMatch(op -> op.getSqlType() == SqlType.COMMENT), product);
		}
	}

	@Test
	void db2ValidationCapabilityUsesThePreservedEnforcementAxis() {
		Dialect dialect = DialectResolver.getInstance().getDialect("DB2", 12, 1, null);
		for (boolean enforced : new boolean[] { true, false }) {
			Table before = new Table("items");
			before.getColumns().add(new Column("id").setDataType(dev.sqlapp.data.db.datatype.DataType.INT));
			before.getConstraints().addUniqueConstraint("uq", before.getColumns().get("id")).setEnforced(enforced);
			Table after = before.clone();
			after.getConstraints().get("uq").setEnforced(null).setValidated(true);
			var operations = dialect.createSqlFactoryRegistry().getSqlFactory(after, SqlType.ALTER).createDiffSql(before.diff(after));
			assertEquals(enforced ? 0 : 1, operations.size());
			assertTrue(operations.stream().allMatch(op -> op.getSqlType() == SqlType.COMMENT));
		}
	}

	@Test
	void omittedOracleAxesWithNoEffectiveChangeDoNotDiagnoseANewWriteRestriction() {
		var result = dev.sqlapp.data.schemas.diagnostics.DdlRiskAnalyzer.analyze(check(false, true), check(null, null),
				dev.sqlapp.data.schemas.diagnostics.DdlRiskOptions.defaults().withDatabase("Oracle", "23"));
		assertTrue(result.findings().stream().noneMatch(f -> f.ruleId().equals("DDL012")));
	}
}
