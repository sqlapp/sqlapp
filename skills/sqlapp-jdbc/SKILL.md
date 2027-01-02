---
name: sqlapp-jdbc
description: Write Java database code with the sqlapp-jdbc client (SqlappJdbcClient, experimental) - 2-way SQL templates, record mapping, counts and streaming, CRUD, native UPSERT, batches, transactions, parent/child writes, and Spring or Spring Boot integration. Use when a build has dev.sqlapp:sqlapp-jdbc or the user mentions sqlapp-jdbc, for example "sqlapp-jdbcで検索を書いて", "2-way SQLで動的条件を付けて", "MyBatisのMapperをsqlapp-jdbcに移して" or "upsert these rows with sqlapp-jdbc". Do not use for the sqlapp Gradle tasks (use the sqlapp skill) or for developing sqlapp itself.
---

# sqlapp-jdbc

`SqlappJdbcClient` runs SQL that also works in an SQL editor, maps rows to records or
classes, and writes objects without SQL for each table. It is experimental: names can
change before 1.0.

## Before the first change

1. Find the installed version in the build. The website describes the current version,
   which can be newer. If a class or method of this skill does not compile, look at the
   sources of the installed version instead of guessing.
2. If the project does not use sqlapp-jdbc yet, tell the user that it is experimental and
   ask before adding it. Do not replace a working MyBatis or JPA layer unless the user
   asks for that.
3. Check the dependencies. All sqlapp artifacts have the same version, and Java 25 is
   needed:

   | Application | Artifact |
   |---|---|
   | Plain Java | `sqlapp-jdbc` |
   | Spring | `sqlapp-jdbc-spring` |
   | Spring Boot | `sqlapp-jdbc-spring-boot-starter` |
   | Every one of them | also `sqlapp-core-<db>` of the database, and its JDBC driver |

   ```groovy
   dependencies {
       implementation platform('dev.sqlapp:sqlapp-bom:<version>')
       implementation 'dev.sqlapp:sqlapp-jdbc'
       runtimeOnly 'dev.sqlapp:sqlapp-core-postgres'
       runtimeOnly 'org.postgresql:postgresql:<driver version>'
   }
   ```

4. Reuse the `DataSource` and the client that the application already has. Create one
   client for the application, not one for each call: it is thread-safe and caches parsed
   SQL and mappings.

## A query

```java
public record CustomerSummary(long id, String name) {
}
```

```java
var jdbc = SqlappJdbcClient.builder(dataSource).build();
var query = jdbc.sql("""
    SELECT id, name
    FROM customers
    WHERE 1 = 1
    /*if status != null*/
      AND status = /*status*/'ACTIVE'
    /*end*/
    ORDER BY id
    """)
    .param("status", status)
    .query(CustomerSummary.class);
List<CustomerSummary> customers = query.list();
long total = query.count();
```

`/*status*/'ACTIVE'` becomes one bind variable. The sample value after it keeps the SQL
runnable in an editor.

## Rules

**SQL**

- Pass every value with `param(...)`. Never concatenate a value into the SQL.
- Write the bind comment without spaces and directly before the sample value:
  `/*id*/0`. `/* id */0` fails with the line and column, but `/* id */ 0` is an ordinary
  comment, and the statement **runs with the sample value** without any error. The same
  happens when the sample stands on the next line.
- Put a condition with a list inside `/*if isNotEmpty(ids)*/`, and decide what an empty
  list means. Outside it, an empty or null list fails before the SQL runs. Older versions
  run the SQL without the condition instead.
- In `UPDATE` and `DELETE`, keep at least one condition outside `/*if*/`, so that a missing
  value cannot select every row.
- Do not use text output (`/*#name;mode*/`, `/*$name;mode*/`) for input from outside. For a
  sort order that the user selects, use `/*$name;orderBy*/` with a list of allowed columns.

**Databases and data**

- Do not run code that writes to a database of the user before they have approved the
  target and the change. Test with an in-memory or disposable database.
- The client never creates tables. Change the schema with the project's migrations.
- Never write credentials into code or files.
- Do not show exception messages to the users of the application, and do not turn on
  `logParameterValues(true)` outside development: both can expose data.

## Choose the call

| The user wants to | Use | Read |
|---|---|---|
| Search, count, page or stream rows | `jdbc.sql(...)` with `query(Type.class)` | [references/queries.md](references/queries.md) |
| Read one row by its primary key | `jdbc.find(Type.class, key)` | [references/writes.md](references/writes.md) |
| Insert, change or delete objects | `insert`, `update`, `updateColumns`, `delete` | [references/writes.md](references/writes.md) |
| Insert or update by a unique key | `merge`, `batchMerge` | [references/writes.md](references/writes.md) |
| Write many rows | `batchInsert`, `batchUpdate`, `batchDelete` | [references/writes.md](references/writes.md) |
| Change rows by a condition | `jdbc.sql(...)` with `update()` | [references/writes.md](references/writes.md) |
| Insert parents with their children | `insertTree`, `batchInsertTree` | [references/writes.md](references/writes.md) |
| Combine several calls in one transaction | `inTransaction`, or `@Transactional` with Spring | [references/writes.md](references/writes.md) |
| Traverse and change large parent/child data | `execute` with an `EntitySession` | [Guide](https://sqlapp.dev/docs/data/sqlapp-jdbc.html#tree-session) |
| Call a stored procedure | `jdbc.call(...)` | [Guide](https://sqlapp.dev/docs/data/sqlapp-jdbc.html#calling-stored-procedures) |
| Load a CSV, Excel, JSONL, YAML or Parquet file | `importFile` | [Guide](https://sqlapp.dev/docs/data/sqlapp-jdbc.html#importing-files) |
| Load very many Java objects | `bulkInto` | [Guide](https://sqlapp.dev/docs/data/sqlapp-jdbc.html#bulk-input-from-java) |
| Write a table to a CSV file | `exportTable` | [Guide](https://sqlapp.dev/docs/data/sqlapp-jdbc.html#csv-export) |
| Move a MyBatis mapper | One query or write at a time | [Guide](https://sqlapp.dev/docs/data/sqlapp-jdbc-vs-mybatis.html#migrating-a-mybatis-mapper-interface) |

There are no mapper interfaces, no second-level cache and no nested mapping of arbitrary
joins. If the user needs these, say so instead of building them.

Databases differ, above all for `merge`, generated keys and streaming. Check the tables of
the [guide](https://sqlapp.dev/docs/data/sqlapp-jdbc.html) before promising that a call
works on the user's database.

## Check the result

1. Compile, and run the changed statements in a test against an in-memory or disposable
   database. For templates, test with each condition on and off, and with an empty list.
2. To see the SQL without running it, print `query.prepare().sql()`. The number of
   `prepare().binds()` must match the bind comments that you expect.
3. Say which databases you tested. H2 accepting a statement does not show that Oracle does.

## Generated entities

For Schema-first bindings, use [Java entity generation](https://sqlapp.dev/docs/gradle-plugin/java-entities.html).
In a Maven build, use the goal `generateJavaEntities` of `sqlapp-maven-plugin`.
Per-column `javaType` plus `json: true` emits typed Map/List/Bean fields with
`@DbJson`; `ignoreUnknownProperties` controls unknown Bean members. Supply Bean
classes yourself. Defaults remain raw Strings, and no programmatic JSON override
is required for generated JSON properties.

## JSON column properties

Use `@DbJson` on an entity field or record component for JSON conversion on reads
and writes. Bean/record values, `Map<String, Object>`, typed Maps, Lists and arrays
retain their generic types. The default rejects unknown Bean members;
`@DbJson(ignoreUnknownProperties = true)` ignores them recursively while keeping
all Map keys. Full-column writes lose ignored members. Keep raw JSON Strings
unannotated; an annotated String represents a JSON string value. A new Schema
column still needs an explicit JSON/JSONB or textual storage declaration. See
[JSON properties](https://sqlapp.dev/docs/data/sqlapp-jdbc.html#json-properties)
for NULL semantics, builder overrides and limits. SQL parameters and file import
do not automatically use entity JSON mappings.

## Entity partition maintenance

Use `@DbPartitioning(property = "createdAt", timeZone = "Asia/Tokyo")` on an
entity to declare a date/time RANGE policy. The property must be mapped; timestamp
columns need explicit fractional precision, such as `@DbColumn(scale = 6)`.
`generateJavaSchema` emits `maintenance.yaml` when policies exist. Apply reviewed
schema SQL, then use `planMaintenance` and `applyMaintenance` with that file before
inserting data. This initializes empty ordinary tables on supported databases;
it does not rebuild populated tables. Retention never authorizes deletion.
See [Java schema declarations](../../docs/gradle-plugin/java-schema.md#partition-maintenance).

For HASH subpartitions of each range period, add
`subpartitionBy = @DbSubpartitioning(property = "tenantId", count = 4)` inside
`@DbPartitioning`. Both properties must be mapped and different; the bucket count
must be explicit and at least 2. Include the partition keys in primary/unique keys
as required by the database. The generated YAML uses resolved column names and
`type: HASH`; the maintenance planner checks database/version support.
