/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.jdbc.client;

import static org.junit.jupiter.api.Assertions.*;

import java.io.StringReader;
import java.util.HashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;

class NamedParametersTest {

	static class Parent {
		public String inherited = "parent";
		public static String ignored = "static";
	}

	static class Condition extends Parent {
		public String departmentId;
		public String name = "field";

		public String getName() {
			return "getter";
		}

		public boolean isActive() {
			return true;
		}
	}

	record Filter(Integer departmentId) {
	}

	@Test
	void readsNullFieldsInheritedFieldsAndGetters() {
		final var values = NamedParameters.read(new Condition());
		assertTrue(values.containsKey("departmentId"));
		assertNull(values.get("departmentId"));
		assertEquals("parent", values.get("inherited"));
		assertEquals("getter", values.get("name"));
		assertEquals(true, values.get("active"));
		assertFalse(values.containsKey("class"));
		assertFalse(values.containsKey("ignored"));
	}

	@Test
	void rejectsInvalidSourcesAndPropagatesGetterFailure() {
		assertThrows(NullPointerException.class, () -> NamedParameters.read(null));
		assertThrows(IllegalArgumentException.class, () -> NamedParameters.read(Map.of(1, "bad")));
		final var invalid = new HashMap<Object, Object>();
		invalid.put(null, 1);
		assertThrows(IllegalArgumentException.class, () -> NamedParameters.read(invalid));
		assertThrows(IllegalArgumentException.class, () -> NamedParameters.read(new Object()));
		final var cause = new IllegalStateException("getter failed");
		final var error = assertThrows(IllegalArgumentException.class, () -> NamedParameters.read(new Object() {
			public String getValue() {
				throw cause;
			}
		}));
		assertSame(cause, error.getCause());
	}

	@Test
	void querySupportsMapsRecordsAndObjectsWithMissingDistinctFromNull() throws Exception {
		final var database = TestDatabase.h2();
		try {
			database.execute("CREATE TABLE ITEM (ID INT)", "INSERT INTO ITEM VALUES (1), (2)");
			final var jdbc = SqlappJdbcClient.builder(database).build();
			final String sql = "SELECT ID FROM ITEM WHERE 1=1 /*if departmentId != null*/ AND ID=/*departmentId*/0 /*end*/ ORDER BY ID";
			assertEquals(2, jdbc.sql(sql).param(new Condition()).query(Integer.class).list().size());
			final var query = jdbc.sql(sql).param(new Filter(1)).query(Integer.class);
			assertEquals(java.util.List.of(1), query.list());
			assertEquals(1L, query.count());
			final var map = new HashMap<String, Object>();
			map.put("departmentId", null);
			assertEquals(2L, jdbc.sql(sql).param(map).query(Integer.class).count());
			final var condition = new Condition();
			condition.departmentId = "1";
			final var statement = jdbc.sql(sql).param(condition);
			condition.departmentId = "2";
			assertEquals(java.util.List.of(1), statement.query(Integer.class).list());
			final var fromMap = jdbc.sql(sql).param(map);
			map.put("departmentId", 2);
			assertEquals(2L, fromMap.query(Integer.class).count());
			assertEquals(1L, jdbc.sql(sql).params(new Filter(1)).query(Integer.class).count());
			assertEquals(java.util.List.of(2), jdbc.sql(sql).params(Map.of("departmentId", 1)).param("departmentId", 2)
					.query(Integer.class).list());
			final var missing = assertThrows(SqlTemplateException.class,
					() -> jdbc.sql(sql).param(Map.of()).query(Integer.class).list());
			assertEquals(java.util.List.of("departmentId"), missing.getMissingParameters());
			assertThrows(IllegalArgumentException.class,
					() -> jdbc.sql(sql).param(Map.of("departmentId", new StringReader("1"))));
			assertThrows(IllegalArgumentException.class,
					() -> jdbc.call("{call unused()}").param(Map.of("x", new StringReader("1"))));
			assertNotNull(jdbc.call("{call unused()}").param(new Filter(null)).params(Map.of("x", 1)));
		} finally {
			database.shutdown();
		}
	}
}
