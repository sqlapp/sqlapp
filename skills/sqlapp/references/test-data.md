# Generate test data

Write generation rules in YAML, preview the rows without a database, and insert them into
a development or test database. Follow the safety rules in [SKILL.md](../SKILL.md).

```text
Schema XML -> YAML templates -> edit -> offline preview -> approval -> insert -> check
```

Only the insert changes a database. Never use a production database as the target. Do not
copy real personal data into the rules: use invented names and `example.com` addresses.

## 1. Create the templates

Export the schema with `exportSchemaXml` as in [SKILL.md](../SKILL.md), or use the Schema
XML that the project already has. The plugin does not register the generator tasks, so
register them in the build:

```groovy
tasks.register('generateDataConfig', dev.sqlapp.gradle.plugins.GenerateDataConfigTask) {
    targetFile = layout.projectDirectory.file('schema/catalog.xml')
    outputDirectory = layout.projectDirectory.dir('src/main/generator')
    fileType = 'YAML'
    overwriteMode = 'SKIP' // the default, OVERWRITE, replaces edited rules
    minimal = true
}
```

Run `./gradlew generateDataConfig`. It writes one file for each table. Delete the files of
tables that need no rows, but keep the parents of the foreign keys, unless their rows
already exist.

## 2. Edit the rules

The templates fill text with random characters. Replace the rules of the columns that
matter to the user, and remove the others only when the column may be `NULL` or has a
default. Use the names as the Schema XML records them. A parent and its child:

```yaml
# src/main/generator/CUSTOMERS.yaml
schemaName: PUBLIC
name: CUSTOMERS
startValueSql: SELECT COALESCE(MAX(ID), 0) AS ID FROM PUBLIC.CUSTOMERS
dataSourceExpression: iterator(100)
columns:
  ID:
    nextValue: _previous.ID + 1
  NAME:
    nextValue: "'Customer ' + (_index + 1)"
  EMAIL:
    nextValue: "'customer' + (_index + 1) + '@example.com'"
    nullRate: 0.1
```

```yaml
# src/main/generator/ORDERS.yaml
schemaName: PUBLIC
name: ORDERS
startValueSql: SELECT COALESCE(MAX(ID), 0) AS ID FROM PUBLIC.ORDERS
dataSourceExpression: iterator(1000)
columns:
  ID:
    nextValue: _previous.ID + 1
  CUSTOMER_ID:
    lookupGroup: customer
  STATUS:
    values: [NEW, PAID, SHIPPED]
    valueSelectionStrategy: RANDOM
    valueWeights: [1, 2, 7]
  QUANTITY:
    nextValue: nextInt(1, 10)
  ORDERED_AT:
    nextValue: _baseTime.minusDays(nextInt(365))
queries:
  customer:
    selectSql: SELECT ID AS CUSTOMER_ID FROM PUBLIC.CUSTOMERS ORDER BY ID
    selectionStrategy: RANDOM
    limit: 1000
```

- `iterator(n)` makes `n` rows **for each row** that `startValueSql` returns. The examples
  return one row, so `n` is the number of rows.
- Leave out an identity column that the database fills, and its `startValueSql`.
- A lookup must return the column name of the child, here `CUSTOMER_ID`. For a composite
  key, select all its columns in one lookup, so that they come from the same row.
- `limit` is the number of lookup rows that are read. Lookups are kept in memory.
- `maxValue` is exclusive, and values start again at `minValue` when they reach it.
- `nextValue` and the other expressions are MVEL: text needs its own quotes inside the YAML
  quotes. Use the built-in random functions and `_baseTime` instead of `UUID.randomUUID()`
  and `now()`, so that a run can be repeated.

For realistic names, addresses, email addresses or card numbers, add
`dev.sqlapp:sqlapp-testdata` to the `runtimeClasspath` of the tasks, set
`dataLocale = 'ja-JP'`, `'en-US'` or `'zh-CN'`, and use for example `generator: person.fullName`,
`internet.email` or `address.postalCode` instead of `nextValue`. The values of one row
belong together. To use only some regions, add for example
`filter: { address.region: [東京都] }` to the table. See [realistic test data](https://sqlapp.dev/docs/data/realistic-test-data.html).

All fields and functions are in the
[generator reference](https://sqlapp.dev/docs/data/generator-reference.html).

## 3. Preview

```groovy
tasks.register('previewData', dev.sqlapp.gradle.plugins.GenerateDataTask) {
    targetFile = layout.projectDirectory.file('schema/catalog.xml')
    directory = layout.projectDirectory.dir('src/main/generator')
    includes.add('**/*.yaml')
    preview = true
    previewReportFile = layout.buildDirectory.file('reports/generator-preview.json')
    failOnPreviewDiagnostics = true
    randomSeed = 42L
    baseTime = '2026-01-02T03:04:00'
}
```

Run `./gradlew previewData` and read the report: the sample rows, the `diagnostics`, such
as a value that is too long or a duplicate key, and the `notes`.

- With `targetFile` no SQL runs. Lookups with `queries` are skipped and listed in the
  notes, so foreign key values are not checked here.
- A preview with a `dataSource` reads the lookups, but fails with `empty lookupGroup`
  while the parent table has no rows. The insert does not have this problem, because
  it fills the parents first.
- The preview shows 10 rows for each table. A duplicate that appears later is found only by
  the insert.

## 4. Insert after approval

```groovy
tasks.register('generateData', dev.sqlapp.gradle.plugins.GenerateDataTask) {
    dataSource {
        jdbcUrl = providers.environmentVariable('SQLAPP_TEST_JDBC_URL')
        username = providers.environmentVariable('SQLAPP_TEST_USER')
        password = providers.environmentVariable('SQLAPP_TEST_PASSWORD')
    }
    directory = layout.projectDirectory.dir('src/main/generator')
    includes.add('**/*.yaml')
    allowCustomSqlHooks = false
    randomSeed = 42L
    baseTime = '2026-01-02T03:04:00'
}
```

Show the user the target, the tables and the number of rows, and wait for approval. Then run
`./gradlew generateData`. Start with a small number of rows; raise it when the result is
right.

- Every run **adds** rows. To start again, the user must empty or recreate the tables.
- `allowCustomSqlHooks = false` rejects rules that bring their own SQL (`initializeSql`,
  `finalizeSql`, `insertSql`). Allow it only for SQL that the user has seen.
- For large volumes `insertMethod = 'AUTO'` uses the bulk insert of the database where it
  can.
- Set `batchesPerCommit` only when one transaction is too large: rows of earlier
  commits then stay after a failure.

Afterwards count the rows of each table and look at a few of them. Report the numbers.

## Other outputs

`GenerateDataFileTask` writes CSV, TSV or JSONL files instead of inserting, and
`GenerateDataTreeJsonlTask` nested JSON for parent and child tables. Both are described in
the generator reference.

## Guides

- [Test data generation](https://sqlapp.dev/docs/data/test-data-generation.html)
- [YAML and MVEL reference](https://sqlapp.dev/docs/data/generator-reference.html)
- [Reproducibility](https://sqlapp.dev/docs/data/generator-reproducibility.html)
