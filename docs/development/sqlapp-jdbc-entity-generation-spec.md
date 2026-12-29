# Schema-to-Java entity generation

[Development index](README.md) · [sqlapp-jdbc specification](sqlapp-jdbc-spec.md)

Status: implemented (stages 1–4). Updated: 2026-12-29.

## Purpose

Generate usable sqlapp-jdbc runtime entities from an existing Schema, reducing
manual column mapping when starting from a database or Schema XML. The Schema
remains canonical. Generated classes are runtime bindings, not complete Java DDL
declarations and not a lossless reverse representation of Schema XML.

The common workflow is: export Schema XML using existing tooling, generate Java
sources into a generated-source directory, compile them, then register the classes
with the existing client. Supply an application-managed Schema or use the client's
existing metadata discovery when no schema(...) is supplied. Generation itself
never connects to a database or executes SQL; runtime discovery does connect.
Database metadata export remains a separate operation.

## Choosing the source of truth

Choose one side for each set of tables and do not round-trip between them:

| Source of truth | Schema changes | Java classes |
|---|---|---|
| Database or Schema XML | generateDiffSql between two Schema XML files | Regenerate with generateJavaEntities |
| Handwritten Java | [generateJavaSchema](../gradle-plugin/java-schema.md) with a baseline | Edit by hand |

This generator serves the first row. The workflow for a schema change is:

1. Change the development database, or edit the Schema XML.
2. When the database was changed, export the new Schema XML with exportSchemaXml.
3. Generate the ALTER SQL from the old and new XML with generateDiffSql, declaring
   column renames in renamesFile.
4. Review the SQL and apply it as a
   [versioned migration](../gradle-plugin/versioned-migrations.md).
5. Regenerate the entities from the same new XML.

The ALTER SQL and entities then come from one Schema. Generated entities are not an
input for schema changes: they state no lengths, precision or defaults, and hand
edits conflict with regeneration. To move to Java as the source of truth, generate
once, copy the classes to handwritten sources and stop regenerating them.

Passing generated entities to generateJavaSchema is not a supported workflow. In
particular, a column removed by exclude: true looks like a removed declaration: with
completeScope = true, a column recorded in the previous managed scope would be
dropped from the database.

Keep handwritten conversions and business logic in separate classes. Java has no
partial classes, and DbTable is not inherited, so a handwritten subclass of a
generated entity would need its own mapping; the initial version does not generate
or test that pattern.

## Initial scope

- One public mutable POJO per selected ordinary Schema table, with a public
  no-argument constructor, private fields and public getters/setters.
- Scalar columns, including foreign-key columns and composite primary keys.
- Explicit table/column mappings and confirmed generated-value metadata.
- Built-in rendering, naming/type overrides, in-memory preview, command and
  Gradle integration with protected regeneration.

Do not generate related objects, child collections, inheritance, records, JPA or
Lombok annotations, audit/version annotations inferred from names, validation
annotations, equals/hashCode/toString, or database default expressions as Java
initializers. Arbitrary object graphs, custom templates and merging handwritten
code are follow-up work. Unsupported table kinds fail when explicitly selected;
the default selection includes ordinary tables only and reports excluded kinds.

## Existing implementation and placement

Reuse [EntityBinding](../../sqlapp-jdbc/src/main/java/dev/sqlapp/jdbc/client/EntityBinding.java)
and the existing mapping annotations; do not introduce a second runtime mapper.
Use the shared Schema identities and data types, including their established
time-zone and interval semantics. Existing mapping support is evidence of a
reusable target, not evidence that this generator exists.

| Module | Responsibility |
|---|---|
| sqlapp-jdbc | Resolve selections, names, types and annotation metadata; render deterministic source units and expose diagnostics without filesystem access |
| sqlapp-command | Read Schema XML and optional YAML, prepare filesystem actions, maintain output manifest and publish files |
| sqlapp-gradle-plugin | Expose lazy task properties and invoke the command |

sqlapp-command already depends on sqlapp-jdbc for Java-to-Schema generation; no
new module dependency or template library is planned. Shared Schema types stay
in sqlapp-core; Java binding policy stays in sqlapp-jdbc.

## Entry points and configuration

The in-memory, command and Gradle entry points below are implemented:

- In-memory entry point: EntityGenerator.generate accepts DbCommonObject<?> and
  EntityGenerationOptions and returns EntityGenerationResult only on success.
  Supported inputs are Catalog, Schema and SchemaCollection. Reject null and
  other input kinds with an error listing these accepted types. Do not modify
  the input Schema model.
- Command: GenerateJavaEntitiesCommand.
- Gradle task: generateJavaEntities, distinct from generateJavaSchema.

The command's XML input covers one catalog. Export different catalogs to separate
Catalog XML files and generate them separately, with separate output directories
and suitable packages/class-name overrides. A manifest owns its output directory's
managed sources, so sharing that directory across independent catalog runs would
remove the other run's obsolete managed files. Schema and SchemaCollection XML
roots are alternatives for schemas within that catalog; do not combine catalogs
in a SchemaCollection XML file. The in-memory input API, shared Schema XML loading
and collection identity rules are unchanged by this feature.

The result retains resolved catalog/schema/table/column identities, Java names
and types, source paths/text, diagnostics and a deterministic plan fingerprint.
Collect independent validation errors across all selected tables/columns before
failing; do not stop at the first unsupported column. Validation failure throws
EntityGenerationException, extending SqlappJdbcException like the sibling
SchemaDeclarationException. The exception retains every error and all collected
warnings using the same typed diagnostics (code, target and message) as successful
results. Its message identifies every error's table/column and corrective action.
EntityGenerationResult has no success flag and is returned only on success.
Selecting zero tables is also an error, preventing a later publication step from
mistaking a failed or empty selection for permission to delete all managed files.
Warnings, including unresolved custom types, do not prevent generation.
No generated-source filesystem work occurs in this API; optional validationClasspath
entries are used only to resolve compiled types without initializing them.

The command requires schemaFile, packageName and outputDirectory. These are command/
task properties, not keys of configFile. configFile is an optional overrides-only
YAML file. With no selection, include all ordinary tables in the input. tables and
the pair viewpointsFile/viewpointId are mutually exclusive selectors; require both
members of that pair together. Reuse the existing viewpoint resolver. Viewpoints
select only their resolved tables, without FK closure. Short table names are
allowed only when unique; missing or ambiguous selections fail. Preserve catalog
and schema identity internally throughout resolution.

The command lives in `dev.sqlapp.data.db.command.javaentities`. Its tables property
is `List<EntityGenerationOptions.TableSelector>`, defaulting to null (unspecified).
An explicitly empty list selects zero tables and throws EntityGenerationException
with NO_TABLES; it never authorizes deleting every managed source. addTable(name)
and addTable(catalog, schema, name) append literal selectors. validationClasspath
is an optional `List<File>`, empty by default. When selecting a viewpoint, retain
the complete input Schema for generation and qualification, without FK closure.

Command-layer configuration, YAML, viewpoint, conflict, manifest and I/O failures
throw CommandException. EntityGenerationException from EntityGenerator passes
through unchanged, including all typed diagnostics. getResult() returns
GenerateJavaEntitiesResult only after successful publication or a successful dry
run, and is reset to null at the start of every run. It retains the in-memory
generation, source actions (CREATE, REPLACE, DELETE, UNCHANGED, RECOVER), a dryRun
flag and completed/pending relative paths. A dry run completes no publication
steps. On publication failure, CommandException names completed and pending paths;
getResult() remains null even if some files or the manifest have been published.
Only actual writes or deletions appear in completed/pending paths. An unchanged
manifest is neither staged nor counted, including when recreating a missing source.
A no-op rerun creates no temporary files and leaves directory timestamps unchanged;
its dry run has no pending paths.

Gradle task configuration:

```groovy
generateJavaEntities {
    schemaFile = file('schema.xml')
    packageName = 'com.example.entity'
    outputDirectory = layout.buildDirectory.dir('generated/sources/sqlapp/entities')
    // Optional: configFile = file('entities.yml')
}
```

configFile supports typeMappings (DataType enum name to Java type), qualification
and table overrides. Per-column javaType takes precedence over typeMappings, which
take precedence over built-in defaults. qualification.catalog and
qualification.schema accept auto, always or never, defaulting to auto.

Table overrides specify className and columns; each column supports propertyName,
javaType, generated, exclude, json and ignoreUnknownProperties. Exclude defaults to false and removes the field
and its accessors/annotations. Primary-key columns cannot be excluded. Report
every exclusion and its effect on inserts/updates; an excluded required column
without a database default may make inserts invalid, but is not a generation
error. Do not resolve names/types for excluded columns. Reject other column
overrides combined with exclude: true, and reject entities with no mapped columns.

Illustrative entities.yml, the optional overrides-only configFile:

```yaml
typeMappings:
  DECIMAL: java.math.BigDecimal
qualification:
  catalog: auto
  schema: auto
tables:
  - table: EMPLOYEE
    className: Employee
    columns:
      STATUS:
        javaType: com.example.EmployeeStatus
      LEGACY_PAYLOAD:
        exclude: true
  - table: {catalog: REPORTING, schema: ARCHIVE, name: 'employee.history'}
    className: ArchivedEmployee
    columns:
      EMPLOYEE_NAME:
        propertyName: employeeName
```

The scalar table selector is a short name and must resolve uniquely; use the
structured catalog/schema/name selector to disambiguate. Omitted identity parts
are matched only when unique. Column map keys are literal column names, including
dots, not qualified names. Do not split SQL identifiers on dots. Unknown keys,
DataType values, tables or columns and duplicate/conflicting overrides fail;
the YAML parser must reject duplicate map keys. Overrides must target selected
tables. Overrides carry selectors and generation choices, not duplicate SQL
column definitions already available in Schema.

The command also exposes dryRun (default false). A dry run performs the same
resolution and conflict checks, returns proposed actions and writes nothing,
including directories or manifests. Optional settings must not be required for
an ordinary schema with unambiguous names and supported types.

## Naming and source format

Use a fixed, locale-independent naming algorithm: split underscores and other
non-Java-identifier separators into words; use UpperCamelCase for classes and
lowerCamelCase for properties. If the input contains no lowercase letters,
lowercase each word using Locale.ROOT before case conversion. For mixed-case
input, preserve internal case of each word except its first letter. Thus both
EMPLOYEE_NAME and employee_name become EmployeeName/employeeName, while
employeeName remains employeeName as a property. For properties, treat a leading
uppercase run in the first word of mixed-case input as an acronym: lowercase the
whole run, except its last letter when a lowercase letter follows. Thus URLName
becomes urlName and IPAddress becomes ipAddress; class names keep URLName and
IPAddress. Do not singularize table names.
Preserve valid Unicode identifier characters. Prefix a leading digit with an
underscore; an empty result fails.

Validate Java 25 identifiers in their syntactic context. Reject reserved keywords,
boolean/null literals and illegal names; reject restricted identifiers only where
Java forbids them (for example record as a class name). Do not reject legal field
names such as record, sealed or module merely for being contextual words. Give an
override suggestion on failure. Validate getter/setter signatures as well as fields;
for example, a property producing getClass conflicts with Object. Class, property,
accessor and output-path collisions fail; never append numeric suffixes. Detect
case-insensitive and Unicode-normalized path collisions for portable output.
Validate explicit names and package segments using the same Java 25 rules.

Use getX/setX for every property, including boxed Boolean. Use fully qualified
types and annotation names in initial output to avoid import collisions. Preserve
Schema column order; sort source units by resolved table identity using a fixed
locale-independent comparator. Output UTF-8 without BOM, LF newlines and a final
newline. Escape all Java literals; do not copy remarks into source comments in
the initial version. No timestamps, absolute paths or machine-dependent values.

## Mapping and Java types

Always emit DbTable with the exact table name and DbColumn with the exact column
name, even when conventions would resolve them. With auto qualification, omit
catalog/schema unless needed for unique resolution against the whole input Schema,
including unselected tables: try table alone, then schema/table, then catalog/
schema/table. Only emit non-empty available qualifiers. always emits the available
qualifier; the never policy omits that qualifier even when auto would need it.
Fail if the resulting annotation is ambiguous in the input; suggest qualification
or a runtime mapping.
Do not claim offline uniqueness guarantees uniqueness in another environment.
Different catalogs work without regeneration when annotations omit the catalog
and the runtime tables resolve uniquely. Explicit EntityMapping overrides remain
available when deployment qualifiers differ. Runtime ambiguity fails normally.

Emit DbId(order = n) on each primary-key property, using zero-based Schema key
order rather than column order. The Schema remains authoritative at runtime;
the explicit order also avoids losing key order if a user later feeds these
classes into generateJavaSchema. This does not promise full DDL round-tripping.
A table without a primary key can generate a read/insert entity, with a diagnostic
that primary-key update/delete are unavailable.

Use boxed numeric/boolean types even for NOT NULL columns: an unassigned identity
and explicit null must remain representable. Use the following generator defaults
for temporal types instead of their legacy DataType.getDefaultClass values:

| Schema DataType | Generated Java type |
|---|---|
| DATE | java.time.LocalDate |
| TIME | java.time.LocalTime |
| TIMESTAMP, DATETIME, SMALLDATETIME | java.time.LocalDateTime |
| TIME_WITH_TIMEZONE | java.time.OffsetTime |
| TIMESTAMP_WITH_TIMEZONE | java.time.OffsetDateTime |

Oracle DATE represented as DATETIME therefore retains its time component. This
selects modern binding types without changing the shared DataType defaults or
converter time-zone policy. For other supported types use DataType.getDefaultClass
as the starting point and existing binding/converter support as the acceptance
boundary: BigDecimal for DECIMAL, String for character/CLOB, byte[] for binary/
BLOB and the shared interval representation. Type-wide overrides avoid repeating
the same choice on every column.

An unknown, generic Object, driver-owned JDBC resource, or unsupported structured/
array type has no automatic fallback. Require an explicit Java type or exclusion,
otherwise fail with table, column, SQL type and suggested override location.
javaType overrides accept qualified class names and array forms, not arbitrary
source fragments. Generic expressions are supported only for explicit per-column
json=true mappings; other overrides and global typeMappings retain their scalar/array
syntax. Box primitive types.
An explicit Java type that is the same as the column's usable generator default
(after boxing primitive scalars and resolving canonical class names) does not
produce UNVERIFIED_TYPE. This comparison uses the generator's java.time defaults,
not the legacy temporal DataType.getDefaultClass values. A type with no supported
automatic default remains unverified when explicitly supplied.

An optional validationClasspath lets the generator resolve custom types without
initializing them and check known binding/converter restrictions. Do not require
the consuming source set to have compiled. Unresolved syntactically valid custom
types, including enums in the same project, are emitted with an UNVERIFIED_TYPE
warning rather than an error. Known incompatibilities are errors; unresolved or
unprovable conversion support stays explicitly unverified until compilation and
runtime binding tests. Compilation alone is not proof of lossless conversion.

Identity and sequence-backed generation are already inferred from Schema at
runtime. Emit DbGenerated for both for readability, not because the annotation is
required. Do not duplicate identity/sequence DDL settings in its attributes.
For other columns generated: true emits the marker to declare a confirmed
trigger/default-generated value. generated: false cannot negate Schema identity
or sequence generation and is rejected for them. Do not infer generation from
ordinary default expressions, trigger text or names. Retrieval still depends on
the dialect; report existing write/tree limitations rather than promise support.
Never infer DbVersion or audit roles from metadata names.

For a mapped writable column whose DataType.isAutoIncrementable() is true but
which has neither identity nor sequence metadata, emit
AUTO_INCREMENT_TYPE_WITHOUT_GENERATION when generated is unspecified. Explain
that an unassigned mapped value writes explicit SQL NULL on insert: the SQL type
alone does not establish database generation. Do not infer DbGenerated or modify
the Schema. An explicit generated choice (true or false) suppresses this specific
warning; the existing generated-value warnings still apply when appropriate.

## Generated JSON property mappings

ColumnOverride adds nullable json and ignoreUnknownProperties choices; the original
four-argument constructor remains available. EntityGenerationResult.Property also
exposes json and ignoreUnknownProperties, retaining its original constructor.
json=true emits DbJson; ignoreUnknownProperties may only be supplied with json=true
and defaults to false. json=false or unset preserves the existing scalar source.
JSON/JSONB column defaults remain String; no JSON inference follows a Java type override.
A String explicitly mapped as JSON represents a JSON string value, not raw JSON text.

JSON javaType accepts fully qualified scalar/Bean classes, Map<String,T>, List<T>,
arrays and their concrete nested combinations. Only Map/List accept generic
arguments; parameterized Bean classes are outside this generation grammar. Arguments must be explicit,
Map keys must be String, collections must use the Map/List interfaces, and wildcards,
raw generic types and arbitrary source expressions are rejected. Generated annotations
are sufficient for runtime registration without extra programmatic JSON configuration.
Reuse JsonPropertyCodec for resolved type/member validation and storage validation.
Generation validation must not eagerly construct application JSON deserializers;
runtime decoding retains the existing deserializer behavior.
Unresolved custom types produce UNVERIFIED_TYPE and remain compilable with same-project
Beans. Supplying validationClasspath checks available classes without requiring the
consuming source set to have compiled. Do not generate Bean classes themselves.
JSON mappings require JSON/JSONB or textual storage and cannot be primary-key,
generated or excluded properties. Existing hidden-column rules remain in effect.

Acceptance: compile typed Map/List/array and Bean properties with Java 25; verify
CRUD on H2 native JSON and HSQLDB textual JSON, with explicit Schema registration
and metadata discovery. Cover ignoreUnknownProperties, unchanged scalar defaults,
unresolved and available Beans, invalid member types, generic syntax, SQL storage,
role conflicts, aggregated errors/warnings, YAML validation, safe regeneration and
same-project Beans through Gradle with configuration-cache reuse. No external DB.

## Defaults, computed columns and write limitations

A mapped null is explicit SQL NULL, not a request for the database default. Emit a
diagnostic for ordinary mapped columns with database defaults, highlighting NOT
NULL DEFAULT columns. Explain defaultWhenNull(property) and
useDatabaseDefault(property) in the result and guide. Do not automatically apply
either policy, initialize Java values from SQL expressions, or mark ordinary
defaulted columns generated: that would also change update behavior. Excluding
a column lets the existing unmapped-column insert/update semantics apply.

Hidden columns (Column.isHidden()) are omitted by default and reported with
HIDDEN_COLUMN_EXCLUDED. The unmapped-column insert/update semantics apply, letting
database defaults and constraints decide the result. Do not validate Java names
or types for omitted columns, including hidden columns with unsupported types.
A per-column override other than exclude includes a hidden column, even when the
override has no other choices. Type-wide mappings and table class-name overrides
do not opt hidden columns in. Primary-key columns are retained even when hidden;
explicitly excluding a primary-key column remains an error. Every mapped hidden
column produces HIDDEN_COLUMN_INCLUDED: SELECT * does not return it, so reading
that entity requires an explicit projection containing the mapped column.

Computed columns identified by Schema formula metadata remain readable properties;
the existing binding marks them non-writable. Do not mark them generated merely
to suppress writes.

Map SQL Server ROWVERSION to byte[] as a read-only property. Extend EntityBinding
to treat DataType.ROWVERSION as non-writable, like a formula column; the DataType
itself identifies a value that callers cannot write. Do not emit DbGenerated and
reject a generated override for it. The marker would add the column to the values
read back after an insert: together with an identity column, SQL Server's single
GENERATED_KEYS result column cannot be matched to two properties and the insert
fails with GENERATED_VALUES. It would also make tree writes reject the type. The
value is available after a select, not written back by insert or update. This is
not integer optimistic locking: never emit DbVersion.

The same read-back failure can affect generated: true on another column of a table
with an identity column. Report a diagnostic for that combination and explain it in
the guide. Also report that tree writes currently reject generated columns without
identity or sequence metadata, and that generated-value retrieval is
dialect-dependent.

Where metadata cannot identify computation/generation, do not guess; retain an
actionable diagnostic when the limitation is known and allow exclude or an
explicit generated override. Acceptance must verify actual omission of these
columns from writes; annotations alone are insufficient evidence.

## Filesystem ownership and regeneration

Prefer a generated-source outputDirectory separate from handwritten sources, but
unrelated files in it are allowed and never modified. The command creates
sqlapp-entities-manifest.json directly under outputDirectory: a
versioned manifest with relative source paths, normalized content hashes, resolved
identities, generator format version and input/config/plan fingerprints. Compare
UTF-8 text hashes after CRLF-to-LF normalization; do not normalize other whitespace
or silently ignore a BOM. Thus Git autocrlf does not create a false edit. Preserve
the prior successful manifest until publication succeeds.

Manifest format version 1 uses artifactType sqlapp.entities-manifest, formatVersion,
generatorFormatVersion, inputFingerprint, configFingerprint, planFingerprint and
sources. Each source records path, contentHash and table (catalog, schema, name).
Hashes use the sha256: prefix followed by lower-case hexadecimal. The input
fingerprint hashes normalized Schema XML text; the configuration fingerprint
includes the package, selections, overrides, viewpoint and validation classpath
contents without machine-specific absolute paths. Unknown or missing manifest
fields, duplicate paths or table identities, invalid hashes and unsupported
versions are rejected; a malformed manifest does not establish ownership.

Validate the manifest and all affected paths before mutation, collecting conflicts:

- Missing managed files are recreated if still selected, otherwise already removed.
- Existing managed files matching the previous hash can be replaced or, when
  obsolete, deleted. Files matching the new desired hash need no replacement.
- Edited managed files matching neither old nor desired content fail with the
  path and the recovery instruction: preserve edits elsewhere if needed, delete
  the file, then rerun. Edited obsolete files also block deletion.
- Untracked files block only a conflicting target path with different content.
  A target already matching desired content can be recorded without rewriting it;
  this also permits rerunning after publication interrupted before the manifest.
- Leave all unrelated untracked files untouched. Report source creation,
  replacement, deletion, unchanged files and recovered missing files separately.

When generated sources are committed, commit the manifest with them. Without it, a
later Schema change makes every changed source look like an untracked conflict.
Without a prior manifest, use the same target collision rule; never delete
untracked files or adopt an unrelated tree wholesale. No force overwrite option
is needed. Invalid/unsupported manifests fail with an actionable explanation;
do not infer ownership from malformed data. Selection changes can remove obsolete
managed files only under the rules above.

Resolve all paths beneath outputDirectory, reject absolute/traversal manifest
paths and symlink/junction escapes, and reject overlapping input/config/output
paths. Managed sources and the manifest must be regular files without following
file symlinks, even when their targets are inside outputDirectory. Revalidate
affected content before mutation. Stage files in the destination
filesystem, use atomic file replacement where supported and publish the manifest
last. Report I/O failure and completed/pending paths; do not claim directory-wide
atomicity or successful completion after partial publication. Clean temporary
files on handled failures. A hard interruption may leave temporary files; they
must not be mistaken for managed sources or block a rerun.

Rerunning with the same inputs converges without deleting the whole directory:
already-published content matches the desired hash, unpublished content matches
the old hash or is missing, and already-deleted obsolete files remain absent.
If inputs changed after interruption and a file matches neither baseline nor the
new desired output, use the same explicit edited-file recovery. No lock service
or recovery journal is required initially. Concurrent generation into the same
directory is unsupported; callers must serialize runs. Hash revalidation is not
a concurrency guarantee. Corrupt manifests and genuine edits remain visible
errors rather than being silently accepted as a new baseline.

## Gradle and documentation

GenerateJavaEntitiesTask exposes lazy file/directory/scalar properties. tables is
a ListProperty<TableSelector> (unset versus explicitly empty is preserved), and
validationClasspath is a ConfigurableFileCollection annotated as Classpath. The
outputDirectory location is Internal; publishedOutputDirectory declares the actual
optional output only when dryRun is false, preventing Gradle from creating the
output directory for previews. outputLocation and primitive tableIdentities track
configuration inputs. The CLI --preview sets dryRun; Gradle --dry-run only shows
the task graph. The task does not enable build-cache restoration.

Use lazy file/directory/scalar properties and accurate input/output declarations.
The conventional output is build/generated/sources/sqlapp/entities; schemaFile
and packageName remain required. Never connect to a database during configuration.
Do not automatically attach output to a source set or run generation for every
Java compilation: document explicit source-set/task wiring. validationClasspath is
optional, modeled as a classpath input and never implicitly wired to the consuming
source set's compiled output. A custom type in that source set must compile with
the generated sources without a generation/compilation cycle. Initial delivery
need not claim build-cache support;
up-to-date/configuration-cache behavior must be tested without bypassing ownership
checks when the task executes.

Implementation must update the English/Japanese user guides, task reference and
an executable Gradle example. Explain explicit Schema versus automatic discovery
(the latter verified in the existing client with H2/HSQLDB), environment-dependent
qualifiers, defaultWhenNull, generated/computed limitations, unverified custom
types, delete-and-rerun recovery, removal of obsolete managed files and committing
the manifest together with committed sources. Include the source-of-truth choice, the
schema-change workflow, the exclude/completeScope warning and where to keep
handwritten code. Generated
runtime bindings must not be treated as complete desired DDL.

## Delivery and acceptance

1. Implement the in-memory generator and compile generated sources using Java
   25. Test deterministic bytes, annotations, nullability, generated/composite
   keys, no-PK diagnostics, types and explicit overrides. Register compiled classes
   with the original Schema and exercise CRUD in embedded H2/HSQLDB, including
   generated-key write-back. Cover case-sensitive identities, multiple schemas,
   quoted identifiers, Unicode, contextual identifiers in legal/illegal positions,
   literals and naming/path collisions. Add all-uppercase schemas, modern temporal
   defaults (including DATETIME/SMALLDATETIME), per-DataType overrides, aggregated
   errors, leading acronyms (URLName, IPAddress) and excluded unsupported columns;
   reject excluded PK columns. Verify
   composite key order differs from column order, registration with a different
   catalog and metadata discovery without explicit Schema. Test NOT NULL DEFAULT
   insert failure with plain null and success with defaultWhenNull, then ordinary
   updates; computed-column omission and ROWVERSION mapping/diagnostics need SQL/
   binding tests, with SQL Server SQL assertions offline, not claimed real-server
   execution. With a stub driver that returns only one GENERATED_KEYS column, verify
   that inserting into a table with IDENTITY and ROWVERSION succeeds, writes back the
   identity and omits ROWVERSION from the SQL. Verify that update, merge and tree
   writes also omit it, for generated and handwritten entities, and that generated:
   true beside an identity column produces the diagnostic.
   Verify H2 INVISIBLE columns: default omission permits insert and SELECT *;
   a column override retains the column and warns that SELECT * cannot populate
   it, while an explicit projection works. A hidden primary key is retained with
   the same warning. Cover skipped hidden columns with invalid derived Java names
   and unsupported SQL types, and explicit exclusion. Redundant explicit default
   Java types (including modern temporal defaults, primitive boxing and type-wide
   mappings) must not produce UNVERIFIED_TYPE. Cover auto-incrementable SQL types
   without identity/sequence metadata: the NULL-on-insert warning is emitted,
   generation is not inferred, and identity/sequence metadata or an explicit
   generated choice suppresses this warning.
2. Add the command and filesystem tests: selection/viewpoints, concise defaults,
   invalid YAML/options, byte-identical reruns, changed/removed tables, handwritten
   edits, unrelated versus conflicting untracked files, missing files, corrupt
   manifests, a missing manifest, path escapes and dry runs. Cover CRLF checkout, deletion of an edited
   file followed by successful regeneration, and injected interruption after each
   publication step followed by same-input recovery. No external DB needed.
3. Add the Gradle task and documentation with TestKit coverage for registration,
   conventions, property mapping, explicit compilation wiring, reruns and
   configuration-cache reuse. Compile generated entities with a same-project enum
   override without supplying validationClasspath or compiling the enum first;
   assert UNVERIFIED_TYPE and no task cycle. Test supplied-classpath validation
   separately. Run command tests before plugin tests.

## Review disposition

The initial cross-review identified ordinary-use blockers in naming, legacy
temporal defaults, overly strict regeneration and mandatory custom-type loading.
This revision replaces those contracts before implementation. It also clarifies
runtime metadata discovery, portable qualifier defaults, overrides-only YAML,
viewpointsFile/viewpointId, column exclusion, default/null behavior, computed and
ROWVERSION handling, generated markers, context-sensitive Java names and PK order.
A follow-up review made ROWVERSION read-only instead of generated, fixed the
manifest location and added the leading-acronym rule. The source-of-truth section
records that Schema XML differences, not generated entities, drive ALTER SQL.
The acceptance cases above are implementation requirements, not executed evidence.

No existing API signature or Schema XML change is intended. One existing runtime
behavior changes: EntityBinding treats ROWVERSION columns as non-writable, also for
handwritten entities, so writes omit them and entity-based file exports omit them
like computed columns. Report this as an incompatible change. New generator options,
manifest/output format and task names are public contracts once implemented;
report incompatible changes under the pre-1.0 policy. This proposal adds no new
database support guarantees. External-database acceptance remains separately
authorized work; supported dialect metadata is not evidence of generator CRUD
compatibility on that database.
