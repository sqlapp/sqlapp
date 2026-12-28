/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.slowquery;

import java.time.Instant;
import java.util.Objects;

/**
 * Comparison result for one statement between baseline and current reports.
 */
public record SlowQueryStatementComparison(String identifier, SlowQueryModule module, Boolean topLevel,
		StatementMatchKind matchKind, StatementComparisonStatus status, boolean estimate, boolean resetOccurred,
		Instant currentPeriodStart, Long baselineExecutions, Double baselineTotalTimeMs, Double baselineMeanTimeMs,
		Long currentExecutions, Double currentTotalTimeMs, Double currentMeanTimeMs, Double meanTimeRatio,
		Double meanTimeDeltaMs, Double totalTimeDeltaMs, Long baselineLogicalReads, Long currentLogicalReads,
		StatementTextStatus textStatus, String maskedText, String textFingerprint, String note) {

	public SlowQueryStatementComparison {
		Objects.requireNonNull(identifier, "identifier");
		Objects.requireNonNull(matchKind, "matchKind");
		Objects.requireNonNull(status, "status");
		Objects.requireNonNull(textStatus, "textStatus");
	}
}
