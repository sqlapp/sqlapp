/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.slowquery;

/**
 * Summary of statements whose identity and text could not be viewed because the
 * login lacked privilege (for example PostgreSQL rows without
 * {@code pg_read_all_stats}).
 *
 * @param count            number of hidden rows
 * @param totalTimeMs      total time of hidden rows in milliseconds
 * @param shareOfTotalTime fraction (0.0 to 1.0) of total measured time, or
 *                         {@code null} when total share cannot be calculated
 */
public record HiddenStatementsSummary(long count, double totalTimeMs, Double shareOfTotalTime) {
}
