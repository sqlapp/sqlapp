# Slow query report

`reportSlowQueries` reads the statement statistics that a database already
collects and writes a JSON and/or HTML report ranking statements by total time,
mean time and logical reads. It can also compare the result with an earlier report
and fail when statements became slower.

It is a read-only task separate from `planMaintenance` and `applyMaintenance`:
it needs no policy file, approval or lock, and it never changes server
configuration, resets statistics, enables extensions or runs `EXPLAIN`.

Supported databases:

- **PostgreSQL 10 and later** (`pg_stat_statements`). Derived dialects such as
  AlloyDB, Aurora PostgreSQL, CockroachDB, OpenGauss and YugabyteDB are not
  enabled automatically.
- **SQL Server 2016 and later, Azure SQL Database and Azure SQL Managed
  Instance** (Query Store only). `sys.dm_exec_query_stats` is not used.

The design specification is in
[slow query report](../development/slow-query-report.md).

## Minimal example

```groovy
tasks.named('reportSlowQueries') {
    dataSource {
        jdbcUrl = providers.environmentVariable('SQLAPP_JDBC_URL')
        username = providers.environmentVariable('SQLAPP_DB_USER')
        password = providers.environmentVariable('SQLAPP_DB_PASSWORD')
    }
    reportFile = layout.buildDirectory.file('reports/slow-queries.json')
    htmlReportFile = layout.buildDirectory.file('reports/slow-queries.html')
}
```

The task covers the connected database only. At least one of `reportFile` or
`htmlReportFile` is required.

## Task properties

| Property | CLI option | Default | Meaning |
|---|---|---|---|
| `reportFile` | `--report-file` | none | JSON report file to write. |
| `htmlReportFile` | `--html-report-file` | none | HTML report file to write. |
| `limit` | `--limit` | `20` | Statements shown per ranking in the HTML report and console output. |
| `window` | `--window` | `PT24H` (interval sources only) | ISO-8601 duration before now for interval sources (Query Store). Setting it for a cumulative source (PostgreSQL) fails. |
| `maxStatements` | `--max-statements` | `5000` | Maximum statements kept in the JSON report, ordered by total time. |
| `statementText` | `--statement-text` | `MASKED` | `MASKED` or `NONE`. Literals are never written. |
| `statementTimeout` | `--statement-timeout` | `PT60S` | ISO-8601 timeout for each catalog query. |
| `baselineReportFile` | `--baseline-report-file` | none | Earlier JSON report to compare against. |
| `regressionRatio` | `--regression-ratio` | `1.5` | Mean time ratio threshold (`current / baseline >= regressionRatio`). |
| `regressionMinExecutions` | `--regression-min-executions` | `10` | Minimum executions required on both baseline and current sides. |
| `regressionMinTotalTime` | `--regression-min-total-time` | `PT1S` | ISO-8601 minimum current total time for regression detection. |
| `failOnRegression` | `--fail-on-regression` | `false` | Fail the task after writing reports when any regression is detected. |

## Comparing against a baseline

Pass `baselineReportFile` to compare the current run against an earlier JSON
report of the same database product, source and aggregation:

```groovy
tasks.named('reportSlowQueries') {
    dataSource { ... }
    baselineReportFile = file('reports/before-release.json')
    reportFile = layout.buildDirectory.file('reports/after-release.json')
    htmlReportFile = layout.buildDirectory.file('reports/after-release.html')
    failOnRegression = true
}
```

- A statement is classified as `REGRESSION` when it reaches all three
  thresholds (`>=`). Statements that reach `regressionRatio` but fall below
  `regressionMinExecutions` or `regressionMinTotalTime` are listed separately
  as `BELOW_MINIMUM` and do not fail the task. Lower `regressionMinExecutions`
  for infrequent batch queries.
- When `failOnRegression` is `true`, the JSON and HTML reports are written
  before the task fails so the evidence is preserved.
- On cumulative sources (PostgreSQL), differences are computed from the
  baseline unless a reset (`stats_reset` or per-entry `stats_since`) occurred,
  in which case current values are used as-is and `resetOccurred` is recorded.
- On interval sources (SQL Server Query Store) for the same database, the
  current run automatically starts at the first interval at or after the
  baseline end to avoid double-counting executions, and fails when no interval
  is left.
- `reportFile` and `htmlReportFile` must not be the baseline file. The task
  fails before it reads the database instead of overwriting the baseline.
- On PostgreSQL the reporting role must be able to execute
  `pg_control_system()`, which identifies the server and is allowed by default.
  When the identity is missing from a report and nothing else shows that the
  databases differ, the comparison fails instead of comparing cumulative values
  without subtraction. Grant
  `EXECUTE ON FUNCTION pg_catalog.pg_control_system()` to the role and, when the
  identity is missing from the baseline, create a new baseline.

## Literal masking and privacy

Every statement text is masked before it is written to JSON, HTML or the
console:

- String, binary and numeric literals are replaced with `?`.
- Line and block comments are removed.
- Identifiers and parameter names are kept.
- When lexical boundaries are uncertain (for example unclosed quotes/comments
  or a backslash inside an ordinary PostgreSQL string), the text is withheld
  and `textStatus` is set to `NOT_MASKABLE`.

There is no setting that outputs raw literals. JDBC URLs and user names are not
written to the report. Table and column names remain in masked SQL, so treat
reports like schema documents.

## PostgreSQL requirements

- `pg_stat_statements` must be loaded in `shared_preload_libraries` and
  installed in the target database (`CREATE EXTENSION pg_stat_statements`).
  Any schema where the extension is installed is detected automatically.
- Columns are selected from the installed extension version, not the server
  version.
- Grant `SELECT` on `pg_stat_statements` (and `pg_stat_statements_info` on
  PostgreSQL 14 and later) and membership in `pg_read_all_stats`. Without
  `pg_read_all_stats`, other users' rows are separated into `hiddenStatements`
  and the report is marked incomplete rather than merging them into rankings.

## SQL Server requirements

- Query Store must be enabled (`READ_WRITE` or `READ_ONLY`). When it is `OFF`,
  the task fails and prints `ALTER DATABASE CURRENT SET QUERY_STORE = ON;`
  without running it. When it is in `ERROR` state, the task fails and prints the
  recovery steps for SQL Server 2017 and later:
  ```sql
  ALTER DATABASE CURRENT SET QUERY_STORE = OFF;
  EXEC sp_query_store_consistency_check;
  ALTER DATABASE CURRENT SET QUERY_STORE = ON;
  ALTER DATABASE CURRENT SET QUERY_STORE (OPERATION_MODE = READ_WRITE);
  ```
  (On SQL Server 2016: `ALTER DATABASE CURRENT SET QUERY_STORE CLEAR ALL;`.)
- Grant `VIEW DATABASE STATE` (SQL Server 2016 to 2019) or
  `VIEW DATABASE PERFORMANCE STATE` (SQL Server 2022 and later) in the target
  database. Also grant `VIEW DEFINITION` so stored procedure and function names
  in `sys.objects` can be resolved; without `VIEW DEFINITION`, module names
  appear as unresolved `object_id` values and the report is marked incomplete.
- Executions, total time, mean time, CPU time and logical reads are computed as
  weighted totals and weighted means across intervals, plans and execution
  types (including aborted and failed executions).
- The numbers are what Query Store recorded. In tests, Query Store of a newly
  created database sometimes left out executions, so an execution count can be
  lower than the number of calls.

## Incomplete reports vs. errors

The task **fails** without writing an empty report when the dialect/version is
unsupported, `pg_stat_statements` is missing or not preloaded, Query Store is
`OFF`/`ERROR`, required privileges are missing, or `window` is passed for a
cumulative source.

The task **succeeds** with `complete: false` (and a warning banner in HTML and
console output) when some statements belong to other users without
`pg_read_all_stats`, PostgreSQL evicted entries (`dealloc > 0`) or
`pg_stat_statements_info` could not be read, Query Store is `READ_ONLY` or the
requested window starts before the oldest interval, modules cannot be resolved
(dropped or missing `VIEW DEFINITION`), or any statement text is withheld
(`DISCARDED`, `ENCRYPTED`, `RESTRICTED`, `NOT_MASKABLE`).
