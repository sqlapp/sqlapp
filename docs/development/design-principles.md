# Design principles and agreed decisions

[Documentation index](../README.md) · [Development index](README.md)

Status: living record of maintainer decisions. Updated: 2027-01-01.

This page records cross-cutting rules and decisions that are not obvious from the
code. Humans and AI agents should read it before changing behavior. Where a rule
here is more specific than a general instruction in `AGENTS.md`, this page wins;
when a requested change contradicts a rule here, point out the conflict and ask
instead of choosing silently. Feature specifications in this directory hold the
detailed decisions for each feature; this page only collects the ones that apply
across features or that are easy to get wrong.

When the maintainer agrees on a new cross-cutting decision, add it here with its
month, and update or remove entries that it supersedes.

## Usability before strictness

- Azure SQL Database filegroup CREATE/DROP is intentionally skipped, retaining
  an explanatory comment rather than rejecting the request. Filegroup metadata
  stays readable; SQL Server and Managed Instance retain their native lifecycle
  behavior. This requires a known Azure SQL Database target, not inference from
  a source filegroup or version 12 alone. (2027-01)

This is the most important viewpoint when choosing a default or a check: start
from how the feature is really used. Pursuing strictness for its own sake
produces features that nobody uses. (2026-12)

- Weigh consistency between databases, and every additional refusal, against the
  ordinary workflow. For example, DuckDB is mostly a work database, so sqlapp
  Transform recreates its outputs without `rebuildStructure`, although SQLite
  rejects the same structural change.
- Do not refuse on suspicion. When a problem can be checked, refuse only when it
  is real; when it cannot, continue and report it. For example, a view that only
  mentions the name of a rebuilt output does not stop a structural rebuild.
- This does not allow silent loss: report what is lost or not guaranteed, as
  described in [Migration behavior](#migration-behavior).

## Product direction

- sqlapp is a general-purpose database tool. Migration between databases and from
  legacy systems is the current main target, not a limit on scope. (2026-12)
- Safety basics such as DDL risk diagnostics, drift checks, rehearsal, reference
  data diffs and CI reports belong in the open-source feature set. Differentiation
  comes from breadth of supported databases and one consistent path from
  migration to verification, not from gated features. (2026-12)
- Operational features such as partition maintenance run primarily from
  `sqlapp-command` and Gradle, including scheduled (cron) runs. `sqlapp-swing`
  makes features easier to use; it may also run them but is not the primary
  execution path. (2026-12)
- sqlapp Desktop mainly supports a Gradle project that uses sqlapp: ER diagram
  maintenance, Schema change management and test data. Transfer between databases stays
  available without a project but is not its main purpose. It relies on the usual project
  folders and shared commands; it does not start Gradle or read build scripts. See
  [Desktop project support](desktop-project-support-spec.md). (2027-01)

## Performance

- Performance is a first-class requirement. Prefer set-based and allocation-aware
  implementations, and avoid N+1 metadata queries (see `AGENTS.md`).
- Schema object names are interned with `String.intern()` on purpose to reduce
  memory use for large schemas. Do not remove the interning as a cleanup. (2026-11)

## Ranges are half-open

Ranges are treated as `min <= x < max` throughout, following how dates are
naturally expressed. The upper bound is exclusive. For example, test data
generation with `minValue` 1 January and `maxValue` 1 March produces dates up to
28 or 29 February. Apply the same convention to new range settings unless a
database or external format dictates otherwise, and document any exception.
(2026-12)

## Value conversion

The converters in `dev.sqlapp.data.converter` are used heavily, and their policy
is to convert whenever a reasonable value exists rather than reject input.
(2026-11)

- `BooleanConverter` treats `BigDecimal("1.00")` as `true`.
- Integer converters (`Byte`, `Short`, `Integer`, `Long`) throw only for values
  outside the target range. Truncating a fractional part remains allowed, because
  callers sometimes pass floating-point values on purpose.
- Converting an interval string to `Duration` must not drop days. When the value
  contains years or months, still convert as far as possible.
- `DurationConverter` normalizes years and months to total months for text,
  `IntervalValue` and `Period` inputs. Complete 12-month groups use 365.25 days
  and remaining months use 30 days; days use 24 hours. This is a fixed
  approximation without a reference date, not calendar arithmetic, and is not
  additive across the 12-month boundary. Negative and mixed-sign year/month
  fields follow the same normalization. (2026-12)
- `Instant` to `Duration` keeps its current behavior.
- String output of date and time values includes milliseconds only when they are
  non-zero.
- `Converters.standard()` is an immutable built-in registry for schema metadata,
  SQL literals, resume tokens and hashes. Process-wide customization uses the
  immutable `dev.sqlapp.config.SqlappConfig` snapshot with three-level
  precedence (`explicit instance > SqlappConfig.getDefault() > built-in`).
  Gradle tasks never mutate `SqlappConfig`. `SqlappConfig.locale` currently
  applies to HTML documentation only. (2026-12)

## Data type and value semantics

- `Column.length` follows the database's own semantics: characters or bytes,
  depending on the type and database. The Schema model does not keep a separate
  byte count; a declared size must be in `length`. (2027-01)
- `TIME WITH TIME ZONE` and `TIMESTAMP WITH TIME ZONE` values are `OffsetTime` and
  `OffsetDateTime`, handled in shared core for all dialects. Values without zone
  information are interpreted in the JVM default time zone, which must remain
  configurable, not in fixed UTC. See [time zone values](time-zone-values.md).
  (2026-11)
- `DATE`, `TIME`, `TIMESTAMP`, `DATETIME` and `SMALLDATETIME` values are `LocalDate`,
  `LocalTime` and `LocalDateTime`, so local dates and times do not carry a hidden time
  zone or drop fractional seconds. A dialect whose driver is not known to support the
  `java.time` class exchanges `java.sql.Date`, `java.sql.Time` or `java.sql.Timestamp`
  with the driver through `useSqlDate()`, `useSqlTime()` or `useSqlTimestamp()`. (2026-12)
- `Sequence` `nextValue`, including identity `nextValue`, means "the next value
  to be issued" in every dialect. It is excluded from the default schema diff;
  a full comparison can include it. After a transfer, sequence counters are
  synchronized by default; for Db2 only when the migration settings request it.
  (2026-11)
- When migrating a value that exceeds the target type's maximum precision (for
  example `DATETIME2`), round it to the maximum precision. (2026-11)
- Use `MaterializedView` and `MaterializedViewLog` consistently in the shared
  model, public APIs, Schema XML and generated documentation. These are common
  concepts across multiple databases; keep database-owned catalog and API names
  in their native form. (2026-12)

- The Schema model is not `java.io.Serializable`. Schema XML is its persistence
  format and `clone()` its copy mechanism; sqlapp offers no helper that
  deserializes without an `ObjectInputFilter`. (2026-12)
- Interval values are `IntervalValue`. Interval columns write canonical sqlapp
  text and read SQL interval text only where the column qualifier makes it
  unambiguous. (2026-12)

- Named Schema collection bulk lookups require every requested name to exist;
  skipping missing objects must be explicit. They preserve request order and
  repeated names. Ordinary name searches respect collection case sensitivity;
  ignoring case must be explicit. (2026-12)

## Boolean property naming

- Ordinary boolean property getters use `Boolean getX()` with `setX(Boolean)`
  when the value has three states, and `boolean isX()` with `setX(boolean)`
  when it has two states. Examples are `getReadOnly` and `getStable` versus
  `isCompression` and `isUnlogged`. Choose the type from the property's meaning;
  do not discard a third state merely to make getter names uniform. (2026-12)
- Document the meaning of `null` for each nullable property. In a user-authored
  Schema it can mean unspecified, while in metadata it can mean unknown;
  neither is automatically equivalent to `false`.
- Avoid implicit unboxing of nullable values. Use `Boolean.TRUE.equals(value)`
  to test for explicit true, and distinguish false from unspecified where the
  operation requires it.
- This is the default naming rule for ordinary property getters, not a blanket
  rename of existing APIs. The existing `boolean getHasErrors()` is an exception;
  any rename requires a separate review of the property name and its callers.

## Constraint lifecycle state

- Constraint enforcement and validation are independent nullable states. A
  missing value is unspecified in a user Schema and unknown in metadata; it is
  never positive evidence for destructive maintenance. On ALTER, a missing
  target axis preserves the original value, including recreation after a
  definition change. Dialect-specific mandatory coupling is explicit. Inheritance
  opt-out is separate from inherited provenance. See the
  [constraint lifecycle specification](constraint-lifecycle-state-spec.md). (2026-12)


- Explicit true lifecycle requests use dialect capabilities: a guaranteed true
  axis needs no SQL, while an unconfirmable axis remains unfulfilled and emits
  persistent SQL warnings and an `INDETERMINATE` diagnostic. Oracle
  `DISABLE VALIDATE` preserves omitted axes and warns about rejected table DML;
  explicitly request both axes false to allow writes. (2026-12)

## Migration behavior

- The schema diff never infers a column rename by default
  (`RenameDetection.NONE`): a removed and an added column are a DROP and an
  ADD, in generated SQL and in DDL risk diagnostics. A wrong guess would keep old
  values in a column with a different meaning, and most databases cannot add a
  column in the middle of a table. `INFER` keeps the previous positional matching.
  `EXPLICIT` renames only the pairs declared in a separate YAML file, never in
  Schema XML, which an export from the database cannot carry; see
  [column rename declarations](../gradle-plugin/column-renames.md). A table rename is
  never inferred, and is an error for a dialect without checked rename SQL. (2026-12)
- Partitions are maintained with a partition policy (`planMaintenance`,
  `applyMaintenance`), not with the schema diff. By default the schema
  diff leaves out the partitions of a partitioned table that exists on both
  sides, so it never creates, changes or drops them; `comparePartitions` on
  `DefaultSchemaEqualsHandler` compares them. When the database table is
  partitioned and the target definition omits `Partitioning`, the schema diff
  also preserves the DB-side partitioning, its aligned index/constraint
  placement, and referenced `PartitionScheme` / `PartitionFunction` objects as
  no-diff (reported via logs rather than SQL comments), and places newly added
  or modified indexes on the DB-side partition scheme on SQL Server; set
  `removePartitioning` on `DefaultSchemaEqualsHandler` to remove partitioning
  explicitly. A new partitioned table is still created with its partitions, and
  an explicit partitioning change on the target is still compared.
  (2026-12)
- The goal of migration is to arrive, not to be perfectly strict. Convert
  automatically, including approximations; report semantic differences; continue
  past warnings; carry unsupported items through to the summary; and require the
  remaining items to be reviewed before cutover. (2026-11)
- Never confuse "approximate or omit and continue" with "guarantee equivalence".
  Any guarantee that is lost must be reported. (2026-12)
- Keep ordinary `CREATE` generation strict. Perform conversions for heterogeneous
  migration at the boundary where the target candidate Schema is built, and
  retain the original Schema. (2026-12)
- Database-specific default value expressions stay in their original form in the
  Schema XML `defaultValue` and are converted when target DDL is generated. The
  function mapping should also be reusable for converting functions in triggers,
  procedures and other database logic later. See
  [default value migration](default-value-migration.md). (2026-11)
- Where a later run finds a staging table left after a failed `STAGED_REPLACE`
  publish, drop it automatically only when the previous outcome is known (for
  example rolled back); stop and require reconciliation when the outcome is
  unknown (for example `COMMIT_UNCERTAIN`). (2026-11)

## Application persistence

- sqlapp-jdbc writes the mapped entity state, including explicit nulls, rather
  than requiring a Java property for every database column. Unmapped columns are
  omitted on insert and left unchanged on update, including tree/session writes.
  Database constraints, defaults and triggers decide whether an insert is valid;
  incomplete default metadata must not reject a valid write. Partial SELECTs
  still need mapped write columns and identity/relationship keys. (2026-12)

## sqlapp Transform

- Transformations run in DuckDB first; execution inside the target database is
  added later. Transform serves both database-to-database and legacy migration.
  (2026-11)
- Follow dbt's design by default. When dbt has something worth improving, confirm
  with the maintainer before diverging. (2026-11)
- Model SQL must remain directly executable for checking. The short reference
  forms (`/*$ref*/` and `/*$source*/` placeholders) are recommended; the explicit
  form `/*$ref('name')*/` remains supported. (2026-12)
- Naming: user-facing introductions call the overall capability "Schema
  Modernization with Staged Migration". Specifications and technical text call
  the flow Staged Migration (Load, Transform, Publish through a work schema) and
  keep Transform as the name of its model-building stage. Class, API and Gradle
  task names are unchanged. (2026-12)
- See the [sqlapp Transform specification](sqlapp-transform-spec.md).
- Deliver PostgreSQL Transform as a small 1a executor, followed by 1b structural
  rebuild/recovery integration. Prefer database-native locks and transaction
  status over a new external recovery platform. Classify review findings as
  required now, deferred or unsupported; expanding delivery gates needs a
  concrete use case and maintainer agreement. (2026-12)
- PostgreSQL Transform has a feature-level minimum of PostgreSQL 10 for native
  transaction-status lookup. This does not remove older PostgreSQL Dialects or
  their metadata/SQL support; implement and report the feature gate separately.
  (2026-12)

## Two-way SQL

- A template stays ordinary SQL that runs in an SQL editor. A misspelled directive fails
  or stays a harmless comment; it never runs with a different meaning. (2026-12)
- Keep `/*name*/sample` without an extra bind marker. A marker would only move the silent
  failure to a forgotten marker. (2026-12)
- The form of the sample decides between one value and a list, never the number of values.
  An empty list is an error, because a missing condition can select every row. (2026-12)
- A bind only inserts values; a caller never changes an operator. Text output always names
  its mode and rejects a value instead of removing characters from it. (2026-12)
- New directives use `/*%name*/`. The set is fixed in sqlapp-core, without a plugin
  mechanism. (2026-12)
- An array is one SQL array only when its type is known: from the column, from
  `java.sql.Array` or from a declaration such as `type=VARCHAR[]`. Do not infer it from the
  SQL around the bind. (2026-12)
- The limit of one `IN` list belongs to a dialect, and only when the database documents
  it. There is no common limit. (2026-12)
- Parse in one linear pass without regular expressions over the text, and keep parsed
  templates immutable. (2026-12)
- See the [two-way SQL specification](two-way-sql-v1-spec.md).

## Libraries and dependencies

- MVEL stays the expression language of 2-way SQL. It is also the language of
  generator values, `conversion` mappings and HTML templates, and one language
  across these keeps user-authored expressions consistent; replacing it would
  change YAML, Excel rules and templates that users have written. Keep
  MVEL-specific behavior documented, such as the overload chosen at the first
  evaluation of a call. (2026-12)
- Library modules depend on `log4j-api` only. Applications, the Gradle plugin and
  the desktop application choose the logging backend. (2026-12)
- Types of third-party parsers do not appear in the public sqlapp-core API:
  `dev.sqlapp.util.file` has its own settings types, so the parser behind them can
  change. sqlapp-core does not use `java.desktop`. (2026-12)

## Supported version boundaries

Do not add or keep code paths only for these versions:

- SQL Server Compact Edition is not supported. (2026-11)
- SAP HANA 1.x is not supported; the target is HANA 2.0 and later. (2026-11)
- HSQLDB 1.x is not supported; the target is 2.0 and later. (2026-11)

The [compatibility matrix](../compatibility.md) is the reference for the versions
that are supported and how they were verified.

## Compatibility before 1.0

Until version 1.0 is released (the current version is in `gradle.properties`),
backward compatibility is not a priority. Prefer a correct design and correct
naming over preserving existing public APIs, configuration formats, Schema XML,
Gradle task and property names, or generated output. (2026-12)

- Incompatible changes that improve the design are allowed without a separate
  request. This does not permit unrelated changes.
- Deprecation periods, aliases for old names and compatibility layers are not
  required; prefer replacing the old form.
- Update every caller, dialect, fixture and document affected by the change in the
  same change.
- List every incompatible change in the completion report, and record it in
  [upgrading](../upgrading.md) when users of a published release must change
  their code or configuration.

Rules elsewhere that call an API "compatibility-sensitive" still require the
impact analysis they describe; before 1.0 they identify what to report, not what
to avoid. This section will be replaced when 1.0 is released.

## Working with AI

- Specifications are usually drafted with Codex and then cross-reviewed with
  Claude. Keep them in this directory with a `Status:` line that says whether
  they are proposed, approved, implemented or deferred.
- A proposed or approved specification is not evidence that an API exists. Check
  the implementation before using names from it.
- Start from the [AI reading guide](ai-guide.md) for reading order and the
  implementation and test map.
