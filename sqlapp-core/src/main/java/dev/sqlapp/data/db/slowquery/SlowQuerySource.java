/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.slowquery;

/**
 * Statement statistics source read by slow query reporting.
 */
public enum SlowQuerySource {
	PG_STAT_STATEMENTS,
	EVENTS_STATEMENTS_SUMMARY_BY_DIGEST,
	QUERY_STORE,
	V_SQL,
	TIDB_STATEMENTS_SUMMARY,
	OB_SQL_AUDIT,
	CRDB_STATEMENT_STATISTICS,
	DB2_PACKAGE_CACHE,
	M_SQL_PLAN_CACHE,
	OPENGAUSS_UNIQUE_SQL,
	H2_QUERY_STATISTICS,
	CLICKHOUSE_QUERY_LOG,
	BIGQUERY_JOBS,
	INFORMIX_SQL_TRACE,
	VERTICA_REQUESTS
}
