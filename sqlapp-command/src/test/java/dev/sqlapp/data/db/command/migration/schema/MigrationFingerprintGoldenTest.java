/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.command.migration.schema;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.schemas.migration.SchemaCompatibility;
import dev.sqlapp.data.schemas.migration.SchemaCompatibilityChange;
import dev.sqlapp.data.schemas.migration.SchemaCompatibilityReport;

/**
 * Golden values of the stored migration fingerprints. They pin the typed
 * FingerprintBuilder encoding of the current format versions; they must never
 * change without a new format version, or stored plans and reports stop
 * verifying.
 */
class MigrationFingerprintGoldenTest {

	static MigrationPlan plan() {
		return new MigrationPlan(true, 1L, 3L, 1, 2,
				List.of(new MigrationPlan.Entry(2, "add ü column", "V2__a.sql", 3, true, true, false, "sha256:aa"),
						new MigrationPlan.Entry(3, null, "V3__b.sql", 1, false, true, true, null)),
				List.of(new MigrationPlan.HistoryIssue(7, Status.values()[1])), null,
				new SchemaCompatibilityReport(SchemaCompatibility.CONDITIONAL,
						List.of(new SchemaCompatibilityChange(SchemaCompatibility.CONDITIONAL, "t", "type", "int",
								null, "changed"))),
				List.of(5L), true, false, true, new MigrationPlan.DatabaseIdentity("PostgreSQL", "16.2", "sha256:bb"),
				List.of(new MigrationPlan.RepeatableEntry("R__view.sql", "src", 1, true, "c1", null)));
	}

	static MigrationExecutionFailure failure() {
		return new MigrationExecutionFailure(MigrationExecutionFailure.Phase.values()[0], 3L, "V3__b.sql", 2, 1, true,
				List.of(2L), "42000", 1064, MigrationExecutionFailure.RecoveryOutcome.values()[0],
				MigrationExecutionFailure.RecoveryOutcome.values()[0]);
	}

	@Test
	void planFingerprintIsUnchanged() {
		assertEquals(PLAN_CURRENT, MigrationPlanArtifact.fingerprint(1_700_000_000_000L, plan()));
	}

	@Test
	void executionReportFingerprintIsUnchanged() {
		final MigrationPlan.DatabaseIdentity identity = plan().databaseIdentity();
		assertEquals(REPORT_CURRENT, MigrationExecutionReport.fingerprint(MigrationExecutionReport.CURRENT_FORMAT_VERSION,
				10L, 20L, false, true, identity, "sha256:cc", List.of(2L, 3L), List.of(2L), List.of("R__view.sql"),
				List.of(), failure()));
	}

	@Test
	void nullDiffersFromTheTextNull() {
		final MigrationPlan withNull = new MigrationPlan(false, null, null, 0, 0,
				List.of(new MigrationPlan.Entry(1, null, "V1.sql", 1, true, true)), List.of(), null);
		final MigrationPlan withText = new MigrationPlan(false, null, null, 0, 0,
				List.of(new MigrationPlan.Entry(1, "null", "V1.sql", 1, true, true)), List.of(), null);
		assertNotEquals(MigrationPlanArtifact.fingerprint(1L, withNull), MigrationPlanArtifact.fingerprint(1L, withText));
		assertNotEquals(
				MigrationExecutionReport.fingerprint(MigrationExecutionReport.CURRENT_FORMAT_VERSION, 1L, 1L, true,
						true, null, null, List.of(), List.of(), List.of(), List.of(), null),
				MigrationExecutionReport.fingerprint(MigrationExecutionReport.CURRENT_FORMAT_VERSION, 1L, 1L, true,
						true, null, "null", List.of(), List.of(), List.of(), List.of(), null));
	}

	@Test
	void rejectsEarlierPlanFormatVersions() {
		final MigrationPlan plan = plan();
		final String fingerprint = MigrationPlanArtifact.fingerprint(1L, plan);
		assertThrows(IllegalArgumentException.class, () -> new MigrationPlanArtifact(9, 1L, fingerprint, plan));
	}

	private static final String PLAN_CURRENT = "sha256:d36a639f9053d2dea1fd010582739d09e42d7223b4fe5bd6731b891899cf431b";
	private static final String REPORT_CURRENT = "sha256:8de07891719133ac121b9e9faead16d5c3cf0bcd7457fb586bd3070da2163efe";
}
