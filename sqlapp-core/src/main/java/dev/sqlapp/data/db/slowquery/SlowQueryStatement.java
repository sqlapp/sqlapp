/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.slowquery;

import java.time.Instant;
import java.util.Objects;

/**
 * Aggregated execution statistics for one logical SQL statement.
 *
 * @param identifier        source-specific identifier ({@code queryid} on
 *                          PostgreSQL, {@code query_hash} hex on SQL Server,
 *                          {@code DIGEST} on MySQL,
 *                          {@code FORCE_MATCHING_SIGNATURE} or {@code SQL_ID} on
 *                          Oracle)
 * @param module            containing module when applicable, or {@code null}
 * @param topLevel          whether the statement ran at top level (PostgreSQL
 *                          14+), or {@code null} when not available
 * @param executions        total number of executions (includes aborted and
 *                          failed executions on SQL Server)
 * @param totalTimeMs       total elapsed time in milliseconds
 * @param meanTimeMs        mean elapsed time per execution in milliseconds
 * @param maxTimeMs         maximum elapsed time in milliseconds, or
 *                          {@code null} when not available
 * @param totalCpuTimeMs    total CPU time in milliseconds, or {@code null}
 * @param meanCpuTimeMs     mean CPU time per execution in milliseconds, or
 *                          {@code null}
 * @param totalLogicalReads total logical reads in pages, or {@code null}
 * @param meanLogicalReads  mean logical reads per execution in pages, or
 *                          {@code null}
 * @param abortedExecutions aborted execution count, or {@code null}
 * @param failedExecutions  failed execution count, or {@code null}
 * @param textCount         number of distinct SQL texts grouped into this entry
 *                          (SQL Server and Oracle), or {@code null}
 * @param planCount         number of distinct plans grouped into this entry
 *                          (SQL Server and Oracle), or {@code null}
 * @param statsSince        per-entry statistics start time (PostgreSQL 17+, MySQL
 *                          and Oracle), or {@code null}
 * @param textStatus        why SQL text is shown or withheld
 * @param maskedText        masked SQL text when {@code textStatus == SHOWN},
 *                          otherwise {@code null}
 * @param textFingerprint   SHA-256 hex fingerprint of the normalized masked
 *                          text, or {@code null} when {@code maskedText} is
 *                          {@code null}
 * @param sqlId             {@code SQL_ID} of the text shown (Oracle), to look the
 *                          statement up in the database, or {@code null}
 * @param schema            schema that parsed the statement (Oracle), or
 *                          {@code null} when it is not known
 */
public record SlowQueryStatement(String identifier, SlowQueryModule module, Boolean topLevel, long executions,
		double totalTimeMs, double meanTimeMs, Double maxTimeMs, Double totalCpuTimeMs, Double meanCpuTimeMs,
		Long totalLogicalReads, Double meanLogicalReads, Long abortedExecutions, Long failedExecutions,
		Integer textCount, Integer planCount, Instant statsSince, StatementTextStatus textStatus, String maskedText,
		String textFingerprint, String sqlId, String schema) {

	/** A statement of a source without a separate {@code SQL_ID} and schema. */
	public SlowQueryStatement(String identifier, SlowQueryModule module, Boolean topLevel, long executions,
			double totalTimeMs, double meanTimeMs, Double maxTimeMs, Double totalCpuTimeMs, Double meanCpuTimeMs,
			Long totalLogicalReads, Double meanLogicalReads, Long abortedExecutions, Long failedExecutions,
			Integer textCount, Integer planCount, Instant statsSince, StatementTextStatus textStatus,
			String maskedText, String textFingerprint) {
		this(identifier, module, topLevel, executions, totalTimeMs, meanTimeMs, maxTimeMs, totalCpuTimeMs,
				meanCpuTimeMs, totalLogicalReads, meanLogicalReads, abortedExecutions, failedExecutions, textCount,
				planCount, statsSince, textStatus, maskedText, textFingerprint, null, null);
	}

	public SlowQueryStatement {
		Objects.requireNonNull(identifier, "identifier");
		Objects.requireNonNull(textStatus, "textStatus");
		if (textStatus == StatementTextStatus.SHOWN && maskedText == null) {
			throw new IllegalArgumentException("maskedText must be present when textStatus is SHOWN");
		}
		if (textStatus != StatementTextStatus.SHOWN && (maskedText != null || textFingerprint != null)) {
			throw new IllegalArgumentException("maskedText and textFingerprint must be null unless textStatus is SHOWN");
		}
	}
}
