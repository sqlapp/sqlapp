# Migration TODO

Updated: 2026-12-29.

Completed items, verification records and decided-not-to-do notes have been
moved to [Migration TODO history](TODO-history.md).

## Schema migrations

Migration replay, baseline support and the initial disposable-server checks are
complete. See the [verification record](TODO-history.md#migration-replay) and
[specification](migration-replay-spec.md). Broader server-version and restricted-
role coverage remain outside the verified scope.

## Partition maintenance

See the [partition maintenance guide](../gradle-plugin/partition-maintenance.md)
and [completed partition maintenance history](TODO-history.md#partition-maintenance).

- [ ] Real-server verification for PostgreSQL-derived partition maintenance:
  Aurora PostgreSQL (14–17), AlloyDB (15–17) and EDB Postgres Advanced Server
  (14–18) are enabled via `supportsPartitionMaintenance()` on their own
  dialects. AlloyDB Omni 15 (`15.17.0`), 16 (`16.8.0`) and 17 (`17.9.0`) were
  verified in Docker on 2026-12-27 (`AlloyDBOmniPartitionMaintenanceDockerTest`),
  covering creation, default-partition row move, `DETACH` / `DETACH CONCURRENTLY`
  / `FINALIZE`, `ARCHIVE` and `DROP`. Managed Google Cloud AlloyDB, AWS Aurora
  PostgreSQL and EDB Postgres Advanced Server remain unverified (experimental)
  until real environments are available. CockroachDB has no `PARTITION OF` and
  is not supported.
- Not verified, accepted by the maintainer: TCP failure and failover during
  apply (only JDBC-boundary fault injection was used) and OS clock changes.
  Detailed apply cases ran on PostgreSQL 18.4 only.
- [ ] Partition initialization and subpartitioning follow-ups:
  - [x] `KEY` subpartitioning on MySQL / MariaDB for non-integer columns (`type: HASH`
    automatically generates `SUBPARTITION BY KEY` for non-integer columns; verified
    in Docker on MySQL 8.4 and MariaDB 11.4).
  - [ ] Period-level `expiry` on subpartitioned tables:
    - [x] PostgreSQL: period `DETACH` (including `CONCURRENTLY`) and post-detach
      `DROP` (`ARCHIVE` remains rejected with `UNSUPPORTED_OPERATION` because
      `SET SCHEMA` does not move child leaves; verified in Docker on PostgreSQL 16).
    - [x] MySQL / MariaDB: direct `DROP_PARTITION` (no automatic fallback from
      `DETACH`; unit-tested across MySQL / MariaDB / TiDB / OceanBase / Aurora
      MySQL; Docker tests added in `MySqlPartitionMaintenanceTest` and
      `MariadbPartitionMaintenanceDockerTest`).
    - [ ] Oracle: period `EXCHANGE PARTITION` / `DROP_PARTITION` (requires real-DB
      verification).
  - Deferred (revisit when a concrete use case emerges): `LIST` subpartitioning
    and per-subpartition retention/expiry.

## Access complex columns

- [ ] Expand Access complex columns (attachment, multi-value, version history)
  into child tables. Blocked on Microsoft Access sample files to verify rename
  behavior. See [Access complex columns](access-complex-columns.md).

## sqlapp-jdbc

See [sqlapp-jdbc-spec.md](sqlapp-jdbc-spec.md) and
[completed sqlapp-jdbc follow-ups](TODO-history.md#sqlapp-jdbc).

- [ ] `TsvParser` drops lines starting with `#` and removes outer spaces of
  values by default. Decide whether to change this for `ImportDataCommand` too.
- [ ] Deferred pending a concrete use case: arbitrary multi-parent object graph
  persistence. Evaluate acyclic insert-only graphs before broader support;
  retain the current rooted-tree restrictions in the meantime.
