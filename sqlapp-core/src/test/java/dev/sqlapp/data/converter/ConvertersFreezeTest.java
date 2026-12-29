/**
 * Copyright (C) 2007-2026 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.sql.Timestamp;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.text.NumberFormat;
import java.time.LocalDateTime;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Date;
import java.util.Locale;
import java.util.Map;

import org.junit.jupiter.api.Test;

class ConvertersFreezeTest {

	enum UnregisteredTestEnum {
		ALPHA, BETA
	}

	@Test
	void standardRegistryIsDeeplyFrozen() {
		final Converters standard = Converters.standard();
		assertTrue(standard.isFrozen());

		assertThrows(UnsupportedOperationException.class, () -> standard.put(String.class, new StringConverter()));
		assertThrows(UnsupportedOperationException.class, () -> standard.setConverterMap(Map.of()));
		assertThrows(UnsupportedOperationException.class, () -> standard.setStringConverter(new StringConverter()));
		assertThrows(UnsupportedOperationException.class, () -> standard.setNumberConverter(new NumberConverter()));
		assertThrows(UnsupportedOperationException.class, () -> standard.setEnumEmptyToNull(true));
		assertThrows(UnsupportedOperationException.class, standard::toIsoDateFormat);

		final ZonedDateTimeConverter zdt = standard.getConverter(ZonedDateTime.class);
		assertTrue(zdt.isFrozen());
		assertThrows(UnsupportedOperationException.class, () -> zdt.setFormat(DateTimeFormatter.ISO_ZONED_DATE_TIME));
		assertThrows(UnsupportedOperationException.class, () -> zdt.setParseFormats("uuuu-MM-dd"));
		assertThrows(UnsupportedOperationException.class, () -> zdt.addParseFormat("uuuu-MM-dd"));
		assertThrows(UnsupportedOperationException.class, () -> zdt.setUtc(true));
		assertThrows(UnsupportedOperationException.class, () -> zdt.setDefaultValue(() -> null));

		final DateConverter dateConverter = standard.getConverter(Date.class);
		assertTrue(dateConverter.isFrozen());
		assertTrue(dateConverter.getZonedDateTimeConverter().isFrozen());
		assertThrows(UnsupportedOperationException.class,
				() -> dateConverter.setZonedDateTimeConverter(new ZonedDateTimeConverter()));
		assertThrows(UnsupportedOperationException.class,
				() -> dateConverter.getZonedDateTimeConverter().setFormat("uuuu-MM-dd"));

		final BooleanConverter booleanConverter = standard.getConverter(Boolean.class);
		assertThrows(UnsupportedOperationException.class, () -> booleanConverter.setTrueString("Y"));
		assertThrows(UnsupportedOperationException.class, () -> booleanConverter.setFalseString("N"));
		assertThrows(UnsupportedOperationException.class, () -> booleanConverter.setStrings("Y", "N"));

		final StringConverter stringConverter = standard.getConverter(String.class);
		assertThrows(UnsupportedOperationException.class, () -> stringConverter.setUseIntern(true));
		assertThrows(UnsupportedOperationException.class, () -> stringConverter.setConverters(new Converters()));

		final NumberConverter numberConverter = standard.getConverter(Number.class);
		assertThrows(UnsupportedOperationException.class, () -> numberConverter.setDefaultClass(Long.class));
		assertThrows(UnsupportedOperationException.class, () -> numberConverter.setConverters(new Converters()));

		final Base64Converter binaryConverter = standard.getConverter(byte[].class);
		assertThrows(UnsupportedOperationException.class, () -> binaryConverter.setUnitConverter(new ByteConverter()));
		assertTrue(binaryConverter.getUnitConverter().isFrozen());
		assertThrows(UnsupportedOperationException.class, () -> binaryConverter.getUnitConverter().setDefaultValue(() -> (byte) 1));

		final LocaleConverter localeConverter = standard.getConverter(Locale.class);
		assertThrows(UnsupportedOperationException.class, () -> localeConverter.setToLanguageTag(true));

		final IntArrayConverter intArrayConverter = standard.getConverter(int[].class);
		assertTrue(intArrayConverter.isFrozen());
		assertThrows(UnsupportedOperationException.class, () -> intArrayConverter.setDefaultValue(() -> new int[0]));
	}

	@Test
	void clonedDateConverterFromFrozenRegistryIsMutable() {
		final DateConverter dateConverter = Converters.standard().getConverter(Date.class);
		final ZonedDateTimeConverter original = dateConverter.getZonedDateTimeConverter();
		assertTrue(original.isFrozen());

		final ZonedDateTimeConverter cloned = original.clone();
		assertFalse(cloned.isFrozen());
		cloned.setFormat("uuuu-MM-dd");
		assertEquals(DateTimeFormatter.ofPattern("uuuu-MM-dd").toString(), cloned.getFormat().toString());
		assertTrue(original.isFrozen());
	}

	@Test
	void frozenGettersReturnDefensiveCopies() {
		final Converters converters = new Converters();
		final BigDecimalConverter decimalConverter = converters.getConverter(BigDecimal.class);
		decimalConverter.setNumberFormat(new DecimalFormat("#,##0.00", DecimalFormatSymbols.getInstance(Locale.US)));
		converters.freeze();

		final NumberFormat nf1 = decimalConverter.getNumberFormat();
		final NumberFormat nf2 = decimalConverter.getNumberFormat();
		assertNotNull(nf1);
		assertNotSame(nf1, nf2);
		((DecimalFormat) nf1).applyPattern("0");
		assertEquals("1,234.50", decimalConverter.format(new BigDecimal("1234.50")));

		final LocalDateTimeConverter ldt = converters.getConverter(LocalDateTime.class);
		final DateTimeFormatter[] formats1 = ldt.getParseFormats();
		final DateTimeFormatter[] formats2 = ldt.getParseFormats();
		assertNotNull(formats1);
		assertNotSame(formats1, formats2);
		formats1[0] = null;
		assertNotNull(ldt.getParseFormats()[0]);
	}

	@Test
	void frozenBigDecimalAndBigIntegerWithCustomDecimalFormatConvertSafely() {
		final Converters converters = new Converters();
		final BigDecimalConverter bigDecimalConverter = converters.getConverter(BigDecimal.class);
		bigDecimalConverter.setNumberFormat(new DecimalFormat("#,##0.00", DecimalFormatSymbols.getInstance(Locale.US)));

		final BigIntegerConverter bigIntegerConverter = converters.getConverter(BigInteger.class);
		bigIntegerConverter.setNumberFormat(new DecimalFormat("#,##0", DecimalFormatSymbols.getInstance(Locale.US)));

		converters.freeze();

		assertEquals(new BigDecimal("12345678901234567890.25"),
				converters.convertObject("12,345,678,901,234,567,890.25", BigDecimal.class));
		assertEquals("1,234.50", converters.convertString(new BigDecimal("1234.5")));

		assertEquals(new BigInteger("12345678901234567890"),
				converters.convertObject("12,345,678,901,234,567,890", BigInteger.class));
		assertEquals("1,234", converters.convertString(new BigInteger("1234")));

		assertThrows(UnsupportedOperationException.class,
				() -> bigDecimalConverter.setNumberFormat(new DecimalFormat("0")));
		assertThrows(UnsupportedOperationException.class,
				() -> bigIntegerConverter.setNumberFormat(new DecimalFormat("0")));
	}

	@Test
	void lazyEnumAndEnumArrayConvertersAreFrozenWithoutMutatingConverterMap() {
		final Converters standard = Converters.standard();

		final EnumConverter<UnregisteredTestEnum> enumConverter = standard.getConverter(UnregisteredTestEnum.class);
		assertEquals(UnregisteredTestEnum.ALPHA, enumConverter.convertObject("ALPHA"));
		assertTrue(enumConverter.isFrozen());
		assertThrows(UnsupportedOperationException.class, () -> enumConverter.setEmptyToNull(true));
		assertFalse(standard.getConverterMap().containsKey(UnregisteredTestEnum.class));

		final EnumArrayConverter arrayConverter = (EnumArrayConverter) (Converter<?>) standard
				.getConverter(UnregisteredTestEnum[].class);
		final UnregisteredTestEnum[] converted = (UnregisteredTestEnum[]) arrayConverter
				.convertObject(new String[] { "ALPHA", "BETA" });
		assertEquals(2, converted.length);
		assertEquals(UnregisteredTestEnum.BETA, converted[1]);
		assertTrue(arrayConverter.isFrozen());
		assertThrows(UnsupportedOperationException.class,
				() -> arrayConverter.setDefaultValue(() -> new UnregisteredTestEnum[0]));
		assertFalse(standard.getConverterMap().containsKey(UnregisteredTestEnum[].class));
	}

	@Test
	void lazyEnumAndEnumArraySettingsSurviveUnrelatedPut() {
		final Converters converters = new Converters();

		final EnumConverter<UnregisteredTestEnum> enumConverter = converters.getConverter(UnregisteredTestEnum.class);
		enumConverter.setEmptyToNull(true);

		final EnumArrayConverter arrayConverter = (EnumArrayConverter) (Converter<?>) converters
				.getConverter(UnregisteredTestEnum[].class);
		arrayConverter.setDefaultValue(() -> new UnregisteredTestEnum[] { UnregisteredTestEnum.ALPHA });

		converters.put(StringBuilder.class, new StringConverter());

		final EnumConverter<UnregisteredTestEnum> afterEnum = converters.getConverter(UnregisteredTestEnum.class);
		assertTrue(afterEnum == enumConverter);
		assertTrue(afterEnum.isEmptyToNull());

		final EnumArrayConverter afterArray = (EnumArrayConverter) (Converter<?>) converters
				.getConverter(UnregisteredTestEnum[].class);
		assertTrue(afterArray == arrayConverter);
		assertEquals(1, afterArray.getDefaultValue().length);
		assertEquals(UnregisteredTestEnum.ALPHA, afterArray.getDefaultValue()[0]);

		converters.freeze();
		assertTrue(afterEnum.isFrozen());
		assertTrue(afterArray.isFrozen());
	}

	@Test
	void freezingStringConverterWithMutualReferenceTerminatesCleanly() {
		final Converters converters = new Converters();
		final StringConverter stringConverter = converters.getConverter(String.class);
		stringConverter.freeze();
		assertTrue(stringConverter.isFrozen());
		assertTrue(converters.isFrozen());
		assertTrue(((AbstractConverter<?>) converters.getConverter(Timestamp.class)).isFrozen());
	}
}
