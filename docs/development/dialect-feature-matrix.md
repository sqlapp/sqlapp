# Dialect feature matrix

[Development index](README.md) · [Compatibility matrix](../compatibility.md)

This page lists which features each dialect module implements, with PostgreSQL as the baseline. It answers “is there code for it?”. Supported server versions and real-engine test evidence stay in the [compatibility matrix](../compatibility.md); a `○` here does not mean that the feature was tested on a real server.

## How to read the tables

| Mark | Meaning |
|---|---|
| `○` | Implemented. For schema objects: metadata reading and DDL generation (`GRANT` for privileges). |
| `△` | Partly implemented; see the note below the table. |
| `R` | Metadata reading only; no DDL generation. |
| `G` | SQL generation only; no metadata reading. |
| `☐` | Not developed. The database has the feature or an equivalent, or nothing in the product prevents it. |
| `×` | Cannot be supported: the database does not have the feature. |
| `—` | Not needed; see the note below the table. |
| `?` | Not clear whether the database has the feature, or whether inherited code works on it. |

The implemented marks were taken on 2026-12-26 from the compiled working tree: the newest dialect class of each module was loaded and its catalog readers, SQL factory registry, maintenance factories and service providers were listed, without a database connection. Factories that always throw were not counted. The partition definition column and the cells explained in the notes were set by hand from the sources and module READMEs. The choice between `☐` and `×` is a judgment from product knowledge and has not been checked against each vendor manual, so check the manual before planning work on a cell.

The working tree contained uncommitted work, which is counted: openGauss synonyms, Transform, SCD2 snapshot and key counter; OceanBase partition maintenance and row purge; and the slow query report. Older server versions can support less than the newest dialect class.

## Summary

Number of features by mark, without the table of objects that PostgreSQL does not have. `×` includes `—`. Because the features are chosen from the PostgreSQL side, the numbers do not measure the quality of a dialect.

| Dialect | ○ | △ / R / G | ☐ | × | ? |
|---|--:|--:|--:|--:|--:|
| **PostgreSQL** | 41 | 7 | 1 | 1 | 0 |
| Aurora PostgreSQL | 40 | 7 | 2 | 1 | 0 |
| AlloyDB | 40 | 7 | 2 | 1 | 0 |
| EDB EPAS | 40 | 7 | 2 | 1 | 0 |
| YugabyteDB | 37 | 6 | 3 | 3 | 1 |
| CockroachDB | 22 | 0 | 19 | 6 | 3 |
| openGauss | 32 | 7 | 10 | 0 | 1 |
| Oracle | 31 | 7 | 6 | 6 | 0 |
| SQL Server | 32 | 9 | 4 | 5 | 0 |
| Db2 LUW | 34 | 1 | 7 | 8 | 0 |
| Db2 for z/OS | 20 | 0 | 24 | 6 | 0 |
| Db2 for i | 20 | 0 | 20 | 10 | 0 |
| MySQL | 33 | 1 | 4 | 12 | 0 |
| Aurora MySQL | 22 | 6 | 11 | 11 | 0 |
| MariaDB | 29 | 5 | 5 | 11 | 0 |
| TiDB | 19 | 5 | 11 | 15 | 0 |
| OceanBase (MySQL) | 25 | 6 | 9 | 10 | 0 |
| SAP HANA | 31 | 0 | 7 | 12 | 0 |
| Informix | 33 | 1 | 7 | 8 | 1 |
| SAP ASE | 19 | 5 | 19 | 7 | 0 |
| Firebird | 26 | 1 | 8 | 15 | 0 |
| HiRDB | 16 | 3 | 16 | 12 | 3 |
| Vertica | 20 | 5 | 9 | 16 | 0 |
| ClickHouse | 13 | 0 | 12 | 24 | 1 |
| Databricks | 14 | 0 | 16 | 19 | 1 |
| Dr.Sum | 4 | 0 | 7 | 19 | 20 |
| Cloud Spanner | 15 | 0 | 8 | 25 | 2 |
| Phoenix | 9 | 2 | 6 | 33 | 0 |
| H2 | 21 | 3 | 6 | 20 | 0 |
| HSQLDB | 29 | 1 | 3 | 16 | 1 |
| SQLite | 17 | 0 | 5 | 28 | 0 |
| DuckDB | 20 | 0 | 6 | 24 | 0 |
| Access (MDB) | 5 | 1 | 7 | 36 | 1 |

## Tables and constraints

| Dialect | Table | ALTER from diff | Index | PK / UNIQUE | Foreign key | CHECK | EXCLUDE | Partition definition | Temporary table |
|---|:-:|:-:|:-:|:-:|:-:|:-:|:-:|:-:|:-:|
| **PostgreSQL** | ○ | ○ | ○ | ○ | ○ | ○ | ○ | ○ | ○ |
| Aurora PostgreSQL | ○ | ○ | ○ | ○ | ○ | ○ | ○ | ○ | ○ |
| AlloyDB | ○ | ○ | ○ | ○ | ○ | ○ | ○ | ○ | ○ |
| EDB EPAS | ○ | ○ | ○ | ○ | ○ | ○ | ○ | ○ | ○ |
| YugabyteDB | ○ | ○ | ○ | ○ | ○ | ○ | × | ○ | ○ |
| CockroachDB | ○ | ○ | ○ | ○ | ○ | ○ | × | ☐ | ○ |
| openGauss | ○ | ○ | ○ | ○ | ○ | ○ | ? | ○ | ○ |
| Oracle | ○ | ○ | ○ | ○ | ○ | ○ | × | ○ | ○ |
| SQL Server | ○ | ○ | ○ | ○ | ○ | ○ | × | ○ | ○ |
| Db2 LUW | ○ | ○ | ○ | ○ | ○ | ○ | × | ○ | ○ |
| Db2 for z/OS | ○ | ○ | ○ | ○ | ○ | ○ | × | ○ | ☐ |
| Db2 for i | ○ | ○ | ○ | ○ | ○ | ○ | × | ○ | ☐ |
| MySQL | ○ | ○ | ○ | ○ | ○ | ○ | × | ○ | ○ |
| Aurora MySQL | ○ | ○ | ○ | ○ | ○ | ○ | × | ○ | ○ |
| MariaDB | ○ | ○ | ○ | ○ | ○ | ○ | × | ○ | ○ |
| TiDB | ○ | ○ | ○ | ○ | ○ | ○ | × | ○ | ○ |
| OceanBase (MySQL) | ○ | ○ | ○ | ○ | ○ | ○ | × | ○ | ○ |
| SAP HANA | ○ | ○ | ○ | ○ | ○ | ○ | × | ○ | ○ |
| Informix | ○ | ○ | ○ | ○ | ○ | ○ | × | ○ | ○ |
| SAP ASE | ○ | ○ | ○ | ○ | ○ | ○ | × | ☐ | ○ |
| Firebird | ○ | ○ | ○ | ○ | ○ | ○ | × | × | ○ |
| HiRDB | ○ | ○ | ○ | △ | ○ | ○ | × | ○ | ○ |
| Vertica | ○ | ○ | ○ | ○ | ○ | ○ | × | ○ | ○ |
| ClickHouse | ○ | ○ | ○ | × | × | ○ | × | ○ | ○ |
| Databricks | ○ | ○ | × | ○ | ○ | ○ | × | ○ | ? |
| Dr.Sum | ○ | ☐ | ○ | ○ | × | × | × | ? | ? |
| Cloud Spanner | ○ | ○ | ○ | ○ | ○ | ○ | × | × | × |
| Phoenix | ○ | ○ | ○ | ○ | × | × | × | × | × |
| H2 | ○ | ○ | ○ | ○ | ○ | ○ | × | × | ○ |
| HSQLDB | ○ | ○ | ○ | ○ | ○ | ○ | × | × | ○ |
| SQLite | ○ | ○ | ○ | ○ | ○ | ○ | × | × | ○ |
| DuckDB | ○ | ○ | ○ | ○ | ○ | ○ | × | × | ○ |
| Access (MDB) | ○ | ○ | ○ | ○ | ○ | ? | × | × | × |

HiRDB is `△` for PK / UNIQUE because it has no general `UNIQUE` table constraint; the dialect supports primary keys, unique indexes and cluster keys. Dr.Sum translates keys to `NOT NULL UNIQUE` or `COMPOUND KEY`. ClickHouse has no enforced primary key; its sorting key is modeled separately. HiRDB CHECK and foreign keys, and SQLite foreign keys, are generated only inside `CREATE TABLE`. YugabyteDB inherits the PostgreSQL `EXCLUDE` code, but the product rejects the constraint.

## Views, routines and types

| Dialect | View | Materialized view | Function | Procedure | Trigger | Sequence | Domain | User-defined type | Rule | Operator / class |
|---|:-:|:-:|:-:|:-:|:-:|:-:|:-:|:-:|:-:|:-:|
| **PostgreSQL** | ○ | ○ | ○ | ○ | ○ | ○ | ○ | ○ | R | ○ |
| Aurora PostgreSQL | ○ | ○ | ○ | ○ | ○ | ○ | ○ | ○ | R | ○ |
| AlloyDB | ○ | ○ | ○ | ○ | ○ | ○ | ○ | ○ | R | ○ |
| EDB EPAS | ○ | ○ | ○ | ○ | ○ | ○ | ○ | ○ | R | ○ |
| YugabyteDB | ○ | ○ | ○ | ○ | ○ | ○ | ○ | ○ | R | ○ |
| CockroachDB | ○ | ○ | ○ | ☐ | ☐ | ○ | × | ○ | × | × |
| openGauss | ○ | ○ | ○ | ○ | ○ | ○ | ○ | ○ | R | ○ |
| Oracle | ○ | ○ | ○ | ○ | ○ | ○ | ○ | ○ | × | R |
| SQL Server | ○ | × | ○ | ○ | ○ | ○ | R | R | R | × |
| Db2 LUW | ○ | ○ | ○ | ○ | ○ | ○ | ○ | ○ | × | × |
| Db2 for z/OS | ○ | ○ | ○ | ○ | ○ | ○ | ○ | × | × | × |
| Db2 for i | ○ | ○ | ○ | ○ | ○ | ○ | ○ | × | × | × |
| MySQL | ○ | × | ○ | ○ | ○ | × | × | × | × | × |
| Aurora MySQL | ○ | × | ○ | ○ | ○ | × | × | × | × | × |
| MariaDB | ○ | × | ○ | ○ | ○ | ○ | × | × | × | × |
| TiDB | ○ | × | × | × | × | ○ | × | × | × | × |
| OceanBase (MySQL) | ○ | ☐ | ○ | ○ | ○ | ○ | × | × | × | × |
| SAP HANA | ○ | × | ○ | ○ | ○ | ○ | × | ○ | × | × |
| Informix | ○ | × | ○ | ○ | ○ | ○ | × | ○ | × | × |
| SAP ASE | ○ | ☐ | ○ | ○ | ○ | × | R | × | ☐ | × |
| Firebird | ○ | × | ○ | ○ | ○ | ○ | ○ | × | × | × |
| HiRDB | ○ | × | ○ | ○ | ○ | ○ | × | ○ | × | × |
| Vertica | ○ | × | ○ | ○ | × | ○ | × | × | × | × |
| ClickHouse | ○ | ○ | ○ | × | × | × | × | × | × | × |
| Databricks | ○ | ○ | ○ | ☐ | × | × | × | × | × | × |
| Dr.Sum | ○ | × | ? | ? | × | × | × | × | × | × |
| Cloud Spanner | ○ | × | ? | × | × | ○ | × | × | × | × |
| Phoenix | ○ | × | R | × | × | ○ | × | × | × | × |
| H2 | ○ | × | ○ | × | ○ | ○ | ○ | × | × | × |
| HSQLDB | ○ | × | ○ | ○ | ○ | ○ | ○ | ○ | × | × |
| SQLite | ○ | × | × | × | ○ | × | × | × | × | × |
| DuckDB | ○ | × | ○ | × | × | ○ | ○ | ☐ | × | × |
| Access (MDB) | R | × | × | × | × | × | × | × | × | × |

PostgreSQL procedures are read and generated through the `Function` model (`ROUTINE_KIND=PROCEDURE`). PostgreSQL rules are read and dropped, but no `CREATE RULE` factory is registered. DuckDB `CREATE TYPE` enums and Firebird, Db2 for z/OS and Db2 for i distinct types are modeled as domains. Phoenix and Access values from the generic JDBC readers (`Jdbc*Reader`) are not counted, except Phoenix functions. The CockroachDB registry inherits the PostgreSQL trigger and domain factories, but the dialect does not read those objects, so they are not counted.

## Objects PostgreSQL does not have

| Dialect | Package | Synonym / alias | Event / job | DB link | Column mask | Projection |
|---|:-:|:-:|:-:|:-:|:-:|:-:|
| **PostgreSQL** | × | × | × | ※1 | × | × |
| Aurora PostgreSQL | × | × | × | ※1 | × | × |
| AlloyDB | × | × | × | ※1 | × | × |
| EDB EPAS | ○ | ○ | ? | ○ | ☐ | × |
| YugabyteDB | × | × | × | ※1 | × | × |
| CockroachDB | × | × | × | × | × | × |
| openGauss | ☐ | ○ | × | ※1 | ? | × |
| Oracle | ○ | ○ | ○ | R | ☐ | × |
| SQL Server | × | R | × | R | ☐ | × |
| Db2 LUW | ○ | ○ | × | ※2 | ○ | × |
| Db2 for z/OS | × | ○ | × | × | ○ | × |
| Db2 for i | × | ○ | × | × | ○ | × |
| MySQL | × | × | ○ | × | × | × |
| Aurora MySQL | × | × | ○ | × | × | × |
| MariaDB | ☐ | × | ○ | × | × | × |
| TiDB | × | × | × | × | × | × |
| OceanBase (MySQL) | × | × | ○ | × | × | × |
| SAP HANA | × | ○ | ☐ | ☐ | ☐ | × |
| Informix | ? | ○ | × | ? | × | × |
| SAP ASE | × | × | × | R | × | × |
| Firebird | ○ | × | × | × | × | × |
| HiRDB | × | ? | × | ? | × | × |
| Vertica | × | × | R | × | ? | ○ |
| ClickHouse | × | × | × | × | ? | ○ |
| Databricks | × | × | × | × | ☐ | × |
| Dr.Sum | × | × | × | × | × | × |
| Cloud Spanner | × | ○ | × | × | × | × |
| Phoenix | × | × | × | × | × | × |
| H2 | × | ○ | × | R | × | × |
| HSQLDB | × | ○ | × | × | × | × |
| SQLite | × | × | × | × | × | × |
| DuckDB | × | × | × | ? | × | × |
| Access (MDB) | × | × | × | × | × | × |

`※1`: foreign servers, user mappings and foreign tables (FDW) are handled as [PostgreSQL schema objects](postgresql-schema-objects.md) instead of the `DbLink` model. `※2`: Db2 LUW federation has its own typed readers instead of the `DbLink` model. SQL Server and SAP ASE linked servers are read as public database links, and H2 linked tables as table links.

## Security, tablespaces and settings

| Dialect | Role | Role membership | User | Object privilege | Column privilege | Routine privilege | Tablespace | Server settings |
|---|:-:|:-:|:-:|:-:|:-:|:-:|:-:|:-:|
| **PostgreSQL** | R | R | R | R | R | ○ | R | ○ |
| Aurora PostgreSQL | R | R | R | R | R | ○ | R | ○ |
| AlloyDB | R | R | R | R | R | ○ | R | ○ |
| EDB EPAS | R | R | R | R | R | ○ | R | ○ |
| YugabyteDB | R | R | R | R | R | ○ | ○ | ○ |
| CockroachDB | ☐ | ☐ | ☐ | ☐ | ☐ | ☐ | × | ☐ |
| openGauss | R | R | R | R | R | ○ | R | ○ |
| Oracle | R | R | R | R | R | ☐ | R | ○ |
| SQL Server | R | R | R | R | R | ☐ | R | ○ |
| Db2 LUW | ○ | ○ | × | ○ | ○ | ○ | R | ☐ |
| Db2 for z/OS | ☐ | ☐ | × | ○ | ○ | ○ | ☐ | ☐ |
| Db2 for i | × | × | × | ○ | ○ | ○ | × | ☐ |
| MySQL | ○ | ○ | R | ○ | ○ | ○ | ☐ | ○ |
| Aurora MySQL | R | R | R | R | R | G | ☐ | ○ |
| MariaDB | R | ☐ | R | R | R | G | × | ○ |
| TiDB | R | R | R | R | R | × | × | ○ |
| OceanBase (MySQL) | R | R | R | R | R | G | × | ○ |
| SAP HANA | ○ | ○ | ○ | ○ | ○ | ○ | × | ○ |
| Informix | ○ | ○ | ○ | ○ | ○ | ○ | R | ○ |
| SAP ASE | R | R | R | ☐ | ☐ | ☐ | R | ○ |
| Firebird | ○ | ○ | ☐ | ○ | ○ | ○ | R | ○ |
| HiRDB | × | × | ○ | ○ | ? | ☐ | R | ☐ |
| Vertica | R | R | R | R | ☐ | ☐ | R | ○ |
| ClickHouse | ☐ | ☐ | ☐ | ☐ | ☐ | × | × | ☐ |
| Databricks | × | × | × | ☐ | ☐ | ☐ | × | ☐ |
| Dr.Sum | × | ? | ? | ☐ | × | ? | × | ? |
| Cloud Spanner | ○ | ○ | × | ○ | ○ | ? | × | × |
| Phoenix | × | × | × | R | × | × | × | × |
| H2 | R | ☐ | R | R | × | × | × | ○ |
| HSQLDB | ○ | ○ | R | ○ | ○ | ○ | × | ○ |
| SQLite | × | × | × | × | × | × | × | ☐ |
| DuckDB | × | × | × | × | × | × | × | ☐ |
| Access (MDB) | × | × | × | × | × | × | × | × |

Object privileges are read on PostgreSQL, but only routine privileges have `GRANT` / `REVOKE` generation. `G` for Aurora MySQL, MariaDB and OceanBase routine privileges means that the inherited MySQL generator exists without a reader.

## Data transfer and Transform

| Dialect | Native bulk insert | Bulk upsert | MERGE / upsert SQL | Sequence block fetch | Key counter restart | Atomic table replace | SCD2 snapshot | Transform |
|---|:-:|:-:|:-:|:-:|:-:|:-:|:-:|:-:|
| **PostgreSQL** | ○ | ○ | ○ | ○ | ○ | ○ | ○ | ○ |
| Aurora PostgreSQL | ○ | ○ | ○ | ○ | ○ | ○ | ○ | ○ |
| AlloyDB | ○ | ○ | ○ | ○ | ○ | ○ | ○ | ○ |
| EDB EPAS | ○ | ○ | ○ | ○ | ○ | ○ | ○ | ○ |
| YugabyteDB | ○ | ○ | ○ | ○ | ○ | ○ | ☐ | ○ |
| CockroachDB | ○ | ○ | ○ | ○ | ○ | ○ | ☐ | ○ |
| openGauss | ○ | ○ | ☐ | ○ | ○ | ○ | ○ | ○ |
| Oracle | ○ | ○ | ○ | ○ | ○ | ☐ | ○ | ○ |
| SQL Server | ○ | ○ | ○ | ○ | ○ | ☐ | ○ | ○ |
| Db2 LUW | ○ | ○ | ○ | ○ | ○ | ☐ | ○ | ○ |
| Db2 for z/OS | ☐ | ☐ | ○ | ○ | ☐ | ☐ | ☐ | ☐ |
| Db2 for i | ☐ | ☐ | ○ | ○ | ☐ | ☐ | ☐ | ☐ |
| MySQL | ○ | ○ | ○ | × | ○ | ☐ | ○ | ○ |
| Aurora MySQL | ○ | ○ | ○ | × | ○ | ☐ | ○ | ○ |
| MariaDB | ○ | ○ | ○ | ☐ | ○ | ☐ | ○ | ○ |
| TiDB | ○ | ○ | ○ | ☐ | ○ | ☐ | ○ | ☐ |
| OceanBase (MySQL) | ☐ | ○ | ○ | ☐ | ○ | ☐ | ○ | ○ |
| SAP HANA | ○ | ○ | ○ | ○ | ☐ | ☐ | ○ | ○ |
| Informix | ○ | ○ | ○ | ○ | ☐ | ○ | ○ | ○ |
| SAP ASE | ○ | ○ | ○ | × | ☐ | ☐ | ○ | ○ |
| Firebird | ○ | ○ | ○ | ☐ | ☐ | ☐ | ☐ | ○ |
| HiRDB | ☐ | ☐ | × | ☐ | × | ☐ | ☐ | △ |
| Vertica | ○ | ○ | ○ | ○ | ☐ | ☐ | ○ | ○ |
| ClickHouse | ○ | × | × | × | × | ※3 | ☐ | ○ |
| Databricks | ○ | ○ | ○ | × | ☐ | × | ☐ | ○ |
| Dr.Sum | ☐ | ? | × | × | × | ☐ | ☐ | ☐ |
| Cloud Spanner | ☐ | ☐ | ○ | ○ | ☐ | ☐ | ☐ | ○ |
| Phoenix | ☐ | ○ | ○ | ○ | × | × | ☐ | ☐ |
| H2 | ☐ | ☐ | ○ | ○ | ○ | ☐ | ○ | ○ |
| HSQLDB | ○ | ○ | ○ | ○ | ○ | ○ | ○ | ○ |
| SQLite | ○ | ○ | ○ | × | ○ | ☐ | ○ | ○ |
| DuckDB | ○ | ○ | ○ | ○ | ☐ | ○ | ○ | ○ |
| Access (MDB) | ☐ | × | × | × | ☐ | ☐ | ☐ | ☐ |

`※3`: ClickHouse replaces one table at a time through `TablePublicationProvider`. A dialect without a native bulk insert provider can still use JDBC batches. openGauss bulk upsert uses `MERGE`, but the single-statement `SqlType.MERGE` factory is not enabled. SQLite upsert needs 3.24 or later. HiRDB Transform supports `TABLE` only. The Transform details are in [Transform dialect support status](transform-dialect-status.md).

## Partition, row, index and query maintenance

| Dialect | Create partitions | Move default rows | Detach | Archive detached | Drop detached table | Drop / move directly | Row purge | Index maintenance | Slow query report |
|---|:-:|:-:|:-:|:-:|:-:|:-:|:-:|:-:|:-:|
| **PostgreSQL** | ○ | ○ | ○ | ○ | ○ | — | ○ | ☐ | ○ |
| Aurora PostgreSQL | ○ | ○ | ○ | ○ | ○ | — | ○ | ☐ | ☐ |
| AlloyDB | ○ | ○ | ○ | ○ | ○ | — | ○ | ☐ | ☐ |
| EDB EPAS | ○ | ○ | ○ | ○ | ○ | — | ○ | ☐ | ☐ |
| YugabyteDB | ○ | ○ | ○ | ○ | ○ | — | ☐ | × | ☐ |
| CockroachDB | ☐ | ☐ | ☐ | ☐ | ☐ | ☐ | ☐ | × | ☐ |
| openGauss | ☐ | ☐ | ☐ | ☐ | ☐ | ☐ | ☐ | ☐ | ☐ |
| Oracle | ○ | ○ | ○ | × | ○ | — | ○ | ☐ | ☐ |
| SQL Server | ○ | ○ | ○ | ○ | ○ | — | ○ | ○ | ○ |
| Db2 LUW | ○ | × | ○ | × | ○ | — | ○ | ☐ | ☐ |
| Db2 for z/OS | ☐ | ☐ | ☐ | ☐ | ☐ | ☐ | ☐ | ☐ | ☐ |
| Db2 for i | ☐ | ☐ | ☐ | ☐ | ☐ | ☐ | ☐ | ☐ | ☐ |
| MySQL | ○ | ○ | ○ | ○ | ○ | — | ○ | ☐ | ☐ |
| Aurora MySQL | ☐ | ☐ | ☐ | ☐ | ☐ | ☐ | ☐ | ☐ | ☐ |
| MariaDB | ○ | ○ | ○ | ○ | ○ | — | ○ | ☐ | ☐ |
| TiDB | ☐ | ☐ | ☐ | ☐ | ☐ | ☐ | ☐ | × | ☐ |
| OceanBase (MySQL) | ○ | ☐ | ☐ | ☐ | ☐ | ○ | ○ | × | ☐ |
| SAP HANA | ○ | ○ | × | × | × | ☐ | ○ | ☐ | ☐ |
| Informix | ○ | ○ | ○ | × | ○ | — | ☐ | ☐ | ☐ |
| SAP ASE | ☐ | ☐ | ☐ | ☐ | ☐ | ☐ | ☐ | ☐ | ☐ |
| Firebird | × | × | × | × | × | × | ☐ | ☐ | ☐ |
| HiRDB | ☐ | ☐ | ☐ | ☐ | ☐ | ☐ | ☐ | ☐ | ? |
| Vertica | × | × | × | × | × | ○ | ☐ | × | ☐ |
| ClickHouse | × | × | ☐ | ☐ | ☐ | ○ | ☐ | × | ☐ |
| Databricks | ☐ | ☐ | ☐ | ☐ | ☐ | ☐ | ☐ | × | ☐ |
| Dr.Sum | ? | ? | ? | ? | ? | ? | ☐ | ? | ? |
| Cloud Spanner | × | × | × | × | × | × | ☐ | × | ☐ |
| Phoenix | × | × | × | × | × | × | ☐ | × | ☐ |
| H2 | × | × | × | × | × | × | ○ | ☐ | ☐ |
| HSQLDB | × | × | × | × | × | × | ☐ | ☐ | × |
| SQLite | × | × | × | × | × | × | ☐ | ☐ | × |
| DuckDB | × | × | × | × | × | × | ☐ | ☐ | × |
| Access (MDB) | × | × | × | × | × | × | ☐ | ☐ | × |

`—`: not needed, because the dialect detaches a partition first and then drops the table. PostgreSQL and its derived dialects except YugabyteDB also offer `DETACH ... CONCURRENTLY`. ClickHouse and Vertica create partitions on insert. Aurora MySQL and TiDB turn the inherited MySQL maintenance off on purpose. OceanBase supports creating and directly dropping partitions only.

## SQL operations and transactions

| Dialect | Transactional DDL | LOCK TABLE | Analyze statistics | Vacuum / optimize | Validate constraint | COPY stream |
|---|:-:|:-:|:-:|:-:|:-:|:-:|
| **PostgreSQL** | ○ | ○ | ○ | ○ | ○ | ○ |
| Aurora PostgreSQL | ○ | ○ | ○ | ○ | ○ | ○ |
| AlloyDB | ○ | ○ | ○ | ○ | ○ | ○ |
| EDB EPAS | ○ | ○ | ○ | ○ | ○ | ○ |
| YugabyteDB | ○ | ○ | ○ | ? | ○ | ○ |
| CockroachDB | ○ | ? | ? | ? | ○ | ○ |
| openGauss | ○ | ○ | ○ | ○ | ○ | ○ |
| Oracle | × | ○ | ☐ | ☐ | ○ | × |
| SQL Server | ○ | ○ | ☐ | ☐ | ○ | × |
| Db2 LUW | ○ | ○ | ☐ | ☐ | ☐ | × |
| Db2 for z/OS | ○ | ☐ | ☐ | ☐ | ☐ | × |
| Db2 for i | ○ | ☐ | ☐ | ☐ | × | × |
| MySQL | × | ○ | ○ | ○ | × | × |
| Aurora MySQL | × | ○ | ○ | ○ | × | × |
| MariaDB | × | ○ | ○ | ○ | × | × |
| TiDB | × | ○ | ○ | ○ | × | × |
| OceanBase (MySQL) | × | ○ | ○ | ○ | × | × |
| SAP HANA | × | ○ | ☐ | ☐ | × | × |
| Informix | ○ | ☐ | ☐ | ☐ | ? | × |
| SAP ASE | ○ | ○ | ☐ | ☐ | × | × |
| Firebird | ○ | ○ | ○ | × | × | × |
| HiRDB | × | ○ | ☐ | ? | × | × |
| Vertica | × | ☐ | ☐ | ☐ | × | × |
| ClickHouse | × | × | × | ○ | × | × |
| Databricks | × | × | ○ | ☐ | × | × |
| Dr.Sum | × | ? | ? | ? | × | × |
| Cloud Spanner | × | × | ☐ | × | × | × |
| Phoenix | × | × | ☐ | × | × | × |
| H2 | × | ○ | ○ | × | × | × |
| HSQLDB | × | ○ | ? | ☐ | × | × |
| SQLite | ○ | × | ○ | ☐ | × | × |
| DuckDB | ○ | × | ○ | ☐ | × | × |
| Access (MDB) | × | × | × | × | × | × |

“Transactional DDL” is `isDdlRollbackable()`; here `×` means that the dialect treats DDL as not rollbackable. PostgreSQL `ANALYZE` and `VACUUM` options are generated by `PostgresMaintenanceBuilder`. For CockroachDB and YugabyteDB, `?` marks PostgreSQL SQL that is inherited but not confirmed on the product.

## PostgreSQL-only features

These have no shared Schema model or SPI, so they are not compared with other dialects. Dialects that extend the PostgreSQL classes can inherit them, but only PostgreSQL itself is covered here.

| Feature | Entry point |
|---|---|
| Extensions, FDW, foreign tables | `PostgresSchemaObject` |
| Row-level security policies | `PostgresSchemaObject` |
| Collations, extended statistics | `PostgresSchemaObject` |
| Publications, subscriptions | `PostgresSchemaObject` |
| Predefined roles | `PostgresPredefinedRoleBuilder` |
| EXPLAIN options | `PostgresExplainBuilder` |
| `JSON_TABLE` and SQL/JSON functions | `PostgresJsonTableBuilder`, `PostgresSqlJsonBuilder` |
| Monitoring, buffer cache, amcheck | `PostgresMonitoringBuilder`, `PostgresBufferCacheBuilder`, `PostgresAmcheckBuilder` |
| pgcrypto, UUID, dblink | `PostgresPgcryptoBuilder`, `PostgresUuidBuilder`, `PostgresDblinkServerBuilder` |

## Gaps on PostgreSQL itself

- `CREATE RULE` generation from the shared `Rule` model.
- `GRANT` / `REVOKE` for object and column privileges, and DDL for roles, role membership, users and tablespaces.
- Index maintenance (`createIndexMaintenanceSupport()`), which only SQL Server implements.
