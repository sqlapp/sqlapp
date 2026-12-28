# Returning generated values from `merge()`

[Development index](README.md) · [sqlapp-jdbc specification](sqlapp-jdbc-spec.md) · [Migration TODO](TODO.md)

Status: implemented and real-engine verified (2026-12-26). Core `Dialect`
hooks, `WriteOptions.returnGeneratedValues()`, and the `EntityWriter` ResultSet
path are verified end-to-end across 11 real database engines:

- Embedded engines: H2 2.3.232 (`FINAL TABLE`), SQLite 3.55
  (`ON CONFLICT ... RETURNING`), DuckDB 2.0 (`MERGE ... RETURNING`).
- Docker servers / emulator: PostgreSQL 16 (`ON CONFLICT ... RETURNING` fallback),
  PostgreSQL 17 (`MERGE ... RETURNING`), CockroachDB
  (`ON CONFLICT ... RETURNING`), YugabyteDB (`ON CONFLICT ... RETURNING`),
  SQL Server 2022 (`SET NOCOUNT ON; DECLARE @sqlapp_out TABLE ... OUTPUT
  INSERTED.<cols> INTO @sqlapp_out; SELECT ...`, both without triggers and with
  an enabled `AFTER INSERT, UPDATE` trigger), Firebird 5.0
  (`MERGE ... RETURNING`), MariaDB 11.8 (`INSERT ... ON DUPLICATE KEY
  UPDATE ... RETURNING` on single-PK tables including no-op updates, and
  `UNSUPPORTED` refusal on multi-unique-key tables), and Cloud Spanner emulator
  (`INSERT OR UPDATE ... THEN RETURN <cols>`).

## Scope and motivation

`SqlappJdbcClient.merge()` and `batchMerge()` execute native single-statement
UPSERTs (`SqlType.MERGE`) selected by `Dialect.getNativeUpsertStrategy()`.
Currently, `EntityWriter` reports no generated values for `merge()` or
`batchMerge()`, even when the target table has database-generated columns such
as an identity or sequence surrogate primary key (`@DbId @DbGenerated`).

The main use case is upserting by a natural or business unique key
(`WriteOptions.matchKey("code")`) on a table with a surrogate generated primary
key (`id`):

- On the **INSERT branch**, the database generates a new `id`.
- On the **UPDATE branch**, the database keeps the existing row's `id`.
- In both branches, the caller often passes `id == null` and wants the
  persisted row's `id` back (for example, to write dependent rows or return the
  resolved key).

A secondary use case is returning non-key `@DbGenerated` columns (such as
database-generated tokens or computed columns) on tables matched by primary key
or unique constraint.

### Out of scope

- **Null match-key components**: As specified in
  [sqlapp-jdbc-spec.md](sqlapp-jdbc-spec.md), every selected match-key column
  must be non-null before DML. Calling `merge()` with a null generated primary
  key remains rejected (`INVALID_INPUT`); callers use `insert()` for new
  identity-keyed rows.
- **Database-side audit columns** (`@DbCreatedAt(source = DATABASE)`, etc.):
  Existing `EntityWriter` rules keep database-side audit columns out of write
  read-back.
- **`FileImport.merge()` and `BulkInput.merge()`**: Bulk import returns
  aggregate `ImportResult`, not per-row generated values.

## Dialect capability matrix

The matrix below is based on the current `Dialect.getNativeUpsertStrategy()`
implementations and `SqlType.MERGE` factories in `sqlapp-core-*`, combined with
vendor SQL syntax. Items marked **Unverified** have not yet been executed
against a real database engine for this feature and require real-engine tests
before enabling.

### Category A: Native returning syntax available (implementation candidates)

| Dialect / version | Current `NativeUpsertStrategy` | Returning syntax for `SqlType.MERGE` | Single-row | Batch (`batchMerge`) | Status / key caveats |
|---|---|---|---|---|---|
| H2 2.x (`H2_200`+) | `MERGE_STATEMENT` | `SELECT <cols> FROM FINAL TABLE (MERGE INTO ...)` | `executeQuery()` | Row-by-row `executeQuery()` | **Verified on H2 2.3.232** (`SqlWriteH2Test`): works for both INSERT and UPDATE branches, `batchMerge`, `updateColumns`, and `expectOne()`. |
| PostgreSQL 9.5–14 (`Postgres95`–`Postgres140`, `AuroraPostgres14`) | `INSERT_ON_CONFLICT` | `INSERT ... ON CONFLICT ON CONSTRAINT ... DO UPDATE ... RETURNING <cols>` | `executeQuery()` (or pgjdbc `getGeneratedKeys`) | Row-by-row `executeQuery()` (or pgjdbc `executeBatch` + `getGeneratedKeys`) | `DO NOTHING` (no updateable non-key columns) returns 0 rows on conflict and must be refused for returning. Unit-tested; real-engine execution unverified. |
| PostgreSQL 15–16 (`Postgres150`, `Postgres160`, `AlloyDB15`–`16`, `AuroraPostgres15`–`16`) | `MERGE_STATEMENT` (`ON CONFLICT` fallback for returning) | `INSERT ... ON CONFLICT ON CONSTRAINT ... DO UPDATE ... RETURNING <cols>` | `executeQuery()` | Row-by-row `executeQuery()` | **Verified on PostgreSQL 16** (`SqlappJdbcPostgresTest.mergeReturnGeneratedValuesOnPostgres16`): requires a named match-key constraint (`requiresNamedConstraintForMergeReturning() == true`). |
| PostgreSQL 17+ (`Postgres170`, `Postgres180`, `AlloyDB17`, `AuroraPostgres17`) | `MERGE_STATEMENT` | `MERGE INTO ... RETURNING <targetAlias>.<cols>` | `executeQuery()` | Row-by-row `executeQuery()` | **Verified on PostgreSQL 17** (`SqlappJdbcPostgresTest`): INSERT, UPDATE, and mixed `batchMerge` pass. |
| CockroachDB 24.3+ (`CockroachDB`) | `INSERT_ON_CONFLICT` | `INSERT ... ON CONFLICT ON CONSTRAINT ... DO UPDATE ... RETURNING <cols>` | `executeQuery()` | Row-by-row `executeQuery()` | **Verified on CockroachDB** (`SqlappJdbcCockroachTest`): INSERT, UPDATE, and mixed `batchMerge` pass. Same `DO NOTHING` refusal. |
| YugabyteDB (`Yugabyte11`, `Yugabyte15`) | `INSERT_ON_CONFLICT` | `INSERT ... ON CONFLICT ON CONSTRAINT ... DO UPDATE ... RETURNING <cols>` | `executeQuery()` | Row-by-row `executeQuery()` | **Verified on YugabyteDB** (`SqlappJdbcYugabyteTest`): INSERT, UPDATE, and mixed `batchMerge` pass. Same `DO NOTHING` refusal. |
| SQLite 3.35+ (`Sqlite` 3.35+) | `INSERT_ON_CONFLICT_COLUMNS` | `INSERT ... ON CONFLICT (<cols>) DO UPDATE ... RETURNING <cols>` | `executeQuery()` | Row-by-row `executeQuery()` | **Verified on SQLite 3.55** (`SqlappJdbcSqliteTest`): INSERT, UPDATE, and mixed `batchMerge` pass. SQLite 3.24–3.34 lacks `RETURNING` (`UNSUPPORTED`). `DO NOTHING` is refused. |
| SQL Server 2008+ (`SqlServer2008`+) | `MERGE_STATEMENT` | `SET NOCOUNT ON; DECLARE @sqlapp_out TABLE (...); MERGE INTO ... OUTPUT INSERTED.<cols> INTO @sqlapp_out; SELECT <cols> FROM @sqlapp_out;` | `executeQuery()` | Row-by-row `executeQuery()` | **Verified on SQL Server 2022** (`SqlappJdbcSqlServer2022Test`): INSERT, UPDATE, and mixed `batchMerge` pass both without triggers and with enabled `AFTER INSERT, UPDATE` triggers. |
| Firebird 4.0+ / 5.0+ (`Firebird40`, `Firebird50`) | `MERGE_STATEMENT` | `MERGE INTO ... RETURNING <cols>` | `executeQuery()` | Row-by-row `executeQuery()` | **Verified on Firebird 5.0** (`SqlappJdbcFirebirdTest`): INSERT, UPDATE, and mixed `batchMerge` pass. Firebird 2.1–3.0 lacks `MERGE ... RETURNING` (`UNSUPPORTED`). |
| DuckDB 1.4+ (`DuckDb14`+) | `MERGE_STATEMENT` | `MERGE INTO ... RETURNING <cols>` | `executeQuery()` | Row-by-row `executeQuery()` | **Verified on DuckDB 2.0** (`SqlappJdbcDuckDbTest`): INSERT and UPDATE branches pass on sequence-default PK table. DuckDB < 1.4 reports `UNSUPPORTED`. |
| MariaDB 10.5+ (`Mariadb10_50`+) | `INSERT_ON_DUPLICATE_KEY` | `INSERT ... ON DUPLICATE KEY UPDATE ... RETURNING <cols>` | `executeQuery()` | Row-by-row `executeQuery()` | **Verified on MariaDB 11.8** (`SqlappJdbcMariaDbTest`): single-PK + non-key generated column passes on INSERT, UPDATE, and no-op UPDATE; multi-unique-key tables are refused (`UNSUPPORTED`). |
| Cloud Spanner (`Spanner`) | `INSERT_OR_UPDATE` | `INSERT OR UPDATE ... THEN RETURN <cols>` | `executeQuery()` | Row-by-row `executeQuery()` | **Verified on Cloud Spanner emulator** (`SqlappJdbcSpannerTest`): primary-key match with non-key generated column (`DEFAULT (GENERATE_UUID())`) passes on INSERT and UPDATE branches. |

### Category B: Unsupported `INSERT ON DUPLICATE KEY` without `RETURNING`

| Dialect / version | Current `NativeUpsertStrategy` | Assessment |
|---|---|---|
| MySQL 8.0 / 8.4 (`MySql`, `AuroraMySql`, `TiDB`, `OceanBaseMySql`) | `INSERT_ON_DUPLICATE_KEY` | **Unsupported**. No `RETURNING` clause. JDBC `getGeneratedKeys()` relies on `LAST_INSERT_ID()`, which does not return the existing row's ID on the UPDATE branch (and returns 0 or a prior value). The `id = LAST_INSERT_ID(id)` workaround applies only to a single `AUTO_INCREMENT` column and still cannot bypass `uniqueKeyCount != 1`. |

### Category C: No native returning syntax for `MERGE` (`UNSUPPORTED`)

| Dialect / version | Current `NativeUpsertStrategy` | Reason |
|---|---|---|
| Oracle 10g–23ai (`Oracle10g`–`Oracle23ai`, `EdbOracle`) | `MERGE_STATEMENT` | Oracle `MERGE` does not support a `RETURNING` clause (through Oracle 23ai). |
| Db2 LUW / Db2 for i / Db2 for z/OS (`Db2`, `AbstractDb2HostDialect`) | `MERGE_STATEMENT` | `SELECT ... FROM FINAL TABLE (...)` supports `INSERT`, `UPDATE` and `DELETE`, not `MERGE`. (Host dialects are documentation-verified only.) |
| HSQLDB 2.x (`Hsql2_0_0`+) | `MERGE_STATEMENT` | No `RETURNING` or `FINAL TABLE` syntax for `MERGE`; JDBC `getGeneratedKeys()` does not return existing keys on the UPDATE branch. |
| Informix (`Informix`) | `MERGE_STATEMENT` | No `RETURNING` syntax for `MERGE`. |
| SAP HANA 2.0+ (`SapHana`) | `MERGE_STATEMENT` | No `RETURNING` syntax for `MERGE`. |
| Vertica (`Vertica`) | `MERGE_STATEMENT` | No `RETURNING` syntax for `MERGE` (and Vertica rejects `MERGE` on tables with `IDENTITY`/`AUTO_INCREMENT` columns). |
| Sybase / SAP ASE 15.7+ (`Sybase15_7`) | `MERGE_STATEMENT` | No `RETURNING` syntax for `MERGE`. |
| Cloud Spanner (`Spanner`) | `INSERT_OR_UPDATE` | Matches primary key only and rejects identity primary keys in `SpannerMergeFactory`. |
| Databricks (`Databricks`) | `MERGE_STATEMENT` | No `RETURNING` syntax for `MERGE` (and `DatabricksMergeFactory` rejects identity tables). |

### Category D: `merge()` itself currently unsupported (`getNativeUpsertStrategy() == null`)

PostgreSQL <= 9.4, H2 1.x, Oracle 9i, SQL Server 2005, SQLite < 3.24,
DuckDB < 1.4, Firebird < 2.1, Sybase / SAP ASE < 15.7, MaxDB, openGauss (`Postgres92`),
ClickHouse, Dr.Sum, HiRDB, Access (MDB) and
Phoenix. Re-evaluate only if native UPSERT is enabled for them.

## Semantic and API design

### 1. Explicit opt-in via `WriteOptions.returnGeneratedValues()`

Because most supported databases cannot return generated values from native
`MERGE`, returning generated values should be **opt-in** rather than automatic:

- **Default (`WriteOptions.defaults()`)**: unchanged. `merge()` and `batchMerge()`
  do not append `RETURNING` / `OUTPUT`, keep full JDBC batching (`executeBatch`),
  avoid SQL Server trigger restrictions, and behave identically across all
  dialects.
- **Opt-in (`WriteOptions.returnGeneratedValues()`)**:
  - Allowed only on `merge()` and `batchMerge()` (rejected with `INVALID_INPUT`
    on `insert`, `update`, `delete` and `insertNotExists`, matching existing
    operation-scoped `WriteOptions` validation in `EntityWriter`).
  - If the dialect does not support returning values from `MERGE`
    (`!dialect.supportsMergeReturningResultSet()`), fail **before DML** with
    `WriteException(Reason.UNSUPPORTED)`. Never silently return an empty map.
  - If the entity has no non-match-key `@DbGenerated` columns to read back,
    execute the ordinary `merge()` path and record a diagnostic note.

This avoids silent cross-database divergence (such as code working on
PostgreSQL 17 and silently leaving `id == null` on H2, Oracle, or PostgreSQL 16)
and preserves existing `merge()` behavior on all dialects.

### 2. Semantics across INSERT and UPDATE branches

- Both branches return the row's current persisted value for each requested
  `@DbGenerated` column: the newly generated value on INSERT, and the existing
  persisted value on UPDATE.
- Returned values are recorded in `WriteResult.Entry.generatedValues()` for
  both mutable entities and Java records, and written back to mutable entities'
  mapped properties (validated as writable before DML, failing with
  `WriteException(Reason.GENERATED_VALUES)` if not writable).
- **Non-null input values on non-match-key generated properties**:
  - Recommended rule: require non-match-key `@DbGenerated` properties to be
    `null` when `returnGeneratedValues()` is enabled (reject non-null with
    `INVALID_INPUT`), or document explicitly that the returned persisted value
    overwrites the mutable entity property. Requiring `null` is safer because it
    matches `insert()` and prevents silent overwrite of a mismatched caller ID.
- **Guaranteed 1-row-per-input invariant**:
  - Returning values requires every merged input to produce exactly one result
    row.
  - When a `merge()` plan has no updateable non-key columns (producing
    `ON CONFLICT ... DO NOTHING` on PostgreSQL/SQLite/CockroachDB/YugabyteDB or
    omitting `WHEN MATCHED` on SQL Server), an existing row produces **0**
    returned rows. `EntityWriter` must reject `returnGeneratedValues()` before
    DML (`UNSUPPORTED`) when no update branch is generated.
  - At runtime, if `executeQuery()` returns 0 rows or more than 1 row for an
    input, fail with `WriteException(Reason.GENERATED_VALUES)`.

### 3. Affected count and `expectOne()`

`PreparedStatement.executeQuery()` returns a `ResultSet`, not a JDBC update
count.

- Because the 1-row-per-input invariant guarantees that every returned row
  corresponds to an inserted or updated row, `WriteResult.Entry.affectedCount()`
  can report `OptionalLong.of(1)` when `upsertStrategy.affectedCountIsRowCount()`
  is `true` (so `WriteOptions.expectOne()` continues to work cleanly), or
  `OptionalLong.empty()` when the strategy encodes branches differently
  (`INSERT_ON_DUPLICATE_KEY`).
- `run.diagnostics` should explicitly record that generated values were returned
  via the dialect's `RETURNING` / `OUTPUT` result set (replacing the current
  "generated values are not reported for merge" note).

## Implementation architecture

### `sqlapp-core`: `Dialect` hooks

`EntityWriter.createPlan()` builds a `projection` table containing only written
columns (`EntityWriter.projection(table, shape.written())`). Non-written
`@DbGenerated` columns are intentionally absent from `projection`, so they are
not visible to `SqlType.MERGE` factories via `TableOptions.returningColumnStrategy`.

To keep `SqlType.MERGE` SQL generation clean and handle dialect-specific
placement (trailing `RETURNING`, `OUTPUT` before trailing `;`, or `FINAL TABLE`
wrapping), add two hooks to `Dialect` alongside the existing
`supportsInsertReturningResultSet()` / `handleInsertReturningSql(...)`:

```java
public boolean supportsMergeReturningResultSet() {
    return false;
}

public String handleMergeReturningSql(
        Table table,
        List<Column> returningColumns,
        String targetTableAlias,
        String sql) {
    throw new UnsupportedOperationException(
            this + " does not support returning values from MERGE");
}
```

Dialect overrides:

- **PostgreSQL 9.5–14 / CockroachDB / YugabyteDB / SQLite 3.35+ / MariaDB 10.5+**:
  append `\nRETURNING <col1>, <col2>, ...`.
- **PostgreSQL 17+**:
  append `\nRETURNING <targetTableAlias>.<col1>, <targetTableAlias>.<col2>, ...`.
  (In `Postgres150`/`Postgres160`, override `supportsMergeReturningResultSet()`
  back to `false` unless `ON CONFLICT` fallback is implemented.)
- **SQL Server 2008+**:
  insert `\nOUTPUT INSERTED.<col1>, INSERTED.<col2>, ...` immediately before the
  trailing `;`.
- **Firebird 4.0+ / DuckDB 1.4+**:
  append `\nRETURNING <col1>, <col2>, ...` (verify target-alias qualification
  requirements against real engines).
- **H2 2.x (if verified)**:
  wrap as `SELECT <col1>, <col2>, ... FROM FINAL TABLE (<sql>)`.

### `sqlapp-jdbc`: `EntityWriter` execution path

1. **`Plan`**:
   - Retain `boolean returningResultSet` (true when `operation == MERGE &&
     options.isReturnGeneratedValues() && !shape.generatedToRead().isEmpty()`).
   - After `registry.createSqlNodes(projection, SqlType.MERGE)` generates the
     base `SqlNode`, rewrite the rendered SQL via
     `dialect.handleMergeReturningSql(binding.table(), returningColumns, targetAlias, sql)`.
2. **`Batch` execution**:
   - When `plan.returningResultSet()` is true, execute each input individually
     with `statement.executeQuery()` (never `executeBatch()`), reading exactly
     one row from the `ResultSet` and mapping columns by label/position using
     the existing `keyColumn(...)` and `client.converters()` logic.
   - Report the execution strategy clearly (for example, `WriteStrategy`
     individual execution plus a diagnostic noting row-by-row execution for
     `RETURNING` / `OUTPUT`).
   - Apply mutable entity write-backs and record `Entry.generatedValues()` using
     the same transaction and rollback rules as `insert()`.

## Phased delivery plan

1. **Phase 1 — implemented (2026-12-26; H2 2.3 and SQLite 3.55 end-to-end verified)**:
   - Added `Dialect.supportsMergeReturningResultSet()` and
     `Dialect.handleMergeReturningSql(...)` in `sqlapp-core`, with overrides in
     `H2_200`, `Postgres95`, `Postgres150` (`false`), `Postgres170`,
     `Yugabyte15`, and `Sqlite` (3.35+); `CockroachDB` and `Yugabyte11` inherit
     from `Postgres95`.
   - Added `WriteOptions.returnGeneratedValues()` and the `EntityWriter`
     ResultSet execution path (`executeQuery()`, per-row execution for
     `batchMerge`).
   - Verified end-to-end on embedded H2 2.3.232 (`SqlWriteH2Test`) and embedded
     SQLite 3.55 (`SqlappJdbcSqliteTest.mergeReturnGeneratedValues`).
2. **Phase 2 — implemented and verified (2026-12-26)**:
   - Added `supportsMergeReturningResultSet()` / `handleMergeReturningSql(...)`
     to `SqlServer2008` (`OUTPUT INSERTED.<cols>;`), `Firebird40` / `Firebird50`
     (`MERGE ... RETURNING`), `DuckDb14` (`MERGE ... RETURNING`), and
     `Mariadb10_50` (`INSERT ... ON DUPLICATE KEY UPDATE ... RETURNING`).
   - Verified end-to-end on embedded DuckDB 2.0
     (`SqlappJdbcDuckDbTest.mergeReturnGeneratedValues`) and in Docker via
     `SqlappJdbcServerTest.mergeReturnGeneratedValues` on PostgreSQL 17,
     CockroachDB, YugabyteDB, SQL Server 2022, Firebird 5.0, and MariaDB 11.8
     (`UNSUPPORTED` refusal for multi-unique-key table).
3. **Follow-ups — implemented and verified (2026-12-26)**:
   - PostgreSQL 15–16 fallback to `INSERT ... ON CONFLICT ON CONSTRAINT ...
     DO UPDATE ... RETURNING` via `Dialect.createMergeReturningSqlNodes(...)`
     and `Dialect.requiresNamedConstraintForMergeReturning()` (verified on
     PostgreSQL 16 in Docker).
   - SQL Server trigger-safe `SET NOCOUNT ON; DECLARE @sqlapp_out TABLE (...);
     MERGE ... OUTPUT INSERTED.<cols> INTO @sqlapp_out; SELECT ... FROM
     @sqlapp_out;` (verified on SQL Server 2022 with an enabled
     `AFTER INSERT, UPDATE` trigger in Docker).
   - MariaDB 11.8 single-PK + non-key generated column verification including
     no-op UPDATE behavior (`SqlappJdbcMariaDbTest.mergeReturnGeneratedValuesOnSinglePkTable`).
   - **Deferred / not pursued**: multi-row `MERGE_ROWS ... RETURNING` batching
     with Java-side match-key correlation is intentionally left out to avoid
     cross-type key equality pitfalls (scale, collation, timestamp precision);
     row-by-row `WriteStrategy.PER_ROW_GENERATED_KEYS` remains the safe
     execution strategy.
