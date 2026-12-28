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
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.CallableStatement;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.Dialect;

/** Simulated JDBC result protocols, backed by real owned H2 connections. */
class SqlCallStreamingTest {
	private TestDatabase database;
	private Dialect dialect;

	@BeforeEach
	void setUp() throws Exception {
		database = TestDatabase.h2();
		dialect = SqlappJdbcClient.builder(database).build().dialect();
		database.events.clear();
	}

	@AfterEach
	void tearDown() throws Exception {
		database.shutdown();
		assertEquals(database.opened.get(), database.closed.get());
	}

	private SqlappJdbcClient client(final Call call) {
		final ConnectionProvider provider = () -> {
			final Connection connection = database.getConnection();
			final Connection wrapped = (Connection) Proxy.newProxyInstance(getClass().getClassLoader(),
					new Class<?>[] { Connection.class }, (proxy, method, args) -> {
						if (method.getName().equals("prepareCall")) {
							return call.statement();
						}
						try {
							return method.invoke(connection, args);
						} catch (final InvocationTargetException e) {
							throw e.getCause();
						}
					});
			return new ConnectionProvider.ConnectionLease() {
				@Override
				public Connection connection() {
					return wrapped;
				}

				@Override
				public boolean ownsTransaction() {
					return true;
				}

				@Override
				public void release() throws SQLException {
					wrapped.close();
				}
			};
		};
		return SqlappJdbcClient.builder(provider).dialect(dialect).build();
	}

	private static final class Rows {
		final int size;
		final AtomicInteger consumed;
		int position;
		int fetchSize;
		boolean closed;
		SQLException closeFailure;

		Rows(final int size, final AtomicInteger consumed) {
			this.size = size;
			this.consumed = consumed;
		}

		ResultSet resultSet() {
			return (ResultSet) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] { ResultSet.class },
					(proxy, method, args) -> switch (method.getName()) {
					case "next" -> {
						assertFalse(closed);
						if (consumed != null) {
							assertEquals(Math.min(position, size), consumed.get(),
									"callback must run before advancing again");
						}
						yield ++position <= size;
					}
					case "getInt" -> position;
					case "setFetchSize" -> {
						fetchSize = (int) args[0];
						yield null;
					}
					case "close" -> {
						closed = true;
						if (closeFailure != null) {
							throw closeFailure;
						}
						yield null;
					}
					case "isClosed" -> closed;
					case "wasNull" -> false;
					default -> throw new AssertionError("Unexpected result access: " + method.getName());
					});
		}
	}

	private static final class Call {
		final List<Object> results;
		final Map<Integer, Object> outputs;
		final List<String> events = new ArrayList<>();
		int index;
		boolean closed;
		SQLException advanceFailure;

		Call(final List<Object> results, final Map<Integer, Object> outputs) {
			this.results = results;
			this.outputs = outputs;
		}

		CallableStatement statement() {
			return (CallableStatement) Proxy.newProxyInstance(getClass().getClassLoader(),
					new Class<?>[] { CallableStatement.class }, (proxy, method, args) -> switch (method.getName()) {
					case "execute" -> {
						events.add("execute");
						yield current() instanceof ResultSet;
					}
					case "getResultSet" -> current();
					case "getLargeUpdateCount" -> current() instanceof Long count ? count : -1L;
					case "getMoreResults" -> {
						if (advanceFailure != null) {
							throw advanceFailure;
						}
						index++;
						yield current() instanceof ResultSet;
					}
					case "getObject" -> {
						assertTrue(index >= results.size(), "outputs must follow normal results");
						events.add("output:" + args[0]);
						yield outputs.get(args[0]);
					}
					case "wasNull" -> false;
					case "setFetchSize", "setQueryTimeout" -> {
						events.add(method.getName() + ":" + args[0]);
						yield null;
					}
					case "registerOutParameter" -> null;
					case "close" -> {
						closed = true;
						yield null;
					}
					default -> throw new AssertionError("Unexpected statement access: " + method.getName());
					});
		}

		private Object current() {
			return index < results.size() ? results.get(index) : null;
		}
	}

	@Test
	void largeOutCursorIsProcessedBeforeAdvancingAndRowsAreNotRetained() {
		final AtomicInteger consumed = new AtomicInteger();
		final Rows rows = new Rows(100_000, consumed);
		final Call call = new Call(List.of(), Map.of(1, rows.resultSet(), 2, 42));
		final SqlCallResult result = client(call).call("{call f(/*rows*/?, /*total*/0)}")
				.outCursor("rows", (rs, number) -> {
					assertEquals(number + 1, rs.getInt(1));
					return rs.getInt(1);
				}, value -> assertEquals(value.intValue(), consumed.incrementAndGet())).outParam("total", DataType.INT)
				.fetchSize(37).queryTimeout(5).execute();
		assertEquals(100_000, consumed.get());
		assertTrue(rows.closed);
		assertEquals(37, rows.fetchSize);
		assertTrue(call.closed);
		assertEquals(List.of("setFetchSize:37", "setQueryTimeout:5", "execute", "output:1", "output:2"), call.events);
		assertEquals(42, result.get("total", int.class));
		assertEquals(Set.of("rows"), result.processedCursors());
		assertThrows(IllegalStateException.class, () -> result.cursor("rows", Integer.class));
		assertThrows(UnsupportedOperationException.class, () -> result.processedCursors().clear());
		assertTrue(database.events.contains("commit"));
	}

	@Test
	void normalResultsUpdateCountsAndOutputsKeepTheirOrder() {
		final AtomicInteger consumed = new AtomicInteger();
		final Rows first = new Rows(3, consumed);
		final Rows cursor = new Rows(4, null);
		final Call call = new Call(List.of(first.resultSet(), 7L), Map.of(1, 9, 2, cursor.resultSet()));
		final SqlCallResult result = client(call).call("{call f(/*total*/0, /*cursor*/?)}")
				.resultSet((rs, number) -> rs.getInt(1), row -> consumed.incrementAndGet())
				.outParam("total", DataType.INT).outCursor("cursor", rs -> {
					assertTrue(first.closed);
					assertTrue(rs.next());
				}).execute();
		assertEquals(3, consumed.get());
		assertEquals(1, cursor.position, "raw handlers may return early");
		assertTrue(first.closed && cursor.closed);
		assertEquals(Set.of(0), result.processedResultSets());
		assertEquals(Set.of("cursor"), result.processedCursors());
		assertEquals(List.of(7L), result.updateCounts());
		assertEquals(9, result.get("total", int.class));
	}

	@Test
	void resultFailureClosesCursorAndStatementAndRollsBack() {
		final Rows rows = new Rows(3, null);
		rows.closeFailure = new SQLException("close failed");
		final Call call = new Call(List.of(rows.resultSet()), Map.of());
		final SQLException primary = new SQLException("processing failed");
		final WriteException failure = assertThrows(WriteException.class,
				() -> client(call).call("{call f()}").resultSet(rs -> {
					assertTrue(rs.next());
					throw primary;
				}).execute());
		assertSame(primary, failure.getCause());
		assertSame(rows.closeFailure, primary.getSuppressed()[0]);
		assertTrue(rows.closed && call.closed);
		assertTrue(database.events.contains("rollback"));
		assertTrue(failure.getSql().contains("f()"));
	}

	@Test
	void emptyOutCursorInvokesHandlerAndMissingCursorFails() {
		final Rows rows = new Rows(0, null);
		final Call call = new Call(List.of(), Map.of(1, rows.resultSet()));
		final AtomicInteger invoked = new AtomicInteger();
		client(call).call("{call f(/*rows*/?)}").outCursor("rows", rs -> {
			invoked.incrementAndGet();
			assertFalse(rs.next());
		}).execute();
		assertEquals(1, invoked.get());
		assertTrue(rows.closed);
		final Call missing = new Call(List.of(), Map.of(1, "not a cursor"));
		assertThrows(ResultMappingException.class,
				() -> client(missing).call("{call f(/*rows*/?)}").outCursor("rows", rs -> {
					throw new AssertionError("not called");
				}).execute());
		assertTrue(missing.closed);
	}

	@Test
	void undisclosedResultsAreClosedWithoutReadingAndAdvanceFailuresPropagate() {
		final Rows rows = new Rows(3, null);
		final Call call = new Call(List.of(rows.resultSet()), Map.of());
		assertEquals(1, client(call).call("{call f()}").execute().undeclaredResultSets());
		assertTrue(rows.closed);
		assertEquals(0, rows.position);
		final Call failing = new Call(List.of(1L), Map.of());
		failing.advanceFailure = new SQLException("advance failed");
		final WriteException failure = assertThrows(WriteException.class,
				() -> client(failing).call("{call f()}").execute());
		assertSame(failing.advanceFailure, failure.getCause());
		assertTrue(failing.closed);
	}

	@Test
	void typedOutCursorMapsScalarsAndCanBeMixedWithCollectedCursors() throws Exception {
		try (Connection connection = database.rawConnection();
				var first = connection.createStatement();
				var second = connection.createStatement()) {
			final ResultSet streamed = first.executeQuery("SELECT X FROM SYSTEM_RANGE(1, 3)");
			final ResultSet collected = second.executeQuery("SELECT X FROM SYSTEM_RANGE(4, 5)");
			final Call call = new Call(List.of(), Map.of(1, streamed, 2, collected));
			final var sum = new java.util.concurrent.atomic.AtomicLong();
			final SqlCallResult result = client(call).call("{call f(/*a*/?, /*b*/?)}")
					.outCursor("a", Long.class, sum::addAndGet).outCursor("b", Long.class).execute();
			assertEquals(6, sum.get());
			assertEquals(List.of(4L, 5L), result.cursor("b", Long.class));
			assertEquals(Set.of("a"), result.processedCursors());
			assertTrue(streamed.isClosed());
			assertTrue(collected.isClosed());
		}
	}

	@Test
	void cursorCallbackFailureClosesResourcesAndDoesNotReadLaterOutputs() {
		final Rows rows = new Rows(2, null);
		final Call call = new Call(List.of(), Map.of(1, rows.resultSet(), 2, 5));
		final IllegalStateException primary = new IllegalStateException("stop");
		assertSame(primary, assertThrows(IllegalStateException.class, () -> client(call)
				.call("{call f(/*a*/?, /*total*/0)}").outCursor("a", (rs, row) -> rs.getInt(1), value -> {
					throw primary;
				}).outParam("total", DataType.INT).execute()));
		assertTrue(rows.closed && call.closed);
		assertFalse(call.events.contains("output:2"));
		assertTrue(database.events.contains("rollback"));
	}

	@Test
	void badOptionsAndNullHandlersAreRejected() {
		final SqlCall call = client(new Call(List.of(), Map.of())).call("{call f()}");
		assertThrows(IllegalArgumentException.class, () -> call.fetchSize(0));
		assertThrows(IllegalArgumentException.class, () -> call.fetchSize(-1));
		assertThrows(NullPointerException.class, () -> call.resultSet((ResultSetConsumer) null));
		assertThrows(NullPointerException.class, () -> call.resultSet(Integer.class, null));
		assertThrows(NullPointerException.class, () -> call.outCursor("rows", (ResultSetConsumer) null));
		assertThrows(NullPointerException.class, () -> call.outCursor("rows", Integer.class, null));
	}
}
