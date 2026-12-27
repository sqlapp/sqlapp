# Entity JSON property mapping

[Development index](README.md) · [sqlapp-jdbc specification](sqlapp-jdbc-spec.md)

Status: implemented (2026-12-28). Examples describe the implemented API. This specification covers automatic
conversion of one database column to one Java property, including Map values.

## Goal and existing behavior

An entity should declare JSON conversion once and use the same conversion for
reads and writes. The common case needs only one annotation. Database types and
DDL remain governed by the canonical Schema and its dialect.

Currently JSON and JSONB use String as their shared Java representation.
JsonStringConverter passes strings through and serializes other objects, while
ResultMappingPlan reads JDBC objects and uses class-based Converters. Neither
provides a property-specific, generic-type-aware JSON round trip. H2 already has
a JSON JDBC handler for UTF-8 binding; reuse it rather than replacing it.

## Public API

Add a runtime annotation in dev.sqlapp.jdbc.client:

```java
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.FIELD, ElementType.RECORD_COMPONENT})
public @interface DbJson {
    boolean ignoreUnknownProperties() default false;
}
```

```java
record Document(
    @DbId int id,
    @DbColumn(typeName = "jsonb") @DbJson DocumentBody body,
    @DbColumn(typeName = "jsonb") @DbJson Map<String, Object> attributes,
    @DbColumn(typeName = "jsonb")
    @DbJson(ignoreUnknownProperties = true) Map<String, DocumentBody> versions
) {}

record DocumentBody(String title, List<String> tags) {}
```

The database declaration is needed only when generating or explicitly declaring
column structure. For a registered Schema, the minimal runtime declaration is
just @DbJson on the property. JSON conversion can also be used on textual columns
that intentionally store JSON; the annotation does not change their database type.

Provide equivalent optional EntityMapping methods, compiled to the same property
policy as annotations:

```java
EntityMapping.of(Document.class)
    .json("body")
    .json("attributes")
    .json("versions", true);
```

The boolean has the same meaning as ignoreUnknownProperties. Programmatic
settings override the annotation for that property. Do not change DbColumn into
a runtime codec setting. Do not infer JSON conversion merely from a Map or Bean
Java type; existing unannotated mappings retain their behavior.

## Supported Java types

| Declared property type | JSON representation and read result |
|---|---|
| Bean or record | JSON object; recursively map its properties |
| Map<String, Object> | JSON object with dynamic keys and recursively untyped values |
| Map<String, T> | JSON object; deserialize each value as the declared T |
| List<T> or T[] | JSON array; deserialize elements as the declared T |
| Object | Any JSON value, using the untyped rules below |
| String, boolean/wrapper or numeric type | Corresponding JSON scalar, with checked conversion |

Nested combinations such as Map<String, List<DocumentBody>> are supported.
Resolve java.lang.reflect.Type, including inherited bound type variables; never
erase nested types to Class. Initially support Map and List interfaces, not
arbitrary concrete collection classes or Set semantics. Reject raw collections,
unresolved type variables, wildcards and non-String Map keys when compiling the
mapping, with the property name and an actionable alternative. Bean/record shape
and constructor access follow the JSON codec contract, independently of entity
row constructors. Map keys are case-sensitive data, not SQL identifiers.

Untyped objects use LinkedHashMap<String, Object>, arrays use ArrayList<Object>,
strings use String, booleans use Boolean, integral numbers use BigInteger and
fractional/exponent numbers use BigDecimal. JSON null becomes Java null, including
nested values. Never round an untyped number through double. Map insertion order
may be retained for readability but JSON object order and exact JSON formatting
are not a persistence guarantee. Empty maps and lists remain empty objects and
arrays. A typed scalar must match the JSON value kind; overflow, fractional to
integral conversion and primitive nulls fail instead of losing information.

## Unknown and missing properties

ignoreUnknownProperties defaults to false. A JSON object member absent from its
Bean/record target fails with the entity property and JSON path. Setting true
skips such members recursively throughout that property's Bean/record graph,
including typed values inside Maps or Lists. It does not hide malformed JSON,
type mismatches, duplicate keys, numeric overflow or constructor failures.

All keys of a Map are recognized and retained; the option never filters Map
entries. For Map<String, DocumentBody>, arbitrary keys are retained while the
option controls unknown members inside each DocumentBody. For Map<String,
Object>, every key and nested key is data, so the option has no filtering effect.

A Java member missing from JSON is a separate concern: reference members receive
null, primitive members fail, and explicit required/constructor validation may
reject missing values. No implicit empty collection is substituted. A member's
absence never means that its containing database column was omitted from an
UPDATE. Ignoring unknown members loses them on a later full-column write; callers
requiring preservation should use a Map or model those members explicitly.

## Read and write semantics

- SQL NULL reads as Java null. A Java null writes SQL NULL, subject to existing
  column constraints. JSON literal null also reads as Java null; a subsequent
  write produces SQL NULL. Distinguishing those two nulls requires raw JSON
  handling outside this initial API.
- Annotated String properties are JSON string values: Java hello serializes as
  the JSON string "hello", not as a raw document. Existing unannotated String
  properties remain the way to hold raw JSON text.
- Serialize an annotated non-null property exactly once before column conversion
  and dialect binding. Deserialize normalized JSON text exactly once before
  entity construction or assignment. The annotation takes precedence over the
  general Java-target Converters only for that property.
- Read annotated result columns with JDBC getString so the driver provides JSON
  text, including for H2 bytes and PostgreSQL wrappers. Shared root/child tree
  readers do the same for Schema JSON/JSONB columns before Row conversion.
  The codec also accepts text, character LOBs and strict UTF-8 bytes for internal
  materialization. It never serializes a driver wrapper or decodes vendor binary
  storage formats. Write binding remains owned by existing dialect handlers.
- Reject invalid syntax, trailing documents and duplicate object keys. Reject
  non-finite numbers and cyclic Java graphs with contextual errors. Keep parser
  resource limits enabled. Do not enable polymorphic default typing or load a
  Java class named by stored JSON.
- User Jackson annotations may define names and visibility, but must not weaken
  the property-level unknown-member rule or enable unsafe type instantiation.
  Reuse the repository's Jackson version; do not mutate a global shared mapper.
- JSON is one column value, including a root array. Never expand a JSON List into
  SQL IN parameters or treat nested JSON objects as entity child relationships.
  Persistence replaces the entire selected column; JSON path updates and merge
  patches are outside this feature.

## Coverage and boundaries

The same compiled property codec must cover find, typed SQL query results,
record/Bean projections, insert/update/merge, batches and entity tree/session
materialization and writes. Query aliases still resolve through existing column
mapping. An unregistered result class may use the annotation too. Custom
RowMapper callbacks retain responsibility for their own conversion.

Arbitrary SQL parameter objects, scalar query targets, raw Schema Row operations
and file imports do not automatically acquire Entity annotations. In particular,
JSONL/YAML file format support is separate from JSON column mapping. No new
parameter directives, import semantics or global converters are introduced here.

SchemaDeclaration must understand annotated properties without attempting to
infer a relational type from the Bean or Map. For an existing column, retain its
Schema type unless a structural change is explicitly declared. For a new column,
require an explicit DbColumn type or typeName: JSON versus JSONB versus textual
storage has no universal safe choice. JSONB examples need a supporting dialect.
Reject binary, numeric and other incompatible storage columns. The annotation
alone never applies DDL or modifies Schema XML.

An excluded/transient or relationship property cannot also declare JSON mapping;
report the conflict. Reject JSON mapping on identity, generated, version or audit
properties in this initial scope, rather than silently bypassing their contracts.

Read failures use ResultMappingException; declaration and write failures follow
existing mapping/write diagnostics. Include entity/result type, property,
column/alias, JSON path and expected Java type where available. Preserve causes
without placing full JSON payloads in default messages or logs. Existing batch
results must identify the failed input and retain transaction/outcome facts.

## Implementation boundary and compatibility

The affected runtime module is sqlapp-jdbc. The smallest implementation is an
immutable property codec policy shared by ResultTypeMetadata, EntityBinding,
ResultMappingPlan and the object-to-Row adapters used by EntityWriter and
EntitySession. Preserve generic Type in that policy and cache codecs per client
and resolved property type/settings. All write paths must reuse the adapter;
serializing independently in each facade risks inconsistent behavior.

SchemaDeclarationCompiler needs annotation-aware validation, not a second schema
model. Any necessary reusable JSON Type API or JDBC normalization belongs in
sqlapp-core; vendor wrappers and binding stay in owning dialects. Reuse
JsonConverter and existing JdbcTypeHandler facilities where their contracts fit.
No dependency version changes or new module dependencies are planned. Spring
uses the same client mapping, without a separate JSON implementation.

These are additive APIs. DbJson and EntityMapping.json enable property-scoped
conversion; no existing public API is removed. Shared tree readers now read JSON
columns as JDBC text before Row conversion, correcting byte-array/wrapper
serialization. Existing unannotated mappings retain their current
semantics. The stricter parsing and property conversions apply only when the
new mapping is explicitly enabled. Entity generation from Schema is a separate
feature; do not silently switch generated String JSON properties to Maps.

## Required verification before implementation completion

1. Codec tests: Bean/record, typed and untyped Maps, nested generic collections,
   inherited types, scalar roots, precise numbers, Unicode, empty containers,
   nested nulls, SQL NULL and JSON null.
2. Policy tests: strict/ignored unknown members at every nesting level, Map keys
   retained, missing members, primitives, invalid shapes, duplicate keys,
   trailing input, overflow, cyclic graphs and safe type handling.
3. Metadata tests: annotation targets, builder precedence, invalid generic types,
   conflicting roles, Schema-backed and explicit JSON/JSONB/text declarations,
   new-column ambiguity and unannotated compatibility.
4. Runtime tests: find and typed SELECT projections, generated CRUD, merge,
   batch and tree/session paths, resource lifecycle, diagnostics and exactly one
   serialization/deserialization per mapped value.
5. Embedded H2 round trips verify that JSON documents are not double encoded,
   including byte-returning JDBC reads through the typed result mapper. Test
   driver wrappers with fixtures; distinguish those from actual DB evidence.
   Real PostgreSQL JSON/JSONB and other database verification remains opt-in,
   requiring explicit authorization; no cross-database claim follows from H2.
6. Publish English/Japanese user guidance and API documentation only with the
   implementation, including raw String versus annotated String and unknown
   member loss on full-column replacement. Run focused class, module and directly
   dependent checks in repository order.
