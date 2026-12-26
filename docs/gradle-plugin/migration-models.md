# Migration model Gradle task

[Documentation index](../README.md) · [Gradle plugin](README.md)

A migration model is one `SELECT` statement that defines a table or view.
Models reference each other by name, sqlapp works out the build order, and the
whole set is built inside one database engine. **DuckDB** supports transactional
builds and reading CSV/Parquet files in place. **ClickHouse 24.8+** supports
VIEW/TABLE/INCREMENTAL models with independent publication of each model; see
[ClickHouse models](#clickhouse-models). **PostgreSQL 10+** supports transactional
builds; see [PostgreSQL models](#postgresql-models). Model SQL uses the selected
engine's syntax.

**SQL Server 2016+** supports transactional VIEW/TABLE/INCREMENTAL builds, with
rowstore by default and optional columnstore; see [SQL Server models](#sql-server-models).

## Staged Migration {#staged-migration}

Schema Modernization with Staged Migration moves data from an existing schema
to a new one through a work database, in three stages:

1. **Load**: copy or expose the source (legacy) data in the work database.
2. **Transform**: build the new schema's tables from it with migration models,
   and check them with unit and data tests.
3. **Publish**: load the tested tables into the target with the existing
   transfer or bulk-migration tasks.

```mermaid
flowchart LR
    S[("Source schema<br/>(legacy)")]
    subgraph W["Work database"]
        R["Loaded source tables"] -->|"Transform:<br/>models, unit and data tests"| N["New schema tables"]
    end
    T[("Target schema<br/>(new)")]
    S -->|Load| R
    N -->|Publish| T
```

Transform is the stage this page describes; it can also run on its own.
[`runMigrationPipeline`](#one-job-runmigrationpipeline) runs all three stages as
one job, and [End-to-end with the transfer task](#end-to-end-with-the-transfer-task)
shows the same flow as separate tasks.

## `executeMigrationModels`

```groovy
dependencies {
    runtimeOnly 'dev.sqlapp:sqlapp-core-duckdb:<sqlapp-version>'
    runtimeOnly 'org.duckdb:duckdb_jdbc:<duckdb-version>'
}

executeMigrationModels {
    configurationFile = file('migration/models.yaml')
    dataSource { jdbcUrl = 'jdbc:duckdb:build/migration/work.duckdb' }
}
```

In a build without the Java plugin, supply these through an explicit
configuration as described in [Getting started](getting-started.md).

The task runs the unit tests first, builds the models only when every test
passes, and then runs the [data tests](#data-tests) of the built models.

| Property | Type | Required | Convention | Description |
|---|---|---:|---|---|
| `configurationFile` | `RegularFileProperty` | yes | — | Model YAML |
| `dataSource` | data source block | yes | — | Engine in which models are built; DuckDB, ClickHouse or PostgreSQL |
| `stateFile` | `RegularFileProperty` | no | — | State artifact written after a complete build |
| `modifiedOnly` | `Property<Boolean>` | yes | `false` | Build only models changed since `stateFile` and their downstream models |
| `unitTestsEnabled` | `Property<Boolean>` | yes | `true` | Run unit tests before building |
| `testOnly` | `Property<Boolean>` | yes | `false` | Run unit tests and build nothing |
| `dataTestsEnabled` | `Property<Boolean>` | yes | `true` | Check built models; rollback depends on engine transaction support |
| `fullRefresh` | `Property<Boolean>` | yes | `false` | Rebuild [incremental models](#incremental-models) from all rows |
| `strictReferences` | `Property<Boolean>` | yes | `false` | Fail before building when model SQL reads a relation without a reference; the YAML key of the same name also enables it |
| `targetMappingFile` | `RegularFileProperty` | no | — | Transfer name mapping with the [declared column types](#declared-columns), written after a complete build |

## Configuration

```yaml
sources:
  - name: raw_customer
    file: data/customer.csv        # relative to this YAML
  - name: raw_order
    table: main.raw_order          # table that already exists in the engine

models:
  - name: stg_customer             # view is the default
    query: |
      SELECT id, upper(name) AS name
      FROM /*$source*/raw_customer
  - name: customer_sales
    sql: models/customer_sales.sql # relative to this YAML
    materialized: table
    parameters:
      minimumAmount: 100
```

| Key | Description |
|---|---|
| `models[].name` | Relation name and node ID. Letters, digits, `_` and `$`; unique ignoring case |
| `models[].sql` / `query` | SQL file or inline SQL; exactly one is required |
| `models[].materialized` | `view` (default) or `table` |
| `models[].schema` | Optional schema; created when missing |
| `models[].parameters` | Values for sqlapp comment-template parameters in the SQL |
| `strictReferences` | `true` fails the run before building when model SQL reads a model or source table without a reference; see below |
| `sources[].table` | Existing table, `table` or `schema.table`; use `schema` separately when a name contains a dot |
| `sources[].file` | Data file read in place. A glob such as `data/*.parquet` is passed to the engine |
| `sources[].format` | `parquet`, `csv`, `tsv` or `json` when the file extension does not identify it |

Unknown keys are rejected.

## Model SQL and references

Model SQL is a normal sqlapp comment-template. A reference is a replacement
comment followed by a placeholder identifier, so the file can still be run as
ordinary SQL in an editor against a database where the models are built:

```sql
-- models/customer_sales.sql
WITH big AS (
  SELECT customer_id, amount
  FROM /*$ref*/stg_order
  WHERE amount >= /*minimumAmount*/0
)
SELECT c.id, c.name, sum(big.amount) AS total
FROM /*$ref*/stg_customer c
JOIN big ON big.customer_id = c.id
GROUP BY c.id, c.name
```

- `/*$ref*/placeholder` reads the model named by the last part of the
  placeholder and makes it a dependency. Build order comes only from these
  references. A qualified placeholder such as `staging.stg_order` must name the
  schema of the model when the model sets `schema`.
- `/*$source*/placeholder` reads a declared source: the placeholder is either
  the source name or its declared table (`erp.orders`, or `orders` when only
  one source has that table).
- The long forms `/*$ref('model')*/placeholder` and
  `/*$source('source')*/placeholder` name the model or source explicitly. Use
  them when the placeholder differs, for example a development table name.
  File sources have no table name, so a placeholder of a file source is its
  source name.
- The placeholder is replaced by the relation that the engine builds or reads.
  It may be qualified (`main.raw_order`) or double-quoted.
- References are recognized only in SQL code; a reference inside a comment or
  string literal is not a dependency. In a line comment its comment markers are
  removed before the template is evaluated, so commented-out SQL stays inert.
- Other comment-template features, such as the bind parameter
  `/*minimumAmount*/0`, work as usual and take their values from `parameters`.
  The parameter names `ref` and `source` are reserved.
- A trailing `;` is removed, also when a comment follows it, because the query
  is embedded in a `CREATE` statement.

Unknown references, a placeholder that matches no source or several sources,
a reference to a source through `ref` (or the reverse), self-references,
duplicate names and circular dependencies are rejected before a connection is
opened. The references of data test queries are checked the same way.

A relation read by name without a reference is not a dependency, so the run
may build it later, and its changes do not reach the lineage. When model SQL
names another model, its own table or the table of a declared source after
`FROM`, `JOIN` or a comma of a `FROM` list, the run logs a warning such as
`Model report reads model stg_order as stg_order without a reference ...
Write /*$ref*/stg_order.` and builds as usual; the pipeline adds the warnings to
the `MODELS` step. The check is lexical: CTE names, table functions and
subqueries are ignored, and a name built dynamically is not seen.

To enforce references, for example in CI, set `strictReferences: true` at the
top of the YAML or the `strictReferences` property of the task: the warnings
become one error before a connection is used, and nothing is built.

The short and long forms build the same relations, but a model's fingerprint
covers its SQL text. Rewriting the references of an incremental model, or of a
model it reads, therefore requires one run with `fullRefresh`, and a
`modifiedOnly` run rebuilds the rewritten models once. File sources are
fingerprinted by the path written in the YAML, not by the resolved path, so
moving the project does not change any fingerprint.

## Materialization and transactions

On DuckDB:

| `materialized` | Statement | Behavior |
|---|---|---|
| `view` | `CREATE OR REPLACE VIEW` | Stores the query only |
| `table` | `CREATE OR REPLACE TABLE ... AS` | Replaces all rows on every run |
| `incremental` | `INSERT ... ON CONFLICT DO UPDATE` | Merges new rows by primary key; see [Incremental models](#incremental-models) |

A relation that changes between view and table is dropped and recreated.
Every full build creates a table again, so indexes and comments added to it are
lost. [`rebuildStructure`](#structural-rebuild) reviews such changes.

A DuckDB run is one transaction. The models are built in dependency order, then every
[data test](#data-tests) runs on the same connection, and the transaction is
committed only when every model was built and no `error` test failed.
Otherwise everything the run changed is rolled back, including rows merged into
incremental tables and their recorded fingerprints, so the engine keeps the
state of the last successful run. The first failed model stops the build: the
following models are reported as `SKIPPED`, models already built as
`ROLLED_BACK`. `stateFile` and `targetMappingFile` are written only after a
commit.

### ClickHouse models {#clickhouse-models}

Use the same task and YAML with a ClickHouse connection:

```groovy
dependencies {
    runtimeOnly 'dev.sqlapp:sqlapp-core-clickhouse:<sqlapp-version>'
    runtimeOnly 'com.clickhouse:clickhouse-jdbc:<clickhouse-jdbc-version>:all'
}

executeMigrationModels {
    configurationFile = file('migration/models.yaml')
    dataSource { jdbcUrl = 'jdbc:clickhouse:http://localhost:8123/analytics' }
    stateFile = file('build/migration/clickhouse-model-state.json')
}
```

Models require an Atomic database and an auto-commit connection. Missing named
databases are created as Atomic. TABLE models build a separate MergeTree stage;
declared columns are checked for NULL, valid UTF-8 text, character/binary length, lossless conversion
and duplicate logical keys before publication. The SELECT is evaluated once into
the stage. A logical primary key is checked for this build; it is not a relational
constraint preventing later writes. VIEW models also use separate stages.
One relation is published by atomic EXCHANGE, or RENAME when it does not exist.
Existing output targets with dependent materialized views or row policies are
rejected before any selected model changes. Preflight checks the whole selection
with set-based catalog queries and matches exact database/table pairs. Unselected
same-name tables in another schema are ignored. Each target is rechecked before
publication, so protections added during a build are also rejected. The executor
does not remove policies or rebind dependent views; resolve them explicitly before
rebuilding. These checks do not lock concurrent writers or DDL.
Before publication the target UUID and DDL fingerprint are rechecked. Ordinary
pre-publication failures clean up only stages with verified UUID ownership.
An EXCHANGE/RENAME exception retains all stages, including when the server applied
the change but its response was lost. ClickHouseModelPublicationException.details()
provides structured evidence to Java callers; runner/pipeline messages retain
safe names and UUIDs without row values, SELECT text or raw driver messages.

| State | Recovery meaning |
| --- | --- |
| UNCERTAIN | Publication was attempted but not confirmed. Inspect target and publishing-stage UUIDs before retry or cleanup. |
| PUBLISHED_CLEANUP_FAILED | New output was confirmed; cleanup failed or encountered another UUID. |
| NOT_PUBLISHED_RETAINED | No publication was attempted; some staging could not safely be removed. |

Compare the live objects with originalTargetUuid and replacementUuid.
replacementUuid/publishingStage are null when publication was not attempted.
A stage's createdUuid describes its original object: after EXCHANGE that name may hold the
old target. observedUuid records a cleanup-time observation only. A stage name
may already be absent after an unacknowledged RENAME/DROP. A failed model can thus
already be published, and a new run does not delete earlier retained stages.
Checks are optimistic, without writer locks or a shared data snapshot. Coordinate
concurrent writers/runs. Process termination can precede result persistence;
inspect native metadata and _sqlapp_model_ stages manually in that case. No
automatic rollback or recovery is provided.

ClickHouse incremental models use the same declared columns, primary keys,
conditional SQL and fullRefresh behavior described below. The new rows are
validated, merged by key with the existing rows into a complete replacement stage,
and published with their lineage fingerprint in one EXCHANGE. Composite keys,
updates and additions are supported; retrying the same delta does not add duplicate
keys. Existing rows and schema are also checked. Non-finite floating keys are
rejected. A missing or changed lineage requires fullRefresh before any selected
model is published. Empty deltas retain existing rows; a full refresh replaces all
rows, including with an empty result. Incremental runs preserve native indexes,
projections and physical design by copying the existing table structure.

This performs a full output-table rewrite per incremental run, with corresponding
storage and I/O costs; it is not an in-place mutation or eventual deduplication.
Model outputs must be plain MergeTree tables: specialized MergeTree engines are
rejected. TABLE rebuilds and full refreshes own the complete output schema and
recreate physical design from the model, rather than retaining manual additions.
Wide numeric and binary parameters use typed JDBC expressions in both builds and
unit tests, avoiding untyped numeric literal rounding and UTF-8 conversion.

The complete run has no transaction or shared source snapshot. A later build or
data-test failure retains earlier publications: SUCCESS means published,
FAILED identifies the failed model, and following models are SKIPPED. Nothing is
reported as ROLLED_BACK. Java results expose `transactional()` and
`hasPublishedModels()` so failure does not hide durable changes. Post-build data
tests can reject a run but cannot unpublish its models.

`stateFile` and `targetMappingFile` advance only after complete success. Keep
state artifacts scoped to the same engine/database. Retrying rebuilds selected
models; it does not resume inside a SELECT. Coordinate concurrent runs and other
writes to model outputs externally. The task does not take a database-wide lock.

The generated target mapping retains declared character and decimal contracts
when copying outputs to another engine. Declared text is decoded strictly as
UTF-8. A nontransactional ClickHouse source is read without an outer transaction;
the transfer does not promise a snapshot shared by its queries.

Direct file sources, switching an existing relation between
TABLE and VIEW, and non-Atomic databases are not supported. Unsupported plans
fail before publication. Use `executeMigrationModels` alone or `runMigrationPipeline` for the complete workflow; see [ClickHouse pipeline](#clickhouse-pipeline).

### Failure messages

A database message can quote a row value, such as a string that cannot be
cast, so a failed model or test query is reported without it: the log, the
error and the reports name the error kind, the exception type, SQLSTATE and
error code, such as `Conversion Error (SQLException, SQLSTATE 22018, error
code 0)`. Run the statement in the engine to see the full message. Errors about
the SQL itself keep their message, because it names the statement and not the
data: on DuckDB these are `Parser`, `Syntax`, `Catalog`, `Binder`,
`Not implemented` and `Permission` errors, such as a missing table.

## Declared columns

A `table` model can declare its output columns and primary key. The
declaration is optional, but when present it is a contract for all columns:
the query must return exactly the declared columns. Leave internal models
undeclared, and declare every model that is loaded into another database:

```yaml
models:
  - name: CUSTOMER_SALES
    materialized: table
    sql: models/customer_sales.sql
    columns:
      - name: CUSTOMER_ID
        type: INT
      - name: NAME
        type: VARCHAR(50)
        notNull: true
      - name: TOTAL
        type: DECIMAL(12,2)
    primaryKey: [CUSTOMER_ID]
```

`type` is a sqlapp `DataType` with optional length and scale, the same notation
as the transfer mapping file. CHAR, VARCHAR, NCHAR and NVARCHAR need a length.
In YAML flow style, quote types that contain a comma:
`{name: TOTAL, type: "DECIMAL(12,2)"}`.

The model query runs once into a temporary table. Its rows are checked
there, and the same rows are inserted into a table created with the declared
columns, NOT NULL constraints, the primary key and a length check for
character columns. A row that does not fit fails the model before anything
reaches the target, and the previous table is kept:

- a value that the declared type would change or cannot hold: a DECIMAL with
  more fraction digits than the declared scale, a fractional or too large
  number for an integer type, a DOUBLE such as `0.1 + 0.2` whose exact value
  has more digits than the scale, a
  TIMESTAMP with a time for a DATE, text that is not in the canonical form of
  the declared type;
- a string longer than the declared length;
- NULL in a `notNull` or primary key column, or a duplicate key;
- a query that returns a column that is not declared, or misses one.

A value is accepted when casting it to the declared type and back gives the
same value, so widening an integer, dropping trailing zeros or parsing
`'2026-11-20'` as a DATE is fine. Conversions that change values belong in the
model SQL, where they are visible and reviewed:

```sql
SELECT customer_id, ROUND(total, 2) AS total, CAST(ordered_at AS DATE) AS order_date
FROM /*$ref*/stg_order
```

The error names the model, the columns, the number of rows and the types; it
contains no data values. Primary key columns are always NOT NULL.

DuckDB keeps the types, NOT NULL and the primary key, but not string lengths
(`VARCHAR(n)` has no effect in DuckDB). With `targetMappingFile`, the task
writes the declared types as a transfer name mapping, so that the transfer to
the target creates the columns with them; see the next section.

## Unit tests

A unit test runs one model query against inline rows instead of its real
inputs. Nothing is created in the database.

```yaml
unitTests:
  - name: sums-orders-above-minimum
    model: customer_sales
    given:
      stg_customer:
        columns: [id, name]
        rows:
          - [1, ALICE]
          - [2, BOB]
      stg_order:
        sql: SELECT * FROM (VALUES (1, 150), (1, 50), (2, 99)) AS v(customer_id, amount)
    expect:
      rows:
        - [1, ALICE, 150]
    # ordered: true
```

- `given` must contain one fixture for every model and source the tested model
  references, and no others.
- A fixture is either `columns` and `rows`, or `sql`. Literal rows keep only the
  types the engine infers from numbers, booleans and text; use `sql` with
  explicit casts when the exact type matters, for example for dates and
  decimals.
- `expect.rows` is compared as text in query column order. Quote values such as
  `'1.50'` whose YAML form would differ from the database text. Row order is
  ignored unless `ordered: true`.
- Fixtures are supplied as common table expressions named after the
  references, so table aliases and column qualifiers in the model keep working.

## Data tests

Unit tests check the SQL against fixtures. Data tests check the built model
against the real data: each rule is a query for the rows that break it, and
the test passes when there are none.

```yaml
models:
  - name: ORDER_FACT
    materialized: table
    query: ...
    dataTests:
      - notNull: [CUSTOMER_ID, AMOUNT]
      - unique: [ORDER_ID]
      - acceptedValues: {column: STATUS, values: [NEW, SHIPPED]}
      - relationships: {column: CUSTOMER_ID, to: customer, field: ID}
      - expression: AMOUNT >= 0
      - rowCount: {min: 1}
      - name: no-cancelled
        severity: warn
        sql: SELECT * FROM /*$ref*/ORDER_FACT WHERE STATUS = 'CANCELLED'
```

| Rule | Failing rows |
|---|---|
| `notNull: [columns]` | rows with NULL in any of the columns |
| `unique: [columns]` | keys that occur more than once; keys with a NULL are not compared |
| `acceptedValues: {column, values}` | non-NULL values outside the list; add `notNull` to reject NULL |
| `relationships: {column, to, field}` | non-NULL values without a matching row in the model or source `to`; `columns` and `fields` for a composite key |
| `expression: condition` | rows where the condition is not true, including NULL |
| `rowCount: {min, max}` | the number of rows is outside the range; either bound is optional |
| `sql: query` | the rows the query returns; `$ref` and `$source` work as in models |

Each test has exactly one rule. `name` defaults to the model, the rule and
its columns, such as `ORDER_FACT.unique(ORDER_ID)`, and must be unique.
`severity: error` (the default) fails the task; `severity: warn` only reports.
A test query that cannot run fails the task whatever its severity. Columns
named by a rule must be declared when the model [declares
columns](#declared-columns).

The tests run after every model was built, on the connection of the build, so
a test can read any model of the run, also one built after the tested model. A
failed `error` test fails the task. On DuckDB it rolls back every model; ClickHouse
keeps the published models as described above. A
test query that fails can abort the transaction; the tests after it are
reported as `NOT_RUN`. The log and the error report the number of failing rows for each
test, never the values. A test query that fails is reported as described in [Failure
messages](#failure-messages). Every data test runs, also with
`modifiedOnly`: a test that changed runs even when its model was not
rebuilt.

## Incremental models

DuckDB merges rows in place; ClickHouse uses the staged rewrite described in
[ClickHouse models](#clickhouse-models). Both use the same incremental model configuration.

An incremental model keeps its table and adds to it. Like in dbt, the model SQL
selects the rows to add, and the materialization merges them:

```yaml
models:
  - name: ORDER_FACT
    materialized: incremental
    columns:
      - {name: ORDER_ID, type: INT}
      - {name: AMOUNT, type: "DECIMAL(12,2)"}
      - {name: UPDATED_AT, type: TIMESTAMP}
    primaryKey: [ORDER_ID]
    query: |
      SELECT ORDER_ID, AMOUNT, UPDATED_AT FROM /*$ref*/stg_order
      /*if isIncremental*/
      WHERE UPDATED_AT > (SELECT max(UPDATED_AT) FROM /*$ref*/ORDER_FACT)
      /*end*/
```

- An incremental model needs declared columns and a primary key.
- It reads its own existing table with a reference to itself, which only an
  incremental model may do.
- The template parameter `isIncremental` is `false` when the table is built
  from all rows and `true` when rows are added.
- The first run, or a run with `fullRefresh`, builds the table from all rows.
  Later runs stage the selected rows once, reject NULL and duplicated keys and
  values that the declared types would change (counts only, no values), and
  merge the rows by primary key: existing keys are updated, new keys inserted.
- Rows are never deleted. A row removed from a source stays in the table until
  `fullRefresh`.

**Definitions that changed.** The table comment records a lineage fingerprint
(`sqlapp-model:1:sha256:…`): the definition of the model and of every model and
source it reads, directly or through upstream models, but not their rows. A
change to any of them, such as an upstream calculation, a declared column or
the table of a source, would leave old rows computed by the old definitions.
The run then stops and asks for `fullRefresh`. It also stops for a table
without a readable fingerprint, such as a table created by hand. The SQL is not
normalized: a changed comment or whitespace also counts as a change. A change
to an unrelated model does not.

**Late data.** A filter on the latest timestamp skips rows that arrive late
with an older timestamp. Read an overlapping window again; the merge by key
makes this safe:

```sql
/*if isIncremental*/
WHERE UPDATED_AT > (SELECT max(UPDATED_AT) - INTERVAL 3 DAY FROM /*$ref*/ORDER_FACT)
/*end*/
```

**After a failure.** A failed model or `error` data test rolls back the merged
rows, so the latest timestamp in the table does not move and the next run
selects the same rows again.

A unit test runs an incremental model as a first build by default. With
`incremental: true` it runs as when rows are added, and the fixture named after
the model stands for the existing table:

```yaml
unitTests:
  - name: adds-newer-rows
    model: ORDER_FACT
    incremental: true
    given:
      stg_order: {sql: "SELECT 1 AS ORDER_ID, 10.00 AS AMOUNT, TIMESTAMP '2026-01-02' AS UPDATED_AT"}
      ORDER_FACT: {sql: "SELECT TIMESTAMP '2026-01-01' AS UPDATED_AT"}
    expect:
      rows:
        - [1, '10.00', '2026-01-02 00:00:00.0']
```

## Building only what changed

```groovy
executeMigrationModels {
    configurationFile = file('migration/models.yaml')
    stateFile = layout.buildDirectory.file('migration/models-state.json')
    modifiedOnly = true
    dataSource { jdbcUrl = 'jdbc:duckdb:build/migration/work.duckdb' }
}
```

`stateFile` records a fingerprint of every model: its SQL, materialization,
schema, parameters and the definitions of the sources it reads. With
`modifiedOnly`, only added or changed models and everything downstream of them
are built; unselected upstream relations must already exist in the engine.
`modifiedOnly` requires an existing `stateFile`; run once without it first.

A changed fingerprint means the *definition* changed. It does not detect new
source data, so keep `modifiedOnly` off for regular data refreshes.

## End-to-end with the transfer task

The model step sits between two `transferDatabase` jobs. DuckDB is the target
of the first job and the source of the second:

```groovy
tasks.register('loadWork', TransferDatabaseTask) {      // source -> DuckDB
    configurationFile = file('migration/load.yaml')
    sourceDataSource { jdbcUrl = 'jdbc:oracle:thin:@source/app' }
    dataSource { jdbcUrl = 'jdbc:duckdb:build/migration/work.duckdb' }
}
executeMigrationModels {                                  // models in DuckDB
    configurationFile = file('migration/models.yaml')
    dataSource { jdbcUrl = 'jdbc:duckdb:build/migration/work.duckdb' }
}
tasks.register('unloadWork', TransferDatabaseTask) {    // DuckDB -> target
    configurationFile = file('migration/unload.yaml')
    sourceDataSource { jdbcUrl = 'jdbc:duckdb:build/migration/work.duckdb' }
    dataSource { jdbcUrl = 'jdbc:postgresql://target/app' }
}
```

```yaml
# load.yaml
formatVersion: 1
source: src
target: work
tables: [CUSTOMER, ORDERS]
schemaMode: CREATE_MISSING
```

```groovy
executeMigrationModels {
    configurationFile = file('migration/models.yaml')
    targetMappingFile = layout.buildDirectory.file('migration/model-types.yaml')
    dataSource { jdbcUrl = 'jdbc:duckdb:build/migration/work.duckdb' }
}
```

```yaml
# unload.yaml
formatVersion: 1
source: work
target: dst
tables: [CUSTOMER_SALES]
schemaMode: CREATE_MISSING
mappingFile: ../build/migration/model-types.yaml   # relative to this file
```

Rows are written into DuckDB with the DuckDB Appender (see
[Bulk INSERT](../data/bulk-insert.md#duckdb)). Each transfer still requires its
reviewed `expectedConfigurationFingerprint` and `allowExecution`, as
described in [Direct transfer](direct-transfer.md).

Both transfers verify the copied rows. DuckDB offers no SERIALIZABLE isolation
through JDBC; its REPEATABLE READ is snapshot isolation, which the DuckDB dialect
declares and verification uses.

The target table gets the declared types, NOT NULL and the primary key. A model
table loaded without declared columns has no string lengths, and creating its
target table fails; declare the columns, or create the target table yourself
and use `schemaMode: REQUIRE_EXISTING`.

## Publishing into existing tables

The mapping written by `targetMappingFile` marks every table as a contract
(`contract: true`). When the target table already exists, the transfer checks
it against the contract during review, before anything is written, and stops
with every problem it finds:

| Contract | The existing target table must have |
|---|---|
| `VARCHAR(n)`, `CHAR(n)` | a character column of at least `n`, or an unbounded one |
| `DECIMAL(p,s)` | a scale of at least `s` and at least `p - s` integer digits; an integer column only for `s = 0` and a `p` it can always hold |
| `INT`, `BIGINT`, … | an integer column at least as wide, or a decimal with enough integer digits |
| `DOUBLE`, `REAL` | a floating-point column at least as wide |
| `DATE`, `TIMESTAMP`, `TIME` | `DATE`, `TIMESTAMP` or `DATETIME`; at least the declared fractional seconds |
| a nullable column | a nullable column |
| the primary key | no unique key that does not contain the primary key columns |
| — | no other NOT NULL column without a default |

A wider column is fine. A table that the transfer creates is created from the
contract and is not checked.

Lengths are compared as numbers in the target's own unit. A target that counts
bytes, such as Oracle with byte semantics, accepts the check for `VARCHAR2(20)`
and can still reject a row with twenty multi-byte characters. That row fails
the load. To publish into tables that already hold data, use
`targetPreparation: STAGED_REPLACE`:

```yaml
# unload.yaml
formatVersion: 1
source: work
target: dst
tables: [CUSTOMER_SALES, CUSTOMER_NAMES]
schemaMode: CREATE_MISSING
targetPreparation: STAGED_REPLACE
mappingFile: ../build/migration/model-types.yaml
```

The rows are copied into staging tables and verified, then replace the
existing rows in one transaction. When the target rejects a row, the
transaction rolls back and the published rows stay as they were. A table that
the job created for a new model remains, empty. Without `STAGED_REPLACE` the
target must be empty, and rows of chunks committed before a rejected row
remain. A value that a target shortens instead of rejecting it does not match
the source during verification (`verify: true`, the default), so the transfer
fails instead of reporting success.

Select every table of the mapping in the transfer job: a mapping entry outside
the selected tables is rejected.

## One job: `runMigrationPipeline`

`runMigrationPipeline` runs the three [Staged Migration](#staged-migration)
stages as one job: the load transfer, the unit tests and model builds
(Transform), and the publish transfer. A pipeline file
names the three definitions; paths are relative to it:

```yaml
# migration/pipeline.yaml
formatVersion: 1
load: load.yaml        # optional: source -> DuckDB
models: models.yaml
publish: publish.yaml  # DuckDB -> target, without mappingFile
```

`load` names one job or a list of jobs, run in order. Several jobs let tables
load differently, since `targetPreparation` is set per job:

```yaml
load: [load-incremental.yaml, load-replace.yaml]
```

Each table is loaded by one job only; a table named by two jobs is refused.
With several jobs the LOAD step of the report lists each one under `jobs`,
with its own status, transfer reports and fingerprint.

Keep related tables in one job. A job reads all its tables in one snapshot of
the source, but each job reads its own, at another time: a row loaded by a
later job can reference a row that an earlier job did not see, such as an
order of a customer created in between. Engine tables have no foreign keys to
stop this. One `INCREMENTAL` job already handles tables with and without a
cursor (a table without one is replaced whole), so splitting by kind is not
needed. Before running several jobs, the pipeline reads the foreign keys of the
source and reports each one that references a table of another job as a
warning in the log and in the `detail` of LOAD. A `relationships`
[data test](#data-tests) stops the run before publishing when such rows reach
a model.

```groovy
runMigrationPipeline {
    configurationFile = file('migration/pipeline.yaml')
    dataSource { jdbcUrl = 'jdbc:duckdb:build/migration/work.duckdb' }  // engine
    sourceDataSource { jdbcUrl = 'jdbc:oracle:thin:@source/app' }
    targetDataSource { jdbcUrl = 'jdbc:postgresql://target/app' }
    // expectedConfigurationFingerprint = 'sha256:...'
    // allowExecution = true
}
```

| Property | Type | Required | Convention | Description |
|---|---|---:|---|---|
| `configurationFile` | `RegularFileProperty` | yes | — | Pipeline file |
| `dataSource` | data source block | yes | — | Engine; a DuckDB, ClickHouse or PostgreSQL database |
| `sourceDataSource` | data source block | with `load` | — | Database read by the load job |
| `targetDataSource` | data source block | to execute | — | Database written by the publish job |
| `expectedConfigurationFingerprint` | `Property<String>` | to execute | — | Approved fingerprint |
| `allowExecution` | `Property<Boolean>` | yes | `false` | Run the pipeline instead of reviewing it |
| `fullRefresh` | `Property<Boolean>` | yes | `false` | Rebuild incremental models from all rows |
| `resumeRun` | `Property<String>` | no | — | ID of the failed run to resume; see [Resuming a failed run](#resuming-a-failed-run) |
| `previewLoad` | `Property<Boolean>` | yes | `false` | In review only, also review the load jobs against the source and the engine; see below |
| `strictReferences` | `Property<Boolean>` | yes | `false` | Fail the `MODELS` step before building when model SQL reads a relation without a reference |
| `workspaceDirectory` | `DirectoryProperty` | yes | `build/sqlapp-migration/pipeline` | One directory per run |

Without `allowExecution` the task reads the definitions without connecting and
logs the fingerprint to approve. With `previewLoad = true` it also reviews each
load job against the source and the engine, as a run would, without copying
rows or recording a run: it logs the review warnings, such as the window of
each `INCREMENTAL` table (`rows with UPDATED_AT >= …`), and the foreign keys
across load jobs. The reviews are kept under `previews` in the workspace.
`sourceDataSource` and the engine `dataSource` are then required;
`targetDataSource` is not used. The fingerprint covers the pipeline file, both
transfer jobs, the model YAML and every model definition, including the SQL
files. Any change needs a new approval, and each step checks again that its
definition is still the approved one.

The steps run in order and the first failure stops the run:

1. **LOAD** runs the load jobs with verification, in order; the first failed
   job stops the run.
2. **MODELS** runs the unit tests, builds every model and runs the data tests
   in one transaction on transactional engines. It checks after the build that the model definitions did
   not change during it.
3. **DATA_TESTS** reports the [data tests](#data-tests) of the build; it
   is `SKIPPED` when the models have none. On DuckDB, when a test fails, MODELS is
   `FAILED` with `Rolled back: data tests failed.` and the run stops here.
4. **PUBLISH** starts only after every model of this run was built and every
   `error` data test passed. The
   declared columns of this run are written into the run directory as the
   [contract mapping](#publishing-into-existing-tables) of the published
   tables, and the publish job is run with it and with verification.

The load and publish jobs must copy rows directly and must not turn off
verification; the publish job must not name a `mappingFile`, because the
pipeline supplies the one of the run. Use `targetPreparation: STAGED_REPLACE`
in the publish job to replace rows of existing tables. Set `fullRefresh = true`
on the task to rebuild incremental models from all rows.

`STAGED_REPLACE` publishes every row of the model tables, not only the rows of
the run. When publishing fails after the models were committed, the next run
publishes the rows merged by the failed run too, even when it merges nothing
new.

A failed replacement retains its staging tables (`SQLAPP_STG_…`), and a
transfer does not reuse them. Before publishing, the pipeline looks for the
latest earlier run whose publish failed and reads its transfer result:

- When the replacement settled (`NOT_STARTED`, `STAGING_FAILED`,
  `STAGE_VERIFIED`, `ROLLED_BACK` or `COMMITTED_STAGE_CLEANUP_FAILED`), the
  target rows are known and the stages hold nothing the target needs. The
  pipeline drops the stages named in the result and records them in the
  PUBLISH detail, such as `released staging of run 20261127T… (ROLLED_BACK):
  SQLAPP_STG_…`.
- After `COMMIT_UNCERTAIN` or `ROLLBACK_FAILED` the run stops. Compare the
  stages with the target as described in
  [Compare retained staging](direct-transfer.md#compare-retained-staging-with-gradle),
  then drop them yourself.
- Only names that follow from the job fingerprint recorded in the result are
  dropped, and only on the database the result was recorded for; on another
  database nothing is dropped. Stages that no longer exist are skipped.

Outside the pipeline, `TransferStagedReplacement.releaseSettledStage(resultFile,
target)` does the same for a saved `transfer-result.json`.

Every run gets its own directory, named after its start time, with
`pipeline-report.json`. The report is rewritten after each step and records,
for each step, its status (`SUCCEEDED`, `FAILED`, `NOT_RUN`, `SKIPPED`), start
time, duration, the fingerprint of the definition it ran, the transfer review
and result reports, counts and the failure message. Steps after a failure stay
`NOT_RUN`. The report also records the engine connection fingerprint
(`engineIdentity`). Messages come from the failed step; a database error message can
contain values from the failing row.

### ClickHouse pipeline {#clickhouse-pipeline}

Use the same pipeline YAML and task with a ClickHouse engine connection. Model
outputs require an Atomic database. Prepare the input database and empty input
tables with the intended native types, especially when the source has relational
keys or constraints that ClickHouse cannot reproduce. A typical load job is:

```yaml
formatVersion: 1
source: src
target: work
sourceSchema: PUBLIC
targetSchema: analytics
tables: [RAW]
schemaMode: REQUIRE_EXISTING
```

LOAD defaults to initial copies into empty tables. CREATE_MISSING can create
tables that the native SQL generator can represent, inside an existing database;
it does not discard unsupported source constraints. Complete native CREATE
definitions require separately prepared targets to preserve object identities.
Transactional STAGED_REPLACE and incremental LOAD are rejected before the pipeline starts. This restriction is
about LOAD, not incremental models, which remain supported.

For repeatable input refreshes, add targetPreparation: TABLE_REPLACE to the load
job above. All stages are copied and verified before per-table publication;
existing targets must be plain MergeTree in one Atomic database, without dependent
materialized views or row policies. There is no cross-table rollback. Inspect
publication-state.json and retained UUIDs after failure or uncertainty before a
fresh review; pipeline resume does not automatically drop these stages. See
[per-table replacement](direct-transfer.md#clickhouse-initial-copies).

Copies use the existing streaming bulk executor and duplicate-preserving unordered
verification. Their file checkpoints are progress evidence, not a promise of
exactly-once restart: automatic chunk resume/retry is disabled. There is no target
transaction or shared target snapshot. Coordinate concurrent writers externally.
If a REQUIRE_EMPTY LOAD fails, completed batches and part of the failed batch may remain. A
retry rejects occupied targets rather than appending duplicates. Inspect the
transfer outcome and explicitly restore all affected input tables to the intended
empty state before retrying; the pipeline never truncates them automatically.
A successful LOAD can be carried over when resuming with unchanged definitions.

MODELS publishes each model independently. A later model failure or failed data
test retains earlier outputs, and PUBLISH does not run. The MODELS report links
to models-result.json when execution produced model results, including partial
builds and failed data tests. It records each model's status and transaction mode;
preflight or unit-test failures may have no model result artifact. Reports never
claim those publications were rolled back.
When resuming a failed MODELS/DATA_TESTS step, models are rebuilt and tests rerun;
use idempotent incremental SQL and inspect uncertain DDL/network outcomes first.
When only PUBLISH failed, successful unchanged models and data tests can be carried
over together. External changes to loaded or built tables are not detected.

PUBLISH starts only after every model and required test succeeded. Its transfer
retains the destination's existing guarantees; a transactional target can still
use staged replacement. There is no transaction covering the complete pipeline.

### Resuming a failed run

Set `resumeRun` to the ID of a failed run, the name of its directory, to
continue it instead of starting over:

```groovy
runMigrationPipeline {
    // ...
    resumeRun = '20261129T073000123Z-1a2b3c4d'
}
```

The resume is a new run with its own directory and report; `resumedFrom`
names the failed run. It carries over the leading steps that succeeded there
with the definitions that are still current, and runs the others:

- **LOAD** is carried over when it succeeded and the load job is unchanged.
  With several load jobs, the leading jobs that succeeded unchanged are carried
  over, each with `carriedFrom`, and the others run again; LOAD is carried
  over as a whole when every job is. A job is matched by its file name and
  position in `load`.
- **MODELS** and **DATA_TESTS** are carried over when LOAD was (or the
  pipeline has no load job), MODELS succeeded and the model definitions are
  unchanged, and all required data tests succeeded (or none were configured).
  Their verified outputs and tests are carried over together. When MODELS
  failed only because the commit acknowledgement was lost, the resume looks up
  the outcome of that transaction instead; see
  [Transactions and lost commits](#transactions-and-lost-commits).
- **PUBLISH** always runs. Staging tables that the failed publish retained are
  released as described above, and so are those of a failed staged load job
  (`STAGED_REPLACE` or `INCREMENTAL`) before that job runs again.

A step that changed runs again with its new definition, and so does every
step after it, because it reads what that step produced. After fixing a model
of a run that failed at MODELS, the resume keeps the loaded rows and builds
the models again. Carried steps keep their report from the run they ran in, with
`carriedFrom` naming that run; a resumed run can be resumed again.

The definitions are reviewed and approved as for every run. The resume is
refused, and no run directory is created, when

- the run is not the latest run of the workspace: a later run can have
  changed the engine;
- the run did not fail: a `SUCCEEDED` run has nothing to resume, and a
  `RUNNING` one may still be running or was stopped without a report;
- the engine is another database than the one the run used;
- `fullRefresh` is set while MODELS would be carried over.

The engine is not checked for changes made outside the pipeline after the
failed run. Unlike `dbt retry`, which reruns the failed nodes of the last
run, the resume decides by the definitions: a step whose definition changed is
not treated as done.

## Current limitations

- The migration pipeline supports DuckDB and ClickHouse, with different transaction and LOAD guarantees; see [ClickHouse pipeline](#clickhouse-pipeline). Standalone `executeMigrationModels` is also available.
- On DuckDB, to run the pipeline again on the same engine, give the load jobs
  `targetPreparation: STAGED_REPLACE` (every row, replaced in one transaction)
  or `INCREMENTAL` (only a window of newer rows by a cursor column), each with
  `createForeignKeys: false`, and split the tables into one job per kind; see
  [Replace existing rows after staging](direct-transfer.md#replace-existing-rows-after-staging)
  and [Copy only the newer rows](direct-transfer.md#copy-only-the-newer-rows-incremental).
  Without either, the load stops at engine tables that already hold rows. Incremental models merge
  into the engine, see [Incremental models](#incremental-models).
- Only `table` and `incremental` models can declare columns. View models have the types the engine
  derives from the query.
- Declared lengths are checked as characters (`length()` in DuckDB). Targets
  that measure lengths in bytes can still reject multi-byte strings during the
  load; see [Publishing into existing tables](#publishing-into-existing-tables).

See the [design notes](../development/migration-models-design.md) for the
planned follow-up work.

## PostgreSQL models {#postgresql-models}

PostgreSQL 10+ supports VIEW, TABLE and INCREMENTAL through
`sqlapp-core-postgres` (sqlapp Transform, delivery 1a). The PostgreSQL Dialect
itself still reads and writes older servers; only model execution needs 10+.

```groovy
dependencies {
    runtimeOnly 'dev.sqlapp:sqlapp-core-postgres:<sqlapp-version>'
}

executeMigrationModels {
    configurationFile = file('migration/models.yaml')
    dataSource { jdbcUrl = 'jdbc:postgresql://localhost:5432/migration' }
}
```

The same YAML, SQL parameters, references, unit tests and data tests apply; no
PostgreSQL-specific setting is needed. Load file sources first; direct file
readers are unsupported. A missing model schema is created. Without a schema the
connection's current schema applies. Quoted names preserve case, must fit 63
UTF-8 bytes, and SELECT aliases must match declared column names exactly.

### What a run changes {#what-a-run-changes}

The first run creates each output and marks it with a comment such as
`sqlapp-transform:1 model=fact schema=mart relation=fact`, plus the lineage
fingerprint for incremental models. Later runs reuse only outputs whose marker
matches the model, schema and relation name. They never take over an existing
relation without the marker, or one that was renamed or moved: drop or move it
after review, then run again.

A later run keeps the relation itself. A TABLE model, and an incremental model
rebuilt with `fullRefresh`, replaces only the rows of its table from the
checked result, so ordinary indexes, grants, comments, extra constraints and
views that read the table stay in place. A VIEW model uses
`CREATE OR REPLACE VIEW`. Nothing is dropped, and CASCADE is never used.

These structural changes are refused before the output changes, unless you set
`rebuildStructure` (see [Structural rebuild](#structural-rebuild)):

- a table whose columns or primary key differ from the declaration (for a TABLE
  model without declared columns, from the columns its query returns), also
  with `fullRefresh`
- a view whose column names, types or order would change
- a model that changes between view and table

These cases are always refused before the output changes, and need a manual
change:

- a table referenced by a foreign key (including a self-reference), or with
  triggers, rules, row security or policies, inheritance or partitions, identity
  or generated columns, or owned (serial) sequences

A foreign key from the model table to another table is allowed. An extra
constraint, such as a CHECK, stays in force: a violating row fails the run.

### Replacement and locks {#replacement-and-locks}

`replacement` defaults to `AUTO`: PostgreSQL/Aurora PostgreSQL/AlloyDB use
TRUNCATE, while YugabyteDB/CockroachDB use DELETE. Explicit TRUNCATE on the latter
two engines is rejected. The table below describes PostgreSQL behavior.

| `replacement` | Behavior |
|---|---|
| `TRUNCATE` (default) | Fast and reclaims space. Takes ACCESS EXCLUSIVE, so every other access to the table, including reads through dependent views, waits until the whole run commits or rolls back, not just until that model is built. Uses `RESTRICT` and `CONTINUE IDENTITY`. |
| `DELETE` | More row work and WAL, and leaves dead rows to vacuum. Snapshot reads keep seeing the previous committed rows until the run commits. |

The run sets `lock_timeout` for its transaction only, to 3 seconds by default
(`lockTimeout`). It limits each wait for a lock, not how long locks are held. A
long-running read can make TRUNCATE wait, and new reads queue behind that wait.
When the limit is reached, the run fails and is rolled back, and the queued
reads continue. A timeout is never retried automatically, and the mode is never
switched automatically.

```groovy
executeMigrationModels {
    replacement = 'DELETE'      // optional; AUTO uses the engine default
    lockTimeout = 'PT10S'       // ISO-8601; default 3 seconds
}
```

Each run takes a transaction advisory lock for every output, in a fixed order,
before it changes anything, and checks the outputs again under the locks. The
lock is keyed by the resolved schema and relation name, so runs that reach the
same output through a different JDBC URL, user or search path, or from another
machine, still exclude each other. A run that cannot get a lock within
`lockTimeout` fails before any change. These locks only keep sqlapp runs apart;
they do not stop other programs from writing, and they do not give a consistent
snapshot of the inputs.

### Structural rebuild {#structural-rebuild}

Set `rebuildStructure` to let a run drop and recreate an output whose kind or
structure changed. It is off by default and supported on PostgreSQL, SQL Server,
AlloyDB, openGauss, SQLite and DuckDB.
The [SQL Server section](#sql-server-models) lists its dependency and safety boundaries;
the PostgreSQL-specific catalog examples below remain applicable to PostgreSQL.

```groovy
executeMigrationModels {
    rebuildStructure = true     // drops and recreates changed outputs; review the log first
}
```

The rebuild runs inside the model transaction, so it commits or rolls back with
the rest of the run, markers and lineage included:

1. Before the first change, the run collects the views that depend on the
   output, directly or through other views. Each must be a sqlapp-managed view
   of a model selected in this run and not built yet. Any other dependent
   object refuses the rebuild: an unmanaged or unselected view, a materialized
   view, a function, a table column of the row type, and so on. CASCADE is never
   used, and the selection is never widened.
2. When the run reaches the model, it drops those views, deepest first, then
   the output, and creates the output again.
3. Every later model is built in plan order as usual. A dropped view is
   created again when its turn comes, so a `TABLE -> VIEW -> TABLE` chain
   works. Declare references with `/*$ref*/` so that dependent views come after
   the output in the plan.

A rebuild loses what sqlapp does not recreate: indexes, constraints other than
the declared primary key, grants, column comments, storage options, triggers on
dropped views and the owner when it is not the run's user. The command logs the
rebuilds known before the run, each with the views it recreates and what it
loses, for example:

```text
[WARN] Migration model rebuild "mart"."fact" (its columns or primary key differ from the declaration of model fact); recreates views ["mart"."fact_summary"]; loses [index mart.fact_extra, privileges on mart.fact_summary {app=arwdDxt/app,report=r/app}]
```

The result of each rebuilt model repeats this. A view whose replacement turns
out to be incompatible, and a table model without declared columns whose query
returns other columns, are found only when they are built; their losses appear
in the model result only. Recreate what you need after the run, for example
grants and indexes, or keep them in a migration that runs afterwards.

An incremental model that needs a rebuild needs `fullRefresh` as well. AlloyDB
supports `rebuildStructure` too; it is verified on AlloyDB Omni 15, 16 and 17.
YugabyteDB, CockroachDB and Aurora PostgreSQL reject it until it is verified on
them.

SQLite and DuckDB do not record which views read a table. There the run searches
the definitions of views and of triggers on other tables for the name of the
output, following views over views. The search can also find one that only has a
column of that name, so being found does not refuse the rebuild by itself.

- **SQLite** keeps rejecting a structural change without the option, now before
  any output changes. A rebuild loses the indexes of the output. After the last
  model, the run compiles the found triggers and the found views that no selected
  model builds, and rolls back when one that worked before no longer does.
- **DuckDB** recreates outputs even without the option, as described in
  [Materialization and transactions](#materialization-and-transactions). With the
  option, a change of kind, columns, types, primary key or declared lengths is
  reviewed first, refused while a foreign key refers to the output, and reported
  with the indexes, triggers and comments it loses and the views and
  triggers it may affect. Check those after the run; DuckDB cannot check them
  inside it. DuckDB itself refuses to drop a table that a trigger reads or
  writes, with or without the option. Other
  engines use the option to allow a change; on DuckDB it adds the report.

### Privileges {#privileges}

Creating an output, recording a changed lineage and replacing a view need the
privileges of the owner of the output. Later runs of an unchanged definition
need only data privileges: SELECT on the inputs, INSERT, UPDATE for incremental
merges, and TRUNCATE or DELETE depending on `replacement`. A missing privilege
fails before the output changes. No comment is written while the lineage does
not change.

### Transactions and lost commits {#transactions-and-lost-commits}

The Runner owns one physical JDBC connection and one transaction covering all
model builds and data tests. Only success commits; failure rolls back the
outputs, new markers and changed lineage together. The executor never commits.
Unit tests run before this transaction. Sequence values consumed by model SQL and
side effects of functions are not rolled back.

Before the commit is sent, the command logs the run ID, the attempt ID and the
top-level transaction ID, for example:

```text
Migration model run 4f1c... attempt 9b2e... committing transaction 123456789 (xid8) on PostgreSQL 17.2, replacement TRUNCATE, lock timeout 3000ms; outcome query: SELECT pg_xact_status('123456789'::xid8)
```

If the commit acknowledgement is lost, or a rollback is not acknowledged, the
run fails with the same IDs and does not write `stateFile` or
`targetMappingFile`. The outcome is not known: do not retry, publish or update
the state until you have looked it up. Open a new connection to the same primary
and database, and run the query for the server version:

| Server | Query |
|---|---|
| PostgreSQL 13 or later | `SELECT pg_xact_status('<id>'::xid8)` |
| PostgreSQL 10 to 12 | `SELECT txid_status(<id>::bigint)` |

`committed` means the models were committed, and `aborted` means they were
rolled back. `in progress` means the transaction has not ended yet, so check
again later. NULL means the server no longer keeps the status. Inspect the
outputs in that case. A connection, privilege or query failure is not an
`aborted` result. The ID alone does not identify the server, so query the same
primary and database. A confirmed commit does not show that the outputs have
not changed since.

`runMigrationPipeline` does this lookup for you. When the MODELS step fails
because the commit acknowledgement was lost after every model was built and
every required data test passed, the run directory keeps
`models-uncertain-commit.json` with the run and attempt IDs, the transaction ID
and its type, and the server version. Resuming that run with `resumeRun` keeps
the usual checks (latest run, same definitions, same engine) and then looks up
the transaction on a new connection:

| Status | Resume |
|---|---|
| `committed` | Carries over MODELS and DATA_TESTS, as for a step that succeeded |
| `aborted` | Builds MODELS again |
| `in progress`, NULL or a failed lookup | Refused, with the query to run by hand |

`committed` proves that the earlier transaction committed, not what the outputs
contain now. Like any carried-over step, the carry-over assumes that nothing
changed the outputs since, and does not check it.

### Pipeline {#pipeline}

`runMigrationPipeline` resolves the same executor and accepts the same
`replacement`, `lockTimeout` and `rebuildStructure`. `rebuildStructure` is part
of the configuration fingerprint, so approving the fingerprint approves the
rebuilds. A review without `allowExecution` lists the rebuilds known from the
catalog and what they lose when the engine `dataSource` is set. Existing LOAD, verified PUBLISH, connection
identity, resume, reporting and transfer safety checks are retained.
Publication is a separate transfer transaction, not a distributed transaction.

### Tree steps (Java) {#tree-steps}

A run can also build hierarchical tree steps (`MigrationTreeStep`) between SQL
models, in one transaction, through the Java API. A step runs a
`JdbcTreeDataSession` on the run transaction with
[`executeInTransaction`](../data/jdbc-tree-data-session.md#running-on-the-callers-transaction),
so its rows commit or roll back with the models.

```java
var step = new MigrationTreeStep("explode", "1", List.of("input"),
        List.of(TableName.of("mart", "orders"), TableName.of("mart", "order_lines")),
        Replacement.REPLACE, List.of(orders, lines),
        (session, context) -> {
            // read context.relation("input"), write rows with session.newRow(...)
        });
var plan = MigrationTransformPlan.of(models, List.of(step));
MigrationModelRunner.run(connection, plan, MigrationModelRunner.Options.DEFAULT);
```

- `reads` names the models and sources the step reads; `context.relation(name)`
  resolves them. A model or step that reads a source whose table the step writes
  runs after the step.
- `writes` names existing tables; a step does not create schema objects. A table
  has one writer: two steps, or a step and a model, cannot write the same table.
- `replacement` is required. `REPLACE` deletes every row of the written tables
  before the step, children first. It is refused before any change when a
  foreign key from another table references them, or when they have triggers,
  rules, row security, inheritance children or a foreign key cycle. It replaces
  the content, so rows do not accumulate, but generated values (identity,
  sequence, UUID, time) differ on a rerun. `APPEND` keeps existing rows.
- `version` stands in for the Java logic in the plan fingerprint; change it when
  the logic changes. An incremental model downstream of a step is rejected,
  because its lineage cannot cover the Java logic.
- The written tables join the run's advisory locks with the model outputs, in
  one order, before any change. Each step runs in a savepoint.
- `MigrationTransformPlan.selectWithDownstream` selects steps or models and
  everything downstream of them.

Tree steps run on PostgreSQL, AlloyDB, openGauss, SQL Server, TiDB,
[SQLite](#sqlite-execution) and DuckDB; AlloyDB is verified on
AlloyDB Omni 15, 16 and 17, and SQL Server on SQL Server 2022 (see
[SQL Server models](#sql-server-models)). Other engines, including YugabyteDB,
CockroachDB and Aurora PostgreSQL, reject a plan with steps before any change. The model YAML, `executeMigrationModels` and `runMigrationPipeline` can
declare steps too; see [Tree steps in YAML](#tree-steps-in-yaml).

On DuckDB a step has no savepoint; a failure rolls back the run. DuckDB cannot
delete rows that a foreign key references in the transaction that deletes the
referencing rows. When written tables reference each other, `REPLACE` therefore
drops and creates those tables again from the definitions DuckDB keeps, with
their indexes and comments, and fails the run if a definition differs
afterwards. Other tables are emptied with `DELETE`. Foreign keys from tables that
the step does not write, and triggers on the written tables, refuse `REPLACE`.

### Tree steps in YAML {#tree-steps-in-yaml}

The model YAML can declare tree steps in a `steps` list. The work stays a Java
class, compiled by your build; the YAML names it and declares what it reads and
writes:

```yaml
sources:
  - name: lines
    table: mart.order_lines        # written by the step, read by summary
steps:
  - name: explode
    class: com.example.migration.ExplodeOrders
    version: "3"
    reads: [input]
    writes: [mart.orders, mart.order_lines]
    replacement: replace
    parameters:
      minimumTotal: 100
    dataTests:
      - table: mart.order_lines
        relationships: { column: order_id, to: mart.orders, field: id }
      - table: mart.orders
        rowCount: { min: 1 }
models:
  - name: input
    query: SELECT id, value FROM raw.orders
  - name: summary
    materialized: table
    query: SELECT sum(amount) AS amount FROM /*$source('lines')*/x
```

```java
public class ExplodeOrders implements MigrationTreeStep.Work {
    @Override
    public void run(JdbcTreeDataSession session, MigrationTreeStep.Context context) throws SQLException {
        var orders = context.table("orders");           // a table of writes
        var lines = context.table("order_lines");
        var minimum = (Number) context.parameters().get("minimumTotal");
        // read context.relation("input") on context.connection(), write rows with session.newRow(...)
    }
}
```

Write the class in the project's own Java sources, as with the
[Java extensions](custom-tasks-and-migrations.md) of the data generator, and
give the task the compiled output of its source set. Gradle compiles the
sources before the task runs, so an edited class is used by the next run:

```groovy
sourceSets { transform }                              // src/transform/java

dependencies {
    transformCompileOnly "dev.sqlapp:sqlapp-core:$sqlappVersion"   // MigrationTreeStep, JdbcTreeDataSession
}

executeMigrationModels {
    configurationFile = file('src/transform/models.yaml')
    stepClasspath.from(sourceSets.transform.output)   // the step classes
    dataSource { jdbcUrl = 'jdbc:postgresql://localhost/work' }
}
```

The [example project](example-project.md) has a runnable version: a
`BuildOrders` step in `src/transform/java` that turns flat legacy order lines
into orders and their lines on PostgreSQL.

- `class` names a public class that implements `MigrationTreeStep.Work` and has
  a public no-argument constructor. `version`, `writes` and `replacement`
  (`replace` or `append`) are required. Each `writes` entry is
  `schema.table`.
- A step declares no columns. The run reads the written tables from the engine
  after it has taken its locks, and the engine's foreign keys define the tree.
  The tables must exist before the run. `context.table(name)` returns one of
  them and `context.parameters()` the `parameters`.
- A step's `dataTests` use the rules of model [data tests](#data-tests). `table`
  names the tested table and is required when the step writes more than one.
  `relationships.to` may also name a table the same step writes. A failing
  `error` test rolls back the whole run, the step's rows included.
- `stepClasspath` (on `executeMigrationModels` and `runMigrationPipeline`)
  lists the directories and jar files of the step classes. They are loaded by a
  child class loader of sqlapp's, so they must not contain sqlapp classes:
  compile against sqlapp with `compileOnly`, not with `implementation` of the
  source set. A dialect such as `sqlapp-core-postgres` provides `sqlapp-core`
  only at run time, so declare `sqlapp-core` for compiling. The task leaves out
  directories that the build has not created, such as the resources directory of
  a source set without resources; the command itself rejects a missing entry.
  Classes are checked without initialization, also in a pipeline review; an
  instance is created only when the run builds the step. Without
  `stepClasspath`, the class must be on sqlapp's own class path.
- The step fingerprint covers the step definition and a digest of every file of
  `stepClasspath`, so any change there rebuilds every step with `modifiedOnly`
  and needs a new pipeline approval. Logic on sqlapp's own class path is not
  covered: change `version` when it changes. Keep `stepClasspath` to the
  project's step classes and the libraries they need.
- The state file and `modifiedOnly` cover steps: a changed step runs again with
  everything downstream of it. An `append` step that runs again appends again;
  `modifiedOnly` logs a warning for it. `testOnly` runs no step, every data test
  runs also with `modifiedOnly`, and `dataTestsEnabled = false` also turns off
  step data tests.
- The command logs each step like a model, for example
  `Migration step explode [REPLACE] SUCCESS 120ms tree step REPLACE: 4 operations, 2 root batches`.

Parameter fingerprints distinguish numbers from strings, including inside nested
maps and lists; map key order alone is ignored. After upgrading from the earlier
tree-step fingerprint format, a parameterized step is selected once more by
`modifiedOnly`. Check `append` steps before replaying them.

In `runMigrationPipeline`, the fingerprint covers the steps and the
`stepClasspath` digest. With steps, the engine is checked before LOAD, so a run
on an engine without tree steps stops before loading. MODELS builds the steps
with the models in one transaction, and a resume carries MODELS over only when
the steps and the digest are unchanged. To publish a step's tables, list them
in the publish job's `tables`; the run's contract mapping covers only models
with declared columns.

### Real-PostgreSQL tests {#real-postgresql-tests}

Real-PostgreSQL tests opt in via `SQLAPP_TEST_POSTGRES_MODELS_URL`,
`SQLAPP_TEST_POSTGRES_MODELS_USER` and `SQLAPP_TEST_POSTGRES_MODELS_PASSWORD`.
Use only an explicitly authorized disposable database. The tests create uniquely
named schemas, commit into them for lock, privilege and command tests, and drop
them afterwards. The privilege test creates and drops the role
`sqlapp_model_writer`. Embedded substitutes do not verify PostgreSQL SQL.

Verification of delivery 1a (2026-12-12): PostgreSQL 10.21 and 17.12 in Docker
on Linux, Java 25 and the Gradle Wrapper. On each server, the 8 executor unit
tests, the 11 executor integration tests and the 6 command/pipeline integration
tests passed, with no skips. Other major versions were not run for 1a.

## SQL Server models {#sql-server-models}

Add `sqlapp-core-sqlserver` to the runtime class path and use a SQL Server JDBC
connection. The regular model command and Gradle task select the executor.
Ordinary tables use rowstore. To choose a clustered columnstore index, set
`storage: columnstore` on a TABLE or INCREMENTAL model:

```yaml
models:
  - name: sales
    schema: mart
    materialized: incremental
    storage: columnstore
    columns:
      - {name: id, type: BIGINT, notNull: true}
      - {name: amount, type: DECIMAL(18,2)}
    primaryKey: [id]
    query: SELECT id, amount FROM dbo.raw_sales
```

The schema must already exist. `storage` accepts `default`, `rowstore` and
`columnstore`; omitting it preserves existing plan fingerprints. Explicit storage
is rejected by engines that do not implement it, and VIEW models reject it.
Columnstore primary keys use a separate nonclustered B-tree index. Choose it
for analytic workloads after measuring; frequent small updates may favor rowstore.
SQL Server 2016 columnstore rejects MAX character/binary columns.

DDL, rows and incremental fingerprints commit or roll back as one run, including
failures in data tests. Existing outputs require sqlapp's ownership extended
property. TABLE defaults to DELETE/INSERT; explicit TRUNCATE is available.
INCREMENTAL performs UPDATE followed by INSERT under exclusive table locks.
Schema application locks serialize sqlapp runs; ordinary writers are blocked by
the table locks. The default lock timeout is three seconds. Required session SET
options and lock timeout are restored after a confirmed commit or rollback.
An uncertain commit or rollback requires discarding the connection; no server
transaction ID or authoritative outcome lookup is supplied.

The connection needs database VIEW DEFINITION and permissions to read inputs,
create/alter outputs and manage their extended properties. Unmanaged objects,
triggers, foreign keys, row-level security, temporal/graph/ledger and other
unsupported output features fail before publication. Structural changes require
`rebuildStructure`; incremental models also require `fullRefresh`. Only selected
managed dependent views that are built later may be dropped and recreated.
Review the reported losses: extra indexes, checks, grants, comments, statistics,
explicit owners and custom storage settings are not restored. Stages are validated
before any drop, and data-test failures roll back the old objects and their metadata.
Dependencies are checked within the current database, including local synonyms
and current-database three-part references. Coordinate external DDL, cross-database
callers and dynamic SQL separately; these cannot be comprehensively discovered.
Use explicit conversions in the SELECT for intentional rounding, encoding changes
or binary/nonbinary conversions. Lossy implicit output casts are rejected.

Tree steps run on SQL Server too, inside the run transaction. The schemas and
tables that steps write join the run's schema locks and exclusive table locks,
and are checked before any change: each must be an existing user table that no
model of the run builds, and memory-optimized tables are refused. `REPLACE`
deletes the rows children first. It is refused when the delete would reach other
tables or keep rows: foreign keys from tables that the step does not write,
triggers, security policies, system versioning, FileTables, ledger tables and
foreign-key cycles among the written tables. A step does not run in a savepoint
here: `XACT_ABORT` ends the transaction on an engine error, and a failed step
rolls back the whole run.
Fixture unit tests and data tests use SQL Server syntax, including Unicode and
boolean accepted values. Expression tests fail on both false and NULL results.
See the [dialect reference](../../sqlapp-core-sqlserver/README.md#sqlapp-transform)
for implementation boundaries and opt-in execution tests.

## HSQLDB execution {#hsqldb-execution}

HSQLDB 2.7+ supports VIEW, TABLE and INCREMENTAL models through the same commands
and Gradle tasks. The default AUTO replacement uses DELETE; explicit TRUNCATE
and custom lock timeouts are rejected. DDL is not transactional: each model's
rows and incremental lineage publish together, but later model/data-test
failures retain earlier publications. Use a writable auto-commit connection,
existing schemas and the default case-sensitive collation. Callers coordinate
other output writers and schema changes. See the
[HSQLDB Transform guide](../../sqlapp-core-hsql/README.md#sqlapp-transform) for
supported scalar types, parameter handling, ownership and failure recovery.

## SQLite execution {#sqlite-execution}

SQLite 3.37+ supports VIEW, TABLE and INCREMENTAL models in main through the same
commands and tasks. AUTO uses DELETE. The Runner owns one transaction covering
DDL, rows, ownership, lineage and data tests, and takes the database writer lock
before evaluating models. Undeclared outputs use STRICT ANY to preserve native
storage classes. Declared scalar types are checked before publication; exact
decimal and temporal declarations require supported explicit projections.
TRUNCATE, custom lock timeouts and attached-database outputs are rejected.
[`rebuildStructure`](#structural-rebuild) and [tree steps](#tree-steps) are supported.
See the [SQLite Transform guide](../../sqlapp-core-sqlite/README.md#sqlapp-transform)
for type, ownership, parameter, concurrency and rollback details.

## Distributed PostgreSQL-compatible engines {#distributed-postgresql-compatible-engines}

YugabyteDB (PG15 YSQL) and CockroachDB 24.3+ support VIEW, TABLE and INCREMENTAL
models through the same commands. Leave `replacement` unset (`AUTO`) for DELETE;
explicit TRUNCATE is rejected. The complete model run, including data tests,
commits or rolls back together. Structural rebuilds (`rebuildStructure`) remain
unsupported.

YSQL requires transactional DDL and advisory locks enabled explicitly on the
server; sqlapp checks these capabilities without changing server feature flags.
Its advisory try-locks coordinate output writers within `lockTimeout`.
CockroachDB requires read-write SERIALIZABLE execution, uses ordinary stage
tables and an internal `_sqlapp_transform_views` ownership table, and disables
DDL auto-commit locally to the transaction. It does not acquire advisory locks:
a conflicting run can fail with SQLSTATE 40001 and must be reviewed before retry.
No model SQL is automatically replayed. `lockTimeout` bounds database lock waits.

Neither adapter reports a distributed `transactionId` or `statusQuery`. A lost
commit acknowledgement is uncertain and requires reconciliation; do not use
PostgreSQL local transaction IDs to infer a distributed commit. See the
[YSQL guide](../../sqlapp-core-yugabyte/README.md#sqlapp-transform) and
[CockroachDB guide](../../sqlapp-core-cockroach/README.md#sqlapp-transform) for
server requirements, tested versions and privilege limits.

## Db2 models {#db2-models}

Db2 for Linux, UNIX and Windows 11.5+ supports VIEW, TABLE and INCREMENTAL models
through `sqlapp-core-db2` and the same commands and Gradle tasks. Db2 for z/OS and
Db2 for i are not supported. Db2 DDL is transactional: the complete run, including
created outputs, ownership comments, lineage and data tests, commits or rolls back
together.

- Rows are staged in declared global temporary tables, so the database needs a
  user temporary table space that the user may use, for example
  `CREATE USER TEMPORARY TABLESPACE ... MANAGED BY AUTOMATIC STORAGE`.
- Outputs are marked with a table comment such as
  `sqlapp-db2-transform:1 id=<hash>`, plus the lineage fingerprint for incremental
  models. The hash identifies the schema and relation name, because Db2 comments
  hold at most 254 bytes. Unmarked, renamed or moved relations are refused.
- `AUTO` replacement uses DELETE and INSERT. Explicit TRUNCATE is rejected:
  Db2 allows TRUNCATE only as the first statement of a unit of work.
  INCREMENTAL uses MERGE by the declared primary key.
- The run creates a `SQLAPP_TRANSFORM_LOCK` table in each output schema the first
  time and locks one row per output in one sorted order, so sqlapp runs that write
  the same outputs exclude each other. Other programs are not stopped.
  `SQLAPP_TRANSFORM_LOCK` is reserved as a model name.
- `lockTimeout` sets `CURRENT LOCK TIMEOUT` in whole seconds (default 3) and is
  restored after a confirmed commit or rollback. A Db2 lock timeout rolls back
  the whole unit of work, and the run fails.
- Changed columns or primary keys, a view whose existing columns change and a
  change between view and table are refused; `rebuildStructure` and tree steps are
  not supported. Tables with incoming foreign keys, triggers, row or column access
  control, security policies, temporal versioning, identity, generated or hidden
  columns, data partitions or a non-normal status are refused.
- Supported declared types are BOOLEAN, SMALLINT, INT, BIGINT, REAL, DOUBLE,
  DECIMAL, NUMERIC, CHAR, VARCHAR, BINARY, VARBINARY, DATE, TIME and TIMESTAMP.
  VIEW models need parameter-free SQL. Names are always quoted, so declare and
  alias columns with the case you want; unquoted SELECT aliases are upper case
  in Db2 and are matched to declared names without regard to case.
- Db2 offers no lookup of a past transaction outcome, so evidence has no
  `transactionId`; a lost commit acknowledgement must be reconciled manually.

## EDB Postgres Advanced Server models {#edb-postgres-advanced-server-models}

EDB Postgres Advanced Server (EPAS) 14–18 supports VIEW, TABLE and INCREMENTAL
models through `sqlapp-core-edb-oracle`, using the PostgreSQL behavior described in
[PostgreSQL models](#postgresql-models): one transaction, advisory output locks,
`lock_timeout`, TRUNCATE (default) or DELETE replacement and transaction status
lookup. The differences are:

- The ownership marker prefix is `sqlapp-edb-oracle-transform:1`, so outputs of
  the PostgreSQL executor and of EPAS are never taken over by the other.
- Connect with the PostgreSQL JDBC driver (`org.postgresql`); EDB's own JDBC
  driver is not qualified and is rejected.
- `edb_stmt_level_tx = on` is rejected; statement-level rollback is not verified
  with the shared transaction path.
- With `edb_redwood_date = on`, EPAS creates a DATE column as TIMESTAMP(0), so
  declared DATE columns are rejected. Declare TIMESTAMP(0) instead, or turn the
  setting off for the Transform session.
- `rebuildStructure` and tree steps are not supported yet.

The container tests use upstream PostgreSQL with an EPAS JDBC identity; they do
not exercise EPAS itself or its Oracle compatibility settings.

## SAP HANA models {#sap-hana-models}

SAP HANA 2.0 (`sqlapp-core-saphana`) runs VIEW, TABLE and INCREMENTAL models from
the same command and Gradle task. SAP HANA Cloud is not resolved yet; its behavior
is not verified. For the run, sqlapp turns off DDL auto-commit
(`SET TRANSACTION AUTOCOMMIT DDL OFF`), so created outputs, ownership comments,
rows, lineage and data tests commit or roll back as one transaction. The previous
DDL auto-commit and lock wait timeout are restored after the commit or rollback.

```yaml
models:
  - name: sales
    schema: MART
    materialized: incremental
    storage: rowstore
    columns:
      - {name: id, type: BIGINT, notNull: true}
      - {name: amount, type: DECIMAL(18,2)}
    primaryKey: [id]
    query: SELECT "id", "amount" FROM "RAW"."SALES"
```

- Outputs are column tables by default. `storage: rowstore` or `columnstore`
  creates a row or column table; an existing table of the other store is refused.
- Each output carries a comment such as `sqlapp-hana-transform:1 id=<hash>`, plus
  the lineage fingerprint for incremental models. Relations without the marker, or
  renamed or moved ones, are refused.
- `AUTO` replaces rows with DELETE and INSERT; explicit `TRUNCATE` is also
  supported and rolls back with the run. INCREMENTAL merges on the declared
  primary key.
- A run creates an `SQLAPP_TRANSFORM_LOCK` table once per output schema and locks
  one row per output in one order, so sqlapp runs that write the same outputs
  exclude each other; other writers are not blocked. The name is reserved.
- `lockTimeout` sets the session lock wait timeout in milliseconds (3 seconds by
  default). A HANA lock wait timeout or deadlock rolls back the whole transaction,
  and the run fails.
- Rows are staged in local temporary column tables. Values that would change when
  cast to the output type are refused, including undeclared floating-point
  `DECIMAL` columns and text whose trailing blanks HANA would ignore in a
  comparison. Declare a precision for `DECIMAL` columns.
- Changed columns or primary keys, views whose existing columns change, and
  view/table kind changes are refused; `rebuildStructure` and tree steps are not
  supported. Tables with incoming foreign keys, user triggers, system-versioning or
  application-time periods, structured privilege checks, masked, generated,
  identity or hidden columns, series data, schema flexibility or replication are
  refused, as are calculation, column, parameterized or cached views.
- Supported declared types: BOOLEAN, TINYINT, SMALLINT, INT, BIGINT, REAL, DOUBLE,
  DECIMAL, NUMERIC, VARCHAR, NVARCHAR, VARBINARY, DATE, TIME, SECONDDATE and
  TIMESTAMP. VIEW models need parameter-free SQL. Text model parameters hold at
  most 5000 characters. Names are always quoted.
- The evidence has no `transactionId`: SAP HANA keeps no lookup of a finished
  transaction, so reconcile a lost commit acknowledgement manually.

## Firebird models {#firebird-models}

Firebird 3.0 and later (`sqlapp-core-firebird`) run VIEW, TABLE and INCREMENTAL
models from the same command and Gradle task. Firebird commits DDL with its
transaction, and a statement cannot use a table, view or column created earlier
in the same transaction. The run therefore uses an auto-commit connection: each
DDL statement commits, and the rows and incremental lineage of each model are
published together in one model-owned DML transaction. A later model or data-test
failure keeps the models published before it.

- Firebird has no schemas: a model with `schema` is refused. The database default
  character set must be UTF8.
- Each output carries a comment such as `sqlapp-firebird-table:1 id=<hash> owner=<uuid>`
  (`sqlapp-firebird-view:1 id=<hash>` for views). Relations without the marker,
  or renamed ones, are refused. Incremental lineage is kept in the
  `SQLAPP_TRANSFORM_STATE` table and changes with the rows; the name is reserved.
- Firebird has no TRUNCATE. `AUTO` replaces rows with DELETE and INSERT; explicit
  `TRUNCATE` is rejected. INCREMENTAL merges on the declared primary key.
- `lockTimeout` is rejected: lock waits follow the Jaybird transaction parameters
  of the connection (for example `isc_tpb_lock_timeout`). sqlapp takes no locks
  between runs, so callers coordinate writers of the outputs.
- Rows are staged in global temporary tables (`ON COMMIT PRESERVE ROWS`) whose rows
  are private to the connection. The tables are dropped after each model.
  Values that would change when cast to the output type are refused, including
  text whose trailing blanks Firebird ignores in comparisons.
- Because DDL cannot be rolled back, a view whose existing columns would change is
  refused before `CREATE OR ALTER VIEW` runs; new trailing columns are allowed.
  Changed table columns or primary keys and view/table kind changes are refused;
  `rebuildStructure` and tree steps are not supported. Tables with user triggers,
  incoming foreign keys, computed or identity columns, or an external file are
  refused.
- Supported declared types: BOOLEAN, SMALLINT, INT, BIGINT, REAL, DOUBLE, DECIMAL,
  NUMERIC, CHAR, VARCHAR, VARBINARY, DATE, TIME and TIMESTAMP, plus TIME and
  TIMESTAMP WITH TIME ZONE on Firebird 4.0 and later. Text and binary columns need
  a length. Identifiers hold 31 bytes on Firebird 3.0 and 63 characters on 4.0 and
  later. VIEW models need parameter-free SQL. Firebird cannot describe an untyped
  parameter, so bound parameters are cast to a type taken from their value. Names
  are always quoted.
- A failed or uncertain publication raises `FirebirdModelPublicationException`
  with its outcome; review the output and its lineage before retrying.

The container tests run against Firebird 3.0.10, 4.0.2 and 5.0.

## Informix models {#informix-models}

IBM Informix 12.10 and later (`sqlapp-core-informix`) run VIEW, TABLE and
INCREMENTAL models from the same command and Gradle task. In a logged database
Informix DDL is transactional, so created outputs, ownership rows, rows, lineage
and data tests commit or roll back as one transaction.

- The database must be logged (`CREATE DATABASE ... WITH LOG`) and not MODE ANSI.
  Connect with `DELIMIDENT=Y`, because every identifier is quoted, for example
  `jdbc:informix-sqli://host:9088/mart:INFORMIXSERVER=informix;DELIMIDENT=Y`.
- `schema` is the owner. Without it, outputs are owned by the connected user.
  Table names are unique in an Informix database whatever their owner.
- Informix has no object comments. Ownership and lineage are kept in the
  `SQLAPP_TRANSFORM_STATE` table: one row per output with its name, the
  `systables.tabid` sqlapp created and the incremental lineage. A relation
  without a matching row is refused. The name is reserved.
- The same rows are the run locks: a run locks one row per output in one order,
  so sqlapp runs that write the same outputs exclude each other. Other writers are
  not blocked. `lockTimeout` sets `SET LOCK MODE TO WAIT` in whole seconds
  (3 by default); the previous lock mode is restored after the run.
- `AUTO` replaces rows with DELETE and INSERT. Explicit `TRUNCATE` is rejected:
  Informix allows no statement after TRUNCATE in a transaction. INCREMENTAL merges
  on the declared primary key.
- Rows are staged in temporary tables (`WITH NO LOG`). Values that would change
  when cast to the output type are refused, including text Informix would
  truncate and text whose trailing blanks it ignores in comparisons.
- Informix has no `CREATE OR REPLACE VIEW`. A view is dropped and created again in
  the run, with column names taken from the query. Its existing columns must stay
  (new trailing columns are allowed), and its privileges are granted again.
  Views with dependent views (DROP VIEW would drop them), column-level privileges,
  or privileges granted by another user are refused.
- Changed table columns or primary keys and view/table kind changes are refused;
  `rebuildStructure` and tree steps are not supported. Tables with triggers,
  incoming foreign keys, SERIAL columns, fragmentation or RAW (non-logging)
  tables are refused.
- Supported declared types: BOOLEAN, SMALLINT, INT, BIGINT, REAL, DOUBLE, DECIMAL,
  NUMERIC, CHAR, VARCHAR (at most 255), LONGVARCHAR (`LVARCHAR`), NCHAR, NVARCHAR,
  DATE, TIME, DATETIME and TIMESTAMP. Text columns need a length. A declared
  `DECIMAL` without a scale gets scale 0, because Informix `DECIMAL(p)` is
  floating point; undeclared floating-point decimal results are refused. VIEW
  models need parameter-free SQL, and bound parameters are cast to a type taken
  from their value. Identifiers hold 128 bytes.
- Informix offers no lookup of a past transaction outcome, so evidence has no
  `transactionId`; a lost commit acknowledgement must be reconciled manually.

The container tests run against Informix 12.10.FC12, 14.10.FC9 and 15.0.1.0.3.

## Vertica models {#vertica-models}

Vertica 25.1 and later (`sqlapp-core-vertica`) run VIEW, TABLE and INCREMENTAL
models from the same command and Gradle task. Vertica commits the open
transaction with every DDL statement, so the run uses an auto-commit connection:
each DDL statement commits, and the rows and incremental lineage of each model
are published together in one model-owned DML transaction. A later model or
data-test failure keeps the models published before it.

- Without `schema`, outputs go to the current schema of the connection (the first
  schema of its search path, for example `jdbc:vertica://host:5433/VMart?SearchPath=mart`).
  Vertica compares names without case, also quoted ones: a model named `order`
  refers to an existing `"Order"`.
- Each output carries a comment such as `sqlapp-vertica-table:1 id=<hash> owner=<uuid>`
  (`sqlapp-vertica-view:1 id=<hash>` for views). Relations without the marker,
  or renamed ones, are refused. `CREATE OR REPLACE VIEW` drops the comment of a
  view, so sqlapp writes the marker again after each replacement; if that fails,
  the error names the `COMMENT ON VIEW` statement to run. Incremental lineage is
  kept in a `SQLAPP_TRANSFORM_STATE` table in the schema of the output and changes
  with the rows; the name is reserved.
- `AUTO` replaces rows with DELETE and INSERT. Explicit `TRUNCATE` is rejected:
  Vertica commits TRUNCATE at once, apart from the lineage. INCREMENTAL merges on
  the declared primary key.
- `lockTimeout` sets `ALTER SESSION SET LockTimeout` in whole seconds while each
  model builds, and the session value is restored afterwards. Without it the
  session value applies. sqlapp takes no locks between runs, so callers
  coordinate writers of the outputs.
- Rows are staged in local temporary tables (`ON COMMIT PRESERVE ROWS`), which
  are dropped after each model. Values that would change when cast to the output
  type are refused, including text Vertica would truncate and numbers or times it
  would round.
- Because DDL cannot be rolled back, a view whose existing columns would change is
  refused before `CREATE OR REPLACE VIEW` runs; new trailing columns are allowed.
  Its grants are kept. A compatible table keeps its projections, grants and
  dependent views. Changed table columns or primary keys and view/table kind
  changes are refused; `rebuildStructure` and tree steps are not supported.
  Temporary, flex and external tables, tables with immutable rows, live aggregate
  projections, identity or AUTO_INCREMENT columns, SET USING or DEFAULT USING
  columns, incoming foreign keys or access policies are refused.
- Supported declared types: BOOLEAN, TINYINT, SMALLINT, INT, BIGINT (all stored as
  Vertica's 64-bit INTEGER), REAL, FLOAT, DOUBLE (stored as DOUBLE PRECISION),
  DECIMAL, NUMERIC, CHAR, VARCHAR and BINARY, VARBINARY (at most 65000 bytes),
  LONGVARCHAR, LONGVARBINARY, DATE, TIME, TIMESTAMP and TIME and TIMESTAMP WITH
  TIME ZONE. Text and binary lengths are bytes and must be declared. Convert UUID
  values to text in the model SELECT.
  Identifiers hold 128 bytes. VIEW models need parameter-free SQL. Vertica cannot
  describe an untyped parameter, so bound parameters are cast to a type taken
  from their value. Names are always quoted.
- A failed or uncertain publication raises `VerticaModelPublicationException`
  with its outcome; review the output and its lineage before retrying.

The container tests run against Vertica 25.1.0. Earlier Vertica versions are
refused, because no public image of them is available to test against.

## SAP ASE models {#sap-ase-models}

SAP ASE 16.0 and later (`sqlapp-core-sybase`) run VIEW, TABLE and INCREMENTAL
models from the same command and Gradle task. ASE rolls back DDL only when the
database option `ddl in tran` is set, so the run uses an auto-commit connection:
each DDL statement commits, and the rows, ownership record and incremental
lineage of each model are published together in one model-owned DML
transaction. A later model or data-test failure keeps the models published
before it.

- Outputs are tables and views of the connected user in the current database of
  the connection, for example `jdbc:jtds:sybase://host:5000/mart`. A model with
  `schema` is refused, and so is `tempdb`.
- ASE has no table comments. Ownership and lineage are kept in the
  `SQLAPP_TRANSFORM_STATE` table: one row per output with its name, the
  `sysobjects.id` sqlapp created, its kind and the incremental lineage. A relation
  without a matching row is refused, also one dropped and created again outside
  sqlapp, because it gets a new id. The name is reserved.
- `AUTO` replaces rows with DELETE and INSERT. Explicit `TRUNCATE` is rejected.
  INCREMENTAL merges on the declared primary key.
- `lockTimeout` sets `set lock wait` in whole seconds for the run, and the session
  value is restored afterwards. sqlapp takes no locks between runs, so callers
  coordinate writers of the outputs.
- The model SELECT runs once, as a derived table, into a session temporary table
  (`#...`), so it cannot end with ORDER BY; outputs keep no row order. The table
  is dropped after each model. Values that would change when cast to the output
  type are refused, including text ASE would truncate and decimals it would round.
  ASE removes trailing blanks from VARCHAR and trailing zero bytes from VARBINARY
  values when it stores them; such values are refused too. Trim them or convert
  them to CHAR or BINARY in the model SELECT.
- Because DDL cannot be rolled back, a view whose existing columns would change is
  refused before `CREATE OR REPLACE VIEW` runs; new trailing columns are allowed.
  A replaced view keeps its object id. A compatible table keeps its
  indexes, grants and dependent views. Changed table columns or primary keys and
  view/table kind changes are refused; `rebuildStructure` and tree steps are not
  supported. Tables with triggers, incoming foreign keys, or identity or computed
  columns are refused.
- Supported declared types: BOOLEAN (`BIT`, which ASE keeps NOT NULL, so a
  declared BOOLEAN column must be `notNull`), TINYINT, SMALLINT, INT, BIGINT and
  their unsigned forms, REAL, FLOAT, DOUBLE, DECIMAL, NUMERIC, MONEY, SMALLMONEY,
  CHAR, VARCHAR, NCHAR, NVARCHAR, BINARY, VARBINARY, DATE, TIME (`TIME`, or
  `BIGTIME` with more than 3 fractional digits), DATETIME, SMALLDATETIME and
  TIMESTAMP (`BIGDATETIME`). Text and binary columns need a length. Undeclared
  columns keep the exact ASE type of the result, such as `UNIVARCHAR` or
  `BIGTIME`. Identifiers hold 255 characters and must not contain brackets. VIEW
  models need parameter-free SQL, and bound parameters are cast to a type taken
  from their value.
- A failed or uncertain publication raises `SybaseModelPublicationException`
  with its outcome; review the output and its ownership record before retrying.

The container tests run against SAP ASE 16.0 SP03 with jTDS 1.3.1. Earlier ASE
versions are refused, because they have no `CREATE OR REPLACE VIEW`.

## Cloud Spanner models {#cloud-spanner-models}

Cloud Spanner GoogleSQL databases (`sqlapp-core-spanner`) run VIEW, TABLE and
INCREMENTAL models from the same command and Gradle task. Spanner runs DDL
outside transactions, so the run uses an auto-commit connection: sqlapp creates
an output first, then publishes its rows, its ownership record and its
incremental lineage in one read-write transaction per model. A later model or
data-test failure keeps the models published before it.

- Outputs live in the default schema of the database in the JDBC URL. A model
  with `schema` is refused, and so are databases that use the PostgreSQL
  interface. Names are case-insensitive, hold 128 characters and must not
  contain backquotes.
- Spanner has no comments and no object ids. Ownership and lineage are kept in
  the `SQLAPP_TRANSFORM_STATE` table, which holds one row per output. Every table
  that sqlapp creates also gets one `HIDDEN` column named after a creation
  token that the row records. It is `SQLAPP_ROW_<token>`, a generated UUID key,
  when the model has no primary key, and `SQLAPP_TABLE_<token>` otherwise.
  `SELECT *` does not return it. A table without a matching row is refused, and
  so is one dropped and created again outside sqlapp. A view has no such column,
  so a view is owned by its row alone. These names are reserved.
- Spanner has no temporary tables. A TABLE build deletes the rows and runs the
  model query once, in an `INSERT ... SELECT` within the same transaction.
  INCREMENTAL merges with `INSERT OR UPDATE` on the declared primary key. The
  rows are therefore never staged. Explicit `TRUNCATE` and `lockTimeout` are
  rejected, because Spanner aborts and retries conflicting transactions instead
  of waiting for locks. sqlapp takes no locks between runs.
- **Mutation limit.** Spanner commits at most 80,000 mutations in one
  transaction, secondary indexes included. sqlapp estimates the mutations of each
  build from the rows it deleted and wrote. Each deleted row counts once, plus
  once per secondary index. Each written row counts its columns, plus the key
  and stored columns of each index. When the estimate exceeds the limit, sqlapp
  refuses the build and rolls the transaction back. It never splits a model over
  several commits. Reduce the rows, columns or indexes of one build, or split the
  model. A new table whose first build fails is dropped again.
- Values that would change in the conversion to a declared type stop the
  transaction with `ERROR()`, for example rounded NUMERIC scale, out-of-range
  INT or a FLOAT64 that NUMERIC would round. Spanner refuses text and bytes
  longer than the column, NULL in NOT NULL columns and duplicate keys itself.
  The query may evaluate a volatile expression again inside such a check.
- Spanner resolves view queries in strict name resolution mode, so every column
  in a VIEW model must be qualified with its table or alias, such as `t.id`.
  Views are created with `SQL SECURITY INVOKER`. Because DDL cannot be rolled
  back, a view whose existing columns would change is refused before
  `CREATE OR REPLACE VIEW` runs; new trailing columns are allowed. VIEW models
  need parameter-free SQL.
- Changed table columns or primary keys and view/table kind changes are refused;
  `rebuildStructure` and tree steps are not supported. Interleaved tables, tables
  with interleaved children, incoming foreign keys, row deletion policies, or
  generated or identity columns are refused.
- Supported declared types: BOOLEAN (`BOOL`), TINYINT, SMALLINT, INT and BIGINT
  (`INT64`, range-checked), REAL (`FLOAT32`), FLOAT and DOUBLE (`FLOAT64`),
  DECIMAL and NUMERIC (`NUMERIC`, at most 29 digits before and 9 after the decimal
  point), VARCHAR and NVARCHAR (`STRING`), VARBINARY (`BYTES`), DATE, TIMESTAMP and
  JSON, which cannot be a key. Undeclared columns are nullable and keep the
  Spanner type of the result; STRING and BYTES become `STRING(MAX)` and
  `BYTES(MAX)`. ARRAY, STRUCT and other types are refused. Bound parameters are
  cast to a type taken from their value.
- A failed or uncertain publication raises `SpannerModelPublicationException`
  with its outcome; review the output and its ownership record before retrying.

The container tests run against the Cloud Spanner emulator only. The emulator does not
enforce the mutation limit, and it runs one read-write transaction at a time; the
limit and the count of index mutations follow the Spanner documentation but are
not verified against the service.

## Databricks models {#databricks-models}

Databricks Runtime 13.3 and later and Databricks SQL warehouses
(`sqlapp-core-databricks`) run VIEW, TABLE and INCREMENTAL models on Unity
Catalog Delta tables from the same command and Gradle task. Ordinary Delta
tables have no transactions across statements, so the run uses an auto-commit
connection and publishes each model with one statement, which Delta commits
atomically. A later model or data-test failure keeps the models published
before it.

- Outputs are created in the current catalog, in the model `schema` or the
  current schema of the connection. Names are case-insensitive.
- Ownership and incremental lineage are kept in the comment of the output, which
  starts with `sqlapp-transform:1:`. A relation without it is refused. sqlapp
  replaces the comment of the outputs it manages.
- A new table without declared columns is created with
  `CREATE TABLE ... AS SELECT`. A new table with declared columns is created
  first and dropped again when its first build fails. An existing table is
  replaced with one `INSERT OVERWRITE`, which keeps its grants, properties,
  constraints and history.
  INCREMENTAL merges with one `MERGE` on the declared primary key. Explicit
  `DELETE` and `TRUNCATE` replacement and `lockTimeout` are rejected; a
  conflicting Delta commit fails instead of waiting. sqlapp takes no locks
  between runs, so callers coordinate writers of the outputs.
- Delta rounds decimals and truncates fractions when it stores a value in a
  narrower column. sqlapp converts every declared column in the statement and
  stops it with `raise_error` when converting back does not give the original
  value, or when text or binary values are longer than the declared length.
  Primary keys are informational in Unity Catalog, so duplicate keys stop the
  statement too. NULL in a NOT NULL column is refused by Delta. The query may
  evaluate a volatile expression again inside such a check.
- A full refresh of an incremental table clears its lineage first and records the
  new lineage after the rows are published. A failure in between keeps the rows
  and leaves a table that the next incremental run refuses until a full refresh
  succeeds.
- Databricks resolves view columns when a view is read, so replacing a view that
  changes its existing columns would break dependent views without an error. Such
  a view is refused before `CREATE OR REPLACE VIEW` runs; new trailing columns are
  allowed. VIEW models need parameter-free SQL.
- Changed table columns and view/table kind changes are refused;
  `rebuildStructure` and tree steps are not supported. Non-Delta tables,
  materialized views, streaming tables, and tables with identity or generated
  columns are refused.
- Supported declared types: BOOLEAN, TINYINT, SMALLINT, INT, BIGINT, REAL
  (`FLOAT`), FLOAT and DOUBLE (`DOUBLE`), DECIMAL and NUMERIC (`DECIMAL`, default
  precision 10 and scale 0), VARCHAR, NVARCHAR, CLOB and NCLOB (`STRING`, with the
  declared length checked), VARBINARY, BINARY and BLOB (`BINARY`), DATE,
  TIMESTAMP (`TIMESTAMP_NTZ`) and TIMESTAMP WITH TIME ZONE (`TIMESTAMP`).
  Undeclared columns keep the type of the query result. Bound parameters are cast
  to a type taken from their value.
- A statement that fails without an answer from the server, for example on a lost
  connection or a timeout, may have committed. It raises
  `DatabricksModelPublicationException` with outcome `COMMIT_UNCERTAIN`. A
  lineage comment that could not be written after the rows were published raises
  outcome `PUBLISHED_CLEANUP_FAILED`. Review the output before retrying.

The live tests run against a Databricks SQL serverless warehouse (DBSQL
2026.49), each in a new disposable schema; see the module README.

## HiRDB models {#hirdb-models}

HiRDB Version 10 supports `VIEW`, `TABLE` and `INCREMENTAL` through the same
model configuration. The local live tests use HiRDB 10-00 and Type4 JDBC 10-00.

- Use an auto-commit connection and one output schema per run. Each table's rows
  and incremental lineage publish in one DML transaction. DDL commits separately,
  and a later model failure leaves earlier models published.
- TABLE and INCREMENTAL accept comment-template parameters. Use explicit casts
  where the JDBC driver needs type information. Incremental models require declared
  columns and a primary key; composite and key-only keys are supported. The
  `isIncremental` parameter controls self-reference in the query as on other engines.
  Matching keys are replaced, while rows absent from the staged query remain.
  Duplicate or null keys fail and roll back the publication.
- The first incremental run creates the reserved `SQLAPP_TRANSFORM_STATE` table.
  Its fingerprint changes in the same transaction as the rows. Missing or changed
  lineage requires `fullRefresh`; publishing the output as an ordinary TABLE
  clears its incremental lineage. A colliding unmanaged state table is refused.
- VIEW requires parameter-free SQL. HiRDB has no in-place view replacement, so
  sqlapp validates a probe view before DROP/CREATE. A changed view with dependent
  views or explicit grants is refused; an exactly unchanged definition is retained.
  When recreation fails, sqlapp restores the original definition where possible.
  This operation is not atomic; failed restoration requires reconciliation.
- AUTO and DELETE replacement are supported. TRUNCATE, `lockTimeout`,
  `rebuildStructure`, tree steps, changed table columns and view/table kind changes
  are refused. Callers coordinate concurrent runs, other output writers and view
  dependency or grant changes. A failed first publication can leave an empty owned
  output table and the lineage table because their DDL has already committed.

Supported table types, ownership markers and verification details are recorded in
the [HiRDB module guide](../../sqlapp-core-hirdb/README.md#transform).
