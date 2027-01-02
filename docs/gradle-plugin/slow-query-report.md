# Slow query report

`reportSlowQueries` reads the statement statistics that a database already
collects and writes a JSON and/or HTML report ranking statements by total time,
mean time and logical reads. It can also compare the result with an earlier report
and fail when statements became slower.

It is a read-only task separate from `planMaintenance` and `applyMaintenance`:
it needs no policy file, approval or lock, and it never changes server
configuration, resets statistics, enables extensions or runs `EXPLAIN`.

Supported databases:

- **Google BigQuery** (`INFORMATION_SCHEMA.JOBS_BY_PROJECT` of one region, tested in `asia-northeast1`
  with JDBC 1.13.1). See [BigQuery requirements](#bigquery-requirements).
- **ClickHouse 24.8 LTS and later** (node-local query-log intervals). See [ClickHouse requirements](#clickhouse-requirements).
- **PostgreSQL 10 and later** (`pg_stat_statements`). Derived dialects such as
  Aurora PostgreSQL and YugabyteDB are not enabled automatically.
- **AlloyDB 15 to 17** (the same source, tested on AlloyDB Omni 15.17.0, 16.8.0 and
  17.9.0; not tested on managed Google Cloud AlloyDB). See
  [AlloyDB requirements](#alloydb-requirements).
- **EDB Postgres Advanced Server 14 to 17** (the same source, tested on 14.18, 15.13,
  16.9 and 17.5; version 18 is not tested and not enabled). See
  [EDB requirements](#edb-requirements).
- **CockroachDB 24.3 and later** (`crdb_internal.statement_statistics`, tested
  on v24.3.39 and v25.4.24). Reports interval-bucketed cluster statistics for
  the selected database; bucket eviction can omit statements, so reports are
  marked incomplete.
- **MySQL 5.7 and later** (statement digests of the performance schema). Derived
  dialects such as Aurora MySQL are not enabled automatically.
- **MariaDB 10.5 and later** (the same source, which is off by default). See
  [MariaDB requirements](#mariadb-requirements).
- **Oracle Database 12c and later** (shared pool, `V$SQL` and
  `V$SQLSTATS`). No Diagnostics Pack or Tuning Pack is needed.
- **Db2 for Linux, UNIX and Windows 11.5 and later** (package cache,
  `MON_GET_PKG_CACHE_STMT`, tested on 11.5.8 and 12.1.5). Db2 for z/OS and Db2 for i are
  not supported. See [Db2 requirements](#db2-requirements).
- **SAP HANA 2.0** (`M_SQL_PLAN_CACHE`, tested on SAP HANA express 2.00.088). HANA Cloud is not
  enabled, because it has not been tested. See [SAP HANA requirements](#sap-hana-requirements).
- **openGauss 5.0 and later** (`dbe_perf.statement`, tested on 5.0.0, 6.0.0 and 7.0.0-RC3 in
  databases of every compatibility mode; `B` from 6.0.0). See [openGauss requirements](#opengauss-requirements).
- **H2 2.0 and later** (`INFORMATION_SCHEMA.QUERY_STATISTICS`, which is off by default; tested on 2.0.206,
  2.2.224 and 2.5.252). See [H2 requirements](#h2-requirements).
- **SQL Server 2016 and later, Azure SQL Database and Azure SQL Managed
  Instance** (Query Store only). `sys.dm_exec_query_stats` is not used.

- **SAP ASE** (the statement cache `monCachedStatement`, tested on 16.0 SP03 PL02). See
  [SAP ASE requirements](#sap-ase-requirements).
- **Informix** (the SQL trace `sysmaster:syssqltrace`, tested on 12.10, 14.10 and 15.0). See
  [Informix requirements](#informix-requirements).
- **Vertica** (the request history of the Data Collector, `dc_requests_issued` and
  `dc_requests_completed`, tested on 25.1). See [Vertica requirements](#vertica-requirements).
- **TiDB 7.5 LTS and later 7.x/8.x** (completed cluster statement-summary history for the selected database). See [TiDB requirements](#tidb-requirements).

The design specification is in
[slow query report](../development/slow-query-report.md).

## ClickHouse requirements

ClickHouse 24.8 LTS and later uses the connected node's system.query_log for
initial-query completion events in the current database. Docker verification on
2027-01-02 covered 24.8.14.39 and 25.8.33.6 with JDBC 0.9.8. Grant SELECT on
system.query_log and system.databases, and enable query logging separately.
The task never enables logging or flushes logs. Empty intervals fail with
instructions to check logging, filters, sampling, retention and flush delay.

The window is half-open and uses completion time, not query start time; a query
that spans a boundary belongs to the interval containing its completion.
Durations are milliseconds, failed processing events are counted, and CPU time
and logical-page reads are unknown. Child queries are excluded to avoid double
counting. Retention, sampling and asynchronous flushing can omit executions, so
reports are always marked incomplete. This is node-local, not a cluster total.

MASKED fetches the latest representative text per query hash and masks SELECT/WITH
strings, numbers and SETTINGS values, including bare setting strings. Native
single-quoted backslash escapes, heredocs and comments are handled; quoted
identifiers remain visible. INSERT data, other statement kinds, multiple
statements, unclosed quotes/comments and backslash-escaped identifiers are
withheld as NOT_MASKABLE. Raw text is never emitted in reports or diagnostics.
NONE does not select the query column and retains identifiers/metrics only.
Unsigned normalized hashes identify entries. Comparisons use server/database
UUIDs; databases without a UUID cannot prove identity. Baseline lower bounds
apply only to a proven matching database.
See the [module scope](../../sqlapp-core-clickhouse/README.md#slow-query-reporting)
and [ClickHouse query log](https://clickhouse.com/docs/reference/system-tables/query_log).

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
| `window` | `--window` | `PT24H` (interval sources only) | ISO-8601 duration before now for interval sources (Query Store, TiDB, CockroachDB, Informix, Vertica and BigQuery). Setting it for a cumulative source (PostgreSQL, MySQL, MariaDB, Oracle, Db2, SAP HANA, SAP ASE, openGauss and H2) fails. |
| `maxStatements` | `--max-statements` | `5000` | Maximum statements kept in the JSON report, ordered by total time. |
| `statementText` | `--statement-text` | `MASKED` | `MASKED` or `NONE`. Literals are never written. |
| `statementTimeout` | `--statement-timeout` | `PT60S` | ISO-8601 timeout for each catalog query. |
| `schemaFile` | `--schema-file` | none | Schema XML of the database, to show the tables that the statements use. |
| `baselineReportFile` | `--baseline-report-file` | none | Earlier JSON report to compare against. |
| `regressionRatio` | `--regression-ratio` | `1.5` | Mean time ratio threshold (`current / baseline >= regressionRatio`). |
| `regressionMinExecutions` | `--regression-min-executions` | `10` | Minimum executions required on both baseline and current sides. |
| `regressionMinTotalTime` | `--regression-min-total-time` | `PT1S` | ISO-8601 minimum current total time for regression detection. |
| `failOnRegression` | `--fail-on-regression` | `false` | Fail the task after writing reports when any regression is detected. |

## Tables of the statements

Set `schemaFile` to a file that `exportSchemaXml` wrote for the same database, to
see the size and the indexes of the tables behind a slow statement:

```groovy
tasks.named('reportSlowQueries') {
    dataSource { ... }
    schemaFile = file('schema/catalog.xml')
    htmlReportFile = layout.buildDirectory.file('reports/slow-queries.html')
}
```

- The HTML report shows the tables of each statement with their number of rows, and
  below the rankings the primary key, the other indexes and the partition key
  of each table. The JSON report has the same in `tables`.
- The file is only read. No further query runs in the database, so an older file
  works too; the row counts are those of the time when it was written. They are
  mostly estimates of the database and are left out when it has none.
- Run `exportSchemaXml` some time before the report. Its own queries are in the
  statistics as well, and on Oracle they can push other statements out of the
  shared pool.
- Table names are taken from the statement text. A name that the file does not
  have, for example of a system view or a temporary table, is listed
  as not found. When several schemas have the table and the database does not
  record which one was used, all of them are listed.
- For a view the report also shows the tables behind it, through other views as well.
  They come from the definition in the file. A view whose definition the file does
  not have, for example an encrypted one, is marked. A materialized view is
  shown as it is, because a statement reads its own rows.
- For a synonym the report shows the table that it stands for. When the table is in a
  schema that the file does not have, the report names it, so that you can add the
  schema to `includeSchemas` of `exportSchemaXml`. Tables behind a database link or
  on another server are not in the file.
- A text that the database cut off can use more tables than shown.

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
- On cumulative sources (PostgreSQL, MySQL, MariaDB, Oracle, Db2, SAP HANA, openGauss and H2), differences are computed
  from the baseline unless a reset (`stats_reset` or per-entry `stats_since` on
  PostgreSQL, `FIRST_SEEN` on MySQL and MariaDB, `LAST_LOAD_TIME` on Oracle,
  `INSERT_TIMESTAMP` on Db2, `LAST_PREPARATION_TIMESTAMP` on SAP HANA,
  the start of the server on openGauss) occurred,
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

## Statement identifiers

Each statement has an `identifier` in the JSON and HTML reports, to look it up in
the database:

| Database | `identifier` |
|---|---|
| PostgreSQL | `queryid` |
| SQL Server | `query_hash` |
| MySQL, MariaDB | `DIGEST` |
| Oracle | `FORCE_MATCHING_SIGNATURE`, or `SQL_ID` when the signature is zero |
| Db2 | `STMTID`, or `EXECUTABLE_ID` in hexadecimal when it is zero |
| SAP HANA | `STATEMENT_HASH` |
| openGauss | `unique_sql_id` |
| H2 | Fingerprint of the text without literals |
| SAP ASE | Fingerprint of the text without literals, or `hashkey:` and the `Hashkey` when the text cannot be shown |
| Informix | Fingerprint of the text without literals |
| Vertica | `digest` |
| BigQuery | `query_info.query_hashes.normalized_literals`, or `job_id` when it is missing |

On Oracle the report also shows `sqlId`, the `SQL_ID` of the text shown, and
`schema`, the schema that parsed the statement. On SAP HANA `schema` is the current schema
of the statement, when all its users had the same one. The JSON
report has a `textFingerprint` as well, which sqlapp calculates from the masked
text to match statements when the identifiers cannot be compared.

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

## AlloyDB requirements

The [PostgreSQL requirements](#postgresql-requirements) apply. AlloyDB Omni does not load
`pg_stat_statements` by default. Add it to the end of the current value of
`shared_preload_libraries` and restart; do not replace the value, because the other
libraries in it belong to AlloyDB.

## EDB requirements

The [PostgreSQL requirements](#postgresql-requirements) apply. EDB Postgres Advanced Server
does not load `pg_stat_statements` by default. Add it to the end of the current value of
`shared_preload_libraries` and restart; do not replace the value, because the other
libraries in it belong to the product.

## MySQL requirements

- The performance schema must be on, with the consumers `global_instrumentation`
  and `statements_digest` enabled. All of them are on by default. When one is
  off, the task fails and says how to enable it, without doing so.
- Grant `SELECT` on `performance_schema.*`.
- Name the database in the JDBC URL. Statements belong to the database that was
  selected when they ran, not to the databases of their tables.
- MySQL keeps one row per statement and database in a table of limited size
  (`performance_schema_digests_size`). When the table is full, new statements are
  added up in one row for all databases; the report then shows their number and
  time as an incomplete reason. Raise the setting, or truncate
  `performance_schema.events_statements_summary_by_digest` from time to time.
- The counters start again when the server restarts or the table is truncated.
  A comparison recognizes this for each statement.
- Statements inside a stored procedure are part of the `CALL` statement and are
  not listed on their own.
- Statements that a client prepares on the server are not listed either. When there are
  any, the report shows their number and time for the whole server as an incomplete
  reason. MySQL Connector/J and MariaDB Connector/J prepare on the client unless
  `useServerPrepStmts` is set, so their statements are listed.
- Failed executions are included in the numbers and shown separately. CPU time
  is shown when the consumer `events_statements_cpu` is enabled; it exists in
  recent 8.0 releases and later, and is off by default. MySQL has no logical
  reads, so that ranking is left out.
- Each server counts its own statements. A report covers only the server it is
  connected to, not its replicas or other members of a group.

## MariaDB requirements

The [MySQL requirements](#mysql-requirements) apply, with these differences:

- The performance schema is **off** by default. Set `performance_schema=ON` in the
  server configuration and restart the server.
- Names without quotes that are also keywords appear in upper case, and some as a
  synonym: a table `user` is shown as `SYSTEM_USER`. `schemaFile` still finds the
  table.
- CPU time is not available.
- The server is identified by host name, port and `server_id`. When one of them
  changes, for example because a container is created again, a comparison treats
  the reports as those of different servers.

## Oracle requirements

- Grant `SELECT_CATALOG_ROLE`, or `SELECT` on `V_$SQL`, `V_$SQLSTATS`,
  `V_$DATABASE`, `V_$INSTANCE` and `V_$PARAMETER` of `SYS`.
- Connect to the pluggable database. Only its statements are read. Statements
  parsed by users that Oracle maintains, such as `SYS` and `SYSTEM`, are left out.
- The report covers the statements that the shared pool still has at that moment:
  those in `V$SQL`, and those that already left it while `V$SQLSTATS` keeps their
  statistics. How long it does so depends on the database. Run the report soon
  after the load of interest.
- For a statement that is only in `V$SQLSTATS` the schema is `unknown`. On 23ai the
  user of the last execution is shown when the server recorded it. Statements with
  an unknown schema can be internal statements of `SYS`; they are kept, because
  leaving them out would hide slow statements of the application.
- DDL and new optimizer statistics make the counters of the statements concerned
  start again. A comparison recognizes this and uses the current values as they
  are. Other differences are marked as estimates.
- Statements that differ in literals only are one entry. This does not apply to
  PL/SQL blocks and `INSERT ... VALUES`, for which Oracle has no common
  signature; use bind variables there.
- The time of a statement in PL/SQL is also part of the block that called it, so
  no share of the total is shown. The time of parallel execution servers is
  included. Idle waits such as `DBMS_SESSION.SLEEP` are not.
- Maximum times and failed executions are not available.
- In a cluster (RAC), only the connected instance is read, and the report is
  marked incomplete.

## Db2 requirements

- Grant `EXECUTE` on the functions `SYSPROC.MON_GET_PKG_CACHE_STMT` and
  `SYSPROC.MON_GET_DATABASE`, or the authority `SQLADM`. **Grant it well before the report:**
  in tests, a `GRANT` removed the dynamic statements from the package cache, and their
  numbers with them.
- The database configuration parameter `MON_ACT_METRICS` must not be `NONE`; the default is
  `BASE`. Executions without metrics are not in the numbers, and the report names them as an
  incomplete reason. When no statement has metrics, the task fails and prints
  `UPDATE DB CFG USING MON_ACT_METRICS BASE` without running it.
- The report covers the statements that the package cache still has at that moment, on all
  members. Run it soon after the load of interest. The cache is empty after the database
  is deactivated, which Db2 does when the last connection ends, unless it was activated
  with `ACTIVATE DATABASE`.
- Statements that differ only in literals or comments are one entry.
- DDL and `RUNSTATS` on a table make the counters of its statements start again. A
  comparison recognizes this and uses the current values as they are. Other differences
  are marked as estimates.
- SQL in procedures is listed on its own, and its time is also part of the `CALL`, so no
  share of the total is shown.
- Db2 counts the elapsed time in whole milliseconds. The mean of very fast statements can
  therefore be zero; such statements are not compared.
- Failed executions are included and cannot be told apart. Logical reads are pages of all
  buffer pools; their size depends on the table space.

## SAP HANA requirements

- Grant `CATALOG READ`. Without it a user sees only its own statements, and the report is
  marked incomplete.
- `plan_cache_statistics_enabled` in the section `sql` of `indexserver.ini` must be `true`,
  the default. When it is off, the task fails and prints the statement that enables it,
  without running it.
- Connect to the tenant database. Statements of `SYS` and of the users `_SYS_*` are left out.
- The report covers the statements that the SQL plan cache still has at that moment. Run it
  soon after the load of interest.
- Statements that differ in literals are separate entries, because HANA gives them
  different hashes. Use bind variables to see them as one.
- DDL on a table keeps the counters. Removing a plan, for example with
  `ALTER SYSTEM CLEAR SQL PLAN CACHE`, starts them again; a comparison recognizes this when
  the plan was prepared once since then. Other differences are marked as estimates.
- SQL in procedures is listed on its own, and its time is also part of the `CALL`, so no
  share of the total is shown.
- Failed executions are not counted, and logical reads are not available. CPU time is shown
  when the server records it.

## openGauss requirements

- The user needs `MONADMIN` (`ALTER USER report_user MONADMIN`), also when it has `SYSADMIN`.
  Otherwise the task fails and says so.
- **Raise `instr_unique_sql_count`.** openGauss keeps only 100 statements by default and leaves
  out every new one when that number is reached. The report is then marked incomplete.
  Set it on the server, for example with
  `gs_guc reload -D /var/lib/opengauss/data -c "instr_unique_sql_count=1000"`. Changing it can
  empty the statistics.
- `enable_resource_track` must be `on`, the default. When it is off, or when
  `instr_unique_sql_count` is `0`, the task fails and prints the command that enables the
  statistics, without running it.
- The report covers **all databases of the connected server**, because openGauss does not record
  the database of a statement. The same query on tables of two databases is two statements.
- Statements that differ only in literals or comments are one entry, added up for all users.
- The counters start again when the server restarts, which a comparison recognizes. After
  `reset_unique_sql` it cannot, so differences are marked as estimates.
- SQL in functions is part of the statement that called them, unless
  `instr_unique_sql_track_type` is `all`. No share of the total is shown with `all`.
- Failed executions are included and cannot be told apart.
- openGauss cuts long texts at `track_activity_query_size`, 1024 bytes by default.
- When the server has a MySQL-compatible database (`B`), text in double quotes is masked as well,
  and a text with a backslash or `#` is withheld, because their meaning is not certain.

## H2 requirements

- **Switch the statistics on.** As an administrator, run `SET QUERY_STATISTICS TRUE`. H2 forgets the setting
  and the statistics when the database is closed. Without it, the task fails and shows this statement.
- **Raise `QUERY_STATISTICS_MAX_ENTRIES`** when the application has literals in its SQL. H2 keeps one entry for
  each text, 100 by default, and drops older ones. From 100 entries on, the report is marked incomplete.
- Texts that differ only in literals are added up to one statement. Texts that cannot be masked, for example
  with a `//` comment, are together in one entry without a text.
- No privilege is needed to read the statistics. They cover all users of the database.
- H2 records no CPU time and no reads, and no start of the period. Failed executions are not counted.

## SAP ASE requirements

- The report reads the **ad hoc statements** of the connected database in the statement cache.
  Statements inside stored procedures, and statements that ASE does not cache such as DDL, are
  not in it.
- ASE collects nothing by default. As a login with `sa_role` run:

  ```sql
  sp_configure 'enable monitoring', 1
  sp_configure 'enable stmt cache monitoring', 1
  ```

  `statement cache size` must be larger than 0. Otherwise the task fails with these commands.
- The connecting login needs `mon_role`.
- The statistics are cumulative. Each statement shows since when it has been cached. A statement
  that leaves the cache loses its numbers, and ASE does not tell that this happened.
- Statements that differ only in literals are added up, whether or not
  `enable literal autoparam` is on. ASE writes `@@@V0_INT` and similar names for literals.
- Times are in whole milliseconds, so a fast statement can show 0.

## Informix requirements

- Informix keeps no statement history until **SQL tracing** is on. Switch it on as `informix`
  in the database `sysadmin`:

  ```sql
  EXECUTE FUNCTION task('set sql tracing on', 20000, 4, 'low', 'global');
  ```

  This keeps the latest 20,000 statements of the whole server with 4 KB each, in 80 MB of
  shared memory. Tracing costs some time on every statement. It ends when the server stops,
  unless `SQLTRACE` is set in the configuration. Without tracing the task fails with this hint.
- The report adds up the executions in the connected database that **completed in the window**
  and differ only in literals. Texts that cannot be masked, for example with a `{comment}`, are
  together in one entry without a text. Text in double quotes is hidden too, because Informix
  uses them for strings unless the client sets `DELIMIDENT`; statements that differ only in
  quoted names are added up.
- It is marked incomplete when tracing began after the start of the window, when the trace is
  full and has dropped statements of the window, when only some users are traced, and when a
  text is longer than the trace size. Use a shorter window or more traces.
- A user other than `informix` needs
  `GRANT SELECT ON syssqltrace` and `GRANT SELECT ON syssqltrace_info` in `sysmaster`.
- Logical reads are buffer reads. CPU time is not read.

## Vertica requirements

- The report adds up the requests that **completed in the window** and have the same `digest`.
  Vertica gives the same digest to requests that differ only in literals.
- Connect as `dbadmin` or enable the role `SYSMONITOR`, for example with
  `ALTER USER report_user DEFAULT ROLE SYSMONITOR` after granting it. Otherwise only the
  requests of the user itself are visible and the report is marked incomplete.
- COPY, DDL and requests that could not be planned have no digest. They are not listed; the
  report is marked incomplete and tells their number and time.
- The Data Collector keeps a limited amount of history. When it has dropped requests of the
  window, the report is marked incomplete. Raise the retention of `RequestsIssued` and
  `RequestsCompleted` with `SET_DATA_COLLECTOR_POLICY`.
- The time includes waiting in a resource pool. CPU time and reads are not read.
- A version that records no `digest` fails with a message that says so.

## BigQuery requirements

- The user needs `bigquery.jobs.listAll` on the project, for example through the role
  `roles/bigquery.resourceViewer`. Without it the task fails.
- The report covers the query jobs of all users of the connected project in **one region**. Set
  the region with `Location` in the JDBC URL. Without it, `us` is used, or the region that
  BigQuery names in its error message. Run the task once per region.
- The window selects completed jobs by their **creation time**; the time is from the start to the
  end of the job, without the wait before the start. BigQuery keeps up to 180 days of jobs.
  The task fails when the window has no completed job.
- The statements of a multi-statement script are listed. The job of the script itself is left
  out, because its time includes the time of its statements.
- Failed jobs are counted. CPU time and reads are not read.
- Texts with a triple-quoted string, `#` or a backslash escape in a string are withheld as
  `NOT_MASKABLE`.
- The report is always marked incomplete, because running jobs and other regions are missing.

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
- A procedure that a deployment drops and creates again gets a new `object_id`.
  A comparison with a baseline still finds it by its name. A window that also
  covers the time before the deployment shows the old executions separately as an
  unresolved module, and the report is marked incomplete.
- The numbers are what Query Store recorded. In tests, Query Store of a newly
  created database sometimes left out executions, so an execution count can be
  lower than the number of calls.

## TiDB requirements

- Select a database and enable statement-summary collection beforehand. The task
  requires access to `CLUSTER_STATEMENTS_SUMMARY_HISTORY` and the necessary
  SELECT/PROCESS privileges. It never enables collection or changes retention.
- Only completed intervals wholly inside `window` are included. A new collector,
  an overly short window, expired history or a baseline with no newer completed
  interval causes an explicit error rather than an empty report.
- Nodes, plans and resource groups are grouped by digest. Nanoseconds are
  converted to milliseconds. Retention and eviction can omit executions, so
  every report has `complete: false`. CPU time and logical reads are unknown.
- The JSON source is `TIDB_STATEMENTS_SUMMARY`. Only normalized `DIGEST_TEXT` is
  read and masked again; sample SQL and plans are never selected. Unknown escape
  modes or unfinished tokens produce `NOT_MASKABLE`. `statementText=NONE` avoids
  reading digest text. Quoted identifier display uses double quotes.
- Same-cluster baseline filtering requires a readable cluster ID or dialect
  option `tidb.maintenanceClusterId`, kept identical across the cluster and
  distinct for clones. Incomplete identities still enforce overlap rejection.
  Some Cloud tiers lack the history source; Cloud has not been verified.

## Incomplete reports vs. errors

The task **fails** without writing an empty report when the dialect/version is
unsupported, `pg_stat_statements` is missing or not preloaded, MySQL or MariaDB does not
collect statement digests or no database is selected there, Db2 measures no statement, SAP HANA does not
collect plan cache statistics, openGauss or H2 does not collect statement statistics, Query Store is
`OFF`/`ERROR`, required privileges are missing, or `window` is passed for a
cumulative source.

The task **succeeds** with `complete: false` (and a warning banner in HTML and
console output) when some statements belong to other users without
`pg_read_all_stats`, PostgreSQL evicted entries (`dealloc > 0`) or
`pg_stat_statements_info` could not be read, the digest table of MySQL or MariaDB is full,
server-side prepared statements ran there,
Query Store is `READ_ONLY` or the
requested window starts before the oldest interval, modules cannot be resolved
(dropped or missing `VIEW DEFINITION`), the Oracle database is a cluster,
Db2 ran statements without metrics, the SAP HANA user lacks `CATALOG READ`,
the statement statistics of openGauss are full, those of H2 have 100 or more entries, the SQL trace of Informix does not cover the window, Vertica hides, lacks or has dropped requests, or any statement text is withheld
(`DISCARDED`, `ENCRYPTED`, `RESTRICTED`, `NOT_MASKABLE`).
