/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.postgres.sql;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.sql.SqlFactoryRegistry;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Rule;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.View;

class PostgresRuleFactoryTest {

	private final SqlFactoryRegistry registry = DialectResolver.getInstance().getDialect("PostgreSQL", 18, 0, null)
			.createSqlFactoryRegistry();

	private static Rule rule(String action) {
		Rule rule = new Rule("audit it");
		rule.setSchemaName("app");
		rule.setTableName("items");
		rule.setDefinition("CREATE RULE \"audit it\" AS\n    ON INSERT TO app.items DO " + action + ";");
		return rule;
	}

	private static List<String> sql(List<SqlOperation> operations) {
		return operations.stream().map(SqlOperation::getSqlText).toList();
	}

	@Test
	void createsTheRuleWithItsStateAndComment() {
		Rule rule = rule("NOTHING");
		rule.setRemarks("it's a rule");
		rule.getSpecifics().put(PostgresCreateRuleFactory.ENABLED_KEY, "D");
		registry.getOptions().setDecorateSchemaName(true);
		assertEquals(
				List.of("CREATE RULE \"audit it\" AS\n    ON INSERT TO app.items DO NOTHING",
						"ALTER TABLE \"app\".\"items\" DISABLE RULE \"audit it\"",
						"COMMENT ON RULE \"audit it\" ON \"app\".\"items\" IS 'it''s a rule'"),
				sql(registry.createSql(rule, SqlType.CREATE)).stream().map(s -> s.replace("\r\n", "\n")).toList());
	}

	@Test
	void dropNamesTheTable() {
		registry.getOptions().setDecorateSchemaName(true);
		assertEquals(List.of("DROP RULE \"audit it\" ON \"app\".\"items\""),
				sql(registry.createSql(rule("NOTHING"), SqlType.DROP)));
	}

	@Test
	void rejectsIncompleteRules() {
		Rule noDefinition = new Rule("r").setTableName("items");
		assertThrows(IllegalArgumentException.class, () -> registry.createSql(noDefinition, SqlType.CREATE));
		Rule noTable = new Rule("r");
		assertThrows(IllegalArgumentException.class, () -> registry.createSql(noTable, SqlType.DROP));
	}

	@Test
	void changedRuleIsReplacedAndNewRuleFollowsNewView() {
		Schema original = new Schema("app");
		original.getRules().add(rule("NOTHING"));
		Schema target = new Schema("app");
		target.getRules().add(rule("ALSO SELECT 1"));
		View view = new View("v");
		view.setStatement("SELECT 1 AS id");
		target.getViews().add(view);
		List<String> sql = sql(registry.createSql(original.diff(target)));
		int drop = index(sql, "DROP RULE");
		int createView = index(sql, "VIEW");
		int create = index(sql, "CREATE RULE");
		assertTrue(drop >= 0 && drop < createView && createView < create, sql.toString());
	}

	@Test
	void unchangedRuleOfARecreatedViewIsCreatedAgain() {
		Schema original = new Schema("app");
		Schema target = new Schema("app");
		for (Schema schema : List.of(original, target)) {
			for (String name : List.of("items", "untouched")) {
				View view = new View(name);
				view.setStatement(schema == target && "items".equals(name) ? "SELECT 2 AS id" : "SELECT 1 AS id");
				schema.getViews().add(view);
				Rule rule = rule("NOTHING");
				rule.setTableName(name);
				schema.getRules().add(rule);
			}
		}
		registry.getOptions().setDecorateSchemaName(true);
		List<String> sql = sql(registry.createSql(original.diff(target)));
		assertEquals(1, sql.stream().filter(s -> s.contains("CREATE RULE")).count(), sql.toString());
		assertTrue(index(sql, "DROP VIEW") < index(sql, "CREATE RULE"), sql.toString());
	}

	@Test
	void rulesWithOneNameOnTwoTablesAreComparedByTable() {
		Schema original = new Schema("app");
		Schema target = new Schema("app");
		for (Schema schema : List.of(original, target)) {
			for (String table : List.of("items", "other")) {
				Rule rule = rule("NOTHING");
				rule.setTableName(table);
				if (schema == target && "items".equals(table)) {
					rule.setDefinition("CREATE RULE changed");
				}
				schema.getRules().add(rule);
			}
		}
		registry.getOptions().setDecorateSchemaName(true);
		assertEquals(List.of("DROP RULE \"audit it\" ON \"app\".\"items\"", "CREATE RULE changed"),
				sql(registry.createSql(original.diff(target))));
	}

	private static int index(List<String> sql, String text) {
		for (int i = 0; i < sql.size(); i++) {
			if (sql.get(i).contains(text)) {
				return i;
			}
		}
		return -1;
	}
}
