# Statistics maintenance

Statistics maintenance finds the optimizer statistics that are out of date and
updates only those. It is the `statistics` section of the maintenance policy
file and runs with the other kinds of maintenance in `planMaintenance` and
`applyMaintenance`. See [partition maintenance](partition-maintenance.md) for
the tasks, run records and approved plans that all kinds share. An apply of
several kinds updates statistics after [indexes](index-maintenance.md) and
measures them at that point, so statistics that an index rebuild has just
updated are not updated twice.

Supported databases: SQL Server 2008 R2 SP2, 2012 SP1 and later, Azure SQL
Database, Azure SQL Managed Instance, and
[PostgreSQL 10 and later](#postgresql), AlloyDB 15 to 17, EDB Postgres
Advanced Server 14 to 17, [Oracle 18c and later](#oracle) and
[Db2 LUW 11.5 and later](#db2). Every other database, including other products built
on PostgreSQL, is reported as `UNSUPPORTED`. The design is in
[database maintenance](../development/maintenance.md#statistics-maintenance).

## Minimal example

```yaml
# maintenance.yaml
statistics:
  - id: all-statistics
```

```groovy
tasks.named('planMaintenance') {
    dataSource { url = 'jdbc:sqlserver://localhost;databaseName=app' }
    policyFile = file('maintenance.yaml')
    outputFile = layout.buildDirectory.file('maintenance/plan.json')
}

tasks.named('applyMaintenance') {
    dataSource { url = 'jdbc:sqlserver://localhost;databaseName=app' }
    policyFile = file('maintenance.yaml')
}
```

The policy covers every user table. No entry in `allowedOperations` is needed.
Statistics are updated when one of these is true:

- they were never updated and the table has rows, or the database does not know
  whether it has rows;
- at least `minModifications` rows were modified since the last update, and at
  least `modificationRatio` of the rows the table had then, or the database knows
  only that the rows were replaced, not how many;
- `maxAge` is set and the last update is at least that long ago.

## Policy settings

| Setting | Default | Meaning |
|---|---|---|
| `id` | required | Unique in the whole policy file, including the other sections. |
| `enabled` | `true` | `false` skips the policy. |
| `tables` | every user table | `table` or `schema.table`. An unqualified name must resolve to one table. A table may belong to one statistics policy only. |
| `excludeTables` | none | Names to leave out, with `*` as a wildcard: `dbo.staging_*`, `*_archive`. A pattern that matches nothing gives a warning. |
| `minModifications` | `1000` | Fewer modified rows never cause an update. 1 or more. |
| `modificationRatio` | `0.10` | Part of the rows that must be modified, from `0` to `1`; `0.10` is 10%. A large table can need a lower value. |
| `maxAge` | not used | Updates statistics of this age even when nothing was modified, such as `P7D`. For a run that is scheduled weekly use a little less, such as `P6DT12H`. |
| `sample` | `DEFAULT` | `DEFAULT`: no option, so the server decides, including a persisted sample percentage. `FULLSCAN`: every row. `RESAMPLE`: the rate of the last update. A whole number from `1` to `100`: that percentage. |
| `statementTimeout` | `PT1H` | Longest time of one statement, `PT1S` to `P1D`. |

Every error names its place, such as `statistics[0].maxAge`, and the file is
refused as a whole.

The exclusions, permissions and statements below are those of SQL Server; see
[PostgreSQL](#postgresql), [Oracle](#oracle) and [Db2](#db2) for their own.

Automatic updates that were switched off stay off: statistics with
`NORECOMPUTE` are updated with `NORECOMPUTE`. Without it, SQL Server would turn
automatic updates on again.

These statistics are not maintained, and each one is reported as `EXCLUDED`
with the reason:

- statistics of a columnstore index, which the server cannot update, and of
  disabled and hypothetical indexes;
- every statistics object of an external table, a memory-optimized table or a
  table whose clustered index is disabled;
- incremental statistics, and temporary statistics of a readable secondary.

Missing statistics are not created. Filtered statistics whose filter matches no
row stay without data after an update, so every run updates them again.

## Permissions

The user needs `SELECT` on the columns of the statistics to plan, and `ALTER`
on the tables to apply. SQL Server returns nothing, rather than an error, for
statistics that the user may not read. sqlapp reports them as `NOT_MEASURED`
and the plan as `VALIDATION_FAILED`.

## Planning

`planMaintenance` writes the `statistics` section of the plan: for each policy
the status, the tables and the issues, and for each statistics object the rows,
the modifications, the last update, the action (`NONE`, `UPDATE`, `EXCLUDED` or
`INVALID`) and the rule that decided. One statement reads the statistics of up
to 1000 tables.

The task fails after writing the plan when a policy is `UNSUPPORTED` or
`VALIDATION_FAILED`, unless `failOnProblems = false`.

## Applying

`applyMaintenance` measures the statistics of all tables. For each table that
has statistics to update, it then:

1. takes the run lock of the table, which the other kinds of maintenance share;
2. checks the `ALTER` permission, measures the table again and decides again;
3. with `approvedPlanFile`, leaves out an update that is not in the plan;
4. records the start, then runs one `UPDATE STATISTICS` for each statistics
   object, with the `statementTimeout` of the policy.

Tables without statistics to update are not locked. No update starts after
`maxDuration`. `UPDATE STATISTICS` causes the queries on the table to be
compiled again.

| Status | Fails the task | Meaning |
|---|---|---|
| `APPLIED` | No | The statistics were updated. |
| `NO_CHANGE` | No | The statistics are up to date. |
| `EXCLUDED` | No | The statistics are not maintained; see the reason. |
| `NOT_APPROVED` | No | The policy or the update is not in the approved plan, or `sample` was changed after the approval. |
| `DEFERRED_CONCURRENT` | No | Another run holds the lock of the table. |
| `DEFERRED_BUDGET` | No | `maxDuration` is used up. |
| `UNSUPPORTED` | No | The database or its version has no statistics maintenance. |
| `VALIDATION_FAILED` | Yes | The policy has errors, or the statistics cannot be read. |
| `NOT_APPLIED` | Yes | A check failed: read-only database, permissions or another database than the approved plan's. |
| `FAILED` | Yes | The statement failed. The other statistics and tables still run. |

## Run records

Statistics maintenance writes into the run directory of the apply, next to the
records of the other kinds:

```text
maintenance/runs/20270101T030000Z-<run id>/
  run.json                      # the run; its statistics section has every result
  statistics-<object id>.json   # one table: STARTED with the decisions, then the results
```

Only a table with statistics to update has a file of its own.

## PostgreSQL {#postgresql}

`ANALYZE` updates all statistics of a table together, so each plan item is a
table, such as `app.orders`. It counts the rows modified since the last
`ANALYZE`, manual or by autovacuum. Autovacuum already analyzes busy tables;
this section is for what it does not cover:

- **Partitioned tables.** Autovacuum analyzes partitions but never the
  partitioned table itself, whose statistics the planner needs for queries over
  several partitions. From PostgreSQL 14 it is an item of its own, next to its
  partitions. Before 14 the server does not record when it was analyzed: it is
  `EXCLUDED`, and only its partitions are maintained.
- Tables with `autovacuum_enabled = off`, and tables without statistics after a
  restore or an upgrade.

The modifications of a partitioned table are estimated: the change in the number
of rows since its last `ANALYZE`, plus the modifications that its partitions
still count. Updates in a partition that autovacuum has analyzed since, or a new
partition that replaces an old one of the same size, are not seen. Set `maxAge`
to cover them.

`ANALYZE` of a partitioned table also analyzes all its partitions. Those that
were stale too are `APPLIED` with the message `covered by the statement of ...`
and have no statement of their own.

- **`sample`** must be `DEFAULT`. `ANALYZE` has no sampling option; set the
  statistics target with `default_statistics_target` or
  `ALTER TABLE ... SET STATISTICS` instead. Another value is `VALIDATION_FAILED`.
- **Permissions.** Every user can plan. To apply, the user must own the table and
  its partitions or the database, or from PostgreSQL 17 have `MAINTAIN` on them.
  `ANALYZE` only warns without permission, so sqlapp checks first and reports
  `NOT_APPLIED`.
- Foreign tables, materialized views and temporary tables are not maintained.
- After `pg_stat_reset()` or a crash of the server, PostgreSQL no longer knows
  when tables were analyzed, and the next run analyzes every table with rows.

AlloyDB and EDB Postgres Advanced Server work the same. Their own tables, in the
schema `google_ml` of AlloyDB and `sys` of EDB, are left out.

## Oracle {#oracle}

`DBMS_STATS.GATHER_TABLE_STATS` gathers the statistics of a table, its columns
and its indexes together, so each plan item is a table, such as `APP.ORDERS`, or
a partition, such as `APP.ORDERS.P2027`. The modifications are those that Oracle
itself counts since the last gathering. The nightly task of Oracle already
gathers stale statistics; this section is for a database where that task is off
or too late, for example right after a large load.

- **Partitioned tables.** When the whole table is stale, one statement gathers the
  table and its partitions; those that were stale too are `APPLIED` with the message
  `covered by the statement of ...`. When only a partition is stale, only that
  partition is gathered, and the statistics of the whole table stay as they are.
  Subpartitions are not items of their own.
- **Preferences** of `DBMS_STATS.SET_TABLE_PREFS`, such as `METHOD_OPT` and
  `INCREMENTAL`, stay in force. With the `GRANULARITY` preference `GLOBAL` the
  partitions are `EXCLUDED`; with `PARTITION` or `SUBPARTITION` the table itself is.
- **`sample`**: `DEFAULT` keeps the preference of the table, which is
  `AUTO_SAMPLE_SIZE` unless changed. `FULLSCAN` and a percentage set
  `estimate_percent`, with which Oracle cannot use its faster automatic method.
  `RESAMPLE` is `VALIDATION_FAILED`.
- **Excluded**: locked statistics and external tables. Temporary tables are not
  maintained.
- **Permissions to plan.** The owner can plan their own tables. Oracle hides the
  counts of other users' tables without an error, so for those the user needs
  `SELECT` on `SYS.DBA_TAB_MODIFICATIONS`, for example through
  `SELECT_CATALOG_ROLE`. Without it they are `NOT_MEASURED` and the plan is
  `VALIDATION_FAILED`; use `tables` to choose only your own.
- **Permissions to apply.** The user must own the table or have `ANALYZE ANY`, from
  23ai also when it is granted on the schema only.
- A partition that was dropped or exchanged does not count as a modification of the
  table. Set `maxAge` to cover this.

## Db2 {#db2}

`RUNSTATS` collects the statistics of a table, all its data partitions and its
indexes together, so each plan item is a table, such as `APP.ORDERS`. The
modifications are those that Db2 itself counts since the last `RUNSTATS`
(`STATS_ROWS_MODIFIED` of `MON_GET_TABLE`). Automatic `RUNSTATS` uses the same
count; this section is for a database where it is off or too late, for example
right after a large load.

- **Reading the tables.** After the database is activated, Db2 shows the count of a
  table only when the table has been read or changed. sqlapp therefore opens the other
  tables with a query on a minimal sample, a few pages for each data partition. This
  is one short statement for each such table, so the first plan after an activation
  takes longer. Activate the database with `ACTIVATE DATABASE`, so that it does not
  stop with the last connection.
- **The count is approximate after a deactivation**: Db2 keeps it, but a little lower,
  such as 4748 for 5000.
- **Replaced rows.** After `TRUNCATE` or `LOAD ... REPLACE` Db2 knows only that the
  rows were replaced. The statistics are then updated whatever the thresholds are, and
  `modifications` is `null` in the plan.
- **`sample`**: `DEFAULT` uses the statistics profile of the table when it has one
  (`USE PROFILE`), otherwise `WITH DISTRIBUTION AND SAMPLED DETAILED INDEXES ALL`.
  `FULLSCAN` and a percentage (`TABLESAMPLE BERNOULLI`) always use the latter, because
  Db2 accepts no option together with a profile. `RESAMPLE` is `VALIDATION_FAILED`.
- **Excluded**: external tables. Materialized query tables, statistical views and
  temporary tables are not maintained.
- **Permissions to plan.** The user needs `EXECUTE` on the function
  `SYSPROC.MON_GET_TABLE`, and `SELECT` on the tables that must be opened. Without
  them the tables are `NOT_MEASURED` and the plan is `VALIDATION_FAILED`.
- **Permissions to apply.** `CONTROL` on the table, or an authority such as `SQLADM`.
  Db2 itself checks this, so a missing permission is `FAILED`.

## Verification

Db2 was tested on 2027-01-02 with Db2 LUW 11.5.8 and 12.1.5 in containers: stale and
up-to-date statistics, an empty table, data partitions, multidimensional clustering and
column-organized tables, an external table, a restart of the instance, `TRUNCATE`, a
statistics profile, a percentage, the approved plan and missing permissions.
Partitioned database environments, pureScale and HADR were not tested.

Oracle was tested on 2027-01-02 with 18c XE and 26ai Free (23.26.4) in
containers: stale, up-to-date,
deleted and locked statistics, an empty table, an index-organized table with
overflow, partitions, subpartitions, a locked partition, the `GRANULARITY`
preference, a percentage, the approved plan, missing permissions and, on 26ai,
`ANALYZE ANY` granted on the schema only. Versions 19c and 21c were not tested, nor
were external tables.

PostgreSQL was tested on 2027-01-01 with versions 10, 13, 14, 17 and 18 in
containers: stale, up-to-date, never analyzed and empty tables, partitioned
tables with two levels, the approved plan, missing permissions and `MAINTAIN`.
AlloyDB Omni 15.17, 16.8 and 17.9 and EDB Postgres Advanced Server 14.18, 15.13,
16.9 and 17.5 were tested on 2027-01-02 with the owner of the application tables:
stale and up-to-date tables and a partitioned table. Managed Google Cloud AlloyDB
was not tested.

SQL Server was tested on 2027-01-01 with SQL Server 2017, 2022 and 2025 in containers: stale,
up-to-date and never updated statistics, `NORECOMPUTE`, exclusion of columnstore,
incremental and disabled-index statistics, the approved plan, the run lock,
missing permissions, and index rebuilds followed by statistics in one run.
Not run on a server: versions before 2017 and Azure SQL, whose version checks
have unit tests only, and the exclusion of external tables, memory-optimized
tables, temporary statistics and hypothetical indexes.

## Java and command APIs

`PlanMaintenanceCommand` and `ApplyMaintenanceCommand` run the `statistics`
section; their `getStatisticsResults()` and `getStatisticsResult()` return the
detailed results. Below the commands, `StatisticsMaintenance.plan` plans
policies on a connection, `StatisticsPlanner.decide` decides for one measured
statistics object without database access, and `StatisticsApplier.apply`
applies. A dialect provides `Dialect.createStatisticsMaintenanceSupport()`. To
update the statistics of one SQL Server table without a policy, use
[`SqlType.ANALYZE`](../../sqlapp-core-sqlserver/README.md#table-statistics).
