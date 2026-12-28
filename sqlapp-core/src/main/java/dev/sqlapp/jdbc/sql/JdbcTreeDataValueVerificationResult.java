/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.jdbc.sql;

import java.util.List;
import java.util.Objects;

import dev.sqlapp.jdbc.sql.JdbcTreeDataExecutionResult.TableIdentity;

/**
 * Result of {@link JdbcTreeDataValueVerifier#verify()}.
 *
 * @param tableResults      per-table verification summary
 * @param mismatches        recorded mismatches up to the configured limit
 * @param totalMismatches   total number of mismatches detected (may exceed
 *                          {@code mismatches.size()} when capped)
 */
public record JdbcTreeDataValueVerificationResult(List<TableResult> tableResults, List<Mismatch> mismatches,
		long totalMismatches) {

	public JdbcTreeDataValueVerificationResult {
		tableResults = List.copyOf(Objects.requireNonNull(tableResults, "tableResults"));
		mismatches = List.copyOf(Objects.requireNonNull(mismatches, "mismatches"));
	}

	public boolean isMatched() {
		return totalMismatches == 0;
	}

	/**
	 * Throws {@link IllegalStateException} with a concise summary when any mismatch
	 * was detected.
	 */
	public void assertMatched() {
		if (isMatched()) {
			return;
		}
		final var message = new StringBuilder("Tree value verification failed with ").append(totalMismatches)
				.append(" mismatch(es):");
		final int preview = Math.min(mismatches.size(), 10);
		for (int i = 0; i < preview; i++) {
			final Mismatch m = mismatches.get(i);
			message.append("\n  - [").append(m.kind()).append("] table=").append(m.tableName());
			if (m.rootKey() != null) {
				message.append(" rootKey=").append(m.rootKey());
			}
			if (m.columnName() != null) {
				message.append(" column=").append(m.columnName());
			}
			if (m.detail() != null && !m.detail().isBlank()) {
				message.append(" (").append(m.detail()).append(")");
			}
		}
		if (totalMismatches > preview) {
			message.append("\n  ... and ").append(totalMismatches - preview).append(" more");
		}
		throw new IllegalStateException(message.toString());
	}

	public record TableResult(TableIdentity source, TableIdentity target, long sourceRows, long targetRows,
			long mismatches) {
		public TableResult {
			Objects.requireNonNull(source, "source");
			Objects.requireNonNull(target, "target");
		}
	}

	public enum MismatchKind {
		MISSING_IN_TARGET, EXTRA_IN_TARGET, DUPLICATE_SOURCE_ROOT_KEY, DUPLICATE_TARGET_ROOT_KEY, VALUE_MISMATCH,
		CHILD_ROW_MISSING_IN_TARGET, CHILD_ROW_EXTRA_IN_TARGET
	}

	public record Mismatch(MismatchKind kind, String rootKey, String tableName, String columnName, Object expected,
			Object actual, String detail) {
		public Mismatch {
			Objects.requireNonNull(kind, "kind");
			Objects.requireNonNull(tableName, "tableName");
		}
	}
}
