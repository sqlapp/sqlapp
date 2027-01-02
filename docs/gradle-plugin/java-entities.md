# Generate Java entities from Schema XML

[Gradle plugin](README.md) · [Task reference](task-reference.md) · [Java schema declarations](java-schema.md)

`generateJavaEntities` generates mutable scalar POJOs for sqlapp-jdbc from a
reviewed Schema XML. It reads files only: it neither connects to a database nor
generates or executes ALTER SQL. Related objects, child collections, inheritance,
records, JPA, Lombok and custom templates are outside its scope.

Maven projects use the goal of the same name; see
[the Maven guide](../getting-started/maven.md#generate-sqlapp-jdbc-entities-with-the-maven-plugin).

## Choose the source of truth

Choose one direction for each table:

- Database or Schema XML first: export and review Schema XML, then regenerate
  Java bindings. Compare old and new XML with
  [generateDiffSql](schema-sql-and-html.md) to produce change SQL.
- Handwritten Java first: use [generateJavaSchema](java-schema.md), supplements
  and a reviewed baseline to produce the desired Schema and change SQL.

Generated runtime bindings are not a complete DDL declaration. Do not feed them
back into the Java-first workflow to derive database changes. Keep services,
validation and other handwritten behavior in separate files.

## Minimal configuration

```groovy
plugins {
    id 'java'
    id 'dev.sqlapp.db' version '<sqlapp-version>'
}

repositories { mavenCentral() }

dependencies {
    implementation 'dev.sqlapp:sqlapp-jdbc:<sqlapp-version>'
}

generateJavaEntities {
    schemaFile = layout.projectDirectory.file('schema/catalog.xml')
    packageName = 'com.example.entities'
}
```

Run the task, review the sources and its manifest, and compile when ready:

```shell
./gradlew generateJavaEntities
./gradlew generateJavaEntities --preview
```

The second command sets the task's `dryRun` property. Gradle's own `--dry-run`
only displays the task graph and does not perform the generator's validation.

The output defaults to `build/generated/sources/sqlapp/entities`. No source set
or compilation dependency is added automatically. To opt in explicitly:

```groovy
sourceSets.main.java.srcDir(tasks.named('generateJavaEntities'))
```

This connects the declared output and runs generation before compilation. A
[runnable offline example](../../examples/gradle/README.md#java-entity-generation)
uses the bundled fictional Schema and requires no database.

## Selection and overrides

Unspecified `tables` selects every ordinary table; explicitly setting an empty
list fails with `NO_TABLES`. Views and materialized views are not generated.
Names are literal, case-sensitive SQL identifiers; dots are not split. Use
qualifiers when a short name is ambiguous:

```groovy
generateJavaEntities {
    addTable('EMPLOYEE')
    // Alternatively: addTable('CATALOG', 'APP', 'EMPLOYEE')
    configFile = layout.projectDirectory.file('schema/entities.yaml')
}
```

Alternatively, set `viewpointsFile` and `viewpointId` together to select an
existing [viewpoint](../schema/viewpoints.md). This is mutually exclusive with
`tables`. Qualification is still determined against the entire input Schema,
including tables outside the selection.

The command processes one catalog per run. Export different catalogs to separate
Catalog XML files and use separate output directories. Schema or SchemaCollection
XML roots are alternatives within one catalog. Independent runs must not share
a manifest directory: a run removes its obsolete managed sources.

The optional YAML contains overrides only; it cannot replace task paths, selection
or execution settings:

```yaml
qualification:
  catalog: auto
  schema: auto
typeMappings:
  UUID: java.util.UUID
tables:
  - table: EMPLOYEE
    className: Employee
    columns:
      EMPLOYEE_NAME:
        propertyName: employeeName
      STATE:
        javaType: com.example.State
      INTERNAL_NOTE:
        exclude: true
```

Each table selector can instead be a mapping with catalog, schema and name. An
override must resolve to exactly one selected table. Column choices are
`propertyName`, `javaType`, `generated`, `exclude`, `json` and
`ignoreUnknownProperties`; exclusion cannot be
combined with other choices and cannot remove a primary-key column.

Naming converts `EMPLOYEE_NAME` to `EmployeeName` / `employeeName`, and leading
acronyms to properties such as `URLName` → `urlName` and `IPAddress` → `ipAddress`.
Primary-key annotation order follows the key, rather than physical column order.
Catalog/schema qualification is emitted only when ambiguous in the full input
with `auto`; `always` and `never` are available for explicit environment policies.
Invalid names and collisions require an override; the generator does not silently
rename them. Java temporal defaults use java.time, including legacy SQL datetime
types. Existing DataType default-class behavior is unchanged.

## JSON values

JSON/JSONB columns still generate raw String properties by default. To generate
structured values and their JSON mapping together, opt in per column:

```yaml
tables:
  - table: DOCUMENT
    columns:
      ATTRIBUTES:
        javaType: java.util.Map<java.lang.String, java.lang.Object>
        json: true
      BODY:
        javaType: com.example.DocumentBody
        json: true
        ignoreUnknownProperties: true
```

`json: true` emits `@DbJson`. `ignoreUnknownProperties` defaults to false and may
only be supplied with `json: true`; true emits
`@DbJson(ignoreUnknownProperties = true)`. Unknown Bean members are then ignored
recursively and lost on a full-column write; Map keys remain data and are retained.
The Bean class itself must be supplied by the application.

A JSON `javaType` accepts fully qualified Bean classes, scalar value types,
`java.util.Map<java.lang.String, T>`, `java.util.List<T>` and arrays, including
nested combinations. Generic arguments are allowed on Map/List, not on Bean classes.
Raw collections, wildcards, non-String Map keys, concrete
collection classes and arbitrary Java source expressions are rejected. Generic
syntax is supported only for per-column JSON mappings; global type mappings
retain their qualified-class/array syntax. The same runtime JSON validator checks
available Bean member types. Unresolved types produce `UNVERIFIED_TYPE`; generate
and compile them together, or supply `validationClasspath` to validate them first.

JSON mapping requires JSON/JSONB or textual storage and cannot be combined with
primary-key or generated roles, or exclusion. Existing hidden-column rules apply.
Without `javaType`, the usual default type is kept: opting a String into JSON
makes it a JSON string value, rather than raw JSON text. JSON settings are not
inferred from a type override. Generated annotations work on registration and
CRUD without an additional programmatic JSON mapping. See
[JSON properties](../data/sqlapp-jdbc.md#json-properties) for NULL, strict parsing
and unknown-member behavior. No Bean classes or JSON schemas are generated.

## Custom types and diagnostics

An unresolved custom `javaType` produces `UNVERIFIED_TYPE`, allowing generation
before that type is compiled. A type equal to the column's default needs no such
warning. All independent validation errors are collected before failure.

`validationClasspath` is an optional `ConfigurableFileCollection`, tracked with
classpath semantics. Add already-built types to check them during generation:

```groovy
generateJavaEntities {
    validationClasspath.from(files('lib/domain-types.jar'))
}
```

It is empty by default and does not implicitly include the project's compiled
output. For an enum in the same project, leave it unset and compile the enum and
generated classes together. Connecting the main compiled output back as a
validation input would create a dependency cycle.

## Write and read behavior

A mapped null sends explicit SQL NULL, including columns with database defaults.
For a NOT NULL DEFAULT column, that insert fails unless the caller sets the value
or deliberately uses sqlapp-jdbc's `defaultWhenNull(property)` or
`useDatabaseDefault(property)` write options. Generation warns about defaults and
does not infer initialization from SQL expressions. Excluding a column uses the
existing unmapped-column write semantics; database constraints still apply.

Hidden columns are omitted with `HIDDEN_COLUMN_EXCLUDED`. A per-column override
other than exclusion includes one; a hidden primary key is always retained.
`HIDDEN_COLUMN_INCLUDED` warns that SELECT * does not return that column: use an
explicit projection containing every mapped column.

Computed columns and SQL Server ROWVERSION remain readable and are omitted from
writes and entity file exports/imports. ROWVERSION has no generated annotation;
its value is read after a select, not written back after insert or update. It
does not provide optimistic locking. Its generated override is rejected.

Identity and sequence metadata are reused. An auto-incrementable SQL type without
identity or sequence metadata is not inferred to be generated: without an explicit
generated choice, a diagnostic warns that insert sends NULL. An explicit
`generated: true` on another column alongside identity warns about drivers that
return only one generated key. Generated-value retrieval depends on the dialect;
tree writes reject generated columns without identity or sequence metadata.

## Regeneration and recovery

The output directory contains sources and `sqlapp-entities-manifest.json`.
Commit both when tracking generated sources. Prefer a dedicated directory apart
from handwritten Java. The manifest records relative paths, resolved table
identities and normalized content hashes; CRLF checkout is not treated as editing.

Clean managed sources are replaced or removed when no longer selected. Missing
selected sources are recreated. Unrelated files are untouched. A conflicting
untracked file or an edited managed source fails before publication: preserve
edits elsewhere, delete the conflicting file and rerun. Restore a corrupt manifest
from version control rather than discarding ownership information.

Sources are published before the manifest. After interruption, rerun with the same
inputs to converge; a failure reports completed and pending paths. Publication is
not atomic across the directory. Serialize runs into one directory. Dry runs
validate and plan without creating directories, temporary files or a manifest.
An unchanged command rerun performs no writes; Gradle can report it up to date.

## Five steps after a Schema change

1. Export and review the new Schema XML; keep the previous reviewed XML.
2. Compare the two XML files, generate and review change SQL, then apply it through
   the migration workflow chosen for the project.
3. Regenerate entities from the reviewed Schema, adjust explicit overrides and
   inspect warnings and removed managed sources.
4. Compile and test application CRUD, explicit projections and default handling.
5. Commit the reviewed XML, overrides, generated sources and manifest together.

`exclude` only removes a runtime property; it does not declare a database drop.
If generated bindings are later used as handwritten declarations, their omitted
columns cannot describe the complete Schema. In the Java-first workflow,
`completeScope = true` can drop objects from the previous managed scope that are
no longer declared. Review supplements and drops explicitly; do not use a
generation exclusion as evidence that database data should be deleted.

## Java API and verification scope

`GenerateJavaEntitiesCommand` in sqlapp-command exposes the same settings.
Its `getResult()` is set only after successful publication or a successful dry
run, and contains generation diagnostics, file actions, the dry-run flag and
completed/pending paths. Configuration and file failures use `CommandException`;
`EntityGenerationException` propagates unchanged with all typed diagnostics.

`EntityGenerator` in sqlapp-jdbc generates in memory from Catalog, Schema or
SchemaCollection without changing the input or accessing files. Its successful
result contains sources and warnings; validation failure throws the dedicated
exception, including when no tables are selected.

At runtime, register the generated classes with SqlappJdbcClient. Supply the original
Schema with the builder’s schema method to reuse its metadata, or omit it to let
the client discover database metadata. The same generated annotations are used
in both cases; the generation command itself never connects to discover metadata.

Generated-source compilation and CRUD were verified with Java 25 and embedded H2
and HSQLDB, with explicit Schema registration and automatic metadata discovery.
SQL Server ROWVERSION was checked through SQL assertions and a simulated JDBC
driver only. This does not establish real SQL Server execution or wider dialect
CRUD compatibility.
