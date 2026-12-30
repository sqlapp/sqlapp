package dev.sqlapp.data.db.maintenance.purge;

import java.util.List;
import java.util.Objects;
import java.util.Set;

import dev.sqlapp.data.schemas.ForeignKeyConstraint;
import dev.sqlapp.data.schemas.Table;

/**
 * Input to shared schema planning, populated by a dialect from complete
 * metadata. Table kind, range-capable indexes, incoming FKs and DELETE triggers
 * cannot be inferred from an arbitrary partial Schema export. Empty lists mean
 * confirmed absence; unknown metadata must be reported as an ERROR in
 * {@code issues}. A null strategy explicitly means unsupported. Index names are
 * names of inspected {@code table.getIndexes()} entries verified usable for
 * range scans. Inputs must not be mutated while planning; the result retains no
 * Table or FK.
 */
public record RowPurgeTableMetadata(Table table, Kind kind, RowPurgeBatchStrategy strategy, Set<String> rangeIndexNames,
		List<ForeignKeyConstraint> incomingForeignKeys, List<String> deleteTriggerNames,
		List<RowPurgePlanIssue> issues, int recommendedBatchSize) {

	public enum Kind {
		REGULAR, PARTITIONED, UNSUPPORTED
	}

	public RowPurgeTableMetadata {
		Objects.requireNonNull(table, "table");
		Objects.requireNonNull(kind, "table kind");
		rangeIndexNames = Set.copyOf(Objects.requireNonNull(rangeIndexNames, "range indexes"));
		incomingForeignKeys = List.copyOf(Objects.requireNonNull(incomingForeignKeys, "incoming foreign keys"));
		deleteTriggerNames = List.copyOf(Objects.requireNonNull(deleteTriggerNames, "DELETE triggers"));
		issues = List.copyOf(Objects.requireNonNull(issues, "metadata issues"));
		if (recommendedBatchSize < 1 || recommendedBatchSize > RowPurgePolicy.Execution.MAX_BATCH_SIZE) {
			throw new IllegalArgumentException(
					"recommendedBatchSize: must be 1 to " + RowPurgePolicy.Execution.MAX_BATCH_SIZE);
		}
	}

	/** Uses {@link RowPurgePolicy.Execution#DEFAULT_BATCH_SIZE} as the recommended batch size. */
	public RowPurgeTableMetadata(Table table, Kind kind, RowPurgeBatchStrategy strategy, Set<String> rangeIndexNames,
			List<ForeignKeyConstraint> incomingForeignKeys, List<String> deleteTriggerNames,
			List<RowPurgePlanIssue> issues) {
		this(table, kind, strategy, rangeIndexNames, incomingForeignKeys, deleteTriggerNames, issues,
				RowPurgePolicy.Execution.DEFAULT_BATCH_SIZE);
	}
}
