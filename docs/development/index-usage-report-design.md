# Index usage report: duplicate, redundant and unused indexes

[Documentation index](../README.md) · [Development index](README.md)

Status: implemented for PostgreSQL, SQL Server, MySQL, MariaDB and Oracle
Database (2026-12-26); see the
[user guide](../gradle-plugin/index-usage.md).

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
clustered, referenced by a foreign key or the replica identity. MySQL and MariaDB refuse to drop
the last index that starts with the columns of a foreign key, so there such an index
is not `UNUSED` either.

Not detected: an index with every key in the opposite direction, and a nonclustered
index of SQL Server with the same keys as the clustered one. Both can have a purpose.
MySQL calls a secondary index on the primary key columns redundant itself
(`sys.schema_redundant_indexes`), so the report does too. An index on a column prefix
such as `c(10)` beside one on `c`, and `FULLTEXT` indexes, whose parser is not in the
catalog view, are not compared.

## Which index is kept

Of several duplicates, the one with the most important role is kept (primary key,
constraint, foreign key target, replica identity), then the one with the most reads,
then the first name. The kept index named for a candidate is never a duplicate or
redundant itself.

A redundant index that is read is not reported because of a longer index that is
unused: the longer one is then the candidate. Otherwise dropping both would leave
the query without an index.

## Reading

| | PostgreSQL 10+ | SQL Server 2016+, Azure SQL | MySQL 5.7+, MariaDB 10.5+ |
|---|---|---|---|
| Reads | `pg_stat_get_numscans` | seeks, scans and lookups of `sys.dm_db_index_usage_stats` | `COUNT_READ` of `table_io_waits_summary_by_index_usage` |
| Last read | 16 and later | Yes | Not recorded |
| Writes | changed rows of the table | changes of the index | changes of the table |
| Counters since | `pg_stat_database.stats_reset`; from 15 the later of it and `pg_stat_archiver.stats_reset` | the later of the start of the instance and the creation of the database; not known with `AUTO_CLOSE` | start of the server (`Uptime`) |
| Creation of the index | Not recorded | Not recorded; the creation of the table is the lower bound | Not recorded; the same lower bound |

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
- **Changes of a MySQL table.** `CREATE INDEX` clears the counters of all indexes of the
  table and renews `CREATE_TIME`, so the lower bound also covers this case. `RENAME
  TABLE` clears them and keeps `CREATE_TIME`; this cannot be detected and is a note of
  the report. Checked on 5.7, 8.0 and 8.4.
- **Settings of the MySQL performance schema.** The instrument, the consumer and
  `setup_objects` are read. A table that is left out there has no counter instead of a
  zero, as does an index for which the server ran out of memory.
- **`FULLTEXT` indexes of MySQL.** `MATCH ... AGAINST` counts a read without an index
  and leaves the counter of the index at 0 (checked on 5.7, 8.0, 8.4 and 9), so the
  report shows no counter for them. `sys.schema_unused_indexes` is based on the same
  counter.
- **Names of MySQL.** The name columns of the catalog views ignore case. The views are
  read one by one and combined in Java, so tables `t` and `T` are not mixed.
- **Invisible indexes of MySQL** are counted as not usable: they do not serve a query,
  so they do not make another index redundant.
- **MariaDB.** It uses the reader of MySQL with these differences, checked on 10.5, 11.4
  and 11.8. The performance schema is off by default; then only definitions are
  compared. A lookup that finds no row is not counted. Searches of `VECTOR` indexes are
  not counted. `IGNORED` indexes are treated like invisible ones. Tables with system
  versioning are included.
- **Oracle Database, usage.** `DBA_INDEX_USAGE` (from 12.2) has the reads and the last
  read, and keeps them over a restart. By default only a sample is tracked. On 18c XE
  and 23ai Free 100 executions of one statement and 3 of another, on two indexes, were
  recorded for one or none of them; with `_iut_stat_collection_type` set to `ALL` 5 of 5
  were recorded. An index without a record in a sample is therefore not decided,
  whatever the period.
- **Oracle Database, start of the counters.** The latest of the creation of the database,
  of the pluggable database and of the table of the counters, and the start of the
  instance. When the kind of collection was changed since then, it is not known. The
  creation of an index is recorded and is its lower bound.
- **Oracle Database, definitions.** A reverse key index does not serve a search on its
  leading keys. A global partitioned index, a bitmap join index and domain and vector
  indexes are not compared; the last two are not judged by reads either. An index with
  an unusable partition counts as not usable. Two visible indexes on the same columns
  cannot exist, so a duplicate is not expected.
- **License of Oracle Database.** The
  [licensing information](https://docs.oracle.com/en/database/oracle/oracle-database/19/dblic/Licensing-Information.html)
  lists `DBA_HIST_*`, active session history and ADDM under the Diagnostics Pack. It does
  not name `DBA_INDEX_USAGE` (read for 19c and 23ai). The report reads none of the
  listed views.
- **`WITHOUT OVERLAPS` of MariaDB.** Such a unique index looks like a plain one on the
  same columns, but forbids more, so the two are not duplicates. Only from 11.4 a
  catalog view shows it. `SHOW CREATE TABLE` shows it in every version and is read for
  each table that has equal unique indexes.
- Apart from that, the number of statements does not depend on the number of indexes.

## Modules

| Module | Changes |
|---|---|
| `sqlapp-core` | `dev.sqlapp.data.db.indexusage`; `Dialect.createIndexUsageReader()`; `CatalogObjectScope`, shared with the health check |
| `sqlapp-core-postgres`, `sqlapp-core-sqlserver`, `sqlapp-core-mysql`, `sqlapp-core-mariadb`, `sqlapp-core-oracle` | Catalog queries |
| `sqlapp-command` | `ReportIndexUsageCommand`, JSON, Markdown and console report |
| `sqlapp-gradle-plugin` | `ReportIndexUsageTask` |

No module dependency is added. Products built on PostgreSQL or
otherwise compatible with MySQL do not inherit the support.

## Tests

- Without a database: duplicates, prefixes, included columns, rules that are
  enforced, the kept index, used and unused pairs, the observed period, scope and
  options.
- Docker: PostgreSQL 10, 11, 16 and 18.4, and SQL Server 2017 and 2022 with a server
  in another time zone; MySQL 5.7, 8.0, 8.4 and 9; MariaDB 10.5, 11.4 and
  11.8; Oracle Database 18c XE and 23ai Free; users without privileges; a crash on PostgreSQL 14, 16 and
  18.4.

## Sources

Checked on 2026-12-26:

- PostgreSQL: [cumulative statistics](https://www.postgresql.org/docs/current/monitoring-stats.html),
  [pg_index](https://www.postgresql.org/docs/current/catalog-pg-index.html)
- SQL Server: [sys.dm_db_index_usage_stats](https://learn.microsoft.com/en-us/sql/relational-databases/system-dynamic-management-views/sys-dm-db-index-usage-stats-transact-sql)
- MySQL: [table I/O summary](https://dev.mysql.com/doc/refman/8.4/en/performance-schema-table-wait-summary-tables.html),
  [sys.schema_redundant_indexes](https://dev.mysql.com/doc/refman/8.4/en/sys-schema-redundant-indexes.html)
- MariaDB: checked on running servers
- Oracle Database: [DBA_INDEX_USAGE](https://docs.oracle.com/en/database/oracle/oracle-database/19/refrn/DBA_INDEX_USAGE.html),
  [V$INDEX_USAGE_INFO](https://docs.oracle.com/en/database/oracle/oracle-database/19/refrn/V-INDEX_USAGE_INFO.html)
