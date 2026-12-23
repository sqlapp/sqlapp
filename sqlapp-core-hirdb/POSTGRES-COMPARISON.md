# HiRDB implementation gaps compared with PostgreSQL

Status: implementation survey and first common-API batch, 2026-12-20.
Target: HiRDB Version 10. PostgreSQL is an architectural reference; its SQL,
transaction guarantees and feature set are not assumed to apply to HiRDB.
This survey does not replace a complete dialect audit or live database acceptance.

The [remaining-work continuation](REMAINING-WORK.md) records the subsequent
implementation and native boundaries. The matrix and verification below describe
the first common-API batch.

## Scope and implementation map

The comparison follows PostgreSQL's Dialect, version resolver, SQL factory
registries, catalog/schema/table readers, default-expression support, bulk
providers and partition support. The corresponding HiRDB implementation and the
shared core fallbacks were checked before identifying missing code. An absent
PostgreSQL-named class alone is not an implementation gap.

| Area | PostgreSQL reference | HiRDB assessment and action |
| --- | --- | --- |
| Version selection | `resolver/PostgresDialectResolver` and version subclasses | `resolver/HiRDBDialectResolver` already selects V10 and rejects other explicit majors. Product-name-only resolution uses version zero intentionally. No version expansion is included. |
| Tables, columns, keys and indexes | `metadata/PostgresTableReader` and related readers | Corresponding HiRDB readers already exist, including native physical attributes and set-based supplementary queries. This batch adds no metadata query and does not change the metadata representation. |
| Views, SQL routines, triggers and UDTs | Schema readers and CREATE/DROP factories | HiRDB already reads complete executable definitions where its model cannot reliably split them. PostgreSQL domains, rules, operators, extensions and replication objects are not templates for invented HiRDB objects. |
| Common capability flags | `Postgres.supportsFunctionOverload` and `supportsRuleOnDelete/Update` | **Implemented:** report existing HiRDB function overload support and only the referential actions accepted by its generator: omitted/None, CASCADE and RESTRICT. Procedure overload capability is unchanged. |
| Temporary-table entry points | `PostgresCreateTemporaryTableFactory`, `PostgresTruncateTemporaryTableFactory` | **Implemented:** register `CREATE_TEMPORARY` and `TRUNCATE_TEMPORARY`. Reuse `HiRDBCreateTableFactory` validation and index generation; use transactional DELETE for clearing rows. |
| Temporary names and lifetime | `Dialect.getTemporaryTableName`, lifetime flags | **Implemented:** preserve schema qualification, quote the complete prefixed/suffixed name, honor commit-row settings, and report that global temporary definitions survive disconnect. |
| Table locking | `PostgresLockTableFactory` | **Implemented:** generate native `LOCK TABLE ... IN EXCLUSIVE MODE`. Reject temporary tables because HiRDB ignores their LOCK specification. Do not reuse PostgreSQL's SELECT FOR UPDATE implementation. |
| DEFAULT migration | `PostgresDefaultExpressionSupport` | **Implemented:** recognize CURRENT_DATE/TIME/TIMESTAMP, spaced aliases, timestamp precisions 0/2/4/6 and mixed-character literals. Offer native candidates without claiming PostgreSQL transaction-time semantics. Reject rewritten compound defaults that HiRDB's DEFAULT grammar cannot represent. |
| Character length in migrated models | Shared `ColumnMigration`/`CharacterLengths`, PostgreSQL character-length support | **Implemented:** accept explicit byte semantics on HiRDB CHAR/VARCHAR. Continue rejecting character-count semantics rather than silently treating characters as bytes. |
| Typed JDBC arrays | PostgreSQL array matchers/handlers and the shared column-aware JDBC contract | **Implemented:** extend the existing HiRDB adapter with REAL/DOUBLE, NCHAR/NVARCHAR, DATE/TIME/TIMESTAMP. Normalize native JDBC type hints, preserve NULLs, reject nonfinite numbers and round timestamps without mutating inputs. Interval/UDT arrays remain gated. |
| Ordinary DML and pagination | Shared DML factories and `PostgresSqlBuilder` | HiRDB already uses shared DML and its own LIMIT/OFFSET builder. MERGE remains explicitly unsupported; PostgreSQL ON CONFLICT/MERGE syntax is not copied. |
| ALTER and rebuild | `PostgresAlterTableFactory` | HiRDB already has native ALTER plus an explicit staged rebuild plan. PostgreSQL transactional DDL is not available as a substitute for HiRDB's individually reconciled cutover steps. |
| Sequence read/synchronization | Sequence factories and `PostgresGeneratedKeyCounterProvider` | HiRDB already has metadata, CREATE/DROP and explicit bounded forward synchronization. Standalone next-value queries, generic counter-provider integration and ALTER remain gaps or gated operations; do not invent a dummy-table SELECT. |
| Transform model execution | `PostgresMigrationModelExecutor` and `PostgresMigrationModelExecutorProvider` | **Initial HiRDB TABLE executor implemented:** shared model plan and dependency order; native stage/DDL; one DML transaction per model. Successful prior models remain published on a later failure. Views, incremental models, tree steps and structural rebuild are rejected pending HiRDB-specific contracts. PostgreSQL's run-wide transaction and advisory locks are not copied. |
| Native/bulk transport | PostgreSQL COPY insert/upsert/snapshot providers | HiRDB has explicit pdload preparation/execution and generic JDBC paths, but no matching automatic provider set. Native execution is not automatically selected because its transaction/rollback contract differs. See priorities below. |
| Partition maintenance | `partition/PostgresPartitionDdlFactory` | HiRDB already has RANGE/HASH planners and maintenance support. HASH rebalancing uses explicit pdrbal; PostgreSQL ATTACH/DETACH syntax and guarantees do not apply. |
| Administration and privileges | PostgreSQL catalog/schema/role/routine privilege readers | HiRDB has user, table/view and RD-area rights. Roles and synonyms remain the baseline's product boundaries. Broader RD-area/settings metadata and routine privileges require a native catalog/DDL mapping before implementation. |
| DDL-risk character scans | `Postgres.getCharacterLengthFunction` | **Confirmed API boundary:** HiRDB LENGTH counts bytes for ordinary CHAR/VARCHAR but characters for national/mixed-character types and certain character sets. A single function-name hook cannot describe this. Keep it unset until a column-aware expression is supported; plain LENGTH would misreport Unicode character lengths. |

Paths in the reference column are relative to
`sqlapp-core-postgres/src/main/java/dev/sqlapp/data/db/dialect/postgres/`.
HiRDB counterparts are under the analogous `hirdb/` directory. Existing acceptance
items in [BACKLOG.md](BACKLOG.md) retain their IDs and scopes; this comparison
does not reopen deferred V01/V02 environment work.

## Delivered behavior

Use the ordinary registry with a canonical table model:

```java
var registry = dialect.createSqlFactoryRegistry();
var create = registry.createSql(table, SqlType.CREATE_TEMPORARY);
var clear = registry.createSql(table, SqlType.TRUNCATE_TEMPORARY);
var lock = registry.createSql(permanentTable, SqlType.LOCK);
```

These calls generate SQL and do not execute it. Temporary creation defaults to
ON COMMIT PRESERVE ROWS, matching the common TableOptions API. The
`tempTableOnCommitPreserveRows` option selects DELETE ROWS; an explicit native
`hirdb.TMP_COMMIT_ROWS=D/P` overrides that option. Direct `SqlType.CREATE` on an
existing temporary model retains its existing default of ON COMMIT DELETE ROWS.
Prefix/suffix settings apply to both creation and row clearing. Constraints,
indexes and physical attributes pass through the existing HiRDB validator; no
unsupported attribute is silently discarded. Global temporary definitions need
an explicit DROP when no longer needed, after PRESERVE ROWS users disconnect.

TRUNCATE_TEMPORARY emits DELETE FROM rather than PURGE TABLE. It clears only the
current session's temporary rows without PURGE's implicit commit. It can be
rolled back in an ordinary transaction. LOCK emits an exclusive lock for the
caller-managed transaction: disable auto-commit before using it. It has no
UNTIL DISCONNECT or implicit COMMIT option. This batch does not claim that locks
block readers that explicitly request HiRDB's WITHOUT LOCK NOWAIT access.

Default-expression migration retains server-clock and precision information.
The manual guarantees a common value within one SQL statement but does not
establish the exact evaluation point for every INSERT default and pdload path;
the implementation therefore reports UNKNOWN evaluation timing. Translation
differences remain visible to `DefaultValueMigration` and its configured
acceptance policy. Time-zone values, arbitrary function DEFAULTs, sequence
DEFAULTs and USING BES rewriting are not newly supported. Same-product defaults
continue to use the existing preservation policy.

## Remaining implementation priorities

1. **Interval repeating-column JDBC transport.** The original six shared scalar
   types and the seven further types listed above now have adapter registrations.
   Interval arrays need separate evidence for packed-decimal read/bind semantics
   and any per-element native CAST/projection. Existing native DAT coverage does
   not establish that JDBC path; arbitrary UDT arrays remain outside its contract.
2. **Shared migration-provider integration.** Evaluate explicit integration of
   HiRDB sequence synchronization and native load with the core provider APIs.
   Preserve sequence-next-value semantics, transaction ownership, native partial
   failure reporting and reconciliation. Acceptance needs dedicated live tests;
   PostgreSQL COPY/atomic replacement guarantees cannot be used for pdload or DDL.
3. **Additional heterogeneous column rules and length diagnostics.** Define and
   test explicit policies for unsupported source types such as UUID, Boolean and
   time-zone values. Character-count-to-byte conversion still needs an explicit
   target-size decision; a byte-length annotation is not a Unicode capacity
   guarantee. The SQL Reference's LENGTH table confirms that counting depends on
   type and character set. A column-aware SQL-expression hook is needed before
   enabling faithful live DDL-risk character scans for all HiRDB text types.
4. **Additional administration metadata.** Map RD-area/settings and routine
   privilege catalogs to the canonical model where reproducible native semantics
   exist. Require set-based queries and recreateability evidence. Do not expand
   into plugin installation, licensing, other versions or HA environments already
   deferred under V01/V02.

## Evidence and compatibility

The HiRDB V10 SQL Reference covers value functions (§1.5), CREATE TABLE DEFAULT
and global temporary clauses, DELETE, PURGE TABLE, and LOCK (§5.6 in the local
10-00 reference). Reference links:
[V10 SQL Reference](https://itpfdoc.hitachi.co.jp/manuals/3020/3020656190/B0656190.PDF)
and [existing module references](README.md#references). Local 10-00 text extracts were
also checked; they are not tracked documentation artifacts.

Regression tests are `HiRDBCommonApiTest`, `HiRDBDefaultExpressionSupportTest`
and `HiRDBExtendedArrayJdbcTest`. Three `hirdb-ordinary` integration cases in
`HiRDBObjectsIntegrationTest` cover rollback after temporary-row clearing,
caller-owned transactions around generated locks, and the seven expanded array
types including timestamp rounding; they require the existing
explicit database authorization/environment and are excluded from test/check.

No PostgreSQL or shared-core implementation, dependency or resolver version
boundary is changed. Common temporary operations and LOCK now generate SQL where
they previously failed. Capability flags and temporary-definition lifetime are
corrected; byte-qualified CHAR/VARCHAR models now generate native types. No Java
signature is removed. The change does not claim complete PostgreSQL feature parity;
verification results are recorded below after checks.

## Verification completed, 2026-12-20

- Java: Corretto 25.0.3; local Windows evaluation server: HiRDB 10-00;
  `HiRDB_Type4_JDBC40_Driver` 10-00. The existing loopback installation at
  localhost:22200 and its USER1 schema were used. No new installation, password
  reset, service restart, RD-area provisioning or native utility run was needed.
- `:sqlapp-core-hirdb:check` passed: **204 tests**, zero failures/errors/skips,
  with Javadoc and JAR license checks. The 20 new offline tests cover the common
  API, default-expression migration and extended array binding. Existing shared
  unchecked-cast, Lombok Unsafe and four unrelated Javadoc warnings remain.
- The focused new live group passed **3 tests**, zero failures/errors/skips.
  `:sqlapp-core-hirdb:hirdbOrdinaryIntegrationTest` then passed **43 tests**,
  zero failures/errors/skips, including that group. These are overlapping scopes,
  not 46 independent live tests. The complete environment-dependent integration
  suite and V01/V02 were not run.
- Initial offline harness assumptions about the source model's null table type,
  shared factory options and scalar handler connection access were corrected.
  The first temporary-table live case completed its assertions but failed DROP
  with KFPA19523-E because its PRESERVE ROWS session was still using the table.
  The fixture now disconnects a separate data session before dropping the
  definition. The known definition from the failed run was type-checked and
  removed from a fresh connection before rerunning.
- Final SELECT-only checks found **zero** definitions for this batch's
  `SQLAPP_HIRDB_API_TMP`, `SQLAPP_HIRDB_API_LOCK` and `SQLAPP_HIRDB_API_ARRAY`.
  This does not claim resolution of the earlier permanent INSERT ONLY
  `SQLAPP_HIRDB_ATTRIBUTES` cleanup incident in BACKLOG.md; it was not modified.
- Results are under
  `.tmp/hirdb-array-verification/sqlapp-core-hirdb/test-results/` in `test/`,
  `hirdbIntegrationTest/` and `hirdbOrdinaryIntegrationTest/`. The ignored init
  script isolates build output under `.tmp`; no tracked generated output or
  repository dependency version was changed. A temporary PDF text reader was
  installed under `.tmp` to inspect the bundled V10 UAP reference, including
  Type4 JDBC array mappings and methods (§17.4.4/§17.4.10).

Commands used after environment setup (the proprietary driver remains outside
the repository):

```powershell
.\gradlew.bat --gradle-user-home .gradle -I .tmp/hirdb-array-build.gradle :sqlapp-core-hirdb:test --tests '*HiRDBExtendedArrayJdbcTest' --no-daemon --no-parallel
.\gradlew.bat --gradle-user-home .gradle -I .tmp/hirdb-array-build.gradle :sqlapp-core-hirdb:hirdbIntegrationTest --tests '*HiRDBObjectsIntegrationTest.common*Api*' --tests '*HiRDBObjectsIntegrationTest.expandedJdbcArrays*' '-PhirdbDriverJar=C:/Program Files/HiRDB_TR/RT/utl/pdjdbc4.jar' --no-daemon --no-parallel
.\gradlew.bat --gradle-user-home .gradle -I .tmp/hirdb-array-build.gradle :sqlapp-core-hirdb:check :sqlapp-core-hirdb:hirdbOrdinaryIntegrationTest '-PhirdbDriverJar=C:/Program Files/HiRDB_TR/RT/utl/pdjdbc4.jar' --no-daemon --no-parallel
git -c core.whitespace=cr-at-eol diff --check -- sqlapp-core-hirdb
```

The final combined check/suite command covers all final Java sources. It used
HIRDB_ALLOW_DDL=true, HIRDB_ALLOW_TEMPORARY_DATA=true, Shift_JIS XML encoding and
UTF-8 metadata source decoding; credentials were supplied only to child processes
and are not recorded here. PostgreSQL/dependent-module tests were not run because
the implementation changes are confined to the HiRDB module.
