/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.jdbc.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

/** A list without values must not remove its condition from the SQL. */
class EmptyListH2Test {

	private static final String SEARCH = "SELECT id FROM t WHERE flag AND id NOT IN /*ids*/(0) ORDER BY id";

	private TestDatabase database;
	private SqlappJdbcClient jdbc;

	@BeforeEach
	void setUp() throws Exception {
		database = TestDatabase.h2();
		database.execute("CREATE TABLE t (id INT PRIMARY KEY, flag BOOLEAN)",
				"INSERT INTO t VALUES (1, TRUE), (2, TRUE), (3, FALSE)");
		jdbc = SqlappJdbcClient.builder(database).build();
		database.preparedSql.clear();
	}

	@AfterEach
	void tearDown() throws Exception {
		database.shutdown();
	}

	private void rejects(final Executable work) {
		final SqlTemplateException failure = assertThrows(SqlTemplateException.class, work);
		assertTrue(failure.getMessage().contains("List parameter(s) [ids] are empty or null"), failure.getMessage());
		assertTrue(failure.getMissingParameters().isEmpty());
		assertEquals(List.of(), database.preparedSql, "no SQL may run");
	}

	@Test
	void emptyAndNullListsFailInEveryQueryCall() {
		for (final Object ids : Arrays.asList(List.of(), Set.of(), new int[0], null)) {
			final SqlQuery<Integer> query = jdbc.sql(SEARCH).param("ids", ids).query(Integer.class);
			rejects(query::list);
			rejects(query::optional);
			rejects(query::count);
			rejects(query::stream);
			rejects(query::prepare);
			rejects(() -> jdbc.sql(SEARCH.replace("NOT IN", "IN")).param("ids", ids).query(Integer.class).list());
		}
	}

	@Test
	void writesFailBeforeAnyRowChanges() {
		final String delete = "DELETE FROM t WHERE flag AND id NOT IN /*ids*/(0)";
		rejects(() -> jdbc.sql(delete).param("ids", List.of()).update());
		rejects(() -> jdbc.sql(delete).batchUpdate(List.of(Map.of("ids", List.of(1)), Map.of("ids", List.of()))));
		assertEquals(3, jdbc.sql("SELECT id FROM t").query(Integer.class).count());
	}

	@Test
	void listsInsideLoopsAreChecked() {
		final String sql = "SELECT id FROM t WHERE 1 = 0 /*for ids:groups*/ OR id IN /*ids*/(0) /*end*/ ORDER BY id";
		assertEquals(List.of(1, 3), search(sql, "groups", List.of(List.of(1), List.of(3))));
		database.preparedSql.clear();
		rejects(() -> jdbc.sql(sql).param("groups", List.of(List.of(), List.of(3))).query(Integer.class).list());
	}

	@Test
	void guardedAndFilledListsStillWork() {
		final String guarded = "SELECT id FROM t WHERE flag /*if isNotEmpty(ids)*/ AND id IN /*ids*/(0) /*end*/ ORDER BY id";
		assertEquals(List.of(1, 2), search(guarded, "ids", List.of()));
		assertEquals(List.of(1, 2), search(guarded, "ids", null));
		assertEquals(List.of(2), search(guarded, "ids", List.of(2, 3)));
		assertEquals(List.of(2), search(SEARCH, "ids", List.of(1)));
		assertEquals(List.of(2), search(SEARCH, "ids", 1));
		assertEquals(List.of(), search(SEARCH, "ids", Arrays.asList((Integer) null)), "a null element is a value");
	}

	private List<Integer> search(final String sql, final String name, final Object value) {
		return jdbc.sql(sql).param(name, value).query(Integer.class).list();
	}
}
