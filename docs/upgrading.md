# Upgrading sqlapp

Upgrade all sqlapp modules as one tested unit. A change in the Schema model,
metadata reader, dialect, command layer, or Gradle task can affect generated
XML and SQL even when application source still compiles.

This guide describes consumer-side verification. It does not require a live
production database and does not replace database-vendor upgrade guidance.

## Microsoft Access through UCanAccess 5.5.0

`sqlapp-core-mdb` uses UCanAccess 5.5.0. Upgrade both together: older sqlapp versions do not
recognize the new JDBC product name `Microsoft Access`. Create approvals, plans, baselines and
Schema XML again when they record the old product name or version of an Access database, because
checks compare them with the connection. Errors of UCanAccess itself report a standard SQLState
instead of `15000`; adapt retry settings that name it.

- CREATE TABLE for Access no longer contains CHECK. sqlapp stores the checks as validation rules when it executes the
  generated operations; a script contains them as a comment. CREATE and DROP of a view no longer throw an exception and write
  or remove a saved query in the same way. `MdbUnsupportedViewFactory` is removed.
- Reading Access through JDBC now returns the SQL of saved queries and the validation rule and description of a table. Create
  Schema XML again before you compare it. Crosstab, action and hidden queries are no longer returned as views without SQL.
- Custom executors should call `SqlOperation.execute(statement)` instead of sending `getSqlText()`.

## Generated key counters that are only inspected

`GeneratedKeyCounters.Action` has the new constant `BEHIND`, which only the new method
`GeneratedKeyCounters.inspect` returns. A `switch` expression over `Action` without a `default`
needs a case for it. `synchronize` is unchanged.

## BigQuery DDL, options and routine kinds

The BigQuery reader now keeps table options, view column names and descriptions, `rounding_mode`
and dataset descriptions, and it returns table functions and aggregate functions. Foreign key names
no longer start with the table name. Create Schema XML again before you compare it: an option that
is missing in old XML is generated as a reset to `NULL`.

- Changes that BigQuery cannot make to an existing table now throw `UnsupportedOperationException`
  instead of being ignored or failing on the server: `PARTITION BY`, `CLUSTER BY`, collation, and
  adding a `NOT NULL` column. Recreate the table instead.
- External tables and snapshots are created only from their `definition`.
- `FLOAT`, `MONEY`, binary large object and `ENUM` columns of other databases get a BigQuery type,
  and a decimal type that does not fit `NUMERIC` becomes `BIGNUMERIC`.
- Statements for all rows end with `WHERE TRUE`.

## ClickHouse catalog and access metadata

From 24.8, explicit User CREATE/ALTER accepts ClickHouseUserHosts (IP, NAME and REGEXP);
empty lists mean HOST NONE. Do not combine it with
clickhouse.host. User ALTER also accepts User.defaultSchemaName, which the reader
now populates from a nonempty default_database. Re-export Schema XML before
comparison. Execute the full returned SQL operation list: account options and
default roles may be separate non-atomic operations. HOST is still not exported:
24.8.14.39 omits configured LIKE values from system.users.host_names_like.
No authentication material is fetched. Existing shared APIs are unchanged.

TABLE ENGINE and NAMED COLLECTION privileges now support named targets and
explicit all-target scopes through ObjectPrivilege. The reader stores the target
in objectName and clickhouse.access_object, with no schema; 24.8 targets are
recovered by batched SHOW GRANTS. Old exports with empty/missing targets must be
re-exported, not replayed as all-target grants. Exact targets and partial REVOKE
survive XML. An empty catalog access_object is normalized to a null objectName
and clickhouse.table_wildcard=1. Shared API/XML structure is unchanged; metadata
identity and generated SQL for these access objects are corrected.

ClickHouse catalogs now read roles, user identity/default-role policy, memberships,
explicit privileges and server settings. Authentication, host and full account
policies are not exported, so Catalog CREATE still refuses identity-only users.
Author a target User and supply its password separately with User.setPassword;
new users start with DEFAULT ROLE NONE. ClickHouseDefaultRoles represents NONE,
a fixed list, ALL or ALL EXCEPT and applies through explicit User ALTER.
Complete Catalog CREATE applies selections once per user after all grants;
a single default=true membership does not infer the list. Versions 24.10+ now
resolve to ClickHouse2410 for prefix generation. 24.8–24.9, ambiguous scopes and
other parameterized/obsolete grants still fail. MASKED reports now show safely masked
SELECT/WITH text; INSERT payloads and uncertain syntax stay hidden. Existing
common APIs and Schema XML structure are unchanged; default-role policy uses
dialect-owned specifics.
See the [scope and limits](../sqlapp-core-clickhouse/README.md#remaining-matrix-gaps).

## Oracle 26ai domains missing from metadata

Ordinary domains are now read on Oracle 26ai releases that report their type as `REGULAR`,
such as 23.26.4. Before, nullable single-column domains of types other than character types
were left out without an error, and multi-column domains had no columns. Export Oracle
Schema XML again before you compare it: a domain that is missing in an old file is
reported as a difference.

## sqlapp-core-test is no longer published

`sqlapp-core-test` is now an internal module. It is not in `sqlapp-bom` and no longer
released. Remove the dependency. To load test data and compare tables in database tests, use
[`sqlapp-dbtest`](data/database-tests.md); it does not replace the former base classes.

## SQLite catalog

The catalog reader returns one catalog without a name for a SQLite database. It returned none before, so `exportSchemaXml`
with the default target `catalog` wrote an empty file. The export now contains the schemas and the settings.

## System schemas of H2 and HSQLDB

- CREATE of an H2 or HSQLDB Catalog no longer generates `INFORMATION_SCHEMA`, `SYSTEM_LOBS` and the privileges on their
  objects. They are still read. For HSQLDB it also leaves out the rights that an owner has without a GRANT.
- CREATE of the schema `PUBLIC` is `CREATE SCHEMA IF NOT EXISTS` for H2 and is left out for HSQLDB.
- CREATE of an HSQLDB Catalog generates `GRANT ALL` for a `TRIGGER` privilege that comes with all other privileges.
- CREATE of an H2 Catalog generates all schemas first and then the objects of all schemas by kind.
- An HSQLDB schema whose owner is not an administrator now has the owner in the specific `SCHEMA_OWNER`, and its CREATE
  ends with `AUTHORIZATION`. The owner must exist in the target.

## H2 roles, users, privileges and linked tables

- CREATE of an H2 Catalog now generates its roles and table privileges, and the users that have a password in the
  model. Users without a password, as metadata gives them, are left out and must already exist.
- CREATE of an H2 Schema now generates its linked tables. A link with a user needs `TableLink.setPassword` (empty for
  none), or generation fails; before, the link was left out without an error. Remove the link from the Schema to keep
  the former result.

## Byte length removed from the Schema model

- `octetLength` is removed from columns, arguments, function return types, domains and
  partition functions, with `SchemaProperties.OCTET_LENGTH`, `OctetLengthProperty` and the
  Schema `LengthProperties` interface. Use `length`. Schema XML no longer contains the
  attribute; the attribute in an existing file is ignored.
- Oracle `RAW` columns and domains now have their size in `length`. Before, `RAW(16)` was
  generated as `RAW(0)`, and a changed size was not reported as a difference. Export Oracle
  Schema XML again if it contains `RAW`: a file written before has no `length` for it.
- The Oracle character set assessment compares only the character length with the database.

## Test data generator: table filters and commits

- `GenerateDataConfigTask` and `GenerateDataConfigCommand` now apply `includeSchemas`,
  `excludeSchemas`, `includeTables` and `excludeTables` also with `targetFile`. Before, the
  filters were ignored and templates for all tables of the Schema XML were written. Remove
  filters that you do not want to be applied.
- With `insertMethod` `AUTO` or `NATIVE`, a table that is written by a bulk insert is now
  committed when it completes, as JDBC batches already were. Before, its rows were
  committed with a later table or at the end, so a failure could also remove completed tables.

## Schema drift: constraints without a stated state

`checkSchemaDrift` no longer reports `DRIFT005` for every constraint when the expected
Schema XML has no `enforced` and `validated` and the database reports both as true.
Remove suppressions for these findings. Disabled constraints are still reported.

## Test data generator: generator column and data locale

Generator configurations have three new optional settings: `locale` and `filter` on the
table and `generator` on a column. Existing YAML, JSON, TOML and Excel files need no change.

- Generated Excel templates have a new generator column after the format expression in
  the Column sheet, so the value columns start one column further to the right. The
  Table sheet has cells for the data locale and the data filter next to the schema name. sqlapp still
  reads workbooks without them. Check scripts that read or write cells by position.
- `generator` needs the optional `sqlapp-testdata` JAR. When the JAR is on the class
  path, `GenerateDataConfigTask` suggests generators for columns with clear names
  such as `EMAIL`, instead of the previous expressions. Without the JAR the
  suggested values do not change.
- The tasks `GenerateDataTask`, `GenerateDataFileTask` and `GenerateDataTreeJsonlTask`
  now work with the Gradle configuration cache. Before, a configuration with an
  expression that used a variable failed with "is not a valid expression". Remove
  `--no-configuration-cache` if you added it for this reason.

See [realistic test data](data/realistic-test-data.md).

## Index visibility, null treatment and statistics keys

Export Schema XML again if it contains one of these values; the old forms are not converted.

- An invisible or ignored index has `visible="false"`. Before, MySQL, MariaDB and TiDB used
  `enabled="false"`, and Oracle used the specific `oracle.index.visibility`. Use
  `setVisible(false)` instead of `setEnabled(false)` for these databases. A changed visibility
  of a UNIQUE constraint is now reported and applied too.
- The null treatment of unique keys is the property `nullsDistinct`. It replaces the specifics
  `h2.nullsDistinct` (`YES`, `NO`, `ALL`) and `nullsNotDistinct` of PostgreSQL. PostgreSQL 15 or
  later rejects `AllDistinct`, which it cannot represent.
- `getStatistics()` returns `ObjectStatistics`, a `DbInfo` with typed values. The row count has
  the key `ROWS` also for Db2 partitions, H2 and DuckDB. Partitions of SQL Server have
  `DATA_LENGTH` and `ALLOCATED_LENGTH` instead of `used_space` and `total_space`. In
  `Statistics`, `AVG_ROW_COMPRESSION_RAITO` is now `AVG_ROW_COMPRESSION_RATIO`, and
  `ROW_COMPRESSED` is now `PCT_ROWS_COMPRESSED`.
- Settings moved from statistics to specifics: `DYNAMIC_RANGE_THRESHOLD` of SAP HANA partitions
  and `type` of SQL Server files. A changed threshold is now reported as a difference. MySQL
  no longer repeats `ROW_FORMAT` in the statistics.

## Index fill factor

The fill factor of an index or unique constraint is the property `fillFactor`. Export Schema XML
again if it contains one of these specifics of an index or key; they are no longer used:

- `fillfactor` of PostgreSQL, which was also part of the specific `OPTIONS`
- `FILLFACTOR` and `fill_factor` of SQL Server, `fill_factor` of SAP ASE
- `PCT_FREE` of Oracle, `PCTFREE` of Db2 LUW and `hirdb.FREE_AREA` of HiRDB. These are free
  space: `PCTFREE` 20 is now `fillFactor="80"`.
- `BTREE_FILL_FACTOR` of SAP HANA

The values of tables do not change. CREATE statements of Oracle, SAP ASE and SAP HANA now contain
the fill factor, and Oracle rebuilds an index whose fill factor differs.

## SQL Server linked servers

From 2005, PublicDbLink metadata now excludes local/legacy remote server entries
and returns one row per linked server, independent of login mapping count. It
retains catalog context, server ID, product/provider and server options. userId
is no longer chosen from an arbitrary login mapping, and provider_string is no
longer exported because it can contain credentials. Mapping/credential restoration
is outside this representation. Reread snapshots: collection membership, XML and
fingerprints change. Schema XML format itself is unchanged.

New DROP generation checks native linked-server identity, preserves login mappings
by default, and requires explicit dropLogins to remove them. This is instance-wide
work, requires server ALTER ANY LINKED SERVER and must run outside user transactions.
CREATE/ALTER remain unsupported. Azure SQL Database disables DROP; SQL Server
2000 is unchanged. See [scope](../sqlapp-core-sqlserver/README.md#linked-server-metadata-and-removal).

## SQL Server table types

SQL Server 2008+ adds basic table-type Type CREATE/DROP. Indexed/keyed, checked,
computed and memory-optimized types require an explicit complete definition;
classification flags are retained in metadata/XML to prevent lossy recreation.
Column metadata corrects nullable state, numeric/fractional precision, collation,
Unicode byte lengths, identity seed/increment and native order. Reread snapshots
before recreation: values and fingerprints can change. The 2014-only memory
catalog column is isolated from older versions.

SqlServer2008TypeReader.setObjectName now takes a literal type name, preserving
dots. Supply schema and catalog with separate setters, rather than a combined
name. Old metadata without the new safety classification requires review/reread
before CREATE. Shared XML/model formats and alias-type Domain support are
unchanged. See [scope](../sqlapp-core-sqlserver/README.md#table-types).

## SQL Server filegroup metadata and lifecycle

For Azure SQL Database, filegroup CREATE/DROP now intentionally produces only
a skip comment, including PRIMARY and imported filegroups. Connected resolution
of EngineEdition 5 returns `AzureSqlDatabase` (a SqlServer2022 subtype) instead
of the shared SqlServer2022 instance; exact-class checks must account for it.
Managed Instance and ordinary SQL Server keep their existing DDL behavior.
New Azure SQL Database metadata records `productName="Azure SQL Database"` in
Schema XML, preserving reported version numbers. XML-only resolution restores
the dedicated dialect and filegroup skip. Reread old snapshots that only record
Microsoft SQL Server 12; they cannot identify Azure unambiguously. This product
name change can affect XML/fingerprints, but introduces no new XML attributes.
For new offline targets select `new AzureSqlDatabase()` or resolve the explicit
Azure SQL Database product name. Metadata reading is retained.

From 2005, filegroup metadata now retains default/read-only flags and
`specifics.has_files`. Reread earlier snapshots; the corrected values can change
XML and fingerprints. Full reads fetch files in one batch for the requested set,
instead of one query per filegroup.

TableSpace CREATE/DROP now supports empty ordinary filegroups with an explicit
catalog. It rejects files, PRIMARY/default/read-only/special groups and older
typed metadata without an explicit file-presence marker. Physical file lifecycle
and state changes remain separate. These ALTER DATABASE operations require
auto-commit mode and cannot run in a caller transaction; generation does not
commit or change connection state. SQL Server 2000 and shared formats are
unchanged. See [scope](../sqlapp-core-sqlserver/README.md#empty-filegroup-creation-and-deletion).

## SQL Server database users

SQL Server 2005+ adds object-level SQL database user CREATE/DROP. A hand-authored
User without loginUserName creates WITHOUT LOGIN; with a login name it maps to
that existing login. Passwords and unsupported CREATE options fail explicitly.
Built-in users are protected; role memberships and grants remain separate.

From 2012, user metadata adds `specifics.authentication_type` and resolves login
names through a set-based server-principal join. Invisible/orphaned INSTANCE
logins now remain unresolved rather than being inferred as WITHOUT LOGIN.
Recreation requires a visible or explicitly supplied login name. Older metadata
with no classification and no login needs explicit confirmation of NONE only
for users known to be WITHOUT LOGIN. Reread snapshots to obtain classification;
the extra metadata can change XML/fingerprints. Shared formats and SQL Server
2000 are unchanged. See [user scope](../sqlapp-core-sqlserver/README.md#database-user-creation-and-deletion).

## SQL Server dynamic data masks

SQL Server 2016+ now generates mask-only ALTER table differences using
`Column.maskingFunction`. Previously these differences could emit only a type
alteration and omit the mask. Change masks separately from other properties of
the same column; combined changes now fail explicitly. SQL Server 2005–2014
reject mask differences. Computed-column masks and nonempty blank functions
also fail rather than being ignored or passed through.

Mask literals now use Unicode strings. Readers decode doubled apostrophes from
the native catalog; reread earlier snapshots containing apostrophes before
recreation, since values/fingerprints may change. Shared XML/YAML formats remain
unchanged. See [scope and permissions](../sqlapp-core-sqlserver/README.md#dynamic-data-masking).

## SQL Server alias types

SQL Server 2005+ adds Domain CREATE/DROP for ordinary scalar aliases. Domain
references now have TYPE_NAME semantics by default on that dialect, and explicit
Column.setDomain references generate the alias name. Readers correct numeric
precision, Unicode character lengths, fractional precision (including zero),
and native type-ID joins. Domain metadata now excludes system
sysname and CLR/table types and retains native base names, byte lengths and
legacy bound DEFAULT/RULE markers. These changes affect metadata XML values and
fingerprints: reread the source rather than reusing earlier snapshots.
SqlServer2005DomainReader.setObjectName now takes a literal alias name, preserving
dots; pass schema and catalog with their separate setters instead of a combined
name. This changes the earlier inherited dot-splitting behavior.

A modeled character collation must match the current database at CREATE time;
otherwise generated SQL raises an error without creating the type. Bound defaults
and rules require separate recreation; ordinary CREATE rejects them. Type grants,
explicit ownership overrides and alias replacement are outside this scope.
Shared XML/YAML formats, dependencies, SQL Server 2000 and version resolution
are unchanged. See [scope and migration limits](../sqlapp-core-sqlserver/README.md#alias-data-types).

## SQL Server routine permissions

From SQL Server 2005, permissions on T-SQL procedures and scalar/inline/multistatement
functions move from ObjectPrivilege to RoutinePrivilege without duplicate rows.
Update consumers that read those permissions from the old collection and reread
metadata/fingerprints. Object/column permission scope remains unchanged. New
routine GRANT/REVOKE factories and SqlServerPermissions overloads share state,
grantor and grant-option rules; native kind is checked before execution. CLR and
other routine kinds keep their previous read-only object-permission path. A
distinct specificName is unsupported; SQL Server routine ACLs use schema/object
identity. Shared XML/YAML format and version resolution are unchanged. See [scope,
permissions and replay](../sqlapp-core-sqlserver/README.md#routine-permissions).

## SQL Server object and column permissions

SQL Server 2005+ adds SqlServerPermissions and ObjectPrivilege/ColumnPrivilege
GRANT/REVOKE factories. Apply honors Grant/Deny/Revoke state, grantability and the
recorded grantor; explicit revoke removes the permission. Object and column rows
are now separated correctly by permission class/minor ID, filters are fixed and
unavailable column-permission timestamps are no longer read. OBJECT_TYPE is added
to specifics, so reread metadata/fingerprints can change. Unsupported kinds/names,
hidden grantors, hierarchy=false and unknown options fail instead of being lost.
Shared XML/YAML formats, SQL Server 2000 and version resolution are unchanged.
Replay objects before column exceptions and establish grantors' rights first;
use a caller-owned transaction for an atomic group. See [scope and permissions](../sqlapp-core-sqlserver/README.md#table-view-and-column-permissions).

## SQL Server role memberships

SQL Server 2012+ now registers RoleMember GRANT/REVOKE factories and adds
SqlServerRoles.addMember/removeMember. Each call changes one direct database-role
edge and preserves caller transactions; explicit catalog names must match the
current database. Users/roles must exist first. ADMIN OPTION, default-role flags,
unknown membership specifics and explicit public edges are rejected rather than
ignored. Fixed-role targets retain native authorization rules. SQL Server
2000–2008/R2 keeps metadata-only membership behavior; shared XML/YAML formats,
metadata shape and dialect resolution are unchanged. See [scope and permissions](../sqlapp-core-sqlserver/README.md#database-role-membership).

## SQL Server database role lifecycle

SQL Server 2005+ now has CREATE/DROP factories and SqlServerRoles for ordinary
user-defined database roles. SQL Server 2000 and dialect resolution are unchanged.
The 2005+ role reader also retains is_fixed_role in specifics, so reread metadata
and fingerprints can change without a Schema XML/YAML format change. Existing
owner/type metadata names are preserved; runtime principal IDs are not replayed.
Application roles remain metadata-only and cannot be emitted as ordinary roles.
Fixed roles and public are protected. Role membership and grants are separate.
The execution API checks catalog identity and preserves caller transactions;
use the intended database for raw generated SQL. See [scope and ownership](../sqlapp-core-sqlserver/README.md#database-role-creation-and-deletion).

## MySQL general tablespaces and version boundaries

MySQL 5.7.6–5.7.x now resolves to MySql576, 8.0.13–8.0.15 to MySql8013,
and 8.0.23–8.3.x to MySql8023. Numeric TINYINT(1) variants and next-version
chains include the same boundaries. MySql800, MySql8016 and MySql840 now
inherit from the new nearest compatible classes. Review exact class and
next-version comparisons. Offline 5.7 without a patch remains conservative.

Full MySQL catalog reads now include general tablespaces and require PROCESS
for the InnoDB catalogs. Object-level CREATE/DROP and MySqlTableSpaces are
additive; shared Schema XML/YAML formats are unchanged. Replaying a tablespace
creates an empty object and requires an explicit target datafile path and a
matching InnoDB page size. Table placement is not restored by this extension.
See [scope and privileges](../sqlapp-core-mysql/README.md#general-innodb-tablespaces).

## MySQL publication and the 8.0.3 boundary

MySQL 8.0.3–8.0.12 now resolves to MySql803, between MySql801 and MySql8013,
including the numeric TINYINT(1) variant and next-version chain. Review callers
that compare exact dialect classes. 8.0.0–8.0.2 and offline 8.0 without a patch
number keep their older branch; later dialects inherit the new branch.
TABLE_REPLACE requires MySQL 8.0.3+ and Connector/J native transaction-state
access through JdbcConnection unwrapping. It supports existing permanent,
unpartitioned InnoDB tables without FKs, triggers or CHECK constraints, with
explicit metadata/DDL permissions. Publication is per table with retained
recovery evidence, not a whole-job transaction. Shared APIs, Schema XML and YAML
formats are unchanged. See [scope and recovery limits](../sqlapp-core-mysql/README.md#verified-table-replacement).

## Consistent duration approximation

`DurationConverter` now combines years and months before approximating calendar
periods, matching interval text and `IntervalValue` inputs. For example,
`Period.ofMonths(12)` now produces 365.25 days instead of 360 days, and
`Period.of(1, -12, 0)` produces zero instead of 5.25 days. Negative month counts
and other supported calendar periods follow the same normalization.
Review expectations or persisted durations derived from unnormalized periods.
Public method signatures and Schema XML are unchanged. The fixed approximation
is not additive across the 12-month boundary and does not compute actual calendar
elapsed time; see [duration approximation](data/converters.md#duration-approximation).

## Partition initialization and subpartition validation

PostgreSQL empty-table initialization now restores outgoing foreign keys,
ownership and table/column grants, including grant options, before dropping the
original table. Default privileges of the maintenance role are removed from the
replacement and its new partition tree. Grants issued by non-owners block
initialization with `INITIALIZATION_BLOCKED`; have the table owner reissue them
first rather than losing their grant chains.

Subpartition validation rejects multi-column keys and expressions that were
previously accepted by comparing only the first element. PostgreSQL also rejects
missing or mixed-modulus hash bounds and distinguishes case-sensitive quoted
columns. A case-insensitive spelling is still accepted when it resolves uniquely.
Existing PostgreSQL Schema fixtures must retain the actual hash bounds of leaves.
These mismatches report `KEY_MISMATCH`; policy YAML and Schema XML formats are
unchanged. `SubpartitionPolicy.resolveColumn` is an additive API for the same
unambiguous column resolution used by initialization and validation.

Reconnection verification of initialization checks the key, subpartitioning and
initial periods instead of treating an empty creation list as success. Review
earlier initialization runs reported successful after a connection failure.

## MySQL user provisioning

MySQL 5.6.4+ now generates CREATE/DROP for User objects. Supply explicitly
host-qualified account names and fresh runtime credentials; metadata and default
XML do not provide passwords. The MySqlUsers entry point reads the live SQL mode
and uses the server default authentication plugin. Generated SQL contains
plaintext credentials and account DDL implicitly commits. Offline generation of
passwords containing backslashes requires the actual target SQL mode. This is an
additive API with no Schema/XML changes and no automatic enablement on derived
products. See [scope, permissions and usage](../sqlapp-core-mysql/README.md#user-creation-and-deletion).

## MariaDB package support and the 10.3.5 boundary

MariaDB 10.3.5–10.4 now resolves to Mariadb10_35 instead of Mariadb10_30;
later branches inherit package support. 10.3.0–10.3.4 and offline 10.3 without
a patch retain Mariadb10_30. Numeric TINYINT(1) variants have the same boundary.
MySqlStoredObjectContext adds an execute entry point sharing CREATE context
restoration. Package / PackageBody use complete CREATE definitions and saved SQL mode and
collation context; use MariadbPackages for context-aware creation/replacement.
Pre-11.4 packages require Oracle mode; 11.4+ also supports SQL/PSM. Specification
replacement removes its body, so provide the target body in the same Schema.
PACKAGE and PACKAGE BODY grants are no longer rejected from 10.3.5.
The shared Schema model and XML format are unchanged. Native DDL is not a
whole-job transaction. See the [scope, privileges and limits](../sqlapp-core-mariadb/README.md#packages-and-package-bodies).

## Explicit index rebuild strategy

IndexPolicy adds a strategy record component and a Strategy enum. Existing
constructors and YAML retain FRAGMENTATION behavior; record deconstruction
patterns must include the extra component. REBUILD requires explicit tables and
rejects measurement-only settings. IndexMeasurement.IndexKind adds TABLE for
whole-table work; exhaustive enum switches must account for it. The shared
IndexMaintenanceSupport adds default policy validation and execution hooks;
existing implementations retain their behavior. Index plan JSON adds strategy,
and TABLE items use a null index name and null measurement metrics.
MariaDB 10.5+ now supports explicit InnoDB table rebuilds; see the
[index maintenance guide](gradle-plugin/index-maintenance.md#mariadb).
Schema XML and existing YAML configurations are unchanged.

## MariaDB table publication and the 10.6.1 boundary

MariaDB 10.6.1+ resolves to the new Mariadb10_61 dialect branch for atomic table
publication. 10.6.0 and offline 10.6 without a patch retain Mariadb10_50; supply
the patch version to enable TABLE_REPLACE offline. Numeric TINYINT(1) variants
and later releases use the same boundary. Other capabilities remain inherited.

Verified JDBC_DIRECT TABLE_REPLACE now supports existing, same-schema permanent
unpartitioned InnoDB tables without foreign keys or triggers. It is per-table,
not a whole-job transaction. Direct SELECT/TRIGGER metadata visibility and
PROCESS are required in addition to publication DDL permissions. Quiesce writes
and DDL externally through cleanup; optimistic identity/structure checks do not
exclude noncooperating changes. Inspect retained stages and the publication
journal after uncertain/partial failure before a fresh review/retry.
Shared APIs, Schema XML and YAML formats are unchanged. See the
[scope and limits](../sqlapp-core-mariadb/README.md#verified-table-replacement).

## TIMESTAMP, DATETIME and SMALLDATETIME values are LocalDateTime

The Java class of `DataType.TIMESTAMP`, `DataType.DATETIME` and `DataType.SMALLDATETIME`
is now `java.time.LocalDateTime` instead of `java.sql.Timestamp` or `java.util.Date`. Row
values, converted parameters, Parquet `TIMESTAMP` values and values read through the type
handler change accordingly; replace casts to `java.sql.Timestamp` or `java.util.Date`.
Local date-time values without a time zone no longer shift on nonexistent daylight-saving
times, and `DATETIME` values no longer drop digits below milliseconds.

Db2, Dr.Sum, HiRDB, Informix, Phoenix, SAP ASE, SAP HANA and Vertica still exchange
`java.sql.Timestamp` with the driver through `useSqlTimestamp()`, while rows hold
`LocalDateTime`. MySQL and MariaDB `DATETIME` parameters continue to be sent as text so
wall-clock fields are not shifted by the JVM or session time zone. `DataType.TIMESTAMPVERSION`
is now `java.time.Instant` instead of `java.sql.Timestamp`, and exchanges `java.sql.Timestamp`
with the driver. `DataType.valueOf(java.sql.Timestamp.class)` and
`DataType.valueOf(java.util.Date.class)` continue to map to `DataType.TIMESTAMP` and
`DataType.DATETIME`.

## DATE values are LocalDate

The Java class of `DataType.DATE` is now `java.time.LocalDate` instead of
`java.sql.Date`. Row values, converted parameters, Parquet `DATE` values and values read
through the type handler change accordingly; replace casts to `java.sql.Date`. `DATE`
values and the default value of `DataType.DATE` no longer depend on the JVM time zone.

Db2, Dr.Sum, HiRDB, Informix, SAP ASE, SAP HANA and Vertica still exchange
`java.sql.Date` with the driver through `DateType.useSqlDate()`, while rows hold
`LocalDate`. `DataType.valueOf(java.sql.Date.class)` continues to map to `DataType.DATE`.

## TIME values are LocalTime

The Java class of `DataType.TIME` is now `java.time.LocalTime` instead of
`java.sql.Time`. Row values, converted parameters and values read through the type
handler change accordingly; replace casts to `java.sql.Time`. Fractional seconds are no
longer lost when a `TIME` value is written or read, and a value with more digits than the
column holds now reaches the database, which rounds or truncates it by its own rules.

Db2, Dr.Sum, HiRDB, Informix, MDB, SAP ASE, SAP HANA and Vertica still exchange
`java.sql.Time` with the driver, so digits below milliseconds are lost there; `sqlapp-jdbc`
file import refuses sub-millisecond `TIME` values for these dialects instead of truncating
them. Reading a
MySQL or MariaDB `TIME` outside 00:00:00 to 23:59:59.999999 now fails with an error,
because `LocalTime` cannot hold it. SQL Server `TIME` parameters are sent as text, because
the driver would otherwise round them as `DATETIME`.

Parquet input and output now keep fractional `TIME` values. `DataType.valueOf(Class)`
maps `OffsetTime`, `OffsetDateTime` and `ZonedDateTime` to the types with a time zone
instead of `VARCHAR`. The default values of `TIME`, `TIMESTAMP`, `DATETIME` and
`SMALLDATETIME` no longer depend on the JVM time zone.


## MariaDB user identities and provisioning

MariaDB 10.0+ now reads users with quoted user-plus-host names, preserving
same-named accounts on separate hosts and anonymous accounts. From 10.0.5 the
user query excludes roles and needs SELECT on is_role as well as User and Host
in `mysql.user`. The earlier query omits is_role. Existing metadata names,
exports and fingerprints may change. To convert an older raw name, combine it
with the retained host using MySqlAccount.name; never infer a host.

Native User CREATE/DROP factories are registered from 10.0. CREATE requires
an explicit nonempty plaintext User.password supplied at runtime and selects
mysql_native_password. Generated SQL contains a native verifier and must be
protected as a credential. A server requiring plaintext validation can reject
this form. Metadata/default XML carries no reusable credentials; inject the
password again after loading XML. The shared model and XML format are unchanged.

CREATE rejects unsupported account settings rather than silently discarding
them. This provisions password accounts; it does not reproduce authentication
plugins, TLS/resource/password policies or lock/expiry state. DROP needs only
the complete account identity and leaves existing sessions active. Restore
memberships and privileges separately. See the
[user scope and permissions](../sqlapp-core-mariadb/README.md#user-creation-and-deletion).

## MariaDB role creation and deletion

MariaDB 10.0.5+ now registers native CREATE/DROP factories for Role. Earlier
versions remain unsupported. Generate SQL from each Role through the existing
registry; role names are raw hostless identifiers, not user/host accounts.
The shared model and Schema XML format are unchanged. CREATE rejects
Role.grantable=true; represent delegation with each RoleMember admin flag.

CREATE explicitly uses WITH ADMIN CURRENT_USER, which adds a membership for
the creator. Create roles before restoring memberships and privileges. Exact
restoration also requires explicitly revoking creator edges absent from the
source snapshot after applying the required grants. DROP removes privileges
and edges but leaves saved default-role names and active sessions unchanged.
CREATE/DROP need the corresponding database administrative permissions;
SELECT-only metadata access is insufficient. See the
[role lifecycle scope](../sqlapp-core-mariadb/README.md#role-creation-and-deletion).

## MariaDB table and column privilege metadata

MariaDB 10.0+ ObjectPrivilege and ColumnPrivilege readers now read direct grants
from `mysql.tables_priv` and `mysql.columns_priv`, rather than information-schema
views. Grant SELECT on Host, User, Db, Table_name and Table_priv in the former;
column reads also need Host, User, Db, Table_name, Column_name and Column_priv
in the latter. From 10.0.5 both readers need Host, User and is_role in
`mysql.user`. Missing permission fails explicitly, including full Catalog reads.

User grantee names now use quoted user-plus-host identities; hostless roles
retain `GRANTEE_KIND=ROLE` in `specifics` through XML. Exports and their
fingerprints may change. The shared model, XML format and MySQL SQL behavior
are unchanged. Users, roles and target objects must exist before replay.

Column grant options reflect the native table-wide Grant bit. Revoke it using
an ObjectPrivilege with privilege `GRANT OPTION`; revoking a column alone does
not remove delegation. GRANT without the flag does not downgrade an existing
option. See [scope, permissions and replay](../sqlapp-core-mariadb/README.md#table-view-and-column-privileges).

## MariaDB role memberships and default roles

MariaDB 10.0.5+ full Catalog reads now include direct role memberships.
Additional SELECT permission is needed on Host, User, Role and Admin_option in
`mysql.roles_mapping` and Host, User and is_role in `mysql.user`; from 10.1.1,
also include default_role. Missing permission fails the read explicitly.
Exports may contain additional RoleMember entries, with `GRANTEE_KIND=ROLE` in
`specifics` for hostless role grantees. The shared model and XML format remain
unchanged. Existing accounts and roles are prerequisites for replay.

10.1.0 and unqualified 10.1 resolution now retain the 10.0.5 role capabilities
instead of resolving to 10.0.0. 10.1.1+ resolves to the new default-role dialect;
include the patch version in offline 10.1 resolution to enable default SQL.
Numeric TINYINT(1) variants use the same version boundary.

Ordinary membership GRANT/REVOKE leaves saved defaults unchanged. Use
`createRestoreSql` for complete per-recipient metadata restoration, or the
explicit admin/default operations. MariaDB retains a saved default when its
edge is revoked; dormant saved defaults are outside RoleMember metadata.
See [scope, permissions and restoration](../sqlapp-core-mariadb/README.md#role-memberships).

## MariaDB routine privilege metadata

MariaDB 10.0+ full Catalog reads now include FUNCTION/PROCEDURE privileges.
In addition to existing metadata permissions, grant SELECT on Host, User, Db,
Routine_name, Routine_type and Proc_priv in `mysql.procs_priv` and, from 10.0.5,
Host, User and is_role in `mysql.user`. The dedicated routine privilege reader
requires only these columns, not credential fields. Missing permission now
fails the read explicitly. Exports may contain additional routine privileges;
PACKAGE/PACKAGE BODY grants fail explicitly because they cannot yet be replayed.
Role grants preserve `GRANTEE_KIND=ROLE` in `specifics` across XML round trips.
See the [MariaDB routine privilege scope](../sqlapp-core-mariadb/README.md#routine-privileges).

## Preserving DB-side partitioning in schema diff

When a database table is partitioned (`original.getPartitioning() != null`) and
the target schema definition omits partitioning (`target.getPartitioning() == null`),
`DefaultSchemaEqualsHandler` now preserves the DB-side partitioning as no-diff
by default instead of emitting `REMOVE PARTITIONING` (MySQL / MariaDB) or
throwing `IllegalArgumentException` (PostgreSQL, SQL Server).

- Preserved objects include `Table.getPartitioning()`, table filegroup
  differences, `postgres.partitionBy` in table `specifics`, aligned
  `Index.getPartitioning()`, `FILE_GROUP_NAME` on indexes and PK/UNIQUE
  constraints, and referenced `PartitionScheme` / `PartitionFunction` objects on
  SQL Server. Preservation is logged instead of emitting SQL comments.
- On SQL Server, newly added or modified indexes on a preserved partitioned
  table are placed on the DB-side partition scheme instead of the target
  definition's filegroup.
- Explicit partitioning changes (`target.getPartitioning() != null` with a
  different configuration) keep their previous behavior.
- To explicitly remove DB-side partitioning when omitted on the target, enable
  `new DefaultSchemaEqualsHandler().setRemovePartitioning(true)`. On SQL Server,
  catalog diffs now emit `DROP PARTITION SCHEME` before
  `DROP PARTITION FUNCTION` (and after table/index changes).

## Entity generation JSON options

Entity generation column overrides now accept `json` and `ignoreUnknownProperties`.
With `json: true`, typed Map/List/Bean properties emit JSON annotations; defaults
remain raw Strings. See [JSON generation](gradle-plugin/java-entities.md#json-values).

`EntityGenerationOptions.ColumnOverride` adds two nullable record components, and
`EntityGenerationResult.Property` adds the two resolved boolean components.
Their previous four- and seven-argument constructors remain available. Update
record patterns to include the new components when recompiling, or use accessors
instead. Existing scalar generation and the source manifest format are unchanged.

## PostgreSQL-derived routine reader extensions

Routine metadata no longer performs a SELECT for each argument or return type.
PostgreSQL-derived function, function-family and routine-privilege readers share
a lazy type-catalog snapshot within each read. The snapshot includes cross-schema
types and is discarded after the invocation; no configuration is required.
The public PostgresUtils bulk type lookup also uses one query and preserves
request order, duplicates and independent argument state.

Custom metadata-reader subclasses must update these protected hooks to accept
an invocation-local `PostgresTypeLookup` and pass it to the superclass:

- `createFunction(ExResultSet, PostgresTypeLookup)` and
  `setArguments(ExResultSet, Function, PostgresTypeLookup)`;
- `setReturningRecordType(ExResultSet, Function, PostgresTypeLookup)`;
- `createFunctionFamily(ExResultSet, PostgresTypeLookup)` and
  `createPrivilege(ExResultSet, PostgresTypeLookup)` replace their former
  Connection-based signatures.

Built-in openGauss and EDB Oracle overrides are updated together. EDB SPL
definitions still need no type query. No Schema XML or Gradle configuration
format changes accompany this refactoring.

In openGauss B, quoted native type names now retain their original case,
escaping and internal whitespace during normalization and type matching.
Previously exported names that were uppercased must be re-exported from the
source; the original spelling cannot be recovered from corrupted XML alone.
Shared Schema XML normalization also preserves backquoted names before their
owning dialect is attached, including outer arrays.

openGauss B composite types are now read as structured attributes, including
collation, instead of a server-generated complete definition that dolphin can
fail to plan for enum/domain/array attributes. Use full metadata reads
(`getAllFull`) and the SQL factories for recreation; do not require
`Type.definition` to be populated for these composites. The XML shape is
unchanged, but new exports can contain previously missing attribute collations.
See the [Docker verification record](development/roadmap-history.md#docker-follow-up)
for the tested versions and boundaries.

The type `"char"` of PostgreSQL is no longer read as `CHAR`. Columns, domains,
attributes, arguments and return types of that type are now `OTHER` with the type
name `"char"`, quotes included, so overloads such as `f("char")` and `f(character)`
are two routines and DDL recreates the declared type. Export schemas that use it
again: an old XML file states `CHAR`. Conversion to another database does not replace
the type; change such a column to `CHAR(1)` first.

PostgreSQL `bpchar` without a length is no longer read as `CHAR(1)`. It is now `CHAR`
with the type name `BPCHAR` and the length 1073741824, as `TEXT` is for `VARCHAR`, and
DDL writes `BPCHAR`. This applies to columns, domains, attributes and arrays, and to a
type name `bpchar` written by hand; `bpchar(n)` stays `CHAR(n)`. Export such schemas
again: an old XML file states the length 1, and a table made from it refuses longer
values.

## Named-type references and SQL comment execution

- **`SqlType.COMMENT` operations are no longer executed against JDBC.**
  `ConnectionSqlExecutor` and `DataSourceSqlExecutor` now log and skip
  `SqlType.COMMENT` operations (such as `-- WARNING:` comments emitted by DDL
  factories) instead of passing them to `Statement.execute(...)`.
- **PostgreSQL and Db2 LUW metadata readers bind proved named types.**
  Table columns and composite/row type attributes now populate structured
  `TypeStructure.Kind.TYPE` or `Domain` (`DomainReferenceSemantics.TYPE_NAME`)
  references when catalog metadata proves the target kind. On PostgreSQL 10+,
  completely structured composite types (including explicit attribute `COLLATE`)
  clear `Type.definition` so DDL regenerates from structured attributes and
  tracks renames. Oracle 23ai continues to retain physical column types and
  sizes with `DomainReferenceSemantics.ASSOCIATION`.
- **Batch DDL ordering and strict prerequisite validation.**
  `GenerateSimpleSqlCommand`, `GenerateDiffSqlCommand`, and
  `SynchronizeSchemaCommand` route multi-object DDL selections through
  `SqlFactoryRegistry.createDdlSql(...)` / `createDdlDiffSql(...)` with
  `DdlGenerationScope`. Enable `Options.setRequireResolvedNamedTypeReferences(true)`
  (with `Options.getExternalNamedTypePrerequisites()` for external types) when
  unresolved prerequisites should fail instead of emitting `-- WARNING:` comments.

## Cross-cutting configuration and immutable defaults

Mutable static defaults have been replaced with immutable `Converters.standard()`
and process-wide `dev.sqlapp.config.SqlappConfig`:

| Removed API | Replacement |
|---|---|
| `Converters.getDefault()` | `Converters.standard()` for built-in/internal conversion, or `SqlappConfig.getDefault().getConverters()` for configured user-data conversion |
| `DefaultSqlExecutor` (`getInstance()` / `setInstance(...)`) | `SqlappConfig.builder().sqlExecutor(...)` / `SqlappConfig.getDefault().getSqlExecutor()`, or per-command `setSqlExecutor(...)` |
| `CommandDefaultUtils` | `SqlappConfig.builder()` connection/commit/rollback handlers, or per-command setters on `AbstractDataSourceCommand` |
| `DataSourceConnectionUtils.set*Handler(...)` | `SqlappConfig.builder()` connection/release/exception handlers |
| `HtmlUtils.setLocale(Locale)` | `GenerateHtmlDocsCommand.setLocale(Locale)`, Gradle `generateHtmlDocs.locale`, or `SqlappConfig.builder().locale(...)` |
| `GenerateHtmlDocsCommand.virtualForeignKeyLabel` / `GenerateHtmlDocsTask.virtualForeignKeyLabel` | Removed (the property had no effect on generated HTML or ER diagrams) |
| `GenerateHtmlDocsCommand.getMessage(...)` / `getResourceBundle(Locale)` | Use `HtmlUtils.getMessage(...)` |
| `MvelUtils.setDefaultEncoding(String)` | Pass the encoding explicitly to `MvelUtils.readFileAsText(path, encoding)` or `MvelUtils.getReader(path, encoding)` |

`SqlappConfig.locale` currently applies to HTML documentation generation.
`GenerateDataConfigCommand`, `ConvertGeneratorConfigCommand` and
`GenerateNormalizationPlanCommand` still use `Locale.getDefault()` unless
configured directly.

Two behavior changes apply even when `SqlappConfig` is not customized:

- **Passing `null` to command handlers now falls back to `SqlappConfig`.**
  Previously, calling `setCommitHandler(null)`, `setLastCommitHandler(null)`,
  `setRollbackHandler(null)`, `setReleaseConnectionHandler(null)` or
  `setReleaseConnectionAndCloseDataSourceHandler(null)` on
  `AbstractDataSourceCommand` disabled the action as a no-op. It now falls back
  to the default handler in `SqlappConfig` (for example, `Connection::commit`).
  Pass an explicit no-op lambda such as `conn -> {}` to disable a handler.
- **Display formatting differences in `Dialect.getValueForDisplay`.**
  ClickHouse columns without a native type name now display booleans as `true`
  instead of `1`, timestamps with a trailing `.0`, `DATE` columns given a
  `Timestamp` with the time component included, and `TIME` values as `10:15:30`
  instead of `1970-01-01 10:15:30`. On the `standard` dialect, passing a
  non-UUID `byte[]` (neither 16 binary bytes nor ASCII UUID text) for a `UUID`
  column now throws instead of producing a Base64 fallback string.

## Logical names of tables in Schema XML

Schema XML now stores the logical name of tables, views and other schema objects as
`displayName`. Earlier versions wrote it only for columns and other child objects and lost
it for tables. The attribute appears only when a logical name is set. Schema comparisons
still ignore it.

## Enum label order in schema comparisons

Column and Domain equality and schema differences now compare the declaration
order of enum labels and SET values. Reordering an unchanged set of labels now
reports a `values` change and may generate ALTER SQL or an unsupported-operation
error where the dialect cannot alter it. Preserve declaration order when
constructing the Set passed to the model, and review newly reported differences.
Public API signatures, label text storage and Schema XML syntax are unchanged.

## Text map iteration without Jackson in the public API

`dev.sqlapp.iterable.TextMapIterable`, its four constructors accepting Jackson
`ObjectReader`, and `getObjectReader()` have been removed from the public API.
Use `DataFormat.CSV.createMapIterable(source)` (or `TSV`, `SSV`, `JSONL`, `YAML`)
with a `File`, `Path`, `InputStream` or `Reader` instead. For example:

```java
var rows = DataFormat.CSV.createMapIterable(path);
```

The Jackson-backed iterator is now an internal implementation. Reading behavior
is unchanged; this path still uses Jackson internally.
Passing a custom `ObjectReader` is no longer supported. Close the returned
`AutoCloseable` iterator when stopping before exhaustion.

## Read-only ROWVERSION entity properties

In sqlapp-jdbc, Schema columns of DataType.ROWVERSION are now non-writable,
including mappings to handwritten entities. Like computed columns, they are
omitted from insert, update, merge and tree writes, and from FileExport CSV
output. Explicitly selecting such a column for export is rejected. This is an
incompatible behavior change for applications that previously supplied these
values or exported them. SELECT still reads the property. Do not add DbGenerated
for ROWVERSION: insert/update do not refresh it; select again to read the current
value. Identity generated-key write-back remains available. This change does not
add ROWVERSION optimistic locking or change public API signatures.

File imports also treat ROWVERSION as read-only, even without a mapped property.
Omit it from CSV/JSONL input: a NOT NULL ROWVERSION needs no input value and is
excluded from missing-column reports and default-only inserts. Including it
produces READ_ONLY_COLUMN; remove or explicitly ignore the field. BulkInput
omits it during automatic column selection and rejects explicit selection.
FileExport CSV can be imported unchanged when its exported columns provide the
required keys/values; identity handling still requires its existing options.

## Rename settings and declared table renames

The rename settings now also cover tables and have new names. The old names are not
accepted.

| Old | New |
|---|---|
| `columnRenameDetection` (Gradle, configuration file, report) | `renameDetection` |
| `columnRenamesFile` (Gradle, configuration file) | `renamesFile` |
| `ColumnRenameDetection` | `RenameDetection` |
| `ColumnRenameDeclarationException` | `RenameDeclarationException` |
| `ColumnRenamesFile` | `RenamesFile`; `read` returns `RenameDeclarations` with `tables()` and `columns()` |
| `EqualsHandler.validateColumnRenameSettings` | `validateRenameSettings` |

The declaration file accepts `tables:`, which was an error before; see
[table renames](gradle-plugin/column-renames.md#table-renames). Without declarations the
generated SQL is unchanged. Code that switches over `SchemaChangeKind` needs a case for
`RENAME_TABLE`.

## Desktop application name and packages

The Swing application is now named sqlapp Desktop. The Gradle task `desktopZip` is
replaced by `desktopPortable`, which also creates macOS and Linux packages. The
packaged folder, launcher and files are named `sqlapp-desktop` instead of
`sqlapp-swing`; update shortcuts and scripts. The module name, `installDist` and the
settings in `~/.sqlapp` are unchanged. See the
[desktop guide](../sqlapp-swing/README.md#packages-with-java-included).

The application now opens on **Project** and groups its screens by **Migrations**,
**Transfer**, **Reports** and **Tools**. The main class is
`dev.sqlapp.swing.DesktopApplication` instead of `dev.sqlapp.swing.MigrationApplication`;
update own launch configurations. Gradle `run` and the packaged launchers need no change.

## Setup and finalize SQL without pending migrations

`migration` and `replayMigrations` now skip `setupSqlDirectory` and
`finalizeSqlDirectory` when no versioned or repeatable migration is pending.
Previously both ran on every invocation. `migrationPlan` reports zero statements
for them in that case. Run SQL that must execute every time, such as statistics
updates, outside `migration`. Regenerate a reviewed plan that has nothing pending
but contains setup or finalize statements.

## Replay baseline

`replayMigrations` adds paired `baselineSchemaFile` and `baselineVersion` inputs.
`baselineHistoryTableName` defaults to the original migration history name, or
`changelog`, solely for stripping baseline history. Execution still uses private
history and an explicit task-local connection. With a baseline, an empty
`includeSchemas` selects its schemas instead of the current schema. See the
[baseline guide](gradle-plugin/migration-replay.md#starting-from-a-baseline).

An exported baseline's catalog name can differ from the disposable database.
Replay warns with both names and creates objects in the connected catalog;
the product check, exact schema names and pre-mutation empty checks still apply.
PostgreSQL schema and catalog exports, plus MySQL/MariaDB baselines, are covered
by disposable-container tests with zero differences from full SQL replay.

## Disposable database metadata safety

Replay and rehearsal now use the dialect's catalog identity for metadata lookup;
this fixes MySQL's default JDBC database term. The additive
`SchemaReader.isSystemSchema` hook protects PostgreSQL system and temporary
namespaces in disposable scopes without filtering normal metadata discovery.
History definitions explicitly mark primary-key columns NOT NULL and preserve
server-reported named NOT NULL constraints, fixing PostgreSQL 18 history
normalization. No XML format or existing property names change.

## Export table metadata selection

`exportSchemaXml` now honors `includeTables` and `excludeTables` for table
metadata and rows; previous versions silently ignored these task properties.
They combine with schema/object filters and do not select or remove views,
materialized views or sequences. Existing configurations can therefore export
fewer tables as originally requested. Review exported snapshots before replacing
reviewed migration inputs. No property names or XML formats changed.

## Migration replay XML root and schema identity

`replayMigrations` and `ReplayMigrationsCommand` now default to `target = 'schema'`.
Explicitly set `target = 'catalog'` for multiple output schemas and filter the
target XML as shown in the [replay guide](gradle-plugin/migration-replay.md).
Use `excludeObjects` for cross-object export filtering, or `excludeTables` for
table-only history filtering. A missing selected schema after replay is now an error.
Replay and rehearsal reject case-only mismatches with reported schema names
before mutation.

## Schema collection differences

Schema collections now match by name instead of list order. Regenerate reviewed
diffs: reordering existing schemas no longer generates DROP/CREATE, while genuine
schema additions/deletions and changes inside a matched schema remain changes.

## HiRDB temporal constants and generated keys

HiRDB now emits quoted character constants for `DATE`, `TIME` and `TIMESTAMP`,
so the same value works in INSERT, equality predicates and DEFAULT clauses.
Regenerate reviewed SQL files. `TIME` with non-zero fractional seconds and
`TIMESTAMP` values that cannot fit the declared column precision (0, 2, 4 or 6)
now throw `IllegalArgumentException` before SQL is executed. Previously, the
server rejected some forms or silently truncated finer timestamps, which then
failed equality comparisons. Choose a suitable column or explicitly convert
the value before rendering it; the renderer does not silently round or truncate.

HiRDB `supportsGeneratedKeys()` now returns false. `generatedKeys=true` in the
data generator reports unsupported key retrieval before inserts instead of
calling an unsupported Type4 driver method. Use the unique-parent lookup
in [test data generation](data/test-data-generation.md).

The new `Dialect.getMaxFetchSize()` defaults to `Integer.MAX_VALUE`; HiRDB
returns 4096. JDBC query, generation, export and snapshot reads cap fetch-size
hints without changing configured values or limiting query results. The default
10000 therefore works on HiRDB without an override. Zero and driver-specific
negative hints retain their existing behavior. Snapshot fallback execution now
begins its owned transaction before opening the current-target cursor, avoiding
cursor invalidation; a caller-owned transaction is still neither committed nor
reconfigured.

HiRDB `onlyCurrentSchema` now queries the server instead of the unavailable
JDBC schema accessor. Empty temporal strings converted to null produce `NULL`,
and precision errors identify the column, original value and declared precision.
These changes were verified only on HiRDB 10-00 / Type4 JDBC 10-00.

## Schema XML input sources

`SchemaUtils.readXml(String)` now reads only class path root resources using
the thread context class loader. It no longer probes the SchemaUtils package,
files or URLs. `SchemaUtils.readXml(Class<?>, String)` now uses only the specified
class resource lookup. Missing resources throw `FileNotFoundException`.
The String overload now declares `IOException` instead of `FileNotFoundException`
and `XMLStreamException`; update exception handling. Use `readXml(Path)` or
`readXml(File)` for files, and explicitly open URL streams for
`readXml(InputStream)`. XML text belongs in a `StringReader`.
Schema XML format and dialect behavior are unchanged.

## JSON text in tree reads

JSON/JSONB columns read by tree/session operations now use JDBC text conversion
before entering Schema Rows. H2 JSON bytes and driver wrappers therefore remain
JSON documents instead of becoming Base64 or serialized wrapper properties.
Code depending on that incorrect representation must use the JSON text instead.
The new opt-in DbJson property mapping does not change unannotated entity
conversion. See [JSON properties](data/sqlapp-jdbc.md#json-properties).

## Materialized view naming

The shared model now uses `MaterializedView` and `MaterializedViewLog` instead
of `Mview` and `MviewLog`. Rename collections, getter/property interfaces,
metadata readers, SQL factories and their overrides consistently; for example,
`Schema.getMviews()` becomes `Schema.getMaterializedViews()` and
`Schema.getMviewLogs()` becomes `Schema.getMaterializedViewLogs()`.

- Replace `ObjectType.MView` with `ObjectType.MaterializedView`, and enum
  constants `MVIEW`, `MVIEWS`, `MVIEW_LOG` and `MVIEW_LOGS` with
  `MATERIALIZED_VIEW`, `MATERIALIZED_VIEWS`, `MATERIALIZED_VIEW_LOG` and
  `MATERIALIZED_VIEW_LOGS`.
- In Schema XML, rename elements `mview`, `mviews`, `mviewLog` and `mviewLogs`
  to `materializedView`, `materializedViews`, `materializedViewLog` and
  `materializedViewLogs`. Re-export existing schemas or migrate element names
  before loading them. Old names have no compatibility aliases.
- Use `materializedView` / `materializedViews` in schema object selection.
  Update custom expressions and HTML templates that access these properties.
- HTML output uses `materializedviews.html`, `materializedviewlogs.html`,
  `materializedviews/` and `materializedviewlogs/`. Regenerate documentation
  and update external links. Translation keys use the full names as well.
- Excel object types, slow-query schema object types and schema drift diagnostics use `MATERIALIZED_VIEW`
  instead of `MVIEW`; update consumers of these outputs.

Database-owned catalog identifiers and APIs such as `ALL_MVIEWS`, `MVIEW_NAME`
and `DBMS_MVIEW` are unchanged. Generated database SQL keeps its native syntax.

## Gradle JSON formatting

`ConvertDataTask`, `GenerateHtmlDocsTask` and `UpdateDictionariesTask` replace
the `jsonConverter`, `yamlConverter` and `tomlConverter` properties and configuration
methods with `jsonIndentOutput: Property<Boolean>`, an input defaulting to `true`.
Replace `jsonConverter { indentOutput = false }` with `jsonIndentOutput = false`
in Groovy, or `jsonIndentOutput.set(false)` in Kotlin. The value is applied during
task execution and supports Configuration Cache.

The `JsonConverterTaskProperty`, `YamlConverterTaskProperty` and
`TomlConverterTaskProperty` interfaces and their converter getters/setters are
removed. Arbitrary format-converter instances, subclasses and mapper customization
are no longer accepted by these Gradle tasks; use the command API when those
customizations are required. YAML/TOML ignore the JSON indentation flag, so their
former converter properties have no replacement indentation switch. Command and
core converter APIs remain available. Scalar customization now uses declarative
settings and registration as described below.

The corresponding `TaskPropertiesEnum.JSON_CONVERTER`,
`TaskPropertiesEnum.YAML_CONVERTER` and `TaskPropertiesEnum.TOML_CONVERTER`
constants are replaced by `TaskPropertiesEnum.JSON_INDENT_OUTPUT`.

## Declarative Gradle scalar converters

The Gradle extension removes `put(Class, Converter)`, `put(String, Converter)` and
`getConverters()`. Replace them with category settings, `forType(...)`,
`register(TargetType, ConverterType, parameters)` or
`registerFactory(TargetType, FactoryType, parameters)`. Live converter instances
are no longer accepted. `enumEmptyToNull` is now `Property<Boolean>`.
Replace `hasCustomConverters()` with `hasSettings()` and
`setEnumEmptyToNull(boolean)` with `getEnumEmptyToNull().set(...)` in Java callers.
Core and command instance-based APIs remain available. Explicit command converters
now also control CSV/TSV text, overriding column formatters. See
[scalar settings](gradle-plugin/custom-tasks-and-migrations.md#scalar-converter-settings)
for defaults, precedence and typed-output limits.

## Constraint lifecycle state

- `Constraint` and `DomainCheckConstraint` use nullable `enforced` and
  `validated` properties. Replace constraint `isEnabled()` / `setEnabled(...)`
  with `getEnforced()` / `setEnforced(Boolean)`. Enabled properties on indexes,
  triggers, events, masks and system versioning are unchanged.
- `NotNullConstraint.isValidated()` becomes `getValidated()`; its setter accepts
  a nullable Boolean. CHECK and named NOT NULL constraints expose `noInherit`.
- In constraint XML, replace `enabled="true|false"` (or `enable`) with
  `enforced="true|false"`. Old attributes fail with a migration error. Omitted
  enforcement and validation attributes remain unknown, rather than confirmed.
- Replace PostgreSQL specifics `notValid`, `notEnforced` and `noInherit`, Oracle
  `VALIDATED`, and SQL Server `is_not_trusted` with the shared properties.
  Negative flags invert when mapped to the positive shared properties.
- Remove uses of `PostgresConstraintOptions.NOT_VALID`,
  `PostgresConstraintOptions.NO_INHERIT`, and
  `Postgres180CreateCheckConstraintFactory.NOT_ENFORCED`; their public constants
  are removed along with those specifics keys.
- ALTER treats a null target axis as no change requested and preserves the
  original state during recreation. CREATE uses the database default when an
  axis is omitted. Unsupported explicit states fail instead of being discarded.
- Row purge accepts a constraint as a row identity only when enforcement and
  validation are both confirmed. A valid unique index can independently qualify,
  except when its owning constraint is explicitly non-enforced, unvalidated or
  deferred. Re-export metadata before planning destructive maintenance.
- Excel constraint sheets replace the Enabled column with Enforced, Validated
  and No Inherit. Empty enforcement/validation cells mean unknown. HTML shows
  lifecycle columns only when a section contains a non-default state.
- `Postgres180NotNullConstraintBuilder.setNotValid` is removed because it
  generated unsupported SQL. Validation demotion uses constraint recreation.

- ALTER no longer recreates a constraint solely for an explicit true request on
  a fixed or unconfirmable axis. Dialects classify each axis with
  `ConstraintStateSupport` through `getConstraintEnforcementSupport` and
  `getConstraintValidationSupport`. Unconfirmable requests produce
  `SqlType.COMMENT` warnings and remain unfulfilled; metadata is not promoted.
- Oracle omitted axes still preserve their original values. If this produces
  `DISABLE VALIDATE`, generated SQL now warns that table DML is rejected. To
  allow writes, explicitly request both enforcement and validation false.
- DDL risk ruleset version 5 adds `DDL012` for Oracle write restrictions and
  `DDL013` for unfulfilled state requests. `RuleEvaluation` now permits
  `INDETERMINATE` to link warning findings; `NO_RISK_DETECTED` still cannot link
  findings. Consumers must retain these warnings instead of treating omitted
  lifecycle SQL as confirmation of the requested state.


## H2 ROW field names and PostgreSQL column queries

- H2 `ROW(...)` types keep the case and spaces of quoted field names. Schema XML
  exported before this change can hold them in upper case; export it again before
  comparing it with a database.
- `PostgresUtils.setColumnMetadata` takes the name of a user-defined type from the
  `type_name` column of the result set instead of running a query for each column.
  A custom column query must return `type_name`; a missing value is an error.

## DataSource ownership, versioned files, maintenance packages and Gradle naming

- `AbstractDataSourceCommand.isCloseDataSource()` now defaults to `false`, so
  commands no longer close a caller-owned `DataSource` pool unless
  `setCloseDataSource(true)` is requested. `executeNoTran` remains
  non-closing for nested/borrowed executions; standalone non-transactional
  commands use `executeNoTranAndClose`.
- `run.json` (`MaintenanceRunFiles`) and `MigrationCutoverReport` now write
  `formatVersion: 1`. Readers of `run.json`, `MigrationCutoverReportIO`,
  `MaintenancePolicyFile`, `DdlRiskConfigurationFile` and
  `SchemaDriftConfigurationFile` accept missing `formatVersion` as `1` and
  reject non-integer or unknown versions.
- `dev.sqlapp.data.db.command.partition.*` and
  `dev.sqlapp.data.db.command.purge.*` moved into
  `dev.sqlapp.data.db.command.maintenance`, and their internal Jackson
  `JsonNode` helpers (`MaintenancePlanFile`, `IndexPlanReport`,
  `IndexPolicyFile`, `ApprovedPlanFile`, `PartitionPolicyFile`,
  `RowPurgePlanReport`, `RowPurgePolicyFile`) are now package-private.
- `GenerateDiffSqlTask.withVersionDown` now defaults to `false`; the unused
  `withVersionDown` property is removed from `SynchronizeSchemaTask`.
- `CheckSchemaDriftCommand`/`CheckSchemaDriftTask` and
  `DiagnoseDdlRiskCommand`/`DiagnoseDdlRiskTask` rename `configFile` to
  `configurationFile`. `CompareTransferStagingCommand` and
  `CompareTransferStagingTask` rename `failOnDifference` to
  `failOnDifferences`.
- The alias Gradle task `assessAccessOracleMigration`
  (`AssessAccessOracleMigrationTask`) is removed; use `assessDatabaseMigration`
  with `targetDatabase = 'oracle'`.
- In `sqlapp-elk-svg`, `EdgeUtils.calulucateY` is renamed to `calculateY` and
  `SchemaElkUtils.getPartitionRage` is renamed to `getPartitionRange`.

## TiDB integrity and maintenance

TiDB 7.5+ now preserves CHECK enforcement during metadata export and DDL
regeneration. Disabled constraints remain `enforced=false` and generate
`NOT ENFORCED`; enforcement changes generate `ALTER CHECK`. On 7.6+, reading
CHECKs now adds one SHOW CREATE query per table with CHECKs, because the bulk
catalog omits enforcement. The 7.5 path reuses its existing table lookups.

TiDB schema diffs now apply TTL, auto-ID cache, row-ID sharding, placement and
TiFlash setting changes. Previously these differences could generate no SQL.
Review pending diffs before applying them: they now take effect. Unsupported
physical-setting removals and changes to the creation-only pre-split option
fail explicitly; supply explicit target values or reviewed manual DDL.
Same-name index/constraint replacements generate separate DROP and ADD statements.
DDL is nontransactional; a later failure can leave a replacement incomplete.
Clustered or unknown-clustering primary-key replacement requires a reviewed table
rebuild. Public method signatures and Schema XML formats are unchanged.

TiDB detach/retirement and transactional staged replacement are opt-in with
`tidb.assumeWritesStopped=true`. Stop all external writers and DDL and drain
active write transactions before planning/staging; keep them stopped through
verification and recovery. This assertion does not stop or detect writers.
The default remains disabled. The implementation method
`TiDbPartitionApplySupport.pendingDetaches` now declares `SQLException`, matching
the shared interface; direct callers must handle it.

TiDB Transform runs now coordinate model outputs and tree-step tables with
cluster-wide advisory locks and restore their session lock timeout afterwards.
Runs require session `tidb_txn_mode=pessimistic`; optimistic sessions are rejected
before publication. `replacement=DELETE` and whole-second `lockTimeout` values
from 1 to 3600 are accepted. The default timeout is 3 seconds.

TiDB sequence creation now omits the cache clause when `cacheSize` is unset,
using the database default instead of the previous `NOCACHE`. Set `cacheSize=0`
explicitly to preserve uncached creation. This affects TiDB 7.5 and later
supported releases; existing sequences are unchanged.

TiDB native bulk loading does not enforce foreign keys. A bulk insert with
`AUTO` now falls back to JDBC batches for targets with foreign keys; explicitly
requesting `NATIVE` fails. Applications relying on native loading for such tables
must use `AUTO` or `JDBC_BATCH`. This intentionally changes the previous behavior
that could bypass referential integrity.

Native loading is also rejected inside an open transaction or with
`useTransaction=true`: TiDB 7.5 can commit the caller's transaction during a load.
`AUTO` uses JDBC batches for transactional inserts and upsert staging across the
supported releases. Nontransactional native loading can retain partial rows on
failure.

TiDB partition maintenance and row purge now require a stable target identity;
configure `tidb.maintenanceClusterId` consistently for planning and execution on
releases without a readable native identifier. Extended physical metadata is
opt-in with `tidb.readExtendedTableOptions=true`. Review the
[TiDB guide](../sqlapp-core-tidb/README.md) before enabling these features.

## PostgreSQL rules, roles and tablespaces

- The SQL of a PostgreSQL schema now creates its rules, and a schema diff adds,
  replaces and drops them. `DROP RULE` names the table.
- A `Rule` is identified by its table and its name. Rules with one name on two tables no
  longer replace each other, and a rule on a view keeps its `tableName`.
- The SQL of a PostgreSQL catalog, and of the products built on it, leaves out
  roles, users and tablespaces, which belong to the whole cluster. A catalog diff
  no longer generates `DROP ROLE`, `DROP USER` or `DROP TABLESPACE`. Generate the SQL
  from the role, user or tablespace itself.
- The PostgreSQL role reader stores the expiry as `valid until` instead of
  `rolvaliduntil`, and the user reader stores the settings as `config` instead of
  `useconfig`. Read the metadata again before comparing it with older Schema XML.
- From PostgreSQL 9.3, privileges are read from the catalog instead of
  `information_schema`. The result adds sequences, types, schemas, the database,
  tablespaces and the privileges of every role. It leaves out objects of the system
  schemas unless the schema is named, and column privileges that only repeat a table
  privilege.
- A schema diff that drops and creates a view also creates the unchanged rules and
  triggers of the view again.

## Module API dependencies, exception hierarchy and command context

- `Table` no longer reads JDBC directly: the `Table(String, ResultSet)` and
  `Table(String, ResultSet, RowValueConverter)` constructors are removed, and
  `Table.read(Connection)`, `Table.read(ResultSet)`, `Table.readMetaData(ResultSet)`,
  `Table.readData(ResultSet)` and `Table.readData(ResultSet, Consumer)` moved to
  `dev.sqlapp.util.DbUtils` (`readTable`, `readTableMetaData`, `readTableData`).
  `TableRelationTreeHolder` moved from `dev.sqlapp.data.schemas` to
  `dev.sqlapp.jdbc.sql`.
- `dev.sqlapp.util.TextWidthUtils` moved from `sqlapp-core` to
  `dev.sqlapp.elk.util.TextWidthUtils` in `sqlapp-elk-svg`. `sqlapp-core` no
  longer depends on `com.ibm.icu:icu4j`, and `sqlapp-elk-svg` declares `icu4j`
  and `org.eclipse.xtext:org.eclipse.xtext.xbase.lib` as `implementation`
  dependencies.
- `dev.sqlapp.util.DeltaUtils` is no longer part of the public `sqlapp-core` API
  (moved to package-private `dev.sqlapp.data.schemas.DeltaUtils`), and
  `io.github.java-diff-utils:java-diff-utils` is now an `implementation`
  dependency of `sqlapp-core`.
- `sqlapp-command` declares `sqlapp-elk-svg`, `sqlapp-jdbc`, and Apache POI
  (`poi`, `poi-ooxml`) as `implementation` dependencies and drops the unused
  `poi-scratchpad` dependency. `GenerateHtmlDocsCommand.toIframeStyle` is now
  private and `JavaSchemaFiles` is package-private.
- `sqlapp-gradle-plugin` removes the unused `ConfigUtils` class along with its
  `groovy-yaml` and Jackson 2 dependencies and the unused
  `jakarta.activation-api` dependency, and aligns `HikariCP` to `7.1.0` as an
  `implementation` dependency.
- `SqlappJdbcException` now extends `SqlappException`, `ImportValidationException`
  extends `ImportException` (with `Reason.VALIDATION`), and `DdlRiskFileException`
  extends `CommandException`. `ExportException.partialFile` and
  `BulkInputException.errors` are now `transient`.
- `AbstractCommand.initializeContext()` no longer imports all environment
  variables or JVM system properties into the command context. Only
  `SQLAPP_PARAM_<name>` environment variables and `-Dsqlapp.param.<name>`
  system properties are imported automatically (precedence: explicit caller
  context, including explicit `null`, `>` `sqlapp.param.*` `>`
  `SQLAPP_PARAM_*`). Pass other values explicitly via
  `command.getContext().put(...)` (or `parameters` in Gradle).
- `DataSourceConfigFiles` now resolves `${VAR}` and `${VAR:default}`
  placeholders in string values when applying settings (JVM system properties
  take precedence over environment variables; unset variables without a default
  fail fast; escape literal placeholders with `\${...}`).
- `SqlOperation`, `Converter`, `Converters`, `BulkOption`, `BulkUpsertOption`,
  `BulkMigrationCheckpoint`, `BulkMigrationRepairOption`,
  `BulkMigrationRetryOption`, `ChunkedBulkMigrationOption`, `GeneratedKeyInfo`,
  `AbstractDto` (`ParameterDefinition`), `FixedByteLengthFileSetting`
  (`FixedByteLengthFieldSetting`), `ColumnStartValue`, and the dialect
  `JdbcTypeHandler` / `IntervalTypeHandler` classes in ClickHouse, Databricks,
  Dr.Sum, DuckDB, Informix, SQLite and Vertica no longer implement
  `java.io.Serializable`. Value types (`IntervalValue`, `AbstractGeometry`),
  utility collections (`dev.sqlapp.util`) and exceptions remain `Serializable`.


## sqlapp-jdbc writes on drivers that keep auto-commit

sqlapp-jdbc now refuses writes with `UNSUPPORTED`, before any SQL, when a connection
still reports auto-commit after the client disabled it, as the Databricks JDBC driver
does. Before, such writes ran with every statement committing on its own and reported
`COMMITTED`, or `ROLLED_BACK` after a failure that left earlier rows in place. Reads
are unchanged. Write to these databases with their own tools or the bulk and
migration commands that support them. See
[Transactions](data/sqlapp-jdbc.md#transactions).

## Firebird and SAP HANA fractional seconds

The Firebird dialect now states that `TIME` and `TIMESTAMP`, and from Firebird 4.0
their `WITH TIME ZONE` forms, have 4 fractional digits, the 100-microsecond units the
server stores; it truncates further digits. The SAP HANA dialect states that
`TIMESTAMP` has 7. DDL is unchanged. Writers that respect the column precision now
use these digits:

- Firebird metadata readers report a length of 4 for these columns, so a comparison
  with Schema XML saved before shows a length change.
- [File imports](data/sqlapp-jdbc.md#importing-files) refuse a value with more
  fractional digits, 5 or more on Firebird and 8 or more on SAP HANA, with
  `OUT_OF_RANGE` instead of letting the server truncate it.
- [Audit values](data/sqlapp-jdbc.md#audit-values) are rounded to these digits.
  Before, a Firebird audit time could differ from the one stored, and SAP HANA,
  where a `TIMESTAMP` cannot declare its precision, refused application audit times.

## TimesTen dialect removed

The TimesTen dialect of `sqlapp-core-oracle` is removed. It held only old type
registrations and was never tested on a server. A TimesTen connection is no longer
recognized.

## Date and time literals in generated SQL

SQL that contains values as literals, such as generated `INSERT` statements and
`/*#value;literal*/`, now keeps the whole value and runs on the database. Reviewed SQL
files can differ after regeneration:

- `TIME` values keep their fraction (`'03:04:05.123456'`); before, digits below a
  millisecond were lost. Whole seconds have no `.000`, which Db2 refused.
- Oracle `DATE` is `TO_DATE('…', 'YYYY-MM-DD HH24:MI:SS')`; before, it had no quotes.
  Fractional seconds, which `DATE` cannot hold, are left out. Oracle
  `TIMESTAMP WITH TIME ZONE` is a `TIMESTAMP '…'` literal with the offset.
- SQL Server `DATE`, `TIME`, `DATETIME2` and `DATETIMEOFFSET` are strings; the
  JDBC escapes failed, or could not be compared with the column.
- `DATE` is `DATE '…'` on PostgreSQL and `{d '…'}` where the JDBC escape stays; before,
  both were `{ts '…'}` without a time.
- HSQLDB, H2 and DuckDB values with an offset use the literals of the database, and
  DuckDB `TIMESTAMP` is no longer a JDBC escape, which its driver does not translate.
- Spanner `TIMESTAMP` is written in UTC with `Z`; before, the server read the text in its
  own default zone.
- `DATETIME` values have quotes on Informix and SAP HANA, and MySQL before
  5.6.4 no longer fails with a `ClassCastException`.

A value with an offset in a column without a zone is still converted to the default
zone of the JVM, as for a bind value. For Java code, the converter and formatter of
`TimeType` now use `LocalTime` instead of `java.sql.Time`.

## Named object collection lookups

All `AbstractNamedObjectCollection.getAll(...)` overloads now require every name
to exist and throw `IllegalArgumentException` with the missing name. Previously,
array and list inputs retained nulls, while collection inputs silently skipped
missing names. Use `getAllPresent(...)` when skipping missing objects is intended.
Both bulk APIs preserve request order and repeated names, and reject null inputs
and null name elements. `Row.getAll(...)` now also rejects missing column names;
null values in existing columns are retained.

`find(name)` continues to respect the collection's case sensitivity.
Use `findIgnoreCase(name)` to ignore case explicitly. Reference-column lookups
also respect case sensitivity after a referenced column is renamed only by case;
the old spelling no longer resolves in case-sensitive collections.
Schema XML structure and single-lookup specific-name priority are unchanged.

## Converter registry mutations

`Converters.getConverterMap()` now returns an unmodifiable snapshot instead of
a mutable internal map, and excludes cached inherited-type lookups. Replace map
mutations with `put(...)` or `setConverterMap(...)`. The latter copies its input
and replaces all registrations; subsequent input-map changes have no effect.
Both mutation methods invalidate lookup caches and reject null keys or converters;
bulk replacement also rejects a null map. Converter instances remain mutable.
Configure the shared default before conversion work starts; concurrent
reconfiguration is not supported.


## Namespace and website migration

All Java packages move from `com.sqlapp` to `dev.sqlapp`. Recompile applications
and update imports, fully qualified class names, reflection configuration, logging
categories, Spring scanning, service registrations and resource paths. Java
serialized objects containing old class names need migration or regeneration.
No aliases for the old namespace are provided.
Run a clean build after updating source checkouts so old class files and service
descriptors do not remain in build output.

Maven group IDs change from `com.sqlapp` to `dev.sqlapp`; existing artifact names
are unchanged. The first release under the new namespace is `0.95.0`.
This is a new release line, not a downgrade of the old coordinates. Breaking
changes remain possible until `1.0`. The Gradle plugin ID changes from `com.sqlapp.db` to
`dev.sqlapp.db`. Update all sqlapp dependencies and plugins together. Automatic
module names and OSGi symbolic names also use the new namespace.

The new release line also provides `dev.sqlapp:sqlapp-bom` to align module
versions; see [BOM examples](artifacts.md#align-versions-with-the-bom). Java 25 is
required. Keep the plugin and library versions aligned when migrating.

The documentation website moves to <https://sqlapp.dev/> with a root base path.
GitHub repository URLs are unchanged. Regenerate generated code and documentation
that refers to the old packages. Schema XML element names and database SQL are
unchanged by the package rename; custom class-name settings must be updated.

## Unified maintenance tasks

The partition tasks are replaced by the maintenance tasks of
[Database maintenance](development/maintenance.md). The `partitions`,
`rowPurge` and `indexes` kinds are supported in this version.

| Before | Now |
|---|---|
| `planPartitionMaintenance`, `PlanPartitionMaintenanceTask` | `planMaintenance`, `PlanMaintenanceTask` |
| `applyPartitionMaintenance`, `ApplyPartitionMaintenanceTask` | `applyMaintenance`, `ApplyMaintenanceTask` |
| `PlanPartitionMaintenanceCommand`, `ApplyPartitionMaintenanceCommand` | `PlanMaintenanceCommand`, `ApplyMaintenanceCommand` in `dev.sqlapp.data.db.command.maintenance` |
| Policy file root `policies:` | Section `partitions:` of `maintenance.yaml`; a file with another root key is an error |
| `allowedExpiryOperations`: `DETACH`, `FINALIZE`, `DROP_PARTITION`, `MOVE`, `ARCHIVE`, `DROP` | `allowedOperations`: `PARTITION_DETACH`, `PARTITION_FINALIZE`, `PARTITION_DROP`, `PARTITION_MOVE`, `DETACHED_TABLE_ARCHIVE`, `DETACHED_TABLE_DROP` |
| `allowDefaultRowMove = true` | `PARTITION_DEFAULT_ROW_MOVE` in `allowedOperations` |
| Default run directory `partition-maintenance/runs` | `maintenance/runs` |
| Plan JSON with `policies` at the root | Plan JSON with the partition plan under `kinds.partitions` |
| `getResult()`, `getTargets()` of the commands | `getPartitionResult()`, `getPartitionTargets()` |

Rename the root key of the policy file, the task blocks and the task settings.
Plans written by the old task are rejected: plan again before an apply with
`approvedPlanFile`. The run records keep their format, but the apply needs them
to finish pending detaches and to archive or drop detached tables; when
`runDirectory` is not set and `partition-maintenance/runs` exists, both tasks
stop and name both directories. Either set `runDirectory` to the old directory
or move its contents to `maintenance/runs`.

In `sqlapp-core`, `DatabaseIdentity` moves to `dev.sqlapp.data.db.maintenance`,
`ParentTableIdentity` becomes `TableIdentity`, `PartitionRunInfo` becomes
`MaintenanceRun`, and the session methods of `PartitionApplySupport` move to
its new parent `MaintenanceSessionSupport`, where `resolveParent` is named
`resolveTable`. `PartitionPolicyFile` reads only a `partitions` list;
`MaintenancePolicyFile` reads the whole file. All partition maintenance classes
move from `dev.sqlapp.data.db.partition` to
`dev.sqlapp.data.db.maintenance.partition`, and all row-purge classes move from
`dev.sqlapp.data.db.purge` to `dev.sqlapp.data.db.maintenance.purge`, alongside
`dev.sqlapp.data.db.maintenance.index`.

Row purge joins the same tasks; see [Row purge](gradle-plugin/row-purge.md):

- `RowPurgePolicyFile` reads the `rowPurge` section of `maintenance.yaml`
  instead of a file with a root `policies:` list; its `read(File)` and
  `read(String)` are replaced by `read(JsonNode, String, List<String>)`, and
  errors are named `rowPurge[0].batchSize` instead of
  `Row purge policy policies[0].batchSize`. `MaintenancePolicyFile.Policies`
  has a third component, `rowPurge`.
- Policy IDs are unique across all sections of the file, and a duplicate YAML
  key is an error in every section.
- One apply runs all kinds with one run ID and one run directory. A failing
  kind does not stop the later kinds; the task fails at the end. In `run.json`,
  the results of the partitions (`successful`, `connectionState`, `summary`,
  `tables`) move under a `partitions` key, and row purge adds `rowPurge`;
  `status` and `successful` at the root describe the whole run. The partition
  history ignores the `rowPurge-*.json` files of a run directory.
- `ApplyMaintenanceCommand` closes the data source once after all kinds.
- `MaintenanceKind.ROW_PURGE` is implemented, and `MaintenanceOperation` has
  `ROW_DELETE`. `planMaintenance` has `countMode` (default `BOUNDED`), which
  counts the rows row purge would delete.

Index maintenance joins them for SQL Server; see
[Index maintenance](gradle-plugin/index-maintenance.md):

- The `indexes` section of `maintenance.yaml` is read instead of being rejected
  as not supported. `MaintenancePolicyFile.Policies` has a fourth component,
  `indexes`.
- `MaintenanceKind.INDEXES` is implemented, and `MaintenanceOperation` has
  `INDEX_REBUILD_OFFLINE`. `applyMaintenance` has `maxDuration` (default none).
- On SQL Server 2005 and later, `Dialect.createMaintenanceSessionSupport()`
  returns `SqlServerMaintenanceSessionSupport`, which also takes the run lock
  for a session; partition maintenance still uses
  `createPartitionApplySupport()`.
- The partition history also ignores the `indexes-*.json` files of a run
  directory.

[Statistics maintenance](gradle-plugin/statistics-maintenance.md) for SQL Server
and PostgreSQL completes the kinds:

- The `statistics` section is read instead of being rejected.
  `MaintenancePolicyFile.Policies` has the component `statistics` before
  `housekeeping`.
- `MaintenanceKind.isImplemented()` is removed, because every kind is
  implemented.

## Index predicates, included columns and index matching

SQL generation no longer drops an index predicate (`Index.where`) or included
columns (`Index.getIncludedColumns()`) that the target database cannot create; it fails
with an error naming the index. This affects Schema XML, `generateDiffSql` and
direct SQL generation for H2, HSQLDB, MySQL and MariaDB (predicates), Oracle, SAP
HANA, Informix, Access and Db2 for Linux, UNIX and Windows (both), PostgreSQL
before 11 (included columns), SQL Server 2000 (both) and 2005 (predicates), and
Dr.Sum (included columns). Remove the feature from the Schema for such a target
or keep the index in a separate migration. A custom `AbstractCreateIndexFactory`
that writes these features must override `handlesWhere(Index)` or
`handlesIncludes(Index)`; an override of `addObjectDetail` that does not call the
base method should call `checkFeatures(index)` first.

`IndexCollection.find` no longer matches an index by its key columns alone. A
name match anywhere in the collection wins; otherwise only the one index with the
same keys, uniqueness, kind, predicate and included columns matches. Schema diffs
therefore drop and create an index whose predicate or included columns changed
instead of pairing it with another same-key index, and `addAll` keeps same-key
indexes that differ in them. The order of included columns is no longer a
difference. Renaming a column also renames it in included columns.

`@DbIndex` gains `where`, `noWhere`, `includes` and `noIncludes`. A declared
index whose keys or uniqueness change now keeps the predicate, included columns,
kind and options of the baseline index instead of becoming a plain index.

## Java schema declarations: sequences and file version 2

`generateJavaSchema` writes `managed-scope.yaml` with `formatVersion: 2`, which
adds `sequences`. It still reads version 1 files, as having no managed sequences,
but an older sqlapp cannot read the new file: upgrade every build that shares the
scope together. `dropsFile` accepts version 1 and 2; `kind: SEQUENCE` needs
version 2.

In the Java API, `ManagedScope` has a second component `sequences`; the
one-argument constructor remains for tables only. `SchemaDrop.table()` is null
for the new `Kind.SEQUENCE`, and a switch over `SchemaDrop.Kind` needs the new
constant.

`java-schema-report.json` moves to format version 2. It adds `status`, and
`inputs.declarationFingerprint` is replaced by `structuralFingerprint` with
`fingerprintVersion`. The new value differs from the old one for the same
declarations, once: it no longer includes `@DbVersion`, `@DbChildren` or the
annotations of excluded properties. Replace any recorded or approved value.
`SchemaDeclaration.fingerprint()` is renamed to `structuralFingerprint()`.
Version 1 reports are still accepted as `baselineReportFile`.

A failed `generateJavaSchema` run now replaces the earlier outputs of its
directory with a `FAILED` report and, when available,
`partial-candidate-schema.xml`, instead of leaving them in place. Copy reviewed
outputs out of the directory before rerunning, as before.

## sqlapp-jdbc additive schema changes and timeouts

Entity update, merge and tree/session writes now operate on mapped columns even
when the table has other writable columns. They previously rejected such mappings.
Unmapped columns are omitted from inserts and never updated. A missing required
insert value is now a database error rather than a mapping rejection for merge
and tree writes. Session projections must include mapped write columns and keys,
but no longer need unrelated database columns. Mapped nulls are still written;
request patches must explicitly select update columns.

`WriteOptions.updateColumns(...)` limits the matched branch of merge/batchMerge
without removing insert values. `Builder.queryTimeout(...)` adds a shared JDBC
statement limit; Spring transaction deadlines now shorten it and individual SQL
limits automatically. An expired transaction fails before further SQL. Timed
bulk/staging loads select JDBC batches instead of native transfer and report the
change, which may reduce throughput. The limit does not cover the entire import,
application callbacks, connection acquisition or transaction completion. Custom
connection providers can implement `ConnectionLease.remainingTimeoutSeconds()`.

## sqlapp-jdbc transaction outcomes and input names

`WriteException.getTransactionOutcome()` exposes transaction state without a
partial result. Failures caught inside an owned transaction are finalized when
the enclosing transaction ends. Read the exception's `getResult()` again to see
the updated partial result; earlier result snapshots are unchanged. A failed
rollback is now a suppressed `WriteException` with reason `ROLLBACK_FAILED`,
outcome `UNKNOWN` and the original rollback failure as its cause, instead of a
directly suppressed driver exception. Update exhaustive switches over
`WriteException.Reason` and code inspecting suppressed rollback failures.

Finalization applies only to failures from the enclosing transaction's scope;
independent transactions retain their own state. Partial results of
`ImportException`, `BulkInputException` and `TreeWriteException` are finalized
under the same rule.

File Import and Java bulk insert now reject a NULL version even for a nullable
database column; supply an explicit version, normally zero. Unlike entity insert,
they do not initialize it. XLSX import into a DATE column now rejects non-midnight
times instead of discarding the time; use date-only cells or a timestamp column.

File Import, Java bulk input and CSV Export settings now reject a name that
identifies different DB columns as a column name and a Java property name.
Previously the DB column won silently. Use an unambiguous name or rename the Java
property. File headers and named object-record fields retain column precedence.
Ordinary entity writes still accept Java property names only. Explicit Schema
objects are shared; do not modify them or their descendants after building a
client while it is in use.

## Automatic Schema discovery for sqlapp-jdbc

Registering entities with `.register(...)` without `.schema(...)` now discovers
their table metadata during `build()`. Previously this failed without connecting.
The database tables must exist and be readable at that time. Explicit Schema,
including an empty Schema, disables discovery and remains authoritative; missing
tables are not fetched to supplement it. SQL-only clients still do not connect at
construction. Metadata is cached for the client lifetime; rebuild after schema changes.

In Boot, `sqlapp.jdbc.entities` without `sqlapp.jdbc.schema-locations` now accesses
the database during startup, after Boot's database initializers. Supplying Schema
XML retains offline construction. No DDL is run by the client.

## Parquet included in core {#parquet-libraries-in-sqlapp-parquet}

Parquet is now included in `sqlapp-core` using Hardwood 1.1.0.CR2 and the Snappy,
ZSTD and LZ4 codecs. The `sqlapp-parquet` artifact is retired; remove it from
dependency declarations. Apache Parquet Java, Hadoop and Aircompressor are no
longer used, including in tests. Applications that borrowed these libraries from
sqlapp must declare them themselves.

The obsolete `ParquetTableIO.requireAvailable()` method is removed. Other Java
entry points, flat files, Schema XML and configuration remain unchanged.
Hardwood's writer API is experimental. SNAPPY, GZIP, ZSTD, LZ4_RAW and legacy LZ4
compressed files can be read; errors name missing optional codec dependencies.

## sqlapp-jdbc empty lists

An empty or null list for `IN` or `NOT IN` now fails with `SqlTemplateException` before
any SQL runs. Until now its condition disappeared from the SQL, which could change the
selected rows. Put the condition inside `/*if isNotEmpty(ids)*/`, or do not run the SQL
for an empty list. In the root query of a tree session the failure is a
`TreeWriteException`. The template classes of `sqlapp-core` now fail in the same way; see
[Values in two-way SQL](#values-in-two-way-sql).

## sqlapp-jdbc failure messages and SQL log

Messages of `SqlappJdbcException` now end with `(getSql() returns the SQL)` when
the new `getSql()` has the failed SQL; update code that compares whole messages.
The client now logs SQL at `DEBUG` with the logger
`dev.sqlapp.jdbc.client.SqlappJdbcClient`. Bind values are logged only with
`Builder.logParameterValues(true)`.

## sqlapp-jdbc file formats

`ImportFormat` adds `XLSX`, `JSONL`, `YAML` and `PARQUET`; update exhaustive
switches over this enum. File Import now recognizes these filename extensions,
including `.yml` as YAML. Existing CSV/TSV defaults and operations are unchanged.
Parquet rejects `charset(...)` because it uses typed binary input. JSONL/YAML
now resolve every record against the registered Schema and allow varying field
sets. Omission uses defaults on insert and preserves existing values on update;
explicit null still writes NULL. Empty JSONL files/YAML sequences are accepted.
These formats now select JDBC batches to retain per-record presence; staging
settings are refused. CSV/TSV/XLSX/Parquet routing is unchanged.

## sqlapp-jdbc Java bulk input

The explicit Java bulk API adds `BulkInput` and `BulkInputException`.
`ImportException.Reason` adds `SOURCE` and `VALIDATION`; update exhaustive
switches over that enum. Existing file imports keep their two-pass validation
and fingerprint contract. Java bulk input validates while consuming and may
require rollback after earlier writes; inspect the result's transaction outcome.
Ordinary CRUD/batch methods and Schema XML are unchanged.

## sqlapp-jdbc conditional insertion

`WriteOperation` adds `INSERT_NOT_EXISTS` for the new explicit entity operation.
Update exhaustive switches over this enum. Existing insert, update and merge
contracts are unchanged; conditional insertion does not report generated values.

## sqlapp-jdbc binary file values

File Import now requires canonical padded standard Base64 for non-NULL binary
columns, paired with CSV Export. Convert earlier hex, raw-text, unpadded or
whitespace-containing binary fields before importing. Invalid encodings fail
validation before target writes. An unquoted empty field is NULL; a quoted empty
CSV field is a zero-length byte array. Shared converters are unchanged.

## Partition maintenance

To support direct partition expiry on auto-partitioned databases (ClickHouse
24.8+ and Vertica 25.1+ `DROP_PARTITION` and `MOVE`), the Java API in
`dev.sqlapp.data.db.partition` and the Vertica dialect resolver have the
following pre-1.0 changes:

- `VerticaDialectResolver` now resolves Vertica 25.1 and later to
  `Vertica25_1` (inheriting from `Vertica12_0_4`), enabling retention-based
  partition maintenance (`DROP_PARTITION` and `MOVE`) on Vertica 25.1+. Older
  Vertica versions continue to resolve to earlier dialect classes and report
  `UNSUPPORTED` for partition maintenance. Update tests or callers that assert
  the concrete dialect class for Vertica 25.1+.
- `PartitionPlan.detaches()` has been renamed to `PartitionPlan.expiries()`.
  Update Java callers and tests that inspect planned expiry operations.
- `PartitionExpiry.Action` adds `DROP_PARTITION` and `MOVE`, and
  `PartitionOperation` / `PartitionApprovedPlan.Operation` add `DROP_PARTITION`
  and `MOVE_PARTITION`. Update exhaustive switches on those enums.
- `PartitionPolicy`, `PartitionExpiry`, `ParentTableIdentity`,
  `PartitionEnvironment`, `PlannedPartition`, and
  `PartitionRunRecorder.DetachTarget` gained optional record components while
  keeping existing compatibility constructors. Existing `DETACH` policies
  retain their exact `policyFingerprint`, so existing approved plans remain
  valid.
- No YAML configuration change is required for existing RDBMS policies
  (`expiry.mode` remains required for `DETACH`).

## Schema XML format version and `hierarchy`

The root element of written Schema XML now carries `formatVersion="1"`. Files
without the attribute still load as version 1; any other value fails with an
error. Reviewed XML snapshots and text comparisons gain the attribute on the
root element, and `StaxWriter.setWriteFormatVersion(false)` turns it off for
non-Schema output.

The object and routine privilege attribute `hierachy` is renamed to
`hierarchy`, and the Java API with it: `HierachyProperty` is now
`HierarchyProperty`, `isHierachy()`/`setHierachy(...)` are now
`isHierarchy()`/`setHierarchy(...)`, and `SchemaProperties.HIERACHY` is now
`SchemaProperties.HIERARCHY`. The reader ignores the old attribute name, so a
file written by an earlier release loses `WITH HIERARCHY OPTION` grants. Export
the schema again, or rename the attribute in saved XML, for example with
`sed -i 's/ hierachy=/ hierarchy=/g' Catalog.xml`.

## Credentials in Schema XML

Schema XML no longer holds credentials by default. The `password` attribute of
users, database links, public database links and table links, and the
`passwordEncrypted` attribute of links, are not written, and a file that has one
of them fails to load with an error naming the attribute. Remove the attributes
from saved XML, or opt in on both sides:
`StaxWriter.setWriteCredentials(true)` writes them and
`XmlReaderOptions.setIncludeCredentials(true)` loads them. With the option on,
the file holds the plain-text password or hash that the model carries.

The MySQL, Oracle and PostgreSQL user readers no longer select or set the
password hash, and the H2 table link reader no longer sets the link password.
`equals`, diff and `toString` of users and links ignore the password and its
encryption flag, so a change of password alone is not a schema difference and
generates no `ALTER`. The Java getters and setters remain: set a password at run
time when generating DDL that needs one, such as `CREATE USER` for HiRDB or SAP
HANA, or `CREATE DATABASE LINK` for EDB Postgres Advanced Server.

## Migration fingerprints

Migration plans, execution reports and environment snapshots compute their
fingerprints with the typed `FingerprintBuilder` encoding, which tells `null`
from the text `null`. Plans move to format version 10, execution reports to
format version 4 and environment snapshots to format version 2. Files written
in an earlier format are rejected: create plans, reports and snapshots again,
and replace approved values such as `expectedPlanFingerprint`,
`expectedReportFingerprint` and `expectedDatabaseConnectionFingerprint`.
The database connection fingerprint, the pipeline fingerprint approved with
`expectedConfigurationFingerprint` of `runMigrationPipeline`, and its load and
model fingerprints change in the same way. `FingerprintBuilder.addLegacy` is
removed.

## Date-time Schema properties

`createdAt`, `lastAlteredAt`, `lockedAt`, `expiredAt`, `executeAt`,
`lastExecuted`, `starts`, `ends` and `purgeStart` are `java.time.LocalDateTime`
instead of `java.sql.Timestamp`, and the `java.util.Date` setter overloads are
removed. Pass a `LocalDateTime`, for example `timestamp.toLocalDateTime()` or
`DateUtils.toLocalDateTime(date)`. Metadata readers convert the driver's
`Timestamp` in the JVM default time zone, as before. Schema XML keeps the same
`uuuu-MM-dd HH:mm:ss[.fraction]` text, so saved files load unchanged; the
`toString` of these values, and with it schema diff text, uses the ISO form,
such as `2011-01-01T00:00`.

## TOML root values

Jackson 3.3 now rejects root-level arrays when writing TOML instead of producing
invalid TOML. When calling `TomlConverter.toJsonString`, place lists under a named
key, for example `Map.of("items", rows)`. The command row-export format already
uses object roots and requires no configuration change.

## Product identity of derived databases in Schema XML

Schema XML read from a database whose JDBC driver reports its upstream product
now records the derived product, so SQL generated later without a connection
uses that product's dialect instead of plain PostgreSQL or MySQL:

| Database | Previously recorded | Now recorded |
|---|---|---|
| YugabyteDB, AlloyDB, EDB Postgres Advanced Server, Aurora PostgreSQL | `PostgreSQL` and the engine version | The product name and the engine version |
| Aurora MySQL | `MySQL` and the engine version | `Aurora MySQL` and the engine version |
| CockroachDB | `PostgreSQL 13` (the emulated version) | `CockroachDB` and the release |
| openGauss | `PostgreSQL 9.2` | `openGauss`, the release and `opengauss.sqlCompatibility` |

Metadata reading is unchanged. Re-export Schema XML written by earlier versions
from these databases; that XML still resolves to the upstream dialect. Other
databases record what the driver reports, as before. `new CockroachDB()` and
dialects not obtained from the resolver have no release and keep the reported
identity.

## PostgreSQL 8.2–9.6 table storage parameters {#postgresql-82-96-table-storage-parameters}

Tables read from PostgreSQL 8.2 through 9.6 now keep `fillfactor` and the
`autovacuum_*` storage parameters set on the table as Schema specifics, under
the names PostgreSQL 10 and later already use. Earlier versions dropped them, so
a recreated table lost its `fillfactor`; `CREATE TABLE` now writes it back as
`WITH (fillfactor = ...)`. Before 10 only values set on the table are recorded,
while 10 and later also record the server's autovacuum settings. Re-export Schema
XML read from these versions to pick up the parameters. Reading 10 and later is
unchanged.

## Apache POI 6

`sqlapp-core` and `sqlapp-command` now expose Apache POI 6.0.1 instead of 5.5.1.
POI 6 removes deprecated APIs and requires Java 17 or later; sqlapp already
requires Java 25. Recompile integrations that use POI types exposed by sqlapp
and update calls to removed POI APIs. sqlapp's Excel formula reader continues
to evaluate formulas rather than relying on cached cell values. There is no
sqlapp configuration or Schema XML change.

## Offline HTML assets

Generated HTML now uses native JavaScript for table controls and bundled syntax
highlighters. Remove `cdnScheme` and `withJquery` from Java `RenderOptions` and
Gradle `RenderOptionExtension` configuration; those properties and their accessors
have been removed. No replacement settings are required. `HighlightMethod.getJs()`,
`getCss()` and `getCommonPath()` now return local `assets/` paths instead of CDN
URLs. Custom templates must use page-relative asset paths (`../` for detail pages).
Keep the generated `assets/` directory, including `NOTICE.txt`, both `LICENSE`
files and `SOURCES.sha256`, when publishing or copying the documentation.

## Transform replacement defaults


`MigrationModelExecutionSettings.DEFAULT`, model commands and Gradle tasks now
use `Replacement.AUTO` instead of an explicit `TRUNCATE`. PostgreSQL, Aurora
PostgreSQL and AlloyDB resolve AUTO to TRUNCATE; YugabyteDB and CockroachDB resolve
it to DELETE. Execution evidence records the resolved operation. Explicit
TRUNCATE is rejected on the latter engines. No model YAML change is required.
Update exhaustive switches over `Replacement`, default-value assertions and
custom executors that inspect settings. `isDefault()` now identifies AUTO with
the default lock timeout; an explicit replacement is an override.

## Transform publication outcomes

MySQL and MariaDB Transform publication exceptions now share
`dev.sqlapp.jdbc.transform.MigrationModelPublicationException.Outcome`. The
MySQL-specific exception class and the meaning of `outcome()` and `target()`
are retained, but the enum's binary name and the return type of `outcome()`
have moved from `MySqlModelPublicationException.Outcome` to the shared type.
Update explicit imports to the shared enum and recompile consumers with all
updated sqlapp modules. Existing model YAML and MySQL ownership/lineage markers
are unchanged; MariaDB uses its own ownership namespace.

## Schema diff

The schema diff no longer guesses column renames. When one column disappears and
another appears at the same position, the diff now reports a DROP and an ADD, and
`generateDiffSql` generates them, instead of a `RENAME COLUMN`. A wrong guess used to
keep the old values in a column with a different meaning; a DROP is now visible, and
`diagnoseDdlRisk` reports it as `DDL002`. Most databases cannot add a column in the
middle of a table, so the position was weak evidence for a rename.

To keep the previous behavior, set the rename detection of the equals handler to
`INFER`:

```groovy
generateDiffSql {
    equalsHandler {
        setColumnRenameDetection(dev.sqlapp.data.schemas.ColumnRenameDetection.INFER)
    }
}
```

In Java, use `new DefaultSchemaEqualsHandler().setColumnRenameDetection(ColumnRenameDetection.INFER)`.
With `NONE`, the Firebird and H2 ALTER factories no longer reject a table diff that
has both a dropped and an added column. With `INFER`, the previous ambiguity checks
still apply.

To rename columns without guessing, declare the renames in a YAML file and set
`columnRenameDetection` to `EXPLICIT` with `columnRenamesFile` on `generateDiffSql`,
`diffSchemaXml` and `diagnoseDdlRisk`. Only the declared pairs become renames; see
[column rename declarations](gradle-plugin/column-renames.md).

The diff now also compares the scale of types that have one, such as DECIMAL and
NUMERIC. A change of only the scale used to be ignored and is now a difference that
generates SQL.

## SQL generation

The generic JDBC column reader now rejects generated columns when their expression
cannot be preserved. Use a vendor metadata reader that reads the generation formula
or complete table DDL. A derived reader can populate `Column.formula` in
`createColumn` or `completeColumn`; the latter runs before validation and allows
Access metadata to supply calculated-column expressions from its native file.
Readers that enrich metadata in bulk can override
`validateGeneratedColumn` and validate after enrichment.

For standard JDBC TIME and TIMESTAMP declarations, column and routine-argument display widths are
converted to fractional-second precision. Unrecognized widths fail with an
actionable error rather than producing an invalid precision. Vendor-specific
datetime declarations remain the responsibility of their metadata reader.

Quoted user type names retain their quotes, case and internal whitespace through
Schema XML and SQL generation. SQL line comments recognize CR, LF and CRLF line
endings while literal values retain their original characters.

Unique indexes with expressions or unresolved key components are excluded from
row-key selection instead of using only their resolved columns. Explicit
`NOT_NULL_UNIQUE_INDEX` selection now throws `MissingWhereClauseKeyException`
when no usable index exists, preventing an unconditional UPDATE or DELETE.
Constraint deletion accompanying a table rename uses the renamed owner.

Condition-based `UPDATE_TABLE`, `UPDATE_FOR_APP` and `DELETE_FOR_APP` generation
also supports tables without a usable key. Available keys remain excluded from
UPDATE assignments; ordinary keyed UPDATE and DELETE still require a usable key.
Root-row DELETE generation now uses distinct parent aliases across multiple
ancestor levels, including the root-row predicate.

Partial unique indexes are no longer used as unconditional row keys by the
shared SQL factories. Provide a primary key or a full-table unique key when
generating keyed UPDATE, DELETE, MERGE or INSERT SELECT NOT EXISTS statements.
UPDATE generation now throws `IllegalArgumentException` when no updatable
non-key columns remain, instead of returning SQL with an empty SET clause.
Table differences follow foreign-key dependency order for creation and deletion;
combined column renames and definition changes rename the column first.
Public method signatures and Schema XML formats are unchanged.

## SAP ASE date and time types

The SAP ASE dialect (`sqlapp-core-sybase`) now models the ASE date and time
types. Metadata reads `date` as DATE, `time` as TIME with 3 fractional digits,
`bigtime` as TIME with 6 fractional digits and the native name `BIGTIME`, and
`bigdatetime` as TIMESTAMP with 6 fractional digits; they were OTHER before.
Generated DDL changes accordingly: portable DATE is `DATE` and TIME is `TIME`
(`BIGTIME` with more than 3 fractional digits), where both were `DATETIME`, and
portable TIMESTAMP is `BIGDATETIME` instead of `DATETIME`, which kept only 1/300
second. DATETIME and SMALLDATETIME are unchanged. BIGTIME and BIGDATETIME need
ASE 15.5 or later. Schema XML saved with OTHER for these columns still loads;
read the metadata again to get the new types, and review generated DDL for
TIMESTAMP columns before applying it.

## JDBC SQL template execution

`JdbcBatchUpdateHandler` now rejects dynamic templates on its default fast batch
path instead of reusing the first row's SQL structure for later rows. Fixed SQL
continues to use `reEval()`. Set `evaluateSqlPerRow` through
`setEvaluateSqlPerRow(true)` when using conditionals, loops, variable-length bind
lists, SQL replacement/output, includes or custom nodes. See [JDBC SQL templates](data/jdbc-sql.md) for examples and transaction
boundaries. Batch size 1 or less already evaluates every row independently.

Generated-key callbacks supplied in handler constructors now run on ordinary
context-based execution. SQL registry single-string registration, cache loading,
include expansion, conditional branches, mixed JDBC results and INOUT binding
also have corrected behavior. Collection clones now have independent bind
parameter containers; their values and stream references remain shared.
Public method signatures and Schema XML formats are preserved.

## Syntax of two-way SQL

- Comments inside string literals, quoted identifiers and `--` comments are no longer read
  as directives. A line branch such as `-- else` is the only exception.
- Only the sample is removed. SQL directly after it, such as `;`, `+2` or `::int`, was lost
  before.
- `/* id */0` and a bind before an unsupported sample, such as `/*id*/name`, are errors.
  `/* id */0` ran with the sample value before.
- `/*else if condition*/` and `/*else*/` are branches now. `elseif`, unknown bind options
  and blocks that are not closed or not opened are errors when the SQL is parsed.
- Java: the node factories such as `BindVariableNodeFactory` are removed. Parsed templates
  are immutable and can be shared between threads. Pass the dialect and the SQL registry
  with `SqlEvaluationOptions`.

See [how a comment is read](data/jdbc-sql.md#how-a-comment-is-read).

## Values in two-way SQL

- `col = /*x*/0` rejects a collection or an array, also with one element. Write
  `col IN /*x*/(0)`, or declare a type such as `/*x;type=ARRAY*/0` for one array value.
  For PostgreSQL, `/*x;type=VARCHAR[]*/` converts a `List`, `Set` or Java array.
- Java arrays and collections for a PostgreSQL array column are bound as an SQL array of
  the element type of the column, and null as a null array.
- An empty or null list for `IN /*xs*/(0)` fails with `IllegalArgumentException`. Its
  condition disappeared before, and could leave invalid SQL.
- List elements keep their order. They were sorted before.
- `byte[]`, `Byte[]` and `char[]` are one value in a list bind. They were expanded.
- An `Iterable` that is not a `Collection`, an `Enumeration` and a `Map` are one value.
  Copy them to a `List` first.
- A list is divided only for a dialect with a limit for one `IN` list. The common limit
  of 1,000 is gone, and SQL evaluated without a dialect is never divided. Supply the
  Oracle dialect for lists over 1,000 elements. Over the limit, an expression that is
  not a plain column fails.
- A statement with more binds than `Dialect.getMaxStatementParameterCount()` fails
  before it runs. The SQL Server dialects now define 2,097, and Spanner 10,000 instead
  of 950. INSERT statements with several rows are divided at the same values.
- SQL before a bind is copied as written: `a=/*a*/1` becomes `a= ?`, not `a = ?`.
- `SqlComparisonOperator`, the operator methods of `ParametersContext` and the operator
  arguments of `ParametersContextBuilder` are removed, with
  `ParametersContext.onEmptyList`. Pass `schemaName(names)` instead of
  `schemaName(SqlComparisonOperator.IN, names)`. Write another comparison in the SQL.

## Text output and directives in two-way SQL

The old spellings fail when the SQL is parsed, with the new form in the message.

| Before | Now |
|---|---|
| `/*#x*/`, `/*$x*/sample` | Add a mode: `;identifier`, `;literal`, `;orderBy` or `;raw` |
| `/*$x;length=3*/ALL_USERS` | `/*$x + '_USERS';identifier*/ALL_USERS` |
| `/*$x;sqlKeywordCheck=true*/` | `/*$x;orderBy*/` |
| `/*VALUES*/VALUES … /*END*/` | `/*%values*/VALUES … /*end*/` |
| `/*ROWS=(target=ROOT)*/` | `/*%rows target=ROOT*/` |
| `/*ROW>(columns=(A))*/` | `/*%row >;columns=(A)*/` |
| `/*@name=x;type=int@*/` | `/*%param x;type=INT*/` |
| `/*@in expr*/`, `/*@out expr*/` | `/*%in expr*/`, `/*%out expr*/` |
| `/*query(generatedKey=RETURN_GENERATED_KEYS)*/` | `/*%statement generatedKeys=true*/` |

- Text output no longer removes `--`, `;` or comment marks from a value. A value that the
  mode does not accept fails with `SqlSecurityException`, as does null except for
  `literal`. An empty text is accepted by `raw` and `literal`.
- `literal` writes numbers and booleans without quotes. They were strings before.
- `%statement` applies only the options that are written. `query` also set a fetch size of
  1024 and other defaults.
- Splitting a script keeps a leading `/*%…*/` directive with its statement. A directive
  that no statement follows is an error.
- `GenerateDataInsertCommand` passes generated keys to the later statements of the same
  `insertSql`. For databases that return no keys for a JDBC batch, such an `insertSql`
  runs row by row. A commit no longer falls between the statements of one row.
  `generatedKeys=true` on the last statement of an `insertSql` is an error.
- `GenerateDataInsertCommand` no longer streams the rows of `startValueSql` on MySQL,
  because Connector/J refuses the inserts meanwhile. Add `useCursorFetch=true` to the
  JDBC URL when they do not fit in memory.
- openGauss `JSONB` columns are read as `JSONB`, no longer as `JSON`.
- `GeneratedKeyInfo.getCatalogName()` and `getSchemaName()` are removed. Nothing used them,
  and the Spanner driver fails when they are read.
- `/*$ref*/` in a line comment of a Transform model stays unchanged.
- Java: `QueryNode` is now `StatementNode`, and `OutputVariableNode.OutputMode` is
  `OutputMode`. `ReplaceVariableNode.getLength()` and `getSqlKeywordCheck()` are removed.

## Sequence and identity next value

`lastValue` and `identityLastValue` always held the next value to issue, not the
last one issued. They are renamed to `nextValue` and `identityNextValue`:

- Java: `getLastValue`/`setLastValue` are `getNextValue`/`setNextValue`,
  `getIdentityLastValue`/`setIdentityLastValue` are
  `getIdentityNextValue`/`setIdentityNextValue`, `LastValueProperty` and
  `IdentityLastValueProperty` are `NextValueProperty` and
  `IdentityNextValueProperty`, and `SchemaProperties.LAST_VALUE` and
  `IDENTITY_LAST_VALUE` are `NEXT_VALUE` and `IDENTITY_NEXT_VALUE`.
- Schema XML writes `nextValue` and `identityNextValue`. The old attributes still
  load with the same meaning; text comparisons of saved XML show the new names.
- The HTML documentation labels the column "Next Value".

CREATE no longer drops a known next value on SQL Server, MariaDB, SAP HANA,
Vertica, Informix, Spanner and CockroachDB. They start the sequence there with
`START WITH`, or with a restart after a CockroachDB definition; earlier versions
started at `startValue`, or at the minimum when the source, such as Oracle, reports
no start value. To create a sequence at its original start, clear `nextValue`
first. Db2 is unchanged.

On PostgreSQL 10 and later a sequence or identity that was restarted but has issued
nothing yet now reads its restart value, and an unused one its start value, instead
of nothing. An unused SQL Server 2017 or later sequence reads its start value.

## Sequence and identity cache size

The boolean `cache` (sequences) and `identityCache` (identity columns) properties
are removed. `cacheSize` and `identityCacheSize` alone hold the setting:

| Value | Meaning |
| --- | --- |
| absent (`null`) | Database default; CREATE emits no cache clause |
| `0` | No cache: `NOCACHE`, `NO CACHE`, or `CACHE 1` on PostgreSQL and CockroachDB |
| `n` | `CACHE n` |

Replace `setCache(false)` and `setIdentityCache(false)` with `setCacheSize(0)` and
`setIdentityCacheSize(0)`, and `isCache()` with a check of the size. In Schema XML,
replace `cache="false"` with `cacheSize="0"`. Reading `cache="false"` or
`identityCache="false"` fails with that hint instead of silently enabling the
cache; `cache="true"`, written by earlier versions, only stated the default and is
still accepted.

Readers now return `0` for a sequence without a cache. On DB2 LUW, H2, SAP HANA,
Vertica, PostgreSQL and CockroachDB, catalog `CACHE 1` means no cache and reads
as `0`; a default PostgreSQL or CockroachDB sequence therefore reads as `0`. SQL
Server `CACHE` without a size reads as absent. Vertica identity columns follow the
same rule: a cache of `1` reads as `0`, and `identityCacheSize="0"` generates a
cache of `1`.

An unspecified size no longer generates `NO CACHE`. Db2 11.1 CREATE omits the
clause instead of emitting `NO CACHE`. When ALTER changes a size to absent, Oracle
emits its default `CACHE 20` and PostgreSQL `CACHE 1`, SAP HANA leaves the cache
unchanged, and the shared factory (used by H2 and DuckDB), Db2 and CockroachDB
fail and ask for an explicit size.

## Schema model API cleanup

Schema XML names change. Saved Schema XML that uses the old names must be
updated. Reading the old attribute `enable` or the element `<includes>` fails
with a message that names the new name, instead of loading the defaults (enabled,
no included columns). Attribute names match without case, so `readonly` is still
read as `readOnly`:

| Before | After |
| --- | --- |
| attribute `enable` (constraints, indexes, triggers, events, masks, system versioning) | `enabled` |
| attribute `readonly` (tables, views, tablespaces, arguments) | `readOnly` |
| element `<includes>` (included columns of indexes and unique constraints) | `<includedColumns>` |

The same names are the keys of `DbObject.toMap()`, of the changed properties of
a difference and of the HTML template values (`enabledCount`, `readOnlyCount`,
`includedColumnsCount`).

Java API changes in `dev.sqlapp.data.schemas`, without aliases:

| Before | After |
| --- | --- |
| `EnableProperty.isEnable`, `setEnable`; `SchemaProperties.ENABLE` | `EnabledProperty.isEnabled`, `setEnabled`; `SchemaProperties.ENABLED` |
| `ReadonlyProperty.getReadonly`, `setReadonly`; `SchemaProperties.READONLY` | `ReadOnlyProperty.getReadOnly`, `setReadOnly`; `SchemaProperties.READ_ONLY` |
| `IncludeColumnsProperty`, `IncludeColumnsGetter`, `Index.getIncludes()`, `UniqueConstraint.getIncludes()` | `IncludedColumnsProperty`, `IncludedColumnsGetter`, `getIncludedColumns()` |
| `ISchemaProperty` | `SchemaModelProperty` |
| `Table.isPimaryKeyColumn`, `isAllPimaryKeyColumn` | `isPrimaryKeyColumn`, `isAllPrimaryKeyColumn` |
| `MigrationDataTest`, `MigrationModelUnitTest`, `MigrationTransformationTest` | `MigrationDataTestDefinition`, `MigrationModelUnitTestDefinition`, `MigrationTransformationTestDefinition` (YAML keys unchanged) |
| `JoinProperty` | removed; it had no implementation |
| `SerializableFunction`, `SerializablePredicate`, `SerializableSupplier` | removed; use `java.util.function` |

- `EqualsHandler.DEFAULT_INSTANCE` and `DefaultSchemaEqualsHandler.DEFAULT_INSTANCE`
  are removed, because a setter call on them changed every comparison in the
  process. Create a handler for each comparison, for example
  `new DefaultSchemaEqualsHandler().setComparePartitions(true)`.
  `IncludeFilterEqualsHandler.EQUALS_NAME_HANDLER` and
  `ExcludeFilterEqualsHandler.EQUALS_WITHOUT_NAME_HANDLER` are no longer public.
- Name filters (`NamedObjectFilter`, `SchemaObjectFilter` and the metadata reader
  filters) treat only `*` as a wildcard. Other characters, such as `$`, `.`, `+`
  and `(`, match themselves, so `BIN$*` now matches Oracle recycle bin names. A
  filter that relied on regular expressions inside a name must be rewritten.
  `new ObjectNameHolder("T*")` now applies the wildcard.
- `Sortable.sort(Comparator)` has no empty default; implement it. `Catalog.sort`
  and `Schema.sort` take a `Comparator<? super DbObject<?>>`.
  `RowCollection.sort(Comparator)` now sorts the rows; it did nothing before.
- Setters that returned `void` next to fluent setters now return the object:
  `setRowIteratorHandler` (`Catalog`, `Schema`, `Table` and their collections;
  `RowIteratorHandlerProperty` is generic), `setAddDbObjectFilter`,
  `Row.setParentRow`, `Rule.setTable`, `EqualsHandler.setReferenceEqualsPredicate`,
  `setValueEqualsPredicate`, `setEqualsLastPredicate` and
  `ExcludeFilterEqualsHandler.setExcludeProperties`.
- `loadXml(String)` and `loadXml(String, XmlReaderOptions)` are removed: the string
  could be a file path, a class path resource or a URL. Pass a `Path` or `File`.
  `loadXml` reads into the existing object; `SchemaUtils.readXml(Path)` returns a
  new one.
- `ColumnPredicate`, `TablePredicate`, `AddDbObjectPredicate`,
  `RowValueConverter` and the other interfaces of `dev.sqlapp.data.schemas.function`
  no longer extend `Serializable`.

Apache POI is no longer part of the sqlapp-core API, and sqlapp-core declares it as
an `implementation` dependency. Code that uses POI must declare it itself.
`DataFormat.createWorkbook`, `createWorkBook` and `getObjectReader`,
`dev.sqlapp.data.schemas.rowiterator.ExcelUtils` and
`dev.sqlapp.iterable.ExcelIterable` are removed from the public API. Read
workbooks with `DataFormat.createMapIterable` or `createRowIteratorHandler`. The
workbook helpers used by the commands are in `dev.sqlapp.data.db.command.util.ExcelUtils`
of sqlapp-command (`getFirstOrCreateSeet` is `getFirstOrCreateSheet`).

Reading an XLSX workbook no longer lowers the zip bomb limit of Apache POI
(`ZipSecureFile.setMinInflateRatio`) for the whole process after a failure.
Exports wrote a new cell style for every date cell, and a workbook with about
2,000 date cells or more was then rejected as a zip bomb; dates now share one
style. A workbook exported by an earlier version fails with a message that asks
to export it again.

## Renamed and removed Java APIs

Misspelled identifiers are renamed without aliases. Update callers and overrides:

| Before | After |
| --- | --- |
| `Dialect.unQuote` | `Dialect.unquote` |
| `Dialect.supportsCascadeRistrict` | removed; see [unused Dialect capability flags](#unused-dialect-capability-flags) |
| `DbDataType.getColumCreateDefinition`, `DbDataTypeCollection.getColumCreateDefinition` | `getColumnCreateDefinition` |
| `AbstractStaxElementHandler.callChilds`, `setChilds` | `callChildren`, `setChildren` |
| `NeedsEndNode.evalChilds` | `evalChildren` |
| `Table.writeXmlRowDatas` | `Table.writeRowsXml` |
| `StaxReader.nextFristStartElement` | `StaxReader.nextFirstStartElement` |
| `dev.sqlapp.util.Java8DateUtils` | `dev.sqlapp.util.JavaTimeUtils` |
| `PartitionFunction.PatitionFunctionValues` | `PartitionFunction.PartitionFunctionValues` |
| `DateUtils.truncateMilisecond`, `JavaTimeUtils.truncateMilisecond`, `MvelUtils.truncateMilisecond` | `truncateMillisecond` |

`SimpleBeanUtils.toTable` now reads Jakarta Persistence (`jakarta.persistence.*`)
and Jakarta Validation (`jakarta.validation.constraints.*`) annotations instead
of legacy `javax.persistence.*` and `javax.validation.constraints.*`.
`sqlapp-core` now depends on `jakarta.persistence:jakarta.persistence-api:3.2.0`
and `jakarta.validation:jakarta.validation-api:3.1.1`. Update annotated entity
classes passed to `SimpleBeanUtils.toTable` to Jakarta annotations.

Deprecated members are removed: `StringUtils.snakeToCamelCase` and
`camelToSnakeCase` (use `snakeToCamel` and `camelToSnake`),
`CachedMvelEvaluator.addPackageImports` (use `addPackageImport`),
`DialectHolder.oracle23cDialect` (use `oracle23aiDialect`),
`AbstractTask.getClassLoaderInstance` (use `getClassLoaderCache()`) and the unused
`SybaseForeignKeyConstraintReader.getSqlSqlNode`.

`CommandException`, `InvalidFileTypeException` and `InvalidValueException` move
from `dev.sqlapp.exceptions` in sqlapp-core to
`dev.sqlapp.data.db.command.exceptions` in sqlapp-command. The unused
`InvalidFontNameException` is removed. `SqlappDataConversionException` now
extends `SqlappException`, so a `catch (SqlappException e)` block also catches
conversion failures.

### Dialect identifier and script rules

Identifier quoting and SQL script handling moved from `Dialect` to two objects
that each dialect creates once in a factory method:

- `IdentifierSyntax`, from `Dialect.getIdentifierSyntax()`, created by
  `protected IdentifierSyntax createIdentifierSyntax()`. A dialect with other
  quote characters or case passes them to the constructor, for example
  `new IdentifierSyntax('[', ']', DefaultCase.NonConvert, true)`, and subclasses
  it only for other quoting rules.
- `SqlScriptSyntax`, from `Dialect.getSqlScriptSyntax()`, created by
  `protected SqlScriptSyntax createSqlScriptSyntax()`. A dialect with its own
  splitter passes it as `new SqlScriptSyntax(this, () -> new MySplitter(this))`
  and subclasses it for delimiter switching or another script rendering.

`Dialect.quote`, `quoteIdentifier`, `unquote`, `getObjectFullName` and
`createSqlSplitter` remain and are now `final`; they delegate to these objects.
Update other callers and every override:

| Before | After |
| --- | --- |
| `Dialect.getOpenQuote`, `getCloseQuote`, `getDefaultCase`, `storesMixedCaseIdentifiers`, `needQuote`, `isQuoted`, `nativeCaseString` | the same methods of `dialect.getIdentifierSyntax()` |
| overriding those methods, `doQuote`, `quote`, `unquote` or `getObjectFullName` on a `Dialect` | overriding `createIdentifierSyntax()` |
| `Dialect.storesLowerCaseIdentifiers` | removed; `nativeCaseString` lowers unquoted names when `getDefaultCase()` is `LowerCase` |
| `Dialect.setChangeAndResetSqlDelimiter`, `createSqlDelimiter`, `toText`, `toTextFromSqlOperation` | the same methods of `dialect.getSqlScriptSyntax()` |
| overriding those methods or `createSqlSplitter` on a `Dialect` | overriding `createSqlScriptSyntax()` |
| `Dialect.getDelimiter`, `isSqlComment` | `SqlScriptSyntax.getDelimiter` (protected, static); the unused `isSqlComment` is removed |

Generated SQL, quoting and script text are unchanged.

### Dialect literal rules

SQL literals moved from `Dialect` to `LiteralSyntax`, from
`Dialect.getLiteralSyntax()` and created by
`protected LiteralSyntax createLiteralSyntax()`. A dialect whose string literals
treat a backslash as an ordinary character passes
`new LiteralSyntax(this, LiteralSyntax.Backslash.ORDINARY)`; the default
`LiteralSyntax.Backslash.REJECTED` still refuses such values. A dialect with
other escapes or type-specific column values subclasses `LiteralSyntax`; a later
version extends its parent version's class, as `Postgres190` extends
`PostgresLiteralSyntax`.

`Dialect.toStringLiteral` and `getSqlValueDefinition` remain and are now
`final`. Move their overrides into `createLiteralSyntax()`.
`toStandardStringLiteral` and `checkStringLiteral` are now protected static
methods of `LiteralSyntax`. Generated literals are unchanged.

### Unused Dialect capability flags

Sixteen `Dialect` flags that no sqlapp code read are removed with their
overrides: `supportsWith`, `supportsWithRecursive`, `supportsLimit`, `supportsTop`,
`supportsRownum`, `supportsSchema`, `supportsCascadeDelete`,
`supportsCascadeUpdate`, `supportsCascadeRestrict`,
`supportsDefaultValueFunction`, `supportsFunctionOverload`,
`supportsProcedureOverload`, `supportsIndexNameTableScope`,
`supportsColumnSequence`, `supportsBatchExecuteResult` and
`supportsBatchUpdateCount`.
Remove their overrides and calls. Use these instead:

| Removed | Use |
| --- | --- |
| `supportsCascadeDelete`, `supportsCascadeUpdate`, `supportsCascadeRestrict` | `supportsRuleOnDelete(CascadeRule)`, `supportsRuleOnUpdate(CascadeRule)` |
| `supportsLimit`, `supportsTop`, `supportsRownum` | `supportsLimitOffset`, `supportsStandardOffsetFetchRows` and the dialect's `SELECT_FOR_APP` factory (`AbstractSelectForAppFactory`) |
| `supportsDefaultValueFunction` | `getDefaultExpressionSupport()` |

`SqliteVersions.Sqlite383` and `DialectHolder.sqlite383` existed only for
`supportsWith` and are removed; SQLite 3.8.3 to 3.8.7 resolve to `Sqlite382`.
Generated SQL and read metadata are unchanged.

### Bulk, migration, Transform and snapshot packages

`dev.sqlapp.jdbc.bulk` keeps bulk INSERT and UPSERT (`BulkInsert*`,
`BulkUpsert*`, `BulkOption`, `StagedBulkUpsert`, `StagingBulkUpsertExecutor`,
`JdbcBatchBulkInsertExecutor` and `GeneratedKeyCounter*`). The other classes
move without renaming:

| Classes | New package |
| --- | --- |
| `BulkMigration*`, `ChunkedBulkMigration*` and their stores, listeners and lifecycles; `AtomicTableReplacementProvider`, `TablePublicationProvider` | `dev.sqlapp.jdbc.bulk.migration` |
| `MigrationModel*`, `AbstractMigrationModelExecutor` (Transform) | `dev.sqlapp.jdbc.transform` |
| `*MigrationSnapshot*` (SCD2 snapshots) | `dev.sqlapp.jdbc.snapshot` |

Update imports, and rename `META-INF/services` files of your own providers, for
example `dev.sqlapp.jdbc.bulk.MigrationModelExecutorProvider` to
`dev.sqlapp.jdbc.transform.MigrationModelExecutorProvider`. A provider file under
the old name is no longer found. `BulkUpsertTransaction.hasCompletionFailure` is
now public.

## Text files, logging and desktop APIs in sqlapp-core

- univocity-parsers is no longer part of the sqlapp-core API and is not on the
  compile classpath of dependent projects. `CsvParser`, `TsvParser`, `CsvWriter`
  and `TsvWriter` take `Consumer<CsvParserSettings>` and so on from
  `dev.sqlapp.util.file`; these have only the settings sqlapp uses. Replace
  `settings.getFormat().setDelimiter(c)` and `setLineSeparator(s)` with
  `settings.setDelimiter(c)` and `settings.setLineSeparator(s)`, and
  `setLineSeparatorDetectionEnabled` and `setCommentProcessingEnabled` with
  `setLineSeparatorDetection` and `setCommentProcessing`. Field selection,
  header extraction and the univocity `Record` (`parseNextRecord`,
  `readAllRecord` on `AbstractFileParser`) are removed. Parsers always read on
  the calling thread. A project that uses univocity directly must declare it.
- `FixedWidthParser`, `FixedWidthWriter` and `FileType.FIXED_WIDTH` are removed;
  they needed univocity field settings. Use `FixedByteLengthParser` and
  `FixedByteLengthWriter`.
- `FileType.createParser` and `createWriter`, and the `TextFileReader` and
  `TextFileWriter` constructors that take a `FileType`, no longer take a settings
  callback. `AbstractFileParser` and `AbstractFileWriter` have no type parameters.
- Reading a file of a transfer job (`TransferCsvSource`) now rejects an
  unescaped quote in a quoted value and reads a line that starts with `#` as
  data. Files that sqlapp exports are not affected.
- sqlapp-core depends on `log4j-api` only. `log4j-core` and `log4j-jcl` are no
  longer transitive; add a Log4j backend to the application, see
  [Log4j 2 configuration](logging-and-diagnostics.md#log4j-2-configuration). The
  Gradle plugin and the desktop application keep log4j-core.
- `FontUtils` moves from `dev.sqlapp.util` in sqlapp-core to
  `dev.sqlapp.data.db.command.util` in sqlapp-command. `Point.toJava2D()` is
  removed and `PointConverter` no longer accepts `java.awt.Point`. sqlapp-core no
  longer uses `java.desktop`.

## Java serialization

The Schema model (`DbCommonObject` and every Catalog, Table, Column, Row and
collection type, differences, `DbInfo` and `TypeStructure`) no longer implements
`java.io.Serializable`; writing it to an `ObjectOutputStream` throws
`NotSerializableException`. `Dialect`, `VersionResolver`, `DbDataType`,
`DbDataTypeCollection`, JDBC type handlers, `ReaderOptions`, `TableOptions`,
`SqlNodeCache`, `BindParameter`, `SqlParameterCollection`, `Node`,
`ParametersContext`, `ThreadContext`, `BulkUpsertDuplicateRowSelector`,
`AbstractSqlBuilder`, string/hash builders and iterators in `dev.sqlapp.util.iterator`
also no longer implement `java.io.Serializable`. Persist schemas as Schema XML and copy them with
`clone()`. `BinaryUtils.toObject`, `BinaryUtils.toBinary(Object)`,
`FileUtils.readObject`, `FileUtils.writeObject` and `CommonUtils.copy`, which
deserialized without a filter, are removed. Binary converters now reject values
other than byte arrays, Blobs, strings, streams, UUIDs, longs and arrays instead
of storing their Java serialization stream.

## Interval values

The mutable `dev.sqlapp.data.interval.Interval` class, its 14 qualifier
subclasses (`IntervalYear` ... `IntervalMinuteToSecond`), `LegacyIntervalSupport`,
the `Interval*Converter` and `Interval*ArrayConverter` classes and the HSQL
interval converters are removed. Every `INTERVAL*` DataType now yields the
immutable `IntervalValue`, which is also a `java.time.temporal.TemporalAmount`:
replace `interval.add(temporal)` with `temporal.plus(value)` and pass
`IntervalValue` steps to `Iterators.range`. Interval columns in CSV, TSV, JSON and
XML data files are written as canonical sqlapp text such as `P14M`; the previous
text forms are still read. See [legacy API removal](data/interval-values.md#legacy-api-removal).

## Module names

sqlapp jars are automatic modules. The uncompiled `module-info.java` files are
removed, and every jar now has an `Automatic-Module-Name` derived from its
artifact name (`sqlapp-core-db2` is `dev.sqlapp.core.db2`, `sqlapp-elk-svg` is
`dev.sqlapp.elk.svg`). Existing names are unchanged: `dev.sqlapp.core`,
`dev.sqlapp.command`, `dev.sqlapp.gradle.plugin`, `dev.sqlapp.jdbc`,
`dev.sqlapp.jdbc.spring` and `dev.sqlapp.jdbc.spring.boot`. Services are
registered only through `META-INF/services`.

## Legacy Graphviz renderer removal

The legacy `sqlapp-graphviz` module has been removed from this source tree and
will no longer be built or published by it. Applications importing
`dev.sqlapp.graphviz` must migrate their rendering code to `sqlapp-elk-svg`;
the ELK API is not a drop-in replacement. Current HTML documentation and ER
diagram commands already use ELK and require no renderer configuration change.
Previously published Graphviz artifacts are not deleted by this change.

## 1. Record the current inputs

Before changing versions, record:

- the current sqlapp plugin and module version;
- Java and Gradle or Maven versions;
- the database product and exact server version;
- the JDBC driver coordinate and resolved version;
- the resolved sqlapp dialect class;
- relevant task or command configuration; and
- a reviewed Schema XML snapshot from the current version.

Keep credentials and row data out of the record. For a metadata-only baseline,
export with `dumpRows = false`. The Schema snapshot captures what the current
metadata reader understood, not just what dependencies were declared.

## 2. Align every sqlapp version

Use one version for the Gradle plugin, core, command, renderer, test support,
and dialect artifacts.

```groovy
plugins {
    id 'dev.sqlapp.db' version '<sqlapp-version>'
}

def sqlappVersion = '<sqlapp-version>'

dependencies {
    implementation "dev.sqlapp:sqlapp-core:${sqlappVersion}"
    runtimeOnly "dev.sqlapp:sqlapp-core-postgres:${sqlappVersion}"
}
```

Gradle's `plugins` block requires a literal or settings-provided plugin version,
so keep it visibly aligned with the dependency property.

```xml
<properties>
  <sqlapp.version>YOUR_SQLAPP_VERSION</sqlapp.version>
</properties>
```

Use `${sqlapp.version}` for every Maven sqlapp dependency. sqlapp does not
currently provide a BOM, so a shared property prevents an old dialect or
command JAR from remaining on the runtime classpath.

## 3. Keep the JDBC driver decision explicit

Declare the driver directly instead of letting a dialect's current transitive
dependencies silently choose it. Decide whether to upgrade the driver in the
same change.

For a sensitive database, consider verifying separately:

1. new sqlapp with the existing driver;
2. existing sqlapp with the new driver; and
3. the final combined versions.

The [compatibility matrix](compatibility.md) records versions used by repository
tests. It is evidence, not an automatic guarantee for another environment.

## 4. Inspect dependency resolution

Gradle:

```shell
./gradlew dependencies --configuration runtimeClasspath
./gradlew dependencyInsight --dependency sqlapp-core --configuration runtimeClasspath
```

Maven:

```shell
./mvnw dependency:tree "-Dincludes=dev.sqlapp:*"
```

Confirm that one sqlapp version is selected and that the intended dialect and
driver are present. Check the packaged application as well as the compile
classpath; dialects are discovered at runtime through service descriptors.

## 5. Verify without changing data

Start with read-only or file-only operations:

1. compile the build configuration and resolve dependencies;
2. connect to a disposable or authorized non-production database;
3. confirm the resolved dialect;
4. export metadata with `dumpRows = false`; and
5. generate HTML or SQL from saved XML without executing it.

Do not begin verification with migration, SQL execution, import, repair, or
bulk-load tasks.

## 6. Compare Schema XML

Export the same database with old and new versions using identical filters.
Keep the outputs separate, for example `verification/old/Catalog.xml` and
`verification/new/Catalog.xml`.

Review changes in:

- catalog, schema, table, and column identity;
- type, length, precision, scale, and nullability;
- primary, unique, foreign-key, and check constraints;
- indexes, sequences, defaults, and generated values;
- views, routines, and dialect-specific objects; and
- product metadata used for offline dialect selection.

Formatting or ordering can create a large textual diff. Use schema comparison
or targeted object inspection to separate semantic changes from serialization
order. A metadata improvement may legitimately change representation; verify
that the new model can document or recreate the intended object correctly.

## 7. Review generated SQL

Generate SQL into a new empty directory. Compare every `SqlOperation`, including
statements before or after the main table DDL.

Check identifier quoting, type mapping, defaults, generated values,
identity/sequence behavior, constraints, indexes, vendor clauses, transaction
operations, and statements absent because a dialect has no factory.

Apply the result only to a disposable database first, then read its metadata
back and compare it with the intended model.

## 8. Verify database-changing workflows

For migrations, imports, synchronization, loaders, and bulk operations, test
both success and forced failure. Confirm:

- transaction boundaries and partial commits;
- retry and resume behavior;
- checkpoint, lease, fingerprint, and approval validation;
- rollback or restoration behavior;
- idempotency of an intentional rerun; and
- reports after success and failure.

Do not copy old checkpoints or approvals into a new-version test unless their
compatibility is what the test is intended to prove.

## 9. Update reviewed baselines deliberately

Replace committed Schema XML, generated SQL, or approval artifacts only after
their semantic changes are understood. Keep the old artifact in source history
for review.

Do not automatically feed a fresh metadata export into a production migration.
Keep fresh metadata, reviewed desired state, generated plan, and execution
approval as separate stages.

## Rollback plan

Retain the previous pinned coordinates, reviewed XML and SQL, application
artifact, migration reports, and database backup/restore procedure. Rolling
back application dependencies does not reverse DDL or migrated data; database
rollback must be designed and verified separately.

## Upgrade checklist

- [ ] Java and build-tool versions satisfy the new baseline.
- [ ] All sqlapp artifacts resolve to one version.
- [ ] The JDBC driver version is explicit.
- [ ] The expected dialect resolves from target server metadata.
- [ ] Old and new Schema XML were compared.
- [ ] Generated SQL was reviewed on a disposable database.
- [ ] Outputs were written to separate directories.
- [ ] Success, failure, and rerun behavior were tested.
- [ ] Credentials and production row data are absent from artifacts.
- [ ] Application and database rollback procedures are ready.

See [Published artifacts](artifacts.md), [Compatibility](compatibility.md), and
[Logging and diagnostics](logging-and-diagnostics.md) for supporting details.
