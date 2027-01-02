# Maintain partitions and delete expired rows

Create date partitions ahead of time, retire expired ones, and delete expired rows in small
batches. Follow the safety rules in [SKILL.md](../SKILL.md).

```text
maintenance.yaml -> planMaintenance (no changes) -> approval -> applyMaintenance -> result
```

**`applyMaintenance` changes the database, and deleted rows and dropped tables cannot be
restored.** The retention period is a decision of the user: never guess it.

## Choose

| Situation | Use |
|---|---|
| The table is partitioned by a date | A policy under **partitions**. Retiring a whole partition is faster than deleting its rows |
| The table is not partitioned, or rows expire by a further condition | A policy under **rowPurge** |
| Explicit InnoDB rebuild on MySQL 5.7+ or MariaDB 10.5+ | An **indexes** policy with explicit tables and strategy REBUILD; no fragmentation estimate. Online failures never escalate locks; offline execution needs INDEX_REBUILD_OFFLINE |
| Indexes are fragmented | A policy under **indexes**: [index maintenance](https://sqlapp.dev/docs/gradle-plugin/index-maintenance.html) |
| Optimizer statistics are out of date (SQL Server, PostgreSQL, AlloyDB, EDB, Oracle, Db2) | A policy under **statistics**; `- id: all-statistics` is enough: [statistics maintenance](https://sqlapp.dev/docs/gradle-plugin/statistics-maintenance.html) |

sqlapp can initialize an **empty** ordinary table into a partitioned table when `partitionBy`
(and optionally `start` and `subpartitionBy`) is configured on supported databases (MySQL,
MariaDB, TiDB 7.5+, OceanBase 4.2+ MySQL, PostgreSQL 11+, YugabyteDB 15+, SQL Server 2016
SP1+, Oracle 18c+, SAP HANA 2.0+, IBM Db2 11.5+, IBM Informix 14.10+), but it never converts
a non-empty table automatically. Supported databases and their limits differ a lot; read the
section of the user's database in the guide first.

## 1. Write the policy

Begin without anything that deletes. The policy file `maintenance.yaml`:

```yaml
partitions:
  - id: events-monthly
    table: public.events
    interval: MONTH
    timeZone: Asia/Tokyo
    ahead: 3
    retention:
      months: 12
rowPurge:
  - id: job-history-90d
    table: public.job_history
    column: created_at
    timeZone: Asia/Tokyo
    retention:
      days: 90
```

- `ahead: 3` keeps the current period and three more. Without `expiry`, expired partitions
  are only reported; without `action`, expired rows are only counted.
- `timeZone` decides where a day or month starts. Ask when it is not clear.
- Row purge needs an index that starts with `column`, and refuses a table that a foreign
  key references. Do not switch these checks off (`requireIndex`, `foreignKeyPolicy`) to
  get past an error; explain it to the user. DuckDB is the exception: it needs
  `requireIndex: false`, as does Phoenix when `column` leads the row key.
- On Microsoft Access, run the purge only when nothing else writes the file.

## 2. Plan

```groovy
['planMaintenance', 'applyMaintenance'].each { name ->
    tasks.named(name) {
        dataSource {
            jdbcUrl = providers.environmentVariable('SQLAPP_JDBC_URL')
            username = providers.environmentVariable('SQLAPP_DB_USER')
            password = providers.environmentVariable('SQLAPP_DB_PASSWORD')
        }
        policyFile = layout.projectDirectory.file('maintenance.yaml')
    }
}
tasks.named('planMaintenance') {
    outputFile = layout.buildDirectory.file('maintenance/plan.json')
}
```

Run `./gradlew planMaintenance`. It writes the plan, then fails when a policy is
`UNSUPPORTED` or `VALIDATION_FAILED`: solve these first. Show the user, for each table:

- the partitions to create, and those to detach, archive or drop;
- for a row purge the cutoff, the condition and the number of rows. The count stops at
  `maxRowsPerRun + 1`; say "more than" when `moreRowsExist` is true;
- the warnings, for example a `DELETE` trigger, or `IN_JVM_RUN_LOCK`, which means that two
  processes must not purge the same table at the same time.

## 3. Allow deletion, only when the user asks for it

Deletion needs a setting in the policy **and** an operation in the task. Add only the
operations that the user has approved:

| Effect | In the policy | In `allowedOperations` |
|---|---|---|
| Detach an expired partition; its rows stay in an ordinary table | `expiry` with `action: DETACH` and a `mode` | `PARTITION_DETACH` |
| Move a detached table to an archive schema | `expiry.archive` | `DETACHED_TABLE_ARCHIVE` |
| **Drop** a detached table with its rows | `expiry.drop` | `DETACHED_TABLE_DROP` |
| **Delete** expired rows | `action: DELETE` | `ROW_DELETE` |

ClickHouse and Vertica have no detach and use `PARTITION_DROP` or `PARTITION_MOVE`.

After each change of the policy, plan again and show the new plan.

## 4. Apply after approval

Copy the approved `plan.json` out of `build` and name the copy. The task plans again and
does nothing for a table that no longer matches it:

```groovy
tasks.named('applyMaintenance') {
    approvedPlanFile = layout.projectDirectory.file('maintenance/approved-plan.json')
    allowedOperations = ['ROW_DELETE'] // only what the user approved
    outputFile = layout.buildDirectory.file('maintenance/result.json')
}
```

Leave `allowedOperations` out when partitions are only created. Run
`./gradlew applyMaintenance`.

## 5. Read the result

A successful build does not mean that everything was done. Read the summary in
`result.json` (`attentionRequired`, `attentionReasons`, `notApproved`) and the status of each
table in the run directory that it names, by default under `maintenance/runs`:

- `NOT_ALLOWED`, `UNSUPPORTED` and `DEFERRED_CONCURRENT` of a row purge do not fail the task,
  but no row was deleted.
- `APPLIED` with `MAX_ROWS_REACHED` or `MAX_DURATION_REACHED` as its `stopReason` means that expired rows are left. A later run
  continues.
- `PARTIAL_FAILED`: the batches before the failure stay deleted.
- `COMMIT_UNCERTAIN` or `NEEDS_REVIEW`: do not run the task again. Check the table and
  report both to the user.

Do not delete the run directory: later runs need its records to archive or drop the
tables that they detached. It must be on storage that is kept between runs.

## Run it on a schedule

A scheduled run has no approved plan, so the policy and `allowedOperations` are the only
limits. Let the user decide that, and set up the schedule only when they ask. Leave
`approvedPlanFile` out: an old plan no longer matches when the next period starts.
The guide has an example for [cron](https://sqlapp.dev/docs/gradle-plugin/partition-maintenance.html#running-from-cron).

## Guides

- [Partition maintenance](https://sqlapp.dev/docs/gradle-plugin/partition-maintenance.html)
- [Row purge](https://sqlapp.dev/docs/gradle-plugin/row-purge.html)
- [Index maintenance](https://sqlapp.dev/docs/gradle-plugin/index-maintenance.html)
- [Statistics maintenance](https://sqlapp.dev/docs/gradle-plugin/statistics-maintenance.html)
