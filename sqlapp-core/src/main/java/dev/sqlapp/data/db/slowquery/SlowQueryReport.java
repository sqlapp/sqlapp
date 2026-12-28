/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.slowquery;

import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import dev.sqlapp.data.db.maintenance.DatabaseIdentity;

/**
 * Result of reading slow query statistics from a database.
 */
public record SlowQueryReport(int formatVersion, String databaseProduct, String databaseVersion,
		DatabaseIdentity databaseIdentity, Instant reportedAt, SlowQuerySource source,
		Map<String, Object> sourceDetails, SlowQueryAggregation aggregation, Instant periodStart, Instant periodEnd,
		Integer pageSizeBytes, boolean complete, List<String> incompleteReasons, boolean truncated,
		int totalStatementCount, Double totalMeasuredTimeMs, HiddenStatementsSummary hiddenStatements,
		List<SlowQueryStatement> statements) {

	/** Current JSON report format version. */
	public static final int FORMAT_VERSION = 1;

	public SlowQueryReport {
		Objects.requireNonNull(databaseProduct, "databaseProduct");
		Objects.requireNonNull(databaseIdentity, "databaseIdentity");
		Objects.requireNonNull(reportedAt, "reportedAt");
		Objects.requireNonNull(source, "source");
		sourceDetails = sourceDetails == null ? Map.of()
				: Collections.unmodifiableMap(new LinkedHashMap<>(sourceDetails));
		Objects.requireNonNull(aggregation, "aggregation");
		Objects.requireNonNull(periodEnd, "periodEnd");
		incompleteReasons = incompleteReasons == null ? List.of() : List.copyOf(incompleteReasons);
		statements = statements == null ? List.of() : List.copyOf(statements);
	}
}
