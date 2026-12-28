# JDBC SQL templates and batch updates

[Data processing](README.md)

`JdbcBatchUpdateHandler` accepts a parsed SQL template and a collection of row
contexts. The default batch size is 50. Fixed templates are evaluated once;
subsequent rows refresh bind values through `reEval()` without rebuilding SQL.

```java
SqlNode node = SqlParser.getInstance().parse(dialect,
    "INSERT INTO events(id, name) VALUES (/*id*/0, /*name*/'sample')");
JdbcBatchUpdateHandler handler = new JdbcBatchUpdateHandler(node);
handler.execute(connection, contexts);
```

The default batch path checks the node structure once before preparing any
statement. It accepts ordinary scalar bind variables, SQL text and parameter
markers. It rejects conditionals, loops, variable-length bind lists, SQL
replacement/output, includes and custom node types with an actionable error.
A SQL string constructed directly with `new SqlNode(sql)` is treated as fixed text;
use the parser for template directives.

## How a comment is read

A template stays SQL that an editor can run. A bind replaces the sample after it:

| Template | Result |
|---|---|
| `/*id*/0`, `/*id*/ 0` | Bind. `/*id;type=INT*/0` also gives the type |
| `/*id*/` with the sample on the next line, or without a sample | Ordinary comment; the SQL after it runs as written |
| `/* id */ 0`, `/* any text */ 0` | Ordinary comment |
| `/* id */0` | Error, because it looks like a bind |
| `/*id*/name`, `/*two words*/0` | Error with the line and column |
| `'/*id*/0'`, `-- /*id*/0`, `/*+ hint */` | Never read as a directive |

A sample is a string, a number, `TRUE`, `FALSE`, `NULL`, `DEFAULT`, `?`, a date or time
literal, `CURRENT_TIMESTAMP` and similar keywords, or a list in parentheses. Only the
sample is removed: `/*id*/1::int` becomes `?::int`. The SQL around it is copied as written.

To find a bind that became a comment, compare the number of binds with the template, for
example with `prepare().binds()` in `sqlapp-jdbc`.

## One value or a list

The sample decides whether a bind takes one value or a list; the number of values
never does.

| Template | Value | Result |
|---|---|---|
| `id = /*id*/0` | One value or null | `id = ?` |
| `id = /*id*/0` | Collection or array | Error, also for one element |
| `id IN /*ids*/(0)` | Collection or array | One bind for each element, in its order |
| `id IN /*ids*/(0)` | One value | `id IN (?)` |
| `id IN /*ids*/(0)` | Null or empty | Error; put the condition inside `/*if isNotEmpty(ids)*/` |

`byte[]`, `char[]`, LOB, stream and buffer values are always one value. An array is
also one value for a resolved Schema column or a bind with a type such as
`/*v;type=ARRAY*/0`.

For PostgreSQL, a type with brackets binds a `List`, `Set` or Java array as one SQL
array. An array column of a Schema table needs no type:

```sql
WHERE name = ANY(/*names;type=VARCHAR[]*/'{a,b}')
```

An empty array is valid, null is SQL NULL, and nested lists must be rectangular. The
type must match the column, because PostgreSQL does not compare `text[]` with
`varchar[]`: use `LONGVARCHAR[]` for `text[]`, and `VARBINARY[]` for `bytea[]`. In a
list bind the type describes one candidate, so `tags IN /*v;type=VARCHAR[]*/('{a}')`
takes a list of arrays. Other databases reject the brackets when the SQL is parsed;
create a `java.sql.Array` for them. This is tested with PostgreSQL 10 and 18,
openGauss 7.0, YugabyteDB 2026.1, AlloyDB Omni 16 and CockroachDB 25.4. CockroachDB itself
has no nested arrays and no `IN` for arrays.

A list becomes one `IN`, except when the dialect has a documented limit for one list:
1,000 for Oracle before 23ai, 1,499 for Firebird before 5.0, 65,535 for later
versions of both, and 30,000 for HiRDB (verified with literals and binds on 10-00 /
Type4 JDBC 10-00, 2026-12-28). HiRDB also rejects more than 30,000 parameters in one
statement; splitting a list does not remove that limit. A longer list is written as `(id IN (...) OR id IN (...))`, and
`NOT IN` with `AND`. This needs a plain column on the left side; for an expression
such as `UPPER(name)` a longer list is an error. Pass the dialect to the parser or to
the evaluation: SQL without a dialect is not divided. A statement with more binds than
its database accepts fails with the count and the limit.

## SQL text and directives

`/*#expr;mode*/` writes a value as SQL text, and `/*$expr;mode*/sample` replaces a
sample. Use them only where a bind is impossible, such as a table name or an ordering.
The mode is required.

| Mode | Use | Value |
|---|---|---|
| `identifier` | `FROM /*$table;identifier*/orders` | One name, quoted as a whole |
| `literal` | `DEFAULT /*#value;literal*/` | Text, number, boolean, date or time |
| `orderBy` | `ORDER BY /*$order;orderBy*/id, name` | Column names with optional `ASC`, `DESC` and `NULLS FIRST` or `NULLS LAST` |
| `raw` | `use app/*#suffix;raw*/` | Unchanged text; never pass input from outside |

A value that a mode does not accept is an error; nothing is removed from it. Dates and
times with a zone are not accepted by `literal`, and some databases accept fewer types.
Use a bind for them. The sample of `$` must stand on the same line.

| Directive | Meaning |
|---|---|
| `/*%values*/VALUES (…)/*end*/` | Repeats the row for each source row |
| `/*%rows target=ROOT;prefix=c.*/`, `/*%row >;columns=(A)*/` | Key conditions for rows of a Schema table |
| `/*%param x;type=INT*/` | Declares a parameter |
| `/*%in expr*/`, `/*%out expr*/` | Input and output streams |
| `/*%statement generatedKeys=true*/` | JDBC settings of the statement |

`%statement` accepts `generatedKeys`, `fetchSize`, `fetchDirection`, `resultSetType`,
`resultSetConcurrency` and `resultSetHoldability`. Write it once for each statement and
outside `/*if*/` and `/*for*/`.

## Dynamic templates

For dynamic templates, opt into evaluation of each row:

```java
SqlNode node = SqlParser.getInstance().parse(dialect,
    "UPDATE events SET name=/*name*/'sample' WHERE id=/*id*/0 "
    + "/*if scoped*/ AND tenant_id=/*tenantId*/0 /*end*/");
JdbcBatchUpdateHandler handler = new JdbcBatchUpdateHandler(node);
handler.setEvaluateSqlPerRow(true);
handler.execute(connection, contexts);
```

This path executes the pending batch whenever the SQL text changes or the batch
size is reached, preserving input order. Consecutive rows with identical SQL
share a prepared statement. With batch size 1 or less, execution already
evaluates each row individually. Neither path commits or rolls back the caller's
transaction. An error can follow earlier successful batches; the caller must
choose the transaction boundary and rollback policy.

The fixed SQL path retains displaced stream values until the pending batch has
executed, then releases values no longer referenced by its parameter template.
The final template values are released on completion or failure. SQL is still
evaluated once; stream cleanup does not require rebuilding it for each row.

`JdbcBatchIterateHander` and `StatementHolder` reuse prepared SQL and refresh
its bind values. If `reEval()` returns false (for example, an IN-list changes
length), they throw `SQLException` before binding or executing that input.
They do not flush pending batches, switch to individual updates, or change
commit boundaries to accommodate it. Fixed-shape inputs retain JDBC batching
and statement reuse. For dynamic SQL, use `JdbcBatchUpdateHandler` with
`setEvaluateSqlPerRow(true)` and manage its transaction in the caller.
After an execution failure, close the failed handler and apply the caller's
rollback policy; earlier completed batches may already have executed or committed.

`SqlRegistry` expands `/*include 'sqlId'*/` using the registry that supplied the
template. For a directly parsed template, pass the registry at evaluation:
`node.eval(context, SqlEvaluationOptions.of(dialect, registry))`. A template evaluated
without options uses the dialect it was parsed with.
Conditional templates use `/*if condition*/`, optional `-- else if condition`
lines, an optional `-- else` line, and one closing `/*end*/`. Each branch can
contain bind variables and nested conditionals. SQL may follow `-- else` on its line.
The block forms `/*else if condition*/` and `/*else*/` have the same meaning, but an SQL
editor then runs all branches. A branch counts only at the start of a line directly
inside an open `/*if*/`. A missing `/*end*/`, an `/*end*/` without an opener, an empty
condition and `elseif` are errors, also in branches that are not selected.

Inline `else` SQL is parsed as part of that branch, so bind comments and nested
directives are evaluated once. Loop contexts may use immutable maps such as
`Map.of(...)`; the loop works on a separate mutable copy. Array binds inside
loops are created independently for each iteration, including when their sizes
differ.

For `JdbcQueryHandler`, an include may contain the reserved `_row` and `_offset`
binds for native paging. Explicit limit/offset values are supplied before
evaluation, and the expanded binds determine whether client-side paging is
needed. Native paging is not applied again on the client. Plain SQL nodes such
as `new SqlNode("SELECT 1")` have empty parameter metadata and can also be queried.
Statement creation and binding failures release partially created statements;
the original execution error is propagated.

Native paging is detected from evaluated parameter usage, including bind values and
literal substitutions in nested includes. A paging clause in an unselected
branch does not disable client-side limit/offset. A parameter declaration such
as `/*%param _row;type=INT*/` alone does not indicate that SQL uses native paging. `SqlParameterCollection`
records this information through `registerEvaluatedParameter` and
`hasEvaluatedParameter`; custom nodes that emit paging literals can record the
reserved name in the same way. Clones have independent SQL-fragment and
evaluated-parameter metadata.

The context-based `createStatement` and scrollable-statement extension points
remain active. SQL is evaluated by the selected factory after that hook has
adjusted the context; a legacy factory that evaluates SQL itself also runs once.
Default factories select the actual statement type from the evaluated SQL usage,
so a context entry point does not force an unnecessary scrollable statement for
native paging. Explicit paging values are temporarily available during creation;
unused temporary values are restored before row callbacks. Row callbacks can
execute another query through the same handler without retaining a creation scope. The handler's
fetch statistics accumulate successfully handled rows across executions,
including client-side limited queries. This does not make the handler's mutable
statistics or caller contexts safe for concurrent use.

Loop-local variables shadow exact names while other lookups delegate to the
input Map, retaining custom lookup such as `CaseInsensitiveGetMap` without
modifying that input. Removal, clear and view-based updates affect only the loop
scope, including removal of names inherited from the input Map.

`SqlParameterCollection.merge()` accumulates the physical bind count, including
grouped holders, so a merged fixed SQL collection can refresh its values with
`reEval()`. Self-merge duplicates its SQL and bindings without modifying the list
while iterating it.

`CallableJdbcHandler` binds INOUT parameters and registers them as outputs.
OUT and INOUT parameters require an explicit data type. A generated-key handler
passed to a `JdbcHandler` constructor remains active for ordinary `execute`
calls; an explicit handler argument replaces it.

`SqlParameterCollection.clone()` copies the SQL buffer, holder lists and bind
parameter objects. Schema objects, parameter values and stream resources remain
shared references; cloning does not duplicate streams or transfer their ownership.
