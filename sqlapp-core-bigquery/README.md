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
- Partitioning (`PARTITION BY`, including expression extraction from `INFORMATION_SCHEMA.TABLES.ddl`), clustering (`CLUSTER BY`), and table/column/view `OPTIONS(description=...)`.
- `CREATE`/`ALTER`/`DROP` schema, `CREATE`/`CREATE TEMP`/`ALTER`/`DROP` table (including `RENAME TO` and PK/FK add/drop), `MERGE`, `CREATE`/`ALTER`/`DROP` view, `CREATE`/`DROP` materialized view, `CREATE` routine from `definition`, and GoogleSQL `GRANT`/`REVOKE` DCL on tables/views/external tables/schemas.
- GoogleSQL script splitting via `BigQuerySqlSplitter` (handles `#` / `--` / `/* */` comments, triple-quoted strings, and `BEGIN ... END` compound blocks).
- Bulk insert (`BigQueryBulkInsertProvider`, bounded multi-row `INSERT`), bulk upsert (`BigQueryBulkUpsertProvider`, staging table + `MERGE`), set-based SCD2 snapshots (`BigQuerySetBasedMigrationSnapshotProvider`), and atomic per-table replacement (`BigQueryTablePublicationProvider` using `CREATE TABLE ... LIKE` and `CREATE OR REPLACE TABLE ... CLONE`).
- Partition maintenance via `BigQueryPartitionInspector` (`INFORMATION_SCHEMA.PARTITIONS` batch read) and `BigQueryPartitionDdlFactory` (partition-pruned half-open `DELETE` for dropping expired date partitions).
- sqlapp Transform via `BigQueryMigrationModelExecutor` (`CREATE OR REPLACE VIEW`, `CREATE OR REPLACE TABLE ... AS`, and incremental `MERGE` with lineage tracking).
- Slow query reporting via `BigQuerySlowQueryReader` (`region-<location>.INFORMATION_SCHEMA.JOBS_BY_PROJECT`, requires `roles/bigquery.resourceViewer` or `bigquery.jobs.listAll`, fail-closed GoogleSQL literal masking, connected-region completed jobs only).

## Running tests

Offline unit tests:

```powershell
.\gradlew.bat :sqlapp-core-bigquery:test
```

Authorized live integration tests (creates and drops temporary tables and a view in the target dataset; compatible with BigQuery Sandbox):

```powershell
$env:SQLAPP_BIGQUERY_PROJECT = 'your-project-id'
$env:SQLAPP_BIGQUERY_DATASET = 'your_dataset'
.\gradlew.bat :sqlapp-core-bigquery:integrationTest -PbigqueryAllowDdl=true
```
