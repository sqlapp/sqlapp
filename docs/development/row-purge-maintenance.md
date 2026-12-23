# Row purge maintenance: chunked deletion of expired rows

Status: proposed (2026-12-22).

Builds on the [partition maintenance guide](../gradle-plugin/partition-maintenance.md),
[partition retirement](partition-retirement.md), and
[design principles](design-principles.md).

## Problem and scope

Partition maintenance (`planPartitionMaintenance` / `applyPartitionMaintenance`)
manages lifecycle retention for RANGE-partitioned tables by detaching, moving,
or dropping whole partitions. Many operational tables, however, cannot or should
not be partitioned:

- Non-partitioned tables (audit logs, job histories, session stores, outbox
  tables, soft-deleted records) where expired rows must be removed periodically.
- Tables where expiry depends on a column other than the partition key (for
  example, `expires_at` or `status = 'CLOSED' AND updated_at < cutoff`).
- Databases or editions where partitioning is unavailable or operationally heavy
  for small-to-medium tables.

Running a single `DELETE FROM t WHERE created_at < ?` against a large table is
unsafe in production: it holds row or table locks for a long time, bloats
transaction logs (WAL / binlog / redo / undo), causes replication lag, and
rolls back all progress if interrupted.

This specification defines **row purge maintenance** (`planRowPurge` /
`applyRowPurge`): a policy-driven, chunked row deletion workflow that shares
the operational safety model of partition maintenance while addressing
DML-specific risks (locking, primary-key chunking, index verification, foreign
keys, and throttling).

### Relationship to partition maintenance

Row purge maintenance is a **separate capability** with its own policy file,
commands, and Gradle tasks rather than an extension of
`partition-policies.yaml`:

- Partition maintenance operates on schema structure (DDL, partition bounds,
  detached child tables).
- Row purge maintenance operates on table data (chunked DML, batch limits,
  throttling, foreign-key and index checks).
- Keeping them separate preserves simple, unambiguous configuration and plans
  for each workflow while reusing shared operational concepts (database
  identity, run locks, clock-skew guards, approved plans, and structured run
  records).

### Out of scope for v1

- **Archiving rows before deletion (`ARCHIVE_AND_DELETE`)**: moving deleted rows
  into an archive table (e.g. `WITH deleted AS (DELETE ... RETURNING *) INSERT`)
  is deferred to a later phase. The policy schema reserves `action` for this
  extension.
- **Automatic `VACUUM`, `ANALYZE`, or `OPTIMIZE TABLE`**: post-delete space
  reclamation has database-specific locking and I/O characteristics and stays
  outside v1.
- **Automatic cross-table cascade ordering**: v1 executes policies in file order
  and does not automatically compute a topological delete order across foreign
  keys.
- **Replication-lag-driven adaptive throttling**: fixed `pauseBetweenBatches`
  and `maxDurationPerTable` are provided in v1; dynamic replica lag polling is
  deferred.
- **Tables without a primary key or `NOT NULL` unique key**: v1 does not fall
  back to physical row IDs (`ctid` / `ROWID`) as a general key for keyless
  tables.
- **Analytical engines with async mutations (ClickHouse, Vertica)**: row-level
  chunked `DELETE` is an anti-pattern on these engines; use
  [auto-created partition retention](partition-auto-retention.md) instead.

---

## Design principles

Row purge maintenance follows the cross-cutting rules in
[design principles](design-principles.md) and the safety guarantees of
partition maintenance:

1. **Half-open ranges (`min <= x < max`)**: expiry always uses strict `<`
   against the computed cutoff (`column < cutoff`). Rows at or after `cutoff`
   are kept. `NULL` values never match and are never deleted.
2. **Two-sided opt-in for destructive actions**: both the YAML policy
   (`action: DELETE`) and the apply task (`allowedOperations = ['DELETE']`,
   empty by default) must allow deletion. Without `action` or without task
   permission, nothing is deleted.
3. **Plan before apply**: `planRowPurge` is strictly read-only, validates the
   policy and database metadata, estimates affected rows safely, and writes a
   JSON plan that can optionally be enforced via `approvedPlanFile`.
4. **Blast-radius caps**: every table deletion is bounded by `batchSize`
   (rows per transaction), `maxRowsPerRun` (rows per run), and optionally
   `maxDurationPerTable` (wall-clock budget per run). Reaching a cap stops
   cleanly and defers remaining rows to the next scheduled run.
5. **Explicit time zone and clock-skew guard**: `timeZone` is required in the
   policy, and `applyRowPurge` refuses to delete when the database clock and
   runner clock differ by more than `maxClockSkew` (default `PT5M`) or when a
   fixed `baseTime` is used.
6. **Structured audit records**: every apply writes start and completion
   records atomically under `runDirectory` before and after DML.
7. **Deletion performance first**: ordinary purges do not require a deletion
   order. Prefer the dialect's simplest bounded deletion strategy and let the
   optimizer choose the access path. Add ordering only when a concrete
   requirement justifies its cost; v1 exposes no ordering option.

---

## Policy YAML schema

### Minimal example

`row-purge-policies.yaml`:

```yaml
policies:
  - id: job-history-90d
    table: public.job_history
    column: created_at
    timeZone: Asia/Tokyo
    retention:
      days: 90
    action: DELETE
```

### Full example

```yaml
policies:
  - id: audit-log-expired
    table: public.audit_log
    column: created_at
    timeZone: Asia/Tokyo
    retention:
      months: 6
    boundaryAlignment: DAY_START   # DAY_START (default for days/months/years), HOUR_START (default for hours), or EXACT
    filters:
      - column: status
        in: [CLOSED, CANCELLED]
      - column: archived_at
        isNull: false
    action: DELETE
    batchSize: 1000
    maxRowsPerRun: 100000
    maxDurationPerTable: PT10M
    pauseBetweenBatches: PT0.1S
    requireIndex: true
    foreignKeyPolicy: DENY         # DENY (default), ALLOW_RESTRICT, ALLOW_CASCADE
    skipLocked: false
    maxRetriesPerBatch: 2
```

### Policy settings

| Setting | Required | Default | Meaning |
|---|---|---|---|
| `id` | Yes | — | Unique stable identifier of the policy in plans, records, and reports. |
| `table` | Yes | — | `schema.table`, or `table` when it resolves uniquely to one schema. Ambiguous names are an error. |
| `column` | Yes | — | Date/timestamp column used for expiry comparison (`column < cutoff`). |
| `timeZone` | Yes | — | IANA time zone (e.g. `Asia/Tokyo`, `UTC`) used to compute `cutoff`. |
| `retention` | Yes | — | One unit: `hours`, `days`, `months`, or `years`, with an integer `>= 0`. `0` deletes rows already before the current boundary (useful for an `expires_at` column). |
| `boundaryAlignment` | No | `DAY_START` (`HOUR_START` for `hours`) | How `cutoff` is anchored relative to `baseTime` in `timeZone`: `DAY_START`, `HOUR_START`, or `EXACT`. |
| `filters` | No | `[]` | Additional structured equality / `IN` / `IS NULL` / `IS NOT NULL` predicates combined with `AND`. |
| `action` | No | `null` (report-only) | `DELETE`. When omitted, the policy is planned and reported only; `applyRowPurge` performs no deletion. |
| `batchSize` | No | `1000` | Maximum rows deleted per statement/transaction (`1` to `100000`). |
| `maxRowsPerRun` | No | `100000` | Maximum total rows deleted for this table in one run (`>= batchSize` recommended; must be `>= 1`). |
| `maxDurationPerTable` | No | `PT10M` | Soft wall-clock budget for this table per run (ISO-8601 duration, `PT1S` to `PT24H`). Checked between batches; does not interrupt an in-flight batch (which is bounded by `statementTimeout`). |
| `pauseBetweenBatches` | No | `PT0S` | Sleep duration between committed batches (ISO-8601 duration, `PT0S` to `PT1M`) to smooth I/O and replication lag. |
| `requireIndex` | No | `true` | When `true`, planning fails (`MISSING_INDEX`) unless `column` (or a filter column + `column` prefix) is indexed. Set to `false` only for small tables. |
| `foreignKeyPolicy` | No | `DENY` | How incoming foreign keys referencing this table are handled: `DENY`, `ALLOW_RESTRICT`, or `ALLOW_CASCADE`. |
| `skipLocked` | No | `false` | When `true`, dialects that support it skip rows currently locked by other transactions instead of waiting. |
| `maxRetriesPerBatch` | No | `0` | Number of retries for a single batch on transient `LOCK_TIMEOUT` or deadlock (`0` to `5`), with short exponential backoff. |

### Cutoff calculation and half-open bounds

Given `baseTime` (an `Instant`), `timeZone`, `retention`, and
`boundaryAlignment`:

1. Convert `baseTime` to `ZonedDateTime` in `timeZone`.
2. Anchor the reference point:
   - `DAY_START`: start of the local calendar day (`00:00:00`). Not allowed when
     `retention` is in `hours`.
   - `HOUR_START`: start of the local hour (`HH:00:00`). Allowed for `hours`
     and `days`.
   - `EXACT`: exact `ZonedDateTime` truncated to seconds (or the column's
     precision).
3. Subtract the retention amount (`hours`, `days`, `months`, or `years`) in
   `timeZone` calendar arithmetic.
4. Format/bind `cutoff` according to the target column's data type:
   - `DATE`: local date (`LocalDate`). `EXACT` and `HOUR_START` are rejected
     (`UNSUPPORTED_ALIGNMENT`) for `DATE` columns.
   - `TIMESTAMP` / `DATETIME` / `DATETIME2` (without time zone): local date-time
     (`LocalDateTime`) in `timeZone`.
   - `TIMESTAMP WITH TIME ZONE` / `DATETIMEOFFSET`: `OffsetDateTime` / `Instant`
     with explicit offset so session time zone cannot shift it.
5. Predicate: `<column> < ?` (bound as `cutoff`).

For a `timestamp with time zone` column, if the anchored boundary falls on a
non-existent or ambiguous local time around a DST transition, planning reports
`LOCAL_TIME_NOT_UNIQUE` (matching partition maintenance).

### Structured filters

Each entry in `filters` specifies `column` and exactly one operator:

- `equals`: single scalar value (bound parameter; `null` is rejected—use
  `isNull: true`).
- `notEquals`: single scalar value.
- `in`: non-empty list of scalar values (max 100 values; bound parameters).
- `isNull`: `true` (`IS NULL`) or `false` (`IS NOT NULL`).

All filter columns are validated against table metadata during planning (column
existence and value-to-column-type conversion). Free-form SQL `where` fragments
are intentionally excluded from v1 to avoid SQL injection, unvalidated
identifiers, and silent type mismatches.

### Validation rules

Unknown YAML keys, wrong value types, duplicate policy `id`s, duplicate target
tables without distinct filters (warning `DUPLICATE_TABLE_TARGET`), or invalid
durations fail before any database connection is opened, reporting the exact
path (for example `policies[0].batchSize`).

---

## Planning (`planRowPurge`)

`planRowPurge` is strictly read-only. For each policy, it:

1. Reads table metadata from the database (using set-based catalog queries, no
   N+1 per-column queries).
2. Validates the target object and prerequisites:
   - Table exists and is a regular (or partitioned) table; views, materialized
     views, and foreign tables are `UNSUPPORTED`.
   - `column` exists and has a supported date/timestamp type (`UNSUPPORTED_COLUMN_TYPE`
     otherwise).
   - Filter columns exist and values convert cleanly (`INVALID_FILTER`).
   - Primary key or `NOT NULL` unique index exists (`NO_UNIQUE_KEY` if absent).
     The chosen chunking key is recorded in the plan target.
   - Index check: if `requireIndex: true`, verifies that an index covers
     `column` as a leading key (or after equality-filtered leading columns).
     Missing index reports `MISSING_INDEX` (`ERROR` when `requireIndex: true`,
     `WARNING` when `requireIndex: false`).
   - Incoming foreign keys:
     - `DENY`: any incoming FK is `REFERENCED_BY_FOREIGN_KEY` (`ERROR`).
     - `ALLOW_RESTRICT`: incoming FKs with `NO ACTION` or `RESTRICT` emit a
       `WARNING`; any `CASCADE` / `SET NULL` / `SET DEFAULT` FK is an `ERROR`
       (`FOREIGN_KEY_CASCADE_DISALLOWED`).
     - `ALLOW_CASCADE`: incoming FKs emit a `WARNING` naming the child tables.
   - `DELETE` triggers: emits `DELETE_TRIGGER_PRESENT` (`WARNING`).
3. Computes `cutoff` from `baseTime` and `timeZone`.
4. Estimates candidate rows according to `countMode`:
   - `BOUNDED` (default): counts up to `maxRowsPerRun + 1` rows using a bounded
     subquery (`SELECT COUNT(*) FROM (SELECT 1 FROM t WHERE ... LIMIT ?) s`).
     Reports `estimatedRows` and `moreRowsExist: true|false`.
   - `EXACT`: runs `SELECT COUNT(*) FROM t WHERE ...`.
   - `NONE`: skips counting (`estimatedRows: null`); useful for very large
     tables where even a bounded scan is undesired during planning.
5. Builds the dialect-specific batch `DELETE` SQL template and records it in
   the plan.

### Plan statuses and JSON format

Each policy receives one status:

| Status | Meaning |
|---|---|
| `NO_CHANGE` | Valid policy, and `estimatedRows == 0` (when counted). |
| `CHANGES` | Valid policy with `action: DELETE` and rows to purge (or `countMode: NONE`). |
| `REPORT_ONLY` | Valid policy without `action` (or rows found in report-only mode). |
| `UNSUPPORTED` | Unsupported database, table kind, or column type. |
| `VALIDATION_FAILED` | Policy or table metadata failed safety checks (e.g. `NO_UNIQUE_KEY`, `MISSING_INDEX`, `REFERENCED_BY_FOREIGN_KEY`). |

The JSON plan (`formatVersion: 1`) contains:

- `baseTime`, `environment`, `database` (`DatabaseIdentity`)
- `policies[]`:
  - `policy` (with resolved defaults) and `policyFingerprint`
  - `stateFingerprint` (product, version, table identity, column type, chunking
    key columns, index presence, incoming FKs)
  - `planId`
  - `target` (schema, table, table OID/ID, expiry column + type, chunking key)
  - `cutoff` (typed value and formatted string)
  - `estimate` (`countMode`, `estimatedRows`, `moreRowsExist`)
  - `operation` (`action`, `sqlTemplate`, `batchSize`, `maxRowsPerRun`, `ready`)
  - `issues[]` (`severity`, `code`, `message`)
- `summary` (counts by status)

---

## Execution (`applyRowPurge`)

### Command and task options

| Setting | Default | Meaning |
|---|---|---|
| `policyFile` | Required | Path to `row-purge-policies.yaml`. |
| `approvedPlanFile` | `null` | Optional JSON plan from `planRowPurge` to enforce before deleting. |
| `runDirectory` | `<dir>/row-purge/runs` | Directory for structured run records. |
| `allowedOperations` | `[]` (none) | Allowed actions: `DELETE`. A policy with `action: DELETE` fails with `NOT_ALLOWED` unless `DELETE` is listed. |
| `lockTimeout` | `PT3S` | Max wait for row/table locks per batch (`1ms` to `PT24H`). |
| `statementTimeout` | `PT30S` | Max execution time per batch statement (`1ms` to `PT24H`). |
| `maxClockSkew` | `PT5M` | Max allowed difference between DB clock and runner clock. Cannot be disabled. |
| `countMode` | `BOUNDED` | Estimation mode used during internal re-plan (`BOUNDED`, `NONE`). |

### Per-table execution flow

Policies run sequentially in file order. Each table runs as follows:

1. **Clock-skew check**: compare DB clock with runner clock; abort the table as
   `NOT_APPLIED` (`CLOCK_SKEW_EXCEEDED`) if skew exceeds `maxClockSkew` or if
   `baseTime` is fixed.
2. **Acquire session-level run lock**: acquire a non-blocking, **session-scoped**
   run lock keyed on the table (distinct lock namespace from partition
   maintenance so both can run independently if needed).
   - *Why session-scoped?* Unlike partition DDL, row purge commits after every
     batch. A transaction-scoped lock would release after batch 1 and allow a
     concurrent run to overlap.
   - If another run holds the lock, record `DEFERRED_CONCURRENT` and continue
     to the next table.
3. **Re-plan under lock**: re-read table metadata, verify permissions
   (`DELETE` and `SELECT` on the target table), and verify `approvedPlanFile`
   if provided (`database`, `tableIdentity`, `policyFingerprint`,
   `stateFingerprint`, `cutoff`, and `action` must match; `estimatedRows` is
   not compared because live data changes).
4. **Write start record**: atomically write the table's `STARTED` record under
   `runDirectory` before executing any `DELETE`. If recording fails, execute
   nothing.
5. **Chunk loop** (auto-commit disabled; one transaction per batch):
   - Set `lockTimeout` and `statementTimeout`.
   - Execute one batch `DELETE` with `batchSize` (or `min(batchSize, remainingBudget)`
     so `maxRowsPerRun` is never exceeded).
   - Commit the batch transaction.
   - Accumulate `deletedRows`, `completedBatches`, and elapsed time.
   - Stop conditions:
     - `batchDeleted == 0` (when `skipLocked == false`): no matching rows
       found (`APPLIED`, or `NO_CHANGE` if `deletedRows == 0`).
     - `batchDeleted == 0` (when `skipLocked == true`): stop with
       `stopReason: NO_UNLOCKED_ROWS` and `remainingRowsMayExist: true`.
       Use `APPLIED` if any rows were deleted, otherwise `DEFERRED_LOCKED`;
       this does not establish that all matching rows have been purged.
     - `batchDeleted < requestedBatchSize` (when `skipLocked == false`): all
       matching rows purged (`APPLIED`).
     - `deletedRows >= maxRowsPerRun`: cap reached (`APPLIED`,
       `deferredByLimit: true`, `stopReason: MAX_ROWS_REACHED`).
     - `elapsed >= maxDurationPerTable`: time budget reached (`APPLIED`,
       `deferredByLimit: true`, `stopReason: MAX_DURATION_REACHED`).
   - If continuing and `pauseBetweenBatches > 0`, sleep for
     `pauseBetweenBatches`.
6. **Release session-level run lock** in `finally` (and restore session
   timeouts; if session state cannot be restored, discard the connection).
7. **Write completion record**: atomically update the table record with final
   status, `deletedRows`, `completedBatches`, `stopReason`, `elapsedMs`,
   `remainingRowsMayExist`, and any failure kind / SQLSTATE.

### Failure handling and `COMMIT_UNCERTAIN`

- **Batch failure (rollback succeeds)**:
  - On `LOCK_TIMEOUT` or deadlock, retry up to `maxRetriesPerBatch` with
    bounded backoff (e.g. 200ms, 500ms, 1000ms).
  - On non-retryable error (e.g. FK constraint violation `23503`, permission
    error, `STATEMENT_TIMEOUT`, or retries exhausted), roll back the current
    batch and stop processing this table.
  - Previously committed batches remain committed. The table result is
    `FAILED` (or `PARTIAL_FAILED` when `deletedRows > 0`), recording exact
    `deletedRows` and `completedBatches`. Other tables continue, and the
    overall command fails.
- **`COMMIT_UNCERTAIN` (connection lost during commit)**:
  - Abort and discard the connection immediately (same connection-safety rule
    as `PartitionApplier`).
  - Do **not** continue executing further batches for this table.
  - Record `COMMIT_UNCERTAIN` with the last confirmed `deletedRows` prior to
    the uncertain batch. Because the predicate `column < cutoff` is idempotent,
    a subsequent run safely deletes any remaining rows without requiring manual
    recovery of the uncertain batch.

### Apply result statuses

| Status | Task succeeds? | Meaning |
|---|---|---|
| `APPLIED` | Yes | One or more rows deleted; completed or cleanly stopped at a cap or `NO_UNLOCKED_ROWS`. Inspect `stopReason` and `remainingRowsMayExist` for unfinished work. |
| `NO_CHANGE` | Yes | Zero matching rows found (or report-only policy without `action`). |
| `NOT_ALLOWED` | No | Policy requests `DELETE` but `allowedOperations` does not include `DELETE`. |
| `NOT_APPLIED` | No | Precondition failed (plan issue, clock skew, approved plan mismatch, missing permissions). |
| `DEFERRED_CONCURRENT` | No | Another run holds the session run lock for this table. |
| `DEFERRED_LOCKED` | Yes | No rows deleted with `skipLocked: true`; matching locked rows may remain for a later run. |
| `PARTIAL_FAILED` | No | Some batches committed (`deletedRows > 0`), then a later batch failed and rolled back. |
| `FAILED` | No | Failed before any batch committed. |
| `COMMIT_UNCERTAIN` | No | Commit outcome of a batch is unknown; connection discarded and table stopped. |

### Run records layout

```text
row-purge/runs/
  20261222T120000Z-<run id>/
    run.json
    <plan id>.json
```

Same atomic temp-file replacement and no-credentials rules as partition
maintenance.

---

## Dialect-specific chunk deletion strategies

Each dialect provides a `RowPurgeSupport` implementation via
`Dialect.createRowPurgeSupport()`. All SQL generation stays in the owning
`sqlapp-core-{db}` module.

The following strategies intentionally omit `ORDER BY`. Unique keys identify
candidate rows where the dialect needs a subquery; they do not prescribe the
deletion order. No keyset cursor is required. Actual throughput must be checked
with representative indexes, data distributions, and execution plans.

| Database | Batch `DELETE` strategy | Session run lock | `skipLocked` |
|---|---|---|---|
| **PostgreSQL** (10+) / **YugabyteDB** | `DELETE FROM s.t WHERE (pk1, ...) IN (SELECT pk1, ... FROM s.t WHERE <pred> LIMIT ? [FOR UPDATE SKIP LOCKED])` (or `ctid` for single non-partitioned table when `skipLocked` is false) | `pg_try_advisory_lock(k1, k2)` / `pg_advisory_unlock(k1, k2)` | Supported (`FOR UPDATE SKIP LOCKED`) |
| **MySQL** (8.0+) / **MariaDB** (10.5+) | `DELETE FROM db.t WHERE <pred> LIMIT ?` (when `skipLocked: true` on MySQL 8.0.1+, two-step `SELECT pk ... WHERE <pred> LIMIT ? FOR UPDATE SKIP LOCKED` + `DELETE WHERE (pk) IN (...)` in the same transaction) | `GET_LOCK(name, 0)` / `RELEASE_LOCK(name)` | Supported on MySQL 8.0.1+ (`SKIP LOCKED`) |
| **SQL Server** (2016 SP1+) | `DELETE TOP (?) FROM s.t WHERE <pred>`; `skipLocked: true` uses `READPAST` with hints appropriate to the database's isolation settings | `sp_getapplock(..., @LockOwner='Session', @LockTimeout=0)` / `sp_releaseapplock` | Supported (`READPAST`) |
| **Oracle** (18c+) | `DELETE FROM s.t WHERE ROWID IN (SELECT ROWID FROM s.t WHERE <pred> AND ROWNUM <= ?)` | `DBMS_LOCK` (when permitted) or in-JVM cooperative lock | Deferred (requires `SELECT ... FOR UPDATE SKIP LOCKED` cursor) |
| **Db2 LUW** | `DELETE FROM (SELECT 1 FROM s.t WHERE <pred> FETCH FIRST ? ROWS ONLY)` | In-JVM cooperative lock (or `DBMS_LOCK`) | `SKIP LOCKED DATA` (optional) |
| **H2** (test/embedded) | `DELETE FROM s.t WHERE <pred> LIMIT ?` | In-JVM cooperative lock | Not supported (`UNSUPPORTED_OPTION` if enabled) |
| **ClickHouse / Vertica** | Not supported (`UNSUPPORTED`) | — | — |

### Handling `skipLocked: true` without infinite loops

When `skipLocked: true`, a batch may skip locked rows and delete fewer than
`batchSize` rows even though more expired rows exist later in the table, or it
may encounter only locked rows (`batchDeleted == 0`).

No ordering or keyset cursor is needed to terminate the loop:

- Each successful non-empty batch deletes rows and consumes the finite
  `maxRowsPerRun` budget. `maxDurationPerTable` provides an additional soft
  budget; statement timeouts and bounded retries also apply.
- A partial non-empty batch continues within those budgets. A zero-row batch
  stops immediately with `NO_UNLOCKED_ROWS`; it is not retried in a busy loop.
- Set `remainingRowsMayExist: true` when stopping at either cap or at
  `NO_UNLOCKED_ROWS`. Skipped rows are eligible again on the next scheduled
  run; completion is not guaranteed while other transactions keep them locked.

---

## Module architecture and APIs

Follows the repository module boundaries (`AGENTS.md`):

- **`sqlapp-core`** (`dev.sqlapp.data.db.purge`):
  - Model & policy: `RowPurgePolicy`, `RowPurgeRetention`, `RowPurgeFilter`,
    `RowPurgeAction`, `ForeignKeyPolicy`, `BoundaryAlignment`, `CountMode`
  - Planning: `RowPurgePlanner`, `RowPurgePlan`, `RowPurgePolicyResult`,
    `RowPurgePlanIssue`, `RowPurgeApprovedPlan`, `RowPurgePlanOptions`
  - Execution: `RowPurgeApplier`, `RowPurgeApplyOptions`, `RowPurgeApplyResult`,
    `RowPurgeTableResult`, `RowPurgeRunRecorder`
  - Dialect SPI: `RowPurgeSupport` (returned by `Dialect.createRowPurgeSupport()`,
    default `null` meaning unsupported)
  - Shared primitives: reuse `DatabaseIdentity` and `ParentTableIdentity` (or
    extract shared lock/identity/recorder utilities into a neutral package if
    clean).
- **`sqlapp-core-{db}`** (`dev.sqlapp.data.db.dialect.{db}.purge`):
  - Dialect-specific `RowPurgeSupport` implementations (SQL templates, session
    locks, timeouts, clock query, permission check, metadata inspection for
    indexes/FKs/triggers).
- **`sqlapp-command`** (`dev.sqlapp.data.db.command.purge`):
  - `RowPurgePolicyFile` (YAML parser & strict validator)
  - `PlanRowPurgeCommand`
  - `ApplyRowPurgeCommand`
  - `RowPurgePlanFile` / `RowPurgeFileRunRecorder` (JSON serialization)
- **`sqlapp-gradle-plugin`** (`dev.sqlapp.gradle.plugins`):
  - `PlanRowPurgeTask` (`planRowPurge`)
  - `ApplyRowPurgeTask` (`applyRowPurge`)

### Gradle usage example

```groovy
planRowPurge {
    dataSource {
        jdbcUrl = providers.environmentVariable('SQLAPP_JDBC_URL')
        username = providers.environmentVariable('SQLAPP_DB_USER')
        password = providers.environmentVariable('SQLAPP_DB_PASSWORD')
    }
    policyFile = file('row-purge-policies.yaml')
    outputFile = layout.buildDirectory.file('row-purge/plan.json')
}

applyRowPurge {
    dataSource {
        jdbcUrl = providers.environmentVariable('SQLAPP_JDBC_URL')
        username = providers.environmentVariable('SQLAPP_DB_USER')
        password = providers.environmentVariable('SQLAPP_DB_PASSWORD')
    }
    policyFile = file('row-purge-policies.yaml')
    allowedOperations = ['DELETE']
}
```

---

## Testing strategy

1. **Unit tests (`sqlapp-core`, `sqlapp-command`)**:
   - Cutoff boundary arithmetic across `DAY_START`, `HOUR_START`, `EXACT`,
     leap years, month-end dates, DST transitions (`LOCAL_TIME_NOT_UNIQUE`),
     and `retention: 0` (`expires_at` use case).
   - YAML validation error reporting (paths, unknown keys, invalid ranges).
   - `policyFingerprint` and `stateFingerprint` stability and change detection.
   - Chunk loop termination: exact multiple of `batchSize`, partial last batch,
     `maxRowsPerRun` cap, `maxDurationPerTable` cap, `LOCK_TIMEOUT` retry and
     exhaustion, `COMMIT_UNCERTAIN` connection abort, unordered `skipLocked`
     batches, continuation after partial batches, and immediate zero-row stop
     with `NO_UNLOCKED_ROWS` / `DEFERRED_LOCKED` reporting.
   - SQL generation uses bounded deletion without `ORDER BY` or a keyset
     predicate, including SQL Server's direct `DELETE TOP (?)` strategy.
2. **In-memory integration tests (H2)**:
   - End-to-end `PlanRowPurgeCommand` and `ApplyRowPurgeCommand` including
     composite PKs, structured `filters`, `approvedPlanFile` match/mismatch,
     `MISSING_INDEX`, `REFERENCED_BY_FOREIGN_KEY`, and run record persistence.
   - Gradle TestKit tests for `planRowPurge` and `applyRowPurge`.
3. **Real-database verification (Docker, opt-in)**:
   - PostgreSQL, MySQL, MariaDB, SQL Server, Oracle: verify session lock
     concurrency (`DEFERRED_CONCURRENT`), `lockTimeout` / `statementTimeout`
     enforcement, `skipLocked` with a concurrent transaction holding a row
     lock, index/FK/trigger catalog inspection, and query count assertions (no
     N+1 metadata queries).

---

## Phased delivery

- **Phase 1**: Core model, planner, applier, run recorder, commands, Gradle
  tasks, H2 support (for tests), and **PostgreSQL** support.
- **Phase 2**: **MySQL / MariaDB**, **SQL Server**, and **Oracle** support.
- **Phase 3**: **Db2 LUW / SAP HANA / Informix / YugabyteDB** support, and
  evaluation of `ARCHIVE_AND_DELETE` (move rows to archive table before
  deleting) and optional replica-lag throttling.

---

## Open questions for review

1. **Naming**: `planRowPurge` / `applyRowPurge` vs. `planRowRetention` /
   `applyRowRetention` vs. `planTablePurge` / `applyTablePurge`.
2. **Shared infrastructure**: should `DatabaseIdentity`, `FileRunRecorder`, and
   timeout/clock/lock helpers stay in `dev.sqlapp.data.db.partition` and be
   reused, or be extracted to a shared `dev.sqlapp.data.db.maintenance` package
   (allowed before 1.0)?
3. **Default `foreignKeyPolicy`**: is `DENY` the right default, or should
   `ALLOW_RESTRICT` be the default with a warning?
4. **Free-form `where` clause**: is structured `filters` sufficient for v1, or
   do common real-world cases require an opt-in raw SQL `where` expression?
5. **PostgreSQL chunking**: prefer PK-based subquery (`WHERE (pk) IN (SELECT pk ... LIMIT ?)`)
   for uniformity across regular and partitioned tables, or `ctid` for regular
   tables when `skipLocked: false`?
