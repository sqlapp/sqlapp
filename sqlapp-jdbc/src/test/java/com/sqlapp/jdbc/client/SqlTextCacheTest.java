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

package com.sqlapp.jdbc.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.sqlapp.jdbc.sql.node.SqlNode;

class SqlTextCacheTest {

	private static final String SEARCH = """
			SELECT id FROM t WHERE 1 = 1
			/*if min != null*/
			  AND id >= /*min*/0
			/*end*/
			/*if isNotEmpty(ids)*/
			  AND id IN /*ids*/(0)
			/*end*/
			ORDER BY id
			""";

	private TestDatabase database;
	private SqlappJdbcClient jdbc;

	@BeforeEach
	void setUp() throws Exception {
		database = TestDatabase.h2();
		database.execute("CREATE TABLE t (id INT PRIMARY KEY)", "INSERT INTO t VALUES (1), (2), (3)");
		jdbc = SqlappJdbcClient.builder(database).build();
	}

	@AfterEach
	void tearDown() throws Exception {
		database.shutdown();
	}

	private static List<Integer> search(final SqlappJdbcClient client, final Integer min, final List<Integer> ids) {
		return client.sql(SEARCH).param("min", min).param("ids", ids).query(Integer.class).list();
	}

	// ---- cache -----------------------------------------------------------------

	@Test
	void dropsTheLeastRecentlyUsedText() {
		final SqlTextCache cache = new SqlTextCache(2);
		final AtomicInteger parses = new AtomicInteger();
		final SqlNode a = get(cache, "a", parses);
		get(cache, "b", parses);
		assertSame(a, get(cache, "a", parses));
		get(cache, "c", parses);
		assertEquals(3, parses.get());
		assertEquals(2, cache.size());
		assertSame(a, get(cache, "a", parses));
		assertEquals(3, parses.get());
		get(cache, "b", parses);
		assertEquals(4, parses.get());
	}

	private static SqlNode get(final SqlTextCache cache, final String text, final AtomicInteger parses) {
		return cache.get(text, null, () -> {
			parses.incrementAndGet();
			return new SqlNode(text);
		});
	}

	@Test
	void failedParseIsNotCached() {
		final SqlTextCache cache = new SqlTextCache(2);
		assertThrows(IllegalStateException.class, () -> cache.get("a", null, () -> {
			throw new IllegalStateException("parse");
		}));
		assertEquals(0, cache.size());
		final SqlNode node = new SqlNode("a");
		assertSame(node, cache.get("a", null, () -> node));
	}

	// ---- client ----------------------------------------------------------------

	@Test
	void separateStatementsShareTheParsedTextButNotParameters() {
		assertEquals(List.of(2, 3), search(jdbc, 2, null));
		assertEquals(1, jdbc.textNodes.size());
		final SqlNode node = jdbc.textNode(SEARCH, jdbc.dialect());
		assertEquals(List.of(1, 3), search(jdbc, null, List.of(1, 3)));
		assertEquals(List.of(1, 2, 3), search(jdbc, null, null));
		assertEquals(List.of(3), search(jdbc, 3, List.of(1, 2, 3)));
		assertSame(node, jdbc.textNode(SEARCH, jdbc.dialect()));
		assertEquals(1, jdbc.textNodes.size());
		// The shared template does not hide a parameter that this statement lacks.
		assertThrows(SqlTemplateException.class,
				() -> jdbc.sql(SEARCH).param("ids", null).query(Integer.class).list());
	}

	@Test
	void explicitCountTextIsCached() {
		for (int i = 0; i < 2; i++) {
			assertEquals(3, jdbc.sql("SELECT id FROM t").query(Integer.class).countSql("SELECT COUNT(id) FROM t")
					.count());
			assertEquals(1, jdbc.textNodes.size());
		}
	}

	@Test
	void automaticCountDoesNotChangeTheCachedSearch() {
		final SqlQuery<Integer> query = jdbc.sql(SEARCH).param("min", 2).param("ids", null).query(Integer.class);
		assertEquals(2, query.count());
		assertEquals(List.of(2, 3), query.list());
		assertEquals(List.of(2, 3), search(jdbc, 2, null));
	}

	@Test
	void sizeIsConfigurable() {
		final SqlappJdbcClient small = SqlappJdbcClient.builder(database).sqlTextCacheSize(2).build();
		for (int i = 1; i <= 3; i++) {
			assertEquals(i, small.sql("SELECT " + i).query(Integer.class).single());
		}
		assertEquals(2, small.textNodes.size());

		final SqlappJdbcClient disabled = SqlappJdbcClient.builder(database).sqlTextCacheSize(0).build();
		assertEquals(List.of(2, 3), search(disabled, 2, null));
		assertEquals(0, disabled.textNodes.size());
		assertNotSame(disabled.textNode(SEARCH, disabled.dialect()), disabled.textNode(SEARCH, disabled.dialect()));

		assertThrows(IllegalArgumentException.class, () -> SqlappJdbcClient.builder(database).sqlTextCacheSize(-1));
	}

	@Test
	void concurrentStatementsKeepTheirOwnSqlAndValues() throws Exception {
		jdbc.dialect();
		final int threads = 8;
		final CountDownLatch start = new CountDownLatch(1);
		try (var executor = Executors.newFixedThreadPool(threads)) {
			final List<Future<?>> results = new ArrayList<>();
			for (int t = 0; t < threads; t++) {
				final int thread = t;
				results.add(executor.submit(() -> {
					start.await();
					for (int i = 0; i < 200; i++) {
						final Integer min = i % 2 == 0 ? null : thread * 1000 + i;
						final List<Integer> ids = Collections.nCopies(thread + 1, thread);
						final PreparedSql prepared = jdbc.sql(SEARCH).param("min", min).param("ids", ids)
								.query(Integer.class).prepare(true);
						final List<String> expected = new ArrayList<>();
						if (min != null) {
							expected.add(min.toString());
						}
						ids.forEach(id -> expected.add(id.toString()));
						assertEquals(expected, prepared.binds().stream().map(PreparedBind::value).toList());
						assertEquals(expected.size(), prepared.sql().chars().filter(c -> c == '?').count());
					}
					return null;
				}));
			}
			start.countDown();
			for (final Future<?> result : results) {
				result.get();
			}
		}
		assertEquals(1, jdbc.textNodes.size());
	}
}
