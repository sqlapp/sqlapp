# Db2 for i 7.4, 7.5 and 7.6 (experimental)

This separate Gradle/Maven artifact depends on `sqlapp-core-db2`, following the
PostgreSQL/MySQL derivative dialect pattern. No `sqlapp-core-db2-common` artifact
is required. The existing DB2 artifact remains the LUW entry point. Basic type
registrations and SQL builders are reused; bulk row mapping is shared in its
`common` package. The product-specific catalog SQL lives in this module.

## Use

Add `dev.sqlapp:sqlapp-core-db2-i` with the same version as the other sqlapp
artifacts. JDBC connections are resolved automatically using product metadata;
DRDA product-version prefixes DSN (z/OS) and QSQ (IBM i) distinguish ambiguous
`DB2` names. Offline, use the explicit product name and supported version:

```java
Dialect dialect = DialectResolver.getInstance().getDialect("Db2 for i", 7, 5);
CatalogReader reader = dialect.getCatalogReader();
SchemaReader schemas = reader.getSchemaReader();
schemas.setSchemaName("APP");
List<Schema> model = schemas.getAllFull(connection);
List<SqlOperation> ddl = dialect.createSqlFactoryRegistry().createSql(table, SqlType.CREATE);
```

The concrete entry points are `Db2I74`, `Db2I75` and `Db2I76`; the resolver
selects one from the JDBC version. All three share the 7.5 catalog SQL. 7.4
lacks the native BOOLEAN type introduced in 7.5; other releases are rejected
rather than mapped speculatively. No JDBC
driver is bundled. Supply the appropriate driver and connection credentials.

## Initial coverage

- Schema/table names and basic table/column remarks from `QSYS2` catalogs.
- Ordered columns, common Db2 scalar types, nullability and ordinary defaults.
- Identity generation mode and exact sequence start/increment/bounds/cache/order.
- Ordered primary/unique keys and composite foreign keys, including cross-schema
  references and delete/update rules supported by the product.
- Basic modeled CREATE TABLE, primary/unique/foreign-key DDL through the shared
  Schema model and SQL factories. LUW staging snapshot providers are excluded.
- Six queries for a nonempty table-reader request: tables, columns, indexes,
  checks, unique keys and foreign keys. No per-table/column/key SELECTs. Full
  catalog traversal can issue these queries once per selected schema.

## Additional catalog coverage

| Category | Read representation | CREATE support |
| --- | --- | --- |
| Views | Ordered columns plus query body (IBM i) or complete `STATEMENT` DDL (z/OS) | Reuses the Db2 view factory, including column aliases, CHECK OPTION and stored creation context |
| Checks | Predicate text and enabled state | Shared check constraint factory and table CREATE; disabled constraints are rejected by table CREATE |
| Indexes | Ordered ASC/DESC column or expression keys, uniqueness and index schema, plus the options listed below | CREATE INDEX after table creation, including a different index schema |
| Sequences | Exact start, increment, minimum, maximum, cache, cycle and order | IBM i native types; z/OS requires an explicitly resolved type as described below |

A view request uses two bulk queries (definitions and columns). A sequence request
uses one bulk query. Indexes and checks add one bulk query each to table loading.
No added reader executes an additional SELECT per object.

View and check text that is NULL/blank is rejected rather than emitted as empty
DDL. In IBM i this detects catalog definitions too long for VIEW_DEFINITION or
CHECK_CLAUSE. z/OS 13 uses SYSVIEWS.STATEMENT, not the obsolete TEXT/SEQNO fields;
a stored ALTER statement cannot be treated as a complete CREATE and is rejected.
IBM warns that this stored statement may not reflect every subsequent dependent
object change; verification against a real database remains necessary.

Ordinary and extended indexes are supported as described in the extended
indexes section below; incomplete key lists, random ordering, encoded-vector
and other special uniqueness semantics fail. z/OS constraint-backed and
implicitly generated indexes are excluded from standalone index creation;
primary/unique constraints remain represented separately. Physical index
storage options are not recreated. IBM i catalog views here cover SQL-created
indexes, not DDS logical files.

For z/OS, SYSSEQUENCES exposes an internal DATATYPEID instead of a documented
built-in type name. The reader preserves it in `specifics["DB2_HOST_DATATYPE_ID"]`
and leaves the Schema sequence data type unresolved. It does not guess the type
from precision, because DECIMAL(5,0) and SMALLINT would be ambiguous. CREATE SEQUENCE
requires the caller to supply the actual type (and decimal precision when needed)
from an authoritative source; until then it fails explicitly. Identity sequences
and sequence aliases are excluded from this standalone sequence reader. Sequence
runtime position is not restored from cached allocation values. IBM i distinct
sequence types remain unsupported.

## Routines, triggers and explicit privileges

Procedures and functions use one bulk query per category. IBM i joins SYSPARMS
in that query, retaining overload identity, argument direction, scalar returns
and table return columns. z/OS native SQL routines retain the complete CREATE
from SYSROUTINES.TEXT; their embedded signatures are not duplicated as arguments.
External implementations are inventoried with available execution attributes.

Triggers use one bulk query, retaining target schema, events, timing, orientation
and available transition references. Active z/OS triggers retain complete CREATE.
IBM i routine and trigger bodies are stored as `statement`, with
`specifics["DB2_HOST_REQUIRES_DEFINITION"]` explaining incomplete recreation.
CREATE for all host routines/triggers requires an authoritative complete CREATE
in `definition`; a body alone cannot preserve execution options or external
implementations. Disabled triggers require a separate restoration plan and are
rejected by CREATE. Stored catalog statements can become stale after changes;
this implementation does not repair or infer missing options.

On PUB400 IBM i 7.5, the external suite verifies INOUT/OUT procedure parameters,
scalar and table-function signatures, overloaded functions and execution after
Schema XML/complete-definition recreation. The complete definitions in these
tests are supplied from the authoritative fixture CREATE statements, not inferred
from the catalog body. This does not establish automatic full-DDL extraction.
TIMESTAMP argument and return precision comes from SYSPARMS.DATETIME_PRECISION,
not CHARACTER_MAXIMUM_LENGTH (which is 32 for TIMESTAMP(12)). The external test
checks that all twelve fractional digits survive function execution.

Explicit table/sequence/type privileges share one bulk query; column privileges use
one separate bulk query. Table GRANT/REVOKE
and column UPDATE/REFERENCES preserve identifier quoting and known grant options.
z/OS role grantees are distinguished from authorization IDs; package grantees
are retained but cannot be replayed. z/OS column grantability is not exposed by
SYSCOLAUTH and is marked `DB2_HOST_GRANTABILITY_UNKNOWN`; SQL generation requires
explicit resolution. IBM i authorization-list rows also require explicit
resolution. Grantor metadata is retained where exposed, but generated SQL uses
the executing principal and does not impersonate the original grantor. Effective
rights from groups, ownership, special authorities or authorization lists are
not inferred. These readers do not cover every object/system privilege.

The shared Schema XML writer now preserves `hierarchy=false` for object privileges.
The legacy default for XML without that attribute remains unchanged.

## Schema privileges

Full catalog loading automatically includes schema privileges in
`Catalog.schemaPrivileges`, using one bulk QSYS2.SYSSCHEMAAUTH query independent of
schema count. CREATEIN and USAGE retain known grant options; *PUBLIC becomes PUBLIC
and reserved GRANTOR remains null. ALTERIN, DROPIN and LUW-only schema authorities
are not enabled. For a schema-privilege-only request:

```java
var metadata = (AbstractDb2HostCatalogReader) dialect.getCatalogReader();
var privileges = metadata.getSchemaPrivilegeReader();
privileges.setSchemaName("APP"); // optional; omit to read all visible grants
List<SchemaPrivilege> grants = privileges.getAllFull(connection);
```

The existing ParametersContext overload also supports a set of schema names.
GRANT/REVOKE use ON SCHEMA with quoted identifiers; schema REVOKE does not append
RESTRICT. XML, clone and Catalog CREATE retain schema grants. Authorization-list
rows and unknown grantability require explicit resolution before SQL generation.
No group/special-authority or effective-permission expansion is performed.
SYSSCHEMAAUTH visibility depends on the connection's schema authorization or
QIBM_LIST_ALL_OBJS_SQL function usage authority; missing rows do not establish
that no permissions exist. The host reader getter is additive and does not change
the existing reader API or configuration.

## Type privileges

The object privilege reader includes ALTER and USAGE on user-defined types from
QSYS2.SYSUDTAUTH in the same bulk query as table and sequence privileges. Existing
schema/name filters apply to all branches. *PUBLIC becomes PUBLIC; known
IS_GRANTABLE values determine WITH GRANT OPTION, and reserved GRANTOR remains null.

The native schema/name stays in `ObjectPrivilege`, object kind TYPE in
`specifics["DB2_HOST_OBJECT_KIND"]`, and logical identity `TYPE:<object-name>` in
`specificName`. Same-named table, sequence and type grants remain distinct through
XML, clone and collection lookup. Catalog CREATE emits type grants too.
GRANT/REVOKE use ON TYPE and REVOKE emits RESTRICT. Only ALTER and USAGE are
supported; no additional routine privileges are synthesized from type grants.

Authorization-list rows and unknown grantability remain available for inspection
but require explicit resolution before SQL generation. Group profiles, special
authorities and effective permissions are not inferred. Generated grants use the
executing principal and do not reconstruct original grantor chains.

## Sequence privileges

`reader.getObjectPrivilegeReader().getAllFull(connection)` includes explicit
ALTER and USAGE grants from QSYS2.SYSSEQUENCEAUTH in the same bulk query as table/type
grants. Schema and object-name filters apply to both branches. *PUBLIC becomes
PUBLIC, known IS_GRANTABLE values determine WITH GRANT OPTION, and the reserved
GRANTOR column remains null. Authorization-list and unknown-grantability rows are
retained but require explicit resolution before SQL generation.

The shared `ObjectPrivilege` model keeps the native schema/object name.
`specifics["DB2_HOST_OBJECT_KIND"]` identifies SEQUENCE; its logical `specificName`
is `SEQUENCE:<object-name>` so same-named table and sequence grants remain distinct
through XML, clone and collection lookup. This is a sqlapp identity, not a native
sequence-specific name. Untagged legacy table grants remain supported; removing
the tag from a scoped grant cannot silently turn it into a table grant.

GRANT/REVOKE use ON SEQUENCE; REVOKE emits RESTRICT. Catalog CREATE includes its
object grants after creating schema objects. SQL generation uses the executing
principal and does not recreate authorization lists, group membership, special
authorities or effective permissions. No external database is used by unit tests.

## Routine privileges

`reader.getRoutinePrivilegeReader().getAllFull(connection)` reads SYSROUTINEAUTH
with one bulk join to SYSROUTINES to distinguish functions and procedures.
`RoutinePrivilege` retains specific schema/name, ordinary name, grantee and grant
option. Overloaded routines remain separate through XML and clone. Optional
`schemaName` and `objectName` filters use the existing ParametersContext overload.

GRANT/REVOKE supports EXECUTE and ALTER on SPECIFIC FUNCTION or SPECIFIC PROCEDURE.
PUBLIC is normalized from *PUBLIC, and REVOKE emits RESTRICT. Authorization-list
rows, unknown grantability and unresolved routine kinds remain in the model but
require explicit resolution before SQL generation. SYSROUTINEAUTH.GRANTOR is
reserved and remains null. The executing principal issues generated grants;
effective rights from group profiles and special authority are not inferred.

The shared RoutinePrivilege XML writer now preserves explicit `hierarchy=false`
and a specific name equal to the ordinary name. Legacy XML without a hierarchy
attribute keeps its existing default; no public API or configuration is changed.

## Table and member aliases

`reader.getSchemaReader().getSynonymReader()` reads aliases from QSYS2.SYSTABLES
with one bulk query. The shared `Synonym` model retains the direct target schema
and name. `dbLinkName` holds a remote relational database name; a catalog matching
CURRENT SERVER or *LOCAL is normalized to a local target. The original catalog
name remains in `specifics["DB2_HOST_BASE_CATALOG"]`. No per-alias BASE_TABLE
function call or target resolution is performed, including for undefined targets.

CREATE/DROP use IBM i ALIAS syntax. A named file member or partition is retained
in `specifics["DB2_HOST_MEMBER_NAME"]` and rendered with the target. The catalog
default *FIRST is recreated by omitting the member clause. *LAST is retained but
modeled CREATE rejects it because support depends on the installed PTF level.
Remote aliases combined with explicit members also require an authoritative
complete CREATE ALIAS in `definition`. XML preserves these distinctions. This
does not recreate underlying DDS files, members or relational database directory
entries. IBM i sequence/module aliases are not enabled by this implementation.

## User-defined data types

`reader.getSchemaReader().getDomainReader()` reads QSYS2.SYSTYPES with one bulk
query, excluding built-in types. As in the LUW dialect, the shared `Domain` model
represents DISTINCT and ordinary array types. Source schema/name, semantic
precision/scale, string length, datetime precision, CCSID, normalization, allocated length, type
rules and exact cardinality are retained. Storage length is preserved separately
from decimal precision and datetime precision. Native attributes use
`specifics["DB2_HOST_..."]` and survive XML.
The native source schemas QSYS2 (observed on IBM i 7.5) and SYSIBM are recognized
without losing the original schema in specifics. This applies to IBM i 7.4–7.6;
the z/OS source-schema rules remain unchanged.

Modeled CREATE supports numeric, CHAR, VARCHAR, GRAPHIC, VARGRAPHIC, BINARY,
and VARBINARY DISTINCT types with explicit STRONG or WEAK TYPE RULES, and
ordinary arrays with the same built-in element types. DATE, TIME, and TIMESTAMP are also supported as
DISTINCT sources and ordinary array elements. TIMESTAMP requires the catalog
fractional-second precision (0 through 12). Newly read TIMESTAMP domains store
that precision in `length`, with `DB2_HOST_LENGTH_UNIT=FRACTIONAL_SECOND_DIGITS`.
Editing this model value changes generated DDL and survives XML. Legacy XML
without the unit marker retains its catalog-based precision behavior.
DECFLOAT DISTINCT types and ordinary arrays use the catalog storage length
of 8 or 16 bytes to recreate precision 16 or 34, respectively.
New metadata stores the precision in model `length`, marked with
`DB2_HOST_LENGTH_UNIT=DECIMAL_DIGITS`; editing it to 16 or 34 survives XML
serialization and changes generated DDL. Snapshots without the marker retain
their catalog storage-length interpretation.
LOB source lengths also survive model edits and XML serialization. DBCLOB maps
to NCLOB; older CLOB representations remain accepted for DDL. Unsupported scale
attributes and lengths on BOOLEAN or ROWID are rejected instead of ignored.
FLOAT sources use the catalog storage length of 4 or 8 bytes to recreate
REAL or DOUBLE, respectively.
Native BOOLEAN, introduced in IBM i 7.5, is mapped to the shared BOOLEAN type
and supported for DISTINCT sources and ordinary array elements.
ROWID DISTINCT types use the shared ROWID model and recreate the native source
without a length parameter. ROWID array definitions are rejected.
DATALINK DISTINCT types retain the shared DATALINK representation and recreate
the catalog maximum length (1 through 32717 bytes) and CCSID. Positive allocation
metadata requires a complete definition. DATALINK array definitions are rejected.
XML ordinary arrays recreate the catalog CCSID and UTF-8/UTF-16 normalization
without a length parameter. They accept only absent or zero allocation.
XML DISTINCT types additionally recreate an explicit catalog allocation and
STRONG or WEAK TYPE RULES. Missing allocation metadata requires a complete definition.
Ordinary arrays also support BLOB and CLOB up to 1048576 bytes and DBCLOB up
to 524288 double-byte characters. Character LOBs use the catalog CCSID and,
for UTF-8 or UTF-16, the normalization flag. LOB arrays accept only absent or
zero allocation.
LOB DISTINCT types support BLOB and CLOB up to 2147483647 bytes and DBCLOB up
to 1073741823 double-byte characters. They require an explicit catalog allocated
length, including 0 for no allocation. Character LOBs also require CCSID and,
for UTF-8 or UTF-16, normalization metadata.
Character and graphic sources require an explicit
CCSID and a normalization flag for UTF-8 or UTF-16. VARCHAR, VARGRAPHIC, and
VARBINARY DISTINCT types require a catalog allocated length (0 means no
ALLOCATE clause). VARCHAR, VARGRAPHIC, and VARBINARY arrays accept an absent
or zero allocation and emit no ALLOCATE clause. Graphic lengths and VARGRAPHIC allocation count double-byte
characters. Older XML without this metadata can be refreshed from the catalog or
supplied with a complete CREATE TYPE definition. DROP uses TYPE with RESTRICT.
Graphic sources with CCSID 65535 and unsupported attributes require
an authoritative complete CREATE TYPE in `definition`. Missing or excessive
array bounds cannot silently become unbounded arrays. Generated cast-function
ownership and IBM i system object names are not recreated. Type grants are handled
by the object privilege reader above.

Table/view DISTINCT columns retain a schema-qualified `Column.domain` reference
from SYSCOLUMNS.USER_DEFINED_TYPE_SCHEMA/NAME. This includes weak types even when
DATA_TYPE reports a built-in base type. CREATE TABLE quotes each identifier and
does not repeat the source type's length or scale. XML and clone retain the
reference. Table/view loading remains six/two bulk queries without a separate
type lookup. Create the referenced type before the table. Array columns, identity
on a DISTINCT column, per-column type sizing and unresolved identities are
rejected. Native default SQL is preserved as opaque text and is not rewritten
when referenced objects are renamed.

## Extended indexes, physical attributes, temporal tables and access control

These additions keep the bulk-query design: tables still load in six queries
(partitions and temporal state are joined into the table query), and a full
schema read adds one mask query and one row-permission query per schema.
Each attribute is stored in the shared Schema model where one exists
(`Index.where`, `Index.includedColumns`, `ReferenceColumn.statement`,
`Table.partitioning`, `Table.temporalPeriods`, `Table.systemVersioning`,
`Schema.masks`) and otherwise in documented specifics
(`Db2HostIndexes`, `Db2HostTables`). All of it survives XML and clone.
Catalog values that cannot be represented fail instead of being dropped.

| Area | Db2 for z/OS 12/13 | Db2 for i 7.4/7.5/7.6 |
| --- | --- | --- |
| Index keys | Expression keys from SYSKEYTARGETS.DERIVED_FROM | Expression keys from SYSKEYS.KEY_EXPRESSION |
| Index options | INCLUDE (unique indexes), CLUSTER, PARTITIONED, UNIQUE WHERE NOT NULL | Sparse `WHERE`, PARTITIONED / NOT PARTITIONED, UNIQUE WHERE NOT NULL |
| Placement | `IN db.ts` for an explicit table space, `IN DATABASE db` for an implicit one | `FOR SYSTEM NAME` when the system name differs |
| Encoding | Table `CCSID EBCDIC/ASCII/UNICODE`; column `FOR BIT/SBCS/MIXED DATA` | Column `CCSID n`; CCSID 65535 becomes `FOR BIT DATA` |
| Partitioning | Table-controlled RANGE (`PARTITION n ENDING AT (...)`) | RANGE (`STARTING FROM ... ENDING AT ...`) and `HASH ... INTO n PARTITIONS` |
| Temporal | SYSTEM_TIME and BUSINESS_TIME periods, history tables (TYPE H), versioning incl. ON DELETE ADD EXTRA ROW, BUSINESS_TIME WITHOUT OVERLAPS keys and unique indexes | SYSTEM_TIME period and versioning from SYSPERIODS |
| Table options | APPEND YES, VOLATILE, DATA CAPTURE CHANGES, AUDIT CHANGES/ALL, VALIDPROC | — |
| Archiving | Archive tables (TYPE R) and `ALTER TABLE ... ENABLE ARCHIVE USE ...` | — |
| Generated columns | ROW BEGIN/END, TRANSACTION START ID, ROW CHANGE TIMESTAMP, IMPLICITLY HIDDEN | Same |
| Access control | Column masks, explicit row permissions, ACTIVATE ROW/COLUMN ACCESS CONTROL | Same |

Index recreation appends COMMENT ON INDEX when remarks are present, including
when the index is created as part of a table. The index owner schema, embedded
quotes and trailing comment spaces are preserved. This corrects comment loss
on IBM i 7.4–7.6 and Db2 for z/OS 12/13.

DDL notes:

- Table CREATE emits `PERIOD` clauses before the keys, and separate
  `ALTER TABLE ... ADD VERSIONING USE HISTORY TABLE ...` and
  `ALTER TABLE ... ENABLE ARCHIVE USE ...` statements. Schema CREATE moves
  these ALTERs after all tables, so history and archive tables exist first.
- BUSINESS_TIME WITHOUT OVERLAPS is stored as
  `specifics["DB2_HOST_BUSINESS_TIME_WITHOUT_OVERLAPS"]` on the key or index;
  the period columns are not repeated in its column list.
- Schema CREATE emits masks after the other objects, then row permissions,
  then ACTIVATE statements, so a table is never activated before its rules
  exist. Implicit default permissions are not read; activation recreates them.
  Masks are created without OR REPLACE because z/OS does not accept it.
- z/OS table spaces and databases are referenced, not created. Implicitly
  created ones are omitted so Db2 creates them again.
- Platform-specific attributes are validated against the target dialect: for
  example `INCLUDE`/`CLUSTER`/BUSINESS_TIME on IBM i, or a sparse index, a
  column CCSID or HASH partitioning on z/OS, fail explicitly.

Behavior changes for existing users:

- Host TIMESTAMP precision is now read from SYSCOLUMNS.SCALE (z/OS) and
  SYSCOLUMNS.DATETIME_PRECISION (IBM i). It was previously taken from the
  storage length, which produced invalid precisions such as `TIMESTAMP(10)`.
- z/OS table reads include history and archive tables (SYSTABLES.TYPE H
  and R); schema discovery includes schemas that contain them.
- z/OS tables with an edit procedure (EDITPROC) now fail explicitly. They were
  previously read without it, which silently dropped the procedure.
- Tables with row-begin/end, transaction-start-ID or row change timestamp
  columns, z/OS FOR BIT DATA columns and IBM i explicit CCSIDs used to fail or
  lose these attributes; they are now read and recreated.

Not covered, or verified only by unit tests:

- z/OS `LIMITKEY` and IBM i `LOWVALUE`/`HIGHVALUE` are replayed verbatim as
  partition bounds. Their external format has not been checked against a
  server for every key type.
- IBM i partitioning is read from the statistical views SYSTABLESTAT and
  SYSPARTITIONSTAT, joined only when SYSTABLES.PARTITION_TABLE is not `NO`.
  These views can be slow on large partitioned tables. The PARTITIONING_KEYS
  list must name existing columns. Distributed (DB2 Multisystem) tables fail.
- IBM i IS_SPANNING_INDEX is mapped from `YES`/`NO`; any other value fails.
- z/OS EXCLUDE NULL KEYS, PADDED, COMPRESS, buffer pools and storage groups
  are not recreated. Db2 does not expose EXCLUDE NULL KEYS in SYSINDEXES, so
  it cannot be detected.
- z/OS EDITPROC fails because WITH/WITHOUT ROW ATTRIBUTES cannot be
  determined from the catalog columns read here.
- z/OS inclusive BUSINESS_TIME ends (key period role `I`) and row-begin/end
  columns outside a SYSTEM_TIME period fail.
- IBM i record format names (RCDFMT) are not available from the SQL catalog
  views used here and are not recreated. IBM i versioning that is defined but
  not established (VERSIONING_STATUS `D`) fails.
- Index-controlled partitioning (z/OS legacy) fails explicitly.

## Materialized query tables, sequence values, schema diff and global variables

- Materialized query tables (SYSTABLES.TABLE_TYPE `M`) are read as `MaterializedView`
  with their columns and indexes. Only the query is stored in the catalog, so
  the statement is rebuilt as
  `CREATE TABLE name (columns) AS (query) DATA INITIALLY DEFERRED REFRESH DEFERRED
  ENABLE|DISABLE QUERY OPTIMIZATION MAINTAINED BY USER`. Other refresh or
  maintenance modes fail. The MQT isolation level is kept in specifics but is
  not emitted.
- `SqlType.SEQUENCE_NEXT_VALUES` produces a recursive common table expression
  over SYSIBM.SYSDUMMY1 that returns `NEXT VALUE FOR` the sequence n times.
- Diff (`ALTER`/`DROP`) support: added/removed objects use the registered
  CREATE/DROP factories. Table changes cover `RENAME TABLE`, `ADD COLUMN`,
  `DROP COLUMN ... RESTRICT`, widening `SET DATA TYPE`, `SET/DROP DEFAULT`,
  `SET/DROP NOT NULL`, comments, indexes and constraints. Column renames fail
  because IBM i has no `RENAME COLUMN`. Sequences are altered in place
  (INCREMENT, MIN/MAX, CYCLE, CACHE, ORDER); a changed START value fails. Index
  structure changes drop and recreate the index. Masks are enabled/disabled in
  place. Views, MQTs, triggers, types, aliases and global variables accept
  only comment changes; anything else fails with an explicit-plan error.
  Routine ALTER/DROP is not registered.
- Global variables (QSYS2.SYSVARIABLES) are read as `Constant` with
  `DB2_OBJECT_TYPE=VARIABLE`, the type in `DB2_HOST_VARIABLE_*` specifics and
  the default expression in `statement`. CREATE emits
  `CREATE VARIABLE name type [CCSID n] [DEFAULT (expression) | DEFAULT NULL]`
  plus `COMMENT ON VARIABLE`; DROP emits `DROP VARIABLE name`. Timestamp
  precision comes from DATETIME_PRECISION. Variables whose READONLY value is
  not `N` fail. A complete `CREATE VARIABLE` in `definition` is replayed
  verbatim.

## JDBC batch and single-row MERGE

`BulkInsertResolver.execute` uses the portable JDBC batch executor with the
default AUTO insert method. An explicit JDBC_BATCH request uses the same path;
NATIVE is rejected because no native IBM i bulk provider is registered. The LUW
JCC provider is not selected for IBM i. A separate IBM i provider implements
[staging bulk upsert](#staging-bulk-upsert); the SQL Factory also generates
single-row MERGE.

On PUB400 IBM i 7.5 with jt400 21.0.7, the 2027-01-01 external tests verify:

- Batch splitting with a final partial batch and accurate affected-row counts.
- Quoted table/column names, Japanese text, NULL versus empty strings, decimal,
  BOOLEAN, native VARBINARY and LocalDate/LocalTime/LocalDateTime binding.
- Generated-by-default IDENTITY values and explicit identity input with
  keepIdentity enabled.
- Caller-owned transactions on journaled tables: rollback of successful batches,
  commit visible from another connection, surfaced duplicate-key failure and
  rollback of a preceding successful batch without losing previously committed rows.
- Generated MERGE insert/update, typed NULLs and binary data, key-only rows with
  no matched UPDATE, and rejection of overlong text without inserting a truncated row.
- Execution of the COUNT_BIG wrapper generated by CountSqlConverter.

The portable batch executor leaves transaction ownership with the caller; it
does not start, commit or roll back the caller's transaction. Vendor bulk flags,
including useTransaction, are not supported by this executor. The transaction
test explicitly journals only its own tables. This is correctness evidence for
the tested paths, not a throughput benchmark, concurrent-writer test or evidence
for staged bulk upsert, bulk migration recovery or generated-key capture APIs.

## Staging bulk upsert

Db2 for i 7.4–7.6 has an IBM i-only BulkUpsertProvider. It reuses the shared
source/key validation, JDBC loading, Db2 MERGE and transaction/cleanup lifecycle.
The staging table is declared in SESSION using a projection of the target table
with no data and ON COMMIT PRESERVE ROWS. Target constraints are enforced by
MERGE, rather than copied onto staging. No LUW tablespace or NOT LOGGED clause
is used, and z/OS registration is unchanged.

Use a journaled target table and explicitly select a transactional isolation
level, for example READ_COMMITTED, before calling:

```java
long affected = BulkUpsertResolver.execute(connection, table, BulkUpsertOption.defaults());
```

The primary key supplies the default match columns. NC / TRANSACTION_NONE is
rejected before changing autocommit or declaring staging. The provider does not
change isolation, start journaling or change job settings. With the default
useTransaction option and autocommit enabled, the shared executor owns the
transaction and restores autocommit after completion. An existing caller-owned
transaction is neither committed nor rolled back by the executor; the caller
must handle errors and finish that transaction. Cleanup drops only its own
successfully declared stage; an existing stage of the same name is not replaced.

The 2027-01-02 opt-in test on PUB400 IBM i 7.5 with jt400 21.0.7 covers typed
insert/update, quoted identifiers, Unicode/trailing spaces, decimals, BOOLEAN,
binary and NULL values, caller rollback including work preceding the call,
duplicate source rejection, target CHECK failure with rollback, stage cleanup,
and key-only MERGE. Explicit GENERATED BY DEFAULT identity keys require
keepIdentity; automatic key-counter synchronization remains unimplemented.
7.4/7.6 have unit tests only. Concurrent writers, trigger/temporal targets, LOBs,
phased loading with intermediate commits and bulk migration recovery have not
been verified by this test. This is correctness evidence, not a throughput claim.

Run against an authorized schema using the external-test environment below:

```powershell
.\gradlew.bat :sqlapp-core-db2-i:db2IBulkUpsertExternalTest
```

This task requires SQLAPP_DB2_I_ALLOW_DESTRUCTIVE_TESTS=true. It creates and
removes only its uniquely named test tables, journal and journal receiver in
the supplied schema, plus connection-local SESSION staging tables.

## Row purge

Row purge uses the shared RowPurgeMaintenance planner and RowPurgeApplier with
the IBM i inspector and native DELETE/FETCH FIRST batch strategy. The inspector
reads system-period metadata with a bulk join to QSYS2.SYSPERIODS, keeping four
catalog queries per group of at most 300 tables. It refuses system-period and
distributed tables and reports incoming foreign keys and DELETE triggers.

The external regression suite exercises plan counts, approval, deletion caps,
rollback, the exclusive expiry boundary, NULLs and structured filters. It also
checks the default refusal of referenced tables and refusal after a policy or
required-index change. It uses journaled ordinary SQL tables and explicitly sets
READ_COMMITTED. Lock contention, timeout enforcement, temporal and partitioned
tables, cascades and DELETE-trigger effects are not covered by this suite. The
cooperative run lock excludes only runs of the same JVM.

These three Java plan/apply cases passed on PUB400 IBM i 7.5 with jt400 21.0.7
on 2027-01-01, including four inspector queries for two tables. The inspector's
period lookup uses a join because IBM i 7.5 rejects EXISTS inside the earlier
CASE expression. Command/YAML file handling and persistent run-record files are
outside these Java API tests.

Run just these cases against an authorized schema using the environment below:

```powershell
.\gradlew.bat :sqlapp-core-db2-i:db2IExternalTest --tests '*Db2IRowPurgeExternalTest'
```

## Limits and verification

The opt-in external suite was run on PUB400, IBM i 7.5, with Java 25 and IBM
Toolbox jt400 21.0.7 on 2026-12-31. It verifies JDBC dialect resolution,
table/column/key/check/index metadata, Schema XML and generated-DDL recreation,
CHAR/VARCHAR, GRAPHIC/VARGRAPHIC, decimal, BOOLEAN, native binary strings,
DATE/TIME/TIMESTAMP, identity generation, defaults and nulls,
foreign keys with SET NULL, views with LOCAL CHECK OPTION and sequence recreation.
SQL procedure and scalar/table-function metadata and complete-definition replay
are also verified, including TIMESTAMP(12) overloads and INOUT/OUT parameters.
JDBC batch and single-row MERGE were additionally verified on 2027-01-01 as
described above. IBM i 7.4 and 7.6, triggers, advanced storage/security features,
bulk migration recovery and advanced row-purge scenarios remain unverified on a server.
The basic row-purge Java plan/apply paths above were verified on 2027-01-01.
On the same date, three additional cases verified DECIMAL(12,3) and TIMESTAMP(12)
DISTINCT types, INTEGER ARRAY[4], a column using a DISTINCT type, local table
aliases, and global variables with expression defaults, CCSID 1208 and
TIMESTAMP(12). Each object passes through Schema XML and generated-DDL
recreation; the recreated column, aliases and variables are used in SQL.
Each reader fetches its selected types, aliases or variables in one query.
Alias-to-alias creation was rejected by IBM i with SQL0513; local aliases in
this suite refer directly to the base table. Other type families, remote/member
aliases and global-variable security contexts remain unverified on a server.

Two further cases on PUB400 IBM i 7.5 with jt400 21.0.7 on 2027-01-01 verify
mixed-case quoted table/column/index names, descending expression keys,
nonalphabetical composite key order, sparse predicates, UNIQUE WHERE NOT NULL,
and index comments with quotes and trailing spaces. Metadata, Schema XML,
generated table/index DDL and a second catalog read retain the attributes;
INSERT verifies multiple NULL keys and rejection of duplicate non-NULL keys.
Hidden row-change timestamp columns retain ALWAYS/BY DEFAULT generation through
XML/DDL recreation, remain absent from SELECT *, and generate newer timestamps
on UPDATE. BY DEFAULT also accepts an explicitly supplied timestamp.
Full metadata uses six queries for the selected table set, including two tables
in the generated-column case. Partitioned indexes and generated auditing
expressions remain unverified on a server.

Two temporal-history cases on the same server/date verify SYSTEM_TIME periods,
hidden TIMESTAMP(12) ROW BEGIN/END and TRANSACTION START ID columns, history-table
identity and ON DELETE ADD EXTRA ROW both enabled and omitted. Both tables are
read in six queries, passed through Schema XML, dropped and recreated from
schema-generated DDL. ADD VERSIONING follows both CREATE TABLE operations even
when the temporal table precedes its history table in the model. After recreation,
UPDATE and DELETE preserve history, FOR SYSTEM_TIME FROM ... TO queries return
the prior version, and the optional extra deleted row has equal period endpoints.
These tests use explicitly journaled tables with READ_COMMITTED. Unjournaled
operation, other isolation levels, native I/O, cross-schema pairs and temporal
migration/recovery scenarios are not verified.

Unit tests also cover
mocked catalog conversion, query counts and generated SQL; those checks alone
are not real-engine evidence.

The IBM i column catalog reports nullability as Y/N. The reader preserves these
values so nullable columns remain nullable after generated-DDL recreation.
The native VARG catalog spelling is recognized as VARGRAPHIC rather than OTHER.

This is a logical-table baseline with the selected physical, temporal and
security attributes listed above; it is not a full-fidelity database backup or
migration implementation. Storage options (buffer pools, storage groups,
compression), table space creation, DDS file attributes, encoded-vector
indexes and unlisted privilege categories remain outside coverage. Routine/trigger recreation has the limits above. Unrepresented physical attributes cannot be recreated.
Schema discovery on z/OS lists schemas containing ordinary, history or archive tables, views, user
sequences, active user routines, triggers, aliases, legacy synonyms or types. IBM i uses
SQL naming and ordinary SQL tables; DDS physical/logical file recreation is not supported.

Unsupported generated columns and unresolved referenced keys fail explicitly.
Non-enforced/disabled constraints and physical options that are not modeled
are rejected by the CREATE path. Unsupported types and versions fail explicitly. Advanced
metadata categories have no reader in this initial implementation; do not interpret
their absence as proof that no such objects exist on the server.

No external database is accessed by the unit tests or the default Gradle test task.

## Opt-in server tests

Run the external suite only against an explicitly authorized existing test schema.
It creates unique temporary test objects, writes fixture rows and drops only
objects successfully created by that run, including when an assertion fails.
The foreign-key write, row-purge and temporal-history tests create dedicated
journals and receivers and journal only their own tables; these objects are
deleted after the tables. This requires authority to create journals/receivers
and run journaling commands in the selected schema. No existing journal configuration is changed. See IBM's
[referential-constraint journaling requirements](https://www.ibm.com/docs/en/i/7.5.0?topic=rules-details-specifying-referential-constraint-rulesjournaling-requirements).
It does not create/drop the schema or delete pre-existing objects. Abrupt process
termination can leave fixtures behind; cleanup failures fail the test and include
the failed DROP statement. DDL is not assumed to roll back.

Set these environment variables in the invoking process; do not commit credentials:

```powershell
$env:SQLAPP_DB2_I_JDBC_URL='jdbc:as400://db2i.example;secure=true;prompt=false'
$env:SQLAPP_DB2_I_USER='<user>'
$env:SQLAPP_DB2_I_PASSWORD='<password>'
$env:SQLAPP_DB2_I_SCHEMA='<existing_test_schema>'
$env:SQLAPP_DB2_I_ALLOW_DESTRUCTIVE_TESTS='true'
.\gradlew.bat :sqlapp-core-db2-i:db2IExternalTest
```

This task requires IBM i 7.5 or 7.6 because the fixtures use native BOOLEAN;
7.6 has not been run. It is independent of `test` and `check`, always executes
when requested, and obtains jt400 only for its own test runtime. The library
still bundles no JDBC driver. Session CURRENT SCHEMA is set to the supplied
schema so unqualified constraint names use the same schema as the test tables.
SQL routine tests also require authority to create, drop and execute SQL
procedures and functions in that schema.
Temporal-history cases also require authority to ALTER their owned table pairs
to add and drop versioning. They use READ_COMMITTED and unlink the pair before
dropping the tables; no existing versioning or journaling is changed.

Trigger tests have a separate opt-in entry point using the same environment:

```powershell
.\gradlew.bat :sqlapp-core-db2-i:db2ITriggerExternalTest
```

This task additionally requires CREATE/DROP TRIGGER authority, including access
to the corresponding IBM i commands. PUB400 rejected CREATE TRIGGER with
SQL0552 for the test account on 2026-12-31, before trigger metadata/recreation
could be checked. This is a blocked test, not a passing or silently skipped
trigger test. The separate task keeps that extra privilege requirement out of
the normal external suite; both tasks fail if their required authority is absent.
See [IBM's authorization requirements](https://www.ibm.com/docs/en/i/7.5.0?topic=codes-listing-sql-messages).

## References

- [IBM z/OS catalog reference](https://www.ibm.com/docs/en/db2-for-zos/13.0.0?topic=tables-db2-catalog-table-spaces)
- [IBM i catalog reference](https://www.ibm.com/docs/en/i/7.5.0?topic=views-i-catalog-tables)
- [z/OS column/default representation](https://www.ibm.com/docs/en/db2-for-zos/13.0.0?topic=tables-syscolumns)
- [IBM i referenced keys](https://www.ibm.com/docs/en/i/7.5.0?topic=views-sysrefcst)

### Supplemental catalog specifications

- [IBM i SYSTABLES (system name, PARTITION_TABLE, CONTROL)](https://www.ibm.com/support/knowledgecenter/ssw_ibm_i_72/db2/rbafzcatsystbls.htm)
- [IBM i SYSCOLUMNS (CCSID, DATETIME_PRECISION)](https://www.ibm.com/support/knowledgecenter/ssw_ibm_i_74/db2/rbafzcatsyscol.htm)
- [IBM i SYSKEYS (KEY_EXPRESSION)](https://www.ibm.com/support/knowledgecenter/ssw_ibm_i_74/db2/rbafzcatsyskeys.htm)
- [IBM i SYSINDEXES (SEARCH_CONDITION, IS_SPANNING_INDEX)](https://www.ibm.com/support/knowledgecenter/ssw_ibm_i_72/db2/rbafzcatsysindex.htm)
- [IBM i SYSPARTITIONSTAT](https://ibm.com/support/knowledgecenter/ssw_ibm_i_73/db2/rbafzcatsyspstat.htm)
- [IBM i SYSCONTROLS (masks and permissions)](https://www.ibm.com/support/knowledgecenter/ssw_ibm_i_74/db2/rbafzcatsyscontrols.htm)
- [IBM i SYSVARIABLES (global variables)](https://www.ibm.com/support/knowledgecenter/ssw_ibm_i_72/db2/rbafzcatsysvariables.htm)
- [IBM i schema privilege catalog](https://www.ibm.com/docs/en/i/7.5?topic=views-sysschemaauth)
- [IBM i schema GRANT](https://www.ibm.com/docs/en/i/7.5.0?topic=statements-grant-schema-privileges)
- [IBM i schema REVOKE](https://www.ibm.com/docs/en/i/7.5.0?topic=statements-revoke-schema-privileges)
- [IBM i type privileges](https://www.ibm.com/docs/en/i/7.5.0?topic=views-sysudtauth)
- [IBM i type GRANT](https://www.ibm.com/docs/en/i/7.5.0?topic=statements-grant-type-privileges)
- [IBM i type REVOKE](https://www.ibm.com/docs/en/i/7.5.0?topic=statements-revoke-type-privileges)
- [IBM i sequence privileges](https://www.ibm.com/docs/en/i/7.5.0?topic=views-syssequenceauth)
- [IBM i sequence GRANT](https://www.ibm.com/docs/en/i/7.5.0?topic=statements-grant-sequence-privileges)
- [IBM i sequence REVOKE](https://www.ibm.com/docs/en/i/7.5.0?topic=statements-revoke-sequence-privileges)
- [IBM i routine privileges](https://www.ibm.com/docs/en/i/7.5.0?topic=views-sysroutineauth)
- [IBM i routine GRANT](https://www.ibm.com/docs/en/i/7.5.0?topic=statements-grant-function-procedure-privileges)
- [IBM i routine REVOKE](https://www.ibm.com/docs/en/i/7.5.0?topic=statements-revoke-function-procedure-privileges)
- [IBM i weak type references in catalogs](https://www.ibm.com/docs/en/i/7.5.0?topic=udts-weakly-typed-database-catalogs)
- [IBM i user-defined type catalog](https://www.ibm.com/docs/en/i/7.5.0?topic=views-systypes)
- [IBM i DISTINCT types](https://www.ibm.com/docs/en/i/7.5.0?topic=statements-create-type-distinct)
- [IBM i array types](https://www.ibm.com/docs/en/i/7.5.0?topic=statements-create-type-array)
- [IBM i alias catalog fields](https://www.ibm.com/docs/en/i/7.5.0?topic=views-systables)
- [IBM i CREATE ALIAS](https://www.ibm.com/docs/en/i/7.5.0?topic=statements-create-alias)
- [IBM i routines](https://www.ibm.com/docs/en/i/7.5.0?topic=views-sysroutines)
- [IBM i routine parameters and returns](https://www.ibm.com/docs/en/i/7.5.0?topic=views-sysparms)
- [IBM i triggers](https://www.ibm.com/docs/en/i/7.5.0?topic=views-systriggers)
- [IBM i table privileges](https://www.ibm.com/docs/en/i/7.5.0?topic=views-systabauth)
- [IBM i column privileges](https://www.ibm.com/docs/en/i/7.5.0?topic=views-syscolauth)
- [z/OS routines](https://www.ibm.com/docs/en/db2-for-zos/13.0.0?topic=tables-sysroutines)
- [z/OS view statements](https://www.ibm.com/docs/en/db2-for-zos/13.0.0?topic=tables-sysviews)
- [IBM i view definitions](https://www.ibm.com/docs/en/i/7.5.0?topic=views-sysviews)
- [z/OS sequences](https://www.ibm.com/docs/en/db2-for-zos/13.0.0?topic=tables-syssequences)
- [IBM i sequences](https://www.ibm.com/docs/en/i/7.5.0?topic=views-syssequences)
- [z/OS index keys](https://www.ibm.com/docs/en/db2-for-zos/13.0.0?topic=tables-syskeys)
- [IBM i indexes](https://www.ibm.com/docs/en/i/7.5.0?topic=views-sysindexes)
- [IBM i index keys](https://www.ibm.com/docs/en/i/7.5.0?topic=views-syskeys)
- [z/OS checks](https://www.ibm.com/docs/en/db2-for-zos/13.0.0?topic=tables-syschecks)
- [IBM i checks](https://www.ibm.com/docs/en/i/7.5.0?topic=views-syschkcst)

Run unit tests with the repository Java 25 Gradle Wrapper:

```powershell
./gradlew.bat :sqlapp-core-db2:test :sqlapp-core-db2-zos:test :sqlapp-core-db2-i:test
```

## Table statistics

Optimizer statistics are collected automatically on IBM i 7.4, 7.5 and 7.6.
Manual statistics collection is classified as TODO in the feature matrix:
the product provides native APIs, but sqlapp does not wrap them.
sqlapp does not register a factory for SqlType.ANALYZE on tables
for this product; requesting it through createSqlRequired fails explicitly.
This does not provide a manual statistics refresh API.

For manual collection, IBM provides native Statistics Manager APIs such as
Request Statistics Collections (QDBSTRS) and Update Statistics Collection
(QDBSTUS). They require native API parameter structures and are not the Db2 LUW
RUNSTATS command or the z/OS DSNUTILU procedure. They are not wrapped by sqlapp.
No IBM i statistics update has been executed for this change.

References: [IBM i 7.4 statistics management](https://www.ibm.com/docs/en/ssw_ibm_i_74/pdf/rzajqpdf.pdf),
[Statistics Manager APIs](https://www.ibm.com/docs/en/i/7.5.0?topic=manager-apis),
and [Update Statistics Collection](https://www.ibm.com/docs/en/i/7.5.0?topic=q-update-statistics-collection-qdbstus-qdbstupdatestatistics).

## Table locking

IBM i 7.4, 7.5 and 7.6 support table-level locks through SqlType.LOCK.
The default is EXCLUSIVE; use the shared table options to choose SHARE:

```java
var registry = dialect.createSqlFactoryRegistry();
registry.getTableOptions().setLockMode(table -> TableLockMode.SHARE);
var operations = registry.createSqlRequired(table, SqlType.LOCK);
```

The generated statement is LOCK TABLE followed by the quoted table identity and
IN SHARE MODE or IN EXCLUSIVE MODE. Schema decoration follows the registry
options. A missing mode or table name is rejected. EXCLUSIVE MODE ALLOW READ,
member-specific locks and per-statement wait options are not exposed.

The target must be a base table, not a catalog or declared temporary table.
The caller manages connection, commitment control and lock lifetime; generation
neither acquires a lock nor changes autocommit. With commitment control, locks
normally last until commit or rollback; without it their lifetime follows IBM i
SQL program/job rules. IBM Toolbox defaults to holding cursors across commit,
which also retains explicitly acquired table locks with COMMIT/ROLLBACK HOLD.
For release at the transaction boundary, set
`connection.setHoldability(ResultSet.CLOSE_CURSORS_AT_COMMIT)` before acquiring
the lock. Otherwise, explicitly release locks according to the server's rules;
do not assume that JDBC commit alone releases them.
Native authority, timeout and deadlock errors propagate
when the caller executes the statement. See IBM's
[LOCK TABLE reference](https://www.ibm.com/docs/en/i/7.5.0?topic=statements-lock-table)
for authorization and release rules.

Unit tests cover generated SQL for 7.4–7.6. Two external tests passed on PUB400
IBM i 7.5 with jt400 21.0.7 on 2027-01-02: compatible SHARE locks, a waiting
EXCLUSIVE lock and acquisition after commit/rollback with CLOSE_CURSORS_AT_COMMIT.
7.4/7.6 have not been tested on a server. Registration is specific to Db2 for i;
the shared host dialect and z/OS registrations are unchanged.

Run the dedicated external locking test only with the authorized test-schema
settings described above:

```powershell
.\gradlew.bat :sqlapp-core-db2-i:db2ILockExternalTest
```

It creates its own journaled table, checks SHARE compatibility and conflicts
with an EXCLUSIVE lock on a second connection, then checks release on commit
and rollback. It uses the existing external fixture (IBM i 7.5+), requires
journal/receiver creation authority, and never locks a pre-existing table.

## Temporary tables

IBM i 7.4–7.6 provides declared, connection-local temporary tables through
SqlType.CREATE_TEMPORARY. The shared generator uses the Schema table as a
template for columns and indexes. IBM i rejects all constraints on declared
temporary tables, so constraints (including primary/unique keys and column
CHECKs) and partitioning are rejected before SQL generation. Use a constraint-free
template and explicit indexes; no constraint is silently removed. Triggers and
permanent-table storage attributes are outside this temporary-table projection.

The common path uses the existing SQL factory registry:

```java
var temporary = new Table("WORK");
temporary.getColumns().add(new Column("ID").setDataType(DataType.INT));
var registry = dialect.createSqlFactoryRegistry();
var operations = registry.createSqlRequired(temporary, SqlType.CREATE_TEMPORARY);
```

The name always resolves in SESSION (IBM i's QTEMP), including generated index
names; the template's original schema is not used. Shared table options provide
name prefixes/suffixes and tempTableOnCommitPreserveRows (true by default).
A false value uses the server default ON COMMIT DELETE ROWS. No WITH REPLACE is
emitted, so an existing temporary table is not silently replaced.

SqlType.TRUNCATE_TEMPORARY clears rows with DELETE FROM the same session name.
It does not issue a commit or restart identity values. Invoke it only for a
temporary table already declared by the caller. The shared getTemporaryTableName
method returns the quoted name to use for subsequent SQL. The caller owns the
connection and transaction; HOLD cursor behavior also affects commit processing,
so use CLOSE_CURSORS_AT_COMMIT when testing commit-time row deletion.

The tables are local to the connection and are removed when it ends. They are
not discovered by the permanent-table catalog reader. To remove one earlier,
execute DROP TABLE with its resolved session name. An empty name or a table
without columns is rejected before generation.

Unit tests cover SQL generation for 7.4–7.6. On 2027-01-02, the external test
passed on PUB400 IBM i 7.5 with jt400 21.0.7, covering same-name tables on two
connections, both commit policies, ordinary/unique indexes, duplicate declaration
rejection and clearing without identity restart. 7.4/7.6 remain untested on a server.

The opt-in external test uses only SESSION tables on two test connections:

```powershell
.\gradlew.bat :sqlapp-core-db2-i:db2ITemporaryExternalTest
```

See IBM's [DECLARE GLOBAL TEMPORARY TABLE reference](https://www.ibm.com/docs/en/i/7.4.0?topic=statements-declare-global-temporary-table).

## Server system values

IBM i 7.4–7.6 exposes its system values through the existing catalog SettingReader:

```java
var reader = dialect.getCatalogReader().getSettingReader();
reader.setObjectName("QCCSID"); // Omit this filter to read every system value.
var settings = reader.getAllFull(connection);
```

Full Catalog extraction also includes these settings. The reader executes one
set-based query on QSYS2.SYSTEM_VALUE_INFO per request; it does not query each
setting separately. It selects only the original SYSTEM_VALUE_NAME,
CURRENT_NUMERIC_VALUE and CURRENT_CHARACTER_VALUE columns, avoiding later
PTF-dependent formatted/default-value columns.

Numeric values retain decimal precision without floating-point conversion.
Character values retain their leading, internal and trailing spaces. Names are
trimmed. Setting.value and displayValue hold the raw representation for available
values. For *NOTAVL, missing values, or the documented numeric -1 marker for
protected audit settings, value is null, displayValue retains the marker and
remarks explains that the value is unavailable. A -1 outside those protected
audit settings remains a numeric value. The caller must not use the display
marker as an actual configuration value. Shipped defaults, changeability,
per-job/session attributes and connection properties are not inferred.

No ALTER/CHGSYSVAL operations are provided. Protected audit values require
*ALLOBJ or *AUDIT authority to inspect; other product-specific privilege limits
also apply. Missing optional authority produces unavailable values as above;
a query failure itself propagates rather than becoming an empty settings list.
See IBM's [SYSTEM_VALUE_INFO reference](https://www.ibm.com/docs/en/i/7.4.0?topic=services-system-value-info-view).

Unit tests cover registration for 7.4–7.6, one-query retrieval, numeric precision,
character padding, unavailable markers, filtering, failure propagation and XML.
On 2027-01-02, a read-only test on PUB400 IBM i 7.5 with jt400 21.0.7 read 158
system values, verified an exact QCCSID filter against the view, and retained the
settings in Catalog XML. 7.4/7.6 remain untested on a server.

```powershell
.\gradlew.bat :sqlapp-core-db2-i:db2ISettingsExternalTest
```

This task requires only the SQLAPP_DB2_I_JDBC_URL, SQLAPP_DB2_I_USER and
SQLAPP_DB2_I_PASSWORD environment variables. It creates no objects and changes
no server values or job attributes, so neither a test schema nor the destructive
test permission flag is required. Existing write-test tasks retain their explicit
permission guard.

## Table reorganization

IBM i 7.4–7.6 provides physical deleted-record reclamation through the existing
SqlType.OPTIMIZE entry point:

```java
var registry = dialect.createSqlFactoryRegistry();
var operations = registry.createSqlRequired(table, SqlType.OPTIMIZE);
```

Execute the returned SQL compound statement on a dedicated autocommit connection.
It resolves the SQL schema/table through QSYS2.SYSTABLES and SYSPARTITIONSTAT at
execution, so long or quoted SQL names do not need duplicated CL system names.
Schema decoration follows registry options; otherwise CURRENT SCHEMA is used.
A supplied catalog must match CURRENT SERVER. The target must resolve to exactly
one member of a permanent, unpartitioned SQL table. Views, aliases, DDS files,
partitioned/multiple-member tables and missing targets are rejected. Native
library/file/member identifiers must be regular system names.

The statement calls the QSYS2.QCMDEXC procedure with RGZPFM, explicit FILE/MBR,
KEYFILE(*NONE), RBDACCPTH(*YES), ALWCANCEL(*YES) and LOCK(*EXCL). It does not
reorder by a key file. Relative record numbers can change. The operation is
physical maintenance, not optimizer statistics collection or index-maintenance
plan/apply support. The table must already be journaled; sqlapp does not start
journaling or change job attributes. Native authority and command failures
propagate. It never retries with ALWCANCEL(*NO) or a stronger lock.

The optional factory property allowRead selects LOCK(*EXCLRD) instead:

```java
var factory = (Db2IOptimizeTableFactory) registry.getSqlFactory(table, SqlType.OPTIMIZE);
factory.setAllowRead(true);
var operations = factory.createSql(table);
```

This selects native lock behavior; it is not a guarantee of zero blocking.
Concurrent writes are not enabled. The command needs object-operational,
management-or-alter and data authority on the target, library execute authority
and access to RGZPFM/QCMDEXC and the catalog views. Some referential-constraint
configurations prevent cancellable reorganization; native rejection is preserved.

Reorganization is not undone by a caller rollback. Cancellation can leave a
partially completed physical reorganization; inspect the native command/status
information before retrying. Do not treat the SQL compound statement as an
atomic maintenance transaction. Large operations also need journal-receiver and
working-space capacity. See IBM's
[RGZPFM reference](https://www.ibm.com/docs/en/i/7.5.0?topic=ssw_ibm_i_75%2Fcl%2Frgzpfm.html)
and [option comparison](https://www.ibm.com/support/pages/node/668043).

Unit tests cover generation and registration for 7.4–7.6. On 2027-01-02, a test
on PUB400 IBM i 7.5 with jt400 21.0.7 executed both lock settings on owned,
journaled tables with quoted SQL names. Deleted-record counts fell to zero,
all surviving IDs/text (including Unicode and trailing spaces) stayed unchanged,
and secondary indexes remained present. Views and missing tables failed before
the command ran. Cleanup of owned tables, views, indexes, journal and receiver
completed. Other versions, actual concurrent readers, multi-member/partitioned
targets, cancellation, exhaustion and restricted-authority execution remain
unverified. LOB, temporal and referential-constraint cases were not run.

```powershell
.\gradlew.bat :sqlapp-core-db2-i:db2IOptimizeExternalTest
```

The external task uses the existing authorized-schema/write-test guard and needs
journal/receiver creation authority. It never reorganizes pre-existing tables.
