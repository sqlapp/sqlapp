# Partition maintenance

sqlapp keeps date partitions of a table ready ahead of time. The `partitions`
section of the maintenance policy file `maintenance.yaml` says how each table
is partitioned over time; `planMaintenance` compares the policies with the
database and reports what is missing, and `applyMaintenance` creates the
missing partitions. When a policy and the task both allow it, the apply also
detaches expired partitions. The other sections of the file are specified in
[Database maintenance](../development/maintenance.md); this version supports
only `partitions`, and a file with another section is an error.

| Task | What it does | Database effect |
|---|---|---|
| `planMaintenance` | Plans the partitions of the current period and the coming periods, lists expired partitions and reports what cannot be done | Read-only |
| `applyMaintenance` | Creates the missing partitions of the current and coming periods, and runs allowed expiry operations (detach, archive, drop, or direct partition drop/move) | Creates partitions; detaches, archives, drops, or moves expired partitions only when both the policy and the task allow it |

Without an `expiry` setting, expired partitions are only reported. With `expiry`,
a detached partition stays as an ordinary table with its rows unless `archive`
or `drop` is also configured and allowed by the task. See
[Detaching expired partitions](#detaching-expired-partitions) and
[Archiving and dropping detached partitions](#archiving-and-dropping-detached-partitions).

## Minimal example

`maintenance.yaml`:

```yaml
partitions:
  - id: events-monthly
    table: public.events
    interval: MONTH
    timeZone: Asia/Tokyo
    ahead: 3
    retention:
      months: 12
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
}
```

`gradlew planMaintenance` writes the plan to `build/maintenance/plan.json`
and a summary to the console. `gradlew applyMaintenance` plans again
and creates the missing partitions. See [Getting started](getting-started.md)
for the plugin and JDBC driver setup.

The table is usually already partitioned by RANGE on one `date`, `timestamp` or
`timestamp with time zone` column, or on one of the
[expression keys](#expression-keys), for example:

```sql
CREATE TABLE public.events (
    id bigint NOT NULL,
    created_at timestamptz NOT NULL
) PARTITION BY RANGE (created_at);
```

On supported databases, an empty ordinary table can also be initialized directly
by setting `partitionBy` (and optionally `start` and `subpartitionBy`); see
[Initializing an empty table](#initializing-an-empty-table).

## Policy settings

| Setting | Meaning |
|---|---|
| `id` | Required. Stable identifier of the policy in plans, records and reports. It must be unique in the file. |
| `table` | Required. `schema.table`, or `table` when it is in exactly one schema. A name found in several schemas is an error. |
| `interval` | Required. `HOUR`, `DAY`, `MONTH` or `YEAR`: one partition per hour of local time, or per calendar day, month or year. |
| `yearStartMonth` | Optional, only with `YEAR`. First month of the year, 1 to 12; default `1`. With `4` the year `2026` runs from 2026-04-01 to 2027-04-01, a fiscal year. |
| `timeZone` | Required. Time zone, such as `Asia/Tokyo` or `UTC`, that decides where days and months start and which period is current. It is always given, so the result does not depend on the machine that runs the task. |
| `ahead` | Number of periods to have after the current one. Default `1`. `0` keeps only the current period. |
| `retention` | Optional. How long partitions are kept, counted back from the start of the current period: `hours: n`, `days: n`, `months: n` or `years: n` in the unit of `interval`, with `n` of 1 or more. It only decides which partitions are expired; by itself it allows no operation. |
| `expiry` | Optional. What to do with expired partitions; needs `retention`. See [Detaching expired partitions](#detaching-expired-partitions). |
| `maxPartitions` | Optional. Most periods to keep, `ahead + 1` plus `retention`; a policy that keeps more stops its table (`MANY_PARTITIONS`). It counts the periods of the policy, not the partitions that exist: a default partition, partitions outside the policy and partitions not yet detached are not counted. Without it, PostgreSQL warns above 1,000, because planning gets slower with many partitions. |
| `defaultPartition` | Optional. `moveRows: true` with `maxRows: n` moves the rows of a new partition out of the default partition. See [Moving rows out of the default partition](#moving-rows-out-of-the-default-partition). |
| `fileGroup` | Optional (SQL Server). Target filegroup for `ALTER PARTITION SCHEME ... NEXT USED` (and `ALL TO (...)` during initialization; defaults to `PRIMARY`). When omitted on an already partitioned table, the filegroup of the last partition is reused. |
| `partitionBy` | Optional. Range partition key column name used to initialize an empty ordinary table (or verify the existing partition key; mismatch reports `KEY_MISMATCH`). See [Initializing an empty table](#initializing-an-empty-table). |
| `start` | Optional. Earliest period to create when initializing an empty table (`YYYY-MM-DD` or ISO-8601 local date/time). Ignored on an already partitioned table. |
| `subpartitionBy` | Optional. Composite `HASH` subpartitioning (`type: HASH`, `column`, `count`) for empty-table initialization and verification on MySQL, MariaDB, OceanBase 4.2+ MySQL, PostgreSQL 11+, Oracle 18c+ and SAP HANA 2.0+. On MySQL, MariaDB and OceanBase MySQL, integer columns use `SUBPARTITION BY HASH` and supported non-integer columns (such as `VARCHAR`, `BINARY`, or MariaDB `UUID`) use `SUBPARTITION BY KEY` (`TEXT`, `BLOB`, `JSON`, and spatial types are rejected). Reported as `UNSUPPORTED_OPERATION` on SQL Server and TiDB. |
| `nameTemplate` | Optional. Name of a new partition. `{table}` is the table name and `{start:pattern}` is the start of the period in a `DateTimeFormatter` pattern. Default `{table}_p{start:yyyyMMddHH}` for `HOUR`, `{table}_p{start:yyyyMMdd}` for `DAY`, `{table}_p{start:yyyyMM}` for `MONTH` and `{table}_p{start:yyyy}` for `YEAR` (the year in which the period starts). The names of the current, `ahead` and retained periods must all differ (`NAME_IN_USE`). |

When the table is already partitioned, the partition key and its type come from
the table; setting `partitionBy` (and `subpartitionBy`) verifies that the table
matches the policy. Unknown keys, values of the wrong type and missing values
are errors. Every error is reported with its place, such as
`policies[1].retention`, and the database is not read until the file is valid.

Subpartition policies require exactly one column, not a multi-column key or an
expression. Column resolution prefers the exact Schema name; a spelling that
differs only in case is accepted only when unambiguous. Oracle and PostgreSQL
compare the resolved column identity, preserving case-sensitive quoted names.
PostgreSQL also requires every leaf to have `MODULUS` equal to the configured
count, with distinct `REMAINDER` values covering the entire hash space. Missing,
unreadable or mixed-modulus bounds report `KEY_MISMATCH`.

### Periods and bounds

- The plan covers the current period and `ahead` periods after it. With
  `MONTH`, `ahead: 3` and a run on 2026-12-05, the periods are 2026-12, 2027-01,
  2027-02 and 2027-03. Missing past periods are not filled.
- Bounds follow the calendar of `timeZone`; a day is not counted as 24 hours.
- `date` keys use the dates. `timestamp` keys use the local date and time of
  `timeZone`. `timestamp with time zone` keys use the instant of the local
  date and time in `timeZone`, written with its offset, such as
  `'2027-01-01 00:00:00+09:00'`, so the session time zone does not change it.
- For a `timestamp with time zone` key, a period boundary that does not exist
  or exists twice in local time, around a daylight saving change at midnight,
  is an error (`LOCAL_TIME_NOT_UNIQUE`). It is not moved.
- `HOUR` needs a `timestamp` or `timestamp with time zone` key. With a
  `timestamp with time zone` key, every daylight saving change falls on an hour
  boundary, so a time zone with any future offset change, such as
  `America/New_York`, stops the table (`TIME_ZONE_NOT_FIXED`); use `UTC` or a
  zone without such changes, such as `Asia/Tokyo`. A `timestamp` key holds local
  wall time and may use any zone: a skipped hour gets an empty partition and a
  repeated hour shares one. For `HOUR`, run the apply at least once an hour with
  `ahead` of 2 or more.
- An existing partition with the same bound is a created period, whatever its
  name. A partition that holds more than one period is reported as a layout
  difference (`COVERED_BY_LARGER_PARTITION`); it is not split.
- A partition whose upper bound is at or before the retention boundary is
  expired. A partition across the boundary is kept.
- Partitions can be in another schema than their table; they are found in any
  schema.

### Expression keys

On PostgreSQL the key may also be one expression of these shapes, with
`hour`, `day`, `month` or `year` equal to `interval` (a `YEAR` with
`yearStartMonth` other than 1 matches no expression):

```sql
PARTITION BY RANGE (date_trunc('month', created))
PARTITION BY RANGE (date_trunc('day', created AT TIME ZONE 'Asia/Tokyo'))
PARTITION BY RANGE (date_trunc('month', created, 'Asia/Tokyo'))
```

- The first takes a `timestamp` column. The second and third take a
  `timestamp with time zone` column; the third needs PostgreSQL 16 or later,
  where that `date_trunc` is `IMMUTABLE` (PostgreSQL 15 and earlier refuse to
  create such a key). `date_trunc('month', created)` on a
  `timestamp with time zone` or `date` column is refused by PostgreSQL itself.
- The zone in the key must be `timeZone` of the policy, written as an IANA
  region name such as `Asia/Tokyo`, or `UTC`. Abbreviations, offsets such as
  `+09` and `Etc/` names are not supported.
- The key is recognized from the catalog by function, argument types,
  constants, column and operator class, never from its text. A function of
  the same name in another schema, a cast, another unit or any other shape is
  `UNSUPPORTED_KEY` with the reason. A unit other than `interval` is
  `KEY_UNIT_MISMATCH`; another zone is `KEY_TIME_ZONE_MISMATCH`.
- Bounds are values of the key, such as `'2026-12-01 00:00:00'`. For the third
  shape the database computes the bounds and the retention boundary with the
  unit and zone of the key; the plan keeps them as UTC instants, and bounds that
  repeat or go backwards stop the table (`KEY_BOUNDS_INVALID`).
- An existing partition whose bound is not at the start of a month or day of
  the key cannot be matched to the periods and stops the table
  (`BOUND_NOT_ALIGNED`).
- Moving rows out of the default partition compares the key expression,
  written by sqlapp with `pg_catalog` functions, with the bounds. A row whose
  key is `NULL` stays in the default partition.
- The plan target shows the key (`key`: kind, shape, column, unit, zone and
  operator class), and a change of the key changes `stateFingerprint`.
- YugabyteDB reports expression keys as `UNSUPPORTED_KEY` until they are
  checked there.

### Partition names

A new name is checked against the identifier length limit of the database,
which is read from the database in bytes of its encoding (PostgreSQL:
`max_identifier_length` bytes of `server_encoding`). A name that is too long is
an error (`NAME_TOO_LONG`); it is not shortened. When the limit or the encoding
is not known, the operation is not ready and is not applied. A name used by
another table is an error (`NAME_IN_USE`).

## Initializing an empty table

When a table is an ordinary (non-partitioned) empty table and the policy sets
`partitionBy`, `planMaintenance` plans an `INITIALIZE_TABLE` operation and
`applyMaintenance` converts the table into a range-partitioned table with its
initial partitions (`start` through `current + ahead`):

```yaml
partitions:
  - id: events-monthly
    table: public.events
    interval: MONTH
    timeZone: Asia/Tokyo
    ahead: 2
    partitionBy: created_at
    start: "2026-01-01"
    subpartitionBy:
      type: HASH
      column: tenant_id
      count: 4
```

- **Empty-table guard**: Initialization only runs on an empty table. A non-empty
  table fails planning and apply with `TABLE_NOT_EMPTY`. During `applyMaintenance`,
  the table is locked exclusively and probed again before running DDL.
- **Key and constraint alignment**: Primary keys and unique constraints/indexes
  must include `partitionBy` (and `subpartitionBy.column` when set).
- **Schema diff preservation**: Once initialized, schema diffs (`diffSchemaXml`,
  `generateDiffSql`) preserve DB-side partitioning by default even when the
  source schema definition stays an ordinary `CREATE TABLE` (see
  [Upgrading](../upgrading.md)).
- **PostgreSQL recreation**: Outgoing foreign keys are recreated with their
  modeled options before the old table is dropped; virtual foreign keys remain
  logical only. The original owner and table/column grants, including grant
  options, are restored in the same transaction. Replacement tables do not gain
  extra default privileges; newly created period tables and hash leaves belong
  to the original owner. Grants issued by a non-owner are reported as
  `INITIALIZATION_BLOCKED` before DDL, since their grant chains cannot be replayed
  faithfully; have the owner reissue those grants before initialization.
- **Unknown initialization result**: After a lost connection or unknown commit,
  verification checks the range key, subpartition configuration and every
  initial period. It reports `VERIFIED_NOT_APPLIED` when the original empty
  table is unchanged, or `NEEDS_REVIEW` for partial or mismatched partitioning.
- **Dialect support**:
  - **MySQL 8.0+ / MariaDB 10.5+** (and Aurora MySQL): `ALTER TABLE ... PARTITION BY RANGE ... [SUBPARTITION BY HASH|KEY (...) SUBPARTITIONS <count>] (...)` (`HASH` for integer columns, `KEY` for supported non-integer columns; existing `HASH` and `KEY` subpartitioned tables are both accepted). Expired subpartitioned periods support period-level `DROP_PARTITION` (with `PARTITION_DROP` allowed); `DETACH` is rejected with `UNSUPPORTED_OPERATION` without falling back.
  - **TiDB 7.5+**: `ALTER TABLE ... PARTITION BY RANGE ... (...)` on empty tables (`subpartitionBy` is `UNSUPPORTED_OPERATION`).
  - **OceanBase 4.2+ MySQL**: `ALTER TABLE ... PARTITION BY RANGE ... [SUBPARTITION BY HASH|KEY (...) SUBPARTITIONS <count>] (...)` on empty tables (`HASH` for integer columns, `KEY` for supported non-integer columns); expired subpartitioned periods support period-level `DROP_PARTITION` (with `PARTITION_DROP` allowed).
  - **PostgreSQL 11+** (and YugabyteDB 15+ with `yb_ddl_transaction_block_enabled` and `enable_object_locking_for_table_locks`, plus experimental Aurora PostgreSQL, AlloyDB, EDB Oracle): transactional recreate and swap with `HASH` subpartition leaves (`<period>_h<i>`) and catalog blocker checks (views, rules, triggers, foreign keys, publications). Expired subpartitioned periods support period-level `DETACH` (including `CONCURRENTLY`) and post-detach `drop`; `archive` is rejected with `UNSUPPORTED_OPERATION` because `ALTER TABLE ... SET SCHEMA` does not move child leaves.
  - **SQL Server 2016 SP1+**: creates a dedicated `PARTITION FUNCTION` (`pf_<schema>_<table>`) and `PARTITION SCHEME` (`ps_<schema>_<table>`) and aligns all clustered and non-clustered indexes and PK/UNIQUE constraints onto the scheme. `subpartitionBy` is reported as `UNSUPPORTED_OPERATION`.
  - **Oracle 18c+ (12.2+ dialect model)**: `ALTER TABLE ... MODIFY PARTITION BY RANGE (...) [SUBPARTITION BY HASH (...) SUBPARTITIONS <count>] (...) UPDATE INDEXES`. Because Oracle DDL performs an implicit `COMMIT` before executing (releasing any preceding `LOCK TABLE`), `planMaintenance` emits a `WARNING` advising operational exclusion of concurrent writers during initialization. Expired subpartitioned periods support period-level `DROP_PARTITION` (with `PARTITION_DROP` allowed); `DETACH` is rejected with `UNSUPPORTED_OPERATION` without falling back.
  - **SAP HANA 2.0+**: `ALTER TABLE ... PARTITION BY RANGE (<col>) (PARTITION ...)` (and heterogeneous `SUBPARTITION BY HASH (<subcol>) PARTITIONS <count>` when `subpartitionBy` is set) on empty column tables (auto-committing DDL; emits a `WARNING` advising operational exclusion of concurrent writers).
  - **IBM Db2 LUW 11.5 / 12.1**: transactional recreate and swap (`CREATE TABLE ... PARTITION BY RANGE (...) (...)`, `DROP TABLE`, `RENAME TABLE`, and index recreation) on empty row-organized tables without foreign keys, triggers, or dependent views/MQTs (`subpartitionBy` is `UNSUPPORTED_OPERATION`).
  - **IBM Informix 14.10+**: transactional `ALTER FRAGMENT ON TABLE ... INIT FRAGMENT BY EXPRESSION (...)` on empty non-subtable tables with a known dbspace (`subpartitionBy` is `UNSUPPORTED_OPERATION`).
  - **Not applicable**: ClickHouse and Vertica create partitions automatically on `INSERT` and report `UNSUPPORTED_OPERATION` for initialization.

## Reading the plan

Each policy gets one status.

| Status | Meaning |
|---|---|
| `NO_CHANGE` | Every period has a partition. |
| `CHANGES` | Partitions are to be created, detached, or have a pending detach finished. |
| `UNSUPPORTED` | The table, its key or the database is not supported. |
| `VALIDATION_FAILED` | The policy or the database state did not pass the checks. |

`UNSUPPORTED` and `VALIDATION_FAILED` are never counted as success. When a
period overlaps part of an existing partition, or a bound of an existing
partition cannot be read, the whole table is stopped (`stopped: true`):
nothing is planned for it, and the issues name the affected periods. Other
tables are still planned.

The JSON plan (`formatVersion: 1`) has one section for each kind planned under
`kinds`. Its `kinds.partitions` section has its own `formatVersion` and holds:

| Part | Contents |
|---|---|
| `baseTime`, `policies[].policy` | Time the plan was made for and the policy with its defaults resolved |
| `environment`, `database` | Product, version, identifier limit and database identity |
| `policies[].target` | Table, key column and type, start of the current period, table OID |
| `policies[].operations` | Operations in the order they run: `FINALIZE_PARTITION`, then `CREATE_PARTITION`, then `DETACH_PARTITION`, each with name, bounds, SQL, whether the SQL can run in a transaction, preconditions and `ready` |
| `policies[].retention` | Retention boundary, expired partitions, and `deferredByLimit`: expired partitions left for later runs by `maxPerRun` |
| `policies[].issues` | Severity, code, partition, period and message of each problem |
| `summary` | Number of policies by status |

A precondition is `CONFIRMED`, `UNCONFIRMED` or `ENFORCED_BY_DDL`. An operation
is `ready` when it has SQL and no precondition is `UNCONFIRMED`; `ready` does
not promise success, because permissions, locks and timeouts are checked when
it is applied. `ENFORCED_BY_DDL` means the database checks the condition when
the DDL runs. With a default partition, adding a partition scans the default
partition while it holds the lock on the table; a large default partition keeps
the lock long. The plan reads whether the default partition has rows of each
new range: such rows are the error `DEFAULT_PARTITION_HAS_ROWS` unless the
policy moves them.

| Value | Use |
|---|---|
| `policyFingerprint` | Identity of the policy with its defaults resolved |
| `stateFingerprint` | Identity of the observed database state: product, version, identifier limit, table, key and partitions |
| `planId` | Identity of the plan: both fingerprints, the base time and the resolved operations |
| `baseTime` | Repeats decisions that depend on time |

`planMaintenance` accepts `baseTime`, an ISO-8601 instant such as
`2026-12-05T00:00:00Z`, to plan for another time. The same `baseTime` gives the
same plan only with the same policy, database state and sqlapp version.

## Applying

`applyMaintenance` plans again at the time it runs and, for each
table in its own transaction:

1. sets the lock and statement timeouts,
2. takes the run lock of the table without waiting,
3. reads the table again and plans again under the lock,
4. checks that the table is the same one, an approved plan if given, the
   preconditions and the permissions,
5. records the start, runs the DDL in order and commits.

Expired partitions are detached after that, in their own step; see
[Detaching expired partitions](#detaching-expired-partitions). A table that
fails is rolled back and the other tables go on; the task then fails. The DDL
is never run again automatically.

| Setting | Meaning |
|---|---|
| `policyFile` | Required. The maintenance policy file. |
| `only` | Kinds to apply, by section name such as `partitions`. Default: every section of the file. |
| `approvedPlanFile` | Optional. A JSON plan written by `planMaintenance` to apply against. |
| `outputFile` | Optional. Fixed path for a JSON summary of the latest run (`status`, `successful`, `attentionRequired`, `attentionReasons`, `runDirectory`, `logFile`, section summaries, `notApproved` and `failures`; no password or JDBC URL), useful for monitoring and notifications. |
| `runDirectory` | Directory of the run records (`run.json`, per-table records, timestamped `run.log` and host lock `.maintenance.lock`). Default `<project directory>/maintenance/runs`. When it is not set and `<project directory>/partition-maintenance/runs` of an earlier version exists, the task stops; set `runDirectory` to the old directory, or move its records. |
| `lockTimeout` | Longest wait for one lock, as an ISO-8601 duration. Default `PT3S`. |
| `statementTimeout` | Longest time of one statement of partition maintenance, as an ISO-8601 duration. Default `PT30S`. |
| `allowedOperations` | Operations the task may run that remove data or block a table: `PARTITION_DETACH`, `PARTITION_FINALIZE` to finish a pending detach, `DETACHED_TABLE_ARCHIVE` and `DETACHED_TABLE_DROP` for [detached tables](#archiving-and-dropping-detached-partitions), `PARTITION_DROP` and `PARTITION_MOVE` for the direct expiry of [ClickHouse](#clickhouse) and [Vertica](#vertica), `PARTITION_DEFAULT_ROW_MOVE` to move rows out of the default partition when a policy asks for it, `ROW_DELETE` for [row purge](row-purge.md), `INDEX_REBUILD_OFFLINE` for [index maintenance](index-maintenance.md) and `RUN_RECORD_DELETE` for local `housekeeping` of old run directories. Default none. |
| `maxClockSkew` | Largest difference between the clocks of the database and the task for new detaches to run, as an ISO-8601 duration. Default `PT5M`; it cannot be turned off. Finishing an already pending detach does not use this clock check. |
| `maxDuration` | Longest time of the whole apply for [index](index-maintenance.md#applying) and [statistics](statistics-maintenance.md#applying) maintenance, as an ISO-8601 duration: no operation of these kinds starts after it, and a resumable rebuild pauses at it. Default none. |

Timeouts are from 1 millisecond to one day; one day is a limit of this
version. They apply to each lock and each statement, so a table with several
partitions to create can take longer in total. A lock wait or a statement that
runs out of time is reported as `LOCK_TIMEOUT` or `STATEMENT_TIMEOUT` with its
SQLSTATE.

### Results

| Result | Meaning |
|---|---|
| `APPLIED` | The partitions were created and committed. |
| `NO_CHANGE` | Nothing to create. |
| `NOT_APPLIED` | Not applied: a plan issue, an unconfirmed precondition, a permission, an approved plan or a replaced table. |
| `NOT_ALLOWED` | Not applied: the plan moves rows out of the default partition and `allowedOperations` does not have `PARTITION_DEFAULT_ROW_MOVE`. Nothing is created for the table. |
| `DEFERRED_CONCURRENT` | Not applied: another run holds the run lock of the table. The next run plans again. |
| `FAILED` | The DDL or a read failed and was rolled back. |
| `COMMIT_UNCERTAIN` | The commit was sent, but its result is not known and could not be checked. |
| `VERIFIED_APPLIED` | The commit result was not known; the planned partitions were found afterwards. This does not prove that this run committed them. |
| `VERIFIED_NOT_APPLIED` | The commit result was not known; the table was found unchanged. |
| `NEEDS_REVIEW` | The commit result was not known, and the table is in neither state. Check it before the next run. |

The task succeeds only when every table is `APPLIED`, `NO_CHANGE` or
`VERIFIED_APPLIED`, its expiry and pending-detach results are successful as
described in [Expiry results](#expiry-results), and every record was written.
`DEFERRED_CONCURRENT` fails the task.

When the commit result is not known, the connection is ended at once with
`abort`, without commit, and given back to the pool; it is never used again.
A new connection then takes the run lock, waiting at most 30 seconds, and
reads the table. When the database cannot be shown to be the same one, the
result stays `COMMIT_UNCERTAIN`. When the driver cannot end the connection,
the connection is left as it is and not closed, because closing it could
commit an open transaction with some drivers.

### Run records

```text
maintenance/runs/
  20261206T101530Z-<run id>/
    run.json
    <plan id>.json
```

Each run gets a new directory; an existing run is never written. `run.json`
holds the run, the database identity, the summary and the state of the
connection (`OPEN`, `DISCARDED_AND_CLOSED` or `DISCARDED`). Each table file
holds the plan and fingerprints, the SQL that ran, the result, the failure kind
and SQLSTATE. The partitions about to be detached or finished are written to it
before their DDL, with their OIDs and typed bounds (status `EXPIRY_STARTED` or
`RECOVERY_STARTED`); the result replaces them when the table finishes. Files are replaced in one step through a temporary file. The start
of a run and of each table is written before any DDL; when it cannot be
written, nothing is applied. A record that cannot be written after a commit is
reported apart from the database result. Records hold no password or connection
URL. Do not run again from a record alone: the next run always reads the
database.

### Applying an approved plan

To apply only what was reviewed, keep the JSON from `planMaintenance`
and pass it as `approvedPlanFile`. The approved plan is not the input of the
SQL: the task plans again under the run lock and applies only when the new plan
matches the approved one in the database identity, the table OID,
`policyFingerprint`, `stateFingerprint` and the operations, with their bounds,
order and preconditions. A table with nothing to create is checked too.
Partitions to detach are compared again before they are detached; a pending
detach to finish must be in the approved plan, and after it is finished the
creation and the detaches are compared as described in
[Finishing a pending detach](#finishing-a-pending-detach).
When anything differs, for example after the next month starts, nothing is
applied for that table; make a new plan. An approved plan without a
`kinds.partitions` section applies no partition maintenance and reports
`NOT_APPROVED`, which does not fail the task. A plan of the earlier
`planPartitionMaintenance` task is rejected; make the plan again.

The database identity is the PostgreSQL `system_identifier`, the database OID
and the database name. `system_identifier` comes from `pg_control_system()`;
when the user cannot run it, the identity is incomplete and an approved plan
cannot be used. A plan made before a database version change does not match
after it, because the version is part of `stateFingerprint`. Physical copies of
a cluster keep the same `system_identifier`, so do not use them side by side as
targets. On YugabyteDB each node has its own `system_identifier`, so the
`universe_uuid` of `yb_servers()` takes its place: a plan made through one node
applies through another, and connections of one run may reach different nodes.

## Detaching expired partitions

An `expiry` setting detaches expired partitions:

```yaml
partitions:
  - id: events-monthly
    table: public.events
    interval: MONTH
    timeZone: Asia/Tokyo
    retention:
      months: 12
    expiry:
      action: DETACH
      mode: NORMAL        # or CONCURRENTLY
      maxPerRun: 1
      finalizePending: false
```

```groovy
applyMaintenance {
    // ...
    allowedOperations = ['PARTITION_DETACH']
}
```

| Setting | Meaning |
|---|---|
| `action` | Required. `DETACH`. The partition stays as an ordinary table with its rows. |
| `mode` | Required. `NORMAL` detaches in a transaction and takes an `ACCESS EXCLUSIVE` lock on the table. `CONCURRENTLY` runs outside a transaction with a weaker parent lock, but still needs an exclusive child lock to finish and can wait for other transactions. It needs PostgreSQL 14 or later and no default partition. |
| `maxPerRun` | Most partitions of the table to detach, or to finish, in one run. Default `1`. |
| `finalizePending` | `true` to finish, before anything else, a concurrent detach that sqlapp started and that was interrupted. Default `false`. See [Finishing a pending detach](#finishing-a-pending-detach). |

Both sides must allow an operation: the policy with `expiry`, and the task with
`allowedOperations`. A policy operation that the task does not allow is
`NOT_ALLOWED` and fails the task; nothing is detached.

- The oldest partitions go first, by upper bound, then schema and name. Expired
  partitions left by `maxPerRun` are reported as `deferredByLimit`; they do not
  fail the task and are taken by later runs.
- Only ordinary tables that are direct partitions of the table are detached. A
  partition whose lower bound is `MINVALUE`, a foreign table or a partitioned
  partition is reported (`EXPIRED_NOT_AUTOMATIC`) and left to be handled by
  hand. A default partition is never expired.
- Detaching runs after the creation of the same table and only when it
  succeeded; a failed detach does not undo the creation.
- Before the DDL, the task takes the run lock again, plans again, checks an
  approved plan, the permissions and that each partition is still attached by
  its OID, then records the partitions. Foreign keys that reference the table
  are checked by PostgreSQL when it detaches; a detach they reject is `FAILED`.
- The clock of the database (`clock_timestamp()`) must be within
  `maxClockSkew` of the clock of the task; otherwise nothing is detached. A run
  with a fixed `baseTime` never detaches.
- With `CONCURRENTLY`, `mode` is never changed to `NORMAL`. A default partition
  is an error (`CONCURRENT_DETACH_WITH_DEFAULT`) that stops the table, as does a
  database older than PostgreSQL 14 (`UNSUPPORTED_OPERATION`). The run lock is
  held for the session, and `lockTimeout` and `statementTimeout` are set for the
  session while the DDL runs, then put back; when they cannot be shown to be
  back, the connection is discarded. `statementTimeout` limits the wait of
  `CONCURRENTLY` for other transactions too.
- A concurrent detach that is interrupted, for example by `statementTimeout`,
  may stay pending in PostgreSQL. While a detach of the table is pending, no new
  partition of it is detached (`PENDING_DETACH`), in either mode.

### Finishing a pending detach

A pending detach is finished with `ALTER TABLE ... DETACH PARTITION ... FINALIZE`. sqlapp does it only when all of these hold:

1. the policy has `finalizePending: true`,
2. the task allows `PARTITION_FINALIZE` in `allowedOperations`,
3. a start record of a concurrent detach by sqlapp is found under the same
   `runDirectory`, of the same database, table OID, partition OID, name and
   bounds; records of runs that did not finish or whose result is not known
   count,
4. with an approved plan, the plan lists the finish (`FINALIZE_PARTITION`).

The finish runs first, before the creation and new detaches, and counts toward
`maxPerRun`. Under the run lock it checks again the plan, the approved plan,
that only that partition is pending, its OID and the permissions. When a record
is missing, cannot be read or does not agree, the detach is not finished: the
result gives the reason and asks you to check the partition and run `FINALIZE`
by hand. A record in another `runDirectory` is not found, so a detach started
with other records is finished by hand. A finish that ran and did not succeed,
or whose result is not known, stops every other operation of the table in that
run.

When recovery is refused before its DDL, creation may still proceed, but the
task fails and no new detach starts while the pending detach remains. A fixed
`baseTime` also prevents automatic recovery.

With an approved plan made while the detach was pending, the finish is checked
against the whole plan. After the finish, the creation is compared without
`stateFingerprint`, which the finish changed, and nothing may be left to
finish; the detaches are compared after taking off the finishes from
`maxPerRun`, which is what the plan listed. No operation outside the approved
plan is added.

### Expiry results

The expiry result and the pending-detach result of each table are reported
apart from its creation result, in the console, the table record and
`run.json` (`expiryStatus`, `recoveryStatus`).

| Result | Meaning |
|---|---|
| `NONE` | The policy has no such operation. |
| `APPLIED` | The partitions were detached, or the pending detach was finished. |
| `NO_CHANGE` | Nothing to do. |
| `NOT_ALLOWED` | The policy asks for an operation that the task does not allow. |
| `NOT_APPLIED` | Not run: the creation failed, the clocks differ, a fixed `baseTime`, the plan, an approved plan, a permission, a partition that changed, or the records. |
| `DEFERRED_CONCURRENT` | Another run holds the run lock of the table. |
| `PENDING_DETACH` | A detach of the table is pending and needs `FINALIZE`. |
| `FAILED` | The DDL failed. |
| `COMMIT_UNCERTAIN`, `VERIFIED_APPLIED`, `VERIFIED_NOT_APPLIED`, `NEEDS_REVIEW` | As for the creation; the partitions are read again by OID. |

`NONE`, `APPLIED`, `NO_CHANGE` and `VERIFIED_APPLIED` are successful; every
other result fails the task.

When the connection is lost after a commit and the reconnect verifies that
commit, the run does not go on with the next partition or table, because the
discarded connection no longer holds the run lock. If targets are left, the
result is `NOT_APPLIED` and names them, so the task fails; the verified
targets keep their own result and the next run takes the rest. This applies
to `CONCURRENTLY` detaches and to archiving and dropping.

## Archiving and dropping detached partitions

A detached partition stays as an ordinary table. `archive` and `drop` in
`expiry` handle those tables in later runs:

```yaml
    expiry:
      action: DETACH
      mode: NORMAL
      archive:
        schema: archive      # must exist; sqlapp does not create it
        maxPerRun: 1
      drop:
        after:
          months: 3          # or days, counted from the detach
        maxPerRun: 1
```

```groovy
applyMaintenance {
    // ...
    allowedOperations = ['PARTITION_DETACH', 'DETACHED_TABLE_ARCHIVE', 'DETACHED_TABLE_DROP']
}
```

| Setting | Meaning |
|---|---|
| `archive.schema` | Schema the table is moved to with `ALTER TABLE ... SET SCHEMA`. Its indexes, owned sequences and types move with it. |
| `archive.maxPerRun` | Most tables of the policy to archive in one run. Default `1`. |
| `drop.after` | `days` or `months`, positive. A table is dropped with `DROP TABLE ... RESTRICT` once this has passed since sqlapp confirmed its detach. |
| `drop.maxPerRun` | Most tables of the policy to drop in one run. Default `1`. |

- Only tables that sqlapp detached are touched: a record of an earlier run in
  the same `runDirectory` must confirm the detach, for the same database and
  table. A table detached by hand, or with other records, is never archived or
  dropped. A table detached in a run is archived or dropped in a later run.
- The table is looked up by its OID. It must still have the recorded name, be
  in the recorded schema or the archive schema, and be an ordinary table that
  is not a partition and has no inheritance. A table that was renamed or moved
  elsewhere is left alone.
- With `archive`, only tables in the archive schema are dropped. A table moves
  at most one step in a run, and the drop runs only when the archive of the
  table succeeded or had nothing to do.
- A name in the archive schema that the move would take (`ARCHIVE_NAME_IN_USE`)
  or a missing archive schema is a planning error. A dependent view or foreign
  key makes the drop `FAILED` (`RESTRICT`); nothing is dropped with `CASCADE`.
- Each table runs in its own transaction: the run lock, a check by OID, the
  permissions, `LOCK TABLE ... IN ACCESS EXCLUSIVE MODE` (bounded by
  `lockTimeout`), the same checks again, then the start record and the DDL.
  The user needs the privileges of the owner of the table, `USAGE` on its schema
  and, to archive, `CREATE` on the archive schema.
- A commit whose result is not known is checked as for a detach: a new
  connection, the identity, the run lock, then the table by OID.
- Records whose archive or drop did not finish, or whose result is not known,
  stop the table for review (`RETIRE_NEEDS_REVIEW`).
- `planMaintenance` reads the same records (its `runDirectory`, with
  the same default as the apply) and lists
  `ARCHIVE_TABLE` and `DROP_TABLE` with the table OID. An approved plan must list
  the same operations.

The table record and `run.json` give `archive` and `drop` results
(`archiveStatus`, `dropStatus`) with the results of [Expiry results](#expiry-results).
The design is in
[partition-retirement.md](../development/partition-retirement.md).

## Moving rows out of the default partition

Rows of a period without a partition go to the default partition. The
partition of that period can then be created only when those rows move out of
the default partition, which sqlapp does when both the policy and the task
allow it:

```yaml
    defaultPartition:
      moveRows: true
      maxRows: 100000      # required with moveRows
```

```groovy
applyMaintenance {
    // ...
    allowedOperations = ['PARTITION_DEFAULT_ROW_MOVE']
}
```

- `maxRows` is the most rows moved into one new partition. More rows are the
  planning error `DEFAULT_ROWS_OVER_LIMIT`, and nothing is created for the
  table.
- The plan counts the rows of each new range in the default partition, at most
  `maxRows + 1`, and lists the partition as `CREATE_PARTITION_MOVING_DEFAULT_ROWS`
  with the rows counted (`defaultRowMove`). An approved plan must list the same
  operation; the number of rows is not compared.
- Rows are not moved, with the planning error `DEFAULT_ROWS_NOT_MOVABLE`, when a
  foreign key references the table or the default partition, the table or the
  default partition has row triggers or rules, the default partition is not an
  ordinary table, or a publication publishes deletes of a default partition
  without a replica identity. A published table is the warning
  `DEFAULT_PARTITION_PUBLISHED`: logical replication sees the move as a delete
  and an insert.
- In the transaction of the table, for each such partition:
  `LOCK TABLE <default> IN SHARE ROW EXCLUSIVE MODE`, bounded by `lockTimeout`
  (reads go on, writers of the default partition wait); the same checks and the
  count again;
  `CREATE TABLE ... (LIKE <table> INCLUDING DEFAULTS INCLUDING CONSTRAINTS INCLUDING GENERATED INCLUDING STORAGE INCLUDING COMMENTS)`
  with a `CHECK` constraint equal to the bound; one
  `WITH moved AS (DELETE ... RETURNING ...) INSERT ... OVERRIDING SYSTEM VALUE`
  statement whose row count must equal the count; `ATTACH PARTITION`; and the
  drop of the `CHECK` constraint. Generated columns are computed again; identity
  values are kept.
- Any failure rolls the transaction back: the rows stay in the default partition
  and no partition is created. The attach scans the default partition under an
  `ACCESS EXCLUSIVE` lock, which `statementTimeout` bounds.
- The result gives `movedRows` for each partition, also in the table record,
  and the start record lists the default partition, its OID and the counted
  rows.

PostgreSQL 11 or later, and YugabyteDB YSQL 15 with table-level locks
(`enable_object_locking_for_table_locks`; without them the lock fails with
`0A000` and nothing changes). The design is in
[partition-default-rows.md](../development/partition-default-rows.md).

## MySQL

MySQL 8.0 and later plans and creates partitions and detaches, archives and
drops expired ones (checked on 8.0, 8.4 and 9). Name the table
`database.table`; the policy file and the tasks are the same.

| Key | Column | Intervals |
|---|---|---|
| `RANGE COLUMNS(col)` | `DATE` or `DATETIME` | as for a `date` or `timestamp` column |
| `RANGE (TO_DAYS(col))` | `DATE` or `DATETIME` | `DAY` or longer |
| `RANGE (TO_SECONDS(col))` | `DATE` or `DATETIME` | all |
| `RANGE (UNIX_TIMESTAMP(col))` | `TIMESTAMP` | all; bounds are the starts of periods in `timeZone` |
| `RANGE (YEAR(col))` | `DATE` or `DATETIME` | `YEAR` without `yearStartMonth` |
| `RANGE (EXTRACT(YEAR_MONTH FROM col))` | `DATE` or `DATETIME` | `MONTH` or longer |

Other range keys and several range key columns are `UNSUPPORTED_KEY`.
Single-column HASH/KEY subpartitions require a matching `subpartitionBy` policy.

- A MySQL partition has only an upper bound, and new partitions can be added
  only above the highest one. They are added with
  `ALTER TABLE ... ALGORITHM=INPLACE, LOCK=NONE, ADD PARTITION`: writes go on.
  Periods missing between the highest bound and the current period are created
  first, one partition each; when more are missing than the policy keeps, the
  table stops (`PERIODS_MISSING`).
- Without a `MAXVALUE` partition, MySQL refuses a row above the highest bound
  (error 1526). Choose an `ahead` that covers the time between two runs with a
  margin, for example `ahead: 3` for a daily run by month.
- With a `MAXVALUE` partition, each new partition is made by
  `REORGANIZE PARTITION`, which copies every row of the `MAXVALUE` partition
  and blocks writes while it runs (`LOCK=SHARED`). The plan warns
  (`DEFAULT_PARTITION_PRESENT`). Keep it empty by creating partitions ahead.
  When it has rows, it is handled like a default partition (see
  [Moving rows out of the default partition](#moving-rows-out-of-the-default-partition)):
  `moveRows`, `maxRows` and `PARTITION_DEFAULT_ROW_MOVE` are needed, and `maxRows`
  counts all its rows, because all of them are copied.
- The lowest partition takes every older value, `NULL` included.
- Each DDL statement commits on its own. When one fails, the partitions created
  before it stay; the result is `FAILED` and its message names them. The next
  run goes on from the highest bound.
- `lockTimeout` sets `lock_wait_timeout`, rounded up to whole seconds.
  `statementTimeout` limits the reads with `max_execution_time` and each DDL
  statement with the JDBC query timeout, also in whole seconds; a stopped DDL
  statement is rolled back as a whole.
- The run lock is `GET_LOCK`, held by the session.
- The user needs `ALTER` on the table, granted to the user on the table, its
  database or globally. Privileges given through roles are not seen; the
  operation is then not applied. The table is known by its name: a table that
  was dropped and created again under the same name is not told apart, and
  each run plans from the table as it is.
- `expiry` takes `mode: NORMAL` only. MySQL has no detach: the rows of the
  partition are exchanged into a new table with its name, in the same database,
  and the empty partition is dropped, under `LOCK TABLES` of both tables
  (writes to the table wait for the exchange and the drop, both of which change
  only metadata). The detached table keeps the indexes. The lowest partition is
  detached too; the next one then takes every older value.
- Rows whose key column is `NULL` are kept in the lowest partition, but they are
  not expired. When the key column allows `NULL`, the plan warns
  (`NULL_KEY_IN_LOWEST_PARTITION`), and the apply reads the lowest partition
  before the detach and again under `LOCK TABLES`: while it holds such a row it
  is not detached, and the expiry fails with a message that names the
  partition. Declare the key column `NOT NULL`, or give those rows a key value.
  A date function key (`TO_DAYS`, `TO_SECONDS`, `YEAR`,
  `EXTRACT(YEAR_MONTH ...)`) is also `NULL` for a zero or invalid date, which a
  `NOT NULL` column can hold under a lenient `sql_mode`, so for it the apply
  always reads the lowest partition, without an index. Other partitions are
  not read.
- The statements of a detach commit one by one. A detach that stops part way
  leaves a table with the name of the partition while the partition exists; it
  is reported as pending (`DETACH_PENDING`), and nothing else is detached until
  it is finished. With `finalizePending: true` and `PARTITION_FINALIZE` allowed, the next
  run finishes it from the run records, running only the steps not done yet.
- `ARCHIVE` moves a detached table with `RENAME TABLE`; `DROP` drops it with
  `DROP TABLE`. A table that a view uses is neither moved nor dropped, and a
  table with triggers is not moved.
- Expiry needs the `PROCESS` privilege, to read the InnoDB `TABLE_ID` that
  names partitions and detached tables, and `LOCK TABLES` and `CREATE` on the
  database. Database, table and partition names must be letters, digits, `_`
  and `$`.
- Aurora MySQL uses the same implementation, on the assumption that it
  behaves as MySQL. This has not been verified on Aurora; see the
  [Aurora MySQL README](../../sqlapp-core-aurora-mysql/README.md#partition-maintenance-and-row-purge-assumed-mysql-behavior).

## TiDB

TiDB 7.5 and later supports detach, recorded finalization, archive and drop only
when every planning, apply and recovery connection has
`tidb.assumeWritesStopped=true`. Stop all other writers, background write jobs
and external DDL on the affected tables and drain active write transactions
before planning. Keep them stopped through verification and any recovery.
The option records the caller's assertion; sqlapp neither stops nor detects
writers and does not acquire experimental table locks. Without it, direct
partition expiry and row purge remain the supported paths.

Normal allowed-operation checks and persistent run records still apply. Native
TiDB physical IDs track exchange and retirement; interrupted exchanges are
resumed only through the matching recorded finalization. Each DDL commits on
its own. Do not resume writes after an uncertain result until the artifacts and
run evidence are reconciled. See the [TiDB operational prerequisites](../../sqlapp-core-tidb/README.md#remaining-write-fencing-limits).

## MariaDB

MariaDB 10.5 and later (verified in Docker on 10.5, 11.4 and 11.8) supports
planning, creation, detach, archive and drop with the same RANGE / RANGE COLUMNS
keys and policy file as MySQL. Name the table `database.table`.

- Partition creation uses `ALTER TABLE ... ADD PARTITION (...)` and `MAXVALUE`
  splits use `ALTER TABLE ... REORGANIZE PARTITION ...` (MariaDB's `ALTER TABLE`
  grammar does not allow `ALGORITHM=` or `LOCK=` clauses before partition
  operations).
- On MariaDB 10.7 and later (`Mariadb10_70`, including 11.4 and 11.8), `DETACH`
  runs atomically in one statement with
  `ALTER TABLE db.t CONVERT PARTITION p TO TABLE db.p`. There is no pending
  detach state, and `FINALIZE` is not offered. Detach requires `PROCESS` (for
  `INNODB_SYS_TABLES`), `ALTER` and `DROP` on the table, and `CREATE` and
  `INSERT` on the database. The lowest partition is checked for `NULL` keys as
  on MySQL; when its rows are read, the conversion runs under
  `LOCK TABLES db.t WRITE`, after a second read under that lock.
- On MariaDB 10.5 and 10.6 (`Mariadb10_50`), `DETACH` uses the 6-step
  `CREATE TABLE LIKE` + `REMOVE PARTITIONING` + `LOCK TABLES` +
  `EXCHANGE PARTITION` + `DROP PARTITION` + `UNLOCK TABLES` workflow with
  `FINALIZE` recovery, matching MySQL.
- `ARCHIVE` moves a detached table under `LOCK TABLES ... WRITE` with
  `ALTER TABLE db.p RENAME TO arch.p` (MariaDB rejects `RENAME TABLE` while
  `LOCK TABLES` is held, error 1192) and preserves its InnoDB `TABLE_ID` in
  `information_schema.INNODB_SYS_TABLES`. `DROP` runs `DROP TABLE`. Views using
  the table are detected from `information_schema.VIEWS` and stop both archive
  and drop.
- `lockTimeout` sets `lock_wait_timeout` (whole seconds; error 1205 is
  `LOCK_TIMEOUT`), and `statementTimeout` sets `max_statement_time` (fractional
  seconds; error 1969 is `STATEMENT_TIMEOUT`) plus the JDBC query timeout. Both
  session settings are restored afterwards.
- Database identity uses the Galera cluster UUID (`wsrep_cluster_state_uuid`)
  when running in a Primary Galera cluster, otherwise
  `mariadb-server:<hostname>:<port>:<server_id>`.

## SQL Server

SQL Server 2016 SP1 and later (verified in Docker on 2017, 2019, 2022 and 2025)
supports planning, creation, detach by `SWITCH PARTITION` + `MERGE RANGE`,
archive (`ALTER SCHEMA ... TRANSFER`) and drop (`DROP TABLE`). Name the table
`schema.table`.

```yaml
partitions:
  - id: orders-monthly
    table: dbo.orders
    interval: MONTH
    timeZone: Asia/Tokyo
    ahead: 3
    fileGroup: FG_ORDERS
    retention:
      months: 24
    expiry:
      action: DETACH
      mode: NORMAL
      maxPerRun: 1
      archive:
        schema: archive
      drop:
        after:
          months: 3
```

- Only `RANGE RIGHT` partition functions on a single `date`, `datetime`,
  `datetime2` or `datetimeoffset` column are supported. `RANGE LEFT`,
  `smalldatetime`, computed columns, and partition functions shared by more than
  one scheme or table (`PARTITION_FUNCTION_SHARED`) are reported as
  `UNSUPPORTED`.
- Each new boundary is added above the highest existing boundary with
  `ALTER PARTITION SCHEME ... NEXT USED` (using `fileGroup` if set, otherwise
  the last partition's filegroup) followed by
  `ALTER PARTITION FUNCTION ... SPLIT RANGE (...)`. Missing periods below the
  highest boundary are reported (`PERIODS_MISSING`) and not filled.
- The last partition holds every value at or above the highest boundary. Rows at
  or above the new boundary are counted with `TOP (maxRows + 1)`; without
  `defaultPartition.moveRows`, `maxRows` and `PARTITION_DEFAULT_ROW_MOVE`, non-empty
  splits stop the table (`DEFAULT_PARTITION_HAS_ROWS`).
- Expiry runs in one transaction (`mode: NORMAL`; `CONCURRENTLY` and `FINALIZE`
  are not offered because there is no pending state): creates staging table
  `<table>_x<boundary>` on the partition's filegroup with aligned indexes, runs
  `ALTER TABLE ... SWITCH PARTITION $PARTITION.<fn>(...) TO staging`, and merges
  the empty partition with `ALTER PARTITION FUNCTION ... MERGE RANGE (...)`.
  After the lowest partition is merged, the first partition takes older values.
  Tables with non-aligned indexes, indexed views or unaligned columnstore
  indexes report `NOT_SWITCHABLE` for expiry while creation still runs (when
  expiry is allowed on apply, creation applies and expiry is reported as
  `NOT_APPLIED` so the issue is not hidden).
- Run lock uses `sp_getapplock` (`Exclusive`, `Transaction`), `lockTimeout` sets
  `SET LOCK_TIMEOUT` (restored afterwards; error `1222` is `LOCK_TIMEOUT`), and
  `statementTimeout` uses the JDBC query timeout. Clock uses
  `SYSDATETIMEOFFSET()`, identifier names are checked against the 128-character
  `sysname` limit, and permissions (`ALTER` on table/scheme/function,
  `CREATE TABLE` / `ALTER` on schema) are checked with `HAS_PERMS_BY_NAME`.
- Database identity uses `database_guid` + `DB_NAME()` (falling back to
  `SERVERPROPERTY('ServerName')` + `DB_NAME()` when `sys.database_recovery_status`
  is unavailable) so records survive Always On Availability Group failover.
- Azure SQL Database (`EngineEdition = 5`) and Azure SQL Managed Instance
  (`EngineEdition = 8`) are enabled as **experimental** (not yet verified
  against a live Azure service). On Azure SQL Database, only the `PRIMARY`
  filegroup is supported, so omit `fileGroup` or set it to `PRIMARY`.

The design is in [partition-sqlserver.md](../development/partition-sqlserver.md).

## Oracle

Oracle 18c (12.2+ dialect model) and later (verified in Docker on Oracle 18c XE
18.4 and Oracle Free 23ai/26ai) supports planning, creation, detach by
`EXCHANGE PARTITION` + `DROP PARTITION` with `FINALIZE` recovery, and `DROP`
retirement (`DROP TABLE ... PURGE`). Name the table `SCHEMA.TABLE`.

```yaml
partitions:
  - id: orders-monthly
    table: APP.ORDERS
    interval: MONTH
    timeZone: Asia/Tokyo
    ahead: 3
    nameTemplate: "ORDERS_P{start:yyyyMM}"
    retention:
      months: 24
    expiry:
      action: DETACH
      mode: NORMAL
      maxPerRun: 1
      finalizePending: true
      drop:
        after:
          months: 3
```

- Only single-column `RANGE` partitioning on `DATE` or `TIMESTAMP` (without time
  zone), optionally with single-column `HASH` subpartitioning matching
  `subpartitionBy`, is supported. Other subpartition strategies, interval-partitioned
  tables (managed automatically by Oracle), expression keys, multi-column keys,
  `TIMESTAMP WITH [LOCAL] TIME ZONE` and table-level compressed partitioned
  tables are reported as `UNSUPPORTED` / `UNSUPPORTED_OPERATION`.
- Partitions have upper bounds only (`VALUES LESS THAN`). New partitions are
  added above the highest bound via `ALTER TABLE ... ADD PARTITION`, reusing
  Oracle's partition maintenance DDL path.
- With a `MAXVALUE` partition, new partitions are created via
  `ALTER TABLE ... SPLIT PARTITION` (maintaining local indexes with
  `UPDATE INDEXES`, or `UPDATE GLOBAL INDEXES` on index-organized tables). Rows
  in the `MAXVALUE` partition are counted with `ROWNUM <= maxRows + 1`; when
  rows are present, `defaultPartition.moveRows`, `maxRows` and
  `PARTITION_DEFAULT_ROW_MOVE` are required (`DEFAULT_PARTITION_HAS_ROWS` otherwise).
- Each Oracle DDL statement auto-commits, so creation and detach run outside a
  database transaction.
- `expiry` supports `mode: NORMAL` only (`CONCURRENTLY` is not offered) and
  `DROP` retirement (`DROP TABLE ... PURGE`). `ARCHIVE` is not supported because
  Oracle has no cross-schema table rename.
- Detach runs in three auto-committing steps:
  1. `CREATE TABLE schema.p FOR EXCHANGE WITH TABLE schema.parent`
  2. `ALTER TABLE schema.parent EXCHANGE PARTITION p WITH TABLE schema.p WITH VALIDATION UPDATE [GLOBAL] INDEXES`
  3. `ALTER TABLE schema.parent DROP PARTITION p UPDATE [GLOBAL] INDEXES`
  An interrupted detach leaves a standalone table with the partition's name
  while the partition still exists (`DETACH_PENDING`). With
  `finalizePending: true` and `PARTITION_FINALIZE` allowed, the next run checks live state
  and finishes only the remaining steps from run records (stopping if both the
  partition and the standalone table contain rows).
- Detached tables are tracked by `DATA_OBJECT_ID` (falling back to `OBJECT_ID`)
  for `DROP` retirement.
- Run lock uses `DBMS_LOCK` when the user can execute it, which is read once
  per connection from `ALL_OBJECTS`; otherwise it uses an in-JVM cooperative
  lock, and the plan warns (`IN_JVM_RUN_LOCK`): concurrent sqlapp processes on
  the same table are then not excluded by the database. An error of
  `DBMS_LOCK` itself fails the operation instead of falling back. `lockTimeout` sets
  `ALTER SESSION SET DDL_LOCK_TIMEOUT = <seconds>` (restored afterwards;
  `ORA-00054`, `ORA-04021` and `ORA-30006` are `LOCK_TIMEOUT`), and
  `statementTimeout` uses the JDBC query timeout (`ORA-01013` is
  `STATEMENT_TIMEOUT`).
- Database identity uses `SYS_CONTEXT('USERENV', 'DB_UNIQUE_NAME')` and
  `CON_NAME`; parent identity uses `ALL_OBJECTS.OBJECT_ID`; clock uses
  `SYSTIMESTAMP`. Identifiers are checked against Oracle's 128-byte UTF-8 limit,
  and policies above 1,000 partitions warn (`MANY_PARTITIONS`).
- The connection user must own the table's schema or hold `ALTER ANY TABLE`
  (creation), `CREATE ANY TABLE` and `LOCK ANY TABLE` (or a non-`READ` object
  privilege on the table, for detach), and `DROP ANY TABLE` (drop).

## SAP HANA

SAP HANA 2.0 and later supports planning, creating missing RANGE partitions
(`ALTER TABLE ... ADD PARTITION`), guarding `PARTITION OTHERS` row moves, and
reporting expired partitions with `retention` or dropping them directly with
`expiry`. Name the table `SCHEMA.TABLE`.

```yaml
partitions:
  - id: orders-monthly
    table: APP.ORDERS
    interval: MONTH
    timeZone: Asia/Tokyo
    ahead: 3
    retention:
      months: 24
```

- Only single-level `RANGE` partitioning of a column table on a single `DATE`,
  `SECONDDATE` or `TIMESTAMP` column, or on one of the expression keys
  `YEAR(col)`, `MONTH(col)` or `HOUR(col)` (`SECONDDATE` / `TIMESTAMP` only for
  `HOUR(col)`), is supported. Row tables, multi-level (subpartitioned) tables,
  three-level / definition-backed tables, dynamic range partitioning
  (`OTHERS DYNAMIC THRESHOLD` / `INTERVAL`), multi-column keys and other
  expressions are reported as `UNSUPPORTED` / `UNSUPPORTED_KEY`.
- Each partition carries explicit half-open bounds:
  - Column key (`RANGE (col)`): SAP HANA's `TABLE_PARTITIONS` catalog stores
    date bounds in `yyyyMMdd` form, and `ADD PARTITION` DDL uses date-only
    literals
    (`ALTER TABLE schema.table ADD PARTITION '2026-12-01' <= VALUES < '2027-01-01'`)
    for `DATE`, `SECONDDATE` and `TIMESTAMP` columns. `DAY`, `MONTH` and `YEAR`
    intervals are supported; `HOUR` on a bare column key is reported as
    `UNSUPPORTED` (`UNSUPPORTED_OPERATION`).
  - Expression keys: `YEAR(col)` uses `yyyy` bounds (`YEAR` from January),
    `MONTH(col)` uses `yyyyMM` bounds (`MONTH` / `YEAR`), and `HOUR(col)` uses
    `'yyyyMMddHH'` bounds (`HOUR` / `DAY` / `MONTH` / `YEAR`).
- When a `PARTITION OTHERS` (default partition) exists, SAP HANA natively moves
  matching rows out of `OTHERS` into the new partition during `ADD PARTITION`.
  The plan counts rows in each new range with `LIMIT (maxRows + 1)` in one query
  against `DUMMY`; when rows are present, `defaultPartition.moveRows`, `maxRows`
  and `PARTITION_DEFAULT_ROW_MOVE` are required (`DEFAULT_PARTITION_HAS_ROWS`
  otherwise).
- SAP HANA DDL auto-commits, so creation runs outside a database transaction.
  The SAP HANA driver does not support `abort`; because nothing is left to
  commit, a lost connection is closed instead and the result is read back.
- `expiry.action: DROP_PARTITION` drops expired partitions directly
  (`ALTER TABLE ... DROP PARTITION '2024-01-01' <= VALUES < '2024-02-01'`), and
  needs `PARTITION_DROP` in the allowed operations. The rows are gone for good:
  SAP HANA 2.0 has no `DETACH` / `EXCHANGE` / `SWITCH`, so `DETACH`, `archive` and
  `drop` are reported as `UNSUPPORTED_OPERATION`.
  - SAP HANA numbers the partitions again after each drop. The statement and the
    check after it therefore use the bounds and not the number.
  - SAP HANA drops a partition even when a foreign key still references its rows.
    sqlapp looks for such rows first and answers `NOT_APPLIED`; delete them before
    the partition. The check sees only the foreign keys and tables that the user
    may read, and a row added after it is not seen.
  - `HASH` subpartitions are dropped with their period when the policy names them
    in `subpartitionBy`. `PARTITION OTHERS` is never dropped.
  - A transaction that has changed the table and is still open stops the drop after
    `lockTimeout`, and nothing is dropped.
- SAP HANA has no server-side named advisory lock; an in-JVM cooperative lock
  keyed by database identity and `TABLE_OID` is used (emits `IN_JVM_RUN_LOCK`
  `WARNING`; concurrent sqlapp processes are not excluded by the database). `lockTimeout` sets
  `SET TRANSACTION LOCK WAIT TIMEOUT <ms>` (error codes `131`, `133` and `146`
  are `LOCK_TIMEOUT`), and `statementTimeout` uses the JDBC query timeout (error
  codes `139` and `613` are `STATEMENT_TIMEOUT`).
- Database identity uses `SYSTEM_ID` and `DATABASE_NAME` from `SYS.M_DATABASE`;
  parent identity uses `TABLES.TABLE_OID`; clock uses `CURRENT_UTCTIMESTAMP`.
  Identifiers are checked against SAP HANA's 127-character limit, and policies
  above 1,000 partitions warn (`MANY_PARTITIONS`).
- The connection user must own the table's schema (`SCHEMAS.SCHEMA_OWNER`) or
  hold `ALTER` on the table or schema (`EFFECTIVE_PRIVILEGES`).

## IBM Db2

IBM Db2 LUW 11.5 and 12.1 (`Db2_1150` and later) support planning, creation via
`ADD PARTITION`, detach via `DETACH PARTITION ... INTO ...`, and `DROP`
retirement (`DROP TABLE`). Name the table `SCHEMA.TABLE`.

```yaml
partitions:
  - id: events-monthly
    table: APP.EVENTS
    interval: MONTH
    timeZone: Asia/Tokyo
    ahead: 3
    nameTemplate: "EVENTS_P{start:yyyyMM}"
    retention:
      months: 24
    expiry:
      action: DETACH
      mode: NORMAL
      maxPerRun: 1
      drop:
        after:
          months: 3
```

- Only single-column `RANGE` partitioning on `DATE` or `TIMESTAMP` is
  supported. Composite partitioning, column-organized tables (`TABLEORG='C'`),
  expression keys, multi-column keys, and tables with a partition in
  attach-pending state (`STATUS='A'`, awaiting `SET INTEGRITY`) are reported as
  `UNSUPPORTED` / `UNSUPPORTED_OPERATION`.
- Existing partitions must use half-open bounds (`STARTING FROM (...) INCLUSIVE`
  or `MINVALUE`, and `ENDING AT (...) EXCLUSIVE` or `MAXVALUE`). Non-half-open
  finite bounds are reported as `UNREADABLE_BOUND` rather than guessed.
- New partitions are added with
  `ALTER TABLE ... ADD PARTITION ... STARTING FROM (...) INCLUSIVE ENDING AT (...) EXCLUSIVE`,
  and expired partitions are detached with
  `ALTER TABLE ... DETACH PARTITION ... INTO ...`. Both run inside a Db2
  transaction.
- `expiry` supports `mode: NORMAL` only (`CONCURRENTLY` and `FINALIZE` are not
  offered; Db2 completes asynchronous partition detach cleanup in the
  background) and `DROP` retirement (`DROP TABLE`). `ARCHIVE` is not supported
  because Db2 LUW has no metadata-only cross-schema table rename.
- Detached standalone tables are tracked by their `(TBSPACEID, TABLEID)` pair
  in `SYSCAT.TABLES` for `DROP` retirement.
- Run lock uses `DBMS_LOCK` on Db2 12 and later when the module exists in
  `SYSCAT.MODULES`, read once per connection; otherwise it uses an in-JVM
  cooperative lock, and the plan warns (`IN_JVM_RUN_LOCK`). Db2 11.5 always
  uses the in-JVM lock: its `DBMS_LOCK` keeps locks as rows of
  `SYSTOOLS.DBMS_LOCK_DET`, fails a request for a held lock with SQLCODE
  `-206`, and keeps the lock of a session that ended without a release
  (checked on 11.5.8; 12.1.5 holds the lock with the session). An error of
  `DBMS_LOCK` itself, such as a missing `EXECUTE` privilege, fails the
  operation instead of falling back. `lockTimeout` sets
  `SET CURRENT LOCK TIMEOUT <seconds>` (restored afterwards; SQLCODE `-911` /
  `-913` with reason code `68` is `LOCK_TIMEOUT`), and `statementTimeout` uses
  the JDBC query timeout (SQLCODE `-952` / SQLSTATE `57014` is
  `STATEMENT_TIMEOUT`).
- Database identity uses `CURRENT SERVER` (with host and instance names when
  readable), clock uses `CURRENT TIMESTAMP - CURRENT TIMEZONE` (UTC), and
  identifiers are checked against Db2's 128-byte UTF-8 limit. Policies above
  1,000 partitions warn (`MANY_PARTITIONS`).
- The connection user must hold `SYSADM` / `DBADM`, own the table, or hold
  `ALTER` / `CONTROL` (creation), `CREATEIN` / `CREATETAB` on the target schema
  (detach), and `CONTROL` / `DROPIN` (drop).

## IBM Informix

IBM Informix (verified in Docker on Informix 14.10) supports planning, creation
via `ALTER FRAGMENT ON TABLE ... ADD PARTITION`, `REMAINDER` row-move guarding
(`BEFORE <remainder>`), detach via `ALTER FRAGMENT ON TABLE ... DETACH PARTITION`,
and `DROP` retirement (`DROP TABLE`) on `FRAGMENT BY EXPRESSION` tables. Name
the table `owner.table`.

```yaml
partitions:
  - id: events-monthly
    table: informix.events
    interval: MONTH
    timeZone: Asia/Tokyo
    ahead: 3
    nameTemplate: "events_p{start:yyyyMM}"
    retention:
      months: 24
    expiry:
      action: DETACH
      mode: NORMAL
      maxPerRun: 1
      drop:
        after:
          months: 3
```

- Only `FRAGMENT BY EXPRESSION` tables with single-column half-open range
  predicates (`col >= low AND col < high`, `col < high`, `col >= low`, plus an
  optional `REMAINDER` fragment) on a `DATE` or `DATETIME YEAR TO ...` column
  are supported. `FRAGMENT BY RANGE ... INTERVAL(...)` tables (managed
  automatically by Informix), `ROUND ROBIN`, `LIST`, typed subtables (`UNDER`),
  multi-column or non-half-open expressions are reported as `UNSUPPORTED` /
  `UNREADABLE_BOUND`.
- New `DATE` bounds use locale-independent `MDY(month, day, year)` literals (so
  `DBDATE` never changes the boundary); `DATETIME` bounds match the column's
  `DATETIME YEAR TO ...` qualifier. New fragments inherit the dbspace of the
  last non-`REMAINDER` fragment.
- When a `REMAINDER` fragment exists, `ADD PARTITION ... BEFORE <remainder>`
  natively moves matching rows out of `REMAINDER` into the new fragment. The
  plan counts rows per new range with `SELECT FIRST (maxRows + 1) 1` against
  `sysmaster:sysdual`; when rows are present, `defaultPartition.moveRows`,
  `maxRows` and `PARTITION_DEFAULT_ROW_MOVE` are required (`DEFAULT_PARTITION_HAS_ROWS`
  otherwise).
- Creation, detach and drop run inside an Informix transaction; the connected
  database must be transaction-logged (`is_logging = 1` in
  `sysmaster:sysdatabases`).
- `expiry` supports `mode: NORMAL` only (`CONCURRENTLY` and `FINALIZE` are not
  offered) and `DROP` retirement (`LOCK TABLE ... IN EXCLUSIVE MODE` +
  `DROP TABLE`). `ARCHIVE` is not supported because Informix has no
  metadata-only cross-owner table rename.
- Detached standalone tables are tracked by `systables.tabid` for `DROP`
  retirement.
- Informix has no server-side named advisory lock; an in-JVM cooperative lock
  keyed by database identity and `tabid` is used (emits `IN_JVM_RUN_LOCK`
  `WARNING`; concurrent sqlapp processes are not excluded by the database). `lockTimeout` sets
  `SET LOCK MODE TO WAIT <seconds>` (restored to `NOT WAIT` afterwards; ISAM /
  Informix lock errors such as `-107`, `-143`, `-154` and `-244` are
  `LOCK_TIMEOUT`), and `statementTimeout` uses the JDBC query timeout (`-213`
  is `STATEMENT_TIMEOUT`).
- Database identity uses `DBINFO('dbhostname')`, `DBSERVERNAME` and
  `DBINFO('dbname')`; clock uses `DBINFO('utc_current')` (UTC epoch seconds);
  identifiers are checked against Informix's 128-byte UTF-8 limit. Policies
  above 1,000 partitions warn (`MANY_PARTITIONS`).
- The connection user must be `informix` / a DBA (`sysusers.usertype = 'D'`),
  own the table, or hold `ALTER` in `systabauth` (plus `RESOURCE` / `DBA` for
  detach; `DROP` requires table ownership or DBA).

## ClickHouse

ClickHouse (`MergeTree` family, 24.8 LTS and later; verified in Docker on 24.8
and 25.8) creates partitions automatically on `INSERT` from `PARTITION BY <expr>`,
so pre-creating future periods (`ahead`) is not used. Partition maintenance on
ClickHouse plans and applies retention-based **`DROP_PARTITION`** and **`MOVE`**
(`ALTER TABLE ... MOVE PARTITION ID '...' TO TABLE ...`):

```yaml
partitions:
  - id: events-monthly
    table: analytics.events
    interval: MONTH
    timeZone: UTC
    retention:
      months: 12
    expiry:
      action: MOVE
      targetTable: analytics.events_archive
      maxPerRun: 1
```

To apply `DROP_PARTITION` or `MOVE`, the task must explicitly allow `PARTITION_DROP` or `PARTITION_MOVE`:

```groovy
applyMaintenance {
    policyFile = file('maintenance.yaml')
    allowedOperations = ['PARTITION_MOVE'] // or ['PARTITION_DROP']
}
```

- `retention` is required on ClickHouse tables; omitting `expiry` reports
  expired partitions without dropping or moving them. Setting `ahead`,
  `nameTemplate`, `defaultPartition`, or `fileGroup` fails validation
  (`INVALID_POLICY_OPTION`).
- `expiry.mode` is optional for `DROP_PARTITION` and `MOVE`, defaulting to
  `NORMAL`. For `DETACH` on RDBMS dialects, `expiry.mode` remains required.
- **`MOVE` target requirements**: `targetTable` must already exist, differ from
  the source table, have a non-zero UUID, and match the source table in engine
  **including arguments** (e.g. `ReplacingMergeTree(ver)`), columns and
  physical types, `PARTITION BY`, `ORDER BY`, `PRIMARY KEY`, `storage_policy`,
  skipping indices (exact match), and projections (exact match). Target tables
  with a column-level `TTL`, a row-deleting `TTL`, or a `GROUP BY` `TTL` are
  rejected (`MOVE_TARGET_INCOMPATIBLE`; only `TO DISK`, `TO VOLUME`, and
  `RECOMPRESS` TTLs are allowed).
- **`MOVE` behavioral notes**: ClickHouse `MOVE PARTITION TO TABLE` does **not**
  trigger target `MATERIALIZED VIEW`s and does **not** validate target
  `CONSTRAINT`s. `max_partition_size_to_drop` does not block `MOVE`.
- Supported engines: non-replicated `MergeTree` family tables in `Atomic`
  databases (non-zero table UUID). `Replicated*`, `Shared*`, `Distributed`,
  `Memory`, and `Ordinary` databases (all-zero UUID) are reported as
  `UNSUPPORTED`.
- Supported `PARTITION BY` expressions: `toYYYYMM(col[, tz])`,
  `toYYYYMMDD(col[, tz])`, `toStartOfMonth(col[, tz])`,
  `toStartOfDay(col[, tz])` (`DateTime` / `DateTime64` only), `toDate(col[, tz])`,
  `toYear(col[, tz])`, `toStartOfYear(col[, tz])`, `toStartOfHour(col[, tz])`,
  and bare `Date` columns. `Date32`, `Nullable(...)`, and `LowCardinality(...)`
  columns are `UNSUPPORTED_KEY` in this version.
- Effective time zone precedence for `DateTime` / `DateTime64` is: function
  argument → column type → `serverTimeZone()`. It must match `policy.timeZone`.
- Before dropping a partition, sqlapp verifies that `system.parts` `max_date` /
  `max_time` is populated (not `1970-01-01` / epoch 0) and strictly below the
  retention boundary. ClickHouse's `max_partition_size_to_drop` limit (default
  50 GB) is not overridden; oversized partitions fail as `DDL_ERROR`.
- **Late-arriving data contract**: approved plans hash only expired partitions,
  so normal `INSERT`s into active/future periods do not invalidate an approved
  plan. Rows inserted into an already-expired partition between `plan` and
  `apply` are dropped with that partition; late-arriving rows inserted after a
  drop recreate the partition automatically and are expired on a subsequent run.
- **Locking and permissions**: ClickHouse has no server-side session advisory
  lock, so sqlapp uses an in-JVM cooperative lock keyed by `serverUUID` and
  table UUID (emits `IN_JVM_RUN_LOCK` `WARNING`; concurrent sqlapp processes on
  the same table are not excluded by the database). For `DROP_PARTITION`, the
  connection user (directly or via `enabledRoles()`) must hold table-level
  `ALTER DELETE`, `ALTER TABLE`, `ALTER`, or `ALL` on the target table. For
  `MOVE`, the user must hold table-level `SELECT` and `ALTER DELETE` (or `ALL`)
  on the source table and table-level `INSERT` (or `ALL`) on the target table.
  A partial `REVOKE` that `SHOW GRANTS` lists for the user or a role takes the
  privilege away on the tables it covers, also when only some columns are
  revoked; a revoke of the grant option alone does not.

## Vertica

Vertica (25.1.0 and later; verified in Docker on `ratiopbc/vertica-ce:v25.1.0-0`
with `vertica-jdbc:25.3.0-0`; older unverified Vertica versions are reported as
`UNSUPPORTED`) creates partitions automatically on `INSERT` from
`PARTITION BY <expr>`, so pre-creating future periods (`ahead`) is not used.
Partition maintenance on Vertica plans and applies retention-based
**`DROP_PARTITION`** (`SELECT DROP_PARTITIONS(..., false)`) and **`MOVE`**
(`SELECT MOVE_PARTITIONS_TO_TABLE(..., false)`):

```yaml
partitions:
  - id: events-monthly
    table: analytics.events
    interval: MONTH
    timeZone: UTC
    retention:
      months: 12
    expiry:
      action: MOVE
      targetTable: analytics.events_archive
      maxPerRun: 1
```

To apply `DROP_PARTITION` or `MOVE`, the task must explicitly allow `PARTITION_DROP` or `PARTITION_MOVE`:

```groovy
applyMaintenance {
    policyFile = file('maintenance.yaml')
    allowedOperations = ['PARTITION_MOVE'] // or ['PARTITION_DROP']
}
```

- `retention` is required on Vertica tables; omitting `expiry` reports expired
  partitions without dropping or moving them. Setting `ahead`, `nameTemplate`,
  `defaultPartition`, or `fileGroup` fails validation (`INVALID_POLICY_OPTION`).
- `expiry.mode` is optional for `DROP_PARTITION` and `MOVE`, defaulting to
  `NORMAL`. `force_split` is always `false`.
- **Table requirements**: `v_catalog.tables.partition_expression` must be
  non-blank and `partition_group_expression` must be blank (hierarchical
  `GROUP BY` partitioning is rejected as `UNSUPPORTED_KEY`). Tables with an
  empty `partition_key` (altered with `PARTITION BY` without `REORGANIZE`) stop
  planning with `UNREADABLE_BOUND`.
- **Supported `PARTITION BY` expressions** (normalized Vertica forms):
  `date_trunc('month'|'day'|'year'|'hour', col)`,
  `EXTRACT(YEAR FROM col)*100 + EXTRACT(MONTH FROM col)` /
  `YEAR(col)*100 + MONTH(col)` (normalized to `date_part`, with optional `::int`
  casts), `EXTRACT(YEAR FROM col)` / `YEAR(col)`, `col::date`, bare `DATE`
  columns, and `TIMESTAMPTZ` wrapped in explicit `AT TIME ZONE '<zone>'` /
  `timezone('<zone>', col)`. Bare `TIMESTAMPTZ` without an explicit time zone
  is rejected as `UNSUPPORTED_KEY`.
- **`MOVE` target requirements**: Vertica auto-creates a missing target table
  even when 0 partitions move, so sqlapp requires `targetTable` to already
  exist before planning and execution, with a valid `table_id`, matching
  columns/types/nullability, and matching `PARTITION BY` expression. Vertica
  itself also enforces projection sort order, segmentation, and constraint
  compatibility at execution time (error 7119). Target identifiers containing
  dots or double quotes can be written as SQL double-quoted identifiers (e.g.,
  `"My.Schema"."My.Tbl""Q"`).
- **Return-value and post-`MOVE` verification**: `DROP_PARTITIONS` and
  `MOVE_PARTITIONS_TO_TABLE` return status strings without throwing an error
  when nothing is dropped or moved; sqlapp inspects the returned text and
  refuses to mark the operation applied unless `'Partition dropped'` or
  `N >= 1` distinct partition values moved is reported. After `MOVE`, sqlapp
  verifies that the target still has the planned `table_id` and a strictly
  newer `ros_id` on its superprojection (and on uncertain disconnect recovery,
  also verifies live row increase using `ros_row_count - deleted_row_count` on
  one superprojection).
- **Timeouts, locking, and permissions**: sqlapp captures the connection's
  prior `LockTimeout` (`v_monitor.configuration_parameters`) and `RUNTIMECAP`
  (`SHOW RUNTIMECAP`), sets `ALTER SESSION SET LockTimeout` (which bounds
  `O`-lock waits in `MOVE_PARTITIONS_TO_TABLE` for both superusers and
  non-superusers) and `SET SESSION RUNTIMECAP` (preserving a user's stricter
  `RUNTIMECAP` ceiling if already lower), and restores the exact prior values
  afterwards. Because Vertica has no server-side session advisory lock, sqlapp
  uses an in-JVM cooperative lock keyed by `database_id` and `table_id` (emits
  `IN_JVM_RUN_LOCK` `WARNING`; concurrent sqlapp processes are not excluded by
  the database). Both `DROP_PARTITIONS` and `MOVE_PARTITIONS_TO_TABLE`
  implicitly commit active transactions and run outside a transaction. For
  `DROP_PARTITION`, the user (directly, via roles, or via `PUBLIC`) must hold
  `TRUNCATE` on the source table and `USAGE` on its schema. For `MOVE`, the
  user must hold `SELECT` and `TRUNCATE` on the source table, `INSERT` on the
  target table, and `USAGE` on both schemas.
- **Known limitation (single-node verification)**: Vertica partition
  maintenance has been verified only on a single-node environment
  (`ratiopbc/vertica-ce:v25.1.0-0`); multi-node clusters (multi-node segmented
  or replicated superprojections) are not yet verified.

## Supported databases and limits

| Item | Support |
|---|---|
| Databases | PostgreSQL dialects 10 to 19. Checked on PostgreSQL 10.23, 11.22, 14.22 and 18.4; the detailed apply cases ran on 18.4. `CONCURRENTLY` and `FINALIZE` need PostgreSQL 14 or later. |
| YugabyteDB | YSQL 15, checked on 2025.2.0.0 and 2026.1.2.0. An apply changes nothing unless `yb_ddl_transaction_block_enabled` is on; archive, drop and moving rows out of the default partition also need table-level locks (`enable_object_locking_for_table_locks`). `CONCURRENTLY` and `FINALIZE` are not offered. On 2025.2 a lock wait ends after about 2 seconds with `XX000` whatever `lockTimeout` is. The cluster is identified by its `universe_uuid`, checked on three nodes. YSQL 11 is not enabled. |
| Other products built on PostgreSQL | AlloyDB / AlloyDB Omni (15–17) is verified in Docker on AlloyDB Omni `15.17.0`, `16.8.0` and `17.9.0` (creation, default-partition row move, `DETACH` / `DETACH CONCURRENTLY` / `FINALIZE`, `ARCHIVE` and `DROP`), while managed Google Cloud AlloyDB remains **experimental** (unverified). Aurora PostgreSQL (14–17) and EDB Postgres Advanced Server (14–18) are enabled as **experimental**, reusing PostgreSQL native declarative partition maintenance without real-server verification (EDB-specific partition extensions are not supported). CockroachDB is not supported and is reported as `UNSUPPORTED`. |
| MySQL | 8.0 and later, checked on 8.0, 8.4 and 9: creation, detach by exchange, archive and drop. See [MySQL](#mysql). |
| MariaDB | 10.5 and later, checked in Docker on 10.5, 11.4 and 11.8: creation, native atomic `CONVERT PARTITION ... TO TABLE` detach on 10.7+ (10.5/10.6 uses exchange + drop with `FINALIZE`), `ALTER TABLE ... RENAME TO` archive and drop. See [MariaDB](#mariadb). |
| SQL Server | 2016 SP1 and later (checked in Docker on 2017, 2019, 2022 and 2025): `RANGE RIGHT` creation (`NEXT USED` + `SPLIT RANGE`), detach (`SWITCH PARTITION` + `MERGE RANGE`), archive and drop. See [SQL Server](#sql-server). |
| Oracle | 18c (12.2+ dialect model) and later (checked in Docker on 18c XE and Free 23ai/26ai): `RANGE` creation (`ADD` / `SPLIT PARTITION`), detach (`FOR EXCHANGE` + `EXCHANGE PARTITION` + `DROP PARTITION` with `FINALIZE`) and `DROP TABLE ... PURGE` retirement (no `ARCHIVE`). See [Oracle](#oracle). |
| IBM Db2 | LUW 11.5 and 12.1 (`Db2_1150` and later): transactional `RANGE` creation (`ADD PARTITION`), native `DETACH PARTITION ... INTO ...` and `DROP TABLE` retirement (no `ARCHIVE`). See [IBM Db2](#ibm-db2). |
| IBM Informix | Verified in Docker on Informix 14.10: transactional `FRAGMENT BY EXPRESSION` creation (`ADD PARTITION`, `BEFORE` `REMAINDER` row-move guard), native `DETACH PARTITION` and `DROP TABLE` retirement on transaction-logged databases (no `ARCHIVE`; `RANGE ... INTERVAL` tables are reported as `UNSUPPORTED`). See [IBM Informix](#ibm-informix). |
| SAP HANA | 2.0 and later: single-column `RANGE` creation (`ADD PARTITION`), `PARTITION OTHERS` row-move guard, `retention` reporting and `DROP_PARTITION` (no `DETACH` / `ARCHIVE`). See [SAP HANA](#sap-hana). |
| ClickHouse | 24.8 LTS and later (verified in Docker on 24.8 and 25.8): auto-created non-replicated `MergeTree` retention reporting, `DROP_PARTITION` (`ALTER TABLE ... DROP PARTITION ID`), and `MOVE` (`ALTER TABLE ... MOVE PARTITION ID ... TO TABLE`). See [ClickHouse](#clickhouse). |
| Vertica | 25.1.0 and later (verified in Docker on single-node `ratiopbc/vertica-ce:v25.1.0-0`; multi-node clusters are unverified; older versions are `UNSUPPORTED`): auto-created expression-partitioned retention reporting, `DROP_PARTITION` (`DROP_PARTITIONS(..., false)`), and `MOVE` (`MOVE_PARTITIONS_TO_TABLE(..., false)`). See [Vertica](#vertica). |
| Tables | RANGE partitioning on one `date`, `timestamp` or `timestamp with time zone` column, or on one [expression key](#expression-keys) (PostgreSQL; checked on 10.23, 11.22, 16 and 18.4, and refused by PostgreSQL 15 for the 3-argument form) |
| Operations | Initializing an empty ordinary table into a range-partitioned table (optionally with `HASH` subpartitions) on supported dialects; creating missing partitions of the current and coming periods, moving their rows out of the default partition when allowed (PostgreSQL 11 or later); detaching expired ordinary partitions; finishing a pending detach that sqlapp started; archiving and dropping tables that sqlapp detached |
| Not done | Converting a non-empty ordinary table into a partitioned table, splitting partitions, moving rows of expired periods or of no period out of a default partition, archiving or dropping tables detached by hand, restoring an archived table, detaching default, foreign or sub-partitioned partitions |

- `planMaintenance` changes nothing in the database.
- Schema comparisons (`diffSchemaXml`, `generateDiffSql`) leave the partitions
  of an existing partitioned table out by default, so they do not drop the
  partitions that the maintenance created. See
  [Schema XML, SQL and HTML tasks](schema-sql-and-html.md); `comparePartitions` compares
  them.
- While the tables are read, `DateStyle` and `TimeZone` are set to
  `ISO, YMD` and `UTC` for the session and put back afterwards. When they cannot
  be set, the tables are not read.
- The run lock is a PostgreSQL advisory lock taken with
  `pg_try_advisory_xact_lock` for creation and normal detach, or
  `pg_try_advisory_lock` for concurrent detach and recovery, using the same key.
  It keeps sqlapp runs on the same table apart; it
  does not stop other programs. A partition created by another program at the
  same time is rejected by PostgreSQL and reported as a DDL error.
- The connection user needs the privileges of the owner of the table without
  `SET ROLE` (`pg_has_role(current_user, owner, 'USAGE')`) and `CREATE` on the
  schema of the new partitions. Detaching needs the same owner privileges on the
  table and `USAGE` on the schema of the partition; the partition itself need
  not be owned. When a permission is missing or cannot be checked, the affected
  operation is not applied; a failed detach does not undo successful creation.
- Foreign tables are read as partitions too, so a foreign partition is never
  created again; it is not detached automatically.
- The task connection must not be in a transaction of its own; the apply runs
  its own transactions.

## Running from cron

Both tasks always run; they are never `UP-TO-DATE`.

```text
15 3 * * * cd /opt/app && flock -n /var/lock/sqlapp-maintenance.lock ./gradlew --no-daemon --console=plain --offline applyMaintenance --output-file=/var/lib/sqlapp/latest-apply.json >> /var/log/maintenance.log 2>&1
```

- Use `--no-daemon` to avoid leaving a Gradle daemon running between scheduled
  runs, `--console=plain` to omit ANSI control codes from log files,
  `--configuration-cache` to reuse the task configuration across runs, and
  `--offline` once dependencies are cached on the host.
- `planMaintenance` and `applyMaintenance` default `dataSource.applicationName`
  to `sqlapp-planMaintenance` / `sqlapp-applyMaintenance` (applied to
  supported JDBC drivers when not already specified in the URL or driver
  properties) so sessions are easy to identify in database activity views.
- Both `planMaintenance` and `applyMaintenance` support Gradle CLI task options
  for one-off overrides (run `./gradlew help --task applyMaintenance` or
  `./gradlew help --task planMaintenance` to list them), such as
  `--only=partitions,rowPurge`, `--allowed-operations=ROW_DELETE`,
  `--approved-plan-file=...`, `--output-file=...`, `--run-directory=...` and
  `--max-duration=PT30M`.
- Command output is bridged to Gradle's logger, so Gradle's `--quiet` and
  `--debug` flags control console verbosity when `consoleOutputLevel` is not
  explicitly set on the task. `applyMaintenance` also writes a timestamped
  `run.log` next to `run.json` inside each run directory.
- Set `outputFile` on `applyMaintenance` when a post-step script sends Slack,
  email or monitoring alerts: it writes a stable JSON summary (including
  `successful`, `attentionRequired`, `attentionReasons`, `runDirectory`,
  `logFile`, `notApproved` and `failures`) without searching timestamped run
  directories.
- `applyMaintenance` acquires a non-blocking `.maintenance.lock` file in
  `runDirectory` so overlapping runs on the same host fail fast instead of
  colliding on records. Adding `housekeeping.runRecords` to `maintenance.yaml`
  (with `RUN_RECORD_DELETE` in `allowedOperations`) safely cleans up old run
  directories while retaining incomplete runs, active detached-table records
  and unresolved paused index rebuilds.
- In containers or ephemeral workspaces, point `runDirectory` to persistent
  storage so pending-detach and archive/drop records are preserved across runs.
- `planMaintenance` writes the plan, then fails when a policy is
  `UNSUPPORTED` or `VALIDATION_FAILED`. Set `failOnProblems = false` to keep
  the task successful in that case; connection and output failures still fail
  it.
- `applyMaintenance` fails unless every table succeeded, as described
  in [Results](#results).
- A failed task makes Gradle exit with a non-zero code; check `$?` in the cron
  job or the log, and the run directory for the details of each table.
- A run that finds another run holding a table reports `DEFERRED_CONCURRENT`
  and fails; use a host-level lock such as `flock -n` or schedule runs further
  apart when runs can overlap.

## Java and command APIs

The tasks call `PlanMaintenanceCommand` and
`ApplyMaintenanceCommand` in `sqlapp-command`, which read `maintenance.yaml`
with `MaintenancePolicyFile`. Without the command
classes, `PartitionMaintenance.plan(catalog, policies, options)` plans from a
read `Catalog`, and `PartitionApplier` applies with a connection, a
`PartitionCatalogLoader` and a `PartitionRunRecorder`. A command run without a
`runDirectory` or `baseDirectory` records under `maintenance/runs` next to the
policy file; a program using `PartitionApplier` directly gives its own recorder.
