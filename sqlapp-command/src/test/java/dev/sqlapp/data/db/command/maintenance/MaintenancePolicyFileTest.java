package dev.sqlapp.data.db.command.maintenance;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.command.exceptions.CommandException;
import dev.sqlapp.data.db.maintenance.MaintenanceKind;

class MaintenancePolicyFileTest {

	@Test
	void readsThePartitionsSection() {
		MaintenancePolicyFile.Policies policies = MaintenancePolicyFile.read("""
				partitions:
				  - id: events-monthly
				    table: public.events
				    interval: MONTH
				    timeZone: Asia/Tokyo
				  - id: logs-daily
				    table: logs
				    interval: DAY
				    timeZone: UTC
				""");
		assertEquals(Set.of(MaintenanceKind.PARTITIONS), policies.kinds());
		assertEquals(2, policies.partitions().size());
		assertEquals("events-monthly", policies.partitions().get(0).id());
		assertEquals("logs-daily", policies.partitions().get(1).id());
	}

	@Test
	void readsTheRowPurgeSectionBesideThePartitions() {
		MaintenancePolicyFile.Policies policies = MaintenancePolicyFile.read("""
				partitions:
				  - id: events-monthly
				    table: public.events
				    interval: MONTH
				    timeZone: Asia/Tokyo
				rowPurge:
				  - id: jobs-90d
				    table: public.job_history
				    column: created_at
				    timeZone: Asia/Tokyo
				    retention: { days: 90 }
				    action: DELETE
				""");
		assertEquals(Set.of(MaintenanceKind.PARTITIONS, MaintenanceKind.ROW_PURGE), policies.kinds());
		assertEquals(1, policies.partitions().size());
		assertEquals("jobs-90d", policies.rowPurge().getFirst().id());
	}

	@Test
	void reportsErrorsWithTheirPlaceInTheSection() {
		CommandException e = assertThrows(CommandException.class, () -> MaintenancePolicyFile.read("""
				partitions:
				  - id: bad
				    table: events
				    interval: WEEK
				    timeZone: UTC
				"""));
		assertTrue(e.getMessage().contains("partitions[0].interval"), e.getMessage());
	}

	@Test
	void requiresASection() {
		for (String yaml : new String[] { "", "{}", "partitions: []", "partitions: [ {" }) {
			assertThrows(CommandException.class, () -> MaintenancePolicyFile.read(yaml), yaml);
		}
	}

	/** The root of the file of the separate partition tasks is no longer read. */
	@Test
	void rejectsAnUnknownSection() {
		CommandException e = assertThrows(CommandException.class, () -> MaintenancePolicyFile.read("""
				policies:
				  - id: events
				    table: events
				    interval: MONTH
				    timeZone: UTC
				"""));
		assertTrue(e.getMessage().contains("policies: unknown section"), e.getMessage());
		assertTrue(e.getMessage().contains("partitions, rowPurge, indexes, statistics, housekeeping"),
				e.getMessage());
	}

	/** A section of a kind that cannot run yet is never ignored. */
	@Test
	void rejectsTheSectionsOfKindsNotSupportedYet() {
		for (String section : new String[] { "indexes", "statistics", "housekeeping" }) {
			CommandException e = assertThrows(CommandException.class,
					() -> MaintenancePolicyFile.read(section + ":\n  - id: x\n"));
			assertTrue(e.getMessage().contains(section + ": this kind of maintenance is not supported"),
					e.getMessage());
		}
	}
}
