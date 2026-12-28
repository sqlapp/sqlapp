# Migration TODO

Updated: 2026-12-28.

Completed items, verification records and decided-not-to-do notes have been
moved to [Migration TODO history](TODO-history.md).

## Pre-1.0 open items

- [ ] Make `Converters.getDefault()` (175 callers) immutable and replace the
  static `DefaultSqlExecutor.setInstance`, only together with an explicit
  cross-cutting configuration mechanism (maintainer intentionally supports
  cross-cutting customization).
- [ ] Mutable static state: `MvelUtils`, `CommandDefaultUtils` and
  `HtmlUtils.setLocale` (only change together with a cross-cutting
  configuration mechanism, same as `Converters.getDefault()`).
- [ ] Design a Jackson-free form of `TextMapIterable` (its public constructors
  currently take a Jackson `ObjectReader`).
- [ ] Confirm the boolean property naming rule with the maintainer: `Boolean getX`
  for nullable tri-state values (`getReadOnly`, `getStable`) vs. `boolean isX`
  for two-state values (`isCompression`, `isUnlogged`).
- [ ] Support Gradle Configuration Cache with `converters.put(...)` customization.
  Verified on Gradle 9.9.3: serializing `java.util.Locale` fails;
  `--no-configuration-cache` succeeds. Format-converter objects have been
  replaced by `jsonIndentOutput`, which supports cache store/reuse. See the
  [verification record](TODO-history.md#explicit-gradle-converter-customization).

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

## Access complex columns

- [ ] Expand Access complex columns (attachment, multi-value, version history)
  into child tables. Blocked on Microsoft Access sample files to verify rename
  behavior. See [Access complex columns](access-complex-columns.md).

## sqlapp-jdbc

See [sqlapp-jdbc-spec.md](sqlapp-jdbc-spec.md) and
[completed sqlapp-jdbc follow-ups](TODO-history.md#sqlapp-jdbc).

- [ ] `TsvParser` drops lines starting with `#` and removes outer spaces of
  values by default. Decide whether to change this for `ImportDataCommand` too.
- [ ] Implement Schema-to-Java runtime entity generation after review of the
  [proposed specification](sqlapp-jdbc-entity-generation-spec.md): scalar mutable
  POJOs, explicit mappings, deterministic output and protected regeneration.
- [ ] Deferred pending a concrete use case: arbitrary multi-parent object graph
  persistence. Evaluate acyclic insert-only graphs before broader support;
  retain the current rooted-tree restrictions in the meantime.
