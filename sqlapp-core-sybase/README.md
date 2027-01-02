# SAP ASE dialect enhancement

This module targets SAP ASE Transact-SQL, not SAP IQ or SQL Anywhere.
This batch uses local unit tests, mocked catalogs, Schema XML round trips and
SQL generation. No Docker image was downloaded or started and no external
database was contacted.

See [data type review](DATA_TYPES.md) for corrected type mappings, defaults,
national-character width handling, compatibility impact and regression commands.

## Metadata and recreation

- Source chunks are grouped by catalog, owner and name, preserving whitespace.
  System source is ordered by number, colid2 and colid. Hidden or missing
  requested source fails explicitly. Numbered procedure groups beyond group 1
  require separate extraction and fail explicitly.
- View headers do not require absent information_schema fields. Complete view
  DDL is retained when either text-reading option is enabled.
- Routine, view, trigger and CHECK queries retain object headers with a LEFT
  JOIN when syscomments text is missing. Requested missing/blank source fails
  explicitly instead of silently omitting the object. Routines, views and
  triggers can still be read with both text options disabled.
- CHECK selection also verifies sysobjects type C. ASE 16 trigger status bits
  overlap the CHECK status bit and must not be interpreted alone.
- Triggers use STATEMENT orientation. Event/timing extraction masks comments,
  strings and identifiers and reads the header. Header-only reads do not invent
  timing. The documented tr.deltrig parent-table join is retained.
- Complete routine and trigger definitions survive XML and generate CREATE
  directly. Missing definitions or definitions of the wrong kind fail.
- CHECK chunks are joined before removing enclosing parentheses.
- Foreign keys are read from `sysreferences` with one query for the selected
  tables (`aseForeignKeyConstraints.sql`), no longer through the jTDS metadata
  (`sp_fkeys`): a key keeps its name, which the driver did not report, and the
  read works inside a transaction, where ASE refuses `sp_fkeys`. Update and
  delete rules stay `RESTRICT` and keys stay not deferrable. A key to a table of
  another database names that database, without its owner. Schema XML exported
  before this change has unnamed foreign keys; export it again before comparing.
- Column headers and default/computed source use at most two bulk queries,
  avoiding N+1 queries and multiplication of source chunks by joins.
- DEFAULT expressions are extracted from expressions, DEFAULT clauses and
  CREATE DEFAULT definitions. Computed expressions retain their source.
- Unknown identity seed/increment/current values remain null. NUMERIC/DECIMAL
  precision uses catalog precision rather than storage bytes.
- Numeric precision selection also applies to user-defined types and the
  routine-argument conversion helper. Unknown numeric precision is not replaced
  with storage bytes. Type normalization is independent of the JVM locale.
- Empty CHECK definitions fail explicitly, including empty parentheses.
- UNIQUE constraints use the declarative-constraint status2 bit instead of
  treating every unique index as a constraint. Standalone unique indexes remain
  available through the index reader. Constraint key direction is read with
  index_colorder rather than hardcoded ASC. Both index and constraint queries
  recognize DOL clustered indexes using status2 bit 512, in addition to indid 1.
  These catalog bits are documented in ASE 12.5 and 15.7; live execution remains
  unverified. Retrieval remains set-based with no additional queries.
  Table-header has_clustered_index uses the same DOL-aware condition.
- Column CREATE and ALTER ADD emit native IDENTITY and computed-column
  AS expression MATERIALIZED / NOT MATERIALIZED syntax. Explicit NULL applies
  to ordinary nullable columns. Custom identity start/increment values cannot
  be declared in this syntax and are rejected rather than discarded.
- Missing national-character lengths remain unknown instead of causing an NPE.

Changes stay in sqlapp-core-sybase, add no dependencies and preserve existing
public method signatures and Schema XML formats. Source utility and definition
factory classes are additive. Resolver selection is unchanged. The existing
pre-15 versus 15+ column query boundary is retained: computedcol and status2
remain confined to the modern query. Computed-column generation requires a
server version supporting computed columns; older targets must omit formulas.
This does not establish live compatibility across all supported ASE versions.

## Row purge

SAP ASE 15.7 and later support row purge (`rowPurge` of `planMaintenance` and
`applyMaintenance`) through `SybaseRowPurgeSupport` and
`SybaseMaintenanceSessionSupport`. `TOP` takes only a literal, so a batch limits
its rows with `set rowcount`, without a key. A table with an enabled delete
trigger is refused, because `set rowcount` also limits the statements of the
trigger. The run lock is kept in the JVM, `lockTimeout` is `set lock wait` in
whole seconds, and the row count and lock wait are put back after each table.
The cutoff and filter values are bound as `java.sql` values, as jTDS binds no
`java.time` value. `SybaseRowPurgeTest` passed on 16.0 SP03 with jTDS 1.3.1.
See the [row purge guide](../docs/gradle-plugin/row-purge.md).

## Table statistics

`SqlType.ANALYZE` on a Schema `Table` generates one `UPDATE STATISTICS` statement:

```java
var registry = dialect.createSqlFactoryRegistry();
registry.getOptions().setDecorateSchemaName(true);
var operations = registry.createSqlRequired(table, SqlType.ANALYZE);
```

`SybaseAnalyzeTableFactory.setScope` selects the columns: `LEADING_INDEX_COLUMNS`
(the default, `UPDATE STATISTICS`), `INDEX_COLUMNS` (`UPDATE INDEX STATISTICS`) or
`ALL_COLUMNS` (`UPDATE ALL STATISTICS`). `setSamplePercent` adds
`WITH SAMPLING = n PERCENT` with 1 to 100. Steps, partitions and single indexes are
not exposed. The default gathers column statistics for indexed columns only; use
`ALL_COLUMNS` for a table without indexes. The user needs to own the table or have
the permission for `UPDATE STATISTICS`.

On 2027-01-01 `SybaseAnalyzeTableDockerTest` passed on a server that jTDS reports as
16.3: every scope, sampling, a name with a space and a missing table. Older versions
and missing privileges were not run.

## Table reorganization and identity counters

`SqlType.OPTIMIZE` generates `REORG REBUILD`, which rebuilds the table and its indexes under
an exclusive lock. The database needs the option `select into/bulkcopy/pllsort`; afterwards
dump the database, because the transaction log alone can no longer restore it.
`SybaseOptimizeTableFactory.setMode(Mode.COMPACT)` generates `REORG COMPACT` instead, which
works in short transactions and needs no option, but refuses a table with allpages locking.
ASE refuses `REORG` inside a transaction, so keep auto-commit on.

An identity column goes on after the largest key inserted with `identity_insert`, so nothing
is restarted after a transfer. A higher next value of the source is not applied.

On 2027-01-02 `SybaseTableMaintenanceDockerTest` passed on 16.0 SP03 PL02 with both lock
schemes, both modes, a missing option and a missing table. Older versions were not run.

## Staged row replacement

`targetPreparation: STAGED_REPLACE` and `INCREMENTAL` of a transfer job replace the rows of ASE tables
in one transaction. See the
[scope and limits](../docs/gradle-plugin/direct-transfer.md#sap-ase-staged-row-replacement).

On 2027-01-02 `SybaseAtomicTableReplacementDockerTest` passed on 16.0 SP03 PL02 with jTDS 1.3.1: refused
tables, a rollback after a rejected row, a wait for a writer, an IDENTITY key, and `INCREMENTAL`.

## Index maintenance

The `indexes` section of a maintenance policy rebuilds indexes with `REORG REBUILD`. Tables with
allpages locking, the default of ASE, are not maintained. See the
[scope and limits](../docs/gradle-plugin/index-maintenance.md#sap-ase).

On 2027-01-02 `SybaseIndexMaintenanceDockerTest` passed on 16.0 SP03 PL02: both data-only lock
schemes, a local index on round-robin partitions, a fill factor, a rebuild during an open
transaction, and a login without `sa_role`.

## Slow query report

`reportSlowQueries` and `createSlowQueryReader()` read the ad hoc statements of the statement
cache. See the
[requirements](../docs/gradle-plugin/slow-query-report.md#sap-ase-requirements).

On 2027-01-02 `SybaseSlowQueryDockerTest` passed on 16.0 SP03 PL02: monitoring off, literals
with and without `enable literal autoparam`, truncation, and a login with and without
`mon_role`. Older versions were not run.

## Table, column and routine permissions

The object, column and routine privilege readers return the rows of `sysprotects` for tables
and views, their columns, and procedures and functions. `SqlType.GRANT` generates the
statement that restores a privilege and `SqlType.REVOKE` the one that takes it away:

```java
var registry = dialect.createSqlFactoryRegistry();
for (var privilege : dialect.getCatalogReader().getObjectPrivilegeReader().getAll(connection)) {
    var operations = registry.createSqlRequired(privilege, SqlType.GRANT);
}
```

A privilege in the state `Revoke` is an exception to a grant to `public` or to a group, and
`SqlType.GRANT` generates a `REVOKE` for it. ASE drops the rows of single users when `public`
receives the same privilege, and it stores nothing for a user when `public` already has it.
Keep the order that the readers return and apply object privileges before column privileges.

`GRANTED BY` is added only when the grantor is not the owner of the object. ASE has no `DENY`.
System privileges such as `CREATE TABLE` and grants on system tables are not read. The
condition of a predicated privilege is not read either: from ASE 16 such a privilege has the
specific `PREDICATE` and its generation fails, but on 15.7 it looks like an ordinary grant.

On 2027-01-02 `SybasePrivilegeDockerTest` passed on 16.0 SP03 PL02: every row of
`sysprotects` for the test objects was the same after the objects were created again and the
privileges replayed. `DECRYPT`, predicated privileges and older versions were not run.

## Validation and remaining limits

Tests cover owner identity, chunk boundaries, hidden/missing source, triggers,
CHECK assembly, query counts, catalog version boundaries, unknown identity
values, XML round trips and native CREATE / ALTER ADD output.

Live ASE verification remains necessary for catalog flags and expression text
formats, actual recreation and behavior, permissions and hidden source,
multiple-trigger ordering, charset-dependent national-character lengths,
storage options and older-version compatibility. CREATE does not restore an
identity current value. Computed-column ALTER MODIFY is outside this batch.
Descending-index reading already exists in the active aseIndexes.sql query;
indexes.sql is not the active reader query.

## Specification references

- [CREATE TABLE, identity and computed columns](https://infocenter.sybase.com/help/topic/com.sybase.infocenter.dc36272.1550/html/commands/X80969.htm)
- [syscomments](https://help.sap.com/docs/SAP_ASE/ad4a1ddf1bf34768841bd09d1eddf434/ab9015dfbc2b1014b72df036ad600ead.html?version=16.1.0.2)
- [syscolumns flags](https://infocenter.sybase.com/help/topic/com.sybase.infocenter.dc36274.1600/doc/html/san1393052467836.html)
- [Statement triggers](https://help.sap.com/docs/SAP_ASE/4c45f8d627434bb19e10dd0abbb757b0/a680e6f7bc2b1014a28be1c1cd973be4.html?version=16.0.0.0)
- [DEFAULT source representations](https://userapps.support.sap.com/sap/support/knowledge/en/2890715)
- [systypes storage length and numeric precision](https://infocenter.sybase.com/help/topic/com.sybase.infocenter.dc36274.1570/html/tables/X37714.htm)
- [ASE 12.5 sysindexes status bits](https://infocenter-archive.sybase.com/help/topic/com.sybase.dc36271_36272_36273_36274_1250/html/refman/X22611.htm)
- [ASE 15.7 sysindexes status bits](https://infocenter.sybase.com/help/topic/com.sybase.infocenter.dc36274.1570/html/tables/X22611.htm)
- [ASE 16 sysconstraints and overlapping trigger flags](https://help.sap.com/docs/SAP_ASE/ba2e4785b61c4e3a9373e1671750b34d/ab907056bc2b1014ad3d868ac1c31ecf.html)
