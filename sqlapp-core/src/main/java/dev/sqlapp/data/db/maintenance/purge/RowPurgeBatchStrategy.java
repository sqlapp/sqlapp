package dev.sqlapp.data.db.maintenance.purge;

import java.util.Objects;

/**
 * Explicit dialect capabilities, not inferred from a database product name. An
 * implementation advertising these capabilities must also enforce predicate
 * protection, row limits and connection-specific prerequisites during
 * execution.
 */
public record RowPurgeBatchStrategy(String id, Identity identity, boolean supportsSkipLocked,
		boolean supportsPartitionedTables) {

	public enum Identity {
		NATIVE_LIMIT, UNIQUE_KEY, STATEMENT_ROW_LOCATOR
	}

	public RowPurgeBatchStrategy {
		if (id == null || id.isBlank()) {
			throw new IllegalArgumentException("batch strategy id is required");
		}
		Objects.requireNonNull(identity, "batch identity");
	}
}
