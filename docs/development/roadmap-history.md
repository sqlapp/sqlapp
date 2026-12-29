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
