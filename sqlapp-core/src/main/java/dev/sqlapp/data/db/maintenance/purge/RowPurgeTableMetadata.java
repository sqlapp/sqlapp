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
		List<RowPurgePlanIssue> issues) {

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
	}
}
