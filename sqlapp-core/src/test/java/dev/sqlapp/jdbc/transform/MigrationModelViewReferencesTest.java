/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.jdbc.transform;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.Locale;

import org.junit.jupiter.api.Test;

import dev.sqlapp.jdbc.transform.MigrationModelViewReferences.Definition;

class MigrationModelViewReferencesTest {
	private static final Definition ORDERS = new Definition("main", "Orders", null);

	private static boolean mentions(String sql) {
		return MigrationModelViewReferences.mentions(sql, ORDERS, "db", s -> s.toLowerCase(Locale.ROOT));
	}

	@Test
	void findsEveryWayToNameARelation() {
		for (String relation : List.of("orders", "\"ORDERS\"", "`orders`", "[orders]", "'orders'", "main.orders",
				"\"main\".\"orders\"", "[main].[orders]", "db.main.orders", "db.orders", "main /* c */ . orders"))
			assertTrue(mentions("CREATE VIEW v AS SELECT o.id FROM " + relation + " o"), relation);
		assertTrue(mentions("CREATE VIEW v AS SELECT 1 FROM a,orders"));
		assertTrue(mentions("CREATE VIEW v AS SELECT [x IN (SELECT id FROM orders)]"));
	}

	@Test
	void ignoresCommentsOtherSchemasAndQualifiedColumns() {
		for (String sql : List.of("SELECT 1 /* orders */ -- orders\n", "SELECT 1 FROM other.orders",
				"SELECT t.orders FROM t", "SELECT 1 FROM orders_old", "SELECT 'the orders' AS label"))
			assertFalse(mentions(sql), sql);
		assertFalse(mentions(null));
	}

	@Test
	void followsViewsOverViewsNearestFirst() {
		var far = new Definition("main", "far", "CREATE VIEW far AS SELECT * FROM near");
		var near = new Definition("main", "near", "CREATE VIEW near AS SELECT * FROM orders");
		var other = new Definition("main", "other", "CREATE VIEW other AS SELECT 1");
		assertEquals(List.of(near, far), MigrationModelViewReferences.dependents(ORDERS, List.of(far, near, other),
				null, s -> s.toLowerCase(Locale.ROOT)));
	}
}
