# sqlapp-core-opengauss

openGauss dialect for sqlapp. It builds on `sqlapp-core-postgres` (the
`Postgres92` branch, because openGauss is a PostgreSQL 9.2.4 fork) and overrides
only the parts where openGauss differs.

## Verified scope

| openGauss | Image | Result |
|---|---|---|
| 5.0.0 | `opengauss/opengauss:5.0.0` | Disposable container, `openGauss50CompatibilityTest` |
| 6.0.0 | `enmotech/opengauss:6.0.0` | Disposable container, `openGauss60CompatibilityTest` |
| 7.0.0-RC3 | `opengauss/opengauss-server:7.0.0-RC3.B025` | Disposable container, `openGauss70CompatibilityTest` |

The openGauss project publishes no 6.0 image, so 6.0.0 is verified with the
image of Enmotech, an openGauss partner. Its default `postgres` database is
`PG` rather than `A`, and its MOT engine needs the `SYS_NICE` capability.

openGauss-lite, distributed deployments and products built on
openGauss (MogDB, GaussDB, Vastbase and others) have not been run. Releases
before 5.0 are rejected.

## Connection and resolution

Use the PostgreSQL JDBC driver that `sqlapp-core-postgres` already declares
(verified with `42.7.11`). Both that driver and the openGauss JDBC driver report
product `PostgreSQL` version `9.2.4`. For that one version, the resolver runs
`SELECT pg_catalog.version()`. When the banner starts with `(openGauss `, it
also runs `SHOW sql_compatibility` and selects the dialect for the database
mode. Every other PostgreSQL version resolves exactly as before, without these
queries.

| `sql_compatibility` | Dialect | Differences |
|---|---|---|
| `PG` | `OpenGauss` | PostgreSQL behavior |
| `C` (Teradata compatibility) | `OpenGauss` | PostgreSQL behavior: identifiers, the empty string, `\|\|`, division, `date` and casts behave as in `PG`. The metadata and Transform suites run in a `C` database on 5.0.0, 6.0.0 and 7.0.0-RC3 |
| `A` (default of `CREATE DATABASE`) | `OpenGaussA` | A `DATE` column is created as `pg_catalog.date`, because `date` means `timestamp(0)` there. The empty string is stored as NULL in character columns and `\|\|` ignores NULL, as in Oracle; data transfer and imports handle this through `emptyStringIsNull()` |
| `B`, `D` | — | Rejected with an error. `B` (MySQL compatibility through the `dolphin` extension) rejects `"name"` identifiers (`CREATE TABLE "MixedCase"` is a syntax error) and does not concatenate with `\|\|`, so the PostgreSQL SQL generator cannot work there. In a `D` (SQL Server compatibility, 7.0 only) database on 7.0.0-RC3, the next `BEGIN` after a Transform run that used savepoints fails with `ReleaseCurrentSubTransaction: unexpected state STARTED` and the server closes the connection |

A Schema model read from openGauss records the product name `openGauss`, the
openGauss release and the `opengauss.sqlCompatibility` dialect option, so SQL
generated later from Schema XML uses the same dialect without a connection.
Metadata readers still use the PostgreSQL 9.2 version that the server reports.

An explicit product name works offline. It takes the openGauss release, and
resolves a `PG` database unless the option says otherwise:

```java
Dialect pg = DialectResolver.getInstance().getDialect("openGauss", 7, 0, null);
Dialect oracleMode = DialectResolver.getInstance().getDialect("openGauss", 7, 0, null,
        Map.of("opengauss.sqlCompatibility", "A"));
```

On a connection the option is checked against the database: a mismatch is an
error rather than an override.

Server requirements for the PostgreSQL JDBC driver:

- It cannot use openGauss sha256 authentication, which openGauss 5.0 enables by
  default. Use md5 (`password_encryption_type=1` or `0`, an md5 line in
  `pg_hba.conf`, then reset the user's password).
- In the default extended-query mode it splits statements at `;`, which breaks
  Oracle-style procedure and package bodies. Add `preferQueryMode=simple` to
  the URL when sqlapp creates such routines.

The openGauss JDBC driver (`org.opengauss`) has not been verified. Bulk COPY
requires the `org.postgresql` driver.

## What is read and recreated

The shared PostgreSQL model is used, with these openGauss additions:

| Object | Behavior | Specifics key |
|---|---|---|
| Table storage | All `reloptions` (`orientation`, `compression`, `storage_type`, `fillfactor` and so on), written back as `WITH (...)` | `opengauss.storageOptions` |
| Partitioned table | The complete `PARTITION BY ...` clause from `pg_get_tabledef`: RANGE, LIST, HASH and INTERVAL, with subpartitions and `ENABLE ROW MOVEMENT` | `opengauss.partitionClause` |
| Index on a partitioned table | `GLOBAL`, or the `LOCAL(PARTITION ...)` clause; the hidden `tableoid` key of global indexes is not a column | `opengauss.indexPartitioning` |
| Materialized view | `CREATE INCREMENTAL MATERIALIZED VIEW` when `gs_matview.ivm` is set; the internal `mlog_`/`matviewmap_` tables are skipped | `opengauss.incremental` |
| Generated column | `GENERATED ALWAYS AS (...) STORED` (`pg_attrdef.adgencol`) | — |
| Procedure | Complete DDL as `definition` (without the gsql `/` terminator); `ROUTINE_KIND=PROCEDURE` | — |
| Types | `nvarchar2` length; unsigned `TINYINT` (0–255) as `UTINYINT` | — |
| Synonym | `CREATE OR REPLACE SYNONYM name FOR schema.object` from `pg_synonym`; a changed target is replaced in place | — |
| Package (`A` databases) | Specification and body, including the initialization block, rebuilt from `gs_package` as complete `CREATE OR REPLACE PACKAGE [BODY]` statements with `AUTHID DEFINER` or `CURRENT_USER`; the package's routines are not read as functions | — |
| Row-level security policy | `CREATE ROW LEVEL SECURITY POLICY ... AS PERMISSIVE/RESTRICTIVE FOR ... TO ... USING (...)` from `pg_rlspolicy`, created after the tables; whether a table enforces row-level security is its `enable_rowsecurity` and `force_rowsecurity` storage options | `postgres.schemaObjects.v1` |

`serial` columns are read as a `nextval` default plus the schema sequence, the
same representation as PostgreSQL 10 and later.

Not read: partition-level storage or tablespace beyond what the partition
clause contains. In Oracle-compatible (`A`) databases, Oracle type
names are read through their PostgreSQL storage types (`varchar2` as
`VARCHAR`, `number` as `NUMERIC`, `date` as `TIMESTAMP(0)`).

Packages need care in two places:

- openGauss rebuilds nothing for a package, so sqlapp reconstructs the
  statements from the source forms that `gs_package` keeps. A source in a form
  sqlapp does not recognize fails the read rather than producing a guess.
- Replacing a specification deletes its body. When a schema diff changes only
  the specification, sqlapp creates the body again after it. openGauss also
  rejects a package name that contains a space in `END name`, so such a
  package cannot be recreated.

As with procedures, create packages through the PostgreSQL driver with
`preferQueryMode=simple`.

## Bulk insert and upsert

- Insert uses PostgreSQL `COPY`.
- openGauss has no `ON CONFLICT`. Upsert copies the rows into a staging table,
  then runs `MERGE INTO ... ON (key columns)`. It does not use `ON DUPLICATE
  KEY UPDATE`, which reacts to any unique key. A conflict on a different unique
  key fails the statement rather than updating a row.
- `MERGE` does not have the concurrent-insert guarantee of `ON CONFLICT`: two
  sessions inserting the same new key can still fail with a unique violation.
  Retry the batch, or serialize writers for the same keys.
- Staged atomic table replacement rejects tables with row-level security,
  which openGauss records as the `enable_rowsecurity` storage option.
- openGauss runs `SERIALIZABLE` as `REPEATABLE READ`, a transaction-wide
  snapshot. Transfer verification and staged replacement therefore read at
  `REPEATABLE READ`.

## Generated keys and history snapshots

- After a data load, `serial` columns and schema sequences, including
  `LARGE SEQUENCE`, are restarted past the imported keys. openGauss has no
  `pg_sequence` catalog, so the state is read from the sequence itself
  (`last_value`, `is_called`, `increment_by`) and restarted with `setval`.
  A sequence without a schema is looked up on the search path.
- Set-based SCD2 history snapshots stage the source rows in a session
  temporary table. openGauss rejects `ON COMMIT DROP`, so the stage uses
  `ON COMMIT PRESERVE ROWS` and is dropped after the snapshot's own
  transaction. In a transaction owned by the caller it stays until the
  session ends.

## Transform models

sqlapp Transform runs on `PG`, Oracle-compatible (`A`) and `C` databases with the
PostgreSQL run model: one
Runner-owned transaction, a savepoint per model, a transaction-scoped advisory
lock per output and a `COMMENT ON` management marker (`sqlapp-opengauss-transform:1`).
`VIEW`, `TABLE` and `INCREMENTAL` models, and `TRUNCATE` (default) or `DELETE`
replacement, are supported. Where openGauss differs:

- Output locks are taken with `pg_try_advisory_xact_lock`, retried until
  `lockTimeout` (3 seconds by default) elapses; a run that waits longer for
  another run's output fails as a lock conflict. Only a system administrator
  may set `lockwait_timeout`, so the run sets it for the transaction only when
  its role may; it then also bounds waits for table locks, which otherwise
  follow the server setting.
- Aggregate `FILTER` clauses are not used, because openGauss 5.0 lacks them.
- Existing outputs are looked up by name in `pg_class`, because there is no
  `to_regclass`. Row-level security (the `enable_rowsecurity` option or a
  `pg_rlspolicy` policy), partitioned tables, inheritance, stored generated
  columns, triggers, rules and owned sequences make an output unsupported, as
  on PostgreSQL.
- The stage is a session temporary table that is dropped after each model;
  a rolled-back model drops it with the rest of its DDL.
- Incremental models merge with `MERGE INTO ... ON (primary key)`, because
  there is no `INSERT ... ON CONFLICT`. The output locks keep sqlapp runs
  apart; another program that inserts the same new key at the same time can
  still make the MERGE fail with a unique violation.
- The transaction evidence names `txid_current()`, but openGauss has no
  function that reports the outcome of a past transaction, so an unacknowledged
  commit cannot be looked up. A migration pipeline resumed after a lost
  acknowledgement therefore builds its models again rather than carrying the
  MODELS step over; check the outputs and their markers if the run is not
  resumed.
- Model queries run with the database's own semantics. In an `A` database an
  empty string is NULL, `date` is `timestamp(0)` and a cast to `varchar(n)`
  truncates; sqlapp's lossy-value checks compare lengths, so a declared column
  that is too short is still reported.

- Structural rebuilds (`rebuildStructure`) drop and create an output and its
  dependent managed views inside the run, as on PostgreSQL; a later failure
  rolls them back. Every openGauss table records the storage options
  `orientation=row` and `compression=no`, which a new table gets again, so the
  review reports only other options, such as `fillfactor`, as lost.
- Tree steps run between models in the same transaction. `REPLACE` deletes the
  written tables with `DELETE FROM ONLY` and refuses tables with row-level
  security (the `enable_rowsecurity` option), triggers, rules, inheritance
  children or foreign keys from tables the step does not write.

Both are verified on 5.0.0, 6.0.0 and 7.0.0-RC3, in `PG`, `A` and `C` databases.

## Tests

```shell
./gradlew :sqlapp-core-opengauss:test
./gradlew :sqlapp-core-dialect-test:openGaussCompatibilityTest
```

The module tests need no database. The compatibility tasks start disposable
containers, switch them to md5 authentication, create a test user and a
PostgreSQL-compatible database, and stop the container afterwards. See the
[integration guide](../sqlapp-core-dialect-test/README.md#opengauss-compatibility).
