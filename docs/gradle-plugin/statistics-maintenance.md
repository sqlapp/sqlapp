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
Database and Azure SQL Managed Instance. Every other database is reported as
`UNSUPPORTED`. The design is in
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

- they were never updated and the table has rows;
- at least `minModifications` rows were modified since the last update, and at
  least `modificationRatio` of the rows the table had then;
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

## Verification

Tested on 2027-01-01 with SQL Server 2017, 2022 and 2025 in containers: stale,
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
update the statistics of one table without a policy, use
[`SqlType.ANALYZE`](../../sqlapp-core-sqlserver/README.md#table-statistics).
