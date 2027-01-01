# Test-data generator YAML and MVEL reference

[Data processing](README.md) · [Test-data generation](test-data-generation.md) · [Validation and reproducibility](generator-reproducibility.md)

Concise reference for authoring, editing and validating generator configurations
in YAML or JSON (including AI-assisted workflows).

## Recommended YAML workflow

1. **Generate initial YAML templates** from a live database or an exported
   Schema XML file (`targetFile`):

   ```groovy
   tasks.register('generateDataConfig', dev.sqlapp.gradle.plugins.GenerateDataConfigTask) {
       // Use either dataSource or targetFile (Schema XML) for offline generation.
       targetFile = file('schema/catalog.xml')
       outputDirectory = file('src/main/generator')
       fileType = 'YAML'
       overwriteMode = 'SKIP'
       minimal.set(true)
       generatorConfigFactory {
           withSchemaName = true
           rowAmplificationFactor = { table -> 100 }
       }
   }
   ```

2. **Edit the YAML files** to adjust row counts, bounds, lookups and formatting.
3. **Preview and check diagnostics** before inserting (either against a live
   database or offline against an exported Schema XML `targetFile`):

   ```groovy
   tasks.register('previewData', dev.sqlapp.gradle.plugins.GenerateDataTask) {
       // Use either dataSource or targetFile (Schema XML) for offline preview.
       targetFile = file('schema/catalog.xml')
       directory = file('src/main/generator')
       includes.add('**/*.yaml')
       preview.set(true)
       previewLimit.set(10)
       previewReportFile.set(layout.buildDirectory.file('reports/generator-preview.json'))
       failOnPreviewDiagnostics.set(true)
       randomSeed.set(42L)
       baseTime.set('2026-01-02T03:04:00')
   }
   ```

   When `targetFile` is used without a database connection (`preview=true` is
   required), `startValueSql` and `queries` lookups are skipped and recorded in
   `notes`, while file lookups, expressions, bounds and schema diagnostics run
   against the Schema XML.

4. **Insert data** by running `GenerateDataTask` with `preview.set(false)`
   (the default).

## Configuration structure

A configuration file (`*.yaml`, `*.yml`, `*.json`, `*.toml`, `*.xlsx`) maps to
`TableGeneratorConfig`. A bundled JSON Schema is available at
`dev/sqlapp/data/db/command/generator/table-generator-config.schema.json` in
`sqlapp-command` ([table-generator-config.schema.json](../../sqlapp-command/src/main/resources/dev/sqlapp/data/db/command/generator/table-generator-config.schema.json)).

### Table-level fields

| Field | Purpose | Notes |
|---|---|---|
| `schemaName` | Target schema name | Optional only when `name` resolves uniquely among selected tables. |
| `name` | Literal target table name | Dots are not split into schema qualifiers. |
| `randomSeed` | Deterministic seed (`Long`) | Optional; command `randomSeed` overrides this value. |
| `baseTime` | Fixed `LocalDateTime` (`"2026-01-02T03:04:00"`) | Optional; exposed as `_baseTime`. Command `baseTime` overrides this value. |
| `locale` | Language tag such as `ja-JP` for column generators | Optional; defaults to the command `dataLocale`. |
| `filter` | Restricts realistic test data, such as `address.region: [東京都]` ([guide](realistic-test-data.md#use-only-some-of-the-data)) | Optional; defaults to the command `dataFilter`. |
| `dataSourceExpression` | MVEL expression returning an `Iterable` | Typically `iterator(100)`. Runs **per row** returned by `startValueSql`. |
| `columnMappingExpression` | MVEL expression returning a `Map` or `null` | Maps each item of `dataSourceExpression` onto the generated row. |
| `startValueSql` | SQL producing seed/parent rows | One row gives `N` generated rows for `iterator(N)`. |
| `initializeSql` / `finalizeSql` | Lifecycle SQL hooks | Skipped in `preview=true`. |
| `startCountSql` / `finishCountSql` | Diagnostic count queries | Skipped in `preview=true`. |
| `insertSql` | Custom INSERT SQL | Omit to use schema-generated INSERT (and keep `AUTO`/`NATIVE` bulk insert eligible). |
| `columns` | Map of column name to column rules | Matched case-insensitively. |
| `queries` | Map of group name to `QueryGeneratorConfig` | Loaded once per run into memory; use `ORDER BY` for repeatability. |
| `files` | Map of group name to `FileGeneratorConfig` | Loaded once per run into memory. |

> Note: If omitted inside a `columns`, `queries`, or `files` entry, `name` /
> `generationGroup` / `lookupGroup` is inferred from the map key. `queries`
> entries also accept `lookupGroup` as an alias for `generationGroup`.

### Column-level fields (`columns.<name>`)

| Field | Purpose |
|---|---|
| `name` | Column name. |
| `dataType` | Canonical sqlapp `DataType` name. |
| `lookupGroup` | References one key in `queries` or `files` (must be unambiguous). |
| `generator` | Realistic value such as `person.fullName`; needs `sqlapp-testdata` ([guide](realistic-test-data.md)). |
| `minValue` | MVEL expression for the initial/lower bound. |
| `maxValue` | MVEL expression for the **exclusive** upper bound (`min <= x < max`). Reaching `maxValue` wraps around to `minValue` (or the first generated value). |
| `nextValue` | MVEL expression evaluated for each generated row. |
| `formatExpression` | MVEL post-processing expression; receives `_value`. |
| `values` | Candidate list cycled by generation index (`i % size`) by default. |
| `nullRate` | Optional probability (`0.0` to `1.0`) of emitting `null` (skips `formatExpression`; deterministic with `randomSeed`). |
| `valueSelectionStrategy` | Optional selection mode for `values`: `NEXT_VALUE` (default cyclic) or `RANDOM`. |
| `valueWeights` | Optional non-negative numeric weights matching `values` for weighted random selection (deterministic with `randomSeed`). |

**Value precedence** (highest to lowest):

1. `lookupGroup` (Query or File lookup)
2. `generator` (realistic test data)
3. `values` (cyclic candidate list)
4. `nextValue` (MVEL expression, wrapped at `maxValue` when set)
5. `startValueSql` / `minValue` carried as-is

`formatExpression` runs after value generation. `columnMappingExpression` (at the
table level) is merged onto the row after generation.

### Lookup-level fields (`queries.<group>` / `files.<group>`)

- **Query (`queries`)**: key and `generationGroup` identify the group; requires
  `selectSql`, `limit > 0`, `offset >= 0`, `selectionStrategy` (`NEXT_VALUE` or
  `RANDOM`), optional `columnMappingExpression` and
  `selectionStrategyWeightExpression`.
- **File (`files`)**: key and `lookupGroup` identify the group; requires
  `dataSourceExpression` returning an `Iterable<Map<String, Object>>`,
  `limit > 0`, `offset >= 0`, `selectionStrategy`, optional
  `columnMappingExpression` and `selectionStrategyWeightExpression`.

> Note the field name difference: queries use `generationGroup`, whereas columns
> and file lookups use `lookupGroup`.

## MVEL context variables

| Variable | Available in | Meaning |
|---|---|---|
| `_index` | `nextValue`, `formatExpression` | Zero-based overall generated input index. |
| `_row_number` | `nextValue`, `formatExpression` | Zero-based index of the current `startValueSql` row. |
| `_previous` | `nextValue`, `formatExpression` | Map of previous row values (or initial/start values on the first row). |
| `_min` / `_max` | `nextValue`, `formatExpression` (`_min` also in `maxValue`) | Evaluated `minValue` / `maxValue` maps keyed by column name. |
| `_value` | `formatExpression` | Current column value before formatting. |
| `_baseTime` | All expressions | `LocalDateTime` supplied via command/task `baseTime` (or `null`). |
| `schemaName`, `tableName` | `dataSourceExpression` | Target table identity. |

## Built-in MVEL helper functions

Registered automatically from `GeneratorMvelUtils` and `MvelUtils`:

- **Sources**: `iterator(long n)`, `fileIterator(path)`,
  `fileIterator(path, filterExpr)`, `fileIteratorRecursive(path)`,
  `fileIteratorRecursive(path, filterExpr)`
- **Seeded random** (controlled by `randomSeed`): `nextInt(bound)`,
  `nextInt(origin, bound)`, `nextLong(bound)`, `nextLong(origin, bound)`,
  `nextDouble(bound)`, `nextDouble(origin, bound)`, `nextFloat(bound)`,
  `nextFloat(origin, bound)`, `nextHex(len)`, `nextAlpha(len)`,
  `nextAlphaNumeric(len)`, `nextUUID()`
- **Date/time**: `addMilliSeconds(date, n)`, `addSeconds(date, n)`,
  `addMinutes(date, n)`, `addHours(date, n)`, `addDays(date, n)`,
  `addMonths(date, n)`, `addYears(date, n)`, `formatDate(date, format)`,
  `truncateTime(date)`, `truncateMillisecond(date)`, `beginningOfYear(date)`,
  `beginningOfQuarter(date, accountingPeriod)`, `sunday(date)`, `monday(date)`
- **General**: `isEmpty(obj)`, `isNotEmpty(obj)`, `isBlank(obj)`,
  `isNotBlank(obj)`, `coalesce(args...)`, `reverse(str)`, `isIterable(obj)`

### MVEL caveats

- Keep runtime argument types stable at each overloaded method call site (MVEL
  2.5.2 caches the overload chosen on first evaluation).
- Prefer `nextUUID()` over `java.util.UUID.randomUUID()` and `_baseTime` over
  `LocalDateTime.now()` for repeatable datasets.

## Key command and Gradle task options

| Option | Command / Task | Default | Purpose |
|---|---|---|---|
| `preview` | `GenerateDataInsertCommand` / `GenerateDataTask` | `false` | Generate samples without INSERT or lifecycle SQL hooks. |
| `previewLimit` | `GenerateDataInsertCommand` / `GenerateDataTask` | `10` | Maximum sample rows per table configuration. |
| `previewReportFile` | `GenerateDataInsertCommand` / `GenerateDataTask` | `null` | Write structured preview rows, diagnostics and notes as JSON or YAML (`.yaml`/`.yml`). |
| `failOnPreviewDiagnostics` | `GenerateDataInsertCommand` / `GenerateDataTask` | `false` | Fail preview execution when any schema diagnostic is detected. |
| `targetFile` | `GenerateDataInsertCommand` / `GenerateDataTask` | `null` | Schema XML file for offline validation and preview (`preview=true` required). |
| `maxRowsPerTable` | `GenerateDataInsertCommand` / `GenerateDataTask` | `null` | Optional hard cap on generated rows per table. |
| `allowCustomSqlHooks` | `GenerateDataInsertCommand` / `GenerateDataTask` | `true` | `false` rejects custom `initializeSql`, `finalizeSql`, and `insertSql`. |
| `allowedDataDirectory` | `GenerateDataInsertCommand` / `GenerateDataTask` | `null` | Restricts `fileIterator` / `fileIteratorRecursive` to paths inside this directory. |
| `minimal` | `GenerateDataConfigCommand` / `GenerateDataConfigTask` | `false` | `true` omits sample dummy lookups (`Group1`, `FileGroup1`) and boilerplate SQL (`insertSql`, `startCountSql`, `finishCountSql`). |
| `randomSeed` | `GenerateDataInsertCommand` / `GenerateDataTask` | `null` | Deterministic seed for lookups and built-in random helpers. |
| `baseTime` | `GenerateDataInsertCommand` / `GenerateDataTask` | `null` | Fixed `LocalDateTime` exposed as `_baseTime`. |
| `dataLocale` | All generator commands and tasks | `null` | Language tag of realistic test data; the JVM default locale when omitted. |
| `dataFilter` | `GenerateDataInsertCommand` / `GenerateDataTask`, file and Tree JSONL output | `null` | Restricts realistic test data in configurations without `filter`. |
| `countRowsBeforeInsert` | `GenerateDataInsertCommand` / `GenerateDataTask` | `true` | `false` skips pre-counting sources for faster start on large inputs. |
| `insertMethod` | `GenerateDataInsertCommand` / `GenerateDataTask` | `JDBC_BATCH` | `JDBC_BATCH`, `AUTO`, or `NATIVE`. |
| `dmlBatchSize` / `batchesPerCommit` | `GenerateDataInsertCommand` / `GenerateDataTask` | `500` / `Long.MAX_VALUE` | Batch and intermediate commit cadence. |
| `overwriteMode` | `GenerateDataConfigCommand` / `GenerateDataConfigTask` | `OVERWRITE` | `OVERWRITE`, `SKIP`, `BACKUP`, or `FAIL`. |

## Preview diagnostic codes

When `preview=true`, `GeneratorPreviewValidator` reports advisory diagnostics
(and fails the run when `failOnPreviewDiagnostics=true`):

- `NULL_FOR_NOT_NULL`: explicit `null` for a `NOT NULL` column.
- `UNCONFIGURED_REQUIRED_COLUMN`: `NOT NULL` column without a default is absent
  from the generated sample (skipped Query lookups in offline mode are excluded).
- `INCOMPATIBLE_VALUE_TYPE`: sample value cannot be converted to the column's
  declared numeric, date/time, UUID, or boolean type.
- `CHARACTER_LENGTH_EXCEEDED`: String code-point count exceeds declared
  `CharacterSemantics.Char` length.
- `NUMERIC_INTEGER_DIGITS_EXCEEDED` / `NUMERIC_SCALE_EXCEEDED`: exact decimal
  sample exceeds declared precision or scale.
- `DUPLICATE_UNIQUE_KEY`: duplicate primary-key or unique-key tuple detected
  across preview samples for the same table.

## Tree JSONL output for TreeInsert

For single-rooted parent/child hierarchies (such as `ORDERS` -> `ORDER_DETAILS`
-> `DETAIL_NOTES`), `GenerateDataTreeJsonlCommand` / `GenerateDataTreeJsonlTask`
writes one nested JSON object per root row into a UTF-8 JSONL file (works
offline with `targetFile` Schema XML or online with `dataSource`). By default,
`omitIdentityColumns=true` and `omitTreeForeignKeys=true` omit DB-generated
identity keys and parent-propagated foreign keys so `InsertDataTreeJsonlCommand`
/ `InsertDataTreeJsonlTask` (backed by `JdbcTreeDataSession`) can insert the
JSONL file and propagate generated parent keys automatically.

## Flat file output (CSV, TSV, JSONL)

`GenerateDataFileCommand` / `GenerateDataFileTask` writes one flat file per
table into `outputDirectory` (`outputFileType`: `CSV` default, `TSV`, or
`JSONL`), working offline with `targetFile` Schema XML or online with
`dataSource`. Tables are generated in `TableOrder.CREATE` (parent-before-child)
order and generated parent key columns are propagated to child foreign-key
lookups (up to `parentKeyCacheLimit`, default `100000`) and 1:1 PK-FK child
tables. DB-generated `IDENTITY` keys and self-referencing or cyclic foreign keys
are not resolved by flat file output; use Tree JSONL or direct DB INSERT for
those cases.
