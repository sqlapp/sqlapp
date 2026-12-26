# Row purge

Row purge deletes expired rows of a table in small batches, each in its own
transaction, so that a large deletion never holds long locks or a huge
transaction. It is the `rowPurge` section of the maintenance policy file and
runs with the other kinds of maintenance in `planMaintenance` and
`applyMaintenance`; see [partition maintenance](partition-maintenance.md) for
the tasks, run records and approved plans that all kinds share.

Row purge never deletes by default. A policy deletes only with
`action: DELETE`, and an apply deletes only when `allowedOperations` contains
`ROW_DELETE`. Without both, the plan and the apply only report the rows that
would be deleted.

Supported databases: PostgreSQL 10 and later, MySQL 8.0 and later, Aurora
MySQL 3.x and 8.4 (assumed to behave as MySQL, not verified on Aurora), MariaDB
10.5 and later, Oracle Database 18c and later, SQL Server 2016 SP1 and later,
Db2 LUW 11.5 and later, SAP HANA 2.0 and later, YugabyteDB YSQL 15 (each with
regular and partitioned tables), CockroachDB 24.3 and 25.4, and H2 2.x (tests
and embedded use). Other databases, including YugabyteDB YSQL 11 and Informix,
are reported as
`UNSUPPORTED`. The design, including the databases planned next, is in
[row purge maintenance](../development/row-purge-maintenance.md).

## Minimal example

```yaml
# maintenance.yaml
rowPurge:
  - id: job-history-90d
    table: public.job_history
    column: created_at
    timeZone: Asia/Tokyo
    retention:
      days: 90
    action: DELETE
```

```groovy
tasks.named('planMaintenance') {
    dataSource { url = 'jdbc:postgresql://localhost/app' }
    policyFile = file('maintenance.yaml')
    outputFile = layout.buildDirectory.file('maintenance/plan.json')
}

tasks.named('applyMaintenance') {
    dataSource { url = 'jdbc:postgresql://localhost/app' }
    policyFile = file('maintenance.yaml')
    approvedPlanFile = layout.buildDirectory.file('maintenance/plan.json')
    allowedOperations = ['ROW_DELETE']
}
```

The policy deletes the rows of `public.job_history` whose `created_at` is
earlier than midnight in Asia/Tokyo 90 days ago: the bound is half-open,
`created_at < cutoff`. Rows with `NULL` in the column are never deleted.

## Policy settings

| Setting | Default | Meaning |
|---|---|---|
| `id` | required | Unique in the whole policy file, including the other sections. |
| `table` | required | `table` or `schema.table`. An unqualified name must resolve to one table. |
| `column` | required | Expiry column: `DATE`, `TIMESTAMP` or `TIMESTAMP WITH TIME ZONE`. |
| `timeZone` | required | Region ID such as `Asia/Tokyo` or `UTC`, used to compute the cutoff. |
| `retention` | required | One of `hours`, `days`, `months` or `years`; zero is allowed. |
| `boundaryAlignment` | by unit | `DAY_START` (default for days, months and years), `HOUR_START` (default for hours) or `EXACT` (whole seconds). |
| `filters` | none | Extra conditions, all of which must hold: `equals`, `notEquals`, `in` (up to 100 values) or `isNull: true\|false` on one column each. No SQL text is accepted. |
| `action` | none (report only) | `DELETE` to delete. |
| `batchSize` | `1000` | Rows deleted by one batch, 1 to 100000. |
| `maxRowsPerRun` | `100000` | Rows deleted by one run; the rest is left for later runs. |
| `maxDurationPerTable` | `PT10M` | Soft time budget of a table, checked between batches. |
| `pauseBetweenBatches` | `PT0S` | Pause after each committed batch, up to `PT60S`. |
| `requireIndex` | `true` | Requires an index that starts with the expiry column, or with equality filter columns and then the expiry column. |
| `foreignKeyPolicy` | `DENY` | Tables referenced by a foreign key are refused. `ALLOW_RESTRICT` allows `RESTRICT` and `NO ACTION` keys, whose violations fail the batch; `ALLOW_CASCADE` also allows `CASCADE`, `SET NULL` and `SET DEFAULT`. |
| `skipLocked` | `false` | Skips rows locked by other transactions (PostgreSQL). |
| `maxRetriesPerBatch` | `0` | Retries of a batch after a lock timeout or a deadlock, up to 5. |

A `DELETE` trigger or rule, or an allowed foreign key, gives a warning in the
plan: its effects are outside the row caps. Every error names its place, such as
`rowPurge[0].batchSize`, and the file is refused as a whole.

## Planning

`planMaintenance` writes the `rowPurge` section of the plan: for each policy
the status, the resolved table, the typed cutoff, the delete statement with
`?` placeholders, the fingerprints of the policy and of the table, a plan ID
and the issues. `countMode` sets how rows are counted:

| `countMode` | Count |
|---|---|
| `BOUNDED` (default) | Up to `maxRowsPerRun + 1` rows; `moreRowsExist` says whether more rows than one run deletes exist. |
| `EXACT` | All matching rows; may scan a large range. |
| `NONE` | No count. |

| Plan status | Meaning |
|---|---|
| `CHANGES` | Rows may be deleted by the apply. |
| `NO_CHANGE` | No row matches. |
| `REPORT_ONLY` | The policy has no `action`. |
| `UNSUPPORTED` | The database or the table kind is not supported. |
| `VALIDATION_FAILED` | The policy or the table cannot be purged safely, for example `MISSING_INDEX`, `NO_UNIQUE_KEY` or `REFERENCED_BY_FOREIGN_KEY`. |

The task fails after writing the plan when a policy is `UNSUPPORTED` or
`VALIDATION_FAILED`, unless `failOnProblems = false`.

## Applying

For each policy, `applyMaintenance`:

1. takes the run lock of the table, which partition maintenance and later kinds
   share; a table locked by another run is `DEFERRED_CONCURRENT`;
2. reads the table again under the lock and checks the permissions, the clock
   skew of the database (`maxClockSkew`) and, with `approvedPlanFile`, that the
   policy, the table and the action are those of the approved plan;
3. uses the approved cutoff, which never widens the live predicate; an approved
   cutoff later than the live one is refused;
4. records the start, then deletes batch by batch, each batch committed on its
   own, until a batch deletes nothing, `maxRowsPerRun` is reached or
   `maxDurationPerTable` is used up.

Each batch has the `lockTimeout` and the `statementTimeout` of the task. Rows
deleted by committed batches stay deleted when a later batch fails.

| Status | Fails the task | Meaning |
|---|---|---|
| `APPLIED` | No | Rows were deleted; see `stopReason`. |
| `NO_CHANGE` | No | No row was deleted, or the policy is report only. |
| `NOT_ALLOWED` | No | `ROW_DELETE` is not in `allowedOperations`. |
| `UNSUPPORTED` | No | The database cannot purge. |
| `DEFERRED_CONCURRENT` | No | Another run holds the lock of the table. |
| `DEFERRED_LOCKED` | No | With `skipLocked`, every matching row was locked. |
| `NOT_APPLIED` | Yes | A check failed: plan issue, permissions, clock skew or approved plan mismatch. |
| `PARTIAL_FAILED` | Yes | Some batches were committed, then a batch failed. |
| `FAILED` | Yes | The first batch failed. |
| `COMMIT_UNCERTAIN` | Yes | The connection failed during a commit: whether the last batch was committed is not known. The connection is discarded. |

`NOT_ALLOWED` and `DEFERRED_CONCURRENT` do not fail the task, following the
common statuses of maintenance; the later kinds and tables still run.

## Run records

Row purge writes into the run directory of the apply, next to the partition
records:

```text
maintenance/runs/20261225T030000Z-<run id>/
  run.json                  # the run; its rowPurge section has every result
  rowPurge-<plan id>.json   # one table: STARTED before the first batch, then the result
```

A record holds the policy, the table and its identifier, the live, approved
and effective cutoffs, the delete statement, the deleted rows, the batches and
the stop reason; it holds no other bind value, password or connection URL.
When the start record cannot be written, the table is not purged.

## Database notes

- **PostgreSQL**: a batch locks at most `batchSize` rows with
  `FOR UPDATE [SKIP LOCKED]` and deletes those rows in the same statement,
  checking the predicate again on them. Rows are found by the `ctid` of the
  locked rows, used only within the statement, together with `tableoid` on a
  partitioned table or a table with inheritance children, so no key is needed.
  A row that another transaction updates while the batch waits for it is left
  to a later batch. The user needs `SELECT`,
  `DELETE` and `UPDATE` (for the row locks) on the table. The run lock is
  `pg_try_advisory_lock`. On a partitioned table, a concurrent update that moves
  a locked row to another partition fails the waiting batch with SQLSTATE
  `40001`; the batch is rolled back and the row is kept. Set
  `maxRetriesPerBatch` to retry such a batch.
- **H2**: `DELETE ... FETCH FIRST ? ROWS ONLY`; no `skipLocked`. The run lock is
  kept in the JVM only and does not exclude other processes; the plan says so
  with an `IN_JVM_RUN_LOCK` warning. A table dropped and created again under the
  same name is not noticed between the plan and the apply.
- **MySQL / MariaDB**: `DELETE ... LIMIT ?` on InnoDB tables; other engines,
  views and system-versioned tables are not supported. No unique key is needed
  and no `skipLocked`. When the session writes the binary log in `STATEMENT`
  format, the plan fails with `UNSAFE_EXECUTION_SETTING`, because an unordered
  `DELETE ... LIMIT` is unsafe for statement-based replication; use `ROW` or
  `MIXED`. An expiry column of type `TIMESTAMP` is not supported; use
  `DATETIME` or `DATE`. `lockTimeout` also sets `innodb_lock_wait_timeout`.
  The run lock is `GET_LOCK`, shared with partition maintenance.
- **Oracle**: `DELETE ... AND ROWNUM <= ?`; no unique key is needed and no
  `skipLocked`. Oracle has no lock timeout for DML: a batch waiting for a row
  lock is stopped by `statementTimeout` only, which the JDBC driver enforces
  by cancelling the statement. Two settings keep the cancel from reaching a
  batch that waits, which then waits until the other transaction ends. A
  server whose `sqlnet.ora` sets `DISABLE_OOB=ON`, as some container images
  do, notices a cancel only while it works, not while it waits for a lock.
  The driver sends the cancel out of band, as TCP urgent data, by default; on
  a network that drops it, such as the Docker port forwarding on Windows, set
  the connection property `oracle.net.disableOob=true`. The user needs
  `DELETE` and
  `SELECT` on the table. The run lock is `DBMS_LOCK` when the user can execute
  it; otherwise it is kept in the JVM, with an `IN_JVM_RUN_LOCK` warning.
- **SQL Server**: `DELETE TOP (?)`; no unique key is needed. `skipLocked` is
  refused with `UNSUPPORTED_OPTION`. `READPAST` skips only the locks of the
  index it reads, so an update of other columns would still block the batch.
  A locked row makes the batch wait up to `lockTimeout`; set
  `maxRetriesPerBatch` to retry it. System-versioned temporal, history, memory-optimized, external and FileTable
  tables are not supported. The user needs `DELETE` and `SELECT` on the table.
  The run lock is the session application lock shared with partition and index
  maintenance.
- **Db2 LUW**: `DELETE ... FETCH FIRST CAST(? AS INTEGER) ROWS ONLY`; no unique
  key is needed and no `skipLocked`. System-period temporal tables are not
  supported, because their deleted rows move to the history table.
  `lockTimeout` is `SET CURRENT LOCK TIMEOUT`. The run lock is `DBMS_LOCK` on
  Db2 12 and later; on Db2 11.5 it is kept in the JVM, with an
  `IN_JVM_RUN_LOCK` warning.
- **SAP HANA**: a batch deletes the rows of at most `batchSize` keys selected
  with `LIMIT`, checking the predicate again on them; the table needs a primary
  key or a unique key of not null columns. No `skipLocked`. Temporary,
  insert-only, replica, virtual and temporal tables are not supported. The run
  lock is kept in the JVM only, with an `IN_JVM_RUN_LOCK` warning.
- **YugabyteDB** (YSQL 15, 2026.1): YSQL has no `ctid`, so a batch locks and
  deletes its rows by a key: `DELETE ... WHERE key IN (SELECT key ... LIMIT ?
  FOR UPDATE OF c [SKIP LOCKED])`, with the predicate checked again on the
  deleted rows. The table needs a primary key or a non-deferrable unique key of
  not null columns; a partitioned table uses its primary key, which holds the
  partition key. `skipLocked` is supported. Tables with inheritance children
  are not supported (inheritance is a beta feature of YugabyteDB). Only an
  `lsm` index without a `HASH` column counts as a range index: a single-column
  index is `HASH` unless it is declared `ASC` or `DESC`, so create the expiry
  index as `(created_at ASC)`. `lockTimeout` does not end the wait for a row
  lock; `statementTimeout` does. The run lock is the advisory lock of partition
  maintenance; row purge does not need `yb_ddl_transaction_block_enabled`.
  YSQL 11 is not supported.
- **CockroachDB** (24.3 and 25.4): `DELETE ... WHERE <predicate> LIMIT ?`; no
  unique key is needed and no `skipLocked`. A batch that waits for a row lock
  sees the committed row and deletes it only if it still matches. An index on
  the expiry column counts only if it is not hash-sharded (`USING HASH`), whose
  first key column is a hidden shard column. `lockTimeout` ends a row-lock wait
  (`55P03`) and `statementTimeout` cancels a batch (`57014`); a serialization
  failure (`40001`) is retried up to `maxRetriesPerBatch`. CockroachDB accepts
  advisory lock functions but they do not exclude other sessions, so the run
  lock is kept in the JVM only, with an `IN_JVM_RUN_LOCK` warning: do not run
  row purge of the same table from two processes. The user needs `SELECT` and
  `DELETE` on the table. Partition maintenance stays unsupported.

## Java and command APIs

`PlanMaintenanceCommand` and `ApplyMaintenanceCommand` run the `rowPurge`
section; their `getRowPurgeResults()` and `getRowPurgeResult()` return the
detailed results. Below the commands, `RowPurgeMaintenance.plan` plans
policies on a connection and `RowPurgeApplier.apply` applies them, with a
`RowPurgeRunRecorder` of your own if needed. A dialect provides
`Dialect.createRowPurgeSupport()`.
