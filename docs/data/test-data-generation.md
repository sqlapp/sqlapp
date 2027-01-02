# Generate relational test data from an Excel template

[Data processing](README.md)

Use sqlapp to prepare repeatable development, integration-test, and load-test
datasets. Generate an Excel configuration workbook from database metadata,
edit the generation rules, and load rows through JDBC batches. The workbook
contains rules and lookup definitions, so you can describe a million-row dataset
without entering a million rows in Excel.

The two steps are separate: `GenerateDataConfigTask` reads database metadata and
writes templates; `GenerateDataTask` reads those templates and inserts data.
They use the shared Schema model for columns, keys, and SQL generation.

## Generate a template, edit it, then load

After applying the plugin and declaring the JDBC driver and matching dialect
as described in the [Gradle quick start](../gradle-plugin/getting-started.md),
register these tasks in `build.gradle`. The properties file must describe your
disposable development/test database using the documented DataSource format.

```groovy
tasks.register('generateDataConfig', dev.sqlapp.gradle.plugins.GenerateDataConfigTask) {
    dataSource {
        properties 'test-datasource.properties'
    }
    outputDirectory = file('src/main/generator')
    fileType = 'EXCEL'
    sqlType = 'INSERT'
    onlyCurrentSchema = true
}

tasks.register('generateData', dev.sqlapp.gradle.plugins.GenerateDataTask) {
    dataSource {
        properties 'test-datasource.properties'
    }
    directory = file('src/main/generator')
    includes.add('**/*.xlsx')
    onlyCurrentSchema = true
    dmlBatchSize = 1000
}
```

Run template generation first:

```shell
./gradlew generateDataConfig
```

Edit the generated workbooks, review the selected tables and rules, then run:

```shell
./gradlew generateData
```

On Windows, use `.\gradlew.bat`. These task names are registered by this example;
they are not fixed tasks automatically supplied by the plugin. Keep the steps
separate so a load does not regenerate and overwrite your edited templates.
The example assumes the target tables already exist. Template generation reads
the configured database; loading inserts into it and runs configured SQL hooks.

When a template already exists, `overwriteMode` on `GenerateDataConfigTask`
decides what happens: `OVERWRITE` (default) replaces it, `SKIP` keeps your edited
template and only creates missing ones, `BACKUP` copies it to
`<name>.<timestamp>.bak` before replacing it, and `FAIL` stops with an error.
Templates are named after the table; when several selected schemas contain a
table with the same name, they are named `<schema>.<table>` and their SQL is
qualified with the schema name. `includeTables` and the other filters select the tables of a
database and of a Schema XML `targetFile`.

## What the workbook can express

Each generated Excel workbook has four sheets. Labels and comments can be
localized; the property names below identify the configuration fields.

| Sheet | Common edits | When useful |
|---|---|---|
| `Table` | `dataSourceExpression`, `startValueSql`, `columnMappingExpression` | Control how many values to generate for each starting row and map source values |
| `Column` | `minValue`, `maxValue`, `nextValue`, `formatExpression`, candidate `values` | Set numeric/date bounds, sequences, categories, and formatted identifiers |
| `Query` | `selectSql`, column mapping, selection strategy, offset and limit | Pick valid reference values or related column combinations from database rows |
| `File` | Data-source expression, mapping, and selection strategy | Reuse external lookup data in generation |

The template also exposes initial/final count SQL, initialization SQL, INSERT
SQL, and finalization SQL. Keep the generated SQL for the common case and edit
these advanced fields when the dataset requires it.

For example, an order dataset can reuse actual test-customer and product keys
through lookup groups, cycle a small list of statuses, generate quantities, and
format business codes. Columns in a lookup group can draw related values from
the same lookup record. Generated defaults consider foreign keys; review them
against your database constraints and intended distribution before loading.

`nextValue` and `formatExpression` are MVEL expressions evaluated by sqlapp,
not Excel formulas. Generation context includes `_index`, `_row_number`,
`_previous`, `_min`, and `_max`; formatting additionally uses `_value`.
Candidate lists cycle by index; lookup groups provide their own selection
strategies. If a column has a lookup group or candidate values, those take
precedence over its `nextValue` expression. Initial values from `startValueSql`
also affect the first generated row.

Start by editing row counts and a few columns. SQL/file lookups, mapping
expressions, custom evaluator functions, and custom INSERT SQL can be introduced
as the dataset becomes more specific. The companion example project demonstrates
custom function imports and conversion of generator configurations between
Excel and YAML; see the [example project guide](../gradle-plugin/example-project.md).

For names, postal addresses, email addresses and similar values, add the optional
`sqlapp-testdata` JAR and see [realistic test data](realistic-test-data.md).

## Plan a million-row dataset

In the `Table` sheet, `dataSourceExpression` can use the generated template's
`iterator(n)` pattern. For example, `iterator(1000000)` requests one million
iterations **per starting row** returned by `startValueSql`. One starting row
therefore gives one million generated rows; multiple starting rows multiply
the result. For parent/child data, inspect the generated starting query rather
than assuming the expression is the final table row count.

This supports configurations targeting millions of rows, while the actual
throughput depends on the JDBC driver, database, indexes, constraints, row width,
lookup data, and generation expressions. No million-row timing or throughput
benchmark was executed for this guide.

The INSERT path uses JDBC `addBatch` and `executeBatch` with the configured
`dmlBatchSize`. Batch size controls how many statements are submitted together;
it is independent of the number of rows described by the template. The example's
1,000 is a starting point for measurement, not a universal optimum.

`batchesPerCommit` is an optional execution control for commit boundaries: the
number of JDBC batch executions between commits, so each commit covers up to
`dmlBatchSize` x `batchesPerCommit` rows. Review it together with the selected generation
path and database transaction behavior before enabling intermediate commits.
Previously committed work may remain after a later failure. This generator does
not provide the bulk migration workflow's checkpoints or verification reports.

`GenerateDataInsertCommand.getLoadResult()` returns what the last run did with each
table, also after a failure: `COMPLETED`, `FAILED` or `NOT_STARTED`, and the number of
committed rows, or null when the command does not know it. Changes that custom SQL makes
to other tables are not included. `plan()` checks the templates against the database and
counts the rows without inserting them. [sqlapp Desktop](../../sqlapp-swing/README.md#test-data)
shows both.

`insertMethod` selects how rows are written. `JDBC_BATCH` (default) uses JDBC
batches with `insertSql`. `AUTO` uses the database bulk insert (PostgreSQL COPY,
MySQL LOAD DATA, SQL Server bulk copy) when it can write the same rows as the
default INSERT and falls back to JDBC batches otherwise; `NATIVE` requires it.
The bulk insert is not used for a customized `insertSql`, for tables with an
identity column, or for tables whose default INSERT skips existing rows (unique
keys). It writes a table in one pass, so `batchesPerCommit` does not apply.

One `insertSql` can insert a parent and its children. `/*%statement generatedKeys=true*/`
passes the generated key of a statement to the later ones, under its column name:

```sql
/*%statement generatedKeys=true*/
INSERT INTO orders (name) VALUES (/*NAME*/'x');
INSERT INTO order_lines (order_id) VALUES (/*ID*/0);
```

Separate the statements as scripts of the database do: with `GO` for SQL Server and SAP
ASE. The run fails if no later statement can use the keys, or if the database does not
return one key for each row. Such rows are inserted one by one for databases that do not
return the keys of a JDBC batch.

This is tested on PostgreSQL 18, MySQL 8.4, MariaDB 11.8, SQL Server 2022, Oracle 23,
Db2 12.1, Firebird 5, Informix 14.10, SAP ASE, TiDB 8.5, OceanBase 4.3, openGauss 7.0,
CockroachDB 25.4, YugabyteDB 2026.1, AlloyDB Omni 16 and the Spanner emulator.

The JDBC drivers of SAP HANA and Vertica return no generated keys, so `generatedKeys=true`
fails there. Leave it out, set `dmlBatchSize` to 1, and write `CURRENT_IDENTITY_VALUE()` on
SAP HANA, or `CURRVAL` of the sequence of the column on Vertica, in the later statement.

HiRDB 10-00 with Type4 JDBC 10-00 was verified on 2026-12-28. Its driver rejects
`RETURN_GENERATED_KEYS`; `generatedKeys=true` now fails with the unsupported-key
message before inserting. Ordinary generation works with the default fetch size:
the JDBC hint is capped at the driver's maximum of 4096. `onlyCurrentSchema`
reads the server's canonical schema name, including after a lowercase login.
No additional fetch-size or schema-selection settings are required, and no
server settings need changing.

Complete CSV, TSV and JSONL generation and three-level Tree JSONL generation
were also verified against that server with live query lookups, using the
default fetch size and `onlyCurrentSchema`. Each run checked five parents,
ten children and ten grandchildren, their references, and Japanese text with
commas, quotes, tabs and newlines after reading the output back. Tree JSONL was
checked with both omitted and explicit foreign-key columns.
Delimited output converts generated values with the Schema column converter
before formatting: integer columns accept expressions returning `Long`, while
out-of-range values fail without publishing a partial file.

HiRDB has no documented sequence-current-value expression. The tested
`CURRENT VALUE FOR`, `PREVIOUS VALUE FOR` and sequence-qualified `CURRVAL` forms
are rejected. Instead, set `dmlBatchSize` to 1 and find the inserted parent by an
application key protected by a unique constraint or unique index. For example,
with a unique, non-null parent name and a new name for every generated row:

```sql
INSERT INTO orders (id, name) VALUES (NEXT VALUE FOR order_seq, /*NAME*/'x');
INSERT INTO order_lines (order_id, name)
SELECT id, name FROM orders WHERE name = /*NAME*/'x';
```

Five children were verified by joining both their parent IDs and names, with a
pre-existing seed parent so generated row numbers could not stand in for keys.
Do not replace the unique lookup with a maximum ID: another session may insert
a different parent. Names already present must fail the unique constraint.

MySQL Connector/J keeps all rows of `startValueSql` in memory. For a very large result,
add `useCursorFetch=true` to the JDBC URL. Vertica and Spanner cannot keep these rows open
across a commit, so do not set `batchesPerCommit` there.

Lookup query/file results are cached in memory, so JDBC batching does not imply
constant total memory use. Keep lookup datasets appropriately sized and measure
heap use as well as insertion time when increasing the generated volume.

## Check the result before scaling up

1. Generate a small dataset first and confirm counts, unique keys, and foreign keys.
2. Inspect representative values, nulls, ranges, and category distributions.
3. Increase the iteration count and measure runtime, heap, transaction logs,
   and database storage with the actual driver and constraints.
4. Plan cleanup or recreation of the test database before rerunning inserts;
   rerunning the same template is not an idempotent merge.

Save reviewed generation rules with the test scenario. Random selection and
custom functions can change exact values between runs; use deterministic rules
when exact repeatability is required.

For existing row transfers with resumability and verification, use
[bulk migration](../migration/README.md). For importing already prepared data
files, use the [data import/export tasks](../gradle-plugin/custom-tasks-and-migrations.md).
For YAML fields, MVEL context variables and built-in helper functions, see the
[generator YAML and MVEL reference](generator-reference.md).
