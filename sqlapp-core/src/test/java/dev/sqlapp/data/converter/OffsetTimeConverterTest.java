/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.converter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Time;
import java.time.LocalTime;
import java.time.OffsetTime;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.schemas.Column;

class OffsetTimeConverterTest {

	private final OffsetTimeConverter converter = new OffsetTimeConverter();

	@Test
	void convertsSqlTimeAndLocalTime() {
		final Time sqlTime = Time.valueOf(LocalTime.of(10, 15, 30));
		final OffsetTime converted = converter.convertObject(sqlTime);
		assertEquals(LocalTime.of(10, 15, 30), converted.toLocalTime());

		final Time withMillis = new Time(sqlTime.getTime() + 456L);
		final OffsetTime convertedWithMillis = converter.convertObject(withMillis);
		assertEquals(LocalTime.of(10, 15, 30, 456_000_000), convertedWithMillis.toLocalTime());

		final OffsetTime fromLocal = converter.convertObject(LocalTime.of(8, 5, 9));
		assertEquals(LocalTime.of(8, 5, 9), fromLocal.toLocalTime());
	}

	@Test
	void standardDialectDisplaysSqlTimeForTimeWithTimeZone() {
		final Dialect dialect = DialectResolver.getInstance().getDialect("standard", 1, 0);
		final Column column = new Column("t").setDataType(DataType.TIME_WITH_TIMEZONE);
		final Time sqlTime = Time.valueOf(LocalTime.of(10, 15, 30));

		final String displayed = dialect.getValueForDisplay(column, sqlTime);
		assertTrue(displayed.startsWith("10:15:30"), displayed);
	}
}
