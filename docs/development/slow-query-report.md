# Slow query report

Status: Phases 1 and 2 are implemented (2026-12-26) for
PostgreSQL 10+ (`pg_stat_statements`) and SQL Server 2016+ (Query Store),
including baseline comparison and `failOnRegression`; see the
[slow query report guide](../gradle-plugin/slow-query-report.md). Phase 3 is
implemented for [MySQL](#mysql) 5.7+, [MariaDB](#mariadb) 10.5+ [Oracle](#oracle) 12c+,
[Db2](#db2) 11.5+, [SAP HANA](#sap-hana) 2.0, [openGauss](#opengauss) 5.0+ and [H2](#h2) 2.0+. Phase 4 is
implemented as [schema context](#schema-context) (2026-12-27).

TiDB 7.5+ also implements interval reporting from completed cluster statement-summary history. It always marks reports incomplete because retention and eviction can omit executions. The [TiDB scope](../../sqlapp-core-tidb/README.md#slow-query-reporting) describes boundaries, privacy and identity requirements. This does not enable the MySQL/Oracle phase.

`reportSlowQueries` reads the statement statistics that a database already
collects and reports the statements that cost the most time. It can
also compare two reports, so that a release or an upgrade that makes statements
slower is found. The first databases are PostgreSQL and SQL Server.

Related: [database maintenance](maintenance.md),
[SARIF reports](sarif-report-design.md) and
[design principles](design-principles.md).

ClickHouse 24.8 LTS and later implements node-local system.query_log completion-event intervals (verified on 24.8.14.39 and 25.8.33.6). Reports always describe retention, sampling and flush incompleteness; an empty interval fails. MASKED now masks SELECT/WITH text and SETTINGS values while withholding INSERT payloads and uncertain syntax; NONE does not fetch text. CPU and logical-page reads stay unknown. See the [scope](../../sqlapp-core-clickhouse/README.md#slow-query-reporting).

SAP ASE implements cumulative statistics from the statement cache, added up by the text without literals, because literals stay in the text when `enable literal autoparam` is off (verified on 16.0 SP03 PL02). See the [requirements](../gradle-plugin/slow-query-report.md#sap-ase-requirements).

Informix implements completion-time intervals from the SQL trace, added up by the text without literals, because the hash of the server differs for each literal (verified on 12.10, 14.10 and 15.0). See the [requirements](../gradle-plugin/slow-query-report.md#informix-requirements).

Vertica implements completion-time intervals from the Data Collector, added up by the `digest` of the server (verified on 25.1). See the [requirements](../gradle-plugin/slow-query-report.md#vertica-requirements).

## Decisions

- **A separate read-only task.** It is not a kind of `applyMaintenance`: it has
  no policy, approval, lock or run record, and it needs other privileges.
- **SQL Server reads Query Store only.** `sys.dm_exec_query_stats` holds
  cumulative values that disappear with the plan cache, while Query Store holds
  values per time interval. The report never switches between them by itself.
- **The server configuration is never changed.** When a source is not
  available, the task fails and shows how to enable it. It never enables
  Query Store, creates an extension, resets statistics or runs a reported
  statement, so it does not run `EXPLAIN` either.
- **Literals are masked for every source.** No source guarantees text without
  literals.
- **Missing data is never shown as zero or as an empty report.**
- **Automatic comparison is for one database product.** Statements before and
  after a migration between products, for example Oracle to PostgreSQL, have no
  common identifier and different SQL text, so they are not compared.

## Minimal example

```groovy
reportSlowQueries {
    dataSource {
        jdbcUrl = providers.environmentVariable('SQLAPP_JDBC_URL')
        username = providers.environmentVariable('SQLAPP_DB_USER')
        password = providers.environmentVariable('SQLAPP_DB_PASSWORD')
    }
    reportFile = layout.buildDirectory.file('reports/slow-queries.json')
    htmlReportFile = layout.buildDirectory.file('reports/slow-queries.html')
}
```

The task covers the connected database only.

## Task settings

| Setting | Default | Meaning |
|---|---|---|
| `reportFile` | none | JSON report. At least one of the two files is required. |
| `htmlReportFile` | none | HTML report. |
| `limit` | `20` | Statements shown for each ranking in the HTML report and the console. |
| `window` | `PT24H` | Period before now. Only for sources with intervals (Query Store); setting it for another source is an error. |
| `maxStatements` | `5000` | Statements kept in the JSON report, by total time. |
| `statementText` | `MASKED` | `MASKED`, or `NONE` to write identifiers only. There is no setting that writes literals. |
| `statementTimeout` | `PT60S` | Timeout of each catalog query. |
| `schemaFile` | none | Schema XML of the database, see [Schema context](#schema-context). |

The settings of the comparison are in [Comparison](#comparison).

## Report

Each report records:

- the format version, database product and version, database identity, and the
  time of the report;
- `source`: `PG_STAT_STATEMENTS`, `EVENTS_STATEMENTS_SUMMARY_BY_DIGEST`, `V_SQL`,
  `DB2_PACKAGE_CACHE`, `M_SQL_PLAN_CACHE`, `OPENGAUSS_UNIQUE_SQL`, `H2_QUERY_STATISTICS`, `ASE_STATEMENT_CACHE`, `INFORMIX_SQL_TRACE`, `VERTICA_REQUESTS` or `QUERY_STORE`, with the extension version or the options that affect the
  result;
- `aggregation`: `CUMULATIVE` (since the last reset) or `INTERVAL`;
- the start and end of the measured period. The start is `null` when it is
  unknown, and the report says so;
- `complete`, with the reasons when it is `false`;
- `truncated`, when more than `maxStatements` statements exist.

The JDBC URL and user names are not written.

Each statement has:

| Value | PostgreSQL | SQL Server |
|---|---|---|
| Identifier | `queryid` | `query_hash` and the name of the containing module |
| Executions, total and mean time | Yes | Yes, from the average and count of each interval |
| Maximum time | Yes | Yes |
| CPU time | Not available | Yes |
| Logical reads | Shared blocks hit and read | `avg_logical_io_reads` |
| Aborted and failed executions | Not available | Yes, from `execution_type` |
| Nested in a function | `toplevel`, from PostgreSQL 14 | Containing module |
| Masked text, `textStatus` and text fingerprint | Yes | Yes |

Times are in milliseconds in every report. Reads are pages, with the page size.
A value that the source does not have is `null` in JSON and "not available" in
HTML, never `0`.

`textStatus` says for each statement why its text is or is not shown: `SHOWN`,
`NOT_REQUESTED` (`statementText` is `NONE`), `NO_PRIVILEGE`, `DISCARDED` by the
server, `ENCRYPTED`, `RESTRICTED` or `NOT_MASKABLE`.

The HTML report ranks statements by total time, mean time and logical reads.
On SQL Server the total and mean include aborted and failed executions, because
a statement that times out is a slow statement; their counts are shown next to
it. On PostgreSQL the time of a nested statement is also part of the statement
that called it, so the share of the total is calculated from top-level
statements only. Before PostgreSQL 14 the two cannot be separated, and no share
is shown when `pg_stat_statements.track` is `all`.

### Incomplete reports

These cases do not fail the task. They set `complete` to `false` and appear at
the top of the HTML report and in the console:

- statements of other users that the login may not see, with their number and
  their share of the total time;
- evicted PostgreSQL entries (`dealloc` above zero, from PostgreSQL 14);
- Query Store in `READ_ONLY` state, with its `readonly_reason`, or a window that
  starts before the oldest interval;
- statements whose text the server withholds or sqlapp cannot mask.

The Query Store capture mode is always shown, because `AUTO` and `CUSTOM` leave
out infrequent and cheap statements by design.

### Errors

These cases fail the task with the action to take. They never produce an empty
report:

- the dialect or version is not supported;
- `pg_stat_statements` is not installed in the database, or is not in
  `shared_preload_libraries`;
- Query Store is `OFF` or in `ERROR` state;
- a required privilege is missing.

A source that works but has no statement in the period is a successful report
with zero statements, and says which period was read.

## PostgreSQL

Supported from PostgreSQL 10, where the `pg_read_all_stats` role exists. The
dialects that inherit from PostgreSQL do not inherit this support; each one is
added after its own check.

- **The extension version selects the columns**, not the server version. After
  an upgrade the extension stays at its old version until
  `ALTER EXTENSION pg_stat_statements UPDATE` is run.
- The schema of the extension is read from the catalog; no setting is needed.
- Only rows of the current database are read. Rows of one `queryid` and
  `toplevel` value are added up over all users.

| PostgreSQL | Difference |
|---|---|
| 12 and earlier | `total_time`, `mean_time`, `max_time` |
| 13 | `total_exec_time` and the other `*_exec_time` columns, separate planning times |
| 14 | `toplevel`; `pg_stat_statements_info` with `dealloc` and `stats_reset` |
| 17 | `stats_since` for each entry |

Planning time is not part of the total: `pg_stat_statements.track_planning` is
off by default.

Without `pg_read_all_stats` the query succeeds, but the text and `queryid` of
statements of other users are hidden. These rows, recognized by a `null`
`queryid`, are never grouped into a statement and never ranked: a `GROUP BY`
would merge unrelated statements into one large entry. They still have their
numbers, so the summary states how many there are and their share of the total.
A row can also have a `null`
text because the server discarded the text file; it keeps its `queryid` and is
reported without text.

## SQL Server

Supported from SQL Server 2016, and on Azure SQL Database and Managed Instance.
Query Store is on by default for new databases from SQL Server 2022 and in Azure
SQL, and off by default in 2016 to 2019. The error for a disabled Query Store
shows this statement, which sqlapp does not run:

```sql
ALTER DATABASE CURRENT SET QUERY_STORE = ON;
```

- The window selects the intervals (60 minutes by default) whose start is inside
  it, including the active one. Periods are half-open (`start <= t < end`). The
  report records the real period: the start of the first interval, and the end of
  the last one or the time of the report, whichever is earlier.
- One interval can have several rows for one plan and `execution_type`, some of
  them still in memory. Rows are added up; the mean is the sum of
  `avg_duration * count_executions` divided by the sum of the counts, never a
  mean of the averages.
- Statements are grouped by `query_hash` and the containing module. The module is
  recorded as schema and name, because its `object_id` changes when a deployment
  drops and creates it. A module that no longer exists has no name; its
  statements stay separate for each `object_id` and are marked as unresolved.
- Statements that differ only in literals and are stored once per literal then usually form
  one entry. The entry shows the number of texts and plans and the text with the
  highest total time.
- Internal queries (`is_internal_query`) are left out.
- The text of statements in encrypted modules
  (`sys.query_store_query_text.is_part_of_encrypted_module`), or marked
  `has_restricted_text`, is not shown.
- Grant `VIEW DEFINITION` in addition to `VIEW DATABASE STATE` (or
  `VIEW DATABASE PERFORMANCE STATE` on 2022 and later) so module names in
  `sys.objects` can be resolved; unresolved modules mark the report incomplete.
- When Query Store is in `ERROR` state, the error prints the recovery sequence
  for SQL Server 2017 and later (`ALTER DATABASE CURRENT SET QUERY_STORE = OFF;`,
  `EXEC sp_query_store_consistency_check;`,
  `ALTER DATABASE CURRENT SET QUERY_STORE = ON;`,
  `ALTER DATABASE CURRENT SET QUERY_STORE (OPERATION_MODE = READ_WRITE);`), and
  notes `ALTER DATABASE CURRENT SET QUERY_STORE CLEAR ALL;` for SQL Server 2016.

Documented privileges:

| Version | Statistics views | `sys.query_store_query_text` |
|---|---|---|
| 2016 to 2019 | `VIEW DATABASE STATE` | `VIEW SERVER STATE` |
| 2022 and later | `VIEW DATABASE PERFORMANCE STATE` | `VIEW SERVER PERFORMANCE STATE` |

The text needs a server-level privilege according to the Microsoft documentation,
while Azure SQL Database has no such privilege to grant. Verification on Docker
with SQL Server 2017 and 2019 (`VIEW DATABASE STATE` only) and SQL Server 2022 and
2025 (`VIEW DATABASE PERFORMANCE STATE` only) on 2026-12-26 confirmed that the
database-level privilege alone reads all Query Store views including
`sys.query_store_query_text` and its `query_sql_text` without error or missing
text. If a server still withholds text (for example via `has_restricted_text` or
an encrypted module), the report marks the statement accordingly and becomes
incomplete rather than failing.

## MySQL

Supported from MySQL 5.7. The dialects that inherit from MySQL do not inherit this
support. The source is
`performance_schema.events_statements_summary_by_digest`, which is cumulative.
Checked on MySQL 5.7, 8.0, 8.4 and 9 on 2026-12-26:

- A row belongs to a digest and the database selected when the statement ran.
  Only the rows of the connected database are read, so a connection without a
  database is an error.
- The row with a `NULL` digest collects the statements of all databases that did
  not fit. It is never ranked and makes the report incomplete. It appears only
  when the table is full.
- `FIRST_SEEN` is the start of an entry. Entries are only removed by a truncation
  or a restart, so it is also how a comparison finds a reset. There is no global
  reset time; the period starts with the oldest entry of the table.
- The database identity is `server_uuid` with the database name. The identity
  used by maintenance is the same for all members of a replication group, while
  the statistics belong to one server, and subtracting the values of another
  member would be wrong.
- Statements that end with an error are counted (`SUM_ERRORS`). Aborted executions
  are not distinguished. A statement with a syntax error is not listed.
- Statements inside a stored procedure are not listed; their time is in the
  `CALL`.
- Executions of server-side prepared statements (binary protocol) have no digest and
  are not in the row with the `NULL` digest either; checked on 5.7, 8.0, 8.4 and 9 on
  2026-12-27. Only `events_statements_summary_global_by_event_name` counts them, as
  `statement/com/Execute` for the whole server. When there are any, the report is
  incomplete and names their number and time.
- `SUM_CPU_TIME` is `0` unless the consumer `events_statements_cpu` is enabled, so
  it is read only then.
- `DIGEST_TEXT` has identifiers in backticks in every SQL mode, or as bare words when
  the statement has an unquoted name that is a keyword. It is masked like
  every other text. A backtick inside a name is not doubled there, so such text is
  usually withheld. `QUERY_SAMPLE_TEXT` holds literals and is never read.
- Digests have 32 characters in 5.7 and 64 from 8.0. After a major upgrade statements are
  matched by text.

## MariaDB

Supported from MariaDB 10.5, with the reader of [MySQL](#mysql). Checked on 10.5, 11.4
and 11.8 on 2026-12-27:

- `performance_schema` is off by default. The consumers are on once it is on.
- The columns are those of MySQL 5.7. There is no CPU time and no `server_uuid`. The
  identity is host name, port and `server_id`, as in partition maintenance, with
  the database name. `server_uid` is not used, because older releases do not have it.
- Executions of server-side prepared statements have no digest, as on MySQL.
- With the SQL statements `PREPARE` and `EXECUTE`, the digest shows only `EXECUTE` and
  the name of the prepared statement.
- An unquoted name that is a keyword is written as this keyword in upper case, and
  synonyms as one of them: `user` becomes `SYSTEM_USER`, and `day` becomes
  `SQL_TSI_DAY`. MySQL 8.4 does the same. The schema context looks up both names.
- A backtick inside a name is doubled, so such text can be masked.

## Oracle

Supported from Oracle Database 12c. The source is the shared pool: `V$SQL`, the
child cursors, and `V$SQLSTATS`. `DBA_HIST_*` and `V$ACTIVE_SESSION_HISTORY` belong to the Diagnostics
Pack, which needs a license, and are never read. Checked on 18c XE and 23ai Free
on 2026-12-26:

- Neither view is sufficient alone. `V$SQLSTATS` can keep statements longer, but has
  neither the parsing schema nor the start of the counters. The counters of
  `V$SQL` are used when it has the statement, and those of `V$SQLSTATS` otherwise.
- Statements only in `V$SQLSTATS` have no start, so their differences are
  estimates. Their schema is unknown and they are kept, although some can be
  statements of `SYS`: overlooking a slow statement is worse than an additional
  one. `LAST_EXEC_USER_ID` of 23ai is used only when it is not 0, because
  statements of other users have 0 as well.
- In the tested databases some statements that left `V$SQL` kept their statistics in
  `V$SQLSTATS`, as the documentation says they may. Many others had only their text
  and zero executions; such rows are left out.
- DDL on a table or new optimizer statistics invalidate a cursor. Its counters
  then start from zero while `FIRST_LOAD_TIME` stays the same. Only
  `LAST_LOAD_TIME` of the child cursor changes, so an entry starts at the oldest
  `LAST_LOAD_TIME` of its child cursors. If that is later than the baseline, the
  current values are used as they are.
- Cursors leave the shared pool without a trace, so other differences are
  estimates. This is how the source works, so it does not make a report
  incomplete.
- Statements are grouped by `FORCE_MATCHING_SIGNATURE`, and by `SQL_ID` when it is
  zero, as for PL/SQL blocks, DDL and `INSERT ... VALUES`. `sqlId` names the text
  with the highest time.
- Statements parsed by a user with `ORACLE_MAINTAINED = 'Y'` are left out. In a new
  database they are most of the shared pool.
- `PROGRAM_ID` marks statements of stored PL/SQL but not of anonymous blocks, so
  nested time cannot be separated and no total is calculated.
- The identity has the `DBID`, `DB_UNIQUE_NAME`, instance number and `CON_DBID`:
  a standby shares the `DBID`, and each instance has its own shared pool.
- `q'[...]'` strings are masked. Outside identifiers and strings a number is
  always masked, so the bind variable `:1` becomes `:?`.
- Not verified: 12c, 19c and 21c, a cluster, a standby and a database that is not a
  container.

## Db2

Supported from Db2 for Linux, UNIX and Windows 11.5. The source is
`MON_GET_PKG_CACHE_STMT` for all members. Checked on 11.5.8 and 12.1.5 on 2027-01-01:

- Statements that differ only in literals or comments have the same `STMTID`, so it is the
  identifier.
- DDL and `RUNSTATS` on a table remove the entries that use it, and a `GRANT` removes all
  dynamic entries. `INSERT_TIMESTAMP` is then later than the baseline, which shows that the
  counters started again.
- With `MON_ACT_METRICS` `NONE` executions are counted and their times stay zero. Only
  `NUM_COORD_EXEC_WITH_METRICS` is used, so a mean is never too low, and the other
  executions make the report incomplete.
- Static SQL of procedures has entries of its own, and the `CALL` includes its time, so no
  total is calculated.
- The identity has the host, the instance and the creation time of the schema `SYSIBM`.
- Not verified: several members (pureScale, database partitions).

## SAP HANA

Supported for SAP HANA 2.0. The source is `M_SQL_PLAN_CACHE`. Checked on SAP HANA express
2.00.088 on 2027-01-01:

- `STATEMENT_HASH` differs for each literal. Entries of several users are added up.
- DDL makes HANA prepare a statement again. It keeps the counters and changes
  `LAST_PREPARATION_TIMESTAMP`, which is therefore the start of the counters only while
  `PREPARATION_COUNT` is 1. Otherwise the start is unknown.
- Without `CATALOG READ` the view returns only the statements of the user, without an error.
- SQL of procedures has entries of its own, and the `CALL` includes its time, so no total is
  calculated.
- The identity has the system ID, the host and the creation time of the schema `SYS`, which
  stay the same after a restart.
- Not verified: several hosts, and HANA Cloud, whose dialect returns no reader.

## openGauss

Supported from openGauss 5.0, in every compatibility mode. The source is `dbe_perf.statement`,
not `pg_stat_statements`. Checked on 5.0.0, 6.0.0 and 7.0.0-RC3 on 2027-01-01:

- The view has no database column, so a report covers the server. `unique_sql_id` differs for
  tables of the same name in two databases.
- At `instr_unique_sql_count` entries new statements are left out without a trace. 5.0.0 stopped
  at 99 and 6.0.0 at 100 entries with the default of 100, so one entry less already counts as full.
- With `enable_resource_track` off or a count of 0 the view is empty, which is an error and not
  an idle server.
- Literals of queries are replaced by the server, but those of utility statements such as
  `PREPARE`, `DO` and `CREATE FUNCTION` remain. Every text is masked again. The database of a text is unknown,
  so one `B` database on the server makes the rules stricter for all texts.
- DDL keeps the counters. Only the start of the server is known as a reset.
- Executions of prepared statements of JDBC are counted. An SQL `EXECUTE` was not.
- Not verified: a standby and a cluster. Each server has its own statistics.

## H2

Supported from H2 2.0. The source is `INFORMATION_SCHEMA.QUERY_STATISTICS`. Checked on 2.0.206, 2.1.214, 2.2.224,
2.3.232 and 2.5.252 on 2027-01-02:

- The setting `QUERY_STATISTICS` cannot be read. The queries of the reader itself are recorded, so an empty view
  means that the statistics are off.
- An entry is one exact SQL text. The reader adds the texts up by the fingerprint of the masked text.
- The limit of entries cannot be read either, so 100 entries, the default limit, count as possibly full.
- The masker does not know `//` comments. A quote in one could hide where a literal begins, so a text with such
  a comment is not maskable.

## Masking SQL text

Literals can remain in every source. Query Store keeps the text as the user sent
it. PostgreSQL normalizes constants, but its documentation says that constants
can still appear when many entries are evicted, and before PostgreSQL 17 it
describes utility commands as compared by their exact text.

The existing `SqlTokenizer.maskStringLiterals` is not sufficient: it is meant
for statement checks, replaces only quoted text and leaves numbers. A masker in
`sqlapp-core` shares the quoting rules of the dialect tokenizers and:

- replaces string, binary and numeric literals with `?`;
- removes comments, which can carry values and trace identifiers;
- keeps identifiers and parameter names.

Every numeric literal is replaced, also where it is part of the structure, as in
`ORDER BY 1`, `LIMIT 100` or `CASE WHEN status = 1`. Deciding which numbers are
harmless would need a full parser, so the loss of detail is accepted.

The text is withheld, and only the identifier is shown, whenever masking is not
certain: an unclosed quote or comment, or a backslash in an ordinary PostgreSQL
string, whose meaning depends on `standard_conforming_strings`. On SQL Server,
text in double quotes is masked unless the settings recorded for the statement
prove that `QUOTED_IDENTIFIER` was on.

Masking removes literals, not names. A report still shows table and column
names, and must be handled like a schema document.

The **text fingerprint** is the SHA-256 of the masked text after these steps:
white space is collapsed, PostgreSQL parameters such as `$1` become `?`, and a
list that holds only `?` becomes one `?`. It is calculated from masked text
only, so a literal cannot be guessed from it.

## Schema context

`schemaFile` adds the row counts, indexes and partition keys of the tables that a
statement uses.

- **The source is a Schema XML, not the database.** The report stays one query,
  needs no further privileges and does not add metadata queries to the statistics
  that it reads. Without the setting nothing changes.
- **Names come from the masked text.** `SqlTableNames` reads the table positions
  (`FROM`, `JOIN`, `INTO`, `UPDATE`, `USING`, ...) and not the whole grammar. It leaves out
  common table expressions, functions, parameters and Oracle database links.
- **Nothing is guessed.** A name that is not in the file is listed as not found. A
  name without a schema that several schemas have is resolved only by the
  schema that the source records: the parsing schema of Oracle, the schema of the
  module on SQL Server, and the selected database of MySQL and MariaDB. Otherwise
  all candidates are listed.
- **Synonyms are followed**, also from one to the next. A public synonym of Oracle
  comes after the objects of the parsing schema and before those of other schemas.
  A synonym of a remote table, or of a table that the file does not have, is not
  found, with the name of its target.
- **Views are expanded** with `SqlTableNames` on their masked definition. A name without a
  schema is one of the schema of the view, except on PostgreSQL, which leaves out
  the schema by the search path of the export. The tables belong to the view
  (`baseTables`), not to the statement, whose own names stay as written. They are
  `null` when the file has no readable definition, which is not the same as none.
- The report gives no advice such as a missing index. That needs the plan.

The accuracy was measured on 2026-12-27 with view definitions of the databases
themselves, against the dependencies that they record:

| Definitions | Views | Tables found | Tables missed | Wrong names |
|---|---|---|---|---|
| PostgreSQL 16, system views | 140 | 324 | 0 | 0 |
| MySQL 8.4, `sys` schema | 100 | 157 | 0 | 0 |
| Oracle 18c, a quarter of the views of `SYS` | 1624 | 3956 | 0 | 2 |

One more view of PostgreSQL could not be masked. Dependencies that are not in
the text as a table, such as those of a called function or a package, are not
counted as missed. In the text of Oracle, the internal `NO_ROOT_SW_FOR_LOCAL (...)` was
read like `CONTAINERS (...)`. The wrong names of Oracle are `DUAL` and an internal
`X$` table. These definitions are queries only; other statements and the syntax of SQL Server
are covered by the cases of `SqlTableNamesTest`.

## Comparison

`baselineReportFile` names an earlier JSON report, and the current
report then contains the comparison.

| Setting | Default | Meaning |
|---|---|---|
| `baselineReportFile` | none | Earlier JSON report. |
| `regressionRatio` | `1.5` | Mean time, current divided by baseline. |
| `regressionMinExecutions` | `10` | Executions required on both sides. |
| `regressionMinTotalTime` | `PT1S` | Total time required in the current period. |
| `failOnRegression` | `false` | Fail after the reports are written. |

A statement is a regression when it reaches all three thresholds; a value equal
to a threshold reaches it (`>=`). A baseline mean of zero has no ratio, and the
statement is `NOT_COMPARABLE`.

The defaults suit frequent statements and suppress noise. A batch statement that
runs once a day and slows from 30 to 120 seconds stays below
`regressionMinExecutions`. A statement that reaches `regressionRatio` but not the
other two thresholds is therefore listed separately as `BELOW_MINIMUM` and does
not fail the task. Lower `regressionMinExecutions` to treat such statements as
regressions.

Both periods and their lengths are shown side by side. The two minimum values are
absolute, so they have a different effect when one report covers 24 hours and the
other one hour; a warning is shown when one period is more than twice as long as
the other.

The comparison is an error when the product, `source` or `aggregation` differs, or
when the baseline has an unsupported format version. It is also an error when an
output file is the baseline file: the next run would compare against the values
that regressed.

An incomplete database identity is never read as "another database". For
cumulative sources the comparison is an error, unless the known parts or the
major versions show that the databases differ, because values that needed a
subtraction would hide a regression. For sources with intervals, overlapping
periods are an error in the same case.

For sources with intervals, two reports of the same database must not count the
same executions twice. The current period then starts with the first interval
that starts at or after the end of the baseline, and the report records that
start. Periods that only touch do not overlap. This keeps a daily job working
when it starts a few seconds earlier than the day before. The comparison is an
error when no interval is left.

### Matching statements

1. By identifier, when both reports are from the same database and the same major
   version. A statement of an unresolved module is not matched by identifier.
   PostgreSQL does not promise a stable `queryid` across major versions,
   and until PostgreSQL 17 a table that is dropped and created again also changes
   it. No stability of `query_hash` across versions is documented.
2. Otherwise by text fingerprint, when it is unique on both sides. The result is
   marked `MATCHED_BY_TEXT`.

A statement without a match is `ONLY_IN_BASELINE` or `ONLY_IN_CURRENT`. It is
never called new or removed when a report is incomplete or truncated, and it is
never a regression.

### Cumulative sources

PostgreSQL, MySQL, MariaDB, Oracle, Db2, SAP HANA, openGauss and H2 values grow from the last reset, so two reports of the same database
overlap. The current period is found for each statement:

| Case | Current period |
|---|---|
| No reset since the baseline | Current values minus baseline values |
| `stats_reset`, or `stats_since` (MySQL and MariaDB: `FIRST_SEEN`, Oracle: `LAST_LOAD_TIME`, Db2: `INSERT_TIMESTAMP`, SAP HANA: `LAST_PREPARATION_TIMESTAMP`) of the entry, is later than the baseline | Current values as they are |
| Not known (PostgreSQL 13 and earlier, Oracle, Db2, SAP HANA, openGauss and H2) and no value decreased | Current values minus baseline values, marked as an estimate |
| Not known, and a value decreased | `NOT_COMPARABLE` |

Each compared statement records `resetOccurred` and the real start of its current
period (`stats_reset`, `stats_since`, `FIRST_SEEN` or `LAST_LOAD_TIME`), and both are shown. A report taken soon
after a reset covers a short period, and its values are a small sample.

On PostgreSQL 14 to 16 an evicted entry can start again without a trace of its
own. When `dealloc` increased since the baseline, differences are marked as
estimates, and a decreased value is `NOT_COMPARABLE`. Two different databases,
for example before and after a major upgrade, are compared without subtraction.
Maximum times cannot be subtracted and are not compared.

A mean time also changes with data volume, caching and load. The report states
what changed and does not name a cause.

## Modules

| Module | Changes |
|---|---|
| `sqlapp-core` | Package `dev.sqlapp.data.db.slowquery`: report model, reader interface, comparison without JDBC, masker; `Dialect.createSlowQueryReader()`, `null` when not supported |
| `sqlapp-core-postgres`, `sqlapp-core-sqlserver`, `sqlapp-core-mysql`, `sqlapp-core-oracle`, `sqlapp-core-db2`, `sqlapp-core-saphana`, `sqlapp-core-opengauss` | Readers and SQL for each version |
| `sqlapp-command` | `ReportSlowQueriesCommand`, JSON and HTML output |
| `sqlapp-gradle-plugin` | `ReportSlowQueriesTask`, exposing properties only |

No module dependency is added and no existing behavior changes.
`PostgresMonitoringBuilder.statementStatistics()` stays as it is: it returns WAL
and parallel worker columns of PostgreSQL 18. Statistics are read with one query
for the whole set, never one query for each statement.

## Phases

1. Reports for PostgreSQL and SQL Server.
2. Comparison with a baseline, and `failOnRegression`.
3. More databases:
   - MySQL: implemented, see [MySQL](#mysql).
   - MariaDB: implemented, see [MariaDB](#mariadb).
   - Oracle: implemented, see [Oracle](#oracle).
   - Db2: implemented, see [Db2](#db2).
   - SAP HANA: implemented, see [SAP HANA](#sap-hana).
   - openGauss: implemented, see [openGauss](#opengauss).
   - H2: implemented, see [H2](#h2).
4. Schema context: implemented, see [Schema context](#schema-context).

This work is planned after the `statistics` section of
[database maintenance](maintenance.md#statistics-maintenance): outdated
statistics are a common cause of slow statements.

## Tests

- Unit tests without a database: masking (quotes, nested comments, numbers next
  to identifiers, Unicode and binary literals, unclosed text), fingerprints,
  every row of the comparison tables, values equal to a threshold, a baseline
  mean of zero, touching and overlapping periods, `null` values and escaping in
  HTML.
- A test that no literal of a prepared set appears in any output, including
  error messages and logs.
- Docker, PostgreSQL 12, 13, 14, 17 and 18: columns, an extension in a schema
  other than `public`, an old extension version, a login without
  `pg_read_all_stats`, reset, eviction, missing extension and missing preload.
- Docker, SQL Server 2017, 2019, 2022 and 2025: weighted means, aborted
  executions, Query Store `OFF` and `READ_ONLY`, unparameterized statements,
  a module that is dropped and created again, and logins with each documented privilege.
- Docker, MySQL 5.7, 8.0, 8.4 and 9: scope of one database, failed executions,
  truncation, a full digest table, disabled collection, server-side prepared
  statements and a login without the privilege.
- Docker, MariaDB 10.5, 11.4 and 11.8: the same.
- Docker, Oracle 18c XE and 23ai Free: grouping of literals, subtraction, a counter
  restarted by DDL, statements of `SYS`, a login without the privileges, and a
  statement that is only in `V$SQLSTATS`, simulated by a view that hides its cursor.
- Docker, Db2 11.5.8 and 12.1.5: grouping of literals, subtraction, a counter restarted by
  DDL, a login without and with the documented privileges, and executions without metrics.
- Docker, SAP HANA express 2.00.088: separate literals, a login without `CATALOG READ`,
  subtraction across DDL, a cleared plan cache and disabled statistics.
- Docker, openGauss 5.0.0, 6.0.0 and 7.0.0-RC3: databases of the modes `PG`, `A`, `B` (not on 5.0.0,
  whose image has no dolphin) and `C`,
  JDBC prepared statements, subtraction across DDL, a login without `MONADMIN`, full and
  disabled statistics.
- Docker, PostgreSQL 17, MySQL 8.4, MariaDB 11.4, SQL Server 2022 and Oracle 23ai Free: a Schema
  XML of `exportSchemaXml` with the statement of the same database, with row
  counts, indexes and a partitioned table.
- Azure SQL needs an authorized external database. It stays unverified until
  then, and the compatibility matrix must say so.

## Open questions

- How rows of secondary replicas (`replica_group_id`, SQL Server 2022 and later)
  are separated from those of the primary.
- Whether the comparison should also write SARIF. A slow statement has no source
  file, while the existing reports point to a Schema XML file.
- Whether SQL Server should also compare two windows of one database without a
  baseline file, since Query Store keeps the history.
- The default thresholds after the first real use.

## Sources

Read on 2026-12-26:

- PostgreSQL `pg_stat_statements`:
  [10](https://www.postgresql.org/docs/10/pgstatstatements.html),
  [11](https://www.postgresql.org/docs/11/pgstatstatements.html),
  [12](https://www.postgresql.org/docs/12/pgstatstatements.html),
  [13](https://www.postgresql.org/docs/13/pgstatstatements.html),
  [14](https://www.postgresql.org/docs/14/pgstatstatements.html),
  [15](https://www.postgresql.org/docs/15/pgstatstatements.html),
  [16](https://www.postgresql.org/docs/16/pgstatstatements.html),
  [17](https://www.postgresql.org/docs/17/pgstatstatements.html) and
  [18](https://www.postgresql.org/docs/18/pgstatstatements.html)
  (including confirmation that `pg_stat_statements` records only successfully
  completed statements, not failed or aborted executions)
- SQL Server:
  [Query Store](https://learn.microsoft.com/en-us/sql/relational-databases/performance/monitoring-performance-by-using-the-query-store),
  [runtime statistics](https://learn.microsoft.com/en-us/sql/relational-databases/system-catalog-views/sys-query-store-runtime-stats-transact-sql),
  [queries](https://learn.microsoft.com/en-us/sql/relational-databases/system-catalog-views/sys-query-store-query-transact-sql),
  [query text](https://learn.microsoft.com/en-us/sql/relational-databases/system-catalog-views/sys-query-store-query-text-transact-sql) and
  [options](https://learn.microsoft.com/en-us/sql/relational-databases/system-catalog-views/sys-database-query-store-options-transact-sql)
- MySQL 8.4:
  [statement summary tables](https://dev.mysql.com/doc/refman/8.4/en/performance-schema-statement-summary-tables.html) and
  [statement digests](https://dev.mysql.com/doc/refman/8.4/en/performance-schema-statement-digests.html).
  What they leave open was checked on the servers named in [MySQL](#mysql).
- Oracle 19c:
  [`V$SQLSTATS`](https://docs.oracle.com/en/database/oracle/oracle-database/19/refrn/V-SQLSTATS.html),
  [`V$SQLAREA`](https://docs.oracle.com/en/database/oracle/oracle-database/19/refrn/V-SQLAREA.html) and
  [licensing](https://docs.oracle.com/en/database/oracle/oracle-database/19/dblic/Licensing-Information.html).
  They do not describe when counters start again, which was checked on the servers
  named in [Oracle](#oracle).
