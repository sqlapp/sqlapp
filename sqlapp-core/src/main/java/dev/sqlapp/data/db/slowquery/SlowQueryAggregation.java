/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.slowquery;

/**
 * How statement statistics are aggregated by a source.
 */
public enum SlowQueryAggregation {
	/** Counters grow since the last reset. */
	CUMULATIVE,
	/** Counters are grouped into time intervals. */
	INTERVAL
}
