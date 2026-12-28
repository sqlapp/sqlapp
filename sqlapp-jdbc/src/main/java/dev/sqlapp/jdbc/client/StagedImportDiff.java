/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.jdbc.client;

/**
 * Difference preview between the rows currently in a staging table and the
 * target table, computed in SQL before changing the target.
 *
 * @param operation     the import operation ({@link ImportOperation#MERGE} or
 *                      {@link ImportOperation#UPDATE})
 * @param targetTable   target table identity
 * @param stagingTable  staging table SQL name
 * @param stagedRows    total rows currently in the staging table
 * @param matchedRows   staged rows whose match key exists in the target table
 * @param insertedRows  staged rows that would be inserted (0 for
 *                      {@link ImportOperation#UPDATE})
 * @param updatedRows   matched rows where at least one update column differs
 *                      from the target (NULL-safe)
 * @param unchangedRows matched rows where every update column equals the target
 * @param unmatchedRows staged rows with no matching key in the target table
 */
public record StagedImportDiff(ImportOperation operation, String targetTable, String stagingTable, long stagedRows,
		long matchedRows, long insertedRows, long updatedRows, long unchangedRows, long unmatchedRows) {
}
