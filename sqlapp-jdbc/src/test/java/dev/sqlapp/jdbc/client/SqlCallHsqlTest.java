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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.StringReader;
import java.lang.reflect.Proxy;
import java.sql.Array;
import java.sql.Blob;
import java.sql.CallableStatement;
import java.sql.Clob;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.sql.SQLXML;
import java.sql.Statement;
import java.sql.Types;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import dev.sqlapp.data.converter.Converters;
import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.jdbc.sql.BindParameter;
import dev.sqlapp.jdbc.sql.ParameterDirection;

/** Stored procedure and function calls, on HSQLDB. */
class SqlCallHsqlTest {

	record Employee(int employeeId, String employeeName) {
	}

	private static final String ADD = "{call add_employee(/*name*/'x', /*id*/0)}";

	private TestDatabase database;
	private SqlappJdbcClient jdbc;

	@BeforeEach
	void setUp() throws Exception {
		database = TestDatabase.hsql();
		database.execute("CREATE TABLE employee (employee_id INT IDENTITY, employee_name VARCHAR(30) NOT NULL)", """
				CREATE PROCEDURE add_employee(IN p_name VARCHAR(30), OUT p_id INT) MODIFIES SQL DATA
				BEGIN ATOMIC
				  INSERT INTO employee (employee_name) VALUES (p_name);
				  SET p_id = IDENTITY();
				END""", """
				CREATE PROCEDURE twice(INOUT n INT, OUT label VARCHAR(30), OUT made TIMESTAMP)
				BEGIN ATOMIC
				  SET n = n * 2;
				  SET label = NULL;
				  SET made = TIMESTAMP '2026-01-02 03:04:05';
				END""", """
				CREATE PROCEDURE employees() READS SQL DATA DYNAMIC RESULT SETS 2
				BEGIN ATOMIC
				  DECLARE a CURSOR WITH RETURN FOR
				    SELECT employee_id, employee_name FROM employee ORDER BY employee_id FOR READ ONLY;
				  DECLARE b CURSOR WITH RETURN FOR SELECT COUNT(*) FROM employee FOR READ ONLY;
				  OPEN a;
				  OPEN b;
				END""", """
				CREATE PROCEDURE large(OUT c CLOB, OUT b BLOB)
				BEGIN ATOMIC
				  SET c = CAST('text' AS CLOB);
				  SET b = CAST(X'0102' AS BLOB);
				END""", "CREATE FUNCTION plus_one(n INT) RETURNS INT RETURN n + 1");
		jdbc = SqlappJdbcClient.builder(database).build();
		jdbc.dialect();
		database.events.clear();
	}

	@AfterEach
	void tearDown() throws Exception {
		database.failing.clear();
		database.shutdown();
	}

	private static SqlCall add(final SqlappJdbcClient client, final String name) {
		return client.call(ADD).param("name", name).outParam("id", DataType.INT);
	}

	private List<String> names() {
		return jdbc.sql("SELECT employee_name FROM employee ORDER BY employee_id").query(String.class).list();
	}

	@Test
	void readsOutputParametersAndCommits() {
		final SqlCallResult result = add(jdbc, "Alice").execute();
		assertEquals(0L, result.get("id", Long.class));
		assertEquals(0, result.get("id", int.class));
		assertEquals(Map.of("id", 0), result.outputs());
		assertEquals(List.of("setAutoCommit(false)", "commit", "setAutoCommit(true)", "close"), database.events);
		assertEquals(List.of("Alice"), names());
		assertThrows(IllegalArgumentException.class, () -> result.get("ID", Long.class));
		assertThrows(IllegalArgumentException.class, () -> result.rows(Employee.class));
		assertThrows(IllegalArgumentException.class, () -> result.cursor("id", Employee.class));
	}

	@Test
	void readsInOutParametersAndConvertsValues() {
		final SqlCallResult result = jdbc.call("{call twice(/*n*/0, /*label*/'', /*made*/'')}")
				.inOutParam("n", 21, DataType.INT).outParam("label", DataType.VARCHAR)
				.outParam("made", DataType.TIMESTAMP).execute();
		assertEquals(42, result.get("n", Integer.class));
		assertNull(result.get("label", String.class));
		assertEquals(LocalDateTime.of(2026, 1, 2, 3, 4, 5), result.get("made", LocalDateTime.class));
		assertEquals(List.of("n", "label", "made"), List.copyOf(result.outputs().keySet()));
		assertThrows(ResultMappingException.class, () -> result.get("label", int.class));
		assertThrows(ResultMappingException.class, () -> result.get("made", Integer.class));
	}

	@Test
	void theTemplateCanDeclareDirectionsAndTypes() {
		final SqlCallResult result = jdbc
				.call("{call twice(/*n;type=INT;direction=Inout*/0,"
						+ " /*label;type=VARCHAR;direction=Output*/'', /*made;type=TIMESTAMP;direction=Output*/'')}")
				.param("n", 4).execute();
		assertEquals(8, result.get("n", Integer.class));
	}

	/** HSQLDB and H2 return the value of a function as a result set. */
	@Test
	void callsAFunctionThatReturnsAResultSet() throws Exception {
		assertEquals(List.of(6), jdbc.call("{call plus_one(/*n*/0)}").param("n", 5).resultSet(Integer.class).execute()
				.rows(Integer.class));
		final TestDatabase h2 = TestDatabase.h2();
		try {
			assertEquals(List.of(5L), SqlappJdbcClient.builder(h2).build().call("{call ABS(/*n*/0)}").param("n", -5L)
					.resultSet(Long.class).execute().rows(Long.class));
		} finally {
			h2.shutdown();
		}
	}

	/** What other drivers receive and return, without such a server. */
	@Test
	void registersReturnValuesAndCursors() throws Exception {
		final List<String> calls = new ArrayList<>();
		try (Connection connection = database.rawConnection(); Statement rows = connection.createStatement()) {
			final CallableStatement statement = (CallableStatement) Proxy.newProxyInstance(getClass().getClassLoader(),
					new Class<?>[] { CallableStatement.class }, (proxy, method, args) -> {
						switch (method.getName()) {
						case "registerOutParameter", "setInt", "close", "setQueryTimeout" ->
							calls.add(method.getName() + (args == null ? "" : Arrays.toString(args)));
						case "getObject" -> {
							return args[0].equals(1) ? "7" : rows.executeQuery("VALUES (1, 'a'), (2, 'b')");
						}
						case "getLargeUpdateCount" -> {
							return -1L;
						}
						default -> {
						}
						}
						return method.getReturnType() == boolean.class ? false : null;
					});
			final Connection proxy = (Connection) Proxy.newProxyInstance(getClass().getClassLoader(),
					new Class<?>[] { Connection.class }, (p, method, args) -> {
						if (method.getName().equals("prepareCall")) {
							calls.add((String) args[0]);
							return statement;
						}
						return method.getReturnType() == boolean.class ? false : null;
					});
			final SqlappJdbcClient client = SqlappJdbcClient.builder(proxy).dialect(jdbc.dialect()).build();
			for (final String sample : List.of("0", "?")) {
				calls.clear();
				final SqlCallResult result = client
						.call("{/*result*/" + sample + " = call f(/*n*/0, /*rows*/" + sample + ")}")
						.outParam("result", DataType.BIGINT).param("n", 5)
						.outCursor("rows", (row, number) -> row.getInt(1) + row.getString(2)).queryTimeout(3).execute();
				assertEquals(7L, result.get("result", Long.class));
				assertEquals(List.of("1a", "2b"), result.cursor("rows", String.class));
				assertEquals(Map.of("result", "7"), result.outputs());
				assertEquals("{?=callf(?,?)}", calls.remove(0).replace(" ", ""));
				assertEquals(List.of("setQueryTimeout[3]", "registerOutParameter[1, " + Types.BIGINT + "]",
						"setInt[2, 5]", "registerOutParameter[3, " + Types.REF_CURSOR + "]", "close"), calls);
			}
		}
	}

	/** A statement whose methods return these values or throw these failures. */
	private static CallableStatement statement(final Map<String, Object> results) {
		return (CallableStatement) Proxy.newProxyInstance(SqlCallHsqlTest.class.getClassLoader(),
				new Class<?>[] { CallableStatement.class }, (proxy, method, args) -> {
					Object result = results.get(method.getName());
					if (result instanceof final Iterator<?> iterator) {
						result = iterator.next();
					}
					if (result instanceof final Throwable failure) {
						throw failure;
					}
					return result == null && method.getReturnType() == boolean.class ? false : result;
				});
	}

	private static SqlCallResult read(final CallableStatement statement, final DataType... outputs)
			throws SQLException {
		final List<BindParameter> binds = new ArrayList<>();
		for (final DataType type : outputs) {
			final BindParameter bind = new BindParameter();
			bind.setName("out");
			bind.setDataType(type);
			bind.setDirection(ParameterDirection.Output);
			binds.add(bind);
		}
		return SqlCallResult.execute(statement, binds, Map.of(), List.of(), Converters.getDefault(), "text");
	}

	@Test
	void updateCountsAboveTheIntRangeAreKept() throws Exception {
		final long large = Integer.MAX_VALUE + 1L;
		assertEquals(List.of((long) Integer.MAX_VALUE, large, 0L),
				read(statement(
						Map.of("getLargeUpdateCount", List.of((long) Integer.MAX_VALUE, large, 0L, -1L).iterator(),
								"getUpdateCount", new AssertionError("a count is read only once"))))
						.updateCounts());
		for (final Throwable unsupported : List.of(new UnsupportedOperationException(),
				new SQLFeatureNotSupportedException(), new AbstractMethodError())) {
			assertEquals(List.of(3L),
					read(statement(
							Map.of("getLargeUpdateCount", unsupported, "getUpdateCount", List.of(3, -1).iterator())))
							.updateCounts());
		}
		final SQLException failure = new SQLException("server error");
		assertSame(failure, assertThrows(SQLException.class,
				() -> read(statement(Map.of("getLargeUpdateCount", failure, "getUpdateCount", -1)))));
	}

	@Test
	void largeObjectsAreFreedAlsoAfterAFailure() throws Exception {
		final Map<Class<?>, Map<String, Object>> types = Map.of(Clob.class, Map.of("length", 1L, "getSubString", "x"),
				Blob.class, Map.of("length", 1L, "getBytes", new byte[] { 1 }), SQLXML.class,
				Map.of("getString", "<x/>"), Array.class, Map.of("getArray", new Integer[] { 1 }));
		for (final var type : types.entrySet()) {
			for (final boolean fails : List.of(false, true)) {
				for (final Throwable freeFailure : Arrays.asList(null, new SQLFeatureNotSupportedException(),
						new SQLException("free"))) {
					final AtomicInteger freed = new AtomicInteger();
					final SQLException failure = new SQLException("read");
					final Object value = Proxy.newProxyInstance(getClass().getClassLoader(),
							new Class<?>[] { type.getKey() }, (proxy, method, args) -> {
								if (method.getName().equals("free")) {
									freed.incrementAndGet();
									if (freeFailure != null) {
										throw freeFailure;
									}
									return null;
								}
								if (fails) {
									throw failure;
								}
								return type.getValue().get(method.getName());
							});
					final CallableStatement statement = statement(
							Map.of("getLargeUpdateCount", -1L, "getObject", value));
					final boolean reported = freeFailure != null
							&& !(freeFailure instanceof SQLFeatureNotSupportedException);
					if (fails) {
						assertSame(failure, assertThrows(SQLException.class, () -> read(statement, DataType.OTHER)));
						assertEquals(reported ? 1 : 0, failure.getSuppressed().length);
					} else if (reported) {
						assertSame(freeFailure,
								assertThrows(SQLException.class, () -> read(statement, DataType.OTHER)));
					} else {
						assertTrue(type.getValue().containsValue(read(statement, DataType.OTHER).outputs().get("out")));
					}
					assertEquals(1, freed.get(), type.getKey().getName());
				}
			}
		}
	}

	@Test
	void readsDeclaredResultSetsInOrder() {
		add(jdbc, "Alice").execute();
		add(jdbc, "Bob").execute();
		final SqlCallResult result = jdbc.call("{call employees()}").resultSet(Employee.class)
				.resultSet((row, number) -> row.getLong(1)).execute();
		assertEquals(List.of(new Employee(0, "Alice"), new Employee(1, "Bob")), result.rows(Employee.class));
		assertEquals(List.of(2L), result.rows(1, long.class));
		assertEquals(0, result.undeclaredResultSets());
		assertThrows(ClassCastException.class, () -> result.rows(String.class));
		assertEquals(1, jdbc.call("{call employees()}").resultSet(Employee.class).execute().undeclaredResultSets());
		final ResultMappingException e = assertThrows(ResultMappingException.class,
				() -> add(jdbc, "Carol").resultSet(Employee.class).execute());
		assertTrue(e.getMessage().contains("returned 0 result set(s)"), e.getMessage());
		assertEquals(List.of("Alice", "Bob"), names(), "rolled back");
	}

	@Test
	void processesRowsWithoutRetainingThemAndCanMixWithCollectedResults() {
		add(jdbc, "Alice").execute();
		add(jdbc, "Bob").execute();
		final AtomicInteger count = new AtomicInteger();
		final SqlCallResult result = jdbc.call("{call employees()}").resultSet(Employee.class, employee -> {
			assertEquals(count.get(), employee.employeeId());
			count.incrementAndGet();
		}).resultSet(Long.class).fetchSize(1).execute();
		assertEquals(2, count.get());
		assertEquals(Set.of(0), result.processedResultSets());
		assertTrue(result.processedCursors().isEmpty());
		assertThrows(IllegalStateException.class, () -> result.rows(Employee.class));
		assertEquals(List.of(2L), result.rows(1, Long.class));
	}

	@Test
	void rawHandlerCanReturnEarlyAndTheNextResultStillWorks() throws Exception {
		add(jdbc, "Alice").execute();
		add(jdbc, "Bob").execute();
		final AtomicReference<ResultSet> observed = new AtomicReference<>();
		final SqlCallResult result = jdbc.call("{call employees()}").resultSet(rs -> {
			observed.set(rs);
			assertTrue(rs.next());
			assertEquals("Alice", rs.getString(2));
		}).resultSet(Long.class).execute();
		assertTrue(observed.get().isClosed());
		assertEquals(List.of(2L), result.rows(1, Long.class));
		final AtomicInteger empty = new AtomicInteger();
		jdbc.sql("DELETE FROM employee").update();
		jdbc.call("{call employees()}").resultSet(rs -> {
			assertFalse(rs.next());
			empty.incrementAndGet();
		}).execute();
		assertEquals(1, empty.get());
	}

	@Test
	void callbackFailureRollsBackProcedureWritesAndClosesResults() throws Exception {
		database.execute("""
				CREATE PROCEDURE write_and_read() MODIFIES SQL DATA DYNAMIC RESULT SETS 1
				BEGIN ATOMIC
				  DECLARE c CURSOR WITH RETURN FOR SELECT employee_id FROM employee FOR READ ONLY;
				  INSERT INTO employee (employee_name) VALUES ('pending');
				  OPEN c;
				END""");
		final AtomicReference<ResultSet> observed = new AtomicReference<>();
		final WriteException failure = assertThrows(WriteException.class,
				() -> jdbc.call("{call write_and_read()}").resultSet(rs -> {
					observed.set(rs);
					assertTrue(rs.next());
					throw new SQLException("callback failed");
				}).execute());
		assertEquals("callback failed", failure.getCause().getMessage());
		assertTrue(failure.getSql().contains("write_and_read"));
		assertTrue(observed.get().isClosed());
		assertTrue(names().isEmpty());
		final IllegalStateException business = new IllegalStateException("business failure");
		assertSame(business, assertThrows(IllegalStateException.class,
				() -> jdbc.call("{call write_and_read()}").resultSet((rs, row) -> rs.getInt(1), value -> {
					throw business;
				}).execute()));
		assertTrue(names().isEmpty());
	}

	@Test
	void largeObjectsStayReadable() {
		final SqlCallResult result = jdbc.call("{call large(/*c*/'', /*b*/'')}").outParam("c", DataType.CLOB)
				.outParam("b", DataType.BLOB).execute();
		assertEquals("text", result.get("c", String.class));
		assertArrayEquals(new byte[] { 1, 2 }, result.get("b", byte[].class));
	}

	@Test
	void failuresRollBackAndNameTheirSource() {
		final WriteException e = assertThrows(WriteException.class, () -> add(jdbc, null).execute());
		assertEquals(WriteException.Reason.EXECUTION_FAILED, e.getReason());
		assertInstanceOf(SQLException.class, e.getCause());
		assertEquals("text", e.getSourceIdentity());
		assertTrue(e.getMessage().startsWith("SQL call failed"), e.getMessage());
		assertEquals(List.of("setAutoCommit(false)", "rollback", "setAutoCommit(true)", "close"), database.events);
	}

	@Test
	void callsJoinTheCurrentTransaction() throws Exception {
		assertThrows(IllegalStateException.class, () -> jdbc.useTransaction(tx -> {
			add(tx, "Alice").execute();
			throw new IllegalStateException("business rule");
		}));
		assertEquals(List.of(), names());
		assertThrows(WriteException.class, () -> jdbc.useTransaction(tx -> {
			add(tx, "Alice").execute();
			assertThrows(WriteException.class, () -> add(tx, null).execute());
		}));
		assertEquals(List.of(), names());
		try (Connection connection = database.getConnection()) {
			final SqlappJdbcClient borrowed = SqlappJdbcClient.builder(connection).build();
			assertEquals(WriteException.Reason.TRANSACTION_REQUIRED,
					assertThrows(WriteException.class, () -> add(borrowed, "x").execute()).getReason());
			connection.setAutoCommit(false);
			add(borrowed, "pending").execute();
			connection.rollback();
		}
		assertEquals(List.of(), names());
	}

	@Test
	void invalidDeclarationsAreRefused() {
		final SqlTemplateException missing = assertThrows(SqlTemplateException.class,
				() -> jdbc.call(ADD).outParam("id", DataType.INT).execute());
		assertEquals(List.of("name"), missing.getMissingParameters());
		assertEquals(List.of("id"),
				assertThrows(SqlTemplateException.class, () -> jdbc.call(ADD).param("name", "x").execute())
						.getMissingParameters());
		assertThrows(SqlTemplateException.class, () -> add(jdbc, "x").outParam("other", DataType.INT).execute());
		assertThrows(SqlTemplateException.class,
				() -> jdbc.call("{call twice(/*n*/0, /*n*/0, /*n*/0)}").outParam("n", DataType.INT).execute());
		assertThrows(SqlTemplateException.class,
				() -> jdbc.call("{call add_employee('x', /*id;direction=Output*/0)}").execute());
		assertThrows(IllegalArgumentException.class, () -> add(jdbc, "x").param("id", 1));
		assertThrows(IllegalArgumentException.class, () -> add(jdbc, "x").outParam("name", DataType.VARCHAR));
		assertThrows(IllegalArgumentException.class, () -> jdbc.call(ADD).param("name", new StringReader("x")));
		assertEquals(database.opened.get(), database.closed.get());
		assertEquals(List.of(), names());
	}
}
