# HiRDB remaining-work continuation

Status: implemented continuation, 2026-12-20. Target: HiRDB V10; native checks
use the installed Windows 10-00 server and Type4 JDBC 10-00 driver.

This follows the four priorities in [the PostgreSQL comparison](POSTGRES-COMPARISON.md).
It does not expand the fixed V01/V02 environment scope in [BACKLOG.md](BACKLOG.md).

## Delivered implementation

### Explicit column migration

Use the shared entry point and retain its diagnostics:

```java
var converted = ColumnMigration.convert(sourceColumn, sourceDialect, hirdbDialect);
var targetColumn = converted.requireComplete();
converted.diagnostics();
```

- BOOLEAN becomes SMALLINT, with 0/1 row conversion and TRUE/FALSE literal-default
  conversion. A warning records the wider native numeric domain; no CHECK is
  silently added. Unknown defaults still require an explicit decision.
- UUID becomes CHAR(36), using canonical UUID text. A warning records the loss of
  native UUID operations. No UUID generator is synthesized.
- Time-zone temporal types are unresolved until the caller selects text storage
  or an explicit normalization policy. Boolean/UUID arrays are not implicitly
  converted. The source model is preserved and ordinary CREATE remains strict.

The new default `DefaultExpressionSupport.booleanDefaultLiteral` hook permits a
dialect's explicit numeric Boolean representation. The default retains existing
BOOLEAN/BIT behavior; it does not turn every numeric column into a Boolean.

### Column-aware character counting

`Dialect.getCharacterLengthExpression(Column, String)` adds a column-aware SQL
hook; the String is an already-quoted source expression. Its default delegates
to `getCharacterLengthFunction`, preserving existing dialect SQL. DDL live checks
capture the source column declaration when planning, rather than guessing the
type when executing.

HiRDB uses LENGTH directly for national and mixed-character types. For ordinary
CHAR/VARCHAR in the default character set it counts a MVARCHAR conversion, since
LENGTH on the original ordinary character value counts bytes. Explicit character
sets, arrays and unknown source types return no verified expression and remain
indeterminate. Byte-length narrowing checks are still the existing separate
unsupported scope; the character-count hook does not reinterpret bytes as
characters or choose a target byte capacity.

### Shared JDBC batch transport

`BulkInsertResolver.execute(connection, table, BulkOption.defaults())` uses the
existing AUTO/JDBC_BATCH path. No provider advertises pdload as transactional
JDBC or silently treats a requested NATIVE method as JDBC.

Before writing rows, the shared executor calls the new default no-op
`Dialect.validateJdbcBatchInsert`. HiRDB checks the actual SQL_TABLES entry once
per execution when auto-commit is disabled. It rejects views, missing/ambiguous
targets and WITHOUT ROLLBACK or unknown storage flags. A missing schema is resolved
from the connection's user; no transaction is committed, rolled back or changed
by validation. The check precedes parameter preparation and row consumption.
Ordinary callers with auto-commit enabled retain their explicitly non-atomic
connection semantics.

### RD-area metadata

The catalog's standard TableSpaceReader now exposes RD-area definitions from
one SQL_RDAREAS query, including filtered full reads. It retains native server,
type, page/segment size, file count, ID, shared and temporary attributes as
`hirdb.*` specifics. System-object exclusion follows native RD-area kinds;
unknown kinds fail explicitly. Physical files are not traversed and RD-area
CREATE/ALTER is not promised by this metadata reader.

## Confirmed boundaries and remaining design work

**sqlapp Transform executor — TABLE, VIEW and INCREMENTAL implemented.** A
HiRDB-specific provider is registered for the HiRDB dialect. It supports
TABLE and INCREMENTAL models in one output schema, stages one query result in a
global temporary table with ON COMMIT DELETE ROWS, validates declared columns,
and publishes each model's DELETE/INSERT in its own DML transaction. Existing
outputs require the stable sqlapp ownership comment and matching type, ordered
columns, length/scale when declared, nullability and primary key. It rejects
unmanaged outputs, tree steps, table structural changes and view/table kind changes,
unsupported types/storage, triggers, foreign keys, partitions, generated columns
and WITHOUT ROLLBACK outputs. Stage identifiers honor HiRDB's 30-character
limit; cleanup failures and uncertain publication outcomes identify the stage.

The Runner continues to later nodes as skipped after a model failure. Successful
earlier models remain published; the executor does not claim whole-run atomicity.
DDL setup and first output creation can commit separately from row publication.
VIEW replacement validates a probe definition and refuses changed views with
dependent views or explicit grants; a failed recreation restores the old
definition where possible. INCREMENTAL publication merges on the primary key and
records lineage in SQLAPP_TRANSFORM_STATE in the same DML transaction. See the
[current Transform contract](README.md#transform) for the supported settings and
the non-atomic VIEW replacement limitations.

The target tested is HiRDB 10-00 with Type 4 JDBC 10-00. Tree Steps,
structural rebuild, native load and automatic uncertain-
commit recovery need separate HiRDB contracts and verification. SQL_TABLES,
SQL_COLUMNS and JDBC column metadata are read in batches, not one query per
output column.

**Repeating INTERVAL JDBC values.** Native 10-00 probes established:

- A direct prepared interval-array parameter and an uncast SELECT of an
  interval array fail with KFPJ70003-E, unsupported SQL type 101.
- A scalar CAST around an array parameter is not a valid repeating-column
  assignment (KFPA11185-E).
- CAST of a whole repeated interval column to DECIMAL is rejected without an
  element subscript (KFPA11181-E).

The interval handler now rejects these column-aware JDBC paths before issuing
invalid SQL or binding values. Native DAT input through prepareNativeLoad remains
the implemented route. A future element-wise reader/binder would need an explicit
projection/parameter-expansion contract, preserved element counts and bounded
query size. These observations concern the installed driver; they are not a
claim that every conceivable native workaround is impossible.

**Atomic staged replacement and automatic native loading.** The installed driver
reports transactions supported and SERIALIZABLE unsupported. The shared staged
replacement executor requires SERIALIZABLE, or REPEATABLE READ that is known to
be snapshot isolation. No such guarantee was established for this connection, so
no atomic replacement provider or invented isolation flag is registered.
Native pdload still requires explicit paths, charset, process/credential handling
and partial-failure reconciliation that BulkOption does not express. Existing
explicit native preparation/execution remains available.

**Sequence SPI.** The existing bounded forward-synchronization API consumes native
sequence values and owns a temporary probe/transaction workflow. The generic
counter provider requires current-next inspection and restart under its caller's
connection contract. It is not wired by pretending that destructive consumption
or implicit-commit DDL is a read-only sequence lookup. An explicit advancement
contract is needed before automatic integration.

**Broader administration.** RD-area reading is delivered. Server settings,
physical storage administration and routine privileges still need reproducible
native representations and appropriate APIs. No role/synonym grammar, runtime
provider registration or V01/V02 installation is invented or performed.

## Scope and compatibility

Implementation changes are in sqlapp-core and sqlapp-core-hirdb. No dependency,
Schema XML property or public Java signature is removed. Core adds default hooks
for column-aware character expressions, numeric Boolean defaults and JDBC batch
validation; existing dialect defaults retain their prior behavior. DDL live-data
plans keep an internal source-column snapshot, without changing serialized report
formats.

Behavior changes include accepted explicit Boolean/UUID migration candidates,
new RD-area metadata in full catalog reads, verified type-specific character SQL,
and earlier rejection of unsupported INTERVAL arrays or nontransactional JDBC
targets. This does not provide arbitrary UDT/interval-array JDBC transport or
PostgreSQL transaction guarantees. Unrelated working-tree changes are preserved.

## Verification completed

Final checks used Java 25 and the same local Windows HiRDB 10-00/Type4 10-00
installation, USER1 schema, Shift_JIS XML and UTF-8 catalog-source decoding.

| Scope | Tests | Failures/errors | Skipped |
| --- | ---: | ---: | ---: |
| sqlapp-core, complete test task | 2,752 | 0 | 1 |
| sqlapp-core-postgres, complete test task | 677 | 0 | 28 |
| sqlapp-core-hirdb, check | 213 | 0 | 0 |
| DiagnoseDdlRiskCommandTest and DiagnoseDdlRiskLiveDataCommandTest | 16 | 0 | 0 |
| New focused HiRDB live group | 4 | 0 | 0 |
| HiRDB ordinary integration suite, including Transform lifecycle and per-model failure | 48 | 0 | 0 |

The core skip is CachedScriptEvaluatorTest's unavailable script engine. The 28
PostgreSQL skips are opt-in server tests; no PostgreSQL server was used. HiRDB
Javadoc and JAR-license checks passed. Existing compiler/deprecation warnings and
four unrelated HiRDB Javadoc warnings remain. Initial compilation exposed the
overloaded null setter, and the first Boolean-default test exposed the missing
numeric representation hook; both were corrected before final checks.

The live tests verified RD-area filtering, Boolean/UUID row transport, batch
rollback after partial success followed by duplicate-key failure, authoritative
rejection of WITHOUT ROLLBACK storage, and Unicode/padding character counts for
VARCHAR, CHAR, NCHAR and MVARCHAR. Probes of interval arrays used a separate
dedicated table and were rolled back/dropped even when preparation was rejected.
The Transform live test verified service-provider resolution, creation and
replacement of a table model, pre-publication rejection of a changed column type,
per-model rollback after a later model violates a primary key, retention of the
earlier model's committed rows, and zero remaining stage definitions.

Final SELECT-only checks found zero definitions for this continuation's
SQLAPP_HIRDB_IV_ARRAY, SQLAPP_HIRDB_COMMON_BULK, SQLAPP_HIRDB_CHAR_COUNT and
SQLAPP_HIRDB_BATCH_STORAGE, and the preceding batch's three API test tables.
No storage area, service, server configuration or runtime registration was
changed. The earlier INSERT ONLY cleanup incident remains outside this work.

Final broad offline command:

```powershell
.\gradlew.bat --gradle-user-home .gradle -I .tmp/hirdb-array-build.gradle :sqlapp-core:test :sqlapp-core-postgres:test :sqlapp-core-hirdb:check :sqlapp-command:test --tests '*DiagnoseDdlRiskCommandTest' --tests '*DiagnoseDdlRiskLiveDataCommandTest' --no-daemon --no-parallel
```

Final live command, after supplying the approved local process environment:

```powershell
.\gradlew.bat --gradle-user-home .gradle -I .tmp/hirdb-array-build.gradle :sqlapp-core-hirdb:hirdbOrdinaryIntegrationTest '-PhirdbDriverJar=C:/Program Files/HiRDB_TR/RT/utl/pdjdbc4.jar' --no-daemon --no-parallel
```

The focused core run selected CharacterLengthExpressionTest,
DdlRiskLiveDataTest, JdbcBatchBulkInsertExecutorTest and DefaultValueMigrationTest;
the focused dialect run selected HiRDBRemainingIntegrationSupportTest. Result XML
is under `.tmp/hirdb-array-verification/<module>/test-results/`. Generated build
output remains under ignored `.tmp`; there are no intentional tracked generated
artifacts or dependency changes. The rest of sqlapp-command's tests, other
database server suites and V01/V02 were not run.
