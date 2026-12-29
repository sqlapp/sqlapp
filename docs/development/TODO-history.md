# Migration TODO history

[Migration TODO](TODO.md) · [Development index](README.md)

Completed items, verification records and decided-not-to-do notes moved from
[Migration TODO](TODO.md) on 2026-12-27, kept in their original section order.
Each entry describes the state when it was recorded; later entries or the main
guides can supersede it.

## Cross-cutting configuration and immutable defaults

- [x] Implemented on 2026-12-29: replaced `Converters.getDefault()`,
  `DefaultSqlExecutor`, `CommandDefaultUtils`, `DataSourceConnectionUtils`
  static setters, `HtmlUtils.setLocale` and `MvelUtils.setDefaultEncoding` with
  immutable `Converters.standard()`, `dev.sqlapp.config.SqlappConfig` and
  per-command `GenerateHtmlDocsCommand.locale` / `GenerateHtmlDocsTask.locale`.
  Also fixed shared cache thread-safety in `SchemaUtils`,
  `AbstractCreateCatalogFactory`, `CommonUtils`, `StringUtils`, `EnumUtils`,
  `PropertyUtils`, `IndexType`, `SimpleBeanUtils`, `DbDataTypeCollection`,
  `AbstractJarHandler` and `GenerateHtmlDocsCommand`/`HtmlRenderer`. See
  [specification](cross-cutting-configuration-spec.md) and
  [upgrading](../upgrading.md#cross-cutting-configuration-and-immutable-defaults).
  Verified on Java 25 across `sqlapp-core`, `sqlapp-jdbc`, `sqlapp-command`,
  `sqlapp-gradle-plugin` and dialect modules (no external databases used).

## Boolean property naming

- [x] Confirmed with the maintainer on 2026-12-29: nullable three-state
  properties use `Boolean getX()` and `setX(Boolean)`; two-state properties use
  `boolean isX()` and `setX(boolean)`. Types follow semantics, and nullable
  values retain their unspecified/unknown state. The existing
  `boolean getHasErrors()` remains an exception pending separate review.
  Recorded in [design principles](design-principles.md#boolean-property-naming)
  and its Japanese translation. No API or Schema XML changes.

## Text map iteration public API

- [x] Implemented on 2026-12-29: removed public `TextMapIterable` and its Jackson
  `ObjectReader` constructors/getter. The implementation is package-private
  `JacksonMapIterable`; the existing `DataFormat.createMapIterable` overloads
  remain the public entry point. Parser behavior is unchanged and custom
  `ObjectReader` injection is no longer supported. See [upgrading](../upgrading.md#text-map-iteration-without-jackson-in-the-public-api).
  Verified on Java 25 with the Gradle Wrapper: focused `DataFormatMapIterableTest`
  and `DataFormatPublicApiTest` (9 tests), then `:sqlapp-core:test`
  (3057 tests, 1 skipped, no failures). A temporary init script redirected build
  output to `build/text-map-verification` to avoid concurrent build output locks.
  No external database was used. English/Japanese upgrading code and identifiers
  match; the strict translation check reports 9 stale/invalid pages outside this
  change and 27 optional untranslated module pages.

## Export table selection

- [x] Implemented on 2026-12-28: `exportSchemaXml` now maps `includeTables` and
  `excludeTables` to the command and combines table-only filtering with existing
  schema/object selection. Views, materialized views and sequences are preserved.
  Case-sensitive, schema-qualified and wildcard table selectors use the shared
  filter. Exclusions win and empty include lists do not restrict export.
  Verified with `:sqlapp-command:test --tests '*ExportSchemaXmlTableFilterTest'
  --tests '*ReplayMigrationsDiffIntegrationTest'` and
  `:sqlapp-gradle-plugin:test --tests '*ExportSchemaXmlTaskTest'`: 9 tests passed
  on in-memory HSQLDB. No external database was used for this fix. The first
  focused run exposed a test expectation about schema ownership in a table-only
  XML root; the test now distinguishes the selected table by its columns.
  See [table selection](../gradle-plugin/schema-sql-and-html.md#export-database-metadata).

## Migration replay

- [x] Create before Schema XML from current migration SQL, optionally starting
  from baseline XML and an explicit version. Preserve the XML-only diff workflow,
  explicit disposable connection, empty-scope checks, cleanup warnings and atomic
  output replacement. The task never copies the migration connection or approval
  settings. Baseline marking reuses the history-only migration command with
  repeatables disabled; actual migration retains normal hook ordering.
  See the [specification and verification](migration-replay-spec.md) and
  [guide](../gradle-plugin/migration-replay.md).
- [x] Initial disposable Docker verification on PostgreSQL 18.4, MySQL 8.4.13
  (lower-case-table-names 0 and 1), and MariaDB 11.4.14: five cases passed.
  PostgreSQL session temporary namespaces are excluded without disturbing
  another session's temporary table. Fixed dialect catalog lookup on MySQL and
  PostgreSQL 18 named NOT NULL constraints on history primary-key columns.
  Other versions, derived products and restricted-role combinations remain
  unverified. Baseline execution is also covered on these three engines, including
  PostgreSQL schema and catalog exports from proddb replayed unchanged in replaydb;
  both diff directions match a full SQL replay with foreign keys, indexes and
  views. Catalog-name mismatches warn and use the connected replay catalog.

## Schema XML input sources

- [x] Decided and implemented on 2026-12-28: `SchemaUtils.readXml(String)`
  reads class path root resources only; the class overload uses only class-relative
  resource lookup. Files use `Path` / `File`; URLs require an explicitly opened
  stream. Removed the ambiguous fallback and double open. Existing class-resource
  callers retain their concise form. See [upgrading](../upgrading.md#schema-xml-input-sources).
  Verified with Java 25 and the Gradle Wrapper: focused `SchemaUtilsTest`, then
  `:sqlapp-core:test :sqlapp-command:test :sqlapp-core-h2:test` passed.
  No external database was used. Site script tests passed; translation checks
  retain five stale/invalid documents outside this change and optional untranslated
  module guides. The changed English/Japanese guides pass translation checks.

## Explicit Gradle converter customization

- [x] Implemented declarative scalar converter settings on 2026-12-29.
  Gradle retains pattern strings, scalar settings and implementation class names;
  each execution creates a fresh registry. Date/time, Boolean output, consistent
  directional trim, number formats, exact type overrides and custom no-argument
  converter/factory registration are supported. Script-local classes are not
  supported: custom implementations must be on the task runtime classpath.
  The old instance-based extension API was removed; see
  [upgrading](../upgrading.md#declarative-gradle-scalar-converters) and
  [settings and output limits](../gradle-plugin/custom-tasks-and-migrations.md#scalar-converter-settings).
  Explicit converters now format CSV/TSV values in ConvertDataCommand and
  ExportDataCommand. Native Excel cells and typed serializers keep their existing
  behavior. Core adds consistent trim modes and explicit Boolean output-pair
  configuration; no module dependencies or versions changed.
  Java 25 / repository Gradle 9.9.3 offline validation:
  `:sqlapp-core:test :sqlapp-gradle-plugin:test` passed (3068 core tests, one skipped;
  226 plugin tests). Focused `ConvertDataCommandTest` and `ExcelUtilsTest` passed
  (12 tests). The plugin tests cover cache storage/reuse with and without Isolated
  Projects, packaged custom classes/factories, the executable converter example,
  CSV export against a private local HSQLDB and unchanged typed JSON export.
  Historical cache limitations are recorded in the
  [configuration-cache audit](gradle-configuration-cache-audit.md).
  Initial attempts encountered an unwritable default Gradle user home, a fixture
  quoting error, transient missing test output during compilation and unsupported
  script-class restoration; corrected fixtures and the explicit runtime-classpath
  API passed the subsequent verification. No external database tests were run.
  Final focused validation after exact-type isolation refinements also passed:
  `:sqlapp-core:test --tests '*TrimModeStringConverterTest'`
  `:sqlapp-command:test --tests '*ConvertDataCommandTest' --tests '*ExcelUtilsTest'`
  `:sqlapp-gradle-plugin:test --tests '*ConvertersExtensionTest'`
  `--tests '*ConfigurationCacheTest.declarativeConvertersReuseCache'`
  `--tests '*ConfigurationCacheTest.converterExampleExecutesWithCache'`
  `--tests '*ConfigurationCacheExecutionAuditTest'`, all with `--offline`.
  Core: 1 test; command: 13 tests; plugin: 12 tests, no failures or skips.
  `python -B scripts/check_documentation.py` passed (1664 local links and
  142 reachable pages); no generated documentation output was edited.
  Site unit tests passed (7). The reviewed scalar guide and upgrading translations
  match their source. Existing drift remains in compatibility, roadmap, command API,
  the Gradle guide index and task reference; their unrelated hashes were not accepted.

- [x] Replaced Gradle format-converter objects with
  `jsonIndentOutput: Property<Boolean>` (default `true`) on `ConvertDataTask`,
  `GenerateHtmlDocsTask` and `UpdateDictionariesTask` (2026-12-28).
  The setting is applied to the command's JSON converter during execution.
  YAML/TOML ignore JSON indentation, so no equivalent switches are exposed.
  `JsonIndentOutputTaskTest` covers defaults, provider mapping and format behavior;
  `ConfigurationCacheTest.jsonIndentOutputStoresAndReusesConfigurationCache`
  verifies both output settings before and after reuse, with and without Isolated
  Projects. Scalar `converters.put(...)` remains unsupported and is covered by
  `customScalarConverterRequiresConfigurationCacheDisabled`.

- [x] Verified on 2026-12-28 with Java 25 and the Gradle 9.9.3 wrapper:
  `ConfigurationCacheTest.explicitConverterCustomizationRequiresConfigurationCacheDisabled`
  covers `jsonConverter`, `yamlConverter`, `tomlConverter` and
  `converters.put(...)` separately. All four fail to store the configuration
  cache, including with Isolated Projects enabled, because `java.util.Locale`
  uses `ObjectOutputStream.putFields`, which this Gradle version does not support.
  The format converters retain Jackson mapper state; registering a scalar
  converter also initializes the standard converter registry. The test checks
  successful file conversion and retained custom settings with
  `--no-configuration-cache`. No external database is used.
  Default configuration store/reuse remains covered by the existing tests.
  This records the earlier object-based API; the replacement above supersedes
  its format-converter limitation. Scalar registration remains open in
  [Migration TODO](TODO.md).

## Incompatible changes before 1.0 (sqlapp-core)

Review of `sqlapp-core` on 2026-12-24 for incompatible changes that become hard
to make after 1.0 (formats, persisted artifacts, public API and dependencies).
Findings come from code reading unless a test is named.

Done (2026-12-24):

- [x] Schema XML format version: the root element carries `formatVersion="1"`
  (`SchemaXmlFormat`). A file without it is read as version 1; any other value
  fails. `StaxWriter.setWriteFormatVersion(false)` turns it off for non-Schema
  output (`SchemaXmlFormatTest`).
- [x] The misspelled privilege attribute `hierachy` and its API
  (`HierachyProperty`, `isHierachy`, `SchemaProperties.HIERACHY`) are renamed to
  `hierarchy` in core and all dialects.
- [x] Found while adding the version: `setSequenceSchemaName` replaced the whole
  `Sequence` and dropped the identity start value and step depending on the
  attribute order of the XML. It now copies the sequence, and attributes are
  applied in document order (`ColumnTest`).
- [x] `FingerprintBuilder.addLegacy` is removed. Migration plans (format 10),
  execution reports (format 4) and environment snapshots (format 2) use the
  typed encoding and reject earlier formats (`MigrationFingerprintGoldenTest`).
  The database connection fingerprint and the pipeline fingerprints of
  `runMigrationPipeline` use it too; hashes of plain bytes call
  `FingerprintBuilder.sha256`. Left as they are: the SCD2 configuration
  fingerprint (already length-prefixed with a `null` marker), the job repair
  plan fingerprint (it must match the one computed in sqlapp-core), bare-hex
  `sha256sum` manifests and hashes used only for names.
- [x] The nine date-time Schema properties (`CreatedAt`, `LastAlteredAt`,
  `LockedAt`, `ExpiredAt`, `ExecuteAt`, `LastExecuted`, `Starts`, `Ends`,
  `PurgeStart`) are `LocalDateTime`; the `Date` overloads are removed. Readers
  convert with `DateUtils.toLocalDateTime`, in the JVM default time zone.
- [x] The uncompiled `module-info.java` files are deleted; every jar is an
  automatic module named after its artifact (`sqlapp-core-db2` is
  `dev.sqlapp.core.db2`) by the common build convention. Services are registered
  only in `META-INF/services` (one stale `Virtica` name existed only in
  `module-info.java`).
- [x] The mutable `Interval` facade, its 14 subclasses, `LegacyIntervalSupport`
  and the legacy interval converters are removed. Every `INTERVAL*` DataType uses
  `IntervalValue`, now a `TemporalAmount`; interval columns read canonical text,
  qualified SQL literals and the payload of a standard qualifier, and write
  canonical text (`IntervalValueColumnTest`).
- [x] The Schema model is no longer `Serializable` (`DbCommonObject`, the named
  and schema object bases, differences, `DbInfo`, `TypeStructure`;
  `SchemaModelSerializationTest`). `BinaryUtils.toObject`/`toBinary(Object)`,
  `FileUtils.readObject`/`writeObject` and `CommonUtils.copy` are removed, and the
  binary converter no longer Java-serializes unknown objects. The unused
  `serialVersionUID` fields of model classes have been deleted, and
  `Serializable` has also been removed from `Dialect`, `VersionResolver`,
  `DbDataType*`, JDBC type handlers, `ReaderOptions`, `TableOptions`,
  `SqlNodeCache`, `BindParameter`, `SqlParameterCollection`, `Node`,
  `ParametersContext`, `ThreadContext`, `BulkUpsertDuplicateRowSelector`,
  builders and iterators (2026-12-25).

Decided not to do (2026-12-24):

- Rejecting unknown Schema XML attributes. Schema XML is written by sqlapp and is
  not meant to be edited by hand, so the reader keeps ignoring them.

Formats and persisted data:

- [x] Do not read or write credentials in Schema XML by default: `User.password`
  (hashes from the MySQL, Oracle and PostgreSQL readers) and the plain-text
  password of H2 table links; also leave them out of `equals` and `toString`.
  Done 2026-12-25: the readers no longer fetch them; `password` and
  `passwordEncrypted` of users and links are written only with
  `StaxWriter.setWriteCredentials(true)`, and a file that has them is rejected
  unless `XmlReaderOptions.setIncludeCredentials(true)` (`SchemaXmlCredentialTest`,
  `H2TableLinkMetadataTest`).

Public API and module boundaries:

- [x] Split `dev.sqlapp.jdbc.bulk` (139 classes): it keeps bulk insert and upsert
  (20 classes); bulk migration jobs moved to `dev.sqlapp.jdbc.bulk.migration`,
  Transform execution to `dev.sqlapp.jdbc.transform` and SCD2 snapshots to
  `dev.sqlapp.jdbc.snapshot`. Class names are unchanged; see
  [upgrading](../upgrading.md#bulk-migration-transform-and-snapshot-packages).
- [x] Third-party types and dependencies: `dev.sqlapp.util.file` has its own
  settings types and univocity-parsers is an `implementation` dependency;
  sqlapp-jdbc and sqlapp-command read and write through these classes. The
  univocity fixed-width classes are removed. Core depends on `log4j-api` only;
  `FontUtils` moved to sqlapp-command and `Point.toJava2D()` is removed. 2-way SQL
  keeps MVEL ([design principles](design-principles.md#libraries-and-dependencies));
  see [upgrading](../upgrading.md#text-files-logging-and-desktop-apis-in-sqlapp-core).
- [x] Replace univocity-parsers behind `dev.sqlapp.util.file` (decided 2026-12-26):
  keep `univocity-parsers:2.9.1` for now. Because `dev.sqlapp.util.file` already
  hides it behind sqlapp's own settings types as an `implementation` dependency,
  it can be swapped after 1.0 without breaking public APIs. It has no known OSV
  vulnerabilities, no transitive dependencies, and verified performance and
  edge-case behavior on [the import parser settings](sqlapp-jdbc-file-import.md#parser-settings).
  Jackson CSV 3.3.1 does not cover standalone-CR rejection outside quotes, all
  `CsvWriterSettings` options (`quoteNulls`, `emptyValue`, line-ending
  normalization), or TSV backslash escapes, so if a future CVE, JDK
  incompatibility or real bug requires replacement, prefer small custom
  CSV/TSV parsers and writers verified with random-input comparison.

Cleanup and investigation:

- [x] Removed the `@Deprecated` methods (`StringUtils.snakeToCamelCase`,
  `camelToSnakeCase`, `CachedMvelEvaluator.addPackageImports`, also
  `DialectHolder.oracle23cDialect`, `AbstractTask.getClassLoaderInstance` and
  `SybaseForeignKeyConstraintReader.getSqlSqlNode`) and fixed the misspelled
  identifiers (`unquote`, `getColumnCreateDefinition`, `callChildren`,
  `evalChildren`, `setChildren`, `writeRowsXml`, `loadParentRows`,
  `nextFirstStartElement`, `JavaTimeUtils`, `supportsCascadeRestrict` and the
  `withSchema` parameter); see [upgrading](../upgrading.md#renamed-and-removed-java-apis).
- [x] Exception hierarchy: `SqlappDataConversionException` extends
  `SqlappException`; `CommandException`, `InvalidFileTypeException` and
  `InvalidValueException` moved to `dev.sqlapp.data.db.command.exceptions` in
  sqlapp-command, and the unused `InvalidFontNameException` was removed.
- [x] Merged `CACHE` and `CACHE_SIZE` (sequences) and `IDENTITY_CACHE` and
  `IDENTITY_CACHE_SIZE` (columns) into one size each: `null` is the database
  default (also SQL Server `CACHE` without a size), `0` is no cache (`NOCACHE`,
  `NO CACHE`, or `CACHE 1` on PostgreSQL, CockroachDB, H2, DB2, SAP HANA and
  Vertica) and `n` is `CACHE n`. The readers, the sequence and identity SQL
  factories and the Schema XML attributes changed together; see
  [upgrading](../upgrading.md#sequence-and-identity-cache-size).
- [x] Splitting `Dialect`, first two steps (2026-12-24): identifiers (quote
  characters, case, quoting, full names) moved to `IdentifierSyntax` and script
  handling (splitter, delimiter switching, script rendering) to
  `SqlScriptSyntax`. Dialects create them in `createIdentifierSyntax()` and
  `createSqlScriptSyntax()`; the common case only passes quote characters, case
  or a splitter to a constructor. `Dialect` keeps `final` delegates `quote`,
  `quoteIdentifier`, `unquote`, `getObjectFullName` and `createSqlSplitter` and
  dropped from 2,017 to 1,798 lines. Eleven `doQuote` overrides that
  repeated the default were removed. See
  [upgrading](../upgrading.md#dialect-identifier-and-script-rules).
- [x] Splitting `Dialect`, literals (2026-12-24): `toStringLiteral`,
  `toStandardStringLiteral`, `checkStringLiteral` and `getSqlValueDefinition`
  moved to `LiteralSyntax`, created in `createLiteralSyntax()`. Seven dialects
  only pass `LiteralSyntax.Backslash.ORDINARY`; PostgreSQL has a named
  `PostgresLiteralSyntax` that `Postgres190` extends. `Dialect` keeps `final`
  `toStringLiteral` and `getSqlValueDefinition` delegates and is 1,734 lines.
  See [upgrading](../upgrading.md#dialect-literal-rules).
- [x] Splitting `Dialect`, capability flags (decided 2026-12-24): the flags
  stay on `Dialect`, with no capabilities object. Of the about 450 `supports*`
  or `requires*` methods in dialect modules, only 316 override the 49 flags
  that `Dialect` declares. The rest belong to the dialect itself (for example
  `SqliteVersions`) or to type handlers, factories and bulk providers, and
  would not move. The earlier moves paid off because they took state (quote
  characters, case, splitter, backslash mode) and most overrides shrank to a
  constructor argument. Flags have no state: 384 of the 442 bodies are
  `return true` or `return false`, and they change down the version subclasses
  (`Postgres84`, the SQLite and Firebird versions). A separate object would
  repeat that version hierarchy without removing any decision, and 42 flags
  take arguments or read the server version. Callers keep calling
  `dialect.supportsX()`.
- [x] Unused capability flags (2026-12-24): the 16 `Dialect` flags that no
  code read outside tests are removed with their 119 overrides in 19 modules:
  `supportsWith`, `supportsWithRecursive`, `supportsLimit`, `supportsTop`,
  `supportsRownum`, `supportsSchema`, `supportsCascadeDelete`,
  `supportsCascadeUpdate`, `supportsCascadeRestrict`,
  `supportsDefaultValueFunction`, `supportsFunctionOverload`,
  `supportsProcedureOverload`, `supportsIndexNameTableScope`,
  `supportsColumnSequence`, `supportsBatchExecuteResult` and
  `supportsBatchUpdateCount`. None was wired in: the cascade and paging flags
  are superseded, and CTE `count()` does not need `supportsWith`, because a
  query that already starts with `WITH` shows the database accepts it; the
  conversion would keep that `WITH` in front of the count. `Sqlite383`
  existed only for `supportsWith` and is removed; 3.8.3 to 3.8.7 resolve to
  `Sqlite382`. `Dialect` is 1,619 lines. See
  [upgrading](../upgrading.md#unused-dialect-capability-flags).
- [x] `SequenceProperty.setSequenceName` renamed a `Sequence` shared with the
  Schema in place (reproduced in `ColumnTest`). It now refers to the other
  sequence and renames only a sequence that the object owns.

Review of `dev.sqlapp.data.schemas` (2026-12-25), from code reading; no test
was run. Items already listed above are not repeated.

Correctness:

- [x] Shared equals handlers (2026-12-25): `EqualsHandler.DEFAULT_INSTANCE` and
  `DefaultSchemaEqualsHandler.DEFAULT_INSTANCE` are removed; callers create a
  handler per comparison. The instance behind `equals(Object)` and the name
  handlers are package-private.
- [x] Name wildcards (2026-12-25): `ObjectNameHolder` and `SchemaObjectNameHolder`
  quote everything but `*`, and the `ObjectNameHolder(String)` constructor applies
  the wildcard (`ObjectNameHolderWildcardTest`).
- [x] `Sortable.sort(Comparator)` (2026-12-25) is abstract; `Catalog.sort` and
  `Schema.sort` take `Comparator<? super DbObject<?>>`. `RowCollection.sort`
  sorted a copy and discarded it; it now sorts the rows.

Public API naming:

- [x] Misspellings (2026-12-25): `isPrimaryKeyColumn`, `isAllPrimaryKeyColumn`,
  `getFirstOrCreateSheet`; the `DataFormat` workbook methods are no longer public.
- [x] `JoinProperty` is deleted (2026-12-25).
- [x] Property naming (2026-12-25): `EnabledProperty.isEnabled` (Schema XML
  `enabled`), `ReadOnlyProperty.getReadOnly` (`readOnly`), `SchemaModelProperty`
  (`SchemaProperty` is taken by the schema-name property), and
  `IncludedColumnsProperty`/`getIncludedColumns()` with the label and Schema XML
  element `includedColumns`. Reading the old `enable` attribute or `includes`
  element fails with a message (`RenamedSchemaXmlNamesTest`).
  `Boolean getReadOnly`/`getStable` stay nullable next
  to `boolean isCompression`/`isUnlogged`: null means "not specified" and is used
  (HSQLDB `ALTER TABLE ... READ ONLY` only when set, PostgreSQL volatility with a
  nullable `deterministic`).
- [x] Mixed setters (2026-12-25): the `void` setters of classes with fluent
  setters return the object (`setRowIteratorHandler`, `setAddDbObjectFilter`,
  `Row.setParentRow`, `Rule.setTable`, the `EqualsHandler` predicates,
  `setExcludeProperties`).

Module boundaries and dependencies:

- [x] POI (2026-12-25): sqlapp-core declares POI as `implementation`. Workbook
  opening, `getObjectReader`, the Excel iterators and the cell reader
  (`ExcelCellValues`) are package-private; `ExcelIterable` moved to
  `rowiterator.ExcelMapIterable`. The workbook helpers moved to
  `dev.sqlapp.data.db.command.util.ExcelUtils`; sqlapp-jdbc declares POI for
  `ExcelReader`. `DataFormatPublicApiTest` checks the public API.
- [x] Zip bomb check (2026-12-25): the XLSX retry that lowered
  `ZipSecureFile.setMinInflateRatio` process-wide is removed. Its cause was a
  workbook with one cell style per cell: generator workbooks were fixed in
  2026-06, and `ExcelUtils.setCell` still created a style per date cell (2,000
  date cells gave a `styles.xml` ratio of 0.006 against POI's 0.01). Styles and
  fonts are now reused (`CellUtil.setCellStyleProperty`,
  `ExcelUtils.getOrCreateFont`); a workbook from an earlier version fails with
  a message that asks to export it again (`ExcelUtilsStyleReuseTest`,
  `ExcelZipBombCheckTest`).
- [x] `Serializable` (2026-12-25) is removed from every interface of
  `schemas.function`; the `Serializable*` interfaces are deleted.
- [x] Records named like tests (2026-12-25) are `MigrationDataTestDefinition`,
  `MigrationModelUnitTestDefinition` and `MigrationTransformationTestDefinition`.
  YAML is bound by record components, so no key changes.

Lower priority:

- [x] The model reads JDBC itself (2026-12-26): removed the `Table(String, ResultSet)`
  constructors and moved `Table.read`, `Table.readMetaData` and `Table.readData`
  to `DbUtils` (`readTable`, `readTableMetaData`, `readTableData`), fixing unnamed
  column creation and caller-owned `ResultSet` closing (`DbUtilsReadTableTest`).
  Moved `TableRelationTreeHolder` (and its test) from `dev.sqlapp.data.schemas`
  to `dev.sqlapp.jdbc.sql`.
- [x] `loadXml(String)` (2026-12-25) is removed; `loadXml` takes a `Path`,
  `File`, stream or reader and documents that it reads into the object, and
  `SchemaUtils.readXml(Path)` returns a new object.
- [x] `MaterializedView` (2026-12-28): supersedes the 2026-12-25 decision to
  keep the abbreviation. Use the full name across the shared Schema model, XML,
  readers, SQL factories and documentation because multiple databases support it.
- [x] `SimpleBeanUtils.toTable` (2026-12-25): migrated from `javax.persistence`
  and `javax.validation` to `jakarta.persistence:jakarta.persistence-api:3.2.0`
  and `jakarta.validation:jakarta.validation-api:3.1.1`.
- [x] Additional misspellings and maintenance packages (2026-12-25): renamed
  `PartitionFunction.PatitionFunctionValues` to `PartitionFunctionValues`,
  `truncateMilisecond` to `truncateMillisecond` (`DateUtils`, `JavaTimeUtils`,
  `MvelUtils`), and moved `dev.sqlapp.data.db.partition` and
  `dev.sqlapp.data.db.purge` under `dev.sqlapp.data.db.maintenance.*`.
- [x] Not incompatible: `javadoc` in `sqlapp-core/build.gradle` excludes
  `**/schemas/**`, so the main public API has no published Javadoc.

## Pre-1.0 review of the other modules

Static review on 2026-12-26 of `sqlapp-command`, `sqlapp-gradle-plugin`,
`sqlapp-jdbc`, `sqlapp-elk-svg` and the remaining `sqlapp-core` items. Findings
come from code reading unless a test is named. Items are grouped by kind so that
defects, design choices and unverified suspicions are not ranked together.

Confirmed defects (highest priority):

- [x] `AbstractDataSourceCommand.execute` closed the DataSource when
  `getConnection()` failed, even with `closeDataSource = false`. It now calls the
  selected release handler, and a failure of that handler no longer replaces the
  connection failure (2026-12-26, `ConnectionAcquisitionFailureTest`).
- [x] `AbstractCommand.initializeContext()` no longer imports unprefixed
  environment variables or JVM system properties into the command context; only
  `SQLAPP_PARAM_<name>` environment variables and `-Dsqlapp.param.<name>`
  system properties are imported automatically with precedence caller (including
  explicit `null`) > `sqlapp.param.*` > `SQLAPP_PARAM_*`. `DataSourceConfigFiles`
  also resolves `${VAR}` / `${VAR:default}` placeholders against system
  properties and environment variables when applying settings
  (2026-12-27, `AbstractCommandContextTest`, `DataSourceConfigFilesTest`).
- [x] Five bundled HTML assets normalized to LF (`NOTICE.txt`,
  `prism/9000.0.1/LICENSE`, and `LICENSE`, `highlight.min.js` and
  `styles/github.min.css` of `highlight.js/11.11.1`) so their hashes match
  `SOURCES.sha256` alongside the `-text` rule in `.gitattributes` (2026-12-26,
  `GenerateHtmlDocsCommandTest`).

Design improvements (incompatible), high priority:

- [x] DataSource ownership (2026-12-26, `FormatVersionContractTest`,
  `ConnectionAcquisitionFailureTest`): `AbstractDataSourceCommand.closeDataSource`
  now defaults to `false`, so caller-owned pools are not closed unless opted in;
  `executeNoTran` is documented as non-closing for nested/borrowed executions
  while standalone non-transactional executions use `executeNoTranAndClose`.
- [x] Version contract of persisted/configuration files (2026-12-26,
  `FormatVersionContractTest`): `run.json` (`MaintenanceRunFiles`) and
  `MigrationCutoverReport` now write `formatVersion: 1`; readers of `run.json`,
  `MigrationCutoverReportIO`, `MaintenancePolicyFile`,
  `DdlRiskConfigurationFile` and `SchemaDriftConfigurationFile` accept missing
  `formatVersion` as `1` and reject non-integer or unknown versions while
  continuing to reject unknown keys.
- [x] Removed icu4j from `sqlapp-core`: moved `TextWidthUtils` (and its test) to
  `dev.sqlapp.elk.util` in `sqlapp-elk-svg`, where `icu4j` is now an
  `implementation` dependency (2026-12-26, `TextWidthUtilsTest`, `sqlapp-elk-svg:test`).
- [x] Third-party types in public APIs and `api` dependencies:
  - Done (2026-12-26): moved `DeltaUtils` to package-private in
    `dev.sqlapp.data.schemas` and changed `java-diff-utils` to `implementation`
    in `sqlapp-core` (`DiffUtilTest`); changed `xtext.xbase.lib` and `icu4j` to
    `implementation` in `sqlapp-elk-svg`; changed `sqlapp-elk-svg`, `sqlapp-jdbc`
    and `poi`/`poi-ooxml` to `implementation` in `sqlapp-command`, dropped unused
    `poi-scratchpad`, made `GenerateHtmlDocsCommand.toIframeStyle` private and
    `JavaSchemaFiles` package-private; removed unused `jakarta.activation-api`,
    `ConfigUtils`, `groovy-yaml` and Jackson 2 floors from `sqlapp-gradle-plugin`
    and aligned `HikariCP` to `7.1.0` (`implementation`).
  - Done (2026-12-26): consolidated `dev.sqlapp.data.db.command.partition` and
    `dev.sqlapp.data.db.command.purge` into `dev.sqlapp.data.db.command.maintenance`
    and made all Jackson `JsonNode` helper methods package-private. Decided to
    keep `HikariCP` (`DataSourceConfigFiles` / `DataSourceExtension.toConfig()`)
    and `sqlapp-elk-svg` ELK types as-is (both modules already declare them as
    `implementation` where appropriate).
- [x] `sqlapp-core-tidb` is in `mavenPublishedModules` of the root
  `build.gradle` (verified 2026-12-26).

Design improvements (incompatible), medium priority:

- [x] Exceptions (2026-12-26, `ExceptionHierarchyTest`):
  `ImportValidationException` now extends `ImportException` (with
  `Reason.VALIDATION`), `SqlappJdbcException` extends `SqlappException`,
  `DdlRiskFileException` extends `CommandException`, and
  `ExportException.partialFile` and `BulkInputException.errors` are `transient`.
- [x] Remaining `Serializable` types (2026-12-26, `SchemaModelSerializationTest`,
  `ConverterReviewFixesTest`): removed `Serializable` (and stale
  `serialVersionUID` fields) from `SqlOperation`, `BulkOption`,
  `BulkUpsertOption`, `BulkMigrationCheckpoint`, `BulkMigrationRepairOption`,
  `BulkMigrationRetryOption`, `ChunkedBulkMigrationOption`, `Converter`,
  `Converters`, `GeneratedKeyInfo`, `AbstractDto` (`ParameterDefinition`),
  `FixedByteLengthFileSetting` / `FixedByteLengthFieldSetting`,
  `EntryHandler.Entry`, `ColumnStartValue` (sqlapp-command), and the dialect
  `JdbcTypeHandler` / `IntervalTypeHandler` implementations in ClickHouse,
  Databricks, Dr.Sum, DuckDB, Informix, SQLite and Vertica. Value types
  (`IntervalValue`, `AbstractGeometry`), general-purpose collections
  (`dev.sqlapp.util`), exceptions (including `ClickHouseModelPublicationException`
  details) and MVEL compiled-expression handles stay `Serializable`.

Verification by execution (high priority):

- [x] Gradle input declarations (2026-12-26, `validatePlugins`,
  `ConfigurationCacheTest`): changed `GenerateHtmlDocsTask.getRenderOptions`
  from `@Input` to `@Nested`, moved `@Internal` from private fields to the
  getters in `ConvertersExtension` and `UpdateDictionariesTask`, removed
  invalid `@Internal` annotations on `void` methods (`RenderOptionExtension`,
  `ChangeTableExtension`, `MigrationExtension`, `TableOptionsTaskProperty`,
  `JsonConverterTaskProperty`, `YamlConverterTaskProperty`,
  `TomlConverterTaskProperty`), and marked callback/executor properties
  (`GenerateHtmlDocsTask.getVirtualForeignKeyLabel`,
  `ExportSchemaXmlTask.getConverter`,
  `NoTransactionFileFilterTaskProperty.getNoTransactionFileFilter`,
  `SqlExecutorTaskProperty.getSqlExecutor`) as `@Internal`.
- [x] Configuration Cache and Project Isolation (2026-12-26,
  `ConfigurationCacheTest`): replaced `getProject().getRootProject().getLayout().getProjectDirectory()`
  in `CheckSchemaDriftTask` and `DiagnoseDdlRiskTask` with
  `getProject().getIsolated().getRootProject().getProjectDirectory()`, and made
  `JsonConverter`, `YamlConverter` (`TaskPropertiesEnum`) and
  `ConvertersExtension` lazy so default runs no longer hold non-cacheable
  `Locale`-bearing Jackson/converter state. Verified store + reuse with both
  `--configuration-cache` and `-Dorg.gradle.unsafe.isolated-projects=true` for
  `diffSchemaXml`, `generateHtmlDocs` (with `renderOptions`),
  `updateDictionaries`, `convertData`, `checkSchemaDrift` and `diagnoseDdlRisk`
  (in a subproject), `firstNormalForm`, `generateNormalizationPlan`,
  `generateDiffSql`, `generateSql`, `migration` (with `MigrationExtension`),
  `exportSchemaXml`, `countAllTables`, `GenerateDataConfigTask` and
  `GenerateDataTask`.

Design cleanup, low priority (not defects):

- [x] `withVersionDown` (2026-12-26, `ConfigurationCacheTest`):
  `GenerateDiffSqlTask.getWithVersionDown` now defaults to `false`, and the
  unused `withVersionDown` property is removed from `SynchronizeSchemaTask`.
- [x] Consistent names (2026-12-26): unified `configFile` to
  `configurationFile` (`CheckSchemaDrift*`, `DiagnoseDdlRisk*`), unified
  `failOnDifference` to `failOnDifferences` (`CompareTransferStaging*`),
  consolidated `command.partition` and `command.purge` into
  `command.maintenance`, renamed `EdgeUtils.calulucateY` to `calculateY` and
  `SchemaElkUtils.getPartitionRage` to `getPartitionRange`, and removed the
  alias task `assessAccessOracleMigration`. Kept `SqlCallResult` accessors and
  existing `version` keys in legacy migration contracts/mappings/load
  plans/viewpoints as-is.

## Partition maintenance

Status on 2026-12-12, checked against the code and the maintainer's dated notes
in `memo.txt` (partition entry 2026-12-07, updated 2026-12-12). See the
[partition maintenance guide](../gradle-plugin/partition-maintenance.md).

Done for PostgreSQL 10 and later:

- [x] A separate `PartitionPolicy` describes maintenance intent. The Schema model
  keeps only the current database structure.
- [x] One plan/apply entry point in core, command and Gradle
  (`planPartitionMaintenance`, `applyPartitionMaintenance`). Plans retain the
  resolved identifiers, policy and state fingerprints and the planning time.
- [x] DAY and MONTH units, advance-creation and retention windows, and explicit
  opt-in for expiry operations (`allowedExpiryOperations`, none by default).
- [x] Revalidation before apply, idempotent re-apply, and explicit reporting of
  deferred, unsupported and uncertain outcomes.
- [x] Expiry stage 1, NORMAL DETACH, verified on PostgreSQL 10, 11 and 18.
- [x] Changed child partition bounds in a schema diff are reported as an error
  instead of being dropped.
- [x] Expiry stage 2, DETACH CONCURRENTLY with pending-state detection
  (PostgreSQL 14+), and record-based FINALIZE; documented in the user guide.
- [x] ARCHIVE (`SET SCHEMA`) and DROP (`RESTRICT`) of tables that sqlapp
  detached, from the run records
  ([partition-retirement.md](partition-retirement.md)); verified on PostgreSQL
  11.22, 14.22 and 18.4.
- [x] Foreign tables as partitions: an expired one is reported
  (`EXPIRED_NOT_AUTOMATIC`) and not detached, and a current one is not created
  again; rechecked on PostgreSQL 11.22 and 18.4 (`PostgresForeignPartitionTest`).
- [x] Decided (2026-12-12): partitions are maintained by partition policy. The
  schema diff leaves the partitions of an existing partitioned table out by
  default (`DefaultSchemaEqualsHandler#comparePartitions` compares them), so it
  no longer drops partitions that the maintenance created.
- [x] YugabyteDB YSQL 15 enabled on condition (transactional DDL; table-level
  locks for ARCHIVE and DROP; no CONCURRENTLY or FINALIZE), verified on 2025.2.0.0
  and 2026.1.2.0.
- [x] Moving rows of a new partition out of the default partition
  (`defaultPartition.moveRows` with `maxRows`, and `allowDefaultRowMove` on the
  task), PostgreSQL 11 and later; verified on 11.22, 14.22 and 18.4
  ([partition-default-rows.md](partition-default-rows.md)), and on YugabyteDB
  2025.2.0.0 and 2026.1.2.0 with table-level locks.
- [x] YugabyteDB clusters of several nodes: each node has its own
  `system_identifier`, so the cluster is identified by the `universe_uuid` of
  `yb_servers()`. Plans, applies and run records match through any node;
  verified on three nodes of 2025.2.0.0 and 2026.1.2.0
  (`YugabytePartitionMultiNodeTest`).
- [x] Decided and done (2026-12-12): a partition key is an ordered list of
  columns and expressions. An expression element is a `ReferenceColumn` with
  `expression` (`<column expression="date_trunc('month', created)"/>` in XML);
  PostgreSQL reads it so and creates it from the model in parentheses, checked
  on 10.23 and 18.4 (`PostgresPartitionOfRoundTripTest`). The whole-key
  `Partitioning.expression` (Vertica) is unchanged.
- [x] Done (2026-12-13): `HOUR` and `YEAR` intervals, fiscal years with
  `yearStartMonth`, retention as a number of periods (`hours`/`years` keys),
  `TIME_ZONE_NOT_FIXED` for `HOUR` on `timestamptz` in a zone with future
  offset changes, `MANY_PARTITIONS` (dialect warning, PostgreSQL 1,000;
  `maxPartitions` error), spec `docs/development/partition-intervals.md`.
  Docker `PostgresPartitionIntervalTest` on 10.23, 11.22, 16 and 18.4.
  Incompatible: `PartitionPolicy.retention` is an `Integer` of periods.
- [x] Done (2026-12-13, review fixes): a commit verified after a lost
  connection no longer reports success while later partitions or tables were
  not run (`NOT_APPLIED` naming them, for `CONCURRENTLY` detaches, archiving
  and dropping); a partition key keeps the same expression or column at each
  of its positions (model, XML, CREATE; Docker 18.4).
- [x] Done (2026-12-12): partition maintenance of a RANGE key of one expression
  on PostgreSQL, spec `docs/development/partition-expression-keys.md`:
  `date_trunc('month'|'day', created)` on `timestamp`, the same with
  `created AT TIME ZONE 'Area/Location'` on `timestamptz`, and from 16
  `date_trunc(unit, created, 'Area/Location')` with bounds computed by the
  database. Recognized from the `partexprs` node tree
  (`PostgresPartitionKeyRecognizer`); `KEY_UNIT_MISMATCH`,
  `KEY_TIME_ZONE_MISMATCH`, `BOUND_NOT_ALIGNED`, `KEY_BOUNDS_INVALID`. Docker:
  10.23, 11.22, 15 (3-argument key refused by PostgreSQL), 16 and 18.4
  (`PostgresPartitionExpressionKeyTest`). YugabyteDB reports expression keys as
  unsupported until checked. Also run on Docker (2026-12-13): the 23-hour and
  25-hour days of America/New_York with `AT TIME ZONE` (11.22, 18.4) and the
  3-argument form for days and a month (16, 18.4), `maxRows` exceeded
  (`DEFAULT_ROWS_OVER_LIMIT`, 18.4), and `CONCURRENTLY`, an interrupted
  concurrent detach and its `FINALIZE` (14, 18.4).
- [x] Partition maintenance on MySQL 8.0 and later
  (`docs/development/partition-mysql.md`, approved 2026-12-13). Stage 1, plan
  and creation, done 2026-12-18 and checked in Docker on 8.0, 8.4 and 9
  (`MySqlPartitionMaintenanceTest`). Stage 2, expiry by `EXCHANGE PARTITION`
  with records and recovery, `ARCHIVE` and `DROP`, done 2026-12-18
  (`MySqlPartitionExpiryTest`). Checked on 2026-12-19 in Docker on MySQL 8.4
  (`MySqlPartitionMaintenanceTest`): lost connection during DDL via
  JDBC-boundary fault injection (`VERIFIED_APPLIED`, `VERIFIED_NOT_APPLIED`,
  `NEEDS_REVIEW`) and Group Replication identity (`mysql-group:<group_name>`
  with `approvedPlanFile`).
- [x] Decided (2026-12-12): values read from the same database are parsed
  strictly (partition bounds use `StrictPartitionValueParser`); the general
  date converters stay lenient for data from other systems and migrations
  between databases. Dropping unread trailing text without a word is to be
  warned once converters can report warnings.
- [x] When partition maintenance is extended to Oracle or SQL Server, reuse the
  existing ALTER paths of the dialect instead of duplicating DDL generation:
  `OracleTablePartitionMaintenance` (ADD, DROP, SPLIT and MERGE PARTITION, used
  by `OracleAlterTableFactory`) and `SqlServer2005AlterPartitionFunctionFactory`
  (SPLIT and MERGE RANGE). Checked 2026-12-19: PostgreSQL and MySQL have no such
  path to reuse: `Postgres100CreateTableFactory` writes `PARTITION OF` from the textual bounds
  of the model, while `PostgresPartitionDdlFactory` writes typed bounds with
  their offsets; MySQL generates `ADD PARTITION` only in
  `MySqlPartitionDdlFactory`. They stay separate.
- [x] Partition maintenance on Oracle 18c (12.2+) and later (2026-12-19):
  implemented (`OraclePartitionKeys`, `OraclePartitionInspector`,
  `OraclePartitionDdlFactory`, `OraclePartitionApplySupport`, wired on
  `Oracle18c` and subclasses) reusing `OracleAlterTableFactory` /
  `OracleTablePartitionMaintenance` / `OracleLocalPartitionSplit` for `ADD`,
  `SPLIT` and `DROP PARTITION`, and `CREATE TABLE ... FOR EXCHANGE WITH TABLE` +
  `EXCHANGE PARTITION` + `DROP PARTITION` (tracked by `DATA_OBJECT_ID`) for
  expiry and `DROP TABLE ... PURGE` retirement (`ARCHIVE` is not supported on
  Oracle). Verified in Docker on Oracle 18c XE (18.4.0.0.0,
  `Oracle18cPartitionMaintenanceDockerTest`) and Oracle Free 23ai/26ai
  (`OraclePartitionMaintenanceDockerTest`).
- [x] Partition maintenance on SQL Server 2016 SP1 and later: approved spec
  [partition-sqlserver.md](partition-sqlserver.md) (2026-12-19). Implemented
  and verified in Docker on SQL Server 2017, 2019, 2022 and 2025
  (`SqlServerPartitionMaintenanceDockerTest`), reusing
  `SqlServer2005AlterPartitionFunctionFactory` for `SPLIT` and `MERGE RANGE`.
- [x] Schema diff: generate ATTACH and DETACH for a change of membership only
  (agreed, implemented, reviewed and verified on PostgreSQL 10, 14, 18 and
  YugabyteDB 2025.2 on 2026-12-19; MySQL `UNSUPPORTED` reporting and Oracle
  `EXCHANGE PARTITION` mapping implemented and verified in Docker on MySQL 8.4
  and Oracle 23ai on 2026-12-19). Add `ATTACH_PARTITION`
  and `DETACH_PARTITION` to `SqlType` in sqlapp-core. PostgreSQL and
  YugabyteDB generate them where `PostgresPartitionChanges` now stops: a table
  that becomes a partition (ATTACH, with the textual bound of the model, as
  `PARTITION OF` does) or stops being one (DETACH, sharing
  `PostgresPartitionDdlFactory.detachPartition`). A changed bound stays an
  error (DETACH plus ATTACH scans the rows and locks the default partition),
  at most behind an explicit option. MySQL has no detach and reports
  `UNSUPPORTED` (`MySqlPartitionChanges`); Oracle maps to its `EXCHANGE PARTITION`
  path (`OraclePartitionChanges`). Add DDL risk rules: ATTACH
  (row scan, default partition lock) and DETACH (ACCESS EXCLUSIVE, whether
  CONCURRENTLY can be used).
- [x] SQL Server lint (DDL risk diagnostics `DDL011`, 2026-12-19): warn about
  a partition function shared by several tables (through one or more schemes).
  Also add to a standalone schema lint once one exists.

## Session quoting policy

Verification: 129 selected tests across 17 modules passed, with no failures,
errors or skips. See the [verification record](sql-splitter-review.md#session-policy-verification-2026-10-25)
for the two execution scopes. The later DB2 follow-up also passed full test-source
compilation and all 257 module tests; the earlier compilation stall did not recur.

- [x] PostgreSQL: provide explicit initial `standardConformingStrings` policy;
  keep the existing modern default (`true`) and reject detectable SET/RESET,
  DISCARD ALL and relevant or indeterminate set_config calls with actionable
  configuration guidance.
- [x] MySQL / MariaDB: provide explicit initial `noBackslashEscapes` and
  `ansiQuotes` flags; reject sql_mode assignments, including executable comments,
  instead of guessing expression results or session state.
- [x] Keep settings fixed for each parse and retain the same policy when a
  splitter is reused. Shared callbacks contain no database-specific setting rules.

No open implementation items remain from this splitter review. Offline splitting
is not a SQL execution engine: it does not reconstruct transaction state or infer
session effects hidden in routines or dynamic SQL. Callers must supply the actual
initial quoting policy for each fixed-mode segment. The command/GUI preview uses
the documented defaults; advanced initial policies are available on the dialect
splitters. See the [policy and examples](sql-splitter-review.md#fixed-session-quoting-policy).

Full suites for all 17 reviewed modules passed: 5,245 tests including the previous
DB2 run, with zero failures, errors or skips. See the
[full-suite verification record](sql-splitter-review.md#full-module-suite-verification-2026-10-26).
External database verification remains unexecuted and requires explicit
authorization for its target and behavior.

## Completed SQL splitter work

Final follow-up verification: 122 selected tests across 17 modules passed, with
no failures, errors or skips. See the
[verification record](sql-splitter-review.md#additional-dialect-verification-2026-10-25)
for exact scopes, intermediate failures and remaining limits.

- [x] Protect inline comments and double-quoted tokens in the shared tokenizer.
- [x] SQL Server / Sybase: ignore GO inside strings, quoted identifiers and nested
  comments; preserve GO repetitions and reset state when a splitter is reused.
- [x] MySQL / MariaDB: protect backtick identifiers and default-mode escaped
  strings and DELIMITER directives.
- [x] HSQLDB: protect quoted identifiers and inline comments through the shared
  tokenizer.
- [x] Oracle: protect q/Q and nq/NQ alternative quotes, including slash lines
  inside anonymous-block literals, and report missing closing delimiters.
- [x] H2: protect dollar-quoted literals in ordinary SQL and ALIAS bodies.
- [x] SAP HANA: keep anonymous DO blocks together, including parameters, nested
  BEGIN, IF, WHILE, FOR and CASE constructs, quotes and comments. Reject missing
  block ends.
- [x] Fix the shared tokenizer consuming the first character after a delimiter
  when SQL statements are adjacent, including multi-character delimiters.
- [x] Add adjacent-statement regression tests in core, MySQL, DB2, Firebird and H2.
- [x] Review other dialect boundary strategies and run the selected splitter,
  PostgreSQL resolver, command inspection and Swing preview tests: 54 passed
  in the initial verification.
- [x] Update the Swing README and record compatibility boundaries, verification
  commands and remaining limitations in the [review record](sql-splitter-review.md).

## PostgreSQL anonymous DO block splitting

- [x] Fix anonymous `DO` blocks in the shared PostgreSQL SQL splitter.

Reproduction, currently checked by
[`MigrationSqlInspectionTest`](../../sqlapp-command/src/test/java/dev/sqlapp/data/db/command/migration/schema/MigrationSqlInspectionTest.java):

```sql
DO $$ BEGIN PERFORM 1; PERFORM 2; END $$;
SELECT 3;
```

The fixed splitter returns two SQL parts: one
complete `DO` block followed by `SELECT 3`. This affects the offline editor's
boundary preview and any command/planning path using the same dialect splitter.
The preview currently exposes that output; it is not validation or execution approval.

Implementation location:
[`PostgresSqlSplitter`](../../sqlapp-core-postgres/src/main/java/dev/sqlapp/data/db/dialect/postgres/util/PostgresSqlSplitter.java).
The shared dialect implementation now recognizes quoted tokens, including dollar
quotes, rather than special-casing CREATE FUNCTION. See the
[splitter review](sql-splitter-review.md) for version boundaries and other dialects.

Regression coverage:

- `$$` and tagged `$body$` bodies, optional language clauses and neighboring SQL.
- Internal semicolons, nested blocks, quoted strings and comments.
- Dollar-like text inside ordinary strings/comments, and missing closing tags.
- Existing `CREATE FUNCTION` behavior and supported older dialect resolution.
- The command inspection test asserts the corrected boundary count; the obsolete
  Swing README limitation has been removed.
- Parser-only regression tests remain separate from tests requiring a real database.

Initial verification: all 54 selected parser, resolver, command and preview tests passed.
See the [review record](sql-splitter-review.md#initial-verification-2026-10-25) for commands
and unexecuted scopes. No external database was used.

## sqlapp-jdbc

- [x] Schema-to-Java runtime entity generation: [specification](sqlapp-jdbc-entity-generation-spec.md)
  implemented through all four stages, with scalar mutable POJOs, explicit mappings,
  protected regeneration, Gradle task and bilingual [guide](../gradle-plugin/java-entities.md).
  Verification is limited to embedded H2/HSQLDB and offline SQL Server SQL/driver tests;
  wider real-server coverage is not claimed.

Status on 2026-12-19: stages 1 to 5 of [sqlapp-jdbc-spec.md](sqlapp-jdbc-spec.md)
are implemented and verified on H2, HSQLDB, SQLite, DuckDB, PostgreSQL 17,
MySQL 8.4, MariaDB 11.8, CockroachDB 25.4, YugabyteDB, Oracle 23ai,
SQL Server 2022, Db2 11.5, Firebird 5.0, Informix 14.10 and SAP HANA 2.0.

Completed follow-ups:

- [x] Verify and enable `getNativeUpsertStrategy()` / `getCountSqlSyntax()` for
  remaining MERGE-capable dialects (Sybase / SAP ASE, Vertica, Spanner,
  Databricks, Db2 for i / z/OS). Done 2026-12-26:
  - **Vertica** (`Vertica`): enabled `NativeUpsertStrategy.MERGE_STATEMENT` and
    `CountSqlSyntax` (`dollarQuotedStrings`); verified on Vertica CE 25.1
    (`SqlappJdbcVerticaTest`: PK/unique-key `merge`/`batchMerge`, `updateColumns`,
    `E'...'`/`$$...$$`/`WITH` `count()`; note Vertica rejects `MERGE` on tables
    with `IDENTITY`/`AUTO_INCREMENT` columns, error 4711).
  - **Sybase / SAP ASE** (`Sybase` / `Sybase15_7`): branched `Sybase15_7` at
    15.7 for `supportsMerge()` and `NativeUpsertStrategy.MERGE_STATEMENT`,
    enabled `COUNT_BIG(*)` `CountSqlSyntax` and
    `requiresSessionSettingForExplicitIdentityValues()` on `Sybase`; verified on
    SAP ASE (`SqlappJdbcSybaseTest`).
  - **Cloud Spanner** (`Spanner`): added `NativeUpsertStrategy.INSERT_OR_UPDATE`
    (primary-key-only, full-row overwrite; `EntityWriter` and `BulkExecution`
    refuse secondary unique keys, `updateColumns` and insert-only columns before
    DML) and `CountSqlSyntax` (`backslashEscapes`, `backtickQuotedIdentifiers`,
    `hashLineComments`); verified on Cloud Spanner emulator
    (`SqlappJdbcSpannerTest`).
  - **Databricks** (`Databricks`): enabled `NativeUpsertStrategy.MERGE_STATEMENT`
    and `CountSqlSyntax` (`backslashEscapes`, `backtickQuotedIdentifiers`,
    `nestedBlockComments`); verified live on a Databricks SQL Warehouse
    (`DatabricksCountAndMergeLiveTest`: `MERGE` `executeUpdate() == 1` on both
    INSERT and UPDATE branches, and `query().count()` with backticks, `\'`,
    nested block comments and `WITH` / `/*%count*/`). Note: `SqlappJdbcClient`
    transactional writes remain refused when the JDBC driver keeps auto-commit
    enabled.
  - **Db2 for i (7.4–7.6) / Db2 for z/OS (12 FL500+ / 13)**
    (`AbstractDb2HostDialect`): registered `Db2MergeFactory` (generating
    `MERGE INTO ... USING (SELECT CAST(...) FROM SYSIBM.SYSDUMMY1) AS source_`)
    and enabled `NativeUpsertStrategy.MERGE_STATEMENT` and `COUNT_BIG(*)`
    `CountSqlSyntax`. Verified against the IBM SQL Reference and unit-tested
    (`Db2IMergeAndCountSyntaxTest`, `Db2ZosMergeAndCountSyntaxTest`); not
    verified against a live host server.
- [x] Verify streaming retrieval modes and measure large-result memory usage on
  newly added databases beyond the initial four server dialects. Done 2026-12-26
  (`StreamingRetrievalTests`): streaming 64,000 rows (about 15 MiB) kept less than
  1 MiB of heap on every opt-in Docker database, SQLite and DuckDB, against about
  20 MiB for `list()`. The profiles of the other drivers are unchanged; see
  [Streaming](../data/sqlapp-jdbc.md#streaming).
- [x] Automatic `count()` for CTEs (`WITH ...`). Done 2026-12-26: the WITH clause
  stays before the count and only the main query is wrapped; `/*%count*/` marks the
  main query when the clause cannot be parsed, and data-changing CTEs are refused
  (`CountSqlConverterTest`, `SqlQueryH2Test`). Both forms executed 2026-12-26
  (`countKeepsTheWithClause`) on H2, SQLite, DuckDB, PostgreSQL, MySQL, MariaDB,
  CockroachDB, YugabyteDB, SQL Server 2022, Firebird, Oracle, Db2, Informix and
  SAP HANA.
- [x] Evaluate returning generated values from `merge()` where dialects support it.
  Evaluated 2026-12-26: see [Returning generated values from `merge()`](sqlapp-jdbc-merge-generated-values.md)
  for the per-dialect capability matrix (`ON CONFLICT ... RETURNING`,
  `MERGE ... RETURNING`, `OUTPUT INSERTED`, `FINAL TABLE`, and unsupported
  dialects), opt-in `WriteOptions.returnGeneratedValues()` design, and phased
  implementation plan.
- [x] Implement Phase 1 of [returning generated values from `merge()`](sqlapp-jdbc-merge-generated-values.md)
  (2026-12-26): added `Dialect.supportsMergeReturningResultSet()` /
  `handleMergeReturningSql(...)` (`H2_200`, `Postgres95`, `Postgres150` false,
  `Postgres170`, `Yugabyte15`, `Sqlite` 3.35+; inherited by `CockroachDB` and
  `Yugabyte11`), `WriteOptions.returnGeneratedValues()`, and the `EntityWriter`
  ResultSet path. Verified end-to-end on embedded H2 2.3.232
  (`SqlWriteH2Test`) and unit-tested on PostgreSQL, SQLite and YugabyteDB.
- [x] Implement Phase 2 of [returning generated values from `merge()`](sqlapp-jdbc-merge-generated-values.md)
  (2026-12-26): added `SqlServer2008` (`OUTPUT INSERTED.<cols>;`),
  `Firebird40`/`Firebird50` (`MERGE ... RETURNING`), `DuckDb14` (`MERGE ... RETURNING`),
  and `Mariadb10_50` (`INSERT ... ON DUPLICATE KEY UPDATE ... RETURNING`).
  Verified end-to-end on embedded SQLite 3.55 (`SqlappJdbcSqliteTest`) and
  embedded DuckDB 2.0 (`SqlappJdbcDuckDbTest`), and added
  `SqlappJdbcServerTest.mergeReturnGeneratedValues()`.
- [x] Run Docker verification of `SqlappJdbcServerTest.mergeReturnGeneratedValues()`
  (2026-12-26): verified on PostgreSQL 16 (`ON CONFLICT ... RETURNING` fallback),
  PostgreSQL 17, CockroachDB, YugabyteDB, SQL Server 2022 (including trigger-safe
  `DECLARE @sqlapp_out TABLE ... OUTPUT ... INTO @sqlapp_out` with an enabled
  `AFTER INSERT, UPDATE` trigger), Firebird 5.0, and MariaDB 11.8 (single-PK
  non-key generated column including no-op updates, plus `UNSUPPORTED` refusal
  for multi-unique-key tables), in addition to embedded H2 2.3, SQLite 3.55 and
  DuckDB 2.0.
- [x] File import: Excel (stage 2). Implemented 2026-12-20 (XLSX); see
  [sqlapp-jdbc file import](sqlapp-jdbc-file-import.md).
- [x] File import: SQL processing of staged rows and diff preview (stage 3).
  Done 2026-12-26 (`FileImportStagingTest`): `FileImport.withStaged(operation, work)`
  exposes `StagedImport` (with session-bound `client()`, `stagingTable()`,
  `stagedRowCount()`, `previewDiff()` and `apply()`), and
  `FileImport.previewDiff(operation)` computes NULL-safe insert/update/unchanged
  counts in SQL without changing the target; duplicate keys introduced by SQL are
  re-checked before `previewDiff()`/`apply()`, and staging tables are always
  cleaned up. See [sqlapp-jdbc file import](sqlapp-jdbc-file-import.md).
- [x] Measure time and memory of large file imports, also with `local_infile` enabled
  on MySQL, and the default of `stagingCommitRows`. Checked 2026-12-20:
  [measurements](sqlapp-jdbc-file-import.md#measurements).
- [x] Audit values, stage 2 of [Bean declarations](sqlapp-jdbc-bean-declarations.md):
  `@DbCreatedAt`, `@DbUpdatedAt`, `@DbCreatedBy`, `@DbUpdatedBy`, programmatic roles,
  `auditClock` and `auditActorProvider` for single and batch object writes. Done
  2026-12-25; verified on H2/HSQLDB only.
- [x] Audit values, stage 3: tree writes and entity sessions per root batch, Spring
  transaction behavior and the `DATABASE_AUDIT_VALUE` report note. Done 2026-12-25;
  verified on H2/HSQLDB only.
- [x] Verify audit application timestamps on the opt-in Docker databases
  (`AuditValueTests`). Done 2026-12-26: PostgreSQL, CockroachDB and YugabyteDB
  return zoned values in UTC; Firebird (4 digits) and SAP HANA (7 digits) needed
  dialect fractional-seconds precision.
- [x] Verify audit values on Databricks (`DatabricksAuditIntegrationTest`, SQL
  Warehouse, Databricks18_2). Done 2026-12-26: single-entity insert and update store
  the values set; `TIMESTAMP` (instant) values come back in UTC.
- [x] Refuse sqlapp-jdbc writes when the driver ignores `setAutoCommit(false)`, as
  the Databricks driver does, instead of reporting `COMMITTED` or `ROLLED_BACK` for
  statements that committed on their own. Done 2026-12-26: `UNSUPPORTED` before any
  SQL for entity, tree, SQL-update and `useTransaction` writes
  (`AutoCommitIgnoredH2Test`, `DatabricksJdbcWriteIntegrationTest`).
- [x] Explicit opt-in for non-atomic writes on databases without transactions
  (2026-12-26, `AutoCommitIgnoredH2Test`): `SqlappJdbcClient.Builder.allowNonAtomicWrites(true)`
  (default `false`) allows entity writes and standalone SQL updates when the
  driver ignores `setAutoCommit(false)`, reporting
  `TransactionOutcome.AUTO_COMMITTED` without calling `commit()` or `rollback()`.
  `inTransaction`, `useTransaction` and multi-table tree writes remain refused.
