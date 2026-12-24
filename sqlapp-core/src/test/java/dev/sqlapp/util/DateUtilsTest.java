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

package dev.sqlapp.util;

import static dev.sqlapp.util.DateUtils.format;
import static dev.sqlapp.util.DateUtils.parse;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Time;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.text.ParseException;
import java.util.Date;
import java.util.TimeZone;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

public class DateUtilsTest {

	private TimeZone timeZone;

	@BeforeEach
	public void before() {
		timeZone = TimeZone.getDefault();
		TimeZone.setDefault(TimeZone.getTimeZone("GMT"));
	}

	@Test
	public void testFormatDate() throws ParseException {
		Date date = parse("2011-05-02", "yyyy-MM-dd");
		assertEquals("2011-05-02", format(date, "yyyy-MM-dd"));
	}

	@Test
	public void testTimeTest() throws ParseException {
		Time tm = new Time(0);
		assertEquals("00:00:00", format(tm, "HH:mm:ss"));
		Time tmNext = DateUtils.addDays(tm, 1);
		assertEquals("00:00:00.000", format(tmNext, "HH:mm:ss.SSS"));
		assertTrue(tmNext.compareTo(tm) > 0);
		Time tmNext2 = DateUtils.addMilliSeconds(tmNext, -1);
		assertEquals("23:59:59.999", format(tmNext2, "HH:mm:ss.SSS"));
	}

	@Test
	public void toLocalDateTimeKeepsTheWallClockOfJdbcValues() {
		final Timestamp timestamp = Timestamp.valueOf("2026-12-24 10:20:30.123456789");
		assertEquals(LocalDateTime.of(2026, 12, 24, 10, 20, 30, 123_456_789), DateUtils.toLocalDateTime(timestamp));
		assertEquals(LocalDateTime.of(2026, 12, 24, 0, 0),
				DateUtils.toLocalDateTime(java.sql.Date.valueOf("2026-12-24")));
		assertEquals(LocalDateTime.of(1970, 1, 1, 10, 20, 30), DateUtils.toLocalDateTime(Time.valueOf("10:20:30")));
		assertEquals(LocalDateTime.of(2026, 12, 24, 10, 20, 30),
				DateUtils.toLocalDateTime(new Date(Timestamp.valueOf("2026-12-24 10:20:30").getTime())));
		assertNull(DateUtils.toLocalDateTime(null));
	}

	@Test
	public void formatsLocalDateTime() {
		final LocalDateTime value = LocalDateTime.of(2026, 1, 2, 3, 4, 5);
		assertEquals("2026-01-02 03:04:05", format(value));
		assertEquals("2026/01/02", format(value, "uuuu/MM/dd"));
		assertNull(format((LocalDateTime) null));
	}

	@AfterEach
	public void after() {
		TimeZone.setDefault(timeZone);
	}

}
