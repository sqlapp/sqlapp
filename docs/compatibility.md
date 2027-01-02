# Compatibility and database verification matrix

This page separates three facts that are easy to confuse:

1. A dialect artifact exists for a database family.
2. The resolver contains version-specific implementations for that family.
3. A particular server version has real-engine integration-test coverage.

A version-specific class shows intentional compatibility behavior in the code;
it does not prove that every feature was executed against every server release
in that range. Conversely, a real-engine test covers the scenarios in that
test suite, not the database product's complete feature set.

This matrix was audited from the repository source and test configuration on
2026-09-19. The test images listed below were not rerun as part of this
documentation change. Rows for Db2 for i, Db2 for z/OS, Dr.Sum, HiRDB,
CockroachDB and AlloyDB were added on 2026-12-11 from their module READMEs;
no tests were rerun for that update.

Oracle table-statistics generation is available from 10g as of 2027-01-01.
Resolver unit tests cover 10, 11, 12, 18, 19, 21, 23 and 26. Disposable-container
tests passed on 18c XE (18.4) and Oracle Free 23.26.4; other versions were not
run. See the
[statistics scope and privileges](../sqlapp-core-oracle/README.md#table-statistics).

Oracle routine privileges (`EXECUTE` and `DEBUG` on standalone routines and
packages) are read and generated from 10g as of 2027-01-01. Disposable-container
tests passed on 18c XE (18.4) and Oracle Free 23.26.4; other versions were not
run. See the
[routine privilege scope](../sqlapp-core-oracle/README.md#routine-privileges).

Table-statistics generation (`SqlType.ANALYZE`) is available on Db2 LUW and
Informix as of 2027-01-01. Disposable-container tests passed on Db2 11.5.8.0 and
12.1.5.0 and on Informix 12.10, 14.10 and 15.0; other versions were not run. See
the scope for [Db2 LUW](../sqlapp-core-db2/docs/dialect-parity.md#table-statistics)
and [Informix](../sqlapp-core-informix/README.md#table-statistics).

The same operation is available on SAP HANA, SAP ASE and Vertica as of 2027-01-01.
Disposable-container tests passed on HANA express 2.00.088, ASE (reported as 16.3)
and Vertica 25.1.0; other versions, including HANA Cloud, were not run. HANA
refreshes existing statistics objects only; `SqlType.CREATE_STATISTICS` creates them.
See the scope for
[HANA](../sqlapp-core-saphana/docs/dialect.md#table-statistics), [ASE](../sqlapp-core-sybase/README.md#table-statistics) and
[Vertica](../sqlapp-core-vertica/README.md#table-statistics).

Apache Phoenix supports the same operation through `UPDATE STATISTICS` as of
2027-01-01. The disposable-container test passed on 5.0.0, and the statements were
run by hand on 5.3.2; 4.x was not run. See the
[scope](../sqlapp-core-phoenix/README.md#table-statistics).

Cloud Spanner supports `SqlType.ANALYZE` for the whole database only, because its
statement takes no table name; it was checked on the emulator on 2027-01-01. HiRDB has
no SQL for it. See the scope for [Cloud Spanner](../sqlapp-core-spanner/README.md#optimizer-statistics)
and [HiRDB](../sqlapp-core-hirdb/README.md#optimizer-statistics).

Db2 for z/OS supports `SqlType.ANALYZE` by calling the `RUNSTATS` utility as of
2027-01-01. It is unit-tested only and has not run on a server. It needs its own
executor; see the [scope](../sqlapp-core-db2-zos/README.md#table-statistics).

Db2 for i 7.4–7.6 staging bulk upsert uses an IBM i-only provider, SESSION staging and the shared MERGE/transaction lifecycle. Journaled targets and transactional isolation are required; NC is rejected before execution. On 2027-01-02, two external tests on PUB400 IBM i 7.5 with jt400 21.0.7 verified typed insert/update, caller rollback, duplicate/CHECK failures, cleanup and explicit BY DEFAULT identity keys. 7.4/7.6 have unit tests only; native bulk insert and automatic key-counter synchronization remain unimplemented. See [scope and usage](../sqlapp-core-db2-i/README.md#staging-bulk-upsert).

Db2 for i 7.4–7.6 Optimize is implemented through SqlType.OPTIMIZE and cancellable RGZPFM. It resolves SQL names to system identifiers at execution and requires one permanent, unpartitioned SQL table member. Exclusive locking is the default; allowRead selects the native exclusive-allow-read lock. On 2027-01-02, a PUB400 IBM i 7.5 test with jt400 21.0.7 verified deleted-record reclamation, row/index preservation and rejection of views/missing targets in both lock modes. Journaling is required; reorganization is not rolled back with the caller transaction. 7.4/7.6 have unit tests only. See [scope and privileges](../sqlapp-core-db2-i/README.md#table-reorganization).

Db2 for i 7.4–7.6 server settings are read through CatalogReader.getSettingReader() from QSYS2.SYSTEM_VALUE_INFO in one query. Character padding and exact numeric values are retained; protected unavailable values have a null value, the original display marker and an explanatory remark. On 2027-01-02, a read-only test on PUB400 IBM i 7.5 with jt400 21.0.7 verified 158 settings, name filtering and Catalog XML. No system values were changed; 7.4/7.6 have unit tests only. See [scope and privileges](../sqlapp-core-db2-i/README.md#server-system-values).

Db2 for i 7.4–7.6 temporary tables are implemented through SqlType.CREATE_TEMPORARY and SqlType.TRUNCATE_TEMPORARY. The SESSION table supports column definitions, identity and indexes; constraints and partitioning are rejected. On 2027-01-02, an external test passed on PUB400 IBM i 7.5 with jt400 21.0.7 for connection isolation, both commit policies, duplicate-declaration rejection and clearing without identity restart. 7.4/7.6 have unit tests only. See [scope and usage](../sqlapp-core-db2-i/README.md#temporary-tables).

Db2 for i 7.4–7.6 generates table-lock SQL (EXCLUSIVE or SHARE) through SqlType.LOCK. Two external tests passed on PUB400 IBM i 7.5 with jt400 21.0.7 on 2027-01-02: compatible SHARE locks, a waiting EXCLUSIVE lock and acquisition after commit/rollback with CLOSE_CURSORS_AT_COMMIT. The Toolbox default HOLD behavior retains explicit locks. 7.4/7.6 remain unit-tested only. See [table locking](../sqlapp-core-db2-i/README.md#table-locking).

Db2 for i 7.4–7.6 uses automatic optimizer statistics collection. Manual collection uses the native Statistics Manager APIs, not LUW RUNSTATS or a table ANALYZE statement. sqlapp does not wrap these APIs and does not register a table-statistics SQL factory. The matrix marks this as TODO because equivalent manual collection exists in the product. No statistics update was run on an IBM i server. See the [scope and IBM references](../sqlapp-core-db2-i/README.md#table-statistics).

## Migration replay verification

On 2026-12-28, disposable-container replay tests passed on PostgreSQL 18.4,
MySQL 8.4.13 (lower-case-table-names 0 and 1) and MariaDB 11.4.14. Coverage
includes current-schema resolution, identifier case refusal, unrelated-schema
preservation, success/failure cleanup, unchanged XML on failure, repeatables and
zero schema-export differences in both directions. PostgreSQL also preserves
another session's temporary table and excludes its own temporary namespaces.
These runs use administrative container users. Restricted-role combinations,
older releases and derived products are not verified by these tests. Baseline
replay additionally covers PostgreSQL schema and catalog exports from proddb
replayed unchanged in replaydb, and exported baselines on MySQL and MariaDB.
Foreign keys, indexes and views match full SQL replay in both diff directions.
A different baseline catalog name warns and uses the replay catalog; product
compatibility, exact schema identities and empty-target checks remain required.
Configuration and failure cases are also tested with in-memory HSQLDB. See the
[replay guide](gradle-plugin/migration-replay.md#verified-database-scenarios).

## Java and Gradle

| Component | Current baseline | Compatibility statement |
|---|---|---|
| Published Java artifacts | Java 25 | Sources are compiled with a Java 25 toolchain. Consumers should use a Java 25 or later runtime compatible with the published bytecode. |
| Repository build | Gradle Wrapper 9.9.3 | This is the checked-in, supported build path for release verification. |
| Gradle plugin | Java 25; repository wrapper: Gradle 9.9.3 | A lower or upper Gradle compatibility range has not yet been established. Do not infer one from Gradle API compilation alone. |
| Companion example | Java 25; Gradle Wrapper 9.8.1 | `examples/gradle/` is an independent build with its own checked-in wrapper. |

Before publishing, the release build should run with the checked-in wrapper.
If compatibility with older Gradle releases is promised, add a TestKit matrix
and record the oldest and newest verified versions here.

## Coverage labels

| Label | Meaning |
|---|---|
| Real-engine | A repository integration suite is configured for, or the continuation record documents execution against, the named server or emulator version. |
| Module | Dialect unit/module tests and SQL or resolver tests exist, but this table does not identify a current real-server run. |
| Environment-dependent | Verification needs proprietary software, a cloud service, or another environment not supplied by the routine test suite. |

“Configured” is deliberately weaker than “passed for this release.” The
release checklist must record which integration suites were actually run.

## Database dialect matrix

| Database family | Artifact | Version-aware implementation in source | Current real-engine evidence | Current confidence boundary |
|---|---|---|---|---|
| ClickHouse | `sqlapp-core-clickhouse` | 24.8–24.9 baseline; 24.10+ prefix-grant dialect; older versions rejected | Opt-in `:sqlapp-core-dialect-test:clickhouseCompatibilityTest` on disposable 24.8.14.39 and 25.8.33.6 servers with JDBC 0.9.8: metadata/DDL, exact native transfer in both directions, VIEW/TABLE/INCREMENTAL model publication, initial-load/model/verified-publish pipeline and resume; node-local server settings, role/settings recreation, membership, ordinary/partial grants and query-log reports additionally verified on both versions on 2027-01-02; password-backed users, full default-role modes and masked SELECT/WITH text also verified on both versions; prefix grant replay verified on 25.8; explicit host/default-database changes and TABLE ENGINE/NAMED COLLECTION grant recreation verified on both | Model publication requires Atomic databases and is independent per model; no run-wide rollback. LOAD supports empty-target initial copies and verified per-table TABLE_REPLACE. See [scope](../sqlapp-core-clickhouse/README.md). |
| IBM Db2 | `sqlapp-core-db2` | 9.5, 9.7, 9.8, 10.1, 10.5, 11.1, 11.5, 12.1.0, 12.1.2, 12.1.5 | Db2 Community 11.5.8.0 and 12.1.5.0 test images | Older resolver branches are retained but are not all represented by current container runs. Slow query reporting (`reportSlowQueries`), index maintenance and staged row replacement (`STAGED_REPLACE`) require 11.5+ and are verified on both images. |
| IBM Db2 for i (experimental) | `sqlapp-core-db2-i` | 7.4, 7.5 and 7.6 (7.4 without native BOOLEAN); other releases rejected | PUB400 IBM i 7.5, jt400 21.0.7 (2026-12-31; JDBC batch/MERGE and basic row purge added 2027-01-01); opt-in external suite | Basic table/key/check/index, XML/DDL, scalar values, SET NULL foreign keys, view and sequence round trips verified. SQL procedure and scalar/table-function metadata and replay from supplied complete definitions verified, including timestamp precision and overloads. Portable JDBC batch, caller commit/rollback, single-row MERGE and COUNT_BIG verified; staging bulk upsert with caller rollback and failure cleanup was also verified on 2027-01-02. DISTINCT/array types, typed columns, local table aliases and global variables verified through XML/DDL recreation. Expression/sparse/null-distinct indexes, index comments and hidden ALWAYS/BY DEFAULT row-change columns also verified through XML/DDL recreation and SQL use. SYSTEM_TIME/history pairs, schema-DDL ordering and optional delete extra rows verified on journaled READ_COMMITTED tables. Basic row-purge Java plan/apply verified on journaled READ_COMMITTED tables, including caps, rollback and approval/index/FK checks. Trigger tests blocked by SQL0552 (CREATE TRIGGER authority); 7.4/7.6, bulk migration recovery and advanced row-purge scenarios remain unverified on a server. Row purge needs journaled tables. See [scope and limits](../sqlapp-core-db2-i/README.md). |
| IBM Db2 for z/OS (experimental) | `sqlapp-core-db2-zos` | Db2 12 and 13; other releases rejected | None; unit tests only | No real Db2 for z/OS subsystem has been used. Function-level features still require that level on the subsystem; row purge needs function level 500 on Db2 12. See [scope and limits](../sqlapp-core-db2-zos/README.md). |
| Databricks | `sqlapp-core-databricks` | Runtime 10.4, 11.3, 13.3 and 14.1 capability profiles; SQL Warehouse versions resolved separately | Opt-in `:sqlapp-core-databricks:integrationTest` against Free Edition SQL Warehouse 2026.46 with JDBC 3.3.3: metadata/XML/DDL recreation, SQL scalar/table functions, View/Function ALTER, typed transfer, CRUD, paging, constraints and bulk/table MERGE | Unity Catalog only; older Runtime boundaries use fixtures. No multi-statement transaction guarantee, automatic cross-catalog FK recreation or non-SQL routine support. See [scope](../sqlapp-core-databricks/README.md). |
| DuckDB | `sqlapp-core-duckdb` | 1.0 (resolution only), 1.1, 1.2, 1.4 (also 1.5 / 2.x) | `duckdbCompatibilityTest` (in-process, no container): metadata round trip with DuckDB JDBC 1.1.3, 1.2.2.0, 1.4.4.0, 1.5.6.0 and 2.0.0.1; 1.0.0 fails clearly as designed | Constraint metadata requires 1.1+; DuckDB does not keep constraint names, index order or named ENUM types. See [scope and limits](../sqlapp-core-duckdb/README.md). |
| Dr.Sum (experimental) | `sqlapp-core-drsum` | Dr.Sum Server 5.x, built from the 5.7 manuals | None; tests use an in-memory fake JDBC connection | Not run against a Dr.Sum server. Foreign keys, CHECK constraints and other unsupported features are rejected rather than approximated. See [scope and limits](../sqlapp-core-drsum/README.md). |
| Firebird | `sqlapp-core-firebird` | 2.0, 2.1, 2.5, 3.0, 5.0 | Firebird 3.0 and 5.0 test images | Firebird 2.x compatibility is code-level/module coverage in the current suite. |
| H2 | `sqlapp-core-h2` | Pre-2.x and 2.x split | Module-level H2 tests | The 1.x reader is preserved; bulk upsert, staged row replacement and the slow query report (`reportSlowQueries`) require 2.x and ran in-process on 2.0.206, 2.2.224 and 2.3.232 or 2.5.252. |
| HSQLDB | `sqlapp-core-hsql` | 2.0.0, 2.1.0, 2.2.0, 2.3.0, 2.3.4, 2.4.0 | Module/in-process tests; JDBC dependency 2.7.4 | Version branches older than the current driver remain compatibility code. HSQLDB 1.x is not supported: the resolver rejects it with an explicit error. Transform VIEW/TABLE/INCREMENTAL requires 2.7+ and is verified in-process with 2.7.4; DDL is nontransactional and rows/lineage publish per model. See the [Transform guide](../sqlapp-core-hsql/README.md#sqlapp-transform). |
| HiRDB (experimental) | `sqlapp-core-hirdb` | HiRDB Version 10 only; Version 9 and later major versions are not selected | Local HiRDB 10-00 / Type4 JDBC 10-00, including Transform VIEW/TABLE/INCREMENTAL (2026-12-26) | Supply the JDBC driver from a licensed HiRDB installation. Transform publishes per model; VIEW replacement is non-atomic and refuses changed views with dependents or grants. See [scope and limits](../sqlapp-core-hirdb/README.md). |
| Informix | `sqlapp-core-informix` | Generic Informix resolver | Informix Developer Database 14.10.FC9W1DE image | Older server-version boundaries are not expressed as separate dialect classes. |
| Microsoft Access / MDB | `sqlapp-core-mdb` | Generic Access/MDB resolver through UCanAccess 5.5.0 | Access 2000/2010 database creation and metadata tests are documented; row purge run on a local Access 2010 file through UCanAccess 5.5.0 | Japanese index collation in the supplied sample is read-only with the current Jackcess path. Row purge needs that nothing else writes the file during the run. |
| MariaDB | `sqlapp-core-mariadb` | 10.0, 10.0.5, 10.1.1, 10.2.0, 10.2.5, 10.2.7, 10.3.0, 10.3.5, 10.5.0, 10.6.1, 11.4.0, 11.5.0, 11.8.0, 12.1.0 | MariaDB 10.5, 11.4, and 11.8 test images | MariaDB inherits compatible MySQL behavior and overrides version-specific differences. The index usage report (`reportIndexUsage`) requires 10.5+ and is verified on 10.5, 11.4 and 11.8. Slow query reporting (`reportSlowQueries`) and the health check (`checkDatabaseHealth`) have the same range and verification. |
| MySQL | `sqlapp-core-mysql` | 5.6.4, 5.6.5, 5.7, 5.7.6, 8.0, 8.0.1, 8.0.3, 8.0.13, 8.0.16, 8.0.19, 8.0.23, 8.4, 9.0 | MySQL 5.7, 8.0, and 8.4 test images; user lifecycle: 5.6.51, 5.7.44, 8.0.46, 8.4.13, 9.7.4 | MySQL 9.0 itself has resolver/module coverage; user lifecycle on 9.7.4 is verified below. The index usage report (`reportIndexUsage`) requires 5.7+, is verified on 5.7, 8.0, 8.4 and 9, and is not enabled on other MySQL-compatible products except MariaDB and TiDB. Slow query reporting (`reportSlowQueries`) has the same range and verification and is not enabled on Aurora MySQL. The health check (`checkDatabaseHealth`) has the same range and verification and is not enabled on MySQL-compatible products other than MariaDB and TiDB. CHECK enforcement and `ALTER CHECK` have an 8.0.16 boundary covered by unit tests; this change was not run on a live MySQL 8.0.16 server. User CREATE/DROP from 5.6.4 uses runtime credentials and the server default authentication plugin; see [user provisioning scope](../sqlapp-core-mysql/README.md#user-creation-and-deletion). Index maintenance supports explicit InnoDB rebuilds from 5.7; see the verification below. TABLE_REPLACE from 8.0.3 has separate verification below. General InnoDB tablespaces from 5.7.6 are verified separately below. |
| Oracle Database | `sqlapp-core-oracle` | 10g, 11g, 11g R2, 12c, 18c, 19c, 21c, 23ai, 26ai | Oracle Database Free 23ai image; optional pinned 26ai image | Oracle 26ai reports product version `23.26.x`; older branches are not all container-tested. Dialect support does not imply that the current test JDBC driver is certified for every server version; verify the exact driver/JDK/database combination for legacy sources. The index usage report (`reportIndexUsage`) requires 12.2+ and is verified on 18c XE and 23ai Free; with the default sampling of the server it calls no index unused. Slow query reporting (`reportSlowQueries`) requires 12c+, reads no Diagnostics Pack view and is verified on 18c XE and 23ai Free. The health check (`checkDatabaseHealth`) has the same range and verification. Index maintenance requires 18c+ and is verified on 18c XE and 26ai Free. Staged row replacement (`STAGED_REPLACE`) requires 12c+ and has the same verification. |
| Apache Phoenix | `sqlapp-core-phoenix` | Generic resolver plus a 5.3.1 feature boundary | Module SQL, resolver, and sequence-block tests | Phoenix 5.3.1 multi-row UPSERT still requires verification against a real cluster. Row purge (4.7 and later) is built from the documentation and not run on a cluster. |
| YugabyteDB YSQL | `sqlapp-core-yugabyte` | PostgreSQL engine 11 and 15 baselines | Module tests and local containers 2024.2.11.0-b36 / 2026.1.2.0-b137 | Supported relational compatibility scope: schema recreation, COPY/upsert, checkpoint/resume and conflict handling verified on both baselines. Physical/distributed extensions and multi-node failover excluded; see [scope and limits](../sqlapp-core-yugabyte/README.md). |
| openGauss | `sqlapp-core-opengauss` | 5.0 and later; earlier releases are rejected | Module tests and local containers 5.0.0 / 6.0.0 (Enmotech image) / 7.0.0-RC3 | Identified from the version banner of a server that reports PostgreSQL 9.2.4; `PG` and Teradata-compatible `C` databases resolve to the PostgreSQL-behavior dialect and Oracle-compatible `A` databases and MySQL-compatible `B` databases (with the `dolphin` extension, verified on 6.0.0 and 7.0.0-RC3) to their own; `D` is rejected. Schema recreation including storage options, partitions, incremental materialized views and procedures, packages, synonyms and row-level security policies, COPY and MERGE-based upsert, `serial` and sequence restarts after loads, SCD2 history snapshots and Transform models, including structural rebuilds and tree steps, in `PG`, `A` and `C` databases, verified on all three images. In `B` databases: Schema recreation and schema changes with MySQL types, `AUTO_INCREMENT` and `ON UPDATE`, COPY and upsert, key restarts, SCD2 history snapshots, row purge and `TABLE`, `VIEW` and `INCREMENTAL` Transform models with structural rebuilds and tree steps, on 6.0.0 and 7.0.0-RC3. openGauss-based products unverified; see [scope and limits](../sqlapp-core-opengauss/README.md). Slow query reporting (`reportSlowQueries`) is verified on the three containers, with `B` databases from 6.0.0. |
| CockroachDB | `sqlapp-core-cockroach` | 24.3 baseline; later releases resolve to it; unrecognized versions fail | Single-node v24.3.39 and v25.4.24 containers, 49 real-engine tests per image; PostgreSQL JDBC 42.7.15 needs a current patch release | Includes table rename, procedures, triggers (catalog reading on 25.4+), LIST/RANGE partition definitions, roles/users/memberships, object/routine privileges, server settings, SCD2 snapshots, row purge, database health check, index usage report and slow query report; `VACUUM` and column-level `GRANT` are unsupported. Later releases need separate qualification. See [verified scope and limits](../sqlapp-core-cockroach/README.md). |
| AlloyDB / AlloyDB Omni | `sqlapp-core-alloydb` | PostgreSQL engine 15, 16 and 17 | Official `google/alloydbomni` 15.17.0, 16.8.0 and 17.9.0 containers | Slow query reporting (`reportSlowQueries`), index maintenance, and recreating rules, roles, privileges and tablespaces are verified on all three containers. Managed Google Cloud AlloyDB is unverified; engines 14 and earlier and 18 and later are outside the baseline. See [usage and verification scope](../sqlapp-core-alloydb/README.md). |
| EDB Postgres Advanced Server | `sqlapp-core-edb-oracle` | EPAS 14–18 | Module tests; upstream PostgreSQL 14–18 controls; EPAS 14.18, 15.13, 16.9 and 17.5 containers for the features named here | Experimental PostgreSQL baseline for the Oracle-compatible product. Slow query reporting, index maintenance, and recreating rules, roles, privileges and tablespaces are verified on EPAS 14 to 17. EPAS 18, other features on EPAS and Oracle-specific objects unverified. See [scope](../sqlapp-core-edb-oracle/README.md). |
| Aurora PostgreSQL | `sqlapp-core-aurora-postgres` | PostgreSQL engine 14, 15, 16 and 17 | Upstream PostgreSQL compatibility matrix; no Aurora execution | Experimental; actual Aurora roles/extensions/service behavior remain unverified. See [scope and tests](../sqlapp-core-aurora-postgres/README.md). |
| Aurora MySQL | `sqlapp-core-aurora-mysql` | Aurora 3.x (MySQL 8.0) and 8.4 | Upstream MySQL 8.0.46 / 8.4.11 containers; no Aurora execution | Experimental; [scope and tests](../sqlapp-core-aurora-mysql/README.md). |
| OceanBase (MySQL mode) | `sqlapp-core-oceanbase-mysql` | OceanBase 4.2+ 4.x MySQL-mode tenants; 3.x, 5.x and Oracle mode rejected | OceanBase CE 4.3.5.6 (direct and through obproxy 4.3.5.0) and 4.2.5.5 single-observer containers, MySQL Connector/J and OceanBase Connector/J, 74 real-engine tests on 4.3.5 | Experimental; staging upsert, SCD2 snapshot, Transform (with execution control, structural rebuild and tree steps), materialized views, INVISIBLE columns, column groups and heap tables need 4.3+; sequences (with batch fetch and counter sync), roles/privileges, table storage options, partition maintenance (`ADD`/`DROP_PARTITION`), row purge and slow query report (`OB_SQL_AUDIT`) supported; multi-node and Enterprise unverified. See [scope and tests](../sqlapp-core-oceanbase-mysql/README.md). |
| TiDB | `sqlapp-core-tidb` | TiDB 7.5 LTS and later 7.x and 8.x; earlier releases and 9.x rejected | TiDB v8.5.4 and v7.5.6: unistore and PD/TiKV with two SQL nodes and TiFlash | Experimental; no stored programs, INVISIBLE columns or spatial types; FULLTEXT, HASH and DESC index keys rejected because TiDB ignores them; CHECK needs `tidb_enable_check_constraint`; sequence position not read; user creation/deletion, table rename, `checkDatabaseHealth` (7.5+; `HLT001`/`HLT002`, sequences reported indeterminate), `reportIndexUsage` (7.5+ redundant/duplicate; 8.0+ unused via `CLUSTER_TIDB_INDEX_USAGE`), direct partition expiry, row purge and Transform supported with documented safeguards (verified on v7.5.6 and v8.5.4); extended physical metadata is opt-in; detach/retirement and transactional staged replacement require `tidb.assumeWritesStopped=true` with external writes and DDL stopped; Cloud unverified. See [scope and tests](../sqlapp-core-tidb/README.md). |
| PostgreSQL | `sqlapp-core-postgres` | Explicit branches from 8.2 through 18 | PostgreSQL 14 and 18.4 test images; slow query reporting verified on PostgreSQL 10 to 14, 16, 17 and 18.4 | Historical branches are preserved, but current containers do not rerun every major release. Slow query reporting (`reportSlowQueries`) requires 10+ and is not inherited by derived PostgreSQL dialects; AlloyDB and EDB Postgres Advanced Server 14 to 17 enable it. The health check (`checkDatabaseHealth`) has the same range and is verified on 10, 11, 16 and 18.4. The index usage report (`reportIndexUsage`) has the same range and is verified on 10, 11, 16 and 18.4. |
| SAP HANA | `sqlapp-core-saphana` | Platform and HANA Cloud split | SAP HANA Express 2.0 (`2.00.088`) image | HANA Cloud vector-index and fuzzy-search catalog behavior requires a HANA Cloud tenant. Slow query reporting (`reportSlowQueries`) is verified on the 2.0 image and is not enabled for HANA Cloud. |
| Google Cloud Spanner | `sqlapp-core-spanner` | Generic Cloud Spanner resolver | Cloud Spanner emulator | Search/vector index, locality/storage, and some service-only metadata require a real service environment. |
| Google BigQuery | `sqlapp-core-bigquery` | Generic GoogleSQL BigQuery resolver | Opt-in `:sqlapp-core-bigquery:integrationTest` on Google Cloud BigQuery (`asia-northeast1`, JDBC 1.13.1, 2027-01-02): dialect resolution, table/view/materialized-view/ALTER DDL, PK/FK `NOT ENFORCED`, partitioning/clustering (`PARTITION BY` DDL extraction and `INFORMATION_SCHEMA.PARTITIONS` batch read), `ARRAY`/`JSON`, `INFORMATION_SCHEMA` table/view/materialized-view/routine/parameter metadata round trips, table options, snapshot and function DDL, Transform (`TABLE`/`VIEW` materialization and incremental `MERGE`), atomic table publication (`CREATE TABLE ... LIKE` / `CREATE OR REPLACE TABLE ... CLONE`), slow query reporting (`INFORMATION_SCHEMA.JOBS_BY_PROJECT`), and with `SQLAPP_BIGQUERY_ALLOW_DML=true` bulk insert of every scalar type, bulk upsert, SCD2 snapshots in a session and partition removal | Sandbox mode restricts DML (`UPDATE`/`DELETE`/`MERGE`) and table retention; `CREATE TEMP TABLE`, `MERGE` SQL generation, `GRANT`/`REVOKE` DCL, bulk insert of `ARRAY`/`STRUCT` and `BigQuerySqlSplitter` are unit-tested or untested on the service. See [scope](../sqlapp-core-bigquery/README.md). |
| SQLite | `sqlapp-core-sqlite` | Generic SQLite resolver | File/in-process tests with Xerial SQLite JDBC | Behavior depends on the bundled/native SQLite version in the selected driver. Transform VIEW/TABLE/INCREMENTAL requires 3.37+ (STRICT ANY) and is verified with 3.53.1; DDL, rows and lineage roll back together. See the [Transform guide](../sqlapp-core-sqlite/README.md#sqlapp-transform). |
| Microsoft SQL Server | `sqlapp-core-sqlserver` | 2000, 2005, 2008/R2, 2012, 2014, 2016/SP1, 2017, 2019, 2022, 2025 | SQL Server 2017, 2019, 2022, and 2025 test images; slow query reporting verified on SQL Server 2017, 2019, 2022 and 2025 | SQL Server 2025 resolves to SqlServer2025. Database role CREATE/DROP from 2005 and direct membership changes from 2012 are verified separately below. Transform VIEW/TABLE/INCREMENTAL supports 2016+ with optional rowstore/columnstore; native Transform verification: 2022 CU20 (16.0.4205.1). See [SQL Server models](gradle-plugin/migration-models.md#sql-server-models). Slow query reporting (`reportSlowQueries`, Query Store only) requires 2016+; Azure SQL Database and Azure SQL Managed Instance remain unverified against live services. The health check (`checkDatabaseHealth`) has the same range and is verified on 2017 and 2022. The index usage report (`reportIndexUsage`) has the same range and is verified on 2017 and 2022. |
| Sybase ASE | `sqlapp-core-sybase` | Generic Sybase resolver; 15.7 (adds `MERGE` and row purge) | SAP ASE 16 image (16.0 SP03) | Generated-key propagation for IDENTITY is intentionally rejected on the tested jTDS batch path. Row purge (`planMaintenance` / `applyMaintenance`) is enabled from 15.7 and verified only on 16.0 SP03 with jTDS 1.3.1. |
| Vertica | `sqlapp-core-vertica` | 7.2, 8.0, 9.0, 11.1.1, 12.0.4, 25.1 | Vertica CE 25.1.0-0 image (`vertica-jdbc:25.3.0-0`), including retention-based partition maintenance (`DROP_PARTITION` and `MOVE`) | Partition maintenance requires 25.1+ (`Vertica25_1`; older versions are `UNSUPPORTED`). Projection, segmentation, KSAFE, flex-table, and external-table work remains deferred. |


SQL Server linked-server metadata and guarded DROP are partial from 2005.
On 2027-01-01, `SqlServerLinkedServerDockerTest` passed on disposable 2017
(14.00.3580) and 2025 (17.00.5075) with Microsoft JDBC 14.1.1.0, covering one-query
metadata for nine registrations, multiple login mappings, XML, quoted names,
permissions, transaction refusal, local/missing protection, explicit mapping
deletion and concatenated batches. Only local instance catalogs were exercised;
no external database was contacted. CREATE/ALTER and credential replay remain
unsupported. Earlier SQL Server versions, 2019, 2022 and Managed Instance were
not run for this feature; Azure SQL Database explicitly disables DROP. See
[scope and permissions](../sqlapp-core-sqlserver/README.md#linked-server-metadata-and-removal).

SQL Server table-type CREATE/DROP is partial from 2008. On 2027-01-01,
`SqlServerTableTypeDockerTest` passed on disposable 2017 (14.00.3580) and 2025
(17.00.5075), with Microsoft JDBC 14.1.1.0. It verifies two-query full metadata
for 15 types, quoted names/filter reuse, XML/DDL recreation, Unicode/MAX,
numeric/FLOAT and fractional precision, identity/default behavior, privileges,
unsupported key/CHECK classification, dependency errors and rollback. Modeled
CREATE excludes indexes/keys, CHECKs, computed/memory-optimized types and alias/CLR
columns; explicit complete definition DDL can cover advanced cases. Earlier
versions, 2019, 2022 and Azure were not run for this feature. See
[scope and permissions](../sqlapp-core-sqlserver/README.md#table-types).

Azure SQL Database filegroup CREATE/DROP is a no-op with a skip comment. JDBC
EngineEdition 5 resolves to AzureSqlDatabase, retaining the 2022 capability
baseline. Schema XML records the Azure SQL Database product name with reported
version numbers and restores the dedicated dialect without a connection.
Old Microsoft SQL Server 12 snapshots remain ambiguous. EngineEdition 8 (Managed
Instance) retains regular SQL Server behavior. Mock-JDBC and SQL-generation tests
cover the distinction; no live Azure service was used. Metadata reading remains
enabled. See [the filegroup scope](../sqlapp-core-sqlserver/README.md#empty-filegroup-creation-and-deletion).

SQL Server empty ordinary filegroup CREATE/DROP supports 2005+ as partial
TableSpace support. On 2027-01-01, `SqlServerTableSpaceDockerTest` passed on
disposable 2017 (14.00.3580) and 2025 (17.00.5075) with Microsoft JDBC 14.1.1.0.
Coverage includes XML recreation, two-query full metadata for 22 groups, reader
reuse, default/read-only/file-presence flags, permissions, stale/nonempty drop
and explicit-transaction refusal. Physical file lifecycle and state changes
remain outside generation. SQL Server 2005–2016, 2019, 2022 and Azure services
were not run for this feature. See [scope](../sqlapp-core-sqlserver/README.md#empty-filegroup-creation-and-deletion).

SQL Server SQL database user CREATE/DROP supports 2005+ with existing-login
mapping or WITHOUT LOGIN and optional default schema. On 2027-01-01,
`SqlServerUserDockerTest` passed on disposable SQL Server 2017 (14.00.3580) and
2025 (17.00.5075), with Microsoft JDBC 14.1.1.0. It covers one-query metadata,
authentication classification, XML recreation, login mapping, quoted names,
privileges, invisible/orphaned logins, ownership refusal and rollback. Earlier
versions, 2019, 2022 and Azure services were not run for this feature. Contained,
Windows and external CREATE, server login provisioning and ALTER are outside
scope. See [scope and permissions](../sqlapp-core-sqlserver/README.md#database-user-creation-and-deletion).

SQL Server dynamic column masks support metadata/XML/CREATE and mask-only ALTER
from 2016. On 2027-01-01, `SqlServerColumnMaskDockerTest` passed on disposable
2017 (14.00.3580) and 2025 (17.00.5075) with Microsoft JDBC 14.1.1.0, covering
add/replace/drop, ALTER ANY MASK and UNMASK, Unicode/apostrophe padding, metadata,
XML recreation, rollback and preserved data. SQL Server 2016, 2019, 2022 and Azure
services were not run for this feature. Same-column structural changes and
temporal mask diffs are excluded. See [scope and limits](../sqlapp-core-sqlserver/README.md#dynamic-data-masking).

SQL Server index reorganization through `SqlType.OPTIMIZE` supports 2005 and later
for ordinary disk-based rowstore tables. On 2027-01-01,
`SqlServerOptimizeTableDockerTest` passed on disposable SQL Server 2017
(14.00.3580) and 2025 (17.00.5075), using Microsoft JDBC 14.1.1.0. It covers
ALL/selected indexes, LOB options, quoting, ALTER permission and native errors for
disabled/missing indexes and disallowed page locks, preserving rows. Earlier
versions, 2019, 2022 and Azure services were not run for this feature. Reorganization
is not undone by rollback and does not update statistics or compact heap data
pages. See [scope and limits](../sqlapp-core-sqlserver/README.md#index-reorganization).

SQL Server synonym CREATE/DROP and target replacement support 2005 and later.
On 2026-12-30, `SqlServerSynonymDockerTest` passed on disposable 2017 and 2025
containers, covering metadata recreation, quoted names, target changes,
missing CREATE permission, lost grants and rollback. SQL Server 2005–2016,
remote linked-server target access and Azure services were not run for this
feature. See the [synonym scope](../sqlapp-core-sqlserver/README.md#synonyms-sql-server-2005-and-later).

MariaDB FUNCTION/PROCEDURE privileges are read and generated from 10.0;
hostless roles require 10.0.5. On 2026-12-30,
`MariadbRoutinePrivilegeDockerTest` passed on disposable 10.0.38, 10.5.29,
11.4.14, 11.8.10 and 12.1.2 servers with Connector/J 4.0.0. It covers users,
roles, PUBLIC on 11.4+, grant options, GRANT/REVOKE and XML round trips,
missing permission and column-limited metadata access. The pre-role boundary
is unit-tested only. Package privileges fail explicitly. See the
[routine privilege scope](../sqlapp-core-mariadb/README.md#routine-privileges).

MariaDB direct role membership reading and GRANT/REVOKE support 10.0.5+;
default-role metadata and explicit restoration require 10.1.1+ (supply the
patch version when resolving 10.1 offline). On 2026-12-30,
`MariadbRoleMemberDockerTest` passed on 10.0.38, 10.1.48, 10.5.29, 11.4.14,
11.8.10 and 12.1.2 with Connector/J 4.0.0, including nested roles, admin
downgrades, default restoration, XML round trips and permission boundaries.
The exact introduction patches are unit-tested only. See the
[membership scope](../sqlapp-core-mariadb/README.md#role-memberships).

MariaDB table/view and column privilege reading and GRANT/REVOKE support 10.0+;
hostless roles require 10.0.5+. On 2026-12-30,
`MariadbTablePrivilegeDockerTest` passed on disposable 10.0.38, 10.1.48,
10.3.39, 10.5.29, 11.4.14, 11.8.10 and 12.1.2 with Connector/J 4.0.0.
Coverage includes users, anonymous accounts, roles, PUBLIC on 11.4+,
table-wide column grant options, standalone grant options, history deletion
on 10.3+, XML/revoke/regrant, quoting, schema/object/column filters and
column-limited metadata permissions. The pre-role query is unit-tested only.
See the [privilege scope](../sqlapp-core-mariadb/README.md#table-view-and-column-privileges).

MariaDB role CREATE/DROP now accompanies role metadata from 10.0.5.
On 2026-12-30, `MariadbRoleDockerTest` passed on disposable 10.0.38, 10.1.48,
10.5.29, 11.4.14, 11.8.10 and 12.1.2 with Connector/J 4.0.0. It covers
quoted hostless names, XML/deletion/recreation, membership/privilege replay,
creator admin edges, duplicate/missing roles, NO_BACKSLASH_ESCAPES and
permission boundaries. The exact introduction patch is unit-tested only.
See the [role lifecycle scope](../sqlapp-core-mariadb/README.md#role-creation-and-deletion).

MariaDB user metadata and CREATE/DROP support 10.0+ with explicit runtime
credentials for native-password provisioning. On 2026-12-30,
`MariadbUserDockerTest` passed on disposable 10.0.38, 10.1.48, 10.3.39,
10.5.29, 11.4.14, 11.8.10 and 12.1.2 with Connector/J 4.0.0. It covers
creation/login, host-qualified and anonymous accounts, role exclusion,
credential-free XML, deletion/recreation, membership/default/privilege replay,
quoting, SQL modes and permission boundaries. The pre-role catalog path is
unit-tested only. Authentication plugins/policies are not restored; see the
[user scope](../sqlapp-core-mariadb/README.md#user-creation-and-deletion).

MariaDB sequence batch fetch is enabled on the 10.3+ sequence branch through
the existing generator, at most 1,000 values per query. On 2026-12-30,
`MariadbSequenceBatchDockerTest` passed on disposable 10.3.39, 10.5.29,
11.4.14, 11.8.10 and 12.1.2 with Connector/J 4.0.0. It covers ordered actual
values, multi-query batches, positive/negative increments, CYCLE, exhaustion,
large values, rollback, missing objects, privileges and concurrent callers,
with recursion disabled. The early 10.3 boundary and numeric variants are
unit-tested only. No contiguous/gap-free range is promised; replicated or
failover deployments were not run. See the
[batch-fetch scope](../sqlapp-core-mariadb/README.md#sequence-batch-fetch).

MariaDB TABLE_REPLACE supports existing, same-schema permanent unpartitioned
InnoDB tables from 10.6.1, without foreign keys or triggers. On 2026-12-30,
`MariadbTablePublicationLifecycleDockerTest` passed on disposable 10.6.28,
11.4.14, 11.8.10 and 12.1.2 with Connector/J 4.0.0, including
lower_case_table_names=1 on 10.6.28 and rejection on 10.5.29. It covers
native cloning/exchange, identity/structure drift, dependencies, permissions,
temporary shadows, transactions, query counts, races and retained evidence.
The normal transfer command completes copy/verification/publication/cleanup
on 10.6/12.1 and preserves originals after an injected copy failure.
The exact introduction patch is unit-tested only; crashes, replication and
failover were not tested. Publication is per table, with externally coordinated
writes and DDL. See the [permissions and limits](../sqlapp-core-mariadb/README.md#verified-table-replacement).

MariaDB explicit index maintenance rebuilds permanent unpartitioned InnoDB tables
from 10.5, with no inferred per-index fragmentation. On 2026-12-30,
MariadbIndexMaintenanceDockerTest passed on local 10.5.29, 11.4.14, 11.8.10 and
12.1.2 with Connector/J 4.0.0, plus lower_case_table_names=1 on 10.5.29.
It verifies the ordinary plan/approved-apply path, preserved native definitions
and data, one operation per table, permissions, offline authorization, temporary
shadows, locks/timeouts, IDs and bounded catalog query counts. The exact 10.5.0
boundary is unit-tested only; crash, replication and failover are untested.
See [scope and external DDL coordination](gradle-plugin/index-maintenance.md#mariadb).

MariaDB package reading/recreation supports 10.3.5+ in Oracle mode and 11.4+
also in SQL/PSM mode. On 2026-12-30, MariadbPackageLifecycleDockerTest passed on
local 10.3.39, 10.5.29, 11.4.14, 11.8.10 and 12.1.2 with Connector/J 4.0.0,
including both modes on 11.4+, quoted Japanese names, XML/context restoration,
private initialization, specification/body replacement, grants, permissions and
set-based query counts. An additional 12.1.2 test covers native latin1 source
recreation through UTF-8 JDBC, transaction guards and collation mismatch.
The exact introduction patch is unit-tested only. DDL is nontransactional;
crash, replication and failover were not tested. Existing MySQL 5.7/8.4 context
recreation regression tests also passed. See the
[package entry point and replay limits](../sqlapp-core-mariadb/README.md#packages-and-package-bodies).

### SQL Server alias type verification

SQL Server 2005+ reads ordinary scalar aliases as Domain and generates native
CREATE TYPE FROM and DROP TYPE from the shared model. Numeric precision/scale,
Unicode lengths, MAX, nullability and 2008+ fractional precision survive XML.
Native base names preserve legacy LOB identity. The joined reader uses 2005
catalog columns, excludes system/CLR/table types and does not query per alias.
Legacy DEFAULT/RULE presence remains visible and prevents automatic recreation.
Character collation is checked against the connected database in the generated
CREATE operation. Consumers can explicitly bind columns with Column.setDomain;
existing column metadata readers do not gain automatic alias binding here.

Create requires CREATE TYPE in the database and ALTER on the schema. Drop needs
CONTROL on the type or ALTER on the schema, and dependent columns prevent native
deletion. REFERENCES grants and explicit owner overrides require separate DDL.
Generation does not execute SQL or change the caller's database, autocommit or
transaction. ALTER/replacement, CLR/table type lifecycle and automatic dependency
removal are excluded. SQL Server 2000, dependencies and shared formats are
unchanged. Reread corrected metadata/fingerprints; see [upgrade notes](upgrading.md#sql-server-alias-types)
and [scope and usage](../sqlapp-core-sqlserver/README.md#alias-data-types).

On 2027-01-01, SqlServerAliasTypesDockerTest passed three cases on owned
SQL Server 2017 (JDBC-reported 14.00.3580), 2025 (17.00.5075) and a case-sensitive
2025 database, with JDBC 14.1.1.0. Each case read and XML-recreated 32 native alias
definitions, comparing base type, byte length, precision, scale, nullability and
collation. Coverage includes numeric, Unicode, MAX, binary, legacy LOB and temporal
bases (including zero fractional precision), quoted names and literal dots,
one-query reading and bound schema/name filters, DEFAULT/RULE rejection,
shared-model column use with an insert, native dependency refusal, collation
mismatch without creation, minimal/missing permissions and caller rollback.
Only disposable Linux containers bound to loopback were used, without reuse or
external/production DB access. SQL Server 2005–2016, 2019, 2022, native Windows,
CLR and Azure were not run for this feature; version boundaries are unit-tested.

### SQL Server statistics verification

SQL Server 2005+ implements table-level `SqlType.ANALYZE` as a quoted
`UPDATE STATISTICS` statement with server-default sampling. Optional SQL Server
factory settings select existing statistics/index names and FULLSCAN, SAMPLE
PERCENT/ROWS or RESAMPLE. Percentages use integers from 0 to 100; row counts
use nonnegative 64-bit integers. Selected names produce one SqlOperation each, in order;
the caller handles group execution and any partial failure. Sampling values are
validated, and one mode prevents conflicting options. Sampled row counts are
approximate; RESAMPLE can scan all rows. SQL generation does not execute SQL,
change the Table model or manage the caller's transaction. The caller selects
the connected database; catalogName is not emitted. ALTER permission on the table
is required, and native errors propagate, including missing named statistics.
Indexed views, partition options, MAXDOP, persistent sampling and automatic
scheduling remain outside this entry point. SQL Server 2000, shared APIs/formats
and version resolution are unchanged. See [scope and usage](../sqlapp-core-sqlserver/README.md#table-statistics)
and [Microsoft's specification](https://learn.microsoft.com/en-us/sql/t-sql/statements/update-statistics-transact-sql).

On 2027-01-01, SqlServerAnalyzeTableDockerTest passed the three basic cases on owned
SQL Server 2017 (JDBC-reported 14.00.3580), 2025 (17.00.5075) and a case-sensitive
2025 database, using JDBC 14.1.1.0. With automatic statistics updates disabled,
generated SQL refreshed both index and column statistics: row counts advanced
and modification counters reset. Tests covered quoted Unicode names, isolation
from a same-named table in another schema, insufficient permissions and explicit
ALTER grants, unchanged model, autocommit and current database. Only disposable
Linux containers bound to loopback were used, without reuse or external/production
DB access. SQL Server 2005–2016, 2019, 2022, native Windows and Azure services
were not run for this feature; the version boundary is unit-tested.

The same run also passed three optional-setting cases on those versions (six
cases in total): selected statistics changed while unselected ones stayed stale,
multiple selected names ran in order, FULLSCAN and RESAMPLE read every row after
a full-scan history, and SAMPLE PERCENT/ROWS produced sampled statistics. A
missing statistic name raised a native error. With 50,100 rows, requested 20
percent and 5,000 rows both sampled 19,453 rows on 2017 and 19,662 on 2025,
confirming that the requested sample is not a strict row limit. An initial trial
with 20.5 percent failed native syntax on both versions; the public API now uses
integer percentages and rejects out-of-range values before SQL generation.

### SQL Server routine permission verification

SQL Server 2005+ reads explicit T-SQL procedure/scalar/inline/multistatement-function
permissions into RoutinePrivilege in one joined query. Those rows no longer also
appear as ObjectPrivilege. The common permission generator and connection API
support GRANT/DENY/REVOKE, original grantors, grantability, explicit CASCADE, target
kind validation and caller-owned transactions. Native metadata visibility applies;
create principals/routines and grantors' rights before replay. CLR/extended routine
kinds, table-valued-function column exceptions, newer permission names and
automatic grant-chain planning remain outside generation. SQL Server 2000 and
shared XML/YAML formats are unchanged. See [scope and supported permissions](../sqlapp-core-sqlserver/README.md#routine-permissions).

Disposable Docker verification on 2026-12-31 passed three new routine cases on
SQL Server 2017 (JDBC-reported 14.00.3580), 2025 (17.00.5075) and a case-sensitive
2025 database, with JDBC 14.1.1.0. It verified procedure execution, scalar and both
table-function forms, GRANT/DENY/REVOKE, role recipients, grantors/grant options,
delegation and explicit CASCADE, one-query reading, schema/name filters, no
ObjectPrivilege duplicates, XML replay after routine recreation, minimal/missing
privileges, wrong scope/database rejection and caller rollback. The three existing
table/column permission cases also passed. Only owned disposable Linux containers
bound to loopback were used, without reuse or external/production DB access.
SQL Server 2005–2016, 2019, 2022, native Windows servers, CLR routines and Azure
services were not run for this feature.

### SQL Server object and column permission verification

SQL Server 2005+ reads explicit object/column permissions separately and generates
the documented table/view permissions with GRANT, DENY and REVOKE, including
column exceptions, grantability and the original grantor. Source OBJECT_TYPE is
retained; unsupported object kinds/names and invisible grantors require explicit
handling. Each reader uses one query with corrected filters. The execution API
checks current DB/target kind, preserves transactions and never implies CASCADE.
Metadata visibility is native; fixed-role and inherited permissions are not
expanded. Replay grantor rights first and object permissions before columns.
SQL Server 2000 and shared XML/YAML formats are unchanged. See [supported names,
privileges and limits](../sqlapp-core-sqlserver/README.md#table-view-and-column-permissions).

Disposable Docker verification on 2026-12-31 passed three cases on SQL Server
2017 (JDBC-reported 14.00.3580), 2025 (17.00.5075) and a case-sensitive 2025
database with JDBC 14.1.1.0. It covered table/view and column states, column
REVOKE exceptions, table DENY with a column GRANT, grantors and grant options,
delegated grant chains, explicit CASCADE, one-query reader counts, schema/name
filters, quoted Unicode names, restricted accounts, XML replay after object
recreation and caller rollback. Tests used owned disposable Linux containers
bound to loopback, without reuse or external/production DB access. SQL Server
2005–2016, 2019, 2022, native Windows servers and Azure services were not run
for this feature.

### SQL Server role membership verification

SQL Server 2012+ reads and generates direct user/role memberships using
ALTER ROLE ADD/DROP MEMBER. The reader retains its single joined query and native
metadata visibility; the connection API preserves transactions and checks the
current database. Only the requested edge changes. Fixed-role targets follow
native permissions, public membership is implicit, and ADMIN/default-role flags
and arbitrary membership specifics are rejected. Principals must already exist;
server-role edges, permission grants and automatic full-set reconciliation are
outside scope. SQL Server 2000–2008/R2 retains its earlier read-only membership
path. See [usage, permissions and limits](../sqlapp-core-sqlserver/README.md#database-role-membership).

Disposable Docker verification on 2026-12-31 passed all three membership cases
on SQL Server 2017 (JDBC-reported 14.00.3580), 2025 (17.00.5075) and a case-sensitive
2025 database, using JDBC 14.1.1.0. It covered user/nested-role edges, effective
permission inheritance, XML recreation of roles then memberships, one-query
metadata/filtering, direct-permission and unrelated-edge preservation, minimal
ALTER-role permission and fixed-role restrictions, invalid/circular/missing
principals, wrong-database rejection and caller rollback of add/remove. Only
owned disposable Linux containers bound to loopback were used, with no reuse or
external/production database access. SQL Server 2012–2016, 2019, 2022, native
Windows servers and Azure services were not run for this feature.

### SQL Server database role verification

Ordinary user-defined database roles support metadata and object-level CREATE/DROP
from SQL Server 2005. Owner names survive XML; source principal IDs are not reused.
The SqlServerRoles API checks the target database and preserves caller-owned
transactions. Native metadata visibility and CREATE ROLE, owner-authorization and
DROP permissions apply. Fixed database roles/public are protected, application
roles remain readable but their lifecycle and server roles are excluded. Role
memberships, grants, alterations and extended properties are separate. SQL Server
2000 retains its earlier behavior; no shared XML/YAML format or resolver change
is made. See [scope and permissions](../sqlapp-core-sqlserver/README.md#database-role-creation-and-deletion).

Disposable Docker verification on 2026-12-31 passed all three cases on SQL
Server 2017 (JDBC-reported 14.00.3580) and 2025 (17.00.5075), using resolved JDBC
14.1.1.0 from the 14.1.1.jre11-preview dependency. Coverage includes owner/XML
recreation, Unicode/bracket/dot identifiers, a case-sensitive 2025 database,
one-query metadata, restricted and minimally privileged accounts, refusal to drop
roles with members or owned securables, fixed/application-role protection,
wrong-database rejection and caller rollback of CREATE and DROP. Tests used owned,
disposable Linux containers bound to loopback with no reuse; no external or
production database was accessed. SQL Server 2005–2016, 2019, 2022, native Windows
servers and Azure services were not executed for this feature.

### MySQL general tablespace verification

General InnoDB tablespaces are supported from 5.7.6, encryption from 8.0.13,
and growth increments from 8.0.23. The 8.0.3 catalog rename and those feature
boundaries have resolver/SQL tests, including numeric TINYINT(1) variants.
Metadata joins spaces and datafiles in one query and retains case-sensitive
names and physical options through XML. It requires PROCESS; object-level
CREATE/DROP requires CREATE TABLESPACE. Encryption additionally needs a configured
keyring and applicable encryption privileges. See [usage and replay limits](../sqlapp-core-mysql/README.md#general-innodb-tablespaces).
System/dictionary/Undo/temporary/file-per-table spaces and table placement are
outside this extension. Source and target InnoDB page sizes must match.
Aurora MySQL, MariaDB, TiDB and OceanBase do not inherit this implementation.

Disposable Docker verification on 2026-12-31 passed with Connector/J 26.10.0
on MySQL 5.7.44, 8.0.11, 8.0.46, 8.4.13 and 9.7.4. Eight cases covered
ordinary/compressed spaces, both SQL escape modes, case-sensitive names with
lower_case_table_names=1 on 8.4, XML recreation, one metadata query, missing
privileges, duplicate/missing/nonempty spaces, transaction/encoding/page-size
guards, 8.0 encryption replay with an owned test keyring, and 5.6.51 staying
unsupported. All servers were disposable Linux containers with 16 KiB InnoDB
pages. 5.7.6, 8.0.0–8.0.3, 8.0.13 and 8.0.23 themselves, other native page sizes,
Windows servers and encrypted spaces on 8.4/9 were not run. No external or
production database was accessed.

### MySQL user provisioning verification

On 2026-12-31, owned disposable containers verified account CREATE/DROP on
MySQL 5.6.51, 5.7.44, 8.0.46, 8.4.13 and 9.7.4 with Connector/J 26.10.0.
The 5.6.4 boundary is resolver/unit coverage, not an exact-version container.
Coverage includes host-qualified and anonymous accounts, Unicode/quotes/backslashes,
SQL-mode-dependent password escaping, login and wrong-password failures, metadata/XML
without credentials, duplicate/missing accounts and denied account-management privileges.
MySQL 5.x used mysql_native_password and 8.x/9.x caching_sha2_password as configured
by those images; the generator does not select a plugin. External authentication,
production databases and derived-product provisioning were not exercised.
See [permissions and limits](../sqlapp-core-mysql/README.md#user-creation-and-deletion).

### MySQL index maintenance verification

MySQL 5.7+ now supports explicit whole-table InnoDB REBUILD through the existing
maintenance plan/apply workflow. On 2026-12-31, disposable local containers passed
on 5.7.44, 8.0.46, 8.4.13 and 9.7.4 with Connector/J 26.10.0, including
lower_case_table_names=1 on 5.7.44 and 8.4.13. The 5.7.0 boundary is unit-tested.
Online requests do not fall back to stronger locks; offline work requires explicit
permission. Only permanent, unpartitioned InnoDB tables with supported identifier
encodings are eligible. Required permissions, implicit commits, optimistic identity
checks and unsupported compressed name encodings are documented in the
[MySQL maintenance scope](gradle-plugin/index-maintenance.md#mysql). MariaDB retains
its own implementation; Aurora MySQL, TiDB and OceanBase are not enabled.
No external database, crash, replication or failover was tested.

### MySQL verified publication

MySQL TABLE_REPLACE is available from 8.0.3 through the existing JDBC_DIRECT
review/copy/verify/publication journal. On 2026-12-31, disposable containers
verified 8.0.11, 8.0.46, 8.4.13 and 9.7.4 with Connector/J 26.10.0, plus
lower_case_table_names=1 on 8.4.13 and rejection on 5.7.44. 8.0.3 itself is
resolver/unit coverage only. End-to-end transfer, copy-failure retention and
lost publication acknowledgments with retained UNCERTAIN journal/IDs passed
on 8.0.11, 8.0.46 and 9.7.4. Per-table publication/cleanup, identity drift,
external-DDL uncertainty, busy/metadata locks, direct metadata grants, CHECK/FK/
trigger and temporary-shadow rejection, manual/XA transactions, and session
context restoration were checked. Native transaction status requires Connector/J
unwrapping; Performance Schema transaction monitoring is not used. Publication
is per table and still needs external writer/DDL coordination. Crash, replication,
failover and managed derived products were not exercised. See
[permissions, names and recovery limits](../sqlapp-core-mysql/README.md#verified-table-replacement).

## YSQL completion scope

The ordinary relational metadata/recreation and COPY/UPSERT migration scope is
implemented and verified on the two fixed YSQL 11/15 baselines. Use the
[consolidated YSQL guide](../sqlapp-core-yugabyte/README.md) for a minimal Java
entry point, a version-specific behavior table, transaction ownership and limits;
use the [integration guide](../sqlapp-core-dialect-test/README.md#yugabytedb-ysql-compatibility)
for reproducible engine-specific commands.

The latest full implementation run passed 2,738 ordinary tests (one optional
external YSQL skip), 62 cases on each YSQL baseline and Yugabyte assembly.
The [whole-schema acceptance record](compatibility-history.md#whole-schema-and-data-acceptance-on-ysql)
contains its exact command and checks. The sections below retain historical
batch evidence; their older counts do not replace this final scope.
The subsequent documentation consolidation passed the offline checker (654 local
links and 59 reachable pages), its four unit tests, and 11 additional local links
in the two module READMEs. The YSQL README Java example compiled with Java 21
against the existing core/PostgreSQL/Yugabyte classes. Unchanged database tests
were not repeated; no production or external database was accessed.

This completion claim excludes YCQL, arbitrary cyclic dependency reconstruction,
automatic owner/ACL replay, sequence live-position migration, multi-node failover and performance qualification. Placement metadata/CREATE
was added subsequently; see [its scope](compatibility-history.md#ysql-placement-metadata-and-create-ddl). Those
would require separately scoped work and evidence. It does not mean every
PostgreSQL feature or every YugabyteDB release is supported.

## JDBC versions in the current verification build

These are test or implementation dependencies in the current checkout. They
are not a declaration that applications must use exactly these versions.

| Database | JDBC dependency used by current build/test configuration |
|---|---|
| ClickHouse | `com.clickhouse:clickhouse-jdbc:0.9.8:all` for opt-in integration tests only; applications supply their driver |
| Databricks | `com.databricks:databricks-jdbc:3.3.3` for opt-in integration tests only; applications supply their driver |
| DuckDB | `org.duckdb:duckdb_jdbc:2.0.0.1` |
| Firebird | Jaybird `6.0.5` in dialect integration tests; dialect artifact currently uses `5.0.6.java11` |
| HSQLDB | `org.hsqldb:hsqldb:2.7.4` |
| Informix | `com.ibm.informix:jdbc:15.0.1.2` |
| Db2 | `com.ibm.db2:jcc:12.1.4.0` |
| MariaDB | `org.mariadb.jdbc:mariadb-java-client:3.5.9` |
| MySQL | `com.mysql:mysql-connector-j:9.7.0` |
| Oracle | `com.oracle.database.jdbc:ojdbc11:23.26.2.0.0` |
| PostgreSQL | `org.postgresql:postgresql:42.7.11` |
| SAP HANA | `com.sap.cloud.db.jdbc:ngdbc:2.29.7` |
| Cloud Spanner | `com.google.cloud:google-cloud-spanner-jdbc:2.41.0` |
| Google BigQuery | `com.google.cloud:google-cloud-bigquery-jdbc:1.13.1` |
| SQLite | `org.xerial:sqlite-jdbc:3.53.1.0` |
| SQL Server | Integration tests declare Microsoft JDBC `13.4.0.jre11`; role verification resolves `14.1.1.jre11-preview` from the dialect dependency |
| Sybase ASE | jTDS `1.3.1` in integration tests |
| Vertica | `com.vertica.jdbc:vertica-jdbc:25.3.0-0` |

Drivers absent from this table must be supplied from the database vendor or an
appropriate compatible distribution. See
[Published artifacts and dependency selection](artifacts.md) for dependency
scope guidance.

## Feature-specific compatibility

The database matrix does not mean that every sqlapp feature has the same
coverage. Consult these focused references before using advanced operations:

- [Bulk insert and migration provider matrix](data/bulk-insert.md)
- [Dialect enhancement verification and limitations](development/dialect-enhancement-continuation.md)
- [Schema viewpoints](schema/viewpoints.md)
- [Gradle plugin task guide](gradle-plugin/README.md)

Generated-key handling, set-based migration, metadata catalogs, temporary
tables, UPSERT syntax, and lease storage each have narrower compatibility
boundaries than basic dialect resolution.

## Release verification expectations

For each published release:

1. Run unit tests for every changed dialect module.
2. Run the real-engine integration suites for changed databases when the
   required environment is available.
3. Record every tested server image and JDBC driver in the release notes.
4. Identify configured suites that were not run.
5. Do not broaden a supported-version claim solely because a newer server
   falls back to the latest known dialect.

Production users should validate metadata export and generated DDL against a
non-production instance matching the exact server and JDBC driver versions
used in production.

## Symfoware transition

The legacy `sqlapp-core-symfoware` artifact and public Java packages have been
removed. Native-interface databases are no longer supported. This is a breaking
change for consumers of the old artifact or classes.

Symfoware Server (Postgres) uses `sqlapp-core-postgres` through a compatible JDBC
connection reporting `PostgreSQL` and the actual PostgreSQL engine major/minor
version in `DatabaseMetaData`. It reuses PostgreSQL resolution, metadata readers
and SQL factories. Do not substitute the Symfoware product release (V12.x, etc.)
for the PostgreSQL engine version. Bare `Symfoware` is not a PostgreSQL alias,
because it cannot safely distinguish Native and Postgres interfaces.

Vendor driver identification, extensions, permissions, schema recreatability and
migration operations remain unverified against Symfoware. No real Symfoware
server was used for this transition. Verify the target server/driver combination
before use; PostgreSQL unit tests do not establish vendor compatibility.

## Removed Derby dialect

`sqlapp-core-derby`, including its public Java packages, is no longer built or
published. This is a breaking change for applications using that artifact or
its classes. Derby is no longer a supported source or target, including as a
migration source. Use an earlier sqlapp release if Derby is required.

HiRDB was removed in the same change and has since returned as the experimental
`sqlapp-core-hirdb` module for HiRDB Version 10 only. Local HiRDB 10-00 /
Type4 JDBC 10-00 verification includes Transform VIEW/TABLE/INCREMENTAL; see the matrix above and the
[HiRDB dialect](../sqlapp-core-hirdb/README.md) page.

The general resolver fallback for unknown products is unchanged. Receiving a
generic dialect does not establish support for a removed database. Do not use
that fallback to generate or execute database-specific migration SQL.

## Change history

Dated implementation and verification records are kept in [Compatibility and database verification history](compatibility-history.md).
Each entry describes the state when it was recorded; later entries can
supersede earlier ones.

SQL Server staged row replacement is available from 2005. Disposable SQL Server
2017 and 2025 passed SqlServerAtomicTableReplacementDockerTest on 2027-01-01,
covering empty-table writer exclusion, transactional rollback, RLS/temporal/indexed
view rejection and related-table JDBC_BATCH/native bulk replacement including
constraint-failure rollback. Older versions, 2019, 2022 and Managed Instance
were not run; Azure SQL Database is not enabled. See the
[scope and privileges](../sqlapp-core-sqlserver/README.md#sql-server-staged-row-replacement).
