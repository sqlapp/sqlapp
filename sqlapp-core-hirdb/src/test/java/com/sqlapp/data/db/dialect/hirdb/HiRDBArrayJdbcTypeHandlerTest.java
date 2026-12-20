/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-hirdb.
 *
 * sqlapp-core-hirdb is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-hirdb is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-hirdb.  If not, see <http://www.gnu.org/licenses/>.
 */
package com.sqlapp.data.db.dialect.hirdb;

import static org.junit.jupiter.api.Assertions.*;

import java.sql.Array;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.datatype.JdbcTypeHandler;
import com.sqlapp.data.schemas.Column;

class HiRDBArrayJdbcTypeHandlerTest {

	private final JdbcTypeHandler handler = DialectHolder.defaultDialect.getDbDataTypes().getDbType(DataType.INT)
			.getJdbcTypeHandler();
	private final Column column = new Column("A").setDataType(DataType.INT).setArrayDimension(1)
			.setArrayDimensionLowerBound(1).setArrayDimensionUpperBound(3);

	@Test
	void readsBoxedAndPrimitiveArraysWithoutCallingUnsupportedFree() throws SQLException {
		assertArrayEquals(new Object[] { 1, null, 3 },
				(Object[]) handler.getObject(result(new Integer[] { 1, null, 3 }), 1, column));
		assertArrayEquals(new Object[] { 1, 2 }, (Object[]) handler.getObject(result(new int[] { 1, 2 }), 1, column));
		assertArrayEquals(new Object[0], (Object[]) handler.getObject(result(new int[0]), 1, column));
		assertNull(handler.getObject(result(null), 1, column));
		var sqlNull = FakeJdbc.proxy(ResultSet.class, (p, m, a) -> {
			assertEquals("getArray", m.getName());
			return null;
		});
		assertNull(handler.getObject(sqlNull, 1, column));
	}

	@Test
	void rejectsMalformedOrOversizedDriverArraysWithSqlExceptions() {
		for (Object value : Arrays.asList("invalid", new int[][] { { 1 } }, new Object[] { java.util.List.of(1) },
				new int[] { 1, 2, 3, 4 })) {
			assertThrows(SQLException.class, () -> handler.getObject(result(value), 1, column));
		}
	}

	@Test
	void reportsFailedElementAndPreservesConversionCauseBeforeBinding() {
		var calls = new AtomicInteger();
		var statement = FakeJdbc.proxy(PreparedStatement.class, (p, m, a) -> {
			calls.incrementAndGet();
			return FakeJdbc.fallback(m.getReturnType());
		});
		for (Object invalid : java.util.List.of("not-an-integer", Long.MAX_VALUE)) {
			var error = assertThrows(SQLException.class,
					() -> handler.setObject(statement, 1, Arrays.asList(1, invalid), column));
			assertTrue(error.getMessage().contains("index 1"));
			assertNotNull(error.getCause());
		}
		assertEquals(0, calls.get());
	}

	@Test
	void rejectsNonNullElementsThatConvertToNullBeforeBinding() {
		var statement = FakeJdbc.proxy(PreparedStatement.class, (p, m, a) -> {
			fail("Invalid elements must fail before JDBC binding");
			return null;
		});
		var error = assertThrows(SQLException.class,
				() -> handler.setObject(statement, 1, Arrays.asList(1, ""), column));
		assertTrue(error.getMessage().contains("index 1"));
	}

	@Test
	void preservesJdbcReadFailuresAndChecksBoundsBeforeReading() {
		var failure = new SQLException("read failed");
		var result = FakeJdbc.proxy(ResultSet.class, (p, m, a) -> {
			throw failure;
		});
		assertSame(failure, assertThrows(SQLException.class, () -> handler.getObject(result, 1, column)));
		column.setArrayDimensionLowerBound(0);
		var error = assertThrows(SQLException.class, () -> handler.getObject(result, 1, column));
		assertTrue(error.getMessage().contains("bounds"));
	}

	private ResultSet result(Object value) {
		var array = FakeJdbc.proxy(Array.class, (p, m, a) -> {
			assertEquals("getArray", m.getName());
			return value;
		});
		return FakeJdbc.proxy(ResultSet.class, (p, m, a) -> {
			assertEquals("getArray", m.getName());
			assertEquals(1, a[0]);
			return array;
		});
	}
}
