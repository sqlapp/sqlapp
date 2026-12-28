/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.hirdb;

import static org.junit.jupiter.api.Assertions.*;

import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.schemas.Column;

class HiRDBTemporalLiteralTest {

	@Test
	void constantsWorkInValuesPredicatesAndDefaults() {
		assertEquals("'2026-01-02'", literal(DataType.DATE, null, LocalDate.of(2026, 1, 2)));
		assertEquals("'03:04:05'", literal(DataType.TIME, null, LocalTime.of(3, 4, 5)));
		assertEquals("'03:04:00'", literal(DataType.TIME, null, "03:04:00"));
		assertEquals("'2026-01-02 03:04:05'", literal(DataType.TIMESTAMP, null, "2026-01-02 03:04:05"));
		for (int precision : new int[] { 0, 2, 4, 6 }) {
			String fraction = precision == 0 ? "" : "." + "123456".substring(0, precision);
			String value = "2026-01-02 03:04:05" + fraction;
			assertEquals("'" + value + "'", literal(DataType.TIMESTAMP, precision, value));
		}
		assertEquals("'2026-01-02 03:04:05.000000'", literal(DataType.TIMESTAMP, 6, "2026-01-02 03:04:05"));
		assertEquals("'2026-01-02 03:04:05.123000'", literal(DataType.TIMESTAMP, 6, "2026-01-02 03:04:05.123"));
	}

	@Test
	void refusesFractionalTimeWithoutDiscardingDigits() {
		for (Object value : List.of(LocalTime.of(3, 4, 5, 123456000), "03:04:05.000000001",
				Timestamp.valueOf("2026-01-02 03:04:05.123456")))
			assertTrue(assertThrows(IllegalArgumentException.class, () -> literal(DataType.TIME, null, value))
					.getMessage().contains("fractional seconds"));
	}

	@Test
	void refusesTimestampPrecisionLossIncludingJdbcTimestampAndText() {
		for (Object value : List.of(LocalDateTime.parse("2026-01-02T03:04:05.123456789"),
				Timestamp.valueOf("2026-01-02 03:04:05.123456789"), "2026-01-02 03:04:05.123456789"))
			assertThrows(IllegalArgumentException.class, () -> literal(DataType.TIMESTAMP, 6, value));
		for (Integer precision : new Integer[] { null, 0, 2, 4 })
			assertThrows(IllegalArgumentException.class,
					() -> literal(DataType.TIMESTAMP, precision, "2026-01-02 03:04:05.123456"));
	}

	@Test
	void acceptsRedundantZeroDigitsAndRejectsInvalidColumnPrecision() {
		assertEquals("'2026-01-02 03:04:05.12'", literal(DataType.TIMESTAMP, 2, "2026-01-02 03:04:05.120000000"));
		for (int precision : new int[] { -1, 1, 3, 5, 7, 9 })
			assertThrows(IllegalArgumentException.class,
					() -> literal(DataType.TIMESTAMP, precision, "2026-01-02 03:04:05"));
	}

	@Test
	void preservesNullDefaultsAndTemporalArrayValidation() {
		var column = new Column("C").setDataType(DataType.TIMESTAMP).setLength(6);
		assertEquals("NULL", DialectHolder.defaultDialect.getSqlValueDefinition(column, null));
		column.setNotNull(true).setDefaultValue("CURRENT_TIMESTAMP(6)");
		assertEquals("CURRENT_TIMESTAMP(6)", DialectHolder.defaultDialect.getSqlValueDefinition(column, null));
		column.setNotNull(false).setArrayDimension(1).setArrayDimensionLowerBound(1).setArrayDimensionUpperBound(2);
		assertEquals("ARRAY['2026-01-02 03:04:05.123000',NULL]", DialectHolder.defaultDialect
				.getSqlValueDefinition(column, java.util.Arrays.asList("2026-01-02 03:04:05.123", null)));
		assertThrows(IllegalArgumentException.class, () -> DialectHolder.defaultDialect
				.getSqlValueDefinition(column, List.of("2026-01-02 03:04:05.123456789")));
	}

	@Test
	void emptyTemporalValuesBecomeSqlNullEvenWithANotNullDefault() {
		for (DataType type : List.of(DataType.DATE, DataType.TIME, DataType.TIMESTAMP)) {
			var column = new Column("EMPTY_VALUE").setDataType(type);
			if (type == DataType.TIMESTAMP) column.setLength(6);
			assertEquals("NULL", DialectHolder.defaultDialect.getSqlValueDefinition(column, ""));
			column.setNotNull(true).setDefaultValue("CURRENT_TIMESTAMP");
			assertEquals("NULL", DialectHolder.defaultDialect.getSqlValueDefinition(column, ""));
		}
	}

	@Test
	void precisionErrorsIdentifyColumnOriginalValueAndPrecision() {
		for (DataType type : List.of(DataType.TIME, DataType.TIMESTAMP)) {
			String value = type == DataType.TIME ? "03:04:05.123456" : "2026-01-02 03:04:05.123456";
			var column = new Column("AUDIT_TIME").setDataType(type);
			if (type == DataType.TIMESTAMP) column.setLength(2);
			String message = assertThrows(IllegalArgumentException.class,
					() -> DialectHolder.defaultDialect.getSqlValueDefinition(column, value)).getMessage();
			assertTrue(message.contains("column=AUDIT_TIME"), message);
			assertTrue(message.contains("value=" + value), message);
			assertTrue(message.contains("precision=" + (type == DataType.TIME ? 0 : 2)), message);
		}
	}

	@Test
	void advertisesNoGeneratedKeysForTheType4Driver() {
		assertFalse(DialectHolder.defaultDialect.supportsIdentity());
		assertFalse(DialectHolder.defaultDialect.supportsGeneratedKeys());
	}

	private String literal(DataType type, Integer precision, Object value) {
		return DialectHolder.defaultDialect.getSqlValueDefinition(new Column("C").setDataType(type)
				.setLength(precision == null ? null : precision.longValue()), value);
	}
}
