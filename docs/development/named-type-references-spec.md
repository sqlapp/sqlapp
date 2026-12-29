# Named-type references

[Development index](README.md) · [Roadmap](roadmap.md) ·
[Shared design](less-covered-dialects-shared-design.md#named-type-references)

Status: implemented for A and B (PostgreSQL 18.4, Db2 LUW 12.1 and Oracle 23ai
Docker round-trip verified). Updated: 2026-12-29.

This specification extracts the named-type work from the broader shared-design
proposal. It specifies a whole column's Type or Domain identity, resolution,
rename behavior and DDL dependencies. It also covers the existing outer
arrayDimension wrapper, without introducing nested TYPE nodes. It does not
approve the other phases.
Phases A and B are implemented in `sqlapp-core`, `sqlapp-core-postgres`,
`sqlapp-core-db2`, `sqlapp-core-oracle` and `sqlapp-command`.

## Goal and ordinary use

Reading a schema, saving Schema XML, explicitly renaming a named type and
generating DDL must retain the relationship between a column and its type.
Ordinary users continue to use the metadata readers, Schema model and SQL factory
registry. They need no separate planner, reference store or resolver setup.

Keep named enums as Domain with DataType.ENUM. Do not merge objects that happen
to have the same labels or structure. A Type and Domain with the same name are
different identities. Do not infer a reference from a native type-name string.

## Confirmed implementation baseline

The following are source-inspection findings, not newly executed engine tests:

| Area | Current implementation | Required change |
| --- | --- | --- |
| Anonymous structure | [TypeStructure](../../sqlapp-core/src/main/java/dev/sqlapp/data/schemas/TypeStructure.java) is an immutable record with SCALAR/LIST/ARRAY/MAP/STRUCT/UNION | Extend this model with a root named-Type reference; do not build a second type tree |
| Column properties | [AbstractColumn](../../sqlapp-core/src/main/java/dev/sqlapp/data/schemas/AbstractColumn.java) owns typeStructure, dataType and dataTypeName, XML and comparison | Integrate the reference through the existing lifecycle |
| Domain references | [Column](../../sqlapp-core/src/main/java/dev/sqlapp/data/schemas/Column.java) stores a Domain/placeholder and domainName/domainSchemaName; getDomain may bind it to its parent schema | Preserve the public entry points while making identity independent of prior lookup |
| Resolution | [SchemaUtils](../../sqlapp-core/src/main/java/dev/sqlapp/data/schemas/SchemaUtils.java) resolves Type and Domain using schema-name properties and single-result collection lookup | Reuse ownership concepts, not this helper unchanged: derive the owner schema and inspect every matching schema/type candidate |
| Rename | [NamedReferenceRenames](../../sqlapp-core/src/main/java/dev/sqlapp/data/schemas/NamedReferenceRenames.java) handles privileges and projections | Extend this mechanism for Type and Domain references |
| Type attributes | [TypeColumn](../../sqlapp-core/src/main/java/dev/sqlapp/data/schemas/TypeColumn.java) extends AbstractColumn, not Column; getSchemaName/getCatalogName return null when a parent Type exists | Resolve through the owning Type/ancestor Schema, not those attribute getters; typeName identifies the owner, not the referenced type |
| Db2 LUW columns | [Db2ColumnReader](../../sqlapp-core-db2/src/main/java/dev/sqlapp/data/db/dialect/db2/metadata/Db2ColumnReader.java) retains qualified native names and TYPESCHEMA specifics | Add a reference only when the object kind is established |
| Schema SQL | [AbstractCreateSchemaFactory](../../sqlapp-core/src/main/java/dev/sqlapp/data/db/sql/AbstractCreateSchemaFactory.java) emits object collections and invokes factory sorting | Add dependency ordering across relevant collections and schema boundaries; collection-local sorting alone is insufficient |
| Catalog SQL | [AbstractCreateCatalogFactory](../../sqlapp-core/src/main/java/dev/sqlapp/data/db/sql/AbstractCreateCatalogFactory.java) delegates creation schema by schema, deferring projections | Integrate schema shells and cross-schema named-type ordering here too |
| Difference SQL | [AbstractAlterSchemaFactory](../../sqlapp-core/src/main/java/dev/sqlapp/data/db/sql/AbstractAlterSchemaFactory.java) and [AbstractAlterCatalogFactory](../../sqlapp-core/src/main/java/dev/sqlapp/data/db/sql/AbstractAlterCatalogFactory.java) handle collection differences; the latter uses an unordered set for collection order | Integrate reverse dependency order for deletions here; make fallback ordering deterministic; there is no AbstractDropSchemaFactory |
| Db2 ordering | [Db2CreateTypeFactory](../../sqlapp-core-db2/src/main/java/dev/sqlapp/data/db/dialect/db2/sql/Db2CreateTypeFactory.java) already calls [Db2TypeCreateOrder](../../sqlapp-core-db2/src/main/java/dev/sqlapp/data/db/dialect/db2/sql/Db2TypeCreateOrder.java) | Compose existing vendor prerequisites with shared reference edges, rather than applying two competing sorts |
| PostgreSQL definitions | [PostgresTypeReader](../../sqlapp-core-postgres/src/main/java/dev/sqlapp/data/db/dialect/postgres/metadata/PostgresTypeReader.java) fills definition; [PostgresCreateTypeFactory](../../sqlapp-core-postgres/src/main/java/dev/sqlapp/data/db/dialect/postgres/sql/PostgresCreateTypeFactory.java) prefers it to columns | B must change the reader representation for completely modeled composite types, as specified below |
| SQL results | [SqlOperation](../../sqlapp-core/src/main/java/dev/sqlapp/data/db/sql/SqlOperation.java) holds SQL and model objects; existing ALTER factories emit COMMENT operations prefixed -- WARNING: | Add model inspection and factory-entry validation; preserve the existing warning-operation channel, not a registry-only guard or a new required result wrapper |
| Execution | ConnectionSqlExecutor and DataSourceSqlExecutor currently send every nonempty operation text to Statement.execute, including COMMENT | A must make COMMENT non-executable in both overloads of both executors before warning generation is enabled |
| Command collections | GenerateSimpleSqlCommand and GenerateDiffSqlCommand invoke factories per object/difference | B must route complete selections through a batch DDL entry and pass the same invocation scope into child factories |
| Oracle Domain association | OracleSqlBuilder renders a physical type plus a Domain association | Preserve physical type/size differences and converters; name-only normalization must not apply to this representation |
| Legacy classification | [ColumnReader](../../sqlapp-core/src/main/java/dev/sqlapp/data/db/metadata/ColumnReader.java) doGetAllAfter classifies OTHER as DOMAIN/STRUCT by same-schema native-name lookup | This heuristic does not prove a binding; exclude it from reference creation and canonical typed classification |
| DML and transfer | Postgres150MergeFactory and AbstractMergeFactory skip type rendering for Domain/typeStructure; TransferSchemaPreparation reports Domain semantics | B must update casts and compatibility checks together with readers, not introduce references as a DDL-only change |

The earlier shared-design investigation also records PostgreSQL native-name-only
references and unresolved Domain rename defects. Reproduce those observations in
regression tests before implementation; they are not a claim of current live-DB
verification.

## Scope and delivery boundaries

**A: shared model.** Add root Type references, XML, lookup diagnostics, semantic
comparison, explicit rename propagation and dependency extraction/order.
Existing Column Domain references receive the same identity rules. Cover
Column and TypeColumn whole-type references. Other AbstractColumn subclasses
must accept/preserve the immutable representation but must not acquire invented
dialect DDL support. A includes the shared identity/property/XML support needed
for TypeColumn Domain references; B supplies the proved dialect mappings.
Domain-to-Domain inheritance and new Domain references on DomainColumn remain
outside this increment. A also makes SqlType.COMMENT non-executable in both
ConnectionSqlExecutor and DataSourceSqlExecutor, with regression tests for their
collection and varargs overloads, including pre-existing constraint warnings.

**B: usable dialect path.** Read and render references for PostgreSQL and Db2 LUW
table columns and supported Type attributes, updating existing readers and SQL
factories. Enable each mapping only where metadata proves the target kind.
TypeColumn Domain references are required for enum/Domain-valued PostgreSQL
composite attributes, not an optional extension. They participate in rename,
comparison, XML and dependencies like Column references. Reuse a shared Domain
reference helper/properties for Column and TypeColumn, preserving Column's public
accessors and owner rules; do not add a second resolver. TypeColumn's typeName
continues to identify its owning Type and must not be reused for the Domain name.
Existing Domain rendering remains supported and must consume its typed identity
when present, including the AbstractSqlBuilder DataType.DOMAIN branch that
currently emits dataTypeName directly. Product/version boundaries must be
recorded with catalog fixtures on both sides before claiming support. Derived
PostgreSQL dialects need separate regression checks and capability decisions;
inheritance alone is not evidence of support.

Schema move APIs and persistent definition-invalidation metadata are deferred.
Rename covers this increment's mutation use case; no current main-code workflow
requiring a cross-schema object move was established by source inspection.

No new module dependency is required. A alone is a model foundation, not a claim
that named-Type DDL can be generated. B completes the ordinary read/XML/DDL path.

Out of scope: nested named references inside LIST/ARRAY/STRUCT fields, new nested
type kinds, Spanner object references, PROTO, arbitrary SQL parsing, implicit
rename detection, named-type value codecs and automatic destructive type rebuilds.
A Type attribute whose entire type is another Type is in scope; a TYPE node
inside the anonymous structure of that attribute is not.

The separate existing arrayDimension property is in scope: a root TYPE or Domain
binding names the declared base/element type and arrayDimension adds the outer
SQL array dimensions. Zero means a direct use of the named type; positive values
mean an array of that type. This does not admit TYPE inside TypeStructure LIST,
ARRAY or STRUCT nodes. The properties must not encode the same array wrapper
twice. A Domain whose own definition is an array is still one Domain use at
arrayDimension zero; an array of that Domain has positive arrayDimension.

In PostgreSQL metadata, distinguish t.typtype (the declared type) from
et.typtype/schema/name (the element for an outer array). Add the required fields
to the batched query. A declared Domain binding takes precedence over inspecting
its underlying array; do not flatten a domain-of-array into an array-of-domain.
Map named enum elements to Domain and composite elements to Type only when the
catalog proves that identity. Preserve native-only metadata with a diagnostic
when the distinction cannot be established; do not invent a binding or reject
existing readable arrays merely because their mapping is outside support.

Array detection uses catalog identity, not attndims > 0 or an underscore prefix:
identify an actual outer array by t's array/element relation (nonzero typelem,
array storage classification and the joined et identity distinct from t).
Use max(attndims, 1) for a proven outer array, preserving a larger declared rank.
An array produced by CREATE TABLE AS may have attndims zero. Apply the same rule
to table and composite-attribute queries/readers; a Domain's underlying array
must not make the declared Domain itself an outer array.

### Dialect object-kind mapping in B

These mappings follow existing reader ownership, not every SQL product concept.
Verify the applicable catalog columns/version boundaries in fixture tests.

| Catalog evidence | Binding |
| --- | --- |
| PostgreSQL typtype d | Domain |
| PostgreSQL typtype e | Domain representing the named enum |
| PostgreSQL typtype c and typrelid's pg_class.relkind c | Type (standalone composite, matching the Type reader's inventory) |
| PostgreSQL typtype c with table/view/other relation relkind | Native-only relation row type; do not invent an unresolved standalone Type |
| PostgreSQL built-in/other typtype, including currently unmodeled range/multirange objects | Native-only unless a separate supported reader proves an existing modeled object kind |
| Db2 METATYPE A/L/T | Domain, matching the current array/associative-array/distinct-type collection |
| Db2 METATYPE C/F/R | Type, matching the current cursor/row/structured-type collection |
| Db2 module-scoped object, regardless of METATYPE | Native-only with module identity retained |

For an outer PostgreSQL array apply this mapping to et and its relation, not
t.typtype. Read type/element OIDs, schemas and relation kinds in the batched query.
ColumnReader.doGetAllAfter's native-name heuristic must not override a proved
binding, create one, or change its canonical DataType. In B, replace/bypass that
heuristic for PostgreSQL and Db2's typed-reference paths. Other dialects may keep
their legacy native-only classification until separately migrated; test that
shared changes neither remove their existing behavior nor promote it to proof
of reference identity.

## Representation and proposed API

### Canonical column type properties

For a valid binding, the named object's definition owns its type parameters.
Column properties describe the use of that name, not a copy of its definition.

This rule applies only to a TYPE_NAME use, where the named object itself is the
declared column type. It is not a rule for every Domain reference. Oracle's Domain
ASSOCIATION retains a separate physical type: NUMBER(5) DOMAIN d and NUMBER(10)
DOMAIN d differ even when d is unchanged. Preserve existing physical dataType,
dataTypeName, length, octetLength, scale, character semantics and value conversion
for association uses. This increment does not remove their existing use-site
physical-type syntax or silently migrate Oracle columns to DataType.DOMAIN.

Use optional DomainReferenceSemantics { TYPE_NAME, ASSOCIATION } on Column
and TypeColumn. Persist domainReferenceSemantics only when a known effective
value cannot be recovered from the serialized owner's dialect default, or when
it differs from that default. Omit values equal to the recoverable default even
when explicitly set in memory; do not repeat TYPE_NAME on every PostgreSQL Domain
column. If dialect context is absent, retain an explicitly known mode in XML;
an actually unknown mode remains omitted rather than invented. B's
PostgreSQL/Db2 proved Domain-type readers set TYPE_NAME; Oracle association readers
set ASSOCIATION without changing physical fields. The TYPE root inherently has
TYPE_NAME semantics and cannot request ASSOCIATION. For older XML or hand-built
Domain bindings without this property, use a known owning dialect's established
semantics when available (PostgreSQL/Db2 type names, Oracle associations).
Otherwise retain unknown semantics and raw comparison/value behavior, with an
inspection advisory; do not infer TYPE_NAME merely from domainName or suppress
physical differences. The optional property lets dialect-free models express
the choice explicitly without requiring extra configuration for metadata reads.
When both effective modes are known, conflicting modes do not compare equal.
When either mode is unknown, unknown versus known alone is not a difference:
compare reference identity and both sides' physical/raw properties using existing
rules, without the TYPE_NAME canonical projection. This can expose a real
physical-type difference but cannot manufacture a difference just for missing
mode metadata. Inspection reports conflicting explicit/dialect semantics before
DDL. Clone preserves the in-memory setting/omission; XML canonical omission must
preserve effective semantics when dialect context is reloaded. Getter calls do
not mutate either representation.

| Binding on a column/attribute | Canonical dataType | Canonical length / octetLength / scale | Other semantics |
| --- | --- | --- | --- |
| TYPE root (TYPE_NAME) | DataType.OTHER | null / null / null | Render the typed identity; do not dispatch by the legacy STRUCT marker |
| Ordinary Domain type use (TYPE_NAME) | DataType.DOMAIN | null / null / null | Domain itself retains its underlying scalar/array definition and parameters |
| Named enum Domain type use (TYPE_NAME) | DataType.DOMAIN (not ENUM) | null / null / null | The target Domain has DataType.ENUM and ordered labels; the bound column uses that target for its String value semantics |
| TYPE_NAME binding with outer arrayDimension > 0 | Same as the bound base kind | null / null / null | Dimensions wrap that identity exactly once |
| Domain association (ASSOCIATION), including Oracle | Existing physical dataType | Existing physical parameters | Compare and render both physical type and association; no canonical null projection |
| Domain with unknown usage semantics | Existing raw properties | Existing raw parameters | No normalization exemption until usage semantics are established |
| Native-only, inline enum or anonymous structure | Existing dialect classification | Existing rules | No normalization into a reference without catalog proof |

PostgreSQL and Db2 LUW readers normalize only their proved TYPE_NAME bindings to
these values in B. Oracle association readers retain physical fields. XML and
programmatic construction retain raw input for diagnosis; semantic comparison
projects a valid binding to the canonical tuple without mutation. Thus historical
OTHER/STRUCT/ENUM/underlying-scalar markers and copied size metadata do not cause
spurious differences between the same valid TYPE_NAME references. Ordinary and full
comparison exclude DATA_TYPE_NAME and compare DATA_TYPE, LENGTH, OCTET_LENGTH
and SCALE through this canonical projection only for valid TYPE_NAME pairs.
ASSOCIATION and unknown-mode pairs compare their physical/raw properties as well
as reference identity. Native-only
and invalid/conflicting bindings retain ordinary raw-property comparison.
Inspection reports noncanonical input; supported typed rendering consumes the
canonical projection even before a legacy XML file is explicitly normalized.

Do not apply copied length/scale to a TYPE_NAME cast or declaration. This
increment provides no new use-site modifier syntax for TYPE_NAME uses. Callers needing
that syntax require a separate explicit representation, not an overloaded length
property. Domain component identity and outer dimensions remain compared, as do
independent column properties such as nullability/default. Any redundant copied
enum labels on a bound column are definition context, not another authority:
readers omit them for proved bindings; comparison uses Domain identity while
definition/label changes are compared on the Domain itself. Existing inline enum
label comparisons remain unchanged. Binding projection must not normalize or
alter the target Type/Domain definition object.

### Value conversion is separate from the binding marker

Column.getConverter()/getFormatter(), including the Converters fallback
overloads, currently choose a converter by column.getDataType().getDefaultClass()
after explicit and dialect overrides and outer-array handling. DataType.ENUM
declares String.class; changing a column's marker to DOMAIN does not retain that
selection automatically. Updating these methods and their consumers is mandatory
in B, in the same change that normalizes the readers.

Keep explicit per-column converter/formatter overrides first, followed by the
existing dialect-specific hook and existing outer-array behavior. For the generic
scalar fallback of a valid resolved TYPE_NAME Domain binding, derive the effective value
type from the target Domain (or the selected domainColumnName component), not
from the column's DOMAIN marker. A named enum therefore selects String conversion
and formatting through the supplied fallback registry, including after XML read
without an attached dialect. Ordinary scalar domains retain their underlying
numeric/time/interval conversion, including interval qualifiers. An array-valued
Domain requires the existing array/dialect value path, not scalar treatment just
because the column's outer arrayDimension is zero. Do not mutate the column's
canonical marker, copy the target definition into it, or flatten Domain/array
boundaries to obtain a converter. Guard cyclic/invalid definitions explicitly.
For ASSOCIATION uses, keep the physical column's existing converter/formatter
selection and parameters; do not substitute the Domain/component value type.
Unknown semantics likewise retain the old physical/raw selection until clarified.

For an unresolved Domain or unsupported Type value representation, retain any
explicit/dialect-supported conversion path; otherwise use the existing generic
fallback with an inspection diagnostic that typed conversion is unverified.
Do not infer String semantics merely from the DOMAIN marker, or claim that
offline DDL's external-prerequisite warning establishes writable values. A value
operation needing a codec follows its existing capability/error contract. B must
preserve previously supported named-enum conversions; this rule is not permission
to replace them silently with the generic fallback.

| Target | Authoritative identity | XML |
| --- | --- | --- |
| Domain, including named enum | Kind DOMAIN, optional schema, name, usage semantics | Existing domainName/domainSchemaName on Column; proposed equivalent TypeColumn properties and optional domainReferenceSemantics |
| Named Type | Kind TYPE, optional schema, name | Existing typeStructure attribute with proposed TYPE root |

Propose an immutable TypeStructure.NamedTypeName(schemaName, name) value,
TypeStructure.Kind.TYPE, and TypeStructure.namedType(name) /
TypeStructure.namedType(schemaName, name) factories. Extend the TypeStructure
record with an optional namedType component. TYPE requires this component and
has no scalarName, fields, arguments or cardinality; existing kinds require the
component to be null. Names are nonempty identifiers, not parsed SQL strings.
Reject null/empty names, but allow whitespace-only quoted identifiers: use
isEmpty, not isBlank. The schema may be null; an explicitly empty schema is invalid
but a whitespace-only schema identifier is preserved. Preserve valid
identifier spaces and Unicode; do not trim or case-fold stored identifiers.

This changes the public record constructor and exhaustive switches. Update every
constructor caller, renderer and codec in the same change. No permanent legacy
constructor is required before 1.0. Keep factories as the ordinary construction
path. No mutable Type pointer is stored in TypeStructure.

Example proposed compact values:

```text
TYPE<"address">
TYPE<"sales"."address">
TYPE<"sales.v2"."a""b">
```

Example proposed XML attribute (other required column properties omitted):

```xml
<column name="shipping_address" typeStructure="TYPE&lt;&quot;sales&quot;.&quot;address&quot;&gt;"/>
```

Every identifier part is quoted; a doubled quote represents one quote. Dots
inside quotes are identifier characters. Allow whitespace around grammar tokens
on input and emit one canonical compact form. Reject missing names, extra parts,
trailing tokens and TYPE below the root with an actionable parser position.
Validate this rule for both parse and programmatic construction. REF is not used
because it already denotes a different SQL type.

dataTypeName remains native spelling for export/recreation context. The typed
identity is authoritative for supported model-based DDL. Do not require users to
repeat the type name there. Dialect metadata may retain both; contradictory
representations must be diagnosed before DDL, not silently resolved by guessing.
Dialect-aware rendering validates recognized native names, not arbitrary text
equality. When a managed rename changes a matching native name, regenerate that
name through the dialect identifier renderer; never string-replace arbitrary SQL.
For two valid TYPE_NAME bindings, ordinary and full semantic comparison exclude
DATA_TYPE_NAME and use the canonical property projection above, typed identity
and array dimensions instead.
This applies to TYPE and TYPE_NAME Domain uses; ASSOCIATION/unknown-mode and native-only columns retain their physical/native
name comparison. A typed/native-only pair remains different. No persisted stale
flag is introduced. A core rename may retain native spelling, and dialect
inspection reports its mismatch; supported typed DDL never uses that spelling.
For a valid, unambiguous typed identity, a native-name mismatch is a warning and
typed rendering proceeds. Contradictory structured bindings (for example TYPE
plus Domain) are errors. This avoids needing hidden rename provenance to tell a
stale native spelling from manually edited native context.
Invalid/conflicting bindings retain raw-property differences for repair and
cannot gain the valid-binding comparison exemption.

A Column cannot simultaneously request a root TYPE and a Domain binding.
Keep XML readable for diagnosis, report the conflicting properties, and refuse
DDL until the caller chooses one. Do not silently clear another binding in a
setter. SCALAR native names remain legal and do not become references.

domainColumnName selects a component of a multi-column Domain and remains
unchanged on a Domain rename. It requires domainName; it is invalid alone,
with only domainSchemaName, or with a root TYPE. Resolve the selected component
where the Domain is available and diagnose an absent/ambiguous component.
Readers/setters must retain all explicit values for diagnosis. XML loading must
be independent of attribute order (including domainSchemaName before domainName)
and validate the complete binding after attributes are read, not during a
partially populated placeholder. A schema-only Domain binding is incomplete.
B renders a TYPE_NAME Domain's qualified identity and supported component using
dialect syntax/quoting, without stale dataTypeName. ASSOCIATION rendering retains
the physical type plus the dialect's Domain-association syntax, including Oracle's
existing component/flexible-domain rules. The component's identity is not a reason
to suppress independently declared physical column parameters.

## Resolution and diagnostics

Identity is (kind, effective schema, name) within the owner's model root. The
owner is the Table for Column and the Type for TypeColumn. An omitted schema
means that owner's schema, never the JDBC session schema or search path.
Use the ancestor Schema as the ownership authority, or the owning Table/Type's
explicit schema name when detached. Never derive ownership from TypeColumn's
getSchemaName/getCatalogName. Explicitly qualifying the current owner schema must
resolve within a standalone Schema without requiring a Catalog.

1. Resolve only in the selected kind's collection in the effective schema.
2. A standalone Schema is sufficient for same-schema resolution; a Catalog is
   needed for cross-schema lookup. A detached column/table without the target
   schema retains its identity and is unresolved. Never search globally for a
   unique short-name match in a different schema.
   When a same-name target exists in other available schemas, include those
   qualified identities as suggestions in the unresolved diagnostic; do not use
   them as resolution candidates or select one automatically.
3. Use collection case-sensitivity conventions. A case-insensitive lookup with
   multiple candidates is ambiguous; do not select the first. A case-sensitive
   collection preserves distinct identifiers. Use find(name)-equivalent candidate
   enumeration for both schema and Type/Domain names, respecting each collection's
   policy, not get(name) or specific-name aliases. get(name)'s map may conceal
   case-fold collisions. Reject duplicate target identities
   according to existing collection validation.
4. No catalog part is added. Cross-catalog metadata stays native-only and carries
   a diagnostic if its dependency cannot be represented.
5. Metadata readers obtain the actual namespace/kind from catalog data. Unknown
   kind stays native-only. Unknown metadata must not mean an empty authoritative
   type collection or cause DROP planning.
6. Db2 module-scoped schema.module.type cannot be represented by the two-part
   TYPE identity. Keep it native-only with DB2_TYPE_SCHEMA/DB2_TYPE_MODULE and
   report the unmodeled dependency. Do not collapse it to schema.type. Existing
   module-aware DDL/order behavior remains the recreation path, separately tested.

Resolution must distinguish RESOLVED, UNRESOLVED and AMBIGUOUS (proposed status
names). Diagnostics retain the owner path, reference kind, written/effective
schema, name, reason and candidate identities where available. Also distinguish
an invalid/conflicting representation, stale opaque/native text and unsupported
dialect rendering.

### Proposed diagnostic API boundary

A adds AbstractColumn.inspectNamedTypeReference(), returning an immutable
NamedTypeReferenceResolution with identity, status, candidates and diagnostics.
For no typed binding, it returns a NOT_APPLICABLE result. SchemaUtils also gains
inspectNamedTypeReferences(root) for a Table/Type/Schema/Catalog traversal. The
same resolver powers comparison, rename validation and dependency extraction;
inspection never mutates the model or requires a dialect. Native SQL consistency
checks belong to a dialect-aware generation/inspection pass in B.

B installs reference/dependency validation only for DDL generation: CREATE,
ALTER and DROP of schema objects and structural differences. It runs at factory
entry points, including DDL createSql(object), createDiffSql(difference) and
collection overrides. INSERT, UPDATE, DELETE, MERGE, SELECT, COPY, session SQL
and other value/utility generation do not acquire this dependency preflight or
extra warning operations. Their required typed rendering/conversion fixes remain
in B and retain existing statement-count contracts.
Do not place the only guard in registry convenience methods: GenerateDiffSqlCommand,
GenerateSimpleSqlCommand and SynchronizeSchemaCommand obtain factories and invoke
them directly. Inventory all overrides and route them through shared inspection
and order helpers, including direct dialect factory construction in tests.
Nested factories share the requested operation scope and deduplicate warnings;
they must not misclassify an in-scope target as external simply because one child
factory sees a smaller input. Validate before returning any executable list;
an error throws an exception carrying structured inspection diagnostics.

Keep List<SqlOperation> as the ordinary generation result. Use the existing
SqlType.COMMENT operation text prefix -- WARNING: for persistent warnings and
external prerequisites, with qualified identity and dependent owner paths.
Do not introduce a mandatory result wrapper, registry-only inspection path or
new SqlOperation diagnostic property in this increment. Structured detail is
available through the model inspection API; generation errors retain their
diagnostics. Command file output and summaries must preserve warning operations;
synchronization treats them as comments. Test direct factory and registry calls
as well as all three command paths. Logging alone is insufficient.

Append newly generated named-reference warnings after executable DDL, at the end
of the outer invocation's result. Never prepend them to a list whose first item
is consumed as SQL. Audit DDL getFirst()/size()==1 callers: those needing one
executable statement must select/check executable operations explicitly and
retain warnings in their report/output, rather than assume total list size.
EntityWriter.sessionSql and PostgresCopyExecutor must continue receiving their
existing one-operation results; do not inject DDL warnings into those paths.

### DDL generation scope and batch entry

Propose registry createDdlSql(objects, ddlType) for a complete selected collection
and createDdlDiffSql(differences) for DbObjectDifferenceCollection. Both return
List<SqlOperation>, validate the complete request and order once. These entry
points use the same factory-side guards/helpers as direct calls; they are batch
orchestration, not the only validation site. Reject a non-DDL ddlType here.

Use an immutable, invocation-local DdlGenerationScope containing the requested
object identities, original/target trees and differences where applicable, plus
the shared reference options. Provide context-aware factory createSql(object,
scope) / createDiffSql(difference, scope) overloads. Existing no-scope calls
establish a scope from their complete root or singleton input and use the same
validated path. Migrate relevant overrides so the scoped overload cannot call a
legacy override that silently replaces the scope. Recursion carries this context;
do not store active scope in shared registry options, a singleton or thread-local.
Warning deduplication/accumulation is local to that generation invocation.

GenerateSimpleSqlCommand's DDL collection branch must call createDdlSql once,
instead of looping independently. GenerateDiffSqlCommand's collection branch must
pass the complete difference collection to createDdlDiffSql, rather than emitting
all Deleted then Added/Modified independently. Include any explicitly declared
table-rename operations in the same dependency order, preserving declaration
semantics and the existing before/after trees. SynchronizeSchemaCommand must use
the scoped object/difference path appropriate to its selection too. Non-DDL
collection loops keep their existing behavior.

Factories produce object operation groups under the shared scope; the outermost
entry integrates vendor edges and validates/orders the whole selected set before
returning output or executing anything. Direct single-object callers have no
implied knowledge of later independent calls: callers requesting cross-object
ordering use the batch entry. An empty batch produces an empty operation list.
Nested scopes do not widen the selected set or pull external objects into it.

### COMMENT execution safety in A

ConnectionSqlExecutor and DataSourceSqlExecutor must recognize SqlType.COMMENT
in both execute(Collection) and execute(varargs), send its text to the existing
logging/diagnostic output and never call Statement.execute for it. Classify by
SqlType, not a SQL-text prefix; actual COMMENT ON DDL represented by SET_COMMENT
remains executable. Preserve order of executable statements and existing resource
ownership/transaction behavior. This fixes existing constraint-warning comments
as well as new named-reference warnings and is a prerequisite for B.

Use mock/proxy JDBC tests whose Statement rejects comment-only text. Verify
mixed DDL/COMMENT lists, all-COMMENT input, both overloads/executors, warning
visibility, executable order, SET_COMMENT execution and resource cleanup. Do not
claim synchronization is safe merely because a warning's text begins with --.

Read, XML write/read and clone preserve unresolved/ambiguous names. Use the
inspection APIs to retrieve diagnostics without rejecting export. Generation
uses the following defaults, applying Usability before strictness together with
strict CREATE semantics (no invented name, kind or type conversion):

| Situation | Default generation behavior |
| --- | --- |
| Resolved target inside requested creation set | Generate and order the dependency |
| Resolved target outside requested set | Generate normally; retain the dependency in inspection only, without a SQL warning |
| Target absent from a partial model, kind and effective schema/name known | Generate the exact qualified name; retain an inferred external prerequisite and an unverified-existence warning |
| Unresolved target and caller explicitly selected strict reference checking | Error unless the exact identity is explicitly supplied as an external prerequisite |
| Ambiguous target/schema, missing effective schema, contradictory binding or unsupported rendering | Error; provide the owner and actionable repair |

In particular, CREATE TABLE from a standalone partial Table with a schema-qualified
type does not require another declaration. Merely omitting a target from an
ordinary Schema/Catalog is not proof of completeness. There is no complete-type-
collection API or XML marker in this increment; do not infer completeness from
Schema XML or DdlRiskCoverage. Propose optional factory-option
requireResolvedNamedTypeReferences (default false) and externalNamedTypePrerequisites
(default empty, qualified kind/schema/name identities), shared by nested factory
calls. The strict option requires resolved or explicitly declared prerequisites;
this is not the default. An explicit external declaration states only
kind/schema/name supplied outside this operation. Neither inferred nor declared
prerequisites prove live existence or definition equivalence. No live query is
issued by offline generation. Unknown kind or namespace is never guessed.
Resolved-outside-scope references are ordinary existing dependencies, not
unverified prerequisites: strict reference checking accepts them without a
declaration. Do not add a warning just because a user generates one table.

## Equality, XML and cloning

Ordinary and full comparisons include reference identity. Resolution state,
cached pointers and diagnostics are observations, not persisted identity.
Calling a getter before comparison must not change equality or XML output.

An omitted schema and the explicitly written owner schema compare equal when
the owner schema is known. For detached owners of unknown schema, do not invent
that equivalence. Type and Domain references never compare equal by label/name
alone. Different bound targets are a meaningful difference even with identical
definitions. Native-only spelling and a typed reference are not automatically
equivalent: conversion needs reader-proven identity.

Persist one compact typeStructure attribute, not a second child-element form.
Preserve the choice to omit the schema during round trips; do not qualify it as
a side effect of lookup. Preserve existing Domain XML. Old XML without TYPE
remains readable without guessed references. Older sqlapp versions reject new
TYPE syntax; document the minimum producing version when implemented.

Clone may share immutable values, but resolution after clone uses the clone's
owner tree. No source-tree target or mutable placeholder may leak into a cloned
Catalog/Schema. Cloning a single column retains a name, not a live source binding.

## Explicit rename

Use NamedReferenceRenames and existing mutation/ownership hooks. Resolve matching
identities from the pre-mutation tree; do not rely on earlier getDomain/lookup.
Update all references within that model root in one mutation. A rename to the
same identity is a no-op. Validate collisions before mutating any reference.

| Operation | Required result |
| --- | --- |
| Type/Domain rename | Rewrite matching names, including never-resolved references; leave other kinds/schemas alone |
| Schema rename | Rewrite explicit schema parts; omitted parts stay omitted and follow their owner |
| Remove target | Keep the reference name and report it unresolved; never remove the column or guess a replacement |

Ordinary remove is deletion: retain dependent names as unresolved. A later add
is an attachment to its new owner and does not retroactively propagate a move.
An omitted reference on a detached/re-attached owner is relative to its current
owner. No hidden former-schema/catalog state or remove/add pairing is stored.
Schema.moveObjectsTo and automatic binding preservation across schema transfers
are deferred. This increment adds no move entry point or SQL MOVE behavior.

Arbitrary statement, definition, default and CHECK SQL is opaque. Do not rewrite
it. Report potential stale references when explicit dependency/native metadata
identifies an affected object; do not promise complete SQL dependency discovery.
An authoritative executable definition remains authoritative. Report the affected
object and known dependency on rename, warning that its definition needs review
or deliberate clearing in favor of complete structured generation. Rename does
not claim that executable definitions were updated. Persistent invalidation
metadata and a mandatory stale-definition generation gate are deferred; do not
pretend that transient warnings provide a guarantee after saving/reloading XML.

### PostgreSQL composite representation in B

B selects structured regeneration for a composite Type only where the reader can
reliably model its complete executable structure: ordered attributes, native or
typed attribute types, dimensions, and all supported declaration modifiers
(including collation where applicable). Establish this with query fixtures and
recreation tests for each supported reader version/profile. For that path the
reader emits columns and leaves definition absent. PostgresCreateTypeFactory
must render TypeColumn through the shared typed-reference-aware type rendering
path, rather than the current scalar-argument typeDefinition overload. Type's own
qualified name and named attribute dependencies then follow model rename.
This complete path includes enum- and Domain-valued TypeColumn attributes. The
reader must populate their Domain identities and TYPE_NAME semantics, including
outer arrays, and the factory must render them through that binding. Add edges
from those Domains to the consuming Type, regardless of the existing collection
emission order (TYPES before DOMAINS). A composite using a named enum must be
created after that enum and follow its explicit rename after XML round trips.
If any attribute cannot be completely modeled, keep definition fallback for the
whole composite; do not clear definition on a partially structured read.

Where completeness cannot be established, retain complete executable definition
and treat columns as supplemental. Keep definition-first rendering for this
fallback and user-authored definitions; never clear a definition merely because
columns exist. Model inspection emits a definition-authority warning whenever
this fallback has supplemental typed bindings. Rename workflows run shared root
inspection and surface definition-authority warnings for the renamed object and
known dependents. Existing setName signatures remain unchanged; a direct model
caller retrieves these advisories from the inspection API. The warning states
that opaque definitions may require review, not that a historical rename was
proved from the current tree. Generation repeats the
authority warning as a COMMENT operation and emits the explicit definition
unchanged. It cannot guarantee correspondence to renamed supplemental fields or
detect an owner's historical rename after XML reload. This limitation is explicit
in generation warnings and docs; there is no persisted stale flag or automatic
definition rewrite. Opaque dependencies not discoverable from supplied metadata
remain a completeness limitation, not a refusal based on suspected SQL matches.
B's ordinary composite
read/rename/DDL acceptance test must use the complete structured path, including
reload from XML, so the feature cannot be claimed by testing hand-built Types
alone. Preserve old definition-bearing XML; its priority does not change.

## DDL dependency behavior

Extract edges from referenced Type/Domain to its consuming Type/Table. Preserve
the established dialect/phase emission order as the baseline and traverse it from
the beginning. Before emitting each object/operation, recursively emit only its
known unmet prerequisites, in their baseline order; then emit the current item.
Use visiting/emitted states for cycle detection and once-only output. Do not
replace this with a global ready-set scan that skips blocked early items and
emits unrelated later items first. The aim is to promote required prerequisites
immediately before their earliest consumer, preserving the rest of the baseline
as far as those promotions permit. This ordering rule also applies when merging
vendor dependency edges with shared edges.

For example, the baseline C, D, E contains composite C, a Domain D based on C,
and enum E. If C has an attribute of E, emit E, C, D, even if D's native base-type
dependency on C is not yet represented by a shared reference. Do not emit D, E, C
merely because D looks ready while C waits for E. This increment does not add
Domain-to-Domain inheritance modeling; preserving a working baseline protects
unmodeled native dependencies without claiming complete dependency discovery.

For a composite retaining definition, every known supplemental attribute
Type/Domain reference still contributes ordering edges. Definition authority
controls SQL rendering, not whether proved dependencies are used. Unknown opaque
dependencies remain the documented completeness limitation.

Cross-schema references require all relevant schema shells
before dependent object creation. DROP reverses dependency order. Do not mutate
collection order or pull external objects into the operation implicitly.

Apply the shared graph/order at both AbstractCreateSchemaFactory and
AbstractCreateCatalogFactory boundaries. Catalog creation must establish all
schema shells before interdependent Type/Domain/Table groups; do not just sort
schema names. Apply deletion edges to operations in differences handled
by AbstractAlterSchemaFactory and AbstractAlterCatalogFactory, using the original
graph for drops and the target graph for creates. Preserve required drop/alter/
create phase dependencies and other dialect prerequisites. Make independent
operation ordering deterministic, including replacing the unordered catalog
ALTER collection-order fallback. Do not invent an AbstractDropSchemaFactory.

Build an operation graph, not just a graph of removed objects. For every original
reference to a Type/Domain scheduled for DROP, find the operation that removes
that reference: DROP of its owner, DROP COLUMN, ALTER COLUMN to another type, or
supported replacement of a consuming Type's attribute. Add an edge from that
reference-removal operation to DROP of the old target. For a new binding, target
CREATE precedes the binding ALTER/ADD as well as owner CREATE. A surviving
reference blocks the target DROP with an actionable error; an unsupported
reference-removal ALTER cannot be treated as accomplished. Do not synthesize an
otherwise unrequested destructive rewrite to break the dependency.

Tests must keep a Table alive while dropping its typed column or changing its
type and dropping the old Type/Domain in the same diff, including cross-schema
references. They must also cover an unchanged dependent column, which prevents
the DROP. PostgresAlterSchemaFactory.compose currently gathers drops before
remaining ALTER operations; integrate the operation edges there so composition
cannot put DROP TYPE before the ALTER that releases it.

Db2TypeCreateOrder's existing row/cursor/module prerequisites are dialect edges
in the same ordering pass; integrate them through a shared dependency hook.
Where a local factory is called directly, reuse that pass for its subset. Never
sort an already ordered result again in a way that reverses required edges.
Retain existing Db2 order tests and add mixed typed/native and cross-schema cases.

Inventory all dialect ordering adapters before changing shared order. In
particular preserve FirebirdSchemaCreateOrder, OracleDomainMigrationOrder,
OracleDomainDependencies, HsqlDdlDependencies and PostgreSQL compose rules for
objects beyond named types. Existing vendor edges/phase restrictions compose
with shared edges; do not globally replace them with a name sort. B also updates
Db2CreateCatalogFactory, whose schema-by-schema Db2TypeCreateOrder.schemas path
can reject inter-schema cycles even when the object graph is acyclic. Emit schema
shells and ordered object groups through the dialect's own base/object emission
hooks, preserving grants and other phases. An object cycle remains an error;
a schema-level cycle alone must not defeat a valid object order.

Report external prerequisites before returning an executable operation list;
apply the default/strict policy above rather than treating every missing
object as an error.
Cycles include the full qualified path. No implicit CASCADE, placeholder type or
drop/recreate workaround. A dialect-specific checked cycle-breaking strategy is
a separate extension. Existing opaque native definitions do not prove a complete
dependency graph; retain/report that limitation.

Changing a reference target is a schema change. Renaming a referenced object does
not by itself authorize recreating every consuming table. This specification
does not add rename inference to schema diff or guarantee online ALTER. Use
checked dialect operations; reject/report unsupported changes rather than emit
no SQL or invent a destructive rebuild. The normal migration risk diagnostics
remain applicable.

PostgreSQL and Db2 LUW readers must retrieve object kind/schema in set-based
queries or bounded batches. No extra SELECT per column or Type attribute.
Render qualified names with the owning dialect's quoting rules, including after
rename, and keep catalog SQL in the dialect. Named-type DDL support does not
claim that JDBC values of that type can be copied.

## DML, bulk and transfer compatibility in B

Introducing a reference must not remove an existing supported value path.
Postgres150MergeFactory.getSourceValueType and AbstractMergeFactory.getColumnType
currently skip Domain/typeStructure columns. Replace this blanket exclusion for
valid named references with the same dialect-qualified type-name renderer used
by DDL, including outer dimensions. Keep anonymous/unsupported structures on
their explicit unsupported path; do not assume every typeStructure is scalar.
PostgreSQL MERGE source parameters and nulls must receive their required named
type cast; type-name casts must not add copied length/scale modifiers that could
truncate values. A Domain cast can enforce constraints, so retain that behavior
and test failures rather than replacing it with a cast to the underlying scalar.

Audit insert/update/upsert/MERGE factories, JDBC handlers, bulk bindings, file
transport and transfer schema preparation for DataType and binding guards. Reuse
the existing supported value representation/codec when adding the typed marker;
DataType.DOMAIN/OTHER normalization must not by itself redirect it to an unusable
handler. Where transport is genuinely unsupported, retain the explicit existing
failure/compatibility policy and report its scope. This feature does not promise
new composite codecs or blanket named-type transport support.

TransferSchemaPreparation.ordinary currently warns merely on domainName, and
CompatibilityPolicy.ERROR can turn that warning into a failure. Make the checks
depend on actual supported/unsupported target type semantics and guarantees, not
on the new marker alone. Same-product transfer of a previously supported named
enum must not start failing just because metadata now retains a Domain binding.
Do not suppress genuine heterogeneous Domain/enum/constraint conversion warnings
to achieve that result. Preserve the original Schema and existing conversion
boundary/reporting policy. Reader changes and these caller fixes ship together.

## Implementation ownership and compatibility

| Module | Work |
| --- | --- |
| sqlapp-core | TypeStructure, usage-scoped canonical projection, Column/TypeColumn Domain reference helper and XML, inspection/comparison and rename hooks, DDL-scoped factory/batch invocation context and trailing warning comments, COMMENT filtering/logging in both executors, AbstractMergeFactory guard fixes; operation ordering in schema/catalog creation and differences |
| sqlapp-core-postgres / sqlapp-core-db2 | Proven metadata kind/array mappings, PostgreSQL complete composite regeneration and MERGE casts, Domain/Type quoting, native checks, Db2 module fallback and both catalog/type order integration; record supported product/version ranges |
| DuckDB / ClickHouse / Databricks and other TypeStructure consumers | Review every exhaustive switch and default branch; explicitly reject unsupported TYPE rendering/codec use instead of flattening to SCALAR |
| sqlapp-command / HTML consumers | DDL collection commands use the complete batch scope; retain trailing warnings and inspection details, filter non-executable comments in single-statement consumers, surface rename advisories and update transfer checks without duplicating resolution |
| sqlapp-core-oracle | Mark Domain association semantics where read; retain physical type fields, comparison, existing declaration syntax and converters; no new Oracle named-type capability is claimed |
| Firebird / Oracle / HSQLDB and other ordering consumers | Preserve existing vendor dependency/phase rules in shared-order regression tests; this does not add new named-type mappings for them |
| sqlapp-gradle-plugin | No new mandatory configuration; optional settings only delegate to commands if exposed |

Before implementation, repeat a repository-wide consumer search including all
TypeStructure constructors, kinds, normalization, JDBC/file codecs and templates.
The lists above are entry points, not an exhaustive inventory.

Potential incompatible changes are the TypeStructure record constructor/kind,
new XML syntax (including TypeColumn Domain attributes and optional usage mode),
stricter contradiction/DDL diagnostics and corrected Domain
comparison/rename behavior. Record actual implemented breaks in Upgrading;
this proposal itself changes no Java API or XML reader. Do not introduce dual
writes or aliases merely to preserve a pre-1.0 format.

## Acceptance and verification

| Area | Required evidence |
| --- | --- |
| Parser/model | Local/qualified names, dots, doubled quotes, Unicode/spaces including whitespace-only identifiers, empty-name rejection, malformed input, nested TYPE rejection from parser and constructors; dimensions with TYPE/Domain |
| XML/clone | Column and TypeColumn Domain identity/component/usage-mode round trips and omission; all attribute orders including schema before name; schema-only/component-only conflicts; cloned ownership and immutable sharing; old fixtures remain readable |
| Resolution | Both kinds with identical names, TypeColumn explicitly naming its own standalone Schema, local versus external schema, multiple case-fold matches for both schema and target names, absent owner/target, unknown kind, Db2 module fallback and partial exports |
| Comparison | TYPE_NAME-only canonical projection across PostgreSQL/Db2 reader/historical markers; Oracle ASSOCIATION NUMBER(5) versus NUMBER(10) and scale/physical-name/character-semantics differences remain visible; unknown-mode raw fields preserved; usage-mode conflicts; getter stability; target definition differences still compare on the target |
| Mode persistence/comparison | Omit a mode equal to the recoverable dialect default; retain known mode in dialect-free XML and nondefault mode; unknown/known alone is not a difference and forces raw physical comparison on both sides; two known conflicting modes differ |
| Mutation | Type/Domain/Schema rename before lookup and after XML; domainColumnName retained; collision failure without partial updates; remove/add has no move semantics; definition-authority advisories without persistent invalidation guarantees |
| DDL | Multi-schema creation and operation-level DROP/ALTER dependencies including a surviving Table, blocked DROP with surviving references, deterministic order, mixed vendor edges, acyclic objects in cyclic schema dependencies, strict opt-in, partial Table CREATE without a declaration, errors with no executable list, COMMENT warnings |
| Baseline-preserving order | Baseline composite C, Domain D based on C, enum E with C depending on E produces E, C, D; include an unmodeled native Domain base dependency, multiple consumers, vendor edges and cycles; definition-retaining composites still contribute all known attribute reference edges |
| Dialects | Kind mapping table, PostgreSQL relation row types stay native-only; zero-attndims arrays including CTAS, arrays versus domain of array; composite with enum/Domain attributes read/rename/XML/recreate, Domain-before-Type order and incomplete fallback; Domain/component quoting, Oracle physical association syntax preserved, Db2 module identity/versions and inherited regressions |
| DML/bulk/transfer | PostgreSQL 15+ MERGE casts for named enums, Domain and existing supported composite representations, nulls and outer arrays; strict Domain constraint/overlength behavior; existing INSERT/upsert/bulk codecs unaffected; same-product supported transfer with ERROR policy has no new marker-only rejection; genuine heterogeneous warnings retained |
| Converter/formatter | TYPE_NAME enum column DOMAIN versus target ENUM, both overloads' String semantics and override precedence; explicit usage after dialect-free XML reload; ordinary scalar/array Domain values; Oracle ASSOCIATION retains physical conversion; unresolved/cyclic cases diagnosed without guessed codecs |
| Command/factory entry | Direct/scoped/batch DDL paths share guards; reversed input order and complete collection diffs order once; all three commands preserve full scope; empty/nested calls and failures leak no state; resolved out-of-scope references produce no warning; DDL first executable remains first and singleton consumers preserve warnings separately |
| Execution / non-DDL isolation | Both executors and overloads log COMMENT without Statement.execute, including constraint warnings and comment-only requests; SET_COMMENT and real DDL execute in order; INSERT/MERGE/COPY/session statement counts unchanged; EntityWriter.sessionSql and PostgresCopyExecutor retain singleton contracts |
| Query counts | Growing column/attribute counts do not increase query count per object; denied catalog access retains unknown/completeness information |
| Existing consumers | Nested-type SQL and value codec regressions for DuckDB, ClickHouse and Databricks; unsupported TYPE paths fail explicitly |

Use Java 25 and the Gradle Wrapper. Run changed test classes, then core, affected
dialects/consumers and directly dependent command modules. Run documentation
checks independently. Real-engine recreation requires explicitly authorized
targets/credentials and remains separate from source/fixture verification.

No Java tests or external databases were run to draft this specification.
Implementation starts by reproducing the baseline defects and inventorying
consumers, not by treating this document as proof of available APIs.
