# Firebird dialect data types

Data type regression checks cover representative resolver branches for Firebird
1.5, 2.0, 2.5, 3, 4 and 5. The dialect already emits DOUBLE PRECISION for the
portable DOUBLE model, including retained source DOUBLE/DOUBLE PRECISION names.

## Corrected behavior

- REAL and CHARACTER VARYING aliases resolve to their shared Schema types.
- FLOAT(p) uses decimal precision through Firebird 3 (0..7 selects single
  precision; larger values select double precision), and binary precision from
  Firebird 4 (1..24 selects single precision; 25..53 selects double precision).
- Firebird 4+ resolves INT128, BINARY, VARBINARY and BINARY VARYING. INT128 retains
  its native name on the existing DECIMAL model representation.
- DECFLOAT defaults to precision 34; only precision 16 or 34 is accepted for DDL.
- NUMERIC/DECIMAL defaults follow the engine's (9,0), replacing the previous
  (18,5). Explicit precision and scale are retained. Invalid precision or scale
  fails before DDL generation; precision is limited to 18 before Firebird 4 and
  38 from Firebird 4.
- Native BLOB SUB_TYPE TEXT/1 and BINARY/0 spellings resolve correctly. LOB
  capacity is no longer emitted as an invalid, approximately 2GB SEGMENT SIZE.
  BLOB arrays are rejected.
- Metadata field type 10 is classified as shared REAL (32-bit FLOAT), rather
  than the generic FLOAT model whose fallback could generate double precision.

## Optional BLOB segment size

Ordinary BLOB/CLOB declarations omit SEGMENT SIZE and use the server default.
For an explicit storage setting, use the existing Schema specifics map:

```java
column.getSpecifics().put(FirebirdSqlBuilder.BLOB_SEGMENT_SIZE, "80");
```

This emits `BLOB SUB_TYPE BINARY SEGMENT SIZE 80` (or TEXT for CLOB). The accepted
range is 1..65535; non-integer values and settings on non-LOB columns fail clearly.
Metadata retains the existing length/octet-length fields and additionally records
this setting. Column and domain DDL preserve it. Previously saved schemas that
only recorded a LOB length use the server segment default; re-read metadata or
set this optional specific to retain a chosen segment size.

No module dependencies, existing Java method signatures, resolver version
boundaries or metadata queries changed. Existing explicit numeric declarations
remain unchanged; old incorrectly classified FLOAT models are not rewritten.

## Sequence blocks and key counters

`SequenceGenerator` and `SqlType.SEQUENCE_NEXT_VALUES` take any number of sequence values
with one `EXECUTE BLOCK` from Firebird 2.0. The values follow the increment of the
sequence, and other connections can take values in between.

After keys were copied into an identity column, `GeneratedKeyCounters` raises its
generator past them from Firebird 3.0 with `ALTER TABLE ... RESTART WITH`, and a sequence
with `ALTER SEQUENCE ... RESTART WITH`. Firebird 3.0 hands out the value after the restart
value and 4.0 the restart value itself; the next value is the same on both. A generator
is never moved back. The dialect now also reports that it supports sequences (2.0+) and
identity columns (3.0+), so a direct transfer checks the counters, and rows of a column
with a named sequence take their values before the insert.

On 2027-01-02 `FirebirdGeneratedKeyCounterTest` passed on 2.5.9 (block fetch only), 3.0,
4.0 and 5.0. Jaybird connects to 2.5 only with `enableProtocol=*`.

## Users

From Firebird 3.0, reading a catalog includes the users of the server from `SEC$USERS`:
name, administrator flag, comment, first, middle and last name, inactive state and the
authentication plugins (`FirebirdUsers` names the specifics). Passwords are never read. An
administrator sees all users, another user only itself.

`SqlType.CREATE` on a `User` needs a password set with `User.setPassword` and generates
`CREATE USER` and the comment for each plugin, `SqlType.DROP` generates `DROP USER`. Without
a plugin the server uses its default one. Custom attributes (`TAGS`) and ALTER are not
supported. Users belong to the server, not to one database.

On 2027-01-02 `FirebirdUserTest` passed on 3.0, 4.0 and 5.0 with the `Srp` plugin.

## Row purge

Firebird 4.0 and later support row purge (`rowPurge` of `planMaintenance` and
`applyMaintenance`) through `FirebirdRowPurgeSupport` and
`FirebirdMaintenanceSessionSupport`: `DELETE ... ROWS ?` on persistent tables,
without a key and without `skipLocked`. `lockTimeout` is the
`isc_tpb_lock_timeout` of the connection's transactions over the run, and
`statementTimeout` the JDBC query timeout. The run lock is kept in the JVM.
Firebird 3.0 is not supported: its `CURRENT_TIMESTAMP` has no time zone for the
clock check, and it has no statement timeout. `FirebirdRowPurgeTest` and
`Firebird40RowPurgeTest` passed on 5.0 and 4.0. See the
[row purge guide](../docs/gradle-plugin/row-purge.md).

## Staged row replacement

`targetPreparation: STAGED_REPLACE` and `INCREMENTAL` of a transfer job replace the rows of Firebird
4.0+ tables in one transaction. See the
[scope and limits](../docs/gradle-plugin/direct-transfer.md#firebird-staged-row-replacement).

On 2027-01-02 `FirebirdAtomicTableReplacementDockerTest` passed on 4.0 and 5.0: refused tables, a
rollback after a rejected row, a wait for a writer while readers go on, and `INCREMENTAL`.

## SCD2 snapshot

On Firebird 3.0+ `executeMigrationSnapshot` compares and changes the rows with set-based SQL through a
global temporary table. See [snapshot execution](../docs/migration/snapshot.md#type-2-snapshot-execution).

On 2027-01-02 `FirebirdSnapshotDockerTest` passed on 3.0, 4.0 and 5.0.

## Index maintenance

On Firebird 4.0+ `planMaintenance` and `applyMaintenance` rebuild sparse indexes with
`ALTER INDEX ... ACTIVE`, except unique indexes and those of foreign keys. See the
[scope and limits](../docs/gradle-plugin/index-maintenance.md#firebird).

On 2027-01-02 `FirebirdIndexMaintenanceDockerTest` passed on 4.0.2 and 5.0.0.

## Tests

Run with Java 25 and the repository Gradle Wrapper:

```powershell
.\gradlew.bat :sqlapp-core-firebird:test --tests '*FirebirdDataTypeMatrixTest' --console=plain
.\gradlew.bat :sqlapp-core-firebird:test --console=plain
```

The matrix checks native resolution, portable models, CREATE TABLE generation,
metadata recreation, precision boundaries, BLOB segments and bounded arrays.
The module tests do not require an external database. Live Firebird execution
was not run for this change. No tracked generated files were intentionally changed.

On 2026-11-01, all 39 matrix cases and all 282 module tests passed, with no
failures or skipped tests. External-database compatibility tests in
`sqlapp-core-dialect-test` were not executed.

References:
[Firebird 5 types](https://www.firebirdsql.org/file/documentation/chunk/en/refdocs/fblangref50/fblangref50-datatypes.html),
[floating-point types and version changes](https://www.firebirdsql.org/file/documentation/chunk/en/refdocs/fblangref50/fblangref50-datatypes-floattypes.html),
[fixed-point defaults](https://firebirdsql.net/file/documentation/html/en/firebirddocs/firebirdinternals/firebird-internals.html),
[Firebird 4 syntax](https://www.firebirdsql.org/file/documentation/chunk/en/refdocs/fblangref40/fblangref40-datatypes-syntax.html).
