/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.diagnostics;

/** How a diagnostic was reached. */
public enum EvidenceMethod {
	/** Comparison of Schema models only; no database was read. */
	STATIC_SCHEMA,
	/** State read from the catalog of a live database; no table data was read. */
	DATABASE_CATALOG,
	/** Measurements taken from live data. Reserved for later releases. */
	LIVE_DATA,
	/**
	 * Execution against an isolated rehearsal database. Reserved for later
	 * releases.
	 */
	REHEARSAL
}
