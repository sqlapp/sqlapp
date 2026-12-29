# Shared design for less-covered database dialects

[Development index](README.md) · [Roadmap](roadmap.md#less-covered-database-dialects) ·
[Implementation record](dialect-enhancement-continuation.md)

Status: proposed, not approved or implemented. Updated: 2026-12-27.

Implementation note (2026-12-29): the shared Column/Domain comparison now detects
enum label order changes, also for SET values. XML and clone order are covered by
regression tests. This implements only the order-comparison correction below;
canonical label text storage remains open. PostgreSQL enum-domain ALTER remains
unsupported; openGauss B uses its existing TEXT intermediate conversion. The
phase 0 findings below describe the earlier observation, not the current defect
status. The named-type specification's A/B scope is now approved but not
implemented; the remaining shared-model proposal stays proposed.

This proposal covers every item of the H2, SAP HANA, Cloud Spanner and Vertica
roadmap section as it stood on that date, including items that source inspection
found to be implemented already. Agreement is sought on the shared concepts before
implementation starts in an individual database. Names introduced below are
candidate names, not available Java APIs or accepted XML syntax. This document
does not change supported versions or claim real-engine verification.

## Existing implementation and scope

The roadmap is a design backlog, not a complete inventory of current code.
Source inspection confirms these reusable foundations:

| Foundation | Existing implementation | Consequence for this proposal |
| --- | --- | --- |
| Recursive anonymous types | [TypeStructure](../../sqlapp-core/src/main/java/dev/sqlapp/data/schemas/TypeStructure.java) and [analytical metadata](analytical-schema.md) | Extend the existing SCALAR/LIST/ARRAY/MAP/STRUCT/UNION model; do not introduce a second nested-type tree. |
| Named and inline types | [Type](../../sqlapp-core/src/main/java/dev/sqlapp/data/schemas/Type.java), [AbstractColumn](../../sqlapp-core/src/main/java/dev/sqlapp/data/schemas/AbstractColumn.java), [PostgresEnumReader](../../sqlapp-core-postgres/src/main/java/dev/sqlapp/data/db/dialect/postgres/metadata/PostgresEnumReader.java) | Named types, inline enum values and PostgreSQL enums represented as Domain already exist. Their migration needs explicit treatment. |
| Vectors | AbstractColumn uses DataType for vector element types, consumed by Db2, Oracle, SAP HANA and SQL Server. [SAP HANA rendering](../../sqlapp-core-saphana/src/main/java/dev/sqlapp/data/db/dialect/saphana/util/SapHanaSqlBuilder.java) generates only REAL_VECTOR. [SQL Server 2025](../../sqlapp-core-sqlserver/src/main/java/dev/sqlapp/data/db/dialect/sqlserver/metadata/SqlServer2025ColumnReader.java) already reads half precision, but as the `vector_base_type` specific with no element type | A new precision must not silently mean REAL or a new generic scalar JDBC type, and must replace the SQL Server specific instead of adding a second representation. |
| External objects | [ExternalTable](../../sqlapp-core/src/main/java/dev/sqlapp/data/schemas/ExternalTable.java) is Oracle-oriented; Table already has optional storage metadata | Reconcile ownership and access configuration before adding another external-table collection. |
| Remote connections | [DbLink](../../sqlapp-core/src/main/java/dev/sqlapp/data/schemas/DbLink.java) and [TableLink](../../sqlapp-core/src/main/java/dev/sqlapp/data/schemas/TableLink.java) share driver, data source, user and remote catalog properties; the Oracle family, SQL Server, Sybase and H2 read them | Compare HANA remote sources and virtual tables with these before adding a dialect object. |
| SQL security | [SqlSecurity](../../sqlapp-core/src/main/java/dev/sqlapp/data/schemas/SqlSecurity.java) has INVOKER and DEFINER and is used by routines, not by views | Reuse it for views; do not add a second enum. |
| Rename propagation | [NamedReferenceRenames](../../sqlapp-core/src/main/java/dev/sqlapp/data/schemas/NamedReferenceRenames.java) updates privileges and projections that name a renamed table, column or schema | Extend this mechanism for new references; do not add a parallel one. |
| Physical layout | [Clustering, Distribution and Partitioning](analytical-schema.md#physical-layout), [Projection](../schema/projections.md) | Reuse ordered keys and layout concepts; projection work is already implemented. |
| H2 aliases | [H2FunctionReader](../../sqlapp-core-h2/src/main/java/dev/sqlapp/data/db/dialect/h2/metadata/H2FunctionReader.java) reads class/method, source and overload information | Preserve this behavior; the remaining design concerns aggregate identity and implementation dependencies. |
| Spanner interleaving | [SpannerCreateTableFactory](../../sqlapp-core-spanner/src/main/java/dev/sqlapp/data/db/dialect/spanner/sql/SpannerCreateTableFactory.java), [reader/XML/order tests](../../sqlapp-core-spanner/src/test/java/dev/sqlapp/data/db/dialect/spanner/metadata/SpannerTableInterleaveReaderTest.java) | Existing specifics-based DDL and metadata require migration to typed references, not replacement by a duplicate feature. |
| Spanner change streams | [SpannerChangeStream](../../sqlapp-core-spanner/src/main/java/dev/sqlapp/data/db/dialect/spanner/sql/SpannerChangeStream.java), [catalog storage](../../sqlapp-core-spanner/src/main/java/dev/sqlapp/data/db/dialect/spanner/sql/SpannerChangeStreams.java), [reader](../../sqlapp-core-spanner/src/main/java/dev/sqlapp/data/db/dialect/spanner/metadata/SpannerChangeStreamReader.java) | Typed dialect-local records already exist, persisted as catalog specifics JSON. Shared reference resolution and rename propagation are the remaining design concern. |
| Spanner search indexes | [SpannerIndexReader](../../sqlapp-core-spanner/src/main/java/dev/sqlapp/data/db/dialect/spanner/metadata/SpannerIndexReader.java) and [SpannerCreateIndexFactory](../../sqlapp-core-spanner/src/main/java/dev/sqlapp/data/db/dialect/spanner/sql/SpannerCreateIndexFactory.java) read and generate PARTITION BY, ORDER BY and INTERLEAVE IN | Partition columns are modeled; the sort column and parent table are specifics. Only their typed references remain. |
| Spanner sequence ALTER | [SpannerAlterSequenceFactory](../../sqlapp-core-spanner/src/main/java/dev/sqlapp/data/db/dialect/spanner/sql/SpannerAlterSequenceFactory.java) | Skip ranges and explicit counter restart already have a path. Complete semantics and dependency modeling remain separate work. |
| HANA Cloud fuzzy indexes | [SapHanaFulltextIndexReader](../../sqlapp-core-saphana/src/main/java/dev/sqlapp/data/db/dialect/saphana/metadata/SapHanaFulltextIndexReader.java) reads the search mode, MIME type and token separators from M_FUZZY_SEARCH_INDEXES in one query, with a [unit test](../../sqlapp-core-saphana/src/test/java/dev/sqlapp/data/db/dialect/saphana/metadata/SapHanaCloudFuzzyIndexTest.java) | No modeling work remains. |
| Vertica flex tables and text indexes | [VerticaFlexRawColumns](../../sqlapp-core-vertica/src/main/java/dev/sqlapp/data/db/dialect/vertica/metadata/VerticaFlexRawColumns.java) and [VerticaTextIndexDdlMapper](../../sqlapp-core-vertica/src/main/java/dev/sqlapp/data/db/dialect/vertica/metadata/VerticaTextIndexDdlMapper.java) retain the exported vendor DDL | Keep this as the recreation path; structured parts are supplemental. |
| Vertica functions and views | [VerticaFunctionKind](../../sqlapp-core-vertica/src/main/java/dev/sqlapp/data/db/dialect/vertica/util/VerticaFunctionKind.java) distinguishes scalar, transform, aggregate, analytic and load functions; [VerticaCreateViewFactory](../../sqlapp-core-vertica/src/main/java/dev/sqlapp/data/db/dialect/vertica/sql/VerticaCreateViewFactory.java) generates local temporary views and INCLUDE/EXCLUDE SCHEMA PRIVILEGES | Only concepts shared with other databases remain. |
| Native object preservation | [PostgreSQL schema objects](postgresql-schema-objects.md) | Retain executable definitions when a reliable structured representation is unavailable. |

These are source-inspection findings. Existing tests were read, not executed as
part of drafting. The disposition table below records the inspected state of every
roadmap item. "None found" means that a source search found no implementation;
search again when work on the item starts.

## Common architecture and ordinary use

Keep the ordinary path unchanged: read a Catalog/Schema through the existing
metadata entry point, persist Schema XML, and generate operations through the
existing SQL factory registry. Add optional properties and collections only when
the feature exists. A caller must not have to construct a dependency planner,
configure a type codec, or select an execution phase for a normal export.

The shared layer owns identities, typed relationships, validation, XML, cloning,
comparison and dependency ordering. Dialects own catalog SQL, native expressions,
rendering, capability boundaries and tuning parameters. Commands own file/YAML
configuration and reports; Gradle tasks only expose settings and invoke commands.
HTML/SVG consume the same model without becoming prerequisites for DDL support.

Use the existing object-reference and collection conventions wherever possible.
Do not create a universal property bag or a parallel model of Catalog/Schema.
Any new reference must retain the target's kind, schema and name, resolve within the
owning catalog, resolve short names only when unique, respect quoting and case, and
update on explicit rename.
An unresolved reference in a partial export is retained and reported as an
external prerequisite. For named Type/Domain references, the more specific
[approved named-type generation policy](named-type-references-spec.md#proposed-diagnostic-api-boundary)
allows inferred, unverified external prerequisites with persistent warnings by
default when the qualified identity is known; explicit closure is optional.
Reading and exporting never stop because a reference is unresolved or ambiguous:
they keep the native name and report it. Named-type CREATE fails on ambiguity,
an unknown effective namespace, contradictions or unsupported rendering, or when
the caller selects strict resolution and has not declared an external prerequisite.
An absent target alone does not prove an error or a complete Schema snapshot.

Treat unknown, absent, explicitly empty and known-default values separately.
In particular, missing metadata access must not become an empty collection that
causes DROP operations. Reuse available metadata/result diagnostics; extend them
only where they cannot retain completeness and prerequisites. Convenience APIs
must keep operation details and diagnostics available.

Complete executable definition DDL is authoritative when selected. Structured
components then remain supplemental. Editing components requires clearing the
definition or deliberately editing it as well. Never rewrite arbitrary SQL by
string substitution during rename. Typed dependencies change automatically;
opaque expressions/definitions get an actionable stale-reference diagnostic.

## Cross-database comparison and proposed concepts

### Types, enum identity and values

H2 ROW, Vertica ROW and existing DuckDB/Databricks STRUCT share ordered fields;
they fit TypeStructure. Variable-length arrays remain LIST even when vendor SQL
says ARRAY; fixed cardinality uses ARRAY only when that meaning is established.
An H2 or Vertica bound is a maximum number of elements, not a fixed size, so LIST
gets an optional maximum, written `LIST<T,n>`. Add a SET kind with an element type for
Vertica; SET preserves uniqueness and is not silently LIST. MULTISET is not added: H2
rejects it as a declared column type (see the phase 0 findings). Expression or
result-set metadata must not be advertised as executable column DDL.

Add a reference to a named type for a whole column. A native scalar
name alone cannot safely reference a renamed Type, Domain, enum or proto message.
Keep native spelling for recreation and verify consistency when both forms exist.
TypeStructure remains an immutable value; references are stored as kind, schema and
name and replaced by the owner, never mutable cross-owner object pointers. See
[Named-type references](#named-type-references) for the notation and resolution.
Nested field paths are sequences of identifiers, not dotted strings. Renaming a
field changes structured paths and reports opaque SQL that cannot be rewritten.

Keep the current enum representation. H2 and MySQL inline enums stay on the column
as `values`; PostgreSQL and DuckDB named enums stay a Domain with `DataType.ENUM`
and ordered labels, which already recreates `CREATE TYPE ... AS ENUM`. Moving named
enums to Type would change PostgreSQL, its derived products, DuckDB, Schema XML and
fixtures without giving users a new result. Do not invent a schema object for an
inline enum, and do not merge two named enums with equal labels.

Two gaps remain. `values` is an insertion-ordered Set, and Set equality ignores
order, so first add a test for a changed label order and then make the schema diff
report it. PROTO enums need numeric values and aliases; add these optional label
attributes when PROTO work starts, not before.

Spanner PROTO definitions retain descriptor-set prerequisites and message identity;
they are not flattened into STRUCT. Graph element/path values are query-result
types unless the selected engine actually permits a stored column declaration.
Do not invent graph columns from result metadata. Nested-value JDBC/file codecs
are a separate capability: readable type structure does not prove writable values.

### Vector element precision and index options

Propose a vector-specific element-kind property supporting binary16, binary32,
binary64 and the integer/binary representations already used by other dialects.
Inventory all current vectorElementDataType consumers before replacing its DataType
API. Do not add a general HALF scalar merely to represent HALF_VECTOR. Preserve
dimension independently; unknown dimension does not imply a fixed default.

Compare HANA HALF_VECTOR with SQL Server FLOAT16 vectors, Oracle and Db2 vector
formats and PostgreSQL extension half-vector types before finalizing enum names.
SQL Server is the second real consumer of half precision: migrate its
`vector_base_type` specific to the new property in the same change. Vendor codecs retain their native
binary formats. Precision-changing migration may round values and must report it;
same-type transport must preserve the supported representation. Existing vector
index type and distance properties remain canonical. Algorithm/build/search tuning
stays in typed dialect options or specifics. Unknown future algorithms can be
preserved natively, but cannot be generated as guessed HNSW syntax.

### Relationships, ordered keys and physical placement

Propose TableInterleaving with a parent Table reference, relationship mode, ordered
child-to-parent key mapping and optional delete action. Physical colocation and
parent-enforced lifecycle are distinct modes; Spanner IN and IN PARENT must not
be collapsed. A foreign key alone is insufficient. Compare CockroachDB historical
interleaving and Oracle reference partitioning as counterexamples, not equivalent
DDL. This is initially a Spanner-owned typed extension using shared references;
promote the relationship itself to core only with a second real consumer.

Validate key prefix, order, direction and compatible types using dialect rules;
reject cycles, missing parents and invalid delete actions. Parent CREATE precedes
child CREATE; DROP ordering reverses dependencies. Never infer cascade semantics
from physical layout. Changes that require table rebuilds must produce explicit
operations and risk diagnostics.

Search indexes reuse Index columns, includes, where and existing Partitioning
where their meanings match. Add optional ordered sort keys using shared column
reference behavior; keep search partition keys distinct from partition lifecycle
objects. Index interleaving references its parent Table through a typed dialect
extension. Validate sharding and interleaving combinations in Spanner. Model vector
index alteration as supported option changes or an explicit rebuild; never assume
an index algorithm is mutable because CREATE accepts it.

Locality groups and placements are named dialect objects with typed references
from tables, columns and indexes; placement keys are ordered column references.
Compare existing TableSpace, Distribution and Oracle table groups, but do not
equate disk storage, node placement and partition keys. Storage medium, spill and
retention settings remain native options. These objects use catalog ownership
unless the engine defines a schema namespace.

### Change capture, graphs and document objects

Spanner streams and PostgreSQL publications share tracked-object selection, but
not retention, replication or delivery guarantees. Reuse a selection value model
with explicit ALL, TABLES and NONE scope, and per-table ALL_COLUMNS,
EXPLICIT_COLUMNS or KEY_ONLY selection. ALL includes future objects where the
vendor specifies it; a resolved snapshot of today's tables is not equivalent.
Keep stream/publication object kinds and vendor options separate. Spanner's
current null/all versus empty/key-only encoding must migrate without semantic loss.
Filtering and retention remain dialect-specific. Reading schema objects does not
start a CDC consumer or promise replay continuity after recreation.

Propose a shared PropertyGraph consisting of ordered node/edge table bindings,
element aliases, key references, source/destination endpoint mappings, labels and
property bindings. HANA graph workspaces and Spanner property graphs are the first
comparison pair; HANA's vertex/edge shape must not acquire invented Spanner labels.
Property bindings distinguish direct columns from native expressions with explicit
dependencies. Graphs depend on relational tables; graph values do not own them.
Dynamic labels/properties require an explicit variant rather than guessed static
fields. HANA knowledge graphs/RDF have different identities and triple semantics:
keep a separate dialect object with executable definition/prerequisites until
another engine justifies a shared RDF model.

HANA document collections and Vertica flex tables both handle evolving documents,
but are not the same object. Keep HANA collections as dialect objects, with
typed dependencies where present. Flex tables extend Table with a dialect-owned
document-storage descriptor and materialized-key mappings to ordinary Columns.
Compare PostgreSQL JSON and MongoDB-style collections only for the boundary:
a JSON column is not a document collection, and a flex raw map is not a relational
key/value table. The exported vendor DDL stays the way to recreate a flex table,
because ordinary CREATE already refuses its automatic columns. No automatic flattening, key discovery or materialization is
implied by metadata export.

### Routines, remote data and operational objects

Reuse Function, arguments, return metadata, class/method and source properties for
H2 aliases and Vertica scalar/aggregate/analytic/transform functions. Add only
missing routine-kind/implementation metadata after comparing PostgreSQL aggregates,
Oracle external routines and existing FunctionType. Overloads retain declaration
identity and ordered arguments. One Java alias can expose multiple methods without
becoming several independently creatable aliases. Runtime libraries, classpath and
source compilation are explicit prerequisites; metadata reading never executes
user code or installs libraries.

Reconcile ExternalTable and Table storage metadata into one table-owned external
access descriptor, retaining Oracle directory/driver/reject settings. Map a HANA
remote source to DbLink and a virtual table to TableLink if the adapter, remote
object identity and column list fit after adding optional properties; introduce a
dialect RemoteSource object only when a concrete property cannot fit. The existing
link objects have a password property; HANA readers must leave it unset. Vertica
external tables retain source locations, parser, format and reject configuration;
COPY loading settings are operational configuration unless part of the stored DDL.
Compare PostgreSQL foreign servers/tables and Oracle external tables before
selecting shared fields. Endpoint credentials use external secret references;
passwords/tokens never enter Schema XML, native snapshots or examples. Export may
declare a credential prerequisite without pretending the object is executable.

HANA workload classes, Vertica resource pools, storage policies and fault groups
remain distinct dialect objects. Compare SQL Server resource governance and
existing tablespaces/distribution for reference reuse, not a universal resource
object. Pool/policy/topology references are typed. Read and render definitions
without provisioning nodes, configuring workloads or applying administration
changes through an ordinary schema migration.

### Expression dependencies, security and unknown history

Sequence defaults, generated expressions, UUID strategies and view dependencies
share dependency tracking, not a common SQL parser for every database. Retain
the original expression plus typed dependencies recovered reliably from catalogs
or a supported parser. Mark dependency completeness. A known sequence default
links the Column to Sequence; do not infer sequence identity from a substring.
UUID default generation is not numeric IDENTITY. Preserve native expressions;
do not replace them with client-side generation automatically.

Reuse existing sequence/identity properties for matching semantics; non-monotonic
Spanner counters and skip ranges remain native options. Operational restart is
explicit and separate from nextValue (the next value to issue). A sampled or
distributed counter must not become a guaranteed next issued value. Original
Vertica IDENTITY start values unavailable after use remain unknown; no model can
recover lost history. A supplied prior snapshot may establish the start, with
provenance, but must not be presented as a catalog observation.

View security compares Spanner INVOKER/DEFINER with PostgreSQL security_invoker and
MySQL SQL SECURITY. Extend the existing SqlSecurity property from routines to views
where semantics match, and migrate the Spanner specific to it. Vertica
schema privilege inheritance compares schema defaults, per-object overrides and
effective grants separately. Do not treat PostgreSQL default privileges as live
inheritance. Temporary-view lifetime is independent from privilege and view
security; preserve session/transaction scope only when known. MATERIALIZE
privileges is an explicit operation, not a persistent inheritance mode.

H2 compatibility mode is execution context, not another database's identity.
Record a dialect-owned profile containing mode and relevant identifier settings;
validate conflicting context before generation. Default remains normal H2.

Reuse Schema identity for Spanner named schemas. The Spanner PostgreSQL interface
is outside this proposal: it changes types, quoting, DDL and catalog queries, which
is the size of a separate dialect rather than a profile setting. It needs its own
design. Do not route its syntax through the PostgreSQL server dialect.

## Priority and first approval scope

An item is worth structured modeling when it changes the result of an ordinary
task: exporting a schema, comparing it, recreating it or migrating it. The use
cases below are assumptions for the maintainer to confirm, not collected requests.

| Priority | Items | Use case |
| --- | --- | --- |
| First | Named-type references, nested types with bounded LIST and SET, half-precision vectors | A migration or diff does not lose a nested column type or vector precision, and a rename does not leave a stale reference |
| Next | Spanner relationships, change streams and search indexes; view security; external tables and remote sources | Existing specifics follow renames, and related objects are created and dropped in a safe order |
| Later | Routine metadata, flex columns, pools and policies, property graphs, collections | Complete recreation of schemas that use these product features |
| On demand | Knowledge graphs/RDF, dynamic graph labels, fault-group topology, future vector algorithms | None known; preserve the executable definition where the catalog provides it |

Approve only the first group now. Each later group needs its own agreement, and an
on-demand item starts only with a concrete use case.

## Complete roadmap disposition

Each row covers one roadmap bullet. Phase numbers are dependency order, not release
promises; `-` means that no phase is planned. Every planned row requires the shared
acceptance checks below. "Now" is the inspected state on 2026-12-27.

| ID | Roadmap item | Now | Remaining work and location | Phase / distinguishing check |
| --- | --- | --- | --- | --- |
| H2-1 | ROW and nested fields | Native type spelling kept with type OTHER | Core TypeStructure; H2 parser/renderer | 2 / field order, nested paths, XML and DDL recreation |
| H2-2 | Enum labels | Labels read into column `values` | Label-order difference only; no new object | 2 / changed order, escaping |
| H2-3 | Multiset elements | None found | None: H2 2.3.232 and 2.5.252 reject MULTISET as a column type | - / not applicable |
| H2-4 | Aggregates and Java alias details | Aliases read with class, method, source and overloads; aggregates excluded from the query | Existing Function with FunctionType Aggregate; H2 implementation options | 4 / overload identity, source/class alternatives, missing library |
| H2-5 | Compatibility modes | None found | H2 execution profile | 4 / mode and identifier-setting conflicts, normal-mode regression |
| HA-1 | HALF_VECTOR | REAL_VECTOR only | Core vector element kind shared with SQL Server; HANA Cloud mapping/codec | 2 / binary16 boundaries, dimension and driver/server gates |
| HA-2 | Future vector algorithms | HNSW DDL and metadata | None until an algorithm exists | - / on demand |
| HA-3 | Graph workspaces / knowledge graphs | None found | Shared PropertyGraph for workspaces; RDF on demand as a native object | 5 / endpoint rename, key order, RDF not coerced to property graph |
| HA-4 | JSON collections | None found | HANA collection object | 5 / collection identity and prerequisites, distinct from Table |
| HA-5 | Fuzzy search-mode metadata | Implemented with a unit test; no HANA Cloud run was checked for this document | None | - / completed |
| HA-6 | Workload classes / remote sources / virtual tables | None found | DbLink/TableLink first; native workload class object | 4 / credential omission, source-before-table order, administration excluded |
| SP-1 | Interleaving / delete / key order | Metadata, CREATE and same-parent ALTER through specifics; table ordering | Migrate specifics to a typed relationship | 3 / IN versus IN PARENT, prefix/direction, rename and cycle |
| SP-2 | Change streams / tracked objects | Typed dialect records, reader and DDL | Shared references and rename propagation | 3 / all/future versus explicit/key-only, absent versus empty snapshot |
| SP-3 | Property graphs | None found | Shared PropertyGraph and native options; dynamic labels on demand | 5 / aliases, endpoints, labels/properties |
| SP-4 | Search index partition/order/interleave | Metadata and CREATE, including sharding validation | Typed sort-column and parent references | 3 / rename, existing DDL unchanged |
| SP-5 | Mutable vector indexes | CREATE, metadata and ALTER of disable_search | Other option changes or an explicit rebuild | 4 / supported option diff versus explicit rebuild |
| SP-6 | Locality groups / placement keys | Table, column and index group names as specifics | Native named objects plus typed placement references | 3 / missing group, ordered key, create/drop dependencies |
| SP-7 | Named schemas / SQL interfaces | GoogleSQL named schemas have DDL factories; no PostgreSQL-interface support found | Separate design for the PostgreSQL interface | - / outside this proposal |
| SP-8 | STRUCT / PROTO / enum / graph values | None found beyond ARRAY types | PROTO descriptors and enum numbers; STRUCT and graph types are not column types | 5 / legal storage positions and missing descriptors |
| SP-9 | UUID primary-key strategies | Native default expressions | Generation/dependency metadata on existing defaults | 3 / UUID default never becomes numeric identity |
| SP-10 | Unmapped identity behavior | Shared identity plus Spanner options and explicit counter restart | Native counter options that are still missing | 3 / restart is explicit, counter is not next issued key |
| SP-11 | Sequence ALTER / dependent defaults | ALTER of skip range and counter restart | Shared expression dependencies | 3 / dependent-column ordering |
| SP-12 | View dependencies / security | Security type read, created and altered through a specific | SqlSecurity on views; dependency metadata | 3 / opaque SQL completeness, invoker/definer semantics |
| VE-1 | Flex tables / materialized keys | Vendor DDL and the raw column retained and verified on restore | Optional materialized-key mappings | 4 / raw storage and materialized key remain distinct |
| VE-2 | ARRAY / SET / MAP / ROW | No TypeStructure mapping; interval arrays handled separately | TypeStructure with SET, Vertica parser/renderer | 2 / native/external restrictions, fixed versus variable cardinality |
| VE-3 | External tables / COPY / parser / rejects | COPY definition kept as a specific; ordinary CREATE refuses to drop it | Reconciled external access descriptor; operational load settings separate | 4 / source/parser prerequisites and reject semantics |
| VE-4 | Text indexes / transform / analytic functions | Text index DDL retained; function kinds distinguished | Shared function kinds where missing; library prerequisites | 4 / library dependency, return shape |
| VE-5 | Storage / resource pools / fault topology | Labeled storage locations read as TableSpace; pool name on users | Native pool and policy objects; fault topology on demand | 4 / typed pool references; no automatic provisioning |
| VE-6 | Temporary views / schema privileges | Local temporary views and per-view inheritance read and generated | Schema defaults and object inheritance shared with other databases | 4 / session scope, override versus effective grants |
| VE-7 | Original IDENTITY start after use | Current allocation kept as a specific, separate from the start value | Unknown observation plus optional prior-snapshot provenance | 4 / do not substitute distributed current value for original start |

## XML, compatibility and implementation ownership

New optional collections/properties are omitted when unused. XML readers accept
older documents as unspecified, without inventing empty authoritative snapshots.
TypeStructure keeps one persisted form: the existing compact `typeStructure`
attribute. It gains SET, a maximum for LIST and the `TYPE` root described below. Do
not add a parallel form with child elements for the same type. Enum labels stay in
the existing `values` element of their owner. Migration fixtures must be reviewed
before coding.

Replace the vector element API and Spanner specifics only in coordinated changes updating readers, factories, callers, XML and fixtures.
Before 1.0 no permanent aliases or dual-write format are required. Conflicting old
and new values fail during conversion. Decide whether an explicit one-shot XML
upgrade is needed from published fixtures; record required user changes in
[Upgrading](../upgrading.md). Proposed changes are not current API breaks.

| Module | Smallest implementation responsibility |
| --- | --- |
| sqlapp-core | Extend existing TypeStructure/type properties, references and ordering; integrate optional concepts with SchemaProperties, XML handlers, clone/equality/diff and validation. Extend existing entry points rather than add a second facade. |
| sqlapp-core-h2 / sqlapp-core-saphana / sqlapp-core-spanner / sqlapp-core-vertica | Version/profile-gated readers, native extension models and DDL; no vendor catalog SQL in core. |
| Other affected dialects | Update type/vector/enum/external-table consumers together, especially DuckDB, Databricks and ClickHouse for nested types, SQL Server, Oracle and Db2 for vectors, and Oracle, SQL Server, Sybase and H2 for links. Actual callers must be searched before each change. |
| sqlapp-command | Schema export/import completeness, prerequisites and migration reports; optional file configuration only when needed. |
| sqlapp-gradle-plugin | Properties and command invocation only; no duplicate validators/planners. |
| sqlapp-elk-svg / HTML documentation | Consume shared graph/relationship references where useful; do not imply property graphs and ER foreign keys are equivalent. |
| sqlapp-core-dialect-test | Authorized engine recreation and cross-version/profile fixtures. |

No new module dependency is proposed. A descriptor parser, graph parser or value
codec library needs a separate reason/impact review; third-party parser types must
not appear in public core APIs.

### Named-type references

The [dedicated specification](named-type-references-spec.md) expands
this subsection with API shape, mutation rules, diagnostics, delivery boundaries
and acceptance tests. Its A/B scope is approved, not implemented; this broader
document remains proposed for other workstreams. Use the dedicated specification
as the implementation baseline for named-type references.

A reference names a column's base Type/Domain, optionally wrapped by the existing
arrayDimension property. This is distinct from a nested TYPE node inside an
anonymous structure:

| Target | Persisted form |
| --- | --- |
| Domain, including a named enum stored as Domain | The existing `domainName` and `domainSchemaName` |
| Type in the schema of the owner | `typeStructure` with the root `TYPE<"address">` |
| Type in another schema | `typeStructure` with the root `TYPE<"sales"."address">` |

Types and Domains are separate collections of a Schema, so the same name can exist in
both. Each form states the kind, and the kind is never guessed from the name. `REF<...>`
is not used: REF is already the name of a different SQL type, the reference to a row
object. Every part is quoted with the existing rule, where `""` is one quote, so a dot
inside a name is not a separator. The native type name stays in `dataTypeName`.

A reference nested in another type, such as `LIST<TYPE<...>>`, is postponed: no
inspected database supplies one (see the phase 0 findings). `TYPE<...>` is rejected
below the root until then, and a nested name stays a native scalar as today.

Resolution follows the owning-schema semantics of Column's domainSchemaName,
but cannot reuse the existing helper unchanged: TypeColumn's schema getters do
not provide its owner schema and single-result lookups can hide ambiguity.
Use the owner/ancestor Schema and enumerate candidates as detailed in the
dedicated specification. Db2 module-scoped types remain native-only.
The rules for
comparison, renames, moves and diagnostics are new and apply to both forms:

- The owner is the object that holds the column: its table, or the Type for an
  attribute of a named type. An omitted schema means the schema of the owner. It
  never means the session's current schema or search path.
- There is no catalog part. A reference resolves within the catalog of the owner, as
  SchemaUtils does for Type and Domain. A reader that meets a type of another catalog
  keeps only the native type name.
- If the target is not in that schema, the reference is unresolved. Do not pick a
  match from another schema; name the schemas that have one in the diagnostic. The
  same applies when the owner has no available target schema, as in a detached
  single-table export. A standalone Schema can resolve its own objects without
  a Catalog, including an explicitly written same-schema name.
- Readers resolve the search path themselves, and omit the schema only when it equals
  the schema of the owner. Comparison treats an omitted schema and the written schema
  of the owner as equal.
- Renaming a Type or Domain changes the references to it, also when a reference was
  never resolved before the rename. Renaming a Schema changes the written schema
  parts; an omitted one stays omitted. Cross-schema moves and their propagation
  API are deferred from the named-type increment. Ordinary collection remove/add
  is deletion/attachment, without hidden move tracking or binding preservation.
- A reader that cannot tell whether a name is a Type or a Domain keeps only the native
  type name.

## Delivery order and acceptance

0. Investigate only: inventory consumers and real version/profile boundaries,
   establish unknown/completeness semantics and migration fixtures, and record
   unavailable catalog fields. No roadmap item is delivered in this phase.
1. Deliver only what a reference from a whole column needs: the `TYPE` root with XML,
   resolution and diagnostics; NamedReferenceRenames for Type, Domain and Schema
   renames, including references that were never resolved; and creation order. No
   dialect reader or DDL changes, no nested reference, and no reference to a table,
   column, index or sequence is added.
2. Deliver reading and DDL of named-type references for PostgreSQL and Db2 LUW columns;
   bounded LIST and SET; nested types of H2 and Vertica; label order together with one
   stored form of labels; and vector precision across consumers. Verify the Vertica
   versions before its part. Test existing nested/vector dialects as dependents.
3. Extend the references to what Spanner needs: parent tables, tracked tables and
   columns, index sort columns and placement objects. Migrate the existing
   interleaving, index and capture specifics to them; add expression dependencies
   and view security.
   Existing dialect-local behavior is a regression baseline.
4. Reconcile external access and links, routine metadata, native operational
   objects and privilege/lifetime concepts. Enable each dialect mapping only after
   its capability and catalog boundary are verified.
5. Deliver shared property graphs with HANA and Spanner fixtures together, then
   document collections and result graph-type extensions within their own scope.

The first approval covers phases 0 to 2. Phases are organized by concept
across databases; none authorizes a single-DB implementation before agreement.
Every implementation must include:

- XML read/write/read, clone independence, equality and meaningful differences;
  label/key/field order changes must not disappear in set comparison.
- Qualified/case-sensitive/quoted names, ambiguous short names, missing and
  duplicate references, rename/move propagation and owner lifetime tests.
- Dependency-order tests for CREATE and DROP, cycle detection and incomplete
  metadata. Never infer DROP from a failed or unauthorized metadata query.
- Model-to-DDL-to-metadata recreation for the chosen representation, including
  complete definitions and explicit prerequisites when structural reading fails.
- Version/profile boundaries on both sides. H2 1.x retains its readers; HANA
  targets 2.0+ and gates Cloud features separately. Spanner interface/emulator
  capability is not a numeric server version. Vertica versions are verified per
  catalog feature; current vendor docs are not evidence of older-version support.
- Batched metadata query-count tests with growing object counts. No additional
  SELECT per field, enum label, graph endpoint, index or table; document concrete
  catalog limitations before allowing an exception.
- Explicit unsupported-operation and contradiction diagnostics. Ordinary CREATE
  stays strict; heterogeneous migration can approximate with the existing
  reporting policy, never a silent equivalence claim. Optional unrelated generic
  tuning remains governed by the existing dialect option contract.
- Value round trips for any newly claimed transport support, separately from
  schema tests. Include duplicates, null/empty containers, Unicode labels,
  numeric enum aliases, binary16 rounding and descriptor-dependent values.

Start with changed core test classes (AnalyticalSchemaTest, VectorColumnTest,
VectorIndexTest, ExternalTableTest, PhysicalLayoutTest or new feature-specific
tests), then the changed module and direct dependents. Use Java 25, the wrapper
and repository-local Gradle cache. Run documentation checks separately. Real
HANA Cloud, Spanner service and Vertica tests require explicit authorized targets;
embedded H2 can verify H2 behavior locally. No external database was accessed to
prepare this proposal.

## Phase 0 findings

Inspected on 2026-12-27 for phases 1 and 2. "Run" means executed locally with the
compiled classes and embedded H2 2.3.232/2.5.252 or DuckDB 2.0.1; no other database
was used. "Source" means read in the code only.

### What changed the plan

| Finding | Evidence | Change |
| --- | --- | --- |
| No target database supplies a nested reference to a named type. DuckDB expands `mood[]` to `ENUM('x', 'y')[]` in its catalog; H2 rejects a domain inside ROW or ARRAY; Databricks, ClickHouse and Spanner have no reader for named types | Run for DuckDB and H2, source for the rest | Nested references are postponed. Phase 1 covers a column whose whole type is a Type or Domain |
| Columns of a named type hold its name as text: PostgreSQL in `dataTypeName`, Db2 LUW with a `TYPESCHEMA` specific. A rename of the type does not reach them | Source | This is the first use of `TYPE<...>` as a root |
| An existing Domain reference is stale after a rename if it was not resolved before. It follows the rename after an XML read, but not on a model built in code, for a Domain rename and for a Schema rename | Run | Phase 1 calls NamedReferenceRenames from Domain, Type and Schema renames and does not depend on an earlier lookup |
| MULTISET has no user: H2 rejects `INT MULTISET` | Run | MULTISET is dropped. SET stays for Vertica only |
| Spanner does not allow STRUCT, INTERVAL, GRAPH_ELEMENT or GRAPH_PATH as a column type; PROTO and ENUM are allowed | [Spanner data types](https://docs.cloud.google.com/spanner/docs/reference/standard-sql/data-types) | Spanner has no part in phase 2 |
| The bound of an H2 array is a maximum: `INT ARRAY[4]` accepts two elements and rejects five. TypeStructure ARRAY means a fixed size, and LIST has no bound | Run | LIST gets an optional maximum; H2 bounds are not mapped to ARRAY |

### Enum labels

- The original investigation found that a changed label order was reported as
  unchanged for a Domain and for a Column. This has since been fixed by
  EnumLabelOrderTest and the shared model; stored label text remains open.
- Labels are stored in two forms. H2 and MySQL keep the quoted literal, such as
  `'A'`, while PostgreSQL and DuckDB enum domains keep the plain text. DDL generation
  accepts both, but a comparison between databases sees different labels. Decide one
  form together with the order change.
- Reporting the order needs an answer for each ALTER. PostgreSQL has no factory that
  alters an enum Domain; openGauss rewrites a column when its values change.

### Vector element kind

The property is used by Oracle (FLOAT32, FLOAT64, INT8, BINARY), Db2 (FLOAT32, INT8),
SAP HANA (REAL only) and SQL Server (FLOAT32, with FLOAT16 as a specific), and by the
HTML table page. Spanner keeps `vector_length` as a specific on an array column and is
not a consumer. No published Schema XML fixture has the property, so no XML upgrade
tool is needed; an entry in Upgrading is enough.

| Database | Half precision | Limit |
| --- | --- | --- |
| SQL Server 2025 | FLOAT16, a preview that needs `PREVIEW_FEATURES`; no such setting in Azure SQL ([documentation](https://learn.microsoft.com/en-us/sql/t-sql/data-types/vector-data-type)) | 3996 dimensions, 1998 for FLOAT32 |
| SAP HANA Cloud | HALF_VECTOR from 2025.15 (QRC 2/2025), according to the [SAP LangChain integration](https://github.com/SAP/langchain-integration-for-sap-hana-cloud/blob/main/langchain_hana/utils.py), which also uses `TO_HALF_VECTOR` | Not verified |

SapHanaCloud has no version boundary inside HANA Cloud, so HALF_VECTOR needs one.

### Consumers of a new TypeStructure kind

The renderers of DuckDB, ClickHouse and Databricks list every kind, so a new kind stops
the build until it is handled. These Databricks methods have a `default` branch that
accepts a new kind silently and must be reviewed: `containsScalar` in DatabricksTypes
and `hasConvertedMapKey`, `jsonType` and `convert` in DatabricksNestedTime. An older
sqlapp fails with "Invalid type structure" when it reads the new notation.

### Defects found on the way

- Fixed: H2 ROW field names lost their case and repeated spaces when they were read and
  recreated.
- Fixed: PostgreSQL and openGauss read the type of each column of a named type with a
  separate query. The column query now returns the qualified type name.
- Fixed on 2026-12-29: PostgreSQL function, function family and routine privilege
  readers use an invocation-local type catalog snapshot instead of querying each
  argument. PostgresRoutineQueryCountTest covers growing routine counts, empty
  results, duplicate arguments, unsigned OIDs and catalog failure propagation.
- Fixed on 2026-12-29: the openGauss B composite inventory failure was reproduced
  with enum/domain/array attributes. The B reader now reads the inventory
  separately and recreates types from batched attributes and collations.
  OpenGaussRoutineMetadataDockerTest verifies inventory, XML and recreation on
  6.0.0 and 7.0.0-RC3; see the [Docker record](roadmap-history.md#docker-follow-up).
- Fixed on 2026-12-29: openGauss B preserves backquoted type-name case, escaping
  and internal spaces during normalization and type matching. The local
  OpenGaussMetadataParsingTest reproduces the earlier uppercasing. Shared
  Schema XML normalization preserves these names before dialect attachment;
  the Docker follow-up verifies recreation with internal identifier spaces.

### Not verified

- Vertica: the official pages redirect to missing pages. Search summaries say that ARRAY
  and ROW are allowed in native tables from 23.3 at the latest, that SET holds scalars
  only and that MAP is for external tables. The first versions are unknown.
- HALF_VECTOR: dimension limit, HNSW support and its form in `SYS.TABLE_COLUMNS`.
- PostgreSQL, Oracle, Db2 and SQL Server behavior was not run.

## Evidence and decisions still requiring agreement

The following official sources informed the comparison; consulted 2026-12-27.
They describe vendor concepts, not implementation or live-test evidence:

- [H2 types](https://h2database.com/html/datatypes.html) and
  [H2 commands](https://h2database.com/html/commands.html): ROW/ARRAY/ENUM and
  Java alias/aggregate declarations. Declared MULTISET columns were tested and rejected.
- [PostgreSQL 18 CREATE TYPE](https://www.postgresql.org/docs/18/sql-createtype.html):
  distinct named composite and enum objects; not an equivalence to inline enums.
- [HANA vector types](https://help.sap.com/docs/hana-cloud-database/sap-hana-cloud-sap-hana-database-vector-engine-guide/real-vector-and-half-vector-data-types)
  and [client HALF_VECTOR support](https://help.sap.com/docs/SAP_HANA_CLIENT/f1b440ded6144a54ada97ff95dac7adf/8bb854b4ce4a4299bed27c365b717e91.html):
  precision and native transport need separate gates.
- [HANA graph reference, 2.0](https://help.sap.com/doc/21574acf46fe45a8ae9def213f2c4d9e/2.0.00/en-US/SAP_HANA_Graph_Reference_en.pdf):
  graph workspace as a table/column-bound object. This does not establish current
  knowledge-graph catalog coverage.
- [Spanner DDL](https://docs.cloud.google.com/spanner/docs/reference/standard-sql/data-definition-language),
  [graph schema](https://docs.cloud.google.com/spanner/docs/reference/standard-sql/graph-schema-statements),
  [change streams](https://docs.cloud.google.com/spanner/docs/change-streams) and
  [information schema](https://docs.cloud.google.com/spanner/docs/information-schema):
  native object distinctions, capture scope and catalog relationships.
- [Vertica MAP](https://docs.vertica.com/26.2.x/en/sql-reference/data-types/complex-types/map/),
  [table kinds](https://docs.vertica.com/26.3.x/en/data-exploration/table-types/) and
  [privilege inheritance](https://docs.vertica.com/26.1.x/en/admin/db-users-and-privileges/db-privileges/inherited-privileges/setting-privilege-inheritance-on-tables-and-views/):
  storage-specific type restrictions and independent inheritance behavior.

The following decisions need agreement. The recommendation is what this document
assumes.

| Decision | Options | Recommendation | Impact |
| --- | --- | --- | --- |
| Named enums | Keep Domain with ENUM; move to Type | Keep Domain; fix only the label-order difference | No XML or API change; the diff can report more changes |
| Persisted nested types | One compact attribute; compact plus child elements | One compact attribute with a `TYPE` root | Extends the notation; existing XML stays readable |
| Named-type reference | One `REF` without a kind; `TYPE` root plus the existing Domain attributes; references at any depth | `TYPE` root plus Domain attributes, without a catalog part; an omitted schema is the owner's | New notation inside `typeStructure`; existing documents stay valid |
| Vector element API | Keep DataType plus specifics; vector-specific element kind | Element kind, replacing the SQL Server specific | Incompatible for Db2, Oracle, HANA and SQL Server users of the property |
| Remote sources | New dialect object; extend DbLink/TableLink | Extend the links unless a property cannot fit | Optional properties on the shared links |
| View security | New property; reuse SqlSecurity | Reuse SqlSecurity | The Spanner specific is replaced |
| Relationships and capture | Core model; Spanner extension with shared references | Spanner extension until a second real consumer exists | Spanner specifics are replaced |
| External tables | Separate collection; descriptor owned by Table | Descriptor owned by Table | Oracle ExternalTable readers, DDL and XML change |
| Property graph | One shared shape; one per dialect | One shared shape, decided with phase 5 | New optional collection |

The first four belong to the first approval; decide the others with their phase.
Exact new XML/API names, catalog queries, feature introduction versions and
speculative future algorithms are implementation gates, not facts established by
this proposal. Acceptance of the architecture does not authorize external DB access
or administrative execution.
