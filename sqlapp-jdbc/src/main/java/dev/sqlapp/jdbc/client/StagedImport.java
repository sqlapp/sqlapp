/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.jdbc.client;

import java.util.List;

/**
 * Handle to a loaded staging table inside {@link FileImport#withStaged}.
 * <p>
 * The caller can inspect or transform the staged rows with {@link #client()},
 * preview the SQL differences against the target with {@link #previewDiff()},
 * and optionally apply them to the target with {@link #apply()}. When the
 * callback returns without calling {@link #apply()}, the target is untouched
 * and the staging table is cleaned up automatically.
 * </p>
 */
public interface StagedImport {

	/** The staging table as written in SQL (quoted as required by the dialect). */
	String stagingTable();

	/** The target table as written in SQL (quoted as required by the dialect). */
	String targetTable();

	/** The import operation ({@link ImportOperation#MERGE} or {@link ImportOperation#UPDATE}). */
	ImportOperation operation();

	/** Match key column names. */
	List<String> matchKey();

	/** Column names loaded into the staging table. */
	List<String> writtenColumns();

	/** Column names updated on matched target rows. */
	List<String> updateColumns();

	/** Current number of rows in the staging table. */
	long stagedRowCount();

	/**
	 * A {@link SqlappJdbcClient} bound to the staging session so SQL queries and
	 * updates run on the same connection and see the staging table. Valid only
	 * until {@link #apply()} is called or the callback returns.
	 */
	SqlappJdbcClient client();

	/**
	 * Computes a SQL difference preview between the current staged rows and the
	 * target table without modifying the target.
	 */
	StagedImportDiff previewDiff();

	/**
	 * Re-checks duplicate match keys in the staging table and applies the staged
	 * rows to the target table in one transaction. May be called at most once.
	 */
	ImportResult apply();
}
