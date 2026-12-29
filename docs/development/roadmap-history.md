# Roadmap history

[Roadmap](roadmap.md) · [Development index](README.md)

Completed-scope records, inventory results and out-of-scope decisions moved
from the roadmap on 2026-12-29. Each entry describes the state when recorded.
For current capabilities, consult feature guides and the
[compatibility matrix](../compatibility.md). Open work and implementation gates
belong in the roadmap. Future completion and out-of-scope records should include
the date, implementation evidence and verification scope.

## Inventory as of 2026-12-29

This inventory compares repository implementation, test sources and feature
specifications. It does not claim that tests or database recreation were run.
Implemented means that a code path and test coverage exist, not that every
database/version has been verified. The remaining scope is tracked in the
[roadmap](roadmap.md); out-of-scope tools are not planned deliveries.

| Area | Disposition | Evidence and remaining scope |
| --- | --- | --- |
| Excel schema documentation export | Implemented; removed from backlog | [Command](../../sqlapp-command/src/main/java/dev/sqlapp/data/db/command/html/GenerateExcelDocsCommand.java) and [tests](../../sqlapp-command/src/test/java/dev/sqlapp/data/db/command/html/GenerateExcelDocsCommandTest.java). The workbook is an output-only documentation artifact. |
| Type-changing assessment conversions | Implemented; removed from backlog | Optional `copyType` is resolved by [mapping validation](../../sqlapp-command/src/main/java/dev/sqlapp/data/db/command/migration/assessment/MigrationTargetMappingResolver.java) and emitted as `columnTypes` by the [Access job generator](../../sqlapp-command/src/main/java/dev/sqlapp/data/db/command/migration/assessment/GenerateAccessBulkMigrationJobConfigurationCommand.java), with [generator tests](../../sqlapp-command/src/test/java/dev/sqlapp/data/db/command/migration/assessment/GenerateAccessBulkMigrationJobConfigurationCommandTest.java). |
| Tree-level value verification | Partly implemented | [Verifier](../../sqlapp-core/src/main/java/dev/sqlapp/jdbc/sql/JdbcTreeDataValueVerifier.java) and [tests](../../sqlapp-core/src/test/java/dev/sqlapp/jdbc/sql/JdbcTreeDataValueVerifierTest.java). Only verification after destructive source deletion remains deferred. |
| Constraint lifecycle state | Partly implemented | [Implemented specification and boundaries](constraint-lifecycle-state-spec.md). Shared inherited provenance and Oracle domain lifecycle ALTER remain deferred. |
| Collation objects | Partly implemented | [PostgreSQL extension](postgresql-schema-objects.md) retains definitions; a portable model and dedicated HTML pages remain deferred. |
| Oracle | Partly implemented | Existing 23ai/26ai support is the baseline; the concrete deferred scope is listed in the [roadmap](roadmap.md#oracle-deferred-features). Older release-update recreation coverage remains a separate verification gap. |
| H2, SAP HANA, Cloud Spanner and Vertica | Partly implemented; shared extension proposed | [Item-by-item disposition and delivery order](less-covered-dialects-shared-design.md#complete-roadmap-disposition). The shared design is proposed, not approved; its phases and candidate APIs are not implementation evidence. |
| COBOL extraction | Partly implemented | [Extraction guide](../gradle-plugin/normalization-and-legacy-migration.md); spanned records, complex ODO, shipped JEF tables and a PL/I reader remain outside the implemented scope. |
| PostgreSQL administration tools | Out of scope | Core support through PostgreSQL 18 is separate from command-line administration tools and server configuration. |

## Routine metadata inventory

Recorded on 2026-12-29, independently of the named-type references workstream.

- PostgreSQL function, function-family and routine-privilege readers now use one
  lazy, invocation-local type-catalog snapshot for all return and argument
  types. This reads the catalog across schemas, not only types owned by the
  selected routine schema. Empty reads do not load it, no snapshot survives a
  read, and EDB SPL definition-only paths still need no type query.
- Public bulk OID lookup uses one query, validates unsigned OIDs before JDBC,
  preserves request order and duplicates, and returns independent arguments.
  Catalog failures and missing types fail explicitly.
- openGauss B native type-name normalization and matching now preserve quoted
  case, escaped backquotes and internal spaces. The added regression test
  failed with an uppercased name before the fix and passes after it.
- At the initial unit-only inventory, the openGauss B composite-type failure
  remained open: the existing integration fixture read attributes alone. The
  Docker follow-up below reproduces the failure and records its correction.

Implementation evidence: [lookup](../../sqlapp-core-postgres/src/main/java/dev/sqlapp/data/db/dialect/postgres/metadata/PostgresTypeLookup.java),
[query-count tests](../../sqlapp-core-postgres/src/test/java/dev/sqlapp/data/db/dialect/postgres/metadata/PostgresRoutineQueryCountTest.java),
[openGauss parsing tests](../../sqlapp-core-opengauss/src/test/java/dev/sqlapp/data/db/dialect/opengauss/metadata/OpenGaussMetadataParsingTest.java),
and [existing B-mode integration boundary](../../sqlapp-core-dialect-test/src/dockerTest/java/dev/sqlapp/data/db/dialect/test/opengauss/OpenGaussNamedTypeColumnTest.java).
Protected reader-hook signature changes are listed in [Upgrading](../upgrading.md#postgresql-derived-routine-reader-extensions).

Verification used Java 25 and the wrapper with the repository-local cache:

```powershell
.\gradlew.bat --gradle-user-home .gradle-user-home :sqlapp-core-postgres:test --tests '*PostgresRoutineQueryCountTest' --tests '*PostgresRoutineTypeIdentityTest' --offline --console=plain
.\gradlew.bat --gradle-user-home .gradle-user-home :sqlapp-core-opengauss:test --tests '*OpenGaussMetadataParsingTest' --offline --console=plain
.\gradlew.bat --gradle-user-home .gradle-user-home :sqlapp-core-postgres:test :sqlapp-core-opengauss:test --offline --console=plain
.\gradlew.bat --gradle-user-home .gradle-user-home :sqlapp-core-edb-oracle:test :sqlapp-core-cockroach:test :sqlapp-core-yugabyte:test :sqlapp-core-aurora-postgres:test :sqlapp-core-alloydb:test --offline --console=plain
```

All listed final commands passed. Server-dependent PostgreSQL and Yugabyte
tests were skipped by their existing gates. An initial offline attempt lacked
the plugin-publish artifact; dependency resolution succeeded online and later
runs passed offline. Test-fixture setup/compilation failures were corrected
before the final runs. No external database or container was accessed during
this initial unit-only stage. The full repository build was not run.

### Docker follow-up

The maintainer subsequently authorized Docker verification. The target was the
local Rancher Desktop engine, reached over the Windows named pipe; no existing
database or production service was used. Containers were disposable and reuse
was disabled.

- PostgreSQL 14 and 18.4: PostgresRoutineMetadataDockerTest reads 26 routines
  with cross-schema quoted enum names, array arguments, defaults and TABLE
  returns. It also reads routine privileges; each reader uses one type-catalog
  query for its whole selection.
- openGauss 6.0.0 and 7.0.0-RC3: OpenGaussRoutineMetadataDockerTest reads 25
  routines in each of PG and B modes with one type query. Its B-mode composite
  includes enum, domain and array attributes and verifies inventory, XML
  persistence and DDL recreation, including internal identifier spaces.
- The original composite failure was reproduced on 7.0.0-RC3. The B inventory
  no longer asks dolphin to generate a complete definition; the existing
  batched attribute reader retains collation and the SQL factory recreates the
  type. PG-mode inventory selection remains unchanged.
- XML testing exposed a second loss of backquoted type-name whitespace before
  dialect attachment. SchemaUtils now preserves those names, including outer
  arrays, without changing ordinary scalar aliases or enum literal handling.
- The bulk OID query retains its required nonempty-list contract. A separate
  routine-catalog resource supplies the intentional full snapshot, rather
  than treating an empty OID selection as an unfiltered query.

Additional evidence: [PostgreSQL Docker tests](../../sqlapp-core-dialect-test/src/dockerTest/java/dev/sqlapp/data/db/dialect/test/postgres/PostgresRoutineMetadataDockerTest.java),
[openGauss Docker tests](../../sqlapp-core-dialect-test/src/dockerTest/java/dev/sqlapp/data/db/dialect/test/opengauss/OpenGaussRoutineMetadataDockerTest.java)
and [B inventory query](../../sqlapp-core-opengauss/src/main/resources/dev/sqlapp/data/db/dialect/opengauss/metadata/typesB.sql).
The images are postgres:14, postgres:18.4,
opengauss/opengauss-server:7.0.0-RC3.B025 and enmotech/opengauss:6.0.0.

The initial broader PostgreSQL run found stale fixture expectations: unissued
sequences require a catalog query plus one batched state read, and an unquoted
mixed-case materialized-view name is folded to lower case. The fixtures now
check the correct identity and assert that the single state query contains
every requested sequence. Stale test-class output was removed with the
dialect-test module's clean task. A full core run also caught the OID-resource
contract discrepancy described above; it was corrected without weakening the
resource-contract test.

Final results: the PostgreSQL 14/18.4 and openGauss 7.0 selection completed
13 tests successfully and skipped the host-dependent NUMA test; the final
openGauss 6.0 run passed all three tests. Normal module reports show zero
failures: core 3,117 tests (one skipped), MySQL 508 (eight skipped), MariaDB
146 (eight skipped), PostgreSQL 771 (28 skipped), openGauss 58, and EDB Oracle
47. The standard server-gated tests remained skipped; these counts do not
claim that all optional database suites ran.

The final combined command and successful retry were:

```powershell
.\gradlew.bat --gradle-user-home .gradle-user-home :sqlapp-core:test :sqlapp-core-postgres:test :sqlapp-core-opengauss:test :sqlapp-core-edb-oracle:test :sqlapp-core-dialect-test:dockerTest --tests '*postgres.PostgresRoutineMetadataDockerTest' --tests '*postgres.PostgresMetadataReaderTest' --tests '*postgres.Postgres140MetadataReaderTest' --tests '*opengauss.OpenGaussRoutineMetadataDockerTest' --continue --offline --console=plain
.\gradlew.bat --gradle-user-home .gradle-user-home :sqlapp-core-postgres:test :sqlapp-core-dialect-test:dockerTest --tests '*opengauss.OpenGaussRoutineMetadataDockerTest' -PopenGaussTestImage=enmotech/opengauss:6.0.0 --offline --console=plain
```

The combined command's Docker task passed, but its PostgreSQL module worker
temporarily failed to load EqualsUtils. The class was confirmed present in
the JAR, and the retry passed both the module and Docker tasks without a code
change for that failure. No full repository build or real EDB server test was
run. Test containers were confirmed stopped after verification.

## Collation schema objects

Columns and catalogs currently retain a collation name, but the shared Schema
model does not represent a collation definition as an independent object.
PostgreSQL retains complete collation definitions through the dialect-local
[schema-object metadata extension](postgresql-schema-objects.md), including
metadata/XML/DDL recreation and PostgreSQL 18 `PG_UNICODE_FAST`. A portable
shared model and dedicated HTML object pages remain deferred.

## Constraint lifecycle state

The [constraint lifecycle specification](constraint-lifecycle-state-spec.md)
defines shared enforcement and validation state, XML, ALTER transitions,
diagnostics and documentation output. Inheritance opt-out is separate from
the provenance of a constraint inherited from a parent.

## Tree-level value verification for non-destructive reads

`JdbcTreeDataValueVerifier` (and `JdbcTreeDataCopySession.createValueVerifier`)
covers post-copy value verification for non-destructive source reads such as
`checkpoint` restart or a quiescent source snapshot.

## PostgreSQL out-of-scope administration tools

Core dialect support covers through PostgreSQL 18 (see
[PostgreSQL schema objects](postgresql-schema-objects.md)). Command-line
applications such as `pg_dump`, `pg_upgrade`, `vacuumdb`, `pg_createsubscriber`,
and `pg_recvlogical`, as well as `psql` commands and server configuration for
OAuth, TLS and asynchronous I/O, are outside the core dialect scope unless
sqlapp later introduces a dedicated PostgreSQL administration-command module.

## Oracle implemented baseline

`Oracle23ai` and `Oracle26ai` (product version `23.26.x` and later) cover
native JSON, Boolean and Vector types, AI Vector Search SQL/indexes, SQL
macros, scalable/session sequences, single-column and regular multi-column data
use case domains, schema annotations, JSON relational duality views (including
26ai logical replication), and batched `DBMS_METADATA` fallback definitions for
advanced domains, materialized views, IOTs, and domain indexes.

## Less-covered database dialects

The H2, SAP HANA, Cloud Spanner and Vertica dialects cover modern scalar types
and core metadata/DDL paths (see
[Dialect enhancement continuation](dialect-enhancement-continuation.md)).
Remaining work needs shared modeling or a larger cross-database design and
is tracked in the [roadmap](roadmap.md#less-covered-database-dialects). The proposed
[shared design](less-covered-dialects-shared-design.md) records what is already
implemented for each item, the remaining work and its order.

## Vertica projections

Physical projections use the shared `Projection` model (see
[Physical projections](../schema/projections.md)) with Vertica metadata readers
and DDL factories (`VerticaProjectionReader`, `VerticaAlterProjectionFactory`,
`VerticaDropProjectionFactory`). Remaining work is tracked in the [roadmap](roadmap.md#vertica).

## COBOL implemented baseline

`cobolSchemaImport` and `extractCobolCsv` cover fixed and variable (RDW, BDW)
records, IBM code sets through JDK charsets, table-driven code sets such as
Fujitsu JEF, header/detail records (both file-ordered and key-linked via
`parentLinks`), trailer checks (including summing items inside OCCURS and
reading indexed control-record OCCURS items), and `NUMBERED_COLUMNS` contracts
(1NF-normalized OCCURS). Remaining work is tracked in the [roadmap](roadmap.md#cobol-host-data-set-extraction-follow-ups).
