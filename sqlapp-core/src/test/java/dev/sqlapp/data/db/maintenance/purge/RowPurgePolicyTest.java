package dev.sqlapp.data.db.maintenance.purge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

class RowPurgePolicyTest {

	@Test
	void commonPathIsReportOnlyAndAdvancedDefaultsDoNotEnableDeletion() {
		RowPurgePolicy policy = new RowPurgePolicy("expired", "jobs", "expires_at", ZoneId.of("UTC"),
				new RowPurgeRetention(RowPurgeRetention.Unit.DAY, 0));
		assertNull(policy.action());
		assertEquals(BoundaryAlignment.DAY_START, policy.boundaryAlignment());
		assertTrue(policy.filters().isEmpty());
		assertNull(policy.execution().batchSize());
		assertTrue(policy.execution().isAutoBatchSize());
		assertEquals(100000, policy.execution().maxRowsPerRun());
		assertEquals(Duration.ofMinutes(10), policy.execution().maxDurationPerTable());
		assertEquals(ForeignKeyPolicy.DENY, policy.execution().foreignKeyPolicy());
		assertTrue(policy.execution().requireIndex());
		assertFalse(policy.execution().skipLocked());
		assertEquals(0, policy.execution().maxRetriesPerBatch());
		assertEquals(RowPurgeAction.DELETE, policy.withAction(RowPurgeAction.DELETE).action());
		assertNull(policy.action());
	}

	@Test
	void hoursDefaultToTheHourBoundaryAndNegativeRetentionIsRejected() {
		RowPurgePolicy policy = new RowPurgePolicy("h", "jobs", "created_at", ZoneId.of("UTC"),
				new RowPurgeRetention(RowPurgeRetention.Unit.HOUR, 12));
		assertEquals(BoundaryAlignment.HOUR_START, policy.boundaryAlignment());
		assertThrows(IllegalArgumentException.class, () -> new RowPurgeRetention(RowPurgeRetention.Unit.DAY, -1));
	}

	@Test
	void immutableFiltersRejectNullsMutableValuesAndNonFiniteNumbers() {
		List<Object> values = new ArrayList<>(List.of("CLOSED"));
		RowPurgeFilter filter = new RowPurgeFilter("status", RowPurgeFilter.Operator.IN, values);
		values.add("OPEN");
		assertEquals(List.of("CLOSED"), filter.values());
		assertThrows(UnsupportedOperationException.class, () -> filter.values().add("OPEN"));
		assertThrows(IllegalArgumentException.class,
				() -> new RowPurgeFilter("status", RowPurgeFilter.Operator.IN, List.of()));
		for (Object value : new Object[] { null, Double.NaN, Double.POSITIVE_INFINITY, new StringBuilder("CLOSED") }) {
			assertThrows(IllegalArgumentException.class,
					() -> new RowPurgeFilter("status", RowPurgeFilter.Operator.EQUALS, java.util.Arrays.asList(value)));
		}
		assertThrows(IllegalArgumentException.class,
				() -> new RowPurgeFilter("status", RowPurgeFilter.Operator.IS_NULL, List.of("unused")));
	}

	@Test
	void aBudgetSmallerThanOneBatchIsValidButAnUnboundedBudgetIsNot() {
		RowPurgePolicy.Execution execution = new RowPurgePolicy.Execution(1000, 1, Duration.ofSeconds(1), Duration.ZERO,
				true, ForeignKeyPolicy.DENY, false, 0);
		assertEquals(1, execution.maxRowsPerRun());
		assertEquals(1_000_000, new RowPurgePolicy.Execution(1_000_000, 1, Duration.ofSeconds(1), Duration.ZERO, true,
				ForeignKeyPolicy.DENY, false, 0).batchSize());
		assertThrows(IllegalArgumentException.class, () -> new RowPurgePolicy.Execution(1_000_001, 1,
				Duration.ofSeconds(1), Duration.ZERO, true, ForeignKeyPolicy.DENY, false, 0));
		assertThrows(IllegalArgumentException.class, () -> new RowPurgePolicy.Execution(1000, 0, Duration.ofSeconds(1),
				Duration.ZERO, true, ForeignKeyPolicy.DENY, false, 0));
		assertThrows(IllegalArgumentException.class, () -> new RowPurgePolicy.Execution(1000, 1, Duration.ZERO,
				Duration.ZERO, true, ForeignKeyPolicy.DENY, false, 0));
	}
}
