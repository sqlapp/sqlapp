/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.interval;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Duration;
import java.time.Period;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.converter.Converter;
import dev.sqlapp.data.converter.Converters;
import dev.sqlapp.data.converter.IntervalValueConverter;
import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.datatype.MetaType;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;

class IntervalValueColumnTest {
	@Test
	@SuppressWarnings("unchecked")
	void everyIntervalColumnKeepsCanonicalValuesWithoutLegacyProjection() {
		final IntervalValue value = IntervalValue.parse("P-14M3DT-90000.123456S");
		for (DataType type : DataType.values()) {
			if (type.getMetaTtype() != MetaType.INTERVAL)
				continue;
			final Table table = new Table("values");
			final Column column = new Column("value").setDataType(type);
			table.getColumns().add(column);
			final var row = table.newRow();
			row.put(column, value);
			assertSame(value, row.get(column), type.name());
			assertEquals(value.toString(), column.getFormatter().format(value), type.name());
			assertEquals(value, column.getConverter().convertObject(column.getFormatter().format(value)), type.name());
			assertSame(value, ((Converter<?>) column.getConverter()).copy(value), type.name());
			assertEquals(value, ((Converter<?>) column.getConverter()).copy(value.toString()), type.name());
		}
	}

	@Test
	void sqlPayloadsUseTheColumnQualifier() {
		final Column yearToMonth = new Column("value").setDataType(DataType.INTERVAL_YEAR_TO_MONTH);
		assertEquals(new IntervalValue(14, 0, Duration.ZERO), yearToMonth.getConverter().convertObject("1-2"));
		assertEquals(new IntervalValue(-14, 0, Duration.ZERO), yearToMonth.getConverter().convertObject("-1-2"));
		assertNull(yearToMonth.getConverter().convertObject((Object) null));
		final Column dayToSecond = new Column("value").setDataType(DataType.INTERVAL_DAY_TO_SECOND);
		assertEquals(new IntervalValue(0, 0, Duration.parse("PT26H3M4.5S")),
				dayToSecond.getConverter().convertObject("1 02:03:04.5"));
		final Column hour = new Column("value").setDataType(DataType.INTERVAL_HOUR);
		assertEquals(new IntervalValue(0, 0, Duration.ofHours(30)), hour.getConverter().convertObject("30"));
		assertThrows(IllegalArgumentException.class, () -> yearToMonth.getConverter().convertObject("1 02:03"));
		// YEAR TO DAY is not a standard qualifier: canonical text only
		final Column yearToDay = new Column("value").setDataType(DataType.INTERVAL_YEAR_TO_DAY);
		assertEquals(new IntervalValue(14, 3, Duration.ZERO), yearToDay.getConverter().convertObject("P1Y2M3D"));
		assertThrows(java.time.format.DateTimeParseException.class,
				() -> yearToDay.getConverter().convertObject("1-2-3"));
	}

	@Test
	void genericIntervalReadsQualifiedLiteralsAndTheCompleteForm() {
		final Column column = new Column("value").setDataType(DataType.INTERVAL);
		final var converter = column.getConverter();
		assertEquals(new IntervalValue(14, 0, Duration.ZERO), converter.convertObject("INTERVAL '1-2' YEAR TO MONTH"));
		assertEquals(new IntervalValue(0, 0, Duration.parse("-PT252H4M13S")),
				converter.convertObject("interval '-10 12:4:13' day to second"));
		assertEquals(new IntervalValue(0, 0, Duration.ofDays(3)), converter.convertObject("INTERVAL '3' DAY(2)"));
		assertEquals(new IntervalValue(14, 3, Duration.parse("PT4H5M6.25S")),
				converter.convertObject("1-2-3 4:5:6.25"));
		assertEquals(new IntervalValue(-14, -3, Duration.parse("-PT4H5M6S")), converter.convertObject("-1-2-3 4:5:6"));
		assertThrows(java.time.format.DateTimeParseException.class, () -> converter.convertObject("1-2"));
		assertEquals("P14M3DT14706.25S", column.getFormatter().format(converter.convertObject("1-2-3 4:5:6.25")));
	}

	@Test
	void canonicalConverterIsRegisteredAndDoesNotGuessDatabaseText() {
		final var converter = Converters.getDefault().getConverter(IntervalValue.class);
		assertInstanceOf(IntervalValueConverter.class, converter);
		assertNull(converter.convertObject(""));
		assertThrows(java.time.format.DateTimeParseException.class, () -> converter.convertObject(" "));
		final IntervalValue value = IntervalValue.parse("P1DT-1H");
		assertEquals(DataType.INTERVAL, DataType.valueOf(value.getClass()));
		assertSame(value, converter.copy(value));
		assertEquals(value, converter.convertObject(value.toString()));
		assertEquals(new IntervalValue(14, -3, Duration.ZERO), converter.convertObject(Period.of(1, 2, -3)));
		assertEquals(new IntervalValue(0, 0, Duration.ofHours(25)), converter.convertObject(Duration.ofHours(25)));
		assertThrows(java.time.format.DateTimeParseException.class, () -> converter.convertObject("1 day -1 hour"));
		assertThrows(IllegalArgumentException.class, () -> converter.convertObject(42));
	}
}
