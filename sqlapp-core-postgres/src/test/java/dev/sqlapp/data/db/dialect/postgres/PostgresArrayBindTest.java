/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core.
 *
 * sqlapp-core is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.data.db.dialect.postgres;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Types;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.exceptions.SqlParseException;
import dev.sqlapp.jdbc.sql.JdbcParameterBinder;
import dev.sqlapp.jdbc.sql.SqlParameterCollection;
import dev.sqlapp.jdbc.sql.SqlParser;
import dev.sqlapp.jdbc.sql.node.SqlReEvaluator;

/** Java arrays and collections as one PostgreSQL array. */
class PostgresArrayBindTest {

	private final Dialect dialect = DialectResolver.getInstance().getDialect("PostgreSQL", 17, 0);
	/** Method name, index and value of each setter call. */
	private final List<Object[]> calls = new ArrayList<>();
	private final List<String> elementTypes = new ArrayList<>();
	private final List<Object[]> arrays = new ArrayList<>();

	private PreparedStatement statement() {
		final var loader = getClass().getClassLoader();
		final var connection = (Connection) Proxy.newProxyInstance(loader, new Class<?>[] { Connection.class },
				(proxy, method, args) -> {
					assertEquals("createArrayOf", method.getName());
					elementTypes.add((String) args[0]);
					arrays.add((Object[]) args[1]);
					return Proxy.newProxyInstance(loader, new Class<?>[] { java.sql.Array.class }, (p, m, a) -> null);
				});
		return (PreparedStatement) Proxy.newProxyInstance(loader, new Class<?>[] { PreparedStatement.class },
				(proxy, method, args) -> {
					if ("getConnection".equals(method.getName())) {
						return connection;
					}
					calls.add(new Object[] { method.getName(), args[0], args[1] });
					return null;
				});
	}

	private SqlParameterCollection eval(final String sql, final Object value) {
		final Map<String, Object> context = new HashMap<>();
		context.put("v", value);
		return SqlParser.getInstance().parse(dialect, sql).eval(context);
	}

	private Object[] bound(final String type, final Object value) throws SQLException {
		arrays.clear();
		elementTypes.clear();
		eval("SELECT /*v;type=" + type + "*/'{}'", value).setBind(statement());
		return arrays.getFirst();
	}

	@Test
	void listsSetsAndArraysBecomeOneArray() throws SQLException {
		final var parameters = eval("WHERE name = ANY(/*v;type=VARCHAR[]*/'{a,b}')", List.of("x", "y"));
		assertEquals("WHERE name = ANY(?)", parameters.getSql());
		assertArrayEquals(new Object[] { "x", "y" }, bound("VARCHAR[]", List.of("x", "y")));
		assertEquals(List.of("varchar"), elementTypes);
		assertArrayEquals(new Object[] { "b", "a" }, bound("VARCHAR[]", new LinkedHashSet<>(List.of("b", "a"))));
		assertArrayEquals(new Object[] { 1, 2 }, bound("INT[]", new int[] { 1, 2 }));
		assertArrayEquals(new Object[] { 1, null }, bound("INT[]", Arrays.asList("1", null)));
		assertArrayEquals(new Object[0], bound("VARCHAR[]", List.of()));
		assertArrayEquals(new byte[][] { { 1 }, { 2, 3 } },
				bound("VARBINARY[]", List.of(new byte[] { 1 }, new byte[] { 2, 3 })));
	}

	@Test
	void nestedValuesMustBeRectangular() throws SQLException {
		final Object[] nested = bound("INT[][]", List.of(List.of(1, 2), new int[] { 3, 4 }));
		assertEquals(Object[][].class, nested.getClass());
		assertTrue(Arrays.deepEquals(new Object[][] { { 1, 2 }, { 3, 4 } }, nested));
		assertArrayEquals(new Object[0], bound("INT[][]", List.of(List.of(), List.of())));
		for (final Object value : List.of(List.of(List.of(1), List.of(1, 2)), List.of(1, List.of(2)),
				List.of(List.of(1), 2), List.of(List.of(List.of(1)), List.of(2)))) {
			assertThrows(IllegalArgumentException.class, () -> bound("INT[][]", value), value.toString());
		}
	}

	@Test
	void nullAndSqlArraysArePassedOn() throws SQLException {
		eval("SELECT /*v;type=VARCHAR[]*/'{}'", null).setBind(statement());
		assertArrayEquals(new Object[] { "setNull", 1, Types.ARRAY }, calls.getFirst());
		final var array = Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] { java.sql.Array.class },
				(p, m, a) -> null);
		for (final String sql : List.of("SELECT /*v;type=VARCHAR[]*/'{}'", "SELECT /*v*/'{}'")) {
			calls.clear();
			eval(sql, array).setBind(statement());
			assertSame(array, calls.getFirst()[2]);
		}
	}

	@Test
	void theDeclarationIsRequiredAndNeedsAList() {
		final var undeclared = assertThrows(IllegalArgumentException.class,
				() -> eval("WHERE name = ANY(/*v*/'{a}')", List.of("x")));
		assertTrue(undeclared.getMessage().contains("type=VARCHAR[]"), undeclared.getMessage());
		assertThrows(IllegalArgumentException.class, () -> eval("SELECT /*v;type=VARCHAR[]*/'{}'", "x"));
		assertThrows(IllegalArgumentException.class, () -> eval("SELECT /*v;type=VARCHAR*/'{}'", List.of("x")));
		for (final String type : List.of("[]", "VARCHAR[", "VARCHAR[3]", "VARCHAR []", "UNKNOWN[]", "SERIAL[]",
				"RANGE[]")) {
			assertThrows(SqlParseException.class, () -> eval("SELECT /*v;type=" + type + "*/'{}'", List.of()), type);
		}
	}

	@Test
	void aListBindTakesTheOutermostLevelAsCandidates() throws SQLException {
		final var parameters = eval("WHERE tags IN /*v;type=VARCHAR[]*/(0)", List.of(List.of("a"), List.of("b", "c")));
		assertEquals("WHERE tags IN (?,?)", parameters.getSql().replaceAll("\\s*([(),])\\s*", "$1").replace("IN(", "IN ("));
		parameters.setBind(statement());
		assertEquals(2, arrays.size());
		assertArrayEquals(new Object[] { "b", "c" }, arrays.get(1));
		assertThrows(IllegalArgumentException.class, () -> eval("WHERE tags IN /*v;type=VARCHAR[]*/(0)", List.of("a")));
	}

	@Test
	void reEvaluationKeepsTheArray() throws SQLException {
		final SqlParameterCollection parameters = eval("SELECT /*v;type=INT[]*/'{}'", List.of(1));
		SqlReEvaluator.reEval(Map.of("v", List.of(2, 3)), parameters);
		parameters.setBind(statement());
		assertArrayEquals(new Object[] { 2, 3 }, arrays.getFirst());
		assertThrows(IllegalArgumentException.class, () -> SqlReEvaluator.reEval(Map.of("v", 1), parameters));
	}

	@Test
	void schemaArrayColumnsNeedNoDeclaration() throws SQLException {
		final Table table = new Table("t");
		table.getColumns().add(new Column("tags").setDataType(DataType.VARCHAR).setLength(10).setArrayDimension(1));
		final var row = table.newRow();
		table.getRows().add(row);
		row.put("tags", new String[] { "a", "b" });
		SqlParser.getInstance().parse(dialect, "INSERT INTO t VALUES (/*tags*/'{}')").eval(row).setBind(statement());
		assertArrayEquals(new Object[] { "a", "b" }, arrays.getFirst());
		JdbcParameterBinder.bindColumn(statement(), dialect,
				new Column("spans").setDataType(DataType.INTERVAL).setArrayDimension(1), 1, List.of("1 day"));
		assertEquals("interval", elementTypes.getLast());
	}

	@Test
	void otherDatabasesRejectTheDeclaration() {
		final var error = assertThrows(SqlParseException.class, () -> SqlParser.getInstance()
				.parse(new Dialect(() -> null) {
					private static final long serialVersionUID = 1L;
				}, "SELECT\n /*v;type=VARCHAR[]*/'{}'"));
		assertTrue(error.getMessage().contains("does not support the array type VARCHAR[]"), error.getMessage());
	}
}
