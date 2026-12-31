# TiDB Dialect（実験的） {#tidb-dialect-experimental}

`sqlapp-core-tidb` は TiDB 7.5 LTS 以降の 7.x と 8.x に対応します。
TiDB 7.4 以前と 9.x は非対応です。TiDB v8.5.4 と v7.5.6 の検証構成は
[検証](#validation)を参照してください。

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
| CHECK 制約が `TABLE_CONSTRAINTS` に載らない | 7.6 以降は `TIDB_CHECK_CONSTRAINTS` から1クエリで取得します。7.5 は [TiDB 7.5 のテーブル単位の文](#per-table-statements-on-tidb-75)を参照してください。カタログには `ENFORCED` がないため、CHECK を持つ各テーブルの SHOW CREATE から取得します。 |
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

TiDB 7.6 以降は、1回のカタログクエリで CHECK を持つテーブルを特定した後、
各テーブルに `SHOW CREATE TABLE` を1回実行して有効状態を読み取ります。
対応する一括カタログではこの状態を取得できないためです。CHECK がないテーブルでは追加クエリは不要です。
7.5 では、既に取得している DDL から有効状態も読み取ります。どちらの経路でも、
無効な CHECK を `enforced=false` として保持し、`NOT ENFORCED` を生成します。
有効状態の変更には `ALTER CHECK` を使います。有効化では既存データが検証され、失敗する場合があります。
検証状態が不明な場合は、不明のまま保持します。
7.6 以降の式デフォルトにはテーブル単位の文は不要です。

## 制限事項 {#limitations}

- **CHECK 制約には `tidb_enable_check_constraint = ON` が必要です。**
  既定の `OFF` では、TiDB は CHECK 制約を解析して黙って破棄します。
  Dialect は DDL 生成時にこの設定を確認できません。CHECK 制約を持つモデルからテーブルを作る前に有効にしてください。
- **シーケンスの現在位置は読み取りません。** `information_schema.SEQUENCES` は定義を持ちますが、次の値は持ちません。
  再作成すると開始値から始まります。データのコピー後にモデルの `nextValue`（`RESTART WITH` として生成）を設定するか、
  `SELECT SETVAL(seq, n)` を実行してください。
- 明示的に許可された使い捨てクラスターがないため、TiDB Cloud は未検証です。

### 保守と Transform {#maintenance-and-transform}

パーティション保守は範囲パーティションの作成、デフォルトパーティションの分割、
`DROP PARTITION` による直接期限切れ削除に対応します。デタッチ・アーカイブ・テーブル廃止には
`tidb.assumeWritesStopped=true` と後述の運用条件が必要です。
既定では、最下位パーティションの削除に単純な非 NULL キー列が必要です。
TiDB では削除中の NULL キーの並行挿入を排除できないため、NULL 許容キーや式キーには行パージを使ってください。
行パージは件数を制限した削除、外部キーの安全確認、TiDB のトランザクションタイムアウトを使い、
MySQL のバイナリログ設定を使いません。保守には悲観的トランザクションが必要です。

ネイティブのクラスター識別子を読み取れないリリースでは、Dialect オプション
`tidb.maintenanceClusterId` に、このクラスター固有の安定した識別子を設定してください。
計画と実行の全接続で同じ値を使い、複製したクラスターには再利用しないでください。
識別子がなければ実行を拒否します。保守の名前付きロックは SQL ノード間で共有されます。
TiDB の最小タイムアウトにより、非ブロッキングの取得試行でも最大1秒待つ場合があります。

TiDB は `CREATE TABLE ... SELECT` に対応しないため、Transform モデルは一時ステージを明示的に宣言します。
管理対象テーブル、ビュー、増分モデルには共通の所有権・事前確認・公開の安全確認を適用します。
モデルには副作用のない SELECT 式が必要です。TiDB のメタデータ導出では関数が評価される場合があるため、
ロック、シーケンスの変更、セッション代入、スリープ、ベンチマーク、実行可能な SQL コメントは導出前に拒否します。
一時ステージには TiDB のローカル一時テーブルの上限が適用されます。
Serializable 分離は非対応です。Repeatable read には TiDB のスナップショット分離を使います。
TiDB が拒否するため、JDBC の読み取り専用ヒントは設定しません。

Transform の実行では `replacement=AUTO` または `DELETE` と、1〜3600 秒の整数秒の
`lockTimeout`（既定は3秒）を指定できます。セッションは `tidb_txn_mode=pessimistic` が必要です。
実行前に `innodb_lock_wait_timeout` を保存し、終了時に復元します。全モデルの出力表と
tree step の書込み表について、一定の順序でクラスター共通の名前付きロックを取得します。
ロック競合時は公開前に失敗し、セッション設定を復元します。このアドバイザリーロックは
sqlapp の実行間を調整するもので、アプリケーションの書込みや外部からの並行 DDL は排除しません。
暗黙にコミットする `TRUNCATE` は拒否します。

Java/YAML の tree steps は既存の表への `APPEND` と `REPLACE` に対応します。
各ステップの削除と書込みは1つの DML トランザクションで公開します。
`REPLACE` は子表から親表の順に削除し、書込み対象外からの参照外部キーと対象表間の循環を拒否します。
ステップが失敗するとその変更をロールバックし、先に公開したモデルとステップはコミット済みのまま残ります。
構造再構築（`rebuildStructure=true`）は、宣言した列の変更とテーブル・ビュー間の種類変更に対応します。
`reviewModels` は実行前に、対象オブジェクトのインデックス、CHECK 制約、列コメント、権限を報告します。
CHECK 情報は通常の TiDB リーダーを使い、7.5 では文書化済みのテーブル単位の例外を適用します。
権限はネイティブの権限テーブルから読み取ります。参照される外部キーがあれば、再構築前に拒否します。

TiDB にはビュー依存関係カタログがありません。既存ビューは保持し、選択した管理対象ビューを計画順に再構築します。
定義を1クエリで読み、未選択の依存候補ビューを実行前後にビューごとに1回の `EXPLAIN` でコンパイルします。
TiDB に一括コンパイル API がないため、オブジェクト単位検証の意図的な例外です。
名前が現れるだけではビューを削除・拒否しません。既に利用不能なビューと、副作用の可能性があるビューは未検証として報告します。
保持したビューが実行前は利用できたのに実行後に失敗する場合、公開の詳細を伴って実行を失敗させ、ロックと設定を解放します。
DDL は非トランザクショナルで、先行する変更はコミット済みの場合があります。再試行前に出力と系譜を確認してください。
外部の書込みと DDL は呼出し側で調整してください。

### 拡張物理オプション {#extended-physical-options}

Dialect オプション `tidb.readExtendedTableOptions=true` を設定すると、
一括カタログだけでは得られない物理オプションを読み取ります。既定値は false です。
この明示的な経路では、対応する全リリースで要求されたベーステーブルごとに
`SHOW CREATE TABLE` を1回発行します。定義を一括取得する実用的なカタログがないための意図的な例外です。
TiFlash レプリカ設定には対象を絞った一括クエリを1回、カタログ読み取りでは配置ポリシーに追加1回発行します。

| Specifics キー | オブジェクト | 意味 |
| --- | --- | --- |
| `AUTO_ID_CACHE` | テーブル | 自動 ID のキャッシュサイズ。 |
| `PRE_SPLIT_REGIONS` | テーブル | リージョンの事前分割数。 |
| `tidb_ttl_column`, `tidb_ttl_interval`, `tidb_ttl_unit` | テーブル | TTL 列と正の整数間隔、単位。非対応の間隔式は明確なエラーにします。 |
| `TTL_ENABLE`, `TTL_JOB_INTERVAL` | テーブル | TTL の有効状態と実行間隔。有効な TTL は再生成後も有効です。 |
| `PLACEMENT_POLICY` | テーブル | 配置ポリシーへの参照。 |
| `tidb_placement_policy.<name>` | カタログ | 配置ポリシー定義。スキーマオブジェクトより先に生成します。 |
| `tidb_tiflash_replicas`, `tidb_tiflash_labels` | テーブル | 要求レプリカ数と配置ラベル。別の ALTER 文として生成します。一時的なレプリカ準備状態はモデル化しません。 |

スキーマ差分では、TTL、Auto ID キャッシュ、行 ID シャーディング、配置ポリシー、TiFlash の変更に
個別の ALTER 文を生成します。検証処理は CREATE と共通です。
`TTL_ENABLE='OFF'` やレプリカ数ゼロのように、変更後の値を明示してください。
置換値を指定せずに物理設定を削除する操作と、既存テーブルの `PRE_SPLIT_REGIONS` の変更は、
黙って無視せずにエラーにします。設定の削除・リセットには、確認済みの明示的な DDL を使ってください。

名前付きインデックスや制約の置換は、DROP と ADD を別々の文に分けます。
TiDB は、同じオブジェクトへの両操作を1つの ALTER 文で実行できません。
DDL は文ごとにコミットされるため、ADD が失敗するとオブジェクトがない状態になります。
再試行する前に DB を確認し、残りの差分を生成し直してください。
クラスタ化された主キー、またはクラスタ化状態が不明な主キーの置換には、確認済みの明示的なテーブル再構築が必要です。

テーブル単体の再作成では、参照先の配置ポリシーが先に存在する必要があります。
TiFlash レプリカの作成には稼働中の TiFlash ストアが必要です。
別クラスターに再生成 DDL を適用する前に、TTL と配置オプションを確認してください。

## バルクデータ {#bulk-data}

MySQL のバルク挿入（`LOAD DATA LOCAL INFILE`。接続には `allowLoadLocalInfile=true` が必要）と
ステージングを使うバルクアップサートを、構文の変更と外部キーの安全対策を加えて再利用します。

- TiDB は `LOAD DATA` の列リストと `SET` 句の両方に同じ列を書くと拒否します。
  そのため、中断ガードを持つ先頭列はユーザー変数経由で読み取ります。
- TiDB には `CREATE TABLE ... SELECT` がないため、一時ステージングテーブルは対象列の型
  （`COLUMNS.COLUMN_TYPE` と照合順序）を1クエリで取得して宣言します。
- TiDB のネイティブロードは外部キーを検証しません。外部キーがある対象には
  `AUTO` で JDBC バッチを使います。`NATIVE` の明示指定は、
  整合性検証を迂回せず、対処方法を示すエラーにします。アップサートのステージには
  JDBC ロードを使い、対象への反映時に制約を検証します。

TiDB 7.5 のネイティブロードは、ローカル一時テーブルへのロードでも実行中のトランザクションを
コミットする場合があります。対応リリース全体で安全性を守るため、トランザクションが開いている場合と
`useTransaction=true` の場合は `AUTO` で JDBC バッチを使い、`NATIVE` の明示指定を拒否します。
トランザクションを使わないネイティブロードは引き続き使えますが、失敗時に一部の行が残る場合があります。
ステージングアップサートにはトランザクションを維持する JDBC 経路を使います。

## シーケンス採番と権限管理 {#sequence-allocation-and-security}

シーケンス作成時に `cacheSize` を省略すると CACHE 句を生成せず、DB の既定値を使います。
`0` または `1` は `NOCACHE`、それより大きい値は明示的な `CACHE` サイズになります。
従来は未指定の場合も `NOCACHE` を生成していました。

`SequenceGenerator` は再帰 CTE で、実際に発行されたシーケンス値を最大 1000 件ずつ取得します。
1 以外の増分、降順、キャッシュによる欠番、循環、上限到達に対応し、計算で値を補いません。
大きい要求は複数クエリに分け、0 件の要求では SQL を実行しません。
サーバーの再帰上限は要求するバッチ件数を許容する必要があります。
上限を下げた場合は、値を捏造せずエラーになります。

SQL ファクトリーレジストリーは、ネイティブパスワードによるユーザーの作成・削除、
ロールの作成・削除、所属の追加・取り消し、テーブル／ビュー権限、
対応するグローバル権限の SQL を生成します。アカウントにはユーザー名とホスト名の両方が必要です。
組み立てには `MySqlAccount.name(user, host)` を使えます。
アカウントのメタデータも、ユーザー名だけでなくこの完全な識別子を使います。
**TiDB の Schema モデルと XML のユーザー名が変わります。**
古いモデルを再利用する前に、名前による検索と保存済みのアカウント名を更新してください。
認証情報は読み取りません。ユーザー作成には `User.setPassword(...)` で空でない平文パスワードを明示する必要があり、
`CREATE USER ... IDENTIFIED WITH
mysql_native_password AS '<verifier>'` を生成します。メタデータや XML は認証情報を供給せず、
認証・ロック・有効期限・既定スキーマなどのオプションは別途明示的な DDL で指定します。
明示的なテーブルリネームは `ALTER TABLE ... RENAME TO ...` を生成します。

TiDB の `TABLE_PRIVILEGES` は空の互換表の場合があるため、テーブル権限は `mysql.tables_priv` から
1 クエリで取得します。グローバル権限はアカウント数によらず 3 クエリです。
権限列を調べ、認証情報の列を除いて `mysql.user` の権限フラグを取得し、
`mysql.global_grants` を読み取ります。
グローバル SQL 生成は、対応するテーブル権限に加え、CREATE USER/ROLE、DROP ROLE、PROCESS、RELOAD、
SHOW DATABASES、SUPER、USAGE と、動的権限 ROLE_ADMIN、SYSTEM_VARIABLES_ADMIN、CONNECTION_ADMIN に対応します。
それ以外の権限名は無視せず、生成時に失敗します。

ロール所属の `WITH ADMIN OPTION` は非対応で、指定すると失敗します。
通常の所属 SQL は追加のみです。既定のロールを復元する場合は、レジストリーから
`MySqlGrantRoleMemberFactory` を取得し、各受領者の直接の所属をすべて含む
`createRestoreSql(completeMemberships)` を呼び出します。
含めた受領者の既定ロール集合だけを置き換えます。
ロールの検出対象は所属または既定ロールに使われているものです。
未使用のロールは、ロックされたユーザーアカウントと確実には区別できません。

[列権限](https://docs.pingcap.com/tidb/stable/column-privilege-management/)には TiDB 8.5.6 以降が必要です。
`TiDb856` は `mysql.columns_priv` を結合した 1 クエリで読み、列権限の付与・取り消しを生成します。
古い Dialect には列権限リーダーがなく、列権限 SQL を拒否します。
JDBC からはパッチ番号まで識別します。オフライン解決でも、例えば
`getDialect("TiDB", 8, 5, 6)` のようにパッチ番号を渡してください。
8.5 のパッチ番号が不明な場合、列権限は無効のままです。
TRIGGER 権限はすべての版で拒否します。

## 健全性検査と索引の利用状況レポート {#health-check-and-index-usage-reporting}

`checkDatabaseHealth` は TiDB 7.5 以降で `HLT001` と `HLT002` に対応します。
`information_schema.COLUMNS` と `information_schema.TABLES` から `AUTO_INCREMENT` 列を読み取ります。
TiDB はカタログにシーケンスの現在位置を公開しないため、`information_schema.SEQUENCES` の
ユーザーシーケンスは判定不能として報告されます。TiDB には `DISABLE KEYS` の索引がなく、
`TABLE_CONSTRAINTS.ENFORCED` も報告しないため、`HLT004` と `HLT009` は非対応です。

`reportIndexUsage` は TiDB 7.5 以降に対応します。`information_schema.CLUSTER_TIDB_INDEX_USAGE` は
TiDB 8.0 で導入されたため、TiDB 7.5 では重複と冗長な索引だけを報告します。
TiDB 8.0 以降では、`CLUSTER_TIDB_INDEX_USAGE` と `CLUSTER_INFO` からクラスター全体の読み取り回数、
最終アクセス時刻、ノード起動時刻を取得します。索引ごとのサイズと書き込み回数は取得できないため不明のままです。
カウンターは定期的に同期され（`performance.index-usage-sync-lease`）、TiDB ノードの再起動でリセットされます。

## スロークエリーレポート {#slow-query-reporting}

既存の高水準タスク `reportSlowQueries` から、現在選択中のデータベースについて、
クラスター全体の `CLUSTER_STATEMENTS_SUMMARY_HISTORY` を読み取ります。
ノード・プラン・リソースグループをダイジェスト単位で集計し、ナノ秒をミリ秒に変換します。
対象ウィンドウに完全に収まる、収集済みの完了区間だけを使い、
現在の区間や境界に重なる区間は除外します。保存済みの完了区間がなければ明示的に失敗します。

レポートのソースは `TIDB_STATEMENTS_SUMMARY`、集計方式は区間集計です。
公開 enum と JSON にこの値が追加されます。
保存期間、退避、内部文の設定、ノードごとの収集設定で実行が欠け得るため、常に `complete: false` です。
件数制限を指定しても、全体の文数と計測時間を保持します。
ソースが利用不可、収集が無効、権限不足の場合は失敗し、収集を有効化したり統計をリセットしたりしません。
Cloud の一部の構成ではソースが公開されておらず、Cloud は未検証です。

正規化済みの `DIGEST_TEXT` だけを選び、サンプル SQL やプランは読みません。
出力前にさらにマスクし、エスケープモードが曖昧な場合や未完のトークンがある場合は SQL 本文を伏せます。
バッククォートの識別子は、マスク後の表示でも引用識別子として残します。
本文を要求しない場合はダイジェスト本文も取得しません。
CPU 時間と論理ページ読み取り数は取得できないため、不明のままです。
同一クラスターのベースライン比較には、取得可能なネイティブの識別子か
`tidb.maintenanceClusterId` が必要です。識別子が不明でも区間の重複検査は省略しません。
収集・保存の仕様は[文のサマリーテーブル](https://docs.pingcap.com/tidb/v7.5/statement-summary-tables/)を参照してください。

## 書き込み排他に関する残りの制限 {#remaining-write-fencing-limits}

交換による切り離し、切り離した成果物のアーカイブ・削除、トランザクションによるステージングからの置換は、
Dialect オプション `tidb.assumeWritesStopped=true` を明示した場合だけ利用できます。既定は無効です。
これは呼出し側の宣言で、ロック、書込み検知、アプリ停止命令ではありません。

計画やステージングの開始前に、対象表に対する他の書込みと外部 DDL を全 SQL ノードで停止してください。
アプリ、バッチ、CDC・レプリケーション適用、TTL ジョブ、他の sqlapp 実行も含みます。
実行中の書込みトランザクションの終了を待ち、実行・検証・後始末・再試行・復旧が完了するまで停止を維持します。
結果が不明な場合は記録と実際の状態を照合してから書込みを再開してください。
sqlapp はこの運用上の前提を検証できず、実験的なテーブルロックも取得しません。

計画・実行・復旧で使う全ターゲット接続に同じオプションを適用します。
例えば、ターゲット DataSource が返す接続を次のように設定します。

```java
SqlappConnection connection = new SqlappConnection(jdbcConnection);
connection.setDialectOptions(Map.of(
    "tidb.assumeWritesStopped", "true",
    "tidb.maintenanceClusterId", "my-cluster-1"));
```

パーティション保守には従来どおり操作の許可と永続的な実行記録も必要です。
切り離しでは前提のマーカーを記録し、同じ構造の空表を作成してパーティション定義を除き、交換後に空になった元パーティションを削除します。
TiDB のネイティブな表・パーティション ID で交換前後を区別するため、空パーティションでも再交換しません。
既存の切り離し先を使う再開は記録に対応する最終化に限り、想定外の非空表では停止します。
成果物の処理には記録済みの物理 ID を使い、依存候補ビューを検証できない場合はアーカイブ・削除を拒否します。
DDL は個別にコミットされるため、中断時には最終化や手動照合が必要な成果物が残る場合があります。

`STAGED_REPLACE` は共通の検証済みステージング処理を使います。
子表からの DELETE、親表からの INSERT、最終検証を1つのターゲットトランザクションで行います。
表構造・インデックス・権限を保持して行を置換し、スキーマ自体は原子的に変更しません。
`JDBC_BATCH` と外部キー検査が有効な悲観的セッションを使ってください。
`tidb_batch_commit=OFF` と `tidb_dml_batch_size=0` が必要で、原子性を失うバッチ設定は拒否します。
コミット前の失敗ではターゲット DML をロールバックし、ステージングの証跡を保持します。
コミット未確認時には従来の復旧規則を適用します。
計画と実行 SQL には外部の停止を宣言する `DO 0` コメントを記録します。これは何もしないマーカーで、排他ロックではありません。

このオプションがなければ切り離し・成果物処理・ステージングからの置換は利用できません。
直接期限切れ削除と行パージは従来の安全条件を維持します。
TiDB の[テーブルロック](https://docs.pingcap.com/tidb/v7.5/sql-statement-lock-tables-and-unlock-tables/)は
実験的機能で、この機能は有効化も利用もしません。

## 検証 {#validation}

```shell
./gradlew :sqlapp-core-tidb:test
./gradlew :sqlapp-core-dialect-test:tidbCompatibilityTest
# Other image: -PtidbTestImage=pingcap/tidb:v7.5.6
# PD/TiKV: -PtidbTestTopology=tikv
# PD/TiKV, two SQL nodes and TiFlash: -PtidbTestTopology=tiflash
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

上の履歴は当初の9件のテストを対象としています。拡張したテストには、JDBC CRUD、自動生成キー、
ツリー、ファイルインポート、トランザクション内のロード失敗、メタデータのクエリ数、
パーティション保守、行パージ、Transform、物理オプションも含まれます。
クラスター専用テストでは、選択した構成に応じて第2の SQL ノードと TiFlash による実読み取りを使います。

| 日付 | 拡張テスト | 結果 |
| --- | --- | --- |
| 2026-12-26 | `tidbCompatibilityTest -PtidbTestTopology=tiflash` on v8.5.4 | 71件成功、3件スキップ、失敗0件 |
| 2026-12-26 | `tidbCompatibilityTest -PtidbTestTopology=tiflash -PtidbTestImage=pingcap/tidb:v7.5.6` | 71件成功、3件スキップ、失敗0件 |

どちらの拡張実行も PD、TiKV、2つの SQL ノード、TiFlash を含みます。
スキップ対象は、シーケンスを使う JDBC キー、タイムゾーン付き監査型、任意のインポート計測です。
当初の TiDB 単体テストは16件成功しました。メインチェックアウトでの並行作業との干渉を避けるため、
分離したソースコピーで検証しました。

2026-12-27 に TiDB 単体テスト全25件が成功しました。
対象を絞った `TiDbTransformIntegrationTest` は、`pingcap/tidb:v8.5.4` と
`pingcap/tidb:v7.5.6` で各19件すべて成功しました。
`tidbCompatibilityTest -PtidbTestTopology=tikv` を実行し、イメージは `-PtidbTestImage` で指定しました。
両実行とも PD/TiKV と2つ目の SQL ノードによるロック競合、階層データの置換・追記・ロールバック、
外部キーの安全確認を含みます。Transform に絞った実行で、互換性テスト全体の再実行ではありません。

構造再構築の検証（2026-12-27）では、`TiDbStructuralRebuildTest` の全5ケースが
`pingcap/tidb:v7.5.6` と `pingcap/tidb:v8.5.4` で成功しました。
喪失内容のレビュー、既存ビューの保持と選択ビューの再構築、テーブル・ビュー間の種類変更、
増分モデルの全件再構築時の系譜、参照外部キー、保持ビューが利用不能になった場合の後始末を検証しました。
v8.5.4 の最終実行では、PD/TiKV と2つ目の SQL ノードで既存の Transform 19ケースもすべて成功しました。

Cloud 検証は明示的な `tidbCloudCompatibilityTest` タスクで行います。
使い捨てデータベースを作成・削除し、メタデータ、バルク、JDBC クライアントを検証します。
環境変数 `SQLAPP_TIDB_CLOUD_JDBC_URL`、`SQLAPP_TIDB_CLOUD_USER`、
`SQLAPP_TIDB_CLOUD_PASSWORD`、`SQLAPP_TIDB_CLOUD_ALLOW_DESTRUCTIVE_TESTS=true` が必要です。
JDBC URL にはデータベース名を含めず、`sslMode=VERIFY_IDENTITY` を指定してください。
使い捨てクラスターの CHECK 制約は事前に有効にしてください。テストはグローバル設定を変更しません。
タスクは準備済みですが、Cloud での実行はまだ行っていません。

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
  `SHOW CREATE TABLE`をテーブルごとに発行します(一括取得規則の例外)。7.6以降でもCHECKの有効状態を取得するため、CHECKを持つテーブルごとに発行します。
- **設定とバルク。** 設定は`VARIABLES_INFO`から読み取ります。`LOAD DATA`の先頭列はユーザー変数経由で読み込み、
  アップサートのステージング表は対象表の列型から宣言します(TiDBに`CREATE TABLE ... SELECT`がないため)。
- **シーケンス。** `information_schema.SEQUENCES`から1クエリで読み取ります。次の値は取得できないため、
  再作成したシーケンスは開始値から始まります。データ移行後は`nextValue`(`RESTART WITH`)または
  `SETVAL`で進めてください。
- **追加対応。** パーティション保守、行パージ、Transform、
  `PRE_SPLIT_REGIONS`・配置ポリシー・TTL・TiFlashレプリカ、
  ユーザー作成/削除(`CREATE USER`/`DROP USER`)、テーブルリネーム、
  データベースヘルスチェック(`checkDatabaseHealth`)、
  インデックス使用状況レポート(`reportIndexUsage`)に対応します。
  詳細と制限は上の各節を参照してください。TiDB Cloudの実機検証は対象外です。
