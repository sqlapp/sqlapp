/**
 * Copyright (C) 2026-2026 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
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

package dev.sqlapp.jdbc.sql;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.StringReader;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.Row;
import dev.sqlapp.data.schemas.Table;

/**
 * The sample form decides whether a bind takes one value or a list, never the
 * number of values.
 */
class TwoWaySqlValuesTest {

	/** At most 3 elements for one list and 8 binds for one statement. */
	private static final Dialect LIMITED = new Dialect(null) {
		@Override
		public int getMaxInListSize() {
			return 3;
		}

		@Override
		public int getMaxStatementParameterCount() {
			return 8;
		}
	};

	private static SqlParameterCollection eval(final Dialect dialect, final String sql, final Object value) {
		final Map<String, Object> context = new HashMap<>();
		context.put("x", value);
		return SqlParser.getInstance().parse(dialect, sql).eval(context);
	}

	private static List<Object> values(final SqlParameterCollection evaluated) {
		return evaluated.getBindParameters().stream().flatMap(BindParameterHolder::stream).map(BindParameter::getValue)
				.toList();
	}

	private static String failure(final Dialect dialect, final String sql, final Object value) {
		return assertThrows(IllegalArgumentException.class, () -> eval(dialect, sql, value)).getMessage();
	}

	@Test
	void listsKeepOrderDuplicatesAndNulls() {
		final List<Object> expected = Arrays.asList(3, null, 1, 3);
		for (final Object list : List.of(expected, new Integer[] { 3, null, 1, 3 })) {
			for (final String operator : List.of("IN", "NOT IN", "not  in")) {
				final SqlParameterCollection evaluated = eval(null, "a = 1 AND id " + operator + " /*x*/(0) OR b = 2", list);
				assertEquals("a = 1 AND id " + operator + " (?,?,?,?) OR b = 2", evaluated.getSql());
				assertEquals(expected, values(evaluated));
			}
		}
		assertEquals(List.of("b", "a"), values(eval(null, "id IN /*x*/(0)", new LinkedHashSet<>(List.of("b", "a")))));
	}

	@Test
	void scalarInListSampleIsOneElement() {
		final SqlParameterCollection evaluated = eval(null, "id IN /*x*/(1, 2)", 5);
		assertEquals("id IN (?)", evaluated.getSql());
		assertEquals(List.of(5), values(evaluated));
	}

	@Test
	void emptyOrNullListFailsForEveryContextType() {
		for (final Object empty : Arrays.asList(null, List.of(), new int[0])) {
			assertTrue(failure(null, "id IN /*x*/(0)", empty).contains("isNotEmpty(x)"));
			final ParametersContext context = new ParametersContext();
			context.put("x", empty);
			assertThrows(IllegalArgumentException.class,
					() -> SqlParser.getInstance().parse(null, "id NOT IN /*x*/(0)").eval(context));
			assertEquals("1 = 1 ", eval(null, "1 = 1 /*if isNotEmpty(x)*/AND id IN /*x*/(0)/*end*/", empty).getSql());
		}
	}

	@Test
	void scalarSampleRejectsListsEvenWithOneElement() {
		for (final Object list : List.of(List.of(1), List.of(1, 2), new int[] { 1 }, new String[] { "a" }, List.of())) {
			assertTrue(failure(null, "id = /*x*/0", list).contains("IN /*x*/(0)"));
		}
		assertEquals(Collections.singletonList(null), values(eval(null, "id = /*x*/0", null)));
	}

	@Test
	void compositeTypeOrSchemaColumnTakesAnArrayAsOneValue() {
		final int[] array = { 1, 2 };
		assertSame(array, values(eval(null, "a = /*x;type=ARRAY*/0", array)).get(0));
		final Table table = new Table("t");
		table.getColumns().add(column -> column.setName("x").setDataType(DataType.INT).setArrayDimension(1));
		final Row row = table.newRow();
		table.getRows().add(row);
		assertEquals(1, SqlParser.getInstance().parse(null, "a = /*x*/0").eval(row).getParameterSize());
		final ParametersContext context = new ParametersContext(table);
		context.put("x", array);
		assertSame(array, values(SqlParser.getInstance().parse(null, "a = /*x*/0").eval(context)).get(0));
	}

	@Test
	void binaryAndStreamValuesAreOneScalar() throws Exception {
		for (final Object value : List.of(new byte[] { 1, 2 }, new Byte[] { 1, 2 }, new char[] { 'a', 'b' },
				ByteBuffer.wrap(new byte[] { 1, 2 }), new ByteArrayInputStream(new byte[] { 1 }),
				new StringReader("a"), new javax.sql.rowset.serial.SerialBlob(new byte[] { 1 }),
				new javax.sql.rowset.serial.SerialClob(new char[] { 'a' }))) {
			for (final String sql : List.of("c = /*x*/0", "c IN /*x*/(0)")) {
				final List<Object> bound = values(eval(null, sql, value));
				assertEquals(1, bound.size(), sql);
				assertSame(value, bound.get(0));
			}
			assertEquals(2, values(eval(null, "c IN /*x*/(0)", List.of(value, value))).size());
		}
	}

	@Test
	void longListRepeatsThePredicateOnlyForDialectsWithALimit() {
		final List<Integer> list = List.of(5, 4, 3, 2, 1, 0, 9);
		for (final String column : List.of("id", "t.id", "\"a b\"", "s.\"t\".id")) {
			final SqlParameterCollection in = eval(LIMITED, "NOT " + column + " IN /*x*/(0) AND b = 1", list);
			assertEquals(("NOT ( " + column + " IN (?,?,?) OR " + column + " IN (?,?,?) OR " + column
					+ " IN (?) ) AND b = 1"), in.getSql().replaceAll(" +", " "));
			assertEquals(list, values(in));
			assertEquals("( " + column + " NOT IN (?,?,?) AND " + column + " NOT IN (?,?,?) AND " + column
					+ " NOT IN (?) )", eval(LIMITED, column + " NOT IN /*x*/(0)", list).getSql().trim());
			assertEquals(column + " IN (?,?,?,?,?,?,?)", eval(null, column + " IN /*x*/(0)", list).getSql());
		}
	}

	@Test
	void onlyAPlainColumnIsRepeated() {
		for (final String left : List.of("UPPER(id) IN", "a + id IN", "(a, b) IN", "id::int IN", "id = ANY")) {
			final String sql = left + " /*x*/(0)";
			assertEquals(left + " (?,?,?)", eval(LIMITED, sql, List.of(1, 2, 3)).getSql());
			final String message = failure(LIMITED, sql, List.of(1, 2, 3, 4));
			assertTrue(message.contains("has 4 elements") && message.contains("at most 3"), message);
		}
	}

	@Test
	void tooManyBindsForOneStatementFailWithCountAndLimit() {
		assertEquals(8, eval(LIMITED, "id IN /*x*/(0)", List.of(1, 2, 3, 4, 5, 6, 7, 8)).getParameterSize());
		final String message = failure(LIMITED, "id IN /*x*/(0)", List.of(1, 2, 3, 4, 5, 6, 7, 8, 9));
		assertTrue(message.contains("9 bind parameters") && message.contains("at most 8"), message);
	}

	@Test
	void sqlBeforeABindIsCopiedExactly() {
		for (final String left : List.of("a=", "a  >=  ", "a like ", "t . a =\n")) {
			assertEquals(left + (left.endsWith("=") ? " ?" : "?"), eval(null, left + "/*x*/0", 1).getSql());
		}
	}
}
