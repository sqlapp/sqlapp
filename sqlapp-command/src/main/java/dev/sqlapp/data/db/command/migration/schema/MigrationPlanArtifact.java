/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.command.migration.schema;

import java.util.List;
import java.util.Objects;

import dev.sqlapp.data.diagnostics.FingerprintBuilder;
import dev.sqlapp.data.schemas.migration.SchemaCompatibilityChange;
import dev.sqlapp.data.schemas.migration.SchemaCompatibilityReport;

/**
 * Versioned machine-readable wrapper for a migration plan.
 * <p>
 * {@code planFingerprint} covers {@code createdAtEpochMillis} and every plan
 * field that affects execution, written with the typed
 * {@link FingerprintBuilder} encoding in a fixed order. Only the current format
 * version is accepted.
 * </p>
 */
public record MigrationPlanArtifact(int formatVersion, long createdAtEpochMillis, String planFingerprint,
		MigrationPlan plan) {
	public static final int CURRENT_FORMAT_VERSION = 10;

	public MigrationPlanArtifact {
		if (formatVersion != CURRENT_FORMAT_VERSION) {
			throw new IllegalArgumentException("Unsupported migration plan formatVersion: " + formatVersion
					+ "; supported: " + CURRENT_FORMAT_VERSION + ". Create the plan again.");
		}
		Objects.requireNonNull(plan, "plan");
		if (createdAtEpochMillis <= 0) {
			throw new IllegalArgumentException("Migration plan createdAtEpochMillis must be positive");
		}
		if (!fingerprint(createdAtEpochMillis, plan).equals(planFingerprint)) {
			throw new IllegalArgumentException("Migration plan fingerprint mismatch");
		}
	}

	public MigrationPlanArtifact(final int formatVersion, final long createdAtEpochMillis, final MigrationPlan plan) {
		this(formatVersion, createdAtEpochMillis, fingerprint(createdAtEpochMillis, plan), plan);
	}

	public static MigrationPlanArtifact of(final MigrationPlan plan) {
		return new MigrationPlanArtifact(CURRENT_FORMAT_VERSION, System.currentTimeMillis(), plan);
	}

	public static String fingerprint(final long createdAtEpochMillis, final MigrationPlan plan) {
		Objects.requireNonNull(plan, "plan");
		final FingerprintBuilder value = new FingerprintBuilder();
		value.add(createdAtEpochMillis);
		value.add(plan.historyExists());
		value.add(plan.currentVersion());
		value.add(plan.targetVersion());
		value.add((long) plan.setupStatements());
		value.add((long) plan.finalizeStatements());
		value.startList(plan.pending().size());
		for (final var entry : plan.pending()) {
			value.add(entry.version());
			value.add(entry.description());
			value.add((long) entry.statements());
			value.add(entry.transactional());
			value.add(entry.checksumWillBeRecorded());
			value.add(entry.rollbackAvailable());
			value.add(entry.sourceChecksum());
		}
		value.startList(plan.historyIssues().size());
		for (final var issue : plan.historyIssues()) {
			value.add(issue.version());
			addName(value, issue.status());
		}
		if (plan.checksumValidation() == null) {
			value.addNull();
		} else {
			value.startList(plan.checksumValidation().entries().size());
			for (final var entry : plan.checksumValidation().entries()) {
				value.add(entry.version());
				addName(value, entry.state());
				value.add(entry.expectedChecksum());
				value.add(entry.actualChecksum());
			}
		}
		addSchemaDrift(value, plan.schemaDrift());
		addLongs(value, plan.outOfOrderVersions());
		value.add(plan.outOfOrderRejected());
		value.add(plan.nonTransactionalRejected());
		value.add(plan.downMigrationRequired());
		addDatabaseIdentity(value, plan.databaseIdentity());
		value.startList(plan.pendingRepeatables().size());
		for (final var entry : plan.pendingRepeatables()) {
			value.add(entry.name());
			value.add((long) entry.statements());
			value.add(entry.transactional());
			value.add(entry.sourceChecksum());
			value.add(entry.previousChecksum());
		}
		return value.sha256();
	}

	private static void addSchemaDrift(final FingerprintBuilder value, final SchemaCompatibilityReport drift) {
		if (drift == null) {
			value.addNull();
			return;
		}
		value.startList(2);
		addName(value, drift.compatibility());
		value.startList(drift.changes().size());
		for (final SchemaCompatibilityChange change : drift.changes()) {
			addName(value, change.compatibility());
			value.add(change.objectId());
			value.add(change.property());
			value.add(change.expected());
			value.add(change.actual());
			value.add(change.message());
		}
	}

	/** Typed encoding of a database identity, shared with execution reports. */
	static void addDatabaseIdentity(final FingerprintBuilder value, final MigrationPlan.DatabaseIdentity identity) {
		if (identity == null) {
			value.addNull();
			return;
		}
		value.startList(3);
		value.add(identity.productName());
		value.add(identity.productVersion());
		value.add(identity.connectionFingerprint());
	}

	/** Typed encoding of a list of numbers, shared with execution reports. */
	static void addLongs(final FingerprintBuilder value, final List<Long> numbers) {
		value.startList(numbers.size());
		numbers.forEach(value::add);
	}

	/** Typed encoding of an enum constant by name, or {@code null}. */
	static void addName(final FingerprintBuilder value, final Enum<?> constant) {
		value.add(constant == null ? null : constant.name());
	}
}
