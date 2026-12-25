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

import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Stream;

import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Configurator;
import org.apache.logging.log4j.core.config.Property;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.jdbc.client.WriteEntities.Employee;
import dev.sqlapp.jdbc.client.WriteEntities.OrderLine;

/** The SQL of failures and the SQL log. */
class SqlDiagnosticsTest {

	private static final String LOGGER = SqlappJdbcClient.class.getName();

	private static final class Messages extends AbstractAppender {
		final List<String> messages = new CopyOnWriteArrayList<>();

		Messages() {
			super("messages", null, null, true, Property.EMPTY_ARRAY);
		}

		@Override
		public void append(final LogEvent event) {
			messages.add(event.getMessage().getFormattedMessage());
		}
	}

	private TestDatabase database;
	private Catalog catalog;
	private SqlappJdbcClient jdbc;
	private Messages log;
	private Level level;

	@BeforeEach
	void setUp() throws Exception {
		database = TestDatabase.h2();
		catalog = WriteFixture.catalog();
		WriteFixture.create(database, SqlappJdbcClient.builder(database).build().dialect(), catalog);
		jdbc = client(false);
		level = LogManager.getLogger(LOGGER).getLevel();
		Configurator.setLevel(LOGGER, Level.DEBUG);
		log = new Messages();
		log.start();
		logger().addAppender(log);
	}

	@AfterEach
	void tearDown() throws Exception {
		logger().removeAppender(log);
		Configurator.setLevel(LOGGER, level);
		database.shutdown();
	}

	private static org.apache.logging.log4j.core.Logger logger() {
		return LoggerContext.getContext(false).getLogger(LOGGER);
	}

	private SqlappJdbcClient client(final boolean values) {
		return SqlappJdbcClient.builder(database).schema(catalog).register(Employee.class, OrderLine.class)
				.logParameterValues(values).build();
	}

	private static void assertSql(final SqlappJdbcException e, final String expected) {
		assertTrue(e.getSql() != null && e.getSql().contains(expected), e.getSql());
		assertFalse(e.getSql().contains("secret"), e.getSql());
		assertTrue(e.getMessage().endsWith("(getSql() returns the SQL)"), e.getMessage());
	}

	// ---- failures
	// ----------------------------------------------------------------

	@Test
	void failedReadsHaveTheSqlButNoValue() {
		final SqlStatement statement = jdbc.sql("SELECT nope FROM \"employee\" WHERE \"name\" = /*name*/'x'")
				.param("name", "secret");
		final SqlQuery<String> query = statement.query(String.class);
		assertSql(assertThrows(SqlappJdbcException.class, query::list), "\"name\" = ?");
		assertSql(assertThrows(SqlappJdbcException.class, query::single), "\"name\" = ?");
		assertSql(assertThrows(SqlappJdbcException.class, query::stream), "\"name\" = ?");
		assertSql(assertThrows(SqlappJdbcException.class, query::count), "COUNT(*)");
	}

	@Test
	void aMessageOfTheClientDoesNotRepeatTheSql() {
		final IncorrectResultSizeException e = assertThrows(IncorrectResultSizeException.class,
				() -> jdbc.sql("SELECT \"name\" FROM \"employee\"").query(String.class).single());
		assertSql(e, "SELECT \"name\"");
		assertFalse(e.getMessage().contains("SELECT"), e.getMessage());
	}

	@Test
	void aFailureWhileStreamingHasTheSql() {
		jdbc.insert(new Employee(null, "E1", null, null, null));
		try (Stream<Integer> rows = jdbc.sql("SELECT \"code\" FROM \"employee\"").query(Integer.class).stream()) {
			assertSql(assertThrows(SqlappJdbcException.class, rows::toList), "SELECT \"code\"");
		}
	}

	@Test
	void failedUpdatesAndCallsHaveTheSql() {
		assertSql(assertThrows(WriteException.class,
				() -> jdbc.sql("UPDATE nope SET a = /*a*/'x'").param("a", "secret").update()), "SET a = ?");
		assertSql(assertThrows(WriteException.class,
				() -> jdbc.call("{call nope(/*a*/'x')}").param("a", "secret").execute()), "nope(?)");
	}

	@Test
	void failedObjectWritesHaveTheSqlOfTheFailedStatement() {
		jdbc.insert(new OrderLine(1, 1, "secret", 1));
		assertSql(assertThrows(WriteException.class, () -> jdbc.insert(new OrderLine(1, 1, "secret", 1))), "INSERT");
		assertSql(
				assertThrows(WriteException.class,
						() -> jdbc.batchInsert(
								List.of(new OrderLine(2, 1, "secret", 1), new OrderLine(2, 1, "secret", 1)))),
				"INSERT");
	}

	@Test
	void aFailureWithoutAStatementHasNoSql() {
		final SqlappJdbcException e = assertThrows(SqlappJdbcException.class,
				() -> jdbc.sql("SELECT /*missing*/0").query(Integer.class).list());
		assertNull(e.getSql());
		assertFalse(e.getMessage().contains("getSql"), e.getMessage());
		assertNull(assertThrows(WriteException.class, () -> jdbc.batchInsert(List.of())).getSql());
		assertEquals(List.of(), log.messages);
	}

	// ---- log
	// ---------------------------------------------------------------------

	private static void runAll(final SqlappJdbcClient client) {
		client.insert(new OrderLine(1, 1, "secret", 1));
		client.batchInsert(List.of(new OrderLine(1, 2, "secret", 1), new OrderLine(1, 3, "secret", 1)));
		client.find(OrderLine.class, Map.of("orderId", 1, "lineNo", 1));
		client.sql("UPDATE \"order_line\" SET \"item\" = /*item*/'x'").param("item", "secret").update();
		final SqlQuery<Integer> query = client.sql("SELECT \"qty\" FROM \"order_line\" WHERE \"item\" = /*item*/'x'")
				.param("item", "secret").query(Integer.class);
		assertEquals(3, query.list().size());
		assertEquals(3, query.count());
		try (Stream<Integer> rows = query.stream()) {
			assertEquals(3, rows.count());
		}
	}

	@Test
	void theLogHasNoValuesByDefault() {
		runAll(jdbc);
		assertEquals(7, log.messages.size(), log.messages.toString());
		assertTrue(log.messages.get(0).startsWith("SQL [insert:"), log.messages.get(0));
		assertTrue(log.messages.get(2).startsWith("SQL [find:"), log.messages.get(2));
		assertEquals("SQL [text]: UPDATE \"order_line\" SET \"item\" = ?", log.messages.get(3).trim());
		assertTrue(log.messages.stream().noneMatch(m -> m.contains("secret")), log.messages.toString());
	}

	@Test
	void valuesAreLoggedOnRequest() {
		runAll(client(true));
		// The batch logs each input.
		assertEquals(8, log.messages.size(), log.messages.toString());
		assertTrue(log.messages.get(4).endsWith("parameters: [item=secret]"), log.messages.get(4));
		assertEquals(7, log.messages.stream().filter(m -> m.contains("secret")).count(), log.messages.toString());
	}

	@Test
	void nothingIsLoggedAboveDebug() {
		Configurator.setLevel(LOGGER, Level.INFO);
		runAll(client(true));
		assertEquals(List.of(), log.messages);
	}

	@Test
	void batchSqlIsLoggedWhenPreparationFails() {
		assertThrows(SqlBatchException.class,
				() -> jdbc.sql("UPDATE missing SET item=/*item*/'x'").batchUpdate(List.of(Map.of("item", "secret"))));
		assertEquals(1, log.messages.size());
		assertTrue(log.messages.getFirst().contains("UPDATE missing SET item = ?"), log.messages.toString());
		assertFalse(log.messages.getFirst().contains("secret"));
	}

	@Test
	void sqlBatchLogsEachRowsValuesWhenRequested() {
		client(true).sql("UPDATE \"order_line\" SET \"item\"=/*item*/'x'")
				.batchUpdate(List.of(Map.of("item", "first"), Map.of("item", "second")));
		assertEquals(2, log.messages.size());
		assertTrue(log.messages.get(0).contains("item=first"), log.messages.toString());
		assertTrue(log.messages.get(1).contains("item=second"), log.messages.toString());
	}
}
