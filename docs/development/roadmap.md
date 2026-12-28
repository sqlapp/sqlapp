# Roadmap

[Documentation index](../README.md) · [Section index](README.md)

This document records deferred features that need cross-database design or a
larger extension of the shared Schema model. It is not a release commitment.

## Collation schema objects

Columns and catalogs currently retain a collation name, but the shared Schema
model does not represent a collation definition as an independent object.
PostgreSQL retains complete collation definitions through the dialect-local
[schema-object metadata extension](postgresql-schema-objects.md), including
metadata/XML/DDL recreation and PostgreSQL 18 `PG_UNICODE_FAST`. A portable
shared model and dedicated HTML object pages remain deferred.

Before adding a shared collation object, compare provider, locale,
determinism, rules and version concepts across PostgreSQL, DB2, Oracle,
SQL Server and MySQL-family databases, and define rename-safe references from
columns and indexes.

## Constraint lifecycle state

The [constraint lifecycle specification](constraint-lifecycle-state-spec.md)
defines shared enforcement and validation state, XML, ALTER transitions,
diagnostics and documentation output. Inheritance opt-out is separate from
the provenance of a constraint inherited from a parent.

Shared inherited provenance remains deferred. PostgreSQL currently retains
local/inherited metadata in its dialect-specific partition representation;
do not infer inherited provenance by negating the inheritance opt-out flag.
Oracle domain lifecycle ALTER remains explicitly unsupported; omitted target
axes are resolved without recreating the domain.

## Tree-level value verification for destructive copy restarts

`JdbcTreeDataValueVerifier` (and `JdbcTreeDataCopySession.createValueVerifier`)
covers post-copy value verification for non-destructive source reads such as
`checkpoint` restart or a quiescent source snapshot.

Post-copy verification when the default `none()` restart deletes copied source
rows remains deferred. A candidate design is to record, in the target
transaction with the checkpoint, the source root key to target root key mapping
plus a hash of the values written per root (after type conversion, without
generated keys and foreign keys), and verify later by reading only the target.

## PostgreSQL out-of-scope administration tools

Core dialect support covers through PostgreSQL 18 (see
[PostgreSQL schema objects](postgresql-schema-objects.md)). Command-line
applications such as `pg_dump`, `pg_upgrade`, `vacuumdb`, `pg_createsubscriber`,
and `pg_recvlogical`, as well as `psql` commands and server configuration for
OAuth, TLS and asynchronous I/O, are outside the core dialect scope unless
sqlapp later introduces a dedicated PostgreSQL administration-command module.

## Oracle deferred features

`Oracle23ai` and `Oracle26ai` (product version `23.26.x` and later) cover
native JSON, Boolean and Vector types, AI Vector Search SQL/indexes, SQL
macros, scalable/session sequences, single-column and regular multi-column data
use case domains, schema annotations, JSON relational duality views (including
26ai logical replication), and batched `DBMS_METADATA` fallback definitions for
advanced domains, materialized views, IOTs, and domain indexes.

The following Oracle work remains deferred:

- **Advanced data use case domains**: structured editing of flexible-domain
  selectors and enumerated values/aliases (26ai currently retains executable
  `definition` DDL), alternative data types and domain-column annotations for
  alternatives, complete annotation scope preservation for single-column
  domains, named `NOT NULL` constraints and full constraint lifecycle state
  beyond CHECKs, older 23ai release-update coverage for multi-column domains,
  and domain-specific HTML documentation.
- **Table, column, index, and storage lifecycle**: identity sequence restart
  and current-position changes; complex virtual-column changes with
  dependencies; per-column/per-partition LOB storage; structured IOT
  overflow/mapping models and complex root IOT moves; composite HASH parent
  partition ADD, SPLIT/MERGE and ONLINE maintenance; global/composite Domain
  indexes and custom indextype/Text preference prerequisites; complete
  structured materialized-view storage and refresh schedules; structured
  DB-link authentication and CREATE/DROP generation.
- **JSON relational duality views**: structured modeling of GraphQL fields,
  nested objects, generated/hidden fields, flex columns, and field-level
  directives (definitions remain in `View.statement` with catalog flags in
  `View.specifics` unless another database exposes an equivalent feature).
- **Broader coverage**: schema annotations beyond table, column, index and
  domain objects; existence clauses for additional object factories where
  version boundaries are verified; live-database recreation verification across
  older release updates.

Before adding 26ai-only SQL, register it only in the 26ai dialect or SQL
factory registry, add a 23ai/26ai boundary test, and distinguish release-update
features where JDBC product versions provide enough information. Before
implementing deferred domain features in the shared model, compare equivalent
concepts in PostgreSQL, DB2 and SQL Server, keep single-column domains concise,
and verify XML round trips and rename propagation.

## Less-covered database dialects

The H2, SAP HANA, Cloud Spanner and Vertica dialects cover modern scalar types
and core metadata/DDL paths (see
[Dialect enhancement continuation](dialect-enhancement-continuation.md)).
Features below need shared modeling or a larger cross-database design and
remain deferred. The proposed
[shared design](less-covered-dialects-shared-design.md) records what is already
implemented for each item, the remaining work and its order.

### H2

- row types and nested row fields
- schema differences for a changed enum label order
- declared aggregate definitions and Java alias implementation details
- compatibility-mode-specific identifiers, types and DDL behavior

### SAP HANA

- `HALF_VECTOR` element precision; the shared vector model currently has no
  half-precision element type
- future vector-index algorithms beyond the currently supported HNSW DDL and
  `VECTOR_INDEXES` metadata
- graph workspaces and knowledge-graph objects
- JSON document collections as objects distinct from relational tables
- workload classes, remote sources and virtual tables

### Cloud Spanner

- typed references for the interleaved-table parent, and for the tables and
  columns that change streams track; metadata and DDL already work, but these
  names do not follow a rename
- property graphs, graph node/edge tables and labels
- typed references for the search-index sort column and interleaving parent;
  metadata and DDL already cover partitioning, ordering and interleaving
- mutable vector-index operations other than `disable_search`; CREATE and
  metadata recovery use the existing vector-index model and Spanner-specific
  tree options
- locality-group objects and placement keys; table, column and index
  locality/storage options are preserved in dialect specifics
- databases that use the PostgreSQL interface, which need a separate design;
  only GoogleSQL is supported
- `PROTO` and named enum definitions; `STRUCT` and graph values are not column
  types in Spanner
- generated UUID primary-key strategies
- generated identity behavior that does not map to the shared identity
  properties or Spanner-specific options
- dependency-aware sequence default-expression modeling; CREATE, metadata and
  ALTER of skip ranges and counters use the existing Sequence model
- view dependency extraction and structured security semantics shared with
  other databases; Spanner CREATE, ALTER and metadata round trips currently
  preserve the security type in dialect specifics

### Vertica

Physical projections use the shared `Projection` model (see
[Physical projections](../schema/projections.md)) with Vertica metadata readers
and DDL factories (`VerticaProjectionReader`, `VerticaAlterProjectionFactory`,
`VerticaDropProjectionFactory`). The following Vertica features remain
deferred:

- structured key/value materialization of flex tables; their vendor DDL is
  already retained
- complex `ARRAY`, `SET`, `MAP` and `ROW` element/field definitions
- external tables and COPY/parser/reject-data configuration
- library prerequisites and shared function kinds for user-defined transform or
  analytic functions; text index DDL is already retained
- storage policies, resource pools and fault-group topology
- temporary-view lifetime and schema-privilege inheritance as concepts shared
  with other databases; Vertica views already round-trip both, including
  `INCLUDE/EXCLUDE SCHEMA PRIVILEGES`, in dialect specifics
- exact IDENTITY start-value round trips after rows have been generated;
  Vertica exposes the current distributed value but not the original start
  value in its sequence catalog

### Shared design requirements

Before implementing these items, compare equivalent concepts in the other
supported databases and add only reusable concepts to `sqlapp-core`. Vendor
syntax that does not affect object identity may remain in dialect-specific
`specifics`, but parent/child references, rename-sensitive column references,
ordered keys, nested fields and dependency relationships need typed Schema
objects with XML round-trip tests.

## COBOL host data set extraction: follow-ups

`cobolSchemaImport` and `extractCobolCsv` cover fixed and variable (RDW, BDW)
records, IBM code sets through JDK charsets, table-driven code sets such as
Fujitsu JEF, header/detail records (both file-ordered and key-linked via
`parentLinks`), trailer checks (including summing items inside OCCURS and
reading indexed control-record OCCURS items), and `NUMBERED_COLUMNS` contracts
(1NF-normalized OCCURS). Not yet done:

- spanned records (RECFM=VS/VBS) and OCCURS DEPENDING ON that is not the last
  item of a record (IBM complex ODO);
- shipped Fujitsu JEF tables, which must come from the user's environment
  (IBM CCSID 1390/1399 are not in the JDK but work through ICU4J's
  `icu4j-charset`, as `x-IBM1390`/`x-IBM1399`);
- a common reader for PL/I, whose `storage` layout lacks the encoding details
  (USAGE, sign) that COBOL records.
