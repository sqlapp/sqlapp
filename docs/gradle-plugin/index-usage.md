# Index usage report

`reportIndexUsage` reads the index definitions and usage counters of a live
database and lists indexes that may not be needed. It changes nothing, writes no
statement that drops an index, and never fails the build because of a candidate.

| Kind | Meaning | Certainty |
|---|---|---|
| `DUPLICATE` | Another index has the same definition | Certain from the catalog |
| `REDUNDANT` | Another index starts with the same keys and stores at least the same columns, for example `(a)` beside `(a, b)` | A hint: the shorter index is smaller and can be faster |
| `UNUSED` | No read was counted in the observed period | A hint: see [What the counters do not show](#what-the-counters-do-not-show) |

Supported databases:

- **PostgreSQL 10 and later.** Products built on PostgreSQL, such as Aurora,
  AlloyDB, EDB and YugabyteDB, are not supported.
- **CockroachDB 24.3 and later.** Tested on v24.3.39 and v25.4.24. Reads index
  definitions and node-local read counters from `crdb_internal.table_indexes`,
  `pg_catalog.pg_attribute`, `pg_catalog.pg_index` and `crdb_internal.index_usage_statistics`.
  Key columns retain their index order and direction; STORING columns are reported separately.
  Per-index write counts, index byte sizes and counter reset timestamps are not
  exposed and remain unknown.
- **SQL Server 2016 and later and Azure SQL.** Tested on SQL Server 2017 and 2022;
  not tested on SQL Server 2016 or Azure SQL.
- **MySQL 5.7 and later.** Tested on MySQL 5.7, 8.0, 8.4 and 9. Aurora MySQL
  and OceanBase are not supported.
- **MariaDB 10.5 and later.** Tested on MariaDB 10.5, 11.4 and 11.8. The performance
  schema is off by default; without it only duplicate and redundant indexes are
  reported. To count reads, start the server with `performance_schema=ON`.
- **TiDB 7.5 and later (7.x and 8.x).** Tested on v7.5.6 and v8.5.4. On TiDB 7.5 only
  duplicate and redundant indexes are reported. From TiDB 8.0,
  `information_schema.CLUSTER_TIDB_INDEX_USAGE` provides cluster-wide read counts and
  last access times. Per-index sizes and write counts are not available and remain unknown.
- **Oracle Database 12.2 and later.** Tested on 18c XE and 23ai Free. By default the
  server tracks only a sample of the executions, so the report calls no index unused;
  see [What the counters do not show](#what-the-counters-do-not-show). On 12.1, which
  is not tested, only redundant indexes can be reported. No view that needs the
  Diagnostics Pack is read.

On any other database the task fails. The design is described in the
[index usage report specification](../development/index-usage-report-design.md).
Indexes that are invalid, disabled, unusable, invisible or ignored are not analyzed; see the
[database health check](database-health.md).

## Minimal example

```groovy
reportIndexUsage {
    dataSource {
        jdbcUrl = providers.environmentVariable('SQLAPP_JDBC_URL')
        username = providers.environmentVariable('SQLAPP_DB_USER')
        password = providers.environmentVariable('SQLAPP_DB_PASSWORD')
    }
    markdownReportFile = layout.buildDirectory.file('reports/index-usage.md')
}
```

Only `dataSource` is required. The console shows a summary and the 20 largest
candidates. The reports never contain the connection URL or the user.

## Settings

| Setting | Default | Meaning |
|---|---|---|
| `schemas` | every user schema | Schema names or `*` patterns; on MySQL and MariaDB the names of databases, by default all of the server |
| `excludeObjects` | none | Names or `*` patterns of `schema.table` or `schema.table.index` |
| `minObservationPeriod` | `P30D` | ISO-8601 period that the counters must cover before an index is called unused |
| `statementTimeout` | `PT60S` | ISO-8601 timeout of each catalog query |
| `reportFile`, `markdownReportFile` | none | JSON and Markdown report |

Names are compared exactly, including case. An excluded index is not reported, but
it can still be the reason why another one is redundant.

## Reading the report

- Candidates are ordered by size, the largest first.
- `Covered by` names the index to keep. It is never a duplicate or redundant
  candidate itself, and an index that is read is never called redundant because of
  one that is not.
- `Writes` counts the changes of the index on SQL Server. PostgreSQL, MySQL
  and MariaDB are reported with the changes of the table, so the column is `Table changes` there.
- Primary keys, unique indexes, constraint indexes, clustered indexes and the
  replica identity are never `UNUSED`. They can be `DUPLICATE`; the report then says
  what needs the index.
- On MySQL and MariaDB an index that a foreign key needs is never `UNUSED`, because the server
  refuses to drop the last one. A secondary index on the primary key columns is
  `REDUNDANT`, as in `sys.schema_redundant_indexes`; it can still be faster for a scan
  because it is smaller.
- `Check first` warns when an unused index supports a foreign key or has an
  expression.

## What the counters do not show

- **Period.** Counters restart when a SQL Server instance or a MySQL or MariaDB server
  restarts and after a crash of PostgreSQL. When they cover less than `minObservationPeriod`, or the period is
  not known, no index is called unused. Indexes without a read are then listed as
  not decided.
- **Rare work.** A yearly job is not visible in a period of 30 days. Use a longer
  period when you have such jobs.
- **Other servers.** Reads on a replica or standby are counted there only. Run the
  report on each of them.
- **Samples of Oracle Database.** By default (`INDEX_STATS_COLLECTION_TYPE` 1 in
  `V$INDEX_USAGE_INFO`) an index can be in use without any record; in a test 103
  executions left none. Indexes without a read are then listed as not decided. The
  report calls them unused only when every execution is tracked. That setting is an
  undocumented parameter of Oracle; ask Oracle Support before you change it.
- **New indexes.** Only Oracle Database records when an index was created, and a younger
  one is left undecided. On SQL Server,
  MySQL and MariaDB an index of a table younger than the period is left undecided. On
  MySQL and MariaDB a change such as `CREATE INDEX` clears the counters of the whole table and renews its
  creation time, so all indexes of the table are left undecided again.
- **Cleared counters of MySQL and MariaDB.** `RENAME TABLE`, truncating the performance schema and
  switching it on at run time leave no trace. MySQL 5.7 and MariaDB also do not
  count a lookup that finds no row.
- **`FULLTEXT` and `VECTOR` indexes of MySQL and MariaDB.** Their searches are not counted, so they are never
  called unused.
- **Hints.** An index named in a query hint is needed even without reads.

## Privileges

- **PostgreSQL:** none beyond connecting to the database.
- **SQL Server:** `VIEW DEFINITION` on the database; without it indexes can be
  missing, and the report says so. The counters need `VIEW SERVER STATE`, from SQL
  Server 2022 `VIEW SERVER PERFORMANCE STATE`; without it duplicates and redundant
  indexes are still reported.
- **Oracle Database:** the role `SELECT_CATALOG_ROLE` or `SELECT ANY DICTIONARY`.
  Without it the report contains only redundant indexes of tables that the user can
  access, without sizes, and says so.
- **MySQL and MariaDB:** `SELECT` on the databases to check. Without `SELECT` on `*.*` the report
  says that indexes can be missing; a privilege that comes from a role is not
  recognized. The counters need `SELECT` on `performance_schema.*` and the sizes
  `SELECT` on `mysql.innodb_index_stats`; without them the rest is still reported.
- **TiDB:** `SELECT` on the databases to check. Without `SELECT` on `*.*` the report
  says that indexes can be missing. On TiDB 8.0 and later, reading usage counters
  needs privileges on `information_schema.CLUSTER_TIDB_INDEX_USAGE` (and
  `information_schema.CLUSTER_INFO` for cluster node start times); without them
  duplicate and redundant indexes are still reported.
