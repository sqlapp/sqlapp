# Java schema declarations

[Gradle plugin](README.md) · [Task reference](task-reference.md) · [sqlapp-jdbc](../data/sqlapp-jdbc.md)

Status: experimental. `generateJavaSchema` compiles annotated Java classes to
Schema XML and to the SQL that changes your current schema to it. It connects
to no database and executes nothing: review the files, then apply the SQL as a
[versioned migration](versioned-migrations.md).

## Declare the tables

The classes are the same ones that [`sqlapp-jdbc`](../data/sqlapp-jdbc.md#writing-objects)
reads and writes, with the same naming rules. The DDL details are optional
annotation elements:

```java
@DbTable(value = "EMP", remarks = "Employees")
@DbUnique(name = "UK_EMP_CODE", properties = "code")
@DbForeignKey(name = "FK_EMP_DEPT", properties = "deptId", references = Department.class)
public class Employee {
    @DbId
    @DbGenerated(identity = true)
    private Long id;
    @DbColumn(length = 10, nullable = DbNullability.NOT_NULL)
    private String code;
    @DbColumn(length = 10, scale = 2)
    private BigDecimal salary;
    @DbColumn(scale = 6)
    private LocalDateTime hiredAt;
    private Integer deptId;
}
```

A detail that cannot be derived is an error, not a guess: a new `String` column
needs a `length`, a `BigDecimal` a `length` and `scale`, and a time or timestamp
column a `scale` with its fractional seconds digits, because the default differs
between databases. All problems are reported together. Use `@DbIndex` for
indexes, and `typeName` for a database type such as `jsonb`.

### Partition maintenance

Declare a date/time RANGE policy on an entity:

```java
@DbTable(value = "events", schema = "public")
@DbPartitioning(property = "createdAt", timeZone = "Asia/Tokyo",
    ahead = 3, retention = 12, start = "2026-01-01")
public record Event(@DbId long id,
    @DbId @DbColumn(value = "created_at", scale = 6) LocalDateTime createdAt) {}
```

The `property` is a mapped Java property; the generated `partitionBy` is its
resolved database column name. `timeZone` is required. The default `interval`
is MONTH; HOUR, DAY and YEAR are also available. `ahead` defaults to 1,
`retention` to 0 (no expiry reporting), and `yearStartMonth` to 1.
An optional `id` overrides the stable schema/table policy ID; `nameTemplate`
overrides partition names, and `start` selects the first initialization period.
Retention only reports expired partitions and never permits deletion.

`generateJavaSchema` writes `maintenance.yaml` beside the schema artifacts when
there are annotated policies. It removes that file when policies are removed,
and after a compile or SQL generation failure. The report includes its hash.
Apply the reviewed schema SQL first, then point `planMaintenance` and
`applyMaintenance` at this file, as described in
[Partition maintenance](partition-maintenance.md#initializing-an-empty-table).
Initialize before inserting rows. The candidate Schema and schema SQL create an
ordinary table; the existing maintenance planner validates database capabilities,
keys and constraints and initializes only empty ordinary tables on supported
databases. A populated ordinary table is not rebuilt. On an already partitioned
table the policy verifies the key and maintains missing periods.

Each range period can also have HASH subpartitions:

```java
@DbTable(value = "events", schema = "public")
@DbPartitioning(property = "createdAt", timeZone = "Asia/Tokyo",
    subpartitionBy = @DbSubpartitioning(property = "tenantId", count = 4))
public record TenantEvent(@DbId long id, @DbId int tenantId,
    @DbId @DbColumn(scale = 6) LocalDateTime createdAt) {}
```

`subpartitionBy` is optional. When configured, `property` must name another mapped
property and `count` must explicitly specify at least 2 hash buckets per period.
The generated YAML resolves that property to `subpartitionBy.column` and writes
`type: HASH`. The shared maintenance planner checks vendor-specific key types,
constraints and version support; unsupported configurations are reported rather
than ignored. MySQL, MariaDB, OceanBase 4.2+ MySQL, PostgreSQL 11+, Oracle 18c+ and SAP HANA 2.0+
support HASH subpartition initialization (on MySQL, MariaDB and OceanBase MySQL,
supported non-integer columns automatically use `SUBPARTITION BY KEY`). Primary and unique keys must include the required
partition keys; the example includes both keys in its primary key.

Java callers can use `SchemaDeclarationResult.partitionPolicies()` with the shared
maintenance API. This declaration supports one date/time range key; expression,
list and top-level hash partition definitions remain supplemental Schema or
advanced maintenance configuration.

### Indexes

`@DbIndex` takes property names for the keys. `where` makes a partial or filtered
index, and `includes` adds non-key columns:

```java
@DbIndex(name = "ux_employee_active_email", properties = "email",
    unique = true, where = "deleted_at IS NULL")
@DbIndex(name = "ix_employee_department", properties = "departmentId",
    includes = {"name", "email"})
```

`where` is SQL as written after WHERE, without the keyword, using the database
column names; property names are not replaced. `includes` takes property names,
which must not be keys; their order means nothing, and sqlapp writes them ordered
by column name. A unique partial index is unique only among the rows that satisfy
the predicate: it is no key for merges or foreign keys.

A predicate or included columns that Java does not state keep their baseline
value, also when the keys or uniqueness change. `noWhere = true` and
`noIncludes = true` remove them. A changed predicate follows the rule of CHECK
conditions: a different text against an exported baseline fails, and the
previous reviewed candidate with `baselineReportFile` allows the change. Changing
a predicate or the included columns recreates the index.

The task fails when the database cannot create the feature instead of leaving it
out. sqlapp writes predicates for PostgreSQL, SQL Server 2008 and later, SQLite,
Firebird 5 and later, Spanner and Db2 for i, and included columns for PostgreSQL
11 and later, SQL Server 2005 and later, Cockroach, Spanner, Phoenix and unique
indexes of Db2 for z/OS, each with its own restrictions. On SQL Server an index with
included columns and no stated kind is a nonclustered rowstore index.

### Virtual foreign keys

Use `@DbForeignKey(virtual = true)` to declare a relationship without enforcing
it in the database:

```java
@DbForeignKey(name = "FK_EMP_DEPT", properties = "deptId",
    references = Department.class, virtual = true)
```

The same property, type and referenced-key validation applies as for a physical
FK. The candidate Schema XML retains the virtual relationship;
`generateJavaSchema` excludes it from SQL and writes explicit table and column
relationships to `foreignkey/java-schema.txt` under `outputDirectory`. Use that
directory as `foreignKeyDefinitionDirectory` when working from a database export.
The file is empty when there are no virtual relationships, and is removed after
a compile or SQL-generation failure. The text format cannot quote identifiers;
names containing dots, commas, parentheses, line breaks or relationship delimiters
are rejected instead of generating an unreadable definition.

When the referencing columns have no supporting index, sqlapp reports
`VIRTUAL_FOREIGN_KEY_INDEX_CREATED` and generates a nonunique index named
`ix_<constraint-name>` (with a numeric suffix on collision). The SQL creates the
index. An existing PK, UNIQUE constraint or unfiltered ordinary B-tree index
whose leading columns match the FK columns in order is reused; included columns,
partial indexes and trailing key columns do not count. Automatically generated
indexes are managed in the scope and reused on later runs. Physical FKs keep
their existing behavior. `onDelete` and `onUpdate` rules require a physical FK;
a virtual relationship cannot cascade database writes.

### CHECK constraints

`@DbCheck` declares a table CHECK constraint. Write the condition without the
`CHECK` keyword, in SQL that uses the final column names:

```java
@DbTable("EMP")
@DbCheck(name = "CK_EMP_SALARY", expression = "SALARY >= 0")
public class Employee { ... }
```

The text is used as written. `nameCase`, Java property names and
`renamesFile` do not change it, and it is not translated between
databases. Unquoted names follow the case folding of the database: when the
generated DDL quotes a column, as H2 does for lower-case names, quote it the same
way in the condition (`"salary" >= 0`). The report notes every declared condition
(`EXPRESSION_AS_WRITTEN`) and every table whose renamed columns may still appear
in a condition (`EXPRESSION_ON_RENAMED_TABLE`).

When the baseline already has a CHECK constraint of that name, a text that is
equal after ignoring whitespace and enclosing parentheses keeps the baseline text
and generates no SQL. Any other difference fails the task, because the database
may have rewritten the same condition, for example to `([SALARY]>=(0))`. Declare
the baseline text when both mean the same.

To change a condition on purpose, use the reviewed `candidate-schema.xml` of the
previous run as `baselineFile` and its `java-schema-report.json` as
`baselineReportFile`. The task checks that the report records that candidate,
ignoring CRLF line ends, and then replaces a CHECK constraint of the previous
`managedScopeFile` whose condition changed. The report notes it as
`EXPRESSION_REPLACED`; adding the new constraint checks every existing row.
With an exported baseline, declare the new condition under a new name and drop
the old constraint in `dropsFile`.

### Sequences

`@DbSequence` declares a schema-level sequence. It uses the schema of the
declaring table unless it names one. Several classes may declare the same
sequence when they state the same values; different values are an error.

```java
@DbTable("ORDERS")
@DbSequence(name = "ORDER_NO_SEQ", start = 1000, startSpecified = true)
public record Order(@DbId int id,
        @DbColumn(defaultValue = "NEXT VALUE FOR ORDER_NO_SEQ") Long no) { }
```

Set `startSpecified` or `incrementSpecified` to state a value, so that `0` and
negative values can be stated too. A value without its flag and an increment of
`0` are errors. An unstated value of a new sequence is left to the database's
default, and the report notes it as `SEQUENCE_DATABASE_DEFAULTS`. Bounds, cache
and cycle settings go in a supplement file, which must agree with the stated
values. The task fails when sqlapp cannot create sequences for the database.

The start applies when the sequence is created. When the baseline already has
the sequence, the baseline start is kept and the report notes
`SEQUENCE_START_KEPT`, because changing it would restart a live sequence.
Restart one with a reviewed migration. A changed increment is changed.

`@DbGenerated(sequence = "ORDER_NO_SEQ")` makes the column take its values from
a sequence that is declared, or in the baseline or a supplement. Write
`SCHEMA.NAME` for a sequence of another schema; an unqualified name is looked up
in the table's schema first, and an ambiguous or unknown name is an error, as is
a sequence on an identity column. Where sqlapp can fetch sequence values before
an INSERT, as on H2, PostgreSQL, Oracle or SQL Server 2012 and later, it fills
the property. On other databases the task fails unless the CREATE TABLE uses the
sequence, for example through a `defaultValue` such as
`NEXT VALUE FOR ORDER_NO_SEQ`. State such a default also when other programs
insert rows.

A declared sequence is recorded in `managed-scope.yaml`. A sequence that a
column only uses is not managed. A sequence that is no longer declared is kept,
until it is dropped with `kind: SEQUENCE` in `dropsFile` or with
`completeScope = true`. A drop fails while a column or a view, trigger or routine
of the Schema still uses the sequence. It also fails when the same run stops
those uses: some databases' SQL would drop the sequence first. Remove the uses
in one migration, and drop the sequence in the next. SQL outside the Schema,
such as application queries, is not checked.

## Run the task

```groovy
plugins {
    id 'java'
    id 'dev.sqlapp.db' version '<sqlapp-version>'
}

dependencies {
    implementation 'dev.sqlapp:sqlapp-jdbc:<sqlapp-version>'
}

generateJavaSchema {
    classNames = ['com.example.Department', 'com.example.Employee']
    baselineFile = file('schema/current.xml')
    managedScopeFile = file('schema/managed-scope.yaml')
}
```

Export the baseline with `exportSchemaXml`. Without one, the task declares a new
database and needs to know the product:

```groovy
generateJavaSchema {
    classNames = ['com.example.Department', 'com.example.Employee']
    databaseProduct = 'PostgreSQL'
    databaseVersion = '17'
    defaultSchema = 'public'
}
```

| Output in `build/java-schema` | Content |
|---|---|
| `candidate-schema.xml` | The desired schema, usable by `generateHtmlDocs`, `diagnoseDdlRisk` and the other Schema XML tasks |
| `schema-changes.sql` | SQL from the baseline to the candidate; empty without differences |
| `managed-scope.yaml` | The objects that Java manages; commit it after the review and pass it to the next run |
| `java-schema-report.json` | `status`, fingerprints, resolved table and column names, and notes |

Equal inputs produce the same bytes. The task never overwrites its inputs.

When the declarations cannot be compiled or their SQL cannot be generated, the
task fails and the directory holds only `java-schema-report.json` with
`"status": "FAILED"`, `"executablePlan": false`, the failing `stage` and all
errors, and, when the compiler got that far, `partial-candidate-schema.xml` for
diagnosis. The candidate, SQL and scope of an earlier run are removed, so a
stale `schema-changes.sql` is never taken for this run's output. The partial
candidate is incomplete: do not use it as a baseline. A failed report is also
rejected as `baselineReportFile`. Configuration errors, such as an unknown
database or a missing input file, still leave the directory unchanged.

`structuralFingerprint` in `inputs` covers only what shapes the Schema: tables,
columns and their annotations, mapping settings, supplements, drops, renames and
settings. `@DbVersion`, `@DbChildren` and other runtime-only metadata do not
change it. `fingerprintVersion` records the algorithm.

## What changes and what does not

- Tables, columns and other objects of the baseline that Java does not declare
  are preserved.
- A detail that Java does not state keeps its baseline value. The report notes
  where the Java type suggests something else.
- Removing a property or class drops nothing. State the drop in `dropsFile`, or
  set `completeScope = true` to drop every object of the previous
  `managedScopeFile` that is no longer declared.
- A rename is never inferred. State it in `renamesFile`, the same
  [column rename declarations](column-renames.md) as for `generateDiffSql`. A file
  with table renames is an error here.

```yaml
formatVersion: 2
drops:
  - kind: COLUMN      # TABLE, COLUMN, CONSTRAINT, INDEX or SEQUENCE
    schema: public    # optional when the table or sequence name is unique
    table: emp        # not for SEQUENCE
    name: status      # not for TABLE
```

`formatVersion: 1` files are still read, without `SEQUENCE`. The task writes
`managed-scope.yaml` with `formatVersion: 2`, which adds `sequences`; a version 1
scope is read as having no managed sequences.

## Add what Java cannot state

`supplementFiles` takes Schema XML files with check constraints, partitions,
sequences, views, expression or vendor-specific indexes, or further column details. A value that the supplement and Java
state differently is an error.

## Optional settings

| Property | Meaning |
|---|---|
| `defaultSchema` | Schema of tables that name none. Not needed when the baseline has one schema. Without a baseline it is taken as existing, while other schemas are created |
| `nameCase` | `LOWER` (default) or `UPPER`, for new names that follow the naming convention |
| `databaseProduct`, `databaseVersion` | The target, when the baseline does not name it |
| `baselineReportFile` | The report of the run whose candidate is `baselineFile`; allows intended changes of declared CHECK conditions. The report records `baselineProvenance` as `NONE`, `EXPORTED_OR_UNKNOWN` or `DECLARATION_CANDIDATE` |
| `runtimeClasspath` | Where the classes are read from; the `main` source set output is included |
| `outputDirectory` | `build/java-schema` by default |

## Java API

`GenerateJavaSchemaCommand` in `sqlapp-command` runs the same steps without
Gradle. `SchemaDeclaration` in `sqlapp-jdbc` compiles to the Schema model only:

```java
SchemaDeclarationResult result = SchemaDeclaration.builder()
    .declare(Department.class, Employee.class)
    .build()
    .compile(baseline, previousScope);
```
