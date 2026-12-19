# Partition maintenance: MariaDB

Status: implemented (2026-12-19). Verified in Docker on MariaDB 10.5.29,
11.4.12 and 11.8.8 (`MariadbPartitionMaintenanceDockerTest`, 14 cases).
Builds on [partition-mysql.md](partition-mysql.md) and the
[partition maintenance guide](../gradle-plugin/partition-maintenance.md).

## Differences from MySQL 8.0

MariaDB shares the same `RANGE` and `RANGE COLUMNS` partition key forms as
MySQL (`MySqlPartitionKeys`), upper-bound-only (`VALUES LESS THAN`) semantics,
`GET_LOCK` run locks and `UTC_TIMESTAMP(6)` clock, with the following verified
differences:

| Area | MySQL 8.0+ | MariaDB (10.5 / 11.4 / 11.8) |
|---|---|---|
| `ADD PARTITION` / `REORGANIZE PARTITION` | `ALTER TABLE ... ALGORITHM=INPLACE, LOCK=NONE, ADD PARTITION` / `LOCK=SHARED, REORGANIZE PARTITION` | MariaDB rejects `ALGORITHM=` / `LOCK=` before partition clauses (error 1064). Uses `ALTER TABLE ... ADD PARTITION` and `ALTER TABLE ... REORGANIZE PARTITION`. |
| `DETACH` | 6-step `CREATE TABLE LIKE` + `REMOVE PARTITIONING` + `LOCK TABLES` + `EXCHANGE PARTITION` + `DROP PARTITION` + `UNLOCK TABLES` with `FINALIZE` | **10.7+ (`Mariadb10_70`, 11.4, 11.8)**: single atomic statement `ALTER TABLE db.t CONVERT PARTITION p TO TABLE db.p` (no pending state, no `FINALIZE`). **10.5–10.6 (`Mariadb10_50`)**: 6-step exchange + drop with `FINALIZE`. |
| `ARCHIVE` | `RENAME TABLE db.p TO arch.p` under `LOCK TABLES ... WRITE` | MariaDB rejects `RENAME TABLE` under `LOCK TABLES` (error 1192). Uses `ALTER TABLE db.p RENAME TO arch.p` (preserves InnoDB `TABLE_ID`). |
| Statement timeout | `max_execution_time` (ms, `SELECT` only; error 3024) | `max_statement_time` (fractional seconds; error 1969 `ER_STATEMENT_TIMEOUT`), plus JDBC query timeout. Restored numerically (`BigDecimal`) because MariaDB formats it with decimals (e.g. `0.000000`). |
| InnoDB table ID catalog | `information_schema.INNODB_TABLES` (`#p#`) | `information_schema.INNODB_SYS_TABLES` (`#P#` / `#p#`, matched case-insensitively). |
| View dependency check | `information_schema.VIEW_TABLE_USAGE` | MariaDB has no `VIEW_TABLE_USAGE`; checks `information_schema.VIEWS.VIEW_DEFINITION` for canonical `` `schema`.`table` `` references. |
| Database identity | `@@server_uuid` / Group Replication `group_replication_group_name` | Galera `wsrep_cluster_state_uuid` (when `wsrep_on` and `wsrep_cluster_status = 'Primary'`), otherwise `mariadb-server:<hostname>:<port>:<server_id>`. |

## Dialect version boundaries

- Below 10.5 (`Mariadb10_30` and earlier): partition maintenance disabled.
- 10.5–10.6 (`Mariadb10_50`): partition maintenance enabled with 6-step
  exchange + drop detach and `FINALIZE` recovery.
- 10.7+ (`Mariadb10_70`, inherited by `Mariadb11_40`, `Mariadb11_50`,
  `Mariadb11_80`, `Mariadb12_10`): native atomic
  `ALTER TABLE ... CONVERT PARTITION ... TO TABLE` detach.
