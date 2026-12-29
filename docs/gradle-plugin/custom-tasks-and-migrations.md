# Custom tasks and versioned migrations

[Task guide](README.md) · [Runtime and connection setup](getting-started.md)

This guide covers custom task registration, data export, file conversion, and
SQL execution. For the migration extension, planning, checksums, failure
recovery, and environment comparison, use [Versioned SQL migrations](versioned-migrations.md).

The plugin registers the names listed in the task guide. Other public task
classes are available for registration with a project-specific name. All task
types below are in `dev.sqlapp.gradle.plugins`; applying the plugin makes
those classes available to a Groovy build script.

The companion example registers `exportData`, `importData`, `toExcel`,
`toJson`, `toYaml`, `toCsv`, `generateDataConfig`, `generateData`,
and several query tasks. See the [example project map](example-project.md) for
the source locations and corresponding documentation.

For Excel generation templates, flexible value rules, and JDBC batch loading of
large test datasets, see the [test-data generator guide](../data/test-data-generation.md).

## Export table data

```groovy
import dev.sqlapp.gradle.plugins.ExportDataTask

tasks.register('exportCustomerData', ExportDataTask) {
    dataSource {
        jdbcUrl = providers.environmentVariable('SQLAPP_JDBC_URL')
        username = providers.environmentVariable('SQLAPP_DB_USER')
        password = providers.environmentVariable('SQLAPP_DB_PASSWORD')
    }
    includeSchemas.add('public')
    includeTables.add('customer')
    outputDirectory = layout.buildDirectory.dir('data/customer')
    outputFileType = 'csv'
    csvEncoding = 'UTF-8'
}
```

Run `./gradlew exportCustomerData`. This task reads table data from the
configured database. It also exposes `excludeSchemas`, `excludeTables`,
`fetchSize`, `sheetName`, `useSchemaNameDirectory` and `converters` for more
specialized export needs. See [Converters](../data/converters.md) for conversion
behavior. Exported rows are distinct from the metadata-only workflow in the
[schema guide](schema-sql-and-html.md).

## Convert saved data files

For typed Parquet export/import and conversion, use
`outputFileType = 'PARQUET'`; see [Parquet data files](../data/parquet.md)
for supported types, precision checks and dependency impact.

```groovy
import dev.sqlapp.gradle.plugins.ConvertDataTask

tasks.register('convertDataToJson', ConvertDataTask) {
    directory = layout.projectDirectory.dir('data/input')
    outputDirectory = layout.buildDirectory.dir('data/json')
    outputFileType = 'json'
    jsonIndentOutput = false
    recursive = false
    removeOriginalFile = false
}
```

Run `./gradlew convertDataToJson`. `directory` identifies the input directory;
`outputDirectory` identifies the destination. `includes` and `excludes` are
lists of input file patterns inherited from the directory task base class.
This task converts supported data files without a JDBC connection. The
example explicitly retains source files.

`jsonIndentOutput` defaults to `true`; set it to `false` for compact JSON objects.
Saved-data conversion still separates array rows with newlines in either mode.
It is also available on `GenerateHtmlDocsTask` and `UpdateDictionariesTask`.
The setting supports Gradle Configuration Cache. YAML and TOML formatting is
independent of this JSON setting.

## Scalar converter settings

Saved-data conversion and export accept declarative converter settings. They
support Configuration Cache: only settings and implementation classes are
retained; an independent registry is created during execution.

```groovy
converters {
    date { outputPattern = 'uuuu/MM/dd' }
    timestamp { outputPattern = 'uuuu/MM/dd HH:mm:ss' }
    booleanValues { trueString = 'true'; falseString = 'false' }
    string { trim = 'BOTH' }
    number { outputPattern = '#,##0.00'; locale = 'en-US'; roundingMode = 'HALF_UP' }
    forType(BigDecimal) { outputPattern = '0.000' }
    // Optional: a public no-argument converter with scalar setter parameters.
    register(String, dev.sqlapp.data.converter.StringConverter, [useIntern: 'true'])
}
```

Application order is defaults, category settings, exact type overrides, then
custom registrations. A custom registration replaces the converter for its exact
target type; register primitive types separately if needed. Exact type overrides
accept standard registered types; use custom registrations for other types. Duplicate custom
targets fail. Category settings also cover the corresponding primitive number
and Boolean types. Date covers LocalDate and SQL Date; time covers LocalTime,
OffsetTime and SQL Time; timestamp covers LocalDateTime, OffsetDateTime,
ZonedDateTime, Instant, Date, Timestamp and Calendar.

| Setting | Type | Default and meaning |
|---|---|---|
| `outputPattern` | `Property<String>` | Unset: keep the existing date/time or number format |
| `inputPatterns` | `ListProperty<String>` | Empty: retain date/time parser formats; nonempty replaces them |
| `locale` | `Property<String>` | Unset: retain existing behavior; explicit values are BCP 47 language tags |
| `zoneId` | `Property<String>` | Unset: retain existing behavior; date/time formatter zone override |
| `roundingMode` | `Property<String>` | Unset: retain the existing number formatter mode; otherwise a Java rounding-mode name |
| `trueString`, `falseString` | `Property<String>` | Unset: existing Boolean output, normally 1/0; setting one known word infers its partner |
| `trim` | `Property<String>` | Unset: unchanged; NONE, START, END or BOTH remove characters U+0000 through U+0020 |
| `useIntern` | `Property<Boolean>` | Unset: unchanged; optionally intern string results |
| `enumEmptyToNull` | `Property<Boolean>` | Unset: unchanged; enum empty-value conversion |

Each category accepts only applicable settings; invalid combinations fail with
the target type and property. Numeric formatting and parsing share one format.
Trim retains empty strings and does not remove full-width spaces. Boolean output
settings do not add custom input words. Date/time patterns use Java DateTimeFormatter.
Parser settings affect conversions through the registry; they do not replace
file-reader format detection or Schema column parsing.

Explicit converter settings control CSV/TSV value text in both commands, taking
precedence over column formatters. Without settings the previous column formatting
is retained. Excel string cells use the registry; its Boolean, number and date
cells retain native types and existing Excel styles. JSON, JSONL, YAML, XML and
Parquet output retain their existing typed serialization, independent of these
text formats. This configuration does not turn JSON numbers or Booleans into strings.

For advanced construction, use `registerFactory(TargetType, FactoryType, parameters)`.
The factory implements `ConverterFactory`, has a public no-argument constructor,
and receives the current registry plus an immutable string-to-string parameter map.
A factory can compose existing converters or construct a custom one. It must
return a non-null converter. Direct registration uses public setters with string,
primitive, boxed number/Boolean/Character, enum, BigDecimal or BigInteger values;
unknown or overloaded setters fail. Use a factory for other parameter types.
Use a class literal for plugin-provided implementations, or a fully qualified
class-name string for implementations on the task runtime classpath. Script-local
classes are not supported; package custom implementations as runtime dependencies.
No converter instances or configuration closures are retained for execution.


## Execute SQL files

```groovy
import dev.sqlapp.gradle.plugins.SqlExecuteTask

tasks.register('applyReviewedSql', SqlExecuteTask) {
    directory = layout.projectDirectory.dir('sql/reviewed')
    encoding = 'UTF-8'
    dataSource {
        jdbcUrl = providers.environmentVariable('SQLAPP_JDBC_URL')
        username = providers.environmentVariable('SQLAPP_DB_USER')
        password = providers.environmentVariable('SQLAPP_DB_PASSWORD')
    }
}
```

`./gradlew applyReviewedSql` executes the selected SQL against that database.
Unlike `generateSql`, this is a database-changing operation if the files contain
DDL or DML. Use versioned migrations when you need change-history tracking.
`SqlExecuteTask` also exposes `sqlText` for direct SQL and `placeholders`,
`placeholderPrefix` and `placeholderSuffix` for placeholder handling.

## Versioned migrations

See [Versioned SQL migrations](versioned-migrations.md#versioned-migrations).

### Concurrent migration execution

See [Versioned SQL migrations](versioned-migrations.md#concurrent-migration-execution).

### Failure diagnosis and recovery

See [Versioned SQL migrations](versioned-migrations.md#failure-diagnosis-and-recovery).

### Optional checksum validation

See [Versioned SQL migrations](versioned-migrations.md#optional-checksum-validation).

### Check the live schema before migration

See [Versioned SQL migrations](versioned-migrations.md#check-the-live-schema-before-migration).

## Compare migration state across environments

See [Versioned SQL migrations](versioned-migrations.md#compare-migration-state-across-environments).

## Additional task types

These classes are not registered under fixed names by `DbPlugin`. Their database
effects are listed in the [task reference](task-reference.md#public-task-types-without-fixed-names).

| Task type | Purpose |
|---|---|
| `ExportDataTask` | Export selected table rows to data files |
| `ImportDataTask` | Load data files into a database |
| `GenerateDataConfigTask` | Generate test-data configuration |
| `GenerateDataTask` | Generate test data |
| `ConvertDataTask` | Convert data files between supported formats |
| `ConvertGeneratorConfigTask` | Convert generator configuration files |
| `SqlExecuteTask` | Execute SQL text or files |
| `SqlQueryTask` | Execute SQL queries |
| `TableSqlExecuteTask` | Execute table-oriented SQL |
| `DropObjectsTask` | Drop selected database objects |
| `SynchronizeSchemaTask` | Synchronize schema objects |
| `MigrationDownTask` | Execute down migration |
| `MigrationSeriesDownTask` | Execute series-oriented down migration |
| `UpdateDictionariesTask` | Update documentation dictionaries |
| `AvailableFontsTask` | List available fonts |

Register each with `tasks.register('yourName', TaskType)` and configure its
inputs before execution. Registration does not make database-changing tasks
dependencies of `build`; add task dependencies only when intended.

## Implementation and test references

- [DbPlugin task registration](../../sqlapp-gradle-plugin/src/main/java/dev/sqlapp/gradle/plugins/DbPlugin.java)
- [ExportDataTaskTest](../../sqlapp-gradle-plugin/src/test/groovy/dev/sqlapp/gradle/plugins/ExportDataTaskTest.groovy)
- [ConvertDataTaskTest](../../sqlapp-gradle-plugin/src/test/groovy/dev/sqlapp/gradle/plugins/ConvertDataTaskTest.groovy)
- [SqlExecuteTaskTest](../../sqlapp-gradle-plugin/src/test/groovy/dev/sqlapp/gradle/plugins/SqlExecuteTaskTest.groovy)
- [MigrationExtension](../../sqlapp-gradle-plugin/src/main/java/dev/sqlapp/gradle/plugins/extension/MigrationExtension.java)
  and [MigrationTaskTest](../../sqlapp-gradle-plugin/src/test/groovy/dev/sqlapp/gradle/plugins/MigrationTaskTest.groovy)
