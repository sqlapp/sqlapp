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
| `B`、`D` | — | エラーで拒否します。`B`（`dolphin`拡張によるMySQL互換）は`"name"`形式の識別子を受け付けず（`CREATE TABLE "MixedCase"`は構文エラー）、`\|\|`で連結しないため、PostgreSQLのSQL生成は動作しません。7.0.0-RC3の`D`（SQL Server互換、7.0のみ）データベースでは、セーブポイントを使ったTransformの実行の後、次の`BEGIN`が`ReleaseCurrentSubTransaction: unexpected state STARTED`で失敗し、サーバーが接続を閉じます |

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
| 型 | `nvarchar2`の長さ。符号なしの`TINYINT`（0〜255）を`UTINYINT`として扱います | — |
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

## 生成キーと履歴スナップショット {#generated-keys-and-history-snapshots}

- データロード後、`serial`列と、`LARGE SEQUENCE`を含むスキーマのシーケンスを、インポートしたキーより後の値から
  再開させます。openGaussには`pg_sequence`カタログがないため、シーケンス自体から状態
  （`last_value`、`is_called`、`increment_by`）を読み取り、`setval`で再開位置を設定します。
  スキーマを指定しないシーケンスは検索パスから探します。
- 集合ベースのSCD2履歴スナップショットは、ソース行をセッションの一時表にステージングします。
  openGaussは`ON COMMIT DROP`を拒否するため、ステージング表は`ON COMMIT PRESERVE ROWS`を使い、
  スナップショット自身のトランザクションの後に削除します。呼び出し側が所有するトランザクションでは、
  セッションが終わるまで残ります。

## Transformモデル {#transform-models}

sqlapp Transformは、`PG`データベース、Oracle互換（`A`）データベースと`C`データベースで、PostgreSQLと同じ実行モデルで動作します。Runnerが所有する1つのトランザクション、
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

- 構造の再構築（`rebuildStructure`）は、PostgreSQLと同じく出力と依存する管理ビューを実行の中で削除して作り直します。
  後で失敗すると、それらもロールバックされます。openGaussの表はすべてストレージオプション`orientation=row`と
  `compression=no`を記録しており、新しい表にも同じ値が付くため、レビューは`fillfactor`などそれ以外のオプションだけを
  失われるものとして報告します。
- Tree Stepsはモデルの間に同じトランザクションの中で実行されます。`REPLACE`は書き込む表を`DELETE FROM ONLY`で
  削除し、行レベルセキュリティ（`enable_rowsecurity`オプション）、トリガー、ルール、継承の子表、またはステップが
  書き込まない表からの外部キーがある表は拒否します。

どちらも5.0.0、6.0.0、7.0.0-RC3の`PG`、`A`、`C`データベースで検証しています。

## テスト {#tests}

```shell
./gradlew :sqlapp-core-opengauss:test
./gradlew :sqlapp-core-dialect-test:openGaussCompatibilityTest
```

モジュールのテストにデータベースは不要です。互換性タスクは使い捨てコンテナーを起動し、md5認証に切り替え、
テストユーザーとPostgreSQL互換のデータベースを作成し、終了後にコンテナーを停止します。
[統合テストガイド](../sqlapp-core-dialect-test/README.md#opengauss-compatibility)を参照してください。
