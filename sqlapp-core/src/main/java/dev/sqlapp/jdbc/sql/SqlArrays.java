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

package dev.sqlapp.jdbc.sql;

import java.lang.reflect.Array;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.SQLXML;
import java.sql.Types;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;

import dev.sqlapp.data.converter.ConvertObject;
import dev.sqlapp.data.converter.JdbcConvertObject;
import dev.sqlapp.data.db.datatype.DefaultJdbcTypeHandler;
import dev.sqlapp.data.db.datatype.JavaTimeJdbcTypeHandler;
import dev.sqlapp.data.db.datatype.JdbcTypeHandler;
import dev.sqlapp.data.schemas.Column;

/**
 * Converts Java arrays and collections to one SQL array value.
 */
public final class SqlArrays {

	private SqlArrays() {
	}

	/** Binary and character arrays are one value; other arrays are lists. */
	public static boolean isList(final Object value) {
		return value instanceof Collection || value != null && value.getClass().isArray()
				&& !(value instanceof byte[]) && !(value instanceof Byte[]) && !(value instanceof char[]);
	}

	/** Returns the elements of a list value in iteration order. */
	public static List<Object> toElements(final Object value) {
		if (value instanceof Collection<?> collection) {
			return new ArrayList<>(collection);
		}
		final int length = Array.getLength(value);
		final List<Object> result = new ArrayList<>(length);
		for (int i = 0; i < length; i++) {
			result.add(Array.get(value, i));
		}
		return result;
	}

	/**
	 * Binds a value of an array column.
	 *
	 * @param elementType type name for {@code Connection.createArrayOf}
	 */
	static void bind(final PreparedStatement statement, final int index, final Object value, final Column column,
			final JdbcTypeHandler handler, final String elementType) throws SQLException {
		if (value == null) {
			statement.setNull(index, Types.ARRAY);
		} else if (value instanceof java.sql.Array array) {
			statement.setArray(index, array);
		} else if (!isList(value)) {
			// Text such as '{a,b}' keeps the binding of the element type.
			handler.setObject(statement, index, value, column);
		} else if (handler.bindsArrays(column)) {
			handler.setObject(statement, index, nested(value, dimensions(value, column), Object.class, leaf -> leaf),
					column);
		} else {
			final Object elements = nested(value, dimensions(value, column),
					column.getDataType().getDefaultClass() == byte[].class ? byte[].class : Object.class,
					leaf -> convert(handler, leaf, statement));
			final java.sql.Array array = statement.getConnection().createArrayOf(elementType, (Object[]) elements);
			try {
				statement.setArray(index, array);
			} finally {
				array.free();
			}
		}
	}

	/**
	 * Converts one element as a single value of the type is converted. Drivers
	 * write elements as text, so java.time values stay as they are: their text is
	 * ISO, and a conversion to java.sql.Time would cut the fraction.
	 */
	private static Object convert(final JdbcTypeHandler handler, final Object leaf, final PreparedStatement statement)
			throws SQLException {
		if (leaf instanceof SQLXML xml) {
			return xml.getString();
		}
		if (handler instanceof JavaTimeJdbcTypeHandler<?> timeHandler) {
			return timeHandler.getConverter().convertObject(leaf);
		}
		if (leaf instanceof byte[] || leaf instanceof LocalDate || leaf instanceof LocalTime
				|| leaf instanceof LocalDateTime) {
			return leaf;
		}
		if (!(handler instanceof DefaultJdbcTypeHandler typeHandler)) {
			return leaf;
		}
		final ConvertObject<?> converter = typeHandler.getStatementConverter();
		return converter instanceof JdbcConvertObject<?> jdbcConverter
				? jdbcConverter.convertObject(leaf, statement.getConnection())
				: converter.convertObject(leaf);
	}

	/**
	 * Number of dimensions of a rectangular value. An array without any element has
	 * one dimension.
	 */
	private static int dimensions(final Object value, final Column column) {
		final List<Integer> shape = new ArrayList<>();
		measure(value, 0, shape, column);
		return shape.contains(0) ? 0 : shape.size();
	}

	private static void measure(final Object value, final int depth, final List<Integer> shape, final Column column) {
		final List<Object> elements = toElements(value);
		if (shape.size() == depth) {
			shape.add(elements.size());
		} else if (shape.get(depth) != elements.size()) {
			throw notRectangular(column);
		}
		final long lists = elements.stream().filter(SqlArrays::isList).count();
		if (lists == 0 && shape.size() > depth + 1 && !elements.isEmpty() || lists != 0 && lists != elements.size()) {
			throw notRectangular(column);
		}
		if (lists != 0) {
			elements.forEach(element -> measure(element, depth + 1, shape, column));
		}
	}

	private static IllegalArgumentException notRectangular(final Column column) {
		return new IllegalArgumentException("Array value of " + column.getName()
				+ " must be rectangular: every nested list needs the same number of elements");
	}

	private static Object nested(final Object value, final int dimensions, final Class<?> elementClass,
			final LeafConverter converter) throws SQLException {
		if (dimensions == 0) {
			return Array.newInstance(elementClass, 0);
		}
		final List<Object> elements = toElements(value);
		final Object result = Array.newInstance(elementClass,
				Arrays.copyOf(new int[] { elements.size() }, dimensions));
		for (int i = 0; i < elements.size(); i++) {
			final Object element = elements.get(i);
			Array.set(result, i, dimensions > 1 ? nested(element, dimensions - 1, elementClass, converter)
					: element == null ? null : converter.convert(element));
		}
		return result;
	}

	@FunctionalInterface
	private interface LeafConverter {
		Object convert(Object leaf) throws SQLException;
	}
}
