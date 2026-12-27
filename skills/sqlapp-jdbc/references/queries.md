# Queries

Read the rules in [SKILL.md](../SKILL.md) first. `jdbc` is the `SqlappJdbcClient` of the
application.

## Template syntax

| Write | Meaning |
|---|---|
| `/*name*/'x'` | Bind variable. The sample value is removed |
| `IN /*ids*/(0)` | One bind variable for each element. The parentheses belong to the sample |
| `/*if condition*/ ... /*end*/` | Keeps the part only when the condition is true |
| `-- else if condition`, `-- else` | Other branches, each on its own line |

- Every name that the template uses must be supplied, also one used only in a condition.
  `null` is a supplied value. A missing name fails before the SQL runs.
- Conditions can use `!= null`, `==`, `&&`, `||`, `isNotEmpty(name)` for texts and lists,
  and the parameters' own properties.
- A sample value is one literal: `/*from*/'2026-01-01'`, not a function call.
- Start with `WHERE 1 = 1` when every condition is optional.

## Optional conditions, lists and sorting

```java
List<CustomerSummary> found = jdbc.sql("""
    SELECT id, name
    FROM customers
    WHERE 1 = 1
    /*if isNotEmpty(name)*/
      AND name LIKE /*name*/'A%'
    /*end*/
    /*if isNotEmpty(ids)*/
      AND id IN /*ids*/(0)
    /*end*/
    /*if sort == 'name'*/
    ORDER BY name, id
    -- else
    ORDER BY id
    /*end*/
    """)
    .param("name", "A%")
    .param("ids", ids)
    .param("sort", sort)
    .query(CustomerSummary.class)
    .list();
```

- Here an empty `ids` means "do not filter". When it means "no rows", return an empty list
  before the query.
- Put the wildcards into the value, in Java. Escape `%` and `_` in text that users enter,
  with an `ESCAPE` clause.
- Choose the sort order with branches as above. Never put a column name from a request into
  the SQL.
- `param(object)` supplies all properties of a record or bean, for example a search form.

## Results

| Call | Result |
|---|---|
| `list()` | All rows |
| `optional()` | No row or one; more fail |
| `single()` | Exactly one row |
| `count()` | The number of rows, from the same SQL |
| `stream()` | Rows one after the other; must be closed |

- Columns map to components by name, `customer_id` to `customerId`. Every component of a
  record needs a column: use SQL aliases, or a record that has only the selected columns.
- A column that can be NULL needs a wrapper type (`Long`, not `long`).
- `query(String.class)` or `query(Long.class)` reads a single column. `query()` without a
  type returns maps whose keys are the column labels exactly as the database returns them,
  for example `NAME`.

### Pages

Use the paging syntax of the database, and make the order unique. Take the total from the
SQL without the paging clause: `count()` keeps `LIMIT` and `OFFSET`.

```java
List<CustomerSummary> page = jdbc.sql("""
    SELECT id, name FROM customers
    ORDER BY id
    LIMIT /*size*/20 OFFSET /*offset*/0
    """)
    .param("size", 20)
    .param("offset", 0)
    .query(CustomerSummary.class)
    .list();
```

`count()` refuses SQL that it cannot wrap safely, for example with locking clauses or
optimizer hints. Give it a complete count statement with `countSql(...)` then.

### Many rows

```java
try (Stream<CustomerSummary> rows = jdbc.sql("SELECT id, name FROM customers ORDER BY id")
        .query(CustomerSummary.class)
        .stream()) {
    rows.forEach(row -> process(row));
}
```

Always use try-with-resources: reading to the end does not replace it. MySQL needs
`useCursorFetch=true` in the JDBC URL. With Spring, consume and close the stream inside the
transaction in which it was opened.

## SQL files

For long SQL, or when the project keeps its SQL in files, use a class path resource:

```sql
-- src/main/resources/sql/customer/by-status.sql
SELECT id, name
FROM customers
WHERE status = /*status*/'ACTIVE'
ORDER BY id
```

```java
var jdbc = SqlappJdbcClient.builder(dataSource).resourceRoot("sql").build();
List<CustomerSummary> active = jdbc.sqlResource("customer/by-status.sql")
    .param("status", "ACTIVE")
    .query(CustomerSummary.class)
    .list();
```

More: [result mapping](https://sqlapp.dev/docs/data/sqlapp-jdbc.html#result-mapping),
[counts](https://sqlapp.dev/docs/data/sqlapp-jdbc.html#counts),
[streaming](https://sqlapp.dev/docs/data/sqlapp-jdbc.html#streaming) and
[timeouts](https://sqlapp.dev/docs/data/sqlapp-jdbc.html#statement-timeouts).
