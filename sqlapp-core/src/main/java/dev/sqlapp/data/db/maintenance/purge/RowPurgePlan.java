package dev.sqlapp.data.db.maintenance.purge;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

import dev.sqlapp.data.db.datatype.DataType;

/**
 * Read-only schema planning result for one policy, using count mode NONE. This
 * initial planning stage does not generate SQL, estimate rows or issue an
 * approval artifact. Passing it is necessary, but not sufficient, for
 * execution.
 */
public record RowPurgePlan(RowPurgePolicy policy, Instant baseTime, Status status, Target target, RowPurgeCutoff cutoff,
		List<RowPurgeResolvedFilter> filters, List<RowPurgePlanIssue> issues) {

	public enum Status {
		CHANGES, REPORT_ONLY, UNSUPPORTED, VALIDATION_FAILED
	}

	public record Target(String catalogName, String schemaName, String tableName, String tableId, String expiryColumn,
			DataType expiryType, String batchStrategy, List<String> rowIdentityColumns, int batchSize) {
		public Target {
			rowIdentityColumns = List.copyOf(rowIdentityColumns);
			if (batchSize < 1 || batchSize > RowPurgePolicy.Execution.MAX_BATCH_SIZE) {
				throw new IllegalArgumentException(
						"batchSize: must be 1 to " + RowPurgePolicy.Execution.MAX_BATCH_SIZE);
			}
		}
	}

	public RowPurgePlan {
		Objects.requireNonNull(policy, "policy");
		Objects.requireNonNull(baseTime, "baseTime");
		Objects.requireNonNull(status, "status");
		filters = List.copyOf(filters);
		issues = List.copyOf(issues);
	}

	public boolean hasErrors() {
		return issues.stream().anyMatch(RowPurgePlanIssue::isError);
	}

	/** Schema validation alone never authorizes destructive execution. */
	public boolean readyForExecution() {
		return false;
	}
}
