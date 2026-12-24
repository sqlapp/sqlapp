/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.command.migration.schema;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;

import dev.sqlapp.data.diagnostics.FingerprintBuilder;

/** Machine-readable audit result for one migration command invocation. */
public record MigrationExecutionReport(int formatVersion, String reportFingerprint, long startedAtEpochMillis,
		long finishedAtEpochMillis, boolean successful, boolean executionRequested,
		MigrationPlan.DatabaseIdentity databaseIdentity, String planFingerprint, List<Long> selectedVersions,
		List<Long> committedVersions, List<String> selectedRepeatables, List<String> committedRepeatables,
		MigrationExecutionFailure failure) {
	public static final int CURRENT_FORMAT_VERSION = 4;

	public MigrationExecutionReport {
		if (formatVersion != CURRENT_FORMAT_VERSION) {
			throw new IllegalArgumentException("Unsupported migration execution report formatVersion: "
					+ formatVersion + "; supported: " + CURRENT_FORMAT_VERSION);
		}
		selectedVersions = List.copyOf(selectedVersions);
		committedVersions = List.copyOf(committedVersions);
		selectedRepeatables = selectedRepeatables == null ? List.of() : List.copyOf(selectedRepeatables);
		committedRepeatables = committedRepeatables == null ? List.of() : List.copyOf(committedRepeatables);
		if (startedAtEpochMillis <= 0 || finishedAtEpochMillis < startedAtEpochMillis) {
			throw new IllegalArgumentException("Invalid migration execution report timestamps");
		}
		if (new HashSet<>(selectedVersions).size() != selectedVersions.size()
				|| new HashSet<>(committedVersions).size() != committedVersions.size()
				|| !selectedVersions.containsAll(committedVersions)) {
			throw new IllegalArgumentException("Invalid selected or committed migration versions");
		}
		if (!executionRequested && !committedVersions.isEmpty()) {
			throw new IllegalArgumentException("A non-executing report cannot contain committed versions");
		}
		if (new HashSet<>(selectedRepeatables).size() != selectedRepeatables.size()
				|| new HashSet<>(committedRepeatables).size() != committedRepeatables.size()
				|| !selectedRepeatables.containsAll(committedRepeatables)) {
			throw new IllegalArgumentException("Invalid selected or committed repeatable migrations");
		}
		if (!executionRequested && !committedRepeatables.isEmpty()) {
			throw new IllegalArgumentException("A non-executing report cannot contain committed repeatable migrations");
		}
		if (successful && executionRequested && !selectedVersions.equals(committedVersions)) {
			throw new IllegalArgumentException("A successful execution must commit every selected version in order");
		}
		if (successful && executionRequested && !selectedRepeatables.equals(committedRepeatables)) {
			throw new IllegalArgumentException(
					"A successful execution must commit every selected repeatable migration in order");
		}
		if (successful && failure != null) {
			throw new IllegalArgumentException("A successful migration report cannot contain failure details");
		}
		final String expected = fingerprint(formatVersion, startedAtEpochMillis, finishedAtEpochMillis, successful,
				executionRequested, databaseIdentity, planFingerprint, selectedVersions, committedVersions,
				selectedRepeatables, committedRepeatables, failure);
		if (!expected.equals(reportFingerprint)) {
			throw new IllegalArgumentException("Migration execution report fingerprint mismatch");
		}
	}

	public MigrationExecutionReport(final int formatVersion, final long startedAtEpochMillis,
			final long finishedAtEpochMillis, final boolean successful, final boolean executionRequested,
			final MigrationPlan.DatabaseIdentity databaseIdentity, final String planFingerprint,
			final List<Long> selectedVersions, final List<Long> committedVersions,
			final MigrationExecutionFailure failure) {
		this(formatVersion, startedAtEpochMillis, finishedAtEpochMillis, successful, executionRequested,
				databaseIdentity, planFingerprint, selectedVersions, committedVersions, List.of(), List.of(), failure);
	}

	public MigrationExecutionReport(final int formatVersion, final long startedAtEpochMillis,
			final long finishedAtEpochMillis, final boolean successful, final boolean executionRequested,
			final MigrationPlan.DatabaseIdentity databaseIdentity, final String planFingerprint,
			final List<Long> selectedVersions, final List<Long> committedVersions,
			final List<String> selectedRepeatables, final List<String> committedRepeatables,
			final MigrationExecutionFailure failure) {
		this(formatVersion,
				fingerprint(formatVersion, startedAtEpochMillis, finishedAtEpochMillis, successful, executionRequested,
						databaseIdentity, planFingerprint, selectedVersions, committedVersions, selectedRepeatables,
						committedRepeatables, failure),
				startedAtEpochMillis, finishedAtEpochMillis, successful, executionRequested, databaseIdentity,
				planFingerprint, selectedVersions, committedVersions, selectedRepeatables, committedRepeatables,
				failure);
	}

	/**
	 * Fingerprint of a report, written with the typed {@link FingerprintBuilder}
	 * encoding in record-component order.
	 */
	public static String fingerprint(final int formatVersion, final long startedAtEpochMillis,
			final long finishedAtEpochMillis, final boolean successful, final boolean executionRequested,
			final MigrationPlan.DatabaseIdentity databaseIdentity, final String planFingerprint,
			final List<Long> selectedVersions, final List<Long> committedVersions,
			final List<String> selectedRepeatables, final List<String> committedRepeatables,
			final MigrationExecutionFailure failure) {
		Objects.requireNonNull(selectedVersions, "selectedVersions");
		Objects.requireNonNull(committedVersions, "committedVersions");
		Objects.requireNonNull(selectedRepeatables, "selectedRepeatables");
		Objects.requireNonNull(committedRepeatables, "committedRepeatables");
		final FingerprintBuilder value = new FingerprintBuilder();
		value.add((long) formatVersion);
		value.add(startedAtEpochMillis);
		value.add(finishedAtEpochMillis);
		value.add(successful);
		value.add(executionRequested);
		MigrationPlanArtifact.addDatabaseIdentity(value, databaseIdentity);
		value.add(planFingerprint);
		MigrationPlanArtifact.addLongs(value, selectedVersions);
		MigrationPlanArtifact.addLongs(value, committedVersions);
		addStrings(value, selectedRepeatables);
		addStrings(value, committedRepeatables);
		addFailure(value, failure);
		return value.sha256();
	}

	private static void addStrings(final FingerprintBuilder value, final List<String> texts) {
		value.startList(texts.size());
		texts.forEach(value::add);
	}

	private static void addFailure(final FingerprintBuilder value, final MigrationExecutionFailure failure) {
		if (failure == null) {
			value.addNull();
			return;
		}
		value.startList(11);
		MigrationPlanArtifact.addName(value, failure.phase());
		value.add(failure.version());
		value.add(failure.source());
		value.add((long) failure.attemptedStatement());
		value.add((long) failure.completedStatements());
		value.add(failure.nonTransactional());
		MigrationPlanArtifact.addLongs(value, failure.committedVersions());
		value.add(failure.sqlState());
		value.add(failure.vendorErrorCode() == null ? null : Long.valueOf(failure.vendorErrorCode()));
		MigrationPlanArtifact.addName(value, failure.rollback());
		MigrationPlanArtifact.addName(value, failure.historyRecovery());
	}
}
