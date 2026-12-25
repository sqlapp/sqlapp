package dev.sqlapp.data.db.maintenance.purge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.schemas.Column;

class RowPurgeCutoffTest {

	private static RowPurgePolicy policy(String zone, RowPurgeRetention.Unit unit, int amount,
			BoundaryAlignment alignment) {
		return new RowPurgePolicy("jobs", null, "public", "jobs", "created_at", ZoneId.of(zone),
				new RowPurgeRetention(unit, amount), alignment, List.of(), RowPurgeAction.DELETE, null);
	}

	private static RowPurgeCutoff compute(RowPurgePolicy policy, DataType type, String now) {
		return RowPurgeCutoff.compute(policy, new Column("created_at").setDataType(type), Instant.parse(now));
	}

	@Test
	void computesTypedBoundsInTheExplicitZone() {
		RowPurgePolicy policy = policy("Asia/Tokyo", RowPurgeRetention.Unit.DAY, 90, null);
		String now = "2026-12-23T01:23:45Z";
		assertEquals(LocalDate.of(2026, 9, 24), compute(policy, DataType.DATE, now).value());
		assertEquals(LocalDateTime.of(2026, 9, 24, 0, 0), compute(policy, DataType.TIMESTAMP, now).value());
		assertEquals(OffsetDateTime.parse("2026-09-24T00:00:00+09:00"),
				compute(policy, DataType.TIMESTAMP_WITH_TIMEZONE, now).value());
	}

	@Test
	void zeroExactRetentionUsesTheCurrentInstantTruncatedDownToSeconds() {
		RowPurgePolicy policy = policy("UTC", RowPurgeRetention.Unit.DAY, 0, BoundaryAlignment.EXACT);
		assertEquals(LocalDateTime.parse("2026-12-23T10:20:30"),
				compute(policy, DataType.TIMESTAMP, "2026-12-23T10:20:30.987654321Z").value());
	}

	@Test
	void handlesMonthEndsAndLeapYearsWithCalendarArithmetic() {
		assertEquals(LocalDate.of(2028, 2, 29),
				compute(policy("UTC", RowPurgeRetention.Unit.MONTH, 1, null), DataType.DATE, "2028-03-31T12:00:00Z")
						.value());
		assertEquals(LocalDate.of(2027, 2, 28),
				compute(policy("UTC", RowPurgeRetention.Unit.YEAR, 1, null), DataType.DATE, "2028-02-29T12:00:00Z")
						.value());
	}

	@Test
	void rejectsUnsupportedAlignmentAndColumnTypes() {
		assertThrows(IllegalArgumentException.class,
				() -> policy("UTC", RowPurgeRetention.Unit.HOUR, 1, BoundaryAlignment.DAY_START));
		assertThrows(IllegalArgumentException.class,
				() -> policy("UTC", RowPurgeRetention.Unit.MONTH, 1, BoundaryAlignment.HOUR_START));
		RowPurgePolicy exact = policy("UTC", RowPurgeRetention.Unit.DAY, 0, BoundaryAlignment.EXACT);
		assertTrue(assertThrows(IllegalArgumentException.class,
				() -> compute(exact, DataType.DATE, "2026-12-23T12:00:00Z")).getMessage()
				.contains("UNSUPPORTED_ALIGNMENT"));
		for (DataType type : List.of(DataType.VARCHAR, DataType.TIME, DataType.TIMESTAMPVERSION)) {
			assertTrue(assertThrows(IllegalArgumentException.class, () -> compute(exact, type, "2026-12-23T12:00:00Z"))
					.getMessage().contains("UNSUPPORTED_COLUMN_TYPE"));
		}
	}

	@Test
	void rejectsBothDstGapsAndOverlapsReachedByRetention() {
		RowPurgePolicy monthly = policy("America/New_York", RowPurgeRetention.Unit.MONTH, 1, BoundaryAlignment.EXACT);
		for (String now : List.of("2026-04-08T06:30:00Z", "2026-12-01T06:30:00Z")) {
			assertTrue(assertThrows(IllegalArgumentException.class,
					() -> compute(monthly, DataType.TIMESTAMP_WITH_TIMEZONE, now)).getMessage()
					.contains("LOCAL_TIME_NOT_UNIQUE"));
		}
		// Wall-clock values are not converted to a guessed instant.
		assertEquals(LocalDateTime.parse("2026-03-08T02:30:00"),
				compute(monthly, DataType.TIMESTAMP, "2026-04-08T06:30:00Z").value());
	}

	@Test
	void rejectsAnAmbiguousAnchoredHourAndAMidnightGap() {
		RowPurgePolicy hourly = policy("America/New_York", RowPurgeRetention.Unit.HOUR, 0, null);
		assertThrows(IllegalArgumentException.class,
				() -> compute(hourly, DataType.TIMESTAMP_WITH_TIMEZONE, "2026-11-01T05:30:00Z"));
		RowPurgePolicy daily = policy("America/Sao_Paulo", RowPurgeRetention.Unit.DAY, 0, null);
		assertTrue(assertThrows(IllegalArgumentException.class,
				() -> compute(daily, DataType.TIMESTAMP_WITH_TIMEZONE, "2018-11-04T15:00:00Z")).getMessage()
				.contains("LOCAL_TIME_NOT_UNIQUE"));
	}

	@Test
	void hoursMeanLocalWallClockHoursAcrossDstRatherThanElapsedHours() {
		RowPurgePolicy hourly = policy("America/New_York", RowPurgeRetention.Unit.HOUR, 2, BoundaryAlignment.EXACT);
		assertEquals(OffsetDateTime.parse("2026-03-08T01:30:00-05:00"),
				compute(hourly, DataType.TIMESTAMP_WITH_TIMEZONE, "2026-03-08T07:30:00Z").value());
	}

	@Test
	void approvedExactCutoffSurvivesTimePassingAndNeverExpandsTheRange() {
		RowPurgePolicy policy = policy("UTC", RowPurgeRetention.Unit.DAY, 0, BoundaryAlignment.EXACT);
		RowPurgeCutoff approved = compute(policy, DataType.TIMESTAMP, "2026-12-23T23:59:59Z");
		RowPurgeCutoff live = compute(policy, DataType.TIMESTAMP, "2026-12-24T00:00:02Z");
		assertSame(approved, live.effectiveWithApproval(approved));
		assertSame(live, live.effectiveWithApproval(null));
		assertSame(live, live.effectiveWithApproval(live));
		assertTrue(assertThrows(IllegalArgumentException.class, () -> approved.effectiveWithApproval(live)).getMessage()
				.contains("APPROVED_CUTOFF_IN_FUTURE"));
	}

	@Test
	void approvalComparesZonedBoundsByInstantAndRejectsTypeChanges() {
		RowPurgeCutoff live = new RowPurgeCutoff(DataType.TIMESTAMP_WITH_TIMEZONE,
				OffsetDateTime.parse("2026-12-23T10:00:00+09:00"));
		RowPurgeCutoff sameInstant = new RowPurgeCutoff(DataType.TIMESTAMP_WITH_TIMEZONE,
				OffsetDateTime.parse("2026-12-23T01:00:00Z"));
		assertSame(sameInstant, live.effectiveWithApproval(sameInstant));
		RowPurgeCutoff date = new RowPurgeCutoff(DataType.DATE, LocalDate.of(2026, 12, 23));
		assertThrows(IllegalArgumentException.class, () -> live.effectiveWithApproval(date));
		assertThrows(IllegalArgumentException.class,
				() -> new RowPurgeCutoff(DataType.DATE, LocalDateTime.of(2026, 12, 23, 0, 0)));
	}
}
