# sqlapp-core-opengauss {#sqlapp-core-opengauss}

sqlapp用のopenGauss Dialectです。`sqlapp-core-postgres`（openGaussはPostgreSQL 9.2.4のフォークのため、
`Postgres92`系統）を基にし、openGaussが異なる部分だけを上書きします。

## 検証済みの範囲 {#verified-scope}

| openGauss | イメージ | 結果 |
|---|---|---|
| 5.0.0 | `opengauss/opengauss:5.0.0` | 使い捨てコンテナー、`openGauss50CompatibilityTest` |
| 6.0.0 | `enmotech/opengauss:6.0.0` | 使い捨てコンテナー、`openGauss60CompatibilityTest` |
| 7.0.0-RC3 | `opengauss/opengauss-server:7.0.0-RC3.B025` | 使い捨てコンテナー、`openGauss70CompatibilityTest` |

openGaussプロジェクトは6.0のイメージを公開していないため、6.0.0はopenGaussのパートナーであるEnmotechの
イメージで検証しています。このイメージの既定の`postgres`データベースは`A`ではなく`PG`で、MOTエンジンには
`SYS_NICE`ケーパビリティが必要です。

openGauss-lite、分散構成、openGaussを基にした製品（MogDB、GaussDB、Vastbaseなど）は
実行していません。5.0より前のリリースは拒否します。

## 接続と解決 {#connection-and-resolution}

`sqlapp-core-postgres`が宣言済みのPostgreSQL JDBCドライバーを使ってください
（`42.7.11`で検証）。このドライバーもopenGauss JDBCドライバーも、製品名`PostgreSQL`、バージョン
`9.2.4`を返します。このバージョンに限り、Resolverは`SELECT pg_catalog.version()`を実行します。
バナーが`(openGauss `で始まる場合は、さらに`SHOW sql_compatibility`を実行し、データベースのモードに
応じたDialectを選びます。それ以外のPostgreSQLバージョンは、これらの問い合わせなしで従来どおりに解決します。

| `sql_compatibility` | Dialect | 違い |
|---|---|---|
| `PG` | `OpenGauss` | PostgreSQLの動作 |
| `C`（Teradata互換） | `OpenGauss` | PostgreSQLの動作です。識別子、空文字列、`\|\|`、除算、`date`、キャストは`PG`と同じ動作です。5.0.0、6.0.0、7.0.0-RC3の`C`データベースで、メタデータとTransformのテストスイートを実行しています |
| `A`（`CREATE DATABASE`の既定値） | `OpenGaussA` | `DATE`列は`pg_catalog.date`として作成します。このモードでは`date`が`timestamp(0)`を意味するためです。文字列型の列では空文字列がNULLとして格納され、`\|\|`はOracleと同様にNULLを無視します。データ転送とインポートは`emptyStringIsNull()`でこれを扱います |
| `B`（MySQL互換） | `OpenGaussB` | `dolphin`拡張が必要です。openGauss 6.0と7.0は新しい`B`データベースにこれをインストールします。ない場合はデータベースを拒否します。識別子はバッククォートで囲み、型と既定値はMySQLのものです。[MySQL互換（`B`）データベース](#mysql-compatible-b-databases)を参照してください |
| `D` | — | エラーで拒否します。7.0.0-RC3の`D`（SQL Server互換、7.0のみ）データベースでは、セーブポイントを使ったTransformの実行の後、次の`BEGIN`が`ReleaseCurrentSubTransaction: unexpected state STARTED`で失敗し、サーバーが接続を閉じます |

openGaussから読み取ったSchemaモデルには、製品名`openGauss`、openGaussのリリース、
`opengauss.sqlCompatibility` Dialectオプションを記録します。このため、後でSchema XMLから生成するSQLも、
接続なしで同じDialectを使います。メタデータ読み取りには、サーバーが返すPostgreSQL 9.2のバージョンを引き続き使います。

製品名を明示すればオフラインでも解決できます。openGaussのリリースを指定し、
オプションで別のモードを指定しない限り`PG`データベースとして解決します。

```java
Dialect pg = DialectResolver.getInstance().getDialect("openGauss", 7, 0, null);
Dialect oracleMode = DialectResolver.getInstance().getDialect("openGauss", 7, 0, null,
        Map.of("opengauss.sqlCompatibility", "A"));
```

接続がある場合、オプションはデータベースと照合します。一致しなければ上書きではなくエラーになります。

PostgreSQL JDBCドライバーを使う場合のサーバー要件:

- openGauss 5.0が既定で有効にしているopenGaussのsha256認証は使えません。md5を使ってください
  （`password_encryption_type=1`または`0`、`pg_hba.conf`にmd5の行を追加し、ユーザーのパスワードを再設定します）。
- 既定の拡張問い合わせモードでは文を`;`で分割するため、Oracle形式のプロシージャーやパッケージ本体が壊れます。
  sqlappでそのようなルーチンを作成するときは、URLに`preferQueryMode=simple`を追加してください。

openGauss JDBCドライバー（`org.opengauss`）は検証していません。一括COPYには
`org.postgresql`ドライバーが必要です。

## MySQL互換（`B`）データベース {#mysql-compatible-b-databases}

`B`データベースでは、`dolphin`拡張がSQLをMySQLと同じように解釈します。`"text"`は文字列、
識別子はバッククォートで囲み、`||`は論理和、`#`はコメントの開始です。openGauss 6.0と7.0は`B`データベースの作成時に
dolphinをインストールします。5.0のイメージにはdolphinがなく、dolphinのない`B`データベースは、誤った構文で読み取るのではなく
エラーで拒否します。6.0.0（`dolphin` 4.0）と7.0.0-RC3（`dolphin` 5.2）で検証しています。

dolphin 4.0はセッションの既定値が異なります。`dolphin.lower_case_table_names`が`1`のため、表名はバッククォートで囲んでも
小文字で格納されます（列名は大文字小文字を保ちます）。また`dolphin.sql_mode`に`ansi_quotes`と`pipes_as_concat`が含まれるため、
`"name"`は識別子、`||`は連結です。sqlappはどちらでも動作します。モデルのSQLと利用者自身のSQLはセッションの設定に従います。
6.0では、新しい`B`データベースへの最初の接続を初期ユーザーが行う必要があり、その接続でdolphinが読み込まれます。それまでサーバーは
ほかのユーザーを`Please use the original role to connect B-compatibility database first`で拒否します。

| 対象 | 動作 |
|---|---|
| 識別子 | バッククォートで囲みます。囲まない名前は小文字です。 |
| 型 | `TINYINT`は符号付きです。`TINYINT/SMALLINT/INT/BIGINT UNSIGNED`は`UTINYINT`から`UBIGINT`です。`DATETIME(n)`はタイムゾーンなしのタイムスタンプ、修飾のない`TIMESTAMP`はタイムゾーン付きのタイムスタンプです。`BINARY`、`VARBINARY`、`BLOB`系の型、`YEAR`、`JSON`、値を持つ`ENUM`と`SET`に対応しています。 |
| 列 | `AUTO_INCREMENT`は自動採番列として読み取り、`AUTO_INCREMENT`として書き戻します。`CURRENT_TIMESTAMP(n)`の既定値と`ON UPDATE CURRENT_TIMESTAMP(n)`を保持します。列と表のコメントを読み取ります。 |
| 制約とインデックスの名前 | dolphinは指定された名前を、バッククォートで囲んでも小文字で書き込みます。したがって、表`Order`の`Order_pkey`のように大文字を含む名前はサーバーが付けたものです。DDLではこれを省き、サーバーに同じ名前を付け直させます。 |
| 式 | 既定値の変換はMySQLに従います。`CONCAT`はNULLの引数があるとNULLを返し、`LENGTH`はバイト数を数え、`/`は切り捨てず、`\|\|`による連結はありません。 |
| スキーマの変更 | 列はMySQLと同じく、`ADD COLUMN`と`MODIFY COLUMN`に`NOT NULL`、`DEFAULT`、`AUTO_INCREMENT`、`ON UPDATE`、`COMMENT`を含む完全な定義を書いて追加・変更します。dolphinの`ALTER COLUMN ... TYPE`は`NOT NULL`を外し、`ENUM`や`ON UPDATE`を変更できません。値が変わる`ENUM`と`SET`は、dolphinが無名のenum型どうしを変換できないため、いったん`TEXT`を経由します。行が使っている値は残す必要があります。制約、インデックス、コメント、シーケンスはPostgreSQLと同じように変更します。 |
| ルーチンとトリガー | 読み取りと再作成に対応しています。作成には`preferQueryMode=simple`を使ってください。既定の拡張クエリモードでは、ドライバーが`;`で文を分割します。 |
| 一括挿入とupsert | 他のモードと同じく、上記のすべての型で`COPY`と`MERGE`によるupsertを使います。 |
| 生成キー | `AUTO_INCREMENT`列はMySQLと同じく、取り込んだキーの後から自動的に続きます。sqlappはさらに`ALTER TABLE ... AUTO_INCREMENT = n`で引き上げます。その列のシーケンスは`setval`を拒否するためです。 |
| Transform | モデルのSQLはMySQLの構文で書き、書かれたとおりに実行します。[Transformモデル](#transform-models)を参照してください。 |

sqlappのdolphinへの対応:

- sqlappのカタログクエリはPostgreSQL向けに書かれています。`B`データベースでは各クエリを、`"name"`を`` `name` ``に書き換え、
  `quote_ident`と`format`を`pg_catalog.format`として呼び、`dolphin.sql_mode`に`pipes_as_concat`を加えて実行し、
  終了後に設定を元に戻します。
- dolphinは`gsql`以外のクライアントに真偽値を`1`と`0`で送り、そのとき定義を出力する関数（`pg_get_expr`、
  `pg_get_constraintdef`など）は`true`の定数を`false`と書き出します。そのためカタログクエリは`application_name=gsql`で実行して
  終了後に元に戻し、その真偽値の列では`1`を真として読み取ります。
- ドライバーが16進テキストを復号するのは`bytea`だけです。上記のバイナリ型はsqlappが復号します。
- 転送とバルク移行が使うドライバー自身のメタデータクエリ（`DatabaseMetaData.getTables`、`getColumns`、`getPrimaryKeys`、
  `getIndexInfo`）は、`ansi_quotes`と`pipes_as_concat`を加えて実行し、終了後に元に戻します。`getImportedKeys`、
  `getExportedKeys`、`getCrossReference`のドライバーのクエリはdolphinの予約語を使うため、sqlappが`pg_constraint`を
  読み取り、同じ列を返します。

7.0.0-RC3での既知の制限:

- `application_name`が`gsql`でないセッションでは、dolphinは`CREATE TABLE ... AS SELECT true`の真偽値の定数を`false`として
  格納します。計算した真偽値と`INSERT ... SELECT`は正しく格納されます。sqlapp自身の文はこれを回避しますが、
  ドライバー経由で実行する独自のSQLは回避されません。
- バッククォートで囲んだ名前に大文字を含む``CREATE TABLE s.`Name` AS SELECT``は構文エラーになり、
  ``COMMENT ON VIEW s.`Name` ``はビューを小文字の名前で探します。sqlappはこれらの文を`ansi_quotes`と`"Name"`で実行します。
- dolphinはスキーマ名をバッククォートで囲んでも、シーケンスや関数を小文字のスキーマに作成するため、
  大文字を含むスキーマにはこれらを置けません。スキーマ名は小文字にしてください。

バッククォート付きのネイティブ型名は、列やルーチン引数への格納と Schema XML の往復で、大文字小文字・エスケープされたバッククォート・内部空白を保持します。
B モードでの複合型の完全な読み取りは、dolphin に完全な定義を組み立てさせず、既存の SQL ファクトリーが使う属性と照合を保持します。
enum・domain・配列の属性を含む複合型の一覧取得、XML の往復、DDL 再作成は、OpenGaussRoutineMetadataDockerTest により 6.0.0 と 7.0.0-RC3 で検証しています。
このテストでは、PG/B の両モードで、25 個のルーチンの読み取りにつき型カタログの問い合わせが一回となることも確認しています。

## 読み取りと再作成の対象 {#what-is-read-and-recreated}

共通のPostgreSQLモデルを使い、openGauss固有の次の内容を追加します。

| オブジェクト | 動作 | Specificsキー |
|---|---|---|
| 表のストレージ | すべての`reloptions`（`orientation`、`compression`、`storage_type`、`fillfactor`など）。`WITH (...)`として書き戻します | `opengauss.storageOptions` |
| パーティション表 | `pg_get_tabledef`から得た`PARTITION BY ...`句全体。RANGE、LIST、HASH、INTERVAL、サブパーティション、`ENABLE ROW MOVEMENT`を含みます | `opengauss.partitionClause` |
| パーティション表の索引 | `GLOBAL`、または`LOCAL(PARTITION ...)`句。グローバル索引の隠しキー`tableoid`は列として扱いません | `opengauss.indexPartitioning` |
| マテリアライズドビュー | `gs_matview.ivm`が設定されている場合は`CREATE INCREMENTAL MATERIALIZED VIEW`。内部の`mlog_`/`matviewmap_`表は除外します | `opengauss.incremental` |
| 生成列 | `GENERATED ALWAYS AS (...) STORED`（`pg_attrdef.adgencol`） | — |
| プロシージャー | 完全なDDLを`definition`に格納します（gsqlの`/`終端は除きます）。`ROUTINE_KIND=PROCEDURE` | — |
| 型 | `nvarchar2`の長さ。符号なしの`TINYINT`（0〜255）を`UTINYINT`として扱います。`JSONB` | — |
| シノニム | `pg_synonym`から読み取り、`CREATE OR REPLACE SYNONYM name FOR schema.object`で作成します。参照先が変わった場合はその場で置き換えます | — |
| パッケージ（`A`データベース） | 仕様部と本体（初期化ブロックを含む）を`gs_package`から、`AUTHID DEFINER`または`CURRENT_USER`付きの完全な`CREATE OR REPLACE PACKAGE [BODY]`文として再構成します。パッケージのルーチンは関数として読み取りません | — |
| 行レベルセキュリティのポリシー | `pg_rlspolicy`から`CREATE ROW LEVEL SECURITY POLICY ... AS PERMISSIVE/RESTRICTIVE FOR ... TO ... USING (...)`として読み取り、表の後に作成します。表が行レベルセキュリティを適用するかどうかは、表の`enable_rowsecurity`と`force_rowsecurity`ストレージオプションです | `postgres.schemaObjects.v1` |

`serial`列は、PostgreSQL 10以降と同じく、`nextval`の既定値とスキーマのシーケンスとして読み取ります。

読み取らないもの: パーティション句に含まれる内容を超えるパーティション単位のストレージや表領域。
Oracle互換（`A`）データベースでは、Oracleの型名はPostgreSQLの格納型として読み取ります
（`varchar2`は`VARCHAR`、`number`は`NUMERIC`、`date`は`TIMESTAMP(0)`）。

パッケージには注意点が2つあります。

- openGaussにはパッケージのDDLを返す関数がないため、sqlappは`gs_package`が保持するソースの形式から文を再構成します。
  認識できない形式のソースは、推測で文を作らずに読み取りを失敗させます。
- 仕様部を置き換えると本体は削除されます。スキーマの差分で仕様部だけが変わる場合も、sqlappは続けて本体を作り直します。
  また、openGaussは`END name`で空白を含むパッケージ名を受け付けないため、そのようなパッケージは再作成できません。

プロシージャーと同じく、パッケージはPostgreSQLドライバーの`preferQueryMode=simple`で作成してください。

## 一括挿入とupsert {#bulk-insert-and-upsert}

- 挿入にはPostgreSQLの`COPY`を使います。
- openGaussには`ON CONFLICT`がありません。upsertは行をステージング表にコピーしてから
  `MERGE INTO ... ON (key columns)`を実行します。どの一意キーにも反応する`ON DUPLICATE
  KEY UPDATE`は使いません。別の一意キーでの衝突は、行を更新せずに文の失敗になります。
- `MERGE`には`ON CONFLICT`のような同時挿入の保証がありません。2つのセッションが同じ新しいキーを
  挿入すると、一意制約違反で失敗することがあります。バッチを再試行するか、同じキーへの書き込みを直列化してください。
- ステージングによるアトミックな表の置き換えは、行レベルセキュリティを持つ表を拒否します。
  openGaussはこれを`enable_rowsecurity`ストレージオプションとして記録します。
- openGaussは`SERIALIZABLE`を`REPEATABLE READ`（トランザクション全体で1つのスナップショット）として実行します。
  そのため、Transferの検証と段階的置き換えは`REPEATABLE READ`で読み取ります。

## 1行のMERGE {#single-row-merge}

`SqlType.MERGE`は、1行分のバインド値に対する同じ`MERGE`を生成します。openGaussはここでVALUESの並びを受け付けないため、
ソース行はSELECTです。各値は列の型にキャストします。文字型は長さを付けないので、長すぎる値は切り詰められずに失敗します。
10進数と日時は精度を付けます。付けないと`B`データベースが小数部を落とすためです。

`OpenGaussMergeTest`で、5.0.0、6.0.0、7.0.0-RC3の`PG`、`A`、`B`、`C`データベースに対して実行しました
（`B`にはdolphinが必要で、5.0.0のイメージにはありません）。

## 生成キーと履歴スナップショット {#generated-keys-and-history-snapshots}

- データロード後、`serial`列と、`LARGE SEQUENCE`を含むスキーマのシーケンスを、インポートしたキーより後の値から
  再開させます。openGaussには`pg_sequence`カタログがないため、シーケンス自体から状態
  （`last_value`、`is_called`、`increment_by`）を読み取り、`setval`で再開位置を設定します。
  スキーマを指定しないシーケンスは検索パスから探します。
- 集合ベースのSCD2履歴スナップショットは、ソース行をセッションの一時表にステージングします。
  openGaussは`ON COMMIT DROP`を拒否するため、ステージング表は`ON COMMIT PRESERVE ROWS`を使い、
  スナップショット自身のトランザクションの後に削除します。呼び出し側が所有するトランザクションでは、
  セッションが終わるまで残ります。`B`データベースでは、dolphinが大文字を含むバッククォートの名前への
  `CREATE TABLE ... AS SELECT`を拒否するため、ステージング表の名前を小文字にします。6.0.0と7.0.0-RC3で検証しています。

## Transformモデル {#transform-models}

sqlapp Transformは、`PG`データベース、Oracle互換（`A`）データベース、MySQL互換（`B`）データベースと`C`データベースで、PostgreSQLと同じ実行モデルで動作します。Runnerが所有する1つのトランザクション、
モデルごとのセーブポイント、出力ごとのトランザクションスコープのアドバイザリーロック、`COMMENT ON`による管理マーカー
（`sqlapp-opengauss-transform:1`）を使います。`VIEW`、`TABLE`、`INCREMENTAL`の各モデルと、
`TRUNCATE`（既定）または`DELETE`による置き換えに対応しています。openGaussで異なる点は次のとおりです。

- 出力ロックは`pg_try_advisory_xact_lock`で取得し、`lockTimeout`（既定は3秒）が経過するまで再試行します。
  別の実行の出力を待つ時間がこれを超えると、ロック競合として失敗します。`lockwait_timeout`を設定できるのはシステム管理者だけなので、
  ロールに権限がある場合に限りトランザクションに設定します。その場合は表ロックの待機もこの値で制限され、それ以外の場合はサーバーの設定に従います。
- openGauss 5.0には集約の`FILTER`句がないため、使用しません。
- `to_regclass`がないため、既存の出力は`pg_class`から名前で探します。行レベルセキュリティ（`enable_rowsecurity`オプションまたは
  `pg_rlspolicy`のポリシー）、パーティション表、継承、格納生成列、トリガー、ルール、所有シーケンスを持つ出力は、
  PostgreSQLと同様に対象外です。
- ステージング表はセッションの一時表で、モデルごとに削除します。ロールバックされたモデルでは、他のDDLと一緒に削除されます。
- `INSERT ... ON CONFLICT`がないため、増分モデルは`MERGE INTO ... ON (primary key)`でマージします。
  出力ロックによりsqlappの実行どうしは排他されますが、同時に別のプログラムが同じ新しいキーを挿入すると、
  一意制約違反でMERGEが失敗することがあります。
- トランザクション証跡には`txid_current()`を記録しますが、openGaussには過去のトランザクションの結果を返す関数がないため、
  確認応答のなかったコミットは照会できません。そのため、確認応答を失った後に再開したマイグレーションパイプラインは、
  MODELSステップを引き継がずにモデルを作り直します。再開しない場合は、出力とそのマーカーを確認してください。
- モデルのクエリはデータベース自身の意味で実行されます。`A`データベースでは空文字列はNULL、`date`は`timestamp(0)`で、
  `varchar(n)`へのキャストは切り詰めます。sqlappの損失値チェックは長さも比較するため、短すぎる宣言列は引き続き報告されます。
- `B`データベースでは、モデルのSQLはMySQLの意味を保ちます。`"x"`は文字列、`||`は論理和です。dolphin向けに書き換えるのは
  sqlapp自身のカタログクエリだけで、そのたびにセッションの設定を元に戻します。モデルのクエリから作るステージング表を含め、
  sqlapp自身の文は`application_name=gsql`で実行します。それ以外のセッションでは、dolphinは`CREATE TABLE ... AS SELECT`の
  `true AS flag`のような真偽値の定数を`false`として格納するためです。dolphinの`TRUNCATE`と`DELETE`には`ONLY`がないため、
  行はこれを付けずに置き換えます。継承の子表を持つ出力はもともと拒否します。`TABLE`、`VIEW`、`INCREMENTAL`の各モデル、
  構造の再構築、Tree Stepsは6.0.0と7.0.0-RC3で検証しています。

- 構造の再構築（`rebuildStructure`）は、PostgreSQLと同じく出力と依存する管理ビューを実行の中で削除して作り直します。
  後で失敗すると、それらもロールバックされます。openGaussの表はすべてストレージオプション`orientation=row`と
  `compression=no`を記録しており、新しい表にも同じ値が付くため、レビューは`fillfactor`などそれ以外のオプションだけを
  失われるものとして報告します。
- Tree Stepsはモデルの間に同じトランザクションの中で実行されます。`REPLACE`は書き込む表を`DELETE FROM ONLY`で
  削除し、行レベルセキュリティ（`enable_rowsecurity`オプション）、トリガー、ルール、継承の子表、またはステップが
  書き込まない表からの外部キーがある表は拒否します。

どちらも5.0.0、6.0.0、7.0.0-RC3の`PG`、`A`、`C`データベースと、6.0.0、7.0.0-RC3の`B`データベースで検証しています。

## 行パージ {#row-purge}

行パージ（`planMaintenance` と `applyMaintenance` の `rowPurge`）は、`OpenGaussRowPurgeSupport` と
`OpenGaussMaintenanceSessionSupport` によって PostgreSQL の `ctid` の方式を使います。すべての互換モードで使えます。
PostgreSQL との違いは次のとおりです。カタログの問い合わせは `ROWS FROM` の代わりに `unnest` を使います。
パーティション表は `pg_class.parttype` で見分けます。数えるのは有効な `btree` と `ubtree` のインデックスだけです。
openGauss には `lock_timeout` がないので、`lockTimeout` は `lockwait_timeout` と `update_lockwait_timeout` を設定し、
行ロックの待ちは `YY003` で終わります。`||` が `OR` で真偽値が `1` として返る `B` データベースのために、共通の SQL は
`concat()` を使い、真偽値を文字列として読みます。`OpenGaussRowPurgeTest` と `OpenGaussARowPurgeTest` は 5.0.0、6.0.0、7.0.0-RC3 で、
`OpenGaussBRowPurgeTest` は 6.0.0 と 7.0.0-RC3 で（5.0 には dolphin がないので飛ばします）、`OpenGaussCRowPurgeTest` は 7.0.0-RC3 で成功しました。
openGauss 5.0 と `B` データベースには表の継承がないので、そのテストはそこでは飛ばします。[行パージのガイド](../docs/gradle-plugin/row-purge.md)を参照してください。

## テスト {#tests}

```shell
./gradlew :sqlapp-core-opengauss:test
./gradlew :sqlapp-core-dialect-test:openGaussCompatibilityTest
```

モジュールのテストにデータベースは不要です。互換性タスクは使い捨てコンテナーを起動し、md5認証に切り替え、
テストユーザーとPostgreSQL互換のデータベースを作成し、終了後にコンテナーを停止します。`OpenGaussBIntegrationTest`と
`OpenGaussBTransformIntegrationTest`のために`B`データベースも作成します。`dolphin`のないサーバーでは、そのデータベースが拒否されることだけを確認します。6.0ではそのデータベースをdolphin 5の既定値に
設定し、1つのテストをセッションにdolphin 4の既定値を設定して実行します。
[統合テストガイド](../sqlapp-core-dialect-test/README.md#opengauss-compatibility)を参照してください。
