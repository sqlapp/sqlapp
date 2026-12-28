# OceanBase MySQL-mode dialect (experimental)

`sqlapp-core-oceanbase-mysql` supports MySQL-mode tenants of OceanBase 4.2 and
later 4.x releases. Oracle-mode tenants, OceanBase 3.x and earlier, and 5.x are
not supported. Verification uses OceanBase Community Edition 4.2.5 and 4.3.5 in
single-observer containers; see [Validation](#validation).

## Use

Add `dev.sqlapp:sqlapp-core-oceanbase-mysql` at the same version as other
sqlapp artifacts. The module reuses the `sqlapp-core-mysql` Schema model,
readers and SQL factories. Connect with MySQL Connector/J or with OceanBase
Connector/J (`com.oceanbase:oceanbase-client`); neither is a dependency of this
module.

```java
Dialect dialect = DialectResolver.getInstance().getDialect(connection);
// Offline: supply the OceanBase release, not the MySQL version the server reports.
Dialect offline = DialectResolver.getInstance().getDialect("OceanBase MySQL", 4, 3, null);
```

Aliases: `OceanBase MySQL`, `oceanbase-mysql`. The `mysql.tinyInt1Mapping`
dialect option works as for MySQL and keeps the release.

| OceanBase release | Dialect | Differences |
| --- | --- | --- |
| 4.2 | `OceanBaseMySql42` | No INVISIBLE columns, no `VECTOR(n)` / `ROARINGBITMAP`, no materialized views, and no MySQL-compatible temporary tables, so no staging bulk upsert, SCD2 snapshot or Transform models |
| 4.3 and later 4.x | `OceanBaseMySql43` | Everything in this guide (including `VECTOR(n)` and `ROARINGBITMAP` types) |

Both extend `MySql8019`: OceanBase 4.x reports MySQL 5.7, but it accepts the
MySQL 8.0 syntax that dialect generates, including CHECK constraints, invisible,
functional and descending index keys and `INSERT ... AS alias ON DUPLICATE KEY
UPDATE`.

### Identification

With MySQL Connector/J, OceanBase reports product `MySQL` version `5.7.25`.
When the driver exposes the full server version
(`5.7.25-OceanBase_CE-v4.3.5.6`), identification uses it without a query.
Otherwise, installing this module adds one read-only
`SHOW VARIABLES WHERE Variable_name = 'version_comment'` query to
connection-based resolution of JDBC product `MySQL`. A comment that does not
start with `OceanBase` falls back to MySQL.

OceanBase Connector/J accepts only `jdbc:oceanbase:` URLs and reports product
`OceanBase` with the OceanBase release (`4.3.5.6`) for MySQL- and Oracle-mode
tenants alike. Identification then reads `ob_compatibility_mode` with one
read-only query and resolves only `MYSQL` tenants. With
`useCompatibleMetadata=true` the driver reports product `MySQL`, and the
`version_comment` path applies. The driver does not URL-decode connection
parameters: pass `sessionVariables` as a connection property, not in the URL.

An OceanBase server with an unsupported or unrecognized release fails clearly,
as do SQL errors and missing connections. Identification does not change
autocommit, commit or roll back, and does not change the ordinary MySQL
product-name cache.

## OceanBase catalog differences handled

All of these were observed on OceanBase CE 4.3.5.6 and 4.2.5.5:

| OceanBase behavior | Handling |
|---|---|
| No `performance_schema.global_variables` | Settings are read from `information_schema.GLOBAL_VARIABLES`. |
| `STATISTICS.COLUMN_NAME` of a functional key part is a hidden `SYS_NC…$` column | `EXPRESSION` takes precedence (shared MySQL reader fix; MySQL reports `NULL` there). |
| `COLUMN_DEFAULT` is `CURRENT_TIMESTAMP` for `DATETIME(6) DEFAULT CURRENT_TIMESTAMP(6)` | The precision is restored from `DATETIME_PRECISION`. |
| `COLUMN_DEFAULT` on generated columns carries the generation expression | `defaultValue` is cleared when `GENERATION_EXPRESSION` is present so DDL generation does not reject the column. |
| `TRIGGERS.ACTION_STATEMENT` contains the whole `trigger … for each row` header | The header is removed. An unrecognized header fails instead of producing broken DDL. |
| `ROUTINES.DEFINER` is quoted (`'root'@'%'`) | Converted to the MySQL `root@%` form. |
| `VIEWS.SECURITY_TYPE` is `NONE`; `CREATE VIEW` rejects `DEFINER` | Neither is kept, and views are recreated with the server default. `SQL SECURITY` is not preserved. |

## Bulk data

- **Insert.** OceanBase rejects the `SET` clause of `LOAD DATA`, which the MySQL
  loader needs for binary/BIT decoding and its abort guard. The module
  registers no native insert provider: `insertMethod` `AUTO` (the default) uses
  JDBC batches, and `NATIVE` fails with "No bulk insert provider supports".
- **Upsert (4.3+).** The MySQL staging upsert is reused, with JDBC-batch staging.
  OceanBase implicitly commits the open transaction on
  `DROP TEMPORARY TABLE`. `execute` therefore refuses a connection with
  autocommit off before sending any SQL. On an autocommit connection, the upsert
  owns its transaction and drops the staging table only after it has committed
  or rolled back. With the staged API (`stage`), `drop()` also commits any open
  transaction. OceanBase 4.2 has no MySQL-compatible temporary tables, so no
  bulk upsert provider supports it ("No bulk upsert provider supports").

## Sequences

OceanBase `CREATE SEQUENCE` objects are read, compared and generated.

- **Reading.** One query on `oceanbase.DBA_SEQUENCES` per schema read. That view
  needs a privileged account (for example `root`). For other accounts OceanBase
  answers SELECT command denied: the reader logs a warning, reads no sequences
  and keeps the rest of the catalog.
- **Next value.** `nextValue` is the catalog `LAST_NUMBER`. That is the cache
  boundary at or above the next value, so a recreated sequence never repeats a
  value but may skip up to one cache. A cache size of 1 (`NOCACHE`) is read as
  0. `MINVALUE` and `MAXVALUE` are kept within the BIGINT range, so models read
  after `ALTER ... NOMAXVALUE` remain recreatable.
- **DDL.** `CREATE SEQUENCE IF NOT EXISTS` starts at `nextValue` when it is set,
  otherwise at `startValue`. Changes use `ALTER SEQUENCE` with `NOMINVALUE`,
  `NOMAXVALUE`, `NOCACHE` and `RESTART START WITH n`. OceanBase silently clamps
  values outside BIGINT, so generation rejects them instead.
- **Use.** The next value expression is `seq.NEXTVAL`. Batch sequence fetching
  (`SqlType.SEQUENCE_NEXT_VALUES`) uses a recursive CTE with `seq.NEXTVAL`.
  `OceanBaseMySqlGeneratedKeyCounterProvider` supports sequence counter
  synchronization (`oceanbase.DBA_SEQUENCES` + `ALTER SEQUENCE ... RESTART START
  WITH`). OceanBase cannot use a sequence as a column `DEFAULT`, and OceanBase
  4.2 does not accept `NEXTVAL(db.seq)`.

## Materialized views (4.3+)

- **Reading.** `OceanBaseMySqlMaterializedViewReader` reads `oceanbase.DBA_MVIEWS` in one
  query per schema read (4.3+ only; 4.2 returns no reader). Without privileges
  on `oceanbase.DBA_MVIEWS`, the reader logs a warning, skips materialized views
  and continues reading the rest of the schema.
- **DDL.** `OceanBaseMySqlCreateMaterializedViewFactory` emits `CREATE MATERIALIZED VIEW`
  with refresh options (`REFRESH FAST/COMPLETE/FORCE ON DEMAND`, `NEVER
  REFRESH`, `ENABLE QUERY REWRITE`) on 4.3+ and fails clearly on 4.2.

## Security (roles and privileges)

- `Role` (`CREATE`/`DROP ROLE`), `RoleMember`, `SchemaPrivilege`,
  `ObjectPrivilege`, `ColumnPrivilege`, `UserPrivilege` and `RoutinePrivilege`
  readers and `GRANT`/`REVOKE` factories are enabled using the MySQL 8.0
  compatible catalog views and DDL.

## Slow query report

- `OceanBaseMySqlSlowQueryReader` reads `oceanbase.GV$OB_SQL_AUDIT` grouped by
  `SQL_ID` for the current database (source `OB_SQL_AUDIT`), masking SQL
  literals before inclusion. Because `GV$OB_SQL_AUDIT` is a bounded in-memory
  ring buffer that evicts older entries, reports are marked incomplete with that
  reason. Requires `enable_sql_audit = true` and `SELECT` on
  `oceanbase.GV$OB_SQL_AUDIT`.

## Table storage options

OceanBase storage options are read, compared and generated through table
specifics. Only values that differ from the OceanBase built-in defaults are
kept, so a table without them follows the defaults of the tenant it is created
in.

| Specifics key | OceanBase clause | Default | Release |
| --- | --- | --- | --- |
| `OB_COMPRESSION` | `COMPRESSION = 'lz4_1.0'` | `zstd_1.3.8` | 4.2+ |
| `OB_BLOCK_SIZE` | `BLOCK_SIZE = 32768` | 16384 | 4.2+ |
| `OB_TABLEGROUP` | `TABLEGROUP = name` | none | 4.2+ |
| `OB_TABLE_MODE` | `TABLE_MODE = 'QUEUING'` (or `MODERATE`, `SUPER`, `EXTREME`) | `NORMAL` | 4.2+ |
| `OB_DUPLICATE_SCOPE` | `DUPLICATE_SCOPE = 'CLUSTER'` | `NONE` | 4.2+ |
| `OB_COLUMN_GROUP` | `WITH COLUMN GROUP(all columns, each column)` and its parts | row store | 4.3+ |
| `OB_ORGANIZATION` | `ORGANIZATION HEAP` | `INDEX` | 4.3+ |

- **Reading.** `INFORMATION_SCHEMA` has none of these options, and
  `SHOW CREATE TABLE` would need one query per table. The reader issues one query
  for the requested table set on the internal `oceanbase.__all_table` catalog,
  joined with the tablegroups and, on 4.3, `__all_column_group`. These internal
  tables are not a documented interface and need privileges. Without privileges
  the reader logs a warning, skips the options and still reads the tables. A
  table mode, duplicate scope or column group this module does not know fails
  the read and names the table.
- **DDL.** `CREATE TABLE` emits the options and puts `WITH COLUMN GROUP` after
  the partition clause, as OceanBase requires. `ALTER TABLE` sets changed options
  and resets removed ones to the built-in defaults (`TABLEGROUP = ''`). A
  changed column group is dropped and added in separate statements; each one
  rewrites the table data. Changing the organization fails, because OceanBase
  cannot change it in place. OceanBase refuses `DUPLICATE_SCOPE` changes for a
  table in a tablegroup. Invalid values fail before any SQL is sent. On 4.2,
  column groups and heap tables fail generation.
- **Not modeled.** `REPLICA_NUM` (deprecated), `PCTFREE`, `TABLET_SIZE`,
  `PROGRESSIVE_MERGE_NUM`, bloom filter options, merge engines and tenant-level
  placement (`PRIMARY_ZONE`, `LOCALITY`).

## Transform models (4.3+)

`executeMigrationModels` uses the MySQL-family executor with OceanBase
specifics: the output collation `utf8mb4_0900_bin` (NO PAD), the ownership
namespace `sqlapp-oceanbase-mysql`, no `ENGINE=` clause (OceanBase warns about
it), managed views with `SECURITY_TYPE` `NONE` (OceanBase always reports it), and
view columns compared through `INFORMATION_SCHEMA.COLUMNS` (`SHOW COLUMNS` on an
OceanBase view reports no collations and can report the wrong nullability).
Execution control (`AUTO`/`DELETE`, `GET_LOCK` run locks, `ob_trx_lock_timeout`
in microseconds), structural rebuilds and tree steps are enabled. Runs publish
model by model, as on MySQL.

The tenant default `sql_mode` (`STRICT_ALL_TABLES,NO_ZERO_IN_DATE,
NO_AUTO_CREATE_USER`) lacks modes Transform requires, and validation refuses it.
Set the session mode, for example through Connector/J `sessionVariables`:

```text
sql_mode='STRICT_TRANS_TABLES,NO_ZERO_DATE,NO_ZERO_IN_DATE,ERROR_FOR_DIVISION_BY_ZERO,NO_ENGINE_SUBSTITUTION'
```

OceanBase ignores `ENGINE=MyISAM` and creates InnoDB tables, so the MySQL
non-InnoDB refusal never applies. OceanBase 4.2 has no Transform provider.

## obproxy (ODP)

Connections through obproxy use the `user@tenant#cluster` login and otherwise
behave as direct connections. Through ODP, OceanBase creates MySQL-mode
temporary tables only when the proxy sets `server_protocol = 'OceanBase 2.0'`,
`client_session_id_version = 2` and a `proxy_id` that is unique per proxy.
Otherwise the staging upsert and Transform models fail with SQL error 1235
("obproxy version is too old or config not right, create temporary table not
supported"):

```sql
ALTER proxyconfig SET server_protocol = 'OceanBase 2.0';
ALTER proxyconfig SET client_session_id_version = 2;
ALTER proxyconfig SET proxy_id = 1;
```

## Partition maintenance and row purge

Both `planMaintenance` and `applyMaintenance` are supported on OceanBase 4.2 and
later 4.x MySQL-mode tenants:

- **Partition maintenance.** Supports creating ahead `RANGE` / `RANGE COLUMNS`
  partitions (`ALTER TABLE ... ADD PARTITION`, without MySQL's `ALGORITHM=` /
  `LOCK=` clauses) and dropping expired partitions directly
  (`ALTER TABLE ... DROP PARTITION`). Before dropping the lowest partition, the
  applier checks for `NULL` (or invalid-date) partition keys and refuses the
  drop if any exist; note that because `DROP PARTITION` does not hold a table
  lock across the check, a concurrent insert of a `NULL`-key row between the
  check and the drop is not prevented. Splitting a `MAXVALUE` partition
  (`REORGANIZE PARTITION`) and `DETACH` (`EXCHANGE PARTITION`, detached-table
  archive/drop) are not supported and are rejected during planning.
- **Row purge.** Uses batched `DELETE FROM db.t WHERE <predicate> LIMIT ?`
  (`oceanbase-delete-limit`) on regular and partitioned tables, with incoming
  foreign-key, delete-trigger and concurrent-update safety checks. OceanBase
  replicates via Paxos/clog and has no `sql_log_bin`, so MySQL binary-log format
  checks are skipped.
- **Session locks and timeouts.** Partition maintenance and row purge share the
  same `GET_LOCK` / `RELEASE_LOCK` run lock per table. Lock and query timeouts
  are configured via `ob_trx_lock_timeout` and `ob_query_timeout` (microseconds)
  and restored after each run; when `statementTimeout` is shorter than
  `lockTimeout`, `ob_query_timeout` is kept at `lockTimeout` so that JDBC query
  timeout (`KILL QUERY`) stops a row-lock wait as `STATEMENT_TIMEOUT` rather
  than `LOCK_TIMEOUT`.

## Not supported

- Splitting `MAXVALUE` partitions (`REORGANIZE PARTITION`, which fails on
  OceanBase when the partition key is not a primary-key prefix) and `DETACH` /
  `ARCHIVE_TABLE` / `DROP_TABLE` (`EXCHANGE PARTITION ... WITHOUT VALIDATION` is
  a syntax error and `INFORMATION_SCHEMA.INNODB_TABLES` does not exist).
- Set-based SCD2 migration snapshots require OceanBase 4.3+ (temporary tables)
  and an auto-commit connection (`OceanBaseMySqlSetBasedMigrationSnapshotExecutor`
  refuses caller-owned transactions because `DROP TEMPORARY TABLE` implicitly
  commits). On OceanBase 4.2, `SetBasedMigrationSnapshotResolver.find` returns
  empty and callers fall back to streaming.
- The storage options listed under [Not modeled](#table-storage-options).
- Unverified: multi-observer or multi-zone clusters, Enterprise Edition and
  Oracle mode (Enterprise only), and obproxy (ODP) versions or settings other than the tested ones.

OceanBase tenants default to `lower_case_table_names = 1`, so table and
sequence names are stored in lowercase.

## Validation

```shell
./gradlew :sqlapp-core-oceanbase-mysql:test
./gradlew :sqlapp-core-dialect-test:oceanbaseMySqlCompatibilityTest
# Other image: -PoceanbaseTestImage=oceanbase/oceanbase-ce:4.2.5-lts
# Through obproxy: -PoceanbaseProxy=true [-PoceanbaseProxyImage=oceanbase/obproxy-ce:<tag>]
```

The second command starts a disposable `oceanbase/oceanbase-ce:4.3.5-lts`
container in `MODE=mini`. Boot takes about four minutes and uses about 4 GB of
memory. Each test class creates and drops its own database in the `test` tenant.
The suite covers:

- JDBC identification (one query, no transaction change), native/portable types
  through column metadata and regenerated DDL, and per-table index reading.
- Recreating tables (PK, UNIQUE, CHECK, FK, prefix, descending and functional
  indexes, invisible, generated (`STORED`/`VIRTUAL`) and AUTO_INCREMENT columns,
  hash-partitioned tables, comments, `CURRENT_TIMESTAMP(6)`), views, functions,
  procedures and triggers from the Schema model, checking that the recreated
  constraints are enforced, and running DML (`INSERT ... AS alias ON DUPLICATE
  KEY UPDATE` and `LIMIT ... OFFSET`).
- Bulk insert escapes/NULL/empty/binary values, insert inside a caller
  transaction, upsert refusal in a caller transaction, owned-transaction upsert,
  and the `DROP TEMPORARY TABLE` commit behavior that the refusal depends on.
- Sequences: reading with one query, XML round trip, recreation in another
  database at or above the next value, `ALTER` and restart, and an unprivileged
  reader that skips sequences and storage options but still reads tables.
- Table storage options: reading with a query count independent of the number
  of tables (including partitioned tables with `WITH COLUMN GROUP`), recreation
  in another database, and `ALTER` to new options and back to the defaults.
- Partition maintenance (`ADD PARTITION`, direct `DROP_PARTITION`, NULL-key
  protection on the lowest partition, and plan-time rejection of `MAXVALUE`
  splits and `DETACH`) and row purge (batched `DELETE ... LIMIT ?` on regular
  and partitioned tables, foreign-key guards, concurrent updates, lock/statement
  timeouts, run locks and delete triggers).
- The shared MySQL-family Transform scenarios.
- The compatibility and Transform scenarios again through OceanBase Connector/J
  2.4.19, plus its URL handling and `useCompatibleMetadata=true`.

On 4.2 the tests assert the missing INVISIBLE columns, temporary tables, upsert
and Transform providers instead, and the Transform classes are skipped.

### Executed validation (2026-12-26)

Java 25 / repository Gradle Wrapper, MySQL Connector/J 9.7.0 and OceanBase
Connector/J 2.4.19, fresh containers:

| Image | Observed server | Route | Tests | Failures / errors / skips |
| --- | --- | --- | ---: | --- |
| `oceanbase/oceanbase-ce:4.3.5-lts` | `OceanBase_CE 4.3.5.6` | Direct | 67 | 0 / 0 / 0 |
| `oceanbase/oceanbase-ce:4.3.5-lts` | `OceanBase_CE 4.3.5.6` | `oceanbase/obproxy-ce:4.3.5.0-3` | 67 | 0 / 0 / 0 |
| `oceanbase/oceanbase-ce:4.2.5-lts` | `OceanBase_CE 4.2.5.5` | Direct | 67 | 0 / 0 / 26 (Transform, needs 4.3) |

Tags may move; the 4.3.5 image digest observed earlier was
`sha256:31086a6900c21c479c2bcd942b6a28c53b17a51f4e9b9eb8eafcc596adfcd2e3`.

### 日本語

OceanBase 4.2以降の4.x系のMySQLモードテナントを対象とする実験的なDialectです。Oracleモード、
3.x以前、5.xは対象外です。`sqlapp-core-mysql`のSchemaモデル・読取り・SQL生成を再利用します。
MySQL Connector/JとOceanBase Connector/J(`com.oceanbase:oceanbase-client`)のどちらでも接続でき、
どちらもこのモジュールの依存関係ではありません。オフライン解決ではOceanBaseのリリース番号(例: 4.3)を
指定してください。

- **リリース別のDialect。** 4.2は`OceanBaseMySql42`、4.3以降は`OceanBaseMySql43`です。4.2には
  INVISIBLE列、`VECTOR(n)`/`ROARINGBITMAP`型、マテリアライズドビュー、MySQL互換の一時テーブルがないため、
  INVISIBLE列・4.3専用型の生成は列名を示して失敗し、ステージング方式のバルクUPSERT・SCD2スナップショット・
  Transformモデルは提供しません。
- **識別。** MySQL Connector/Jでは製品名`MySQL`・バージョン`5.7.25`が返るため、完全なサーバー
  バージョンが得られない場合は`version_comment`を読む読取り専用クエリを1回だけ発行します。
  OceanBase Connector/Jは`jdbc:oceanbase:`のURLのみを受け付け、製品名`OceanBase`とリリース番号を
  返すため、`ob_compatibility_mode`を1回読み、`MYSQL`テナントのみを解決します。
  `useCompatibleMetadata=true`では製品名`MySQL`となり、`version_comment`による識別になります。
  このドライバーは接続パラメーターをURLデコードしないため、`sessionVariables`はURLではなく
  接続プロパティで指定してください。トランザクション状態やMySQLの製品名キャッシュは変更しません。
- **カタログ差異。** 設定の読取り元、関数インデックスの式、`CURRENT_TIMESTAMP(n)`の精度、
  生成列の`COLUMN_DEFAULT`除去、トリガー本体、ルーチンのDEFINERを補正しています。ビューの
  `SQL SECURITY`と`DEFINER`はOceanBaseが保持・受理しないため再現されません。
- **バルク。** `LOAD DATA`の`SET`句が使えないため、バルクINSERTはJDBCバッチ(`AUTO`)で実行し、
  `NATIVE`は明示的に失敗します。`DROP TEMPORARY TABLE`が暗黙コミットするため、バルクUPSERT(4.3以降)は
  呼出し元のトランザクション内(autocommit無効)では実行を拒否します。
- **シーケンス。** `oceanbase.DBA_SEQUENCES`から1クエリで読み取ります。このビューには特権ユーザーが
  必要で、権限がない場合は警告を記録してシーケンスのみ読み飛ばします。`nextValue`は次の値以上の
  キャッシュ境界(`LAST_NUMBER`)で、再作成したシーケンスは値を重複させませんが、最大で1キャッシュ分
  飛ぶことがあります。生成は`CREATE SEQUENCE IF NOT EXISTS`と`ALTER SEQUENCE ... RESTART START WITH n`
  を使い、OceanBaseが黙って丸めるBIGINT範囲外の値は拒否します。次の値は`seq.NEXTVAL`で、列の
  `DEFAULT`には使えません。再帰CTEによるバッチ払い出し(`SqlType.SEQUENCE_NEXT_VALUES`)と、
  `OceanBaseMySqlGeneratedKeyCounterProvider`による転送後カウンタ同期にも対応します。
- **マテリアライズドビュー(4.3以降)。** `OceanBaseMySqlMaterializedViewReader`が`oceanbase.DBA_MVIEWS`を
  1クエリで読み取り(権限不足時は警告を出してスキップ)、`OceanBaseMySqlCreateMaterializedViewFactory`が
  `CREATE MATERIALIZED VIEW`(リフレッシュ設定・`ENABLE QUERY REWRITE`対応)を生成します。4.2では非対応です。
- **セキュリティ(ロール・権限)。** MySQL 8.0互換のカタログ読取りおよび`Role`・`RoleMember`・
  `SchemaPrivilege`・`ObjectPrivilege`・`ColumnPrivilege`・`UserPrivilege`・`RoutinePrivilege`の
  `CREATE`/`DROP`/`GRANT`/`REVOKE`生成に対応しています。
- **スロークエリレポート。** `OceanBaseMySqlSlowQueryReader`が`oceanbase.GV$OB_SQL_AUDIT`を
  現在DBの`SQL_ID`単位で集計(ソース`OB_SQL_AUDIT`)し、SQLリテラルをマスクして出力します。
  インメモリリングバッファのためレポートは未完了(`complete=false`)として理由を記録します。
  `enable_sql_audit = true`と`oceanbase.GV$OB_SQL_AUDIT`のSELECT権限が必要です。
- **ストレージオプション。** `COMPRESSION`、`BLOCK_SIZE`、`TABLEGROUP`、`TABLE_MODE`、`DUPLICATE_SCOPE`、
  4.3以降の`WITH COLUMN GROUP`と`ORGANIZATION HEAP`を、OceanBase既定値と異なる場合だけ`OB_`で始まる
  specificsとして保持します。`INFORMATION_SCHEMA`には無く、テーブルごとの`SHOW CREATE TABLE`を避けるため、
  非公開の内部カタログ`oceanbase.__all_table`(4.3では`__all_column_group`も)を1クエリで読みます。
  権限がない場合は警告を記録してオプションだけ読み飛ばします。ALTERは変更したオプションを設定し、削除した
  オプションは既定値に戻します。列グループの変更は別の文でDROPとADDを行い、データを書き換えます。
  ORGANIZATIONの変更は失敗します。
- **Transform(4.3以降)。** MySQL系のExecutorに、照合順序`utf8mb4_0900_bin`、`ENGINE=`句なし、
  `SECURITY_TYPE`が`NONE`の管理ビュー、`INFORMATION_SCHEMA.COLUMNS`によるビュー列比較を
  組み合わせています。実行制御(`AUTO`/`DELETE`、`GET_LOCK`実行ロック、マイクロ秒単位の
  `ob_trx_lock_timeout`)、構造リビルド、ツリーステップにも対応します。テナント既定の`sql_mode`には
  必要なモードが不足し検証で拒否されるため、セッションで
  `STRICT_TRANS_TABLES,NO_ZERO_DATE,NO_ZERO_IN_DATE,ERROR_FOR_DIVISION_BY_ZERO,NO_ENGINE_SUBSTITUTION`
  を設定してください。
- **パーティション保守・行パージ。** OceanBase 4.2以降で`planMaintenance` / `applyMaintenance`に
  対応しています。パーティション保守は`RANGE` / `RANGE COLUMNS`の先行作成(`ADD PARTITION`)と
  期限切れパーティションの直接削除(`DROP_PARTITION`、最下位パーティションのNULLキー行保護付き)に対応し、
  `MAXVALUE`分割(`REORGANIZE PARTITION`)と`DETACH`(`EXCHANGE PARTITION`)はプラン時に拒否します。
  行パージは`DELETE ... LIMIT ?`(`oceanbase-delete-limit`)で通常・パーティションテーブルに対応し、
  `GET_LOCK`による実行ロックと`ob_trx_lock_timeout` / `ob_query_timeout`(マイクロ秒)を使用します。
- **未対応。** `MAXVALUE`パーティションの分割(`REORGANIZE PARTITION`)、パーティションの`DETACH`
  (`EXCHANGE PARTITION`)と切り離しテーブルのアーカイブ/削除は非対応です。
  なお、NULL許容キー列に対する最下位パーティションの`DROP_PARTITION`では、事前NULL行検査と
  `DROP PARTITION`の間にテーブルロックを保持しないため、並行書き込みによるNULLキー行挿入は防げません。
  セットベースSCD2スナップショットは4.3以降・autocommit接続専用であり、4.2では
  `SetBasedMigrationSnapshotResolver.find`が空を返しストリーミング実行へフォールバックします。
  `REPLICA_NUM`、`PCTFREE`、`TABLET_SIZE`などは対象外です。複数observer・複数ゾーン構成、Enterprise版と
  Oracleモードは未検証です。obproxy経由では、ODPで`server_protocol = 'OceanBase 2.0'`、
  `client_session_id_version = 2`、プロキシごとに一意な`proxy_id`を設定しないと一時テーブルが作成できず、
  バルクUPSERTとTransformはSQLエラー1235で失敗します。検証したもの以外のODPのバージョンや設定は未検証です。

検証は使い捨ての単一observerコンテナで実行しました。OceanBase CE 4.3.5.6の直接接続および
obproxy 4.3.5.0経由でそれぞれ67件すべて成功し、4.2.5.5では41件成功・Transformの26件は
4.3以降が必要なためスキップしました。
