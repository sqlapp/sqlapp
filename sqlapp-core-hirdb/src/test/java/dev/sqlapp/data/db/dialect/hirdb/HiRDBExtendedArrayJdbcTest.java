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
package dev.sqlapp.data.db.dialect.hirdb;

import static org.junit.jupiter.api.Assertions.*;

import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.schemas.Column;

class HiRDBExtendedArrayJdbcTest {
	private final HiRDB dialect = (HiRDB) DialectHolder.defaultDialect;

	@Test
	void floatingArraysUseNativeTypesAndPreservePrimitiveInputs() throws SQLException {
		var real = bind(column(DataType.REAL), new float[] { Float.MIN_NORMAL, -1.25f, Float.MAX_VALUE });
		assertEquals(Types.REAL, real.type());
		assertArrayEquals(new Float[] { Float.MIN_NORMAL, -1.25f, Float.MAX_VALUE }, (Float[]) real.value());
		var floating = bind(column(DataType.DOUBLE), Arrays.asList(Double.MIN_NORMAL, null, Double.MAX_VALUE));
		assertEquals(Types.FLOAT, floating.type());
		assertArrayEquals(new Double[] { Double.MIN_NORMAL, null, Double.MAX_VALUE }, (Double[]) floating.value());
	}

	@Test
	void nationalCharacterArraysUseNativeCharacterJdbcHints() throws SQLException {
		for (DataType type : List.of(DataType.NCHAR, DataType.NVARCHAR)) {
			var bound = bind(column(type), Arrays.asList("日本", null, "語"));
			assertEquals(type == DataType.NCHAR ? Types.CHAR : Types.VARCHAR, bound.type());
			assertArrayEquals(new String[] { "日本", null, "語" }, (String[]) bound.value());
		}
		assertEquals(Types.DECIMAL, bind(column(DataType.NUMERIC), List.of(1)).type());
	}

	@Test
	void convertsDateAndTimeElementsToTheDriversSqlClasses() throws SQLException {
		var date = bind(column(DataType.DATE), Arrays.asList(LocalDate.of(2026, 12, 20), null));
		assertEquals(Types.DATE, date.type());
		assertArrayEquals(new java.sql.Date[] { java.sql.Date.valueOf("2026-12-20"), null },
				(java.sql.Date[]) date.value());
		var time = bind(column(DataType.TIME), Arrays.asList(LocalTime.of(12, 34, 56), null));
		assertEquals(Types.TIME, time.type());
		assertArrayEquals(new java.sql.Time[] { java.sql.Time.valueOf("12:34:56"), null },
				(java.sql.Time[]) time.value());
	}

	@Test
	void timestampRoundingHonorsEachNativePrecisionWithoutChangingInputs() throws SQLException {
		var input = Timestamp.valueOf("2026-12-20 12:34:56.123456789");
		int[] expected = { 0, 120_000_000, 123_500_000, 123_457_000 };
		int n = 0;
		for (int precision : new int[] { 0, 2, 4, 6 }) {
			var bound = bind(column(DataType.TIMESTAMP).setLength(precision), Arrays.asList(input, null));
			assertEquals(Types.TIMESTAMP, bound.type());
			var values = (Timestamp[]) bound.value();
			assertEquals(expected[n++], values[0].getNanos());
			assertNull(values[1]);
			assertNotSame(input, values[0]);
		}
		assertEquals(123_456_789, input.getNanos());
		var carry = Timestamp.valueOf("2026-12-31 23:59:59.999999500");
		var bound = bind(column(DataType.TIMESTAMP).setLength(6), List.of(carry));
		assertEquals(Timestamp.valueOf("2027-01-01 00:00:00"), ((Timestamp[]) bound.value())[0]);
		assertEquals(999_999_500, carry.getNanos());
	}

	@Test
	void rejectsNonfiniteValuesAndInvalidPrecisionBeforeCallingJdbc() {
		var statement = FakeJdbc.proxy(PreparedStatement.class, (p, m, a) -> {
			fail("Invalid elements must fail before JDBC binding");
			return null;
		});
		for (DataType type : List.of(DataType.REAL, DataType.DOUBLE)) {
			var handler = dialect.getDbDataTypes().getDbType(type).getJdbcTypeHandler();
			for (double invalid : new double[] { Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY }) {
				var error = assertThrows(SQLException.class,
						() -> handler.setObject(statement, 1, List.of(invalid), column(type)));
				assertTrue(error.getMessage().contains("index 0"));
			}
		}
		assertThrows(SQLException.class,
				() -> dialect.getDbDataTypes().getDbType(DataType.TIMESTAMP).getJdbcTypeHandler().setObject(statement,
						1, List.of(Timestamp.valueOf("2026-12-20 00:00:00")), column(DataType.TIMESTAMP).setLength(3)));
	}

	@Test
	void emptyAndNullArraysRetainNativeNullHintsAndScalarDelegation() throws SQLException {
		for (DataType type : List.of(DataType.REAL, DataType.DOUBLE, DataType.NCHAR, DataType.NVARCHAR, DataType.DATE,
				DataType.TIME, DataType.TIMESTAMP)) {
			var empty = bind(column(type), List.of());
			var missing = bind(column(type), null);
			assertNull(empty.value());
			assertEquals(empty, missing);
		}
		var scalar = bind(new Column("S").setDataType(DataType.DOUBLE), 1.25);
		assertEquals(Types.DOUBLE, scalar.type());
		assertEquals(1.25, scalar.value());
	}

	private Column column(DataType type) {
		return new Column("A").setDataType(type).setArrayDimension(1).setArrayDimensionLowerBound(1)
				.setArrayDimensionUpperBound(3);
	}

	private record Bound(Object value, int type) {
	}

	private Bound bind(Column column, Object value) throws SQLException {
		var calls = new ArrayList<Bound>();
		var statement = FakeJdbc.proxy(PreparedStatement.class, (p, m, a) -> {
			if (m.getName().equals("setObject"))
				calls.add(new Bound(a[1], (Integer) a[2]));
			else if (m.getName().equals("setNull"))
				calls.add(new Bound(null, (Integer) a[1]));
			else if (m.getName().equals("getConnection"))
				return null;
			else
				fail("Unexpected JDBC operation: " + m.getName());
			return null;
		});
		dialect.getDbDataTypes().getDbType(column.getDataType()).getJdbcTypeHandler().setObject(statement, 1, value,
				column);
		assertEquals(1, calls.size());
		return calls.getFirst();
	}
}
