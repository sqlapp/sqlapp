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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.math.BigDecimal;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;

/**
 * Boundaries of the conversion that depend on the declaration of the column.
 */
class ImportValuesTest {

	private static Object put(final DataType type, final Integer length, final Integer scale, final String text)
			throws Exception {
		final Table table = new Table("t");
		final Column column = new Column("a").setDataType(type).setScale(scale);
		if (length != null) {
			column.setLength(length);
		}
		table.getColumns().add(column);
		final var row = table.newRow();
		new ImportValues(column, null, false).put(row, text);
		return row.get("a");
	}

	private static void accepted(final int precision, final int scale, final String... texts) throws Exception {
		for (final String text : texts) {
			final Object value = put(DataType.DECIMAL, precision, scale, text);
			assertEquals(0, new BigDecimal(text).compareTo((BigDecimal) value), text);
		}
	}

	private static void refused(final DataType type, final Integer precision, final int scale, final String... texts) {
		for (final String text : texts) {
			final var e = assertThrows(ImportValues.InvalidException.class, () -> put(type, precision, scale, text),
					text);
			assertEquals(ImportError.Code.OUT_OF_RANGE, e.code(), text);
		}
	}

	@Test
	void decimalBoundaries() throws Exception {
		accepted(2, 2, "0", "0.00", "-0.0", "0.000", "0E5", ".01", "0.99", "-0.99", "0.990");
		refused(DataType.DECIMAL, 2, 2, "1", "-1.00", "0.001", "0.999");
		accepted(4, 2, "0", "99.99", "99.990", "1E1");
		refused(DataType.DECIMAL, 4, 2, "100", "1E2", "0.001");
		accepted(3, 0, "0.0", "999", "999.0");
		refused(DataType.DECIMAL, 3, 0, "1000", "0.5");
		// Oracle allows a scale above the precision and a negative one.
		accepted(2, 4, "0", "0.0099");
		refused(DataType.DECIMAL, 2, 4, "0.01");
		accepted(2, -2, "0", "9900");
		refused(DataType.DECIMAL, 2, -2, "50", "10000");
	}

	@Test
	void fractionDigitsOfTimes() throws Exception {
		put(DataType.TIMESTAMP, null, 3, "2026-01-02 03:04:05.123");
		put(DataType.TIMESTAMP, null, 0, "2026-01-02 03:04:05.000");
		refused(DataType.TIMESTAMP, null, 3, "2026-01-02 03:04:05.1234");
		refused(DataType.TIMESTAMP, null, 0, "2026-01-02 03:04:05.1");
		put(DataType.TIME, null, 3, "03:04:05.123");
		refused(DataType.TIME, null, 3, "03:04:05.1234");
		refused(DataType.TIME, null, 0, "03:04:05.123");
	}

	@Test
	void rowFreeValidationAndPutEachInvokeColumnConverterExactlyOnce() throws Exception {
		final var calls = new java.util.concurrent.atomic.AtomicInteger();
		final Table table = new Table("t");
		final Column column = new Column("a").setDataType(DataType.VARCHAR);
		column.setConverter(value -> {
			calls.incrementAndGet();
			return value == null ? null : value.toString() + "!";
		});
		table.getColumns().add(column);
		final var values = new ImportValues(column, null, false);
		values.validate("first");
		assertEquals(1, calls.get());
		final var row = table.newRow();
		values.put(row, "second");
		assertEquals(2, calls.get());
		assertEquals("second!", row.get("a"));
		values.validate(null);
		assertEquals(3, calls.get());
		assertEquals("second!", row.get("a"));
		values.put(row, null);
		assertEquals(4, calls.get());
		assertNull(row.get("a"));
	}

	@Test
	void rowFreeValidationRetainsTemporalRepresentabilityChecks() {
		final Table table = new Table("t");
		final Column column = new Column("a").setDataType(DataType.TIME).setScale(0);
		table.getColumns().add(column);
		final var values = new ImportValues(column, null, false);
		final var validation = assertThrows(ImportValues.InvalidException.class, () -> values.validate("03:04:05.123"));
		final var insertion = assertThrows(ImportValues.InvalidException.class,
				() -> values.put(table.newRow(), "03:04:05.123"));
		assertEquals(ImportError.Code.OUT_OF_RANGE, validation.code());
		assertEquals(insertion.code(), validation.code());
	}

	@Test
	void useSqlTimeDialectRefusesSubMillisecondTimeValues() throws Exception {
		final var dialect = new dev.sqlapp.data.db.dialect.Dialect(() -> null) {
			private static final long serialVersionUID = 1L;
			{
				getDbDataTypes().addTime(type -> type.useSqlTime().setMaxPrecision(6));
			}
		};
		final Table table = new Table("t");
		final Column column = new Column("a").setDataType(DataType.TIME).setScale(6);
		table.getColumns().add(column);
		final var values = new ImportValues(column, null, dialect);
		values.put(table.newRow(), "03:04:05.123");
		final var refused = assertThrows(ImportValues.InvalidException.class,
				() -> values.put(table.newRow(), "03:04:05.1234"));
		assertEquals(ImportError.Code.OUT_OF_RANGE, refused.code());
	}
}
