# Data processing

[Documentation index](../README.md)

| Goal | Guide |
|---|---|
| Generate large test datasets from Excel rules | [Test-data generation](test-data-generation.md) |
| Generate names, addresses, email addresses and card numbers for a language and region | [Realistic test data](realistic-test-data.md) |
| Load rows before a database test and compare the tables after it | [Test data and expected data](database-tests.md) |
| Author or validate generator YAML and MVEL rules | [Generator YAML and MVEL reference](generator-reference.md) |
| Reproduce and validate generated datasets | [Generator validation and reproducibility](generator-reproducibility.md) |
| Convert Java and JDBC values | [Value converters](converters.md) |
| Handle SQL INTERVAL values across dialects | [Interval values](interval-values.md) |
| Read and write CSV, TSV and fixed-byte records | [Text file I/O](text-file-io.md) |
| Read and write local Apache Parquet files | [Parquet I/O](parquet.md) |
| Insert or upsert Schema table rows | [Bulk insert and upsert](bulk-insert.md) |
| Recover from bulk transaction and batch failures | [Bulk transaction recovery](bulk-transaction-recovery.md) |
| Execute JDBC SQL templates and batch updates | [JDBC SQL templates](jdbc-sql.md) |
| Query SQL into records with counts and streaming (experimental) | [sqlapp-jdbc SQL client](sqlapp-jdbc.md) |
| Compare `sqlapp-jdbc` with MyBatis (batching, parent/child trees, 2-way SQL) | [Why sqlapp-jdbc instead of MyBatis](sqlapp-jdbc-vs-mybatis.md) |
| Process related rows as a hierarchy | [JDBC tree data sessions](jdbc-tree-data-session.md) |
| Port hierarchical COBOL processing to Java | [COBOL migration example](jdbc-tree-data-cobol-migration-example.md) |
| Export or convert saved data files with Gradle | [Custom tasks](../gradle-plugin/custom-tasks-and-migrations.md) |
| Check the generated MERGE or upsert statement of each database | [MERGE SQL](merge-sql.md) |
| Generate MySQL MERGE (`ON DUPLICATE KEY UPDATE`) SQL | [MySQL MERGE](../../sqlapp-core-mysql/docs/merge.md) |
| Check MySQL TEXT type capacities | [MySQL TEXT types](../../sqlapp-core-mysql/docs/text-types.md) |
| Map MySQL DATETIME and TIMESTAMP precision | [MySQL TIMESTAMP](../../sqlapp-core-mysql/docs/timestamp.md) |
| Handle MySQL `TINYINT(1)` boolean and numeric semantics | [MySQL TINYINT](../../sqlapp-core-mysql/docs/tinyint.md) |

For resumable transfers, migration jobs, verification, repair, and snapshots,
see [data movement and migration](../migration/README.md).
Real-engine JDBC tree test evidence is in the
[verification guide](../development/jdbc-tree-data-real-db-verification.md).
