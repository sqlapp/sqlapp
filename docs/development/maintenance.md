# Database maintenance: one workflow for partitions, row purge, indexes and statistics

Status: proposed (2026-12-24). Phase 1 is implemented (2026-12-25) apart from
the parts that [Phases](#phases) defers: `maintenance.yaml` with the
`partitions` section, `planMaintenance` and `applyMaintenance` in place of the
partition tasks, and the first shared types. Phase 2 is implemented
(2026-12-25): the `rowPurge` section for PostgreSQL and H2, see the
[row purge guide](../gradle-plugin/row-purge.md). Phase 3 is implemented
(2026-12-25): the `indexes` section for SQL Server 2005 and later and Azure
SQL, see the [index maintenance guide](../gradle-plugin/index-maintenance.md)
and [Implementation notes](#index-implementation-notes). Phase 5 is implemented
(2026-12-26): the `housekeeping` section with `RUN_RECORD_DELETE`, host-level
`.maintenance.lock`, and `attentionRequired` summary output. Phase 4 is
implemented (2027-01-01): the `statistics` section for SQL Server and PostgreSQL, see the
[statistics maintenance guide](../gradle-plugin/statistics-maintenance.md) and
[Implementation notes](#statistics-implementation-notes). The rest of this
document is not implemented.

This specification combines the operational maintenance features of sqlapp into
one workflow, `planMaintenance` / `applyMaintenance`, with one policy file. It
adds index maintenance that switches between `REORGANIZE` and `REBUILD` by
fragmentation, statistics maintenance, and housekeeping of sqlapp's own run
records. SQL Server is the first database for the new kinds; the shared model
keeps them open for other databases.

Builds on the [partition maintenance guide](../gradle-plugin/partition-maintenance.md),
[row purge maintenance](row-purge-maintenance.md),
[partition retirement](partition-retirement.md) and
[design principles](design-principles.md).

## Decisions

Agreed on 2026-12-24:

- **One workflow.** `planMaintenance` and `applyMaintenance` replace
  `planPartitionMaintenance` and `applyPartitionMaintenance`. The planned
  `planRowPurge` and `applyRowPurge` tasks are not added. A user who wants to
  rebuild indexes after deleting rows runs one task, not two tasks that must be
  scheduled in the right order.
- **One policy file.** `maintenance.yaml` has one section for each kind of
  maintenance.
- **SQL Server first.** Index and statistics maintenance start with SQL Server.
  The shared model contains no SQL Server terms, so other dialects can be added
  by implementing the dialect interfaces.
- **One table lock for every kind.** Partition DDL, row deletion, index
  maintenance and statistics updates on the same table exclude each other.

Agreed on 2026-12-26:

- **Read-only checks are a separate task.** Preventive checks that change nothing
  are not a kind of maintenance and have no section in `maintenance.yaml`. They
  belong to `checkDatabaseHealth`; see the
  [database health check](database-health-check-design.md). The order of the
  kinds, which is the reason for one workflow, does not apply to them.

## Kinds of maintenance

| Kind | YAML section | What it changes | First databases |
|---|---|---|---|
| Partitions | `partitions` | Partition DDL: create, detach, archive, drop, default-row move | Existing: PostgreSQL, MySQL, MariaDB, SQL Server, Oracle, SAP HANA, Db2, Informix, ClickHouse, Vertica |
| Row purge | `rowPurge` | Chunked `DELETE` of expired rows | As specified in [row purge maintenance](row-purge-maintenance.md) |
| Indexes | `indexes` | `ALTER INDEX ... REORGANIZE` or `REBUILD` by fragmentation, or explicit whole-table rebuilds | SQL Server 2005+, PostgreSQL 10+, Db2 LUW 11.5+, Oracle 18c+, MySQL 5.7+ and MariaDB 10.5+ (explicit InnoDB rebuild), SAP ASE 15.7+, Informix, Firebird 4.0+ |
| Statistics | `statistics` | `UPDATE STATISTICS`, `ANALYZE`, `DBMS_STATS` or `RUNSTATS` for statistics with many modifications | SQL Server 2008 R2 SP2, 2012 SP1 and later, PostgreSQL 10+, AlloyDB 15 to 17, EDB EPAS 14 to 17, Oracle 18c+, Db2 LUW 11.5+ |
| Housekeeping | `housekeeping` | Deletes old sqlapp run records from the local run directory | Every database (local files only) |

The kinds always run in this order in one apply:

1. partitions
2. row purge
3. indexes
4. statistics
5. housekeeping

Rows are deleted before fragmentation is measured, and indexes are rebuilt
before statistics are chosen, so that each step works on the result of the
steps before it. Housekeeping runs last because it reads the records the run has
just written.

Out of scope for this specification; candidates for later phases:

- identity and sequence exhaustion checks (read-only),
- revalidation of untrusted constraints (`WITH CHECK CHECK CONSTRAINT`,
  `VALIDATE CONSTRAINT`),
- space reclamation (`VACUUM`, `OPTIMIZE TABLE`, `SHRINK SPACE`, heap rebuild),
- recompilation of invalid objects,
- reports of unused and duplicate indexes (never dropped automatically),
- integrity checks (`DBCC CHECKDB`, `amcheck`) and capacity monitoring,
- PostgreSQL transaction ID wraparound monitoring and `VACUUM FREEZE`.

The read-only checks of this list are designed in the
[database health check](database-health-check-design.md), not here.

## Minimal example

`maintenance.yaml`:

```yaml
partitions:
  - id: events-monthly
    table: dbo.events
    interval: MONTH
    timeZone: Asia/Tokyo
    ahead: 3
    retention:
      months: 12

rowPurge:
  - id: audit-log
    table: dbo.audit_log
    column: created_at
    timeZone: Asia/Tokyo
    retention:
      days: 90
    action: DELETE

indexes:
  - id: all-indexes

statistics:
  - id: all-statistics
```

`build.gradle`:

```groovy
planMaintenance {
    dataSource {
        jdbcUrl = providers.environmentVariable('SQLAPP_JDBC_URL')
        username = providers.environmentVariable('SQLAPP_DB_USER')
        password = providers.environmentVariable('SQLAPP_DB_PASSWORD')
    }
    policyFile = file('maintenance.yaml')
    outputFile = layout.buildDirectory.file('maintenance/plan.json')
}

applyMaintenance {
    dataSource {
        jdbcUrl = providers.environmentVariable('SQLAPP_JDBC_URL')
        username = providers.environmentVariable('SQLAPP_DB_USER')
        password = providers.environmentVariable('SQLAPP_DB_PASSWORD')
    }
    policyFile = file('maintenance.yaml')
    allowedOperations = ['ROW_DELETE']
}
```

With this file, `applyMaintenance` creates missing partitions, deletes expired
audit rows, reorganizes or rebuilds fragmented indexes online, and updates stale
statistics. It detaches no partition and takes no table offline, because those
operations are not in `allowedOperations`.

## Policy file

- The root has the sections `partitions`, `rowPurge`, `indexes`, `statistics`
  and `housekeeping`, plus optional `formatVersion` and `enabled` (boolean,
  default `true`). At least one section must be present. Unknown keys are
  errors.
- Setting `enabled: false` at the root disables every section without removing
  or commenting out the file; `planMaintenance` and `applyMaintenance` still
  validate the full file (including ID uniqueness) and then skip execution
  without connecting to the database.
- Each section except `housekeeping` is a non-empty list of policies.
  `housekeeping` is a single mapping.
- Every policy item (`partitions[*]`, `rowPurge[*]`, `indexes[*]`) and
  `housekeeping` accepts an optional `enabled` boolean (default `true`).
  Disabled items are still validated, but skipped during `planMaintenance` and
  `applyMaintenance` and reported in logs and the apply summary
  (`disabledPolicies`). When every policy in a section is disabled, that
  section is skipped without connecting to the database.
- Every policy has an `id`. IDs are unique across the whole file, so a plan,
  record or report can name a policy without its kind.
- The items of `partitions` have exactly the keys of the items of the current
  `partition-policies.yaml` `policies` list. The items of `rowPurge` have the
  keys of the current `RowPurgePolicyFile` `policies` list. Only the root key
  changes.

### Table selection for indexes and statistics

```yaml
indexes:
  - id: sales
    tables: [dbo.orders, dbo.order_lines]   # optional; default: every user table
    excludeTables: [dbo.staging_*]           # optional
```

- `tables` is optional. Without it the policy covers every user table of the
  connected database (`is_ms_shipped = 0` on SQL Server).
- Names are `schema.table`, or `table` when it resolves to one schema. An
  ambiguous or missing name is an error, as in the other kinds.
- `excludeTables` accepts names and `*` patterns. A pattern that matches nothing
  is reported as a warning, not an error, because tables come and go.
- A table may be covered by one `indexes` policy and one `statistics` policy.
  Two policies of the same kind covering one table are an error
  (`DUPLICATE_POLICY_TABLE`), as in partition maintenance.
- Viewpoint selection (`viewpoint: sales`) is a candidate for later and is not
  part of this specification.

## Shared foundation

The concepts that partition maintenance owns today become a shared foundation in
the new package `dev.sqlapp.data.db.maintenance` of `sqlapp-core`. The partition
and row purge packages keep their own planning and execution logic.

| Shared type | Replaces or reuses | Purpose |
|---|---|---|
| `DatabaseIdentity` | moved from `dev.sqlapp.data.db.partition` | Identity of the database in plans and records |
| `MaintenanceRun` | `PartitionRunInfo` | Run ID, start time, base time, database identity |
| `TableIdentity` | `ParentTableIdentity` | Object ID, schema, name and UID of a table |
| `MaintenanceSessionSupport` | the session part of `PartitionApplySupport` | Dialect operations every kind needs: `identify`, `applyProblem` (for example a read-only database), `resolveTable`, `setTimeouts`, `tryLock`/`lock` and their session-scoped variants, `currentTime`, `transactionEnded`, `runEnded` |
| `MaintenanceRunRecorder` | generalizes `PartitionRunRecorder` | Start and completion of the run and of each step, with a kind-specific payload |
| `MaintenanceRunContext` | new | What earlier steps of the same run did to each table |
| `MaintenanceKind` | new | The kinds, in the order they run, with their section names |
| `MaintenanceOperation` | task-level names of `PartitionExpiry.Action` | The operations of [Allowed operations](#allowed-operations), each with its kind |
| `MaintenanceWorkflow` | new | One kind: plans its policies and applies its plan |
| `MaintenanceStatus.Category` | new | Common status category of every kind-specific status |

Phase 1 adds `DatabaseIdentity`, `MaintenanceRun`, `TableIdentity`,
`MaintenanceSessionSupport`, `MaintenanceKind` and `MaintenanceOperation`. The
recorder, the run context, the workflow and the status category come with the
first kind that needs them, so that they are shaped by two users rather than
one.

`PartitionApplySupport` extends `MaintenanceSessionSupport` and keeps only the
partition operations. `Dialect` gets `createMaintenanceSessionSupport()`; each
new kind gets one factory method that returns `null` when the dialect does not
support it (`createIndexMaintenanceSupport()`,
`createStatisticsMaintenanceSupport()`), like the existing partition methods.

### Run context

`MaintenanceRunContext` is filled while the run goes on and is read by later
kinds:

- partitions changed by DDL, per table,
- rows deleted directly by row purge, per table,
- indexes and index partitions reorganized or rebuilt, per table,
- statistics updated, per table.

Statistics maintenance does not decide from it. Whether a rebuild updated
statistics depends on how it ran: a non-resumable `REBUILD PARTITION = n` does
not update the index statistics, while a resumable `REBUILD PARTITION = n`
updates the statistics of the whole index. The statistics step therefore measures again after
the index step and decides from live values only. A statistics object that a
rebuild really updated has a new `last_updated` and a reset
`modification_counter`, so it is not selected again; one that the rebuild did
not update is still selected. Reports use the run context to show why a table
was selected and which statistics a rebuild of the same run already updated.

`planMaintenance` cannot know what earlier steps will change. Its index and
statistics plans are measured before any deletion, and the plan says so. The
apply measures again after the earlier steps.

### Statuses and exit code

Each kind keeps its own detailed statuses (for example
`VERIFIED_APPLIED` in partition maintenance). Each status belongs to one common
category:

| Category | Meaning | Task fails |
|---|---|---|
| `APPLIED` | Everything planned was done and verified | No |
| `NOTHING_TO_DO` | No change was needed | No |
| `DEFERRED` | Left for a later run: lock held by another run (`DEFERRED_CONCURRENT`) or budget used up (`DEFERRED_BUDGET`) | No, except a partition deferral that leaves no future partition |
| `NOT_ALLOWED` | The operation is not in `allowedOperations` | No |
| `NOT_APPROVED` | Not in the approved plan, or changed since the approval (`DRIFTED`) | No |
| `UNSUPPORTED` | The dialect, version or edition cannot do it | No |
| `VALIDATION_FAILED` | The policy or the database metadata is invalid | Yes |
| `FAILED` | An operation failed | Yes |

A table that fails does not stop the other tables or later kinds. The task fails
at the end when any result is in a failing category, so a failure is never
hidden by later successes.

A partition deferral fails the task when no partition would exist for the next
interval (the `ahead` buffer is used up). Otherwise a partition deferral is
retried by the next run.

## Locks and timeouts

- There is one run lock namespace for all kinds, keyed on the table identity.
  It replaces the current partition lock name and the separate row purge
  namespace proposed in [row purge maintenance](row-purge-maintenance.md).
  Phase 1 keeps the partition lock names; the shared namespace comes with row
  purge in phase 2.
- A kind takes the lock of a table only while it works on that table, never for
  the whole run, so a long index run blocks only the table it is working on.
- The lock is taken without waiting, as partition maintenance does today. A
  table whose lock is held is `DEFERRED_CONCURRENT`.
- Locks are session-scoped where a kind uses several transactions per table
  (row purge batches, index operations); otherwise they are
  transaction-scoped as today.
- Implementations stay in the dialects: `sp_getapplock` on SQL Server, advisory
  locks on PostgreSQL, `GET_LOCK` on MySQL (names longer than 64 characters are
  hashed), and the existing implementations of the other dialects.

Timeouts differ too much between kinds to share one default. `lockTimeout`
(default `PT3S`) is shared. `statementTimeout` of `applyMaintenance` (default `PT30S`, as
today) applies to partitions, whose statements are short. Row purge keeps its
own defaults, and index and statistics policies set their own (default `PT2H`
for indexes and `PT1H` for statistics), because one rebuild can take hours. A
run-level `maxDuration` (default none), added with index maintenance, stops
every kind from starting new operations once it is used up.

## Allowed operations

`allowedOperations` on `applyMaintenance` replaces `allowedExpiryOperations` and
`allowDefaultRowMove`. As before, a policy and the task must both allow an
operation that removes data or blocks a table.

| Operation | Needs `allowedOperations` | Kind |
|---|---|---|
| Create partitions | No | partitions |
| `PARTITION_DETACH`, `PARTITION_FINALIZE` | Yes | partitions |
| `PARTITION_DROP`, `PARTITION_MOVE`: direct drop or move of a partition (ClickHouse, Vertica) | Yes | partitions |
| `DETACHED_TABLE_ARCHIVE`, `DETACHED_TABLE_DROP`: tables detached earlier, see [partition retirement](partition-retirement.md) | Yes | partitions |
| `PARTITION_DEFAULT_ROW_MOVE` | Yes | partitions |
| `ROW_DELETE` | Yes | row purge |
| `INDEX_REORGANIZE`, online `INDEX_REBUILD` | No | indexes |
| `INDEX_REBUILD_OFFLINE` | Yes | indexes |
| `STATISTICS_UPDATE` | No | statistics |
| `RUN_RECORD_DELETE` | Yes | housekeeping |

An operation that the plan needs but the task does not allow is reported as
`NOT_ALLOWED`; nothing else is changed for that table by that kind.

## Plans and approved plans

`planMaintenance` is read-only. It writes one JSON plan with one section for each
kind that ran. Each section has its own fingerprint, so an approval can cover
some kinds and not others.

With `approvedPlanFile`, `applyMaintenance` applies only what the approved plan
contains:

- A kind without a section in the approved plan is `NOT_APPROVED` as a whole.
- Partitions and row purge keep their current approval rules.
- For indexes and statistics the approved plan is an allow-list of
  (target, operation) pairs. The apply measures again; a target whose live
  operation is the approved one or a lighter one (`REORGANIZE` instead of an
  approved `REBUILD`, or no operation) is applied. A heavier operation, or a
  target not in the plan, is `NOT_APPROVED` with `DRIFTED`.

## Run records

- `runDirectory` defaults to `maintenance/runs` under the project directory for
  the Gradle tasks, and under `baseDirectory` or else the directory of the
  policy file for the commands. One run writes one directory, as partition
  maintenance does today.
- The partition records keep their current content, so pending detaches,
  `FINALIZE` and retirement still find them.
- When the old default directory `partition-maintenance/runs` exists in the
  same base directory and `runDirectory` is not set, plan and apply stop with an error that
  names both directories. Starting with an empty directory would leave pending
  detaches unfinished without notice.
- A record that cannot be written stops the step before it changes the
  database, as today.

## Index maintenance

### Explicit rebuilds and MariaDB

Implemented: an optional IndexPolicy strategy, REBUILD, rebuilds eligible units
without inventing fragmentation measurements. It requires explicitly selected
tables and rejects measurement-only settings. FRAGMENTATION remains the default.
MariaDB 10.5+ uses one TABLE item per permanent unpartitioned InnoDB table and
ALTER TABLE FORCE with explicit INPLACE and NONE/EXCLUSIVE locking. This belongs
to the dialect: the shared planner only understands explicit rebuild selection
and whole-table units. Inventory is set-based. A per-operation SHOW CREATE TABLE
check is the documented exception needed to detect temporary shadows before
11.2; optimistic ID checks and cooperative run locks require external DDL
coordination. Metrics are unmeasured and serialize to null. Required unsupported
options are refused; no automatic lock escalation or retry occurs. See the
[public guide](../gradle-plugin/index-maintenance.md#mariadb) for limits.

MySQL 5.7+ also implements explicit whole-table InnoDB rebuilds. The 5.7 reader
uses INNODB_SYS_TABLES; 8.0+ overrides it with INNODB_TABLES. Index-only 5.7 sessions
reuse server identity, cooperative locks and metadata-lock/JDBC timeouts without
claiming atomic DDL. Newer session behavior is unchanged. Temporary-shadow checks
use SHOW CREATE TABLE with the caller's SQL mode unchanged. Compressed case-mapped
filename encodings are rejected explicitly. Other MySQL-derived products are
not enabled. See [scope and permissions](../gradle-plugin/index-maintenance.md#mysql).

### Db2

Db2 LUW 11.5+ measures with `SYSPROC.REORGCHK_IX_STATS`, one call for each plan, instead of
repeating its formulas. `F7` and `F8` become 0 with a cleanup, and a marked `F5` passes with a
rebuild, so the largest of them always converges. `F5` counts only when it is marked: a healthy
index that grows by page splits uses about 70% of its pages. Two additions to the shared
applier serve Db2 and are available to every dialect: a statement that several indexes share
runs once, and `IndexMaintenanceSupport.afterOperations` returns one closing statement for a
table. Db2 needs the second because `REORG` does not update the statistics it is measured from,
and `RUNSTATS` cannot be limited to one data partition. See the
[public guide](../gradle-plugin/index-maintenance.md#db2).

### Oracle

Oracle 18c+ has no set-based, non-blocking fragmentation measure: `ANALYZE INDEX ... VALIDATE
STRUCTURE` locks the table and handles one index. The dialect estimates the leaf density from
`AVG_COL_LEN`, `NUM_ROWS`, `LEAF_BLOCKS`, `PCT_FREE` and `INI_TRANS`. On 26ai the estimate was
within 1 point of the analyzed `PCT_USED` for most test indexes; short or `NULL`-rich keys differ
more, because `AVG_COL_LEN` is rounded. Only a saving of at least half of the blocks counts, which
also leaves room for this error. `REBUILD ONLINE` waits for open transactions without limit, so
`IndexMaintenanceSupport.execute` receives the lock timeout and the dialect waits with a share lock
first. An index partition is numbered by its object ID, because positions change when partitions are
dropped. An explicit `strategy: REBUILD` no longer requires a measurement, in any dialect. See the
[public guide](../gradle-plugin/index-maintenance.md#oracle).

### Index decision

Thresholds are half-open, as in every other sqlapp range:

| Fragmentation | Operation |
|---|---|
| `< reorganizeFrom` | none |
| `>= reorganizeFrom` and `< rebuildFrom` | `REORGANIZE` |
| `>= rebuildFrom` | `REBUILD` |

An index, or index partition, with fewer than `minPageCount` pages is never
maintained. The decision is made for each partition of a partitioned index.

Every planned item keeps its evidence: measured fragmentation, page count, page
density when measured, the rule that matched, and the reason for any fallback or
exclusion. Older Microsoft guidance used 5% and 30%, closed at 30%; recent
guidance does not recommend fixed thresholds at all. The defaults below are a
starting point, and the evidence lets users tune them.

### Index policy

```yaml
indexes:
  - id: sales
    tables: [dbo.orders, dbo.order_lines]
    minPageCount: 1000          # default 1000
    reorganizeFrom: 10          # percent, default 10
    rebuildFrom: 30             # percent, default 30
    scanMode: LIMITED           # LIMITED (default), SAMPLED, DETAILED
    rebuild:
      online: REQUIRED          # REQUIRED (default), PREFERRED, OFF
      offlineFallback: REORGANIZE   # REORGANIZE (default), SKIP
      resumable: PREFERRED      # PREFERRED (default), REQUIRED, OFF
      maxDop: 4                 # default: server setting
      sortInTempdb: false       # default false
      waitAtLowPriority:        # default: not used
        maxDuration: PT5M
        abortAfterWait: SELF    # NONE, SELF, BLOCKERS
    statementTimeout: PT2H
```

- `online: REQUIRED` never runs an offline rebuild. When a rebuild cannot be
  online, `offlineFallback` decides: `REORGANIZE` or `SKIP`, reported with the
  reason.
- `online: PREFERRED` runs an offline rebuild when online is not possible, only
  when the task allows `INDEX_REBUILD_OFFLINE`; otherwise it uses
  `offlineFallback`.
- `online: OFF` always rebuilds offline and needs `INDEX_REBUILD_OFFLINE`.
- `resumable` needs `ONLINE = ON` and SQL Server 2017 or later, and is not
  possible for every index. Known restrictions: it cannot be combined with
  `SORT_IN_TEMPDB = ON`; it is not possible for an index with a computed or
  `timestamp`/`rowversion` key column or with LOB columns as included columns.
  The reader reads these facts in the same statement as the fragmentation, and
  the implementation checks them against the Microsoft `ALTER INDEX`
  documentation of every version it supports.
- `resumable: PREFERRED` uses a resumable rebuild when the index allows it and
  an ordinary online rebuild otherwise, reported with the reason. An ordinary
  rebuild stopped by `statementTimeout` is rolled back.
- `resumable: REQUIRED` rebuilds only indexes that allow a resumable rebuild;
  any other index needing a rebuild is `UNSUPPORTED` with the reason.
- Invalid combinations are policy errors (`VALIDATION_FAILED`):
  `resumable: REQUIRED` with `sortInTempdb: true`, and `resumable: REQUIRED`
  with `online: OFF`. With `resumable: PREFERRED`, `sortInTempdb: true` means
  that the policy does not use resumable rebuilds, and the plan says so once.
- sqlapp never passes `FILLFACTOR`, `PAD_INDEX` or `DATA_COMPRESSION`, so the
  rebuild keeps the stored settings of the index. Index maintenance changes no
  index definition.

### Reading indexes on SQL Server

One statement reads every target index; there is no statement per table or
index:

```sql
SELECT s.name AS schema_name, t.name AS table_name, t.object_id,
       i.name AS index_name, i.index_id, i.type, i.is_disabled,
       i.is_hypothetical, i.allow_page_locks,
       ps.partition_number, ps.index_level, ps.alloc_unit_type_desc,
       ps.avg_fragmentation_in_percent, ps.page_count,
       ps.avg_page_space_used_in_percent
FROM sys.tables t
JOIN sys.schemas s ON s.schema_id = t.schema_id
JOIN sys.indexes i ON i.object_id = t.object_id
CROSS APPLY sys.dm_db_index_physical_stats(DB_ID(), t.object_id, i.index_id, NULL, 'LIMITED') ps
WHERE t.is_ms_shipped = 0
  AND ps.index_level = 0
  AND ps.alloc_unit_type_desc = 'IN_ROW_DATA'
```

`dm_db_index_physical_stats` returns one row for each allocation unit
(`IN_ROW_DATA`, `LOB_DATA`, `ROW_OVERFLOW_DATA`) and, in `DETAILED` mode, for
each B-tree level. The decision uses exactly one row for each index partition:
the leaf level (`index_level = 0`) of `IN_ROW_DATA`. Fragmentation, page count
and `minPageCount` all refer to that row. `LOB_DATA` and `ROW_OVERFLOW_DATA`
rows are not used for the decision. When more than one row remains for an index
partition, the reader reports `VALIDATION_FAILED` for that index instead of
planning duplicate operations.

The real statement also reads the columns that decide whether an online rebuild
is possible (LOB columns of the index or table), whether the table is
memory-optimized, and the paused resumable operations
(`sys.index_resumable_operations`, 2017 and later). `avg_page_space_used_in_percent`
is `NULL` in `LIMITED` mode; page density rules need `SAMPLED` or `DETAILED`.

The plan checks the permissions it needs: `VIEW DATABASE STATE` (or
`VIEW DATABASE PERFORMANCE STATE` on 2022 and later) to read, and `ALTER` on each
table to apply.

### Index exclusions

| Index | Handling | Reason |
|---|---|---|
| Disabled (`is_disabled = 1`) | Excluded | `REBUILD` would enable it again |
| Hypothetical | Excluded | Not a real index |
| Heap (`index_id = 0`) | Excluded | Not an index; heap rebuild is space reclamation, a later candidate |
| Memory-optimized table | Excluded | No fragmentation in this sense |
| Columnstore | Excluded | Needs row-group rules (`sys.dm_db_column_store_row_group_physical_stats`); later phase |
| XML, spatial, full-text, vector, JSON | Excluded | Different maintenance rules |
| `ALLOW_PAGE_LOCKS = OFF` | `REORGANIZE` is not possible: a needed `REORGANIZE` becomes `REBUILD` when that is allowed, otherwise `SKIP` | `REORGANIZE` fails without page locks |

Every exclusion is reported with its reason; none is silent.

### Index operations and versions on SQL Server

```sql
ALTER INDEX [ix] ON [dbo].[orders] REORGANIZE [PARTITION = 3];
ALTER INDEX [ix] ON [dbo].[orders] REBUILD [PARTITION = 3]
    WITH (ONLINE = ON [(WAIT_AT_LOW_PRIORITY (...))], RESUMABLE = ON,
          MAX_DURATION = 30 MINUTES, MAXDOP = 4);
```

| Feature | Available from | Dialect class |
|---|---|---|
| `dm_db_index_physical_stats`, `REORGANIZE`, `REBUILD`, `PARTITION = n` | 2005 | `SqlServer2005` |
| `ONLINE = ON` | Enterprise, Developer and Evaluation (`SERVERPROPERTY('EngineEdition') = 3`), Azure SQL Database (5), Azure SQL Managed Instance (8) | checked at run time |
| Online rebuild of an index with `varchar(max)`, `nvarchar(max)`, `varbinary(max)` or `xml` columns | 2012 (`text`, `ntext` and `image` never) | `SqlServer2012` |
| Online rebuild of a single partition, `WAIT_AT_LOW_PRIORITY` | 2014 | `SqlServer2014` |
| `RESUMABLE = ON` and `MAX_DURATION` for rebuild | 2017 | `SqlServer2017` |
| `VIEW DATABASE PERFORMANCE STATE` | 2022 | `SqlServer2022` |

SQL Server 2000 has no `dm_db_index_physical_stats`; index maintenance reports
`UNSUPPORTED` there. On 2005 to 2012 a single partition cannot be rebuilt
online, so with `online: REQUIRED` such a rebuild uses `offlineFallback`.

### Applying index operations

For each table, under the table lock:

1. measure again the target indexes of the table,
2. compare with the approved plan when one is given,
3. record the start of the step,
4. run the operations one by one, each in its own statement, and record each
   result.

- `REORGANIZE` keeps the work it has done when it is stopped, so a statement
  timeout loses nothing.
- When `resumable` is used, `MAX_DURATION` is the smaller of the remaining run
  budget and `statementTimeout`. A rebuild that reaches it is paused, not rolled
  back, and is `DEFERRED_BUDGET`.
- At the start of each table, a paused resumable rebuild that sqlapp recorded is
  resumed when the index still needs a rebuild, and aborted otherwise. A paused
  operation that sqlapp did not start is reported and left alone.
- A database that cannot be written (for example a readable secondary replica)
  is refused before any step (`applyProblem`).

### Implementation notes {#index-implementation-notes}

Phase 3 implements this section with these decisions and deviations:

- **Versions at run time.** `SqlServer2005` creates the index support for every
  later version. The features of the table in
  [Index operations and versions](#index-operations-and-versions-on-sql-server)
  are decided from `SERVERPROPERTY('EngineEdition')` and `ProductVersion`, not
  from the dialect class, because Azure SQL always reports version 12 and has
  every feature. SQL Server 2000 has no index support (`UNSUPPORTED`).
- **One statement per measurement.** The plan measures every table of a scan
  mode in one statement, with up to 1000 tables per statement. The apply
  measures each table again under its lock, in one statement per table; the
  lock is per table, so a statement per table is required. Indexes that are not
  maintained are listed without calling `dm_db_index_physical_stats`, so that
  their exclusion is reported.
- **Run lock.** The apply takes the application lock
  `sqlapp:partition:<object id>`, the lock partition maintenance takes, for the
  session (`@LockOwner = 'Session'`), so every kind excludes the others on the
  same table. A table that is locked is `DEFERRED_CONCURRENT`.
- **A table in two index policies** is a `VALIDATION_FAILED` error
  (`DUPLICATE_POLICY_TABLE`) of the later policy.
- **Paused rebuilds.** After a resumable rebuild, the apply reads
  `sys.index_resumable_operations`. A rebuild that is paused is
  `DEFERRED_BUDGET`, and its record keeps the start time the server gave it. A
  later run treats a paused rebuild as its own only when an earlier record on
  the same database has that table, index and start time. A rebuild whose run
  ended without such a record, for example after a crash, is reported and left
  alone; abort or resume it by hand.
- **Query timeout.** Each statement has the query timeout `statementTimeout`; a
  resumable rebuild gets 5 minutes more, because it pauses itself at
  `MAX_DURATION`.
- **`maxDuration`.** The run budget starts when the apply starts and is used by
  index and statistics maintenance. No operation of these kinds starts after it.
- **Offline rebuilds** leave `ONLINE` out, since `OFF` is the default and a
  single-partition rebuild before 2014 does not accept the option.
- **Statuses that do not fail the run:** `NO_CHANGE`, `EXCLUDED`, `NOT_ALLOWED`,
  `NOT_APPROVED`, `DEFERRED_CONCURRENT`, `DEFERRED_BUDGET` and `UNSUPPORTED`.
  `VALIDATION_FAILED`, `NOT_APPLIED` and `FAILED` fail it.
- **Records** are `indexes-<object id>.json` in the shared run directory, plus an
  `indexes` section in `run.json`.

## Statistics maintenance

### Statistics decision

A statistics object is updated when:

- it has never been updated and its table has rows, or
- `modification_counter >= max(minModifications, rows * modificationRatio)`, or
- `maxAge` is set and `last_updated` is at least `maxAge` ago.

There is no rule that skips the statistics of rebuilt indexes. The apply
measures the statistics after the index step, so statistics that a rebuild
really updated no longer match the rules, and statistics that it did not update
(for example after a non-resumable `REBUILD PARTITION = n`) are still selected. See
[Run context](#run-context). Each planned item keeps rows, modification counter,
last update time and the rule that matched.

### Statistics policy

```yaml
statistics:
  - id: all-statistics
    minModifications: 1000      # default 1000
    modificationRatio: 0.10     # default 0.10
    maxAge: P7D                 # default: not used
    sample: DEFAULT             # DEFAULT (default), FULLSCAN, RESAMPLE, or a percent such as 20
    statementTimeout: PT1H
```

`sample: DEFAULT` sends no sampling option, so the server's default sampling,
including a persisted sample percent, is used.

### Statistics on SQL Server

One statement reads every target statistics object:

```sql
SELECT s.name AS schema_name, t.name AS table_name, st.name AS stats_name,
       st.stats_id, st.is_temporary, sp.rows, sp.modification_counter,
       sp.last_updated
FROM sys.tables t
JOIN sys.schemas s ON s.schema_id = t.schema_id
JOIN sys.stats st ON st.object_id = t.object_id
OUTER APPLY sys.dm_db_stats_properties(st.object_id, st.stats_id) sp
WHERE t.is_ms_shipped = 0
```

```sql
UPDATE STATISTICS [dbo].[orders] [stats_name] [WITH FULLSCAN | SAMPLE 20 PERCENT | RESAMPLE [, NORECOMPUTE]];
```

- `sys.dm_db_stats_properties` exists from SQL Server 2008 R2 SP2 and 2012 SP1.
  The reader checks the product version and reports `UNSUPPORTED` before that;
  there is no fallback to `sysindexes.rowmodctr` in this specification.
- Temporary statistics (`is_temporary = 1`, created on readable secondaries),
  memory-optimized tables and incremental per-partition statistics are
  excluded and reported.
- One statement runs per statistics object of a table, under the table lock.

### Implementation notes {#statistics-implementation-notes}

Phase 4 implements this section with these decisions and deviations:

- **Unreadable is not never updated.** `sys.dm_db_stats_properties` returns no
  row when the user lacks `SELECT`, and a row of `NULL` for statistics that were
  never updated. `OUTER APPLY` keeps both, and the first is a `NOT_MEASURED`
  error instead of a silent gap.
- **`NORECOMPUTE` is kept.** `UPDATE STATISTICS` without it turns automatic
  updates on again, so statistics with `no_recompute = 1` are updated with it.
- **More exclusions.** Statistics of columnstore, disabled and hypothetical
  indexes, external tables, and tables whose clustered index is disabled.
- **Locks only where needed.** The apply measures all tables in one pass (1000
  tables per statement) and locks and measures again only the tables with stale
  statistics.
- **Approval** covers the statistics to update and the `sample` setting. A
  changed `sample` makes the policy `NOT_APPROVED`.
- **Ages** are computed by the server, because `last_updated` has no time zone.
- **SQL** comes from the `SqlType.ANALYZE` factory of the dialect.
- **Statuses** are those of index maintenance without `NOT_ALLOWED`. Records are
  `statistics-<object id>.json`, plus a `statistics` section in `run.json`.
- **`maxDuration`** applies to statistics as well as to indexes.

### Statistics on PostgreSQL

PostgreSQL 10+ is implemented (2027-01-01) with these decisions:

- **One item per table**, because `ANALYZE` updates all statistics of a table.
  The name of the statistics is `null`, and the key is `schema.table`.
- **The partitioned table is an item** from PostgreSQL 14, because autovacuum
  never analyzes it. The server counts no modifications for it, so they are the
  difference between `reltuples` of the partitions and its own, plus
  `n_mod_since_analyze` of the partitions.
- **No `ANALYZE ONLY`** on PostgreSQL 18. It would leave the counters of the
  partitions as they are, and the partitioned table would be stale on every run.
- **`StatisticsMaintenanceSupport.covers`** tells the applier that the statement
  of the partitioned table also analyzed a partition, so it runs once.
- **`StatisticsMaintenanceSupport.sampleProblem`** rejects a `sample` that the
  database does not have, instead of ignoring it.
- **Permissions are checked first**, because `ANALYZE` without permission
  succeeds with a warning.

See the [public guide](../gradle-plugin/statistics-maintenance.md#postgresql).

### Statistics on Oracle

Oracle 18c+ is implemented (2027-01-02) with these decisions:

- **A table and each of its partitions are items.** The table statement uses the
  preferences of the table and covers the partitions; a partition alone is gathered
  with `granularity => 'PARTITION'`, which does not read the other partitions.
- **Modifications come from `*_TAB_MODIFICATIONS` without a flush**, which needs
  `ANALYZE ANY`. On 18c and 23ai the views show counts that are still in memory, but
  for the lowest level only, so the sum of the partitions is used when it is higher
  than the count of the table. Partition counts older than the statistics of the
  table are left out of that sum; otherwise a locked partition would keep the table
  stale forever.
- **Tables of other users need `DBA_TAB_MODIFICATIONS`.** `ALL_TAB_MODIFICATIONS`
  leaves them out without an error, which would look like no modifications: on 23ai
  even with `ANALYZE ANY`, on 18c for partitioned tables with `SELECT` only.
- **The number of rows can be unknown** (`tableRows` is -1, `null` in the plan): no
  statistics, no counts, but a segment, as after `DELETE_TABLE_STATS`. Such a table is
  gathered. Without a segment it is empty and left alone, because statistics of an
  empty table mislead the optimizer after the first load.

See the [public guide](../gradle-plugin/statistics-maintenance.md#oracle).

### Statistics on Db2

Db2 LUW 11.5+ is implemented (2027-01-02) with these decisions:

- **One item per table**, because `RUNSTATS` cannot be limited to a data partition.
  The counts of the data partitions are added.
- **Modifications come from `STATS_ROWS_MODIFIED` of `MON_GET_TABLE`.** It survives a
  deactivation, rounded, but the function returns no row for a data partition that was
  not accessed since the activation. A missing row must not be read as no modifications:
  after a night job connects to an idle database, that would be every table.
- **Tables without a row are opened** with `TABLESAMPLE SYSTEM(0.0001)`, which reads
  a few pages of every data partition. `ADMIN_GET_TAB_INFO`, `REORGCHK_TB_STATS` and
  `ADMIN_GET_TAB_DICTIONARY_INFO` open no table, so this is one statement for each such
  table, an exception to set-based reading. A table that stays incomplete is
  `NOT_MEASURED`.
- **A count of -1** follows `TRUNCATE` and `LOAD REPLACE`. The old number of rows says
  nothing about the new one, so `modifications` -1 (`null` in the plan) is always stale.
- **The number of rows now is not known** after changes, because Db2 counts inserts and
  deletes together.
- **The server checks the permission to apply**, which can come from an operating system
  group that SQL cannot see.

See the [public guide](../gradle-plugin/statistics-maintenance.md#db2).

## Housekeeping

```yaml
housekeeping:
  runRecords:
    keep: {days: 90}            # required: days or months
    keepLatest: 10              # default 10
```

Housekeeping deletes old run directories under `runDirectory`. It does not touch
the database. The plan lists the directories it would delete; deleting needs
`RUN_RECORD_DELETE`.

A run directory is kept when any of these hold:

- it is newer than `keep`,
- it is one of the `keepLatest` latest runs,
- the run has no completion record (an interrupted run is evidence, and its
  start records may be needed to finish a pending detach),
- it started a resumable rebuild that was paused, and no later record shows
  that the operation completed or was aborted. The next run resumes or aborts
  only paused operations that a kept record owns (see
  [Applying index operations](#applying-index-operations)), so deleting this
  record would leave the operation to the database administrator,
- it contains a partition detach record whose detached table has no later
  completed `DROP` record. [Partition retirement](partition-retirement.md)
  counts `drop.after` from `detachedAt` in that record, so it is needed until
  the table is dropped.

Housekeeping takes a lock file in `runDirectory` so that two runs do not delete
and write records at the same time. It deletes the oldest directories first.

## Modules

| Module | Changes |
|---|---|
| `sqlapp-core` | `dev.sqlapp.data.db.maintenance` (foundation, `MaintenanceKind`, unified planning and applying); `dev.sqlapp.data.db.maintenance.index` and `dev.sqlapp.data.db.maintenance.statistics` (policies, normalized measurements, planners without JDBC, dialect interfaces); partition and row purge adapted to the foundation; new `Dialect` factory methods |
| `sqlapp-core-sqlserver` | Session support, index and statistics readers and SQL, with version boundaries in the `SqlServer2005`, `2012`, `2014` and `2017` dialect classes |
| Other `sqlapp-core-{db}` with partition support | `PartitionApplySupport` implementations split into session and partition parts; lock names changed |
| `sqlapp-command` | `maintenance.yaml` reader, `PlanMaintenanceCommand`, `ApplyMaintenanceCommand`, file run recorder and housekeeping; the partition commands are removed |
| `sqlapp-gradle-plugin` | `PlanMaintenanceTask` and `ApplyMaintenanceTask` exposing properties only; the partition tasks are removed |

No module dependency is added.

## Task settings

`planMaintenance`:

| Setting | Meaning |
|---|---|
| `policyFile` | Required. `maintenance.yaml`. |
| `outputFile` | JSON plan. Optional; without it only the summary is printed. |
| `only` | Kinds to plan: `partitions`, `rowPurge`, `indexes`, `statistics`, `housekeeping`. Default: every section of the file. |
| `runDirectory` | Run records to read. Default `<project directory>/maintenance/runs`. |
| `baseTime` | Optional fixed base time for reproducible planning. |
| `failOnProblems` | Fail after writing the plan when a policy cannot be applied. Default `true`. |

`applyMaintenance`:

| Setting | Meaning |
|---|---|
| `policyFile` | Required. |
| `approvedPlanFile` | Optional approved plan. |
| `only` | Kinds to apply, for different schedules (for example partitions daily, indexes weekly). Default: every section. |
| `runDirectory` | Default `<project directory>/maintenance/runs`. |
| `allowedOperations` | See [Allowed operations](#allowed-operations). Default none. |
| `maxDuration` | Run budget. Default none. Added with index maintenance. |
| `lockTimeout` | Default `PT3S`. |
| `statementTimeout` | Default `PT30S`; used by partitions. See [Locks and timeouts](#locks-and-timeouts). |
| `maxClockSkew` | Default `PT5M`, cannot be turned off; used by partition expiry and row purge. |

`only` naming a kind without a section in the file is an error.

## Compatibility

These are incompatible changes, allowed before 1.0 and to be listed in
`docs/upgrading.md` when implemented:

- `planPartitionMaintenance` and `applyPartitionMaintenance` are removed. Use
  `planMaintenance` and `applyMaintenance`, with `only = ['partitions']` for the
  same scope.
- `PlanPartitionMaintenanceCommand` and `ApplyPartitionMaintenanceCommand` are
  replaced by `PlanMaintenanceCommand` and `ApplyMaintenanceCommand`.
- `partition-policies.yaml` with root `policies` becomes the `partitions`
  section of `maintenance.yaml`. The policy keys do not change.
- `allowedExpiryOperations` becomes `allowedOperations`: `DETACH` becomes
  `PARTITION_DETACH`, `FINALIZE` becomes `PARTITION_FINALIZE`,
  `DROP_PARTITION` becomes `PARTITION_DROP`, `MOVE` becomes `PARTITION_MOVE`,
  `ARCHIVE` becomes `DETACHED_TABLE_ARCHIVE` and `DROP` becomes
  `DETACHED_TABLE_DROP`. `allowDefaultRowMove = true` becomes
  `PARTITION_DEFAULT_ROW_MOVE`. The policy values of `expiry.action`
  (`DETACH`, `DROP_PARTITION`, `MOVE`) do not change.
- The default run directory changes; see [Run records](#run-records).
- A plan written by `planPartitionMaintenance` is rejected by
  `applyMaintenance`; plan again.
- The run lock names change with phase 2. During an upgrade, an old and a new version
  running at the same time do not exclude each other; do not run both.
- Java types: `PartitionRunInfo` becomes `MaintenanceRun`,
  `ParentTableIdentity` becomes `TableIdentity`, `DatabaseIdentity` moves to
  `dev.sqlapp.data.db.maintenance`, and `PartitionApplySupport` is split.
- Row purge: `RowPurgePolicyFile` reads the `rowPurge` section instead of a root
  `policies` list. The [row purge specification](row-purge-maintenance.md) is
  updated for the shared lock and the unified tasks.

## Phases

1. **Foundation and unified tasks for partitions.** Extract the shared types,
   add `maintenance.yaml`, `planMaintenance` and `applyMaintenance`, and remove
   the partition tasks in the same change. Behavior of partition maintenance
   does not change apart from the items in [Compatibility](#compatibility).
   Every existing partition unit and Docker test must pass unchanged in meaning.
   The shared lock namespace and `maxDuration` are left to phases 2 and 3,
   which need them.
2. **Row purge on the foundation.** Live metadata, apply, records and dialect
   support as in [row purge maintenance](row-purge-maintenance.md), using the
   shared lock, recorder and run context. Implemented for PostgreSQL and H2
   (2026-12-25); one apply runs every kind in one run directory with one run
   ID, and a failing kind no longer stops the later kinds.
3. **SQL Server index maintenance.** Planner, reader, SQL, apply, resumable
   handling. Implemented (2026-12-25); see
   [Implementation notes](#index-implementation-notes).
4. **SQL Server statistics maintenance**, measured after the index step so that
   statistics already updated by a rebuild are not updated twice. Implemented
   (2027-01-01); see [Implementation notes](#statistics-implementation-notes).
5. **Housekeeping** of run records.
6. **More databases** for indexes and statistics: PostgreSQL (`ANALYZE`,
   `REINDEX ... CONCURRENTLY` from 12, fragmentation through the `pgstattuple`
   extension; implemented 2026-12-26 for indexes and 2027-01-01 for statistics), Db2 (`REORG INDEXES ... CLEANUP` or full `REORG INDEXES`,
   `RUNSTATS`; implemented 2027-01-01 for indexes and 2027-01-02 for statistics), Oracle (`COALESCE` or `REBUILD ONLINE`, `DBMS_STATS`; implemented 2027-01-02).

Phases 2 and 3 do not depend on each other after phase 1.

## Tests

- Planners without JDBC: threshold boundaries (exactly `reorganizeFrom`,
  exactly `rebuildFrom`, `minPageCount - 1`), every exclusion, online fallback
  for each edition and version, approval with lighter and heavier live
  operations, statistics rules on values measured after rebuilds, resumable
  capability and invalid combinations, normalization of several
  `dm_db_index_physical_stats` rows, housekeeping retention rules including
  pending detaches, interrupted runs and paused resumable rebuilds.
- Policy file: every section, unknown keys, duplicate IDs across sections,
  duplicate table coverage, `only` naming a missing section, legacy run
  directory detection.
- SQL generation for each SQL Server dialect class at its version boundaries.
- Query counts: one metadata statement for indexes and one for statistics,
  whatever the number of tables.
- Docker, SQL Server 2017, 2019, 2022 and 2025 Developer images: real
  fragmentation is measured and maintained; a disabled index stays disabled; a
  rebuild paused at `MAX_DURATION` is resumed by the next run; two concurrent
  applies on one table produce one `DEFERRED_CONCURRENT`; row purge followed by
  index and statistics maintenance in one run; after a non-resumable
  `REBUILD PARTITION = n`, statistics maintenance updates the index statistics;
  after a resumable `REBUILD PARTITION = n`, it does not update them again;
  `DETAILED` mode plans
  one operation for each index partition.
- Docker, SQL Server Express (`MSSQL_PID=Express`, `EngineEdition = 4`): no
  online rebuild, `offlineFallback` is used.
- Existing partition Docker tests, migrated to the unified tasks.

## Open questions

- Whether the partition and row purge packages should later move under
  `dev.sqlapp.data.db.maintenance`. This specification keeps them where they
  are to limit churn.
- Default thresholds and timeouts after the first real use.
- Whether a policy should be able to select tables through a viewpoint.
