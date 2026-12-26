# Bean declarations and audit values

[Development index](README.md) · [Java schema declarations](../gradle-plugin/java-schema.md) · [sqlapp-jdbc specification](sqlapp-jdbc-spec.md)

Status: stages 1a, 1b, 2 and 3 are implemented (2026-12-25). Audit values are
verified on embedded H2 and HSQLDB and, on 2026-12-26, on the opt-in Docker
databases listed in the [user guide](../data/sqlapp-jdbc.md#audit-values);
Databricks is unverified. See
[stage 2 implementation notes](#stage-2-implementation-notes) for decisions made
while implementing audit values. Text written as a proposal describes the design
before implementation. The existing Java declaration compiler and CREATE/diff SQL command remain the
entry points. Pagination, full-table SQL guards, logical deletion and tenant
filtering are separate future proposals, not delivery requirements here.

## Goal

Use the same Bean or record as the source of declared table structure and
application persistence policy. Compile structural declarations into the shared
Schema model; use existing SQL factories for CREATE and ALTER generation.
Runtime policies do not generate columns, defaults, triggers or DDL implicitly.
Neither client construction nor application startup applies schema changes.

“Source of truth” means authority over explicitly declared attributes within the
managed scope, not ownership of every object in the database. Undeclared baseline
objects and attributes remain intact. Supplementary Schema XML remains available
for advanced definitions; contradictory explicit declarations fail.

## Existing implementation and smallest extension points

| Area | Existing implementation | Extension |
|---|---|---|
| Table/column declarations | `DbTable`, `DbColumn`, `DbId`, `DbGenerated` | Reuse names, type resolution, nullability, defaults and identity |
| Keys and indexes | `DbUnique`, `DbIndex`, `DbForeignKey` | Keep ordered property references; add predicates, INCLUDE columns and explicit removal |
| Declaration compilation | `SchemaDeclaration`, `SchemaDeclarationCompiler` | Add CHECK and sequence declarations, compile to existing Schema objects |
| Generation and files | `GenerateJavaSchemaCommand`, `GenerateJavaSchemaTask` | Preserve the existing task, outputs and migration workflow |
| Optimistic locking | `DbVersion`, `EntityMapping.version` | Preserve existing conflict and generated-value contracts |
| Runtime object writes | `EntityBinding`, `EntityWriter`, `EntitySession`, `TreePlan` | Share one audit-value resolver across object write paths |

Primary changes belong in sqlapp-jdbc. Shared model or generator gaps belong in
sqlapp-core; vendor syntax stays in its dialect. File/report changes belong in
sqlapp-command and task properties in sqlapp-gradle-plugin. Spring adaptation
belongs in sqlapp-jdbc-spring and its starter only when needed. No new module
dependency is required by this design.

Index work is also a shared sqlapp-core behavior change, not only a Bean compiler
extension. `IndexCollection.find(Index)` currently falls back to matching key
columns, which can conflate indexes with different predicates or payloads.
Preserve qualified-table resolution and prioritize a matching index name across
the collection before considering structural fallback. A fallback must account
for ordered keys, uniqueness, index kind, predicate and order-independent INCLUDE
membership; do not let the first same-key index hide a later exact-name match.
Keep existing expression-comparison/provenance rules and do not invent semantic
equivalence. Ambiguous fallback matches must not be chosen by collection order;
report the ambiguity through the existing comparison/diagnostic mechanism or an
explicit validation error. Review callers in model diff, XML and direct SQL
generation, not just declaration duplicate detection.

`AbstractCreateIndexFactory`'s base rendering currently does not emit WHERE or
INCLUDE. Add shared capability validation or equivalent owning-dialect preflight
that covers ordinary factories and dialect overrides, so an unsupported target
cannot silently discard either feature. This applies to Schema XML and direct
Schema SQL generation as well as Bean generation. Supported overrides must
explicitly retain their behavior; a blanket base-class rejection must not disable
working dialects. Reuse existing capability/version hooks where possible and add
the smallest shared contract where absent. No new public support matrix is
implied by annotation syntax; document any shared API/error behavior changes.

## Declaration contract

Existing annotations retain their meanings. Do not add parallel annotations for
length, nullability or defaults already expressible by `DbColumn`. Unspecified,
explicitly set and explicitly cleared values must remain distinguishable. Existing
`noDefault` clears a default; omission preserves it. New clear operations must
use explicit state rather than overloading an empty string.

Resolve catalog/schema/table identity through the existing naming rules. Property
references use Java property names and resolve to mapped columns before generation.
No new getter-only mapping convention is introduced. Field and record component
annotations use runtime retention. Repeated declarations, inherited properties,
hidden properties and programmatic mappings follow existing binding validation;
conflicting definitions fail rather than depending on reflection order.

### Partial and filtered indexes

Extend the existing `DbIndex` with `String where() default ""` and
`boolean noWhere() default false`. The shared `Index.where` already represents
the predicate; no parallel model or separate index annotation is needed.
Currently `DbIndex` has neither element and directs partial-index users to
supplementary Schema. This is a proposed extension, not existing annotation support.

```java
@DbIndex(name = "ux_employee_active_email", properties = "email",
    unique = true, where = "deleted_at IS NULL")
```

The predicate is the trusted SQL expression after WHERE, using database column
names with author-supplied quoting, not Java properties, SQL templates or binds.
Store it without the WHERE keyword. Reject whitespace-only nonempty input, a
leading WHERE keyword, and simultaneous nonempty `where` and `noWhere`.
Do not translate arbitrary expressions between products or claim that offline
validation proves every server expression restriction. Reuse existing dialect
validation where available and clearly report remaining server validation.

| Declaration | Existing baseline index | New index |
|---|---|---|
| Both options omitted | Preserve its predicate | Full index with no predicate |
| Nonempty `where` | Set or replace the predicate | Partial/filtered index |
| `noWhere = true` | Explicitly clear the predicate | Full index with no predicate |

Preserve the baseline predicate even when replacing key columns or uniqueness;
changing those attributes must not accidentally clear an unstated condition.
Conflicting explicit supplementary predicates fail. Include predicates in index
comparison, duplicate detection, structural fingerprints and XML round trips.
Indexes with the same keys/uniqueness but different predicates are distinct;
do not reject them solely because their columns match. Follow existing model
comparison rules without inventing SQL semantic equivalence. Changing or clearing
a predicate must produce supported replacement/rebuild DDL, not silently leave
the old index. Review uniqueness failures and rebuild/locking risks using the
existing migration risk workflow.

Support depends on the target product/version and index kind. Examples of native
features are [PostgreSQL partial indexes](https://www.postgresql.org/docs/current/indexes-partial.html),
[SQL Server filtered indexes](https://learn.microsoft.com/en-us/sql/relational-databases/indexes/create-filtered-indexes)
and [SQLite partial indexes](https://www.sqlite.org/partialindex.html). These have
different predicate restrictions; they are not interchangeable capabilities.
Use the owning dialect's factories and version checks, including existing
Firebird and SQLite boundaries. Unsupported targets/index kinds must fail before
publishing runnable DDL; never omit the predicate or substitute an unfiltered
UNIQUE index. Do not emulate support through functional indexes in this delivery.

`unique = true` guarantees uniqueness only among rows satisfying the predicate.
It is not a whole-table unique constraint, an automatically valid foreign-key
target or an ordinary merge/insert-if-absent match key. Preserve current runtime
match-key validation; do not enable predicate-specific conflict targets implicitly.
Expression index keys and additional vendor options remain in supplementary Schema
for this stage. INCLUDE columns are specified below independently of predicates.

### Included columns

Extend `DbIndex` with `String[] includes() default {}` and
`boolean noIncludes() default false`. Entries are Java property names, resolved
to columns of the same table using the same rules as `properties`. Use existing
`Index.getIncludedColumns()` for nonkey columns; do not append them to key columns or
introduce another model. The current annotation lacks these elements, while the
Schema model and SQL Server index factory already support included columns.

```java
@DbIndex(name = "ix_employee_department", properties = "departmentId",
    includes = {"name", "email"}, where = "deleted_at IS NULL")
```

Here departmentId is the search key; name and email are covering payload columns.
The predicate is optional, and included columns need not occur in the predicate.
Resolve and quote all property-based names through the shared model/dialect.

| Declaration | Existing baseline index | New index |
|---|---|---|
| Both include options omitted | Preserve included columns | No included columns |
| Nonempty `includes` | Replace the included-column list | Set included columns |
| `noIncludes = true` | Explicitly remove all included columns | No included columns |

Reject nonempty `includes` together with `noIncludes`, blank/unknown/excluded
properties, duplicate resolved columns and overlap with key columns. Keep a
nonempty ordinary key list mandatory. Included columns are not part of uniqueness,
foreign-key identity or merge/insert-if-absent key matching. Fix or verify existing
duplicate-index detection so identical keys with different INCLUDE sets can coexist.
Preserve unspecified include lists during key/predicate changes, then validate
the effective result; an overlap introduced by a key change must fail, not silently
remove a payload column. Explicit supplementary conflicts fail.

Include payload membership in structural fingerprints, model comparison, XML,
dependency/drop checks and CREATE/diff SQL. Payload order has no key-order semantics;
compare membership independently of input order and produce deterministic output
using ordinal column-name order (case-sensitive, locale-independent) within the
resolved table, not table ordinal position. Normalize included-column order consistently
on baseline and candidate copies without mutating inputs, so order-only changes
do not rebuild indexes. Membership changes require supported replacement/rebuild
DDL and the existing risk review; no silent omission or promotion to key columns.

SQL Server's initial target is a rowstore nonclustered index, with optional WHERE.
Validate the target version, index kind and included-column types in the owning
dialect. Reject clustered/columnstore combinations and unsupported payload types;
follow [SQL Server's included-column restrictions](https://learn.microsoft.com/en-us/sql/relational-databases/indexes/create-indexes-with-included-columns).
Keep existing explicit index-kind settings from baseline/supplements. When a new
SQL Server index has no kind specified, resolve INCLUDE to rowstore nonclustered
and report that resolution; do not silently change an explicitly incompatible kind.
Other products can use the same annotation only when their dialect/version/index
kind supports equivalent nonkey semantics and has tests. Fail unsupported targets
before emitting runnable DDL; no automatic emulation or new support claim follows
from the annotation alone.

Implemented (2026-12-24), stage 1b:

- `DbIndex` has `where`, `noWhere`, `includes` and `noIncludes` with the tables
  above. A declared index starts from a clone of the baseline index, so its kind,
  vendor options and unstated predicate or payload survive key and uniqueness
  changes. A new predicate is checked against the baseline like a CHECK
  condition, with the same provenance rule and `EXPRESSION_AS_WRITTEN` and
  `EXPRESSION_REPLACED` notes. Included columns are written in ordinal column-name
  order. Duplicate detection compares keys, uniqueness, predicate and included
  columns as a set.
- `IndexCollection.find` first matches a name anywhere in the collection, then
  falls back to the one index of the same keys, uniqueness, kind, predicate and
  included columns; several candidates match none. It is also the duplicate check
  of `addAll`, so same-key indexes that differ in predicate or payload are no
  longer dropped there. `Index.equals` compares included columns as a set, so
  their order alone changes no SQL. A column rename now also renames included
  column references; it previously renamed the key columns a second time instead.
- `AbstractCreateIndexFactory.handlesWhere(Index)` and `handlesIncludes(Index)`
  state whether a factory writes or rejects the feature itself. The base
  `createSql`, `addObjectDetail` and every dialect override of `addObjectDetail`
  call `checkFeatures`, which rejects what the factory would leave out. This now
  rejects instead of dropping on H2, HSQLDB, MySQL and MariaDB (predicates),
  Oracle, SAP HANA, Informix, Access, Db2 for Linux, UNIX and Windows, PostgreSQL
  before 11 (included columns), SQL Server 2000 (both) and 2005 (predicates), and
  Dr.Sum (included columns);
  dialects that already wrote or rejected a feature keep their behavior and
  messages. The compiler generates the index SQL with the target dialect, so the
  failure is a declaration error.
- Deviation: no note reports that SQL Server makes an index with included columns
  and no kind nonclustered; sqlapp leaves the kind unset and the database default
  applies.

### CHECK constraints

Proposed repeatable type annotation: `DbCheck(name, expression)`. Both elements
are required and nonblank. The expression is trusted SQL using resolved database
column names, not Java property substitution or bind parameters. Quoting remains
the author's responsibility inside the expression. Store it in the existing CHECK
constraint model; the dialect generates surrounding DDL. Do not execute expressions
while compiling or claim cross-database equivalence. Duplicate names, conflicting
supplements and unsupported target capabilities fail with object-specific diagnostics.

Implemented (2026-12-24): `DbCheck`, compiled by `SchemaDeclarationCompiler` into
`CheckConstraint`, with the report codes `EXPRESSION_AS_WRITTEN` and
`EXPRESSION_ON_RENAMED_TABLE` and the user guide in
[Java schema declarations](../gradle-plugin/java-schema.md#check-constraints).
A leading CHECK keyword is rejected. A baseline CHECK of the same name is kept when
`ExpressionTexts` judges the text `SAME_TEXT`; `TEXT_DIFFERENT` or a baseline
without an expression fails. With a verified `baselineReportFile`
(`BaselineProvenance.DECLARATION_CANDIDATE`), a `TEXT_DIFFERENT` condition of a
constraint that the previous scope manages replaces the constraint and reports
`EXPRESSION_REPLACED`; any other baseline is exported/unknown. No dialect
capability check exists yet: generation relies on the SQL factories, and products
that accept but do not enforce CHECK (for example MySQL before 8.0.16) are not
detected.

SQL predicate and CHECK expression text is preserved as authored. `nameCase`,
property-to-column mapping and column rename declarations do not rewrite identifiers
inside these opaque expressions. Authors must use the final target column names
and quoting. Report this responsibility with the resolved column names whenever
an expression is declared; do not pretend heuristic identifier rewriting is safe.

When `columnRenamesFile` is used, mapped index keys and INCLUDE references must
resolve to renamed columns in the candidate, including INCLUDE lists inherited
from the baseline. Extend or verify the existing rename/reference machinery rather
than merely changing serialized names. Preserve includes, object identities and
dependency ordering, and never mutate the input baseline. Revalidate key/payload
overlap after renames. WHERE/CHECK strings are not rewritten: authors must update
them to the final column names. Emit a manual-review finding whenever a renamed
table also has retained or declared opaque WHERE/CHECK expressions; list the rename
pairs and affected objects without pretending text search proves dependency or
validity. Apply the expression-baseline rules below to changed expression text.

### Sequences

Proposed repeatable type annotation: `DbSequence(name, schema, catalog, start,
startSpecified, increment, incrementSpecified)`. Only the name is required;
schema/catalog follow the declaring table when omitted. Use `long start() default 0`,
`boolean startSpecified() default false`, `long increment() default 0` and
`boolean incrementSpecified() default false`. A true specified flag makes its
value explicit, including zero or negative values where the target permits them.
A nonzero value without its specified flag is invalid, not silently ignored.
An explicit zero increment is invalid. The numeric defaults are inert when their
flags are false; no numeric value is reserved as a sentinel. For existing sequences,
unspecified attributes preserve the baseline. For new
sequences use the shared model's documented target defaults and report the resolved
values. Advanced bounds, cache and cycle settings remain in supplementary Schema
XML for the first delivery. Deduplicate identical shared sequence declarations;
reject conflicting ones across Beans.

Stage 1 also extends `ManagedScope` and `managed-scope.yaml` with a schema-level
sequence list keyed by catalog, schema and name, independent of managed tables.
Record each sequence once, not once per declaring Bean. A reference to an existing
sequence does not acquire ownership; only an explicit declaration manages it.
Extend `SchemaDrop.Kind` with `SEQUENCE`: its qualified identity uses catalog,
schema and name, and its table field must be absent. Update validation, factories,
diagnostics and YAML serialization rather than inventing a dummy owning table.
Use format version 2 for managed scope output and sequence-capable `dropsFile`
input; read version 1 scope as having no managed sequences and retain version 1
drop input for existing kinds. Reject unknown versions. Version 2 sequence drops require a name and forbid a table;
keep existing table/object drop records readable without reinterpretation.

Without `completeScope`, removing a sequence declaration does not drop it. With
`completeScope`, a previously managed sequence becomes a drop candidate only when
no current Bean declares it. A surviving reference from any candidate column,
default or known dependency blocks either an explicit or automatic drop; report
the dependent object rather than cascading. Shared sequences remain while any
Bean declares them. Unknown dependencies in opaque SQL require a manual review
finding; absence of a modeled dependency is not proof that the drop is safe.
DDL ordering must remove approved dependent objects before their sequence and
create sequences before dependent tables/defaults. Sequence drops use the same
reviewed migration and risk-diagnostic workflow as other destructive changes.

Extend `DbGenerated` with optional `sequence` identification. Resolve it uniquely
against declared, baseline or supplementary sequences, preserving catalog/schema
identity. Reject ambiguous names, missing sequences and identity-plus-sequence.
The association feeds the existing column/sequence model and runtime generator;
an unsupported dialect/default-generation combination fails rather than silently
changing to identity or generating a per-row SELECT. Do not reset a live sequence
from a declared start or diff its changing next value during normal ALTER generation.

Implemented (2026-12-24): `DbSequence`, `ManagedScope.sequences()` with
`ManagedSequence`, `SchemaDrop.Kind.SEQUENCE` and `SchemaDrop.sequence(...)`, and
version 2 of `managed-scope.yaml` and `dropsFile` in `JavaSchemaFiles`, with the
user guide in [Java schema declarations](../gradle-plugin/java-schema.md#sequences).
Declarations are applied after the supplements; a value that a supplement states
differently is an error. A specified start of a sequence in the baseline is kept
and reported as `SEQUENCE_START_KEPT`; unstated values of a new sequence are
reported as `SEQUENCE_DATABASE_DEFAULTS`. The capability check asks the dialect
for CREATE SEQUENCE SQL instead of `supportsSequence()`, which Cockroach,
Firebird, HSQLDB, Spanner and Vertica do not override. Known uses are columns
naming the sequence, defaults and formulas mentioning its name, and statements or
definitions of other schema objects mentioning it; they block a drop. Ordering
differs from this proposal: dialects order schema diffs differently (the shared
`AbstractAlterSchemaFactory` emits sequence changes before tables, and
PostgreSQL moves every DROP first), so a drop also fails when the same run removes
the uses, and the user drops the sequence in a following migration. CREATE needs
no change: sequences already precede tables. Generating CREATE SQL for an unnamed
Schema no longer emits a bare `CREATE SCHEMA` in the shared factory. Of the
dialect overrides, those of `addCreateObject` (ClickHouse, Cockroach, Databricks,
MySQL, Oracle) and PostgreSQL's `addCreateSchema` go through it; Spanner and
Informix already emit nothing; SQLite still rejects an unnamed schema with an
actionable error, so it needs a `defaultSchema` such as `main`.

`DbGenerated(sequence)` takes `NAME` or `SCHEMA.NAME`. It is resolved after the
sequence declarations, in the table's schema first and then in all schemas, with
an exact-case match preferred among case-insensitive ones; unknown, ambiguous and
identity-plus-sequence references fail. The column gets `sequenceName`, and
`sequenceSchemaName` only for another schema; `EntityWriter` now uses that schema
when it fetches values. When the dialect has no sequence preallocation, the
column must appear with the sequence in the dialect's CREATE TABLE SQL (a
default, or HSQLDB's `GENERATED BY DEFAULT AS SEQUENCE`); otherwise compilation
fails instead of inserting NULL. Preallocation does not add a database default.

## Audit-value annotations

Proposed field/record-component annotations: `DbCreatedAt`, `DbUpdatedAt`,
`DbCreatedBy`, `DbUpdatedBy`. Each has a `source` of `APPLICATION` (default) or
`DATABASE`. They designate semantics, not fixed column names. Permit at most one
property per role per entity, and at most one audit role per property. Reject
combined created/updated roles, incompatible sources, version fields, identity
fields and transient/relationship properties.

For application timestamps, use one captured instant per high-level write call
or tree root batch. A root batch includes all its roots and their descendants;
they share the same captured instant, including batchInsertTree. Different root
batches may capture different instants. Derive supported Java temporal values through shared converters
and a proposed client builder `auditClock(Clock)`, defaulting to
`Clock.systemDefaultZone()`. Use that clock's zone for local time values; do not
introduce a second independent audit-zone setting. Initially support `Instant`, `OffsetDateTime` and
`LocalDateTime`; reject unsupported property types at build time. Timestamp
precision remains a structural column declaration. The default clock uses the
JVM default zone at clock creation, so local values can differ between hosts;
configure the clock explicitly when deployment-independent local times are needed.
Resolve each application timestamp to the actual column precision and the owning
dialect/driver's temporal representation before binding. Use that dialect's existing
rounding/truncation policy, including carry into the next second, not a new global
truncation rule. Return and write back exactly that effective bound value, including
caller-supplied created timestamps. Missing precision/normalization support fails
before execution for application timestamp roles rather than promising a value
equal to stored data without evidence. This introduces no global converter-policy
change. Test actual storage round trips for each claimed temporal route; timestamp
zone/offset normalization must be included when the server does not preserve it.

For application actor values, add optional client builder configuration
`auditActorProvider`, evaluated once per call or root batch. No provider is needed
unless an executed operation requires an actor role. A missing/null actor or failed
conversion fails before that unit executes SQL; never substitute a fictitious user.
The provider runs on the calling transaction thread; no implicit async context.

Initially allow actor properties of type `String`, `UUID`, `Byte`, `Short`,
`Integer`, `Long`, `BigInteger` or `BigDecimal`, using shared `Converters` and
their existing conversion policy. Reject other actor types and all primitive
audit properties at build time: zero is not an unspecified creator. Validate the
declared target type at build time and the provider's actual value at execution.
A non-null application-created actor value is preserved and needs no provider;
request an actor only if some effective assignment needs it. Updated actor roles
always need a provider. Database-source roles never invoke the clock or provider.

### Programmatic mapping

Stage 2 adds `EntityMapping.createdAt`, `EntityMapping.updatedAt`,
`EntityMapping.createdBy` and `EntityMapping.updatedBy`. Each accepts a property
name and optional `AuditSource`, defaulting to application source, and compiles to
the same policy as its annotation. An explicit setting replaces the annotation
for that role, following existing programmatic-mapping precedence; validate the
effective combined policy, not the discarded role. Missing properties, incompatible
roles and invalid types fail identically on both paths. These settings configure
the mapping once, not a per-call bypass. Generic role removal and a general
structural fluent API are deferred; keep existing supplementary Schema support.

### Value precedence and operations

| Operation | Created roles, application source | Updated roles, application source |
|---|---|---|
| Insert / batch insert / tree insert | Fill only when supplied value is null | Always set current value |
| Update / batch update / tree update | Omit from SET; preserve stored value | Always set current value |
| Delete / batch delete / tree delete | No fill | No fill |
| Merge | Initially reject any audit-enabled entity | Initially reject any audit-enabled entity |
| insertNotExists / batchInsertNotExists | Initially reject any audit-enabled entity | Initially reject any audit-enabled entity |

Created and updated roles must use separate properties, on both annotation and
programmatic paths; combined roles fail at build time.
Do not infer insert/update branch from an UPSERT affected count. Branch-aware merge
support is deferred until every supported route can preserve created values.
Audit-enabled merge validation happens before acquiring an execution connection.
The same preflight rejection applies to both insert-if-absent APIs, including
database-source roles: they currently return no generated values, and skipped
inputs must not receive fictitious inserted audit values. Supporting this operation
later requires a separate result/writeback contract, not ordinary insert semantics.

Audit fields are an explicit exception to ordinary mapped-state writing. The
annotation authorizes replacement of an updated value even if the caller supplied
null or a previous timestamp. Other properties retain explicit-null semantics.
`SqlappJdbcClient.updateColumns` adds updated audit assignments even when not selected; attempts
to update a created-only property fail. Audit policies cannot be disabled through
a per-call bypass in the first delivery. Historical imports that must preserve
audit values use a distinct DTO/entity class without audit roles, registered in a
separate client if needed. A second mapping of the same annotated class does not
remove its roles, and the client registers mappings by class. Database-source roles
are suitable only when database-managed values, rather than supplied historical
values, are intended. They are not an escape hatch for historical-value insertion.

Database-source audit properties are omitted from INSERT and UPDATE, allowing
existing defaults/triggers to supply values. The annotation does not create these
objects or prove that they exist. Report that responsibility during declaration
compilation. Database-source roles are omission policies, not generated-key
retrieval declarations. Reject combination with `DbGenerated` or programmatic
generated-property designation on that audit property, as well as identity or
version roles; this keeps the first delivery's omission/readback contract explicit.
Neither INSERT nor UPDATE requests audit-value readback through generated keys,
RETURNING or an extra SELECT. Do not report an input/stale property value as a
confirmed database audit value, and leave that property unchanged in the Bean.
Ordinary reads may map these properties; explicitly reread when current database
audit values are required. Independent identity/key readback remains unchanged.

### WriteOptions compatibility

Validate options against the effective mapping before obtaining an execution
connection or invoking audit suppliers, for single, batch and tree writes alike.

| Setting | Application-source audit property | Database-source audit property |
|---|---|---|
| `WriteOptions.useDatabaseDefault` naming the property | Reject | Allow; omission remains unconditional |
| `WriteOptions.defaultWhenNull` naming the property | Reject, including non-null input | Reject; conditional omission contradicts unconditional database ownership |
| `WriteOptions.preserveGeneratedValues` | Does not override audit rules; ordinary generated-key rules still apply | Allow for independent generated keys; audit properties remain omitted and supplied audit values are never preserved |
| `SqlappJdbcClient.updateColumns` naming the property | Updated role allowed; created-only role rejected | Reject explicit assignment; otherwise omit |
| `WriteOptions.updateColumns` | This is the merge-only setting; audit-enabled merge is rejected | Same rejection |

The two selected-column APIs are distinct. Database defaults and generated-value
preservation never silently override annotation or programmatic audit ownership.
Existing unrelated option validation remains in force; the table adds audit
compatibility rules rather than enabling options on previously unsupported operations.
Options not listed, including `matchKey` and `expectOne`, retain their existing
validation and result semantics. They cannot enable rejected audit operations.

SQL text updates/calls, File Import and Java bulk input do not evaluate entity
audit annotations. Input APIs targeting an application-audited mapping reject
that mapping before execution instead of silently bypassing the policy. Database
audit fields on input APIs must be absent from input column mappings, or validation
fails; database management then follows normal omitted-column rules.

### Results, transactions and preparation

Resolve effective values without mutating entities before execution. Existing
preparation APIs apply to SQL templates/queries only and do not inspect entity
audit policies. Object-write preparation is outside this proposal; there is no
existing object-write prepare API to extend. If one is proposed later, it must
represent unresolved audit requirements without invoking the actor provider or
consuming the execution clock snapshot, or explicitly reject that preparation.

Publish effective application audit values through the existing generated-value
result mechanism, including for records. Mutate writable Beans only after the
same success boundary used by generated keys/version values. A later rollback of
a caller-owned transaction cannot restore in-memory values automatically; retain
existing pending/rollback reporting and document rereading. Failed writes must not
publish unconfirmed values. Earlier successful tree root batches retain their
reported status and values if a later batch fails. Application timestamps do not
purport to be database commit timestamps.

## CREATE and ALTER workflow

Continue using `generateJavaSchema` or `GenerateJavaSchemaCommand` with Bean
classes, optional baseline, previous managed scope and supplementary XML.

1. Validate declarations and compile a candidate Schema without connecting to a DB.
2. Resolve the target product/version and validate generation capabilities.
3. Generate CREATE for a new scope or diff SQL against the supplied baseline.
4. Emit existing candidate XML, SQL, managed scope and structured report for review.
5. Run the existing `diagnoseDdlRisk` path on baseline/candidate with the same
   target and rename settings; review its findings and explicit data remediation.
6. Apply reviewed artifacts through the existing versioned migration commands.

### Declaration, snapshot and live database

Keep three states distinct: current Beans compile to the desired candidate;
`baselineFile` records the chosen structural comparison snapshot; the live database
is the actual deployment state. The previous reviewed `candidate-schema.xml` or
an exported Schema XML can be the next baseline. An exported baseline can include
unmanaged objects; the existing overlay rules preserve them. Record baseline
provenance and fingerprint without pretending a previous candidate is a live export.
`managedScopeFile` records ownership, not schema structure or proof of deployment.
Commit the reviewed candidate and scope together; generation alone does not mark
a migration applied. Do not add another EF-style snapshot format or change the
baseline automatically. Offline diffs do not verify live drift; use the existing
migration verification workflow explicitly. This does not implement the separately
deferred registered-Schema checking feature in sqlapp-jdbc.

### SQL expression baselines and database rewriting

The existing `SchemaDriftAnalyzer` classifies unequal DEFAULT/CHECK/index-predicate
text as `INDETERMINATE`, not proof of semantic drift. That is verification behavior,
not SQL normalization and not a rule currently used by diff SQL generation.
Do not claim the DDL risk analyzer or ordinary diff already suppresses such changes.

That classification is the shared sqlapp-core component `ExpressionTexts`
(implemented). For a changed property of a column, constraint, index or view it
returns `NOT_EXPRESSION`, `SAME_TEXT` or `TEXT_DIFFERENT` with both texts.
`SchemaDriftAnalyzer` uses it with unchanged findings, and the Bean generation
rules below must use the same component, so verification and generation agree on
what an expression-text difference is. Do not add a second classifier in
sqlapp-jdbc or sqlapp-command.

When managing existing WHERE or CHECK expressions, use the previous reviewed
declaration candidate as the baseline for change generation. Introduce optional
`baselineReportFile` in the command/task to identify that provenance by the prior
generation report's candidate fingerprint and compatible report version; mismatches
fail. With no matching report, treat baseline provenance as exported/unknown,
not as a declaration snapshot based on a filename. This adds no snapshot format.

For exported/unknown baselines, if an existing managed expression differs only
in text, or text differs together with other changes to that object, report
`INDETERMINATE` with both texts and block publication of runnable change SQL.
Do not guess equivalence or drop the expression change while emitting the rest.
The author must reconcile the expression in a reviewed declaration snapshot and
establish its provenance, or perform a separate explicit reviewed migration.
An export with no conflicting managed expression, or creation of a new expression
object, remains a valid bootstrap baseline. Produce a candidate and diagnostic
report where possible on failure, clearly marking that no executable plan was
published; an old SQL artifact must not be mistaken for a fresh successful output.

With a verified previous declaration candidate, intentional expression changes
generate the ordinary supported DDL; do not convert all text changes into warnings.
After deployment, compare a live export through the existing drift verification
path and retain its indeterminate findings for review. Regenerating from the
unchanged declaration candidate must emit no DDL even if the server rewrote the
expression. This is a Bean-generation boundary rule, not a global change to diff
semantics or proof that live text differences are harmless.

Implemented (2026-12-24) for CHECK constraints: `BaselineProvenance`,
`SchemaDeclaration.compile(baseline, scope, provenance)`, the command/task
`baselineReportFile`, and `baselineProvenance` plus `baselineReportSha256` in the
report. The report must be a `sqlapp.java-schema-report` of format version 1
whose recorded `candidate-schema.xml` SHA-256 equals the baseline with LF line
ends. An intended change applies only to an expression in the previous managed
scope; an unmanaged expression of a candidate baseline is treated as exported.
On a compile or SQL failure the command writes only a `FAILED` report with
`executablePlan: false`, the stage, errors and the notes found so far, plus
`partial-candidate-schema.xml` when there is a candidate; it removes the earlier
candidate, scope and SQL, and a `FAILED` report is not accepted as
`baselineReportFile`. Configuration errors still write nothing.

Using the shared classifier for general `diffSchemaXml` SQL and in `DdlRiskAnalyzer`
is a separate follow-up decision. It changes existing diff and risk outcomes
outside Bean declarations and needs its own compatibility notes. Until then, the
`diagnoseDdlRisk` findings of step 5 do not classify text-only expression
differences, and the declaration report says so.

The database, not hand-written per-product rules, resolves its own rewriting.
A later proposal can extend the existing disposable-database rehearsal
(`rehearseDdl`): create the declared objects with their dependencies, read them
back through the dialect's MetadataReader and record the stored text keyed by
product, major/minor version and declared-text fingerprint. With that record, a
text-only difference becomes a decided equal or changed outcome for both
generation and drift verification. Its accuracy depends on each reader returning
expressions without loss, so per-dialect read-back tests on real engines are the
main cost; they need explicit authorization. Offline normalization stays the
existing trivial one: whitespace outside single- or double-quoted text, whitespace
next to parentheses and commas, and parentheses enclosing the whole expression.
It does not recognize comments or bracket/backtick identifiers. Do not add further
offline rules such as removing inner parentheses, changing case or rewriting
literals or casts.

Preserve undeclared objects and unspecified attributes. Removing an annotation,
property or class alone is not a DROP. Drops use existing explicit declarations
or opt-in `completeScope` with previous ownership. Never infer renames; use the
existing separate column rename declarations, not a rename annotation in Beans.

Adding NOT NULL columns to populated tables, tightening nullability, reducing
length/precision, changing types or adding uniqueness needs risk diagnostics.
A Java initializer, audit annotation or DB default is not evidence that existing
rows are valid. Do not invent backfill values or execute a COUNT during offline
generation. `GenerateJavaSchemaCommand` continues to generate candidate, SQL,
scope and declaration reports; it does not acquire a new risk engine or query
live data. Delegate DDL risk findings to the existing `diagnoseDdlRisk` command.
The declaration report records unresolved data preconditions and the need to run
that separate diagnostic; it must not imply those conditions were verified.
Unsupported DDL fails generation. Data remediation is an explicit reviewed migration
step, and existing migration risk/approval policy controls application. Baseline
comparison is not live drift verification; retain that distinction in reports.

Extend the report with resolved structural declarations, per-property audit roles
and sources, provenance, diagnostic codes, capability gaps and required manual
steps. Keep baseline, candidate, scope and configuration fingerprints. Separate
structural identity from runtime-policy identity so an actor/provider change does
not appear as a schema change. Replace `SchemaDeclaration.fingerprint()`'s current
package-wide annotation inclusion with an explicit structural projection: include
structural annotation elements and effective structural mapping settings, exclude
audit roles and runtime-only metadata such as `DbVersion` unless they contribute
an actual structural declaration. Do not hash an entire mixed-purpose annotation
or `EntityMapping.describe()` indiscriminately. Track effective audit roles/sources
in a separate runtime-policy fingerprint. Provider/clock implementations and captured
values are excluded from structural identity; the runtime-policy fingerprint does
not claim to identify arbitrary provider implementation code. Version the fingerprint
algorithm in reports and document the one-time identity change on adoption.
Do not serialize actor values or provider secrets.
Equivalent inputs produce deterministic artifacts; no timestamps or personal paths
are added to generated configuration fingerprints.

Implemented (2026-12-24) for the structural part: `structuralFingerprint()` with
`FINGERPRINT_VERSION` 2 replaces `fingerprint()`. Per mapping it hashes the type
name, table, schema and catalog; the type's `DbTable`, `DbUnique`, `DbIndex`,
`DbForeignKey`, `DbCheck` and `DbSequence`; and for each property that becomes a
column, its name, Java type, mapped column name, id position, generated flag and
its `DbColumn`, `DbId` and `DbGenerated`. Annotation values are hashed element by
element, not by `toString()`. `DbVersion`, `DbChildren`, excluded properties'
annotations and `describe()` are not hashed; excluding a property is hashed by
leaving it out. Report format version 2 records `structuralFingerprint`,
`fingerprintVersion` and `status`; version 1 reports are still accepted as
`baselineReportFile`. The runtime-policy fingerprint arrives with the audit
annotations of stage 2, which are its only input.

## Example

The new annotations below are proposed. Existing column/default/version
annotations are reused; application timestamps do not imply DB defaults.

```java
@DbTable("employee")
@DbCheck(name = "ck_employee_salary", expression = "salary >= 0")
@DbIndex(name = "ix_employee_name", properties = "name",
    includes = "updatedBy", where = "salary IS NOT NULL")
public class Employee {
    @DbId
    @DbGenerated(identity = true)
    Long id;

    @DbColumn(length = 100, nullable = DbNullability.NOT_NULL)
    String name;

    @DbColumn(length = 12, scale = 2)
    BigDecimal salary;

    @DbCreatedAt
    @DbColumn(scale = 6, nullable = DbNullability.NOT_NULL)
    LocalDateTime createdAt;

    @DbUpdatedAt
    @DbColumn(scale = 6, nullable = DbNullability.NOT_NULL)
    LocalDateTime updatedAt;

    @DbCreatedBy
    @DbColumn(length = 100)
    String createdBy;

    @DbUpdatedBy
    @DbColumn(length = 100)
    String updatedBy;

    @DbVersion
    Long version;
}
```

## Delivery and acceptance

| Stage | Scope | Required verification |
|---|---|---|
| 1a | CHECK, sequence declarations, scope/drop v2, structural fingerprints, shared expression-text classifier and expression-baseline provenance | Extend `SchemaDriftAnalyzerTest` (unchanged findings), `SchemaDeclarationTest`, `GenerateJavaSchemaCommandTest`, `GenerateJavaSchemaTaskTest`; CREATE/re-read for supported features on embedded H2/HSQLDB and dialect SQL/version boundary tests |
| 1b | Index predicates/INCLUDE, shared index matching/capability validation and rename interactions | Extend declaration/command/task tests plus sqlapp-core index/diff/DDL regression tests and affected dialect SQL/version tests |
| 2 | Shared audit resolver, annotation/programmatic mapping, single/batch object CRUD and results | Beans/records, explicit/null values, combined-role rejection, selected updates, actor errors, clock/zone/precision, database omission and invalid policy tests |
| 3 | Tree integration, bulk/import rejection, Spring transaction behavior and reports | Root-batch capture, rollback/partial failure, immutable values, version conflicts, bounded batch behavior and provider invocation counts |

Stages 1a and 1b are separate implementation/PR units; 1b builds on 1a's structural
fingerprint and expression-baseline contracts. Audit implementation can follow 1a
without waiting for the index delivery if it does not use 1b APIs. Stage 1 references
below mean the applicable substage, not a requirement to merge both in one PR.

Each stage includes English/Japanese guides and examples. Preserve existing
compiler coverage for ambiguous names, composite keys, supplement conflicts,
baseline immutability, explicit drop/rename, managed scope and deterministic
output. Verify that unchanged structural declarations produce no DDL even when
runtime policies change. Test offline generation performs no connection or actor
provider access, and that invalid policies fail before their SQL execution unit.
Add tests for insert-if-absent rejection without provider calls or entity mutation,
the full option compatibility table, actor primitive/type rejection and matching
annotation/programmatic behavior. Verify an audit-only change leaves the structural
fingerprint and DDL unchanged while changing the runtime-policy fingerprint.
Test version 1 scope reading, version 2 round trips, unknown-version rejection,
shared sequence ownership, explicit/drop-by-scope dependencies and DDL ordering.
Index tests cover predicate set/preserve/replace/clear, key changes with an
unstated predicate, invalid inputs and supplement conflicts, distinct predicates
on identical keys, XML/fingerprint stability and predicate-only diff SQL.
Add supported/unsupported product-version and index-kind cases; no test may
silently accept dropped predicates. Keep partial unique indexes excluded from
whole-table key validation. Test PostgreSQL/SQL Server/SQLite/Firebird SQL as
applicable and separately record actual-engine recreation evidence; H2/HSQLDB
tests alone do not establish partial-index support.
INCLUDE tests cover set/preserve/replace/clear, unknown/duplicate/key-overlap
properties, supplement conflicts, preserved lists across key changes, equal keys
with different payloads, order-only stability and payload-only diff SQL. Extend
`SqlServerCreateIndexFactoryTest` with INCLUDE plus WHERE and quoted names; verify
unique key matching excludes payload columns. Test unsupported version/kind/type
diagnostics and included-column dependency ordering. SQL generation tests do not
claim real SQL Server recreation; report authorized engine tests separately.
For 1b, add shared regression coverage in `IndexTest`, `IndexTest2`,
`DbObjectDifferenceTest`, `ColumnRenameDeclarationsTest` and
`CreateIndexFactoryTest` as applicable, with focused new matching tests if needed.
Cover same keys/different names and predicates/payloads, exact-name precedence,
ambiguous fallback, unchanged ordinary indexes and unchanged snapshots without DDL.
Run the changed tests first, then sqlapp-core, sqlapp-jdbc and directly affected
dialect/command/plugin tests; widen to callers of shared matching when the impact
analysis identifies them. Test base-factory and override paths for both supported
generation and unsupported-feature failure without lost clauses. Test renamed
INCLUDE references from declarations and baseline, key/payload collisions,
unchanged input baselines, explicit expression updates and mandatory manual-review
findings for opaque expressions on renamed tables. SQL generation/metadata-reading
checks remain separate; no external database execution is implied by these tests.
Stage 1 also tests rewritten PostgreSQL-style parentheses and SQL Server-style
brackets/parentheses in exported predicate/CHECK baselines: report indeterminate,
publish no runnable SQL and do not declare equivalence. Verify bootstrap exports
without conflicting expressions, snapshot/report mismatch rejection, unchanged
candidate regeneration without DDL, and intentional snapshot expression changes
with DDL. Add actual-engine readback/verification/regeneration cases for claimed
engines, separately authorized; fixture text alone is not real-engine evidence.
Test the shared expression-text classifier directly, verify that existing
`SchemaDriftAnalyzerTest` findings stay unchanged after the move, and verify that
Bean generation and drift verification classify the same fixtures identically.
Keep whitespace inside quoted literals and double-quoted identifiers significant,
and keep case and inner-parenthesis differences as `TEXT_DIFFERENT`.
Test sequence flag/value combinations including explicit zero start, negative
start/increment, invalid zero increment and unstated baseline preservation.
Stage 2 tests combined-role rejection, historical DTO insertion preserving audit
values, database-source INSERT/UPDATE with no audit readback and independent
identity preservation. Test subsecond precision boundaries and carry, the same
effective timestamp in binds/results/Beans, timezone normalization and the shared
root/descendant clock snapshot. Verify database-source omission does not invoke
providers and option defaults remain unchanged.
Test a previous candidate used as baseline independently of the managed scope,
and report that offline generation and risk diagnostics do not establish live drift
or populated-table data validity. Keep SQL-only preparation behavior unchanged.
CHECK and sequence generation must be recreatable on each claimed dialect/version;
embedded tests do not certify other engines. External DB tests need explicit
authorization and remain separately reported.

### Stage 2 implementation notes

Stages 2 and 3 were implemented on 2026-12-25 and verified on embedded H2 and
HSQLDB only (`AuditH2Test`, `AuditHsqlTest`, `AuditTreeH2Test`, `AuditTreeHsqlTest`,
`AuditDeclarationTest`, `SpringAuditTest` and `GenerateJavaSchemaCommandTest`).
Decisions:

- No dialect had a bind-time fractional-seconds policy. The client rounds an
  application timestamp half up, with carry, to the column's fractional digits:
  `Column.length` capped at the dialect type's maximum, or else the dialect type's
  default. When neither is known, the write fails with `UNSUPPORTED` before any SQL.
  Binding a value that the column can hold exactly makes the reported value the
  stored value regardless of the database's own rounding.
- Application timestamps require `LocalDateTime` on a `TIMESTAMP` column and
  `Instant`/`OffsetDateTime` on a `TIMESTAMP_WITH_TIMEZONE` column, checked when the
  client is built. Vendor `DATETIME`-family types and zone-less `Instant` columns are
  rejected rather than relying on implicit JVM-zone conversion. Database-source roles
  have no column-type restriction.
- Servers that normalize the offset of `TIMESTAMP WITH TIME ZONE` (for example
  PostgreSQL) store the same instant but return another offset; the reported
  `OffsetDateTime` keeps the clock's offset. This route is not verified.
- The actor provider is `Builder.auditActorProvider(Supplier<?>)`. For object writes
  the clock and the provider run once per call on the calling thread, after the
  transaction check and before any SQL, so a missing transaction is reported as
  `TRANSACTION_REQUIRED` without calling the provider, and with Spring the provider
  runs inside the transaction. Their failures report the transaction outcome like
  other write failures (`ROLLED_BACK` on an owned connection, `PENDING` on a
  borrowed or Spring one). Precision is resolved after the dialect is known, before
  sequence preallocation or any statement.
- Updates whose affected count is not exactly 1, including `SUCCESS_NO_INFO`,
  publish and write back no audit values.
- Tree writes and entity sessions capture one time and actor per root batch in the
  tree executor's before-root-batch hook, when every row of the batch is sealed, and
  set the values on entities after the batch, like new versions. Created audit
  columns are left out of tree UPDATEs and database-source columns out of tree
  INSERTs and UPDATEs. Tree UPDATEs without a version do not check affected counts
  (existing tree behavior), so their reported audit values are not confirmed per row.
- File Import and Java bulk input refuse application-audited mappings;
  database-source audit columns are refused as import input and left out of default
  bulk columns.
- Spring Boot gets no new properties: the clock and the provider are configured with
  a `SqlappJdbcClientCustomizer` bean. Spring exception translation is unchanged;
  audit failures have no SQLException and stay `WriteException`/`TreeWriteException`.
- No separate runtime-policy fingerprint was added: none existed, and the structural
  fingerprint already excludes audit annotations and programmatic audit roles.
  Database-source roles add the `DATABASE_AUDIT_VALUE` declaration note.

## Compatibility and limits

This proposal does not change existing APIs now. Implementation adds annotations
and builder configuration, changes the managed scope writer to version 2 and
extends drop identity validation for schema-level objects. It also versions and
changes structural fingerprint calculation and may extend report formats. The command/task
accepts `baselineReportFile` when using a previous declaration candidate;
exported/unknown expression conflicts now require reconciliation before SQL output.
Moving the expression-text classification into sqlapp-core keeps drift findings
unchanged; general `diffSchemaXml` and `diagnoseDdlRisk` outcomes do not change
in this delivery.
Existing Beans
without audit annotations keep their write semantics. Opting in changes updated
value precedence, selected-column updates and allowed merge/insert-if-absent/bulk operations;
document these consequences and any published API changes in upgrading notes.
No getter annotation support, arbitrary callback framework, automatic startup DDL,
implicit backfill, logical deletion, tenancy or automatic SQL rewriting is added.
