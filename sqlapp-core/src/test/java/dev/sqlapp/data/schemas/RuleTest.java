/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.schemas;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.io.StringReader;
import java.util.List;

import org.junit.jupiter.api.Test;

class RuleTest {

	private static Rule rule(Schema schema, String name, String table) {
		Rule rule = new Rule(name).setTableName(table);
		schema.getRules().add(rule);
		return rule.setTableName(table);
	}

	@Test
	void keepsTheNameOfATableViewOrMissingRelation() throws Exception {
		Schema schema = new Schema("app");
		schema.getTables().add(new Table("t"));
		schema.getViews().add(new View("v"));
		assertSame(schema.getTables().get("t"), rule(schema, "r1", "t").getTable());
		assertSame(schema.getViews().get("v"), rule(schema, "r2", "v").getTable());
		rule(schema, "r3", "missing");
		Schema restored = SchemaUtils.readXml(new StringReader(schema.asXml()));
		assertEquals("t", restored.getRules().get("r1").getTableName());
		assertEquals("v", restored.getRules().get("r2").getTableName());
		assertEquals("missing", restored.getRules().get("r3").getTableName());
		assertFalse(schema.asXml().contains("specificName"));
	}

	@Test
	void rulesWithOneNameOnTwoTablesStayApart() throws Exception {
		Schema schema = new Schema("app");
		rule(schema, "r", "a");
		Rule second = rule(schema, "r", "b");
		Rule search = new Rule("r").setTableName("b");
		assertSame(second, schema.getRules().find(search));
		assertNull(schema.getRules().find(new Rule("r").setTableName("c")));
		Schema restored = SchemaUtils.readXml(new StringReader(schema.asXml()));
		for (Schema copy : List.of(schema.clone(), restored)) {
			assertEquals(List.of("a", "b"), copy.getRules().stream().map(Rule::getTableName).toList());
		}
		Schema oneRule = new Schema("app");
		rule(oneRule, "r", "b");
		var diff = schema.getRules().diff(oneRule.getRules()).getList(State.Deleted);
		assertEquals(1, diff.size());
		assertEquals("a", ((Rule) diff.getFirst().getOriginal()).getTableName());
	}
}
