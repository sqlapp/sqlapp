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

package dev.sqlapp.data.converter;

import static dev.sqlapp.util.CommonUtils.newTimestamp;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZonedDateTime;
import java.util.Calendar;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.TimeZone;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import dev.sqlapp.config.SqlappConfig;

import dev.sqlapp.TestCaseBase;
import dev.sqlapp.util.DateUtils;
import dev.sqlapp.util.JavaTimeUtils;

public class ConvertersTest extends TestCaseBase {
	private static class ParentValue {
	}

	private static class ChildValue extends ParentValue {
	}

	@Test
	void configuredDefaultAndLocalRegistriesRemainIndependentFromStandard() {
		Converters local = new Converters();
		Converter<?> localFallback = local.getConverter(ChildValue.class);
		Converter<?> standardFallback = Converters.standard().getConverter(ChildValue.class);
		Converter<?> converter = new DefaultConverter();
		try {
			SqlappConfig.setDefault(SqlappConfig.builder()
					.converters(c -> c.put(ParentValue.class, converter))
					.build());
			assertSame(converter, SqlappConfig.getDefault().getConverters().getConverter(ChildValue.class));
			assertSame(standardFallback, Converters.standard().getConverter(ChildValue.class));
			assertSame(localFallback, local.getConverter(ChildValue.class));
		} finally {
			SqlappConfig.resetDefault();
		}
	}

	@Test
	void registrySnapshotCannotBeMutatedAndDoesNotFollowRegistrations() {
		Converters converters = new Converters();
		Map<Class<?>, Converter<?>> snapshot = converters.getConverterMap();
		assertThrows(UnsupportedOperationException.class, () -> snapshot.clear());
		Converter<?> converter = new DefaultConverter();
		converters.put(ParentValue.class, converter);
		assertFalse(snapshot.containsKey(ParentValue.class));
		assertSame(converter, converters.getConverter(ParentValue.class));
	}

	@Test
	void registrationInvalidatesMissingAndInheritedLookups() {
		Converters converters = new Converters();
		converters.getConverter(ChildValue.class);
		Converter<?> first = new DefaultConverter();
		converters.put(ParentValue.class, first);
		assertSame(first, converters.getConverter(ChildValue.class));
		assertFalse(converters.getConverterMap().containsKey(ChildValue.class));
		Converter<?> second = new DefaultConverter();
		converters.put(ParentValue.class, second);
		assertSame(second, converters.getConverter(ChildValue.class));
		Converter<?> exact = new DefaultConverter();
		converters.put(ChildValue.class, exact);
		converters.put(ParentValue.class, first);
		assertSame(exact, converters.getConverter(ChildValue.class));
	}

	@Test
	void replacementCopiesRegistrationsAndInvalidatesBothLookupCaches() {
		Converters converters = new Converters();
		Converter<?> first = new DefaultConverter();
		converters.put(ParentValue.class, first);
		assertSame(first, converters.getConverter(ChildValue.class));
		converters.setConverterMap(Map.of());
		Converter<?> fallback = converters.getConverter(ChildValue.class);
		Converter<?> second = new DefaultConverter();
		Map<Class<?>, Converter<?>> registrations = new HashMap<>();
		registrations.put(ParentValue.class, second);
		converters.setConverterMap(registrations);
		registrations.clear();
		assertSame(second, converters.getConverter(ChildValue.class));
		converters.setConverterMap(Map.of());
		assertSame(fallback, converters.getConverter(ChildValue.class));
	}

	@Test
	void invalidRegistrationsLeaveExistingRegistryUnchanged() {
		Converters converters = new Converters();
		Map<Class<?>, Converter<?>> before = converters.getConverterMap();
		assertThrows(NullPointerException.class, () -> converters.setConverterMap(null));
		Map<Class<?>, Converter<?>> invalid = new HashMap<>();
		invalid.put(ParentValue.class, null);
		assertThrows(NullPointerException.class, () -> converters.setConverterMap(invalid));
		invalid.clear();
		invalid.put(null, new DefaultConverter());
		assertThrows(NullPointerException.class, () -> converters.setConverterMap(invalid));
		assertThrows(NullPointerException.class, () -> converters.put(ParentValue.class, null));
		assertThrows(NullPointerException.class, () -> converters.put((Class<?>) null, new DefaultConverter()));
		assertEquals(before, converters.getConverterMap());
	}

	/**
	 * テスト開始時に状態を初期化します。
	 */
	@BeforeEach
	public void setUpTestCaseBase() {
		setTimeZoneJST();
	}

	/**
	 * 全コンバータ変換テスト
	 */
	@SuppressWarnings({ "unchecked", "rawtypes" })
	@Test
	public void testAll() {
		Converters converters = new Converters();
		Map<Class<?>, Converter<?>> converterMap = converters.getConverterMap();
		for (Map.Entry<Class<?>, Converter<?>> entry : converterMap.entrySet()) {
			Converter converter = entry.getValue();
			if (OptionalLong.class.isAssignableFrom(entry.getKey())) {
				assertEquals(OptionalLong.empty(), converter.convertObject(null));
			} else if (OptionalInt.class.isAssignableFrom(entry.getKey())) {
				assertEquals(OptionalInt.empty(), converter.convertObject(null));
			} else if (OptionalDouble.class.isAssignableFrom(entry.getKey())) {
				assertEquals(OptionalDouble.empty(), converter.convertObject(null));
			} else if (Optional.class.isAssignableFrom(entry.getKey())) {
				assertEquals(Optional.empty(), converter.convertObject(null));
			} else if (!entry.getKey().isPrimitive()) {
				assertNull(converter.convertObject(null));
				assertNull(converter.format(null));
			} else {
				assertNotNull(converter.convertObject(null));
			}
			converter.convertObject("");
			converter.setDefaultValue(null);
		}
	}

	/**
	 * ZonedDateTime変換テスト
	 */
	@Test
	public void testZonedDateTime() {
		Converters converters = new Converters();
		String dateText = "2011-01-02T12:30:15";
		ZonedDateTime dateTime = converters.convertObject(dateText, ZonedDateTime.class);
		assertEquals(dateText, JavaTimeUtils.format(dateTime, "yyyy-MM-dd'T'HH:mm:ss"));
		assertEquals("2011-01-02T12:30:15+09:00[Asia/Tokyo]", dateTime.toString());
		// RFC_1123_DATE_TIME
		dateText = "Tue, 3 Jun 2016 11:05:30 GMT";
		dateTime = converters.convertObject(dateText, ZonedDateTime.class);
		assertEquals("2016-06-03T11:05:30", JavaTimeUtils.format(dateTime, "yyyy-MM-dd'T'HH:mm:ss"));
		assertEquals("2016-06-03T11:05:30Z", dateTime.toString());
		// ISO_INSTANT
		dateText = "2011-12-03T10:15:30Z";
		dateTime = converters.convertObject(dateText, ZonedDateTime.class);
		assertEquals("2011-12-03T10:15:30", JavaTimeUtils.format(dateTime, "yyyy-MM-dd'T'HH:mm:ss"));
		assertEquals("2011-12-03T10:15:30Z", dateTime.toString());
		//
		dateText = "2011-1-2T2:3:1";
		dateTime = converters.convertObject(dateText, ZonedDateTime.class);
		assertEquals("2011-01-02T02:03:01", JavaTimeUtils.format(dateTime, "yyyy-MM-dd'T'HH:mm:ss"));
		assertEquals("2011-01-02T02:03:01+09:00[Asia/Tokyo]", dateTime.toString());
		//
		dateText = "2011-01-02T12:30:15+0000";
		dateTime = converters.convertObject(dateText, ZonedDateTime.class);
		assertEquals("2011-01-02 12:30:15 +00:00[Z]", converters.convertString(dateTime));
		//
		dateText = "2011-01-02T12:30:15+10:00";
		dateTime = converters.convertObject(dateText, ZonedDateTime.class);
		assertEquals("2011-01-02 12:30:15 +10:00[+10:00]", converters.convertString(dateTime));
		//
		dateText = "2011-01-02T12:30:15+09:00[Asia/Tokyo]";
		dateTime = converters.convertObject(dateText, ZonedDateTime.class);
		assertEquals("2011-01-02 12:30:15 +09:00[JST]", converters.convertString(dateTime));
		assertEquals("2011-01-02T12:30:15+09:00[Asia/Tokyo]", dateTime.toString());
		//
		dateText = "2011-01-02T12:30:15+01:00 GMT";
		dateTime = converters.convertObject(dateText, ZonedDateTime.class);
		assertEquals("2011-01-02 12:30:15 +01:00[+01:00]", converters.convertString(dateTime));
		assertEquals("2011-01-02T12:30:15+01:00", dateTime.toString());
		//
		dateText = "2011-01-02T12:30:15.123+0100";
		dateTime = converters.convertObject(dateText, ZonedDateTime.class);
		assertEquals("2011-01-02 12:30:15.123 +01:00[+01:00]", converters.convertString(dateTime));
		assertEquals("2011-01-02T12:30:15.123+01:00", dateTime.toString());
		assertEquals(123000000, dateTime.getNano());
		//
		dateText = "2011-01-02T12:30:15.000+0100";
		dateTime = converters.convertObject(dateText, ZonedDateTime.class);
		assertEquals("2011-01-02T12:30:15+01:00", dateTime.toString());
		assertEquals(0, dateTime.getNano());
		//
		dateText = "2011-02-02T13:30:16";
		dateTime = converters.convertObject(dateText, ZonedDateTime.class);
		assertEquals("2011-02-02 13:30:16 +09:00[JST]", converters.convertString(dateTime));
		//
		dateText = "2011-02-02 13:30:16 Z";
		dateTime = converters.convertObject(dateText, ZonedDateTime.class);
		assertEquals("2011-02-02 13:30:16 +00:00[Z]", converters.convertString(dateTime));
		//
		dateText = "2011-02-02T13:30";
		dateTime = converters.convertObject(dateText, ZonedDateTime.class);
		assertEquals("2011-02-02 13:30:00 +09:00[JST]", converters.convertString(dateTime));
		//
		dateText = "2011-02-02 13:30";
		dateTime = converters.convertObject(dateText, ZonedDateTime.class);
		assertEquals("2011-02-02 13:30:00 +09:00[JST]", converters.convertString(dateTime));
	}

	/**
	 * OffsetDateTime変換テスト
	 */
	@Test
	public void testOffsetDateTime() {
		Converters converters = new Converters();
		String dateText = "2011-01-02T12:30:15";
		OffsetDateTime dateTime = converters.convertObject(dateText, OffsetDateTime.class);
		assertEquals(dateText, JavaTimeUtils.format(dateTime, "yyyy-MM-dd'T'HH:mm:ss"));
		assertEquals("2011-01-02 12:30:15 +09:00", converters.convertString(dateTime));
		assertEquals("2011-01-02T12:30:15+09:00", dateTime.toString());
		// RFC_1123_DATE_TIME
		dateText = "Tue, 3 Jun 2016 11:05:30 GMT";
		dateTime = converters.convertObject(dateText, OffsetDateTime.class);
		assertEquals("2016-06-03T11:05:30", JavaTimeUtils.format(dateTime, "yyyy-MM-dd'T'HH:mm:ss"));
		assertEquals("2016-06-03T11:05:30Z", dateTime.toString());
		// ISO_INSTANT
		dateText = "2011-12-03T10:15:30Z";
		dateTime = converters.convertObject(dateText, OffsetDateTime.class);
		assertEquals("2011-12-03T10:15:30", JavaTimeUtils.format(dateTime, "yyyy-MM-dd'T'HH:mm:ss"));
		assertEquals("2011-12-03T10:15:30Z", dateTime.toString());
		//
		dateText = "2011-1-2T2:3:1";
		dateTime = converters.convertObject(dateText, OffsetDateTime.class);
		assertEquals("2011-01-02T02:03:01", JavaTimeUtils.format(dateTime, "yyyy-MM-dd'T'HH:mm:ss"));
		assertEquals("2011-01-02 02:03:01 +09:00", converters.convertString(dateTime));
		assertEquals("2011-01-02T02:03:01+09:00", dateTime.toString());
		//
		dateText = "2011-01-02T12:30:15+0000";
		dateTime = converters.convertObject(dateText, OffsetDateTime.class);
		assertEquals("2011-01-02 12:30:15 Z", converters.convertString(dateTime));
		//
		dateText = "2011-01-02T12:30:15+10:00";
		dateTime = converters.convertObject(dateText, OffsetDateTime.class);
		assertEquals("2011-01-02 12:30:15 +10:00", converters.convertString(dateTime));
		//
		dateText = "2011-01-02T12:30:15+09:00[Asia/Tokyo]";
		dateTime = converters.convertObject(dateText, OffsetDateTime.class);
		assertEquals("2011-01-02 12:30:15 +09:00", converters.convertString(dateTime));
		assertEquals("2011-01-02T12:30:15+09:00", dateTime.toString());
		//
		dateText = "2011-01-02T12:30:15+01:00 GMT";
		dateTime = converters.convertObject(dateText, OffsetDateTime.class);
		assertEquals("2011-01-02 12:30:15 +01:00", converters.convertString(dateTime));
		assertEquals("2011-01-02T12:30:15+01:00", dateTime.toString());
		//
		dateText = "2011-01-02T12:30:15.123+0100";
		dateTime = converters.convertObject(dateText, OffsetDateTime.class);
		assertEquals("2011-01-02 12:30:15.123 +01:00", converters.convertString(dateTime));
		assertEquals("2011-01-02T12:30:15.123+01:00", dateTime.toString());
		assertEquals(123000000, dateTime.getNano());
		//
		dateText = "2011-01-02T12:30:15.000+0100";
		dateTime = converters.convertObject(dateText, OffsetDateTime.class);
		assertEquals("2011-01-02T12:30:15+01:00", dateTime.toString());
		assertEquals(0, dateTime.getNano());
		//
		dateText = "2011-02-02T13:30:16";
		dateTime = converters.convertObject(dateText, OffsetDateTime.class);
		assertEquals("2011-02-02 13:30:16 +09:00", converters.convertString(dateTime));
		//
		dateText = "2011-02-02 13:30:16 Z";
		dateTime = converters.convertObject(dateText, OffsetDateTime.class);
		assertEquals("2011-02-02 13:30:16 Z", converters.convertString(dateTime));
		//
		dateText = "2011-02-02T13:30";
		dateTime = converters.convertObject(dateText, OffsetDateTime.class);
		assertEquals("2011-02-02 13:30:00 +09:00", converters.convertString(dateTime));
		//
		dateText = "2011-02-02 13:30";
		dateTime = converters.convertObject(dateText, OffsetDateTime.class);
		assertEquals("2011-02-02 13:30:00 +09:00", converters.convertString(dateTime));
	}

	/**
	 * LocalDateTime変換テスト
	 */
	@Test
	public void testLocalDateTime() {
		Converters converters = new Converters();
		String dateText = "2011-01-02T12:30:15";
		LocalDateTime dateTime = converters.convertObject(dateText, LocalDateTime.class);
		assertEquals(dateText, JavaTimeUtils.format(dateTime, "yyyy-MM-dd'T'HH:mm:ss"));
		assertEquals("2011-01-02 12:30:15", converters.convertString(dateTime));
		assertEquals("2011-01-02T12:30:15", dateTime.toString());
		// RFC_1123_DATE_TIME
		dateText = "Tue, 3 Jun 2016 11:05:30 GMT";
		dateTime = converters.convertObject(dateText, LocalDateTime.class);
		assertEquals("2016-06-03T11:05:30", JavaTimeUtils.format(dateTime, "yyyy-MM-dd'T'HH:mm:ss"));
		assertEquals("2016-06-03T11:05:30", dateTime.toString());
		// ISO_INSTANT
		dateText = "2011-12-03T10:15:30Z";
		dateTime = converters.convertObject(dateText, LocalDateTime.class);
		assertEquals("2011-12-03T10:15:30", JavaTimeUtils.format(dateTime, "yyyy-MM-dd'T'HH:mm:ss"));
		assertEquals("2011-12-03T10:15:30", dateTime.toString());
		//
		dateText = "2011-1-2T2:3:1";
		dateTime = converters.convertObject(dateText, LocalDateTime.class);
		assertEquals("2011-01-02T02:03:01", JavaTimeUtils.format(dateTime, "yyyy-MM-dd'T'HH:mm:ss"));
		assertEquals("2011-01-02 02:03:01", converters.convertString(dateTime));
		assertEquals("2011-01-02T02:03:01", dateTime.toString());
		//
		dateText = "2011-01-02T12:30:15+0000";
		dateTime = converters.convertObject(dateText, LocalDateTime.class);
		assertEquals("2011-01-02 12:30:15", converters.convertString(dateTime));
		//
		dateText = "2011-01-02T12:30:15+10:00";
		dateTime = converters.convertObject(dateText, LocalDateTime.class);
		assertEquals("2011-01-02 12:30:15", converters.convertString(dateTime));
		//
		dateText = "2011-01-02T12:30:15+09:00[Asia/Tokyo]";
		dateTime = converters.convertObject(dateText, LocalDateTime.class);
		assertEquals("2011-01-02 12:30:15", converters.convertString(dateTime));
		assertEquals("2011-01-02T12:30:15", dateTime.toString());
		//
		dateText = "2011-01-02T12:30:15+01:00 GMT";
		dateTime = converters.convertObject(dateText, LocalDateTime.class);
		assertEquals("2011-01-02 12:30:15", converters.convertString(dateTime));
		assertEquals("2011-01-02T12:30:15", dateTime.toString());
		//
		dateText = "2011-01-02T12:30:15.123+0100";
		dateTime = converters.convertObject(dateText, LocalDateTime.class);
		assertEquals("2011-01-02 12:30:15.123", converters.convertString(dateTime));
		assertEquals("2011-01-02T12:30:15.123", dateTime.toString());
		assertEquals(123000000, dateTime.getNano());
		//
		dateText = "2011-01-02T12:30:15.000+0100";
		dateTime = converters.convertObject(dateText, LocalDateTime.class);
		assertEquals("2011-01-02T12:30:15", dateTime.toString());
		assertEquals(0, dateTime.getNano());
		//
		dateText = "2011-02-02T13:30:16";
		dateTime = converters.convertObject(dateText, LocalDateTime.class);
		assertEquals("2011-02-02 13:30:16", converters.convertString(dateTime));
		//
		dateText = "2011-02-02 13:30:16 Z";
		dateTime = converters.convertObject(dateText, LocalDateTime.class);
		assertEquals("2011-02-02 13:30:16", converters.convertString(dateTime));
		//
		dateText = "2011-02-02T13:30";
		dateTime = converters.convertObject(dateText, LocalDateTime.class);
		assertEquals("2011-02-02 13:30:00", converters.convertString(dateTime));
		//
		dateText = "2011-02-02 13:30";
		dateTime = converters.convertObject(dateText, LocalDateTime.class);
		assertEquals("2011-02-02 13:30:00", converters.convertString(dateTime));
	}

	/**
	 * Date変換テスト
	 */
	@Test
	public void testDate() {
		Converters converters = new Converters();
		String dateText = "2011-01-02T12:30:15";
		Date dateTime = converters.convertObject(dateText, Date.class);
		assertEquals(dateText, DateUtils.format(dateTime, "yyyy-MM-dd'T'HH:mm:ss"));
		// RFC_1123_DATE_TIME
		dateText = "Tue, 3 Jun 2016 11:05:30 GMT";
		dateTime = converters.convertObject(dateText, Date.class);
		assertEquals("2016-06-03T20:05:30", DateUtils.format(dateTime, "yyyy-MM-dd'T'HH:mm:ss"));
		assertEquals("2016-06-03 20:05:30", converters.convertString(dateTime));
		// ISO_INSTANT
		dateText = "2011-12-03T10:15:30Z";
		dateTime = converters.convertObject(dateText, Date.class);
		assertEquals("2011-12-03T19:15:30", DateUtils.format(dateTime, "yyyy-MM-dd'T'HH:mm:ss"));
		assertEquals("2011-12-03 19:15:30", converters.convertString(dateTime));
		//
		dateText = "2011-1-2T2:3:1";
		dateTime = converters.convertObject(dateText, Date.class);
		assertEquals("2011-01-02T02:03:01", DateUtils.format(dateTime, "yyyy-MM-dd'T'HH:mm:ss"));
		assertEquals("2011-01-02 02:03:01", converters.convertString(dateTime));
		//
		dateText = "2011-01-02T12:30:15+0000";
		dateTime = converters.convertObject(dateText, Date.class);
		assertEquals("2011-01-02 21:30:15", converters.convertString(dateTime));
		//
		dateText = "2011-01-02T12:30:15+10:00";
		dateTime = converters.convertObject(dateText, Date.class);
		assertEquals("2011-01-02 11:30:15", converters.convertString(dateTime));
		//
		dateText = "2011-01-02T12:30:15+09:00[Asia/Tokyo]";
		dateTime = converters.convertObject(dateText, Date.class);
		assertEquals("2011-01-02 12:30:15", converters.convertString(dateTime));
		assertEquals("Sun Jan 02 12:30:15 JST 2011", dateTime.toString());
		//
		dateText = "2011-01-02T12:30:15+01:00 GMT";
		dateTime = converters.convertObject(dateText, Date.class);
		assertEquals("2011-01-02 20:30:15", converters.convertString(dateTime));
		assertEquals("Sun Jan 02 20:30:15 JST 2011", dateTime.toString());
		//
		dateText = "2011-01-02T12:30:15.123+0100";
		dateTime = converters.convertObject(dateText, Date.class);
		assertEquals("2011-01-02 20:30:15.123", converters.convertString(dateTime));
		assertEquals("Sun Jan 02 20:30:15 JST 2011", dateTime.toString());
		Calendar cal = Calendar.getInstance();
		cal.setTime(dateTime);
		assertEquals(123, cal.get(Calendar.MILLISECOND));
		//
		dateText = "2011-01-02T12:30:15.000+0100";
		dateTime = converters.convertObject(dateText, Date.class);
		assertEquals("2011-01-02 20:30:15", converters.convertString(dateTime));
		//
		dateText = "2011-02-02T13:30:16";
		dateTime = converters.convertObject(dateText, Date.class);
		assertEquals("2011-02-02 13:30:16", converters.convertString(dateTime));
		//
		dateText = "2011-02-02 13:30:16";
		dateTime = converters.convertObject(dateText, Date.class);
		assertEquals("2011-02-02 13:30:16", converters.convertString(dateTime));
		//
		dateText = "2011-02-02T13:30";
		dateTime = converters.convertObject(dateText, Date.class);
		assertEquals("2011-02-02 13:30:00", converters.convertString(dateTime));
		//
		dateText = "2011-02-02 13:30";
		dateTime = converters.convertObject(dateText, Date.class);
		assertEquals("2011-02-02 13:30:00", converters.convertString(dateTime));
	}

	/**
	 * Timestamp変換テスト
	 */
	@Test
	public void testTimestamp() {
		Converters converters = new Converters();
		String dateText = "2011-01-02 12:30:15.123456789";
		Timestamp timestamp = converters.convertObject(dateText, Timestamp.class);
		assertEquals(dateText, timestamp.toString());
		dateText = "2012-08-04 10:09:37.726";
		timestamp = converters.convertObject(dateText, Timestamp.class);
		assertEquals(dateText, timestamp.toString());
		//
		timestamp = newTimestamp();
		dateText = converters.convertString(timestamp);
		assertEquals(timestamp, converters.convertObject(dateText, Timestamp.class));
	}

	/**
	 * ZonedDateTime変換テスト
	 */
	@Test
	public void testTimestamp2() {
		Converters converters = new Converters();
		String dateText = "2011-01-02T12:30:15";
		Timestamp dateTime = converters.convertObject(dateText, Timestamp.class);
		assertEquals(dateText, DateUtils.format(dateTime, "yyyy-MM-dd'T'HH:mm:ss"));
		// RFC_1123_DATE_TIME
		dateText = "Tue, 3 Jun 2016 11:05:30 GMT";
		dateTime = converters.convertObject(dateText, Timestamp.class);
		assertEquals("2016-06-03T20:05:30", DateUtils.format(dateTime, "yyyy-MM-dd'T'HH:mm:ss"));
		assertEquals("2016-06-03 20:05:30", converters.convertString(dateTime));
		// ISO_INSTANT
		dateText = "2011-12-03T10:15:30Z";
		dateTime = converters.convertObject(dateText, Timestamp.class);
		assertEquals("2011-12-03T19:15:30", DateUtils.format(dateTime, "yyyy-MM-dd'T'HH:mm:ss"));
		assertEquals("2011-12-03 19:15:30", converters.convertString(dateTime));
		//
		dateText = "2011-1-2T2:3:1";
		dateTime = converters.convertObject(dateText, Timestamp.class);
		assertEquals("2011-01-02T02:03:01", DateUtils.format(dateTime, "yyyy-MM-dd'T'HH:mm:ss"));
		assertEquals("2011-01-02 02:03:01", converters.convertString(dateTime));
		//
		dateText = "2011-01-02T12:30:15+0000";
		dateTime = converters.convertObject(dateText, Timestamp.class);
		assertEquals("2011-01-02 21:30:15", converters.convertString(dateTime));
		//
		dateText = "2011-01-02T12:30:15+10:00";
		dateTime = converters.convertObject(dateText, Timestamp.class);
		assertEquals("2011-01-02 11:30:15", converters.convertString(dateTime));
		//
		dateText = "2011-01-02T12:30:15+09:00[Asia/Tokyo]";
		dateTime = converters.convertObject(dateText, Timestamp.class);
		assertEquals("2011-01-02 12:30:15", converters.convertString(dateTime));
		//
		dateText = "2011-01-02T12:30:15+01:00 GMT";
		dateTime = converters.convertObject(dateText, Timestamp.class);
		assertEquals("2011-01-02 20:30:15", converters.convertString(dateTime));
		//
		dateText = "2011-01-02T12:30:15.123+0100";
		dateTime = converters.convertObject(dateText, Timestamp.class);
		assertEquals("2011-01-02 20:30:15.123", converters.convertString(dateTime));
		assertEquals(123000000, dateTime.getNanos());
		//
		dateText = "2011-01-02 12:30:15.123456789";
		dateTime = converters.convertObject(dateText, Timestamp.class);
		assertEquals("2011-01-02 12:30:15.123456789", converters.convertString(dateTime));
		assertEquals(123456789, dateTime.getNanos());
		//
		dateText = "2011-01-02T12:30:15.000+0100";
		dateTime = converters.convertObject(dateText, Timestamp.class);
		assertEquals("2011-01-02 20:30:15", converters.convertString(dateTime));
		//
		dateText = "2011-02-02T13:30:16";
		dateTime = converters.convertObject(dateText, Timestamp.class);
		assertEquals("2011-02-02 13:30:16", converters.convertString(dateTime));
		//
		dateText = "2011-02-02 13:30:16.000000000";
		dateTime = converters.convertObject(dateText, Timestamp.class);
		assertEquals("2011-02-02 13:30:16", converters.convertString(dateTime));
		//
		dateText = "2011-02-02T13:30";
		dateTime = converters.convertObject(dateText, Timestamp.class);
		assertEquals("2011-02-02 13:30:00", converters.convertString(dateTime));
		//
		dateText = "2011-02-02 13:30";
		dateTime = converters.convertObject(dateText, Timestamp.class);
		assertEquals("2011-02-02 13:30:00", converters.convertString(dateTime));
	}

	/**
	 * ZonedDateTime変換テスト
	 */
	@Test
	public void testCalendar() {
		TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
		Converters converters = new Converters();
		String dateText = "2011-01-02T12:30:15";
		Calendar dateTime = converters.convertObject(dateText, Calendar.class);
		assertEquals("2011-01-02 12:30:15 +00:00[UTC]", converters.convertString(dateTime));
		// RFC_1123_DATE_TIME
		dateText = "Tue, 3 Jun 2016 11:05:30 GMT";
		dateTime = converters.convertObject(dateText, Calendar.class);
		assertEquals("2016-06-03 11:05:30 +00:00[UTC]", converters.convertString(dateTime));
		// ISO_INSTANT
		dateText = "2011-12-03T10:15:30Z";
		dateTime = converters.convertObject(dateText, Calendar.class);
		assertEquals("2011-12-03 10:15:30 +00:00[UTC]", converters.convertString(dateTime));
		//
		dateText = "2011-1-2T2:3:1";
		dateTime = converters.convertObject(dateText, Calendar.class);
		assertEquals("2011-01-02 02:03:01 +00:00[UTC]", converters.convertString(dateTime));
		//
		dateText = "2011-01-02T12:30:15+0000";
		dateTime = converters.convertObject(dateText, Calendar.class);
		assertEquals("2011-01-02 12:30:15 +00:00[UTC]", converters.convertString(dateTime));
		//
		dateText = "2011-01-02T12:30:15+10:00";
		dateTime = converters.convertObject(dateText, Calendar.class);
		assertEquals("2011-01-02 12:30:15 +10:00[GMT+10:00]", converters.convertString(dateTime));
		//
		dateText = "2011-01-02T12:30:15+09:00[Asia/Tokyo]";
		dateTime = converters.convertObject(dateText, Calendar.class);
		assertEquals("2011-01-02 12:30:15 +09:00[JST]", converters.convertString(dateTime));
		//
		dateText = "2011-01-02T12:30:15+01:00 GMT";
		dateTime = converters.convertObject(dateText, Calendar.class);
		assertEquals("2011-01-02 12:30:15 +01:00[GMT+01:00]", converters.convertString(dateTime));
		//
		dateText = "2011-01-02T12:30:15.123+0100";
		dateTime = converters.convertObject(dateText, Calendar.class);
		assertEquals("2011-01-02 12:30:15.123 +01:00[GMT+01:00]", converters.convertString(dateTime));
		assertEquals(123, dateTime.get(Calendar.MILLISECOND));
		//
		dateText = "2011-01-02T12:30:15.000+0100";
		dateTime = converters.convertObject(dateText, Calendar.class);
		assertEquals("2011-01-02 12:30:15 +01:00[GMT+01:00]", converters.convertString(dateTime));
		assertEquals(0, dateTime.get(Calendar.MILLISECOND));
		//
		dateText = "2011-02-02T13:30:16";
		dateTime = converters.convertObject(dateText, Calendar.class);
		assertEquals("2011-02-02 13:30:16 +00:00[UTC]", converters.convertString(dateTime));
		//
		dateText = "2011-02-02 13:30:16";
		dateTime = converters.convertObject(dateText, Calendar.class);
		assertEquals("2011-02-02 13:30:16 +00:00[UTC]", converters.convertString(dateTime));
		//
		dateText = "2011-02-02T13:30";
		dateTime = converters.convertObject(dateText, Calendar.class);
		assertEquals("2011-02-02 13:30:00 +00:00[UTC]", converters.convertString(dateTime));
		//
		dateText = "2011-02-02 13:30";
		dateTime = converters.convertObject(dateText, Calendar.class);
		assertEquals("2011-02-02 13:30:00 +00:00[UTC]", converters.convertString(dateTime));
	}

	/**
	 * Optionalテスト
	 */
	@Test
	public void testOptional() {
		Converters converters = new Converters();
		assertEquals(3, converters.convertObject(OptionalInt.of(3), Integer.class));
		assertEquals(3, converters.convertObject(OptionalLong.of(3), Integer.class));
		assertEquals(3, converters.convertObject(OptionalDouble.of(3), Integer.class));
		assertEquals(0, converters.convertObject(OptionalInt.empty(), int.class));
		assertEquals(0, converters.convertObject(OptionalLong.empty(), int.class));
		assertEquals(0, converters.convertObject(OptionalDouble.empty(), int.class));
		assertEquals(0, converters.convertObject(Optional.empty(), int.class));
		assertEquals(OptionalInt.of(3), converters.convertObject(3, OptionalInt.class));
		assertEquals(OptionalInt.of(3), converters.convertObject("3", OptionalInt.class));
		assertEquals(OptionalInt.of(123), converters.convertObject(Optional.of(123), OptionalInt.class));
		assertEquals(OptionalInt.of(123), converters.convertObject(Optional.of("123"), OptionalInt.class));
		assertEquals(3, converters.convertObject(Optional.of(3), Integer.class));
		assertEquals(3, converters.convertObject(Optional.of(3L), Integer.class));
		assertEquals(3, converters.convertObject(Optional.of(3.0), Integer.class));
		assertEquals(3, converters.convertObject(Optional.of("3.0"), Integer.class));
		//
		assertEquals(3L, converters.convertObject(OptionalLong.of(3), Long.class));
		assertEquals(3L, converters.convertObject(OptionalLong.of(3), Long.class));
		assertEquals(3L, converters.convertObject(OptionalDouble.of(3), Long.class));
		assertEquals(0L, converters.convertObject(OptionalInt.empty(), long.class));
		assertEquals(0L, converters.convertObject(OptionalLong.empty(), long.class));
		assertEquals(0L, converters.convertObject(OptionalDouble.empty(), long.class));
		assertEquals(0L, converters.convertObject(Optional.empty(), long.class));
		assertEquals(OptionalLong.of(3L), converters.convertObject(3, OptionalLong.class));
		assertEquals(OptionalLong.of(3L), converters.convertObject("3", OptionalLong.class));
		assertEquals(OptionalLong.of(123), converters.convertObject(Optional.of("123"), OptionalLong.class));
		assertEquals(3L, converters.convertObject(Optional.of(3), Long.class));
		assertEquals(3L, converters.convertObject(Optional.of(3L), Long.class));
		assertEquals(3L, converters.convertObject(Optional.of(3.0), Long.class));
		assertEquals(3L, converters.convertObject(Optional.of("3.0"), Long.class));
		//
		assertEquals(3.0d, converters.convertObject(OptionalDouble.of(3), Double.class));
		assertEquals(3.0d, converters.convertObject(OptionalDouble.of(3), Double.class));
		assertEquals(3.0d, converters.convertObject(OptionalDouble.of(3), Double.class));
		assertEquals(0d, converters.convertObject(OptionalInt.empty(), double.class));
		assertEquals(0d, converters.convertObject(OptionalLong.empty(), double.class));
		assertEquals(0d, converters.convertObject(OptionalDouble.empty(), double.class));
		assertEquals(0d, converters.convertObject(Optional.empty(), double.class));
		assertEquals(OptionalDouble.of(3.0d), converters.convertObject(3, OptionalDouble.class));
		assertEquals(OptionalDouble.of(3.0d), converters.convertObject("3", OptionalDouble.class));
		assertEquals(OptionalDouble.of(123.0d), converters.convertObject(Optional.of("123.0"), OptionalDouble.class));
		assertEquals(3.0d, converters.convertObject(Optional.of(3), Double.class));
		assertEquals(3.0d, converters.convertObject(Optional.of(3L), Double.class));
		assertEquals(3.0d, converters.convertObject(Optional.of(3.0), Double.class));
		assertEquals(3.0d, converters.convertObject(Optional.of("3.0"), Double.class));
		//
		assertEquals(Optional.of("abc"), converters.convertObject("abc", Optional.class));
		assertEquals(Optional.of(123), converters.convertObject(123, Optional.class));
		assertEquals("abc", converters.convertObject(Optional.of("abc"), String.class));
		assertEquals(123, converters.convertObject(Optional.of(123), Integer.class));
		assertEquals(123f, converters.convertObject(Optional.of(123), Float.class));
		assertEquals(123d, converters.convertObject(Optional.of(123), Double.class));
	}
}
