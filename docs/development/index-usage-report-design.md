# Index usage report: duplicate, redundant and unused indexes

[Documentation index](../README.md) · [Development index](README.md)

Status: implemented for PostgreSQL and SQL Server (2026-12-26); see the
[user guide](../gradle-plugin/index-usage.md). MySQL and Oracle are proposals.

`reportIndexUsage` lists indexes of a live database that may not be needed. It only
reads the catalog and statistics that the database already collects.

## Decisions

- **A report, not a rule of the [health check](database-health-check-design.md).**
  That no read was counted is a hint and not a state that is wrong, so it must not
  decide whether a build passes. A candidate never fails the task.
- **No `DROP INDEX`.** The report names the index and what to check first.
- **Not observed long enough is not unused.** Below `minObservationPeriod` (30 days),
  or when the start of the counters is not known, an index without reads is listed
  apart from the candidates. The period is a starting point, not a recommendation of
  a vendor.
- **Dropping every candidate must not take the last index of a query.** See
  [Which index is kept](#which-index-is-kept).

## Definitions

Two indexes are compared only on the same table, with the same method and the same
predicate, and when both are usable. The text of a key contains the order, operator
class and collation where they are not the default.

Index A *serves* B when:

- the keys of A are the keys of B, or, for a B-tree or a nonclustered index, start
  with them;
- A stores every included column of B, as a key or included; their order does not
  matter;
- B enforces nothing, or A has the same keys and enforces the same rule. The rule
  includes `NULLS NOT DISTINCT`, deferrable constraints and `IGNORE_DUP_KEY`.

They are `DUPLICATE` when each serves the other. B is `REDUNDANT` when only A serves
B and nothing else needs B.

An index is `UNUSED` when no read was counted, it enforces nothing, and it is not
clustered, referenced by a foreign key or the replica identity.

Not detected: an index with every key in the opposite direction, and a nonclustered
index with the same keys as the clustered one. Both can have a purpose.

## Which index is kept

Of several duplicates, the one with the most important role is kept (primary key,
constraint, foreign key target, replica identity), then the one with the most reads,
then the first name. The kept index named for a candidate is never a duplicate or
redundant itself.

A redundant index that is read is not reported because of a longer index that is
unused: the longer one is then the candidate. Otherwise dropping both would leave
the query without an index.

## Reading

| | PostgreSQL 10+ | SQL Server 2016+, Azure SQL |
|---|---|---|
| Reads | `pg_stat_get_numscans` | seeks, scans and lookups of `sys.dm_db_index_usage_stats` |
| Last read | 16 and later | Yes |
| Writes | changed rows of the table | changes of the index |
| Counters since | `pg_stat_database.stats_reset`; from 15 the later of it and `pg_stat_archiver.stats_reset` | the later of the start of the instance and the creation of the database; not known with `AUTO_CLOSE` |
| Creation of the index | Not recorded | Not recorded; the creation of the table is the lower bound |

- **Crash of PostgreSQL.** A crash clears the counters. From 15 `stats_reset` of the
  database stays null after it, and the start time of the server does not change when
  only a backend was killed. The statistics of the archiver get the time of the
  crash and keep it over a normal restart. Checked on 15, 16 and 18.4; until 14 the
  column of the database is set (checked on 10 and 14).
- **Partitioned tables of PostgreSQL.** The index of a partition that is attached
  cannot be dropped alone. Sizes and counters are added to the index of the
  partitioned table.
- **SQL Server local time.** The views use the local time of the server. The
  difference to UTC at the time of the read is applied, so a time before a change of
  daylight saving time can be off by that change.
- **SQL Server index types.** Only nonclustered rowstore indexes are compared.
  Memory-optimized, spatial and XML indexes have no counters.
- The number of statements does not depend on the number of indexes.

## Modules

| Module | Changes |
|---|---|
| `sqlapp-core` | `dev.sqlapp.data.db.indexusage`; `Dialect.createIndexUsageReader()`; `CatalogObjectScope`, shared with the health check |
| `sqlapp-core-postgres`, `sqlapp-core-sqlserver` | Catalog queries |
| `sqlapp-command` | `ReportIndexUsageCommand`, JSON, Markdown and console report |
| `sqlapp-gradle-plugin` | `ReportIndexUsageTask` |

No module dependency is added. Products built on PostgreSQL do not inherit the
support.

## Next

1. MySQL: `sys.schema_unused_indexes` and `sys.schema_redundant_indexes` show what is
   available; MariaDB is to be checked on its own.
2. Oracle: `DBA_INDEX_USAGE` from 12.2. Privileges and license are not checked yet.

## Tests

- Without a database: duplicates, prefixes, included columns, rules that are
  enforced, the kept index, used and unused pairs, the observed period, scope and
  options.
- Docker: PostgreSQL 10, 11, 16 and 18.4, and SQL Server 2017 and 2022 with a server
  in another time zone; users without privileges; a crash on PostgreSQL 14, 16 and
  18.4.

## Sources

Checked on 2026-12-26:

- PostgreSQL: [cumulative statistics](https://www.postgresql.org/docs/current/monitoring-stats.html),
  [pg_index](https://www.postgresql.org/docs/current/catalog-pg-index.html)
- SQL Server: [sys.dm_db_index_usage_stats](https://learn.microsoft.com/en-us/sql/relational-databases/system-dynamic-management-views/sys-dm-db-index-usage-stats-transact-sql)
