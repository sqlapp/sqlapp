# sqlapp-jdbc follow-up enhancements

[Development index](README.md) · [sqlapp-jdbc specification](sqlapp-jdbc-spec.md) · [File import](sqlapp-jdbc-file-import.md)

Status: CSV_V1 registered-table Export and paired strict Base64 Import are
implemented (2026-12-20), along with single-pass Java bulk input verified on
H2/HSQLDB. Other follow-up features
remain unimplemented or deferred as stated below. An opt-in embedded Import
measurement task is available for the stage 1 verification checkpoint below.

JSONL, YAML and flat typed Parquet Import are also implemented (2026-12-20),
reusing the common validation/execution path and existing libraries.

## Baseline and delivery order

The baseline is commit `66bd69449`: File Import stage 1 (CSV/TSV) is implemented.
Stage 2 (XLSX) is now implemented; stage 3 (staged SQL and difference preview) is not.
Schema declarations already connect to Schema XML generation through
`GenerateJavaSchemaCommand`; that connection is not a new enhancement.

1. Done (2026-12-20): close or explicitly record the remaining stage 1 verification:
   end-to-end import time and memory, and MySQL direct loading with local files
   enabled. See [file import measurements](sqlapp-jdbc-file-import.md#measurements).
   Existing parser-only timing is not end-to-end import evidence. Record workload,
   key count, route, indexes, driver/server versions and transaction ownership;
   duplicate-key tracking grows with the number of distinct keys.
2. Registered Schema versus live database checking is deferred by maintainer
   decision (2026-12-20). It is optional and is not a prerequisite for Export,
   Java bulk input or the existing Import roadmap.
3. Define Export and Import's paired format contract before adding round-trip
   Export support.
4. Add bulk input from Java data after extracting reusable execution components.
5. Reconsider database-to-database copy as a separate entry point, including
   placement outside sqlapp-jdbc.

Excel XLSX is implemented as Import stage 2. Staged SQL/preview remains on the
roadmap; this page does not add them to
stage 1 or make every later feature a prerequisite for them. External database
verification requires explicit authorization of the target and credentials.

## Stage 1 verification checkpoint

Run the complete CSV merge measurement in a fresh Java process:

```powershell
.\gradlew.bat --gradle-user-home .gradle :sqlapp-jdbc:fileImportBenchmark -PimportRows=10000 --no-daemon
.\gradlew.bat --gradle-user-home .gradle :sqlapp-jdbc:fileImportBenchmark -PimportRows=100000 --no-daemon
```

The task uses embedded H2 only, a 512 MiB maximum heap, UTF-8 CSV with
`code,name`, distinct `code` match keys, and an initially empty employee table
with an identity primary key and a unique constraint on `code`. It measures
`merge()` including file validation, the second file pass, JDBC batches and
the client-owned commit. File generation, DDL and the final persisted row-count
assertion are outside the timer. The task asserts the JDBC batch route and
committed outcome, and prints file size, row/key counts, Java and driver/database
versions, elapsed time and heap observations. It fails on incorrect results.

Heap observations include the in-process H2 database, its indexes and garbage
awaiting collection. The sum of individual heap-pool peaks is a conservative
observation: peaks need not occur simultaneously. It is not allocation volume,
process RSS or an isolated importer peak, and does not establish constant memory.
Duplicate-key validation retains distinct keys. Repeat measurements before
drawing performance conclusions; this task sets no timing threshold.

Observed on 2026-12-20 with Java 25.0.3+9-LTS and H2 driver/database 2.3.232
(one fresh-process run per size, no warm-up):

| Rows / distinct keys | CSV bytes | Seconds | Heap before / after (bytes) | Sum of heap-pool peaks (bytes) |
| --- | --- | --- | --- | --- |
| 10,000 | 197,790 | 0.576 | 42,198,656 / 78,731,248 | 212,659,248 |
| 100,000 | 2,177,790 | 1.463 | 42,920,512 / 139,371,112 | 230,136,104 |

Both runs verified persisted row counts, JDBC batch routing and committed
outcomes. These are local observations, not a throughput or memory guarantee.

Real databases were measured later in disposable Docker containers, including MySQL
8.4 `LOAD DATA LOCAL INFILE` with local files enabled on the server and the driver:
see [file import measurements](sqlapp-jdbc-file-import.md#measurements). Embedded H2
evidence alone cannot establish vendor-specific direct-load behavior. Registered-Schema checking,
Staged SQL/preview remains unimplemented; Excel XLSX is implemented as stage 2. Java bulk input and CSV Export
has since been implemented below; its vendor round trips remain unverified.

## Registered Schema versus live database

Status: deferred (2026-12-20); requirements below are retained for future work.

Provide one explicit high-level check for the client's registered table set.
Client construction must not discover metadata, perform DDL or run this check
implicitly. Checking is read-only and does not repair either Schema or database.
The initial feature reports findings; automatic gating of writes is not included.

Reuse dialect MetadataReaders and `SchemaDriftAnalyzer` where their recorded
coverage and rules fit. A successful drift policy result alone is not proof of
operation safety. Identify missing checks and add the smallest shared adapter or
rule rather than duplicating the schema model or drift engine in the facade.

Resolve catalog, schema and table identities unambiguously. Fetch metadata for
the registered tables with set-based or batched reads, avoiding a full database
scan and N+1 queries. Fetch the complete relevant column/key metadata for those
tables, including unique keys whose columns are not mapped or imported. Preserve
identifier case, quoting, vendor/version boundaries and partial metadata coverage.

The initial safety checks must cover:

- Missing or ambiguous tables/columns and incompatible column types, lengths,
  precision and scale used by mapped writes.
- NOT NULL, generated/computed/identity attributes and presence of a default.
  Default presence is distinct from semantic equivalence of default expressions.
- Primary keys and selected match keys, including columns and uniqueness.
- Unique constraints and unique indexes present in the database but absent from
  the registered Schema. This is especially important for MySQL/MariaDB routes
  using `ON DUPLICATE KEY UPDATE`, which can react to any unique key.

Return a structured report retaining expected/actual identities and values,
finding codes, severity, evaluation outcome, evidence and coverage. At minimum,
distinguish `Error` (a confirmed mismatch affecting the checked write assumptions)
from `Indeterminate` (an unresolved comparison or unavailable metadata).
These are result concepts, not finalized Java type names. Severity and certainty
must not be collapsed into a single success flag.

Expression text differences that cannot be resolved by existing rules remain
indeterminate; do not require exact default-expression text equality as the main
safety criterion. Unsupported readers, permission-limited or missing metadata,
and unverified vendor behavior must be explicit. No errors does not mean all
checks completed: expose incomplete coverage independently and never describe
an indeterminate check as compatible. Limit any positive result to the checked
scope and observed metadata; concurrent DDL can invalidate it before a write.

Acceptance: cover exact/ambiguous identities, a subset of registered tables,
unmapped unique-key columns, added unique constraints/indexes, changed match keys,
nullability/generated/default-presence/type differences, expression uncertainty,
permission/reader failures and incomplete coverage. Assert metadata query counts
as table counts grow. Start with focused unit and embedded-database tests;
vendor-specific metadata and MySQL/MariaDB safety claims need authorized real
database evidence. Do not infer coverage from generic drift policy success.

## Export and round-trip contract

Status: initial CSV contract implemented (2026-12-20). The public entry point is
`SqlappJdbcClient.exportTable(...)`, with `FileExport`, `ExportResult` and
`ExportException`; binary Import now requires canonical Base64. Focused H2 tests
cover scalar round trips and failure cleanup. This does not establish external
database round-trip compatibility.

Separate registered-table/entity Export from arbitrary query-result Export.
Use registered-table Export as the first round-trip target: its columns and types
come from the Schema. Joins, aggregates and DTO query results have no automatic
target-table identity and must not inherit that guarantee. Generated keys and
omitted/computed columns also need explicit eligibility rules; an exported table
is not automatically an insertable file.

Reuse `SqlQuery.stream()` and `CsvWriter` as components, with explicit output
settings. Define the paired Import/Export contract for headers, column order,
charset, quoting, line breaks, NULL versus empty string, decimal precision/scale,
temporal precision/offset and binary encoding. Shared converters and writer
defaults are not evidence of a lossless contract. Preserve their general
conversion policy; strict round-trip rules belong at this boundary.

CSV must retain the Import distinction between an unquoted empty field and a
quoted empty string. Current TSV Import cannot represent an empty string and
does not read the quoted TSV emitted by existing transfer commands. Either
explicitly exclude unsupported TSV values from the guarantee or agree a paired
Import/Export format extension before implementing it; never silently map them
to NULL or claim existing transfer files are compatible.

Binary round trips require a paired strict Import decoder and Export encoder
with a documented encoding (for example hex or Base64). Choose the encoding and
malformed-input rules before implementation. `ImportValues` now implements the
paired strict Base64 decoder specified below. Export-only binary formatting
cannot establish round-trip support.

Acceptance: round-trip supported types with NULL/empty values, delimiters, quotes,
multiline text, decimal and temporal boundaries, offsets, empty binary values and
malformed binary text. Test unsupported TSV values and generated-column cases
explicitly. Report database-specific representation losses and verify bounded
export buffering and resource cleanup; do not promise universal losslessness.

### Initial entry point and eligibility

The entry point is `jdbc.exportTable(Employee.class).to(path)`, returning
`ExportResult`. `exportTable` requires a registered entity and uses its canonical
Schema table, rather than arbitrary SQL or materialized Java property values.
The builder is execution-local. Optional `columns(...)` selects column/property
names using the existing mapping resolution rules, preserving the requested order
and rejecting duplicates and ambiguity. Without it, use Schema column order for
the mapped writable columns, excluding identity and computed/generated columns.
Do not traverse entity relationships. An empty selection is an error.

Explicit selection is limited to mapped columns of that table; unmapped columns
must first be added to the registration. Optional `includeIdentity()` includes
mapped identity columns; importing those values requires the existing
`keepIdentity()` opt-in. An explicit selection of
an identity column without that Export opt-in is an error. Computed columns and
non-identity generated properties remain ineligible in this first entry point.
Omitted ordinary columns retain Import's default-on-insert/unchanged-on-update
semantics; they are outside the value-preservation claim. No sequence state,
generated key, relationship identity or generated-column value is preserved by
omission. Export must not invent a natural key or infer a replacement identity.

The result must retain resolved catalog/schema/table identity, ordered columns,
omitted columns with reasons, completed row count, format version, charset,
identity opt-in, candidate match keys fully included in the selection, and
limitations. A completed Export is not an assertion that insertion will succeed.
Insert eligibility depends on required omitted columns and generated-column rules;
update/merge additionally require an included, eligible declared unique match key.
Report these separately; never infer eligibility from successful serialization.
The caller chooses Import's operation and match key. Export does not run the
deferred live-Schema check, query target data, disable constraints or perform DDL.

### CSV version 1 wire format

The format version is reported as `CSV_V1`; no preamble or sidecar is required.
The caller retains the registered Schema and Import options: CSV alone does not
carry table identity, types, precision, identity policy or a version declaration.
Existing hand-authored CSV remains accepted under Import's documented rules;
the canonical output rules below do not make its parser unnecessarily narrower.

| Item | CSV_V1 rule |
| --- | --- |
| File | `.csv`; UTF-8 without BOM; LF record terminators including the last record |
| Header | Exactly one header record; exact Schema column names in selected order; reject outer whitespace and names that Import resolves ambiguously, including case-folded collisions |
| Quoting | Comma delimiter, double-quote quote/escape character; double embedded quotes; quote every non-NULL field, including headers and numbers |
| NULL | An unquoted empty field; a one-column NULL row is an empty record, not a skipped record |
| Empty string | A quoted empty field, `""`; never substitute a NULL token |
| Text | Preserve spaces, Unicode code points and embedded CR/LF sequences; do not trim, normalize newlines or apply spreadsheet formula escaping |
| Limits | At most 4,096 columns and the current parser's 16 Mi-character per-field limit; Export must refuse a field that the paired parser cannot read |

The first implementation offers this format only: reject TSV and other extensions
instead of emitting quoted TSV that current Import cannot read. TSV extensions
and configurable delimiters/record terminators are deferred. Charset is an optional
advanced setting on both sides; another charset is outside CSV_V1, and both encoder
and decoder must report malformed/unmappable text rather than replace characters.
Round-trip use must leave Import's trim, replacement, NULL-token, empty-to-NULL,
custom numeric/date formatting and column-ignoring transformations disabled.
Header mapping may only resolve the same selected columns without collisions.

### Paired scalar encodings

Read raw JDBC values for the selected Schema columns, bypassing entity getters
and presentation-oriented shared string converters. Reuse shared conversion
components only after proving that the boundary representation is preserved.

| Schema value | Canonical non-NULL field content and initial guarantee |
| --- | --- |
| Variable-length character text | Unmodified text; fixed-width padding, JSON/XML normalization and LOB streaming are outside the initial guarantee |
| Boolean | Lowercase `true` or `false` |
| Signed integer | Base-10 digits with optional leading minus; no grouping, fraction, exponent or leading plus |
| Fixed decimal | `BigDecimal.toPlainString()`; preserve numeric value within declared precision/scale, without rounding; lexical scale and negative-zero spelling are not database-value guarantees |
| Date | ISO local date, year-month-day; no implicit time or time zone |
| Local time | ISO local time; initial support requires zero fractional seconds because current Import's `java.sql.Time` path cannot retain fractions |
| Local timestamp | ISO local date-time with `T`, retaining every nonzero fractional digit up to nanoseconds; no implicit offset or time-zone conversion |
| Offset time/timestamp | ISO offset time/date-time with numeric offset (zero may be `Z`), retaining fractional precision; no zone-region ID or silent offset removal |
| Binary | Standard padded Base64 alphabet; no whitespace, line wrapping, URL alphabet, prefixes or alternative encodings |

The initial Schema type allowlist is `VARCHAR`, `NVARCHAR`, `BOOLEAN`, `TINYINT`,
`SMALLINT`, `INT`, `BIGINT`, `DECIMAL`, `NUMERIC`, `DATE`, `TIME`, `TIMESTAMP`,
`TIME_WITH_TIMEZONE`, `TIMESTAMP_WITH_TIMEZONE`, `BINARY` and `VARBINARY`, with no
array dimensions or unsigned numeric extension. Other type names are not inferred
from their Java class. Local temporal conversion must respect the configurable
JVM default time zone when the JDBC representation needs one; do not introduce
a fixed UTC interpretation. Record the zone used as an execution condition.

Binary Import must add a dedicated strict decoder for binary Schema columns:
decode, re-encode canonically and require exact equality. Reject invalid alphabet,
missing/excess padding, nonzero unused pad bits and any surrounding whitespace as
`INVALID_VALUE` during validation, before target writes. An empty non-NULL binary
is `""` and decodes to a zero-length byte array; an unquoted empty field stays NULL.
For example, bytes 00 FF encode as `AP8=`; `AP8`, `AP8_`, `AP8= ` and `AB==` are
invalid. Do not auto-detect hex or treat binary as arbitrary encoded text.
This changes the previously unspecified binary Import conversion behavior; document
the change when implementing it, without changing shared converter policy.

Finite/nonfinite floating-point values, signed floating zero, decimal float,
arrays, intervals, UUID/vendor objects, unknown types, LOBs and fractional local
time are initially unsupported. Reject unsupported selected column types before
creating output; reject an unrepresentable runtime value with its row/column
location and no raw value in the diagnostic. Do not fall back to `toString()`.
Dates/times outside the paired parser's range, unavailable required precision or
values exceeding declared precision/scale must fail rather than round or truncate.

The guarantee covers decoding the canonical file back into the same selected
typed values, within the recorded Schema and supported codecs. A database may
collapse empty strings to NULL, pad text, normalize offsets or reduce temporal
precision. Those cases must be excluded from any database round-trip claim and
reported as limitations; a supported Java type alone is not vendor evidence.
Offset normalization does not establish preservation of the original offset.

### Execution, ownership and acceptance

Use one streaming SELECT and `SqlQuery.stream()` resource ownership semantics.
Generated SELECT text bypasses comment-template interpretation so quoted
identifiers containing template-like text stay literal. Each selected column
has one execution-local validator; validation shares Import's conversion and
representability checks without allocating or reusing a mutable Schema Row.
Do not collect all rows, request a total count first or retain every key. Memory
is bounded by the JDBC fetch window, writer buffer and one bounded row; this is
not a promise that every driver streams. Report the selected streaming profile
and its limitations. No implicit ORDER BY, snapshot guarantee or cross-table
consistency is promised. A caller-owned transaction and connection remain owned
by the caller; do not commit, roll back or change their settings.

The first output API owns its Path output and uses exclusive creation: an existing
destination is an error, including an empty file. It closes its query stream and
writer on success and failure. During execution the new file may be incomplete;
only a successful result authorizes consumption. On failure delete only the file
created by this invocation; if cleanup fails, preserve that failure and report the
remaining path as partial. No overwrite, caller-supplied stream ownership or
multi-file atomic publication is included in this first API.

Before implementation is called complete, verify canonical writer output through
the actual paired parser/decoder, then through embedded-database Export/Import.
Cover NULL versus empty text/binary, a single-column NULL record, header collisions,
comma/quotes/CR/LF, Unicode/whitespace, empty tables, decimal boundaries and negative
scale, temporal fractions/offsets, all malformed Base64 cases above, identity opt-in,
missing required columns, excluded generated columns and unsupported types/TSV.
Inject query, encoding, writer, close and cleanup failures; assert bounded buffering,
no overwrite and preservation of borrowed transactions. Vendor-specific value
preservation needs separately authorized database evidence. No such evidence is
claimed by this specification.

## Bulk input from Java data

Status: implemented (2026-12-20); H2/HSQLDB and an H2 staging test provider verified.
External vendor bulk transports for this Java API remain unverified.

The entry point is `jdbc.bulkInto(Employee.class).from(source)`, returning an
execution-local `BulkInput<Employee>` builder. It accepts an `Iterable` or a
sequential `Stream` of registered entities. Terminals are `insert()`, `update()`
and `merge()`, returning the shared `ImportResult` with route, columns, keys,
consumed row count, aggregate affected count, staging details and transaction
outcome. Failures retain that result in `ImportException`; source and late
validation failures have distinct reasons. No input entities are mutated, no
generated keys or per-input results are retained, and defaults are not written
back to Java objects. Ordinary batch CRUD keeps its current behavior.

Every builder permits one terminal call only, including a failed call. Even a
replayable Iterable is traversed once, with one iterator. There is no preview,
two-pass validation, automatic retry or content fingerprint. Validation happens
as each input is consumed and may fail after earlier JDBC batches have executed.
Owned target transactions then roll back; borrowed transactions stay pending and
the caller must roll back the entire operation. Unknown commit/rollback outcomes
remain unknown and must not be retried automatically.

Stream ownership transfers at terminal entry, including configuration or route
failures; it is closed exactly once. Parallel streams are refused. Before a
terminal call, an abandoned builder does not own the source. Iterable objects
are borrowed by default; an acquired AutoCloseable iterator is closed exactly
once. Optional `closeSource()` transfers ownership of an AutoCloseable Iterable
as well. Close both without closing the same object twice. Input close failures
prevent the final target commit; secondary close failures remain suppressed.
The complete source must be consumed and closed before applying staged rows or
committing direct target writes. Source failures during staging must not apply
partial staged data. Never change or commit a caller-owned transaction.

Default columns are mapped writable non-generated columns in Schema order.
Optional `columns(...)`, `keepIdentity()`, `matchKey(...)`, `updateColumns(...)`,
`staging(...)` and `stagingTable(...)` follow File Import's column/key and route
rules, including omitted-column defaults, primary-key preservation and unique-key
safety. Java binary values are byte arrays, not Base64 text; Java scalar values
are validated against the same declared precision/scale and nullability rules.
No text normalization is implicit. Required omitted columns are configuration
errors before iteration. Match keys are non-NULL. Duplicate checking uses the
same Java numeric/binary key equality as file validation; database collation
checking is additionally reported when the staged route provides it.

Do not collect all records or reuse a mutable Schema Row between records.
Buffering consists of one converted row plus executor buffers; driver/native
buffers are not certified by this facade. Duplicate-key tracking is proportional
to distinct checked keys and is not constant memory. Optional
`maxTrackedKeys(...)` makes that set bounded and fails explicitly when exceeded;
no key eviction is allowed. Native providers may create temporary transport
files, but the Java source is not converted into a File Import or reread.
File Import retains its validation-before-write and fingerprint guarantees.

Acceptance includes late input/getter/conversion failures after a flushed batch,
source/iterator close failures, no replay, empty sources, duplicate keys and key
limits, direct and staged rollback, borrowed transactions, commit uncertainty,
and agreement of file/Java columns, keys, defaults and route safety. Start with
unit and embedded database tests; real vendor bulk transport remains separate
authorized evidence.

Offer an explicit bulk entry point separate from `batchInsert()` and
`batchMerge()`. Reuse route selection, staged execution and `TransactionOutcome`
handling from Import through the smallest shared execution abstraction.
`ImportRunner` and `ImportRows` assume two file passes with content verification;
an `Iterable` or one-shot stream cannot inherit that validation guarantee.

Specify replayability, source ownership/closing, validation-before-write versus
rollback-on-late-error, memory bounds, generated-key availability, per-input
result availability and transaction boundaries before implementing the adapter.
Do not silently replace ordinary CRUD with native bulk loading or introduce
commits into caller-owned transactions. Test source failures after partial
consumption, rollback, unknown outcomes and agreement of column/key semantics
across file and Java sources.

## Database-to-database copy and placement

Evaluate `JdbcTreeDataCopySession` and Bulk Migration as independent source/target
workflows. Two connections, checkpoints and restart controls exceed a single
DataSource client's ordinary responsibility. Decide whether the high-level entry
point belongs in sqlapp-core, sqlapp-command or sqlapp-jdbc before designing it.
Do not implement it as another file format or duplicate the existing executor.

## Module and compatibility impact

Common Schema checks/execution belong in sqlapp-core, vendor metadata and SQL in
the corresponding dialect, and concise Java-facing adapters in sqlapp-jdbc.
File configuration and migration/documentation orchestration stay in
sqlapp-command and Gradle. No dependency addition is approved by this page.

Implementation must update focused tests and English/Japanese user guides,
report new public APIs and incompatible changes under the pre-1.0 policy, and
separate implemented behavior from unexecuted database/performance evidence.
CSV Export adds the public entry point and result types listed above; binary
Import's stricter input contract is recorded in [upgrading](../upgrading.md#sqlapp-jdbc-binary-file-values).
Schema XML is unchanged. Export executes a read-only SELECT and creates a new file.
