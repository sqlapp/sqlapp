# SQL Server dialect

## Linked server metadata and removal

SQL Server 2005+ linked servers are represented by PublicDbLink in a Catalog.
They are instance-wide objects: catalogName is inventory context, not a database
boundary for DROP. The reader now returns one row per linked server in one query,
excluding the local server and legacy remote-server registrations. It retains
server ID, data source, remote catalog, product/provider and stable server options.
It no longer joins login mappings into server rows, so multiple mappings do not
duplicate a server or select an arbitrary remote user. Login mappings/passwords
are not represented; null userId means not read, not evidence of no mapping.
Provider strings are omitted because they can contain credentials. Visibility
depends on native server permissions; hidden entries remain unknown.

DROP uses the existing SQL factory registry. Its safe default preserves login
mappings: the server rejects removal when associated mappings remain.

```java
var link = new PublicDbLink("warehouse");
var registry = dialect.createSqlFactoryRegistry();
var drop = registry.createSqlRequired(link, SqlType.DROP);

var factory = (SqlServer2005DropPublicDbLinkFactory) registry.getSqlFactory(link, SqlType.DROP);
factory.setDropLogins(true); // Explicitly remove associated login mappings too
var dropWithMappings = factory.createSql(link);
```

Generated SQL checks that the selected name still identifies a nonlocal linked
server before calling sp_dropserver. Names use escaped Unicode string parameters;
server-local IDs are not replay identifiers. Missing/invisible entries, native
permission/replication/transaction errors and nonzero procedure return status are
failures, not successful skips. No remote connection/query is performed by metadata
reading or SQL generation. Execute outside user transactions; generation never
commits caller work or changes session settings.

ALTER ANY LINKED SERVER is required for DROP. Full catalog visibility can require
additional server permissions, including VIEW SERVER SECURITY STATE on 2022+.
CREATE, ALTER, login provisioning and credential replay remain outside support,
so the feature matrix marks this Partial. Azure SQL Database explicitly disables
this DROP; unlike service-managed filegroups, linked servers are not silently
skipped. Managed Instance retains the native path, without live-service testing.
SQL Server 2000 and SAP ASE are unchanged. See
[Microsoft sp_dropserver](https://learn.microsoft.com/en-us/sql/relational-databases/system-stored-procedures/sp-dropserver-transact-sql)
and [sys.servers visibility](https://learn.microsoft.com/en-us/sql/relational-databases/system-catalog-views/sys-servers-transact-sql).

On 2027-01-01, `SqlServerLinkedServerDockerTest` passed on disposable SQL Server
2017 (14.00.3580) and 2025 (17.00.5075), using Microsoft JDBC 14.1.1.0. It covers
nine local catalog registrations in one query, multiple login mappings without
duplicate links, quoted Unicode/apostrophe names, XML, server options, default/
explicit mapping removal, permission and transaction errors, missing/local server
protection and concatenated DROP batches. It registers and removes entries only;
no remote connectivity is tested. SQL Server 2005–2016, 2019, 2022 and Managed
Instance were not run for this feature. Azure SQL Database exclusion and the
2000/2005 boundary have unit coverage.

## Table types

From SQL Server 2008, Type CREATE/DROP supports basic disk-based table types
through the normal SQL factory registry. Modeled CREATE supports built-in scalar
columns, their declared order, dimensions, collation, nullability, defaults and
IDENTITY seed/increment. It does not change the Type model or Schema XML format.

```java
var batch = new Type("order_batch").setSchemaName("sales");
batch.getColumns().add(new TypeColumn("description").setDataType(DataType.NVARCHAR).setLength(80));
batch.getColumns().add(new TypeColumn("amount").setDataType(DataType.DECIMAL).setLength(18).setScale(2));
var registry = dialect.createSqlFactoryRegistry();
var create = registry.createSqlRequired(batch, SqlType.CREATE);
var drop = registry.createSqlRequired(batch, SqlType.DROP);
```

Support is partial. Modeled CREATE rejects indexes/PK/UNIQUE, CHECKs, computed
columns, memory-optimized types, alias/CLR column types and unsupported column
options rather than losing them. Their presence is recorded as Type specifics
by the reader, including through XML. Old metadata without safety classification
must be reread or explicitly reviewed; it is not proof of an ordinary type.
An explicit complete CREATE TYPE in definition is replayed verbatim, including
its original schema/name, and can cover advanced cases outside modeled generation.
It is caller-supplied DDL, not reconstructed automatically from incomplete metadata.
ALTER, dependency removal, grants and extended comments are outside this scope.

Table types and columns are read in two set-based queries. The column reader
preserves Unicode character/byte lengths, numeric precision/scale, fractional
precision including zero, per-column nullability and collation, identity seed/
increment, defaults and native order. The memory-optimized catalog column is
queried only by the 2014+ reader. Type reader objectName now accepts a literal
name, including dots; use separate schema/catalog setters. Metadata visibility
depends on native permissions. Read all required definitions with sufficient
visibility before planning recreation; hidden/unsupported information must not
be removed from the saved model to bypass classification.

CREATE needs CREATE TYPE in the database and ALTER on the schema. Native DROP
permission/dependency errors propagate, and the type is never replaced by
dropping dependent objects. Existing alias-type Domain factories and SQL Server
2000/2005 remain unchanged. Azure SQL Database inherits this table-type support,
unlike its service-managed filegroups, but is not live-tested for this feature.
See [Microsoft CREATE TYPE](https://learn.microsoft.com/en-us/sql/t-sql/statements/create-type-transact-sql)
and [table type catalog](https://learn.microsoft.com/en-us/sql/relational-databases/system-catalog-views/sys-table-types-transact-sql).

On 2027-01-01, `SqlServerTableTypeDockerTest` passed on disposable SQL Server
2017 (14.00.3580) and 2025 (17.00.5075), using Microsoft JDBC 14.1.1.0. It covers
15 types in two queries, literal quoted names/filter reuse, XML-to-DDL replay,
Unicode/MAX columns, numeric/FLOAT and zero fractional precision, identity and
default behavior, privileges, unsupported CHECK/key classification, dependent
procedure refusal and rollback. SQL Server 2008–2016, 2019, 2022 and Azure services
were not run for this feature; unit tests cover the 2005/2008 and 2012/2014 gates.

## Empty filegroup creation and deletion


Azure SQL Database is an exception: TableSpace CREATE/DROP is a no-op. It emits
only a skip comment, including for PRIMARY or filegroups imported from another
server, without applying empty-filegroup validation. The comment keeps the skip
visible and also works with `createSqlRequired`; no filegroup DDL is emitted.
Metadata reading is retained. Live resolution of EngineEdition 5 now returns
`AzureSqlDatabase`, using the existing SQL Server 2022 capability baseline.
Managed Instance (EngineEdition 8) keeps the regular SQL Server behavior below.
Schema XML records `productName="Azure SQL Database"` and retains the JDBC
version numbers. Reading the XML restores the dedicated dialect and filegroup
skip without a connection. New offline targets can explicitly select
`new AzureSqlDatabase()` or resolve the product name Azure SQL Database.
Old XML recording Microsoft SQL Server 12 remains ambiguous; reread it through
the Azure connection rather than guessing. No new XML attributes or shared model
changes are needed. Tests cover JDBC engine detection, XML round trips and both
CREATE/DROP paths; no live Azure
service was accessed. See [Microsoft's platform distinction](https://learn.microsoft.com/en-us/sql/relational-databases/partitions/create-partitioned-tables-and-indexes).

From SQL Server 2005, TableSpace CREATE/DROP supports empty ordinary row-data
filegroups. A catalog name is mandatory: ALTER DATABASE must target the intended
database explicitly. Database and filegroup names are raw identifiers and are
quoted. The entry point creates a read/write, nondefault filegroup with no files:

```java
var group = new TableSpace("archive").setCatalogName("application_db");
var registry = dialect.createSqlFactoryRegistry();
var create = registry.createSqlRequired(group, SqlType.CREATE);
var drop = registry.createSqlRequired(group, SqlType.DROP);
```

This is partial tablespace support. Attach data files separately with explicit
target-server storage configuration before placing tables/indexes there.
Generation never creates, removes or relocates data files. Nonempty groups,
PRIMARY, default/read-only groups, FILESTREAM/memory-optimized groups and
owner/location/comment/unknown options are rejected. State changes, renames,
autogrowth settings and physical file lifecycle are outside this API. Native
emptiness and permission errors propagate if the model has become stale.

The reader now retains `isDefault`, `readOnly` and `specifics.has_files` through
XML, alongside the native group type. Older metadata that includes a type but
no file-presence marker must be reread or explicitly confirmed empty before
generation; missing information is not evidence that a group contains no files.
Basic metadata uses one query. Full metadata attaches all files with one extra
batch query, replacing the earlier query per filegroup; empty groups are retained
and reused-reader filters remain effective.

ALTER permission on the database (or higher applicable privileges) is required.
Execute these operations in auto-commit mode, outside explicit/implicit
transactions; generation does not change connection state or commit caller work.
The dialect-wide transactional DDL flag does not override this native operation
restriction. SQL Server 2000 and shared XML/model APIs are unchanged.
See [Microsoft's filegroup options](https://learn.microsoft.com/en-us/sql/t-sql/statements/alter-database-transact-sql-file-and-filegroup-options)
and [ALTER DATABASE transaction rules](https://learn.microsoft.com/en-us/sql/t-sql/statements/alter-database-transact-sql).

On 2027-01-01, `SqlServerTableSpaceDockerTest` passed on disposable SQL Server
2017 (14.00.3580) and 2025 (17.00.5075), with Microsoft JDBC 14.1.1.0. It covers
quoted names, XML/recreation, two-query full metadata for 22 groups, filtered
reader reuse, default/read-only/file-presence flags, database ALTER permission,
native refusal of nonempty/stale drops and explicit transactions. Only its owned
containers create a physical file fixture for testing metadata flags. SQL Server
2005–2016, 2019, 2022 and Azure services were not run for this feature; unit tests
cover 2000/2005 resolution through 2025.

## Database user creation and deletion

SQL Server 2005+ supports object-level User CREATE/DROP for SQL database users.
A hand-authored user without a login name creates a WITHOUT LOGIN principal;
`loginUserName` instead maps it to an existing server login by name. No password
or server login is created. Optional `defaultSchemaName` sets DEFAULT_SCHEMA.
Names are raw identifiers and are always quoted.

```java
var user = new User("application").setDefaultSchemaName("sales");
var registry = dialect.createSqlFactoryRegistry();
var withoutLogin = registry.createSqlRequired(user, SqlType.CREATE);
user.setLoginUserName("existing_application_login");
var mapped = registry.createSqlRequired(user, SqlType.CREATE);
var drop = registry.createSqlRequired(user, SqlType.DROP);
```

From 2012 the one-query user reader joins server principals and records
`specifics.authentication_type` as NONE, INSTANCE, DATABASE or WINDOWS, in addition
to the existing principal type and default schema. A missing/invisible/orphaned
INSTANCE login is an explicit CREATE error, never a WITHOUT LOGIN fallback.
For older metadata without this classification, provide the visible login name,
or explicitly confirm NONE for a user known to be WITHOUT LOGIN. Unclassified
principal IDs are rejected. Built-in dbo/guest/sys/INFORMATION_SCHEMA users are
protected. Other principal kinds and contained/Windows/external authentication
remain outside CREATE support; Windows users remain readable as before.

Use ALTER ANY USER (or higher applicable privileges) to create/drop these users.
Login metadata visibility is separate: an invisible server principal must be
resolved explicitly by an authorized caller. DROP preserves the server login;
native ownership errors propagate without transferring or dropping owned
securables. Grants and role memberships must be restored separately through their
existing APIs. ALTER, SID preservation for WITHOUT LOGIN users, passwords,
authentication policy/default language, extended comments and server-principal
provisioning are outside this scope. Unsupported modeled CREATE options fail
explicitly. Reader IDs/timestamps and owning-principal specifics are inventory,
not replay identifiers. Generation does not change transaction/session state.
SQL Server 2000, shared model/XML formats and derived products are unchanged.

On 2027-01-01, `SqlServerUserDockerTest` passed on disposable SQL Server 2017
(14.00.3580) and 2025 (17.00.5075), with Microsoft JDBC 14.1.1.0. It covers quoted
Unicode names, XML/recreation, login SID mapping by name, default schema, one
metadata query for many users, privileges, invisible/orphaned logins, owned-schema
refusal and rollback. SQL Server 2005–2016, 2019, 2022 and Azure services were not
run for this feature; unit tests cover the 2000/2005 and 2008/2012 boundaries.
See [CREATE USER](https://learn.microsoft.com/en-us/sql/t-sql/statements/create-user-transact-sql),
[DROP USER](https://learn.microsoft.com/en-us/sql/t-sql/statements/drop-user-transact-sql)
and [principal metadata](https://learn.microsoft.com/en-us/sql/relational-databases/system-catalog-views/sys-database-principals-transact-sql).

## Dynamic data masking

SQL Server 2016+ represents dynamic data masks with `Column.maskingFunction`,
not standalone Mask objects. The existing set-based column readers retain the
function through Schema XML, and table/column CREATE includes MASKED WITH.
Mask-only differences on existing ordinary tables now generate ADD MASKED WITH
(also for replacement) or DROP MASKED through the normal ALTER table factory.
Set a function to add/replace it, or null/empty to remove it. Blank nonempty
functions fail explicitly. Function grammar, type eligibility and newer functions
are validated by the server; for example datetime masking needs SQL Server 2022.

```java
var target = original.clone();
target.getColumns().get("email").setMaskingFunction("email()");
var registry = dialect.createSqlFactoryRegistry();
var operations = registry.getSqlFactory(target, SqlType.ALTER).createDiffSql(original.diff(target));
```

Change a mask separately from other properties of the same column; combined
changes fail instead of silently omitting the mask. Temporal table mask diffs
remain outside the existing temporal ALTER subset. A computed column cannot
carry a mask. Native dependency/type restrictions and execution failures are
propagated; no data or dependent objects are rebuilt automatically. SQL Server
2005–2014 explicitly reject mask changes; SQL Server 2000 is unchanged.

Adding/replacing/removing a mask needs ALTER on the table and ALTER ANY MASK.
Creation uses the usual CREATE TABLE/schema permissions. SELECT without UNMASK
returns masked values; UNMASK or administrative CONTROL exposes the originals.
Masking does not change stored data or replace access control. Grants are managed
separately, and this change adds no permission factories. See
[Microsoft's masking documentation](https://learn.microsoft.com/en-us/sql/relational-databases/security/dynamic-data-masking).

Mask function literals now use Unicode SQL strings. Readers decode the catalog's
doubled apostrophes before storing the function; generation escapes them once.
Reread older snapshots containing apostrophes before recreation; their metadata
values/fingerprints can change. Shared XML/YAML formats are unchanged.

On 2027-01-01, `SqlServerColumnMaskDockerTest` passed on disposable SQL Server
2017 (14.00.3580) and 2025 (17.00.5075), using Microsoft JDBC 14.1.1.0. It verifies
add/replace/drop, quoted Unicode names/padding and apostrophes, permissions,
masked/unmasked results, existing column metadata, XML-to-CREATE replay, rollback
and unchanged stored values. SQL Server 2016, 2019, 2022 and Azure services were
not run for this feature; unit tests cover the 2014/2016 boundary through 2025.

## Index reorganization

From SQL Server 2005, `SqlType.OPTIMIZE` for a Table generates
`ALTER INDEX ALL ON [schema].[table] REORGANIZE`. This is explicit index
maintenance for ordinary disk-based rowstore tables. It uses the server default
LOB compaction and does not require a populated index model. Optional selection:

```java
var table = new Table("orders").setSchemaName("sales");
var registry = dialect.createSqlFactoryRegistry();
var operations = registry.createSqlRequired(table, SqlType.OPTIMIZE);

var factory = (SqlServerOptimizeTableFactory) registry.getSqlFactory(table, SqlType.OPTIMIZE);
factory.setIndexNames(List.of("ix_orders_date")); // Raw names, not SQL fragments
factory.setLobCompaction(false);
var selected = factory.createSql(table);
```

An empty name list restores ALL; selected names produce one operation each in
input order. An index literally named ALL is quoted as an identifier.
`lobCompaction` null omits the option (server default ON); false/true emit OFF/ON.
Generation preserves the Table model and honors schema decoration. Execute the
operations explicitly; generation does not measure fragmentation or check live
eligibility. Use the existing index maintenance plan/apply workflow for measured
policies and detailed execution status.

The caller needs ALTER on the table. Disabled indexes, ALLOW_PAGE_LOCKS=OFF,
missing indexes and other server restrictions cause native execution errors.
There is no automatic repair, skip or fallback to REBUILD. ALL and multiple
operations can leave partial maintenance when a later index fails. Rowstore
reorganization runs online, but explicit transactions can increase blocking and
ROLLBACK does not undo it. Generation does not change transaction mode.
It does not update statistics, shrink database files, compact heap data pages
or guarantee less fragmentation. Use ANALYZE for statistics. Indexed views,
memory-optimized tables, columnstore-specific behavior/options, partition
selection and rebuild options are outside this entry point's scope.
SQL Server 2000 and shared APIs are unchanged; later SQL Server dialects inherit
the factory. See [Microsoft ALTER INDEX](https://learn.microsoft.com/en-us/sql/t-sql/statements/alter-index-transact-sql)
for native behavior, permissions and restrictions.

On 2027-01-01, `SqlServerOptimizeTableDockerTest` passed on disposable SQL Server
2017 (14.00.3580) and 2025 (17.00.5075), using Microsoft JDBC 14.1.1.0. It covers
ALL/selected rowstore indexes, LOB options, quoted Unicode names, ALTER permission
and native errors for disabled/missing indexes and disallowed page locks, while
preserving rows. These tests establish execution semantics, not a performance
benefit. SQL Server 2005–2016, 2019, 2022 and Azure services were not run for this
feature; resolver/SQL unit tests cover 2005–2025.

## Legacy rules

SQL Server 2005+ supports standalone legacy rule CREATE/DROP through the SQL
factory registry. CREATE requires the complete executable statement in
`Rule.definition`, as retained by the existing batch reader. It is replayed
unchanged, including its original schema/name; renaming the model does not
rewrite it. Missing definitions fail explicitly. Execute CREATE in its own
batch. DROP quotes the model schema and name. Bindings, grants, comments, ALTER
and automatic unbinding are excluded; the server rejects DROP of bound rules.
SQL Server 2000 keeps its existing path. SQL/XML unit tests cover 2005–2025
resolution; this feature has not been tested on a live server. No shared model
or API compatibility changes are introduced.

[CREATE RULE](https://learn.microsoft.com/en-us/sql/t-sql/statements/create-rule-transact-sql)
requires CREATE RULE in the database and ALTER on the schema;
[DROP RULE](https://learn.microsoft.com/en-us/sql/t-sql/statements/drop-rule-transact-sql)
requires ALTER on the schema. Metadata visibility depends on caller permissions.
Microsoft deprecates rules in favor of CHECK constraints; this supports existing
databases.

## Alias data types

From SQL Server 2005, ordinary scalar alias types are read as Domain and support
object-level CREATE and DROP through the existing registry:

```java
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Domain;

var registry = DialectResolver.getInstance().getDialect(connection).createSqlFactoryRegistry();
registry.getOptions().setDecorateSchemaName(true);
var alias = new Domain("amount").setSchemaName("dbo")
    .setDataType(DataType.DECIMAL).setLength(21).setScale(4).setNotNull(true);
var create = registry.createSqlRequired(alias, SqlType.CREATE);
var drop = registry.createSqlRequired(alias, SqlType.DROP);
```

Execute the returned SqlOperation objects on the selected database, as in the
statistics example below. Generation does not execute SQL or manage a transaction.
The basic statement is CREATE TYPE dbo.amount FROM DECIMAL(21,4) NOT NULL;
DROP uses DROP TYPE, with no implicit cascade, dependency removal or replacement.
Create needs CREATE TYPE in the database and ALTER on the schema. Drop needs
CONTROL on the type or ALTER on the schema, and the server refuses a type that
is still used by columns or other dependent objects. REFERENCES permissions for
type consumers must be restored separately; no implicit public grant is added.
Per-type ownership overrides and permissions are not read or replayed here.

The model keeps the base type, character length, numeric precision/scale and
nullability. Native byte length is supplemental octetLength. MAX types are read
with the shared native size representation. TIME/DATETIME2/DATETIMEOFFSET use
length for fractional precision (including zero), and require 2008+. The reader
fetches all requested aliases in one joined query; schema/name filters are bound
parameters. setObjectName now accepts a literal alias name, including dots;
setSchemaName and setCatalogName are separate filters. Joins use native type IDs rather than name comparisons; system
sysname, CLR and table types are excluded. The query no longer references the
2008-only is_table_type column from its 2005 path. Native metadata visibility
still applies. The original base_type_name is retained in specifics so legacy
TEXT/NTEXT/IMAGE bases can be distinguished from MAX types after Schema XML.

For character aliases with a modeled collation, CREATE includes a database-
collation check in the same operation. SQL Server CREATE TYPE FROM has no COLLATE
clause; a different current database collation raises an error and does not
create the alias. Recreate in a database with the matching collation. No database
setting is changed. Without modeled collation, the native database default applies.

Legacy bound DEFAULT/RULE names and presence flags survive XML even when their
names are hidden. Such aliases remain readable, but automatic CREATE rejects
them rather than discarding bindings. Definition overrides, domain checks,
column lists, arrays, identity, formulas, defaults and other unsupported settings
require separate vendor DDL. CLR types, table types, their lifecycle and alias
ALTER/replacement are outside this entry point. Resolve dependencies explicitly.

Columns with an explicit Column.setDomain reference emit the schema-qualified
alias identity, using shared named-reference validation. SQL Server 2005+ now
reports TYPE_NAME as the default domain-reference semantics. Explicit logical
ASSOCIATION references are rejected by this native-type generation path. This does not add
automatic alias binding to existing table-column metadata readers. SQL Server
2000 and shared Schema XML/YAML formats are unchanged. Reader improvements change
some earlier Domain values; see [upgrade notes](../docs/upgrading.md#sql-server-alias-types).
See Microsoft's [CREATE TYPE](https://learn.microsoft.com/en-us/sql/t-sql/statements/create-type-transact-sql)
and [DROP TYPE](https://learn.microsoft.com/en-us/sql/t-sql/statements/drop-type-transact-sql),
and [recorded verification](../docs/compatibility.md#sql-server-alias-type-verification).

## Table statistics

SQL Server 2005+ supports table-level statistics updates through the existing
`SqlType.ANALYZE` entry point:

```java
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Table;

var registry = DialectResolver.getInstance().getDialect(connection).createSqlFactoryRegistry();
registry.getOptions().setDecorateSchemaName(true);
var operations = registry.createSqlRequired(new Table("items").setSchemaName("dbo"), SqlType.ANALYZE);
try (var statement = connection.createStatement()) {
    for (var operation : operations) {
        statement.execute(operation.getSqlText());
    }
}
```

This generates one `UPDATE STATISTICS [dbo].[items]` statement and returns the
usual SqlOperation list; generation does not execute SQL or change the Table.
The server updates all existing statistics on that table with its default
sampling. This does not create missing statistics or refresh every table in the
database. Names use SQL Server quoting and the existing decorateSchemaName option;
when a schema is omitted, native name resolution applies. The caller selects the
connected database; catalogName is not emitted as a cross-database target.

ALTER permission on the table is required. Server errors, including insufficient
permissions and unsupported targets, propagate to the caller. Execution follows
the caller's connection and transaction; the factory does not change autocommit,
commit or roll back. The native operation can take locks, use tempdb and trigger
plan recompilation. It is explicit maintenance, with no automatic scheduling or
change to database-wide automatic-statistics settings.

### Selected statistics and sampling

Optional SQL Server settings live on SqlServerAnalyzeTableFactory. Obtain the
factory from the selected registry, configure it, then generate through that same
instance (a new registry lookup does not retain instance settings):

```java
import java.util.List;
import dev.sqlapp.data.db.dialect.sqlserver.sql.SqlServerAnalyzeTableFactory;
import dev.sqlapp.data.db.dialect.sqlserver.sql.SqlServerAnalyzeTableFactory.Sampling;

var table = new Table("items").setSchemaName("dbo");
var factory = (SqlServerAnalyzeTableFactory) registry.getSqlFactory(table, SqlType.ANALYZE);
factory.setStatisticsNames(List.of("items_value_stats", "items_id_index"));
factory.setSampling(Sampling.percent(20));
var selectedOperations = factory.createSql(table);
```

Names identify existing native statistics or indexes, not columns. They are raw
identifiers, quoted by the generator; missing targets fail on execution. The
name list is copied, immutable when read, nonblank and free of exact duplicates.
An empty list (the default) targets all existing table statistics. Each selected
name produces one SqlOperation, in input order, using syntax available from
2005. Executing multiple operations can partly succeed: caller code owns error
handling and any transaction required for the group.

Sampling is one immutable value, so modes cannot be combined. Use
Sampling.serverDefault() (the default), Sampling.fullScan(), Sampling.percent(int),
Sampling.rows(long) or Sampling.resample(). Percent accepts integers from 0 through 100; rows accepts nonnegative 64-bit integers. Numeric output is
locale-independent. The Sampling constructor rejects missing amounts, out-of-range values and amounts attached to non-SAMPLE modes. A null
sampling configuration or null name list is invalid. To clear settings, use an
empty list and Sampling.serverDefault().

FULLSCAN scans all rows. SAMPLE percentages and row counts are approximate:
SQL Server samples pages and may read more rows than requested, especially for
small tables. Zero is accepted as explicit native syntax but produces statistics
without data. RESAMPLE reuses each statistic's previous sample rate and can
therefore perform a full scan. No PERSIST_SAMPLE_PERCENT setting is added.

An update turns automatic updates on again for statistics that were created with
`NORECOMPUTE`. Call `setNoRecompute(true)` to add the option and keep them off.

To find and update only stale statistics on a schedule, use
[statistics maintenance](../docs/gradle-plugin/statistics-maintenance.md).

Partition options, MAXDOP, indexed views and statistics creation remain outside
this entry point. SQL Server 2000, shared models/formats and version resolution
are unchanged. Both default and optional paths are enabled from 2005.
See Microsoft's [UPDATE STATISTICS specification](https://learn.microsoft.com/en-us/sql/t-sql/statements/update-statistics-transact-sql)
and [recorded verification](../docs/compatibility.md#sql-server-statistics-verification).

## Routine permissions

SQL Server 2005+ reads explicit permissions on T-SQL procedures (P), scalar
functions (FN), inline table-valued functions (IF) and multistatement table-valued
functions (TF) into RoutinePrivilege. Use the same permission API:

```java
import dev.sqlapp.data.schemas.RoutinePrivilege;

RoutinePrivilege permission = new RoutinePrivilege().setSchemaName("dbo")
    .setObjectName("calculate_total").setGranteeName("app_reader").setPrivilege("EXECUTE");
SqlServerPermissions.apply(connection, permission);
SqlServerPermissions.revoke(connection, permission);
```

The reader joins sys.database_permissions, sys.objects, schemas and principal
names in one query, with class=1/minor_id=0 and the four routine kinds above.
The common reader's objectName filter is supported; advanced callers can cast to
SqlServer2005RoutinePrivilegeReader and setSchemaName for a schema filter. Names
remain schema-qualified model identities, including case-sensitive and quoted
names. The same SQL routine permission rows are no longer also returned in
ObjectPrivilege. CLR procedures/functions/aggregates and extended procedures
keep their earlier object-permission reading and remain outside generation.
Permissions use native schema/object identity; numbered procedure-specific
identities are not synthesized. Table-valued-function column exceptions are not
added to the permission generator.

GRANT, DENY, REVOKE, grantor AS, WITH GRANT OPTION and explicit CASCADE use the
same validators/generators as table/view permissions. The metadata OBJECT_TYPE
selects the vocabulary: procedures allow EXECUTE, scalar functions EXECUTE and
REFERENCES, and table-valued functions SELECT, REFERENCES, INSERT, UPDATE and
DELETE. All four kinds also allow ALTER, CONTROL, TAKE OWNERSHIP and VIEW
DEFINITION. A permission statement does not make a function writable; the server
still governs valid actions. supportsRoutinePermission(kind, permission) exposes
this generator vocabulary without checking authorization. With no metadata kind,
offline generation accepts the union, while the connection API checks against
the actual native target kind before DCL. Newer permission names and ALL fail
instead of being broadened. A distinct specificName is rejected because SQL
Server permissions target one schema/object identity; an equal, redundant
specificName is preserved through XML and accepted. hierarchy keeps its shared
default true; false is unsupported.

State, grantor, grantee, grantability and native kind survive Schema XML. Hidden
principal names are not replaced with the acting user; provide missing names
explicitly. Metadata remains subject to native visibility and does not expand
fixed-role/inherited permissions or supply permission timestamps. The execution
API checks catalog identity, preserves the input/session and caller transaction,
and returns executed SqlOperation objects. Create routines/principals and
establish grantors' rights first; preserve grant-chain order and use the caller's
transaction when a replay group must be atomic. No grant-chain planner,
permission diff, implicit cascade or security configuration change is added.
SQL Server 2000, shared XML/YAML formats, dependencies and version resolution are
unchanged. Existing object/column permission entry points keep their scope.

See Microsoft's [object permissions](https://learn.microsoft.com/en-us/sql/t-sql/statements/grant-object-permissions-transact-sql)
and [object kinds](https://learn.microsoft.com/en-us/sql/relational-databases/system-catalog-views/sys-objects-transact-sql),
plus [recorded verification](../docs/compatibility.md#sql-server-routine-permission-verification).

## Table, view and column permissions

SQL Server 2005+ supports explicit table/view permissions through ObjectPrivilege
and column permissions through ColumnPrivilege. The common entry point applies
one permission in the current database:

```java
import dev.sqlapp.data.db.dialect.sqlserver.util.SqlServerPermissions;
import dev.sqlapp.data.schemas.ObjectPrivilege;

ObjectPrivilege permission = new ObjectPrivilege().setSchemaName("dbo")
    .setObjectName("items").setGranteeName("app_reader").setPrivilege("SELECT");
SqlServerPermissions.apply(connection, permission);
SqlServerPermissions.revoke(connection, permission);
```

Objects and database principals must already exist. Schema and object names are
separate raw identifiers; column and principal names use the same bracket quoting
and validation. The supported object permissions are ALTER, CONTROL, DELETE,
INSERT, REFERENCES, SELECT, TAKE OWNERSHIP, UPDATE and VIEW DEFINITION. Column
permissions are SELECT, UPDATE and REFERENCES. ALL, newer/vendor-specific names
such as UNMASK and other object kinds require separate explicit DDL rather than
being silently mapped to a broader permission. The connection API checks that
the target is a table/view and that an explicit catalogName resolves to the
current database. Raw factories require the caller to select the intended DB.

The apply overloads use the modeled PrivilegeState: null/Grant generates GRANT,
Deny generates DENY and Revoke generates REVOKE, including column exceptions.
The registry exposes the same apply behavior under SqlType.GRANT. SqlType.REVOKE
and the revoke overloads explicitly remove the identified permission, regardless
of the recorded state, including its grant option. isGrantable=true adds WITH
GRANT OPTION only for GRANT; contradictory DENY/REVOKE states fail application.
A grantorName generates AS with the quoted database principal name. Omitting it
on a hand-authored model uses native grantor selection. Metadata always retains
the visible grantor name; if a read row has a hidden grantor, explicitly supply
it before replay. Source principal/object IDs are not used for target identity.

No cascading action is implicit. Advanced callers may set specifics.CASCADE to
the string true for DENY or REVOKE, accepting native effects on downstream grants;
otherwise dependent grants can make the operation fail. Other specifics are
rejected except the reader's OBJECT_TYPE metadata. Revoking just the grant option
without revoking the permission is outside this API. Table/view permissions use
the shared model's default hierarchy=true because they apply to columns, including
future columns; hierarchy=false is rejected. Per-column exceptions remain separate
objects. specificName is not used for these securables and is rejected.

The readers use one joined query each. Object rows are restricted to class=1,
minor_id=0; column rows to class=1 and actual columns. Schema/object/column filters
are honored without per-object queries. They retain state, grantor, grantee,
grantability and OBJECT_TYPE through Schema XML. Permission creation/modification
times are not supplied by the catalog and are not inferred from object timestamps.
Other object permissions remain readable but are rejected by these table/view
factories; supported T-SQL routine rows now use RoutinePrivilege instead. Metadata visibility remains native and may hide rows or principal
names: restricted results are not a complete inventory. VIEW DEFINITION or the
appropriate security visibility permissions (including VIEW SECURITY DEFINITION
on newer servers) are needed for a complete authorized audit. Fixed-role and
inherited permissions are not expanded into explicit rows.

The API preserves the caller's transaction, autocommit and session database and
returns the executed SqlOperation list. Native authorization, grantor impersonation
and dependency failures propagate. No membership or other permission set is
reconciled. For XML replay, create objects/principals and establish grantors' rights
first, apply object permissions before column exceptions, and preserve any grant
chain ordering. Use a caller-owned transaction when the full replay must roll back
on failure. SQL Server's column GRANT can override a table DENY under its native
rules; a column REVOKE exception is different from DENY. The API preserves these
states and lets the server evaluate effective permissions.

Schema/database/server permissions, permission diffs, automatic grant-chain
planning and effective-permission computation are outside this extension. SQL
Server 2000 keeps its older behavior. No shared model/XML/YAML format, dependency,
task or version-resolution change is made. Azure services remain unverified.
See Microsoft [GRANT](https://learn.microsoft.com/en-us/sql/t-sql/statements/grant-object-permissions-transact-sql),
[DENY](https://learn.microsoft.com/en-us/sql/t-sql/statements/deny-object-permissions-transact-sql),
[REVOKE](https://learn.microsoft.com/en-us/sql/t-sql/statements/revoke-object-permissions-transact-sql)
and [permission catalog](https://learn.microsoft.com/en-us/sql/relational-databases/system-catalog-views/sys-database-permissions-transact-sql)
references, and [recorded verification](../docs/compatibility.md#sql-server-object-and-column-permission-verification).

## Database role creation and deletion

SQL Server 2005+ reads user-defined database roles and generates object-level
CREATE/DROP. The common entry point uses the executing database principal as
owner, following the native default:

```java
import dev.sqlapp.data.db.dialect.sqlserver.util.SqlServerRoles;

SqlServerRoles.create(connection, "app_reader");
SqlServerRoles.drop(connection, "app_reader");
```

The model overload accepts a Role and composes the existing SQL factory registry;
returned SqlOperation objects retain the executed SQL. Set the optional
`role.getSpecifics().put("owning_user_name", "owner_principal")` to preserve or
choose an owner (a database user or role, not a schema or server login).
Names are raw identifiers, quoted as one bracket-delimited part, including dots,
Unicode and embedded closing brackets. Names and owners need 1..128 UTF-16 units,
without control characters or malformed Unicode. The API does not parse supplied
names as multipart SQL.

The API operates in the current database, checks an explicit catalogName against
the server's resolved database identity and never switches databases. For a
cross-database replay, explicitly rebind the model to the intended target database
or select the matching connection. Raw/offline factories emit unqualified
CREATE/DROP ROLE; the caller must execute them in the intended database. The
connection API preserves the input model, session context and caller transaction;
it does not change autocommit, commit or roll back. Errors for missing or
duplicate roles and insufficient permissions propagate.

The existing reader fetches principals and owners in one joined catalog query,
without per-role SELECTs. Metadata retains type=DATABASE_ROLE or APPLICATION_ROLE,
owning_user_name, owning_principal_id and is_fixed_role in specifics; the source
principal ID is also retained as metadata. IDs are local runtime information and
are not used to identify principals when recreating a role. The type and owner
name survive Schema XML. If the owner row is hidden by metadata permissions, an
owner ID without an owner name is not replayed as the executing user: supply the
owner explicitly. Unclassified metadata with an ID also needs an explicit
DATABASE_ROLE type before generation.

CREATE requires CREATE ROLE or suitable administrative permission. Naming a
different owner requires the corresponding impersonation/role ownership
permissions. DROP requires ALTER ANY ROLE, CONTROL on that role or an applicable
administrative role. Metadata visibility is restricted by native permissions;
ALTER ANY ROLE or membership exposes user-defined roles, and access to owner
principals is separately controlled. A restricted account's list is not a complete
inventory. See Microsoft's [CREATE ROLE](https://learn.microsoft.com/en-us/sql/t-sql/statements/create-role-transact-sql),
[DROP ROLE](https://learn.microsoft.com/en-us/sql/t-sql/statements/drop-role-transact-sql)
and [database principals](https://learn.microsoft.com/en-us/sql/relational-databases/system-catalog-views/sys-database-principals-transact-sql)
references.

Fixed database roles and public are protected. Application roles remain readable,
but their passwords are not exported and their CREATE/DROP is rejected rather
than converted to an ordinary role. Server roles, role renaming/ownership changes,
permission grants and extended properties are outside this lifecycle extension.
[Database role membership](#database-role-membership) is available separately from 2012. For CREATE, unsupported
options, grantable=true and remarks fail generation. A role with members or owned
securables cannot be dropped until the caller explicitly resolves those native
dependencies; DROP does not automatically revoke memberships, transfer ownership or remove
owned objects. SQL Server 2000 keeps its existing reader and no new role factory.
There is no shared model/XML/YAML format, dependency or task change. Azure SQL
Database/Managed Instance use the existing SQL Server dialect path; live service
verification is not included. See [recorded verification](../docs/compatibility.md#sql-server-database-role-verification).

## Database role membership

SQL Server 2012+ reads and generates direct database-role memberships with
ALTER ROLE ADD MEMBER / DROP MEMBER. The existing high-level API handles one edge:

```java
SqlServerRoles.addMember(connection, "app_reader", "app_user");
SqlServerRoles.removeMember(connection, "app_reader", "app_user");
```

Both database principals must already exist. A database user or user-defined role
can be a member, so nested roles use the same entry point. Fixed database roles
can be targets where native permissions permit; public membership is implicit and
cannot be changed. This does not create users, roles or logins. Names use the same
raw-identifier validation/quoting as role creation, never multipart SQL parsing.

For XML replay, pass each RoleMember to the addMember/removeMember overloads;
the registry maps SqlType.GRANT/REVOKE to the same factories. Create all required
roles and users before adding edges. Only the specified direct edge changes;
other memberships and direct object permissions are untouched. Transitive edges
and public membership are not materialized. Recreating roles/memberships does not
restore separate permission grants. Each returned SqlOperation list retains the
executed DDL. The API preserves caller-owned transactions, session context and
autocommit and checks an explicit catalogName against the current database.
Use a caller-owned transaction for a multi-edge restore that must be atomic;
this API does not silently reconcile or replace an entire membership set.

The existing reader joins sys.database_role_members and database principals in
one query, including filtered reads by grantee. It preserves direct user/role
names through Schema XML without new fields or per-edge queries. Native metadata
visibility still applies: an account can see its own memberships; viewing other
memberships needs database VIEW DEFINITION or an applicable administrative role,
and principal visibility can further limit the joined names. Restricted results
are not a complete inventory. See Microsoft's
[membership catalog](https://learn.microsoft.com/en-us/sql/relational-databases/system-catalog-views/sys-database-role-members-transact-sql).

Adding/removing members requires ALTER on the target role, ALTER ANY ROLE or an
applicable administrative membership; fixed-role changes additionally require
db_owner membership. Native rules govern principal types, circular nesting,
missing principals and repeated add/remove operations, and failures propagate.
ADMIN OPTION, per-user default-role settings and arbitrary membership specifics
are rejected on both operations. Server-role membership, permission grants,
role activation policy and automatic dependency resolution are outside scope.
See [ALTER ROLE](https://learn.microsoft.com/en-us/sql/t-sql/statements/alter-role-transact-sql).

SQL Server 2000–2008/R2 retains metadata-only membership support. No deprecated
stored-procedure fallback is added. Azure SQL Database/Managed Instance use the
existing SQL Server dialect path but are not tested against a live service.
Shared Schema XML/YAML, version resolution, dependencies and Gradle tasks are
unchanged. See [recorded verification](../docs/compatibility.md#sql-server-role-membership-verification).

## Synonyms (SQL Server 2005 and later)

Synonyms support metadata reading, CREATE, DROP and target changes through the
regular Schema diff. SQL Server 2000 remains unsupported for synonyms. The
reader keeps the complete one- to four-part base object name in `objectName`;
generation decodes and quotes each part, including escaped brackets, dots inside
quoted names and omitted middle qualifiers such as `database..object`.
For hand-authored models, set `objectSchemaName` and `objectName` to separate raw
schema and object identifiers, or leave `objectSchemaName` unset and use a
multipart identifier in `objectName`. `dbLinkName` is not used; remote targets
use a four-part `objectName`. The target need not exist at CREATE time.

There is no ALTER SYNONYM statement. A target change generates DROP followed by
CREATE and a SQL warning about lost object permissions. Reapply synonym grants
after replacement; explicit ownership and extended properties are not restored
either. Execute both statements in a caller-owned transaction when atomic
replacement is required. Rename and schema/catalog moves are rejected by the
replacement factory. A no-op diff emits no SQL. Invalid or missing targets fail
before any replacement operations are returned.

CREATE requires CREATE SYNONYM permission and ownership of the destination
schema or ALTER permission on it; DROP requires ownership or appropriate
CONTROL/ALTER SCHEMA permission. See Microsoft's
[CREATE SYNONYM](https://learn.microsoft.com/en-us/sql/t-sql/statements/create-synonym-transact-sql)
and [DROP SYNONYM](https://learn.microsoft.com/en-us/sql/t-sql/statements/drop-synonym-transact-sql)
references. Azure SQL Database and Azure SQL Managed Instance are not verified
by the local container test; their remote/cross-database target restrictions
still apply. SQL Server 2005–2016 is covered by version-boundary SQL tests, not
live-engine execution of this feature.

On 2026-12-30, `SqlServerSynonymDockerTest` passed on disposable SQL Server 2017
and 2025 containers: metadata/CREATE round trips, quoted multipart names,
target changes, missing CREATE permission, grant loss and caller rollback.
The test does not verify access to a remote linked-server target.

## sqlapp Transform {#sqlapp-transform}

SQL Server 2016+ supports VIEW, TABLE and INCREMENTAL migration models through
the regular command/Gradle entry point. See the
[model guide](../docs/gradle-plugin/migration-models.md#sql-server-models) for YAML.
Older dialect resolution and metadata readers are unchanged.

`storage` defaults to `default` (rowstore); `rowstore` and `columnstore` are optional
TABLE/INCREMENTAL overrides. Columnstore creates a clustered columnstore index
and a separate nonclustered primary key. SQL generation now honors explicit
BTree/Clustered unique-constraint index types; omitted types retain existing DDL.
No Schema XML format or dependency change is required.

SQL Server 2005+ VARCHAR(MAX)/VARBINARY(MAX) lengths are corrected to 2147483647
bytes (previously 2147483646). This prevents maximum-length VARBINARY from falling
back to IMAGE. NVARCHAR(MAX) uses 1073741823 UTF-16 units. Existing serialized
metadata or fingerprints that explicitly contain the former incorrect MAX length
may change when reread; the SQL Server 2000 type registration is unchanged.

The executor owns no commit: the model runner commits DDL, rows, lineage and data
tests together. Output ownership and lineage use the `sqlapp.transform` extended
property, preserving ordinary comments. Existing managed tables retain object
identity, indexes, grants and dependent views during compatible refreshes.
Structural changes require explicit `rebuildStructure`; incremental models also
require `fullRefresh`. Changes to columns, keys, kind or rowstore/columnstore
drop and recreate the output in the same transaction. Selected managed dependent
views are dropped deepest first and recreated later in model order. Unselected,
unmanaged, schema-bound or encrypted views and other dependent objects refuse
the rebuild. Existing unsupported table features still refuse the run.

Tree steps run in the same transaction. The tables that steps write join the
schema application locks and the `TABLOCKX` locks of the outputs, in one order,
and are checked under them before any change: an existing user table, not a
model output, not memory-optimized. `REPLACE` deletes children first and refuses
incoming foreign keys from unwritten tables, triggers, security policies,
system versioning, FileTables, ledger tables and foreign-key cycles. There is no
per-step savepoint: `XACT_ABORT` ends the transaction on an engine error and the
runner rolls back the run. Verified on SQL Server 2022 by
`SqlServerTransformTreeStepTest` in `sqlapp-core-dialect-test`.

The command review and model result report dependent views and losses: additional
indexes, check constraints, statistics, permissions, extended properties/comments,
explicit owners and custom storage/compression options. Only the requested columns,
primary key, storage mode and sqlapp ownership/lineage are recreated. Query stages
are validated before dropping anything; later model/data-test failures roll back
DDL, data, ownership markers and the original grants/indexes together.

Dependency, permission and loss metadata is fetched with three set-based catalog
queries per snapshot, rather than per dependent object. Known declared changes
are reviewable before execution; inferred output changes are detected at build
time and reported in the model result. The inventory covers database-local
expression dependencies and synonyms, including three-part names targeting the
current database. Dynamic SQL, incoming references from other databases and
concurrent external DDL require coordination outside sqlapp. See Microsoft's
[dependency catalog reference](https://learn.microsoft.com/en-us/sql/relational-databases/system-catalog-views/sys-sql-expression-dependencies-transact-sql)
for the visibility and resolution boundaries.

Rebuilds also require SELECT on `sys.sql_expression_dependencies`, plus ALTER
on each affected schema or CONTROL on each dropped object (or the corresponding
DDL administrator role). Creation permissions are still required for the new
objects. The shared `MigrationModelRebuildPlan` formats refusals/losses for both
SQL Server and PostgreSQL; PostgreSQL catalog queries and rebuild execution are
unchanged.

For an existing execution principal and a dedicated output schema, the following
grants support table/view creation, compatible refresh and structural rebuild
without membership in db_owner. Grant input access separately when inputs live
in other schemas. This permission set is verified with a loginless database user
on SQL Server 2022, including a rowstore-to-columnstore rebuild and dependent views.

```sql
GRANT VIEW DEFINITION TO [transform_runner];
GRANT SELECT ON sys.sql_expression_dependencies TO [transform_runner];
GRANT CREATE TABLE, CREATE VIEW TO [transform_runner];
GRANT ALTER, SELECT, INSERT, UPDATE, DELETE ON SCHEMA::[mart] TO [transform_runner];
```

Missing drop privileges or dependency-catalog read permission refuses the rebuild
before any output is dropped. A metadata DENY on another schema does not allow a
hidden dependent view to be silently excluded: incomplete dependency metadata
also refuses the rebuild. `SqlServerModelRebuildIntegrationTest` verifies these
failure paths while confirming that the original output and dependent views remain.

Preflight batches requested objects in groups of 400, then reads columns and keys
per batch, rather than issuing a catalog query per output. Database VIEW DEFINITION
is required to see all unsafe dependencies. Inputs are described with
`sys.sp_describe_first_result_set` without executing the query; the SELECT is then
executed once into a local raw stage. Unsupported result descriptions fail
explicitly. Supported scalar outputs include numeric, character, binary, UUID and
date/time types; vendor JSON, XML, spatial, vector and user-defined types are not
supported. Binary outputs need an explicit length. Intentional lossy conversions
belong in the SELECT. Character lengths follow SQL Server byte/UTF-16 semantics.

Fixture unit tests preserve Unicode and bit values. Accepted-values data tests
render Unicode and boolean literals with T-SQL syntax; expression data tests
use CASE to reject false and unknown predicates. Model SQL rejects trailing
write/DDL statements even when they are not separated with semicolons.

Schema application locks serialize sqlapp runs and existing table locks prevent
concurrent writes while validating/publishing. External DDL should be coordinated
with the run. Lock timeout defaults to 3000 ms. AUTO replacement resolves to DELETE;
TRUNCATE is an explicit alternative subject to server restrictions. INCREMENTAL
uses UPDATE followed by INSERT, including keys-only models. Required SET options
and LOCK_TIMEOUT are restored only after a confirmed commit/rollback. Transaction
evidence includes engine/version, replacement and timeout, but no authoritative
server transaction ID/outcome query; discard connections with uncertain outcomes.

Opt-in tests use `SQLAPP_TEST_SQLSERVER_MODELS_URL`,
`SQLAPP_TEST_SQLSERVER_MODELS_USER` and `SQLAPP_TEST_SQLSERVER_MODELS_PASSWORD`.
They create uniquely named schemas and objects in an explicitly authorized test
database. `SqlServerMigrationModelExecutorIntegrationTest` covers native behavior;
`SqlServerMigrationModelsIntegrationTest` covers YAML and whole-run rollback.
The current recorded run uses SQL Server 2022 CU20 (16.0.4205.1); SQL Server 2016
is the implementation boundary, not a recorded native verification result.

## System-versioned temporal tables (SQL Server 2016 and later)

Temporal metadata uses the existing shared Schema model; no additional core API
or XML format is required:

```java
Table table = new Table("Account").setSchemaName("dbo");
table.getColumns().add(new Column("id").setDataType(DataType.INT).setNotNull(true));
table.setPrimaryKey("PK_Account", table.getColumns().get("id"));
table.getColumns().add(new Column("ValidFrom").setDataType(DataType.TIMESTAMP)
        .setNotNull(true).setHidden(true));
table.getColumns().add(new Column("ValidTo").setDataType(DataType.TIMESTAMP)
        .setNotNull(true).setHidden(true));
table.getTemporalPeriods().add(new TemporalPeriod("SYSTEM_TIME")
        .setPeriodType(TemporalPeriodType.SYSTEM_TIME)
        .setStartColumnName("ValidFrom").setEndColumnName("ValidTo"));
table.toSystemVersioning();
```

Use the dialect SQL factory registry with `SqlType.CREATE`. The period columns
must be distinct, non-null `datetime2` columns; the current table requires a
primary key. `DataType.TIMESTAMP` maps to `datetime2` in this dialect.

By default SQL Server creates an anonymous history table. To preserve a specific
history identity, set both `historyTableSchemaName` and `historyTableName` on
`SystemVersioning`. The history schema must exist. An existing compatible history
table is reused with `DATA_CONSISTENCY_CHECK = ON`.

CREATE produces separate table creation and versioning enable operations. Execute
all returned operations, in order. Table collection, Schema and Catalog CREATE
plans defer versioning enable operations until their tables have been created,
including history tables modeled explicitly or in another schema. Individually
generated table plans should likewise create explicit history tables first.

The metadata readers obtain period column names and history identity with joins
in the existing table query, without per-table queries. Hidden flags are read
from the column query. A period retained with versioning disabled remains in the
model with `enabled=false`; a history table is read as a regular table, with
`temporal_type=HISTORY_TABLE` retained as supplemental metadata.

Table DROP disables versioning before dropping the current table, and retains
history unless its deletion is explicitly requested. For a DROP table collection,
all versioning disable operations precede the table drops. Generation does not
execute SQL or start a transaction.

Temporal ALTER supports toggling `SystemVersioning.enabled` on an existing
SYSTEM_TIME period and toggling `Column.hidden` for its start/end columns. Hidden
changes use `ALTER COLUMN ... ADD/DROP HIDDEN` without interrupting versioning.
Re-enabling requires an explicit history schema and table name. If the disabled
model was freshly read, supply the former history identity explicitly; SQL Server
no longer exposes that relationship after versioning is disabled. An already
recorded history identity cannot be changed by this automatic ALTER path.

ALTER also supports adding a SYSTEM_TIME period on existing, non-null datetime2
columns, optionally enabling versioning afterward. Removing the period disables
versioning first when needed and removes HIDDEN flags before DROP PERIOD. To
remove a period, clear `temporalPeriods`, set `systemVersioning` to null, and set
its former period columns to `hidden=false`. The columns, their values, and the
history table are retained. Existing row values are validated by SQL Server;
the generator does not backfill or rewrite them. Execute the plan in a transaction
if the application requires the multi-statement transition to be atomic.

While versioning remains enabled, ALTER can also append ordinary nullable columns
of these built-in model types: INT, BIGINT, VARCHAR, NVARCHAR, DECIMAL, DATE,
TIMESTAMP (datetime2), VARBINARY and BOOLEAN (bit). Length and scale settings are
supported. SQL explicitly includes NULL; SQL Server propagates the addition to the
history table. Existing current/history values are retained and the new values
are NULL. This path excludes memory-optimized tables, explicit vendor type names,
defaults, computed expressions, identity, constraints and other advanced column
properties.

ALTER also permits expansion of existing bounded VARCHAR, NVARCHAR
and VARBINARY columns while versioning stays enabled. The upper bound is 4000
for NVARCHAR and 8000 for VARCHAR/VARBINARY. Nullability and collation are restated
explicitly; existing defaults and checks are retained without recreation.
Shrinking, transitions to/from MAX, generated/masked/sparse columns,
memory-optimized tables, and unrelated changes are rejected.

NOT NULL may be relaxed to NULL for ordinary columns of the same supported
built-in model types. Type, length, scale and collation are preserved. Primary-key
and period columns cannot be made nullable, and NULL-to-NOT-NULL changes require
explicit verification of current and historical data and are rejected here.

While versioning stays enabled, one table diff may combine ordinary nullable
column additions, bounded length expansions, nullability relaxation and period
Hidden changes. The complete diff is validated before any SQL is returned. The
plan emits existing-column alterations, appended columns, then Hidden changes;
versioning is never disabled. Generation leaves both input Schema models intact.
Execute all returned operations in order. The caller manages transactions and
SQL execution errors; generation neither guarantees atomicity nor hides failures.

For example, with a metadata-read `original` table and its clone `target`:

```java
target.getColumns().get("Description").setLength(200).setNotNull(false);
target.getColumns().get("ValidFrom").setHidden(true);
target.getColumns().add(new Column("ExtraNote").setDataType(DataType.NVARCHAR).setLength(100));
SqlFactory<Table> alter = registry.getSqlFactory(target, SqlType.ALTER);
List<SqlOperation> plan = alter.createDiffSql(original.diff(target));
```

Replacing a period, deleting/renaming columns, changing data types, changing
history identity, or modifying unrelated table properties is rejected explicitly.
Structural changes cannot be combined with a versioning enable/disable transition
or period addition/removal. Such migrations must disable versioning and migrate
current and history tables explicitly. Ledger
features and restoration of historical row data are outside this support.
SQL Server versions before 2016 reject temporal configuration; their metadata
queries remain unchanged. Period columns require matching datetime2 precision
from 0 to 7; blank history identifiers and self-referencing history are rejected.

## History retention (SQL Server 2017 and later)

Use the optional dialect helper; the setting is stored in the existing
`SystemVersioning.specifics` and survives Schema XML serialization:

```java
SqlServerTemporalOptions.historyRetentionPeriod(table.toSystemVersioning(), "6 MONTHS");
```

Accepted values are `INFINITE` or a positive integer followed by DAYS, WEEKS,
MONTHS or YEARS (singular forms and case/whitespace variations are normalized).
An omitted setting on initial creation leaves SQL Server's INFINITE default.
SQL Server 2016 rejects this option; its metadata SQL does not reference the
new catalog columns. SQL Server 2017, 2019 and 2022 readers fetch the setting
in the existing table query without additional per-table queries.

An active temporal table's retention can be changed with the same table ALTER
entry point, including in a combined column/Hidden change plan. This emits
`SYSTEM_VERSIONING = ON (HISTORY_RETENTION_PERIOD = ...)` without disabling
versioning or reassigning the history table. To remove a finite limit, explicitly
set INFINITE; silently deleting the setting from a changed model is rejected.

SQL Server resets retention when versioning is disabled. If the disabled model
is read again, supply the desired history identity and retention explicitly
before re-enabling; the former retention cannot be recovered from that metadata.
Re-enabling may explicitly restore or choose the desired retention together with
the history identity. Disabling may clear the retention setting, reflecting the
engine reset, but cannot apply a new policy while versioning is off.
A table with a SYSTEM_TIME period and no systemVersioning object is treated as
versioning disabled; it may be enabled through the same ALTER entry point.
Unknown SystemVersioning specifics and configuration without a period are rejected
rather than silently ignored.

A finite policy makes aged history eligible for SQL Server's background cleanup.
Cleanup also depends on the database-level TEMPORAL_HISTORY_RETENTION flag and
an appropriate history-table clustered index. The dialect does not change the
flag, invent a finite policy, run SQL or delete data. SQL Server validates the
existing history index when the generated SQL is executed.

Reference: [Microsoft Learn — Temporal history retention](https://learn.microsoft.com/en-us/sql/relational-databases/tables/temporal/manage-retention).

Unit tests cover DDL, validation, XML preservation and version boundaries.
Opt-in SQL Server Testcontainers metadata audits also exercise recreation against
an existing history table, combined ALTER propagation, history-column length and
nullability, and retention of current/historical row data. They are opt-in and
must be run against an explicitly authorized test database/container.

Syntax reference: [Microsoft Learn — Create a system-versioned temporal table](https://learn.microsoft.com/en-us/sql/relational-databases/tables/temporal/create).

## Partition Function and Scheme changes (SQL Server 2005 and later)

The SQL factory registry supports DROP PARTITION FUNCTION and DROP PARTITION
SCHEME. A deleted PartitionFunction diff produces the same DROP operation as the
explicit DROP entry point. `dropIfExists` uses the matching sys catalog guard,
including on older versions without newer DROP syntax.

Modified PartitionFunction diffs support boundary value changes: removed values
produce MERGE RANGE and added values produce SPLIT RANGE. Name, input type,
length/precision, RANGE LEFT/RIGHT and other non-boundary changes are rejected
explicitly instead of silently yielding incomplete SQL. Input models are unchanged.

DROP never cascades to dependent schemes, tables or indexes. Remove dependencies
explicitly before executing it. SQL Server enforces those dependencies at execution.
A SPLIT on a function used by schemes also requires the appropriate NEXT USED
filegroup configuration; the generator does not guess filegroups or move data.
No SQL is executed by generation. Callers manage transactions and propagate any
execution errors. Opt-in database tests cover boundary changes, scheme dependency
failure, scheme/function deletion and repeated guarded DROP.

### Partition scheme of a table

A table diff that adds, removes or changes the partition scheme or partitioning
column is applied only through the clustered index: give the target table a
clustered index (not a primary key or unique constraint) with the same scheme and
column, and the index difference creates that index there. To make a table nonpartitioned, the
clustered index must name its filegroup. Any other change of the placement fails
with an `IllegalArgumentException` instead of being ignored;
`setSkipPartitionChanges(true)` of `DefaultSchemaEqualsHandler` leaves it out with a
warning comment. Constraint changes in the same table diff are always generated.

### NEXT USED for Partition Schemes

Use explicit settings in the existing PartitionScheme model:

```java
SqlServerPartitionOptions.nextUsed(targetScheme, "FilegroupName");
SqlFactory<PartitionScheme> alter = registry.getSqlFactory(targetScheme, SqlType.ALTER);
List<SqlOperation> plan = alter.createDiffSql(originalScheme.diff(targetScheme));
```

`clearNextUsed(scheme)` explicitly removes the assignment; simply deleting the
Specifics key from a changed model is rejected. Missing configuration means no
explicit override, while an empty NEXT_USED value is an explicit clear.
CREATE restores an explicit setting through a following ALTER operation.
Filegroup identifiers are quoted, including PRIMARY and names with spaces.

The metadata reader preserves the existing destination mapping list and obtains
NEXT USED from the first destination after the function's current partition
count. An absent NEXT USED is retained as an explicit clear so recreating an
ALL TO scheme does not accidentally restore a previously cleared assignment.
This uses the existing set-based query with no additional SELECT per scheme.

ALTER diffs support NEXT USED only; changing the function or existing placement
requires an explicit migration. Execute NEXT USED on every associated scheme
before each SPLIT. A SPLIT can consume the assignment, so multiple SPLITs may need
repeated assignments. Generic Catalog diffs do not plan this sequence or infer
filegroups. The opt-in integration audit covers clear/set, SPLIT with a scheme,
metadata retrieval, and constant query counts for one or many schemes.

### Boundary metadata round trips

SQL Server 2005+ readers retain functions with zero boundaries and distinguish
an absent joined boundary row from a genuine SQL NULL boundary. Values use the
shared dialect literal formatter, preserving Unicode, embedded quotes, trailing
spaces and binary literals. Decimal precision is read from declared precision,
not the storage byte length. The type join selects the built-in type so unrelated
alias types cannot duplicate function rows. Retrieval remains set-based.

The shared PartitionFunction validator recognizes unquoted SQL NULL separately
from quoted text, allowing numeric NULL boundaries to survive Schema XML loading.
No public API or XML structure changes are required. Opt-in database tests exercise
read/XML/recreate/read for empty, NULL, Unicode, binary and decimal boundaries,
plus constant query counts for one or many functions.

### Foreign key metadata (SQL Server 2005+)

Composite foreign key columns retain their declared constraint order, even when
it differs from the table column order. Readers preserve `is_not_trusted` and
`is_not_for_replication` in the existing constraint `specifics`, alongside the
enabled state. These attributes survive Schema XML serialization and DDL
recreation. Metadata retrieval uses the existing set-based query without
additional per-constraint queries.

### CHECK and foreign key DDL (SQL Server 2005+)

Use the existing Schema model and CREATE/ALTER table factories. No additional
configuration wrapper is required. Both CHECK and foreign key constraints use:

```java
constraint.setEnabled(false); // omit for an enabled constraint
constraint.getSpecifics().put("is_not_trusted", "true");
constraint.getSpecifics().put("is_not_for_replication", "true");
```

The two specifics accept `true`, `false`, `1`, and `0` (boolean words are case
insensitive). Missing values mean trusted and ordinary replication enforcement;
a disabled constraint with no explicit trust setting is created untrusted.
An explicitly disabled but trusted constraint, invalid boolean text, or an
unnamed constraint requiring a subsequent state change fails clearly.

Standalone constraint CREATE and table ALTER add trusted constraints with
`WITH CHECK`, and untrusted/disabled constraints with `WITH NOCHECK`. Disabled
constraints are then disabled by name. Table CREATE emits inline constraints
and restores their states afterwards; an enabled untrusted constraint is disabled
and re-enabled without validating existing data. NOT FOR REPLICATION is emitted
at the proper position for each constraint kind. Trusted recreation on an
existing table validates data and may fail if the rows violate the constraint.

Column CHECK names and attributes are retained too. Existing column CHECK changes
use named constraint operations, not ALTER COLUMN. State-only changes use
CHECK/NOCHECK in place, and restoring trust uses `WITH CHECK CHECK CONSTRAINT`
so validation failure does not first drop the constraint. Definition/name/replication
changes recreate the constraint; execute that operation list in a transaction
when atomic restoration is required. Their state changes are recognized by
shared Schema differences, including schema-level ALTER. Dropping a column drops
its named column CHECK first. Changing a checked column's stored definition and
its CHECK together is rejected; remove the CHECK, alter the column, then restore
the CHECK in separate migrations. An unnamed existing CHECK must first be read
from the database to resolve its assigned name. Temporal column CHECK alterations
remain unsupported and fail explicitly.

The common Column clone now copies CHECK constraints independently and retains
ownership. The common difference model additionally compares the complete column
CHECK, while preserving the existing expression difference. Public method
signatures are unchanged. Simple column CHECKs retain the existing `check` XML
attribute; named or stateful column CHECKs use an optional `checkConstraint` child
to preserve the full model. Existing XML remains readable. Differences can now report
previously missed column CHECK state/name changes. Unit tests cover resolver
versions 2005 through 2022. Opt-in database tests check metadata/XML/recreation,
constraint enforcement, composite key order, and constant metadata query counts.

### Metadata recreation safeguards

Temporal catalog self-joins qualify current-table storage columns, avoiding
ambiguous-column errors on SQL Server 2016 and later. SQL Server 2008 and later
readers use catalog `scale` for the fractional-second precision of `time`,
`datetime2`, and `datetimeoffset`; storage byte length is not SQL type precision.
Partition scheme reference collections preserve repeated filegroup destinations
in order during bulk addition, cloning, and Schema XML round trips.
Full table metadata reads retain CHECK constraints in the table constraint
collection, using its complete enabled/trust/replication state; duplicate column
projections are removed. Foreign key `None` and `Restrict` actions generate SQL
Server's `NO ACTION` syntax.

### Native type and DDL round-trip corrections

SQL Server 2000 and later resolve both `timestamp` and `rowversion` as binary
row-version columns. SQL Server 2008 and later keep these names distinct from
`datetime2` and `datetimeoffset`. Re-extract metadata previously read as a date/time
type before generating replacement DDL; existing Schema XML is not automatically
reinterpreted.

CREATE preserves explicit IDENTITY seed/increment and, from SQL Server 2008,
nullable SPARSE columns. Unsupported SPARSE combinations fail explicitly.
SQL Server 2012 and later emit FileTable CREATE operations with optional directory
and filename collation settings. These still require the server/database FILESTREAM
configuration. Change-tracking ALTER operations support enable, disable and
`TRACK_COLUMNS_UPDATED` changes from SQL Server 2008.

From SQL Server 2005, column renames use `sys.sp_rename`. DEFAULT changes drop and
add constraints separately from ALTER COLUMN. Readers retain the assigned DEFAULT
name in column `specifics.default_name`; older Schema models can omit it, in which
case the generated SQL resolves it from the current database catalog and reports
an error when the expected constraint is missing. Execute multi-operation changes
in a transaction when atomicity is required.

SQL Server MERGE generation separates composite OUTPUT keys and omits UPDATE when
no mutable columns remain. Identity-only inserts use DEFAULT VALUES. Routine
argument metadata uses character lengths for Unicode types and fractional-second
precision for time types. Public Java signatures and XML configuration formats
are unchanged.

### Metadata comments, table options and MERGE locking

SQL Server 2005 and later read comments from MS_Description only. Table type
columns use the table type's extended property identity. SQL Server 2017 and
later retain graph table flags for validation.

CREATE TABLE does not copy arbitrary specifics into WITH. Configure index
options on indexes. Memory-optimized, graph and ledger tables require dedicated
recreation support and are rejected instead of being emitted as ordinary tables.

SQL Server 2008 and later add HOLDLOCK to the target of MERGE, MERGE_ROWS and
MERGE_TABLE, consistent with native bulk upsert. This can increase blocking
when concurrent transactions contend for the same target key ranges.

Native IMAGE and SQL_VARIANT keep their SQL Server type names. DATE expressions
return DATE from SQL Server 2008. Column masking requires SQL Server 2016 or
later. SQL scripts accept a line comment following GO or its repeat count.
Explicit table locks return a single count, and exclusive locks use TABLOCKX.
The shared MERGE update increments numeric optimistic lock columns using the
target value and honors the configured update coalescing option.

SQL Server 2000 uses the legacy unparenthesized CREATE INDEX options for
PAD_INDEX and FILLFACTOR. Row and page lock options require SQL Server 2005 or
later. CREATE TABLE places temporal period defaults after the generated period marker
and before nullability, as verified on SQL Server 2025.

### Native JSON and VECTOR in SQL Server 2025

The SQL Server 2025 dialect is selected for engine major version 17 and later.
It recognizes native JSON and VECTOR table columns. VECTOR dimensions come
from sys.columns.vector_dimensions and are stored as the Schema model's vector
dimension. Set that field when defining a VECTOR column by hand. FLOAT32 is
the default. FLOAT16 uses the vector_base_type specific and requires the
server's preview feature setting where applicable.

JDBC reads represent JSON and vectors as text in the row model. Prepared
statements accept JSON text and JSON-array vector text, including SQL NULL.
The native vector binding also accepts microsoft.sql.Vector. Native Bulk Copy
supports JSON text and FLOAT32 vectors represented as JSON arrays. It checks
the declared dimensions and rejects malformed or non-finite vector input.
Use JDBC inserts for FLOAT16. The server and driver used for verification
reject the native FLOAT16 bulk protocol.

The SQL Server 2025 dialect also reads and recreates JSON and DiskANN VECTOR
indexes. JSON index paths are stored as a JSON array in the json_index_paths
specific, and optimize_for_array_search preserves the array-search setting.
VECTOR indexes use the Schema model vectorDistanceType property. SQL Server
requires QUOTED_IDENTIFIER ON for JSON index DDL. Enable PREVIEW_FEATURES
where the server requires it for VECTOR index creation. SQL Server build
17.0.4065.4 accepts an explicit filegroup for VECTOR indexes but rejects
the JSON index ON filegroup clause. On that build, let JSON indexes inherit
the table's filegroup.

The optional SqlServer2025NativeTypesTest round-trip requires a disposable local
SQL Server 2025 instance. Set SQLAPP_TEST_SQLSERVER_2025_URL and
SQLAPP_TEST_SQLSERVER_2025_PASSWORD to run it.

To include FLOAT16, enable PREVIEW_FEATURES in the disposable database and
set SQLAPP_TEST_SQLSERVER_2025_FLOAT16=true. The test checks both JDBC
vectorTypeSupport=v1, which returns FLOAT16 as text, and v2, which enables
native FLOAT16 transfer.

Set SQLAPP_TEST_SQLSERVER_2025_INDEX_FILEGROUP to an existing non-default
filegroup in the disposable database to verify that a VECTOR index stays
on that filegroup after recreation.

## Explicit checkpoints

For SQL Server 2000 through 2025, generate a checkpoint of the connected database with
`dialect.createSqlFactoryRegistry().createSqlRequired(SqlType.CHECKPOINT)`.
The single returned operation is tagged `CHECKPOINT` and contains plain
`CHECKPOINT`. Catalog and Table targets are unsupported: the operation does
not switch databases or infer a database from a model name.

The factory generates SQL only. The caller owns execution, permissions,
connections and transactions. Native checkpoint semantics apply; the generator
adds no transaction, shutdown or compaction statements. Advanced variants
(`SYNC`, `DEFRAG` or a duration) are not selected automatically.
See the [SQL Server checkpoint documentation](https://learn.microsoft.com/en-us/sql/t-sql/language-elements/checkpoint-transact-sql).

## Explicit constraint validation

For SQL Server 2000 through 2025, generate validation of existing rows using
`dialect.createSqlFactoryRegistry().createSqlRequired(constraint, SqlType.VALIDATE_CONSTRAINT)`.
Supported constraints: CHECK and foreign key.
The generated SQL is `ALTER TABLE ... WITH CHECK CHECK CONSTRAINT ...` and carries the `VALIDATE_CONSTRAINT` tag.

The constraint must be named, enabled, enforced (or enforcement unspecified),
and attached to a named Schema table. Disabled or explicitly unenforced
constraints are rejected; enable enforcement explicitly first. Table schema
qualification follows the registry's `decorateSchemaName` option, and names
use the dialect's identifier quoting. SQL generation does not mutate constraint
state, trust/validation metadata or the Schema model.

The caller executes the SQL. The model is not a live-state check: enabled and
enforced flags must reflect the target database. Validation may scan rows,
take locks and fail on violating data; native transaction semantics and
privileges apply. No extra transaction statements are generated.
See the [constraint documentation](https://learn.microsoft.com/en-us/sql/t-sql/statements/alter-table-transact-sql).

The opt-in `SqlServerExplicitSqlOperationTest` starts disposable local SQL Server
2017, 2019, 2022 and 2025 containers. It verifies failure on existing violating
rows, successful validation and trusted/enabled catalog flags after repair,
rejection of disabled constraints, and caller rollback after CHECKPOINT.
Earlier SQL Server versions have SQL generation coverage, not live coverage
in this test matrix.

```shell
./gradlew :sqlapp-core-dialect-test:dockerTest --tests '*sqlserver.SqlServerExplicitSqlOperationTest' -PtestcontainersReuse=false
```

## SQL Server staged row replacement

SQL Server 2005+ supports targetPreparation: STAGED_REPLACE through the existing
verified JDBC/file transfer workflow. This replaces rows, preserving the target
object, indexes, grants and constraints; it does not exchange table structures or
implement TABLE_REPLACE. The final transaction obtains TABLOCKX/HOLDLOCK locks in
stable name order, including empty tables, and deletes children before parents,
then inserts parents before children. Ordinary concurrent writers wait until the
transaction ends. Dirty readers using NOLOCK are outside this guarantee.

Database VIEW DEFINITION is required in addition to staging CREATE/DROP and target
SELECT/DELETE/INSERT privileges. Catalog validation uses one set-based query and
runs again after locking. Use exact catalog spelling for schema/table names.
Tables with user triggers (including disabled triggers), computed/rowversion
columns, indexed-view dependencies, replication, CDC/change tracking, FileTable,
memory optimization, temporal history, RLS, external storage, graph or ledger
features are rejected. Ordinary foreign keys use the shared dependency ordering
and out-of-scope reference checks. Identity allocation can advance after rollback.
Native bulk and JDBC_BATCH retain constraint checking and transaction ownership.
The shared staging path accepts ALTER follow-ups only after CREATE and only when
the operation metadata belongs to that newly created table. Final insertion uses
the executor's INSERT constraint/trigger defaults.

SQL Server 2000, Azure SQL Database and SAP ASE are not enabled by this provider.
Managed Instance uses the SQL Server product path but has not been verified.
SQL Server 2005–2016, 2019 and 2022 have not been run for this feature. Docker
verification is recorded in the SQL Server module README.

On 2027-01-01, SqlServerAtomicTableReplacementDockerTest passed on disposable
SQL Server 2017 (14.00.3580) and 2025 (17.00.5075) with Microsoft JDBC 14.1.1.0.
It covers one-query inspection of nine tables and empty-table writer
exclusion, rollback and commit, quoted lock identifiers, insufficient privileges,
trigger/computed/RLS/temporal/indexed-view rejection and related-table replacement
through TransferJobExecutionService using JDBC_BATCH and NATIVE. CHECK failures
roll back both tables. No existing or external database is used.

Native behavior references: [table hints](https://learn.microsoft.com/en-us/sql/t-sql/queries/hints-transact-sql-table?view=sql-server-ver17)
and [sys.tables versioned columns](https://learn.microsoft.com/en-us/sql/relational-databases/system-catalog-views/sys-tables-transact-sql).
