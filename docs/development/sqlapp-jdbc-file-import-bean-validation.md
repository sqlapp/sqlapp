# sqlapp-jdbc file import Bean Validation

[Development index](README.md) · [sqlapp-jdbc file import](sqlapp-jdbc-file-import.md) · [Bean declarations and audit values](sqlapp-jdbc-bean-declarations.md)

Status: implemented (2026-12-22).

## Goal and scope

Allow `FileImport` (`importFile`, `importFiles`, `importDirectory`) to run
Jakarta Bean Validation (`jakarta.validation` 3.x) constraints declared on the
target entity class during the existing pre-write validation pass, as an
opt-in feature.

```java
ImportResult result = jdbc.importFile(Path.of("products.csv"))
        .into(Product.class)
        .valueValidator(BeanValidation.defaults())
        .merge();
```

Callers using Spring or another DI container can pass an existing `Validator`
and optional validation groups:

```java
ImportResult result = jdbc.importFile(Path.of("products.csv"))
        .into(Product.class)
        .valueValidator(BeanValidation.of(validator, OnImport.class))
        .merge();
```

| Scope | Included |
|---|---|
| Stage 1 (this spec) | Opt-in property-level Bean Validation (`jakarta.validation` 3.x) via `Validator.validateValue(...)` for all `FileImport` formats (CSV, TSV, XLSX, JSONL, YAML, Parquet), single file, multiple files and directories, across `validate(ImportOperation)`, `insert()`, `update()` and `merge()` |
| Deferred | Class-level (cross-field) constraints via `Validator.validate(entity)`, `@Valid` cascading validation, `BulkInput` (`bulkInto`) integration, Spring `Validator` auto-wiring in `sqlapp-jdbc-spring` / `sqlapp-jdbc-spring-boot-starter`, error-row skipping / partial apply |
| Non-goal | Inferring DDL or `SchemaDeclaration` attributes (`length`, `nullable`, `scale`) from Bean Validation annotations in `sqlapp-jdbc` |

### Namespace distinction (`jakarta.validation` vs `javax.validation`)

- This feature targets **`jakarta.validation` (3.x)** only. Legacy
  `javax.validation` annotations are not evaluated.
- The rule "do not infer DDL from Bean Validation" applies to `sqlapp-jdbc`
  (`SchemaDeclaration` and `@DbColumn`). It does not change `sqlapp-core`'s
  existing `SimpleBeanUtils` behavior, which also uses
  `jakarta.validation:jakarta.validation-api:3.1.1`.

## Placement and dependencies

`sqlapp-jdbc` must remain lightweight and must not require
`jakarta.validation-api` or a validation provider at runtime for callers who do
not enable Bean Validation.

- **`FileImport` has zero `jakarta.validation.*` types in its public API.**
  `FileImport` accepts only the sqlapp-owned SPI `ImportValueValidator`. This
  prevents `javac` overload-resolution errors and
  `FileImport.class.getMethods()` `NoClassDefFoundError` failures when
  `jakarta.validation-api` is absent from the classpath.
- All `jakarta.validation.*` references live in one dedicated public adapter
  class `BeanValidation` (and its package-private session implementation).
- Declare `jakarta.validation:jakarta.validation-api` (3.x) in
  `sqlapp-jdbc/build.gradle` as an optional Gradle feature variant
  (`java.registerFeature("beanValidation")`) so the dependency coordinates and
  version range are published in POM / module metadata rather than hidden in
  `compileOnly`, while remaining optional for consumers. Keep a provider (such
  as Hibernate Validator) in `testImplementation` only. When implementing,
  verify published POM optional dependencies in
  [test_publication_poms.py](test_publication_poms.py).

## Public API

### `ImportValueValidator` (in `dev.sqlapp.jdbc.client`)

```java
public interface ImportValueValidator {

    /**
     * Opens a validation session for one import validation pass.
     * Unsupported constraints (such as class-level constraints or cascading
     * validation on mapped properties) are checked and refused here before any
     * row is read. Any {@link RuntimeException} thrown by a custom
     * implementation is wrapped in {@link ImportException}
     * ({@code Reason.UNSUPPORTED}).
     */
    Session open(Context context);

    /** Entity and property metadata for the validation pass. */
    record Context(
            Class<?> entityType,
            ImportOperation operation,
            Map<String, Class<?>> propertyTypes,
            Set<String> nonColumnProperties) {
    }

    /** Closeable per-run validation session; not thread-safe. */
    interface Session extends AutoCloseable {

        /**
         * Returns true when this mapped property has constraints to evaluate.
         * Checked once per column (or per JSONL/YAML column plan) so
         * unconstrained properties incur zero per-row overhead.
         */
        boolean appliesTo(String propertyName);

        /**
         * Validates one cell value (already converted to the property's Java
         * type, or null) and emits each violation message to {@code violations}
         * in deterministic order.
         */
        void validate(String propertyName, Object value, Consumer<String> violations);

        @Override
        void close();
    }
}
```

### SPI exception contract

Because `ImportException`'s constructor is package-private, external
`ImportValueValidator` implementations throw ordinary `RuntimeException`s:

- **Failure in `open(context)`**: Any `RuntimeException` (for example
  `IllegalArgumentException` or `UnsupportedOperationException`) is wrapped by
  `sqlapp-jdbc` in `ImportException` with `Reason.UNSUPPORTED` and the original
  exception as its cause. Built-in `BeanValidation` throws `ImportException`
  directly.
- **Failure in `Session.validate(...)`**: Any `RuntimeException` (for example a
  broken `ConstraintValidator` or `jakarta.validation.ValidationException`)
  aborts validation immediately before any write, closes the `Session`, and
  throws `ImportException` with a new `Reason.VALIDATOR_FAILED` (distinct from
  data validation failures reported via `ImportValidationException` or
  `BulkInput`'s `Reason.VALIDATION`) naming the file, line and property/column
  (never the raw cell value) with the original exception as its cause.

On `FileImport`:

```java
public FileImport valueValidator(ImportValueValidator validator)
```

- Disabled by default (`null`), so large imports (1M+ rows) that do not need
  Bean Validation pay zero overhead.
- `ImportRunner` / `ObjectImportRows` opens the `Session` in a
  `try-with-resources` block for the validation pass and closes it when the
  pass ends (on success or failure).
- Callers may also implement `ImportValueValidator` directly for custom
  non-Jakarta validation rules without any Jakarta dependency.

### `BeanValidation` (in `dev.sqlapp.jdbc.client`)

| Factory method | Behavior |
|---|---|
| `BeanValidation.defaults(Class<?>... groups)` | Uses `Validation.buildDefaultValidatorFactory()` with `groups` (empty means `jakarta.validation.groups.Default`) |
| `BeanValidation.of(Validator validator, Class<?>... groups)` | Uses the caller-supplied `Validator` (borrowed, never closed) with `groups` (empty means `Default`) |

### Factory lifecycle, `FileImport` reuse and `jakarta.el`

- `BeanValidation.defaults(...)` does **not** allocate a `ValidatorFactory`
  when called, so an abandoned `FileImport` builder never leaks resources.
- Each execution (`validate()`, `insert()`, `update()`, `merge()`) calls
  `open(context)`, which creates the default `ValidatorFactory`, and closes it
  in `Session.close()` at the end of the validation pass. Reusing the same
  `FileImport` instance (for example calling `validate(...)` and then
  `merge()`) works cleanly without leaking or operating on a closed factory.
- `BeanValidation.of(validator, ...)` borrows `validator` and `Session.close()`
  is a no-op.
- If `jakarta.validation-api` classes, a Bean Validation provider, or
  `jakarta.el` (required by Hibernate Validator's default message interpolator)
  are missing at runtime, `BeanValidation.defaults(...)` still returns the
  adapter without loading `jakarta.validation.*` classes, and `open(context)`
  (catching `NoClassDefFoundError` / `ClassNotFoundException` /
  `ValidationException` when instantiating the package-private Jakarta session)
  fails immediately before any row is read with an actionable `ImportException`
  (`Reason.UNSUPPORTED`) naming the missing dependency. Callers who do not want
  `jakarta.el` can construct a `Validator` with `ParameterMessageInterpolator`
  and pass it to `BeanValidation.of(...)`.

## Partial columns, `validateValue` and unsupported constraints

In `sqlapp-jdbc`, a column absent from the file keeps its existing value on
`UPDATE` and uses the database default on `INSERT`. Instantiating an entity with
missing fields and calling `Validator.validate(entity)` would falsely trigger
`@NotNull` or `@NotBlank` on omitted columns and would not work for Java
`record`s when only a subset of columns is imported.

Stage 1 therefore validates **only mapped properties corresponding to columns
present in the file (or present in the JSONL/YAML record)** using:

```java
validator.validateValue(entityType, propertyName, propertyValue, groups)
```

### Property classification and explicit refusal (in `open(context)`)

Per `AGENTS.md` ("Do not silently ignore"), `BeanValidation` inspects
`BeanDescriptor` inside `open(context)` before any row is read.

Define **"has constraints in `effectiveGroups`"** for a `PropertyDescriptor`
(or `ContainerElementTypeDescriptor`) recursively as any of:
- direct constraints matching `effectiveGroups`:
  `findConstraints().unorderedAndMatchingGroups(effectiveGroups).hasConstraints()`;
- cascading validation: `isCascaded()`;
- any `ContainerElementTypeDescriptor` in
  `getConstrainedContainerElementTypes()` (recursively) having constraints
  matching `effectiveGroups` or `isCascaded()`.

This unified definition is used consistently for refusal checks, unknown
property detection and `appliesTo(...)`. Properties known to `BeanDescriptor`
fall into three categories:

1. **Mapped column properties (`context.propertyTypes()`)**: Validated when
   present in the file or record. If a mapped property has `isCascaded() == true`
   (`@Valid`) or any constrained/cascaded container element type in
   `effectiveGroups` (such as `List<@NotBlank String>` or `List<@Valid Child>`),
   refuse explicitly in `open(context)` with `ImportException`
   (`Reason.UNSUPPORTED`) because Stage 1 does not support cascading or
   container-element validation.
2. **Known non-column properties (`context.nonColumnProperties()`)**:
   Properties recognized by `EntityBinding` as not mapped to table columns —
   `@DbChildren` collections, `@DbTransient` properties, `EntityMapping`-excluded
   properties and Java `transient` fields. Because `FileImport` never reads or
   writes these properties, constraints, `@Valid` and container-element
   constraints on them (such as
   `@Valid @NotEmpty @DbChildren List<OrderLine> lines` or
   `@DbTransient @NotBlank String displayName`) are outside the scope of file
   import and are skipped without error.
3. **Unknown constrained property names**: Any `PropertyDescriptor` in
   `beanDescriptor.getConstrainedProperties()` that has constraints in
   `effectiveGroups` (under the recursive definition above) and is in neither
   `context.propertyTypes()` nor `context.nonColumnProperties()` — for example
   a getter-only cross-field check (`@AssertTrue boolean isPeriodValid()`),
   a getter with container-element constraints (`List<@NotBlank String> getTags()`),
   or a naming mismatch between Bean Validation and `EntityBinding`. Refuse
   explicitly with `ImportException` (`Reason.UNSUPPORTED`), naming the
   property and explaining that it is not a mapped column property.

In addition, check **class-level constraints (group-aware)** with:

```java
beanDescriptor.findConstraints()
        .unorderedAndMatchingGroups(effectiveGroups)
        .hasConstraints()
```

If true, refuse explicitly with `ImportException` (`Reason.UNSUPPORTED`) rather
than silently skipping cross-field constraints. Entities shared with web DTOs
that carry class-level constraints or getter-only `@AssertTrue` checks in
`Default` (or a web group) can place import constraints in a dedicated group
(e.g. `OnImport.class`) and pass `BeanValidation.defaults(OnImport.class)` or
`BeanValidation.of(validator, OnImport.class)` so constraints in other groups
do not block the import.

### Metadata lookup and caching

- `Session.appliesTo(propertyName)` checks whether `propertyName` has a
  non-null `PropertyDescriptor` with constraints matching `effectiveGroups`.
  Unconstrained properties return `false` and incur zero per-row overhead.
- **Unmapped DB columns**: A column in the file that exists in the Schema table
  but has no mapped Java property on `entityType` (`property == null`) is
  validated by Schema rules as usual and skipped by `ImportValueValidator`.
- **Omitted columns**: Never validated by `ImportValueValidator`. Updating only
  `price` by `code` succeeds even when `name` has `@NotBlank`.
- **Caching for JSONL/YAML**: Because `ObjectImportRows` constructs an
  `InputValidator` per record, `appliesTo(...)` results are cached per `Plan`
  (by column shape) within the validation session, not re-queried on every
  record.

## Execution passes (validation pass only)

`ImportValueValidator` runs **only during the pre-write validation pass**
(`ImportRunner.check()` and `ObjectImportRows.validate()`). It is **never**
re-executed during the second (write) pass (`ImportRows` and
`ObjectImportRows.executeBatches()`).

- Avoids doubling validation cost on large imports.
- Prevents time-dependent or stateful constraints (such as `@PastOrPresent`)
  from passing in pass 1 and failing in pass 2, which would otherwise be
  misreported as `ImportException.Reason.FILE_CHANGED`.
- `validate(ImportOperation)` runs the exact same `open(context)` checks and
  per-row validation as `insert()`, `update()` and `merge()`, preserving the
  contract that `merge()` never refuses for a reason `validate(MERGE)` could
  have reported.

## Value conversion to property type and overlap with Schema validation

`@DbColumn` / Schema and Bean Validation have separate responsibilities:

- **Schema / `@DbColumn`**: Physical database constraints (`NOT NULL`, column
  `length` in DB semantics, decimal precision/scale, data type).
- **Bean Validation**: Application and domain constraints (`@NotBlank`,
  `@Pattern`, `@Email`, `@Min`/`@Max`, `@Positive`, `@PastOrPresent`, or a
  stricter `@Size` than the DB column).

**The database write always uses the Schema-converted `Row` value; converting
to the Java property type is performed solely for validation.**

### Per-cell validation order

1. Trim
2. Replace values
3. Decide `NULL`
4. Convert to target column type
5. Validate Schema rules (`NOT NULL`, type, length, precision/scale)
6. **If `session.appliesTo(propertyName)` is true and steps 4–5 produced no
   error for this cell: convert to the mapped property's Java type
   (strict/lossless) and call `session.validate(propertyName, propertyValue, ...)`**
7. Duplicate key check

### Strict property-type conversion (no lenient `Converters`)

Step 6 must **never** use the lenient shared `Converters` (which truncate
fractional parts or convert `BigDecimal("1.00")` to `true`), as that could let
an invalid value pass Bean Validation while a different value is written to the
database.

Rules for obtaining `propertyValue` from the validated `Row` value (evaluated
only when `session.appliesTo(propertyName)` is true):

- **`null` value**: Pass `null` directly to `validateValue(...)`, including for
  primitive property types. Existing `FileImport` writes `Row` directly without
  instantiating entities and permits `NULL` into nullable DB columns regardless
  of whether the Java property is primitive; under Bean Validation, constraints
  other than `@NotNull` treat `null` as valid.
- **Non-null value**:
  - If the boxed property type is assignable from `value.getClass()`, pass
    `value` directly.
  - Otherwise, allow only **strict, lossless conversions**:
    - Exact integral/decimal conversions (`Byte`, `Short`, `Integer`, `Long`,
      `BigInteger`, `BigDecimal` via exact conversion such as
      `BigDecimal.intValueExact()` with range checks; never truncating
      fractional digits).
    - Exact temporal conversions (step 4 produces `java.time` values):
      - `LocalDate` → `java.sql.Date`: `Date.valueOf(value)` with round-trip
        check `sqlDate.toLocalDate().equals(value)` (else `OUT_OF_RANGE`).
      - `LocalTime` → `java.sql.Time`: allowed only when `value.getNano() == 0`
        (since `Time.valueOf(LocalTime)` drops sub-second nanoseconds; non-zero
        nanoseconds report `ImportError.Code.OUT_OF_RANGE`).
      - `LocalDateTime` → `java.sql.Timestamp`: `Timestamp.valueOf(value)` with
        round-trip check `ts.toLocalDateTime().equals(value)` (nonexistent DST
        gap times that shift in the JVM default time zone report
        `ImportError.Code.OUT_OF_RANGE`).
    - `String` → `Enum`: exact `Enum.valueOf(enumType, text)` (name match only;
      mismatch reports `ImportError.Code.INVALID_VALUE`).
    - `String` → `UUID`: exact `UUID.fromString(text)` (malformed text reports
      `ImportError.Code.INVALID_VALUE`).
  - If a value cannot be converted without loss (for example `10.5` in a
    `DECIMAL(10,2)` column mapped to an `Integer` property), report
    `ImportError.Code.OUT_OF_RANGE`.
  - Immediately after `open(context)` (before reading any row, for all formats
    including JSONL/YAML), check every mapped property on the entity where
    `session.appliesTo(propertyName)` is true: verify that the Java type
    produced by step 4 (`ImportValues` for that Schema column's `DataType`) is
    assignable to or has a supported strict conversion to the property's Java
    type. If not (for example `SMALLINT` or `CHAR(1)` mapped to `Boolean`),
    refuse immediately with `ImportException` (`Reason.UNSUPPORTED`).
    Unconstrained properties are unaffected.

### Duplicate-key check interaction

Consistent with existing `InputValidator.check()` (`if (errors.size() > before)
return;`), if any cell in a row fails Schema validation **or**
`ImportValueValidator`, duplicate-key checking is skipped for that row.

## Error handling and `ImportReport`

Bean Validation follows the established `FileImport` contract (see
[Decisions](sqlapp-jdbc-file-import.md#decisions) #1):

- **Pre-write collection**: Violations are collected during the validation pass
  into the same `ImportReport`, respecting `maxErrors(n)` (default 100).
- **All-or-nothing**: With any Schema or Bean Validation error, **nothing is
  written** and `ImportValidationException` is thrown with the unified
  `ImportReport`.
- **No warn-and-skip default**: Invalid rows are never silently skipped with a
  warning. Partial apply / error-row rejection remains deferred as a separate,
  cross-cutting `FileImport` policy.
- **Error representation**:
  - Add `ImportError.Code.CONSTRAINT_VIOLATION` to `ImportError.Code`.
  - Each emitted violation maps to an `ImportError`:
    - `file`: file label (same as Schema errors, including multi-file/directory)
    - `line`: physical line number (or record number for Parquet)
    - `header`: header / field name in the file
    - `column`: target DB column name
    - `code`: `ImportError.Code.CONSTRAINT_VIOLATION`
    - `detail`: violation message
    - `value`: raw text read from the file (for CSV, TSV, XLSX, JSONL, YAML;
      `javaValues == false`), or `null` for typed Parquet values
      (`javaValues == true`). Never included in `ImportError.toString()` or
      `ImportValidationException.getMessage()`.
  - **Deterministic ordering**: When one cell produces multiple
    `ConstraintViolation`s, `BeanValidation` sorts them by:
    1. Constraint annotation type name (`annotationType().getName()`)
    2. Message template (`getMessageTemplate()`)
    3. Interpolated message (`getMessage()`)
    and violation counts follow the existing `maxErrors` handling (checked per
    record by `ImportRunner` / `ObjectImportRows` and truncated to `maxErrors`).
  - Note: custom Bean Validation message templates containing
    `${validatedValue}` can embed input data into `detail`; applications
    handling personal data should avoid `${validatedValue}` in messages.

## Acceptance criteria

Unit tests in `sqlapp-jdbc` (with Hibernate Validator in `testImplementation`):

- Standard constraints (`@NotBlank`, `@Pattern`, `@Email`, `@Size`, `@Min`,
  `@Max`, `@Positive`, `@Digits`) and a custom constraint annotation.
- Validation groups (`BeanValidation.defaults(Group.class)` and
  `BeanValidation.of(validator, Group.class)`).
- Custom non-Jakarta `ImportValueValidator` implementation.
- Both Java `record` and mutable Bean entities.
- `validate(ImportOperation)` accepts and refuses the exact same files and
  configurations as `insert()`, `update()` and `merge()`.
- Partial column `UPDATE` / `INSERT` / sparse `JSONL` where omitted columns have
  `@NotNull` / `@NotBlank` — succeeds without false positives.
- Nullable DB column with `NULL` cell: triggers `@NotNull` on reference
  property, and passes `null` through to `validateValue` for primitive
  properties (so `@Min` on a primitive `int` with `NULL` does not falsely fail).
- Strict property-type conversion:
  - `VARCHAR` → `Enum` (valid name passes, invalid name fails with `INVALID_VALUE`)
    and `CHAR(36)` → `UUID` (valid UUID passes, invalid fails with `INVALID_VALUE`).
  - `DECIMAL(10,2)` value `10.5` mapped to `Integer` property with `@Max(10)`
    fails with `OUT_OF_RANGE` instead of truncating to `10`.
  - `LocalTime` → `java.sql.Time`: `12:00:00` passes, `12:00:00.123` fails with
    `OUT_OF_RANGE`.
  - `LocalDateTime` → `java.sql.Timestamp`: normal timestamp passes; a
    nonexistent DST gap time in a fixed JVM default time zone (for example
    `America/New_York` `2026-03-08T02:30`) fails with `OUT_OF_RANGE`.
  - Incompatible constrained column/property type pair is refused with
    `ImportException` (`Reason.UNSUPPORTED`) before reading rows; an
    unconstrained property with the same type pair is allowed.
- Overlap with Schema constraints (`NOT NULL`, `VARCHAR(n)`, `DECIMAL(p, s)`):
  no duplicate error when Schema validation fails; stricter Bean Validation
  constraint is enforced when Schema validation passes.
- Property classification in `open(context)`:
  - Mapped column property with `@Valid`, `List<@NotBlank String>`, or
    `List<@Valid Child>` in active group → `ImportException`
    (`Reason.UNSUPPORTED`).
  - Known non-column properties (`@Valid @NotEmpty @DbChildren`,
    `@DbTransient @NotBlank`, excluded or `transient` fields) → skipped without
    error.
  - Unknown constrained property (e.g. getter-only `@AssertTrue boolean isPeriodValid()`
    or `List<@NotBlank String> getTags()`) in active group → `ImportException`
    (`Reason.UNSUPPORTED`); in an inactive group → allowed.
  - Class-level constraint in the active group → `ImportException`
    (`Reason.UNSUPPORTED`); in an inactive group → allowed.
- SPI exception handling:
  - Custom `ImportValueValidator.open(...)` throwing `IllegalArgumentException`
    is wrapped in `ImportException` (`Reason.UNSUPPORTED`).
  - `Session.validate(...)` throwing a `RuntimeException` writes nothing,
    closes the session, and raises `ImportException` (`Reason.VALIDATOR_FAILED`)
    with file/line/column context and without raw cell values.
- Validation pass only: a counting custom `ImportValueValidator` runs once per
  validated cell (zero invocations during the write pass).
- Deterministic ordering when multiple constraints fail on one cell.
- `ImportError.toString()` and `ImportValidationException.getMessage()` omit
  raw input values; `ImportError.value()` retains raw text (for CSV/TSV/XLSX/
  JSONL/YAML) and is `null` for Parquet.
- Unified `ImportReport` and `ImportValidationException`: nothing written on any
  violation; `maxErrors` stops validation and sets `isComplete() == false`;
  rows with Bean Validation errors skip duplicate-key checking.
- Multi-file and directory imports report the correct file label and line number
  for Bean Validation violations.
- Unmapped DB column in file is ignored by `ImportValueValidator` without
  failing.
- Caller-supplied `Validator` is reused and not closed; default factory is
  created per run and closed afterwards (calling `validate()` then `merge()` on
  the same `FileImport` succeeds).
- Default behavior (without `valueValidator(...)`) does not invoke Bean
  Validation even when annotations are present on the entity.
- Classpath isolation:
  - Without `jakarta.validation-api` or any provider on the classpath (separate
    test task or source set): ordinary `FileImport` and
    `FileImport.class.getMethods()` work with no `NoClassDefFoundError`.
    `BeanValidation.defaults()` returns without throwing, and starting
    validation (`validate(...)`, `insert()`, `update()`, `merge()`) fails in
    `open(context)` before reading rows with `ImportException`
    (`Reason.UNSUPPORTED`) naming the missing `jakarta.validation` API.
  - With `jakarta.validation-api` present but no provider (or missing
    `jakarta.el`): `BeanValidation.defaults()` returns without allocating a
    factory, and starting validation (`validate(...)`, `insert()`, `update()`,
    `merge()`) fails in `open(context)` before reading rows with
    `ImportException` (`Reason.UNSUPPORTED`) naming the missing provider or EL
    dependency.
