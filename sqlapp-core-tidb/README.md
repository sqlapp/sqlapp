# TiDB dialect (experimental)

`sqlapp-core-tidb` supports TiDB 7.5 LTS and later 7.x and 8.x releases.
TiDB 7.4 and earlier, and 9.x, are not supported. The container suite passes
on TiDB v8.5.4 and v7.5.6 in a single process; see [Validation](#validation).

## Use

Add `dev.sqlapp:sqlapp-core-tidb` at the same version as other sqlapp
artifacts. The module reuses the `sqlapp-core-mysql` Schema model, readers and
SQL factories. Connect with MySQL Connector/J; it is not a dependency of this
module.

```java
Dialect dialect = DialectResolver.getInstance().getDialect(connection);
// Offline: supply the TiDB release, not the MySQL version the server reports.
Dialect offline = DialectResolver.getInstance().getDialect("TiDB", 8, 5, null);
```

The `mysql.tinyInt1Mapping` dialect option works as for MySQL.

`TiDb75` (TiDB 7.5) extends `MySql801`: TiDB reports MySQL 8.0.11 and accepts
CHECK constraints, invisible and functional index key parts, roles and
expression defaults, but not the MySQL 8.0.19 row alias `INSERT ... AS alias ON
DUPLICATE KEY UPDATE`, so merges and upserts use `VALUES()`. `TiDb76` (TiDB 7.6
and later 7.x and 8.x) extends `TiDb75` and differs only in metadata reading:
TiDB 7.6 adds `TIDB_CHECK_CONSTRAINTS` and reports `DEFAULT_GENERATED`.

### Identification

MySQL Connector/J reports product `MySQL` with the full server version, for
example `8.0.11-TiDB-v8.5.4`. Identification reads the TiDB release from it and
issues no query. It does not change autocommit or the MySQL product-name cache.
A TiDB server with an unsupported release fails clearly.

## TiDB-specific model

| Specifics key | Object | Meaning |
| --- | --- | --- |
| `tidb_clustered` | primary key constraint | `CLUSTERED` or `NONCLUSTERED`. Read from `TABLES.TIDB_PK_TYPE`, generated after the key list. The server default depends on `tidb_enable_clustered_index`, so the reader always records it. |
| `tidb_auto_random` | BIGINT primary key column | `AUTO_RANDOM` shard bits, optionally followed by range bits (`5` or `4, 40`). Read from `TABLES.TIDB_ROW_ID_SHARDING_INFO`. |
| `SHARD_ROW_ID_BITS` | table | The table option of the same name. Read from `TABLES.TIDB_ROW_ID_SHARDING_INFO`. |

All three come from the same `information_schema.TABLES` query as the tables.
An unrecognized sharding description fails reading instead of being dropped.

## Differences handled

| TiDB behavior | Handling |
| --- | --- |
| No stored functions, procedures, triggers or events | Not read; creating one fails with `UnsupportedOperationException`. |
| No INVISIBLE columns, no spatial types | Generation fails naming the column. |
| `FULLTEXT`, `USING HASH` and `DESC` key parts are accepted and then ignored | Generation fails instead of creating a different index. HASH from another product is dropped (`keepsIndexType`). |
| CHECK constraints are not listed in `TABLE_CONSTRAINTS` | 7.6 and later: read from `TIDB_CHECK_CONSTRAINTS` in one query. 7.5: see [Per-table statements on TiDB 7.5](#per-table-statements-on-tidb-75). TiDB reports no `ENFORCED` state. |
| Expression defaults on 7.5 have no `DEFAULT_GENERATED` in `COLUMNS.EXTRA` | See [Per-table statements on TiDB 7.5](#per-table-statements-on-tidb-75). |
| `GLOBAL_VARIABLES` is empty and there is no `performance_schema.global_variables` | Settings are read from `information_schema.VARIABLES_INFO` (`CURRENT_VALUE`), without SESSION-only variables. |
| A primary key named `PRIMARY` is rejected | The primary key is generated without a constraint name; MySQL and TiDB discard that name anyway. |
| `CREATE SEQUENCE` | Read from `information_schema.SEQUENCES` with one query; generated with `NOCACHE`, `NOCYCLE`, `COMMENT` and `ALTER SEQUENCE ... RESTART WITH`. Sequences are BIGINT: another data type fails. The next value is `NEXT VALUE FOR seq`. |

### Per-table statements on TiDB 7.5

TiDB 7.5 gives no catalog query for two facts, so the reader makes a documented
exception to the batched metadata rule:

- **CHECK constraints.** `CHECK_CONSTRAINTS` has no table name and a CHECK name
  may repeat in a schema. When `CHECK_CONSTRAINTS` lists a constraint in a
  schema, the reader runs `SHOW CREATE TABLE` for each base table of that schema
  and assigns the constraint to the table whose DDL contains
  ``CONSTRAINT `name` CHECK (clause)`` exactly. Schemas without CHECK
  constraints cost one query.
- **Expression defaults.** `DEFAULT (uuid())` and the literal `DEFAULT 'uuid()'`
  look the same in `COLUMNS`. Only for a table with a default shaped like a
  function call, the reader runs `SHOW CREATE TABLE` once and tells them apart.

TiDB 7.6 and later need neither statement.

## Limitations

- **CHECK constraints need `tidb_enable_check_constraint = ON`.** With the
  default `OFF`, TiDB parses CHECK constraints and silently discards them, and
  the dialect cannot see the setting when it generates DDL. Enable it before
  creating tables from a model with CHECK constraints.
- **The sequence position is not read.** `information_schema.SEQUENCES` has the
  definition but not the next value, so a recreated sequence starts at its start
  value. After copying data, set `lastValue` in the model (generated as
  `RESTART WITH`) or run `SELECT SETVAL(seq, n)`.
- Privileges and roles are read but not generated, as for MariaDB.
- Partition maintenance and row purge (`planMaintenance` / `applyMaintenance`)
  are disabled: the MySQL implementations use `INFORMATION_SCHEMA.INNODB_TABLES`
  and `sql_log_bin`, which TiDB does not have.
- Transform models (`executeMigrationModels`) are not provided.
- Not modeled: `PRE_SPLIT_REGIONS`, placement policies, TTL, TiFlash replicas
  and `AUTO_ID_CACHE`.
- Unverified: TiKV/PD clusters and TiDB Cloud. The suite runs on a single
  unistore process.

## Bulk data

The MySQL bulk insert (`LOAD DATA LOCAL INFILE`, so the connection needs
`allowLoadLocalInfile=true`) and the staging bulk upsert are reused with two
changes:

- TiDB rejects a column named both in the `LOAD DATA` column list and in its
  `SET` clause, so the first column, which carries the abort guard, is read
  through a user variable.
- TiDB has no `CREATE TABLE ... SELECT`, so the temporary staging table is
  declared with the target column types (`COLUMNS.COLUMN_TYPE` and collation),
  read in one query.

TiDB local temporary tables do not commit the open transaction, so the upsert
can run inside a caller transaction.

## Validation

```shell
./gradlew :sqlapp-core-tidb:test
./gradlew :sqlapp-core-dialect-test:tidbCompatibilityTest
# Other image: -PtidbTestImage=pingcap/tidb:v7.5.6
```

The second command starts a disposable `pingcap/tidb:v8.5.4` container (unistore
storage), enables `tidb_enable_check_constraint` on it, and each test class
creates and drops its own database. It covers identification without queries,
types through metadata and regenerated DDL, per-table index reading, reading the
whole catalog, recreating tables (clustering, AUTO_RANDOM, SHARD_ROW_ID_BITS,
UNIQUE, CHECK, FK, prefix, functional and invisible indexes, generated columns,
expression defaults), views and sequences from the Schema model with the
recreated constraints enforced, bulk insert and upsert, and the server behavior
that the index rejections depend on.

| Date | Image | Command | Result |
| --- | --- | --- | --- |
| 2026-12-26 | `pingcap/tidb:v8.5.4` | `tidbCompatibilityTest` | 9 tests passed |
| 2026-12-26 | `pingcap/tidb:v7.5.6` | `tidbCompatibilityTest -PtidbTestImage=pingcap/tidb:v7.5.6` | 9 tests passed |

### 日本語

TiDB 7.5 LTS以降の7.x系と8.x系を対象とする実験的なDialectです。7.4以前と9.xは対象外です。
`sqlapp-core-mysql`のSchemaモデル・読取り・SQL生成を再利用し、MySQL Connector/Jで接続します。
オフライン解決ではTiDBのリリース番号(例: 8.5)を指定してください。

- **識別。** Connector/Jが返すサーバーバージョン(`8.0.11-TiDB-v8.5.4`)からTiDBのリリースを読み取り、
  クエリは発行しません。`MySql801`を継承し、TiDBが受け付けない`INSERT ... AS alias`は使いません。
- **TiDB固有の情報。** 主キーの`CLUSTERED`/`NONCLUSTERED`(`tidb_clustered`)、`AUTO_RANDOM`
  (`tidb_auto_random`)、`SHARD_ROW_ID_BITS`をテーブル取得と同じクエリで読み取り、DDLに再現します。
- **非対応の定義。** ストアドファンクション・プロシージャ・トリガー・イベント、INVISIBLE列、空間型は
  生成時に失敗します。TiDBが受け付けたうえで無視する`FULLTEXT`、`USING HASH`、`DESC`のキーも、
  別のインデックスが作られないよう生成時に失敗します。
- **CHECK制約。** 7.6以降は`TIDB_CHECK_CONSTRAINTS`から1クエリで読み取ります。既定の
  `tidb_enable_check_constraint = OFF`ではTiDBがCHECK制約を黙って捨てるため、モデルから作成する前に`ON`にしてください。
- **7.5でのテーブル単位の文。** 7.5には制約のテーブル名と式デフォルトの区別をカタログで得る手段がありません。
  CHECK制約があるスキーマのテーブルと、関数呼び出しの形のデフォルトを持つテーブルに限り、
  `SHOW CREATE TABLE`をテーブルごとに発行します(一括取得規則の例外)。7.6以降では発行しません。
- **設定とバルク。** 設定は`VARIABLES_INFO`から読み取ります。`LOAD DATA`の先頭列はユーザー変数経由で読み込み、
  アップサートのステージング表は対象表の列型から宣言します(TiDBに`CREATE TABLE ... SELECT`がないため)。
- **シーケンス。** `information_schema.SEQUENCES`から1クエリで読み取ります。次の値は取得できないため、
  再作成したシーケンスは開始値から始まります。データ移行後は`lastValue`(`RESTART WITH`)または
  `SETVAL`で進めてください。
- **未対応。** 権限・ロールの生成、パーティション保守と行パージ、Transformモデル、
  `PRE_SPLIT_REGIONS`・配置ポリシー・TTL・TiFlashレプリカは対象外です。TiKV/PD構成とTiDB Cloudは
  未検証です。コンテナテストはv8.5.4とv7.5.6で全件成功しています。
