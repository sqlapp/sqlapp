package dev.sqlapp.data.db.maintenance.purge;

import java.time.Duration;
import java.time.ZoneId;
import java.util.List;
import java.util.Objects;

/**
 * Format-independent row retention policy. The five-argument constructor gives
 * a report-only policy with safe defaults. Advanced execution settings are
 * optional and grouped in {@link Execution}; they do not allow deletion by
 * themselves. Apply must independently allow {@link RowPurgeAction#DELETE}.
 * Schema and catalog names are resolved against the Schema model by planning.
 */
public record RowPurgePolicy(String id, String catalogName, String schemaName, String tableName, String column,
		ZoneId timeZone, RowPurgeRetention retention, BoundaryAlignment boundaryAlignment, List<RowPurgeFilter> filters,
		RowPurgeAction action, Execution execution) {

	public RowPurgePolicy {
		required(id, "id");
		required(tableName, "table");
		required(column, "column");
		if (catalogName != null) {
			required(catalogName, "catalogName");
		}
		if (schemaName != null) {
			required(schemaName, "schemaName");
		}
		Objects.requireNonNull(timeZone, "timeZone");
		Objects.requireNonNull(retention, "retention");
		boundaryAlignment = boundaryAlignment == null ? BoundaryAlignment.defaultFor(retention) : boundaryAlignment;
		boundaryAlignment.validate(retention);
		filters = filters == null ? List.of() : List.copyOf(filters);
		execution = execution == null ? Execution.DEFAULT : execution;
	}

	/**
	 * A report-only policy for an unqualified table, with default execution
	 * settings.
	 */
	public RowPurgePolicy(String id, String tableName, String column, ZoneId timeZone, RowPurgeRetention retention) {
		this(id, null, null, tableName, column, timeZone, retention, null, List.of(), null, null);
	}

	/** Returns a copy with an explicit action (or null for report-only). */
	public RowPurgePolicy withAction(RowPurgeAction action) {
		return new RowPurgePolicy(id, catalogName, schemaName, tableName, column, timeZone, retention,
				boundaryAlignment, filters, action, execution);
	}

	private static void required(String value, String field) {
		if (value == null || value.isBlank()) {
			throw new IllegalArgumentException(field + ": a non-blank value is required");
		}
	}

	/**
	 * Optional advanced settings. Row caps count direct target deletions only;
	 * cascade and trigger effects remain outside them. The time budget is soft.
	 * A {@code null} {@code batchSize} enables automatic batch sizing from the
	 * dialect's table and index metadata.
	 */
	public record Execution(Integer batchSize, long maxRowsPerRun, Duration maxDurationPerTable,
			Duration pauseBetweenBatches, boolean requireIndex, ForeignKeyPolicy foreignKeyPolicy, boolean skipLocked,
			int maxRetriesPerBatch) {

		/** Default batch size when automatic sizing does not select another value. */
		public static final int DEFAULT_BATCH_SIZE = 1000;

		/** Maximum allowed batch size. */
		public static final int MAX_BATCH_SIZE = 1_000_000;

		public static final Execution DEFAULT = new Execution(null, 100000, Duration.ofMinutes(10), Duration.ZERO, true,
				ForeignKeyPolicy.DENY, false, 0);

		public Execution {
			if (batchSize != null && (batchSize < 1 || batchSize > MAX_BATCH_SIZE)) {
				throw new IllegalArgumentException("batchSize: must be 1 to " + MAX_BATCH_SIZE);
			}
			if (maxRowsPerRun < 1) {
				throw new IllegalArgumentException("maxRowsPerRun: must be at least 1");
			}
			validateDuration(maxDurationPerTable, Duration.ofSeconds(1), Duration.ofHours(24), "maxDurationPerTable");
			validateDuration(pauseBetweenBatches, Duration.ZERO, Duration.ofMinutes(1), "pauseBetweenBatches");
			Objects.requireNonNull(foreignKeyPolicy, "foreignKeyPolicy");
			if (maxRetriesPerBatch < 0 || maxRetriesPerBatch > 5) {
				throw new IllegalArgumentException("maxRetriesPerBatch: must be 0 to 5");
			}
		}

		/** @return {@code true} when {@code batchSize} is selected automatically */
		public boolean isAutoBatchSize() {
			return batchSize == null;
		}

		private static void validateDuration(Duration value, Duration min, Duration max, String field) {
			Objects.requireNonNull(value, field);
			if (value.compareTo(min) < 0 || value.compareTo(max) > 0) {
				throw new IllegalArgumentException(field + ": must be between " + min + " and " + max);
			}
		}
	}
}
