/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-command.
 */
package dev.sqlapp.data.db.command.migration.verification;

import dev.sqlapp.data.db.command.migration.schema.Status;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

/** Machine-readable migration cutover decision. */
public record MigrationCutoverReport(int formatVersion, Instant assessedAt, Status status, Duration verificationAge,
		List<Freshness> freshness) {
	public static final int FORMAT_VERSION = 1;

	public MigrationCutoverReport {
		freshness = List.copyOf(freshness);
	}

	public MigrationCutoverReport(final Instant assessedAt, final Status status, final Duration verificationAge,
			final List<Freshness> freshness) {
		this(FORMAT_VERSION, assessedAt, status, verificationAge, freshness);
	}

	public enum Status {
		READY, NOT_READY_SOURCE_EMPTY, NOT_READY_TARGET_EMPTY, NOT_READY_LAG_EXCEEDED, NOT_READY_TARGET_AHEAD,
		NOT_READY_VERIFICATION_STALE
	}

	public record Freshness(String id, Instant sourceWatermark, Instant targetWatermark, Duration lag, Status status) {
	}
}
