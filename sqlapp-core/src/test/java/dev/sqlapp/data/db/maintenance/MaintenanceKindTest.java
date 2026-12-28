package dev.sqlapp.data.db.maintenance;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class MaintenanceKindTest {

	@Test
	void resolvesSectionAndEnumNames() {
		assertEquals(MaintenanceKind.ROW_PURGE, MaintenanceKind.of("rowPurge"));
		assertEquals(MaintenanceKind.ROW_PURGE, MaintenanceKind.of("ROW_PURGE"));
		assertEquals(MaintenanceKind.PARTITIONS, MaintenanceKind.of(" partitions "));
		assertThrows(IllegalArgumentException.class, () -> MaintenanceKind.of("partition"));
		assertThrows(IllegalArgumentException.class, () -> MaintenanceKind.of(null));
	}

	@Test
	void runsTheKindsInTheAgreedOrder() {
		assertEquals(
				java.util.List.of(MaintenanceKind.PARTITIONS, MaintenanceKind.ROW_PURGE, MaintenanceKind.INDEXES,
						MaintenanceKind.STATISTICS, MaintenanceKind.HOUSEKEEPING),
				java.util.List.of(MaintenanceKind.values()));
	}
}
