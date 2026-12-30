/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core.
 */
package dev.sqlapp.data.converter;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.Serializable;
import java.sql.Timestamp;
import java.text.NumberFormat;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;

class ConverterReviewFixesTest {

	/** A LOB of a driver: only the interface is known to the converters. */
	private static <T> T lob(final Class<T> type, final String text) {
		return type.cast(java.lang.reflect.Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] { type },
				(proxy, method, args) -> switch (method.getName()) {
				case "length" -> (long) text.length();
				case "getSubString", "getString" -> text;
				case "free" -> null;
				default -> throw new UnsupportedOperationException(method.getName());
				}));
	}

	@Test
	void textSourcesAreReadWhenConvertedToString() {
		final Converters converters = new Converters();
		assertEquals("clob", converters.convertObject(lob(java.sql.Clob.class, "clob"), String.class));
		assertEquals("nclob", converters.convertObject(lob(java.sql.NClob.class, "nclob"), String.class));
		assertEquals("<a/>", converters.convertObject(lob(java.sql.SQLXML.class, "<a/>"), String.class));
		assertEquals("reader", converters.convertObject(new java.io.StringReader("reader"), String.class));
		assertEquals("a\r\nb\n", converters.convertObject(new java.io.StringReader("a\r\nb\n"), String.class));
		assertEquals("clob", converters.convertString(lob(java.sql.Clob.class, "clob")));
		assertEquals("<a/>", converters.convertString(lob(java.sql.SQLXML.class, "<a/>")));
		assertEquals("reader", converters.convertString(new java.io.StringReader("reader")));
		// other sources keep their format
		assertEquals("text", converters.convertObject("text", String.class));
		assertEquals("1", converters.convertObject(1, String.class));
		assertEquals("builder", converters.convertObject(new StringBuilder("builder"), String.class));
	}

	@Test
	void timestampKeepsAllFractionDigits() {
		final Converters converters = new Converters();
		assertEquals(123456789, converters.convertObject("2026-1-1 10:00:00.123456789", Timestamp.class).getNanos());
		assertEquals(123456000, converters.convertObject("2026-1-1 10:00:00.123456", Timestamp.class).getNanos());
		assertEquals(500000000, converters.convertObject("2026-1-1 10:00:00.5", Timestamp.class).getNanos());
		assertEquals(123000000, converters.convertObject("2026-01-01 10:00:00.123", Timestamp.class).getNanos());
		assertEquals(123456789, converters.convertObject("2026-01-01 10:00:00.123456789", Timestamp.class).getNanos());
	}

	@Test
	void javaTimeKeepsAllFractionDigits() {
		final Converters converters = new Converters();
		assertEquals(LocalDateTime.of(2026, 1, 1, 10, 0, 0, 123456000),
				converters.convertObject("2026-01-01T10:00:00.123456", LocalDateTime.class));
		assertEquals(LocalDateTime.of(2026, 1, 1, 10, 0, 0, 123456789),
				converters.convertObject("2026-1-1 10:00:00.123456789", LocalDateTime.class));
		assertEquals(LocalTime.of(10, 0, 0, 120000000), converters.convertObject("10:00:00.12", LocalTime.class));
		assertEquals(OffsetDateTime.of(2026, 1, 1, 10, 0, 0, 123456000, ZoneOffset.ofHours(9)),
				converters.convertObject("2026-01-01 10:00:00.123456 +09:00", OffsetDateTime.class));
	}

	@Test
	void parseFormatterAcceptsOneToNineFractionDigits() {
		final DateTimeFormatter formatter = dev.sqlapp.util.JavaTimeUtils.getParseDateTimeFormatter("H:m:s.SSS");
		assertEquals(LocalTime.of(1, 2, 3, 400000000), LocalTime.parse("1:2:3.4", formatter));
		assertEquals(LocalTime.of(1, 2, 3, 123456789), LocalTime.parse("1:2:3.123456789", formatter));
		// quoted dots and output formatters are not changed
		assertSame(dev.sqlapp.util.JavaTimeUtils.getDateTimeFormatter("H:m:s'.SSS'"),
				dev.sqlapp.util.JavaTimeUtils.getParseDateTimeFormatter("H:m:s'.SSS'"));
		assertEquals("01:02:03.400", LocalTime.of(1, 2, 3, 400000000)
				.format(dev.sqlapp.util.JavaTimeUtils.getDateTimeFormatter("HH:mm:ss.SSS")));
	}

	@Test
	void setParseFormatsKeepsOutputFormat() {
		final LocalDateTimeConverter converter = LocalDateTimeConverter.newInstance().setFormat("uuuu/MM/dd HH:mm");
		converter.setParseFormats("uuuu-M-d H:m:s");
		converter.addParseFormat("uuuu-M-d");
		assertEquals("2026/01/02 03:04", converter.format(LocalDateTime.of(2026, 1, 2, 3, 4, 5)));
	}

	@Test
	void localDateTimeToOffsetUsesOffsetOfThatDate() {
		final TimeZone original = TimeZone.getDefault();
		try {
			TimeZone.setDefault(TimeZone.getTimeZone("America/New_York"));
			final OffsetDateTimeConverter converter = new OffsetDateTimeConverter();
			assertEquals(ZoneOffset.ofHours(-4),
					converter.toOffsetDateTime(LocalDateTime.of(2026, 7, 1, 12, 0)).getOffset());
			assertEquals(ZoneOffset.ofHours(-5),
					converter.toOffsetDateTime(LocalDateTime.of(2026, 1, 1, 12, 0)).getOffset());
		} finally {
			TimeZone.setDefault(original);
		}
	}

	static class CustomTimestamp extends Timestamp {
		private static final long serialVersionUID = 1L;

		CustomTimestamp(final long time) {
			super(time);
		}
	}

	@Test
	void findConverterUsesMostSpecificType() {
		for (int i = 0; i < 20; i++) {
			final Converters converters = new Converters();
			assertTrue((Object) converters.getConverter(CustomTimestamp.class) instanceof TimestampConverter);
		}
	}

	enum Color {
		RED, GREEN
	}

	@Test
	void convertersCanBeUsedFromManyThreads() throws Exception {
		final Converters converters = new Converters();
		final ExecutorService executor = Executors.newFixedThreadPool(8);
		try {
			final List<Callable<Boolean>> tasks = new ArrayList<>();
			for (int i = 0; i < 400; i++) {
				final int n = i;
				tasks.add(() -> {
					assertEquals(Color.GREEN, converters.convertObject("GREEN", Color.class));
					assertEquals(Locale.JAPAN.getClass(),
							converters.getConverter(Locale.class).convertObject("ja_JP").getClass());
					assertTrue((Object) converters.getConverter(CustomTimestamp.class) instanceof TimestampConverter);
					assertEquals(n, converters.convertObject(String.valueOf(n), Integer.class));
					return Boolean.TRUE;
				});
			}
			for (final Future<Boolean> future : executor.invokeAll(tasks)) {
				assertTrue(future.get());
			}
		} finally {
			executor.shutdown();
			executor.awaitTermination(10, TimeUnit.SECONDS);
		}
	}

	@Test
	void enumConverterIsNotSerializable() {
		final EnumConverter<Color> converter = new EnumConverter<>(Color.class);
		assertEquals(Color.RED, converter.convertObject("RED"));
		assertEquals(Color.GREEN, converter.convertObject("GREEN"));
		assertFalse(Serializable.class.isAssignableFrom(EnumConverter.class));
		assertFalse(Serializable.class.isAssignableFrom(Converters.class));
	}

	@Test
	void numberFormatMustReadWholeText() {
		final IntegerConverter converter = new IntegerConverter();
		converter.setNumberFormat(NumberFormat.getInstance(Locale.US));
		assertEquals(1234, converter.convertObject("1,234"));
		assertThrows(ConverterException.class, () -> converter.convertObject("12abc"));
	}

	@Test
	void setNumberFormatDoesNotChangeCallerInstance() {
		final NumberFormat format = NumberFormat.getInstance(Locale.US);
		new IntegerConverter().setNumberFormat(format);
		assertFalse(format.isParseIntegerOnly());
	}

	@Test
	void equalsComparesParentState() {
		final IntegerConverter plain = new IntegerConverter();
		final IntegerConverter formatted = new IntegerConverter();
		formatted.setNumberFormat(NumberFormat.getInstance(Locale.US));
		assertNotEquals(plain, formatted);
		assertEquals(new IntegerConverter(), new IntegerConverter());
		assertNotEquals(new IntegerConverter(), new IntegerConverter().setDefaultValue(() -> 0));
		assertNotEquals(new UUIDConverter(), new URIConverter());
		assertEquals(new BooleanConverter(), new BooleanConverter());
		assertNotEquals(new BooleanConverter(), new BooleanConverter().setTrueString("true"));
	}

	@Test
	void compactDigitsAreLocalDateTimes() {
		final Converters converters = new Converters();
		assertEquals(LocalDateTime.of(2026, 11, 21, 0, 0), converters.convertObject("20261121", LocalDateTime.class));
		assertEquals(java.time.LocalDate.of(2026, 11, 21),
				converters.convertObject("20261121", java.time.LocalDate.class));
		assertEquals(LocalDateTime.of(2026, 11, 21, 10, 30, 15),
				converters.convertObject("20261121103015", LocalDateTime.class));
		assertEquals(LocalDateTime.of(2026, 11, 21, 10, 30, 15, 123000000),
				converters.convertObject("20261121103015123", LocalDateTime.class));
		assertEquals(LocalDateTime.of(2026, 11, 21, 0, 0),
				converters.convertObject("20261121", java.time.ZonedDateTime.class).toLocalDateTime());
		// not a valid date: epoch milliseconds as before
		assertEquals(java.time.Instant.ofEpochMilli(20261399L),
				converters.convertObject("20261399", java.time.ZonedDateTime.class).toInstant());
		assertEquals(java.time.Instant.ofEpochMilli(1700000000000L),
				converters.convertObject("1700000000000", java.time.OffsetDateTime.class).toInstant());
	}

	@Test
	void singleQuoteIsNotAnIndexError() {
		final Converters converters = new Converters();
		assertThrows(UnsupportedOperationException.class, () -> converters.convertObject("'", LocalDateTime.class));
		assertThrows(RuntimeException.class, () -> converters.convertObject("'", java.time.Duration.class));
		assertEquals(LocalDateTime.of(2026, 1, 2, 3, 4, 5),
				converters.convertObject("'2026-01-02 03:04:05'", LocalDateTime.class));
	}

	@Test
	void currentKeywordsOnly() {
		final Converters converters = new Converters();
		for (final String text : new String[] { "now", "NOW()", "CURRENT_TIMESTAMP", "current_timestamp(3)",
				"current date", "SYSDATE", "systimestamp", "getdate()", "localtimestamp", "current" }) {
			final LocalDateTime value = converters.convertObject(text, LocalDateTime.class);
			assertTrue(java.time.Duration.between(value, LocalDateTime.now()).abs().getSeconds() < 60, text);
		}
		assertThrows(UnsupportedOperationException.class,
				() -> converters.convertObject("system error", LocalDateTime.class));
		assertThrows(UnsupportedOperationException.class,
				() -> converters.convertObject("currently unknown", LocalDateTime.class));
	}

	@Test
	void anyOptionalUsesDefaultWhenEmpty() {
		final Converters converters = new Converters();
		assertEquals(0, (int) converters.getConverter(int.class).convertObject(java.util.OptionalInt.empty()));
		assertEquals(0, (int) converters.getConverter(int.class).convertObject(java.util.Optional.empty()));
		assertEquals(null, new IntegerConverter().convertObject(java.util.OptionalLong.empty()));
		assertEquals(12, new IntegerConverter().convertObject(java.util.Optional.of("12")));
		assertEquals(1, new IntegerConverter().convertObject(java.util.OptionalDouble.of(1.9)));
		assertEquals(3L, new LongConverter().convertObject(java.util.Optional.of(3)));
		assertEquals((short) 4, new ShortConverter().convertObject(java.util.OptionalInt.of(4)));
		assertEquals(0L, (long) converters.getConverter(long.class).convertObject(java.util.OptionalLong.empty()));
		assertThrows(ConverterException.class, () -> new ByteConverter().convertObject(java.util.OptionalInt.of(300)));
	}

	@Test
	void bigIntegerTruncatesLikeOtherIntegralTypes() {
		final BigIntegerConverter converter = new BigIntegerConverter();
		assertEquals(java.math.BigInteger.ONE, converter.convertObject("1.5"));
		assertEquals(java.math.BigInteger.ONE, converter.convertObject(java.util.Optional.of(1.9d)));
		assertEquals(new java.math.BigDecimal(1e30d).toBigInteger(), converter.convertObject(1e30d));
		assertThrows(ConverterException.class, () -> converter.convertObject(Double.NaN));
		assertThrows(ConverterException.class, () -> converter.convertObject("abc"));
	}

	@Test
	void integralBytesAreSignExtendedAndRangeChecked() {
		assertEquals(1, IntegerConverter.toInt(new byte[] { 1 }));
		assertEquals(-1, IntegerConverter.toInt(new byte[] { (byte) 0xFF }));
		assertEquals(258, IntegerConverter.toInt(new byte[] { 0, 0, 0, 1, 2 }));
		assertEquals(0x01020304, IntegerConverter.toInt(new byte[] { 1, 2, 3, 4 }));
		assertThrows(ConverterException.class, () -> IntegerConverter.toInt(new byte[] { 1, 0, 0, 0, 0 }));
		assertEquals(0x0102030405060708L, LongConverter.toLong(new byte[] { 1, 2, 3, 4, 5, 6, 7, 8 }));
		assertEquals(Short.MAX_VALUE, ShortConverter.toShort(new byte[] { 0x7F, (byte) 0xFF }));
		assertThrows(ConverterException.class, () -> ShortConverter.toShort(new byte[] { 1, 0, 0 }));
		assertEquals(1.5d, DoubleConverter.toDouble(java.nio.ByteBuffer.allocate(4).putFloat(1.5f).array()));
		assertEquals(1.5f, FloatConverter.toFloat(java.nio.ByteBuffer.allocate(8).putDouble(1.5d).array()));
		assertThrows(ConverterException.class, () -> DoubleConverter.toDouble(new byte[] { 1, 2 }));
	}

	@Test
	void conversionFailuresAreConverterExceptions() {
		assertThrows(ConverterException.class, () -> new IntegerConverter().convertObject("abc"));
		final ConverterException enumFailure = assertThrows(ConverterException.class,
				() -> new EnumConverter<>(Color.class).convertObject("BLUE"));
		assertTrue(enumFailure.getMessage().contains("BLUE"), enumFailure.getMessage());
		assertThrows(ConverterException.class, () -> new URLConverter().convertObject("not a url"));
	}

	@Test
	void durationAndPeriodAcceptAnyDate() {
		final java.util.Date date = new java.util.Date(0);
		assertEquals(new Converters().convertObject(new java.sql.Date(0), java.time.Duration.class),
				new Converters().convertObject(date, java.time.Duration.class));
		assertEquals(new Converters().convertObject(new java.sql.Date(0), java.time.Period.class),
				new Converters().convertObject(date, java.time.Period.class));
	}

	@Test
	void sqlDateKeepsTheWrittenDate() {
		final Converters converters = new Converters();
		final java.sql.Date expected = java.sql.Date.valueOf("2026-11-21");
		assertEquals(expected, converters.convertObject(LocalDateTime.of(2026, 11, 21, 10, 0), java.sql.Date.class));
		assertEquals(expected, converters.convertObject(
				OffsetDateTime.of(2026, 11, 21, 23, 0, 0, 0, ZoneOffset.ofHours(-5)), java.sql.Date.class));
		assertEquals(expected,
				converters.convertObject(
						java.time.ZonedDateTime.of(2026, 11, 21, 23, 0, 0, 0, ZoneId.of("America/New_York")),
						java.sql.Date.class));
		assertEquals(expected,
				converters.convertObject(java.time.chrono.JapaneseDate.of(2026, 11, 21), java.sql.Date.class));
		assertEquals(expected, converters.convertObject("2026-11-21 23:00:00 -05:00", java.sql.Date.class));
		assertEquals(expected, converters.convertObject((java.util.function.Supplier<Object>) () -> "2026-11-21",
				java.sql.Date.class));
	}

	@Test
	void sqlTimeFromDateIsMidnight() {
		assertEquals(java.sql.Time.valueOf("00:00:00"),
				new Converters().convertObject(java.time.LocalDate.of(2026, 11, 21), java.sql.Time.class));
	}

	@Test
	void bigDecimalIsExact() {
		final BigDecimalConverter converter = new BigDecimalConverter();
		assertEquals(new java.math.BigDecimal("123456789012345678901234567890"),
				converter.convertObject(new java.math.BigInteger("123456789012345678901234567890")));
		assertEquals(new java.math.BigDecimal("0.1"), converter.convertObject(0.1f));
		assertEquals(new java.math.BigDecimal("0.1"), converter.convertObject(0.1d));
		assertEquals(java.math.BigDecimal.valueOf(7),
				converter.convertObject(new java.util.concurrent.atomic.AtomicLong(7)));
		assertThrows(ConverterException.class, () -> converter.convertObject(Double.NaN));
		assertThrows(ConverterException.class, () -> converter.convertObject("abc"));
	}

	@Test
	void base64IsStrictAndSingleLine() {
		final Base64Converter converter = new Base64Converter();
		final byte[] data = new byte[100];
		for (int i = 0; i < data.length; i++) {
			data[i] = (byte) i;
		}
		final String text = converter.format(data);
		assertFalse(text.contains("\n") || text.contains("\r"), text);
		assertArrayEquals(data, converter.convertObject(text));
		// MIME text with line breaks and URL-safe text are still read
		assertArrayEquals(data, converter.convertObject(java.util.Base64.getMimeEncoder().encodeToString(data)));
		assertArrayEquals(new byte[] { (byte) 0xfb, (byte) 0xff }, converter.convertObject("-_8"));
		assertThrows(ConverterException.class, () -> converter.convertObject("!!!"));
	}

	@Test
	void hexAcceptsCommonNotations() {
		final HexBinaryConverter converter = new HexBinaryConverter();
		assertArrayEquals(new byte[] { 0x0A, 0x0B }, converter.convertObject("0x0A0B"));
		assertArrayEquals(new byte[] { 0x0A, 0x0B }, converter.convertObject("X'0a0b'"));
		assertArrayEquals(new byte[] { 0x0A, 0x0B }, converter.convertObject("\\x0A0B"));
		assertArrayEquals(new byte[] { 0x0A, (byte) 0xBC }, converter.convertObject("ABC"));
		assertArrayEquals(new byte[] { 0x0A, 0x0B }, converter.convertObject("0A 0B"));
		assertThrows(ConverterException.class, () -> converter.convertObject("0G"));
	}

	@Test
	void unknownTimeZoneIsAnError() {
		final Converters converters = new Converters();
		assertEquals("Asia/Tokyo", converters.convertObject("Asia/Tokyo", TimeZone.class).getID());
		assertEquals("GMT", converters.convertObject("GMT", TimeZone.class).getID());
		assertEquals(9 * 3600 * 1000, converters.convertObject("+09:00", TimeZone.class).getRawOffset());
		assertEquals(9 * 3600 * 1000, converters.convertObject("UTC+9", TimeZone.class).getRawOffset());
		assertThrows(ConverterException.class, () -> converters.convertObject("Bogus/Zone", TimeZone.class));
	}

	@Test
	void uuidNotations() {
		final Converters converters = new Converters();
		final java.util.UUID expected = java.util.UUID.fromString("550e8400-e29b-41d4-a716-446655440000");
		assertEquals(expected, converters.convertObject("550E8400E29B41D4A716446655440000", java.util.UUID.class));
		assertEquals(expected,
				converters.convertObject("urn:uuid:550e8400-e29b-41d4-a716-446655440000", java.util.UUID.class));
		assertEquals(expected,
				converters.convertObject("{550E8400-E29B-41D4-A716-446655440000}", java.util.UUID.class));
		assertThrows(ConverterException.class, () -> converters.convertObject("zzz", java.util.UUID.class));
		assertThrows(ConverterException.class, () -> converters.convertObject(new byte[8], java.util.UUID.class));
	}

	@Test
	void floatingPointOverflowIsAnError() {
		final Converters converters = new Converters();
		assertThrows(ConverterException.class, () -> converters.convertObject(1e40, Float.class));
		assertThrows(ConverterException.class, () -> converters.convertObject("1e40", Float.class));
		assertThrows(ConverterException.class,
				() -> converters.convertObject(new java.math.BigDecimal("1e400"), Double.class));
		assertThrows(ConverterException.class, () -> converters.convertObject("1e400", Double.class));
		assertThrows(ConverterException.class, () -> converters.convertObject("abc", Double.class));
		assertEquals(Float.POSITIVE_INFINITY, converters.convertObject("Infinity", Float.class));
		assertEquals(Double.POSITIVE_INFINITY, converters.convertObject("Infinity", Double.class));
		assertTrue(converters.convertObject(Double.NaN, Float.class).isNaN());
	}

	@Test
	void numberConverterWorksOnItsOwn() {
		assertEquals(new java.math.BigDecimal("1.5"), new NumberConverter().convertObject("1.5"));
		assertEquals("2", new NumberConverter().format(2));
	}

	@Test
	void negativeYearsKeepTheSign() {
		final Converters converters = new Converters();
		assertEquals("-0005", converters.convertString(java.time.Year.of(-5)));
		assertEquals("-0005-01-01", converters.convertString(java.time.LocalDate.of(-5, 1, 1)));
		assertEquals("2026-11", converters.convertString(java.time.YearMonth.of(2026, 11)));
	}

	@Test
	void moreTextIsAccepted() {
		final Converters converters = new Converters();
		assertEquals(java.time.YearMonth.of(2026, 11), converters.convertObject("202611", java.time.YearMonth.class));
		assertEquals(java.time.Duration.ofMinutes(90), converters.convertObject("01:30:00", java.time.Duration.class));
		assertEquals(java.time.Duration.ofHours(26).plusMillis(500),
				converters.convertObject("1 02:00:00.5", java.time.Duration.class));
		assertEquals(java.time.Duration.ofMinutes(-90), converters.convertObject("-1:30", java.time.Duration.class));
		assertEquals(java.time.DayOfWeek.MONDAY, converters.convertObject("mon", java.time.DayOfWeek.class));
		assertEquals(java.time.DayOfWeek.MONDAY, converters.convertObject("月曜日", java.time.DayOfWeek.class));
		assertEquals(java.time.Month.NOVEMBER, converters.convertObject("Nov", java.time.Month.class));
		assertEquals(java.time.Month.NOVEMBER, converters.convertObject("11月", java.time.Month.class));
	}

	@Test
	void invalidDatesFallThroughToTheParseError() {
		final Converters converters = new Converters();
		assertThrows(UnsupportedOperationException.class,
				() -> converters.convertObject("2026-02-30 10:00:00", LocalDateTime.class));
		assertThrows(UnsupportedOperationException.class,
				() -> converters.convertObject("2026-02-30", java.time.LocalDate.class));
	}

	@Test
	void durationKeepsDaysSignAndTimeOfDay() {
		final Converters converters = new Converters();
		assertEquals(java.time.Duration.ofHours(26), converters.convertObject("0-0-1 2:0:0", java.time.Duration.class));
		assertEquals(java.time.Duration.ofHours(-26),
				converters.convertObject("-0-0-1 2:0:0", java.time.Duration.class));
		assertEquals(java.time.Duration.ofHours(26), converters
				.convertObject(dev.sqlapp.data.interval.IntervalValue.parse("P1DT2H"), java.time.Duration.class));
		assertEquals(java.time.Duration.parse("-PT252H4M13S"),
				converters.convertObject("Interval '-10 12:4:13' day to second", java.time.Duration.class));
		assertEquals(java.time.Duration.parse("PT252H4M13S"),
				converters.convertObject("Interval '10 12:4:13' day to second", java.time.Duration.class));
		// years and months: 365.25 and 30 days, as PostgreSQL EXTRACT(EPOCH FROM
		// interval)
		assertEquals(java.time.Duration.ofSeconds(31_557_600L).plusDays(60),
				converters.convertObject("Interval '1-2' year to month", java.time.Duration.class));
		assertEquals(java.time.Duration.ofSeconds(-31_557_600L - 30L * 86400 - 86400),
				converters.convertObject("-1-1-1 0:0:0", java.time.Duration.class));
		assertEquals(java.time.Duration.ofDays(1),
				converters.convertObject(java.time.Period.ofDays(1), java.time.Duration.class));
		assertEquals(java.time.Duration.ofDays(30),
				converters.convertObject(java.time.Period.ofMonths(1), java.time.Duration.class));
		assertEquals(java.time.Duration.ofSeconds(31_557_600L * 2).plusDays(3),
				converters.convertObject(java.time.Period.of(2, 0, 3), java.time.Duration.class));
		assertEquals(java.time.Duration.parse("PT1H30M15S"),
				converters.convertObject(LocalTime.of(1, 30, 15), java.time.Duration.class));
		// Timestamp keeps micro- and nanoseconds (the Calendar path has only
		// milliseconds)
		assertEquals(java.time.Duration.parse("PT1H30M15.123456789S"), converters
				.convertObject(java.sql.Timestamp.valueOf("2025-11-28 01:30:15.123456789"), java.time.Duration.class));
		// a plain java.util.Date keeps its milliseconds
		final java.util.Date date = new java.util.Date(java.sql.Timestamp.valueOf("2025-11-28 01:30:15.123").getTime());
		assertEquals(java.time.Duration.parse("PT1H30M15.123S"),
				converters.convertObject(date, java.time.Duration.class));
	}

	@Test
	void dateTimeOutputKeepsNonZeroFractions() {
		final TimeZone original = TimeZone.getDefault();
		try {
			TimeZone.setDefault(TimeZone.getTimeZone("Asia/Tokyo"));
			final Converters converters = new Converters();
			final java.util.Date withMillis = new java.util.Date(1764287581123L);
			assertEquals("2025-11-28 08:53:01.123", converters.convertString(withMillis));
			assertEquals(withMillis,
					converters.convertObject(converters.convertString(withMillis), java.util.Date.class));
			assertEquals("2025-11-28 08:53:01", converters.convertString(new java.util.Date(1764287581000L)));
			assertEquals("2025-11-28 08:53:01.5", converters.convertString(new java.util.Date(1764287581500L)));
			final java.util.Calendar calendar = java.util.Calendar.getInstance();
			calendar.setTime(withMillis);
			assertEquals("2025-11-28 08:53:01.123 +09:00[JST]", converters.convertString(calendar));
			assertEquals("2025-11-28 08:53:01.123",
					converters.convertString(java.sql.Timestamp.valueOf("2025-11-28 08:53:01.123")));
			assertEquals("2025-11-28 08:53:01.123456789",
					converters.convertString(java.sql.Timestamp.valueOf("2025-11-28 08:53:01.123456789")));
			assertEquals("2025-11-28 08:53:01",
					converters.convertString(java.sql.Timestamp.valueOf("2025-11-28 08:53:01")));
			assertEquals("2025-11-28 08:53:01.000001",
					converters.convertString(LocalDateTime.of(2025, 11, 28, 8, 53, 1, 1000)));
			assertEquals("08:53:01.25", converters.convertString(LocalTime.of(8, 53, 1, 250_000_000)));
			assertEquals("2025-11-28 08:53:01.5 +09:00", converters
					.convertString(OffsetDateTime.of(2025, 11, 28, 8, 53, 1, 500_000_000, ZoneOffset.ofHours(9))));
			// Instant is written in the default zone, as before
			assertEquals("2025-11-28 08:53:01.123",
					converters.convertString(java.time.Instant.ofEpochMilli(1764287581123L)));
			// java.sql.Time keeps its fixed milliseconds
			assertEquals("08:53:01.000", converters.convertString(java.sql.Time.valueOf("08:53:01")));
		} finally {
			TimeZone.setDefault(original);
		}
	}

	@Test
	void durationPeriodAndJapaneseEraFormatToText() {
		final Converters converters = Converters.standard();
		assertEquals("PT2H", converters.convertString(java.time.Duration.ofHours(2)));
		assertEquals("P5D", converters.convertString(java.time.Period.ofDays(5)));
		assertEquals("Reiwa", converters.convertString(java.time.chrono.JapaneseEra.REIWA));
	}

	@Test
	void japaneseDatePreservesIsoYearAcrossConverters() {
		final Converters converters = Converters.standard();
		final java.time.chrono.JapaneseDate jd = java.time.chrono.JapaneseDate.of(2026, 5, 1);
		assertEquals(LocalDateTime.of(2026, 5, 1, 0, 0), converters.convertObject(jd, LocalDateTime.class));
		assertEquals(2026, converters.convertObject(jd, java.time.ZonedDateTime.class).getYear());
		assertEquals(java.time.Year.of(2026), converters.convertObject(jd, java.time.Year.class));
		assertEquals(java.time.YearMonth.of(2026, 5), converters.convertObject(jd, java.time.YearMonth.class));
		assertEquals(java.time.chrono.JapaneseDate.of(java.time.chrono.JapaneseEra.REIWA, 5, 1, 1),
				converters.convertObject("R05/01/01", java.time.chrono.JapaneseDate.class));
		assertEquals(java.time.chrono.JapaneseDate.of(java.time.chrono.JapaneseEra.REIWA, 1, 5, 1),
				converters.convertObject("令和元年5月1日", java.time.chrono.JapaneseDate.class));
		assertEquals(java.time.chrono.JapaneseEra.REIWA,
				converters.convertObject(" reiwa ", java.time.chrono.JapaneseEra.class));
	}

	@Test
	void sqlTimeConversionPreservesMillisDstAndCallerCalendar() {
		final TimeZone original = TimeZone.getDefault();
		try {
			TimeZone.setDefault(TimeZone.getTimeZone("America/New_York"));
			final Converters converters = new Converters();
			assertEquals("12:00:00.000", converters
					.convertString(converters.convertObject("2026-07-01T12:00:00-04:00", java.sql.Time.class)));

			TimeZone.setDefault(TimeZone.getTimeZone("Asia/Tokyo"));
			final java.sql.Time withMillis = new java.sql.Time(java.sql.Time.valueOf("12:34:56").getTime() + 789);
			assertEquals("12:34:56.789", converters.convertString(withMillis));
			assertEquals(789_000_000, converters.convertObject(withMillis, java.time.ZonedDateTime.class).getNano());
			assertEquals(java.sql.Time.valueOf("01:00:00"), converters.convertObject("01:00:00", java.sql.Time.class));

			final java.util.Calendar cal = java.util.Calendar.getInstance();
			cal.set(2026, java.util.Calendar.JULY, 15, 10, 20, 30);
			converters.convertObject(cal, java.sql.Time.class);
			assertEquals(2026, cal.get(java.util.Calendar.YEAR));
			assertEquals(java.util.Calendar.JULY, cal.get(java.util.Calendar.MONTH));
			assertEquals(15, cal.get(java.util.Calendar.DAY_OF_MONTH));

			// java.sql.Time accepted without UnsupportedOperationException
			assertTrue(converters.convertObject(withMillis, java.time.Instant.class) != null);
			assertTrue(converters.convertObject(withMillis, java.time.LocalDate.class) != null);
			assertTrue(converters.convertObject(withMillis, LocalDateTime.class) != null);
			assertTrue(converters.convertObject(withMillis, OffsetDateTime.class) != null);
			assertTrue(converters.convertObject(withMillis, java.time.chrono.JapaneseDate.class) != null);
			assertTrue(converters.convertObject(withMillis, java.time.chrono.JapaneseEra.class) != null);
		} finally {
			TimeZone.setDefault(original);
		}
	}

	@Test
	void temporalAccessorAndYearMonthConversions() {
		final Converters converters = Converters.standard();
		assertTrue(converters.convertObject(java.time.LocalDate.of(2026, 5, 1), java.time.Instant.class) != null);
		assertTrue(converters.convertObject(java.time.Instant.now(), java.time.LocalDate.class) != null);
		assertTrue(converters.convertObject(java.time.Instant.now(), java.time.chrono.JapaneseDate.class) != null);
		assertTrue(converters.convertObject(java.time.Instant.now(), java.time.chrono.JapaneseEra.class) != null);
		assertEquals(2026,
				ZonedDateTimeConverter.newInstance().setParseFormats("uuuu-MM").convertObject("2026-05").getYear());
		assertEquals(java.time.Period.ofDays(10),
				converters.convertObject("INTERVAL '10 00:00:00' DAY TO SECOND", java.time.Period.class));
		assertEquals(java.time.Month.MAY, converters.convertObject(" 5 ", java.time.Month.class));
		assertEquals(java.time.DayOfWeek.FRIDAY, converters.convertObject(" 5 ", java.time.DayOfWeek.class));
		assertEquals(dev.sqlapp.data.interval.IntervalValue.parse("PT1H"),
				new StandardIntervalConverter(dev.sqlapp.data.db.datatype.DataType.INTERVAL_DAY_TO_SECOND)
						.convertObject(" PT1H "));
		assertTrue(DateConverter.newInstance().convertObject("2026-01-01 00:00:00") != null);
		final TimeZone tz = TimeZone.getTimeZone("Asia/Tokyo");
		assertTrue(new TimeZoneConverter().copy(tz) != tz);
	}

	@Test
	void optionalNumericAndOptionalConvertersHandleEdgeCases() {
		assertEquals(java.util.OptionalInt.empty(), new OptionalIntConverter().convertObject("   "));
		assertEquals(java.util.OptionalInt.empty(),
				new OptionalIntConverter().convertObject(java.util.Optional.of("")));
		assertEquals(java.util.OptionalLong.empty(), new OptionalLongConverter().convertObject("   "));
		assertEquals(java.util.OptionalDouble.empty(), new OptionalDoubleConverter().convertObject("   "));
		assertThrows(ConverterException.class,
				() -> new OptionalIntConverter().convertObject(java.util.OptionalLong.of(Long.MAX_VALUE)));
		assertThrows(ConverterException.class,
				() -> new OptionalIntConverter().convertObject(java.util.OptionalDouble.of(Double.NaN)));
		assertThrows(ConverterException.class,
				() -> new OptionalLongConverter().convertObject(java.util.OptionalDouble.of(Double.POSITIVE_INFINITY)));
		final OptionalIntConverter formatted = new OptionalIntConverter();
		formatted.setNumberFormat(NumberFormat.getIntegerInstance(Locale.US));
		assertEquals(java.util.OptionalInt.of(1234), formatted.convertObject("1,234"));
		assertEquals(java.util.Optional.of(""), new OptionalConverter().convertObject(""));
		assertEquals(java.util.Optional.of(List.of()), new OptionalConverter().convertObject(List.of()));
	}

	enum DisplayStatus {
		ACTIVE;

		@Override
		public String toString() {
			return "Active Label";
		}
	}

	enum BodyOp implements EnumConvertable<Integer> {
		PLUS {
			@Override
			public Integer getValue() {
				return 1;
			}
		}
	}

	@Test
	void enumStringLocaleAndUrlConverterFixes() {
		assertEquals(DisplayStatus.ACTIVE, new EnumConverter<>(DisplayStatus.class).convertObject(DisplayStatus.ACTIVE));
		assertEquals(1, Converters.standard().convertObject(BodyOp.PLUS, Integer.class));
		final Converters c = new Converters();
		c.getConverter(DisplayStatus.class);
		c.setEnumEmptyToNull(true);
		assertEquals(null, c.convertObject("", DisplayStatus.class));

		assertEquals("{\"a\":1}", new JsonStringConverter().convertObject(new java.io.StringReader("{\"a\":1}")));
		assertEquals(null, new TrimStringConverter().convertObject((java.util.function.Supplier<?>) () -> null));
		assertEquals(null, new UpperStringConverter().convertObject((java.util.function.Supplier<?>) () -> null));
		assertEquals("x", new UpperStringConverter().setDefaultValue(() -> "x").convertObject(null));
		assertThrows(IllegalArgumentException.class, () -> new TrimModeStringConverter(null));

		final Locale ext = new LocaleConverter().convertObject("en-US-u-ca-gregory");
		assertEquals("en-US-u-ca-gregory", new LocaleConverter().format(ext));
		assertThrows(ConverterException.class, () -> new LocaleConverter().convertObject("!!!invalid!!!"));
		assertThrows(ConverterException.class, () -> new URLConverter().convertObject("/relative/path"));
		assertThrows(ConverterException.class, () -> new URIConverter().convertObject("not a uri"));
		assertTrue(new URLConverter().convertObject(java.nio.file.Path.of("build.gradle")) != null);
	}

	@Test
	void numericAndArrayConverterFixes() throws Exception {
		assertThrows(ConverterException.class,
				() -> new FloatConverter().convertObject(new java.math.BigDecimal("1e400")));
		assertThrows(ConverterException.class, () -> new FloatConverter().convertObject("1e400"));
		assertThrows(ConverterException.class,
				() -> FloatConverter.toFloat(java.nio.ByteBuffer.allocate(8).putDouble(1e40).array()));

		final BigDecimalConverter bdc = new BigDecimalConverter();
		bdc.setNumberFormat(NumberFormat.getInstance(Locale.US));
		assertThrows(ConverterException.class, () -> bdc.convertObject("NaN"));
		final BigIntegerConverter bic = new BigIntegerConverter();
		bic.setNumberFormat(NumberFormat.getInstance(Locale.US));
		assertThrows(ConverterException.class, () -> bic.convertObject("NaN"));

		final Locale prevLocale = Locale.getDefault();
		try {
			Locale.setDefault(Locale.forLanguageTag("tr-TR"));
			assertEquals(Double.POSITIVE_INFINITY, new DoubleConverter().convertObject("Infinity"));
			assertEquals(Double.POSITIVE_INFINITY,
					new PointConverter().convertObject("(1,INFINITY)").getY());
		} finally {
			Locale.setDefault(prevLocale);
		}

		assertThrows(ConverterException.class, () -> new IntegerConverter().convertObject("+"));
		assertThrows(ConverterException.class, () -> new IntegerConverter().convertObject("++1"));
		assertThrows(ConverterException.class, () -> new IntegerConverter().convertObject("+-1"));
		assertEquals(0, (int) Converters.standard().getConverter(int.class).convertObject("   "));

		final Number[] nums = Converters.standard().convertObject(java.util.Arrays.asList(1, null, 3), Number[].class);
		assertArrayEquals(new Number[] { 1, null, 3 }, nums);
		assertArrayEquals(new Character[] { 'a', 'b', 'c' },
				Converters.standard().convertObject("abc", Character[].class));

		final java.sql.Array nullSqlArray = (java.sql.Array) java.lang.reflect.Proxy.newProxyInstance(
				java.sql.Array.class.getClassLoader(), new Class<?>[] { java.sql.Array.class },
				(proxy, method, args) -> "getArray".equals(method.getName()) ? null : null);
		assertEquals(null, Converters.standard().convertObject(nullSqlArray, Integer[].class));
	}

	@Test
	void geometryCopyNestingAndBoxFixes() {
		final dev.sqlapp.data.geometry.Point p = new dev.sqlapp.data.geometry.Point(1, 2);
		final dev.sqlapp.data.geometry.Point pCopy = new PointConverter().copy(p);
		pCopy.setX(99);
		assertEquals(1.0, p.getX());

		final dev.sqlapp.data.geometry.Box[] boxes = new dev.sqlapp.data.geometry.Box[] {
				new dev.sqlapp.data.geometry.Box(0, 0, 1, 1) };
		final dev.sqlapp.data.geometry.Box[] boxesCopy = new BoxArrayConverter(new BoxConverter()).copy(boxes);
		boxesCopy[0].getPoints()[0].setX(99);
		assertEquals(0.0, boxes[0].getPoints()[0].getX());

		assertEquals(new dev.sqlapp.data.geometry.Circle(0, 0, 1),
				new CircleConverter().convertObject(new StringBuilder("<(0,0),1>")));

		assertThrows(IllegalArgumentException.class, () -> new GeometryConverter()
				.convertObject("POINT" + "(".repeat(300) + "1 2" + ")".repeat(300)));
		assertThrows(IllegalArgumentException.class, () -> new GeometryConverter()
				.convertObject("010700000001000000".repeat(300) + "010700000000000000"));
		assertThrows(IllegalArgumentException.class, () -> SpatialGeometryConversions
				.fromSpatial(org.geolatte.geom.codec.Wkt.fromWkt("POLYGON((0 0, 1 0, 1 1, 1 0, 0 0))"),
						dev.sqlapp.data.geometry.Box.class));
	}

	@Test
	void equalsAndFreezeContractFixes() {
		assertFalse(new LocalDateConverter().equals(null));
		assertFalse(new YearMonthConverter().equals("other"));
		assertFalse(new StringConverter().equals(new TrimStringConverter()));
		assertFalse(new TrimStringConverter().equals(new StringConverter()));
		assertNotEquals((Object) Converters.standard().getConverter(Byte.class),
				(Object) Converters.standard().getConverter(byte.class));
		assertEquals(new IntArrayConverter(new IntegerConverter()), new IntArrayConverter(new IntegerConverter()));
		assertNotEquals(new EnumConverter<>(Color.class), new EnumConverter<>(DisplayStatus.class));
		final IntegerConverter child = new IntegerConverter();
		final PipeConverter pipe = new PipeConverter(child);
		pipe.freeze();
		assertTrue(child.isFrozen());
		assertEquals("x", new PipeConverter().format("x"));
	}
}
