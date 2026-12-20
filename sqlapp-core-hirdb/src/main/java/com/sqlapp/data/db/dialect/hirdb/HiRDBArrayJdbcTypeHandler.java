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

import java.sql.*;
import java.util.*;
import com.sqlapp.data.db.datatype.JdbcTypeHandler;
import com.sqlapp.data.schemas.Column;

/** Column-aware native repeating-column binding using the JDBC element type. */
public final class HiRDBArrayJdbcTypeHandler implements JdbcTypeHandler {
	private final JdbcTypeHandler scalar;
	private final int jdbcType;

	/**
	 * Creates the native repeating-column adapter.
	 *
	 * @param scalar   scalar handler
	 * @param jdbcType JDBC element type
	 */
	public HiRDBArrayJdbcTypeHandler(JdbcTypeHandler scalar, int jdbcType) {
		this.scalar = Objects.requireNonNull(scalar);
		this.jdbcType = jdbcType;
	}

	@Override
	public boolean supportsOtherJdbcBinding() {
		return scalar.supportsOtherJdbcBinding();
	}

	@Override
	public Object getObject(ResultSet rs, int index) throws SQLException {
		return scalar.getObject(rs, index);
	}

	@Override
	public Object getObject(ResultSet rs, String name) throws SQLException {
		return scalar.getObject(rs, name);
	}

	@Override
	public Object getObject(ResultSet rs, int index, Column column) throws SQLException {
		if (column.getArrayDimension() == 0)
			return scalar.getObject(rs, index, column);
		validate(column);
		var array = rs.getArray(index);
		if (array == null)
			return null;
		// HiRDB 10-00 implements getArray but explicitly does not implement
		// Array.free().
		Object value = array.getArray();
		if (value == null)
			return null;
		if (!value.getClass().isArray())
			throw new SQLException("HiRDB repeating-column JDBC value must be an array");
		int size = java.lang.reflect.Array.getLength(value);
		if (size > column.getArrayDimensionUpperBound())
			throw new SQLException("HiRDB array exceeds modeled bound");
		Object[] result = new Object[size];
		for (int n = 0; n < size; n++) {
			Object element = java.lang.reflect.Array.get(value, n);
			validateElement(element, n);
			result[n] = element;
		}
		return result;
	}

	@Override
	public void setObject(PreparedStatement s, int index, Object value) throws SQLException {
		scalar.setObject(s, index, value);
	}

	@Override
	public void setObject(PreparedStatement s, int index, Object value, Column column) throws SQLException {
		if (column.getArrayDimension() == 0) {
			scalar.setObject(s, index, value, column);
			return;
		}
		validate(column);
		if (value == null) {
			s.setNull(index, jdbcType);
			return;
		}
		Object[] values;
		if (value instanceof Collection<?> items) {
			if (items.size() > column.getArrayDimensionUpperBound())
				throw new SQLException("HiRDB array exceeds modeled bound");
			values = items.toArray();
		} else if (value.getClass().isArray()) {
			int size = java.lang.reflect.Array.getLength(value);
			if (size > column.getArrayDimensionUpperBound())
				throw new SQLException("HiRDB array exceeds modeled bound");
			values = new Object[size];
			for (int n = 0; n < size; n++)
				values[n] = java.lang.reflect.Array.get(value, n);
		} else
			throw new SQLException("HiRDB repeating-column value requires an array or Collection");
		if (values.length > column.getArrayDimensionUpperBound())
			throw new SQLException("HiRDB array exceeds modeled bound");
		for (int n = 0; n < values.length; n++)
			validateElement(values[n], n);
		if (values.length == 0)
			s.setNull(index, jdbcType);
		else {
			Class<?> component = switch (jdbcType) {
			case Types.INTEGER -> Integer.class;
			case Types.SMALLINT -> Short.class;
			case Types.DECIMAL, Types.NUMERIC -> java.math.BigDecimal.class;
			case Types.CHAR, Types.VARCHAR -> String.class;
			case Types.REAL -> Float.class;
			case Types.FLOAT, Types.DOUBLE -> Double.class;
			case Types.DATE -> java.sql.Date.class;
			case Types.TIME -> java.sql.Time.class;
			case Types.TIMESTAMP -> java.sql.Timestamp.class;
			default -> throw new SQLException("Unsupported HiRDB array JDBC element type: " + jdbcType);
			};
			Object typed = java.lang.reflect.Array.newInstance(component, values.length);
			for (int n = 0; n < values.length; n++) {
				Object converted;
				try {
					converted = com.sqlapp.data.converter.Converters.getDefault().convertObject(values[n], component);
					if (converted instanceof Float floatValue && !Float.isFinite(floatValue)
							|| converted instanceof Double doubleValue && !Double.isFinite(doubleValue))
						throw new IllegalArgumentException("HiRDB floating-point arrays require finite values");
					if (converted instanceof java.sql.Timestamp timestamp)
						converted = roundTimestamp(timestamp, column);
				} catch (RuntimeException ex) {
					throw new SQLException("HiRDB array element cannot be converted at index " + n, ex);
				}
				if (values[n] != null && converted == null)
					throw new SQLException("HiRDB array element cannot be converted at index " + n);
				java.lang.reflect.Array.set(typed, n, converted);
			}
			s.setObject(index, typed, jdbcType);
		}
	}

	private static java.sql.Timestamp roundTimestamp(java.sql.Timestamp timestamp, Column column) {
		long precision = column.getLength() == null ? 0 : column.getLength();
		if (precision < 0 || precision > 6)
			throw new IllegalArgumentException("HiRDB TIMESTAMP precision must be 0, 2, 4 or 6");
		int quantum = switch ((int) precision) {
		case 0 -> 1_000_000_000;
		case 2 -> 10_000_000;
		case 4 -> 100_000;
		case 6 -> 1_000;
		default -> throw new IllegalArgumentException("HiRDB TIMESTAMP precision must be 0, 2, 4 or 6");
		};
		long nanos = timestamp.getNanos();
		long rounded = (nanos + quantum / 2) / quantum * quantum;
		return java.sql.Timestamp.from(timestamp.toInstant().plusNanos(rounded - nanos));
	}

	private static void validateElement(Object element, int index) throws SQLException {
		if (element != null && (element.getClass().isArray() || element instanceof Collection<?>))
			throw new SQLException("HiRDB nested arrays are unsupported at index " + index);
	}

	private static void validate(Column c) throws SQLException {
		if (c.getArrayDimension() != 1 || c.getArrayDimensionLowerBound() != 1 || c.getArrayDimensionUpperBound() < 2
				|| c.getArrayDimensionUpperBound() > 30000)
			throw new SQLException("HiRDB repeating columns require inclusive bounds 1..N, 2<=N<=30000");
	}
}
