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

package dev.sqlapp.data.db.datatype;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.converter.Converters;

public class DataTypeTest {
	@Test
	public void testDistinctNativeTypeIdentities() {
		assertEquals("LINE", DataType.LINE.getTypeName());
		assertEquals(DataType.LINE, new LineType().getDataType());
		assertEquals("LINE", new LineType().getTypeName());
		assertEquals(DataType.MACADDR, new MacAddrType().getDataType());
		assertEquals("MACADDR", new MacAddrType().getTypeName());
		assertEquals(DataType.CIRCLE, new CircleType().getDataType());
		assertEquals("CIRCLE", new CircleType().getTypeName());
	}

	@Test
	public void testToType() {
		assertEquals(DataType.toType("TIMESTAMP_WITH_TIMEZONE"), DataType.TIMESTAMP_WITH_TIMEZONE, "OK");
		assertEquals(DataType.toType("TIMESTAMP WITH TIMEZONE"), DataType.TIMESTAMP_WITH_TIMEZONE, "OK");
		assertEquals(DataType.toType("  TIMESTAMP WITH   TIMEZONE "), DataType.TIMESTAMP_WITH_TIMEZONE, "OK");
		assertEquals(DataType.toType("  TIMESTAMP  "), DataType.TIMESTAMP, "OK");
	}

	@Test
	public void testAll() {
		for (DataType dataType : DataType.values()) {
			StringBuilder builder = new StringBuilder();
			builder.append(dataType);
			if (dataType.isFixedSize()) {
				builder.append(" fixedSize=" + dataType.isFixedSize());
			}
			if (dataType.isFixedScale()) {
				builder.append(" fixedScale=" + dataType.isFixedScale());
			}
			Object defValue = dataType.getDefaultValue();
			if (defValue != null) {
				assertEquals(dataType.getDefaultClass(), defValue.getClass(), "dataType=" + dataType);
			}
			System.out.println(builder.toString());
			assertNotEquals(dataType.getSurrogate(), dataType);
			assertNotEquals(dataType.getUpperSurrogate(), dataType);
		}
	}

	@Test
	public void testGetTypeName() {
		assertEquals("INT", DataType.INT.getTypeName());
	}

	@Test
	public void testDefaultValuesDoNotDependOnTimeZone() {
		final java.util.TimeZone original = java.util.TimeZone.getDefault();
		try {
			for (final String zone : new String[] { "UTC", "Asia/Tokyo", "America/New_York" }) {
				java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone(zone));
				assertEquals("1970-01-01", Converters.standard().convertString(DataType.DATE.getDefaultValue()), zone);
				assertEquals("00:00:00", Converters.standard().convertString(DataType.TIME.getDefaultValue()), zone);
				for (final DataType type : new DataType[] { DataType.TIMESTAMP, DataType.DATETIME,
						DataType.SMALLDATETIME }) {
					assertEquals(java.time.LocalDateTime.of(1970, 1, 1, 0, 0), Converters.standard()
							.convertObject(type.getDefaultValue(), java.time.LocalDateTime.class), type + " " + zone);
				}
			}
		} finally {
			java.util.TimeZone.setDefault(original);
		}
	}

	@Test
	public void testValueOfTemporalClasses() {
		assertEquals(DataType.DATE, DataType.valueOf(java.time.LocalDate.class));
		assertEquals(DataType.DATE, DataType.valueOf(java.sql.Date.class));
		assertEquals(DataType.TIME, DataType.valueOf(java.time.LocalTime.class));
		assertEquals(DataType.TIME, DataType.valueOf(java.sql.Time.class));
		assertEquals(DataType.TIME_WITH_TIMEZONE, DataType.valueOf(java.time.OffsetTime.class));
		assertEquals(DataType.TIMESTAMP_WITH_TIMEZONE, DataType.valueOf(java.time.OffsetDateTime.class));
		assertEquals(DataType.TIMESTAMP_WITH_TIMEZONE, DataType.valueOf(java.time.ZonedDateTime.class));
	}

	@Test
	public void testTimeTextKeepsFraction() {
		final java.time.LocalTime value = java.time.LocalTime.of(12, 34, 56, 123_456_789);
		assertEquals(value, Converters.standard().convertObject(Converters.standard().convertString(value),
				java.time.LocalTime.class));
		final java.sql.Time time = Converters.standard().convertObject(value, java.sql.Time.class);
		assertEquals(123, Math.floorMod(time.getTime(), 1000L));
	}

}
