# Dialect feature matrix

[Development index](README.md) · [Compatibility matrix](../compatibility.md)

This page lists which features each dialect module implements, with PostgreSQL as the baseline. It answers “is there code for it?”. Supported server versions and real-engine test evidence stay in the [compatibility matrix](../compatibility.md); an `OK` here does not mean that the feature was tested on a real server.

## How to read the tables

| Mark | Meaning |
|---|---|
| `OK` | Implemented. For schema objects: metadata reading and DDL generation (`GRANT` for privileges). |
| `Partial` | Partly implemented; see the note below the table. |
| `Read` | Metadata reading only; no DDL generation. |
| `Gen` | SQL generation only; no metadata reading. |
| `TODO` | Not developed. The database has the feature or an equivalent, or nothing in the product prevents it. |
| `N/A` | Cannot be supported: the database does not have the feature. |
| `—` | Not needed; see the note below the table. |
| `?` | Not clear whether the database has the feature, or whether inherited code works on it. |

The implemented marks were taken on 2026-12-26 from the compiled working tree: the newest dialect class of each module was loaded and its catalog readers, SQL factory registry, maintenance factories and service providers were listed, without a database connection. Factories that always throw were not counted. The partition definition column and the cells explained in the notes were set by hand from the sources and module READMEs. The choice between `TODO` and `N/A` is a judgment from product knowledge and has not been checked against each vendor manual, so check the manual before planning work on a cell.

The working tree contained uncommitted work, which is counted: openGauss synonyms, Transform, SCD2 snapshot and key counter; OceanBase partition maintenance and row purge; and the slow query report. Older server versions can support less than the newest dialect class.

Source review on 2026-12-29 corrected openGauss Package to `OK`; the rest of the compiled inventory above was not rerun.

SQL Server Synonym was updated to `OK` on 2026-12-30 after adding CREATE, DROP and target replacement for SQL Server 2005 and later. See the [module scope and limitations](../../sqlapp-core-sqlserver/README.md#synonyms-sql-server-2005-and-later). This object is excluded from the summary counts.

## Summary

Number of features by mark, without the table of objects that PostgreSQL does not have. `N/A` includes `—`. Because the features are chosen from the PostgreSQL side, the numbers do not measure the quality of a dialect.

| Dialect | OK | Partial / Read / Gen | TODO | N/A | ? |
|---|--:|--:|--:|--:|--:|
| **PostgreSQL** | 49 | 0 | 0 | 1 | 0 |
| Aurora PostgreSQL | 40 | 7 | 2 | 1 | 0 |
| AlloyDB | 49 | 0 | 0 | 1 | 0 |
| EDB EPAS | 49 | 0 | 0 | 1 | 0 |
| YugabyteDB | 44 | 0 | 2 | 3 | 1 |
| CockroachDB | 36 | 0 | 0 | 14 | 0 |
| openGauss | 39 | 3 | 7 | 0 | 1 |
| Oracle | 37 | 7 | 0 | 6 | 0 |
| SQL Server | 43 | 2 | 0 | 5 | 0 |
| Db2 LUW | 41 | 1 | 0 | 8 | 0 |
| Db2 for z/OS | 22 | 0 | 22 | 6 | 0 |
| Db2 for i | 26 | 0 | 14 | 10 | 0 |
| MySQL | 38 | 0 | 0 | 12 | 0 |
| Aurora MySQL | 28 | 6 | 4 | 12 | 0 |
| MariaDB | 39 | 0 | 0 | 11 | 0 |
| TiDB | 28 | 7 | 0 | 15 | 0 |
| OceanBase (MySQL) | 33 | 1 | 6 | 10 | 0 |
| SAP HANA | 36 | 0 | 2 | 12 | 0 |
| Informix | 40 | 1 | 0 | 8 | 1 |
| SAP ASE | 29 | 5 | 9 | 7 | 0 |
| Firebird | 33 | 1 | 0 | 16 | 0 |
| HiRDB | 17 | 2 | 15 | 13 | 3 |
| Vertica | 28 | 4 | 1 | 17 | 0 |
| ClickHouse | 17 | 4 | 5 | 24 | 0 |
| Databricks | 14 | 0 | 15 | 20 | 1 |
| Dr.Sum | 4 | 0 | 6 | 20 | 20 |
| Cloud Spanner | 16 | 0 | 6 | 26 | 2 |
| BigQuery | 18 | 1 | 0 | 31 | 0 |
| Phoenix | 11 | 2 | 4 | 33 | 0 |
| H2 | 29 | 0 | 0 | 21 | 0 |
| HSQLDB | 32 | 0 | 0 | 18 | 0 |
| SQLite | 22 | 0 | 0 | 28 | 0 |
| DuckDB | 25 | 0 | 0 | 25 | 0 |
| Access (MDB) | 10 | 0 | 0 | 40 | 0 |

## Tables and constraints

| Dialect | Table | ALTER from diff | Index | PK / UNIQUE | Foreign key | CHECK | EXCLUDE | Partition definition | Temporary table |
|---|:-:|:-:|:-:|:-:|:-:|:-:|:-:|:-:|:-:|
| **PostgreSQL** | OK | OK | OK | OK | OK | OK | OK | OK | OK |
| Aurora PostgreSQL | OK | OK | OK | OK | OK | OK | OK | OK | OK |
| AlloyDB | OK | OK | OK | OK | OK | OK | OK | OK | OK |
| EDB EPAS | OK | OK | OK | OK | OK | OK | OK | OK | OK |
| YugabyteDB | OK | OK | OK | OK | OK | OK | N/A | OK | OK |
| CockroachDB | OK | OK | OK | OK | OK | OK | N/A | OK | OK |
| openGauss | OK | OK | OK | OK | OK | OK | ? | OK | OK |
| Oracle | OK | OK | OK | OK | OK | OK | N/A | OK | OK |
| SQL Server | OK | OK | OK | OK | OK | OK | N/A | OK | OK |
| Db2 LUW | OK | OK | OK | OK | OK | OK | N/A | OK | OK |
| Db2 for z/OS | OK | OK | OK | OK | OK | OK | N/A | OK | TODO |
| Db2 for i | OK | OK | OK | OK | OK | OK | N/A | OK | OK |
| MySQL | OK | OK | OK | OK | OK | OK | N/A | OK | OK |
| Aurora MySQL | OK | OK | OK | OK | OK | OK | N/A | OK | OK |
| MariaDB | OK | OK | OK | OK | OK | OK | N/A | OK | OK |
| TiDB | OK | OK | OK | OK | OK | OK | N/A | OK | OK |
| OceanBase (MySQL) | OK | OK | OK | OK | OK | OK | N/A | OK | OK |
| SAP HANA | OK | OK | OK | OK | OK | OK | N/A | OK | OK |
| Informix | OK | OK | OK | OK | OK | OK | N/A | OK | OK |
| SAP ASE | OK | OK | OK | OK | OK | OK | N/A | TODO | OK |
| Firebird | OK | OK | OK | OK | OK | OK | N/A | N/A | OK |
| HiRDB | OK | OK | OK | Partial | OK | OK | N/A | OK | OK |
| Vertica | OK | OK | OK | OK | OK | OK | N/A | OK | OK |
| ClickHouse | OK | OK | OK | N/A | N/A | OK | N/A | OK | OK |
| Databricks | OK | OK | N/A | OK | OK | OK | N/A | OK | ? |
| Dr.Sum | OK | TODO | OK | OK | N/A | N/A | N/A | ? | ? |
| Cloud Spanner | OK | OK | OK | OK | OK | OK | N/A | N/A | N/A |
| BigQuery | OK | OK | N/A | OK | OK | N/A | N/A | OK | OK |
| Phoenix | OK | OK | OK | OK | N/A | N/A | N/A | N/A | N/A |
| H2 | OK | OK | OK | OK | OK | OK | N/A | N/A | OK |
| HSQLDB | OK | OK | OK | OK | OK | OK | N/A | N/A | OK |
| SQLite | OK | OK | OK | OK | OK | OK | N/A | N/A | OK |
| DuckDB | OK | OK | OK | OK | OK | OK | N/A | N/A | OK |
| Access (MDB) | OK | OK | OK | OK | OK | OK | N/A | N/A | N/A |

HiRDB is `Partial` for PK / UNIQUE because it has no general `UNIQUE` table constraint; the dialect supports primary keys, unique indexes and cluster keys. Dr.Sum translates keys to `NOT NULL UNIQUE` or `COMPOUND KEY`. ClickHouse has no enforced primary key; its sorting key is modeled separately. HiRDB CHECK and foreign keys, and SQLite foreign keys, are generated only inside `CREATE TABLE`. YugabyteDB inherits the PostgreSQL `EXCLUDE` code, but the product rejects the constraint.

Db2 for i 7.4–7.6 temporary tables are implemented through SqlType.CREATE_TEMPORARY and SqlType.TRUNCATE_TEMPORARY. The SESSION table supports column definitions, identity and indexes; constraints and partitioning are rejected. On 2027-01-02, an external test passed on PUB400 IBM i 7.5 with jt400 21.0.7 for connection isolation, both commit policies, duplicate-declaration rejection and clearing without identity restart. 7.4/7.6 have unit tests only. See [scope and usage](../../sqlapp-core-db2-i/README.md#temporary-tables).

## Views, routines and types

| Dialect | View | Materialized view | Function | Procedure | Trigger | Sequence | Domain | User-defined type | Rule | Operator / class |
|---|:-:|:-:|:-:|:-:|:-:|:-:|:-:|:-:|:-:|:-:|
| **PostgreSQL** | OK | OK | OK | OK | OK | OK | OK | OK | OK | OK |
| Aurora PostgreSQL | OK | OK | OK | OK | OK | OK | OK | OK | Read | OK |
| AlloyDB | OK | OK | OK | OK | OK | OK | OK | OK | OK | OK |
| EDB EPAS | OK | OK | OK | OK | OK | OK | OK | OK | OK | OK |
| YugabyteDB | OK | OK | OK | OK | OK | OK | OK | OK | OK | OK |
| CockroachDB | OK | OK | OK | OK | OK | OK | N/A | OK | N/A | N/A |
| openGauss | OK | OK | OK | OK | OK | OK | OK | OK | OK | OK |
| Oracle | OK | OK | OK | OK | OK | OK | OK | OK | N/A | Read |
| SQL Server | OK | N/A | OK | OK | OK | OK | OK | Partial | OK | N/A |
| Db2 LUW | OK | OK | OK | OK | OK | OK | OK | OK | N/A | N/A |
| Db2 for z/OS | OK | OK | OK | OK | OK | OK | OK | N/A | N/A | N/A |
| Db2 for i | OK | OK | OK | OK | OK | OK | OK | N/A | N/A | N/A |
| MySQL | OK | N/A | OK | OK | OK | N/A | N/A | N/A | N/A | N/A |
| Aurora MySQL | OK | N/A | OK | OK | OK | N/A | N/A | N/A | N/A | N/A |
| MariaDB | OK | N/A | OK | OK | OK | OK | N/A | N/A | N/A | N/A |
| TiDB | OK | N/A | N/A | N/A | N/A | OK | N/A | N/A | N/A | N/A |
| OceanBase (MySQL) | OK | OK | OK | OK | OK | OK | N/A | N/A | N/A | N/A |
| SAP HANA | OK | N/A | OK | OK | OK | OK | N/A | OK | N/A | N/A |
| Informix | OK | N/A | OK | OK | OK | OK | N/A | OK | N/A | N/A |
| SAP ASE | OK | TODO | OK | OK | OK | N/A | Read | N/A | TODO | N/A |
| Firebird | OK | N/A | OK | OK | OK | OK | OK | N/A | N/A | N/A |
| HiRDB | OK | N/A | OK | OK | OK | OK | N/A | OK | N/A | N/A |
| Vertica | OK | N/A | OK | OK | N/A | OK | N/A | N/A | N/A | N/A |
| ClickHouse | OK | OK | OK | N/A | N/A | N/A | N/A | N/A | N/A | N/A |
| Databricks | OK | OK | OK | TODO | N/A | N/A | N/A | N/A | N/A | N/A |
| Dr.Sum | OK | N/A | ? | ? | N/A | N/A | N/A | N/A | N/A | N/A |
| Cloud Spanner | OK | N/A | ? | N/A | N/A | OK | N/A | N/A | N/A | N/A |
| BigQuery | OK | OK | OK | OK | N/A | N/A | N/A | N/A | N/A | N/A |
| Phoenix | OK | N/A | Read | N/A | N/A | OK | N/A | N/A | N/A | N/A |
| H2 | OK | N/A | OK | N/A | OK | OK | OK | N/A | N/A | N/A |
| HSQLDB | OK | N/A | OK | OK | OK | OK | OK | OK | N/A | N/A |
| SQLite | OK | N/A | N/A | N/A | OK | N/A | N/A | N/A | N/A | N/A |
| DuckDB | OK | N/A | OK | N/A | N/A | OK | OK | OK | N/A | N/A |
| Access (MDB) | OK | N/A | N/A | N/A | N/A | N/A | N/A | N/A | N/A | N/A |

PostgreSQL procedures are read and generated through the `Function` model (`ROUTINE_KIND=PROCEDURE`). PostgreSQL rules are recreated from their complete definition. The derived products inherit the `CREATE RULE` factory; it is confirmed on AlloyDB Omni, EDB EPAS, YugabyteDB and openGauss, and the others keep `Read`. DuckDB `CREATE TYPE` enums and Firebird, Db2 for z/OS and Db2 for i distinct types are modeled as domains. Phoenix and Access values from the generic JDBC readers (`Jdbc*Reader`) are not counted, except Phoenix functions. The CockroachDB registry inherits the PostgreSQL domain factory, which is not counted because the dialect does not read domains. CockroachDB procedures are read through `Function` (`ROUTINE_KIND=PROCEDURE`) using `crdb_internal.create_procedure_statements` when `pg_get_functiondef()` returns only the body (v24.3); trigger metadata reading requires CockroachDB 25.4+ (v24.3 leaves `pg_catalog.pg_trigger` empty).

SQL Server Domain is `OK` for ordinary scalar alias types from 2005: a one-query reader and `CREATE TYPE` / `DROP TYPE` preserve the base type, size and nullability. Collation mismatch and automatic recreation of legacy DEFAULT/RULE bindings are rejected; CLR/table types are excluded. See [scope and usage](../../sqlapp-core-sqlserver/README.md#alias-data-types).

SQL Server Rule supports standalone legacy rule CREATE/DROP from 2005. CREATE replays the complete `definition`; bindings, ALTER and automatic dependency handling are excluded. SQL/XML unit tests only; no live server verification. See [scope and permissions](../../sqlapp-core-sqlserver/README.md#legacy-rules).

SQL Server User-defined type is `Partial` from 2008: two-query table-type metadata plus basic disk-based table-type CREATE/DROP. Modeled CREATE retains built-in columns, order, dimensions, collation, defaults and identity; indexes/keys, CHECKs, computed/memory-optimized types and alias/CLR columns require explicit complete definition DDL. See [scope and permissions](../../sqlapp-core-sqlserver/README.md#table-types).

## Objects PostgreSQL does not have

| Dialect | Package | Synonym / alias | Event / job | DB link | Column mask | Projection |
|---|:-:|:-:|:-:|:-:|:-:|:-:|
| **PostgreSQL** | N/A | N/A | N/A | Note 1 | N/A | N/A |
| Aurora PostgreSQL | N/A | N/A | N/A | Note 1 | N/A | N/A |
| AlloyDB | N/A | N/A | N/A | Note 1 | N/A | N/A |
| EDB EPAS | OK | OK | ? | OK | TODO | N/A |
| YugabyteDB | N/A | N/A | N/A | Note 1 | N/A | N/A |
| CockroachDB | N/A | N/A | N/A | N/A | N/A | N/A |
| openGauss | OK | OK | N/A | Note 1 | ? | N/A |
| Oracle | OK | OK | OK | Read | TODO | N/A |
| SQL Server | N/A | OK | N/A | Partial | OK | N/A |
| Db2 LUW | OK | OK | N/A | Note 2 | OK | N/A |
| Db2 for z/OS | N/A | OK | N/A | N/A | OK | N/A |
| Db2 for i | N/A | OK | N/A | N/A | OK | N/A |
| MySQL | N/A | N/A | OK | N/A | N/A | N/A |
| Aurora MySQL | N/A | N/A | OK | N/A | N/A | N/A |
| MariaDB | OK | N/A | OK | N/A | N/A | N/A |
| TiDB | N/A | N/A | N/A | N/A | N/A | N/A |
| OceanBase (MySQL) | N/A | N/A | OK | N/A | N/A | N/A |
| SAP HANA | N/A | OK | OK | OK | OK | N/A |
| Informix | ? | OK | N/A | ? | N/A | N/A |
| SAP ASE | N/A | N/A | N/A | Read | N/A | N/A |
| Firebird | OK | N/A | N/A | N/A | N/A | N/A |
| HiRDB | N/A | ? | N/A | ? | N/A | N/A |
| Vertica | N/A | N/A | Read | N/A | ? | OK |
| ClickHouse | N/A | N/A | N/A | N/A | ? | OK |
| Databricks | N/A | N/A | N/A | N/A | TODO | N/A |
| Dr.Sum | N/A | N/A | N/A | N/A | N/A | N/A |
| Cloud Spanner | N/A | OK | N/A | N/A | N/A | N/A |
| BigQuery | N/A | N/A | N/A | N/A | TODO | N/A |
| Phoenix | N/A | N/A | N/A | N/A | N/A | N/A |
| H2 | N/A | OK | N/A | OK | N/A | N/A |
| HSQLDB | N/A | OK | N/A | N/A | N/A | N/A |
| SQLite | N/A | N/A | N/A | N/A | N/A | N/A |
| DuckDB | N/A | N/A | N/A | Read | N/A | N/A |
| Access (MDB) | N/A | N/A | N/A | N/A | N/A | N/A |

`Note 1`: foreign servers, user mappings and foreign tables (FDW) are handled as [PostgreSQL schema objects](postgresql-schema-objects.md) instead of the `DbLink` model. `Note 2`: Db2 LUW federation has its own typed readers instead of the `DbLink` model. SQL Server and SAP ASE linked servers are read as public database links, and H2 linked tables as table links. A database that DuckDB attached is read as a `Catalog` with its path; `ATTACH` lasts only as long as the connection and is not generated.

openGauss packages are supported in Oracle-compatible (`A`) databases. Specifications and bodies, including initialization blocks, are read from `gs_package` into complete CREATE statements in `definition` and recreated from them. See the [module scope and limitations](../../sqlapp-core-opengauss/README.md#what-is-read-and-recreated). This table is excluded from the summary counts, so this correction does not change them.

MariaDB Package was updated to `OK` on 2026-12-30 for 10.3.5+. Specifications and bodies retain complete executable definitions, SQL mode and collation context; native replacement restores the attached target body and retains grants. Oracle mode is required before 11.4; 11.4+ also supports SQL/PSM. Set-based readers do not issue SHOW per package. This table is excluded from the summary counts. See the [entry point, permissions and limits](../../sqlapp-core-mariadb/README.md#packages-and-package-bodies).

SQL Server column masks are `OK` from 2016 through `Column.maskingFunction`: batch column metadata, XML, CREATE and mask-only ALTER additions/replacements/removals. These are column attributes, not standalone Mask objects. Functions are server-validated; same-column structural changes and temporal mask diffs must be handled separately. See [scope and evidence](../../sqlapp-core-sqlserver/README.md#dynamic-data-masking).

SAP HANA 2.0 column masks are `OK` through `Column.maskingFunction`, for tables and views: batch metadata, CREATE and mask changes in ALTER TABLE. Event / job is `OK` for `SCHEDULER JOB`, read with its procedure call and recreated. DB link is `OK` for remote sources through `PublicDbLink`; passwords are never read, so a source with a technical user needs them before it is recreated. This table is excluded from the summary counts. Verified on HANA express 2.00.088. See [scope and limits](../../sqlapp-core-saphana/docs/dialect.md#column-masks-views-jobs-and-remote-sources).

SQL Server DB link is `Partial` from 2005 for instance-level PublicDbLink linked servers: one-row-per-server metadata and guarded DROP, with explicit opt-in to remove login mappings. CREATE/ALTER and authentication replay are excluded. The local server is protected, provider strings are omitted and login mappings are not collapsed into userId. Azure SQL Database disables this DROP. See [scope and permissions](../../sqlapp-core-sqlserver/README.md#linked-server-metadata-and-removal).

## Security, tablespaces and settings

| Dialect | Role | Role membership | User | Object privilege | Column privilege | Routine privilege | Tablespace | Server settings |
|---|:-:|:-:|:-:|:-:|:-:|:-:|:-:|:-:|
| **PostgreSQL** | OK | OK | OK | OK | OK | OK | OK | OK |
| Aurora PostgreSQL | Read | Read | Read | Read | Read | OK | Read | OK |
| AlloyDB | OK | OK | OK | OK | OK | OK | OK | OK |
| EDB EPAS | OK | OK | OK | OK | OK | OK | OK | OK |
| YugabyteDB | OK | OK | OK | OK | OK | OK | OK | OK |
| CockroachDB | OK | OK | OK | OK | N/A | OK | N/A | OK |
| openGauss | Read | Read | OK | OK | OK | OK | Read | OK |
| Oracle | Read | Read | Read | Read | Read | OK | Read | OK |
| SQL Server | OK | OK | OK | OK | OK | OK | Partial | OK |
| Db2 LUW | OK | OK | N/A | OK | OK | OK | Read | OK |
| Db2 for z/OS | TODO | TODO | N/A | OK | OK | OK | TODO | TODO |
| Db2 for i | N/A | N/A | N/A | OK | OK | OK | N/A | OK |
| MySQL | OK | OK | OK | OK | OK | OK | OK | OK |
| Aurora MySQL | Read | Read | Read | Read | Read | Gen | TODO | OK |
| MariaDB | OK | OK | OK | OK | OK | OK | N/A | OK |
| TiDB | Partial | OK | OK | OK | Partial | N/A | N/A | OK |
| OceanBase (MySQL) | OK | OK | Read | OK | OK | OK | N/A | OK |
| SAP HANA | OK | OK | OK | OK | OK | OK | N/A | OK |
| Informix | OK | OK | OK | OK | OK | OK | Read | OK |
| SAP ASE | Read | Read | Read | OK | OK | OK | Read | OK |
| Firebird | OK | OK | OK | OK | OK | OK | Read | OK |
| HiRDB | N/A | N/A | OK | OK | ? | TODO | Read | TODO |
| Vertica | Read | Read | Read | OK | N/A | OK | Read | OK |
| ClickHouse | OK | OK | Partial | Partial | Partial | N/A | N/A | OK |
| Databricks | N/A | N/A | N/A | TODO | TODO | TODO | N/A | TODO |
| Dr.Sum | N/A | ? | ? | TODO | N/A | ? | N/A | ? |
| Cloud Spanner | OK | OK | N/A | OK | OK | ? | N/A | N/A |
| BigQuery | N/A | N/A | N/A | Gen | N/A | N/A | N/A | N/A |
| Phoenix | N/A | N/A | N/A | Read | N/A | N/A | N/A | N/A |
| H2 | OK | OK | OK | OK | N/A | N/A | N/A | OK |
| HSQLDB | OK | OK | OK | OK | OK | OK | N/A | OK |
| SQLite | N/A | N/A | N/A | N/A | N/A | N/A | N/A | OK |
| DuckDB | N/A | N/A | N/A | N/A | N/A | N/A | N/A | OK |
| Access (MDB) | N/A | N/A | N/A | N/A | N/A | N/A | N/A | N/A |

SQL Server routine privileges are `OK` for T-SQL P/FN/IF/TF objects from 2005: a single joined reader returns RoutinePrivilege, separate from ObjectPrivilege, and the shared permission generator preserves states, grantors and grant options. CLR/extended routine kinds remain on the earlier read-only path. See [supported kinds, permissions and replay](../../sqlapp-core-sqlserver/README.md#routine-permissions).

Vertica object and routine privileges are `OK`: tables, views, sequences, schemas and resource pools, and every kind of function and procedure by its argument types. Vertica has no grants on columns. Verified on 25.1. See [scope and limits](../../sqlapp-core-vertica/README.md#object-and-routine-permissions).

SAP ASE object, column and routine privileges are `OK`: grants and the exceptions to a grant to `public` are read from `sysprotects` in replay order and generated again. Predicated privileges are not generated. Verified on 16.0 SP03. See [scope and replay](../../sqlapp-core-sybase/README.md#table-column-and-routine-permissions).

SQL Server object/column privileges are `OK` for the documented table/view permissions from 2005: one query per reader, separate object/column rows and state/grantor/option preservation through XML. GRANT, DENY and column REVOKE exceptions are replayed in native scope; CASCADE is explicit. Other securable kinds and newer permission names remain outside generation. See [supported names, privileges and replay order](../../sqlapp-core-sqlserver/README.md#table-view-and-column-permissions).

SQL Server role membership is `OK` from 2012: direct edges are read in one joined query and generated with ALTER ROLE ADD/DROP MEMBER, including nested user-defined roles. Fixed-role targets require native privileges; public is implicit. ADMIN/default-role flags are unsupported. Earlier versions remain metadata-only. See [scope and replay](../../sqlapp-core-sqlserver/README.md#database-role-membership).

SQL Server Role is `OK` for ordinary user-defined database roles from 2005: metadata plus object-level CREATE/DROP retain the owner by name through XML. Fixed roles/public are protected; application roles remain readable but their lifecycle and server roles are outside this scope. Members and owned securables are not removed automatically. Membership/grant columns retain their own status. See [scope and permissions](../../sqlapp-core-sqlserver/README.md#database-role-creation-and-deletion).

MySQL tablespaces are `OK` for general InnoDB spaces from 5.7.6: one-query tablespace/datafile metadata and object-level CREATE/DROP preserve physical options through XML. System/Undo/temporary/file-per-table spaces, ALTER and table placement are excluded. PROCESS and CREATE TABLESPACE are required; encryption starts at 8.0.13 and growth increments at 8.0.23. See [scope and replay limits](../../sqlapp-core-mysql/README.md#general-innodb-tablespaces).

MySQL user support is `OK` from 5.6.4: explicit host-qualified CREATE/DROP uses runtime passwords and the server default authentication plugin. The connection-based API resolves SQL mode; offline mode-sensitive passwords need explicit context. Metadata/default XML omit credentials; external authentication and lock/expiry/plugin options require separate DDL. Derived products keep their own support. See [scope and usage](../../sqlapp-core-mysql/README.md#user-creation-and-deletion).

On PostgreSQL, `GRANT` / `REVOKE` and the `CREATE` and `ALTER` statements of roles, users and tablespaces are generated from the objects themselves, not by the SQL of a whole catalog; see the [module README](../../sqlapp-core-postgres/README.md#rules-roles-privileges-and-tablespaces). The derived products inherit these factories; `OK` marks the ones confirmed on the product, and the others keep `Read`. `Gen` for Aurora MySQL routine privileges means that the inherited MySQL generator exists without a reader.

MariaDB routine privileges were updated to `OK` on 2026-12-30: FUNCTION/PROCEDURE grants are read in one batch and generated for user accounts and hostless roles, retaining grant options. PACKAGE/PACKAGE BODY grants are also read/generated from 10.3.5, with one extra bulk native-identity lookup when present; ambiguous or orphaned grants are not replayed. See the [scope and required SELECT permissions](../../sqlapp-core-mariadb/README.md#routine-privileges).

MariaDB role membership was updated to `OK` on 2026-12-30. Direct user/role edges and ADMIN OPTION are read in one batch and generated from 10.0.5. Default roles require 10.1.1 and are restored explicitly, separately from additive grants. Role creation is now `OK`; see the [role lifecycle scope](../../sqlapp-core-mariadb/README.md#role-creation-and-deletion). See the [membership scope and limits](../../sqlapp-core-mariadb/README.md#role-memberships).

MariaDB table/view and column privileges were updated to `OK` on 2026-12-30. Direct grants are read in one batch per reader and generated for users and roles. Column grant options have table-wide scope. See the [permissions and replay limits](../../sqlapp-core-mariadb/README.md#table-view-and-column-privileges).

MariaDB Role was updated to `OK` on 2026-12-30. CREATE/DROP use hostless identifiers from 10.0.5. CREATE adds the native creator admin membership; memberships and privileges are restored separately. Reserved PUBLIC/NONE names are rejected. See the [creation, deletion and replay limits](../../sqlapp-core-mariadb/README.md#role-creation-and-deletion).

MariaDB User was updated to `OK` on 2026-12-30. From 10.0, users retain host-qualified identities and CREATE/DROP supports native-password provisioning with explicit runtime credentials. Roles are excluded from user metadata from 10.0.5. Authentication configuration/policy restoration remains outside the scope. See the [user scope and permissions](../../sqlapp-core-mariadb/README.md#user-creation-and-deletion).

Firebird User is `OK` from 3.0: users are read from `SEC$USERS` without passwords, and CREATE/DROP needs a password given at run time. Verified on 3.0, 4.0 and 5.0. See [scope](../../sqlapp-core-firebird/README.md#users).

SQL Server User is `OK` from 2005 for SQL database users: object-level CREATE/DROP supports existing login mapping or WITHOUT LOGIN and default schema. From 2012, one-query metadata classifies authentication and refuses to recreate invisible/orphaned INSTANCE mappings without an explicit login. Contained/Windows/external CREATE, login provisioning and ALTER remain excluded. See [scope and permissions](../../sqlapp-core-sqlserver/README.md#database-user-creation-and-deletion).

SQL Server Tablespace is `Partial` from 2005: empty ordinary filegroup CREATE/DROP requires an explicit catalog and never manages data files. Metadata preserves default/read-only flags and file presence; full reads batch file retrieval. File attachment, physical settings, state changes and special filegroup kinds remain outside generation. See [scope and transaction restrictions](../../sqlapp-core-sqlserver/README.md#empty-filegroup-creation-and-deletion).

Azure SQL Database filegroup CREATE/DROP is intentionally skipped with a comment;
metadata remains readable. Connected EngineEdition 5 resolution, Azure SQL Database
product identity in Schema XML and explicit offline AzureSqlDatabase selection
enable this behavior. Managed Instance retains
SQL Server filegroup behavior. See [the platform-specific scope](../../sqlapp-core-sqlserver/README.md#empty-filegroup-creation-and-deletion).

Oracle routine privileges are `OK` from 10g: `EXECUTE` and `DEBUG` grants on standalone routines and packages are read in one query and generated as `GRANT` / `REVOKE`. A complete inventory needs access to `DBA_TAB_PRIVS`. See [scope, permissions and replay](../../sqlapp-core-oracle/README.md#routine-privileges).

Db2 LUW server settings are `OK` from 9.1: the database configuration (`db.`) and the instance configuration (`dbm.`) are read in one query. Verified on 11.5.8 and 12.1.5. See [scope and privileges](../../sqlapp-core-db2/docs/dialect-parity.md#server-settings).

Db2 for i 7.4–7.6 server settings are read through CatalogReader.getSettingReader() from QSYS2.SYSTEM_VALUE_INFO in one query. Character padding and exact numeric values are retained; protected unavailable values have a null value, the original display marker and an explanatory remark. On 2027-01-02, a read-only test on PUB400 IBM i 7.5 with jt400 21.0.7 verified 158 settings, name filtering and Catalog XML. No system values were changed; 7.4/7.6 have unit tests only. See [scope and privileges](../../sqlapp-core-db2-i/README.md#server-system-values).

## Data transfer and Transform

| Dialect | Native bulk insert | Bulk upsert | MERGE / upsert SQL | Sequence block fetch | Key counter restart | Atomic table replace | SCD2 snapshot | Transform |
|---|:-:|:-:|:-:|:-:|:-:|:-:|:-:|:-:|
| **PostgreSQL** | OK | OK | OK | OK | OK | OK | OK | OK |
| Aurora PostgreSQL | OK | OK | OK | OK | OK | OK | OK | OK |
| AlloyDB | OK | OK | OK | OK | OK | OK | OK | OK |
| EDB EPAS | OK | OK | OK | OK | OK | OK | OK | OK |
| YugabyteDB | OK | OK | OK | OK | OK | OK | TODO | OK |
| CockroachDB | OK | OK | OK | OK | OK | OK | OK | OK |
| openGauss | OK | OK | OK | OK | OK | OK | OK | OK |
| Oracle | OK | OK | OK | OK | OK | OK | OK | OK |
| SQL Server | OK | OK | OK | OK | OK | OK | OK | OK |
| Db2 LUW | OK | OK | OK | OK | OK | OK | OK | OK |
| Db2 for z/OS | TODO | TODO | OK | OK | TODO | TODO | TODO | TODO |
| Db2 for i | TODO | OK | OK | OK | TODO | TODO | TODO | TODO |
| MySQL | OK | OK | OK | N/A | OK | OK | OK | OK |
| Aurora MySQL | OK | OK | OK | N/A | OK | TODO | OK | OK |
| MariaDB | OK | OK | OK | OK | OK | OK | OK | OK |
| TiDB | OK | OK | OK | OK | OK | Partial | OK | OK |
| OceanBase (MySQL) | TODO | OK | OK | OK | OK | TODO | OK | OK |
| SAP HANA | OK | OK | OK | OK | OK | OK | OK | OK |
| Informix | OK | OK | OK | OK | OK | OK | OK | OK |
| SAP ASE | OK | OK | OK | N/A | OK | OK | OK | OK |
| Firebird | OK | OK | OK | OK | OK | OK | OK | OK |
| HiRDB | TODO | TODO | N/A | TODO | N/A | TODO | TODO | OK |
| Vertica | OK | OK | OK | OK | OK | OK | OK | OK |
| ClickHouse | OK | N/A | N/A | N/A | N/A | Partial | TODO | OK |
| Databricks | OK | OK | OK | N/A | TODO | N/A | TODO | OK |
| Dr.Sum | TODO | ? | N/A | N/A | N/A | TODO | TODO | TODO |
| Cloud Spanner | TODO | TODO | OK | OK | TODO | TODO | TODO | OK |
| BigQuery | OK | OK | OK | N/A | N/A | OK | OK | OK |
| Phoenix | TODO | OK | OK | OK | N/A | N/A | TODO | TODO |
| H2 | OK | OK | OK | OK | OK | OK | OK | OK |
| HSQLDB | OK | OK | OK | OK | OK | OK | OK | OK |
| SQLite | OK | OK | OK | N/A | OK | OK | OK | OK |
| DuckDB | OK | OK | OK | OK | OK | OK | OK | OK |
| Access (MDB) | OK | N/A | N/A | N/A | OK | N/A | N/A | N/A |

Db2 for i 7.4–7.6 staging bulk upsert uses an IBM i-only provider, SESSION staging and the shared MERGE/transaction lifecycle. Journaled targets and transactional isolation are required; NC is rejected before execution. On 2027-01-02, two external tests on PUB400 IBM i 7.5 with jt400 21.0.7 verified typed insert/update, caller rollback, duplicate/CHECK failures, cleanup and explicit BY DEFAULT identity keys. 7.4/7.6 have unit tests only; native bulk insert and automatic key-counter synchronization remain unimplemented. See [scope and usage](../../sqlapp-core-db2-i/README.md#staging-bulk-upsert).

`Note 3`: ClickHouse replaces one table at a time through `TablePublicationProvider`. A dialect without a native bulk insert provider can still use JDBC batches. openGauss bulk upsert and the single-statement `SqlType.MERGE` both use `MERGE`. SQLite upsert needs 3.24 or later. HiRDB Transform supports `VIEW`, `TABLE` and `INCREMENTAL`, with restrictions on view replacement. The Transform details are in [Transform dialect support status](transform-dialect-status.md).

TiDB native-password user creation/deletion (with explicit runtime passwords), role creation/deletion and membership grants are implemented; role discovery only finds assigned/default roles. Table/view and selected global grants are supported. Column grants and metadata require 8.5.6 or later, including the patch version for offline resolution; older versions reject generation. See the [TiDB security scope](../../sqlapp-core-tidb/README.md#sequence-allocation-and-security).

MariaDB sequence block fetch was updated to `OK` on 2026-12-30 for the 10.3+ sequence branch. The existing generator fetches actual values in batches of at most 1,000, without recursive CTEs or arithmetic extrapolation. Counts, ordering and native CYCLE/exhaustion semantics are preserved; contiguous or gap-free reservation is not guaranteed. See the [entry point, permissions and limits](../../sqlapp-core-mariadb/README.md#sequence-batch-fetch).

MariaDB atomic table replacement was updated to `OK` on 2026-12-30 for 10.6.1+. The existing verified JDBC_DIRECT path clones and exchanges same-schema permanent, unpartitioned InnoDB tables without foreign keys or triggers. Publication is per table; optimistic ID/DDL guards require externally coordinated writes and DDL. See the [permissions, journal and limits](../../sqlapp-core-mariadb/README.md#verified-table-replacement).

Firebird sequence block fetch is `OK` from 2.0 through one `EXECUTE BLOCK`, and key counter restart from 3.0 for identity columns and sequences, both verified on 3.0, 4.0 and 5.0; block fetch also ran on 2.5. See the [Firebird scope](../../sqlapp-core-firebird/README.md#sequence-blocks-and-key-counters).

SAP HANA key counter restart is `OK`: identity columns follow inserted keys by themselves, and sequences are restarted. Verified on HANA express 2.00.088. See [key counters](../../sqlapp-core-saphana/docs/dialect.md#delta-merges-and-key-counters).

SAP ASE key counters are `OK`, because identity columns follow inserted keys by themselves. Verified on ASE 16.0. See [identity counters](../../sqlapp-core-sybase/README.md#table-reorganization-and-identity-counters).

Vertica key counter restart is `OK` for `IDENTITY` columns and sequences. Verified on 25.1. See [key counters](../../sqlapp-core-vertica/README.md#key-counters).

Informix key counter restart is `OK`: serial columns follow inserted keys by themselves, and sequences are restarted. Verified on 12.10, 14.10 and 15.0. See [key counters](../../sqlapp-core-informix/README.md#key-counters).

SQL Server atomic table replacement is `OK` from 2005 for transactional row replacement through STAGED_REPLACE, not physical TABLE_REPLACE. Existing tables are retained; TABLOCKX/HOLDLOCK protects empty and populated targets. Side-effecting table features are rejected through batched, version-gated catalog checks. Azure SQL Database is excluded. See [scope and privileges](../../sqlapp-core-sqlserver/README.md#sql-server-staged-row-replacement).

Firebird index maintenance is `OK` from 4.0, for indexes that are neither unique nor of a foreign key. Verified on 4.0.2 and 5.0.0. See [scope and limits](../gradle-plugin/index-maintenance.md#firebird). The slow query report is `N/A`: the monitoring tables show only the statements of current connections, the profiler of 5.0 records one session that started it, and a trace is a log file.

Firebird SCD2 snapshot is `OK` from 3.0, through a global temporary table that each run creates and drops. Verified on 3.0, 4.0 and 5.0. See [snapshot execution](../migration/snapshot.md#type-2-snapshot-execution).

Firebird atomic table replacement is `OK` from 4.0, as transactional row replacement through `STAGED_REPLACE`. Transfer jobs accept Firebird, which has no schemas, as a target since then. Verified on 4.0 and 5.0. See [scope and limits](../gradle-plugin/direct-transfer.md#firebird-staged-row-replacement).

Vertica atomic table replacement is `OK` from 9.0, as transactional row replacement through `STAGED_REPLACE`. Tables with an IDENTITY column are refused. Verified on 25.1. See [scope and limits](../gradle-plugin/direct-transfer.md#vertica-staged-row-replacement).

SAP HANA atomic table replacement is `OK`, as transactional row replacement through `STAGED_REPLACE`. Readers see the old rows until the commit. Verified on HANA express 2.00.088. See [scope and limits](../gradle-plugin/direct-transfer.md#sap-hana-staged-row-replacement).

SAP ASE atomic table replacement is `OK` from 15.7, as transactional row replacement through `STAGED_REPLACE`. Readers wait for the replacement too. Verified on 16.0 SP03 PL02. See [scope and limits](../gradle-plugin/direct-transfer.md#sap-ase-staged-row-replacement).

Oracle atomic table replacement was updated to `OK` on 2027-01-02 for 12c+, as transactional row replacement through `STAGED_REPLACE` like SQL Server, after it ran on Oracle 18c XE and 26ai Free. See [scope and limits](../gradle-plugin/direct-transfer.md#oracle-staged-row-replacement). Db2 LUW followed on the same day for 11.5+, after it ran on Db2 11.5.8 and 12.1.5; there, readers wait for the replacement too. See [scope and limits](../gradle-plugin/direct-transfer.md#db2-staged-row-replacement).

## Partition, row, index and query maintenance

| Dialect | Create partitions | Move default rows | Detach | Archive detached | Drop detached table | Drop / move directly | Row purge | Index maintenance | Slow query report |
|---|:-:|:-:|:-:|:-:|:-:|:-:|:-:|:-:|:-:|
| **PostgreSQL** | OK | OK | OK | OK | OK | — | OK | OK | OK |
| Aurora PostgreSQL | OK | OK | OK | OK | OK | — | OK | TODO | TODO |
| AlloyDB | OK | OK | OK | OK | OK | — | OK | OK | OK |
| EDB EPAS | OK | OK | OK | OK | OK | — | OK | OK | OK |
| YugabyteDB | OK | OK | OK | OK | OK | — | OK | N/A | TODO |
| CockroachDB | N/A | N/A | N/A | N/A | N/A | N/A | OK | N/A | OK |
| openGauss | TODO | TODO | TODO | TODO | TODO | TODO | OK | TODO | OK |
| Oracle | OK | OK | OK | N/A | OK | — | OK | OK | OK |
| SQL Server | OK | OK | OK | OK | OK | — | OK | OK | OK |
| Db2 LUW | OK | N/A | OK | N/A | OK | — | OK | OK | OK |
| Db2 for z/OS | TODO | TODO | TODO | TODO | TODO | TODO | OK | TODO | TODO |
| Db2 for i | TODO | TODO | TODO | TODO | TODO | TODO | OK | TODO | TODO |
| MySQL | OK | OK | OK | OK | OK | — | OK | OK | OK |
| Aurora MySQL | OK | OK | OK | OK | OK | — | OK | TODO | TODO |
| MariaDB | OK | OK | OK | OK | OK | — | OK | OK | OK |
| TiDB | OK | OK | Partial | Partial | Partial | OK | OK | N/A | Partial |
| OceanBase (MySQL) | OK | TODO | TODO | TODO | TODO | OK | OK | N/A | OK |
| SAP HANA | OK | OK | N/A | N/A | N/A | TODO | OK | TODO | OK |
| Informix | OK | OK | OK | N/A | OK | — | OK | OK | OK |
| SAP ASE | TODO | TODO | TODO | TODO | TODO | TODO | OK | OK | OK |
| Firebird | N/A | N/A | N/A | N/A | N/A | N/A | OK | OK | N/A |
| HiRDB | TODO | TODO | TODO | TODO | TODO | TODO | TODO | TODO | ? |
| Vertica | N/A | N/A | N/A | N/A | N/A | OK | TODO | N/A | OK |
| ClickHouse | N/A | N/A | TODO | TODO | TODO | OK | TODO | N/A | OK |
| Databricks | TODO | TODO | TODO | TODO | TODO | TODO | N/A | N/A | TODO |
| Dr.Sum | ? | ? | ? | ? | ? | ? | N/A | ? | ? |
| Cloud Spanner | N/A | N/A | N/A | N/A | N/A | N/A | N/A | N/A | TODO |
| BigQuery | N/A | N/A | N/A | N/A | N/A | OK | N/A | N/A | OK |
| Phoenix | N/A | N/A | N/A | N/A | N/A | N/A | OK | N/A | TODO |
| H2 | N/A | N/A | N/A | N/A | N/A | N/A | OK | N/A | OK |
| HSQLDB | N/A | N/A | N/A | N/A | N/A | N/A | OK | N/A | N/A |
| SQLite | N/A | N/A | N/A | N/A | N/A | N/A | OK | OK | N/A |
| DuckDB | N/A | N/A | N/A | N/A | N/A | N/A | OK | N/A | N/A |
| Access (MDB) | N/A | N/A | N/A | N/A | N/A | N/A | OK | N/A | N/A |

`—`: not needed, because the dialect detaches a partition first and then drops the table. PostgreSQL and its derived dialects except YugabyteDB also offer `DETACH ... CONCURRENTLY`. ClickHouse and Vertica create partitions on insert. Aurora MySQL inherits the MySQL partition maintenance and row purge on the assumption that it behaves as MySQL; this is not verified on Aurora. TiDB supports range creation, default splitting and direct expiry with a stable cluster identity and non-nullable lowest key; see its module README. OceanBase supports creating and directly dropping partitions only. Cloud Spanner row purge is `N/A`: Spanner deletes expired rows with its row deletion policy (TTL), which the Schema model reads, generates and migrates. Databricks and Dr.Sum row purge is `N/A`: these analytical engines have no index for an expiry range, and a Delta `DELETE` on Databricks has no row limit and commits on its own; delete expired rows with one statement, or drop partitions. Basic row-purge Java plan/apply on Db2 for i 7.5 was verified on PUB400 with journaled READ_COMMITTED tables on 2027-01-01; advanced scenarios and 7.4/7.6 remain untested. Row purge on Db2 for z/OS and Phoenix is implemented from the vendor documentation and has not run on a server. HiRDB row purge stays `TODO`.

MariaDB index maintenance was updated to `OK` on 2026-12-30 for 10.5+. Explicit REBUILD policies rebuild permanent, unpartitioned InnoDB tables once, through the existing plan/apply workflow. No logical per-index fragmentation is available; metrics stay unknown and threshold policies are rejected. Online INPLACE/NONE never falls back to stronger locks; explicit offline work requires permission. See the [scope and evidence](../gradle-plugin/index-maintenance.md#mariadb).

TiDB slow query reports use completed retained intervals and are always incomplete. Detach, retirement and transactional staged replacement require `tidb.assumeWritesStopped=true`, with external writes and DDL stopped from planning through verification and recovery. Named locks do not exclude application writes. See the [TiDB limits](../../sqlapp-core-tidb/README.md#remaining-write-fencing-limits).

TiDB Transform also supports explicit `AUTO` / `DELETE`, whole-second
`lockTimeout` (1–3600), cluster-wide run advisory locks and tree steps with
per-step DML transactions. Runs require `tidb_txn_mode=pessimistic`.
Structural rebuilds support declared-column and table/view kind changes with
nontransactional DDL. TiDB-specific loss metadata includes CHECK constraints
and native grants. Existing views are retained, selected views are rebuilt in
plan order, and previously available unselected dependent views are validated
at run end. Potentially stateful or already unavailable views are reported
as unverified. See the module README for partial-publication and retry limits.

MySQL index maintenance supports explicit whole-table REBUILD from 5.7 through the
existing plan/apply workflow. It does not estimate fragmentation; online operations
never escalate locks automatically. PROCESS and effective ALTER/CREATE/INSERT grants
are required. Only permanent, unpartitioned InnoDB tables and supported identifier
encodings are eligible; derived products are not implicitly enabled.
See [scope, permissions and recovery limits](../gradle-plugin/index-maintenance.md#mysql).

MySQL atomic table replacement supports same-schema permanent, unpartitioned
InnoDB tables from 8.0.3, without FKs, triggers or CHECKs. It uses the existing
verified JDBC_DIRECT publication journal and requires Connector/J native
transaction-state access, direct metadata grants and external writer/DDL
coordination. See [scope and recovery limits](../../sqlapp-core-mysql/README.md#verified-table-replacement).

AlloyDB index maintenance and the slow query report were updated to `OK` on 2027-01-01 after
they ran on AlloyDB Omni 15, 16 and 17.

AlloyDB rules, roles, role memberships, users, object and column privileges and tablespaces were
updated to `OK` on 2027-01-01 after they were read, created again and altered on AlloyDB Omni
15, 16 and 17.

The same cells of EDB EPAS, index maintenance and the slow query report included, were updated to
`OK` on 2027-01-01 after they ran on EPAS 14.18, 15.13, 16.9 and 17.5 in Oracle compatibility mode.
On EPAS 18, for which no public image was found, index maintenance and the slow query report are not
enabled. The public images on quay.io are deprecated and under the EnterpriseDB Limited Use License.

SAP ASE index maintenance is `OK` for tables with data-only locking, through `REORG REBUILD` of an index or index partition. Verified on 16.0 SP03 PL02. See [scope and limits](../gradle-plugin/index-maintenance.md#sap-ase).

The SAP ASE slow query report is `OK` from the statement cache, for ad hoc statements. Verified on 16.0 SP03 PL02. See [requirements](../gradle-plugin/slow-query-report.md#sap-ase-requirements).

Informix index maintenance is `OK` through `index repack shrink` of the SQL administration API. Verified on 12.10, 14.10 and 15.0. See [scope and limits](../gradle-plugin/index-maintenance.md#informix).

The Informix slow query report is `OK` from the SQL trace, which must be switched on. Verified on 12.10, 14.10 and 15.0. See [requirements](../gradle-plugin/slow-query-report.md#informix-requirements).

The Vertica slow query report is `OK` from the request history of the Data Collector. Verified on 25.1. See [requirements](../gradle-plugin/slow-query-report.md#vertica-requirements).

The slow query report was updated to `OK` for Db2 LUW (11.5+) and SAP HANA 2.0 on 2027-01-01
after it ran on Db2 11.5.8 and 12.1.5 and on HANA express 2.00.088. HANA Cloud is not enabled.
openGauss followed on the same day, after it ran on 5.0.0, 6.0.0 and 7.0.0-RC3.

Index maintenance was updated to `OK` for Db2 LUW (11.5+) on 2027-01-01 after it ran on Db2
11.5.8 and 12.1.5. It was updated to `OK` for Oracle (18c+) on 2027-01-02 after it ran on Oracle 18c XE
and 26ai Free.

H2 was updated on 2027-01-02. Role membership, bulk insert (JDBC batches), bulk upsert, staged row replacement and
the slow query report are `OK` for H2 2.x, after they ran in-process on 2.0.206, 2.2.224 and 2.5.252; the replacement
ran on 2.3.232 instead of 2.5.252. Index maintenance is `N/A`: H2 has no statement that rebuilds an index.

HSQLDB was updated on 2027-01-02, after it ran in-process on 2.7.4. Users and `CHECKPOINT DEFRAG` are `OK`. Index
maintenance and statistics are `N/A`: HSQLDB has neither a statement that rebuilds an index nor one that collects statistics.

DuckDB was updated on 2027-01-02. User-defined types, server settings and key counter restart are `OK` after they ran
in-process on 1.0.0, 1.1.3, 1.2.2, 1.4.4, 1.5.6 and 2.0; see the [module guide](../../sqlapp-core-duckdb/README.md).
`CHECKPOINT` was already generated through `SqlType.DEFRAG`. Index maintenance is `N/A`: DuckDB has no `REINDEX`.

Access was updated on 2027-01-02 with UCanAccess 5.4.0. Native bulk insert and key counter restart are `OK`. CHECK and
views are `OK` since 5.5.0 was tested: sqlapp writes validation rules and saved queries to the file itself when it executes the
generated operations, because UCanAccess has no SQL for them; see the
[scope](../../sqlapp-core-mdb/README.md#validation-rules-and-saved-queries). Atomic table replacement, the set-based SCD2 snapshot and Transform are `N/A`, because a commit
is not atomic in the file: a process that stopped during the commit of 100,000 rows left 26,322 of them. Index maintenance
is `N/A`, because UCanAccess has no statement for it.

SQLite was updated on 2027-01-02. Index maintenance is `OK` for 3.37+, after it ran on 3.55.0; see the
[scope](../gradle-plugin/index-maintenance.md#sqlite). `VACUUM` was already generated through `SqlType.DEFRAG`. Server
settings are `OK`: `getSettingReader()` reads the pragmas, and a catalog export contains them. Atomic table replacement is `OK` for database files with `journal_mode = WAL`, after
a transfer and its rollback ran on 3.55.0.

Roles, users, table privileges and linked tables (DB link) of H2 followed on the same day, after they ran on 2.5.252.
Rights on a whole schema and `ALTER ANY SCHEMA` are not read.

## SQL operations and transactions

| Dialect | Transactional DDL | LOCK TABLE | Analyze statistics | Vacuum / optimize | Validate constraint | COPY stream |
|---|:-:|:-:|:-:|:-:|:-:|:-:|
| **PostgreSQL** | OK | OK | OK | OK | OK | OK |
| Aurora PostgreSQL | OK | OK | OK | OK | OK | OK |
| AlloyDB | OK | OK | OK | OK | OK | OK |
| EDB EPAS | OK | OK | OK | OK | OK | OK |
| YugabyteDB | OK | OK | OK | ? | OK | OK |
| CockroachDB | OK | OK | OK | N/A | OK | OK |
| openGauss | OK | OK | OK | OK | OK | OK |
| Oracle | N/A | OK | OK | OK | OK | N/A |
| SQL Server | OK | OK | OK | OK | OK | N/A |
| Db2 LUW | OK | OK | OK | OK | OK | N/A |
| Db2 for z/OS | OK | TODO | OK | TODO | TODO | N/A |
| Db2 for i | OK | OK | TODO | OK | N/A | N/A |
| MySQL | N/A | OK | OK | OK | N/A | N/A |
| Aurora MySQL | N/A | OK | OK | OK | N/A | N/A |
| MariaDB | N/A | OK | OK | OK | N/A | N/A |
| TiDB | N/A | OK | OK | OK | N/A | N/A |
| OceanBase (MySQL) | N/A | OK | OK | OK | N/A | N/A |
| SAP HANA | N/A | OK | OK | OK | N/A | N/A |
| Informix | OK | OK | OK | OK | ? | N/A |
| SAP ASE | OK | OK | OK | OK | N/A | N/A |
| Firebird | OK | OK | OK | N/A | N/A | N/A |
| HiRDB | N/A | OK | N/A | ? | N/A | N/A |
| Vertica | N/A | OK | OK | OK | N/A | N/A |
| ClickHouse | N/A | N/A | N/A | OK | N/A | N/A |
| Databricks | N/A | N/A | OK | TODO | N/A | N/A |
| Dr.Sum | N/A | ? | ? | ? | N/A | N/A |
| Cloud Spanner | N/A | N/A | OK | N/A | N/A | N/A |
| BigQuery | N/A | N/A | N/A | N/A | N/A | N/A |
| Phoenix | N/A | N/A | OK | N/A | N/A | N/A |
| H2 | N/A | OK | OK | N/A | N/A | N/A |
| HSQLDB | N/A | OK | N/A | OK | N/A | N/A |
| SQLite | OK | N/A | OK | OK | N/A | N/A |
| DuckDB | OK | N/A | OK | OK | N/A | N/A |
| Access (MDB) | N/A | N/A | N/A | N/A | N/A | N/A |

SQL Server statistics updates are `OK` for table-level maintenance from 2005. The existing `SqlType.ANALYZE` generates `UPDATE STATISTICS` for all existing table statistics by default. The SQL Server factory optionally selects statistics/index names and `FULLSCAN`, `SAMPLE` or `RESAMPLE`, returning one operation per selected name. Partition options and indexed views are excluded. See [scope and execution](../../sqlapp-core-sqlserver/README.md#table-statistics).

“Transactional DDL” is `isDdlRollbackable()`; here `N/A` means that the dialect treats DDL as not rollbackable. PostgreSQL `ANALYZE` and `VACUUM` options are generated by `PostgresMaintenanceBuilder`. For CockroachDB and YugabyteDB, `?` marks PostgreSQL SQL that is inherited but not confirmed on the product.

SQL Server optimize is `OK` for rowstore index reorganization from 2005 through `SqlType.OPTIMIZE`. The default reorganizes ALL indexes, with optional selected names and LOB compaction. Heap data-page reclamation, statistics updates and rebuilds are excluded; native restrictions propagate as execution errors. See [scope and transaction limits](../../sqlapp-core-sqlserver/README.md#index-reorganization).

SAP HANA optimize is `OK` through `SqlType.OPTIMIZE`, which runs `MERGE DELTA` for a column table. Verified on HANA express 2.00.088. See [scope and limits](../../sqlapp-core-saphana/docs/dialect.md#delta-merges-and-key-counters).

SAP ASE optimize is `OK` through `SqlType.OPTIMIZE`, which runs `REORG REBUILD` or optionally `REORG COMPACT`. Verified on ASE 16.0. See [scope and limits](../../sqlapp-core-sybase/README.md#table-reorganization-and-identity-counters).

Vertica `LOCK TABLE` and optimize are `OK` through `SqlType.LOCK` and `SqlType.OPTIMIZE`. Optimize runs the Tuple Mover mergeout for the table, or optionally `PURGE_TABLE`. Verified on 25.1. See [scope and limits](../../sqlapp-core-vertica/README.md#table-locks-and-storage-merges).

Informix `LOCK TABLE` and optimize are `OK` through `SqlType.LOCK` and `SqlType.OPTIMIZE`. Optimize rebuilds a table that is not fragmented in its dbspace with `ALTER FRAGMENT ... INIT`. Verified on 12.10, 14.10 and 15.0. See [scope and limits](../../sqlapp-core-informix/README.md#table-locks-and-rebuilds).

Oracle and Db2 LUW optimize is `OK` through `SqlType.OPTIMIZE`. Oracle (10g+) shrinks the table and its indexes online with `SHRINK SPACE CASCADE`, which needs row movement. Db2 calls `REORG TABLE`, by default the classic reorganization that blocks writers; an in-place reorganization and `RECLAIM EXTENTS` are options. Db2 constraint validation is `OK` through `SqlType.VALIDATE_CONSTRAINT`, which checks all constraints of a table in the set integrity pending state. Verified on Oracle 18c XE and Oracle Free 23.26.4, and on Db2 11.5.8 and 12.1.5. See the scope for [Oracle](../../sqlapp-core-oracle/README.md#table-reorganization) and [Db2 LUW](../../sqlapp-core-db2/docs/dialect-parity.md#table-reorganization).

Oracle statistics updates are `OK` from 10g through `SqlType.ANALYZE`, using
`DBMS_STATS.GATHER_TABLE_STATS` with server defaults and optional sampling/index
statistics. Verified on 18c XE and Oracle Free 23.26.4. See
[scope, privileges and transaction limits](../../sqlapp-core-oracle/README.md#table-statistics).

Db2 LUW and Informix statistics updates are `OK` through `SqlType.ANALYZE`. Db2 calls `RUNSTATS` and gathers distribution and index statistics by default; verified on 11.5.8 and 12.1.5. Informix uses `UPDATE STATISTICS` with the server default mode; verified on 12.10, 14.10 and 15.0. See the scope for [Db2 LUW](../../sqlapp-core-db2/docs/dialect-parity.md#table-statistics) and [Informix](../../sqlapp-core-informix/README.md#table-statistics).

SAP HANA, SAP ASE and Vertica statistics updates are `OK` through `SqlType.ANALYZE`. HANA uses `REFRESH STATISTICS`, which needs existing statistics objects, created with `SqlType.CREATE_STATISTICS`; ASE uses `UPDATE STATISTICS` with a selectable column scope; Vertica uses `ANALYZE_STATISTICS`. Verified on HANA express 2.00.088, ASE 16 and Vertica 25.1. See the scope for [HANA](../../sqlapp-core-saphana/docs/dialect.md#table-statistics), [ASE](../../sqlapp-core-sybase/README.md#table-statistics) and [Vertica](../../sqlapp-core-vertica/README.md#table-statistics).

Phoenix statistics updates are `OK` through `SqlType.ANALYZE`, using `UPDATE STATISTICS` for the table and its indexes by default. Verified on 5.0.0 and 5.3.2. See the [scope](../../sqlapp-core-phoenix/README.md#table-statistics).

Cloud Spanner statistics updates are `OK` for the whole database: `ANALYZE` takes no table name, so `SqlType.ANALYZE` is registered for `Catalog`. Checked on the emulator only. HiRDB is `N/A` because it collects statistics with the `pdgetcst` command and not with SQL. See the scope for [Cloud Spanner](../../sqlapp-core-spanner/README.md#optimizer-statistics) and [HiRDB](../../sqlapp-core-hirdb/README.md#optimizer-statistics).

Db2 for z/OS statistics updates are `OK` through `SqlType.ANALYZE`, which calls the `RUNSTATS` utility with `SYSPROC.DSNUTILU`. Run the operation with `Db2ZosUtilityExecutor`, which also checks the return code. Unit tests only; it has not run on a server. See the [scope](../../sqlapp-core-db2-zos/README.md#table-statistics).

Db2 for i 7.4–7.6 uses automatic optimizer statistics collection. Manual collection uses the native Statistics Manager APIs, not LUW RUNSTATS or a table ANALYZE statement. sqlapp does not wrap these APIs and does not register a table-statistics SQL factory. The matrix marks this as TODO because equivalent manual collection exists in the product. No statistics update was run on an IBM i server. See the [scope and IBM references](../../sqlapp-core-db2-i/README.md#table-statistics).

Db2 for i 7.4–7.6 table locking is implemented through SqlType.LOCK (EXCLUSIVE by default, or SHARE through the shared table options). Two external tests passed on PUB400 IBM i 7.5 with jt400 21.0.7 on 2027-01-02: SHARE compatibility, EXCLUSIVE waiting and acquisition after commit/rollback with CLOSE_CURSORS_AT_COMMIT. Toolbox's default HOLD behavior retains explicit locks; 7.4/7.6 have unit tests only. See [scope and usage](../../sqlapp-core-db2-i/README.md#table-locking).

## ClickHouse implementation scope

Updated on 2027-01-02. Roles and node-local server settings remain implemented.
Membership is now OK through complete Catalog CREATE or explicit user-level
default-role selection: NONE, a fixed list, ALL and ALL EXCEPT retain their
future-grant meaning. User is Partial: explicit password-backed CREATE/DROP is
implemented, but authentication, host and account policies are not exported for
automatic recreation. Default-role policy is read without authentication secrets.
Explicit user HOST CREATE/ALTER now accepts IP, NAME and REGEXP via
ClickHouseUserHosts; User ALTER also supports DEFAULT DATABASE. The reader
retains a nonempty default database, but still omits HOST because 24.8.14.39
fails to expose existing LIKE entries in system.users.host_names_like.
Host/default-database recreation was tested on 24.8.14.39 and 25.8.33.6.

TABLE ENGINE and NAMED COLLECTION access-object grants now retain their target
through XML and CREATE/GRANT/REVOKE, including all-target scopes and partial
revocations. A batched SHOW GRANTS fills the missing 24.8 catalog targets.
Both 24.8.14.39 and 25.8.33.6 were verified. Object/column privileges remain
Partial for other parameterized/obsolete grants.
Prefix grant scopes are generated from 24.10; 24.8–24.9 reject them. Batched
SHOW CREATE ROLE / SHOW GRANTS avoid per-object queries, including when the
catalog lacks a prefix flag. MASKED slow-query reports show masked SELECT/WITH
representatives, including native string/heredoc/comment and SETTINGS syntax.
INSERT payloads, unsupported statements and uncertain quoting stay hidden; NONE
does not read query text. Logging/retention/flush incompleteness is still reported.
User/default-role behavior and masking were verified on disposable 24.8.14.39 and
25.8.33.6 servers with JDBC 0.9.8. Prefix replay was verified on 25.8; the exact
24.10 server was not run (unit version boundaries and official syntax only).

Remaining TODOs are unchanged: SCD2 requires transactional or fenced publication;
DETACH/archive/drop-detached require physical part identity and recovery rather
than detached SQL-table assumptions. Chunked row purge is outside the approved
analytical-engine v1 scope. Atomic replacement remains per table. Column mask
remains a question for the self-managed baseline; Cloud masking is not claimed.
See the [implemented scope and limits](../../sqlapp-core-clickhouse/README.md#remaining-matrix-gaps).

Db2 for i 7.4–7.6 Optimize is implemented through SqlType.OPTIMIZE and cancellable RGZPFM. It resolves SQL names to system identifiers at execution and requires one permanent, unpartitioned SQL table member. Exclusive locking is the default; allowRead selects the native exclusive-allow-read lock. On 2027-01-02, a PUB400 IBM i 7.5 test with jt400 21.0.7 verified deleted-record reclamation, row/index preservation and rejection of views/missing targets in both lock modes. Journaling is required; reorganization is not rolled back with the caller transaction. 7.4/7.6 have unit tests only. See [scope and privileges](../../sqlapp-core-db2-i/README.md#table-reorganization).

## PostgreSQL-only features

These have no shared Schema model or SPI, so they are not compared with other dialects. Dialects that extend the PostgreSQL classes can inherit them, but only PostgreSQL itself is covered here.

| Feature | Entry point |
|---|---|
| Extensions, FDW, foreign tables | `PostgresSchemaObject` |
| Row-level security policies | `PostgresSchemaObject` |
| Collations, extended statistics | `PostgresSchemaObject` |
| Publications, subscriptions | `PostgresSchemaObject` |
| Predefined roles | `PostgresPredefinedRoleBuilder` |
| EXPLAIN options | `PostgresExplainBuilder` |
| `JSON_TABLE` and SQL/JSON functions | `PostgresJsonTableBuilder`, `PostgresSqlJsonBuilder` |
| Monitoring, buffer cache, amcheck | `PostgresMonitoringBuilder`, `PostgresBufferCacheBuilder`, `PostgresAmcheckBuilder` |
| pgcrypto, UUID, dblink | `PostgresPgcryptoBuilder`, `PostgresUuidBuilder`, `PostgresDblinkServerBuilder` |

## Gaps on PostgreSQL itself

Every compared feature is implemented. Statistics are updated with `SqlType.ANALYZE`; the `statistics` section of `maintenance.yaml`, run by `planMaintenance` and `applyMaintenance`, is implemented for SQL Server, PostgreSQL, AlloyDB, EDB EPAS, Oracle and Db2 LUW only. See [statistics maintenance](../gradle-plugin/statistics-maintenance.md).
