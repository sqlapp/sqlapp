# TiDB Dialect（実験的） {#tidb-dialect-experimental}

`sqlapp-core-tidb` は TiDB 7.5 LTS 以降の 7.x と 8.x に対応します。
TiDB 7.4 以前と 9.x は非対応です。単一プロセス構成のコンテナテストは
TiDB v8.5.4 と v7.5.6 で成功しています。[検証](#validation)を参照してください。

## 使い方 {#use}

ほかの sqlapp アーティファクトと同じバージョンの `dev.sqlapp:sqlapp-core-tidb` を追加します。
このモジュールは `sqlapp-core-mysql` の Schema モデル、リーダー、SQL ファクトリーを再利用します。
接続には MySQL Connector/J を使います。このモジュールの依存関係には含まれません。

```java
Dialect dialect = DialectResolver.getInstance().getDialect(connection);
// Offline: supply the TiDB release, not the MySQL version the server reports.
Dialect offline = DialectResolver.getInstance().getDialect("TiDB", 8, 5, null);
```

Dialect オプション `mysql.tinyInt1Mapping` は MySQL と同じように使えます。

`TiDb75`（TiDB 7.5）は `MySql801` を継承します。TiDB は MySQL 8.0.11 を報告し、
CHECK 制約、不可視インデックスキーと関数インデックスキー、ロール、式デフォルトを受け付けます。
ただし MySQL 8.0.19 の行エイリアス `INSERT ... AS alias ON
DUPLICATE KEY UPDATE` は受け付けないため、マージとアップサートには `VALUES()` を使います。
`TiDb76`（TiDB 7.6 以降の 7.x と 8.x）は `TiDb75` を継承し、メタデータの読み取りだけが異なります。
TiDB 7.6 では `TIDB_CHECK_CONSTRAINTS` が追加され、`DEFAULT_GENERATED` が報告されます。

### 識別 {#identification}

MySQL Connector/J は製品名 `MySQL` と、たとえば `8.0.11-TiDB-v8.5.4` のような
完全なサーバーバージョンを報告します。識別処理はこの文字列から TiDB のリリースを読み取り、
クエリを発行しません。自動コミットと MySQL 製品名のキャッシュも変更しません。
非対応リリースの TiDB サーバーでは、明確なエラーになります。

## TiDB 固有のモデル {#tidb-specific-model}

| Specifics キー | オブジェクト | 意味 |
| --- | --- | --- |
| `tidb_clustered` | 主キー制約 | `CLUSTERED` または `NONCLUSTERED`。`TABLES.TIDB_PK_TYPE` から読み取り、キーのリストの後に生成します。サーバーの既定値は `tidb_enable_clustered_index` に依存するため、常に記録します。 |
| `tidb_auto_random` | BIGINT 主キー列 | `AUTO_RANDOM` のシャードビット数と、省略可能な範囲ビット数（`5` または `4, 40`）。`TABLES.TIDB_ROW_ID_SHARDING_INFO` から読み取ります。 |
| `SHARD_ROW_ID_BITS` | テーブル | 同名のテーブルオプション。`TABLES.TIDB_ROW_ID_SHARDING_INFO` から読み取ります。 |

この3項目はすべて、テーブルと同じ `information_schema.TABLES` クエリで取得します。
認識できないシャーディング記述は捨てずに、読み取りエラーにします。

## 対応している相違点 {#differences-handled}

| TiDB の動作 | 対応 |
| --- | --- |
| ストアドファンクション、プロシージャ、トリガー、イベントがない | 読み取りません。作成すると `UnsupportedOperationException` になります。 |
| INVISIBLE 列と空間型がない | 列名を示して生成エラーにします。 |
| `FULLTEXT`、`USING HASH`、`DESC` のキー要素は受理された後で無視される | 異なるインデックスの作成を防ぐため、生成エラーにします。他製品からの HASH は除去します（`keepsIndexType`）。 |
| CHECK 制約が `TABLE_CONSTRAINTS` に載らない | 7.6 以降は `TIDB_CHECK_CONSTRAINTS` から1クエリで取得します。7.5 は [TiDB 7.5 のテーブル単位の文](#per-table-statements-on-tidb-75)を参照してください。TiDB は `ENFORCED` 状態を報告しません。 |
| 7.5 の式デフォルトでは `COLUMNS.EXTRA` に `DEFAULT_GENERATED` がない | [TiDB 7.5 のテーブル単位の文](#per-table-statements-on-tidb-75)を参照してください。 |
| `GLOBAL_VARIABLES` が空で `performance_schema.global_variables` もない | SESSION 専用変数を除いて、`information_schema.VARIABLES_INFO`（`CURRENT_VALUE`）から設定を読み取ります。 |
| `PRIMARY` という名前の主キーが拒否される | 主キーに制約名を付けずに生成します。MySQL と TiDB はどちらもその名前を破棄します。 |
| `CREATE SEQUENCE` | `information_schema.SEQUENCES` から1クエリで読み取り、`NOCACHE`、`NOCYCLE`、`COMMENT`、`ALTER SEQUENCE ... RESTART WITH` を生成します。シーケンスは BIGINT であり、他のデータ型はエラーにします。次の値は `NEXT VALUE FOR seq` で取得します。 |

### TiDB 7.5 のテーブル単位の文 {#per-table-statements-on-tidb-75}

TiDB 7.5 には次の2点を取得するカタログクエリがないため、
一括メタデータ取得規則の例外として、以下の処理を行います。

- **CHECK 制約。** `CHECK_CONSTRAINTS` にはテーブル名がなく、同一スキーマで CHECK 名が重複できます。
  `CHECK_CONSTRAINTS` に制約があるスキーマでは、各ベーステーブルに `SHOW CREATE TABLE` を実行し、
  DDL に ``CONSTRAINT `name` CHECK (clause)`` が正確に含まれるテーブルに制約を割り当てます。
  CHECK 制約がないスキーマでは1クエリです。
- **式デフォルト。** `DEFAULT (uuid())` とリテラル `DEFAULT 'uuid()'` は `COLUMNS` では同じに見えます。
  関数呼び出しの形のデフォルトを持つテーブルに限り、`SHOW CREATE TABLE` を1回実行して区別します。

TiDB 7.6 以降では、どちらの文も不要です。

## 制限事項 {#limitations}

- **CHECK 制約には `tidb_enable_check_constraint = ON` が必要です。**
  既定の `OFF` では、TiDB は CHECK 制約を解析して黙って破棄します。
  Dialect は DDL 生成時にこの設定を確認できません。CHECK 制約を持つモデルからテーブルを作る前に有効にしてください。
- **シーケンスの現在位置は読み取りません。** `information_schema.SEQUENCES` は定義を持ちますが、次の値は持ちません。
  再作成すると開始値から始まります。データのコピー後にモデルの `lastValue`（`RESTART WITH` として生成）を設定するか、
  `SELECT SETVAL(seq, n)` を実行してください。
- MariaDB と同様に、権限とロールは読み取りますが生成しません。
- パーティション保守と行パージ（`planMaintenance` / `applyMaintenance`）は無効です。
  MySQL 実装が使う `INFORMATION_SCHEMA.INNODB_TABLES` と `sql_log_bin` が TiDB にないためです。
- Transform モデル（`executeMigrationModels`）は提供しません。
- `PRE_SPLIT_REGIONS`、配置ポリシー、TTL、TiFlash レプリカ、`AUTO_ID_CACHE` はモデル化していません。
- TiKV/PD クラスターと TiDB Cloud は未検証です。テストは単一の unistore プロセスで実行します。

## バルクデータ {#bulk-data}

MySQL のバルク挿入（`LOAD DATA LOCAL INFILE`。接続には `allowLoadLocalInfile=true` が必要）と
ステージングを使うバルクアップサートを、次の2点を変更して再利用します。

- TiDB は `LOAD DATA` の列リストと `SET` 句の両方に同じ列を書くと拒否します。
  そのため、中断ガードを持つ先頭列はユーザー変数経由で読み取ります。
- TiDB には `CREATE TABLE ... SELECT` がないため、一時ステージングテーブルは対象列の型
  （`COLUMNS.COLUMN_TYPE` と照合順序）を1クエリで取得して宣言します。

TiDB のローカル一時テーブルは実行中のトランザクションをコミットしないため、
呼び出し元のトランザクション内でアップサートを実行できます。

## 検証 {#validation}

```shell
./gradlew :sqlapp-core-tidb:test
./gradlew :sqlapp-core-dialect-test:tidbCompatibilityTest
# Other image: -PtidbTestImage=pingcap/tidb:v7.5.6
```

2番目のコマンドは使い捨ての `pingcap/tidb:v8.5.4` コンテナ（unistore ストレージ）を起動して
`tidb_enable_check_constraint` を有効にします。各テストクラスは専用データベースを作成・削除します。
クエリなしの識別、メタデータと再生成 DDL を介した型、テーブル単位のインデックス読み取り、
カタログ全体の読み取り、テーブルの再作成（クラスタリング、AUTO_RANDOM、SHARD_ROW_ID_BITS、
UNIQUE、CHECK、FK、プレフィックス・関数・不可視インデックス、生成列、式デフォルト）、
Schema モデルからのビューとシーケンスの再作成、再作成した制約の適用、バルク挿入とアップサート、
インデックスを拒否する根拠となるサーバーの動作を検証します。

| 日付 | イメージ | コマンド | 結果 |
| --- | --- | --- | --- |
| 2026-12-26 | `pingcap/tidb:v8.5.4` | `tidbCompatibilityTest` | 9件成功 |
| 2026-12-26 | `pingcap/tidb:v7.5.6` | `tidbCompatibilityTest -PtidbTestImage=pingcap/tidb:v7.5.6` | 9件成功 |

### 日本語 {#日本語}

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
