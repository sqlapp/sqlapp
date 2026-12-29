# Two-way SQL before 1.0

[Development index](README.md) · [Design principles](design-principles.md)

Status: implemented, phases 1 to 7 (2026-12-27). This page records the rules and their
reasons. "Today", "current" and the phases describe the work and the code before it; for
use, read [JDBC SQL templates](../data/jdbc-sql.md) and [upgrading](../upgrading.md).

## Goal and decisions

Templates stay ordinary SQL that runs in an SQL editor. A misspelled directive
must fail or stay a harmless comment; it must never run with a different meaning.
Parsing becomes one linear pass.

There are no external users yet, so migration cost covers only this repository.
Replace old forms without aliases or deprecation. Agreed decisions:

- Keep `/*name*/sample`, `/*if*/`, `/*for*/`, `/*end*/`, `/*include*/`, `-- else` and MVEL.
- Do not add a bind marker such as `/*:id*/0`. It moves the silent failure to a
  forgotten marker instead of removing it.
- New directive families use `/*%name*/` only.
- A bind only inserts values. Caller settings never change an operator.
- Text output always names its mode.
- Replace the parser instead of repairing its regular expressions.

## Problems to fix

Reproduced on 2026-12-27 before the change. All rows are fixed:

| Input | Current result |
|---|---|
| `/*if f*/ AND x=1 /*end*/AND y=2` | ` AND x=1 ? y=2`: `end` becomes a bind and `AND` disappears |
| `/*if(f)*/+1` | `if(f)` is evaluated as a bind expression and fails |
| `'/*a*/1'` and `-- /*a*/1` | Rewritten inside the literal and the comment |
| `/*x*/'O''Brien'` | `?'Brien'` |
| `/*x*/1;`, `/*x*/1+2`, `/*x*/1::int` | `;`, `+2` and `::int` are lost |
| `IN /*ids*/('a)b','c')` | `IN (?,?)b','c')` |
| `domain /*ids*/(1,2)` | `doma IN (?,?)` |
| `c NOT IN /*ids*/(0)` with 1,001 values | `( NOT IN (…) OR NOT IN (…) )` |
| `IN /*x*/(0)` with one `byte[]` | One bind for each byte |
| `/*id*/ 0`, `/* id */0` | Runs with the sample value, without an error |
| `/*else*/`, `-- elseif` | Not recognized as a branch, without an error |
| `/*$x*/z` with `a; DROP TABLE t` | `;` is removed silently and the rest is output |
| `/*query(fetchSzie=10)*/` | The unknown key is ignored |

## Lexical rules

Scan the text once, in order. Distinguish whitespace, words, numbers, symbols,
string literals, quoted identifiers, line comments and block comments, with their
source offsets.

- Never look for directives inside literals, quoted identifiers or line comments.
  The only exception is a [line branch](#control-flow).
- Hints (`/*+`), executable comments (`/*!`, `/*M!`, `/*T!`) and `/**` are opaque SQL.
- Lexical settings are a small immutable value from the dialect: backslash
  escapes, dollar quotes, alternative quotes, bracket and backtick identifiers,
  hash comments and nested block comments. Without a dialect use standard SQL.
- Keep these settings separate from `CountSqlSyntax`. Many dialects return
  `null` for that and still need lexical settings.
- An unevaluated template may have unbalanced SQL parentheses, because branches can
  hold alternative fragments. Only a parenthesized sample must balance.

Classify each block comment in this order: opaque comment; reserved word;
`%` directive; `#` or `$` output, including Transform references; bind; ordinary
comment. Reserved words are `if`, `else`, `elseif`, `for`, `end` and `include`,
ASCII case-insensitive, and need a word boundary: `ifEnabled` is a variable.
A malformed reserved or `%` directive is an error, never a bind or a comment.

Copy untouched SQL exactly. Removing a directive must not join two tokens; insert
one space only when it would. Keep line endings, so that a line comment never
swallows the SQL after it.

## Binds

| Form | Meaning |
|---|---|
| `/*expr*/sample`, `/*expr*/ sample` | Bind. The sample is on the same line. |
| `/*expr*/` without a sample on the same line | Ordinary comment |
| `/* text */ …`, `/* two words */0` | Ordinary comment |
| `/* name */0` | Error: one variable name directly before a sample. Suggest `/*name*/0`, or `/* name */ 0` for a comment. |
| `/*fix this*/0`, body is not valid MVEL | Error. Suggest a space after `/*` for a comment. |
| `/*name*/token` with an unsupported token directly after it | Error naming the supported samples |

The last error applies only when the body is a single variable name. It does not
apply before whitespace, another comment, end of text, or `,` `;` `)` `]` `}`.
Bundled SQL has notes such as `/*date*/` followed by a line break; they stay comments.

The expression is MVEL and may contain spaces. Options follow as `;key=value`:
`type` and `direction`. Split options only outside MVEL strings and brackets. An
unknown, duplicate or invalid option is an error, for every directive.

### Samples

A sample is exactly one of:

- a string literal with its prefix and dialect escapes;
- a number, with sign and exponent;
- `TRUE`, `FALSE`, `NULL`, `DEFAULT` or `?`;
- a typed date, time, timestamp or interval literal, including the forms in
  `BindVariableNodeFactoryTest` and `NodeReviewFix2Test`;
- `CURRENT_DATE`, `CURRENT_TIME`, `CURRENT_TIMESTAMP`, `LOCALTIME` or
  `LOCALTIMESTAMP`, optionally with `()` or a precision;
- the exact text of a default value literal of the dialect
  (`DbDataType.getDefaultValueLiteral()`), because generated INSERT and MERGE
  statements use it as the sample, for example `SYSDATETIME()`;
- a balanced parenthesized list, for a list bind.

Stop at the end of the sample. The SQL that follows, such as `;`, `+2` or `::int`,
stays. The sample is removed and never evaluated: `/*t*/CURRENT_TIMESTAMP` binds the
supplied value, not the database clock.

### Values

The sample form decides between one value and a list. The number of values never does.

| Template | Supplied value | Result |
|---|---|---|
| `col = /*x*/0` | Scalar or null | `col = ?` |
| `col = /*x*/0` | Collection or array, even with one element | Error suggesting `IN /*x*/(0)`, unless the target is a resolved Schema column or a declared non-scalar type, such as `ARRAY` or `VECTOR` |
| `col IN /*xs*/(0)` | Collection or array | One bind for each element, in iteration order |
| `col IN /*xs*/(0)` | Non-null scalar | `col IN (?)`; metadata readers rely on this |
| `col IN /*xs*/(0)` | Null or empty | Error, for every context type |

- `byte[]`, `Byte[]`, `char[]`, `ByteBuffer`, `Blob`, `Clob`, `InputStream` and
  `Reader` are always one scalar, also as list elements.
- Never sort or remove duplicates. Null elements stay binds.
- Null elements in `NOT IN` keep SQL semantics.

### SQL arrays

A Java array, `List` or `Set` is one SQL array value when the target is known to be an
array: the value is a `java.sql.Array`, the resolved Schema column is an array
column, or the bind declares an element type with brackets:

```sql
WHERE name = ANY(/*names;type=VARCHAR[]*/'{a,b}')
```

Do not infer an array from surrounding SQL. An empty array is valid. In a list bind
the type describes one candidate and the outermost level is the candidate list.
Convert in the dialect's type handling, starting with PostgreSQL; a dialect
without support fails when the SQL is parsed. A declaration with brackets wins over a
resolved column that is no array. MySQL `SET` columns are strings, not arrays: a Java
`Set` is not converted for them.

### Splitting long lists

A list becomes one `IN`, however long it is. Only a dialect whose database documents a
maximum number of elements for one list overrides `Dialect.getMaxInListSize()`; the
default is no limit. SQL evaluated without a dialect is never split.

| Dialect | Elements of one list |
|---|---|
| Oracle before 23ai | 1,000 |
| Oracle 23ai and later | 65,535 |
| Firebird before 5.0 | 1,499 |
| Firebird 5.0 and later | 65,535 |
| HiRDB | 30,000 (verified on Version 10-00 / Type4 JDBC 10-00, 2026-12-28; statement parameters also limited to 30,000) |

Beyond the limit, repeat the predicate: join `IN` with `OR` and `NOT IN` with `AND`,
in parentheses.

This is the only place that recognizes the expression before a bind. Accept a plain
or quoted, optionally qualified, column followed by the exact words `IN` or
`NOT IN`. For any other left side, a list beyond the limit fails with guidance,
because repeating an expression can change its cost or its result.

Splitting does not reduce the number of binds. A statement with more binds than
`Dialect.getMaxStatementParameterCount()` fails with the count and the limit.

### Operator overrides are removed

Remove the operator map of `ParametersContext` and the operator arguments of
`ParametersContextBuilder`. Production callers pass only `IN`, and bundled binds
already use it. First confirm that no caller supplies several values to a bundled bind
written with `=`. Write other comparisons with `/*if*/` or in the value, as in
`LIKE /*name + '%'*/''`.

## Control flow

```sql
/*if status != null*/
  AND status = /*status*/'A'
-- else if archived
  AND archived = 1
-- else
  AND archived = 0
/*end*/
```

- `/*if cond*/`, `/*if(cond)*/`, `/*for name : expr*/` and `/*for(name : expr)*/`
  need no whitespace after the comment.
- `/*else if cond*/` and `/*else*/` are the block forms of the line branches. An SQL
  editor runs both bodies; recommend the line form where that matters.
- `-- else` and `-- else if cond` count only at the start of a line, after
  indentation, directly inside an open `if`. Elsewhere they are ordinary comments.
- Text after `-- else` on the same line is SQL of the branch and is scanned normally.
  After `-- else if` the whole rest of the line is the condition.
- `elseif` is an error that suggests `else if`, also as `-- elseif` in branch position.
- Errors: a block branch or `end` without an opener; a missing `end`; a branch in a
  `for`; `else if` or `else` after `else`; an empty condition. Report the
  position of the directive and of its opener. Check branches that are not executed.
- `/*include 'id'*/` keeps its meaning, including the check for circular includes.

## Text output

`/*#expr;mode*/` writes a value as SQL text. `/*$expr;mode*/sample` does the same and
replaces a sample. Exactly one mode is required; a missing mode is an error that
lists them.

| Mode | Value | Sample of `$` |
|---|---|---|
| `identifier` | One identifier, quoted as a whole by the dialect | One identifier, stopping before a dot |
| `literal` | One SQL literal by value type | One literal |
| `orderBy` | A checked ordering list | The complete ordering list on the line |
| `raw` | Unchanged text, for trusted structure only | One bind sample or one dotted path |

- Reject a value that a mode does not allow. Never remove characters from it.
- Only `orderBy` reads across a comma, so `SELECT /*$c;identifier*/a, b` keeps `b`.
- `$` without a sample on the same line is an error.
- Write a qualified name part by part: `/*$s;identifier*/s./*$t;identifier*/t`.
- `identifier` keeps case, so callers pass the stored spelling. Without a dialect it
  uses standard double quotes, as today.

| Value | `identifier` | `literal` | `orderBy` | `raw` |
|---|---|---|---|---|
| Null | Error | `NULL` | Error | Error |
| Empty string | Error | `''` | Error | Nothing |

`literal` uses the dialect's existing SQL generation: escaped strings; integers,
decimals and finite floating-point numbers; booleans in the dialect's spelling,
or the standard keywords without a dialect; date and time values where the dialect has
a literal form. Every other value, including NaN, infinity, binary data and
collections, is an error that suggests a bind. Never fall back to `toString()`.
The date and time text of the dialect is used only when it is quoted and still holds the
whole value; values with a zone are always an error, because several dialects drop it.

`orderBy` accepts a comma-separated list of plain or quoted identifier paths, each
with optional `ASC` or `DESC` and optional `NULLS FIRST` or `NULLS LAST`. It rejects
expressions, function calls, numbers, wildcards, comments and separators.
`AbstractSelectForAppFactory` generates
`ORDER BY /*$_orderBy;orderBy*/"colA","colB"`.

Remove `length` and `sqlKeywordCheck`. The six Oracle resources with `length=3` become
for example `/*$dbaOrAll + '_SYNONYMS';identifier*/ALL_SYNONYMS`.

`/*$ref*/` and `/*$source*/`, also with a name in parentheses, belong to Transform and
take no mode. Transform resolves them before parsing. If one reaches `SqlParser`, fail
at parse time with its position. `$reference` is an ordinary expression.

## `%` directives

An unknown name is an error. The set is fixed in core; do not add a plugin mechanism.
Options may follow in any order; unknown keys are errors.

| Now | New form | Notes |
|---|---|---|
| `/*%count*/` | Unchanged | Kept in the evaluated SQL for `CountSqlConverter` |
| `/*@name=x;type=int@*/` | `/*%param x;type=INT*/` | Declaration only; writes no SQL and does not count as use |
| `/*@in expr*/`, `/*@out expr*/` | `/*%in expr*/`, `/*%out expr*/` | Same evaluation |
| `/*VALUES*/VALUES … /*END*/` | `/*%values*/VALUES … /*end*/` | Block; the word `VALUES` must follow, after optional whitespace |
| `/*ROWS=(target=ROOT;prefix=c.)*/` | `/*%rows target=ROOT;prefix=c.*/` | Options: `target`, `keyType`, `prefix`, `columns`, `mapping` |
| `/*ROW>(columns=(A))*/` | `/*%row >;columns=(A)*/` | Operator first (`=` `<` `<=` `>` `>=`), then `target`, `keyType`, `prefix`, `columns` |
| `/*query(generatedKey=RETURN_GENERATED_KEYS,fetchSize=10)*/` | `/*%statement generatedKeys=true;fetchSize=10*/` | Execution settings; see below |

`columns=(A,B)` and `mapping=(A->B,C->D)` keep their value syntax.

`/*%statement …*/` sets JDBC execution settings for the statement that contains it and
writes no SQL. It stays in the template because SQL in configuration files, such as
`insertSql` of the test data generator, has no caller that could pass them, and one
`insertSql` can hold several statements with different settings:

```sql
/*%statement generatedKeys=true*/
INSERT INTO orders (name) VALUES (/*name*/'x');
INSERT INTO order_lines (order_id) VALUES (/*ID*/0);
```

- Options: `generatedKeys` (`true` or `false`), `fetchSize`, `fetchDirection`,
  `resultSetType`, `resultSetConcurrency` and `resultSetHoldability`. Unknown keys and
  invalid values are errors at parse time.
- Allow it once for each statement and not inside `if`, `for` or `%values`.
- It may stand before the first word of the statement. Splitting a script must keep it
  with the statement that follows. Today a leading `/*query(…)*/` is split off as a
  comment and lost without an error.
- Callers that already set these values on `SqlParameterCollection` keep doing so. Do not
  add a second options type.
- Generated keys must reach the later statements of the same `insertSql`. Today
  `GenerateDataInsertCommand` writes them to the source row after the values were copied
  to a `ParametersContext`, so the next statement does not see them. Use a batch size of
  one for dialects without `supportsBatchExecuteGeneratedKeys()`, and fail when the number
  of returned keys differs from the number of rows.

## Implementation

### Measured cost

One developer machine, 705 bundled SQL files, 595,175 characters, 2026-12-27. Use the
ratios, not the absolute times.

| Work | Time |
|---|---|
| Parse all, first run in a new JVM | 546 ms |
| Parse all, warm | 160 ms |
| `CountSqlConverter.Lexer` over the same text, warm | 6.9 ms |
| Evaluate all with an empty context, warm | 4.6 ms |

Each of 17 factories scans the whole text with regular expressions. None dominates, so
tuning one does not help. Resource readers, `CachedSqlRegistry` and `sqlapp-jdbc` already
cache parsed templates; the cost remains on first use and for SQL generated for each
object. Make parsing cheap; do not add another cache.

### Scanner

- One forward pass with a character switch, without regular expressions. Report kind,
  start and end. Create no string for each token; compare keywords in place.
- Stay linear for every input, including unterminated quotes and comments, and long text
  without whitespace.
- `CountSqlConverter` uses the same scanner and keeps its own parenthesis and query
  checks. `SqlTokenizer` keeps splitting scripts; only the handling of a
  leading `/*%statement …*/` changes, in phase 5.

### Parser and nodes

- Build the tree directly with a block stack. Remove the node factories, the
  position-keyed `TreeMap` and the pass that fills gaps. Merge adjacent static SQL.
- Text without `/*` and `--` becomes one static node at once.
- Compute line and column only for an error. Keep the positions that existing tests
  check.
- Parsed templates are immutable and thread-safe. Pass dialect, include registry and
  evaluation state in, instead of setting them on nodes. This removes cloning.
- Reduce `Node` to source range, evaluation and declared parameters. Move table, row and
  column lookup and `reEval` elsewhere. Each node states whether its SQL shape is fixed,
  replacing `instanceof` checks.
- Each node declares its parameters. Report root variable names, exclude loop variables,
  and mark what cannot be determined as unknown instead of leaving it out.
- `SqlQuery` in `sqlapp-jdbc` builds a literal node by hand; give it a factory method.
  No class outside `sqlapp-core` extends a node.
- Keep MVEL and its cache. Do not optimize evaluation.

### Performance target

At least ten times faster warm parsing of the bundled files, linear growth for generated
templates of 100, 1,000 and 4,000 conditions, and no slower evaluation. Measure old and
new in one JVM run, and report first-run time too. Do not assert timings in unit tests.

## Phases

Finish each phase, with its tests passing, before the next one. Each is one reviewable
change.

### 1. Tests of current behavior

- Add regression tests for behavior to keep, comparing SQL text and ordered bind values.
- Add tests with the corrected result for each row of [Problems to fix](#problems-to-fix).
  Disable them with the phase that fixes them as the reason. Never assert a known defect
  as the expected result.
- Add a test that evaluates every bundled SQL resource with fixed contexts, and list the
  resources that need fixtures.

Done when: the module tests pass and production code is unchanged.

### 2. Scanner

- Add the scanner and lexical settings. Define the settings for every dialect family from
  its existing `CountSqlSyntax` or `SqlSplitter`; do not guess vendor syntax.
- Move `CountSqlConverter` onto it.

Done when: `CountSqlConverterTest` and the count tests of the dialects pass unchanged.

### 3. Parser and nodes

- Replace the parser and remove the node factories. Implement the lexical, bind sample
  and control flow rules. Read the old spelling of output, `VALUES`, `ROWS`, `ROW`, `@`
  and `query` directives until phase 5.
- Compare old and new results for all bundled and generated SQL before deleting the old
  parser. Explain each difference by a rule in this document. Do not ship both.

Done when: the performance target is met and the tests for these rules are enabled.

### 3b. Immutable nodes

- Make parsed templates immutable and thread-safe without cloning: pass `Dialect`,
  include registry and evaluation state into evaluation instead of mutating them on
  nodes, and remove node cloning. The root keeps the dialect it was parsed with, and the
  registry that supplied it, as immutable defaults; options given at evaluation win.
- Reduce `Node` to source range, evaluation and declared parameters; move table, row and
  column lookup and `reEval` elsewhere.
- Mark parameters that cannot be determined statically as unknown instead of omitting
  them.

Done when: parsed templates are evaluated without mutating or cloning nodes, `Node` is
reduced as above, and unknown parameters are reported explicitly.

### 4. Values

- Apply the value rules, list limits of the dialects, the limit of binds for each
  statement, and binary scalars; remove sorting.
- Remove operator overrides.
- Nine bundled list binds are not inside a condition on the same variable, among them
  `typeById.sql` and `materializedViewDefinitions10g.sql`. For each, prove with a test that callers
  never pass an empty value, or choose a guard that keeps the filter. A guard that would
  turn a filtered query into an unrestricted one is wrong.

### 5. Output modes and `%` directives

- Apply the output modes and the `%` forms. Migrate every generator, resource and test in
  the same change, and make the old spellings errors.
- Replace `/*query(…)*/` with `/*%statement …*/`, keep it with its statement when a script
  is split, and pass generated keys to later statements. Test this through
  `GenerateDataInsertCommand` with a parent and a child INSERT.
- Remove `disarmLineComments` from `MigrationModelReferences` once tests show that the
  parser no longer reads line comments.

### 6. SQL arrays

- Add `type=VARCHAR[]` and PostgreSQL conversion, with unit tests for `Set`, `List`, Java
  arrays, empty and nested values. `PostgresArrayBindDockerTest` passes on PostgreSQL
  10 and 18; the databases derived from PostgreSQL are not tested.

### 7. Documentation

- Update the public guides, the `sqlapp-jdbc` skill, their Japanese counterparts and
  [upgrading](../upgrading.md). The skill currently says that `/*id*/ 0` is a comment.
- Record the lasting decisions in [design principles](design-principles.md).

## Working rules for the implementer

- Read the root `AGENTS.md`, `sqlapp-core/AGENTS.md` and
  [design principles](design-principles.md) first.
- If this document is unclear or contradicts the code, stop and ask. Do not choose a
  different rule silently, and do not weaken or delete a test to make it pass.
- Other people work in the same checkout. Leave unrelated uncommitted changes alone, and do
  not commit or push unless the maintainer asks.
- Keep the line endings of each file. Add no dependency and access no external database.
- Run the changed tests first, then the module, then dependents:

```shell
./gradlew :sqlapp-core:test --tests "dev.sqlapp.jdbc.sql.*"
./gradlew :sqlapp-core:test
./gradlew :sqlapp-jdbc:test :sqlapp-command:test
```

- From phase 2 on, also run the tests of every changed dialect module. Phases 3 to 5 affect
  all of them.
- After each phase report the changed files, incompatible changes, commands run with their
  results, tests not run and open questions.

## Main sources

- [SqlParser](../../sqlapp-core/src/main/java/dev/sqlapp/jdbc/sql/SqlParser.java)
- [Node](../../sqlapp-core/src/main/java/dev/sqlapp/jdbc/sql/node/Node.java)
- [CountSqlConverter](../../sqlapp-core/src/main/java/dev/sqlapp/jdbc/sql/count/CountSqlConverter.java)
- [BindVariableArrayNode](../../sqlapp-core/src/main/java/dev/sqlapp/jdbc/sql/node/BindVariableArrayNode.java)
- [ParametersContextBuilder](../../sqlapp-core/src/main/java/dev/sqlapp/data/parameter/ParametersContextBuilder.java)
- [MigrationModelReferences](../../sqlapp-core/src/main/java/dev/sqlapp/data/schemas/migration/MigrationModelReferences.java)
- [JDBC SQL templates](../data/jdbc-sql.md)
- [sqlapp-jdbc guide](../data/sqlapp-jdbc.md)
