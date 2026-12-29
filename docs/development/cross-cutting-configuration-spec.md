# Cross-cutting configuration and immutable defaults

[Development index](README.md) · [Design principles](design-principles.md) · [Migration TODO](TODO.md)

Status: implemented. Updated: 2026-12-29.

## Purpose

Replace scattered mutable static state with one explicit, immutable process-wide
configuration entry point (`SqlappConfig`) and an immutable built-in converter
registry (`Converters.standard()`).

The maintainer intentionally supports cross-cutting customization (such as
configuring ISO date formatting or custom connection/SQL handlers once at
application startup). The current design achieves this by mutating shared
singletons in place (`Converters.getDefault()`, `DefaultSqlExecutor.setInstance`,
`CommandDefaultUtils`, `DataSourceConnectionUtils`, `HtmlUtils.setLocale`,
`MvelUtils.setDefaultEncoding`), which causes:

- silent corruption of internal structural/metadata conversions, SQL literals,
  migration resume tokens, and migration hashes when global converters are
  changed;
- non-volatile static writes and race conditions across threads;
- class-load-order sensitivity when static or constructor fields capture
  mutable defaults eagerly;
- cross-build leakage inside the Gradle daemon if global static state is
  mutated;
- no per-command locale support in `GenerateHtmlDocsCommand`, whose worker
  threads render MVEL templates concurrently.

Because sqlapp is before 1.0 ([compatibility before 1.0](design-principles.md#compatibility-before-10)),
this specification prefers replacing ambiguous APIs (`Converters.getDefault()`,
`DefaultSqlExecutor`, `CommandDefaultUtils`, `HtmlUtils.setLocale`,
`MvelUtils.setDefaultEncoding`) over keeping compatibility aliases.

## Scope and explicit non-goals

### In scope

- Introduce immutable `SqlappConfig` in `sqlapp-core` as the single process-wide
  configuration snapshot, with `toBuilder()` for partial updates.
- Replace `Converters.getDefault()` with:
  - `Converters.standard()` — an immutable built-in registry for structural,
    metadata, SQL literal, resume token, migration hash, and dialect-internal
    conversions;
  - `SqlappConfig.getDefault().getConverters()` — an immutable configured
    registry for user-data formatting/export (CSV, Excel, text, JSON, MVEL,
    bean reflection) and JDBC value binding/reading.
- Deep-freeze built-in converters (`AbstractConverter` and
  `AbstractArrayConverter`) when frozen, while ensuring `clone()` returns a
  mutable copy, `getNumberFormat()` and `getParseFormats()` return defensive
  copies when frozen, and cross-package subclasses can freeze nested delegates
  via a `protected` hook.
- Move `DefaultSqlExecutor` (`sqlapp-core`), `CommandDefaultUtils`
  (`sqlapp-command`), and `DataSourceConnectionUtils` (`sqlapp-core`) mutable
  static handlers into `SqlappConfig`.
- Replace `HtmlUtils.setLocale(Locale)` with a `locale` property on
  `GenerateHtmlDocsCommand` and `GenerateHtmlDocsTask` (defaulting to
  `SqlappConfig.getDefault().getEffectiveLocale()`, with Gradle
  `convention(...)` and strict `Locale.Builder` validation), unify
  `GenerateHtmlDocsCommand.getMessage`, and propagate the command's locale to
  HTML worker threads internally.
- Remove `MvelUtils.setDefaultEncoding(String)` (zero callers in the repository;
  explicit-encoding overloads `readFileAsText(String, String)` and
  `getReader(String, String)` already exist).
- Align `ConvertDataCommand` and `ExportDataCommand` with `AbstractCommand`
  converter resolution, including their `customConverters` branch for CSV/file
  export.
- Replace eager static/constructor captures of `Converters` and handlers with
  use-time resolution (cached per `Converters` reference on hot paths) where
  the call site follows `SqlappConfig`.

### Out of scope

- **No public `ScopedValue` / `runWith(...)` API on `SqlappConfig`.** Commands
  already expose instance setters for `converters`, `sqlExecutor`, and
  connection/transaction handlers; the only missing per-execution override is
  `locale` on `GenerateHtmlDocsCommand`. Adding a fourth ambient layer would
  complicate precedence without a concrete need. `ScopedValue` may be used
  strictly as an internal implementation detail inside `GenerateHtmlDocsCommand`
  to propagate the command's locale to its `ExecutorService` workers.
- **`MvelUtils.basePath`, `MvelUtils.RANDOM`, and
  `GeneratorMvelUtils.ALLOWED_DATA_DIRECTORY`.** These are execution-scoped
  `ThreadLocal` values that production callers already save and restore in
  `finally` blocks. They are separate from process-wide defaults.
- **`ThreadContext.setObjectHandler` and
  `ThreadContext.setStringParameterHandler`**
  (`sqlapp-core/src/main/java/dev/sqlapp/thread/ThreadContext.java:337,358`).
  These are logging/thread-context SPI hooks outside this change.
- **`AbstractDataSourceCommand.newConverters()`**
  (`sqlapp-command/src/main/java/dev/sqlapp/data/db/command/AbstractDataSourceCommand.java:62`).
  This intentionally creates a fixed-format `Converters` (`Timestamp` formatted
  as `"uuuu-MM-dd HH:mm:ss"`) for `OutputTextBuilder` console/log tables and
  remains independent of `SqlappConfig`.
- **Freezing arbitrary user-implemented `Converter` classes.** `Converter` is a
  public interface; built-in `AbstractConverter` and `AbstractArrayConverter`
  subclasses enforce deep immutability, whereas third-party or custom
  `Converter` implementations are documented as outside the freeze guarantee.

## Precedence and Gradle isolation

Resolution follows three levels:

1. **Explicit instance property** on the command, client, or builder (for
   example `command.setConverters(...)`, `command.setSqlExecutor(...)`,
   `command.setLocale(...)`).
2. **Process-wide default** in `SqlappConfig.getDefault()`.
3. **Built-in immutable default** (`Converters.standard()`,
   `StandardOutSqlExecutor`, default JDBC handlers, `Locale.getDefault()`).

**Gradle rule:** Gradle tasks and plugins must never call
`SqlappConfig.setDefault(...)`. A Gradle daemon is shared across builds, so
mutating process-wide defaults would leak between projects or tasks. Project-
wide Gradle settings are passed as task property conventions/defaults instead.

## Separation by purpose: machine-consumed vs user-facing conversions

`DbDataType` and `Column` converters/formatters are consumed by machine-parsed
paths where user formatting overrides would cause silent corruption:

- **SQL literals** (`LiteralSyntax.java:165-181`): setting `toIsoDateFormat()`
  would format `Timestamp` as `'2026-12-29T00:00:00Z'`, which some databases
  reject as a SQL literal.
- **Bulk migration resume tokens** (`DefaultBulkMigrationKeysetCodec.java:22, 39`):
  a date-only custom format would drop the time component and shift the resume
  position.
- **Bulk migration canonical hashes** (`BulkMigrationHash.java:54`): replacing
  a column converter would change row hashes for identical data.
- **Generated SQL literals** (`TableGeneratorConfigFactory.java:544, 546`) and
  **internal migration changelog tables** (`DbVersionHandler.java:68`).

Therefore:

- **`DbDataType` (`DbDataType.java:781, 784`), `Column` (`Column.java:249, 271`),
  and all dialect `DbDataType` registrations (`H2`, `MySql`, `Oracle`, `DuckDb`,
  `Mdb`) use `Converters.standard()` by default.** This keeps SQL literals,
  resume tokens, and migration hashes invariant across all databases and types,
  and eliminates any inconsistency between dialect-registered types (such as
  H2/MySQL `DATETIME`) and default `DbDataType` types.
- **Per-column user-facing formatting/conversion** (`ConvertDataCommand`,
  `ExportDataCommand`, `GenerateDataFileCommand.java:553`,
  `Dialect.getValueForDisplay`) must not blindly discard dialect-specific column
  formatters (for example ClickHouse `HexBinaryConverter` at
  `ClickHouse.java:182`) when `SqlappConfig` customizes an unrelated type such
  as dates:
  - Expose `Column.getFormatter(Converters fallback)` and
    `Column.getConverter(Converters fallback)` so machine-consumed callers keep
    using `getFormatter()`/`getConverter()` (`Converters.standard()`) while
    user-facing callers pass `SqlappConfig.getDefault().getConverters()`.
  - **`Column.converter` and `Column.formatter` hold only explicitly set
    values.** `getConverter()` and `getFormatter()` must **not** store a
    resolved fallback into `this.converter` / `this.formatter` (today they do,
    and `Row.put` calls `getConverter()`, making any populated column appear
    explicitly overridden). If fallback caching is needed, store it in separate
    cache fields invalidated when `dialect`, `dataType`, or `arrayDimension`
    changes, and never copy that cache in `cloneProperties`.
  - **`Column` resolution order** (for both `getConverter(fallback)` and
    `getFormatter(fallback)`):
    1. Explicit `Column.converter` / `Column.formatter`.
    2. `Dialect.getColumnValueConverter(this)` (such as ClickHouse
       `HexBinaryConverter`).
    3. `INTERVAL` (`IntervalColumnConverter`) or array handling
       (`DefaultConverter` for `getConverter`, and `fallback::convertString` for
       `getFormatter` so arrays format as `[a, b]` / `[1, 2]` rather than
       `Object#toString` or element-type `ClassCastException`).
    4. Supplied `fallback` registry (`Converters.standard()` for no-arg
       methods; `SqlappConfig.getDefault().getConverters()` for user-facing
       callers).
    `Column` does **not** consult `DbDataType`, so default CSV output of binary
    columns stays Base64 rather than switching to `BinaryType`/`BlobType` hex
    formatting.
  - **`DbDataType` override flag (used only by `Dialect.getValueForDisplay`):**
    `DbDataType` tracks whether its converter/formatter is a dialect-specific
    or type-specific override (including `BinaryType` and `BlobType` hex
    formatters) vs a standard converter fallback. Registrations that merely
    select a standard converter (`H2` `SMALLDATETIME` and `DATETIME`, `MySQL`
    `DATETIME`) are **not** flagged as overrides, so
    `Dialect.getValueForDisplay` preserves `BinaryType`/`BlobType` hex display
    while honoring `SqlappConfig` consistently across H2, MySQL, and other
    dialects. For non-array columns, if either the converter or formatter flag
    is set on `DbDataType`, `Dialect.getValueForDisplay` takes both converter
    and formatter as a pair from `DbDataType` (so types such as Oracle `DATE`
    do not mix a date-only converter with a date-time formatter).
  - For commands with `customConverters == true` (`ConvertDataCommand`,
    `ExportDataCommand`), explicit command `converters` continue to take
    precedence across all columns as today.
- **`FixedByteLengthFileSetting.java:136`** uses fixed byte widths tied to
  standard column representations and already allows per-field customization via
  its `Consumer<FixedByteLengthFieldSetting>` callback; it remains `Standard`.
- **Direct user-facing export/import and JDBC value conversion**
  (`SqlQuery2FileCommand`, `DefaultJdbcTypeHandler`, `JdbcParameterBinder`,
  `SimpleBeanUtils`, `AbstractJsonConverter`, `SqlappJdbcClient`,
  `ParametersContext`, `ExcelUtils`, MVEL/script evaluators) use
  `SqlappConfig.getDefault().getConverters()` (or the command's explicit
  `converters` property).

## `SqlappConfig` design (`sqlapp-core`)

`dev.sqlapp.config.SqlappConfig` is a final, immutable value object held by a
single `AtomicReference<SqlappConfig>`.

```java
// Process startup customization (atomic snapshot replacement)
SqlappConfig.setDefault(SqlappConfig.getDefault().toBuilder()
        .converters(c -> c.toIsoDateFormat())
        .sqlExecutor(customExecutor)
        .locale(Locale.JAPAN)
        .build());

// Reset to built-in defaults (useful in tests)
SqlappConfig.resetDefault();
```

`toBuilder()` copies all current properties into a new builder so changing one
setting does not silently reset the other settings to built-in defaults.

### Properties

| Property | Type | Built-in default | Replaces |
|---|---|---|---|
| `converters` | `Converters` (frozen) | `Converters.standard()` | `Converters.getDefault()` (configured sites) |
| `sqlExecutor` | `SqlExecutor` | `new StandardOutSqlExecutor()` | `DefaultSqlExecutor.getInstance()/setInstance(...)` |
| `locale` | `Locale` (nullable; `null` resolves to `Locale.getDefault()` at read time; currently applied to HTML documentation only — `GenerateDataConfigCommand`, `ConvertGeneratorConfigCommand` and `GenerateNormalizationPlanCommand` continue to use `Locale.getDefault()`) | `null` | `HtmlUtils.setLocale(...)` |
| `getConnectionHandler` | `SQLFunction<DataSource, Connection>` | `DataSource::getConnection` | `DataSourceConnectionUtils.setGetConnectionHandler(...)` |
| `releaseConnectionHandler` | `ReleaseConnectionHandler` | `new ReleaseConnectionOnlyHandler()` | `CommandDefaultUtils` & `DataSourceConnectionUtils` |
| `releaseConnectionAndCloseDataSourceHandler` | `ReleaseConnectionHandler` | `new ReleaseConnectionAndCloseDataSourceHandler()` | `CommandDefaultUtils` & `DataSourceConnectionUtils` |
| `connectionExceptionHandler` | `ConnectionExceptionHandler` | `new RollbackExceptionHandler()` | `DataSourceConnectionUtils.setExceptionHandler(...)` |
| `commitHandler` | `SQLConsumer<Connection>` | `Connection::commit` | `CommandDefaultUtils.setCommitHandler(...)` |
| `lastCommitHandler` | `SQLConsumer<Connection>` | `Connection::commit` | `CommandDefaultUtils.setLastCommitHandler(...)` |
| `rollbackHandler` | `SQLConsumer<Connection>` | `Connection::rollback` | `CommandDefaultUtils.setRollbackHandler(...)` |

All handler types (`ReleaseConnectionHandler`, `ConnectionExceptionHandler`,
`SQLFunction`, `SQLConsumer`) already live in `sqlapp-core` (`dev.sqlapp.jdbc`),
so consolidating `CommandDefaultUtils` and `DataSourceConnectionUtils` in
`SqlappConfig` adds no module dependencies.

### Avoiding caller-side mutation surprises on `converters(...)`

Because `Converter` has no generic deep-copy contract for arbitrary user
implementations, `SqlappConfig.Builder` provides two explicit ways to supply
`Converters`:

1. `builder.converters(Consumer<Converters> customizer)` — creates a fresh
   `new Converters()`, passes it to `customizer`, and freezes it. The caller's
   own objects are never unexpectedly frozen.
2. `builder.converters(Converters frozenConverters)` — requires
   `frozenConverters.isFrozen() == true` (throws `IllegalArgumentException`
   otherwise, directing callers to call `.freeze()` explicitly or use the
   `Consumer<Converters>` overload).

## `Converters` immutability contract

1. **`Converters.standard()` replaces `Converters.getDefault()`.**
   `Converters.standard()` returns a permanently frozen `Converters` instance.
   Calling `put(...)`, `setConverterMap(...)`, `setStringConverter(...)`,
   `setNumberConverter(...)`, `setEnumEmptyToNull(...)`, or `toIsoDateFormat()`
   on a frozen `Converters` throws `UnsupportedOperationException`.
2. **Lazy `EnumConverter` resolution does not mutate `converterMap` and freezes
   created converters.**
   Currently `Converters.getConverterInternal` calls `this.put(clazz, ...)` for
   enums and enum arrays, which would fail on a frozen registry and clear lookup
   caches. Store dynamically created `EnumConverter` / `EnumArrayConverter`
   instances in a dedicated `enumConverters` `ConcurrentHashMap` (via
   `computeIfAbsent`) instead of `converterMap` or `resolvedConverters`, so
   unrelated `put(...)` calls do not wipe per-enum settings while
   `setConverterMap(...)` clears `enumConverters` and `freeze()` freezes its
   entries. When `this.isFrozen()` is true, call `freeze()` on the newly
   created `EnumConverter` / `EnumArrayConverter` before publishing it into
   `enumConverters`.
3. **Deep freeze for built-in converters (`AbstractConverter` and
   `AbstractArrayConverter`).**
   - `AbstractArrayConverter` implements `Converter<T>` directly and does **not**
     extend `AbstractConverter`. Both `AbstractConverter` and
     `AbstractArrayConverter` must implement freeze state (`private boolean
     frozen`, `public final boolean isFrozen()`, `public final void freeze()`,
     `protected final void checkMutable()`), and `AbstractArrayConverter.freeze()`
     must freeze its `unitConverter` delegate.
   - **Cycle termination:** `Converters` and `StringConverter`/`NumberConverter`
     hold mutual references. Every `freeze()` implementation must check
     `if (this.frozen) return;` and set `this.frozen = true` **before**
     recursing into child converters or parent `Converters`.
   - **Cross-package extensibility:** Both `AbstractConverter` and
     `AbstractArrayConverter` expose a `protected void freezeDelegates()` hook
     invoked once inside `freeze()` (after setting `this.frozen = true`), so
     converters in dialect packages (such as PostgreSQL or Phoenix) can freeze
     their own internal delegates.
   - Every setter on built-in `AbstractConverter` and `AbstractArrayConverter`
     subclasses calls `checkMutable()`. Hot-path `convertObject(...)` and
     `format(...)` methods perform no extra work.
   - **`clone()` resets `frozen = false` via a `protected` helper:**
     `AbstractConverter` and `AbstractArrayConverter` do not currently define
     `clone()`, and `frozen` is `private`. Provide a `protected final void
     unfreeze()` method on both base classes (intended exclusively for
     `clone()` implementations) and call it in `AbstractJava8DateConverter.clone()`
     and any other built-in converter `clone()` override, so `Oracle.java:258`
     (`dates.getZonedDateTimeConverter().clone().setFormat(...)`) and
     `ConvertersExtension` continue to work without change.
   - **Defensive getter copies when frozen (without hurting hot paths):**
     - `AbstractNumberConverter.getNumberFormat()` returns
       `numberFormat == null ? null : (NumberFormat) numberFormat.clone()` when
       `isFrozen()` is true. Internal converter code (including null checks and
       parsing in `AbstractNumberConverter`, `BigDecimalConverter`, and
       `BigIntegerConverter`) must read the `numberFormat` field directly (via
       a `protected` non-cloning accessor or field) instead of calling
       `getNumberFormat()`, so hot paths perform zero cloning.
     - `BigDecimalConverter` and `BigIntegerConverter` must set
       `format.setParseBigDecimal(true)` inside `setNumberFormat(...)` (not
       lazily inside `convert(String)` via `getNumberFormat()`), so freezing a
       configured `BigDecimalConverter` / `BigIntegerConverter` does not cause
       `parse(...)` to return `Long`/`Double` and fail with `ClassCastException`.
     - `AbstractJava8DateConverter.getParseFormats()` returns
       `parseFormats == null ? null : parseFormats.clone()` when `isFrozen()`
       is true; internal parsing reads `this.parseFormats` directly.
   - Custom `Converter` implementations that do not extend `AbstractConverter`
     or `AbstractArrayConverter` are explicitly documented as outside the freeze
     guarantee.

## Eliminating stale static and constructor captures

Replacing in-place mutation with `AtomicReference<SqlappConfig>` means any site
that caches `Converters` or a handler in a `static` field or at construction
time will miss subsequent `SqlappConfig.setDefault(...)` calls. Every
configured call site must resolve at use time, with reference-keyed caching on
hot paths:

| Location | Current capture | Required change |
|---|---|---|
| `SimpleBeanUtils.java:69` | `private static Converters converters = Converters.getDefault();` | Resolve `SqlappConfig.getDefault().getConverters()` inside `getConverters()`. |
| `AbstractJsonConverter.java:77` | `private static Converters converters = Converters.getDefault();` | Resolve `SqlappConfig.getDefault().getConverters()` at use time. |
| `DefaultJdbcTypeHandler.java:55` | Captures `Converter` in constructor (and `Dialect` is cached statically in `DialectHolder`) | Store `defaultClass` when no explicit converter was passed and resolve from `SqlappConfig.getDefault().getConverters()` on `setObject`/`getObject`. Cache `(Converters source, Converter<?> resolved)` in a single `volatile` record field so hot-path bulk reads/writes pay only a reference equality check (`cached.source() == current`) with zero map lookup when config has not changed. Dialect-specific overrides (such as `IntervalColumnConverter`) remain fixed. |
| `IntType.java:40` (and any sibling `AbstractNoSizeType` subclasses) | Passes `this.getConverter()` to `new DefaultJdbcTypeHandler(jdbcType, this.getConverter())`, fixing the standard converter onto the JDBC handler | Construct `new DefaultJdbcTypeHandler(this.getDataType())` (or rely on `setDataType(DataType.INT)` which already creates it) so `INT` follows `SqlappConfig` consistently with other types. |
| `Column.java:228` (`cloneProperties`) | Calls `clone.setConverter(this.getConverter())`, which materializes the fallback converter as an explicit override on cloned columns | Copy only the explicit `this.converter` and `this.formatter` fields when non-null (never copy fallback caches), leaving unset converters/formatters unset on the clone. |
| `AbstractCommand.java:60` | `private Converters converters = Converters.getDefault();` | Default field to `null`; `getConverters()` returns `converters != null ? converters : SqlappConfig.getDefault().getConverters()`. |
| `ConvertDataCommand.java:111, 115, 335` and `ExportDataCommand.java:93, 97, 224` | Shadow `AbstractCommand.converters` with `new Converters()` and branch on `customConverters ? converters.convertString(value) : column.getFormatter().format(value)` | Remove the shadowing field so both commands inherit `AbstractCommand`'s lazy resolution. Keep `customConverters` for explicit command overrides; otherwise format via `column.getFormatter(SqlappConfig.getDefault().getConverters()).format(value)` so dialect-specific column formatters (such as ClickHouse `HexBinaryConverter`) are preserved while standard columns follow `SqlappConfig`. |
| `GenerateDataFileCommand.java:553` | Calls `column.getConverter()` / `column.getFormatter()` directly | Use `column.getConverter(SqlappConfig.getDefault().getConverters())` and `column.getFormatter(SqlappConfig.getDefault().getConverters())` so user-facing file generation honors `SqlappConfig` while preserving dialect-specific overrides. |
| `Dialect.getValueForDisplay` | Uses the `DbDataType` converter/formatter first, then `Column` | Use the `DbDataType` converter/formatter when flagged as a dialect-specific or type-specific override (such as `BinaryType`/`BlobType` hex); otherwise use `column.getConverter(configured)` / `column.getFormatter(configured)`. |
| `AbstractDataSourceCommand.java:48-57` | Captures 5 `CommandDefaultUtils` handlers in field initializers | Default fields to `null`; getters fall back to `SqlappConfig.getDefault()`. |
| `AbstractFile2DataSourceCommand.java:56` | Captures `DefaultSqlExecutor.getInstance()` in field initializer | Default field to `null`; `getSqlExecutor()` falls back to `SqlappConfig.getDefault().getSqlExecutor()`. |
| `GeneratedKeyInfo.java:91`, `ResultSetNextHandler.java:30`, `SequenceGetter.java:49`, `OutputTextBuilder.java:40`, `SqlappJdbcClient.java:1554` | Capture `Converters.getDefault()` in field initializer or constructor | Default field to `null` (or resolve dynamically) so `SqlappConfig.getDefault().getConverters()` is consulted unless explicitly overridden. |

## HTML documentation locale (`HtmlUtils` and `GenerateHtmlDocsCommand`)

1. Add `private Locale locale;` to `GenerateHtmlDocsCommand` and
   `@Input Property<String> getLocale()` to `GenerateHtmlDocsTask`, initialized
   with `.convention(Locale.getDefault().toLanguageTag())` (matching
   `GenerateNormalizationPlanTask`) so the effective locale is always tracked
   as a Gradle task input for up-to-date and build-cache correctness.
2. Parse the Gradle `locale` string using
   `new Locale.Builder().setLanguageTag(tag).build()` (matching
   `ConvertersExtension`) instead of `Locale.forLanguageTag(...)`, so malformed
   language tags fail fast with an explicit error instead of silently falling
   back to an empty locale.
3. Effective locale for a command run is:
   `command.getLocale() != null ? command.getLocale() : SqlappConfig.getDefault().getEffectiveLocale()`
   (where `getEffectiveLocale()` returns `locale != null ? locale : Locale.getDefault()`).
4. Remove `HtmlUtils.setLocale(Locale)` and the static `HtmlUtils.locale` field.
5. Keep `HtmlUtils.getMessage(String)` and `HtmlUtils.getMessage(String, String)`
   signatures unchanged so all MVEL HTML templates (`@{getMessage("Table")}`)
   continue to work without modification. Internally, `HtmlUtils.getResourceBundle()`
   reads an internal `ScopedValue<Locale>` (bound only during
   `GenerateHtmlDocsCommand` execution), falling back to
   `SqlappConfig.getDefault().getEffectiveLocale()`.
6. In `GenerateHtmlDocsCommand`, wrap `ExecutorService.submit(...)` calls (the
   single worker-dispatch point when `multiThread = true`) so each worker task
   runs inside `ScopedValue.where(HtmlUtils.ACTIVE_LOCALE, effectiveLocale).run(...)`.
7. Unify `GenerateHtmlDocsCommand.getMessage(String)` (currently calling
   `Locale.getDefault()` directly at line 151) and `virtualForeignKeyLabel`
   (line 131) to use the same effective locale.

## Classification of all 176 production `Converters.getDefault()` call sites

Every non-test call site in `**/src/main/**` (176 occurrences across 98 files,
including `EntityGenerator.java:69` added in `5cbf65584`) is classified into
one of two targets:

- **`Standard`** → `Converters.standard()` (immutable built-in conversion for
  schema metadata, catalog columns, DDL/SQL literals, migration tokens/hashes,
  internal options, or dialect-specific fixed types).
- **`Configured`** → `SqlappConfig.getDefault().getConverters()` (resolved at
  use time; honors process-wide converter customization for user data, JDBC
  value binding/reading, expressions, beans, JSON, Excel, and file output).
  Sites with an existing instance field are marked **`Configured (lazy field)`**.

### Summary by module

| Module | Files | Call sites | `Standard` | `Configured` |
|---|---:|---:|---:|---:|
| `sqlapp-core` | 52 | 104 | 74 | 30 |
| `sqlapp-command` | 12 | 16 | 5 | 11 |
| `sqlapp-core-oracle` | 5 | 12 | 12 | 0 |
| `sqlapp-core-hirdb` | 2 | 9 | 9 | 0 |
| `sqlapp-core-sqlserver` | 6 | 7 | 7 | 0 |
| `sqlapp-core-h2` | 2 | 5 | 5 | 0 |
| `sqlapp-core-mysql` | 4 | 5 | 5 | 0 |
| `sqlapp-core-postgres` | 3 | 4 | 4 | 0 |
| `sqlapp-core-saphana` | 4 | 4 | 4 | 0 |
| `sqlapp-gradle-plugin` | 1 | 3 | 3 | 0 |
| `sqlapp-jdbc` | 3 | 3 | 0 | 3 |
| `sqlapp-core-duckdb` | 2 | 2 | 2 | 0 |
| `sqlapp-core-hsql` | 1 | 1 | 1 | 0 |
| `sqlapp-core-mdb` | 1 | 1 | 1 | 0 |
| **Total** | **98** | **176** | **132** | **44** |

### `sqlapp-core` (52 files, 104 sites)

| File | Lines | Count | Target | Rationale |
|---|---|---:|---|---|
| `dev/sqlapp/data/converter/NumberConverter.java` | 75 | 1 | `Standard` | Fallback when standalone `NumberConverter` has no parent `Converters` |
| `dev/sqlapp/data/db/datatype/AbstractLengthType.java` | 137 | 1 | `Standard` | Internal type metadata (`defaultLength` to `Long`) |
| `dev/sqlapp/data/db/datatype/AbstractPrecisionType.java` | 139 | 1 | `Standard` | Internal type metadata (`maxPrecision` to `Long`) |
| `dev/sqlapp/data/db/datatype/BoxType.java` | 37 | 1 | `Standard` | Geometry type built-in converter |
| `dev/sqlapp/data/db/datatype/CircleType.java` | 37 | 1 | `Standard` | Geometry type built-in converter |
| `dev/sqlapp/data/db/datatype/DbDataType.java` | 781, 784 | 2 | `Standard` | Machine-consumed SQL literals (`LiteralSyntax`), consistent with dialect types |
| `dev/sqlapp/data/db/datatype/DbDataType.java` | 1042 | 1 | `Standard` | Internal numeric bound calculation (`Integer`) |
| `dev/sqlapp/data/db/datatype/DefaultJdbcTypeHandler.java` | 55 | 1 | `Configured` | JDBC bind/read value conversion (dynamic lookup with reference-keyed cache) |
| `dev/sqlapp/data/db/datatype/LineType.java` | 37 | 1 | `Standard` | Geometry type built-in converter |
| `dev/sqlapp/data/db/datatype/LsegType.java` | 37 | 1 | `Standard` | Geometry type built-in converter |
| `dev/sqlapp/data/db/datatype/PathType.java` | 37 | 1 | `Standard` | Geometry type built-in converter |
| `dev/sqlapp/data/db/datatype/PointType.java` | 37 | 1 | `Standard` | Geometry type built-in converter |
| `dev/sqlapp/data/db/datatype/PolygonType.java` | 37 | 1 | `Standard` | Geometry type built-in converter |
| `dev/sqlapp/data/db/datatype/util/TypeInformation.java` | 276, 292, 389, 409 | 4 | `Standard` | DDL type-string parsing (`Long`/`Integer`) |
| `dev/sqlapp/data/db/metadata/MetadataReader.java` | 674, 694, 745, 784, 806, 826, 983 | 7 | `Standard` | Catalog metadata extraction (`String`/`Boolean`) |
| `dev/sqlapp/data/db/metadata/ReaderUtils.java` | 33, 44 | 2 | `Standard` | Catalog metadata helpers (`Boolean`/`Integer`) |
| `dev/sqlapp/data/parameter/ParametersContext.java` | 57 | 1 | `Configured` | User SQL/template parameter conversion |
| `dev/sqlapp/data/schemas/AbstractColumn.java` | 382, 415, 680 | 3 | `Standard` | Schema model `length`/`octetLength`/`scale` |
| `dev/sqlapp/data/schemas/Column.java` | 249, 271 | 2 | `Standard` | Used by `LiteralSyntax`, `DefaultBulkMigrationKeysetCodec`, and `BulkMigrationHash` |
| `dev/sqlapp/data/schemas/DbInfo.java` | 50 | 1 | `Standard` | Schema specifics/statistics map lookup |
| `dev/sqlapp/data/schemas/Difference.java` | 55, 80, 102, 124 | 4 | `Standard` | Schema diff property value coercion |
| `dev/sqlapp/data/schemas/FunctionReturning.java` | 272, 308, 344 | 3 | `Standard` | Schema model `maxLength`/`octetLength`/`scale` |
| `dev/sqlapp/data/schemas/PartitionFunction.java` | 220, 253, 310, 432, 433 | 5 | `Standard` | Schema model length/scale and partition boundary comparison |
| `dev/sqlapp/data/schemas/SchemaObjectProperties.java` | 4221 | 1 | `Standard` | Schema XML/property serialization |
| `dev/sqlapp/data/schemas/SchemaProperties.java` | 7853, 7854 | 2 | `Standard` | Schema property deep copy (`clone()`) |
| `dev/sqlapp/data/schemas/Sequence.java` | 85, 120, 163 | 3 | `Standard` | Schema model `BigInteger`/`Integer` sequence attributes |
| `dev/sqlapp/data/schemas/properties/CacheSizeProperty.java` | 41, 47 | 2 | `Standard` | Schema property setter (`Integer`) |
| `dev/sqlapp/data/schemas/properties/ContentProperty.java` | 37 | 1 | `Standard` | Schema property setter (`byte[]`) |
| `dev/sqlapp/data/schemas/properties/HighValueProperty.java` | 45 | 1 | `Standard` | Schema property setter (`String`) |
| `dev/sqlapp/data/schemas/properties/IncrementByProperty.java` | 39, 45 | 2 | `Standard` | Schema property setter (`BigInteger`) |
| `dev/sqlapp/data/schemas/properties/LowValueProperty.java` | 45 | 1 | `Standard` | Schema property setter (`String`) |
| `dev/sqlapp/data/schemas/properties/MaxValueProperty.java` | 39, 45 | 2 | `Standard` | Schema property setter (`BigInteger`) |
| `dev/sqlapp/data/schemas/properties/MinValueProperty.java` | 39, 45 | 2 | `Standard` | Schema property setter (`BigInteger`) |
| `dev/sqlapp/data/schemas/properties/NextValueProperty.java` | 45, 51 | 2 | `Standard` | Schema property setter (`BigInteger`) |
| `dev/sqlapp/data/schemas/properties/StartValueProperty.java` | 39, 45 | 2 | `Standard` | Schema property setter (`BigInteger`) |
| `dev/sqlapp/jdbc/sql/GeneratedKeyInfo.java` | 91 | 1 | `Configured (lazy field)` | JDBC generated key conversion |
| `dev/sqlapp/jdbc/sql/JdbcParameterBinder.java` | 91, 98, 100, 102, 104, 110 | 6 | `Configured` | JDBC PreparedStatement parameter binding |
| `dev/sqlapp/jdbc/sql/JdbcTreeDataValueVerifier.java` | 724 | 1 | `Configured` | User data normalization during tree verification |
| `dev/sqlapp/jdbc/sql/ResultSetNextHandler.java` | 30 | 1 | `Configured (lazy field)` | ResultSet row reading |
| `dev/sqlapp/jdbc/sql/SequenceGetter.java` | 49 | 1 | `Configured (lazy field)` | JDBC sequence value retrieval |
| `dev/sqlapp/thread/ThreadContext.java` | 236 | 1 | `Standard` | Internal MDC `sqlProcessTime` to `Long` |
| `dev/sqlapp/util/AbstractIterator.java` | 149 | 1 | `Configured` | User collection/object iteration conversion |
| `dev/sqlapp/util/AbstractJsonConverter.java` | 77 | 1 | `Configured` | JSON serialization/deserialization (remove static capture) |
| `dev/sqlapp/util/AbstractSqlBuilder.java` | 2313, 2323, 2335, 3136 | 4 | `Standard` | DDL/SQL builder property and token formatting |
| `dev/sqlapp/util/DbUtils.java` | 227, 229, 231 | 3 | `Standard` | Database version string parsing (`Integer`) |
| `dev/sqlapp/util/OutputTextBuilder.java` | 40 | 1 | `Configured (lazy field)` | Text table/report formatting |
| `dev/sqlapp/util/SimpleBeanUtils.java` | 69 | 1 | `Configured` | Bean reflection conversion (remove static capture) |
| `dev/sqlapp/util/SimpleBeanWrapper.java` | 602, 722, 1237 | 3 | `Configured` | Bean property get/set coercion |
| `dev/sqlapp/util/SqlExecuter.java` | 443, 467 | 2 | `Configured` | Scalar query result conversion |
| `dev/sqlapp/util/eval/mvel/MvelUtils.java` | 468 | 1 | `Configured` | User MVEL expression `beginningOfQuarter` date coercion |
| `dev/sqlapp/util/eval/script/CompiledScriptEvaluator.java` | 110, 123, 146, 151 | 4 | `Configured` | User script expression result conversion |
| `dev/sqlapp/util/eval/script/ScriptEvaluator.java` | 95, 108, 131, 136 | 4 | `Configured` | User script expression result conversion |
| `dev/sqlapp/util/xml/StringToTimestampSetValue.java` | 31 | 1 | `Standard` | Schema XML timestamp attribute parsing |

### `sqlapp-command` (12 files, 16 sites)

| File | Lines | Count | Target | Rationale |
|---|---|---:|---|---|
| `dev/sqlapp/data/db/command/AbstractCommand.java` | 60 | 1 | `Configured (lazy field)` | Base command converter registry |
| `dev/sqlapp/data/db/command/SqlQuery2FileCommand.java` | 61 | 1 | `Configured` | Query result to file string formatting |
| `dev/sqlapp/data/db/command/generator/GeneratorConfigWorkbook.java` | 244 | 1 | `Configured` | Generator workbook value coercion |
| `dev/sqlapp/data/db/command/generator/GeneratorPreviewValidator.java` | 199 | 1 | `Configured` | Generated data preview validation |
| `dev/sqlapp/data/db/command/generator/InsertDataTreeJsonlCommand.java` | 211 | 1 | `Configured` | JSONL tree value conversion |
| `dev/sqlapp/data/db/command/generator/config/TableGeneratorConfig.java` | 492, 754 | 2 | `Configured` | Generated row value coercion/comparison |
| `dev/sqlapp/data/db/command/generator/config/strategy/WeightedSelectionFunction.java` | 85 | 1 | `Configured` | Generator weight coercion to `BigDecimal` |
| `dev/sqlapp/data/db/command/generator/factory/TableGeneratorConfigFactory.java` | 544, 546 | 2 | `Standard` | Sample SQL literal generation (must stay valid SQL) |
| `dev/sqlapp/data/db/command/html/HtmlUtils.java` | 269 | 1 | `Standard` | Internal `zeroToEmpty(Number)` check (`Long`) |
| `dev/sqlapp/data/db/command/html/RenderOptions.java` | 72 | 1 | `Standard` | Internal HTML render option flag (`Boolean`) |
| `dev/sqlapp/data/db/command/migration/schema/DbVersionHandler.java` | 68 | 1 | `Standard` | Reads/writes sqlapp's own migration changelog table |
| `dev/sqlapp/data/db/command/util/ExcelUtils.java` | 271, 306, 711 | 3 | `Configured` | Excel cell reading/writing |

### Dialect modules (30 files, 50 sites)

All dialect call sites are `Standard`: they convert database catalog metadata,
DDL option flags, wire/native-load binary formats, or fixed database-type
converters (for example `Oracle` whole-second `DATE`, `H2`/`MySQL`/`DuckDB`/`Mdb`
type registration, and `Geometry` WKB/WKT codecs). Customizing application date
or boolean strings must not break dialect catalog readers, SQL literals, or
native loaders.

| Module | File | Lines | Count | Target |
|---|---|---|---:|---|
| `sqlapp-core-duckdb` | `DuckDb.java` | 281 | 1 | `Standard` |
| `sqlapp-core-duckdb` | `DuckDbColumnReader.java` | 111 | 1 | `Standard` |
| `sqlapp-core-h2` | `H2.java` | 183, 184, 189, 190 | 4 | `Standard` |
| `sqlapp-core-h2` | `H2GeometryJdbcTypeHandler.java` | 65 | 1 | `Standard` |
| `sqlapp-core-hirdb` | `HiRDBArrayJdbcTypeHandler.java` | 137 | 1 | `Standard` |
| `sqlapp-core-hirdb` | `HiRDBNativeLoad.java` | 292, 310, 320, 330, 346, 355, 364, 386 | 8 | `Standard` |
| `sqlapp-core-hsql` | `HsqlProcedureReader.java` | 119 | 1 | `Standard` |
| `sqlapp-core-mdb` | `Mdb.java` | 154 | 1 | `Standard` |
| `sqlapp-core-mysql` | `MySql.java` | 252, 253 | 2 | `Standard` |
| `sqlapp-core-mysql` | `MySqlGeometryJdbcTypeHandler.java` | 73 | 1 | `Standard` |
| `sqlapp-core-mysql` | `MySqlBulkDataInputStream.java` | 201 | 1 | `Standard` |
| `sqlapp-core-mysql` | `MySqlUtils.java` | 82 | 1 | `Standard` |
| `sqlapp-core-oracle` | `Oracle.java` | 258 | 1 | `Standard` |
| `sqlapp-core-oracle` | `OracleGeometryJdbcTypeHandler.java` | 61 | 1 | `Standard` |
| `sqlapp-core-oracle` | `Oracle12cColumnReader.java` | 69, 89, 93, 97, 101, 104, 108, 111 | 8 | `Standard` |
| `sqlapp-core-oracle` | `OracleMetadataUtils.java` | 462 | 1 | `Standard` |
| `sqlapp-core-oracle` | `OracleSqlBuilder.java` | 668 | 1 | `Standard` |
| `sqlapp-core-postgres` | `PostgresGeometryJdbcTypeHandler.java` | 64, 77 | 2 | `Standard` |
| `sqlapp-core-postgres` | `PostgresAlterTableFactory.java` | 276 | 1 | `Standard` |
| `sqlapp-core-postgres` | `PostgresIndexOptions.java` | 44 | 1 | `Standard` |
| `sqlapp-core-saphana` | `SapHanaGeometryJdbcTypeHandler.java` | 58 | 1 | `Standard` |
| `sqlapp-core-saphana` | `SapHanaSequenceReader.java` | 85 | 1 | `Standard` |
| `sqlapp-core-saphana` | `SapHanaUtils.java` | 93 | 1 | `Standard` |
| `sqlapp-core-saphana` | `SapHanaIndexOptions.java` | 59 | 1 | `Standard` |
| `sqlapp-core-sqlserver` | `SqlServerGeometryJdbcTypeHandler.java` | 55 | 1 | `Standard` |
| `sqlapp-core-sqlserver` | `BulkData.java` | 174 | 1 | `Standard` |
| `sqlapp-core-sqlserver` | `SqlServer2005TableReader.java` | 191 | 1 | `Standard` |
| `sqlapp-core-sqlserver` | `SqlServer2005CreateTriggerFactory.java` | 58 | 1 | `Standard` |
| `sqlapp-core-sqlserver` | `SqlServer2008CreateTableFactory.java` | 83, 95 | 2 | `Standard` |
| `sqlapp-core-sqlserver` | `SqlServerIndexOptions.java` | 72 | 1 | `Standard` |

### `sqlapp-gradle-plugin` and `sqlapp-jdbc` (4 files, 6 sites)

| Module | File | Lines | Count | Target | Rationale |
|---|---|---|---:|---|---|
| `sqlapp-gradle-plugin` | `GenerateSqlTaskProperties.java` | 59, 67, 75 | 3 | `Standard` | Task numeric properties (`long`/`int`) |
| `sqlapp-jdbc` | `EntityGenerator.java` | 69 | 1 | `Configured` | Inspects registered converter target types so custom types registered in `SqlappConfig` are recognized during generation |
| `sqlapp-jdbc` | `ImportValues.java` | 276 | 1 | `Configured` | Imported user row value comparison |
| `sqlapp-jdbc` | `SqlappJdbcClient.java` | 1554 | 1 | `Configured (lazy field)` | Client default converter registry |

## Implementation sequence and verification

Each phase must leave the entire repository compiling and passing tests.

1. **Phase 1 — `Converters` freeze, `SqlappConfig`, and core/dialect migration (`sqlapp-core` and dialects)**
   - Implement `freeze()` on `AbstractConverter`, `AbstractArrayConverter`, and
     `Converters` (including cycle termination, `protected void freezeDelegates()`,
     `protected final void unfreeze()` for `clone()` overrides, lazy
     `EnumConverter` freezing and cache isolation, `setParseBigDecimal(true)`
     in `setNumberFormat(...)` with direct internal field reads, and defensive
     copies in `AbstractNumberConverter.getNumberFormat()` and
     `AbstractJava8DateConverter.getParseFormats()`).
   - Add `Converters.standard()`, `SqlappConfig` (with `toBuilder()`,
     connection/transaction handlers, `SqlExecutor`, and `Locale`), and
     `Column.getFormatter(Converters)` / `Column.getConverter(Converters)` with
     dialect-override tracking on `DbDataType`.
   - Update `DataSourceConnectionUtils` to delegate to `SqlappConfig` and remove
     its static setters; keep `DefaultSqlExecutor` temporarily delegating to
     `SqlappConfig.getDefault().getSqlExecutor()` until Phase 2 migrates its
     caller; remove `MvelUtils.setDefaultEncoding`.
   - Make `DbDataTypeCollection` caches (`DbDataTypeCollection.java:53-57, 94`)
     thread-safe for shared `Dialect` instances: replace unsynchronized
     `HashMap`/`EnumMap` cache writes with concurrent caches using a record key
     (type name + nullable length) so `null` lengths work safely with
     `ConcurrentHashMap`.
   - Migrate all `sqlapp-core` and dialect callers according to the table above
     (including reference-cached dynamic lookup in `DefaultJdbcTypeHandler`,
     `IntType.java:40`, `Column.cloneProperties:228`, `Dialect.getValueForDisplay`,
     `SimpleBeanUtils`, and `AbstractJsonConverter`).
   - **Phase 1 tests:**
     - `Converters.standard()` deep immutability (registry, `AbstractConverter`,
       `AbstractArrayConverter`, `getNumberFormat()`, `getParseFormats()`,
       `clone()` mutability, frozen lazy `EnumConverter`, mutual-reference cycle
       termination, and frozen `BigDecimalConverter`/`BigIntegerConverter` with
       a custom `DecimalFormat`).
     - `SqlappConfig` atomic swap, `toBuilder()` preservation, `resetDefault()`,
       and rejection of unfrozen `Converters` passed directly to the builder.
     - Invariance under customization: configuring `SqlappConfig` with
       `toIsoDateFormat()` does **not** alter SQL literals (`LiteralSyntax`),
       bulk migration resume tokens (`DefaultBulkMigrationKeysetCodec`), or
       migration hashes (`BulkMigrationHash`), while it **does** take effect for
       `JdbcParameterBinder`, `DefaultJdbcTypeHandler` (including `INT`),
       `Dialect.getValueForDisplay` (including H2 and MySQL `DATETIME`), and
       `SimpleBeanUtils` even after class initialization.
     - `Column.getConverter(Converters)` / `getFormatter(Converters)` returns
       the same result whether or not `Row.put`, `getConverter()`, or
       `getFormatter()` ran first, and the same holds for a cloned `Column`.
     - Concurrent `DbDataTypeCollection` lookup test from multiple threads
       against a single shared `Dialect`.
2. **Phase 2 — `sqlapp-command`, `sqlapp-jdbc`, `sqlapp-gradle-plugin`, and cleanup**
   - Remove `CommandDefaultUtils`; switch `AbstractCommand`,
     `AbstractDataSourceCommand`, `AbstractFile2DataSourceCommand`,
     `ConvertDataCommand`, `ExportDataCommand`, `GenerateDataFileCommand:553`,
     `EntityGenerator`, and `SqlappJdbcClient` to `SqlappConfig` /
     `Column.getFormatter(Converters)` resolution.
   - Add `locale` to `GenerateHtmlDocsCommand` and `GenerateHtmlDocsTask`
     (with `convention(...)` and `Locale.Builder`), remove `HtmlUtils.setLocale`,
     unify `GenerateHtmlDocsCommand.getMessage`, and propagate locale internally
     across worker `submit(...)`.
   - Fix `GenerateHtmlDocsCommand` thread-safety issues alongside `submit(...)`:
     - Shut down internally created `ExecutorService` instances in `finally`
       (leaving caller-supplied executors open).
     - Clone `context` **before** submitting `outputMenu` tasks in
       `writeSchemas`, `writeTables`, `outputMenuAndDetail`, and
       `outputMenuAndDetailWithBodys`, so worker threads do not mutate a
       `context` while it is being cloned.
     - Pre-compile `HtmlRenderer` templates before task submission and verify
       whether the `NullPointerException`/`ConcurrentModificationException`
       retry catches can be removed cleanly.
   - Remove `DefaultSqlExecutor` and `Converters.getDefault()` once all 176
     production and test callers are migrated.
   - **Phase 2 tests:**
     - Per-column precedence in CSV/Excel/data-file export: `SqlappConfig`
       `toIsoDateFormat()` applies to date/timestamp columns while preserving
       dialect-specific formatters on unrelated columns (such as ClickHouse
       `HexBinaryConverter`), default CSV output of a binary column stays
       unchanged (Base64), and explicit `command.setConverters(...)` overrides
       all columns.
     - Concurrent multi-threaded `GenerateHtmlDocsCommand` runs with distinct
       locales, plus invalid language tag rejection in `GenerateHtmlDocsTask`.
3. **Phase 3 — Documentation synchronization**
   - Update `docs/data/converters.md`, `docs/upgrading.md`, `docs/development/TODO.md`,
     `docs/development/design-principles.md`, and corresponding Japanese
     translations per `sqlapp-docs-sync`.
