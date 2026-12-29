# Roadmap

[Documentation index](../README.md) · [Section index](README.md)

This document records deferred features that need cross-database design or a
larger extension of the shared Schema model. It is not a release commitment.

Updated: 2026-12-29. Completed scope, inventory results and out-of-scope
decisions are recorded in [Roadmap history](roadmap-history.md). Partly
implemented features retain only open work and necessary context here.

## Suggested order

For the next shared-model work, use the proposed design's delivery order as a
discussion basis: named-type references first, then nested types, enum label
storage and vector precision, followed by Spanner references and broader
objects. This is a recommendation pending design agreement, not a new approval
or a release schedule. Destructive-copy verification and advanced Oracle work
are separate workstreams; neither is a prerequisite for that shared-model work.

The first workstream is implemented for Phases A and B per the
[named-type references specification](named-type-references-spec.md), covering
Type/Domain identity, explicit rename behavior and DDL dependencies; nested
types and cross-schema moves remain deferred.

## Next actionable work

The following queue separates reproducible defects from extensions that still
need design agreement. Named-type references are tracked independently in their
specification. The [routine metadata inventory](roadmap-history.md#routine-metadata-inventory)
records the PostgreSQL query-count, quoted-type XML and openGauss composite
inventory fixes, including [Docker verification](roadmap-history.md#docker-follow-up).

| Priority | Work | Completion gate |
| --- | --- | --- |
| Next | H2 nested ROW fields and bounded LIST; Vertica SET and complex elements | Agree on the shared type extension, verify Vertica catalog/version boundaries, and test XML, diff and DDL together with existing nested-type consumers. |
| Next | Enum label text storage across dialects | Choose one stored form and update readers, DDL and fixtures together. Label-order comparison is already implemented; do not reopen it as missing model support. |
| Next | Vector element precision | Agree on the common element kind, verify HANA HALF_VECTOR catalog/version/limit boundaries, and update Oracle, Db2, HANA and SQL Server consumers together. |
| Later | Spanner rename-sensitive table/column references | Extend shared identity/rename/dependency handling before replacing existing specifics; retain current metadata and DDL behavior. |
| On demand | Destructive-copy verification, advanced Oracle features and COBOL follow-ups | Select a concrete migration use case and define its guarantees and required database/file fixtures before implementation. |

Shared collation definitions, inherited constraint provenance, property graphs,
external access and operational objects remain deferred to their own designs.
Shipped JEF tables are an input dependency on the user's environment,
not a promise to distribute vendor code tables.

## Collation schema objects

A portable shared collation-definition model and dedicated HTML object pages
remain deferred. See the [existing PostgreSQL support](roadmap-history.md#collation-schema-objects).

Before adding a shared collation object, compare provider, locale,
determinism, rules and version concepts across PostgreSQL, DB2, Oracle,
SQL Server and MySQL-family databases, and define rename-safe references from
columns and indexes.

## Constraint lifecycle state

The [implemented lifecycle specification](constraint-lifecycle-state-spec.md)
is the baseline for the remaining work below.

Shared inherited provenance remains deferred. PostgreSQL currently retains
local/inherited metadata in its dialect-specific partition representation;
do not infer inherited provenance by negating the inheritance opt-out flag.
Oracle domain lifecycle ALTER remains explicitly unsupported; omitted target
axes are resolved without recreating the domain.

## Tree-level value verification for destructive copy restarts

Value verification for non-destructive source reads is
[implemented](roadmap-history.md#tree-level-value-verification-for-non-destructive-reads).

Post-copy verification when the default `none()` restart deletes copied source
rows remains deferred. A candidate design is to record, in the target
transaction with the checkpoint, the source root key to target root key mapping
plus a hash of the values written per root (after type conversion, without
generated keys and foreign keys), and verify later by reading only the target.

## Oracle deferred features

See the [Oracle implemented baseline](roadmap-history.md#oracle-implemented-baseline)
for existing capabilities.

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

The following open work needs shared modeling or cross-database design.
The [shared design](less-covered-dialects-shared-design.md) is proposed, not
approved; it records implemented scope, remaining work and delivery order.
See the [existing support](roadmap-history.md#less-covered-database-dialects).

### H2

- row types and nested row fields
- consistent enum label text storage across dialects; label-order differences
  are now detected by the shared model (see [Schema model](../schema/model.md))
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

Physical projections are [implemented](roadmap-history.md#vertica-projections).
The remaining work is:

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

See the [implemented extraction scope](roadmap-history.md#cobol-implemented-baseline).
The remaining work is:

- spanned records (RECFM=VS/VBS) and OCCURS DEPENDING ON that is not the last
  item of a record (IBM complex ODO);
- shipped Fujitsu JEF tables, which must come from the user's environment
  (IBM CCSID 1390/1399 are not in the JDK but work through ICU4J's
  `icu4j-charset`, as `x-IBM1390`/`x-IBM1399`);
- a common reader for PL/I, whose `storage` layout lacks the encoding details
  (USAGE, sign) that COBOL records.
