/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.jdbc.client;

import static org.junit.jupiter.api.Assertions.*;

import java.io.Reader;
import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.time.LocalTime;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Table;

class ExportValuesTest {
	private static ResultSet result(final String method, final Object value) {
		return (ResultSet) Proxy.newProxyInstance(ResultSet.class.getClassLoader(), new Class<?>[] { ResultSet.class },
				(proxy, called, args) -> {
					if (!method.equals(called.getName()))
						throw new AssertionError("Unexpected read: " + called);
					return value;
				});
	}

	private static Column column(final DataType type) {
		final Table table = new Table("data");
		final Column column = new Column("value").setDataType(type);
		table.getColumns().add(column);
		return column;
	}

	@Test
	void negativeDecimalScaleAndIntegerCanonicalText() throws Exception {
		final Column decimal = column(DataType.DECIMAL).setLength(2).setScale(-2);
		assertEquals("9900", new ExportValues(decimal).read(result("getBigDecimal", new BigDecimal("9.9E+3")), 1, 1));
		assertEquals("-42",
				new ExportValues(column(DataType.INT)).read(result("getBigDecimal", new BigDecimal("-42.00")), 1, 1));
	}

	@Test
	void fractionalLocalTimeAndUnknownTypesAreRejected() {
		final var failure = assertThrows(SqlappJdbcException.class, () -> new ExportValues(column(DataType.TIME))
				.read(result("getObject", LocalTime.of(1, 2, 3, 123456789)), 1, 7));
		assertTrue(failure.getMessage().contains("row 7, column value"));
		assertFalse(failure.getMessage().contains("123456789"));
		assertNull(failure.getCause());
		assertThrows(IllegalArgumentException.class, () -> ExportValues.requireSupported(column(DataType.DOUBLE)));
		assertThrows(IllegalArgumentException.class, () -> ExportValues.requireSupported(new Column("unknown")));
	}

	@Test
	void textReaderIsBoundedAndClosedBeforeUnboundedInputCanBeCollected() {
		final AtomicInteger read = new AtomicInteger();
		final AtomicInteger closed = new AtomicInteger();
		final Reader source = new Reader() {
			@Override
			public int read(final char[] target, final int offset, final int length) {
				java.util.Arrays.fill(target, offset, offset + length, 'x');
				read.addAndGet(length);
				return length;
			}

			@Override
			public void close() {
				closed.incrementAndGet();
			}
		};
		assertThrows(SqlappJdbcException.class,
				() -> new ExportValues(column(DataType.VARCHAR)).read(result("getCharacterStream", source), 1, 1));
		assertTrue(read.get() <= DelimitedReader.MAX_FIELD_LENGTH + 8192);
		assertEquals(1, closed.get());
	}

	@Test
	void detachedColumnNeedsNoRowAndValidatorDoesNotRetainEarlierValues() throws Exception {
		final var codec = new ExportValues(new Column("text").setDataType(DataType.VARCHAR).setLength(3));
		assertEquals("abc", codec.read(result("getCharacterStream", new java.io.StringReader("abc")), 1, 1));
		assertThrows(SqlappJdbcException.class,
				() -> codec.read(result("getCharacterStream", new java.io.StringReader("long")), 1, 2));
		assertNull(codec.read(result("getCharacterStream", null), 1, 3));
		assertEquals("", codec.read(result("getCharacterStream", new java.io.StringReader("")), 1, 4));
	}
}
