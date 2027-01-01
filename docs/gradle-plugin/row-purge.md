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
Db2 LUW 11.5 and later, SAP HANA 2.0 and later, YugabyteDB YSQL 15, openGauss
5.0 and later (each with regular and partitioned tables), Informix 14.10,
CockroachDB 24.3 and 25.4, Firebird 4.0 and later, SAP ASE 15.7 and later,
HSQLDB 2.4 and later, SQLite, DuckDB (with `requireIndex: false`), Microsoft
Access through UCanAccess, and H2 2.x (tests and embedded use). Db2 12 for z/OS
(function level 500) and 13 and Apache Phoenix 4.7 and
later are supported from their documentation and not tested on a server.
Db2 for i 7.4 to 7.6 is implemented; basic Java plan/apply was verified on 7.5,
while 7.4 and 7.6 remain untested. Other
databases, including YugabyteDB YSQL 11, Firebird 3.0, HiRDB, Cloud Spanner and
the analytical engines ClickHouse, Vertica, Databricks and Dr.Sum, are reported
as `UNSUPPORTED`. The design, including the databases planned next, is in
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
| `batchSize` | `auto` | Rows deleted by one batch: `auto` (selects the dialect's default for the table and index type, `1000` for ordinary row tables and larger batches for columnar tables) or an integer from `1` to `1000000`. |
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
  tables are not supported. Tables with a clustered columnstore index use
  `50000` rows per batch under `batchSize: auto` and warn with
  `COLUMN_STORE_TABLE` (deletes mark rows in delete bitmaps or the delta store;
  run `ALTER INDEX ... REORGANIZE` to reclaim space or consider partition
  switching/dropping); tables with a nonclustered columnstore index keep the
  rowstore batch size (`1000`) to avoid lock escalation and also warn with
  `COLUMN_STORE_TABLE`. The user needs `DELETE` and `SELECT` on the table.
  The run lock is the session application lock shared with partition and index
  maintenance.
- **Db2 LUW**: `DELETE ... FETCH FIRST CAST(? AS INTEGER) ROWS ONLY`; no unique
  key is needed and no `skipLocked`. System-period temporal tables are not
  supported, because their deleted rows move to the history table.
  Column-organized tables (`TABLEORG = 'C'`) use `10000` rows per batch under
  `batchSize: auto` and warn with `COLUMN_STORE_TABLE` (consider
  `REORG TABLE ... RECLAIM EXTENTS` or detaching old partitions).
  `lockTimeout` is `SET CURRENT LOCK TIMEOUT`. The run lock is `DBMS_LOCK` on
  Db2 12 and later; on Db2 11.5 it is kept in the JVM, with an
  `IN_JVM_RUN_LOCK` warning.
- **SAP HANA**: a batch deletes the rows of at most `batchSize` keys selected
  with `LIMIT`, checking the predicate again on them; the table needs a primary
  key or a unique key of not null columns. No `skipLocked`. Temporary,
  insert-only, replica, virtual and temporal tables are not supported.
  `COLUMN` tables use `10000` rows per batch under `batchSize: auto` and warn
  with `COLUMN_STORE_TABLE` (deletes accumulate in delta/MVCC storage until
  merged; consider `MERGE DELTA` after large purges or dropping old
  partitions). The run lock is kept in the JVM only, with an `IN_JVM_RUN_LOCK`
  warning.
- **YugabyteDB** (YSQL 15, 2026.1): YSQL has no `ctid`, so a batch locks and
  deletes its rows by a key:
  `DELETE ... WHERE key IN (SELECT key ... LIMIT ? FOR UPDATE OF c [SKIP LOCKED])`,
  with the predicate checked again on the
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
- **openGauss** (5.0, 6.0 and 7.0; PG, A, B and C compatibility): the PostgreSQL
  strategy, by `ctid` with `FOR UPDATE [SKIP LOCKED]`, also on partitioned
  tables (checked with range partitioning) and tables with inheritance
  children. `skipLocked` is supported. Only a valid `btree` or `ubtree` index
  counts as a range index. openGauss has no `lock_timeout`: `lockTimeout` sets
  `lockwait_timeout` and `update_lockwait_timeout`, so a wait for a row lock
  ends with `YY003`, a lock timeout. The run lock is the advisory lock of
  partition maintenance. openGauss 5.0, and a B (MySQL-compatible) database,
  have no table inheritance. B compatibility was checked on 7.0 with the
  `dolphin` extension, where `||` is `OR` and a boolean is read as `1`.
- **Informix** (14.10): a table that is not fragmented is deleted by `rowid`:
  `DELETE ... WHERE rowid IN (SELECT x.r FROM (SELECT FIRST ? rowid AS r ...) AS x) AND <predicate>`,
  without a key. A fragmented table has no `rowid` and
  needs a primary key or a unique key of not null columns, used the same way.
  `FIRST` is allowed only in the derived table, not directly in the `IN`
  subquery (error -944). No `skipLocked`. The database must be logged; raw
  tables are not supported. `lockTimeout` is `SET LOCK MODE TO WAIT`, bounded
  by `statementTimeout`, because the JDBC query timeout ends a statement only
  after its lock wait: either timeout ends a waiting batch as a lock timeout.
  The run lock is kept in the JVM only, with an `IN_JVM_RUN_LOCK` warning.
- **Firebird** (4.0 and 5.0): `DELETE ... ROWS ?`; no unique key is needed and
  no `skipLocked`. Only persistent tables are supported, not views, external,
  virtual or global temporary tables. An active index counts, ascending or
  descending; an expression index does not, nor a partial index on Firebird
  5.0. `lockTimeout` is the `isc_tpb_lock_timeout` of the transactions, in
  whole seconds, and `statementTimeout` the JDBC query timeout. Firebird reports
  a lock wait that ends and a deadlock alike (`isc_deadlock`); both are a lock
  timeout and are retried up to `maxRetriesPerBatch`. Tables are named without
  a schema. Firebird 3.0 is not supported: its `CURRENT_TIMESTAMP` has no time
  zone, so the clock check cannot compare it, and it has no statement timeout.
  The run lock is kept in the JVM only, with an `IN_JVM_RUN_LOCK` warning.
- **HSQLDB** (2.4 and later, checked on 2.7): `DELETE ... LIMIT ?`; no unique
  key is needed and no `skipLocked`. HSQLDB has no lock wait timeout, and the
  JDBC query timeout does not end a statement that waits for a lock: in the
  default `LOCKS` transaction mode a batch waits until the other transaction
  ends. The run lock is kept in the JVM only, with an `IN_JVM_RUN_LOCK`
  warning.
- **SQLite**: a table with a `rowid` is deleted by it,
  `DELETE ... WHERE rowid IN (SELECT rowid ... LIMIT ?) AND <predicate>`,
  without a key; a `WITHOUT ROWID` table by its primary key. SQLite has no
  date type. An expiry value stored as ISO-8601 text, as sqlapp and
  `CURRENT_TIMESTAMP` write it (`YYYY-MM-DD` or `YYYY-MM-DD HH:MM:SS[.SSS]`),
  is compared with the cutoff as `date(?)` or `datetime(?)`, rounded down to
  the second, so a row within that second is kept for a later run; a column
  with a time zone is compared as `datetime(column)`, which no index serves.
  An integer is read as sqlapp reads it: Unix seconds, or epoch milliseconds
  from 10^11 up, as the SQLite JDBC driver writes a timestamp by default; it
  is compared with the cutoff taken in the `timeZone` of the policy. Both
  forms may be mixed in one column. A Julian day, a real number, is never
  deleted. Partial and expression indexes do
  not count. No `skipLocked`: a write locks the whole database. `lockTimeout`
  and `statementTimeout` bound the wait for the database lock together, as
  `PRAGMA busy_timeout` set to the shorter of them. The SQLite driver applies a
  JDBC query timeout as a busy timeout too, so none is set, and a batch that
  does not wait has no time limit. Foreign keys are reported even when
  `PRAGMA foreign_keys` is off. The run lock is kept in the JVM only, with an
  `IN_JVM_RUN_LOCK` warning.
- **DuckDB** (checked on 2.0): a batch is
  `DELETE ... WHERE rowid IN (SELECT rowid ... LIMIT ?) AND <predicate>`, with
  no key needed. DuckDB scans a range with zone maps, the minimum and maximum
  of each row group, and never with an index (an ART index serves equality
  only), so a policy needs `requireIndex: false` and plans with a
  `MISSING_INDEX` warning. Under `batchSize: auto`, DuckDB uses `50000` rows
  per batch and warns with `COLUMN_STORE_TABLE`. The scan is cheap when rows are stored roughly in
  expiry order, as rows appended over time are. No `skipLocked`, and DuckDB
  does not wait for a lock: a batch that conflicts with another transaction's
  write fails at once and is retried as a lock timeout, so `lockTimeout` is not
  applied; `statementTimeout` interrupts the statement. DuckDB finds that
  conflict only when the other transaction changed an indexed column: an
  uncommitted change to any other column is not seen, and the row is deleted
  with the change lost (checked on 2.0.1). Each plan warns of this with
  `CONCURRENT_UPDATE_UNDETECTED`; run the purge when no other connection
  writes the table. A foreign key of
  DuckDB has no actions, so a referenced row is never deleted. The run lock is
  kept in the JVM, with an `IN_JVM_RUN_LOCK` warning; a DuckDB file written by
  one process cannot be opened by another, so it excludes every other writer.
- **SAP ASE** (15.7 and later, checked on 16.0 SP03 with jTDS 1.3.1): `TOP`
  takes only a literal, so a batch limits its rows with `set rowcount`, which
  takes a variable:
  `declare @n int select @n = ? set rowcount @n delete from ... where <predicate> set rowcount 0`,
  with no key needed. Tables with all-pages and data-rows locking and with
  round-robin partitions were checked. `set rowcount` also limits the
  statements of a trigger, so a table with an enabled delete trigger is refused
  as `UNSUPPORTED`: the trigger would change only part of its rows without an
  error. Disable the trigger for the run if that is safe. A batch that fails
  keeps its row count on the session, and the run sets it back to `0` after each
  table. A foreign key of ASE has no delete action, so a referenced row fails
  the batch. No `skipLocked`. `lockTimeout` is `set lock wait`, in whole seconds
  and at least one; the session lock wait is put back after each table, but a
  `set lock nowait` comes back as the server default, as `@@lock_timeout` does
  not tell them apart. `statementTimeout` is the JDBC query timeout. A bounded
  count counts every matching row, because `TOP` cannot take its limit either.
  The cutoff and the filter values are bound as `java.sql` values, as jTDS binds
  no `java.time` value. The run lock is kept in the JVM only, with an
  `IN_JVM_RUN_LOCK` warning.
- **Db2 for z/OS** (12 at function level 500, and 13; from the documentation,
  not tested on a server): `DELETE ... FETCH FIRST ? ROWS ONLY`, without a cast
  of the parameter, as z/OS takes only a constant or a variable there; no key
  is needed and no `skipLocked`. Regular, history and archive tables are
  purged, partitioned or not; a system-period temporal table and an
  archive-enabled table are refused, because their deleted rows move to the
  history or archive table: purge that table instead. Indexes on expressions
  and XML indexes do not count; informational foreign keys are left out.
  `lockTimeout` is `SET CURRENT LOCK TIMEOUT` on Db2 13, in whole seconds up to
  32767, and is put back after each table. Db2 12 has no such special register:
  a batch waits for a lock as long as the `IRLMRWT` subsystem parameter allows,
  and `statementTimeout`, the JDBC query timeout, ends it. SQLCODE -911 and
  -913 are a lock timeout with reason code `00C9008E` and a deadlock with
  `00C90088`. The run lock is kept in the JVM only, with an `IN_JVM_RUN_LOCK`
  warning.
- **Db2 for i** (7.4 to 7.6; basic Java plan/apply tested on PUB400 7.5 with jt400 21.0.7 on 2027-01-01; 7.4/7.6 untested):
  `DELETE ... FETCH FIRST ? ROWS ONLY`; no key is needed and no `skipLocked`.
  SQL tables are purged, partitioned or not; a distributed (DB2 Multisystem)
  table and a table with a system period are refused. The rows are deleted
  under commitment control, so the table must be journaled: otherwise the first
  batch fails with SQL7008. Only binary radix indexes count, not encoded vector
  indexes. Db2 for i has no lock timeout for the session: a batch waits for a
  row lock as long as the record wait time of the file allows (`WAITRCD`, 60
  seconds by default), and SQL0913 is a lock timeout; `lockTimeout` is not
  applied. With IBM Toolbox for Java (jt400), set the connection property
  `query timeout mechanism=cancel`, or `statementTimeout` is enforced by the
  query governor from the estimated time only. The run lock is kept in the JVM
  only, with an `IN_JVM_RUN_LOCK` warning.
  The 7.5 tests use journaled regular SQL tables with READ_COMMITTED and verify
  bounded/exact counts, approval, deletion caps, rollback, expiry equality/NULL/
  filter protection and refusal after FK, policy or index changes. Command/YAML
  handling, partitioned/temporal tables, cascades, trigger effects, contention and
  timeout enforcement were not tested on IBM i.
- **Apache Phoenix** (4.7 and later; from the documentation, not tested on a
  server): `DELETE ... LIMIT ?`; no key is needed and no `skipLocked`. With auto
  commit off, Phoenix reads the rows of a batch and sends their deletes at the
  commit, so `batchSize` must stay under `phoenix.mutate.maxSize`. Phoenix
  `DATE`, `TIME` and `TIMESTAMP` values are instants in milliseconds since the
  epoch: the cutoff is bound as its instant, a local cutoff taken in the
  `timeZone` of the policy. Only user tables of the global tenant are purged.
  A table that is not transactional has no row lock: a row that another client
  changes after a batch read it is deleted with the change, which the plan
  reports with `CONCURRENT_UPDATE_UNDETECTED`. Active secondary indexes count;
  the row key does not, so when the expiry column leads the primary key, set
  `requireIndex: false`. There is no lock timeout; `statementTimeout` is the
  JDBC query timeout. The run lock is kept in the JVM only, with an
  `IN_JVM_RUN_LOCK` warning.
- **Microsoft Access** (.mdb and .accdb through UCanAccess, checked with
  UCanAccess 5.4 on an Access 2010 file): `DELETE ... LIMIT ?`, which
  UCanAccess runs on its in-memory copy and writes to the file at each commit;
  no key is needed and no `skipLocked`. Local tables are purged; linked tables
  are refused. Every Access index counts. A relationship with referential
  integrity is a foreign key: with cascading deletes the file deletes the
  related rows, and UCanAccess may log a harmless "persistence mismatch" for
  them. Delete data macros do not run, as UCanAccess runs no macros.
  UCanAccess takes none of the locks of Access, so every plan warns with
  `CONCURRENT_UPDATE_UNDETECTED`: run the purge when nothing else writes the
  file, neither Access nor another connection of the same JVM, which with
  UCanAccess 5.4.0 can fail to write to the file and deadlock with the batch.
  There is no lock timeout; `statementTimeout` is the JDBC query timeout. The
  run lock is kept in the JVM only, with an `IN_JVM_RUN_LOCK` warning.
- **HiRDB** is not supported yet: its `DELETE` has no row limit, and no server
  was available to verify a key-based batch.
- **ClickHouse, Vertica, Databricks and Dr.Sum** are not supported. These
  analytical engines do not use an index for a range of the expiry column, and
  batched row deletion is the wrong tool for their retention; drop old
  partitions instead. On Databricks, a Delta `DELETE` has no row limit and
  commits on its own, as the JDBC driver keeps auto commit on, so it cannot be
  batched; delete the expired rows with one `DELETE ... WHERE` and reclaim the
  files with `VACUUM`.
- **Cloud Spanner** is not supported. Spanner deletes expired rows itself with
  a row deletion policy (TTL), such as
  `ROW DELETION POLICY (OLDER_THAN(created_at, INTERVAL 90 DAY))`, which
  sqlapp reads, generates and migrates as part of the Schema model; see the
  [Spanner module](../../sqlapp-core-spanner/README.md#row-deletion-policies-ttl).
  The policy deletes in the background, some time after a row expires, so a
  query that must not see expired rows still filters them. A condition on
  other columns, such as a status, can be expressed with a generated
  `TIMESTAMP` column that the policy names.

## Java and command APIs

`PlanMaintenanceCommand` and `ApplyMaintenanceCommand` run the `rowPurge`
section; their `getRowPurgeResults()` and `getRowPurgeResult()` return the
detailed results. Below the commands, `RowPurgeMaintenance.plan` plans
policies on a connection and `RowPurgeApplier.apply` applies them, with a
`RowPurgeRunRecorder` of your own if needed. A dialect provides
`Dialect.createRowPurgeSupport()`.
