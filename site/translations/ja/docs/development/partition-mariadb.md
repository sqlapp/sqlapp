# パーティション保守: MariaDB {#partition-maintenance-mariadb}

状態: 実装済み（2026-12-19）。Docker上のMariaDB 10.5.29、11.4.12、11.8.8で検証済みです
（`MariadbPartitionMaintenanceDockerTest`、14ケース）。
[partition-mysql.md](partition-mysql.md)と[パーティション保守ガイド](../gradle-plugin/partition-maintenance.md)を基礎とします。

## MySQL 8.0との違い {#differences-from-mysql-8-0}

MariaDBはMySQLと同じ `RANGE`、`RANGE COLUMNS` のキー形式（`MySqlPartitionKeys`）、
上限だけを指定する `VALUES LESS THAN` の意味、`GET_LOCK` による実行ロック、
`UTC_TIMESTAMP(6)` の時計を共有します。次の違いは検証済みです。

| 項目 | MySQL 8.0以降 | MariaDB（10.5 / 11.4 / 11.8） |
|---|---|---|
| `ADD PARTITION` / `REORGANIZE PARTITION` | `ALTER TABLE ... ALGORITHM=INPLACE, LOCK=NONE, ADD PARTITION` / `LOCK=SHARED, REORGANIZE PARTITION` | パーティション句の前の `ALGORITHM=` / `LOCK=` は拒否されます（エラー1064）。`ALTER TABLE ... ADD PARTITION` と `ALTER TABLE ... REORGANIZE PARTITION` を使います。 |
| `DETACH` | `CREATE TABLE LIKE` + `REMOVE PARTITIONING` + `LOCK TABLES` + `EXCHANGE PARTITION` + `DROP PARTITION` + `UNLOCK TABLES` の6段階と `FINALIZE` | **10.7以降（`Mariadb10_70`、11.4、11.8）**: 原子的な単一文 `ALTER TABLE db.t CONVERT PARTITION p TO TABLE db.p`（保留状態も `FINALIZE` もなし）。**10.5～10.6（`Mariadb10_50`）**: 交換と削除の6段階、および `FINALIZE`。 |
| `ARCHIVE` | `LOCK TABLES ... WRITE` の下で `RENAME TABLE db.p TO arch.p` | `LOCK TABLES` 中の `RENAME TABLE` は拒否されます（エラー1192）。`ALTER TABLE db.p RENAME TO arch.p` を使い、InnoDBの `TABLE_ID` を維持します。 |
| 文のタイムアウト | `max_execution_time`（ミリ秒、`SELECT` のみ、エラー3024） | `max_statement_time`（小数の秒数、エラー1969 `ER_STATEMENT_TIMEOUT`）とJDBCクエリタイムアウト。MariaDBは小数形式（例: `0.000000`）で返すため、数値（`BigDecimal`）として復元します。 |
| InnoDBテーブルIDのカタログ | `information_schema.INNODB_TABLES`（`#p#`） | `information_schema.INNODB_SYS_TABLES`（`#P#` / `#p#`、大文字小文字を区別せず照合）。 |
| ビュー依存関係の確認 | `information_schema.VIEW_TABLE_USAGE` | MariaDBには `VIEW_TABLE_USAGE` がなく、`information_schema.VIEWS.VIEW_DEFINITION` 内の正規形 `` `schema`.`table` `` 参照を調べます。 |
| DB識別情報 | `@@server_uuid` / Group Replicationの `group_replication_group_name` | Galeraの `wsrep_cluster_state_uuid`（`wsrep_on` が有効で `wsrep_cluster_status = 'Primary'` の場合）。それ以外は `mariadb-server:<hostname>:<port>:<server_id>`。 |

## Dialectのバージョン境界 {#dialect-version-boundaries}

- 10.5未満（`Mariadb10_30` 以前）: パーティション保守を無効にします。
- 10.5～10.6（`Mariadb10_50`）: 交換と削除による6段階の切り離しと、`FINALIZE` による回復に対応します。
- 10.7以降（`Mariadb10_70`。`Mariadb11_40`、`Mariadb11_50`、`Mariadb11_80`、`Mariadb12_10` が継承）:
  ネイティブで原子的な `ALTER TABLE ... CONVERT PARTITION ... TO TABLE` による切り離しに対応します。
