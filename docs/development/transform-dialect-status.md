# Transform dialect support status

[Development index](README.md) · [sqlapp Transform specification](sqlapp-transform-spec.md) · [Migration models guide](../gradle-plugin/migration-models.md)

Status snapshot as of 2026-12-26.

This document summarizes `MigrationModelExecutorProvider` coverage across all 33 sqlapp dialect modules, implementation patterns, capability gaps in existing executors, and enhancement priorities for upcoming iterations.

SPI references:
- `sqlapp-core/src/main/java/dev/sqlapp/jdbc/transform/MigrationModelExecutorProvider.java`
- `sqlapp-core/src/main/java/dev/sqlapp/jdbc/transform/MigrationModelExecutor.java`
- `sqlapp-core/src/main/java/dev/sqlapp/jdbc/transform/MigrationModelExecutorResolver.java`

## Summary {#summary}

- **Supported: 28 / 33 dialects** (all 28 support `VIEW`, `TABLE`, and `INCREMENTAL`, with dialect-specific restrictions)
  - **Transactional run (`supportsTransactions() = true`)**: 13 dialects (`PostgreSQL`, `Aurora PostgreSQL`, `AlloyDB`, `YugabyteDB`, `CockroachDB`, `EDB Postgres Advanced Server`, `openGauss`, `SQL Server`, `Db2 (LUW)`, `SAP HANA`, `Informix`, `DuckDB`, `SQLite`)
  - **Auto-commit / per-model publication (`supportsTransactions() = false`)**: 15 dialects (`Oracle`, `MySQL`, `Aurora MySQL`, `OceanBase MySQL`, `TiDB`, `MariaDB`, `ClickHouse`, `Databricks`, `H2`, `HSQLDB`, `Firebird`, `Vertica`, `SAP ASE`, `Cloud Spanner`, `HiRDB`)
- **Not yet supported: 5 / 33 dialects**, none of which has a Docker test harness (mainframe, legacy, or embedded)
- **Strict resolution**: Every provider checks both `dialect instanceof ...` and `dialect.getProductName()`, so derived dialects (for example `sqlapp-core-edb-oracle`) are never accidentally resolved by a parent provider.

## Supported dialects (28) {#supported-dialects}

### Provider gates and base architecture {#provider-gates-and-base-architecture}

| Dialect | Module | Provider gate (`supports`) | Runtime version / session gate | Base executor | Transactional | Ownership / state tracking | Tests |
|---|---|---|---|---|---|---|---|
| **PostgreSQL** | `sqlapp-core-postgres` | `Postgres100` && `"PostgreSQL"` | major >= 10 | `AbstractMigrationModelExecutor` | Yes | `COMMENT ON` (`pg_description`) | `src/test` + `dockerTest` |
| **Aurora PostgreSQL** | `sqlapp-core-aurora-postgres` | `AuroraPostgres14..17` && `"Aurora PostgreSQL"` | major >= 10 + writer check | `PostgresMigrationModelExecutor` | Yes | `COMMENT ON` (product prefix) | `src/test` + `dockerTest` |
| **AlloyDB** | `sqlapp-core-alloydb` | `AlloyDB15..17` && `"AlloyDB"` | major >= 10 + writer check | `PostgresMigrationModelExecutor` | Yes | `COMMENT ON` (product prefix) | `src/test` + `dockerTest` |
| **YugabyteDB** | `sqlapp-core-yugabyte` | `Yugabyte15` && `"YugabyteDB"` | PG15 + transactional DDL & advisory locks enabled | `PostgresMigrationModelExecutor` | Yes | `COMMENT ON` (product prefix) | `src/test` + `dockerTest` |
| **CockroachDB** | `sqlapp-core-cockroach` | `CockroachDB` && `"CockroachDB"` | `SERIALIZABLE` + `autocommit_before_ddl=off` | `PostgresMigrationModelExecutor` | Yes | TABLE: `COMMENT ON` / VIEW: `_sqlapp_transform_views` | `src/test` + `dockerTest` |
| **EDB Postgres Advanced Server** | `sqlapp-core-edb-oracle` | `EdbOracle` && `"EDB Postgres Advanced Server"` | EPAS 14–18 + PgJDBC + `edb_stmt_level_tx=off` | `PostgresMigrationModelExecutor` | Yes | `COMMENT ON` (product prefix) | `src/test` + `dockerTest` (upstream PostgreSQL control) |
| **openGauss** | `sqlapp-core-opengauss` | `OpenGauss` (`PG`, `A`, `B` and `C` compatibility) | openGauss 5.0+ (`PG`, `A` and `C` databases); 7.0 `B` databases with `dolphin` | `PostgresMigrationModelExecutor` | Yes | `COMMENT ON` (product prefix) | `src/test` + `dockerTest` (5.0.0 / 7.0.0-RC3) |
| **SQL Server** | `sqlapp-core-sqlserver` | `SqlServer2000` && `"Microsoft SQL Server"` | major >= 13 (SQL Server 2016+) | `AbstractMigrationModelExecutor` | Yes | Extended Property | `src/test` (integration) |
| **Db2 (LUW)** | `sqlapp-core-db2` | `Db2_1150` && `"DB2"` | 11.5+ + user temporary table space | `AbstractMigrationModelExecutor` | Yes | `COMMENT ON` (hashed identity) + `SQLAPP_TRANSFORM_LOCK` rows | `src/test` + `dockerTest` |
| **SAP HANA** | `sqlapp-core-saphana` | `SapHana` (not `SapHanaCloud`) && `"SAP HANA"` | HANA 2.0 (major 2); DDL auto-commit turned off for the run | `AbstractMigrationModelExecutor` | Yes | Table/view comment (hashed identity) + `SQLAPP_TRANSFORM_LOCK` rows | `src/test` + `dockerTest` |
| **Informix** | `sqlapp-core-informix` | `Informix` && `"Informix Dynamic Server"` | 12.10+ + logged non-ANSI database + `DELIMIDENT=Y` | `AbstractMigrationModelExecutor` | Yes | `SQLAPP_TRANSFORM_STATE` rows (name + `tabid`, also run locks) | `src/test` + `dockerTest` (12.10 / 14.10 / 15.0) |
| **Oracle** | `sqlapp-core-oracle` | `Oracle` && `"Oracle"` (`create` requires `Oracle12c`) | 12.2+ | `AbstractMigrationModelExecutor` | No | `COMMENT ON` + `SQLAPP_TRANSFORM_STATE` | `src/test` (unit + integration) |
| **MySQL** | `sqlapp-core-mysql` | `MySql8019` && `"MySQL"` | 8.0.19+ | `AbstractMySqlFamilyMigrationModelExecutor` | No | `_sqlapp_transform_state` | `src/test` + `dockerTest` |
| **Aurora MySQL** | `sqlapp-core-aurora-mysql` | `AuroraMySql80/84` && `"Aurora MySQL"` | `innodb_read_only=0` (writer) | `AbstractMySqlFamilyMigrationModelExecutor` | No | `_sqlapp_transform_state` | `src/test` + `dockerTest` |
| **OceanBase MySQL** | `sqlapp-core-oceanbase-mysql` | `OceanBaseMySql43` && `"OceanBase MySQL"` | OceanBase 4.3+ MySQL mode (4.2 has no temporary tables); strict modes set by the session (the tenant default lacks them) | `AbstractMySqlFamilyMigrationModelExecutor` | No | `_sqlapp_transform_state` | `src/test` + `dockerTest` (MySQL Connector/J and OceanBase Connector/J) |
| **TiDB** | `sqlapp-core-tidb` | `TiDb75` && `"TiDB"` | TiDB 7.5+ in 7.x/8.x; side-effect-free models; explicit temporary stages | `AbstractMySqlFamilyMigrationModelExecutor` | No | `_sqlapp_transform_state` | `src/test` + `tidbCompatibilityTest` |
| **MariaDB** | `sqlapp-core-mariadb` | `Mariadb10_50` && `"MariaDB"` | 10.5+ + non-`ORACLE` / non-`EMPTY_STRING_IS_NULL` modes | `AbstractMySqlFamilyMigrationModelExecutor` | No | `_sqlapp_transform_state` | `src/test` + `dockerTest` |
| **DuckDB** | `sqlapp-core-duckdb` | `DuckDb` | None | `AbstractMigrationModelExecutor` | Yes | Table comment (`duckdb_tables()`) | `src/test` (real DB) |
| **ClickHouse** | `sqlapp-core-clickhouse` | `ClickHouse` | `Atomic` database required (24.8+ documented) | `AbstractMigrationModelExecutor` | No | DDL comment / Atomic stage swap | `src/test` + `dockerTest` |
| **SQLite** | `sqlapp-core-sqlite` | `Sqlite` && `"SQLite"` | 3.37+ (`STRICT ANY` required) | `AbstractMigrationModelExecutor` | Yes | `main._sqlapp_transform_state` | `src/test` (real DB) |
| **H2** | `sqlapp-core-h2` | `H2_200` && `"H2"` | 2.x + `CASE_INSENSITIVE_IDENTIFIERS=false` | `AbstractMigrationModelExecutor` | No | `_sqlapp_transform_state` | `src/test` (real DB) |
| **HSQLDB** | `sqlapp-core-hsql` | `Hsql2_4_0` && `"HSQL"` | 2.7+ + `SQL_TEXT` / `ignore_case=false` | `AbstractMigrationModelExecutor` | No | `_sqlapp_transform_state` | `src/test` (real DB) |
| **Firebird** | `sqlapp-core-firebird` | `Firebird30` && `"Firebird"` | 3.0+ + UTF8 default character set + auto-commit | `AbstractMigrationModelExecutor` | No | Relation comment + `SQLAPP_TRANSFORM_STATE` | `src/test` + `dockerTest` (3.0 / 4.0 / 5.0) |
| **Vertica** | `sqlapp-core-vertica` | `Vertica25_1` && `"Vertica"` | 25.1+ + auto-commit + current schema | `AbstractMigrationModelExecutor` | No | Relation comment + `SQLAPP_TRANSFORM_STATE` per schema | `src/test` + `dockerTest` (25.1) |
| **SAP ASE** | `sqlapp-core-sybase` | `Sybase` && `"Adaptive Server Enterprise"` | `@@version_number` >= 16000 (16.0+) + auto-commit + user database | `AbstractMigrationModelExecutor` | No | `SQLAPP_TRANSFORM_STATE` rows (name + `sysobjects.id` + kind) | `src/test` + `dockerTest` (16.0 SP03) |
| **Cloud Spanner** | `sqlapp-core-spanner` | `Spanner` && `"Cloud Spanner"` | GoogleSQL database + auto-commit + default schema | `AbstractMigrationModelExecutor` | No | `SQLAPP_TRANSFORM_STATE` rows + hidden token column on tables | `src/test` + `dockerTest` (emulator) |
| **Databricks** | `sqlapp-core-databricks` | `Databricks13_3` && `"Databricks"` | Runtime 13.3+ or SQL warehouse + auto-commit + Unity Catalog Delta tables | `AbstractMigrationModelExecutor` | No | Relation comment (`sqlapp-transform:1:`, with lineage) | `src/test` + `integrationTest` (live SQL warehouse) |
| **HiRDB** | `sqlapp-core-hirdb` | `HiRDB` && `"HiRDB"` | V10 (`major == 10`), 1 schema/run | `AbstractMigrationModelExecutor` | No | `COMMENT ON` (`MASTER.SQL_TABLES`) + `SQLAPP_TRANSFORM_STATE` | `src/test` + opt-in live tests (10-00) |

### Capability matrix {#capability-matrix}

| Dialect | Replacement (`AUTO`/`DELETE`/`TRUNCATE`) | `lockTimeout` | Concurrency / locking | `rebuildStructure` (`reviewModels` / 1b) | Tree steps (Delivery 2) | Tx evidence / status lookup | `Storage` (`COLUMNSTORE`, etc.) | Direct file sources |
|---|---|---|---|---|---|---|---|---|
| **PostgreSQL** | `TRUNCATE` (default) / `DELETE` | Yes (default 3s) | `pg_advisory_xact_lock` | Yes | Yes | Yes / Yes | No | No |
| **Aurora PostgreSQL** | `TRUNCATE` (default) / `DELETE` | Yes (default 3s) | `pg_advisory_xact_lock` | No | No | Yes / Yes | No | No |
| **AlloyDB** | `TRUNCATE` (default) / `DELETE` | Yes (default 3s) | `pg_advisory_xact_lock` | Yes (Omni 15–17) | Yes (Omni 15–17) | Yes / Yes | No | No |
| **YugabyteDB** | `DELETE` only | Yes (default 3s) | `pg_try_advisory_xact_lock` polling | No | No | Yes (no XID) / No | No | No |
| **CockroachDB** | `DELETE` only | Yes (default 3s) | None (`SERIALIZABLE` conflict detection) | No | No | Yes (no XID) / No | No | No |
| **EDB Postgres Advanced Server** | `TRUNCATE` (default) / `DELETE` | Yes (default 3s) | `pg_advisory_xact_lock` | No | No | Yes / Yes | No | No |
| **openGauss** | `TRUNCATE` (default) / `DELETE` | Yes (default 3s) | `pg_try_advisory_xact_lock` polling | Yes (5.0.0 / 6.0.0 / 7.0.0-RC3) | Yes (5.0.0 / 6.0.0 / 7.0.0-RC3) | Yes (`txid_current()`, no lookup) / No | No | No |
| **SQL Server** | `DELETE` (default) / `TRUNCATE` | Yes (default 3s) | `sp_getapplock` + `TABLOCKX` | Yes | Yes (2022) | Yes (no XID) / No | Yes | No |
| **Db2 (LUW)** | `AUTO` / `DELETE` only | Yes (whole seconds, default 3s) | Lock-table rows + `CURRENT LOCK TIMEOUT` | No | No | No / No | No | No |
| **SAP HANA** | `DELETE` (default) / `TRUNCATE` | Yes (milliseconds, default 3s) | Lock-table rows + session lock wait timeout | No | No | No / No | Yes (`ROWSTORE` / `COLUMNSTORE`) | No |
| **Informix** | `AUTO` / `DELETE` only | Yes (whole seconds, default 3s) | State-table rows + `SET LOCK MODE TO WAIT` | No | No | No / No | No | No |
| **Oracle** | `AUTO` / `DELETE` only | Yes (whole seconds, default 3s) | Table lock wait timeout | No | No | No / No | No | No |
| **MySQL** | `AUTO` / `DELETE` only | Yes (whole seconds, default 3s) | `GET_LOCK` + `innodb_lock_wait_timeout` / `lock_wait_timeout` | Yes (8.4; non-transactional DDL) | Yes (8.4; per-step InnoDB tx) | No / No | No | No |
| **Aurora MySQL** | `AUTO` / `DELETE` only (assumed) | Yes (whole seconds, default 3s; assumed) | `GET_LOCK` + `innodb_lock_wait_timeout` / `lock_wait_timeout` (assumed) | Yes (assumed MySQL; unverified on AWS Aurora) | Yes (assumed MySQL; per-step InnoDB tx; unverified on AWS Aurora) | No / No | No | No |
| **OceanBase MySQL** | `AUTO` / `DELETE` only | Yes (whole seconds, default 3s) | `GET_LOCK` + `ob_trx_lock_timeout` (microseconds) | Yes (4.3+; non-transactional DDL) | Yes (4.3+; per-step DML tx) | No / No | No | No |
| **TiDB** | `AUTO` / `DELETE` only | Yes (whole seconds, 1–3600, default 3s) | Cluster-wide `GET_LOCK` + `innodb_lock_wait_timeout`; pessimistic session | Yes (nontransactional DDL; retains and validates existing views) | Yes (per-step DML transaction) | No / No | No | No |
| **MariaDB** | `AUTO` / `DELETE` only | Yes (whole seconds, default 3s) | `GET_LOCK` + `innodb_lock_wait_timeout` / `lock_wait_timeout` | Yes (10.5 / 11.4 / 11.8; non-transactional DDL; view dependencies from `INFORMATION_SCHEMA.VIEWS`) | Yes (10.5 / 11.4 / 11.8; per-step InnoDB tx) | No / No | No | No |
| **DuckDB** | Default only | No | Single transaction | Yes (review; outputs are always recreated) | Yes (1.0–2.0; no savepoint) | No / No | No | Yes |
| **ClickHouse** | Default only | No | Atomic DB swap | No | No | No / No | No | No |
| **SQLite** | `AUTO` / `DELETE` only | No | Early writer lock via `UPDATE` | Yes | Yes | No / No | No | No |
| **H2** | Default only | No | Caller coordination | No | No | No / No | No | No |
| **HSQLDB** | `AUTO` / `DELETE` only | No | Caller coordination | No | No | No / No | No | No |
| **Firebird** | `AUTO` / `DELETE` only | No (Jaybird TPB) | Caller coordination | No | No | No / No | No | No |
| **Vertica** | `AUTO` / `DELETE` only | Yes (whole seconds, set while each model builds) | Caller coordination | No | No | No / No | No | No |
| **SAP ASE** | `AUTO` / `DELETE` only | Yes (whole seconds, `set lock wait` for the run) | Caller coordination | No | No | No / No | No | No |
| **Cloud Spanner** | `AUTO` / `DELETE` only (80,000-mutation estimate per model) | No (conflicts abort and retry) | Caller coordination | No | No | No / No | No | No |
| **Databricks** | `AUTO` only (one `INSERT OVERWRITE` / `MERGE` commit per model) | No (conflicting Delta commits fail) | Caller coordination | No | No | No / No | No | No |
| **HiRDB** | `AUTO` / `DELETE` only | No | Per-model DML transaction | No | No | No / No | No | No |

## Shared utilities and implementation patterns {#shared-utilities-and-implementation-patterns}

Shared building blocks in `sqlapp-core` (`dev.sqlapp.jdbc.transform`):
- `AbstractMigrationModelExecutor`: identifier quoting, inline fixture SQL (`VALUES` / `UNION ALL`), comment-template evaluation
- `MigrationModelQuery`, `MigrationModelStages`, `MigrationModelOutputColumns`: staging SQL and declared-column contract verification
- `MigrationModelRebuildPlan`: shared structural rebuild plan model (Delivery 1b)
- `MigrationModelViewReferences`: finds views that may depend on an output by name for engines without view dependencies in the catalog (SQLite, DuckDB)
- `MigrationModelTransactions`, `MigrationModelPublicationException`: per-model publication helpers for engines with non-transactional DDL

### Four reference patterns {#four-reference-patterns}

1. **Pattern A: Transactional DDL + parent executor inheritance**
   - Examples: Aurora PostgreSQL, AlloyDB, YugabyteDB, CockroachDB, EDB Postgres Advanced Server, openGauss extending `PostgresMigrationModelExecutor`.
   - `supportsStructuralRebuild()` and `supportsTreeSteps()` in `PostgresMigrationModelExecutor` are guarded by `getClass() == PostgresMigrationModelExecutor.class` so subclasses must explicitly verify and opt in. `AlloyDBMigrationModelExecutor` opts in to both, verified on AlloyDB Omni 15, 16 and 17. `OpenGaussMigrationModelExecutor` opts in to both, verified on openGauss 5.0.0, 6.0.0 and 7.0.0-RC3 in `PG`, `A` and `C` databases; it replaces `to_regclass`, `regrole` and `relrowsecurity`, which openGauss lacks, through the executor's catalog hooks. In a MySQL-compatible `B` database (7.0.0-RC3), structural rebuilds are verified and tree steps have not been run; the executor rewrites only its own catalog queries for `dolphin` and runs model SQL as written.
2. **Pattern B: Transactional DDL + standalone catalog and rebuild**
   - Examples: `SqlServerMigrationModelExecutor`, `SqliteMigrationModelExecutor`, `Db2MigrationModelExecutor`, `SapHanaMigrationModelExecutor`, `InformixMigrationModelExecutor`.
   - `SqlServerMigrationModelExecutor` is the reference for `MigrationModelRebuildPlan` (1b) and `MigrationModel.Storage` support.
3. **Pattern C: Non-transactional DDL (`auto-commit`) + state table + per-model DML transaction**
   - Examples: `OracleMigrationModelExecutor`, `AbstractMySqlFamilyMigrationModelExecutor`, `H2MigrationModelExecutor`, `HsqlMigrationModelExecutor`, `FirebirdMigrationModelExecutor`, `VerticaMigrationModelExecutor`, `SybaseMigrationModelExecutor`, `SpannerMigrationModelExecutor` (no stage tables: one `INSERT ... SELECT` with conversion checks per model), `DatabricksMigrationModelExecutor` (one atomic Delta statement per model: CTAS, `INSERT OVERWRITE` or `MERGE`).
   - Sets `supportsTransactions() = false` and surfaces partial/uncertain outcomes via `MigrationModelPublicationException`.
4. **Pattern D: Analytical / OLAP engine-specific publication**
   - Examples: `DuckDbMigrationModelExecutor` (direct CSV/Parquet file sources), `ClickHouseMigrationModelExecutor` (Atomic DB stage swap).

## Unsupported dialects (5) and enhancement candidates {#unsupported-dialects}

### Without Docker test harness (5) {#unsupported-without-docker-tests}

| Dialect | Module | Notes |
|---|---|---|
| **Db2 for z/OS** | `sqlapp-core-db2-zos` | Consider after `sqlapp-core-db2`; no local container image. |
| **Db2 for i** | `sqlapp-core-db2-i` | Consider after `sqlapp-core-db2`; no local container image. |
| **Apache Phoenix** | `sqlapp-core-phoenix` | HBase-backed SQL (`UPSERT SELECT`); significant transaction and temp-table constraints. |
| **Dr.Sum** | `sqlapp-core-drsum` | Commercial analytical DB; no local test target. |
| **MS Access (MDB)** | `sqlapp-core-mdb` | Not possible: UCanAccess has no `CREATE VIEW`, and its commit is not atomic in the file. |

## Capability gaps across existing 28 dialects {#capability-gaps}

1. **HiRDB view replacement restrictions**
   - `HiRDBMigrationModelExecutor` supports `VIEW`, `TABLE` and `INCREMENTAL`, verified on HiRDB 10-00 / Type4 JDBC 10-00. VIEW replacement uses non-atomic DROP/CREATE with a probe and restoration; a changed view with dependents or explicit grants is refused. INCREMENTAL rows and lineage in `SQLAPP_TRANSFORM_STATE` publish together per model. See the [HiRDB Transform contract](../../sqlapp-core-hirdb/README.md#transform).
2. **Structural rebuild (`rebuildStructure` / `reviewModels`, Delivery 1b)**
   - Currently enabled on **PostgreSQL**, **SQL Server**, **AlloyDB** (verified on AlloyDB Omni 15–17), **openGauss** (5.0.0 / 7.0.0-RC3), **SQLite**, **DuckDB** (1.0–2.0), **MySQL** (verified on MySQL 8.4; non-transactional DDL means a failure after `DROP` surfaces as `COMMIT_UNCERTAIN`), **Aurora MySQL** (enabled on the assumption of MySQL behavior; upstream MySQL 8.4 container tests pass, real AWS Aurora unverified), and **MariaDB** (verified on 10.5 / 11.4 / 11.8; non-transactional DDL; view dependencies resolved conservatively from `INFORMATION_SCHEMA.VIEWS` definitions).
   - DuckDB has no ownership markers and recreates outputs without the option too; the option adds the review and the report of losses and possibly affected views and triggers.
   - Next candidates: **Aurora PostgreSQL** (needs a real Aurora cluster: the Docker tests run upstream PostgreSQL with an Aurora identity, which does not verify the engine), then distributed PostgreSQL dialects.
3. **Tree steps (`supportsTreeSteps` / `buildTreeStep`, Delivery 2)**
   - Currently enabled on **PostgreSQL**, **AlloyDB** (verified on AlloyDB Omni 15–17), **openGauss** (5.0.0 / 7.0.0-RC3), **SQL Server** (verified on SQL Server 2022; no per-step savepoint because `XACT_ABORT` is on), **SQLite**, **DuckDB** (1.0–2.0; no savepoints, and `REPLACE` recreates tables that reference each other), **MySQL** (verified on MySQL 8.4; each step publishes its `DELETE`/writes in one InnoDB DML transaction under run-level `GET_LOCK`, with no whole-run rollback across earlier models/steps), **Aurora MySQL** (enabled on the assumption of MySQL behavior; upstream MySQL 8.4 container tests pass, real AWS Aurora unverified), and **MariaDB** (verified on 10.5 / 11.4 / 11.8; per-step InnoDB DML transaction under run-level `GET_LOCK`).
   - Next candidates: **Aurora PostgreSQL** (needs a real Aurora cluster), then other transactional engines (**Db2**, **SAP HANA**, **Informix**).
4. **Storage layout (`supportsStorage`: `ROWSTORE` / `COLUMNSTORE`)**
   - Currently enabled on **SQL Server** and **SAP HANA** (row or column table).
   - Future candidate: **MariaDB** (ColumnStore).
5. **Transaction evidence and status lookup**
   - Status lookup is currently implemented only on **PostgreSQL**, **Aurora PostgreSQL**, and **AlloyDB**.
   - **SQL Server**, **YugabyteDB**, and **CockroachDB** return version/settings evidence without a lookupable transaction ID.
   - **openGauss** records `txid_current()`, but the server has no function that reports the outcome of a past transaction (`txid_status` and `pg_xact_status` are missing), so a resumed pipeline builds its models again after a lost commit acknowledgement.
6. **Documentation alignment**
   - The introductory summary in [migration-models.md](../gradle-plugin/migration-models.md) currently lists only DuckDB, ClickHouse, PostgreSQL, and SQL Server, whereas 25 dialects are implemented.

7. **Real-engine evidence for EPAS**
   - `Db2TransformIntegrationTest` passes against Db2 12.1.5 Community Edition. `EdbOracleTransformIntegrationTest` passes, but it runs upstream PostgreSQL with an EPAS JDBC identity; EPAS Oracle-compatibility settings (`edb_redwood_date`, `edb_stmt_level_tx`, empty-string handling) still need a real EPAS server.

8. **Real-service evidence for Cloud Spanner**
   - `SpannerTransformIntegrationTest` runs on the Cloud Spanner emulator, which does not enforce the 80,000-mutation commit limit. The executor's estimate, which counts secondary-index mutations, follows the Spanner documentation and still needs a real instance.

## Checklist for adding a new dialect provider {#new-dialect-checklist}

1. **Provider & SPI**
   - Implement `<Db>MigrationModelExecutorProvider` with both `instanceof` and exact `getProductName()` matching, plus version gate.
   - Register in `src/main/resources/META-INF/services/dev.sqlapp.jdbc.transform.MigrationModelExecutorProvider`.
   - The service file is the only registration: sqlapp jars are automatic modules without `module-info.java`.
2. **Executor**
   - Decide `supportsTransactions()` honestly (must be `false` with `auto-commit` required whenever DDL cannot roll back).
   - Implement `validateModels`: version/session checks, supported types, reserved names, ownership markers, and safety guards (incoming FKs, triggers, policies, etc.).
   - Implement `materialize`, `materializeIncremental`, and `incrementalState`: single-evaluation staging, lossless declared-column checks, ownership and lineage persistence.
   - Implement `fixtureRelation`, `literal`, `dataTestLiteral`, `predicateNotTrue`, `describeFailure`, and optional `beginRun` / `endRun` / `reviewModels` / `buildNote` / `supportsStorage` / `transactionEvidence`.
3. **Tests**
   - Unit tests (`<Db>MigrationModelExecutorTest`): provider resolution, version gates, quoting/fixtures, SQL generation, failure redaction.
   - Real-engine tests (`src/test` or `sqlapp-core-dialect-test/src/dockerTest`): `VIEW`/`TABLE`/`INCREMENTAL`, `fullRefresh`, lossless validation, unmanaged-output rejection, rollback or `MigrationModelPublicationException` paths.
4. **Documentation**
   - Update module `README.md`, this status page, [migration-models.md](../gradle-plugin/migration-models.md), and Japanese counterparts under `site/translations/ja/`.
