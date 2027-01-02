# Row purge maintenance: chunked deletion of expired rows

Status: partially implemented (initially proposed 2026-12-22).

Implemented for PostgreSQL 10+ and H2 2.x (2026-12-25), as the `rowPurge`
section of the [unified maintenance](maintenance.md) tasks `planMaintenance`
and `applyMaintenance`; see the [row purge guide](../gradle-plugin/row-purge.md).
Implemented: live metadata, `BOUNDED`/`EXACT`/`NONE` counts, fingerprints and
approved plans, batch deletion, run records, the shared run lock, and the
dialect SPI `RowPurgeSupport`. The other databases in the
[strategy table](#dialect-specific-chunk-deletion-strategies) remain proposed.
Differences from the text below, which keeps the original proposal:

- There are no `planRowPurge` / `applyRowPurge` tasks and no `row-purge/runs`
  directory: the policies are the `rowPurge` section of `maintenance.yaml`,
  the records are `rowPurge-<plan id>.json` in the shared run directory, and
  the deletion is allowed by `allowedOperations = ['ROW_DELETE']` instead of
  `allowDelete`.
- `NOT_ALLOWED`, `DEFERRED_CONCURRENT` and `DEFERRED_LOCKED` do not fail the
  task, following the common status categories of
  [maintenance](maintenance.md#statuses-and-exit-code).
- PostgreSQL needs no key (since 2026-12-26): it deletes from a regular table
  without inheritance children by statement-local `ctid`
  (`postgres-ctid-for-update`), and from a partitioned table or a table with
  inheritance children by statement-local `(tableoid, ctid)`
  (`postgres-tableoid-ctid-for-update`).
- H2 uses `DELETE ... FETCH FIRST ? ROWS ONLY` and identifies a table by its
  schema and name: a table dropped and created again under the same name is not
  noticed.
- `BOUNDED` reports at most `maxRowsPerRun` rows; `moreRowsExist` says whether
  more exist.

The Java common path is a report-only
`new RowPurgePolicy(id, tableName, column, timeZone, retention)`; use
`withAction(RowPurgeAction.DELETE)` to request deletion explicitly. The full
constructor accepts catalog/schema identity, filters, alignment, and optional
`RowPurgePolicy.Execution` settings. YAML keeps execution settings flat as shown
below. `RowPurgeCutoff.compute(policy, column, baseTime)` uses the shared Schema
`Column` type without JDBC access; `live.effectiveWithApproval(approved)` only
compares typed bounds and does not replace the other apply safety checks.

`new RowPurgePlanner().plan(policy, metadata, baseTime)` validates one policy;
the list overload preserves policy order and checks duplicate IDs and resolved
targets. `metadata` is a bulk collection of `RowPurgeTableMetadata` supplied by
the future dialect inspector. Each entry contains the canonical Schema `Table`,
an explicit table kind and optional `RowPurgeBatchStrategy`, verified range-index
names, complete incoming FKs and DELETE-trigger names, and dialect diagnostics.
Unknown metadata must be an error, not an empty list implying absence. The
shared stage performs no JDBC access or SQL parsing, uses count mode `NONE`,
and always returns `readyForExecution() == false`. It does not yet produce an
`approvedPlanFile` artifact.

Identifiers at this stage match the canonical Schema names exactly, including
case; no case-insensitive fallback merges distinct quoted identifiers. Dialect
input folding and quoting resolution remain part of live metadata integration.
Resolved targets and converted filter values are retained independently of
mutable input Tables. Shared converters retain their existing conversion policy
(including fractional-to-integer truncation); failed or null conversions report
`INVALID_FILTER`. JDBC temporal results become immutable `java.time` values;
unsupported mutable converted values are rejected rather than bound unchanged.

Builds on the [partition maintenance guide](../gradle-plugin/partition-maintenance.md),
[partition retirement](partition-retirement.md), and
[design principles](design-principles.md).

## Problem and scope

Partition maintenance (`planMaintenance` / `applyMaintenance`)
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
DML-specific risks (locking, bounded deletion, index verification, foreign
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
- **Tables without a usable batch strategy**: a primary key or `NOT NULL`
  unique key is required only when the selected dialect strategy needs one.
  Native bounded deletion and supported statement-local row locators may
  operate on keyless tables; locators are never persisted across batches.
- **Analytical engines (ClickHouse, Vertica, Databricks, Dr.Sum)**: row-level
  chunked `DELETE` is an anti-pattern on these engines, whose mutations are
  asynchronous (ClickHouse) or whose range scans use zone maps or file
  statistics rather than indexes (Vertica, Databricks, Dr.Sum), so the
  `requireIndex` check cannot pass honestly; use
  [auto-created partition retention](partition-auto-retention.md) instead.
  Databricks cannot run the batches at all: a Delta `DELETE` takes no row
  limit, and the Databricks JDBC driver keeps auto commit on after
  `setAutoCommit(false)`, so a batch could not be rolled back. One
  `DELETE ... WHERE` followed by `VACUUM` is its retention. Dr.Sum is a
  read-mostly analytical store loaded by its own tools; no documented
  bounded `DELETE` or transaction semantics were found.
- **HiRDB**: deferred. Its `DELETE` has no row limit clause, so a batch would
  need a key-based subquery, and no server is available for verification.
  DuckDB is supported although it also scans by zone maps: it is mostly an
  embedded work database without partitions, where deleting old rows is the
  only retention, so a policy plans with `requireIndex: false` and a
  `MISSING_INDEX` warning rather than being refused.
- **Cloud Spanner**: out of scope. Spanner's own row deletion policy (TTL),
  which the Schema model already reads, generates and migrates, is its
  retention mechanism and needs no batching, approval or run lock. Batched
  deletion would also have to bound mutations per commit, including the rows
  of interleaved children deleted with their parent, and the emulator allows
  one read-write transaction at a time, so concurrent runs could not be
  verified locally.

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
4. **Direct-row caps**: `batchSize` bounds directly deleted target rows per
   transaction and `maxRowsPerRun` bounds them per run;
   `maxDurationPerTable` is a soft wall-clock budget. Reaching a cap stops
   cleanly and defers remaining rows to the next scheduled run. Cascaded
   deletes, `SET NULL` / `SET DEFAULT`, and trigger side effects are not counted
   or bounded by these row caps. Warnings must disclose this limitation.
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
8. **Protect the deletion predicate**: every strategy must preserve expiry and
   filter conditions from candidate selection through deletion. Use candidate
   row locks held through deletion, target-side predicate revalidation, or both,
   according to verified dialect semantics. A key or row-locator match alone
   must never authorize deleting a row that no longer meets the predicate.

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
| `batchSize` | No | `1000` | Maximum directly deleted target rows per batch transaction (`1` to `100000`); indirect FK/trigger changes are excluded. |
| `maxRowsPerRun` | No | `100000` | Maximum total directly deleted target rows for this table in one run (`>= batchSize` recommended; must be `>= 1`); indirect FK/trigger changes are excluded. |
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
     and `days`; rejected for `months` and `years`.
   - `EXACT`: local date-time of the reference instant truncated down to whole
     seconds. The initial implementation uses second precision for all expiry
     columns, so truncation never widens the deletion predicate.
3. Subtract the retention amount (`hours`, `days`, `months`, or `years`) in
   local calendar arithmetic. This includes local wall-clock hours, not elapsed
   hours on the instant timeline. Month/year subtraction clamps the day to the
   last valid day of the target month when necessary. Resolve a zoned result
   only after subtraction; never silently adjust a DST gap or overlap.
4. Format/bind `cutoff` according to the target column's data type:
   - `DATE`: local date (`LocalDate`). `EXACT` and `HOUR_START` are rejected
     (`UNSUPPORTED_ALIGNMENT`) for `DATE` columns.
   - `TIMESTAMP` / `DATETIME` / `DATETIME2` (without time zone): local date-time
     (`LocalDateTime`) in `timeZone`.
   - `TIMESTAMP WITH TIME ZONE` / `DATETIMEOFFSET`: `OffsetDateTime` / `Instant`
     with explicit offset so session time zone cannot shift it.
5. Predicate: `<column> < ?` (bound as `cutoff`).

For a `timestamp with time zone` column, if either the anchored reference or
the final cutoff falls on a non-existent or ambiguous local time around a DST
transition, computation fails with `LOCAL_TIME_NOT_UNIQUE`; planning must
report that issue (matching partition maintenance). Local timestamp values
remain local and are not converted using a guessed offset.

Unlike partition retention, which counts retained partition periods, row
retention allows zero for already-expired values. For an `expires_at` policy
that should include values earlier today, choose `retention: { days: 0 }` and
`boundaryAlignment: EXACT`; the default `DAY_START` only reaches midnight.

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

Unknown YAML keys, wrong value types, duplicate policy `id`s, or invalid
durations fail before any database connection is opened, reporting the exact
path (for example `policies[0].batchSize`).

Table resolution and metadata-dependent validation happen after connection.
After resolving catalog, schema, and table identity, duplicate targets without
distinct filters emit `DUPLICATE_TABLE_TARGET` as a warning, not an error.

---

## Planning (`planRowPurge`)

### Command and task options

| Setting | Default | Meaning |
|---|---|---|
| `dataSource` | Required | Target JDBC connection configuration, as in the Gradle example. Credentials are excluded from plans and records. |
| `policyFile` | Required | Path to `row-purge-policies.yaml`. |
| `outputFile` | Required | Destination JSON plan file. |
| `baseTime` | Runner clock at plan start | Optional ISO-8601 instant for reproducible planning; fixed values are allowed for planning only. |
| `environment` | `null` | Optional descriptive environment label stored in the plan; it does not replace database identity checks. |
| `countMode` | `BOUNDED` | Candidate estimation: `BOUNDED`, `EXACT`, or `NONE`. This is a command option, not a policy setting. |

### Planning flow

`planRowPurge` is strictly read-only. For each policy, it:

1. Reads table metadata from the database (using set-based catalog queries, no
   N+1 per-column queries).
2. Validates the target object and prerequisites:
   - Table exists and is a regular (or partitioned) table; views, materialized
     views, and foreign tables are `UNSUPPORTED`.
   - `column` exists and has a supported date/timestamp type (`UNSUPPORTED_COLUMN_TYPE`
     otherwise).
   - Filter columns exist and values convert cleanly (`INVALID_FILTER`).
   - Select a supported bounded deletion strategy. Only strategies using a
     logical key require a primary key or `NOT NULL` unique index
     (`NO_UNIQUE_KEY` if absent). Record the strategy and its optional row
     identity columns; native row limits do not require a unique key.
   - Index check: if `requireIndex: true`, verifies that an index covers
     `column` as a leading key (or after equality-filtered leading columns).
     Missing index reports `MISSING_INDEX` (`ERROR` when `requireIndex: true`,
     `WARNING` when `requireIndex: false`).
     The initial shared stage accepts only enabled, unfiltered, whole-column
     indexes whose range suitability was verified by the metadata provider.
     Only `equals` filters satisfy leading columns; `in`, `notEquals`, and
     null predicates do not. Expression, included, or prefix-length elements
     cannot stand in for a leading key column. More advanced index implication
     checks are deferred. Unique-key strategies exclude nullable, partial,
     expression and disabled keys; constraints additionally require confirmed
     enforcement and non-deferrability. Constraint-backed indexes with unknown
     or deferred deferrability cannot bypass that check.
   - Incoming foreign keys:
     - `DENY`: any incoming FK is `REFERENCED_BY_FOREIGN_KEY` (`ERROR`).
     - `ALLOW_RESTRICT`: incoming FKs with `NO ACTION` or `RESTRICT` emit a
       `WARNING`; any `CASCADE` / `SET NULL` / `SET DEFAULT` FK is an `ERROR`
       (`FOREIGN_KEY_CASCADE_DISALLOWED`). Referenced candidate rows may fail
       the entire batch; they are not skipped automatically. Later runs may
       fail again until the references are removed, regardless of row order.
     - `ALLOW_CASCADE`: incoming FKs emit a `WARNING` naming the child tables
       and explaining that indirect changes are outside the direct-row caps.
   - `DELETE` triggers: emits `DELETE_TRIGGER_PRESENT` (`WARNING`), including
     the same limitation on side effects. Pre-counting child rows would only
     estimate impact and cannot guarantee a cap under concurrent changes.
   - Validate strategy-specific execution prerequisites, including binary-log
     mode for MySQL and isolation settings for SQL Server (see below).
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
| `NO_CHANGE` | Valid policy with `action: DELETE` and `estimatedRows == 0` (when counted). |
| `CHANGES` | Valid policy with `action: DELETE` and rows to purge (or `countMode: NONE`). |
| `REPORT_ONLY` | Valid policy without `action`, regardless of its row estimate. |
| `UNSUPPORTED` | Unsupported database, table kind, or column type. |
| `VALIDATION_FAILED` | Policy or table metadata failed safety checks (e.g. `NO_UNIQUE_KEY`, `MISSING_INDEX`, `REFERENCED_BY_FOREIGN_KEY`). |

The JSON plan (`formatVersion: 1`) contains:

- `baseTime`, `environment`, `database` (`DatabaseIdentity`)
- `policies[]`:
  - `policy` (with resolved defaults) and `policyFingerprint`
  - `stateFingerprint` (product, version, table identity, column type,
    batch strategy, optional row identity columns, index presence, incoming
    FKs, and strategy-specific execution prerequisites)
  - `planId`
  - `target` (catalog, schema, table, table OID/ID, expiry column + type,
    batch strategy, optional row identity columns, run lock strategy)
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
| `dataSource` | Required | Target JDBC connection configuration, as for planning. |
| `policyFile` | Required | Path to `row-purge-policies.yaml`. |
| `approvedPlanFile` | `null` | Optional JSON plan from `planRowPurge` to enforce before deleting. |
| `runDirectory` | `<dir>/row-purge/runs` | Directory for structured run records. |
| `allowedOperations` | `[]` (none) | Allowed actions: `DELETE`. A policy with `action: DELETE` fails with `NOT_ALLOWED` unless `DELETE` is listed. |
| `lockTimeout` | `PT3S` | Max wait for row/table locks per batch (`1ms` to `PT24H`). |
| `statementTimeout` | `PT30S` | Max execution time per batch statement (`1ms` to `PT24H`). |
| `maxClockSkew` | `PT5M` | Max allowed difference between DB clock and runner clock. Cannot be disabled. |
| `countMode` | `BOUNDED` | Estimation mode used during internal re-plan (`BOUNDED`, `NONE`). |

Apply does not expose a fixed `baseTime`; lower-level APIs must reject one
before DML. It uses a live runner time and the clock-skew guard. `EXACT`
counting is planning-only to avoid an unnecessary full count before deletion.
The optional `environment` label has the same meaning as for planning.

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
   if provided. `database`, `tableIdentity`, `policyFingerprint`,
   `stateFingerprint`, and `action` must match. Compare typed cutoffs using
   the expiry column's comparison semantics: require
   `approved.cutoff <= live.cutoff`, then use `approved.cutoff` as the
   effective cutoff for every batch. Without approval, use `live.cutoff`.
   A future approved cutoff fails with `APPROVED_CUTOFF_IN_FUTURE`.
   `estimatedRows` is not compared because live data changes. Record
   `liveCutoff`, `approvedCutoff` (`null` without approval), `effectiveCutoff`,
   and the approved plan ID in the run record.
   This supports `EXACT` and boundary crossings without widening the approved
   predicate. Approval fixes the predicate and limits, not a snapshot of row
   identities; it supplies no fixed execution clock and does not bypass the
   clock-skew guard.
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
     - `batchDeleted == 0` (when `skipLocked == false`): stop with
       `stopReason: NO_ROWS_DELETED` (`APPLIED`, or `NO_CHANGE` if
       `deletedRows == 0`). This observes no deletion in this batch; it does
       not prove that no matching rows remain under concurrent changes or
       trigger suppression. Set `remainingRowsMayExist: true` conservatively.
     - `batchDeleted == 0` (when `skipLocked == true`): stop with
       `stopReason: NO_UNLOCKED_ROWS` and `remainingRowsMayExist: true`.
       Use `APPLIED` if any rows were deleted, otherwise `DEFERRED_LOCKED`;
       this does not establish that all matching rows have been purged.
     - A non-empty partial batch continues within the row and time budgets,
       including when `skipLocked == false`; a short batch is not proof of
       exhaustion.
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
  - A deferred FK violation reported by `commit()` is a known batch failure,
    not automatically `COMMIT_UNCERTAIN`. Roll back and classify it as above
    when the outcome is known. Reserve `COMMIT_UNCERTAIN` for an actually
    unknown commit outcome, not every exception from `commit()`.
  - Failed and partially failed runs report `remainingRowsMayExist: true`.
- **`COMMIT_UNCERTAIN` (connection lost during commit)**:
  - Abort and discard the connection immediately (same connection-safety rule
    as `PartitionApplier`).
  - Do **not** continue executing further batches for this table.
  - Record `COMMIT_UNCERTAIN` with `remainingRowsMayExist: true` and the last
    confirmed `deletedRows` prior to the uncertain batch. Because the predicate
    `column < cutoff` is idempotent,
    a subsequent run safely deletes any remaining rows without requiring manual
    recovery of the uncertain batch.

### Apply result statuses

| Status | Task succeeds? | Meaning |
|---|---|---|
| `APPLIED` | Yes | One or more rows deleted; cleanly stopped at a cap, `NO_ROWS_DELETED`, or `NO_UNLOCKED_ROWS`. Inspect `stopReason` and `remainingRowsMayExist`; successful execution does not guarantee exhaustion. |
| `NO_CHANGE` | Yes | No rows deleted in the observed batch, or a report-only policy without `action`; this is not a guarantee that no matching rows remain. |
| `NOT_ALLOWED` | No | Policy requests `DELETE` but `allowedOperations` does not include `DELETE`. |
| `NOT_APPLIED` | No | Precondition failed (plan issue, clock skew, approved plan mismatch, missing permissions). |
| `DEFERRED_CONCURRENT` | No | Another run holds the session run lock for this table. |
| `DEFERRED_LOCKED` | Yes | No rows deleted with `skipLocked: true`; matching locked rows may remain for a later run. |
| `PARTIAL_FAILED` | No | Some batches committed (`deletedRows > 0`), then a later batch failed and rolled back. |
| `FAILED` | No | Execution failed with no confirmed committed batches, after preconditions passed (for example the first DELETE or its commit was rejected). |
| `COMMIT_UNCERTAIN` | No | Commit outcome of a batch is unknown; connection discarded and table stopped. |

Known precondition failures, including permissions checked after acquiring the
run lock, are `NOT_APPLIED`. `FAILED` covers execution or operational failures
after preconditions passed, such as failure to persist the start record.
Report-only and precondition-failure records do not claim exhaustion;
`remainingRowsMayExist` is `true` unless a separate observation establishes
otherwise. `false` means only that a separate candidate observation found no
matching rows visible to that transaction at that time; it never guarantees
future absence. A zero-row DELETE alone is not such proof. Completion-record failures
must fail the command and retain the known committed counts in the returned
result; they must not be reported as a rolled-back deletion.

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
| **PostgreSQL** (10+, implemented) | Regular tables: `d.ctid = ANY (ARRAY(SELECT c.ctid ... LIMIT ? FOR UPDATE [SKIP LOCKED]))` and the predicate on `d`. Partitioned tables and tables with inheritance children: `WITH b (o, l) AS (SELECT c.tableoid, c.ctid ... FOR UPDATE ...)`, then `d.ctid = ANY (ARRAY(SELECT l FROM b))` and the pair as text, `concat(d.tableoid::text, ',', d.ctid::text) IN (SELECT concat(o::text, ',', l::text) FROM b)` (not `\|\|`, which is `OR` in a MySQL-compatible openGauss database). No key is needed. See the measurements below | `pg_try_advisory_lock(k1, k2)` / `pg_advisory_unlock(k1, k2)` | Supported (`FOR UPDATE SKIP LOCKED`) |
| **MySQL** (8.0+, implemented) / **MariaDB** (10.5+, implemented) | `DELETE FROM db.t WHERE <pred> LIMIT ?` on InnoDB tables; logging prerequisites below apply; verified on MySQL 8.4 and MariaDB 10.5 and 11.4 | `GET_LOCK(name, 0)` / `RELEASE_LOCK(name)`, shared with partition maintenance | Not supported in v1 (`UNSUPPORTED_OPTION`); the two-step strategy below is deferred |
| **SQL Server** (2016 SP1+, implemented) | `DELETE TOP (?) FROM s.t WHERE <pred>`; `skipLocked` is refused, see below; verified on SQL Server 2017 and 2022 | `sp_getapplock(..., @LockOwner='Session', @LockTimeout=0)` / `sp_releaseapplock` | Not supported (`UNSUPPORTED_OPTION`): `READPAST` skips only the locks of the index read |
| **Oracle** (18c dialect+, implemented) | `DELETE FROM s.t WHERE <pred> AND ROWNUM <= ?`; verified on Oracle 18c XE and 23ai, including concurrent updates | `DBMS_LOCK` when executable, otherwise in-JVM cooperative lock with `IN_JVM_RUN_LOCK`; shared with partition maintenance | Deferred (requires `SELECT ... FOR UPDATE SKIP LOCKED` cursor) |
| **Db2 LUW** (11.5+, implemented) | Searched `DELETE FROM s.t WHERE <pred> FETCH FIRST CAST(? AS INTEGER) ROWS ONLY`; verified on Db2 11.5 and 12.1 | `DBMS_LOCK` on Db2 12+, otherwise in-JVM cooperative lock with `IN_JVM_RUN_LOCK`; shared with partition maintenance | Not supported in v1 (`UNSUPPORTED_OPTION`) |
| **SAP HANA** (2.0+, implemented) | `DELETE FROM s.t WHERE k IN (SELECT k FROM s.t WHERE <pred> LIMIT ?) AND <pred>`; needs a unique key; verified on SAP HANA express 2.0, including concurrent updates | In-JVM cooperative lock with `IN_JVM_RUN_LOCK`; shared with partition maintenance | Not supported in v1 (`UNSUPPORTED_OPTION`) |
| **Informix** (14.10, implemented) | Not fragmented: `DELETE FROM t WHERE rowid IN (SELECT x.r FROM (SELECT FIRST ? c.rowid AS r FROM t AS c WHERE <pred c>) AS x) AND <pred>` (`informix-rowid-first`), no key needed. Fragmented (no `rowid`): the same by a unique key (`informix-key-first`). `FIRST` is accepted only in the derived table (error -944 in an `IN` subquery); verified on 14.10.FC9W1DE | In-JVM cooperative lock with `IN_JVM_RUN_LOCK`, shared with partition maintenance | Not supported (`UNSUPPORTED_OPTION`) |
| **openGauss** (5.0+, PG, A, B and C compatibility, implemented) | The PostgreSQL `ctid` strategies, with the `ROWS FROM` of the catalog query replaced by `unnest` and `relkind` read with `parttype`; only valid `btree` / `ubtree` indexes count; verified on 5.0.0, 6.0.0 and 7.0.0-RC3 (B and C on 7.0.0-RC3). The shared SQL concatenates with `concat()`, not `\|\|`, which is `OR` in B, and reads booleans as text, since B returns `1` | `pg_try_advisory_lock(k1, k2)`, shared with partition maintenance | Supported (`FOR UPDATE SKIP LOCKED`); `lockwait_timeout` and `update_lockwait_timeout` end lock waits (`YY003`) |
| **Firebird** (4.0+, implemented) | `DELETE FROM t WHERE <pred> ROWS ?` (`firebird-delete-rows`); persistent tables only; verified on 4.0 and 5.0. Firebird 3.0 not supported: no time zone for the clock check and no statement timeout | In-JVM cooperative lock with `IN_JVM_RUN_LOCK`; `lockTimeout` is `isc_tpb_lock_timeout` | Not supported (`UNSUPPORTED_OPTION`) |
| **H2** (test/embedded, implemented) | `DELETE FROM s.t WHERE <pred> FETCH FIRST ? ROWS ONLY` | In-JVM cooperative lock | Not supported (`UNSUPPORTED_OPTION` if enabled) |
| **HSQLDB** (2.4+, embedded, implemented) | `DELETE FROM s.t WHERE <pred> LIMIT ?` (`hsqldb-delete-limit`); verified on 2.7.4. No lock wait timeout, and the query timeout does not end a lock wait | In-JVM cooperative lock with `IN_JVM_RUN_LOCK` | Not supported (`UNSUPPORTED_OPTION`) |
| **SQLite** (3.37+, embedded, implemented) | `DELETE FROM s.t WHERE rowid IN (SELECT rowid FROM s.t WHERE <pred> LIMIT ?) AND <pred>` (`sqlite-rowid-in`); `WITHOUT ROWID` tables by primary key (`sqlite-key-in`); the cutoff is compared as `date(?)` / `datetime(?)` against ISO-8601 text, and as Unix seconds or epoch milliseconds (`RowPurgeStatement.EpochCutoff`, in the policy time zone) against an integer; verified with sqlite-jdbc 3.53 | In-JVM cooperative lock with `IN_JVM_RUN_LOCK`; `PRAGMA busy_timeout` is the shorter of the two timeouts | Not supported (`UNSUPPORTED_OPTION`): a write locks the database |
| **DuckDB** (2.0, embedded, implemented) | `DELETE FROM s.t WHERE rowid IN (SELECT rowid FROM s.t WHERE <pred> LIMIT ?) AND <pred>` (`duckdb-rowid-in`); no range index (zone maps), so `requireIndex: false`; verified with duckdb_jdbc 2.0.0.1 | In-JVM cooperative lock with `IN_JVM_RUN_LOCK`; a DuckDB file has one writing process | Not supported; DuckDB does not wait: a conflicting write fails at once and is retried as `LOCK_TIMEOUT`, but DuckDB finds the conflict only for a change to an indexed column, so an uncommitted change to another column is lost with the row (`CONCURRENT_UPDATE_UNDETECTED` warning); `statementTimeout` is the JDBC query timeout |
| **SAP ASE** (15.7+, implemented) | `declare @n int select @n = ? set rowcount @n delete from s.t where <pred> set rowcount 0` (`sybase-set-rowcount`): `TOP` takes only a literal, `set rowcount` a variable; no key needed; tables with an enabled delete trigger are refused, because `set rowcount` also limits the statements of the trigger; the bounded count is exact; cutoff and filter values are bound as `java.sql` values for jTDS; verified on 16.0 SP03 with jTDS 1.3.1, with all-pages, data-rows and round-robin partitioned tables | In-JVM cooperative lock with `IN_JVM_RUN_LOCK`; `lockTimeout` is `set lock wait` in whole seconds; `set rowcount 0` and the lock wait are put back after each table, because a failed batch leaves its row count on the session | Not supported (`UNSUPPORTED_OPTION`) |
| **Db2 for z/OS** (12 FL500+, 13; implemented, not tested on a server) | `DELETE FROM s.t WHERE <pred> FETCH FIRST ? ROWS ONLY` (`db2zos-delete-fetch-first`), without a cast: the fetch clause takes a constant or a variable only; regular, history and archive tables, partitioned or not; system-period temporal and archive-enabled tables refused; metadata from `SYSIBM.SYSTABLES`, `SYSINDEXES`, `SYSRELS` and `SYSTRIGGERS` in four queries per 300 tables; a table is identified by `DBID`, `OBID` and `CREATEDTS` | In-JVM cooperative lock with `IN_JVM_RUN_LOCK`; `lockTimeout` is `SET CURRENT LOCK TIMEOUT` on Db2 13 only (put back after each table), on Db2 12 the `IRLMRWT` subsystem parameter bounds a lock wait | Not supported (`UNSUPPORTED_OPTION`) |
| **Db2 for i** (7.4–7.6; basic Java plan/apply verified on PUB400 7.5 with journaled READ_COMMITTED tables on 2027-01-01; advanced scenarios and 7.4/7.6 untested) | `DELETE FROM s.t WHERE <pred> FETCH FIRST ? ROWS ONLY` (`db2i-delete-fetch-first`); SQL tables, partitioned or not; distributed tables and tables with a system period refused; the table must be journaled; only binary radix indexes count; metadata from `QSYS2` in four queries per 300 tables | In-JVM cooperative lock with `IN_JVM_RUN_LOCK`; no session lock timeout: the record wait time of the file (`WAITRCD`) bounds a lock wait | Not supported (`UNSUPPORTED_OPTION`) |
| **Apache Phoenix** (4.7+; implemented, not tested on a server) | `DELETE FROM s.t WHERE <pred> LIMIT ?` (`phoenix-delete-limit`); user tables of the global tenant; the cutoff is bound as its instant (`RowPurgeStatement.TimestampCutoff`, a local cutoff in the policy time zone), as Phoenix temporal values are epoch milliseconds; active secondary indexes count; a non-transactional table warns with `CONCURRENT_UPDATE_UNDETECTED`; metadata from `SYSTEM.CATALOG` in one query per 300 tables | In-JVM cooperative lock with `IN_JVM_RUN_LOCK`; no lock timeout | Not supported (`UNSUPPORTED_OPTION`) |
| **Microsoft Access** (UCanAccess 5.5, implemented) | `DELETE FROM [t] WHERE <pred> LIMIT ?` (`ucanaccess-delete-limit`) on the SQL mirror of UCanAccess, which writes the deleted rows to the file at the commit; local tables only; every Access index counts; relationships with referential integrity are the incoming foreign keys; metadata from the open file through Jackcess, without SQL; every plan warns with `CONCURRENT_UPDATE_UNDETECTED`, as UCanAccess takes no Access locks; verified on an Access 2010 file | In-JVM cooperative lock with `IN_JVM_RUN_LOCK`; no lock timeout | Not supported (`UNSUPPORTED_OPTION`) |
| **ClickHouse / Vertica / Databricks / Dr.Sum** | Not supported (`UNSUPPORTED`): see the analytical engines above | — | — |
| **HiRDB** | Deferred (`UNSUPPORTED`): see above | — | — |
| **Cloud Spanner** | Out of scope (`UNSUPPORTED`): use a row deletion policy (TTL); see above | — | — |
| **Aurora MySQL** (3.x / 8.4, assumed) | Inherits the MySQL strategy unchanged, on the assumption that Aurora behaves as MySQL; not verified on Aurora, see the [module README](../../sqlapp-core-aurora-mysql/README.md#partition-maintenance-and-row-purge-assumed-mysql-behavior) | As MySQL; the lock belongs to the connected instance | As MySQL |
| **CockroachDB** (24.3 / 25.4, implemented) | `DELETE FROM s.t WHERE <pred> LIMIT ?` (`cockroach-delete-limit`); no key needed; hash-sharded indexes do not count; verified on 24.3.39 and 25.4.24 | In-JVM cooperative lock with `IN_JVM_RUN_LOCK`: the advisory locks of CockroachDB exclude nothing | Not supported (`UNSUPPORTED_OPTION`) |
| **YugabyteDB** (YSQL 15, implemented) | No `ctid`: `DELETE ... AS d WHERE (d.k...) IN (SELECT c.k... ... LIMIT ? FOR UPDATE OF c [SKIP LOCKED])` and the predicate on `d`, by a non-deferrable unique key (`yugabyte-key-for-update`); partitioned tables by their primary key; tables with inheritance children refused; only `lsm` indexes without `HASH` columns count; verified on 2026.1.2.0. YSQL 11 not supported | `pg_try_advisory_lock(k1, k2)`, shared with partition maintenance, without its DDL-transaction check | Supported (`FOR UPDATE SKIP LOCKED`); `lock_timeout` does not end a row-lock wait, `statementTimeout` does |

### Strategy prerequisites and verification boundaries

The table describes proposed strategies, not completed database verification.
Each phase must test its advertised versions and reject unsupported options.
Record the selected batch and run lock strategies in the plan and run records.
An in-JVM lock emits `IN_JVM_RUN_LOCK`: it cannot prevent overlapping runs
from other processes or hosts. Do not silently fall back to it after a
database lock or permission failure.

Candidate selection and deletion must satisfy the predicate-protection rule
above regardless of whether identity uses PK, another unique key, `ctid`, or
`ROWID`. In particular, an unlocked `pk IN (SELECT pk ... WHERE <pred> LIMIT ?)`
with no target-side `<pred>` is not an acceptable strategy: under concurrent
updates, matching an old candidate key does not establish current eligibility.
For a subquery strategy, require verified candidate locking such as
`FOR UPDATE [SKIP LOCKED]` or repeat `<pred>` against the outer DELETE target.
Use both where the selected strategy requires them. Verify these guarantees
with concurrent expiry/filter changes, not merely with static SQL snapshots.

**PostgreSQL:** candidate selection must lock rows with `FOR UPDATE` even
when `skipLocked: false`; the latter only controls whether `SKIP LOCKED` is
added. Keep selection and deletion in one statement and recheck expiry and
filters against the delete target. This protects against deleting a row whose
expiry or filter values changed before its candidate lock was acquired.
Logical-key strategies require a globally unique key for the target set.
A `ctid` alone identifies a row only in a single table without partitions or
inheritance children, keyed or not; never retain it between statements. A
`ctid` is not unique across partitions or children, so those targets use the
separately verified `(tableoid, ctid)` strategy below.

Implemented on 2026-12-26 as `postgres-ctid-for-update` for regular tables
without inheritance children, keyed or not, and then as
`postgres-tableoid-ctid-for-update` for partitioned tables and tables with
inheritance children, which replaced the logical key. A `DELETE` of a parent
also scans the children, where the same `ctid` can occur; so can the same key,
since a key of the parent does not cover the children, and a batch by key could
then delete more rows than `batchSize`. `relhassubclass` can stay true after the
children are dropped; such a table then also uses the pair.

Measured on PostgreSQL 18.4 in Docker on Windows: 1,000,000 rows of about
100 bytes with an index on `created_at`, 200,000 expired `CLOSED` rows deleted
in batches with a commit after each, from PL/pgSQL with cached plans, two runs
each (milliseconds). "Ordered" stores rows in expiry order, "random" in random
physical order.

| Table | Batch | Key `IN` | `ctid IN` | `ctid = ANY (ARRAY(...))` |
|---|---|---|---|---|
| ordered, `bigint` PK | 1,000 | 2138, 2275 | 2074, 2006 | 1922, 1770 |
| ordered, `bigint` PK | 10,000 | 1659, 1804 | 817, 700 | 508, 581 |
| ordered, `uuid` PK | 1,000 | 2970, 2800 | 3828, 2207 | 3481, 1952 |
| ordered, `uuid` PK | 10,000 | 2864, 2669 | 2115, 967 | 1503, 789 |
| ordered, no key | 10,000 | — | 848, 1215 | 684, 619 |
| random, `bigint` PK | 1,000 | 2658, 3292 | 1911, 2229 | 1889, 1322 |
| random, `bigint` PK | 10,000 | 4741, 3231 | 1117, 663 | 546, 545 |
| random, `uuid` PK | 1,000 | 2114, 1977 | 2682, 1465 | 2926, 1075 |
| random, `uuid` PK | 10,000 | 6462, 8816 | 1884, 753 | 726, 441 |
| random, no key | 10,000 | — | 710, 638 | 377, 384 |

`ctid = ANY (ARRAY(...))` was the fastest form in every case: about the same
as the key at 1,000 rows a batch, and about 2 to 20 times faster at 10,000. The
first runs vary with the warm-up of the container.

Under a concurrent update, a probe on PostgreSQL 18.4 confirmed the
predicate protection of the `ctid` form: another transaction updated an
expired row while the batch waited for its lock. When the update moved the
row out of the expiry or the filter, the batch kept it. When the row still
matched, the batch also left it, because `FOR UPDATE` returns the `ctid` of
the new version, which the statement's snapshot does not see; the batch is
then short, and a later batch deletes the row.

For partitioned tables, three forms were measured on PostgreSQL 18.4, 14.23
and 11.22: 1,000,000 rows in random physical order in 24 monthly partitions
and a default one, with a primary key `(id, created_at)` and an index on
`created_at`, 200,000 rows deleted as above (milliseconds, two runs each).

| PostgreSQL | Batch | Key `IN` | `(tableoid, ctid) IN` | `ctid = ANY` and the pair `IN` | `ctid = ANY` and the pair as text `IN` |
|---|---|---|---|---|---|
| 18 | 1,000 | 17917, 20456 | 7096, 7827 | 4187, 4269 | 2814, 2803 |
| 18 | 10,000 | 4615, 2763 | 6712, 7456 | 1550, 1635 | 1888, 1725 |
| 14 | 1,000 | 53862, 46127 | 7786, 5595 | 2630, 2878 | 2965, 2829 |
| 14 | 10,000 | 5911, 5396 | 5512, 5261 | 1464, 1584 | 1883, 1604 |
| 11 | 1,000 | 31343, 38645 | over 120 s | 9918, 8880 | 4982, 4992 |
| 11 | 10,000 | 5699, 5649 | over 120 s | 60820, 57655 | 3683, 3594 |

Before PostgreSQL 14, `tid` has no hash support, so a pair with a `tid` is
compared in a loop: the plain pair `IN` did not finish 200,000 rows in 120 s
on 11, and the third form grew with the square of the batch. The pair as text
is hashed on every version and was faster than the key in every case, so it
is used on all versions. The `ctid` array keeps a TID scan of each partition.

A probe on PostgreSQL 10.23, 11.22 and 18.4 confirmed the same protection
for this form on a partitioned table and on a table with an inheritance child.
A row moved out of the filter was kept, and a row still matching after an
update was left to a later batch. An update of the expiry column that moves
the row to another partition fails the waiting batch with `40001` on 11 and
later; on 10 the update itself fails, since rows cannot move between
partitions. With 5 rows in the parent and 5 in the child at the same `ctid`s,
a batch of 4 deleted exactly 4.

The [PostgreSQL batch deletion example](https://www.postgresql.org/docs/17/sql-delete.html)
uses statement-local `ctid` values and row locks; it does not justify an
unlocked candidate query.

**MySQL:** inspect `@@log_bin`, `@@SESSION.sql_log_bin`, and
`@@SESSION.binlog_format` on the planning connection and again on the actual
DML connection. A GLOBAL binlog-format default cannot substitute for the
executing session's value. When binary logging is enabled for that session,
reject `STATEMENT` with `UNSAFE_EXECUTION_SETTING`; allow
`ROW` or `MIXED`, which logs unsafe statements in row format. Failure to
establish the effective settings is a validation error. Do not change server
logging settings automatically or add ordering as an implicit fallback.
Record the logging prerequisites in the state fingerprint.
[MySQL documents unordered LIMIT as unsafe for statement-based replication](https://dev.mysql.com/doc/mysql-replication-excerpt/8.0/en/replication-features-limit.html).
MariaDB applies the same check. `MySqlFamilyRowPurgeBinlogDockerTest` verifies
on MySQL 8.4 and MariaDB 10.5 and 11.4, with `binlog_format=MIXED`, that each
batch is logged as `Delete_rows` row events and never as a `DELETE` statement,
and that a session with `binlog_format=STATEMENT` is refused.
The native `DELETE ... LIMIT` strategy does not require a unique key.

As implemented (`MySqlRowPurgeSupport`, `MariadbRowPurgeSupport`):

- Only InnoDB base tables, regular or partitioned, are supported. Other
  engines cannot roll back a failed batch, and views, system-versioned tables
  and sequences are not base tables; all of them are `UNSUPPORTED`.
- `skipLocked` is rejected with `UNSUPPORTED_OPTION`. A two-step strategy
  (select keys with `FOR UPDATE SKIP LOCKED`, then delete them in the same
  transaction) needs two statements per batch, which the shared applier does
  not run. It would need MySQL 8.0.1+ or MariaDB 10.6+ with InnoDB
  ([MariaDB 10.6 introduced SKIP LOCKED for InnoDB](https://mariadb.com/docs/release-notes/community-server/10.6/what-is-mariadb-106)).
- An expiry column of MySQL type `TIMESTAMP` (read as `TIMESTAMPVERSION`) is
  rejected with `UNSUPPORTED_COLUMN_TYPE`: it stores an instant, and a local
  cutoff would be read in the session time zone. Use `DATETIME` or `DATE`.
- `lockTimeout` sets both `lock_wait_timeout` (metadata locks) and
  `innodb_lock_wait_timeout` (row locks), in whole seconds rounded up. MySQL
  `max_execution_time` applies only to `SELECT`, so a batch `DELETE` is bounded
  by the JDBC query timeout of `statementTimeout`; MariaDB also sets
  `max_statement_time`.
- An index counts as a range index when it is a B-tree index that is visible
  (MySQL) or not ignored (MariaDB 10.6+).
- `permissionProblem` is not checked in advance: privileges granted through
  roles are not visible in `information_schema`, so a missing privilege
  surfaces as the failure of the first batch.

**SQL Server:** v1 supports `skipLocked` using `READPAST` under
`READ COMMITTED` or `REPEATABLE READ`. For `READ COMMITTED` with
`READ_COMMITTED_SNAPSHOT = ON`, use `READCOMMITTEDLOCK` with `READPAST`.
Reject `SNAPSHOT` and `SERIALIZABLE` for this option in v1 rather than guessing
additional hints. `READPAST` skips row locks, not page locks, and FK/index work
can still block. `ROWLOCK` does not guarantee the absence of lock escalation;
`batchSize` limits deleted rows, not locks. Validate these settings when
planning and again on the execution connection.
See [SQL Server table hints](https://learn.microsoft.com/en-us/sql/t-sql/queries/hints-transact-sql-table?view=sql-server-ver16).
Lock escalation must be tested for representative row widths, indexes, and
batch sizes before claiming operational safety at the maximum batch size.

As implemented (`SqlServerRowPurgeSupport`, 2016 SP1+):

- The batch deletes without a unique key. SQL Server reads the target of a
  data modification with locks on the current committed rows, also when
  `READ_COMMITTED_SNAPSHOT` is on, so the predicate is checked on the deleted
  rows themselves.
- `skipLocked` is refused with `UNSUPPORTED_OPTION`. The `READPAST` design
  above failed on a live SQL Server 2022 with `READ_COMMITTED_SNAPSHOT` on,
  and the same result was found on 2017. `READPAST` skips only the locks of the
  index that the statement reads. Through the index on the expiry column,
  `SELECT TOP (4) ... WITH (READPAST)` returned rows whose clustered keys
  another transaction held under `X` locks after an `UPDATE` of a non-indexed
  column. `DELETE TOP (?) ... WITH (READPAST, READCOMMITTEDLOCK)` then waited
  and failed with error 1222. Rows were skipped only when the other
  transaction also changed the index entries, as a `DELETE` does. Forcing the
  clustered index would scan the table in every batch, so a locked row makes
  the batch wait up to `lockTimeout` instead, and `maxRetriesPerBatch` retries
  it.
- Regular and partitioned disk-based tables are supported; system-versioned
  temporal tables, their history tables, memory-optimized, external and
  FileTable tables are `UNSUPPORTED`. Only enabled, unfiltered rowstore
  B-tree indexes count as range indexes, and only enabled foreign keys and
  triggers are reported.
- The cutoff of a `datetime` or `smalldatetime` column is cast to the type of
  the column, so that the column is not converted to `datetime2`.
- `lockTimeout` is `SET LOCK_TIMEOUT` for the session (error 1222 is a lock
  timeout, 1205 a deadlock); `statementTimeout` is the JDBC query timeout.
- `permissionProblem` checks `DELETE` and `SELECT` with `HAS_PERMS_BY_NAME`,
  which resolves roles and groups.
- The run lock is the session application lock `sqlapp:partition:<object id>`
  of `SqlServerMaintenanceSessionSupport`, shared with partition and index
  maintenance.

**Oracle / Db2:** Oracle's direct `DELETE ... WHERE <pred> AND ROWNUM <= ?`
is implemented (`OracleRowPurgeSupport`) because it keeps the predicate on the
delete target and avoids a separate locator-only match. Batches, partitioned
tables, the foreign-key check and predicate protection under concurrent
updates pass on Oracle 18c XE and 23ai. Details:

- Regular and partitioned heap and index-organized tables are supported;
  temporary, nested and external tables, tables in the recycle bin and the
  container tables of materialized views are `UNSUPPORTED`.
- The cutoff of a `DATE` column is bound as `CAST(? AS DATE)`, so that the
  column is not implicitly converted to `TIMESTAMP` and its index stays usable.
- Oracle has no lock timeout for DML. `lockTimeout` sets only
  `DDL_LOCK_TIMEOUT`; a batch waiting for a row lock is bounded by the JDBC
  query timeout of `statementTimeout` and fails as `STATEMENT_TIMEOUT`.
- `permissionProblem` checks `DELETE` and `SELECT`/`READ` through ownership,
  `ALL_TAB_PRIVS` (the user, `PUBLIC` and enabled roles) or the
  `DELETE ANY TABLE` and `SELECT ANY TABLE` system privileges.
- The `ALL_` dictionary views show only what the user can access: a foreign key
  or trigger in an inaccessible schema is not reported by the plan.
Do not assume `ROWID IN (subquery)` protects against concurrent eligibility
changes; any alternative must meet the same verified predicate-protection rule.
Decide and
record the run lock strategy explicitly; permission failure must not silently
weaken its scope.

Db2 LUW (`Db2RowPurgeSupport`, 11.5+) uses the fetch clause of a searched
delete, which Db2 11.5 documents with an expression as the row count; the
parameter is cast to `INTEGER`; Db2 11.5 and 12.1 accept the parameter marker
there. The catalog queries name the tables with
`(TABSCHEMA = ? AND TABNAME = ?) OR ...`, because Db2 rejects a list of row
values after `IN` (SQLCODE -104). Regular and range-partitioned tables are
supported; views, nicknames, materialized query tables, temporary tables and
system-period temporal tables (whose deleted rows move to the history table)
are `UNSUPPORTED`. `lockTimeout` is `SET CURRENT LOCK TIMEOUT`, which also
limits row locks; SQLCODE -911/-913 is a lock timeout with reason code 68 and
a deadlock with reason code 2. The session run lock is `DBMS_LOCK` on Db2 12
and later, which keeps it over a rollback; Db2 11.5 keeps `DBMS_LOCK` locks in
the transaction of the caller, so it uses the in-JVM lock. Privileges are not
checked in advance, because group and role grants are not resolved for the
user from the catalog. `SKIP LOCKED DATA` remains unverified and unsupported.

SAP HANA (`SapHanaRowPurgeSupport`, 2.0+) has no row limit on `DELETE`, so a
batch selects at most `batchSize` keys with `LIMIT` and repeats the predicate
on the delete target, which the predicate-protection rule above accepts.
Batches, partitioned tables, the key and foreign-key checks and predicate
protection under concurrent updates of candidate rows pass on SAP HANA express
2.0. The table needs a primary key or unique key of not null columns;
SAP HANA keys are always enforced and not deferrable. Temporary, insert-only,
replica, virtual and temporal tables are `UNSUPPORTED`. The run lock is
in-JVM only, as for partition maintenance, and `lockTimeout` is
`SET TRANSACTION LOCK WAIT TIMEOUT`, set for each batch.

Informix `DELETE` has no row limit, and `FIRST` and `LIMIT` are not allowed
directly in an `IN` subquery (error -944). They are allowed in a derived table
inside it, so a batch selects `FIRST ?` row locators or keys in a derived table
and deletes the rows whose locator is in it, checking the predicate again on
each deleted row. A fragmented table has no `rowid` (error -857) and uses its
unique key instead. The JDBC query timeout (-80505) ends a statement only after
its lock wait, so `SET LOCK MODE TO WAIT` is set to the shorter of `lockTimeout`
and `statementTimeout`; this also bounds the lock waits of partition
maintenance. A key of two or more columns needed a fix of the shared JDBC
primary key reader: the Informix driver numbers `KEY_SEQ` with gaps, which left
an empty column in the key ("Conflicting Informix key columns"); the columns
are now ordered by `KEY_SEQ` without gaps.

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
   - Approved cutoff earlier than, equal to, or later than the live cutoff;
     `EXACT` and hour/day boundary crossings; effective-cutoff audit fields;
     approval never widens the predicate or bypasses the live-clock guard.
   - Strategy-dependent unique-key requirements, including supported keyless
     tables; duplicate-target warnings after identity resolution; report-only
     status precedence and precondition versus execution failure boundaries.
   - Exact catalog/schema/table resolution and case-distinct identifiers;
     immutable resolved targets, filter conversion and duplicate detection
     independent of AND filter order; unknown metadata blocks planning.
   - Index prefixes after `equals` only, optional-index warnings, unverified
     range suitability, nullable or partial unique keys, and deferred or
     unenforced constraints; all incoming FK rules and explicit table/strategy
     capability boundaries.
   - Chunk loop termination: exact multiple of `batchSize`, partial last batch,
     `maxRowsPerRun` cap, `maxDurationPerTable` cap, `LOCK_TIMEOUT` retry and
     exhaustion, `COMMIT_UNCERTAIN` connection abort, unordered `skipLocked`
     batches, continuation after partial batches, and immediate zero-row stop
     with `NO_UNLOCKED_ROWS` / `DEFERRED_LOCKED` reporting.
   - Partial non-empty batches with `skipLocked: false` continue; zero-row
     observations, failures, and uncertain commits never claim exhaustion.
   - SQL generation uses bounded deletion without `ORDER BY` or a keyset
     predicate, including SQL Server's direct `DELETE TOP (?)` strategy.
2. **In-memory integration tests (H2)**:
   - End-to-end `PlanRowPurgeCommand` and `ApplyRowPurgeCommand` including
     composite PKs, structured `filters`, `approvedPlanFile` match/mismatch,
     `MISSING_INDEX`, `REFERENCED_BY_FOREIGN_KEY`, and run record persistence.
   - Gradle TestKit tests for `planRowPurge` and `applyRowPurge`.
3. **Real-database verification (Docker, opt-in)**:
   - Done: `*RowPurgeDockerTest` (and `PostgresRowPurgeTest`) in
     `sqlapp-core-dialect-test` run plan and apply on PostgreSQL 18, MySQL 8.4,
     MariaDB 10.5 and 11.4, SQL Server 2017 and 2022, Oracle 18c XE and 23ai,
     Db2 11.5 and 12.1 and SAP HANA express 2.0: batches under `maxRowsPerRun` with an
     approved plan, partitioned tables, filters, refusal of referenced tables,
     MySQL `STATEMENT` logging, SAP HANA tables without a unique key, and on
     SQL Server the `datetime` cast, the lock timeout, the shared run lock and
     temporal tables.
   - Done: predicate protection under concurrent updates on PostgreSQL 18
     (regular and partitioned tables), MySQL 8.4, MariaDB 10.5 and 11.4, SQL Server 2022 with `READ_COMMITTED_SNAPSHOT` off
     and on, Oracle 18c XE and 23ai, Db2 11.5 and 12.1 and SAP HANA express
     2.0. Another
     transaction locks an expired row and changes either its expiry column to
     now or its filter column out of the filter, then commits while the batch
     waits for the row lock. The batch must keep that row and delete the other
     expired rows (`RowPurgeDockerScenarios.assertConcurrentUpdatesKeepTheRows`,
     `SqlServerRowPurgeConcurrencyDockerTest`). On a PostgreSQL partitioned
     table, the update of the expiry column moves the row to another
     partition, and the waiting batch fails with SQLSTATE `40001` ("tuple to
     be locked was already moved to another partition"), classified as
     `DEADLOCK`: it is rolled back and keeps the row, and with
     `maxRetriesPerBatch: 1` the retry deletes the other rows.
   - Done: the binary log on MySQL 8.4 and MariaDB 10.5 and 11.4 with
     `MIXED`: row events only, and `STATEMENT` sessions refused
     (`MySqlFamilyRowPurgeBinlogDockerTest`).
   - Done: replica consistency. On MySQL 8.4 and MariaDB 11.4 with `MIXED`, a
     running GTID replica has the same rows as the source after a filtered
     purge in batches (`MySqlFamilyRowPurgeReplicaDockerTest`).
   - Done: inspection query counts on PostgreSQL, MySQL, MariaDB, SQL Server,
     Oracle, Db2 and SAP HANA. `RowPurgeSupport.inspect` of the dialect, counted with
     `CountingJdbc`, runs as many queries for 3 tables as for 1, and at most
     twice as many for 301 tables, over the chunk of 300 names
     (`RowPurgeDockerScenarios.assertInspectionQueriesDoNotGrowPerTable`).
   - Done: `statementTimeout` stops a batch that waits for a row lock within a
     longer `lockTimeout`, classified as `STATEMENT_TIMEOUT`, on PostgreSQL,
     MySQL, MariaDB, SQL Server, Oracle 18c XE and 23ai Free, Db2 and SAP HANA.
     Oracle has no DML lock timeout, and the cancel of a query timeout first
     failed for two reasons, found with a probe of `DBMS_SESSION.SLEEP(20)`
     under a 2 s query timeout (ojdbc 23.26):
     - 18c XE: the driver sends the cancel out of band, as TCP urgent data,
       by default. It was cancelled after 2 s from inside the Docker network,
       not at all through the port forwarding of Windows, and after 3 s
       through it with `oracle.net.disableOob=true`.
     - 23ai Free: the gvenzl image sets `DISABLE_OOB=ON` and
       `BREAK_POLL_SKIP=1000` in the server's `sqlnet.ora`. The server then
       notices a cancel only while it polls: a query that reads rows was
       cancelled after 2 s, the sleep not at all, inside the network too and
       with either client setting. Without the two lines, it was cancelled
       after 2 to 6 s with either setting, inside the network and through the
       forwarding.
     The Oracle tests remove the two lines from the server and set
     `oracle.net.disableOob=true`; the user guide names both settings.
   - Done: foreign keys on PostgreSQL, MySQL, MariaDB, SQL Server, Oracle, Db2
     and SAP HANA. With `ALLOW_RESTRICT`, a referenced expired row fails its batch as
     `CONSTRAINT` in every run and stays, so the purge stops at that batch
     until the reference is removed. With `ALLOW_CASCADE`, the database
     deletes the child rows, and `deletedRows` counts only the rows of the
     table. Both plans warn. SAP HANA reports a restricted delete as error
     462, which is now classified as `CONSTRAINT`.
   - Done: a deferred foreign key on PostgreSQL (`DEFERRABLE INITIALLY
     DEFERRED`) rejects the commit of the batch with `23503`. The connection
     stays open and the rollback confirms the outcome, so the run is `FAILED`
     or `PARTIAL_FAILED` as `CONSTRAINT`, not `COMMIT_UNCERTAIN`; only the
     batches committed before are deleted, and the next run fails the same way.
   - Done: a second run of a table while the first waits for a row lock is
     `DEFERRED_CONCURRENT` and deletes nothing, and the first then deletes
     the rows, on PostgreSQL, MySQL, MariaDB, SQL Server, Oracle, Db2 and SAP
     HANA (`RowPurgeDockerScenarios.assertConcurrentRunIsDeferred`). On Oracle
     without `DBMS_LOCK` the run lock is kept in the JVM, and the second run
     used to wait instead: to see whether the holder's connection was closed,
     it called `Connection.isClosed()`, which in the Oracle driver waits for
     the statement running on that connection. `RunLockHolders` now checks
     on a virtual thread for at most one second and takes a connection that
     does not answer as open. The in-JVM run locks of partition maintenance
     on Oracle, Db2, SAP HANA, Informix, ClickHouse and Vertica use it.
   - Done: a `DELETE` trigger warns in the plan (`DELETE_TRIGGER_PRESENT`),
     and the rows that it writes are outside `deletedRows`, on the same seven
     databases (`assertTriggerEffectsAreOutsideTheCounts`). The items below
     remain open.
   - Done: the PostgreSQL `ctid` and `(tableoid, ctid)` strategies, on
     regular and partitioned tables with and without a key and on a table
     with an inheritance child holding the same ids at the same `ctid`s
     (batches stay within `batchSize` and `maxRowsPerRun`), with approval,
     concurrent updates (the shared scenarios) and a row that still matches
     after a concurrent update, left by the short batch and deleted by a
     later one (`PostgresRowPurgeTest`, run on PostgreSQL 18.4 and 11.22).
   - Predicate protection for strategies delivered later: a concurrent update
     making a candidate ineligible must not cause deletion by identity alone.
   - SQL Server `READPAST` under supported isolation/RCSI combinations,
     rejection of unsupported combinations, page-lock blocking and escalation.
     Oracle/Db2 syntax and lock strategies remain delivery gates for their
     respective phases; an in-JVM strategy must emit its scope warning.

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
5. **PostgreSQL batch identity**: resolved on 2026-12-26. Statement-local
   `ctid` is used for regular tables and `(tableoid, ctid)` for partitioned
   tables and tables with inheritance children; no logical key is used, after
   the measurements in
   [Strategy prerequisites](#strategy-prerequisites-and-verification-boundaries).
   Partitions that are foreign tables are not verified.
