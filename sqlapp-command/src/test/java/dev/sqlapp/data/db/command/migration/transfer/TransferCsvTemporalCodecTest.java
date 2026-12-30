/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.command.migration.transfer;

import static org.junit.jupiter.api.Assertions.*;
import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.schemas.Column;
import org.junit.jupiter.api.Test;

class TransferCsvTemporalCodecTest {
	@Test
	void rejectsInvalidDatesOffsetsAndPrecisionLossRatherThanNormalizing() {
		final var date = new Column("D").setDataType(DataType.DATE);
		final var time = new Column("T").setDataType(DataType.TIME).setLength(0);
		final var timestamp = new Column("TS").setDataType(DataType.TIMESTAMP).setLength(9);
		for (String invalid : new String[] { "2023-02-29", "2024-02-30", "0000-01-01", "2024-1-1", "2024-01-01Z",
				" 2024-01-01" })
			assertThrows(RuntimeException.class, () -> TransferCsvTemporalCodec.decode(date, invalid), invalid);
		for (String invalid : new String[] { "24:00:00", "23:59:60", "12:00", "12:00:00.1", "12:00:00Z",
				"12:00:00+09:00" })
			assertThrows(RuntimeException.class, () -> TransferCsvTemporalCodec.decode(time, invalid), invalid);
		for (String invalid : new String[] { "2024-02-30T12:00:00", "2024-01-01 12:00:00", "2024-01-01T12:00:00Z",
				"2024-01-01T12:00:00.1234567890" })
			assertThrows(RuntimeException.class, () -> TransferCsvTemporalCodec.decode(timestamp, invalid), invalid);
		assertThrows(RuntimeException.class,
				() -> TransferCsvTemporalCodec.decode(timestamp.clone().setLength(3), "2024-01-01T12:00:00.1234"));
		for (var column : new Column[] { time.clone().setLength(6), time.clone().setLength(null),
				timestamp.clone().setLength(null), new Column("TZ").setDataType(DataType.TIMESTAMP_WITH_TIMEZONE),
				new Column("ALIAS").setDataType(DataType.DATETIME) })
			assertThrows(IllegalArgumentException.class, () -> TransferCsvTemporalCodec.decode(column, null));
	}

	@Test
	void roundTripsDatesAsLocalDate() {
		final var date = new Column("D").setDataType(DataType.DATE);
		final var value = java.time.LocalDate.of(2026, 3, 8);
		assertEquals("2026-03-08", TransferCsvTemporalCodec.encode(date, value));
		assertEquals(value, TransferCsvTemporalCodec.decode(date, "2026-03-08"));
		assertNull(TransferCsvTemporalCodec.decode(date, null));
	}

	@Test
	void roundTripsWholeSecondTimesAndRefusesAFraction() {
		final var time = new Column("T").setDataType(DataType.TIME).setLength(0);
		final var value = java.time.LocalTime.of(12, 34, 0);
		assertEquals("12:34:00", TransferCsvTemporalCodec.encode(time, value));
		assertEquals(value, TransferCsvTemporalCodec.decode(time, "12:34:00"));
		assertThrows(IllegalArgumentException.class, () -> TransferCsvTemporalCodec.encode(time, value.plusNanos(1)));
	}

	@Test
	void preservesNanosecondsAndDstGapLocalTimesWithoutNormalization() {
		final var timestamp = new Column("TS").setDataType(DataType.TIMESTAMP).setLength(9);
		final var original = java.util.TimeZone.getDefault();
		try {
			java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("America/New_York"));
			final var value = (java.time.LocalDateTime) TransferCsvTemporalCodec.decode(timestamp,
					"2024-02-29T23:59:59.123456789");
			assertEquals(123456789, value.getNano());
			assertEquals("2024-02-29T23:59:59.123456789", TransferCsvTemporalCodec.encode(timestamp, value));
			final var dstGap = (java.time.LocalDateTime) TransferCsvTemporalCodec.decode(timestamp,
					"2024-03-10T02:30:00");
			assertEquals(java.time.LocalDateTime.of(2024, 3, 10, 2, 30, 0), dstGap);
			assertEquals("2024-03-10T02:30:00", TransferCsvTemporalCodec.encode(timestamp, dstGap));
			assertNull(TransferCsvTemporalCodec.decode(timestamp, null));
		} finally {
			java.util.TimeZone.setDefault(original);
		}
	}
}
