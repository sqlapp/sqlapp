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

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.text.NumberFormat;
import java.sql.Array;
import java.sql.Clob;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.TimeZone;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import org.junit.jupiter.api.Test;

class ConverterRegressionTest {

	private final Converters converters = new Converters();

	@Test
	void convertsCharactersWithoutTruncation() {
		assertEquals(Character.valueOf('a'), converters.convertObject("a", Character.class));
		assertEquals(Character.valueOf(' '), converters.convertObject(" ", char.class));
		assertEquals(Character.valueOf('\0'), converters.convertObject(null, char.class));
		assertEquals(Character.valueOf('\0'), converters.convertObject("", char.class));
		assertNull(converters.convertObject(null, Character.class));
		assertNull(converters.convertObject("", Character.class));
		assertEquals(Character.valueOf('日'), converters.convertObject(new StringBuilder("日"), Character.class));
		assertThrows(ConverterException.class, () -> converters.convertObject("ab", Character.class));
		assertThrows(ConverterException.class, () -> converters.convertObject("\uD83D\uDE00", char.class));
		assertThrows(ConverterException.class, () -> converters.convertObject(65, char.class));
	}

	@Test
	void characterConverterSupportsWrappersAndCopy() {
		final CharacterConverter converter = converters.getConverter(Character.class);
		assertEquals(Character.valueOf('x'), converter.convertObject((Supplier<String>) () -> "x"));
		assertEquals(Character.valueOf('x'), converter.convertObject(Optional.of("x")));
		assertNull(converter.convertObject(Optional.empty()));
		assertEquals(Character.valueOf('x'), converter.copy('x'));
		assertEquals("x", converters.convertString('x'));
	}

	@Test
	void convertsCharacterArraysAndText() {
		assertArrayEquals(new char[] { 'a', '\0', ' ' },
				converters.convertObject(Arrays.asList("a", null, " "), char[].class));
		assertArrayEquals(new Character[] { 'a', null, ' ' },
				converters.convertObject(new String[] { "a", null, " " }, Character[].class));
		final String text = "a日\uD83D\uDE00";
		final char[] result = converters.convertObject(text, char[].class);
		assertEquals(text, converters.convertString(result));
		assertArrayEquals(new char[0], converters.convertObject("", char[].class));
		assertArrayEquals(result, (char[]) converters.copy(result));
		assertNotSame(result, converters.copy(result));
	}

	@Test
	void arrayCopyConvertsElementsBeforeCopying() {
		final Converter<LocalDate[]> dates = converters.getConverter(LocalDate[].class);
		assertArrayEquals(new LocalDate[] { LocalDate.of(2026, 12, 31), null },
				dates.copy(new String[] { "2026-12-31", null }));
		assertArrayEquals(new Duration[] { Duration.ofHours(2) },
				converters.getConverter(Duration[].class).copy(List.of("PT2H")));
	}

	@Test
	void arrayCopyKeepsMutableElementsIndependent() {
		final java.util.Date date = new java.util.Date(1234);
		final java.util.Date[] original = { date, null };
		final Converter<java.util.Date[]> dates = converters.getConverter(java.util.Date[].class);
		final java.util.Date[] copied = dates.copy(original);
		assertArrayEquals(original, copied);
		assertNotSame(original, copied);
		assertNotSame(date, copied[0]);
		copied[0].setTime(5678);
		assertEquals(1234, date.getTime());
		dates.setDefaultValue(() -> original);
		assertNotSame(date, dates.getDefaultValue()[0]);
		assertNull(dates.copy(null));
	}

	@Test
	void characterArraysUnwrapBeforeSpecializedConversion() {
		final Object supplied = (Supplier<Object>) () -> Optional.of(new StringBuilder("abc"));
		final char[] expected = { 'a', 'b', 'c' };
		assertArrayEquals(expected, converters.convertObject(supplied, char[].class));
		assertArrayEquals(new Character[] { 'a', 'b', 'c' },
				converters.convertObject(supplied, Character[].class));
		assertArrayEquals(expected,
				converters.getConverter(char[].class).convertObject(supplied, null));
		assertArrayEquals(new char[0],
				converters.convertObject((Object) (Supplier<String>) () -> "", char[].class));
		assertNull(converters.getConverter(char[].class).convertObject(Optional.empty()));
	}

	@Test
	void characterArrayCopyUsesSpecializedConversion() {
		assertArrayEquals(new char[] { 'a', 'b', 'c' }, converters.getConverter(char[].class).copy("abc"));
		assertArrayEquals(new Character[] { 'a', 'b', 'c' },
				converters.getConverter(Character[].class).copy(Optional.of("abc")));
	}

	@Test
	void convertsBooleanArrays() {
		assertArrayEquals(new boolean[] { true, false, false, true },
				converters.convertObject(new String[] { "true", null, "off", "1" }, boolean[].class));
		assertArrayEquals(new Boolean[] { true, null, false },
				converters.convertObject(Arrays.asList("yes", null, "no"), Boolean[].class));
		assertEquals("[true, false]", converters.convertString(new boolean[] { true, false }));
		assertArrayEquals(new boolean[0], converters.convertObject(List.of(), boolean[].class));
	}

	@Test
	void convertsNonCollectionIterablesToPrimitiveArrays() {
		final Iterable<String> input = () -> Arrays.asList("1", null, "0").iterator();
		assertArrayEquals(new int[] { 1, 0, 0 }, converters.convertObject(input, int[].class));
		assertArrayEquals(new boolean[] { true, false, false }, converters.convertObject(input, boolean[].class));
		assertArrayEquals(new char[] { '1', '\0', '0' }, converters.convertObject(input, char[].class));
	}

	@Test
	void convertsJdbcArrayAndReleasesIt() {
		final AtomicBoolean freed = new AtomicBoolean();
		final Array input = jdbcArray(new String[] { "1", null, "2" }, freed);
		assertArrayEquals(new int[] { 1, 0, 2 }, converters.convertObject(input, int[].class));
		assertTrue(freed.get());
	}

	@Test
	void releasesJdbcArrayOnConversionFailure() {
		final AtomicBoolean freed = new AtomicBoolean();
		assertThrows(ConverterException.class,
				() -> converters.convertObject(jdbcArray(new String[] { "ab" }, freed), char[].class));
		assertTrue(freed.get());
	}

	private Array jdbcArray(final Object values, final AtomicBoolean freed) {
		return (Array) Proxy.newProxyInstance(Array.class.getClassLoader(), new Class<?>[] { Array.class },
				(proxy, method, args) -> {
					if (method.getName().equals("getArray")) {
						return values;
					} else if (method.getName().equals("free")) {
						freed.set(true);
						return null;
					}
					throw new UnsupportedOperationException(method.getName());
				});
	}

	@Test
	void formatsPrimitiveNumericArrays() {
		assertEquals("[1, 2]", converters.convertString(new int[] { 1, 2 }));
		assertEquals("[1, 2]", converters.convertString(new long[] { 1, 2 }));
		assertEquals("[1, 2]", converters.convertString(new short[] { 1, 2 }));
		assertEquals("[1.0, 2.0]", converters.convertString(new float[] { 1, 2 }));
		assertEquals("[1.0, 2.0]", converters.convertString(new double[] { 1, 2 }));
	}

	@Test
	void evaluatesArrayDefaultSupplierAndCopiesItsValue() {
		final Converter<int[]> converter = converters.getConverter(int[].class);
		final int[] value = { 1, 2 };
		converter.setDefaultValue(() -> value);
		assertArrayEquals(value, converter.getDefaultValue());
		assertNotSame(value, converter.getDefaultValue());
		converter.setDefaultValue(() -> null);
		assertNull(converter.getDefaultValue());
	}

	@Test
	void usesConfiguredStringConverterForScalarAndArray() {
		final TrimStringConverter converter = new TrimStringConverter();
		converters.setStringConverter(converter);
		assertSame(converter, converters.getConverter(String.class));
		assertSame(converter, converters.getConverter(Clob.class));
		assertEquals("a", converters.convertObject(" a ", String.class));
		assertArrayEquals(new String[] { "a" }, converters.convertObject(new String[] { " a " }, String[].class));
	}

	@Test
	void formatsNullWithInternEnabled() {
		final StringConverter converter = new StringConverter();
		converter.setUseIntern(true);
		assertNull(converter.format(null));
	}

	@Test
	void convertsNumberAndFormatsUnregisteredNumberSubclass() {
		assertTrue(converters.isConvertable(Number.class));
		assertEquals(new BigDecimal("1.25"), converters.convertObject("1.25", Number.class));
		assertEquals("42", converters.convertString(new AtomicInteger(42)));
		final NumberConverter converter = new NumberConverter().setDefaultClass(Long.class);
		converters.setNumberConverter(converter);
		assertEquals(42L, converters.convertObject("42", Number.class));
		assertArrayEquals(new Number[] { 42L }, converters.convertObject(new String[] { "42" }, Number[].class));
	}

	@Test
	void formatsLocalDateTimeAsIsoWithoutAnOffset() {
		converters.toIsoDateFormat();
		assertEquals("2026-09-18T12:34:56.123456789",
				converters.convertString(LocalDateTime.of(2026, 9, 18, 12, 34, 56, 123456789)));
	}

	@Test
	void formatsNumbersWithConfiguredNumberFormat() {
		assertNumberFormat(Byte.class, (byte) 12);
		assertNumberFormat(Short.class, (short) 12);
		assertNumberFormat(Integer.class, 12);
		assertNumberFormat(Long.class, 12L);
		assertNumberFormat(Float.class, 12f);
		assertNumberFormat(Double.class, 12d);
		assertNumberFormat(BigInteger.class, BigInteger.valueOf(12));
		assertNumberFormat(BigDecimal.class, BigDecimal.valueOf(12));
	}

	@Test
	void formattedIntegralNumbersTruncateFractionsAfterParsingWholeText() {
		assertFormattedFraction(Byte.class, (byte) 12);
		assertFormattedFraction(Short.class, (short) 12);
		assertFormattedFraction(Integer.class, 12);
		assertFormattedFraction(Long.class, 12L);
		assertFormattedFraction(BigInteger.class, BigInteger.valueOf(12));
		final IntegerConverter integer = new IntegerConverter();
		integer.setNumberFormat(NumberFormat.getNumberInstance(Locale.GERMANY));
		assertEquals(1234, integer.convertObject("1.234,9"));
		assertEquals(-1234, integer.convertObject("-1.234,9"));
		final OptionalIntConverter optionalInt = new OptionalIntConverter();
		optionalInt.setNumberFormat(NumberFormat.getNumberInstance(Locale.US));
		assertEquals(java.util.OptionalInt.of(1234), optionalInt.convertObject("1,234.9"));
		final OptionalLongConverter optionalLong = new OptionalLongConverter();
		optionalLong.setNumberFormat(NumberFormat.getNumberInstance(Locale.US));
		assertEquals(java.util.OptionalLong.of(Long.MAX_VALUE),
				optionalLong.convertObject("9,223,372,036,854,775,807.9"));
	}

	private <T extends Number> void assertFormattedFraction(final Class<T> type, final T expected) {
		final AbstractNumberConverter<T> converter = converters.getConverter(type);
		final NumberFormat format = NumberFormat.getIntegerInstance(Locale.US);
		converter.setNumberFormat(format);
		assertTrue(format.isParseIntegerOnly());
		assertEquals(expected, converter.convertObject("12.9"));
		assertThrows(ConverterException.class, () -> converter.convertObject("12.9abc"));
	}

	@Test
	void formattedIntegralNumbersKeepExactRangeBoundaries() {
		final LongConverter converter = new LongConverter();
		converter.setNumberFormat(NumberFormat.getNumberInstance(Locale.US));
		assertEquals(Long.MAX_VALUE, converter.convertObject("9,223,372,036,854,775,807.9"));
		assertEquals(Long.MIN_VALUE, converter.convertObject("-9,223,372,036,854,775,808.9"));
		assertThrows(ConverterException.class, () -> converter.convertObject("9,223,372,036,854,775,808.0"));
		assertThrows(ConverterException.class, () -> converter.convertObject("-9,223,372,036,854,775,809.0"));
	}

	private <T extends Number> void assertNumberFormat(final Class<T> type, final T value) {
		final AbstractNumberConverter<T> converter = converters.getConverter(type);
		converter.setNumberFormat(new DecimalFormat("000.00", DecimalFormatSymbols.getInstance(Locale.ROOT)));
		assertEquals("012.00", converters.convertString(value));
	}

	@Test
	void preservesZoneOffsetWhenConvertingToTimeZone() {
		final TimeZone result = converters.convertObject(ZoneOffset.ofHoursMinutes(5, 30), TimeZone.class);
		assertEquals(19800000, result.getRawOffset());
	}

	@Test
	void comparesDefaultConvertersWithoutCastingToDateConverter() {
		assertEquals(new DefaultConverter(), new DefaultConverter());
	}
}
