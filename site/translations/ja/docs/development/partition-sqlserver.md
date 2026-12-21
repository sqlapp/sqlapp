# パーティション保守: SQL Server {#partition-maintenance-sql-server}

状態: 実装・検証済み（2026-12-19）。判断1～7はメンテナーが決定しました（[決定事項](#decisions)）。
Docker上のSQL Server 2017、2019、2022、2025で実装を検証しています
（`SqlServerPartitionMaintenanceDockerTest`）。[パーティション保守ガイド](../gradle-plugin/partition-maintenance.md)、
[パーティションの退役](partition-retirement.md)、[区間](partition-intervals.md)、
[MySQLの設計](partition-mysql.md)を基礎とします。MySQLと同様に、パーティションは独立した表ではなく、1つの表の一部です。

## 課題 {#problem}

SQL Serverの表は日付で分割されることが多く、同じポリシーファイルで保守できる必要があります。
PostgreSQLとは次の違いがあります。

| PostgreSQL | SQL Server |
|---|---|
| パーティションは下限と上限を持つ表です。 | 表はパーティションスキーム上に格納され、スキームが関数の各パーティションをファイルグループに対応付けます。パーティションは番号です。関数は境界値を持ち、`RANGE RIGHT` は境界値を右側、`RANGE LEFT` は左側に含めます。 |
| 空いている任意の範囲に作成できます。 | `ALTER PARTITION SCHEME ... NEXT USED` と `ALTER PARTITION FUNCTION ... SPLIT RANGE (v)` で境界を追加します。両側に行があれば、スキーマ変更ロックの下で行を移動します。 |
| どのパーティションにも属さない行はデフォルトに入るか、失敗します。 | 最初のパーティションが最小境界未満、最後が最大境界以降のすべてを受け持ちます。空白もデフォルトパーティションもありません。 |
| `DETACH PARTITION` は行を表として残します。 | 切り離しはありません。`ALTER TABLE ... SWITCH PARTITION n TO staging` で、同じ構造・同じファイルグループの空表へ行を移し、`MERGE RANGE (v)` で境界を削除します。 |
| パーティション関数は表固有です。 | 1つの関数を複数スキーム、1つのスキームを複数の表・索引が使用できます。`SPLIT` と `MERGE` はすべてを変更します。 |
| DDLはトランザクション内で実行します。 | DDLは同様にトランザクション内で実行します（`SPLIT`、`MERGE`、`SWITCH` を組み合わせた場合を確認）。 |
| `lock_timeout`、`statement_timeout`。 | セッションにミリ秒の `SET LOCK_TIMEOUT` を設定します。サーバーの文タイムアウトはなく、MySQLと同様にJDBCのクエリタイムアウトを使います。 |
| 表は安定したOIDを持ちます。 | `object_id` は `SPLIT`、`MERGE`、`SWITCH` を通して維持されます（要確認）。パーティションの `partition_number` と `partition_id` は変わります。 |

## 提案 {#proposal}

同じポリシーファイルとタスクを使います。表は `schema.table` で指定します。

```yaml
policies:
  - id: orders-monthly
    table: dbo.orders
    interval: MONTH
    timeZone: Asia/Tokyo
    ahead: 3
    retention:
      months: 24
    expiry:
      action: DETACH
      mode: NORMAL
```

### 保守する表 {#tables-that-are-maintained}

- 1つの引数を持つ `RANGE RIGHT` 関数のスキーム上の表です。`RANGE LEFT` は理由付きの `UNSUPPORTED`
  とします（判断1）。`'2026-12-31 23:59:59.997'` のような境界は推測しません。
- 関数は1スキームだけ、スキームは対象表とその索引だけが使用します。そうでなければ `UNSUPPORTED`
  （`PARTITION_FUNCTION_SHARED`、判断2）です。`SPLIT` や `MERGE` が他表も変更するためです。
  更新中のデッドロックを招くため、表間の関数共有は推奨しません。
- キー型は `date`（`DAY`、`MONTH`、`YEAR`）、`datetime2(n)` と `datetime`（全区間）、
  `datetimeoffset(n)`（全区間、境界はオフセット付きで記述し時系列で比較）です。初版では `smalldatetime`、
  日付を持つ数値（`yyyymmdd`）、計算列は `UNSUPPORTED` とします。
- 境界は関数引数の型を使い、`StrictPartitionValueParser` を通して `sys.partition_range_values` から読みます。

### 作成 {#creation}

- 区間は境界です。そのパーティションは `[boundary, next boundary)` です。MySQLと同様に `ahead` までの
  不足境界を計画しますが、最大境界より上だけを作ります。それより下の欠落は `PERIODS_MISSING` として報告し、補いません。
- 新しい境界ごとに昇順で、`ALTER PARTITION SCHEME s NEXT USED [fg]` と
  `ALTER PARTITION FUNCTION f() SPLIT RANGE (v)` を実行します。
- ファイルグループは、ポリシーで `fileGroup` を指定しなければ最後のパーティションと同じです（未決事項3）。
- 最後のパーティションは最大境界以降をすべて受け持ちます。新境界以上の行があれば分割時に移動します。
  MySQLの `MAXVALUE` と同じデフォルト行の移動です。`moveRows` がなければ `DEFAULT_PARTITION_HAS_ROWS`
  で停止し、`moveRows` と `maxRows` があれば最大 `maxRows` 行を移動します（MySQL判断2、SQL Server未決事項4）。
  行数は `TOP (maxRows + 1)` の1クエリで数えます。
- 新境界より下の行はそのままです。空範囲の分割はメタデータだけの変更です（前後の `sys.dm_db_partition_stats` で確認）。

### 期限切れ {#expiry}

- 最小のパーティションから処理します。最初のパーティションは最小境界未満をすべて保持し、期限切れ対象は
  MySQLと同様に最小境界から上の区間です。削除後は最初のパーティションがその値域を受け持ちます（MySQLと同様に文書化）。
- 切り離しは1トランザクションです。
  1. 対象パーティションのファイルグループに、同じ構造のステージング表 `<table>_x<boundary>` を作成します（構造の作り方は未決事項5）。
  2. 同じクラスタ化索引と整列した索引を作ります。
  3. `ALTER TABLE t SWITCH PARTITION n TO staging` を実行します。
  4. `ALTER PARTITION FUNCTION f() MERGE RANGE (v)` で空になった区間を下の区間と結合し、行は移動しません（要確認）。
  5. コミットします。
  構造が一致しないステージング表は `SWITCH` が拒否します（エラー種別は要確認）。ロールバックにより何も移動しません。
- 非整列索引、索引付きビュー、スキーム外の列ストア索引がある表は切り替えられず、期限切れ処理は
  `UNSUPPORTED`（`NOT_SWITCHABLE`）です。作成は続けます。
- 切り離した表は行を保持し、PostgreSQLと同様に `ALTER SCHEMA archive TRANSFER t` と `DROP TABLE t` で
  退避・削除します。記録によりsqlappが切り離した表だけを対象にします。
- 初版では `WAIT_AT_LOW_PRIORITY`（2014以降）を使わず、`LOCK_TIMEOUT` で待機を制限します。
- 切り離しは1トランザクションで保留状態がないため、`CONCURRENTLY` と `FINALIZE` は提供しません。

### ロック、タイムアウト、識別情報 {#locks-timeouts-and-identity}

- 実行ロックは `sp_getapplock @Resource = 'sqlapp:partition:<object_id>',
  @LockMode = 'Exclusive', @LockOwner = 'Transaction', @LockTimeout = 0` です。
  戻り値が0未満なら `DEFERRED_CONCURRENT` です。
- 実行中は `SET LOCK_TIMEOUT` を設定し、終了後に戻して `@@LOCK_TIMEOUT` で再確認します。
  エラー1222は `LOCK_TIMEOUT`、JDBCクエリタイムアウトはMySQLと同じ文タイムアウト（`STATEMENT_TIMEOUT`）です。
- 時計は実行時の時計と `SYSDATETIMEOFFSET()` を `maxClockSkew` として比較します。
- 識別情報は `SERVERPROPERTY('ServerName')`、`DB_ID()`、`DB_NAME()`、
  `sys.database_recovery_status` の `database_guid` です。レプリカ間を移動するAlways On可用性グループは未決事項6です。
- 権限は表への `ALTER`、関数・スキームへの `ALTER`（`ALTER ANY DATASPACE`）、ステージング表の
  スキーマへの `CREATE TABLE` と `ALTER` です。DDL前に `HAS_PERMS_BY_NAME` で確認します。
- 名前の上限は128文字（`sysname`）です。

### 製品とバージョン {#products-and-versions}

- SQL Server 2016 SP1以降（`SqlServer2016Sp1` 以降）: 2016 SP1から全エディションでパーティションを使用できます。
  Dockerイメージは2017以降だけなので、2016 SP1は文書に基づいて有効化し、テストは2017以降で行います（未決事項7）。
- Azure SQL Database（`EngineEdition = 5`）とAzure SQL Managed Instance（`EngineEdition = 8`）は
  **実験的対応**です（実際のAzureサービスでは未検証）。両者は `ProductVersion` が `12.x` のため、
  `SqlServerPartitionApplySupport.applyProblem` は `EngineEdition` 5と8を明示的に許可し、
  オンプレミスのSQL Server 2014（`12.x`）は拒否します。`sys.database_recovery_status` が使えないか空なら、
  `identify` は `SERVERPROPERTY('ServerName')` + `DB_NAME()` を使います。
  Azure SQL Databaseには `PRIMARY` ファイルグループだけがあります。

## 実装箇所 {#implementation-places}

- `sqlapp-core-sqlserver`: `SqlServerPartitionDdlFactory`、`SqlServerPartitionInspector`、
  `SqlServerPartitionApplySupport`。DDLは可能な箇所で `SqlServer2005AlterPartitionFunctionFactory` の
  `SPLIT` と `MERGE
  RANGE` を再利用します（ALTER経路の再利用に関するTODOを参照）。
- `sqlapp-core`: MySQL由来の上限だけのパーティション、不足区間、デフォルト行移動は既存です。
  新しいのは番号としてのパーティション（区間は関数境界）と、1トランザクションで新しい表を残す切り離しです。
- リーダー: `SqlServer2005PartitionFunctionReader` と `SqlServer2005PartitionSchemeReader` が関数とスキームを、
  テーブルリーダーがスキームとキー列を返します。

## テスト {#tests}

- 単体: キー認識、`RANGE LEFT` と共有関数の拒否、境界計画、デフォルト行数、切り離し手順。
- SQL Server 2017、2019、2022、2025のDocker: 型ごとの計画・作成、空および非空の最後の区間の分割、
  ロック保持（1222）、クエリタイムアウト、セッションの `LOCK_TIMEOUT` の復元、実行ロック、
  `SWITCH` と `MERGE` による期限切れ処理（行・索引・`object_id` の維持）、構造不一致のステージング表、
  退避・削除、接続切断。

## 決定事項 {#decisions}

メンテナーが2026-12-19に決定しました。

1. `RANGE RIGHT` だけを対象とし、`RANGE LEFT` は理由付きの `UNSUPPORTED` とします。
2. 他表と共有する関数は `UNSUPPORTED` です。更新中にデッドロックを招くため共有を推奨せず、lintで警告します（TODO参照）。
3. 新区間のファイルグループは最後の区間と同じを既定とし、ポリシーの `fileGroup` で変更できます。
4. 非空の最後の区間はMySQLと同じ扱いです。既定は `DEFAULT_PARTITION_HAS_ROWS` で停止し、
   `moveRows` と `maxRows` を明示したときだけ移動します。`TOP (maxRows + 1)` で数えます。
5. `SWITCH PARTITION` 用の表は、読み取ったモデルからDialectの `CREATE TABLE` と索引ファクトリーで作ります。
   正確な構造の検証は、トランザクション内の `SWITCH` に任せます。
6. 可用性グループでは `database_guid` + `DB_NAME()` を主要識別情報とし、AGフェイルオーバー後も記録を照合します。
   `SERVERPROPERTY('ServerName')` は情報用メタデータで、`database_guid` がnullなら代替にも使います。
7. 最低バージョンは文書に基づくSQL Server 2016 SP1です。Docker検証は2017以降（2017、2019、2022、2025）で行います。
