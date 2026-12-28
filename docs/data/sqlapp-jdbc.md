# sqlapp-jdbc SQL client

[Data processing](README.md) · [Specification](../development/sqlapp-jdbc-spec.md)

Status: experimental. All five stages of the [specification](../development/sqlapp-jdbc-spec.md#delivery-and-acceptance)
are implemented: SQL text and resources, typed reads, counts, streaming and
preparation, Schema-backed CRUD, native UPSERT, batches and Spring
integration, object-tree inserts and a tree session with typed traversal,
[Java schema declarations](../gradle-plugin/java-schema.md) and a
[Spring Boot starter](#spring-boot). Class and method names may change before 1.0.

`sqlapp-jdbc` runs ordinary SQL written in the existing
[comment-template syntax](jdbc-sql.md) and maps rows to records, classes with a
no-argument constructor or single-column scalar values. It depends only on
`sqlapp-core` and the dialect module of your database.

## Compared with MyBatis

`sqlapp-jdbc` is still experimental and pre-1.0, so it is not a drop-in
replacement for a mature mapper like MyBatis. Where it aims to feel simpler and
safer for SQL-first Java teams:

| Area | Typical MyBatis workflow | `sqlapp-jdbc` (experimental) |
|---|---|---|
| Dynamic SQL | XML mapper tags (`<if>`, `<where>`, `<foreach>`) or Java SQL builders that cannot be run directly in a SQL client | **2-way SQL comment templates** (`/*if ...*/`, `/*param*/0`) that stay directly executable in any SQL editor with their sample values |
| Count, streaming & dry-run | Separate `COUNT` query, custom `ResultHandler`, and external logging to inspect bound SQL | **`count()`, `stream()`, and `prepare()`** on the same `SqlQuery`, with driver-prerequisite checks before streaming |
| Mapping & boilerplate | Mapper interfaces plus XML `resultMap` or code generators for CRUD | Automatic mapping to Java `record`s and classes, validated at `build()` time for object writes |
| CRUD & native UPSERT | Hand-written `<insert>` / `<update>` / `<delete>` / vendor-specific `MERGE` SQL per table | **Schema-backed CRUD and native single-statement `merge()` / `batchMerge()`** (`MERGE`, `ON CONFLICT`, `ON DUPLICATE KEY UPDATE`) driven by the shared Schema model |
| Parent/child writes | Manual parent insert, key copy, and child loop (or N+1 child reads) | **`insertTree()` and `execute()` tree sessions** propagate generated parent keys automatically and traverse/update hierarchies in memory-bounded root batches |

What MyBatis offers that `sqlapp-jdbc` intentionally does not: mapper interface
proxies, second-level caching, and arbitrary multi-table join
`<association>` / `<collection>` `resultMap` nesting.

For diagrams and a detailed breakdown of JDBC batching, parent/child tree
inserts, XML vs text blocks, and runnable 2-way SQL, see
[Why sqlapp-jdbc instead of MyBatis](sqlapp-jdbc-vs-mybatis.md).

## Reading rows

```java
var jdbc = SqlappJdbcClient.builder(dataSource).build();
var query = jdbc.sql("""
    SELECT employee_id, employee_name
    FROM employee
    WHERE 1 = 1
    /*if departmentId != null*/
      AND department_id = /*departmentId*/0
    /*end*/
    ORDER BY employee_id
    """)
    .param("departmentId", departmentId)
    .query(EmployeeSummary.class);
List<EmployeeSummary> employees = query.list();
long count = query.count();
```

Creating a SQL-only client or one with an explicit Schema performs no SQL or metadata
access. Registered entities without a Schema trigger metadata discovery at `build()`.
Otherwise the dialect is resolved from driver metadata on first use; set
`Builder.dialect(...)` to skip dialect resolution (not table metadata discovery).
The client is thread-safe. `SqlStatement` builders are execution-local, and
`query(...)` freezes them into an immutable `SqlQuery`.

| Call | Result |
|---|---|
| `list()` | All rows; an empty list for no rows |
| `optional()` | Zero or one row; more rows fail with `IncorrectResultSizeException` |
| `single()` | Exactly one row |
| `stream()` | A lazily advancing stream that must be closed |
| `count()` | One count statement; see [Counts](#counts) |
| `prepare()` / `prepareCount()` | Evaluated SQL and ordered binds without executing SQL |

Each call evaluates the template once with the parameters frozen by `query(...)`.
List, count and stream are separate statements. Use a transaction with a suitable
[isolation level](#transactions) when their results must be consistent.

`list()` and `stream()` ask the driver for 500 rows per round trip; change it with
`fetchSize(rows)`. This is a driver hint, not a row limit. `optional()` and
`single()` keep the driver default unless `fetchSize` is set.

## Statement timeouts

Set `Builder.queryTimeout(10)` for a client-wide JDBC statement limit in seconds.
Zero means no client limit. The shortest positive limit from the client, an
individual SQL/call timeout and the remaining external transaction timeout wins.
The external deadline is checked before statement creation and immediately before
every execution, including every batch execution. An expired transaction fails
before another statement is created or executed. Spring supplies its remaining
transaction time automatically through the Spring connection provider.

This applies to queries, counts, streaming statement execution, calls, entity
find/write, trees, Java bulk input and File Import/Export. Without a client
limit or an external deadline, the client adds no timeout handling to the
driver's connections and statements.

Any statement limit turns off native bulk transfer. With `Builder.queryTimeout(...)`
above zero, or inside a transaction with a deadline such as
`@Transactional(timeout = 30)`, File Import and Java bulk input, including
staging loads, use JDBC batches instead of native transfer APIs such as
PostgreSQL `COPY`, because those APIs cannot be bounded by a statement timeout.
The result diagnostics record the route change. Large inputs can load much more
slowly; run large loads with a separate client
without `queryTimeout` and outside a transaction with a timeout when native
transfer matters more than the per-statement limit.

The limit is per statement, not a deadline for the whole file, callback, stream consumption,
connection acquisition, JDBC metadata, commit or rollback. Cancellation and fetch
behavior depend on the driver. No automatic retries are added.

## Parameters

Use `param(map)` or `params(map)` for named Map entries, and `param(condition)`
or `params(condition)` for a record, JavaBean getters or public instance fields.
Values are read when these methods are called, including nulls; a missing Map key
is still an unspecified parameter. Getters take precedence over fields. Inherited
getters and public fields are included; static members are excluded. Names are
used verbatim without entity column annotations or recursive expansion. Later
parameter calls overwrite earlier values. A null source, non-String or null Map
key, unreadable property or object with no readable properties fails immediately.
These methods are available on both `SqlStatement` and `SqlCall`.

```java
class Condition {
    public String departmentId;
}
var query = jdbc.sql(sql)
    .param(new Condition())
    .query(EmployeeSummary.class);

var parameters = new HashMap<String, Object>();
parameters.put("departmentId", null);
var sameQuery = jdbc.sql(sql)
    .param(parameters)
    .query(EmployeeSummary.class);
```

Here, `departmentId` is explicitly supplied as null, so the example's department
condition is omitted. `Map.of()` cannot hold null values; use a Map that permits
them when explicitly supplying null.


- Every referenced parameter must be supplied, including parameters used only in
  `/*if*/` conditions. `null` is a supplied value. Missing names fail with
  `SqlTemplateException#getMissingParameters()`; unused parameters are allowed.
- A list for `IN` or `NOT IN` must have at least one element. An empty or null list
  fails with `SqlTemplateException` before any SQL runs, because the condition would
  otherwise disappear from the SQL. When an empty list means "no restriction", put the
  condition inside `/*if isNotEmpty(ids)*/`; when it means "no rows", do not run the SQL.
- Lists, sets, maps and arrays are copied when the query is defined.
- `InputStream` and `Reader` values are rejected by `param`, because they can be
  read only once. Use `paramSupplier(name, supplier)` to create a fresh value for
  each call. A closeable value from a supplier is closed after the call, even
  when the template does not use it.
- Scalar values are JDBC binds. The sample after `/*name*/` must stand on the same line;
  otherwise the comment is an ordinary comment and the sample itself runs. See
  [how a comment is read](jdbc-sql.md#how-a-comment-is-read).
- A name or an ordering cannot be a bind. Write it with a mode, such as
  `/*$table;identifier*/orders` or `/*$order;orderBy*/id`. See
  [SQL text and directives](jdbc-sql.md#sql-text-and-directives).

## Reading database metadata

`metadata()` reads sqlapp's shared database model through the existing dialect
readers, rather than returning JDBC metadata rows:

```java
var metadata = SqlappJdbcClient.builder(dataSource).build().metadata();

var schema  = metadata.schema("schemaA").get();
var schemas = metadata.schemas().get();
var catalog = metadata.catalog().get();
var table   = metadata.schema("schemaA").table("tableA").get();
```

The results are `Schema`, `SchemaCollection`, `Catalog` and `Table`. Table reads
include supported columns, keys, indexes and constraints. Schema reads also include
reader-supported objects such as views, sequences and routines; catalog reads
include the catalog-level objects supported by its reader. The default options of
the existing readers apply. This is not a promise that every vendor's objects or
complete executable DDL can be read: detail depends on the dialect, version and
metadata permissions.

Creating a metadata accessor or selecting a request does not acquire a connection.
Only `get()` executes. Each call creates fresh readers and returns a fresh mutable
snapshot; there is no implicit result cache or refresh of entity mappings. Requests
are immutable and reusable. No DDL/DML is generated or executed by this API.

Scope is the connected catalog. `table("tableA")` is permitted when the name is
unique across its visible schemas. Exact names take precedence over unique
case-insensitive matches; missing and ambiguous names fail. Use separate schema
and table selectors: dots, percent signs and underscores in names are literal,
not qualified SQL or search patterns. A name lookup failure or unsupported reader
raises `MetadataException`, whose `getReason()` distinguishes the failure. Read
failures retain their cause and use the client's exception translator, including
Spring's translation when configured.

The library releases owned read connections and leaves borrowed catalog, schema
and transaction state unchanged. Catalog switching is not supported; use a
connection configured for the intended catalog. Transaction-bound metadata requests
must be executed inside that transaction and on its thread. A multi-query metadata
read is not an atomic snapshot of concurrent DDL; coordinate schema changes when
consistency is required.

The returned definitions can be used directly as explicit object-write Schema:

```java
var schema = jdbc.metadata().schema("schemaA").get();
var mapped = SqlappJdbcClient.builder(dataSource)
    .schema(schema)
    .register(Employee.class)
    .build();
```

`Builder.schema(...)` also accepts `SchemaCollection`, so the result of
`metadata.schemas().get()` can be passed without copying its entries. Explicit
Schema remains authoritative and disables automatic entity metadata discovery.
The accessor itself is always lazy; building a client with registered entities
and no explicit Schema still performs the automatic discovery described under
[object writes](#writing-objects).

All four request types are tested with H2 and HSQLDB. Other databases retain their
existing metadata-reader capabilities; this API adds no new vendor support claims.

## Result mapping

Column labels map to record components or properties in this order: explicit
`mapColumn(label, property)`, the column of the registered mapping or of
`@DbColumn`, exact name, snake_case-to-camelCase (`employee_id` to `employeeId`),
then a unique case-insensitive match. A type therefore has the same column names
in queries and in [object writes](#writing-objects). `@DbColumn` also works on a
type that is not registered:

```java
public record EmployeeView(Long id, @DbColumn("employee_name") String name) {
}

List<EmployeeView> views = jdbc.sql("SELECT id, employee_name FROM employee")
    .query(EmployeeView.class)
    .list();
```

- By default, every record component and writable property needs a column. Use SQL aliases,
  `mapColumn` or, for class properties, `excludeProperty(name)`. An alias with the
  property name also works for a property with `@DbColumn`.
- `@DbTransient` properties need no column, but are filled when the result has one,
  for example from a join. `@DbChildren` collections need no column and are not
  loaded. Without a column, both keep their Java defaults (null or zero in a record).
- Extra columns are ignored. Duplicate labels and two columns that map to one
  property fail; use aliases.
- SQL `NULL` for a primitive target fails. Values are converted with the shared
  [value converters](converters.md); `java.time` targets first use the driver's
  typed `getObject`.
- A scalar target such as `String.class` or `Long.class` requires exactly one
  column and accepts no `mapColumn` or `excludeProperty`. Supply a `RowMapper`
  for any other construction path.

### JSON properties

Use `@DbJson` on a field or record component to serialize one property on writes
and deserialize it on reads. It works with a registered Schema and typed query
projections, including CRUD, batches and tree/session operations.

```java
record Document(
    @DbId int id,
    @DbJson DocumentBody body,
    @DbJson Map<String, Object> attributes,
    @DbJson(ignoreUnknownProperties = true) Map<String, DocumentBody> versions
) {}

record DocumentBody(String title, List<String> tags) {}
```

The property type is preserved, including nested generic combinations of
`Map<String, T>`, `List<T>` and arrays. Dynamic Map values use ordered maps,
lists, strings, booleans, nulls, and exact BigInteger/BigDecimal numbers. Raw
collections, wildcards, non-String Map keys and concrete collection declarations
are rejected; use the Map/List interfaces with explicit type arguments.

`ignoreUnknownProperties` defaults to `false`. Setting it to `true` skips unknown
Bean/record members recursively, including typed values inside Maps and Lists.
Every Map key is data and is retained. Missing reference members become null;
missing or null primitive members fail. Ignoring unknown members loses them when
the entire column is saved again: use a Map if those members must be preserved.
This setting is independent of missing columns in a partial SELECT.

Programmatic mappings can use `EntityMapping.of(Document.class).json("body")`
and `.json("versions", true)`; these settings override the corresponding
annotation. The Schema column must be JSON/JSONB or textual storage. When declaring
a new column, explicitly choose `@DbColumn(type = DataType.JSON)` or a dialect
`typeName`; the annotation alone does not infer a storage type or apply DDL.
It cannot also be an id, generated, version, audit, excluded or child property.

SQL NULL reads as Java null; Java null writes SQL NULL. JSON literal null also
reads as Java null and writes back as SQL NULL. An annotated String is a JSON
string value; leave a String unannotated to hold raw JSON text. Invalid JSON,
duplicate keys, trailing documents, incompatible value kinds, overflow and
non-finite numbers fail with property context. This JSON policy does not change
the shared value converters or infer polymorphic Java classes from stored data.

Arbitrary SQL parameters, scalar query targets, custom RowMapper callbacks, raw
Schema Rows and file imports retain their existing conversion rules. H2 embedded
round trips are tested; this is not evidence of real-engine JSON support on every
database. JSON/JSONB tree reads now retain JDBC JSON text instead of serializing
driver byte arrays or wrapper objects.

### Partial bean results

For a bean query that selects only some properties, set
`ignoreMissingProperties(true)` before `query(Bean.class)`:

```java
public class EmployeeBean {
    public Long id;
    public String name;
    public String memo = "";
}

List<EmployeeBean> employees = jdbc.sql("SELECT id, employee_name AS name FROM employee")
    .ignoreMissingProperties(true)
    .query(EmployeeBean.class)
    .list();
```

A missing column leaves the property at its constructor/field initializer value;
its setter is not called. In this example, `memo` stays an empty string. This also
applies to missing primitive properties. A present column with SQL NULL is different:
reference properties receive null and primitive targets still fail.

The setting is false by default and is frozen with the query, including `list()`,
`single()`, `optional()` and `stream()`. `prepare()` reports the relaxed policy.
Explicit `mapColumn` and `excludeProperty` still validate their names; duplicate or
ambiguous mappings and conversion failures still fail.

This option applies only to bean results of typed SQL queries. Records still need
every required constructor argument: use a projection record or a `RowMapper` for
partial record results. Scalars, Map results, custom mappers, whole-result extraction
and SQL writes reject this option. Object reads and stored-procedure mappings retain
their existing rules.

## SQL resources

```java
var jdbc = SqlappJdbcClient.builder(dataSource).resourceRoot("sql").build();
var query = jdbc.sqlResource("employee/search.sql")
    .param("departmentId", departmentId)
    .query(EmployeeSummary.class);
```

The path is used exactly on the client's class loader below `resourceRoot`; no
extension or dialect variant is inferred. Parsed resources are cached per client
and dialect; disable with `cacheSqlResources(false)` during development. Use
`includeRegistry(...)` to resolve `include` directives.

Inline text passed to `sql(...)` and `countSql(...)` is also parsed once per
client and dialect. The client keeps the 10,000 most recently used texts; change the
limit with `sqlTextCacheSize(...)`, where 0 disables the cache. Keep one client
for the application and pass values with `param(...)`: concatenated values make
every text different, so each one is parsed again.

## Counts

`count()` returns the number of rows of the evaluated search as a `long`.
DISTINCT, GROUP BY/HAVING, joins and UNION/UNION ALL keep their semantics, an
aggregate query returning one row counts as one, and explicit `LIMIT`, `OFFSET`,
`TOP` and `FETCH` clauses are preserved. The row mapper is not invoked and no
search rows are read.

Without an explicit count query the evaluated SQL is wrapped in a derived table
(`SELECT COUNT(*) FROM (...) sqlapp_count`). An outer `ORDER BY` without bind
parameters and without row limiting is removed; otherwise it is retained. The
bind list is unchanged.

| Dialect | Wrapper |
|---|---|
| PostgreSQL, MySQL, MariaDB, CockroachDB, YugabyteDB, H2, HSQLDB, SQLite, DuckDB, Firebird, Informix, SAP HANA | `COUNT(*)` with a derived-table alias |
| Oracle | `COUNT(*)` with an inline-view alias (no `AS`) |
| SQL Server | `COUNT_BIG(*)`; refuses retained `ORDER BY` without `TOP`/`OFFSET` and unnamed columns |
| Db2 | `COUNT_BIG(*)` with a derived-table alias |
| Others | Unsupported: use an explicit count query |

Execution is tested with H2, HSQLDB, SQLite, DuckDB, PostgreSQL 17, MySQL 8.4,
MariaDB 11.8, CockroachDB 25.4, YugabyteDB, Oracle 23ai, SQL Server 2022,
Db2 11.5, Firebird 5.0, Informix 14.10 and SAP HANA 2.0.

A leading `WITH` clause stays at the start of the count statement and only the
main query is wrapped, so the result is also valid on SQL Server, which does not
allow `WITH` inside a derived table:

```sql
WITH staff AS (SELECT employee_id FROM employee WHERE department_id = ?)
SELECT COUNT(*) FROM (
SELECT employee_id FROM staff
) sqlapp_count
```

The clause is recognized when it has the form
`WITH [RECURSIVE] name [(columns)] AS [[NOT] MATERIALIZED] (query), ...`. For other
forms, such as `SEARCH` or `CYCLE` clauses or Oracle `WITH FUNCTION`, put the
comment `/*%count*/` before the main query. Everything before it is kept unchanged;
the comment itself is left out of the count statement and does nothing in `list()`
or in an SQL client:

```sql
WITH RECURSIVE tree (id, parent_id) AS (...) SEARCH DEPTH FIRST BY id SET ordinal
/*%count*/
SELECT id FROM tree ORDER BY ordinal
```

Automatic conversion is refused, before any SQL runs, for common table expressions
that insert, update, delete or merge (they would run again for the count), a `WITH`
clause it cannot separate, a misplaced or repeated `/*%count*/`, multiple
statements, `SELECT ... INTO`, locking and `FOR` clauses, optimizer hints,
duplicate projection names and unbalanced SQL. `CountQueryException#getStructure()`
names the reason. Supply a complete count query instead; it takes precedence and
uses the same parameters, while `list()` and `stream()` keep the search SQL:

```java
var counted = query.countSql("""
    SELECT COUNT(*) FROM employee
    WHERE 1 = 1
    /*if departmentId != null*/
      AND department_id = /*departmentId*/0
    /*end*/
    """);
long total = counted.count();
long fromResource = query.countSqlResource("employee/search-count.sql").count();
```

The count result must be exactly one row with one non-null, integral and
non-negative value within `long` range; anything else fails.

## Map results and whole-result processing

Without a row type, `query()` returns maps. All normal query terminals are available,
including `list()`, `single()`, `optional()`, `stream()` and `count()`:

```java
List<Map<String, Object>> rows = jdbc.sql("SELECT id, name FROM employee")
    .query().list();
Map<String, Object> row = jdbc.sql("SELECT id, name FROM employee WHERE id = /*id*/0")
    .param("id", 1).query().single();
```

Map keys are the exact JDBC column labels, in column order; access is case-sensitive.
Labels must be non-blank and unique ignoring case, even for an empty result. Use SQL
aliases when joined columns have the same name. SQL NULL remains null. Maps are
unmodifiable. BLOB, CLOB, SQLXML and SQL ARRAY values are materialized as byte arrays,
strings and Java arrays before JDBC resources close; these values can use substantial
memory. Other values keep the driver's Java types. Property mapping options
`mapColumn` and `excludeProperty` do not apply.

For aggregation across joined rows, use `extract(...)` with a `ResultSetExtractor`:

```java
Map<Long, List<String>> children = jdbc.sql("""
    SELECT p.id AS parent_id, c.name AS child_name
    FROM parent p LEFT JOIN child c ON c.parent_id = p.id
    ORDER BY p.id, c.id
    """).extract(rs -> {
        Map<Long, List<String>> grouped = new LinkedHashMap<>();
        while (rs.next()) {
            var names = grouped.computeIfAbsent(rs.getLong("parent_id"), id -> new ArrayList<>());
            String name = rs.getString("child_name");
            if (name != null) names.add(name);
        }
        return grouped;
    });
```

The callback receives the result before its first row, also for empty results, and
advances it itself. Return detached values; do not close or retain the ResultSet,
Statement or Connection. The client closes them after success, early return or
failure, following the existing connection-ownership rules. SQLExceptions use the
normal exception translator and preserve the SQL in `getSql()`.

Parameters, SQL resources, `fetchSize` and `queryTimeout` are supported. Fetch size
is a driver hint; extraction does not guarantee server-side streaming. `streamingMode`
is rejected; use `query(...).stream()` for checked streaming prerequisites. As for
other queries, use a transaction when the SQL writes data.

## Updating with SQL

`update()` runs an INSERT, UPDATE, DELETE, MERGE or DDL statement written as a
template and returns the number of affected rows:

```java
long closed = jdbc.sql("""
    UPDATE employee SET status = 'CLOSED'
    WHERE department_id = /*departmentId*/0
    """)
    .param("departmentId", departmentId)
    .update();
```

It needs no Schema and no registered types. Parameters, resources and
`queryTimeout` work as for queries; `mapColumn`, `excludeProperty`, `fetchSize` and
`streamingMode` are rejected. Any number of rows is a normal result, including zero,
and a negative value (`Statement.SUCCESS_NO_INFO`) means that the driver does not
know the number. A failure raises `WriteException`, whose `getResult()` is null.

On a data source client each call commits on its own; see
[Transactions](#transactions) to combine calls. Statements that the database does
not allow inside a transaction cannot be run this way. To read rows from a statement
such as `INSERT ... RETURNING`, use `query(...)` inside a transaction: a query
alone does not commit reliably.

### SQL batches

`batchUpdate(...)` accepts parameter maps in input order. It needs neither a Schema
nor registered entities and uses the same transaction rules as `update()`:

```java
long[] counts = jdbc.sql("UPDATE employee SET name = /*name*/'x' WHERE id = /*id*/0")
    .batchUpdate(List.of(
        Map.of("id", 1, "name", "Alice"),
        Map.of("id", 2, "name", "Bob")));
```

Per-row parameters override common parameters set with `param` or `params`. Null is
allowed as a value; use a map implementation that permits nulls. Common
`paramSupplier` values are evaluated once per input and their resources remain open
until the corresponding JDBC execution completes. Direct stream/reader values are
rejected. Input parameter maps are copied before execution.

The default batch size is 500; `batchUpdate(rows, batchSize)` changes it. Consecutive
inputs with the same evaluated SQL use one PreparedStatement; changes in dynamic SQL
split groups without reordering. JDBC batches and evaluated bind resources are bounded
by batch size; the input collection, copied parameter maps and returned counts remain
in memory. Drivers reporting no batch support use sequential updates. A driver error
after execution starts is never retried. `queryTimeout` applies to each statement.
Empty input returns an empty array without acquiring a connection.

The returned counts are in input order. `Statement.SUCCESS_NO_INFO` is retained.
Failed or incomplete counts raise `SqlBatchException`; `getUpdateCounts()` includes
completed groups and any counts reported by the failing group, including
`Statement.EXECUTE_FAILED`. These are execution counts, not committed changes. An
owned transaction is rolled back on failure, including earlier chunks when the database
and statements support rollback. Implicit commits and nontransactional storage follow
the database's semantics. A joined transaction must be rolled back by its owner.
The SQLException cause keeps the driver's partial counts and chained
exceptions, and `getSql()` identifies the failing SQL when known. There is no mapping
between batch inputs and generated keys; use object writes for that requirement.

### Generated keys from SQL

`updateAndReturnKeys(...)` returns `SqlUpdateResult` containing the affected count
and every generated key row reported by JDBC:

```java
SqlUpdateResult inserted = jdbc.sql("INSERT INTO employee (name) VALUES (/*name*/'x')")
    .param("name", "Alice")
    .updateAndReturnKeys("id");
long affected = inserted.updateCount();
List<Map<String, Object>> keys = inserted.generatedKeys();
```

Omitting column names requests `Statement.RETURN_GENERATED_KEYS`; names select the
JDBC column-name overload. Names must be non-blank and unique. Driver support, column
labels, Java types and the number/order of returned rows vary. An empty list means
that the driver returned no key rows; no one-to-one mapping to inserted rows is
inferred. Key rows follow the Map rules above and are read before committing an owned
transaction. A failure while reading keys rolls back an owned transaction. In a joined
transaction, returning a result does not mean it has committed. Batch and generated-key
execution reject query-only options, just as `update()` does.

## Calling stored procedures

`call()` runs a stored procedure or function, normally in the JDBC escape syntax.
Every parameter is a bind comment:

```java
SqlCallResult result = jdbc.call("{call add_employee(/*name*/'x', /*id*/0)}")
    .param("name", "Alice")
    .outParam("id", DataType.BIGINT)
    .execute();
Long id = result.get("id", Long.class);
```

| Declaration | Use |
|---|---|
| `param(name, value)` | Input parameter, as for queries |
| `outParam(name, type)` | Output parameter, or the return value in `{/*result*/0 = call f(/*n*/0)}` |
| `inOutParam(name, value, type)` | Parameter that is both |
| `outCursor(name, Row.class)` | Output parameter that is a cursor; read it with `cursor(name, Row.class)` |
| `resultSet(Row.class)` | The next result set that the procedure returns; read it with `rows(index, Row.class)` |

```java
List<Employee> employees = jdbc.call("{call find_employees(/*departmentId*/0)}")
    .param("departmentId", departmentId)
    .resultSet(Employee.class)
    .execute()
    .rows(Employee.class);
```

- Rows are mapped as in [queries](#result-mapping), or with a `RowMapper`. By default,
  rows, cursors and large objects are read into memory before `execute()` returns.
  Use the callbacks below for incremental processing.
- A template can declare the direction and type itself, for example
  `/*id;type=BIGINT;direction=Output*/0`; `outParam` is then not needed.
- A missing input value, and an output parameter that has no type or is not used
  exactly once, fail before the call runs. The call also fails when it returns
  fewer result sets than declared. Further result sets are not read;
  `undeclaredResultSets()` returns their number.
- `callResource(path)` reads the call from a [SQL resource](#sql-resources).
- A call can write, so it uses a transaction like [`update()`](#updating-with-sql): it
  commits on its own on a data source client, and needs a read-write transaction with
  Spring. Failures raise `WriteException`. Procedures that commit or roll back
  themselves are not supported.

Drivers differ:

| Database | Note |
|---|---|
| PostgreSQL | The type of an output parameter must be exactly the declared one. For a procedure (`CREATE PROCEDURE`), set `escapeSyntaxCallMode=callIfNoReturn` in the JDBC URL; by default the driver calls functions only |
| H2, HSQLDB | A function returns its value as a result set: use `{call f(/*n*/0)}` with `resultSet(Long.class)` |

Calls are tested with HSQLDB, H2, PostgreSQL 17, Oracle 23ai, MySQL 8.4 and SQL Server 2022.

### Processing large procedure results

Supply a per-row callback to avoid retaining a result set in the client. Calls
remain synchronous; each row is mapped and processed before advancing to the next.
For a procedure returning employees followed by a count, process the large result
and collect the small result:

```java
SqlCallResult result = jdbc.call("{call find_employees_with_count(/*departmentId*/0)}")
    .param("departmentId", departmentId)
    .fetchSize(500)
    .resultSet(Employee.class, this::process)
    .resultSet(Long.class)
    .execute();
long total = result.rows(1, Long.class).getFirst();
```

The overload accepting a custom `RowMapper` and a callback follows the same rules.
For an OUT cursor, use the corresponding callback overload:

```java
SqlCallResult result = jdbc.call("{call export_employees(/*rows*/?)}")
    .outCursor("rows", Employee.class, this::process)
    .fetchSize(500)
    .execute();
```

For direct cursor access, aggregation, early return or streaming LOB contents, use
a `ResultSetConsumer`. It receives the result before its first row, including for
an empty result, and advances the cursor itself:

```java
jdbc.call("{call export_payloads()}")
    .resultSet(rs -> {
        while (rs.next()) {
            try (var input = rs.getBinaryStream("payload")) {
                if (input != null) input.transferTo(output);
            } catch (java.io.IOException failure) {
                throw new java.sql.SQLException("Cannot export payload", failure);
            }
        }
    })
    .execute();
```

The direct-handler overload of `outCursor` works the same way. Returning early
closes that result and continues to later results and outputs; it does not cancel
the procedure or force a rollback. Do not close or retain the ResultSet, Statement
or Connection, and do not execute another statement on that connection inside a
callback. Consume and close LOB streams during the callback; do not retain them. Per-row callbacks are
called only for actual rows.

Normal result sets are processed in declaration order, with update counts kept in
`updateCounts()`. OUT parameters and OUT cursors are read afterwards in bind order.
Callbacks, collected results and cursors can be mixed. `processedResultSets()` gives
the zero-based result-set indexes processed with callbacks; `processedCursors()`
gives the corresponding OUT cursor names, including empty results and early returns.
Calling `rows(...)` or `cursor(...)` for callback-processed rows raises an error:
they were not retained, and are not represented as an empty result.

A callback failure closes its result, statement and evaluated input resources and
fails the call. Owned transactions roll back according to database transaction
support; joined transactions remain the owner's responsibility. SQLException
failures use the normal exception translator. Callbacks run before an owned
transaction commits: external side effects in a callback cannot be undone by a
database rollback, and a later result or commit can still fail.

`fetchSize` is a positive JDBC hint. When explicitly set, it is applied before
statement execution and on each result set/cursor; without it, result sets keep
the existing 500-row hint. This avoids the client's row list, but does not certify
bounded driver buffering or server-side streaming. Validate the target driver's
procedure and cursor behavior. Ordinary scalar OUT parameters, including LOBs,
are still materialized. Callback execution is tested on HSQLDB, with an H2 function
in Spring; OUT cursor sequencing and 100,000-row incremental processing are tested
with JDBC protocol doubles, not external Oracle or PostgreSQL servers.

## Streaming

```java
try (Stream<EmployeeSummary> rows = jdbc.sqlResource("employee/search.sql")
        .param("departmentId", departmentId)
        .fetchSize(500)
        .query(EmployeeSummary.class)
        .stream()) {
    rows.forEach(this::process);
}
```

- Always use try-with-resources. Terminal operations, `findFirst()`, `limit()` and
  exceptions do not close a Java stream. `close()` is idempotent; EOF and read or
  mapping failures also release resources.
- The result is forward-only and read-only. `fetchSize` defaults to 500 and is a
  driver hint, not a row limit. The stream is sequential and must be consumed
  on the thread that opened it.
- A data-source client holds a dedicated connection with auto-commit disabled
  for the stream lifetime, ends the read scope with rollback and restores
  auto-commit before releasing the connection. Nothing is committed.
- A borrowed connection (`SqlappJdbcClient.builder(connection)`) is never
  committed, rolled back, closed or changed. Run no other statement on it until
  the stream is closed.

Known driver prerequisites are checked before execution, without SQL. Use
`client.streamingProfile()` to see the selected mode.

| Driver | Mode and prerequisite |
|---|---|
| PostgreSQL pgJDBC | Cursor fetch; a borrowed connection must have auto-commit disabled |
| MySQL Connector/J | `useCursorFetch=true` is required, or select `StreamingMode.MYSQL_ROW_BY_ROW` |
| SQL Server | Adaptive response buffering; `responseBuffering=full` is refused |
| Oracle | Forward-only fetch |
| H2, HSQLDB, others | Lazy mapping; bounded driver buffering is not certified |

These modes follow driver documentation. Streamed results are tested with H2 and
HSQLDB, and the heap in use while a stream is open was measured on 2026-12-26
(`StreamingRetrievalTests`). The measurement streamed 64,000 rows, about 15 MiB,
with a fetch size of 500, on PostgreSQL 17, MySQL 8.4 (cursor fetch), TiDB,
MariaDB 11.8, CockroachDB 25.4, YugabyteDB, Oracle 23ai, SQL Server 2022,
Db2 11.5, Firebird 5.0, Informix 14.10, SAP HANA 2.0, SQLite and DuckDB. After
the first 1,000 rows, every one of them kept less than 1 MiB, against about
20 MiB for `list()` of the same rows. For the drivers in the "others" row this
is a measurement of that driver version and configuration, not a documented
guarantee, so `boundedBufferingVerified()` stays `false` for them.

## Writing objects

Object writes use the shared Schema model and registered Java mappings. When no
`schema(...)` is supplied, `build()` acquires one read connection and discovers
the registered tables through the existing dialect metadata readers:

```java
var jdbc = SqlappJdbcClient.builder(dataSource)
    .register(Employee.class, OrderLine.class)
    .build();

jdbc.insert(employee);
```

Discovery lists table identities and loads the matching tables' columns, keys,
constraints and generated-value metadata through the shared readers. It does not
infer database types or keys from Java properties, and runs no DDL or DML. Unqualified
names must resolve uniquely within the connected catalog; use annotations or
programmatic schema/catalog mappings to disambiguate. Explicit catalogs require
support from the database and its dialect reader. Tables must already exist and
the connection needs metadata-reading permissions. Unsupported readers, missing or
ambiguous tables and metadata failures stop client construction.

Mappings are compiled and validated once. Subsequent operations and transaction
clients reuse the same snapshot; rebuild the client after database schema changes.
Explicit Schema objects are shared, not copied. Do not modify a supplied catalog,
schema, table or its descendants after building a client while that client is in
use; this is a prerequisite of the client's immutability and thread safety.
The library releases an acquired connection and never changes or ends a borrowed
connection's transaction. Dialect support and metadata completeness depend on the
existing reader; automatic discovery is tested with H2 and HSQLDB.

To use an offline or application-managed Schema, supply it explicitly, for example
from Schema XML or an export. Any `schema(...)` call, including an empty Schema,
disables automatic discovery for the whole client. Explicit definitions are
authoritative: missing tables are errors rather than a reason to fetch extra tables.
Building such a client does not access the database:

```java
var jdbc = SqlappJdbcClient.builder(dataSource)
    .schema(catalog)
    .register(Employee.class, OrderLine.class)
    .build();
```

A type maps to the table named by `@DbTable`, or by its simple name in
snake_case (`OrderLine` to `order_line`). Each field maps to the column of the
same name or its snake_case form; `@DbColumn("employee_name")` overrides it and
`@DbTransient` excludes it. Names match exactly first, then by a unique
case-insensitive match; an ambiguous or missing table or column fails at
`build()`. The Schema primary key is authoritative: `@DbId` is optional and
must name exactly its columns, and a mapping must cover every key column.
Identity columns are database-generated; `@DbGenerated` marks other generated
columns. `EntityMapping.of(Employee.class).table("staff").column("name",
"staff_name")` is the programmatic equivalent, and overrides annotations.

### Schema changes in deployed applications

The compiled Schema snapshot does not refresh automatically. Additive columns
that existing Java types do not map do not by themselves prevent update, merge,
tree insertion or session updates, before or after rebuilding the client.
Inserts omit those columns; the database may reject a missing required value.
A custom session SELECT needs mapped write columns, primary keys and parent
relationship keys; it need not select unrelated unmapped columns.

For rolling deployments, add compatible nullable/defaulted columns first, deploy
the application using them, and remove or rename obsolete columns only after all
old instances have stopped using them. Required values must also be supplied by
old writers, defaults or triggers before adding a mandatory column. A missing
mapped column fails automatic discovery at build; already running clients can
instead fail when their SQL executes. Rebuild for intentional mapping/type/key
changes and keep an explicit Schema in sync with the application. Adding a column
does not make old Java classes see it automatically. Use explicit SELECT columns
for stable application queries, explicit update columns for request patches, and
version properties for concurrent edits.

### Reading by primary key

`find` reads one row of a registered type, and returns an empty `Optional` when no
row has the key:

```java
Optional<Employee> employee = jdbc.find(Employee.class, 1L);
Optional<OrderLine> line = jdbc.find(OrderLine.class, Map.of("orderId", 1, "lineNo", 2));
```

For a composite key, pass a map from each key property to its value. An incomplete
or null key, and a number that the key column cannot hold, fail with
`IllegalArgumentException` before any SQL runs. Every mapped column is read and
converted as in a query. Child collections are not loaded, and the row is not locked;
use a [version property](#optimistic-locking) to detect concurrent changes before you
write the entity back. Use SQL for any other condition.

### Insert and generated values

```java
var employee = new Employee(null, "E1", "Alice");
WriteResult<Employee> result = jdbc.insert(employee);
Long id = employee.getId();
```

Generated properties must be null (use wrapper types). Their values are read
with JDBC generated keys, written back to mutable entities and kept in the
result. Records are never modified: read the values with
`result.generatedValuesOf(record)`. A supplied value for a generated property
is rejected unless `WriteOptions.defaults().preserveGeneratedValues()` is set.

A failure or rollback does not restore entities: generated values that were already
written back stay in them, although the rows do not exist. Before you retry, set the
generated properties to null, and after a tree write also the foreign keys copied
from a generated parent key, or create new entities. Otherwise the retry is
rejected. Records are never modified, so they can be used again as they are.

A column with `Column.setSequenceName` is also generated. `insert`,
`batchInsert` and tree inserts fetch its values from the sequence before the
INSERT, so the table needs no default for the column. This is tested on PostgreSQL 17,
CockroachDB, YugabyteDB, Oracle, SQL Server 2022, Db2, Informix, SAP HANA, H2,
HSQLDB and DuckDB. The sequence name is used as the stored name, including its
case. Where the dialect does not support this, for example MariaDB and Firebird,
the column needs a database default that uses the sequence, and tree inserts
cannot fill it.

On SQL Server, an explicit identity value needs `SET IDENTITY_INSERT`. The client
turns it on only around the statements that need it and off again, also after a
failure. A session can have it on for one table only, and the client cannot see
that state. On a connection that it does not own (`builder(connection)` or
Spring) the write is therefore refused, unless you state with
`identityInsertInitiallyOff()` that your session has not turned it on. When the
setting cannot be turned off again, the write fails with `SESSION_STATE`; an
owned connection is then discarded, and a borrowed one must be discarded by you.

A null property inserts SQL NULL. To let the column default apply instead, use
`useDatabaseDefault("note")` (omit the column for every input) or
`defaultWhenNull("note")` (omit it only for inputs whose value is null).

### Update and delete

`update(entity)` writes the full state of every mapped non-key column,
including nulls, and matches every primary-key column. It is not a patch.
Unmapped columns are left unchanged, including audit columns maintained by the
database. Use
`updateColumns(entity, "name")` to write only named properties. `delete(entity)`
matches the primary key. Null key components fail before any SQL runs.
Changing a primary key is not supported. Use [SQL](#updating-with-sql) for
set-based updates and deletes, and a [version property](#optimistic-locking) to
detect concurrent changes.

Affected counts are reported per input. Zero is a completed result, not an
error and not proof that the row is missing: drivers that report changed rather
than matched rows return zero for an unchanged row. A JDBC `SUCCESS_NO_INFO`
count stays unknown. More than one row for a key write fails. Set
`WriteOptions.defaults().expectOne()` to require exactly one known affected row
per input.

### Optimistic locking

Mark a version property with `@DbVersion`, or with
`EntityMapping.version("version")`, to detect that another transaction changed or
deleted a row after you read it:

```java
public class Product {
    private Long id;
    private String name;
    @DbVersion
    private Long version;
    // getters and setters
}

try {
    jdbc.update(product);
} catch (WriteException e) {
    if (e.getReason() == WriteException.Reason.VERSION_CONFLICT) {
        // read the row again, then retry or tell the user
    }
}
```

The property is a `long`, `int`, `short` or a wrapper of these and maps an ordinary
integer column. A column name alone never enables the check.

| Operation | Effect |
|---|---|
| `insert` | A null version is inserted as 0; another value is inserted as it is |
| `update`, `updateColumns` | Match the primary key and the version, and increment the version |
| `delete` | Matches the primary key and the version |
| `merge` | Refused, because it cannot check the version |

When no row matches, the write fails with `VERSION_CONFLICT`. One conflict in a batch
rolls back the whole batch; entries with an affected count of 0 in `getResult()` are
the conflicts of the JDBC batch that failed. A null version is rejected before any SQL
runs, so give existing rows a version when you add the column, for example with
`NOT NULL DEFAULT 0`. The driver must report the count of each input. If it returns
`SUCCESS_NO_INFO` for a batch, the write fails rather than miss a conflict.

Mutable entities receive the new version after the write succeeded: after the commit
on a data source client, otherwise after the statements ran. Records keep their
version; read the new one with `result.generatedValuesOf(record)`. When a transaction
that you control is rolled back later, the entities keep the new version, so read the
rows again before you retry.

[Tree sessions](#tree-session) check the version that was read with the row, for
updates and deletes. Do not change it. Conflicts raise `TreeWriteException` with the
same reason, and `insertTree` sets the first version like `insert`. Updated entities
get their new version when their root batch has run, also when a later batch fails.
SQL that you write yourself must check and increment the version itself. With Spring,
a conflict becomes an `OptimisticLockingFailureException`.

### Audit values

Mark the properties that record when and by whom a row was written. The client sets
them on `insert`, `update` and their batch forms:

```java
public class Employee {
    @DbId
    private Long id;
    private String name;
    @DbCreatedAt
    private LocalDateTime createdAt;
    @DbUpdatedAt
    private LocalDateTime updatedAt;
    @DbCreatedBy
    private String createdBy;
    @DbUpdatedBy
    private String updatedBy;
    // getters and setters
}

SqlappJdbcClient jdbc = SqlappJdbcClient.builder(dataSource)
        .auditClock(Clock.system(ZoneId.of("Asia/Tokyo")))
        .auditActorProvider(() -> currentUser.id())
        .register(Employee.class)
        .build();
```

Without annotations, use `EntityMapping.createdAt("createdAt")`, `updatedAt(...)`,
`createdBy(...)` and `updatedBy(...)`; a programmatic role replaces the annotation of
that role. A type has at most one property per role and a property at most one role.

| Operation | `@DbCreatedAt`, `@DbCreatedBy` | `@DbUpdatedAt`, `@DbUpdatedBy` |
|---|---|---|
| `insert`, `batchInsert` | Set only when the property is null | Always set |
| `update`, `updateColumns`, `batchUpdate` | Left out of the SET; the stored value stays | Always set, also when `updateColumns` does not name them |
| `delete`, `batchDelete` | Not set | Not set |
| `merge`, `insertNotExists` and their batch forms | Refused | Refused |

One call takes one time and one actor for all its inputs. The clock and the provider
are called only when an input needs their value, so a delete calls neither. Times are
`Instant`, `OffsetDateTime` or `LocalDateTime`; the clock's zone gives the local and
offset values, and the default `Clock.systemDefaultZone()` uses the JVM zone, which can
differ between hosts. A `LocalDateTime` maps a `TIMESTAMP` column and the other two a
`TIMESTAMP WITH TIME ZONE` column. A time is rounded half up to the fractional seconds
of the column, from the Schema or else the dialect's default, carrying into the next
second, so that the value set is the value stored. Times are the client's, not commit
times. Actors are `String`, `UUID`, `Byte`, `Short`, `Integer`, `Long`, `BigInteger` or
`BigDecimal`, converted from the provider's value. A missing provider, a null actor or
a value that does not convert fails with `INVALID_INPUT` before any SQL runs; no actor
is invented. The clock and the provider run on the calling thread after the transaction
check, so with Spring they run inside the current transaction and a provider can read
thread-bound context, such as the authenticated user.

Mutable entities receive the values after the write succeeded, like a new
[version](#optimistic-locking); records keep theirs, and
`result.generatedValuesOf(entity)` has them in both cases. A failed write sets nothing.
An update that matched no row, or whose count the driver did not report, reports no
audit values. `useDatabaseDefault` and `defaultWhenNull` cannot name these properties,
and `updateColumns` cannot name created ones.

With `source = AuditSource.DATABASE`, for example
`@DbCreatedAt(source = AuditSource.DATABASE)`, the client leaves the column out of
INSERT and UPDATE so that a column default or trigger sets it. The value is not read
back and the property is not changed: read the row again when you need it. The annotation creates neither the
default nor the trigger; the Java schema declaration reports `DATABASE_AUDIT_VALUE` as
a reminder.

[Object trees](#object-trees) and [tree sessions](#tree-session) set the values of
inserted and updated entities, with one time and actor for each root batch: its roots
and all their descendants share them, and the next batch takes new ones. An entity
receives its values when its root batch has run, and keeps them when a later batch
fails. A tree update without a version property does not detect that it matched no
row, so check such updates with a version when the reported values must be stored ones.

With Spring, a write inside a transaction that Spring later rolls back keeps the values
in memory; read the rows again before you retry. With Spring Boot, configure the clock
and the provider with a `SqlappJdbcClientCustomizer` bean:

```java
@Bean
SqlappJdbcClientCustomizer auditValues(Clock clock) {
    return builder -> builder.auditClock(clock)
            .auditActorProvider(() -> SecurityContextHolder.getContext().getAuthentication().getName());
}
```

To keep historical values, for example in a data migration, write them with a second
class of the same table that has no audit roles. [Bulk input](#bulk-input-from-java)
and [file imports](#importing-files) refuse a type whose audit values the application
sets, and leave database-set audit columns to the database. SQL that you write yourself
sets no audit values.

Audit values are tested with H2 and HSQLDB in the ordinary build, and with SQLite,
DuckDB, PostgreSQL 17, MySQL 8.4, MariaDB 11.8, CockroachDB 25.4, YugabyteDB, Oracle
23ai, SQL Server 2022, Db2 11.5, Firebird 5.0, Informix 14.10 and SAP HANA 2.0 in the
opt-in Docker tests; `TIMESTAMP WITH TIME ZONE` values only where the database has that
type. PostgreSQL, CockroachDB and YugabyteDB return such a value in UTC: it has the
instant that was set but not always its offset, so compare `OffsetDateTime` values with
`isEqual` or map an `Instant`. Firebird stores 4 fractional digits and SAP HANA 7,
whatever the Schema declares, and the values set are rounded to them; on SAP HANA leave
the scale of a `TIMESTAMP` undeclared. Databricks refuses writes, as
[Transactions](#transactions) describes.

### Merge (UPSERT)

`merge(entity)` and `batchMerge(entities)` insert or update with the dialect's
native single-statement UPSERT on the primary key, or on
`matchKey("code")`, which must name the columns of a unique constraint. Every
match-key value must be non-null; use `insert` for new rows with generated
keys.

| Database | Strategy |
|---|---|
| H2 2.x, HSQLDB 2.x, DuckDB 1.4+ | `MERGE` |
| PostgreSQL 9.5 to 14, CockroachDB, YugabyteDB | `INSERT ... ON CONFLICT ON CONSTRAINT ... DO UPDATE` |
| PostgreSQL 15+ | `MERGE` |
| SQLite 3.24+ | `INSERT ... ON CONFLICT (columns) DO UPDATE` |
| MySQL, MariaDB | `INSERT ... ON DUPLICATE KEY UPDATE` |
| Oracle 10g+ | `MERGE` |
| SQL Server 2008+ | `MERGE ... WITH (HOLDLOCK)` |
| Db2, Firebird 2.1+, Informix, SAP HANA, Vertica, Sybase / SAP ASE 15.7+ | `MERGE` |
| Cloud Spanner | `INSERT OR UPDATE` (primary key only, full-row overwrite) |

Other dialects and older versions are refused. There is no
SELECT-then-INSERT or UPDATE-then-INSERT fallback. `MERGE` can raise a unique
violation when a concurrent transaction inserts the same key, and the client
does not retry. MySQL and MariaDB match any unique key of the table, so merge is refused
there when the table has more than one. By default, merge does not report generated
values; pass `WriteOptions.returnGeneratedValues()` to opt in on supported dialects
(see below). Execution is tested with H2 and HSQLDB in the ordinary build, and with
SQLite, DuckDB, PostgreSQL 16/17, MySQL 8.4, MariaDB 11.8, CockroachDB 25.4,
YugabyteDB, Oracle 23ai, SQL Server 2022, Db2 11.5, Firebird 5.0,
Informix 14.10, SAP HANA 2.0, Vertica 25.1, Sybase / SAP ASE and Cloud Spanner emulator
in the opt-in Docker tests (`:sqlapp-core-dialect-test:dockerTest`).

#### Returning generated values from merge

```java
Employee employee = new Employee(null, "M1", "Alice", 1, "note");
WriteResult<Employee> result = jdbc.merge(employee,
        WriteOptions.defaults().matchKey("code").returnGeneratedValues().expectOne());
Long id = employee.getId(); // also available via result.generatedValuesOf(employee)
```

`WriteOptions.returnGeneratedValues()` is opt-in and applies to `merge` and
`batchMerge` only. For each input, both the INSERT branch (newly generated value)
and the UPDATE branch (existing persisted value) return the database-generated
non-match-key columns via a native result set, write them back to mutable
entities, and record them in `WriteResult.generatedValuesOf(input)`:

| Database | Returning syntax |
|---|---|
| H2 2.x | `SELECT <cols> FROM FINAL TABLE (MERGE INTO ...)` |
| PostgreSQL 9.5–16, CockroachDB, YugabyteDB | `INSERT ... ON CONFLICT ON CONSTRAINT ... DO UPDATE ... RETURNING <cols>` (PG 15–16 falls back from `MERGE` when a named constraint is present) |
| PostgreSQL 17+ | `MERGE INTO ... RETURNING target_.<cols>` |
| SQLite 3.35+ | `INSERT ... ON CONFLICT (<cols>) DO UPDATE ... RETURNING <cols>` |
| SQL Server 2008+ | `SET NOCOUNT ON; DECLARE @sqlapp_out TABLE (...); MERGE ... OUTPUT INSERTED.<cols> INTO @sqlapp_out; SELECT <cols> FROM @sqlapp_out;` (trigger-safe) |
| Firebird 4.0+, DuckDB 1.4+ | `MERGE INTO ... RETURNING <cols>` |
| MariaDB 10.5+ | `INSERT ... ON DUPLICATE KEY UPDATE ... RETURNING <cols>` (single-unique-key tables only) |
| Cloud Spanner | `INSERT OR UPDATE ... THEN RETURN <cols>` (primary-key match, non-key generated columns) |

Dialects without native returning support for merge (MySQL, Oracle, Db2, HSQLDB,
Informix, SAP HANA, Vertica, Sybase / SAP ASE, older versions) fail before DML
with `WriteException.Reason.UNSUPPORTED`. Inputs must leave non-match-key
generated properties `null` (`INVALID_INPUT` otherwise), and tables with no
updateable non-key columns are refused (`UNSUPPORTED`) so existing rows always
return a row. `batchMerge` executes one statement per input
(`WriteStrategy.PER_ROW_GENERATED_KEYS`) to preserve 1:1 row correlation.

Matched rows update mapped non-key writable columns by default. To change only
selected properties, pass `WriteOptions.defaults().updateColumns("name")` to
merge or batchMerge. Other mapped insertable values still participate in the
INSERT branch. Unknown properties, keys, generated/computed columns and use on
other operations are rejected. Unmapped columns are never updated. Missing
required INSERT values are checked by the database, including defaults and
triggers; the client does not infer insert eligibility from metadata.

### Insert only when absent

```java
WriteResult<Employee> result = jdbc.insertNotExists(employee,
        WriteOptions.defaults().matchKey("code"));
WriteResult<Employee> batch = jdbc.batchInsertNotExists(employees,
        WriteOptions.defaults().matchKey("code").batchSize(500));
```

The primary key is the default match key. An explicit key names mapped properties
of a declared unique constraint; every component must be non-NULL and included
in the INSERT. The operation uses the shared `INSERT_SELECT_NOT_EXISTS` factory
to execute one `INSERT ... SELECT ... WHERE NOT EXISTS`, with no preliminary
SELECT. A matching row is left unchanged. Known affected counts are 1 for an
insert and 0 for a skip; unknown driver counts remain unknown. `expectOne()`
rejects skips and rolls back an owned transaction, including earlier batch inputs.

Insert default options and `preserveGeneratedValues()` apply. Generated values
are not returned or written back, even for an inserted row; no sequence values
are preallocated; generated columns rely on database generation/defaults.
For a generated primary key, select a supplied natural unique
key explicitly. Versioned entities are currently refused. A batch uses one
transaction; borrowed transactions remain pending and belong to the caller.
Concurrent same-key inserts may raise a unique violation; other constraint
failures are also reported, never swallowed or retried. This is not an atomic
conflict-ignore operation. H2 and HSQLDB execution is verified; external database
execution of this new API is unverified.

### Batches

`batchInsert`, `batchUpdate`, `batchDelete` and `batchMerge` run JDBC batches
of `batchSize` inputs (500 by default) in input order, in one transaction.
Batch size never sets a commit interval. With `defaultWhenNull`, the SQL shape
can change per input, and the batch is flushed whenever it does. When a dialect
cannot map batched generated keys to inputs, such inputs run one statement each,
and the result says so. The result reports the strategy, statement executions,
per-input counts and diagnostics.

### Transactions

| Client | Behavior |
|---|---|
| `builder(dataSource)` | Each call runs in its own transaction on a dedicated connection: commit on success, roll back on failure. The result outcome is `COMMITTED` |
| `builder(connection)` | The caller's connection must have auto-commit disabled. The client never commits or rolls back, and the outcome is `PENDING`; after a failure the caller must roll back |
| `SqlappJdbcSpring.builder(dataSource)` | Writes must run inside an active read-write Spring transaction of the same data source and stay `PENDING` until Spring ends it |

Some drivers ignore `setAutoCommit(false)`, among them the Databricks JDBC driver:
every statement then commits on its own, and a failed write could not be undone.
When the connection still reports auto-commit after the client disabled it, entity
writes, object trees, SQL updates and `useTransaction` fail with `UNSUPPORTED` before
any SQL, with the outcome `NOT_REQUIRED`; reads are not affected. Spring cannot start
a transaction on such a connection either, so writes there fail with
`TRANSACTION_REQUIRED`.

To run several operations in one transaction, use `inTransaction`, or
`useTransaction` when the callback returns nothing:

```java
long moved = jdbc.inTransaction(tx -> {
    tx.insert(department);
    return tx.sql("UPDATE employee SET department_id = /*to*/0 WHERE department_id = /*from*/0")
        .param("to", department.getId())
        .param("from", oldDepartmentId)
        .update();
});
```

Use the client that the callback receives. It shares the mappings and caches of
`jdbc`, and its queries, streams, updates, object writes and tree sessions run on one
connection. Calls on `jdbc` itself inside the callback still use their own connection
and transaction. Do not keep the received client or use it on another thread.

- The transaction commits when the callback returns and rolls back when it throws.
  The callback's exception propagates unchanged. Results of single writes are
  `PENDING`.
- After a failed write the transaction is always rolled back. If the callback
  catches the failure and returns, `inTransaction` raises a `WriteException` with
  that failure as its cause. A failed read does not have this effect.
- With `builder(connection)` and Spring, and inside another `inTransaction`, the
  callback takes part in the current transaction and its owner ends it.

Both methods accept an isolation level as their first argument:

```java
jdbc.useTransaction(IsolationLevel.SERIALIZABLE, tx -> transfer(tx, from, to));
```

- A client with its own connections sets the level before the transaction starts and
  restores the previous one afterwards. When the driver refuses the level or applies a
  weaker one, the callback does not run and the reason is `UNSUPPORTED`.
- The level of a current transaction cannot be changed. When it is weaker than the
  requested one, the call fails with `TRANSACTION_REQUIRED`; start the transaction with the
  level instead, for example with `@Transactional(isolation = ...)`.
- The database decides what a level means. PostgreSQL, for example, treats
  `READ_UNCOMMITTED` as `READ_COMMITTED`. The client does not retry serialization failures.

Reads on a data source whose connections have auto-commit disabled end with a
rollback, so nothing is committed by a read.

A failure raises `WriteException`. Its `getReason()` says why the write failed
and, for an object write, its `getResult()` holds the entries executed before the
failure and the transaction outcome.

`WriteException.getTransactionOutcome()` also reports the state for SQL updates,
generated-key updates, SQL batches, calls and transaction callbacks, even when
there is no partial result. A failed rollback reports `UNKNOWN`; a cleanup failure
after commit reports `COMMITTED`, while cleanup of a joined transaction reports
`PENDING`. `NOT_REQUIRED` means the operation did not start a transaction that
needed ending. These states depend on the database's transaction support; they
do not make non-transactional DDL rollbackable.

Inside an owned `inTransaction` callback a write exception from the callback's
client initially reports
`PENDING`. When the outer transaction ends, the same exception and the partial
result returned by its `getResult()` are updated to the final state, including
exceptions caught by the callback. Inspect them after the outer call returns or
throws; previously obtained result snapshots remain unchanged. An external
transaction owner's later commit or rollback is not observed by the client.
Only failures originating in that scope are finalized; failures propagated from
an independent client retain their own transaction outcome. This also finalizes
the partial results of `ImportException`, `BulkInputException` and
`TreeWriteException` originating in the callback's scope.
Callback exceptions propagate unchanged. If rollback fails, their
`getSuppressed()` includes a `WriteException` with reason `ROLLBACK_FAILED`,
outcome `UNKNOWN` and the driver's rollback failure as its cause.

When the client owns the connection and cannot confirm how its transaction
ended (a failed rollback or commit, outcome `UNKNOWN`), it does not restore
auto-commit, which would commit pending work; it aborts the connection with
`Connection.abort`, so a pool evicts it, and releases it. It does the same when
restoring auto-commit fails. A failure while
restoring or releasing the connection after a completed write raises
`CLEANUP_FAILED`, and `getTransactionOutcome()` keeps the outcome, for example
`COMMITTED`; object writes also retain it in `getResult()`.

### Spring

The `sqlapp-jdbc-spring` module (tested with Spring Framework 7.1.1) obtains
connections through `DataSourceUtils`, so the client shares the connection and
transaction of `@Transactional` methods, `TransactionTemplate` and
`JdbcTemplate`. Streams opened inside a transaction must be closed inside it.
Failures caused by a `SQLException` are translated to Spring's
`DataAccessException`, so Spring's default rollback rules apply; the original
sqlapp-jdbc exception, with its result, is attached as a suppressed exception.

```java
var jdbc = SqlappJdbcSpring.builder(dataSource)
    .schema(catalog)
    .register(Employee.class)
    .build();
```

### Spring Boot

With `sqlapp-jdbc-spring-boot-starter` (tested with Spring Boot 4.2.1), inject a
`SqlappJdbcClient` that takes part in Spring transactions. SQL needs no settings.
For object writes, configure the entity types; table metadata is discovered at startup:

```properties
sqlapp.jdbc.entities=com.example.Employee,com.example.OrderLine
```

| Optional setting | Meaning |
|---|---|
| `sqlapp.jdbc.schema-locations` | Explicit Schema XML resources; disables metadata discovery |
| `sqlapp.jdbc.resource-root` | Class path prefix of SQL resource paths |
| `sqlapp.jdbc.enabled` | `false` turns the client off |
| `SqlappJdbcClientCustomizer` beans | Change the client builder, for example to add converters |

The starter backs off when you define your own `SqlappJdbcClient`, and when there
are several DataSources and none is primary; define the clients with
`SqlappJdbcSpring.builder(dataSource)` then. Startup opens a connection for metadata
only when entities are configured without an explicit Schema. Boot database
initializers run before the client is built. The client never runs DDL.

## Object trees

A tree is a root type and the child types below it, each child linked to its
parent by exactly one foreign key of the Schema model. Declare the children on
the parent with a `@DbChildren` collection, or with
`EntityMapping.of(Order.class).child(OrderNote.class)` when the parent has no
collection. When a child table has several foreign keys to the parent, name
one with `@DbChildren(foreignKey = "fk_line_order")`. Each table may appear
once in a tree, and every child type must be registered. Tree writes insert
mapped columns and foreign-key columns supplied by the parent. Unmapped columns
are omitted on insert and left unchanged on update. The database checks required
values, defaults, triggers and constraints; a missing required value can fail the
write and roll back an owned transaction. Identity columns and
sequence-backed columns (`Column.setSequenceName`) are supported as generated
values.

### Inserting a tree

```java
var order = new Order("alice", new OrderDetail("pen", 2), new OrderDetail("ink", 1));
TreeWriteResult result = jdbc.insertTree(order);
Long orderId = order.getOrderId();
```

`insertTree(root)` and `batchInsertTree(roots)` insert parents before their
children. Generated parent keys are propagated to the child rows and written
back to mutable entities whose property is null; records stay unchanged, so
read their values with `result.generatedValuesOf(record)`. Leave generated
keys and foreign keys null: a supplied foreign key must equal the parent key.
A null child collection inserts no children. The same instance may appear only
once. `WriteOptions.defaults().batchSize(n)` sets how many roots are buffered
and executed together; it never sets a commit interval.

### Tree session

`execute(rootType, session -> ...)` runs a callback with an `EntitySession`
for one tree and then executes everything it registered, in one transaction.
`newEntity(supplier)` registers a new root and `newEntity(parent, supplier)` a
child; the entity can be filled after `newEntity` returns. Starting the next
root seals the previous one: its values are captured, and later changes are
not written. Do not rely on a generated key inside the callback, and do not use
the session inside a supplier.

```java
jdbc.execute(Order.class, session -> {
    Order order = session.newEntity(Order::new);
    order.setCustomer("alice");
    OrderDetail detail = session.newEntity(order, OrderDetail::new);
    detail.setProduct("pen");
});
```

The session can also traverse existing rows. `select(Order.class, sql,
parameters)` registers the root query, and `select(OrderDetail.class)` reads
the children of each root batch through the Schema model; without SQL, the
root query reads the whole table in primary-key order. Register every select
before the first `next` or `newEntity`, and select every ancestor of a
selected type.

```java
jdbc.execute(Order.class, session -> {
    session.select(Order.class, """
        SELECT order_id, customer, status FROM orders
        WHERE status = /*status*/'READY' ORDER BY order_id
        """, Map.of("status", "READY"));
    session.select(OrderDetail.class);
    while (session.next(Order.class)) {
        Order order = session.getEntity(Order.class);
        while (session.next(OrderDetail.class)) {
            OrderDetail detail = session.getEntity(OrderDetail.class);
            detail.setQty(detail.getQty() * 2);
            session.update(detail);
        }
        order.setStatus("DONE");
        session.update(order);
    }
});
```

`next(type)` advances that type's cursor; a child cursor enumerates the
children of its parent's current row. `getEntity(type)` returns the same
instance until the cursor moves, and fails when no row is current. Selected
rows are written only when marked:

| Call | Effect |
|---|---|
| `update(entity)` | UPDATE of the mapped non-key columns, with the values the entity has when it is sealed |
| `update(original, replacement)` | For records: UPDATE with the replacement's non-key values, captured now |
| `delete(entity)` | DELETE by the original primary key |
| `newEntity(parent, supplier)` | INSERT of a new child below a selected row |

Advancing a cursor seals the entity being left and its descendants, so a
parent stays editable while its children are traversed. Sealed entities can no
longer be marked, and the session forgets them once their root batch has
executed, so memory follows the root batch size rather than the number of
rows. A created instance that the application still holds is nevertheless
recognized and rejected when it is registered again. Primary keys and parent relationship columns cannot be
changed. Child deletes run before parent deletes, whatever the marking order;
children are never deleted implicitly, so a foreign key can reject a parent
delete, and that SQL failure is reported. Nothing below an entity marked for
delete can be updated or added. A query that leaves out a column
gives read-only rows: they can be traversed but not updated. New roots cannot
be created while the root type is selected.

Typed traversal delegates root/child queries and batched writes on the same
transactional connection to `JdbcTreeDataSession`. It is tested with H2 and
HSQLDB in the ordinary build, and with SQLite, DuckDB, PostgreSQL 17, MySQL 8.4,
MariaDB 11.8, CockroachDB 25.4, YugabyteDB, Oracle 23ai, SQL Server 2022,
Db2 11.5, Firebird 5.0, Informix 14.10 and SAP HANA 2.0 in the opt-in Docker
tests. The resolved driver profile is listed in `result.getDiagnostics()`.

With MySQL Connector/J, traversal requires `useCursorFetch=true` on the connection
and otherwise fails with `UNSUPPORTED` before any query runs, because the driver
would hold every root row in memory. The MariaDB driver loads the remaining root
rows into memory at the first child read or write; for very large root sets,
restrict the root query and run several `execute` calls.

On SQL Server, the root query alone uses a static server cursor, without any
setting. It keeps the remaining root rows out of memory, but copies the root result
to tempdb when it opens. On every database, all descendants of one root batch are
held in memory; lower `batchSize` when roots have many descendants.

Transactions follow the table in [Transactions](#transactions): a borrowed
connection or Spring transaction stays `PENDING`. A failure raises
`TreeWriteException` with the execution evidence in `getResult()`; an
exception thrown by the callback itself propagates unchanged after the owned
transaction is rolled back.

## Bulk input from Java

File Import, Java bulk input and CSV Export settings accept a DB column name or
a mapped Java property name. If a name identifies different columns in those two
namespaces, the setting is refused; choose an unambiguous name or rename the Java
property. This includes column selections, match keys, update columns, mapping
targets and normalization rules. Ordinary entity writes continue to take Java
property names only. File headers and named object-record fields keep DB-column
precedence, with a property-name fallback, so exported column headers can be
imported without ambiguity checks on their names.

```java
ImportResult inserted = jdbc.bulkInto(Employee.class).from(employees).insert();
ImportResult merged = jdbc.bulkInto(Employee.class).from(employeeStream)
        .columns("code", "name").matchKey("code").merge();
```

This explicit bulk API accepts an Iterable or sequential Stream of registered
entities. It shares File Import's route selection, native providers, staging,
column/key rules and transaction handling. `insert()`, `update()` and `merge()`
return aggregate results; no generated values or per-input results are returned,
and input entities are not modified. Ordinary batch CRUD remains separate.
A [statement limit](#statement-timeouts) switches native transfer to JDBC batches.
Default columns are mapped writable non-generated columns. Select `columns(...)`
to omit values and use database defaults on insert, or retain existing values on
update. `keepIdentity()`, `matchKey(...)`, `updateColumns(...)`, `staging(...)` and
`stagingTable(...)` follow the file API's rules. Identity match keys still need
explicit values; otherwise select a complete natural unique key for merge/update.

Each builder and source is consumed once, even on failure; there is no replay,
validation-only pass or automatic retry. Every row is validated while consumed.
Unlike file import, a late validation/source failure can follow earlier writes:
an owned transaction is rolled back; for a borrowed transaction the result stays
pending and the caller must roll back. Failed commit or rollback can leave an
unknown outcome. Inspect `ImportException.getResult()` before recovery.
`BulkInputException.getErrors()` retains validation codes and one-based Java
record numbers without cell values. Source failures and validation failures are
distinguished by `ImportException.Reason.SOURCE` and `ImportException.Reason.VALIDATION`.

A terminal call takes Stream ownership and closes it on success or failure,
including invalid configuration; abandoned builders do not own their source.
Iterable objects are borrowed, while acquired AutoCloseable iterators are closed.
Use `closeSource()` to own an AutoCloseable Iterable as well. An object that is
also its own iterator is closed once under iterator ownership. Input is fully
consumed and closed before staged apply or the final target commit; close
failures cause failure rather than a successful commit. Borrowed connections
require auto-commit disabled and are never committed or changed by this API.

Java binary fields use byte arrays, not Base64 text. Temporal fields accept the
corresponding java.time or JDBC date/time types (or strict ISO text); arbitrary
java.util.Date and array-valued Schema columns are initially unsupported. Numeric
precision/scale and required values use the shared validation rules. Each Schema
Row is fresh; caller byte buffers are copied before buffering them for execution.
No all-record collection or per-input result list is built. Executor buffers are
route-dependent. Duplicate tracking grows with distinct checked keys; optional
`maxTrackedKeys(...)` caps key count, not bytes, and rejects overflow without
evicting earlier keys. H2/HSQLDB and staged execution with an H2 test provider are
verified; external vendor bulk transports for this Java API are unverified.

## Importing files

`importFile` loads a CSV, TSV, XLSX, JSONL, YAML or Parquet file into the table of a registered type:

```java
ImportResult result = jdbc.importFile(Path.of("products.csv"))
        .into(Product.class)
        .merge();
```

`insert()` adds every record, `update()` changes matching rows only, and `merge()`
does both. CSV/TSV/XLSX use a header, while object fields resolve against the
registered Schema. Names match columns or properties ignoring case. The whole file is validated first. With any error nothing is written, and
`ImportValidationException` lists the errors with their lines. If the database
rejects a record while loading, all changes of the table are undone.

Values are used as they are in the file. Every change is requested:

```java
ImportResult result = jdbc.importFile(Path.of("products.csv"))
        .charset("windows-31j")
        .into(Product.class)
        .mapColumn("Item code", "code")
        .ignoreColumns("memo")
        .rtrim("code", "name")
        .emptyToNull("description")
        .dateFormat("releasedOn", "uuuu/MM/dd")
        .matchKey("code")
        .merge();
```

### External binary files and MVEL expressions

For a column containing file paths rather than Base64, enable binary file input:

```java
jdbc.importFile(Path.of("products.csv"))
        .into(Product.class)
        .binaryFiles(Path.of("attachments"), "image")
        .insert();
```

Column settings accept DB column names or mapped property names; header aliases
configured with `mapColumn` are resolved before choosing the file columns. A field
such as `photo.png` reads that file under the configured directory. NULL remains
NULL, an empty path is an error, and an empty file becomes an empty byte array.
Files must be regular. Resolved paths, including symbolic links, must remain under
that directory unless `allowOutsideFileDirectory()` is explicitly enabled.
`maxFileBytes(n)` changes the default 16 MiB limit per materialized binary value.
The column's binary length is also checked. This is byte-array input, not streaming
LOB input; database and bulk route support still apply. External database BLOB
routes are not verified by this feature's tests. Export support is unchanged.

For trusted input, opt into the whole-cell MVEL syntax used by Import commands:

```java
jdbc.importFile(Path.of("products.csv"))
        .into(Product.class)
        .expressions(Path.of("attachments"))
        .expressionVariables(Map.of("imageName", "photo.png"))
        .insert();
```

Cells can contain `${readFileAsBytes(imageName)}` or `${new File(imageName)}`.
Expressions are disabled by default and are never evaluated in headers or ignored
columns. Results are evaluated once per cell per pass, without recursive evaluation.
File results become byte arrays. Evaluation/file reading precedes the existing
normalization, type conversion and validation. Both settings share one file
directory; the last directory supplied applies to both. If combined, a binary column
can contain an expression returning bytes or an ordinary file path.

MVEL is **not a sandbox**: it can run arbitrary Java, read outside the directory,
and perform side effects. The directory restriction applies only to the plain path
reader. Use trusted data and repeatable, side-effect-free expressions. MVEL file
helpers and File results allocate their contents before `maxFileBytes(n)` checks
the returned array; the limit does not bound arbitrary Java allocations or execution
time.

Validation and loading reread files and reevaluate expressions. Scalar results,
including referenced binary bytes, participate in the content fingerprint. A changed
result fails the import and rolls back target writes (or fails before applying
staged rows). This does not undo expression side effects or make standalone
validation a snapshot. Missing/unreadable files, invalid expressions and size-limit
failures are located Import errors; the original input remains available through
the error's value accessor.

### Multiple files and directories

`importFiles(...)` and `importDirectory(...)` load multiple files into the same
table with the same validation and single-transaction guarantees as `importFile`:

```java
ImportResult fromList = jdbc.importFiles(
        Path.of("products_01.csv"), Path.of("products_02.csv"))
        .into(Product.class)
        .merge();

ImportResult fromDir = jdbc.importDirectory(Path.of("products"))
        .glob("*.csv")
        .recursive()
        .into(Product.class)
        .merge();
```

- `importFiles(Path...)` and `importFiles(Collection<Path>)` read files in the
  given order.
- `importDirectory(Path)` reads direct child files by default, sorted ascending
  by relative path. Use `recursive()` to include subdirectories and `glob(...)`
  to filter files (patterns without `/` match file names; patterns with `/`
  match paths relative to the directory). An empty directory or zero matching
  files fails instead of silently writing nothing.
- All files in one import must share the same `ImportFormat` (inferred from
  extensions or set with `format(...)`). Tabular formats (`CSV`, `TSV`, `XLSX`,
  `PARQUET`) must resolve to the same target column set across files, though
  column order may differ; `JSONL` and `YAML` allow sparse per-record fields
  across files.
- All files are validated together before any write, including duplicate keys
  across files, and applied in one transaction. `ImportReport.getFiles()` and
  `ImportResult.getFiles()` list the processed files in order.

### JSONL and YAML records

The same entry point accepts flat object records. Format is inferred from the
extension; `ImportFormat.JSONL` and `ImportFormat.YAML` are explicit overrides.
Both `.yaml` and `.yml` select YAML.

```java
jdbc.importFile(Path.of("products.jsonl")).into(Product.class).merge();
jdbc.importFile(Path.of("products.yaml")).into(Product.class).merge();
```

JSONL contains exactly one JSON object per physical line. Empty lines, duplicate
properties, trailing values and multiline JSON objects are errors:

```jsonl
{"code":"00123","name":"first"}
{"description":null,"code":"00124"}
{"code":"00125","name":""}
```

YAML contains one document with a sequence of mappings. Comments and multiline
scalar strings are allowed:

```yaml
- code: "00123"
  name: first
- code: "00124"
  description: null
- code: "00125"
  name: ""
```

Each record is resolved independently against the registered Schema. Fields may
appear, disappear or change order between records; no first-record column
inference is needed. An omitted field keeps the existing value on update and
uses the database default on insert. Explicit null writes NULL; an empty string
writes empty text. Unknown fields, duplicate aliases for the same column and
missing required fields or match keys are validation errors. Merge records must
also satisfy the requirements for a possible insert.

An empty JSONL file or empty YAML sequence is a valid zero-record input. An empty
object is a real record: it can insert defaults when the Schema supplies every
required value. A key-only update is a no-op; a key-only merge leaves matching
rows unchanged and inserts unmatched rows with defaults. Column mappings can be
absent from individual records, but a mapping absent from every record is an
error. Explicit update columns restrict changes only where those fields occur.

JSONL/YAML use JDBC batches in input order so per-record omissions remain distinct
from NULL. Batches flush when SQL changes; a bounded cache keeps column plans.
Bulk transports and staging are not used for these formats; staging settings are
refused rather than ignored. The target still changes in one transaction.
Result written/insert-only columns are the union across records; missing columns
are absent from every record. Read counts include no-op updates; affected counts
come from the driver.

Scalar text, including numeric and boolean lexemes, goes through the existing
Schema conversion, normalization, date and number patterns. This avoids guessing
column types and keeps leading zeros in character columns. Quote identifiers in
YAML for portability. Unquoted YAML null spellings use the CORE schema; quoted
null is text. Nested mappings/objects, arrays/sequences, YAML anchors, aliases,
merge keys and explicit tags are unsupported, including in ignored fields.

Both readers consume records incrementally. UTF-8 is the default; `charset(...)`
uses strict decoding. JSONL records are limited to 16 Mi UTF-16 code units and
4096 fields; fields have the same 16 Mi limit, names 65536 characters and numeric
tokens 10000 characters. YAML documents additionally have a 64 Mi code-point
limit; split larger input across files. Parser resource limits also apply.
Validation reports the original record's start line (syntax errors may identify
the offending line within a YAML record). Raw input is fingerprinted across
validation and loading. Duplicate-key tracking still grows with distinct keys.

### Parquet records

```java
jdbc.importFile(Path.of("products.parquet")).into(Product.class).merge();
```

Parquet support is included in core; no additional artifact is needed.
`ImportFormat.PARQUET` selects the same reader explicitly. This adapts the shared
flat Parquet Schema reader rather than duplicating its logical-type conversion.
Field names provide the header, including for empty files. Mapping and ignored
columns use the common Import settings. `charset(...)` is refused for Parquet;
sheet/header options are exclusive to XLSX.

Strings, booleans, signed integers, floating-point numbers, decimals, binary,
dates, whole-second local times and local timestamps retain their typed values.
The target Schema enforces numeric range, decimal precision/scale, text/binary
length and timestamp precision before writing. Type mismatches are errors rather
than implicit conversion to text. Text normalization and patterns apply to text
values only; typed binary values do not need Base64.

The shared reader refuses nested/repeated fields, unsupported logical types,
unsigned integers, INT96, UTC-adjusted time/timestamp and fractional TIME. These
restrictions apply even to ignored fields. Error positions are one-based data
record numbers. Conversion errors omit raw typed values from `ImportError.value()`.
Reading buffers Parquet row groups and metadata; memory depends
on those structures as well as duplicate-key tracking. The fingerprint covers
field names and typed record contents, including binary bytes; compression or
metadata-only changes that preserve those contents do not invalidate it.
No external filesystem or database service is contacted.

### Excel workbooks

XLSX uses the same validation and write operations, with the first sheet and its
first row as the defaults. Select another sheet and header row when needed:

```java
ImportResult result = jdbc.importFile(Path.of("products.xlsx"))
        .into(Product.class)
        .sheet("Products")
        .headerRow(3)
        .merge();
```

- `sheet("Products")` matches an exact sheet name; `sheet(0)` selects the first
  sheet by workbook position, including hidden sheets. The last selection wins.
  `headerRow(3)` is one-based. These options and `rejectFormulas()` require XLSX.
- Text cells retain leading zeros. Numeric cells going into character columns use
  Excel display formatting with a fixed root locale, so a value 12 with the format
  `00000` becomes `00012`. Numeric targets use the stored number without display
  rounding. Digits already lost by Excel cannot be recovered.
- Formula cells use saved results, without executing formulas or resolving external
  links. Save after recalculation in Excel first: cached results can be stale.
  Missing results and error cells stop validation. `rejectFormulas()` refuses every
  formula in the selected header and data region instead.
- Date-formatted numeric cells honor the workbook's 1900/1904 date system and map
  to the target date, time or timestamp. `dateFormat` and `numberFormat` apply to text cells only;
  offset-aware targets require text with an explicit offset. Excel's fictitious
  1900-02-29 is rejected. Character targets retain formatted date text.
  A DATE target rejects cells with a non-midnight time instead of discarding it;
  midnight cells can be imported as dates.
- Missing and blank cells are NULL; explicit empty text remains an empty string.
  Missing trailing cells are padded to the header width, extra nonempty cells are
  errors, and completely blank data rows are skipped. Error row numbers refer to
  the original worksheet. Missing sheets or header rows are errors.
- Worksheets are read one row at a time; shared strings and their offset index use
  temporary disk files, removed on close, including validation failures. The import
  rereads the workbook for validation and loading and checks a fingerprint of the
  selected records. Changes to unrelated sheets are outside that fingerprint.
  Styles and workbook metadata remain in memory, and duplicate-key tracking still
  grows with distinct keys. Temporary disk capacity must cover the uncompressed
  shared strings and their index. ZIP expansion limits remain enabled.

Legacy XLS, encrypted workbooks and formula evaluation are unsupported. The existing
Apache POI dependency from sqlapp-core is reused; no dependency version changes.
A 50,000-row workbook with unique shared strings is covered by a reader test;
this is functional evidence, not an end-to-end memory or throughput guarantee.

| Setting | Effect |
|---|---|
| `charset`, `format` | UTF-8 by default; the format comes from the extension `csv`, `tsv`, `xlsx`, `jsonl`, `yaml`/`yml` or `parquet` |
| `mapColumn`, `ignoreColumns` | An unknown header is otherwise an error |
| `rtrim`, `ltrim`, `trim` | Remove U+0020 only; `trimCharacters` sets other characters, such as U+3000 |
| `replaceValues` | Replace whole values |
| `emptyToNull`, `blankToNull`, `nullIf` | Turn texts into `NULL` |
| `dateFormat`, `numberFormat` | Patterns; dates are ISO 8601 otherwise |
| `matchKey` | Another unique key instead of the primary key |
| `updateColumns` | Columns to change in existing rows; the others are for new rows only |
| `keepIdentity` | Write identity values from the file |
| `maxErrors` | Errors after which validation stops, 100 by default |

Trimming runs first, then replacement, the `NULL` decision, conversion and the check
for duplicate keys. A number or time that does not fit the column is an error; it is
not rounded.

### Missing, NULL and empty

| In the file | Existing row | New row |
|---|---|---|
| No such column | Keeps its value | Database default |
| Empty field | `NULL` | `NULL`, not the default |
| `""` in CSV | Empty string | Empty string |

A quote that is not closed is an error, except when the file happens to end with a
quote; the rest of the file is then one value. The number of fields and the types are
checked in any case. CSV records end with LF or CR LF, not with CR alone.

A TSV file has no empty string. In TSV `\t`, `\n`, `\r` and `\\` are escapes, as in
files written by sqlapp, so write the path `C:\temp` as `C:\\temp`.

The primary key is never updated. With another `matchKey`, a primary key in the file
is used for new rows only. A type with a version property can only be inserted.
File Import and Java bulk input require an explicit non-NULL version for each
inserted row, even when the database column is nullable. Unlike entity insert,
these input APIs do not initialize a null version to zero.

### Checking a file

```java
ImportReport report = jdbc.importFile(Path.of("products.csv"))
        .into(Product.class)
        .validate(ImportOperation.MERGE);
report.getErrors().forEach(System.out::println);
```

This writes nothing. `isComplete()` is false when reading stopped early, so that the
rest of the file was not checked. The text of an error leaves the value out, because
it can be personal data; `ImportError.value()` has it. Foreign keys, other unique
keys and `CHECK` constraints are checked by the database during the import.

### Bean Validation and custom value validators

By default, file import checks Schema constraints only (types, lengths,
precision/scale, `NOT NULL`, and duplicate keys). To also evaluate Jakarta Bean
Validation (3.x) annotations declared on the entity during the pre-write
validation pass, pass `BeanValidation.defaults(...)` or
`BeanValidation.of(validator, ...)` to `valueValidator(...)`:

```java
ImportResult result = jdbc.importFile(Path.of("products.csv"))
        .into(Product.class)
        .valueValidator(BeanValidation.defaults())
        .merge();
```

- `jakarta.validation-api` is an optional dependency (`beanValidation` feature
  variant) and is not required when `valueValidator(...)` is not used.
- Only mapped properties present in the file (or record) are validated via
  `Validator.validateValue(...)`, so omitted columns keep their existing values
  on `update()` and database defaults on `insert()`.
- Bean Validation runs only during the validation pass (never during the write
  pass), and only for cells that passed Schema validation, avoiding duplicate
  errors. Any violation prevents all writes and is reported as
  `ImportError.Code.CONSTRAINT_VIOLATION` in `ImportReport`.
- Class-level constraints, `@Valid` cascading and container-element constraints
  on mapped columns are refused before reading rows; isolate import-only
  constraints into a dedicated validation group when sharing an entity with web
  DTOs.
- Implement `ImportValueValidator` directly for custom non-Jakarta validation
  rules.

### Staging table

Large merges are faster through a staging table. `staging(...)` selects this:

| Mode | Behavior |
|---|---|
| `AUTO` (default) | Staging where the bulk upsert uses it and can join a transaction: PostgreSQL, SQL Server, MySQL, MariaDB, Db2, Informix. Oracle and H2 use JDBC batches |
| `REQUIRED` | Staging or an error, also on Oracle |
| `NONE` | No staging table |

The staging table is loaded with the direct load of the database, or else with JDBC
batches that are committed after `stagingCommitRows(n)` rows, 10,000 by default. A
[statement limit](#statement-timeouts) always selects the JDBC batches. The
target is changed in one transaction after that. Inside `inTransaction` and Spring
transactions nothing is committed in between. Oracle then refuses to create a
staging table, because its DDL commits.

`stagingTable("SCHEMA.NAME")` uses an existing, empty table on Oracle and PostgreSQL,
so that the import runs no DDL. It needs the columns of the file; its rows are
deleted at the end. The import is therefore refused when this table is the target
itself, also through a synonym, or could share rows with it: both must be ordinary
tables, not views, and on PostgreSQL the staging table must not be partitioned or
inherit. This is checked once per import, without reading the tables.

A staging table also finds keys that only the database treats as equal, such as `a`
and `A` in a collation that ignores case. `result.isKeyCollationChecked()` tells
whether this was checked.

On Db2 a staging table needs a USER TEMPORARY tablespace, which a new database does not
have. Without one, `AUTO` uses JDBC batches and `REQUIRED` is refused.

### Large files

- MySQL: allow `LOAD DATA LOCAL INFILE` (`local_infile=ON` on the server and
  `allowLoadLocalInfile=true` in the URL). One million new records took 23 seconds with
  it and 9 minutes without it. If it is not allowed, set `rewriteBatchedStatements=true`
  in the URL (2 minutes).
- SQL Server: keep the default route. `StagingMode.NONE` is very slow with a `VARCHAR`
  key.
- The table is changed in one transaction, whose size the log of the database must hold.
  Db2 and Informix containers with their default logs refused 200,000 records. Splitting
  the staging load does not change this: enlarge the log or split the file.
- Plan 256 MiB of heap for one million records with a short key and 512 MiB for three
  million.

[Measurements](../development/sqlapp-jdbc-file-import.md#measurements) has the details.

### Outcome

`ImportResult` has the route, the records read, the affected rows as the driver
reported them and the transaction outcome. A failure raises `ImportException` with
the same result. With the outcome `UNKNOWN` the connection was lost during a commit
or rollback: check the table before importing again. Imports are never repeated
automatically.

An import is refused when a failed load could not be undone, as on ClickHouse,
Databricks and Phoenix or for MySQL tables without InnoDB. Vertica and Sybase ASE
support `insert()` and `update()` but not `merge()`. The keys of all records are kept
in memory during validation. Real databases were tested with PostgreSQL 17, Oracle
23ai, MySQL 8.4, SQL Server 2022, Db2 11.5 and Informix 14.10. Times on Informix have
at most 5 fraction digits; more are an error.

## CSV Export

Export the mapped writable columns of a registered table:

```java
ExportResult exported = jdbc.exportTable(Employee.class).to(Path.of("employees.csv"));
jdbc.importFile(exported.path()).into(Employee.class).insert();
```

The second line is a separate write: choose an appropriate destination and inspect
`exported.eligibility()` first. Export does not check target data or live metadata.
The result records columns, omissions, row count, candidate match keys, streaming
profile, time zone and limitations. Eligibility applies only to the registered
column/key rules; constraints, values and vendor support can still prevent Import.

Defaults are CSV_V1: UTF-8 without BOM, LF records, quoted non-NULL fields,
unquoted empty fields for NULL and quoted empty strings for empty text or binary.
Text spaces, quotes and embedded CR/LF are preserved. Binary Import and Export
use canonical padded standard Base64; malformed text is rejected before writing.
Do not enable Import normalization when preserving exported values.

Optional `columns(...)` preserves your selected order. Generated/computed columns
are excluded; `includeIdentity()` includes mapped identities and requires
`keepIdentity()` when inserting them. Omitted identity values and sequence state
are not preserved. Empty tables produce a header-only file. TSV, floating-point,
LOB, array and vendor object columns are unsupported; local TIME requires whole
seconds. See the [format contract](../development/sqlapp-jdbc-enhancements.md#export-and-round-trip-contract)
for the complete supported type list and precision rules.

Export streams one SELECT without collecting rows or counting first. Driver
buffering depends on the recorded streaming profile. Row order and snapshot
consistency are not guaranteed. Borrowed transactions remain unchanged.
`charset(...)` is an advanced override outside CSV_V1 and must match Import.
Existing output files are never overwritten. On failure the new file is deleted;
if cleanup fails, `ExportException.getPartialFile()` identifies the remaining
partial file and cleanup errors are suppressed on the cause. Consume output
only after a successful return. H2 round trips are tested; external database
round trips for this Export API have not been verified.

## Failures

All failures are unchecked `SqlappJdbcException` subclasses that name the SQL
source (`text` or `resource:<path>`). JDBC failures keep the `SQLException` as
the cause. Cleanup failures are suppressed on the primary failure, or thrown by
`close()` when there is none. Invalid mappings raise `MappingException`, and
object writes, `update()`, calls and transactions raise `WriteException`, tree writes
`TreeWriteException` and file imports `ImportException` or `ImportValidationException`. `Builder.exceptionTranslator(...)`
converts failures before they are thrown.

`getSql()` returns the SQL of the failed statement with `?` for bind values. It is
null when no statement was involved, and for tree writes, bulk input and file
imports. The message only says that the SQL is available. With Spring, call
`getSql()` on the suppressed sqlapp-jdbc exception.

Do not show exception messages to the users of an application: they include the
driver's message, which can contain SQL and data values, for example the duplicate
key. `getSql()` has no bind values, but it has the literals written into the SQL.

### SQL log

The client logs the SQL of queries, counts, updates, calls, `find` and object writes
before it runs, at `DEBUG` with the Log4j 2 API and the logger
`dev.sqlapp.jdbc.client.SqlappJdbcClient`. A batch logs its SQL once. Tree writes,
tree sessions, bulk input and file imports are not logged.

Bind values are not logged, because they can be passwords or personal data. To log
them too, for example during development, set it on the client:

```java
var jdbc = SqlappJdbcClient.builder(dataSource)
    .logParameterValues(true)
    .build();
```
