# Index maintenance

Index maintenance measures the fragmentation of the indexes of a database and
runs `REORGANIZE` or `REBUILD` on each index, or each partition of a
partitioned index, by thresholds. It is the `indexes` section of the
maintenance policy file and runs with the other kinds of maintenance in
`planMaintenance` and `applyMaintenance`. See
[partition maintenance](partition-maintenance.md) for the tasks, run records
and approved plans that all kinds share. An apply of several kinds runs indexes
last, so a row purge is followed by the rebuild it calls for.

By default rebuilds run online; short metadata locks can still block or wait. A rebuild runs online and,
where it can, resumable. An offline rebuild runs only when `allowedOperations`
contains `INDEX_REBUILD_OFFLINE`. Index maintenance changes no index definition.
It never passes `FILLFACTOR`, `PAD_INDEX` or `DATA_COMPRESSION`.

Supported databases: SQL Server 2005 and later, Azure SQL Database, Azure SQL
Managed Instance, [PostgreSQL 10 and later](#postgresql), [AlloyDB 15 to 17](#alloydb), [EDB Postgres Advanced Server 14 to 17](#edb-postgres-advanced-server), [Db2 for Linux, UNIX and Windows 11.5 and later](#db2), [Oracle 18c and later](#oracle), [MySQL 5.7+](#mysql), [MariaDB 10.5+](#mariadb), [SAP ASE 15.7+](#sap-ase), [Informix](#informix), [Firebird 4.0+](#firebird), and [SQLite 3.37+](#sqlite). Every other
database, including SQL Server 2000 and the other products built on PostgreSQL, is
reported as `UNSUPPORTED`. The design is in
[database maintenance](../development/maintenance.md#index-maintenance).

## SQLite {#sqlite}

SQLite 3.37+ rebuilds single indexes with `REINDEX`, including those of `PRIMARY KEY` and `UNIQUE` constraints.
Fragmentation is the unused percent of the pages of an index, read from `dbstat`. The order of the pages in the file
is not measured.

```yaml
indexes:
  - id: all-indexes
    rebuildFrom: 30
    rebuild:
      online: OFF
```

- **Allow `INDEX_REBUILD_OFFLINE`.** `REINDEX` blocks every writer of the database, so no rebuild is online. With the
  default `online: REQUIRED` every rebuild is skipped.
- SQLite has no `REORGANIZE`: below `rebuildFrom` nothing is done.
- `dbstat` is a compile option of SQLite, which the SQLite JDBC driver has. Without it, name the tables and use
  `strategy: REBUILD`.
- The primary key of a `WITHOUT ROWID` table is the table itself and is not rebuilt.
- The run lock is kept in the JVM. Waiting for another writer ends after the shorter of `lockTimeout` and
  `statementTimeout`; a running `REINDEX` has no time limit.

Tested in-process with SQLite 3.55.0, attached databases included.

## MySQL {#mysql}

MySQL 5.7+ supports explicit whole-table rebuilds through the existing
planMaintenance/applyMaintenance workflow. Use explicit tables and strategy
REBUILD; threshold policies and measurement-only settings are rejected.
Each permanent, unpartitioned InnoDB table produces one TABLE item with a null
index name. Fragmentation, page count and density remain unknown/null; DATA_FREE
is not used as a fragmentation estimate. No extra task or mandatory option is added.

```yaml
indexes:
  - id: selected-tables
    tables: [app.orders]
    strategy: REBUILD
```

Online rebuilds use ALTER TABLE ... FORCE, ALGORITHM=INPLACE, LOCK=NONE.
Unsupported shapes, including FULLTEXT cases, fail without retrying with stronger
locks or COPY. With rebuild.online: OFF the lock is EXCLUSIVE and
INDEX_REBUILD_OFFLINE must be allowed. Short metadata locks still occur.
REORGANIZE, resumable rebuilds and SQL Server tuning options are unsupported.
Other engines, views, partitioned tables and session temporary shadows are refused.
ASCII, quoted punctuation and uncased Unicode names such as Japanese are supported,
including reserved filename suffixes such as aux. Compressed case-mapped InnoDB
identifier encodings (for example accented Latin, Greek and Cyrillic) are not yet
supported: explicitly selecting these names fails validation instead of guessing IDs.

PROCESS is required for InnoDB table IDs, plus metadata visibility and the server's
effective ALTER/CREATE/INSERT privileges for the selected tables. Two bulk queries
read identities and eligibility, using INNODB_SYS_TABLES on 5.7 and INNODB_TABLES
on 8.0+. Before every mutation, IDs are rechecked and SHOW CREATE TABLE rejects a
temporary shadow. This per-operation query is necessary because the catalog does
not identify session temporary shadows. The server checks effective DDL grants;
permission, lock and SQL errors are recorded as failures.

Existing approved plans, cooperative run locks and budgets apply. Pin one server
and coordinate external DDL; identity checks are optimistic and advisory locks do
not exclude application DDL. DDL implicitly commits, including on 5.7 without atomic
DDL: a timeout, disconnect or crash may leave an uncertain outcome. Inspect the
server and run record before retrying. MySQL 5.7 uses index-only session support
with metadata-lock and JDBC statement timeouts; 8.0+ retains its existing session
support. Session settings are restored. There is no transaction-wide rollback,
automatic retry, replication/failover qualification or separate statistics update.
Aurora MySQL, TiDB and OceanBase are not implicitly enabled; MariaDB keeps its own support.

Verification on 2026-12-31: MySqlIndexMaintenanceDockerTest passed on disposable
MySQL 5.7.44, 8.0.46, 8.4.13 and 9.7.4 with Connector/J 26.10.0, plus
lower_case_table_names=1 on 5.7.44 and 8.4.13. It checks command planning,
approved plans, online/offline gates, data/definition preservation, quoting and
Japanese names, PROCESS/DDL denial, temporary shadows with ANSI_QUOTES and
NO_BACKSLASH_ESCAPES, lock timeouts, cooperative locks, identity drift, unsupported
name encodings and online FULLTEXT failure without lock escalation. Exact 5.7.0
is unit/resolver coverage only; production databases, crash recovery, replication
and failover were not exercised.

Vendor references: [online DDL](https://dev.mysql.com/doc/refman/8.4/en/innodb-online-ddl-operations.html),
[ALTER privileges](https://dev.mysql.com/doc/refman/8.4/en/alter-table.html),
[identifier mapping](https://dev.mysql.com/doc/refman/8.4/en/identifier-mapping.html).

## MariaDB {#mariadb}

MariaDB 10.5+ supports explicit whole-table InnoDB rebuilds. It does not expose
logical per-index fragmentation: DATA_FREE is unused allocation and can belong
to a shared tablespace. No fragmentation or page count is fabricated. Use:

```yaml
indexes:
  - id: rebuild-orders
    tables: [app.orders]
    strategy: REBUILD
```

The default strategy remains FRAGMENTATION on existing databases. REBUILD
requires explicit tables and does not accept minPageCount, reorganizeFrom,
rebuildFrom or scanMode: it rebuilds eligible units regardless of measurements.
MariaDB requires REBUILD; a threshold policy fails validation. One TABLE item
with a null index name represents all indexes and data of a permanent,
unpartitioned InnoDB table. Fragmentation, page count and density are null in
reports. Other storage engines, partitions, system-versioned and temporary
tables are not supported. Unsupported requested tables fail resolution.

Online execution uses ALTER TABLE ... FORCE, ALGORITHM=INPLACE, LOCK=NONE.
This retains the native definition and rebuilds the whole table once, not once
per index. The server rejects unsupported online shapes; sqlapp never retries
with a stronger lock. Online DDL still takes short metadata locks and may wait
up to lockTimeout. With rebuild.online: OFF, execution uses LOCK=EXCLUSIVE and
requires INDEX_REBUILD_OFFLINE. There is no REORGANIZE, resumable rebuild or
SQL Server rebuild tuning; required unsupported options are refused.

PROCESS is needed for InnoDB table IDs, plus metadata visibility on selected
tables and effective ALTER permission. Two set-based catalog queries resolve
IDs and table eligibility. Before mutation, sqlapp rechecks IDs and uses SHOW
CREATE TABLE to reject session temporary shadows: catalogs before 11.2 cannot
identify them, so this per-operation check has no bulk equivalent. The server
checks effective ALTER grants, including roles; missing grants and DDL errors
are recorded as FAILED, not success. Standard approved plans, run locks,
records, offline permission and time budgets apply. DDL commits independently;
a timeout/disconnect can leave an uncertain server outcome. Inspect the table
and run record before retrying; there is no job-wide rollback or automatic retry.

Pin a single server and coordinate external DDL through completion. Advisory
locks coordinate sqlapp maintenance, not arbitrary DDL. The identity check is
optimistic and is not a compare-and-swap guarantee. Replication, Galera and
failover are not qualified by this implementation. Updating optimizer statistics
as a separate operation is outside this index-rebuild feature.

Verification on 2026-12-30: MariadbIndexMaintenanceDockerTest passed on local
10.5.29, 11.4.14, 11.8.10 and 12.1.2 containers with Connector/J 4.0.0, plus
lower_case_table_names=1 on 10.5.29. It covers command planning/approval/apply,
one operation for multiple indexes, generated columns/CHECK/unique constraints,
auto-increment state, quoted Japanese names, online/offline permission, PROCESS
and ALTER denial, temporary shadows, metadata lock timeout, cooperative locks,
identity drift and constant inventory query counts. Exact 10.5.0 gating is
unit-tested only; no external database, crash, replication or failover was used.

Vendor references: [ALTER TABLE](https://mariadb.com/docs/server/reference/sql-statements/data-definition/alter/alter-table),
[TABLES metrics](https://mariadb.com/docs/server/reference/system-tables/information-schema/information-schema-tables/information-schema-tables-table).

## Minimal example

```yaml
# maintenance.yaml
indexes:
  - id: all-tables
```

```groovy
tasks.named('planMaintenance') {
    dataSource { url = 'jdbc:sqlserver://localhost;databaseName=app' }
    policyFile = file('maintenance.yaml')
    outputFile = layout.buildDirectory.file('maintenance/plan.json')
}

tasks.named('applyMaintenance') {
    dataSource { url = 'jdbc:sqlserver://localhost;databaseName=app' }
    policyFile = file('maintenance.yaml')
    maxDuration = 'PT2H'
}
```

The policy covers every user table. For each index with at least 1000 pages,
fragmentation below 10% needs nothing, 10% up to but not including 30% needs
`REORGANIZE`, and 30% or more needs `REBUILD`. On an edition without online
rebuilds, such as Standard, a needed rebuild becomes `REORGANIZE`. No index
operation starts after two hours, and a resumable rebuild pauses at that point.

## Policy settings

| Setting | Default | Meaning |
|---|---|---|
| `id` | required | Unique in the whole policy file, including the other sections. |
| `tables` | every user table | `table` or `schema.table`. An unqualified name must resolve to one table. A table may belong to one index policy only. |
| `excludeTables` | none | Names to leave out, with `*` as a wildcard: `dbo.staging_*`, `*_archive`. A pattern without a schema matches the table name. A pattern that matches nothing gives a warning. |
| `minPageCount` | `1000` | Smaller index partitions are never maintained. |
| `reorganizeFrom` | `10` | Percent fragmentation from which `REORGANIZE` is needed. |
| `rebuildFrom` | `30` | Percent fragmentation from which `REBUILD` is needed. Not lower than `reorganizeFrom`. |
| `scanMode` | `LIMITED` | Mode of `sys.dm_db_index_physical_stats`: `LIMITED`, `SAMPLED` or `DETAILED`. Only `SAMPLED` and `DETAILED` measure page density. |
| `rebuild.online` | `REQUIRED` | `REQUIRED`: never offline; `offlineFallback` decides when online is not possible. `PREFERRED`: offline when online is not possible and `INDEX_REBUILD_OFFLINE` is allowed, otherwise `offlineFallback`. `OFF`: always offline, which needs `INDEX_REBUILD_OFFLINE`. |
| `rebuild.offlineFallback` | `REORGANIZE` | `REORGANIZE` or `SKIP`. |
| `rebuild.resumable` | `PREFERRED` | `PREFERRED`: resumable where possible. `REQUIRED`: an index that cannot be rebuilt resumably is `UNSUPPORTED`. `OFF`. |
| `rebuild.maxDop` | server setting | `MAXDOP`, 0 to 64. |
| `rebuild.sortInTempdb` | `false` | `SORT_IN_TEMPDB = ON`; cannot be combined with resumable rebuilds. |
| `rebuild.waitAtLowPriority` | not used | `{ maxDuration: PT5M, abortAfterWait: SELF }` for online rebuilds from SQL Server 2014. `maxDuration` is in whole minutes; `abortAfterWait` is `NONE` (default), `SELF` or `BLOCKERS`. |
| `statementTimeout` | `PT2H` | Longest time of one statement, `PT1S` to `P1D`. |

Thresholds are half-open: fragmentation of exactly `rebuildFrom` is a rebuild.
`resumable: REQUIRED` with `sortInTempdb: true` or with `online: OFF` is an
error. Every error names its place, such as `indexes[0].rebuildFrom`, and the
file is refused as a whole.

These indexes are not maintained, and each one is reported with the reason:
heaps, disabled and hypothetical indexes, memory-optimized tables, and
columnstore, XML, spatial and other special indexes. An index with
`ALLOW_PAGE_LOCKS = OFF` cannot be reorganized. When it needs a `REORGANIZE`,
it is rebuilt online instead when that is possible, and skipped otherwise.

## What each SQL Server version can do

| Feature | Available |
|---|---|
| `REORGANIZE`, `REBUILD`, one partition | 2005 |
| Online rebuild | Enterprise, Developer and Evaluation editions; Azure SQL |
| Online rebuild of an index with `(max)` or `xml` data | 2012 (`text`, `ntext` and `image` never) |
| Online rebuild of one partition, `waitAtLowPriority` | 2014 |
| Resumable rebuild | 2017; not for an index with a computed or `timestamp` key column or with LOB included columns |

sqlapp reads the edition and version when it runs. Each plan item gives the
reason when a feature is not available.

## PostgreSQL

PostgreSQL uses the same policy, plan and apply, with these differences:

- The database needs the `pgstattuple` extension (`CREATE EXTENSION pgstattuple`)
  and the user the right to run `pgstatindex`, for example through the role
  `pg_stat_scan_tables`. Without them the plan is `VALIDATION_FAILED` and an
  apply is `NOT_APPLIED`.
- Fragmentation is `leaf_fragmentation` of `pgstatindex`, page density is
  `avg_leaf_density`, and the page count is the size of the whole index.
  `pgstatindex` always reads the whole index, so `scanMode` changes nothing.
  Only fragmentation decides: an index with few but well-ordered entries on its
  pages has a low page density in the plan and is not rebuilt.
- A rebuild is `REINDEX INDEX CONCURRENTLY` from PostgreSQL 12. PostgreSQL 10 and
  11 have only the blocking `REINDEX INDEX`, which runs with `online: PREFERRED`
  or `OFF` when `INDEX_REBUILD_OFFLINE` is allowed.
- There is no `REORGANIZE`: an index from `reorganizeFrom` up to `rebuildFrom` is
  `SKIPPED` with the reason. There is no resumable rebuild. A policy that sets
  `maxDop`, `sortInTempdb` or `waitAtLowPriority` is an error.
- A partitioned table stands for all its partitions. Name the partitioned table in
  `tables`; the plan lists the index of each partition under its own name.
- Only valid B-tree indexes are maintained. Other index methods, indexes of
  exclusion constraints and invalid indexes are reported as `EXCLUDED`.
- The user must own the tables, or have `MAINTAIN` on them from PostgreSQL 17.

`REINDEX INDEX CONCURRENTLY` waits for older transactions. When it fails, for example
at `statementTimeout` or the lock timeout, PostgreSQL keeps the old index and leaves an
invalid one with the suffix `_ccnew` or `_ccold`. sqlapp reports it as `EXCLUDED` in
the next plan and does not drop it; drop it yourself with `DROP INDEX CONCURRENTLY`.

## AlloyDB

AlloyDB works like [PostgreSQL](#postgresql), with online rebuilds on every supported
version. The tables in the schema `google_ml`, which belong to an extension of AlloyDB,
are never selected. ScaNN indexes are reported as `EXCLUDED`, like every index that is not
a B-tree. Tested on AlloyDB Omni 15.17.0, 16.8.0 and 17.9.0; not tested on managed Google
Cloud AlloyDB.

## EDB Postgres Advanced Server

EDB Postgres Advanced Server works like [PostgreSQL](#postgresql), with online rebuilds on
every supported version. The tables in the schema `sys`, which belong to the product, are
never selected. Tested on 14.18, 15.13, 16.9 and 17.5 in Oracle compatibility mode; version
18 is not tested and reported as `UNSUPPORTED`.

## Db2 for Linux, UNIX and Windows {#db2}

Db2 11.5 and later uses the same policy, plan and apply. The numbers are those of
`REORGCHK`, which Db2 computes from the catalog statistics, so **index statistics must be
current**. Automatic `RUNSTATS`, the default of Db2, is enough. An index without
statistics is `EXCLUDED` as `not measured`.

- Fragmentation is the largest of `F7` (row identifiers marked deleted), `F8` (empty leaf
  pages) and, only where `REORGCHK` marks `F5`, the unused part of the leaf pages
  (100 - `F5`). Page density is `F5`, and the page count is the number of leaf pages.
  `scanMode` changes nothing.
- `REORGANIZE` is `REORG INDEX ... CLEANUP ALL`, which removes deleted entries and frees
  empty pages.
- **A rebuild covers all indexes of the table**, because Db2 has no rebuild of one index:
  `REORG INDEXES ALL`, or all partitioned indexes of one data partition with
  `ON DATA PARTITION`. It runs once, and the results of the other indexes say
  `covered by the statement of ...`. Indexes that need nothing are rebuilt with them. Only a
  nonpartitioned index of a partitioned table is rebuilt alone.
- Online rebuilds use `ALLOW WRITE ACCESS`, and `online: OFF` uses `ALLOW NO ACCESS`. There is
  no resumable rebuild. A policy that sets `maxDop`, `sortInTempdb` or `waitAtLowPriority` is an
  error.
- After the operations of a table, one `RUNSTATS ... FOR SAMPLED DETAILED INDEXES` updates the
  statistics of the changed indexes. Without it, the next plan would see the old numbers and
  rebuild again. It runs even when `maxDuration` is used up. Table and column distribution
  statistics are kept. When it fails, the run is `FAILED`, although the indexes were maintained:
  run `RUNSTATS` yourself before the next apply.
- A partition number in plans and records is `DATAPARTITIONID` + 1.
- Indexes of multidimensional clustering (MDC), insert time clustering (ITC) and
  column-organized tables, XML indexes and extended indexes are reported as `EXCLUDED`. A rebuild
  of a table still rebuilds its XML and extended indexes.

The user needs `CONTROL` on the tables, or one of the authorities `SQLADM`, `DBADM`, `SYSMAINT`,
`SYSCTRL` and `SYSADM`. The server checks this: without it each operation is `FAILED` with
`SQL2214N`. A user without `DBADM` also needs an administrator to do the following once in each
database, because Db2 creates a table space on the first use:

```sql
CALL SYSPROC.REORGCHK_IX_STATS('T', 'USER');
-- Db2 12.1 and later, for the run lock:
BEGIN DECLARE H VARCHAR(128); CALL DBMS_LOCK.ALLOCATE_UNIQUE('sqlapp', H); END
```

Tested on Db2 Community 11.5.8 and 12.1.5. Db2 for z/OS and Db2 for i are not supported.

## Oracle {#oracle}

Oracle 18c (12.2.0.2) and later uses the same policy, plan and apply. Oracle can measure an index
exactly only with `ANALYZE INDEX ... VALIDATE STRUCTURE`, which blocks changes of the table.
sqlapp instead estimates the space that the entries need from the optimizer statistics, so
**table and index statistics must be current**. The automatic statistics job of Oracle is enough
for most tables. After a large delete, run `DBMS_STATS.GATHER_TABLE_STATS` before the plan.

- Fragmentation is the percent of the leaf blocks that a rebuild would save. It is reported only
  when it is at least 50, and is 0 otherwise: an index with random keys is normally about 70% full,
  and a rebuild of it does not last. Page density is the estimated use of the leaf blocks, and the
  page count is their number. `scanMode` changes nothing.
- `REORGANIZE` is `COALESCE`, which merges leaf blocks without blocking changes. With the default
  thresholds an index that qualifies is rebuilt; set `rebuildFrom: 100` to use `COALESCE` instead.
- A rebuild is `REBUILD ONLINE`. Oracle editions without online index builds, such as Standard
  Edition, use `COALESCE` unless the policy allows offline rebuilds. There is no resumable
  rebuild. A policy that sets `maxDop`, `sortInTempdb` or `waitAtLowPriority` is an error.
- Each index partition or subpartition is planned and maintained by itself. Its number in plans
  and records is its object ID.
- After `COALESCE`, `DBMS_STATS.GATHER_INDEX_STATS` updates the statistics of the changed indexes,
  because the next plan would otherwise see the old numbers. A rebuild updates them itself.
- An index is `EXCLUDED` as `not measured` when its statistics are missing or locked, or when it
  is compressed or belongs to an index-organized table. Oracle gathers no statistics of hash
  subpartitions by default; use `GRANULARITY => 'ALL'`. A policy with `strategy: REBUILD` rebuilds
  such indexes without a measurement.
- Bitmap, domain and cluster indexes and the index of an index-organized table are `EXCLUDED`,
  and so are unusable indexes. Temporary tables are not selected.

`REBUILD ONLINE` waits without limit for the transactions that are open on the table, and neither
`statementTimeout` nor `DDL_LOCK_TIMEOUT` ends that wait. sqlapp therefore first takes and releases
a share lock on the table (`LOCK TABLE ... IN SHARE MODE WAIT`), which waits for the same
transactions for at most the lock timeout. When it does not get the lock, the operation is `FAILED`
with `ORA-00054` and the index is unchanged. Changes of the table can wait during that time. A
transaction that starts after the lock was released can still delay the rebuild.

The user needs to own the indexes or have `ALTER ANY INDEX`, and `ANALYZE ANY` to update the
statistics of other owners' indexes. The server checks this: without the privilege the operation
is `FAILED`.

Tested on Oracle Database 18c XE and Oracle AI Database 26ai Free (23.26.4). Not tested on
Standard Edition.

## SAP ASE {#sap-ase}

SAP ASE 15.7 and later uses the same policy, plan and apply.

- Fragmentation is the percent of the index pages that no entry uses, from
  `derived_stat(..., 'space utilization')`. It is reported only when less than half of the space
  that the fill factor of the index leaves for entries is used, and is 0 otherwise. Page density is
  that space utilization. `scanMode` changes nothing.
- A rebuild is `REORG REBUILD table index`. It always runs online, so `online: OFF` is an error,
  and so is a policy that sets `maxDop`, `sortInTempdb` or `waitAtLowPriority`. There is no
  resumable rebuild.
- ASE has no `REORGANIZE` here: `REORG RECLAIM_SPACE` did not reduce the pages of an index in our
  tests. An index between `reorganizeFrom` and `rebuildFrom` is `SKIPPED`.
- Each partition of a local index is planned and rebuilt by itself. Its number in plans and records
  is its partition ID.
- **Tables with allpages locking are not maintained**, because ASE refuses `REORG` for them. This
  is the default lock scheme, so check the scheme when an index is `EXCLUDED` as `other index`.
  Recreate such an index, or change the table with `ALTER TABLE ... LOCK DATAROWS`.
- An index whose name contains `]` is `EXCLUDED` too, because `REORG` does not find it.

The user must own the table or have `sa_role`, both to measure and to rebuild. Indexes of other
tables are `EXCLUDED` as `not measured`.

Tested on 16.0 SP03 PL02, including round-robin partitions. Semantic partitions need a license that
the test server does not have, and 15.7 was not run.

## Informix {#informix}

Informix uses the same policy, plan and apply. The statement is `index repack shrink` of the SQL
administration API, called as `sysadmin:task(...)`.

- Fragmentation is estimated from live numbers of the server, without `UPDATE STATISTICS`: the rows
  of the table, the pages of the index, and **the longest possible key**. It is the percent of the
  pages that would stay empty even if every key had its full length. It is reported only from 50,
  and is 0 otherwise. Page density is the other part. `scanMode` changes nothing.
- Keys that are shorter than their column allows, and repeated keys, need less space than this
  assumes. An index on a `VARCHAR` column can therefore have more free space than the plan shows.
  Use `strategy: REBUILD` with explicit tables for it.
- All partitions of a fragmented index are one item.
- A repack always runs online, so `online: OFF` is an error, and so is a policy that sets `maxDop`,
  `sortInTempdb` or `waitAtLowPriority`. There is no `REORGANIZE` and no resumable rebuild.
- Right after a large delete the server can still hold the deleted entries, and the first repack
  frees less. The next run does the rest. An index with very few distinct values can stay larger
  than the estimate. A partition does not get smaller than its first extent.
- Functional indexes, indexes of other access methods and disabled indexes are `EXCLUDED`. An index
  on an opaque type is `EXCLUDED` as `not measured`.

The repack waits without limit for the transactions that are open on the table, and
`statementTimeout` does not end that wait. Other sessions can read and change the table meanwhile.
sqlapp therefore first takes and releases a share lock on the table, which waits for the same
transactions for at most the lock timeout. When it does not get the lock, the operation is `FAILED`
and the index is unchanged. A transaction that starts after the lock was released can still delay
the repack.

The user needs access to the SQL administration API: a member of the DBSA group, such as
`informix`, or a user with `CONNECT` on the database `sysadmin` and a privilege from
`sysadmin:task('grant admin', ...)`. Any user can plan. The connection needs `DELIMIDENT=Y` and a
database with logging.

Tested on 12.10.FC12W1, 14.10.FC9W1 and 15.0.1.0.3.

## Firebird {#firebird}

Firebird 4.0 and later uses the same policy, plan and apply. The statement is `ALTER INDEX ... ACTIVE`,
which rebuilds an active index. Write table names without a schema.

- **Unique indexes, and the indexes of primary, unique and foreign keys, are `EXCLUDED`.** On 4.0.2
  and 5.0.0, a rebuild that fails leaves the index unused until the next successful rebuild, although
  the catalog still shows it as active. For a unique index the server then accepts duplicate keys; for
  a foreign key, later changes of its tables stop the database with an internal consistency check.
- For the other indexes sqlapp reserves the table in the transaction of the rebuild. When another
  transaction has changed the table and is still open, the operation is `FAILED` after the lock
  timeout, before the index is touched. If a rebuild fails for another reason, such as a full disk,
  repeat it: until then queries do not use the index.
- The numbers are those of `gstat -i`, read through the service manager with the login of the
  connection. Fragmentation is 100 minus the page density when the pages are less than half full, and
  0 otherwise. The server reports the density in steps of 20 percent. `scanMode` changes nothing.
- Entries of deleted rows count as used until garbage collection removes them. On ascending indexes
  the garbage collection also merged pages in the tests, so mostly descending indexes need a rebuild.
- There is no online rebuild: set `rebuild: {online: PREFERRED}` or `OFF`, and allow
  `INDEX_REBUILD_OFFLINE`. Queries continue during the rebuild, and changes of the table wait. There
  is no `REORGANIZE`; `maxDop`, `sortInTempdb` and `waitAtLowPriority` are errors.
- gstat can select only tables whose names consist of ASCII letters, digits, `_` and `$`. When a policy
  has another name, or more than 100 tables with indexes, all indexes of the database are read.

Planning needs the system privileges `USE_GSTAT_UTILITY` and `IGNORE_DB_TRIGGERS`; SYSDBA has them. A
rebuild needs the right to alter the table. The connection must be one of the Jaybird driver. Firebird
3.0 is not supported, because the lock timeout and the run lock need 4.0.

Tested on 4.0.2 and 5.0.0.

## Planning

`planMaintenance` writes the `indexes` section of the plan: for each policy the
status, the tables and the issues, and for each index partition the measured
fragmentation, page count and page density, the action (`NONE`, `REORGANIZE`,
`REBUILD`, `EXCLUDED`, `SKIPPED`, `UNSUPPORTED` or `INVALID`), whether a rebuild
is online and resumable, the fallback, the rule that matched and the reasons.
The plan measures every table in one statement for each scan mode.

| Plan status | Meaning |
|---|---|
| `CHANGES` | At least one index needs an operation. |
| `NO_CHANGE` | No index needs an operation. |
| `UNSUPPORTED` | The database has no index maintenance. |
| `VALIDATION_FAILED` | A table is not found or is ambiguous, a table is in two index policies, the settings conflict, the user lacks `VIEW DATABASE STATE` (or `VIEW DATABASE PERFORMANCE STATE` on 2022 and later), or a measurement is not one row per index partition. |

The task fails after writing the plan when a policy is `UNSUPPORTED` or
`VALIDATION_FAILED`, unless `failOnProblems = false`.

## Applying

For each table, `applyMaintenance`:

1. takes the run lock of the table, which partition maintenance and row purge
   share; a table locked by another run is `DEFERRED_CONCURRENT`;
2. checks `ALTER` permission on the table, then measures its indexes again and
   decides again;
3. with `approvedPlanFile`, refuses an operation heavier than the approved one
   (`REBUILD` where `REORGANIZE` was approved, or an index that was not in the
   plan) as `NOT_APPROVED`; a lighter operation runs;
4. records the start, then runs each operation in its own statement with the
   `statementTimeout` of the policy.

`maxDuration` limits the whole apply. No index operation starts after it. A
resumable rebuild gets `MAX_DURATION` from the smaller of the time left and
`statementTimeout`, in whole minutes. A rebuild that reaches it is paused, not
rolled back, and is `DEFERRED_BUDGET`; a later run resumes it.

A paused resumable rebuild that an earlier run of sqlapp recorded is resumed
when the index still needs a rebuild, and aborted otherwise. A paused rebuild
that sqlapp did not start is reported as `EXCLUDED` and left alone. This
includes a rebuild whose run crashed before it recorded the pause. Resume or
abort such a rebuild yourself.

| Status | Fails the task | Meaning |
|---|---|---|
| `APPLIED` | No | The operation ran. |
| `NO_CHANGE` | No | The index needs nothing, or the operation was skipped. |
| `EXCLUDED` | No | The index is not maintained; see the reason. |
| `NOT_ALLOWED` | No | The rebuild is offline and `INDEX_REBUILD_OFFLINE` is not allowed, and there is no fallback. |
| `NOT_APPROVED` | No | The policy or the operation is not in the approved plan. |
| `DEFERRED_CONCURRENT` | No | Another run holds the lock of the table. |
| `DEFERRED_BUDGET` | No | `maxDuration` is used up, or a resumable rebuild was paused. |
| `UNSUPPORTED` | No | The database or the index cannot do what the policy requires. |
| `VALIDATION_FAILED` | Yes | The policy has errors. |
| `NOT_APPLIED` | Yes | A check failed: read-only database, permissions or another database than the approved plan's. |
| `FAILED` | Yes | The statement failed. The other indexes and tables still run. |

## Run records

Index maintenance writes into the run directory of the apply, next to the
records of the other kinds:

```text
maintenance/runs/20261225T030000Z-<run id>/
  run.json                   # the run; its indexes section has every result
  indexes-<object id>.json   # one table: STARTED with the decisions, then the results
```

A record holds the decisions with their measurements, the statements run,
the time each took and the SQLSTATE of a failure. For a paused rebuild it also
holds the start time the server gave it.

## Java and command APIs

`PlanMaintenanceCommand` and `ApplyMaintenanceCommand` run the `indexes`
section; their `getIndexResults()` and `getIndexResult()` return the detailed
results. Below the commands, `IndexMaintenance.plan` plans policies on a
connection, `IndexPlanner.decide` decides for one measured index without
database access, and `IndexApplier.apply` applies, with an `IndexRunRecorder`
of your own if needed. A dialect provides `Dialect.createIndexMaintenanceSupport()`.
