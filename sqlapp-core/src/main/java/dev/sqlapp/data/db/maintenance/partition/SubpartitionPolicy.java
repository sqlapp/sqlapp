package dev.sqlapp.data.db.maintenance.partition;

import java.util.Objects;

/**
 * Second-level subpartitioning configuration for a {@link PartitionPolicy}.
 *
 * @param type   subpartitioning strategy ({@link Type#HASH})
 * @param column subpartition key column on the table; must differ from
 *               {@link PartitionPolicy#partitionBy()}
 * @param count  number of hash buckets per period (2 or more)
 */
public record SubpartitionPolicy(Type type, String column, int count) {

	/** Subpartitioning strategy. */
	public enum Type {
		/** Hash subpartitioning ({@code SUBPARTITION BY HASH}). */
		HASH
	}

	public SubpartitionPolicy {
		Objects.requireNonNull(type, "type");
		if (column == null || column.isBlank()) {
			throw new IllegalArgumentException("subpartitionBy.column is required");
		}
		column = column.trim();
		if (count < 2) {
			throw new IllegalArgumentException("subpartitionBy.count must be 2 or more: " + count);
		}
	}

	/**
	 * @return stable text representation included in policy and state fingerprints
	 */
	public String fingerprintText() {
		return type.name() + ":" + column + ":" + count;
	}
}
