/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.health;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.Objects;

/**
 * A column filled by a sequence, with the whole numbers its type can hold.
 *
 * @param schema   schema of the table
 * @param table    table name
 * @param column   column name
 * @param typeName type as shown in reports
 * @param min      lowest value, or {@code null} when the type sets no known
 *                 limit
 * @param max      highest value, or {@code null} when the type sets no known
 *                 limit
 */
public record ColumnRange(String schema, String table, String column, String typeName, BigDecimal min,
		BigDecimal max) {

	public ColumnRange {
		Objects.requireNonNull(table, "table");
		Objects.requireNonNull(column, "column");
		if ((min == null) != (max == null)) {
			throw new IllegalArgumentException("min and max must be set together: " + table + "." + column);
		}
	}

	/** A signed integer type of the given number of bits. */
	public static ColumnRange signed(final String schema, final String table, final String column,
			final String typeName, final int bits) {
		final BigInteger bound = BigInteger.ONE.shiftLeft(bits - 1);
		return new ColumnRange(schema, table, column, typeName, new BigDecimal(bound.negate()),
				new BigDecimal(bound.subtract(BigInteger.ONE)));
	}

	/** A decimal type with the given number of digits before the decimal point. */
	public static ColumnRange digits(final String schema, final String table, final String column,
			final String typeName, final int digits) {
		final BigDecimal max = BigDecimal.TEN.pow(Math.max(0, digits)).subtract(BigDecimal.ONE);
		return new ColumnRange(schema, table, column, typeName, max.negate(), max);
	}

	/** A type whose limit is not known or does not exist. */
	public static ColumnRange unlimited(final String schema, final String table, final String column,
			final String typeName) {
		return new ColumnRange(schema, table, column, typeName, null, null);
	}

	public String displayName() {
		return (schema == null ? "" : schema + ".") + table + "." + column;
	}
}
