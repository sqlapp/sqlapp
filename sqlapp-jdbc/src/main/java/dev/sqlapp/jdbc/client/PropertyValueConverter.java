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

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.OffsetTime;
import java.time.temporal.TemporalAccessor;
import java.util.Set;
import java.util.UUID;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.schemas.Column;

/**
 * Strict, lossless conversion from step-4 Schema-validated values to mapped
 * Java property types, used solely for {@link ImportValueValidator}.
 */
final class PropertyValueConverter {

	private static final Set<Class<?>> NUMERIC_TARGETS = Set.of(Byte.class, Short.class, Integer.class, Long.class,
			BigInteger.class, BigDecimal.class, Float.class, Double.class, Number.class, Object.class);

	private PropertyValueConverter() {
	}

	/**
	 * Checks whether the Java value produced by {@link ImportValues} for this
	 * Schema column can be strictly converted to {@code propertyType}.
	 */
	static boolean isCompatible(final Column column, final Class<?> propertyType) {
		final Class<?> target = box(propertyType);
		if (target == Object.class) {
			return true;
		}
		final DataType type = column.getDataType();
		if (type == null || column.getArrayDimension() > 0 || type.isCharacter()) {
			return target == String.class || target == CharSequence.class || target.isEnum() || target == UUID.class;
		}
		if (type.isBinary()) {
			return target == byte[].class;
		}
		if (type.isBoolean()) {
			return target == Boolean.class;
		}
		if (type.isNumeric()) {
			return NUMERIC_TARGETS.contains(target);
		}
		if (type.isDateTime()) {
			final Class<?> defaultClass = type.getDefaultClass();
			if (defaultClass == OffsetDateTime.class) {
				return target == OffsetDateTime.class || target == TemporalAccessor.class;
			}
			if (defaultClass == java.time.Instant.class) {
				return target == java.time.Instant.class || target == java.sql.Timestamp.class
						|| target == TemporalAccessor.class;
			}
			if (defaultClass == OffsetTime.class) {
				return target == OffsetTime.class || target == TemporalAccessor.class;
			}
			if (defaultClass == LocalTime.class) {
				return target == LocalTime.class || target == java.sql.Time.class || target == TemporalAccessor.class;
			}
			if (defaultClass == LocalDate.class) {
				return target == LocalDate.class || target == java.sql.Date.class || target == TemporalAccessor.class;
			}
			return target == LocalDateTime.class || target == java.sql.Timestamp.class
					|| target == TemporalAccessor.class;
		}
		if (type == DataType.UUID) {
			return target == UUID.class || target == String.class || target == CharSequence.class;
		}
		return target == String.class || target == CharSequence.class;
	}

	/**
	 * Converts a stored row value strictly to {@code propertyType}. {@code null} is
	 * returned unchanged (including for primitive property types).
	 */
	@SuppressWarnings({ "unchecked", "rawtypes" })
	static Object convert(final Object value, final Class<?> propertyType) throws ImportValues.InvalidException {
		if (value == null) {
			return null;
		}
		final Class<?> target = box(propertyType);
		if (target.isInstance(value)) {
			return value;
		}
		if (value instanceof Number number) {
			if (value instanceof Float f && target == Double.class) {
				if (!Float.isFinite(f)) {
					throw outOfRange(propertyType);
				}
				return (double) f;
			}
			final BigDecimal bd = toBigDecimal(number, propertyType);
			try {
				if (target == Byte.class) {
					return bd.byteValueExact();
				}
				if (target == Short.class) {
					return bd.shortValueExact();
				}
				if (target == Integer.class) {
					return bd.intValueExact();
				}
				if (target == Long.class) {
					return bd.longValueExact();
				}
				if (target == BigInteger.class) {
					return bd.toBigIntegerExact();
				}
				if (target == BigDecimal.class) {
					return bd;
				}
			} catch (final ArithmeticException e) {
				throw outOfRange(propertyType);
			}
			if (target == Double.class) {
				final double d = bd.doubleValue();
				if (!Double.isFinite(d) || new BigDecimal(d).compareTo(bd) != 0) {
					throw outOfRange(propertyType);
				}
				return d;
			}
			if (target == Float.class) {
				final float f = bd.floatValue();
				if (!Float.isFinite(f) || new BigDecimal((double) f).compareTo(bd) != 0) {
					throw outOfRange(propertyType);
				}
				return f;
			}
		}
		if (value instanceof LocalDate ld && target == java.sql.Date.class) {
			final java.sql.Date sqlDate = java.sql.Date.valueOf(ld);
			if (!sqlDate.toLocalDate().equals(ld)) {
				throw outOfRange(propertyType);
			}
			return sqlDate;
		}
		if (value instanceof java.sql.Date sd && (target == LocalDate.class || target == TemporalAccessor.class)) {
			return sd.toLocalDate();
		}
		if (value instanceof LocalTime lt && target == java.sql.Time.class) {
			if (lt.getNano() != 0) {
				throw outOfRange(propertyType);
			}
			return java.sql.Time.valueOf(lt);
		}
		if (value instanceof java.sql.Time st && (target == LocalTime.class || target == TemporalAccessor.class)) {
			final long millis = Math.floorMod(st.getTime(), 1000L);
			return st.toLocalTime().plusNanos(millis * 1_000_000L);
		}
		if (value instanceof java.time.Instant instant && target == java.sql.Timestamp.class) {
			return java.sql.Timestamp.from(instant);
		}
		if (value instanceof java.sql.Timestamp ts && target == java.time.Instant.class) {
			return ts.toInstant();
		}
		if (value instanceof LocalDateTime ldt && target == java.sql.Timestamp.class) {
			final java.sql.Timestamp ts = java.sql.Timestamp.valueOf(ldt);
			if (!ts.toLocalDateTime().equals(ldt)) {
				throw outOfRange(propertyType);
			}
			return ts;
		}
		if (value instanceof java.sql.Timestamp ts
				&& (target == LocalDateTime.class || target == TemporalAccessor.class)) {
			return ts.toLocalDateTime();
		}
		if (value instanceof UUID uuid && (target == String.class || target == CharSequence.class)) {
			return uuid.toString();
		}
		if (value instanceof String text) {
			if (target.isEnum()) {
				try {
					return Enum.valueOf((Class<Enum>) target, text);
				} catch (final IllegalArgumentException e) {
					throw invalid(propertyType);
				}
			}
			if (target == UUID.class) {
				try {
					return UUID.fromString(text);
				} catch (final IllegalArgumentException e) {
					throw invalid(propertyType);
				}
			}
		}
		throw invalid(propertyType);
	}

	private static BigDecimal toBigDecimal(final Number number, final Class<?> propertyType)
			throws ImportValues.InvalidException {
		if (number instanceof BigDecimal bd) {
			return bd;
		}
		if (number instanceof BigInteger bi) {
			return new BigDecimal(bi);
		}
		if (number instanceof Byte || number instanceof Short || number instanceof Integer || number instanceof Long) {
			return BigDecimal.valueOf(number.longValue());
		}
		if (number instanceof Float f) {
			if (!Float.isFinite(f)) {
				throw outOfRange(propertyType);
			}
			return new BigDecimal((double) f);
		}
		if (number instanceof Double d) {
			if (!Double.isFinite(d)) {
				throw outOfRange(propertyType);
			}
			return new BigDecimal(d);
		}
		throw invalid(propertyType);
	}

	private static ImportValues.InvalidException outOfRange(final Class<?> target) {
		return new ImportValues.InvalidException(ImportError.Code.OUT_OF_RANGE,
				"The value cannot be represented exactly as " + target.getSimpleName());
	}

	private static ImportValues.InvalidException invalid(final Class<?> target) {
		return new ImportValues.InvalidException(ImportError.Code.INVALID_VALUE,
				"Not a valid " + target.getSimpleName());
	}

	private static Class<?> box(final Class<?> type) {
		if (!type.isPrimitive()) {
			return type;
		}
		if (type == int.class)
			return Integer.class;
		if (type == long.class)
			return Long.class;
		if (type == boolean.class)
			return Boolean.class;
		if (type == double.class)
			return Double.class;
		if (type == float.class)
			return Float.class;
		if (type == short.class)
			return Short.class;
		if (type == byte.class)
			return Byte.class;
		if (type == char.class)
			return Character.class;
		return type;
	}
}
