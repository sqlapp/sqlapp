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

- [ ] Create the "before" Schema XML by replaying migration SQL on an empty,
  disposable database, so that `generateDiffSql` no longer depends on a manually
  kept XML that may be outdated. Apply the files of `sqlDirectory` in migration
  order, then export the Schema XML without the migration history tables. Reuse the
  migration execution, the `rehearseDdl` safety checks (explicit opt-in, empty
  database, cleanup) and the `exportSchemaXml` readers. Decide how to handle a
  history that does not start from an empty database (a baseline Schema XML),
  repeatable, setup and finalize SQL, and SQL that needs existing rows or server
  objects. Keep the XML-only workflow, which needs no database. See the
  [approved migration replay direction](migration-replay-spec.md) for scope,
  safety, baseline handling and staged implementation. Stage 1 (empty-database
  replay) is implemented; baseline support and external-database verification
  remain pending. See the [replay guide](../gradle-plugin/migration-replay.md).
  PostgreSQL verification must check that temporary schemas such as `pg_temp_*`
  are not mistaken for newly created application schemas.
- [ ] Make `exportSchemaXml` apply `excludeTables`, which the task currently
  accepts but does not pass to its command. Cover the documented examples in
  [Schema, SQL and HTML](../gradle-plugin/schema-sql-and-html.md) with execution
  tests. Until fixed, use `excludeObjects` for migration-history exclusion.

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
