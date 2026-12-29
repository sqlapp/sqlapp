# sqlapp Gradle サンプル

Java 25 と Gradle 9.8.1 を使う独立したビルドです。本体のサブプロジェクトには
含まれず、このディレクトリだけコピーして利用できます。
`build.gradle.kts` と `settings.gradle.kts` でKotlin DSLを使用します。
旧 `sqlapp-gradle-example` から必要な入力ファイルを取り込みました。
ローカル設定・DB・生成物・エクスポート済みデータは含みません。

まず `.\gradlew.bat tasks --all` でタスクを確認してください。
公開プラグインとDialectは `gradle.properties` の `sqlappVersion` に統一しています。

DBタスクはこのディレクトリから実行してください。接続設定例のJDBC URLは
プロセスの作業ディレクトリからの相対パスなので、別の場所から `-p` を指定して
実行するとローカルDBの配置先が変わります。

同梱の架空の受注管理SQLを試すには、接続設定例
`src/main/config/dataSource.properties.example` を
`src/main/config/local/dataSource.properties` にコピーし、
`.\gradlew.bat mkdirTest migration` を実行します。ローカルHSQLDBが作成されます。
次に `exportSchemaXml` で出力したXMLを確認し、
`schemas/baseline/catalog.xml` にコピーしてから `generateHtmlDocs` を実行します。

`migrationDown` はテーブルを削除し、`mvSchemaXml` はベースラインを置換します。
入力を確認して必要なタスクだけ実行してください。変換タスクは元ファイルを保持します。

スキーマ変更を設計するには、[sqlapp Desktop](../../sqlapp-swing/README.md#schema-designer)の
Schemaデザイナーで**Open project**を選び、このディレクトリを開きます。ベースラインが
`schemas/design/catalog.xml` にコピーされるので、それを編集します。
`./gradlew generateDesignDiffSql` で、DBに接続せずにベースラインから設計への差分SQLを
`src/main/sql/generated` に出力します。テーブルや列の名前変更は、宣言しない限り
DROPとADDになります。デザイナーは名前変更を `schemas/design/catalog.renames.yaml` に
記録します。そのファイルが存在し、選択したプラグインが `renameDetection` と
`renamesFile` を備えている場合、`generateDesignDiffSql` は自動的に `EXPLICIT`
でそのファイルを読み込みます。
[名前変更の宣言](../../docs/gradle-plugin/column-renames.md)を参照してください。

スキーマ変更のリスク診断は `diagnoseDdlRisk` で試せます。DBに接続せず、架空の
`src/main/ddl-risk/before.xml` と `after.xml` を比較し、
`build/reports/ddl-risk/` に JSON と Markdown のレポートを出力します。
`policy.yaml` では意図した2件の削除を理由付きで許可しているため、残りの警告では
ビルドは失敗しません。このタスクは sqlapp 0.95.0 以降で使えます。それより古い
`sqlappVersion` では設定ブロックは何もしません。

## Javaのツリーステップを使うTransform

`executeMigrationModels` は `src/transform/models.yaml` をPostgreSQLで実行します。
SQLモデルが架空の旧システムの受注明細から有効な行を選び、Javaのツリーステップ
`transform.BuildOrders` がsqlappから渡される `JdbcTreeDataSession` で受注と
その明細を書き込み、別のモデルが受注を集計します。ステップは
`src/transform/java` にある普通のJavaソースで、`src/main/java` のジェネレーター
拡張と同じくこのビルドがコンパイルし、コンパイルしたクラスを `stepClasspath`
でタスクに渡します。`BuildOrders.java` を編集してタスクを再実行すると、Gradleが
先にコンパイルし直します。ロジックを変えたときはYAMLのステップの `version` も
変えてください。

1. 使い捨てのPostgreSQLデータベースで `psql -f src/transform/postgres-setup.sql`
   を実行します。`transform_demo` スキーマを削除して作り直します。
2. `src/main/config/transform-dataSource.properties.example` を
   `src/main/config/local/transform-dataSource.properties` にコピーし、URLと
   ユーザーを合わせます。パスワードは環境変数 `SQLAPP_TRANSFORM_PASSWORD` から
   読みます。
3. `./gradlew executeMigrationModels` を実行します。

このタスクは専用のPostgreSQLランタイムを使うので、`db` には依存しません。
ステップのクラスは `compileOnly` の `sqlapp-core` に対してコンパイルします。
sqlappのクラスは実行時にsqlappが提供し、`stepClasspath` に含めてはいけない
ためです。YAMLのツリーステップは sqlapp 0.95.0 以降が必要です。それより古い
`sqlappVersion` では設定ブロックは何もしません。

ローカル開発版を試す場合は、まずsqlappのチェックアウトのルートで次を実行し、
プラグイン・マーカー・この例が使うモジュールを署名なしでMavenローカルへ公開します。

```shell
./gradlew --init-script examples/gradle/gradle/publish-local.init.gradle publishForExample
```

その後、この例で `-PuseLocalSqlapp=true -PsqlappVersion=0.96.0` を指定します。
バージョンはチェックアウトの `gradle.properties` の `version` に合わせてください。

`copyLib` は依存ライブラリを `libs/` に同期し、古いファイルを除去します。
`deploy` はそのタスクを実行し、`cleanLib` はディレクトリを明示的に削除します。
`generateData` は同梱Java拡張をコンパイルして読み込みます。データ変換の
TOML出力は非対応です。

`generateData` が読む設定は既定で `xlsx` のみです。変換タスクは元ファイルを
保持します。変換後のYAMLを使うには `-PgeneratorFormat=yaml` を指定します。
指定可能な値は `xlsx`、`yaml`、`json`、`toml`（データ出力ではなく生成設定）です。
同じ設定が複数形式で存在しても、選択した形式だけを実行します。不正な形式や
対象ファイルがない場合は、DBに接続する前にエラーになります。

DBに接続せずに確認するには、次を実行してください。

```shell
./gradlew --init-script gradle/verify-example.init.gradle copyLib deploy verifyExample
```

## コード整形

このディレクトリから次を実行します。

```shell
./gradlew spotlessApply
./gradlew spotlessCheck
```

Spotless 8.12.0とktfmt 0.64を固定し、Kotlin言語スタイル・UTF-8・LF改行で整形します。
対象は `build.gradle.kts` と `settings.gradle.kts` のみです。Java、Groovy、生成物、
本体のビルドは対象に含みません。`check` と `build` は整形チェックも実行し、
CIでは `spotlessCheck` を明示的に実行します。チェックは差分を報告し、
`spotlessApply` で修正できます。初回実行時は整形ツールの依存を取得します。

詳細は [英語README](README.md) と
[タスクガイド](../../docs/gradle-plugin/README.md) を参照してください。

新しいTableOptionsメソッドを含むプラグインとcoreを組み合わせる場合、既存の
`importData` ブロックのテーブルオプションは次のようにも書けます。以前の公開版では
このサンプルと同様に既存setterを使用してください。

```kotlin
tableOptions {
    commitPerTable(true)
    dmlBatchSize(500)
    optimisticLockColumn { column -> column.name == "lock_version" || column.name == "version_no" }
}
```

## マイグレーション再生 {#migration-replay}

ローカルの組み込み HSQLDB だけを使います。上記の準備に従い、この変更を含むプラグインをローカルに公開してからリポジトリのルートで実行してください。

```shell
./gradlew -p examples/gradle replayMigrations -PuseLocalSqlapp=true
```

この例は専用の再生用 SQL を使います。[再生ガイド](../../docs/gradle-plugin/migration-replay.md)を参照してください。

同梱の版5の baseline から開始する場合は、次を実行します。

```shell
./gradlew -p examples/gradle replayMigrations -PuseLocalSqlapp=true -PreplayBaseline=true
```

通常の再生設定の後に `replay-baseline.gradle` を適用します。
意図的に無効にした、baseline に含まれる版1を実行せず適用済みとして登録し、
版10と repeatable のビューを実行します。出力は
`build/schema/replay-baseline-before.xml` です。どちらも専用のインメモリ
DB を使い、migration 拡張の接続先は参照しません。

## スカラー書式

ビルドスクリプトに`apply(from = "converters.gradle")`を追加して`./gradlew convertFormattedCsv --configuration-cache`を実行します。
架空のローカルJSONLを整形したCSVに変換し、データベースは使用しません。

## Java Entity生成 {#java-entity-generation}

`generateJavaEntities` を含むリリースのプラグインを使ってください。
`java-entities.gradle` は登録済みタスクに、同梱の架空の
`schemas/baseline/catalog.xml`、パッケージ `example.entities`、既定の出力先
`build/generated/sources/sqlapp/entities` を設定します。接続設定は読みません。

```shell
./gradlew generateJavaEntities --preview
./gradlew generateJavaEntities
./gradlew -PcompileEntities=true compileJava
```

最後のコマンドだけが生成ソースをコンパイルへ明示的に接続します。このプロパティがなければ
生成とコンパイルは独立しています。対応するsqlapp-jdbc依存も例に含めています。
警告を確認し、生成ソースを管理する場合はマニフェストもコミットしてください。
正とする側の選択、上書き、安全な再生成は[ガイド](../../docs/gradle-plugin/java-entities.md)
を参照してください。
