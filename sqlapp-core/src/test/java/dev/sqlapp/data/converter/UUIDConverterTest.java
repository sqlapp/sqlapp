/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.converter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.util.BinaryUtils;

class UUIDConverterTest {

	private final UUIDConverter converter = new UUIDConverter();

	@Test
	void convertsPlainAndBracedGuidText() {
		final UUID expected = UUID.fromString("12345678-1234-1234-1234-1234567890ab");
		assertEquals(expected, converter.convertObject("12345678-1234-1234-1234-1234567890ab"));
		// Access / SQL Server GUID text
		assertEquals(expected, converter.convertObject("{12345678-1234-1234-1234-1234567890AB}"));
		assertEquals(expected, converter.convertObject(" {12345678-1234-1234-1234-1234567890AB} "));
	}

	@Test
	void convertsBinaryAndAsciiByteArrays() {
		final UUID expected = UUID.fromString("12345678-1234-1234-1234-1234567890ab");
		final byte[] raw16 = BinaryUtils.toBinary(expected);
		assertEquals(expected, converter.convertObject(raw16));
		assertEquals(expected, converter.convertObject(expected.toString().getBytes(StandardCharsets.US_ASCII)));
		assertEquals(expected,
				converter.convertObject("123456781234123412341234567890ab".getBytes(StandardCharsets.US_ASCII)));
		assertEquals(expected,
				converter.convertObject("{12345678-1234-1234-1234-1234567890AB}".getBytes(StandardCharsets.US_ASCII)));

		assertThrows(ConverterException.class, () -> converter.convertObject(new byte[] { 1, 2, 3 }));
		assertThrows(ConverterException.class,
				() -> converter.convertObject("not-a-valid-uuid-string-at-all-12345".getBytes(StandardCharsets.US_ASCII)));
	}

	@Test
	void standardDialectDisplaysBinaryAndAsciiUuidBytes() {
		final Dialect dialect = DialectResolver.getInstance().getDialect("standard", 1, 0);
		final Column column = new Column("id").setDataType(DataType.UUID);
		final UUID expected = UUID.fromString("12345678-1234-1234-1234-1234567890ab");

		assertEquals(expected.toString(), dialect.getValueForDisplay(column, BinaryUtils.toBinary(expected)));
		assertEquals(expected.toString(),
				dialect.getValueForDisplay(column, expected.toString().getBytes(StandardCharsets.US_ASCII)));
	}
}
