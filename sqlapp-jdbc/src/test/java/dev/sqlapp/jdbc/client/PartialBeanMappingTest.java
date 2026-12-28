/**
 * Copyright (C) 2026-2026 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-jdbc.
 *
 * sqlapp-jdbc is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-jdbc is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-jdbc.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.jdbc.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class PartialBeanMappingTest {
	public static class View {
		public int id = 42;
		private String name = "initial";
		public Integer amount = 7;
		public boolean active = true;
		@DbTransient
		public int setterCalls;

		public void setName(final String value) {
			setterCalls++;
			name = value;
		}
	}

	record Projection(int id, String name) {
	}

	private TestDatabase database;
	private SqlappJdbcClient jdbc;

	@BeforeEach
	void setUp() throws Exception {
		database = TestDatabase.h2();
		jdbc = SqlappJdbcClient.builder(database).build();
	}

	@AfterEach
	void tearDown() throws Exception {
		database.shutdown();
		assertEquals(database.opened.get(), database.closed.get());
	}

	@Test
	void strictIsStillTheDefaultIncludingEmptyResults() {
		assertThrows(ResultMappingException.class, () -> jdbc.sql("SELECT 1 AS id").query(View.class).single());
		assertThrows(ResultMappingException.class,
				() -> jdbc.sql("SELECT 1 AS id WHERE FALSE").query(View.class).list());
		assertThrows(ResultMappingException.class,
				() -> jdbc.sql("SELECT 1 AS id").ignoreMissingProperties(false).query(View.class).single());
	}

	@Test
	void missingPropertiesKeepInitialValuesAndDoNotCallSetters() {
		final View view = jdbc.sql("SELECT 1 AS id").ignoreMissingProperties(true).query(View.class).single();
		assertEquals(1, view.id);
		assertEquals("initial", view.name);
		assertEquals(7, view.amount);
		assertTrue(view.active);
		assertEquals(0, view.setterCalls);
		final View noMatchingColumns = jdbc.sql("SELECT 1 AS unrelated").ignoreMissingProperties(true).query(View.class)
				.single();
		assertEquals(42, noMatchingColumns.id);
		assertEquals("initial", noMatchingColumns.name);
	}

	@Test
	void presentColumnsStillMapThroughSettersAndNullIsAssigned() {
		final View view = jdbc.sql("SELECT 'mapped' AS name, CAST(NULL AS INT) AS amount").ignoreMissingProperties(true)
				.query(View.class).single();
		assertEquals("mapped", view.name);
		assertEquals(1, view.setterCalls);
		assertNull(view.amount);
		assertEquals(42, view.id);
		assertThrows(ResultMappingException.class, () -> jdbc.sql("SELECT CAST(NULL AS INT) AS id")
				.ignoreMissingProperties(true).query(View.class).single());
	}

	@Test
	void frozenQueriesKeepTheirOptionAcrossReuseStreamingAndCountCopies() {
		final SqlStatement statement = jdbc.sql("SELECT 1 AS id").ignoreMissingProperties(true);
		final SqlQuery<View> query = statement.query(View.class);
		statement.ignoreMissingProperties(false);
		assertEquals(1, query.single().id);
		assertEquals(1, query.list().getFirst().id);
		assertEquals(1, query.optional().orElseThrow().id);
		assertEquals(1, query.count());
		assertEquals(1, query.countSql("SELECT 1").single().id);
		assertEquals(1, query.countSql("SELECT 1").count());
		try (var stream = query.stream()) {
			assertEquals(1, stream.findFirst().orElseThrow().id);
		}
		assertThrows(ResultMappingException.class, () -> statement.query(View.class).list());
		final String diagnostics = query.prepare().diagnostics().toString();
		assertTrue(diagnostics.contains("Missing bean properties"), diagnostics);
		assertFalse(diagnostics.contains("Required properties:"), diagnostics);
	}

	@Test
	void explicitMappingsAndExclusionsStillValidate() {
		final View mapped = jdbc.sql("SELECT 9 AS other").ignoreMissingProperties(true).mapColumn("other", "id")
				.query(View.class).single();
		assertEquals(9, mapped.id);
		final View excluded = jdbc.sql("SELECT 'new' AS name").ignoreMissingProperties(true).excludeProperty("name")
				.query(View.class).single();
		assertEquals("initial", excluded.name);
		assertThrows(ResultMappingException.class, () -> jdbc.sql("SELECT 1 AS id").ignoreMissingProperties(true)
				.mapColumn("absent", "name").query(View.class).list());
		assertThrows(ResultMappingException.class, () -> jdbc.sql("SELECT 1 AS id").ignoreMissingProperties(true)
				.mapColumn("id", "typo").query(View.class).list());
		assertThrows(ResultMappingException.class, () -> jdbc.sql("SELECT 1 AS id").ignoreMissingProperties(true)
				.excludeProperty("typo").query(View.class).list());
		assertThrows(ResultMappingException.class,
				() -> jdbc.sql("SELECT 1 AS id, 2 AS ID").ignoreMissingProperties(true).query(View.class).list());
		assertThrows(ResultMappingException.class,
				() -> jdbc.sql("SELECT 1 AS id, 2 AS ID_").ignoreMissingProperties(true).query(View.class).list());
	}

	@Test
	void optionIsRejectedForOtherResultKindsAndWriteOperations() {
		final SqlStatement statement = jdbc.sql("SELECT 1 AS id").ignoreMissingProperties(true);
		assertThrows(IllegalStateException.class, () -> statement.query(Projection.class));
		assertThrows(IllegalStateException.class, () -> statement.query(Integer.class));
		assertThrows(IllegalStateException.class, statement::query);
		assertThrows(IllegalStateException.class, () -> statement.query((rs, row) -> rs.getInt(1)));
		assertThrows(IllegalStateException.class, () -> statement.extract(rs -> null));
		assertThrows(IllegalStateException.class, statement::update);
		assertThrows(IllegalStateException.class, statement::updateAndReturnKeys);
		assertThrows(IllegalStateException.class, () -> statement.batchUpdate(java.util.List.of()));
	}
}
