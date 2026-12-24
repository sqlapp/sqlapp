# Partition maintenance: auto-created partitions (ClickHouse and Vertica)

Status: Phase 1 (common foundation + ClickHouse `DROP_PARTITION`), Phase 2
(ClickHouse `MOVE`), and Phase 3 (Vertica 25.1.0+ `DROP_PARTITION` and `MOVE`)
are implemented and verified (ClickHouse 24.8.14.39 and 25.8.33.6; Vertica CE
25.1.0-0 single-node, 2026-12-20).

Builds on the [partition maintenance guide](../gradle-plugin/partition-maintenance.md),
[partition expression keys](partition-expression-keys.md),
[partition intervals](partition-intervals.md), and
[partition retirement](partition-retirement.md).

## Problem and scope

ClickHouse (`MergeTree` family) and Vertica partition tables by an expression
(`PARTITION BY <expr>`). Partitions are created automatically on `INSERT` from
the expression value; there is no `CREATE PARTITION` DDL, and pre-creating
future periods (`ahead`) is meaningless.

What operators need on these databases is **retention-based expiry**:
identifying expired partitions and either moving them to an archive table
(`MOVE`) or dropping them directly (`DROP_PARTITION`).

### Why sqlapp when ClickHouse has native TTL?

ClickHouse supports table-level `TTL ... DELETE` and `TTL ... TO VOLUME`.
sqlapp does not replace native TTL; it adds operational controls that native
TTL does not provide in one cross-database workflow:

- One YAML policy and `planMaintenance` / `applyMaintenance`
  flow shared with PostgreSQL, MySQL, Oracle, SQL Server, Db2, Informix and SAP HANA.
- Explicit approval (`approvedPlanFile`), clock-skew guard (`maxClockSkew`),
  `maxPerRun` blast-radius cap, and structured audit records (`FileRunRecorder`).
- Archiving expired partitions into a separate table (`MOVE PARTITION ... TO TABLE`)
  with mandatory structural compatibility checks before execution.

### Out of scope for v1

- **ClickHouse `DETACH PARTITION`**: moves parts into the local `detached/`
  directory rather than creating a standalone SQL table. Exposing it under
  `action: DETACH` would overload the name with different semantics and break
  two-stage retirement expectations. Excluded from v1.
- **ClickHouse `Replicated*`, `Shared*`, and `Distributed` tables**:
  `system.parts` is node-local while `DROP PARTITION` propagates asynchronously
  across replicas. v1 supports single-node non-replicated `MergeTree` tables
  only; `Replicated*`, `Shared*`, and `Distributed` engines are rejected as
  `UNSUPPORTED_OPERATION`.
- **Vertica hierarchical partitioning (`GROUP BY`)**: merges partitions across
  granularities into shared ROS containers. Rejected as `UNSUPPORTED_KEY` in v1.
- **Two-stage retirement (`expiry.archive`, `expiry.drop`)**: applies only to
  detached standalone tables, not auto-partitioned tables.

---

## Differences from RDBMS RANGE partitioning

| Aspect | RDBMS (`PostgreSQL`, `MySQL`, etc.) | ClickHouse / Vertica |
|---|---|---|
| Partition creation | Explicit DDL (`ahead` periods pre-created) | Automatic on `INSERT` from `PARTITION BY <expr>` |
| Missing past/future periods | Gaps checked; future periods created | Sparse by design; empty periods simply do not exist |
| Partition identity | Child table (OID) or named table partition | `partition_id` in `system.parts` / `partition_key` in `v_monitor.partitions` |
| Expiry operations | `DETACH` to standalone table, then later `ARCHIVE` / `DROP` | Direct `MOVE` to existing archive table, or direct `DROP_PARTITION` |
| Transactions | Transactional (PG, SQL Server, Db2) or per-statement auto-commit | ClickHouse: no DDL transactions (`setAutoCommit(false)` throws); Vertica: meta-functions implicitly commit |
| Run lock | Server-side advisory / named lock (or in-JVM lock on HANA/Informix) | In-JVM cooperative lock (same pattern as SAP HANA / Informix) |

---

## Policy and common API design

### 1. Auto-partitioned mode (table-level detection)

Whether a table is auto-partitioned is determined per table via
`PartitionInspector.isAutoPartitioned(Table parent)` (default `false`), rather
than forcing users to set a boilerplate mode flag in YAML. This supports
ClickHouse and Vertica immediately and leaves room for per-table auto-created
partitioning (such as Oracle Interval Partitioning, currently `UNSUPPORTED` in
`OraclePartitionInspector`) without changing the planner contract.

When `isAutoPartitioned(parent)` is `true`:

- `PartitionPlanner` skips future-period generation, `creates(...)`, overlap
  checks against future periods, `nameTemplate` uniqueness checks, and
  `defaultPartition` handling.
- `keptPeriods` is `1 + retention` (current period plus retained periods).
- **Strict policy validation (never silently ignore)**:
  - `retention` is **required**; omitting it is `VALIDATION_FAILED`.
    (`retention` without `expiry` remains valid as report-only mode.)
  - Explicitly setting `ahead`, `nameTemplate`, `defaultPartition`, or
    `fileGroup` is `VALIDATION_FAILED`.
- **Detecting explicit `ahead` and `nameTemplate` without changing existing fingerprints**:
  - `PartitionPolicy` stores `ahead` and `nameTemplate` as nullable (preserving
    whether the caller omitted them) instead of overwriting `null` in the
    constructor.
  - `effectiveAhead()` returns `ahead != null ? ahead : DEFAULT_AHEAD` (`1`),
    and `effectiveNameTemplate()` returns the interval's default template when
    `nameTemplate == null`.
  - `PartitionMaintenance.policyFingerprint(PartitionPolicy)` hashes
    `effectiveAhead()` and `effectiveNameTemplate()`, so existing manual
    policies retain their exact `policyFingerprint`.
  - Similarly, `PartitionExpiry` adds `targetTable` (nullable). Because
    `PartitionMaintenance.policyFingerprint` previously hashed
    `String.valueOf(policy.expiry())` (Java record `toString()`), adding a new
    component to `PartitionExpiry` would change `toString()` even when
    `targetTable == null`. Therefore `policyFingerprint` MUST explicitly format
    `PartitionExpiry` using the exact pre-change string
    (`PartitionExpiry[action=..., mode=..., maxPerRun=..., finalizePending=..., archive=..., drop=...]`)
    and append `targetTable` only when non-null. A unit test locks down the
    exact pre-change SHA-256 hash so existing `DETACH` policies keep their
    `policyFingerprint` and approved plans stay valid.

### 2. Expiry actions: `MOVE` and `DROP_PARTITION`

`PartitionExpiry.Action` gains two actions distinct from existing retirement
actions:

| Action | Meaning | Policy YAML | Apply gate (`allowedOperations`) |
|---|---|---|---|
| `DETACH` | Existing RDBMS detach to standalone table | `action: DETACH` | `PARTITION_DETACH` |
| `MOVE` | Move expired partition directly into an existing archive table | `action: MOVE` + `targetTable: schema.table` | `PARTITION_MOVE` |
| `DROP_PARTITION` | Immediately drop an expired partition from the active table | `action: DROP_PARTITION` | `PARTITION_DROP` |
| `ARCHIVE` / `DROP` | Existing two-stage retirement of already-detached tables | `expiry.archive` / `expiry.drop` | `DETACHED_TABLE_ARCHIVE` / `DETACHED_TABLE_DROP` |

Separating `DROP_PARTITION` from retirement `DROP` prevents an operator who
allows delayed retirement of already-detached tables (`DROP`) from accidentally
authorizing immediate destructive `DROP PARTITION` on an active table.

YAML examples:

```yaml
policies:
  - id: events-archive
    table: analytics.events
    interval: MONTH
    timeZone: UTC
    retention:
      months: 12
    expiry:
      action: MOVE
      targetTable: analytics.events_archive
      maxPerRun: 1

  - id: logs-purge
    table: analytics.logs
    interval: DAY
    timeZone: UTC
    retention:
      days: 30
    expiry:
      action: DROP_PARTITION
      maxPerRun: 1
```

Policy rules for `MOVE` and `DROP_PARTITION`:

- `expiry.mode` is optional and defaults to `NORMAL` for `DROP_PARTITION` and
  `MOVE` (`CONCURRENTLY` is a validation error). For `DETACH`, `expiry.mode`
  remains required.
- `expiry.finalizePending: true`, `expiry.archive`, and `expiry.drop` are
  validation errors with `MOVE` or `DROP_PARTITION`.
- `expiry.targetTable` is required for `MOVE` and forbidden for other actions.
- `PartitionOperation` adds `MOVE_PARTITION` and `DROP_PARTITION`.
- `PartitionDdlFactory` adds `movePartition(Table parent, Table partition, Table targetTable)`
  and `dropPartition(Table parent, Table partition)`.
- Before 1.0, `PartitionPlan.detaches()` is renamed to `expiries()` (with each
  planned expiry carrying its `PartitionExpiry.Action`, and
  `PartitionApprovedPlan.Operation` adding `MOVE_PARTITION` and `DROP_PARTITION`).

### 3. Planner entry point, `Kind.CONVERTED`, and `valueClass`

`PartitionPlanner.key(...)` currently rejects tables without
`PartitioningType.Range` / `RangeColumns` and a single `partitioningColumns`
element.

For auto-partitioned tables (`isAutoPartitioned(parent) == true`):

- `PartitionPlanner.key(...)` delegates directly to `PartitionKey.Resolver.resolve(parent)`
  (backed by `PartitionApplySupport.resolveKey(...)` when online, or an offline
  resolver built from the table's metadata/specifics).
- Recognized expressions return `PartitionKey.Kind.CONVERTED` with the
  expression's native granularity as `unit` (for example, `DAY` for
  `toYYYYMMDD(ts)` or `DATE_TRUNC('day', ts)`).
- Because `Kind.CONVERTED` accepts any policy interval at or above its unit
  (`interval.unit() >= key.unit()`, and `yearStartMonth == 1` for `YEAR` keys),
  a daily-partitioned table can use `interval: MONTH` with
  `retention: {months: 12}` without requiring the policy interval to equal the
  physical partition granularity.
- `PartitionKey.converted(...)` is extended to carry an optional `ZoneId timeZone`
  so `PartitionPlanner` enforces `KEY_TIME_ZONE_MISMATCH` uniformly for
  converted expression keys as well.
- **`valueClass` mapping (required so `HOUR` DST checks fire)**:
  `PartitionPlanner.checkInterval(...)` enforces `TIME_ZONE_NOT_FIXED` for
  `HOUR` policies only when `key.valueClass() == OffsetDateTime.class`. Each
  resolved key therefore sets `valueClass` deterministically by column type:
  - ClickHouse `Date` → `LocalDate.class` (`HOUR` rejected as `UNSUPPORTED_KEY`).
    ClickHouse `Date32` and `Nullable(...)` partition key columns are rejected
    as `UNSUPPORTED_KEY` in v1 (see below: `system.parts` leaves `max_date` at
    `1970-01-01` for `Date32` and `max_time` at `0` for `Nullable(DateTime)`).
  - ClickHouse `DateTime` / `DateTime('tz')` / `DateTime64(p)` / `DateTime64(p, 'tz')`
    (non-nullable) → **`OffsetDateTime.class`** (ClickHouse date-time columns
    store Unix epoch instants; `HOUR` requires a fixed-offset time zone, and
    DST boundaries are checked).
  - Vertica `DATE` or `col::date` → `LocalDate.class` (`HOUR` rejected).
  - Vertica `TIMESTAMP` (without time zone) → `LocalDateTime.class` (wall-clock,
    same as PostgreSQL `timestamp`).
  - Vertica `TIMESTAMPTZ` with explicit `AT TIME ZONE '<zone>'` →
    **`OffsetDateTime.class`** (`HOUR` requires a fixed-offset time zone).
- `PartitionInspector.partitionsOf(parent, allTables)` converts each existing
  `partition_id` / `partition_key` into a typed half-open
  `PartitionBound.range([lower], [upper], rawKey)`. Existing expiry selection
  (`upper <= retentionBoundary`, oldest upper bound first, capped by
  `maxPerRun`) then works unchanged.
- Unparseable keys (such as `NULL` / empty partition keys in Vertica or
  unexpected formats) are surfaced as `UNREADABLE_BOUND` and stop the table
  safely rather than silently skipping or dropping them.

### 4. Effective time zone verification and data-range safety guard

Boundary mismatches caused by implicit server or session time zones can drop
data that should be retained. Both databases enforce strict time zone matching:

- **ClickHouse** (verified on 24.8.14.39 and 25.8.33.6):
  - `Nullable(...)` and `Date32` partition key columns are rejected with
    `UNSUPPORTED_KEY` in v1.
  - `Date` columns have no time-of-day conversion; `policy.timeZone` decides
    only the current period.
  - **Time zone precedence for `DateTime` / `DateTime64`**: when time zones
    appear in multiple places (for example, `DateTime('UTC')` inside
    `toYYYYMM(ts, 'Asia/Tokyo')`), ClickHouse partitions using the function's
    explicit time zone argument. The effective time zone is therefore resolved
    strictly in this order:
    1. **Function argument** (`toYYYYMM(col, 'Zone')`, `toStartOfHour(col, 'Zone')`, etc.)
    2. **Column type** (`DateTime('Zone')`, `DateTime64(p, 'Zone')`)
    3. **`serverTimeZone()`** (NOT `timezone()` / `session_timezone`; verified
       on 24.8 and 25.8 that `toYYYYMM(ts)` on timezone-less `DateTime` uses
       `serverTimeZone()` even when `SETTINGS session_timezone = 'Asia/Tokyo'`)
    If the resolved effective time zone cannot be determined, or does not equal
    `policy.timeZone` (exact zone ID match; aliases such as `UTC` vs `Etc/UTC`
    fail safely with both zone names shown in the error message), the table is
    stopped (`KEY_TIME_ZONE_MISMATCH` or `UNSUPPORTED_KEY`).
  - **Defense-in-depth data-range guard**: `system.parts` exposes `min_time` /
    `max_time` (for non-nullable `DateTime` / `DateTime64`) and `min_date` /
    `max_date` (for non-nullable `Date`). Right before `DROP_PARTITION` or
    `MOVE`, sqlapp verifies that every active part (`active = 1 AND rows > 0`)
    of the target partition has a **populated** (non-epoch-zero / not
    `1970-01-01` / `1970-01-01 00:00:00`) `max_time` or `max_date` strictly
    below the retention boundary (`max_time < retentionBoundaryInstant` or
    `max_date < retentionBoundaryDate`). If `max_time` / `max_date` is unset
    (epoch zero / `1970-01-01`) or at/above the retention boundary, the
    operation is stopped (`NOT_APPLIED` / error) — never silently passed.
- **Vertica**:
  - `DATE` and `TIMESTAMP` (without time zone): wall-clock values;
    `policy.timeZone` decides only the current period.
  - `TIMESTAMPTZ` with explicit `AT TIME ZONE '<zone>'` (normalized by Vertica
    to `"timezone"('<zone>', table.col)`): the explicit zone must equal
    `policy.timeZone` (otherwise `KEY_TIME_ZONE_MISMATCH`).
  - `TIMESTAMPTZ` **without** an explicit time zone conversion: Vertica
    evaluates the partition expression using each inserting session's
    `TIMEZONE`, making partition boundaries non-deterministic across sessions.
    Rejected with `UNSUPPORTED_KEY`.

### 5. Approved plan stability (`stateFingerprint`) and `MOVE` target loading

In RDBMS tables, `PartitionMaintenance.stateFingerprint` hashes all existing
partitions. On auto-partitioned tables, any ordinary `INSERT` into a new period
(especially for `HOUR` or `DAY` tables) adds a partition and would invalidate
an approved plan before `apply` runs.

For auto-partitioned tables (`isAutoPartitioned(parent) == true`):

- `stateFingerprint` hashes:
  - `environment`, `dialect`, `identifierLimit`, qualified parent table name,
    `key.fingerprint()`, `autoPartitioned=true`.
  - **Only the expired partitions** (`upper <= retentionBoundary`), sorted by
    name/bound. Active and future partitions are excluded from the fingerprint.
  - For `MOVE`: the qualified `targetTable` name and its structural summary /
    identity so replacing or altering the target table invalidates the approval.
- **Explicit contract on rows added to an already-expired partition**:
  `stateFingerprint` covers expired partition identities and bounds, not row
  counts. If late-arriving rows are inserted into an **already-expired**
  partition between `plan` and `apply`, the approved plan remains valid and
  those rows are dropped or moved with that partition. Operators who must not
  lose late-arriving rows should use `MOVE` to an archive table instead of
  `DROP_PARTITION`.
- **Loading `MOVE` target tables in `PartitionCatalogReader` (Phase 2)**:
  `PartitionCatalogReader.read(...)` currently loads full table details
  (`tableReader.getAllFull`) only for `policies.forEach(p -> p.tableName())`.
  For `MOVE` policies, `PartitionCatalogReader` must also add each policy's
  `expiry.targetTable()` (schema and table name) to `detailSchemas` and
  `policyTables` so target table columns, keys, indices, and specifics are
  fetched in the same set-based batch query (zero N+1).

### 6. Execution, timeouts, verification, and identifiers

#### Non-transactional execution and timeouts

- **Transactions**:
  - ClickHouse JDBC (`clickhouse-jdbc:0.9.8:all`) throws
    `SQLFeatureNotSupportedException` on `setAutoCommit(false)`, `commit()`,
    and `rollback()` (verified on 24.8 and 25.8). Add
    `PartitionApplySupport.supportsTransactions()` (default `true`; `false` on
    ClickHouse) so `PartitionApplier` never calls `setAutoCommit(false)`,
    `commit()`, or `rollback()` on non-transactional drivers.
  - Both ClickHouse and Vertica run expiry operations one partition at a time
    outside a transaction (`requiresNoTransaction(...) == true`).
- **Timeouts**:
  - **ClickHouse**: Docker probes confirmed that `SET` does **not** persist
    across HTTP JDBC statements and `Statement.setQueryTimeout(1)` does **not**
    cancel or time out a 3s server query. Timeouts are therefore passed per
    statement via
    `SETTINGS max_execution_time = <sec>, lock_acquire_timeout = <sec>`
    (verified: `max_execution_time = 1` terminates `SELECT` server-side with
    `Code: 159 (TIMEOUT_EXCEEDED)`, and `ALTER TABLE ... DROP PARTITION ID '...' SETTINGS max_execution_time = ..., lock_acquire_timeout = ...`
    is accepted; whether `max_execution_time` interrupts an in-progress
    `DROP PARTITION` is not assumed). `setTimeouts` / `setSessionTimeouts` are
    no-ops on ClickHouse.
  - **Vertica**: Docker probes on 25.1.0-0 confirmed:
    - `SET SESSION RUNTIMECAP '<n> seconds'` enforces query runtime, **but does
      NOT bound `O`-lock waits** in `MOVE_PARTITIONS_TO_TABLE`. If the user has
      a stricter user-level `RUNTIMECAP` ceiling (error `4059`), the stricter
      ceiling is preserved.
    - `ALTER SESSION SET LockTimeout = <sec>` works for **both** admin and
      non-superuser roles and aborts `MOVE_PARTITIONS_TO_TABLE` lock waits
      (`code=11692, SQLState=55V03`).
    - Prior session values are read before modification (`SHOW RUNTIMECAP` and
      `v_monitor.configuration_parameters` `current_value` / `current_level` for
      `LockTimeout`) and restored to their exact prior values in
      `restoreSessionSettings` and `runEnded` (using `NONE` / `CLEAR PARAMETER`
      only when the prior value was `UNLIMITED` / non-`SESSION`).

#### Cooperative locking and warning placement

- Neither ClickHouse nor Vertica provides a server-side session advisory lock.
- Both use the **in-JVM cooperative lock** pattern already established by
  `SapHanaPartitionApplySupport` and `InformixPartitionApplySupport`
  (`ConcurrentHashMap<String, Connection>` keyed by database identity and table
  identity, releasing on `unlockSession` / `runEnded` and reclaiming closed
  connections).
- Because `PartitionPrecondition` only has `CONFIRMED`, `UNCONFIRMED` (which
  blocks apply), and `ENFORCED_BY_DDL`, the limitation that cross-process
  execution is not excluded by a database lock is reported as a
  **`PartitionPlanIssue` with `Severity.WARNING`** (not a `PartitionPrecondition`).

#### Late-arriving data, disconnection, and post-execution verification

Because auto-partitioned tables recreate a partition automatically if a
late-arriving row for an expired period is inserted, and because an in-JVM lock
cannot wait for a server-side DDL query that continues running after client
disconnect:

1. **Before running DDL**, `PartitionApplySupport` records a partition snapshot
   in the expiry start record (`ExpiryTarget`):
   - **ClickHouse**: active non-empty part names (`WHERE active = 1 AND rows > 0`)
     and `max(max_block_number)` for that `partition_id`. Filtering `rows > 0`
     excludes 0-row covering parts created by `DROP PARTITION` (verified in
     Docker: `202503_3_3_1`, `rows = 0`, `blocks = 3..3`).
   - **Vertica**: sorted set of ROS container `ros_id`s from
     `v_monitor.partitions` joined with `v_catalog.projections`.
2. **After normal DDL completion** (statement returned without error):
   - **ClickHouse**:
     - Partition is absent (`MISSING`, i.e., no `active = 1 AND rows > 0` parts)
       → `APPLIED`.
     - Partition is present: if `min(current.min_block_number) > pre.max_block_number`,
       every original part was dropped/moved and only strictly newer late
       inserts exist → `APPLIED` (with a note that late-arriving rows recreated
       the partition; it will be expired again on the next run). Otherwise →
       `NEEDS_REVIEW`.
   - **Vertica**:
     - Because `DROP_PARTITIONS` / `MOVE_PARTITIONS_TO_TABLE` returns an
       explicit status string (`'Partition dropped'` /
       `'N distinct partition values moved...'`, and no-op responses such as
       `'Partition does not exist'` / `'0 distinct partition values moved'` are
       rejected as `DDL_ERROR`), a successful return string is authoritative:
       `DROP_PARTITION` → `APPLIED` even if late-arriving rows or mergeout
       appear immediately after; `MOVE` → `APPLIED` once the same-`table_id`
       target confirms a new `ros_id > preDstMaxRosId` (else `NEEDS_REVIEW`).
3. **After `COMMIT_UNCERTAIN`** (connection lost or timed out during DDL):
   - **ClickHouse**:
     - Partition is absent (`MISSING`) → `VERIFIED_APPLIED`.
     - Partition is present: if `min(current.min_block_number) > pre.max_block_number`
       → `VERIFIED_APPLIED` (recreated by late insert). Otherwise →
       **`NEEDS_REVIEW`** (v1 never returns `VERIFIED_NOT_APPLIED` when the
       partition is still present, because the DDL may still be running on the
       server after client disconnect).
   - **Vertica**:
     - Do **not** use `min_ros_id > pre_max_ros_id` on source, because Tuple
       Mover `mergeout` assigns new `ros_id`s to existing un-dropped rows.
     - Source partition is completely absent (`rosCount == 0`) →
       `VERIFIED_APPLIED` for `DROP_PARTITION`; for `MOVE`, `VERIFIED_APPLIED`
       only when the same-`table_id` target also shows `max(ros_id) > preDstMaxRosId`
       and live row increase `>= preSrcRows` (otherwise `NEEDS_REVIEW`).
     - Source partition is still present (`rosCount > 0`) → **`NEEDS_REVIEW`**.
4. **Late-arriving data contract**: documented explicitly that late-arriving
   rows for an expired period recreate the partition and will be expired again
   in a subsequent run.

#### Table and partition identifiers

Rather than changing `ParentTableIdentity.id()` from `long` to `String` across
all RDBMS retirement paths (`DetachTarget`, `tablesById`, `PartitionRetirement`,
existing JSON records):

- `ParentTableIdentity` keeps `long id` and adds an optional `String uid`
  (default `null` for existing callers; ClickHouse stores `system.tables.uuid`,
  Vertica stores `Long.toString(table_id)`). Table replacement checks compare
  both `id` and `uid`.
- Expiry records for `MOVE` / `DROP_PARTITION` use a dedicated `ExpiryTarget`
  carrying `String partitionId` / `partitionKey` and the pre-execution snapshot
  instead of requiring a numeric table OID.

---

## Dialect-specific design (verified against Docker)

### ClickHouse (`sqlapp-core-clickhouse`)

- **Verified versions**: `24.8.14.39` and `25.8.33.6` with `clickhouse-jdbc:0.9.8:all`.
- **Table eligibility**:
  - Engine ends with `MergeTree` and does **not** start with `Replicated` or
    `Shared` (and is not `Distributed`).
  - `partition_key` in `system.tables` is non-blank.
- **Metadata reading (set-based, no N+1)**:
  ```sql
  SELECT database, table, partition_id, partition,
         min(min_date) AS min_date, max(max_date) AS max_date,
         min(min_time) AS min_time, max(max_time) AS max_time
  FROM system.parts
  WHERE active = 1 AND rows > 0 AND database IN (...) AND table IN (...)
  GROUP BY database, table, partition_id, partition
  ```
- **Recognized `PARTITION BY` expressions (v1) and source column used for bound parsing**:
  `DROP PARTITION` always targets `PARTITION ID '<partition_id>'`, while bound
  parsing uses the deterministic column per expression (avoiding DST string
  ambiguity in `partition`):
  - `toYYYYMM(col[, tz])` → `MONTH` (`Kind.CONVERTED`), parsed from `partition_id` (`yyyyMM`)
  - `toStartOfMonth(col[, tz])` → `MONTH` (`Kind.CONVERTED`), parsed from `partition` (`yyyy-MM-dd`)
  - `toYYYYMMDD(col[, tz])` → `DAY` (`Kind.CONVERTED`), parsed from `partition_id` (`yyyyMMdd`)
  - `toStartOfDay(col[, tz])` (`DateTime` / `DateTime64` only) → `DAY` (`Kind.CONVERTED`), parsed from `partition_id` (Unix epoch seconds, matching `toStartOfHour`; `toStartOfDay` on `Date` columns is rejected in v1)
  - `toDate(col[, tz])`, single `Date` column → `DAY` (`Kind.CONVERTED`), parsed from `partition` (`yyyy-MM-dd`)
  - `toYear(col[, tz])` → `YEAR` (`Kind.CONVERTED`), parsed from `partition_id` (`yyyy`)
  - `toStartOfYear(col[, tz])` → `YEAR` (`Kind.CONVERTED`), parsed from `partition` (`yyyy-MM-dd`)
  - `toStartOfHour(col[, tz])` → `HOUR` (`Kind.CONVERTED`), parsed from `partition_id` (Unix epoch seconds → `Instant` in resolved `ZoneId`, avoiding DST ambiguous local timestamps)
- **DDL**:
  - `DROP_PARTITION`:
    `ALTER TABLE db.t DROP PARTITION ID '<escaped_partition_id>' SETTINGS max_execution_time = <sec>, lock_acquire_timeout = <sec>`
  - `MOVE`:
    `ALTER TABLE db.t MOVE PARTITION ID '<escaped_partition_id>' TO TABLE dst_db.dst_t SETTINGS max_execution_time = <sec>, lock_acquire_timeout = <sec>`
    (verified to work both within the same database and across databases on 24.8 and 25.8).
- **Mandatory `MOVE` compatibility checks (exact match, verified on 24.8 and 25.8)**:
  - Target table exists, is not the source table, and has a **mandatory non-zero UUID** at plan time (missing or zero UUID is `MOVE_TARGET_INCOMPATIBLE`).
  - Same engine **including engine arguments** (e.g. `ReplacingMergeTree(v)` vs `ReplacingMergeTree()` is rejected as `MOVE_TARGET_INCOMPATIBLE`).
  - Identical column names, physical types, and order.
  - Identical `partition_key`, `sorting_key` (`ORDER BY`), `primary_key`, and `storage_policy`.
  - **Exact match** (not superset) of skipping indices (`system.data_skipping_indices`) and projections (24.8 rejects extra indices/projections on the target).
  - Target table must **not** have a column-level `TTL`, a row-deleting table
    `TTL`, or a `GROUP BY` table `TTL` (only `TO DISK`, `TO VOLUME`, and
    `RECOMPRESS` are allowed; otherwise rejected as `MOVE_TARGET_INCOMPATIBLE`).
  - Target UUID equality and structural compatibility are re-checked under the run lock immediately before execution.
- **ClickHouse `MOVE` permissions**:
  - Source table: table-level **`SELECT` + `ALTER DELETE`** (or `ALL` / `ALL PRIVILEGES`) via current user or `enabledRoles()`. (`ALTER TABLE` or `ALTER MOVE PARTITION` alone fails on 24.8; column-level `SELECT(col)` fails on both 24.8 and 25.8.)
  - Target table: table-level **`INSERT`** (or `ALL` / `ALL PRIVILEGES`) via current user or `enabledRoles()`.
- **ClickHouse `MOVE` post-execution and disconnect verification**:
  - Pre-execution snapshot records source `max_block_number` and row count, plus target UUID, target `max_block_number`, and target row count for the same `partition_id`.
  - Confirmed `APPLIED` (normal server success) when source removal is
    confirmed **and** the same-UUID target shows a strictly newer block
    (`targetMaxBlock > preDstMaxBlock`, without requiring row-count parity so
    `ReplacingMergeTree` deduplication merges between snapshot and `MOVE` do not
    trigger false `NEEDS_REVIEW`). On `COMMIT_UNCERTAIN` recovery, confirmed
    `VERIFIED_APPLIED` **only** when the same-UUID target additionally shows row
    increase `>= preSrcRows`. If the source disappeared without arriving at the
    target (for example, dropped by another actor), the result is **`NEEDS_REVIEW`**.
- **ClickHouse `MOVE` behavioral notes**:
  - `MOVE PARTITION TO TABLE` does **not** trigger target `MATERIALIZED VIEW`s and does **not** validate target `CONSTRAINT`s.
- **`max_partition_size_to_drop`** (verified on 24.8 and 25.8):
  - Default is `50000000000` (50 GB) in both `system.server_settings` and
    `system.settings`.
  - Exceeding it on `DROP PARTITION` fails with `Code: 359, SQLState: 22000`
    (`TABLE_SIZE_EXCEEDS_MAX_DROP_SIZE_LIMIT`).
  - Does **not** block `MOVE PARTITION TO TABLE` (verified with
    `SETTINGS max_partition_size_to_drop = 1`).
  - sqlapp does **not** override `max_partition_size_to_drop = 0`; oversized
    partitions fail safely as `DDL_ERROR`.
- **Database identity**: `serverUUID()` (verified on 24.8 and 25.8) +
  `currentDatabase()`.
- **Known limitations (Phase 1)**:
  - **Partial `REVOKE`**: permission pre-checking inspects `SHOW GRANTS` for
    the current user and `enabledRoles()`. If a privilege is granted on `db.*`
    and partially revoked on `db.t`, the pre-check reports `GRANTED` (because
    `CHECK GRANT` is not available on ClickHouse 24.8). The server still
    enforces the revoke and rejects `DROP PARTITION` safely as `DDL_ERROR`.
  - **Real TCP-level mid-DDL disconnect**: recovery classification is verified
    via a simulated disconnect hook against real ClickHouse; real socket
    interruption mid-DDL is not automated. Remaining partitions always result
    in `NEEDS_REVIEW`.

### Vertica (`sqlapp-core-vertica`)

- **Supported and verified version**: Vertica **25.1.0 and later** (verified in
  Docker on `ratiopbc/vertica-ce:v25.1.0-0` with `vertica-jdbc:25.3.0-0`).
  Unverified older Vertica versions (< 25.1) are rejected as `UNSUPPORTED`.
- **Table eligibility**:
  - `v_catalog.tables.partition_expression` is non-blank.
  - `v_catalog.tables.partition_group_expression` is blank (`GROUP BY`
    hierarchical partitioning is rejected as `UNSUPPORTED_KEY`).
  - Empty `partition_key` (occurs on tables whose partition expression was
    altered without `REORGANIZE`) stops planning with `UNREADABLE_BOUND`.
- **Metadata reading (set-based, no N+1)**:
  `v_monitor.partitions` does not have `table_name` directly; it joins
  `v_catalog.projections` and `v_catalog.tables` via `anchor_table_id` (verified on 25.1.0):
  ```sql
  SELECT t.table_schema, t.table_name, p.partition_key
  FROM v_monitor.partitions p
  JOIN v_catalog.projections pr ON pr.projection_id = p.projection_id
  JOIN v_catalog.tables t ON t.table_id = pr.anchor_table_id
  WHERE t.table_schema IN (...) AND t.table_name IN (...)
  GROUP BY t.table_schema, t.table_name, p.partition_key
  ```
- **Recognized `PARTITION BY` expressions (v1, normalized forms verified on 25.1.0)**:
  - `date_trunc('month'|'day'|'year'|'hour', <table>.<col>)` → respective unit
    (`partition_key` format: `2025-01-01 00:00:00`)
  - `((date_part('year', <table>.<col>) * 100) + date_part('month', <table>.<col>))`
    and `YEAR(col)*100 + MONTH(col)` (normalized with `::int` casts) → `MONTH`
    (`partition_key` format: `202501`)
  - `date_part('year', <table>.<col>)` and `YEAR(col)` (normalized with `::int`
    cast) → `YEAR` (`partition_key` format: `2025`)
  - `(<table>.<col>)::date` / `<table>.<col>` (`DATE`) → `DAY`
    (`partition_key` format: `2025-01-15`)
  - `date_trunc(..., "timezone"('<zone>', <table>.<col>))` (`TIMESTAMPTZ`) →
    respective unit with `OffsetDateTime.class` and explicit `zone` matching
    `policy.timeZone`.
- **DDL and return-value inspection**:
  - Identifiers passed to meta-functions are always double-quoted (`"schema"."table"`,
    escaping embedded `"` as `""`) inside SQL string literals (supporting
    uppercase, dots, and quotes).
  - `DROP_PARTITION`: `SELECT DROP_PARTITIONS('<quoted_src>', '<key>', '<key>', false)`
  - `MOVE`: `SELECT MOVE_PARTITIONS_TO_TABLE('<quoted_src>', '<key>', '<key>', '<quoted_dst>', false)`
  - Both implicitly commit an active transaction (verified on 25.1.0).
  - `force_split` is **`false`** (default).
  - **Return value check**: `DROP_PARTITIONS` returns `'Partition does not exist'`
    and `MOVE_PARTITIONS_TO_TABLE` returns `'0 distinct partition values moved'`
    without throwing an error. sqlapp inspects the returned text and refuses to
    mark the operation applied unless `DROP_PARTITIONS` returns
    `'Partition dropped'` or `MOVE_PARTITIONS_TO_TABLE` reports `N >= 1`
    distinct partition values moved.
- **Row counting and post-`MOVE` verification**:
  - Row counts are measured on **one superprojection** per table
    (`v_catalog.projections WHERE anchor_table_id = ? AND is_super_projection = true ORDER BY projection_id LIMIT 1`)
    using `ros_row_count - deleted_row_count` (excluding deleted rows and
    avoiding double-counting across buddy/extra projections).
  - Multi-node rule: for a segmented superprojection (`is_segmented = true`),
    live rows are summed across all nodes; for an unsegmented (replicated)
    superprojection (`is_segmented = false`), live rows are taken as `MAX` of
    the per-node sums (each node holds a full replica).
  - `MOVE` snapshots source live rows + target `table_id`, target `max(ros_id)`,
    and target live rows. After `MOVE`, target `table_id` must match the planned
    `table_id`, target must show a new `ros_id > preDstMaxRosId`, and on
    `COMMIT_UNCERTAIN` recovery target live rows must additionally show an
    increase `>= preSrcRows`. If the source disappeared without arriving at the
    same-`table_id` target (e.g., third-party `DROP`), the result is
    **`NEEDS_REVIEW`**.
- **Mandatory `MOVE` preflight checks**:
  - `MOVE_PARTITIONS_TO_TABLE` auto-creates the target table even when 0
    partitions move. sqlapp verifies at plan time and before execution that
    `targetTable` already exists with a valid `table_id`, differs from source,
    and has compatible columns/types and `partition_expression` (Vertica itself
    also enforces projection/sort/segmentation/constraint compatibility with
    error 7119).
- **Permissions** (verified on 25.1.0, including nested roles and `PUBLIC`):
  - Evaluated via `HAS_TABLE_PRIVILEGE('<quoted_table>', 'TRUNCATE' | 'SELECT' | 'INSERT')`,
    which enforces both the table privilege and schema `USAGE` (across direct
    grants, nested roles, and `PUBLIC`, throwing `42501` / `42V01` when schema
    `USAGE` or table access is missing, mapped to `DENIED`).
  - `DROP_PARTITION`: `TRUNCATE` on source + `USAGE` on source schema.
  - `MOVE`: `SELECT` + `TRUNCATE` on source, `INSERT` on target, and `USAGE` on
    both schemas.
- **Database identity**: `v_catalog.databases` (`database_id`, `database_name`);
  parent identity uses `v_catalog.tables.table_id` (`long` + `String`).
  In-JVM cooperative lock is keyed by `database_id` + `table_id`.

---

## Phase 1 completion gates (Docker tests)

The following concurrency / fault scenarios are required completion gates for
Phase 1:

- ClickHouse `DROP PARTITION` while a background merge is confirmed active in
  `system.merges` on the target partition.
- Simulated mid-DDL disconnect recovery via a custom `executeExpiry` hook
  against real ClickHouse (`NEEDS_REVIEW` when the partition is still present;
  `VERIFIED_APPLIED` when absent or recreated with strictly newer
  `min_block_number > pre.max_block_number`). Real TCP-level mid-DDL socket
  interruption is not yet automated.

---

## Phased delivery plan

1. **Phase 1 — Common foundation + ClickHouse `DROP_PARTITION`**:
   - Common changes in `sqlapp-core`, `sqlapp-command`, `sqlapp-gradle-plugin`:
     `isAutoPartitioned`, `DROP_PARTITION` / `MOVE` actions, `expiries()` rename,
     nullable `ahead` / `nameTemplate` with preserved fingerprints,
     `Kind.CONVERTED` timezone & `valueClass` support, expired-only
     `stateFingerprint`, `supportsTransactions()`, `ParentTableIdentity.uid`,
     in-JVM lock `WARNING`, and pre-execution snapshot verification.
   - ClickHouse `PartitionInspector`, `PartitionDdlFactory` (`DROP_PARTITION`),
     `PartitionApplySupport` (in-JVM lock, `serverTimeZone()` check, `max_time` /
     `max_date` guard, `SETTINGS` timeouts, block-number verification), unit
     tests and Docker tests.
2. **Phase 2 — ClickHouse `MOVE`**:
   - `PartitionCatalogReader` target-table detail loading, mandatory
     target-table compatibility checks (`engine`, columns, keys, storage policy,
     skipping indices, projections), and Docker tests.
3. **Phase 3 — Vertica `DROP_PARTITION` and `MOVE`** (**implemented & verified**):
   - `Vertica25_1` dialect version gate (`>= 25.1.0`; older versions remain `UNSUPPORTED`),
     `VerticaTableReader` set-based `v_monitor.partitions` reading,
     `VerticaPartitionInspector`, `VerticaPartitionDdlFactory`,
     `VerticaPartitionApplySupport` (`ALTER SESSION SET LockTimeout` +
     `SET SESSION RUNTIMECAP`, return-string inspection, superprojection live-row
     counting, `HAS_TABLE_PRIVILEGE` + schema `USAGE` checks, quoted
     identifiers), unit tests, and Docker tests against
     `ratiopbc/vertica-ce:v25.1.0-0`.
