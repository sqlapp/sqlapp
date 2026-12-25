# sqlapp-core-opengauss

openGauss dialect for sqlapp. It builds on `sqlapp-core-postgres` (the
`Postgres92` branch, because openGauss is a PostgreSQL 9.2.4 fork) and overrides
only the parts where openGauss differs.

## Verified scope

| openGauss | Image | Result |
|---|---|---|
| 5.0.0 | `opengauss/opengauss:5.0.0` | Disposable container, `openGauss50CompatibilityTest` |
| 7.0.0-RC3 | `opengauss/opengauss-server:7.0.0-RC3.B025` | Disposable container, `openGauss70CompatibilityTest` |

openGauss 6.0, openGauss-lite, distributed deployments and products built on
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
| `A` (default of `CREATE DATABASE`) | `OpenGaussA` | A `DATE` column is created as `pg_catalog.date`, because `date` means `timestamp(0)` there. The empty string is stored as NULL in character columns and `\|\|` ignores NULL, as in Oracle; data transfer and imports handle this through `emptyStringIsNull()` |
| `B`, `C`, `D` | — | Rejected with an error. `B` (MySQL compatibility through the `dolphin` extension) rejects `"name"` identifiers (`CREATE TABLE "MixedCase"` is a syntax error) and does not concatenate with `\|\|`, so the PostgreSQL SQL generator cannot work there. `C` and `D` behaved like `PG` in a short probe on 7.0.0-RC3 but have not run the test suite |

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

`serial` columns are read as a `nextval` default plus the schema sequence, the
same representation as PostgreSQL 10 and later.

Not read: packages (routines with `propackageid <> 0`), synonyms, row-level
security policies and partition-level storage or tablespace beyond what the
partition clause contains. In Oracle-compatible (`A`) databases, Oracle type
names are read through their PostgreSQL storage types (`varchar2` as
`VARCHAR`, `number` as `NUMERIC`, `date` as `TIMESTAMP(0)`).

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

No Transform or migration-model provider and no generated-key sequence counter
is provided for openGauss.

## Tests

```shell
./gradlew :sqlapp-core-opengauss:test
./gradlew :sqlapp-core-dialect-test:openGaussCompatibilityTest
```

The module tests need no database. The compatibility tasks start disposable
containers, switch them to md5 authentication, create a test user and a
PostgreSQL-compatible database, and stop the container afterwards. See the
[integration guide](../sqlapp-core-dialect-test/README.md#opengauss-compatibility).
