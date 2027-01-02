# sqlapp-core-bigquery

Google Cloud BigQuery (GoogleSQL) dialect for sqlapp.

## Usage

Add `dev.sqlapp:sqlapp-core-bigquery` together with the Google BigQuery JDBC driver (`com.google.cloud:google-cloud-bigquery-jdbc`).

```groovy
implementation 'dev.sqlapp:sqlapp-core-bigquery'
runtimeOnly 'com.google.cloud:google-cloud-bigquery-jdbc:1.13.1'
```

## Supported metadata and DDL

- Datasets (`Schema`), tables (`BASE TABLE`, `CLONE`, `SNAPSHOT`, `EXTERNAL`), columns, views, materialized views, functions, procedures and routine parameters (`INFORMATION_SCHEMA.PARAMETERS`) via dataset-scoped `INFORMATION_SCHEMA` queries (set-based per dataset, avoiding per-table N+1 queries).
- BigQuery GoogleSQL types: `INT64`, `FLOAT64`, `NUMERIC`, `BIGNUMERIC`, `BOOL`, `STRING`, `BYTES`, `DATE`, `TIME`, `DATETIME`, `TIMESTAMP`, `INTERVAL`, `JSON`, `GEOGRAPHY`, `ARRAY<...>`, `STRUCT<...>`.
- `PRIMARY KEY (...) NOT ENFORCED` and `FOREIGN KEY (...) REFERENCES ... NOT ENFORCED` constraints.
- Partitioning (`PARTITION BY`, including expression extraction from `INFORMATION_SCHEMA.TABLES.ddl`), clustering (`CLUSTER BY`), table options (kept as `bigquery.option.<name>`), column `rounding_mode`, view column lists, and descriptions of datasets, tables, columns and views.
- `CREATE`/`ALTER`/`DROP` schema, `CREATE`/`CREATE TEMP`/`ALTER`/`DROP` table (including `RENAME TO` and PK/FK add/drop), `MERGE`, `CREATE`/`ALTER`/`DROP` view, `CREATE`/`DROP` materialized view, `CREATE` routine from `definition`, and GoogleSQL `GRANT`/`REVOKE` DCL on tables/views/external tables/schemas.
- GoogleSQL script splitting via `BigQuerySqlSplitter` (handles `#` / `--` / `/* */` comments, triple-quoted strings, control statements such as `IF`, `LOOP` and `FOR`, and `BEGIN ... END` compound blocks).
- Bulk insert (`BigQueryBulkInsertProvider`, bounded multi-row `INSERT`), bulk upsert (`BigQueryBulkUpsertProvider`, staging table + `MERGE`), set-based SCD2 snapshots (`BigQuerySetBasedMigrationSnapshotProvider`), and atomic per-table replacement (`BigQueryTablePublicationProvider` using `CREATE TABLE ... LIKE` and `CREATE OR REPLACE TABLE ... CLONE`).
- Partition maintenance via `BigQueryPartitionInspector` (`INFORMATION_SCHEMA.PARTITIONS` batch read) and `BigQueryPartitionDdlFactory` (partition-pruned half-open `DELETE` for dropping expired date partitions).
- sqlapp Transform via `BigQueryMigrationModelExecutor` (`CREATE OR REPLACE VIEW`, `CREATE OR REPLACE TABLE ... AS`, and incremental `MERGE` with lineage tracking).
- Slow query reporting via `BigQuerySlowQueryReader` (`region-<location>.INFORMATION_SCHEMA.JOBS_BY_PROJECT`, requires `roles/bigquery.resourceViewer` or `bigquery.jobs.listAll`, fail-closed GoogleSQL literal masking, connected-region completed jobs only).

## Limits

- Bulk upsert needs `useTransaction=false`. SCD2 snapshots use temporary tables and a transaction, so the JDBC URL needs `EnableSession=1`.
- BigQuery cannot change partitioning, clustering or collation of an existing table, nor add a `NOT NULL` column; sqlapp reports these changes as unsupported. BigQuery also rejects renaming a table that has a primary key.
- External tables, snapshots and non-SQL routines are recreated from the DDL that BigQuery reports. It contains the name of the source project.
- Descriptions and `NOT NULL` of fields inside a `STRUCT` are not read. Dataset descriptions are read for the location of the connection only.
- Hourly partitions cannot be dropped.

## Running tests

Offline unit tests:

```powershell
.\gradlew.bat :sqlapp-core-bigquery:test
```

Authorized live integration tests (creates and drops its own objects in the target dataset; compatible with BigQuery Sandbox). The tests that insert or change rows run only with `SQLAPP_BIGQUERY_ALLOW_DML`, because the Sandbox has no DML:

```powershell
$env:SQLAPP_BIGQUERY_PROJECT = 'your-project-id'
$env:SQLAPP_BIGQUERY_DATASET = 'your_dataset'
$env:SQLAPP_BIGQUERY_ALLOW_DML = 'true' # optional
.\gradlew.bat :sqlapp-core-bigquery:integrationTest -PbigqueryAllowDdl=true
```
