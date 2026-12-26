/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.maintenance.purge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;

class RowPurgeEpochCutoffTest {

	private static final ZoneId TOKYO = ZoneId.of("Asia/Tokyo");

	@Test
	void takesALocalCutoffInTheTimeZoneOfThePolicy() {
		RowPurgeCutoff cutoff = new RowPurgeCutoff(DataType.TIMESTAMP, LocalDateTime.of(2020, 1, 1, 9, 0, 0, 750_000_000));
		// 2020-01-01T00:00:00.750Z
		assertEquals(1577836800L, new RowPurgeStatement.EpochCutoff(TOKYO, 1).value(cutoff));
		assertEquals(1577836800750L, new RowPurgeStatement.EpochCutoff(TOKYO, 1000).value(cutoff));
	}

	@Test
	void takesADateAtTheStartOfItsDay() {
		RowPurgeCutoff cutoff = new RowPurgeCutoff(DataType.DATE, LocalDate.of(2020, 1, 1));
		assertEquals(1577804400L, new RowPurgeStatement.EpochCutoff(TOKYO, 1).value(cutoff));
	}

	@Test
	void takesAZonedCutoffAsItsInstant() {
		RowPurgeCutoff cutoff = new RowPurgeCutoff(DataType.TIMESTAMP_WITH_TIMEZONE,
				OffsetDateTime.of(2020, 1, 1, 0, 0, 0, 0, ZoneOffset.UTC));
		assertEquals(1577836800L, new RowPurgeStatement.EpochCutoff(TOKYO, 1).value(cutoff));
	}

	@Test
	void roundsABeforeEpochCutoffDown() {
		RowPurgeCutoff cutoff = new RowPurgeCutoff(DataType.TIMESTAMP, LocalDateTime.of(1969, 12, 31, 23, 59, 59, 500_000_000));
		assertEquals(-1L, new RowPurgeStatement.EpochCutoff(ZoneOffset.UTC, 1).value(cutoff));
		assertEquals(-500L, new RowPurgeStatement.EpochCutoff(ZoneOffset.UTC, 1000).value(cutoff));
	}

	@Test
	void acceptsSecondsAndMillisecondsOnly() {
		assertThrows(IllegalArgumentException.class, () -> new RowPurgeStatement.EpochCutoff(TOKYO, 60));
	}
}
