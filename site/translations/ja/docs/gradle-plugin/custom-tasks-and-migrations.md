# カスタムタスクとバージョン管理された移行 {#custom-tasks-and-versioned-migrations}

[タスクガイド](README.md) · [ランタイムと接続のセットアップ](getting-started.md)

このガイドでは、カスタム タスクの登録、データ エクスポート、ファイル変換、SQL の実行について説明します。移行の拡張、計画、チェックサム、障害回復、および環境の比較には、[バージョン付きの SQL 移行](versioned-migrations.md) を使用します。

プラグインは、タスク ガイドにリストされている名前を登録します。他のパブリック タスク クラスは、プロジェクト固有の名前で登録できます。以下のすべてのタスク タイプは `dev.sqlapp.gradle.plugins` にあります。プラグインを適用すると、それらのクラスが Groovy ビルド スクリプトで使用できるようになります。

コンパニオンの例では、`exportData`、`importData`、`toExcel`、`toJson`、`toYaml`、`toCsv`、`generateDataConfig`、`generateData`、およびいくつかのクエリ タスクを登録します。ソースの場所と対応するドキュメントについては、[プロジェクトマップの例](example-project.md) を参照してください。

Excel 生成テンプレート、柔軟な値ルール、大規模なテスト データセットの JDBC バッチ ロードについては、[テストデータ生成ガイド](../data/test-data-generation.md) を参照してください。

## テーブルデータのエクスポート {#export-table-data}

```groovy
import dev.sqlapp.gradle.plugins.ExportDataTask

tasks.register('exportCustomerData', ExportDataTask) {
    dataSource {
        jdbcUrl = providers.environmentVariable('SQLAPP_JDBC_URL')
        username = providers.environmentVariable('SQLAPP_DB_USER')
        password = providers.environmentVariable('SQLAPP_DB_PASSWORD')
    }
    includeSchemas.add('public')
    includeTables.add('customer')
    outputDirectory = layout.buildDirectory.dir('data/customer')
    outputFileType = 'csv'
    csvEncoding = 'UTF-8'
}
```

`./gradlew exportCustomerData` を実行します。このタスクは、構成されたデータベースからテーブル データを読み取ります。また、より特殊なエクスポート ニーズに対応するため、`excludeSchemas`、`excludeTables`、`fetchSize`、`sheetName`、`useSchemaNameDirectory`、および `converters` も公開されています。変換動作については、[コンバーター](../data/converters.md) を参照してください。エクスポートされた行は、[スキーマガイド](schema-sql-and-html.md) のメタデータのみのワークフローとは異なります。

## 保存したデータファイルを変換する {#convert-saved-data-files}

型指定された Parquet のエクスポート/インポートおよび変換の場合は、`outputFileType = 'PARQUET'` を使用します。サポートされている型、精度チェック、依存関係の影響については、[Parquet データ ファイル](../data/parquet.md) を参照してください。

```groovy
import dev.sqlapp.gradle.plugins.ConvertDataTask

tasks.register('convertDataToJson', ConvertDataTask) {
    directory = layout.projectDirectory.dir('data/input')
    outputDirectory = layout.buildDirectory.dir('data/json')
    outputFileType = 'json'
    jsonIndentOutput = false
    recursive = false
    removeOriginalFile = false
}
```

`./gradlew convertDataToJson` を実行します。 `directory` は入力ディレクトリを識別します。 `outputDirectory` は宛先を識別します。 `includes` および `excludes` は、ディレクトリ タスクの基本クラスから継承された入力ファイル パターンのリストです。このタスクは、JDBC 接続を使用せずに、サポートされているデータ ファイルを変換します。この例では、ソース ファイルを明示的に保持します。

`jsonIndentOutput`のデフォルトは`true`です。JSONオブジェクトをコンパクトにするには`false`を指定します。
保存済みデータの変換では、どちらの設定でも配列の行区切りに改行を使用します。
`GenerateHtmlDocsTask`と`UpdateDictionariesTask`でも設定できます。
この設定はGradle Configuration Cacheに対応しています。YAMLとTOMLの整形は
このJSON用の設定とは独立しています。

## スカラー変換の設定 {#scalar-converter-settings}

保存済みデータの変換とエクスポートでは、宣言的な変換設定を指定できます。
保持するのは設定値と実装クラスのみで、実行時に独立したレジストリを生成するため、
Configuration Cacheに対応します。

```groovy
converters {
    date { outputPattern = 'uuuu/MM/dd' }
    timestamp { outputPattern = 'uuuu/MM/dd HH:mm:ss' }
    booleanValues { trueString = 'true'; falseString = 'false' }
    string { trim = 'BOTH' }
    number { outputPattern = '#,##0.00'; locale = 'en-US'; roundingMode = 'HALF_UP' }
    forType(BigDecimal) { outputPattern = '0.000' }
    // Optional: a public no-argument converter with scalar setter parameters.
    register(String, dev.sqlapp.data.converter.StringConverter, [useIntern: 'true'])
}
```

適用順は既定値、カテゴリ設定、型ごとの上書き、独自登録です。
独自登録は指定した型の変換器を置き換えます。プリミティブ型も変更する場合は別に登録します。
型ごとの上書きは標準で登録されている型が対象です。それ以外の型は独自登録を使用します。
同じ対象型の重複登録はエラーです。数値とBooleanのカテゴリ設定は対応するプリミティブ型にも適用します。
日付はLocalDateとSQL Date、時刻はLocalTime、OffsetTime、SQL Time、日時はLocalDateTime、
OffsetDateTime、ZonedDateTime、Instant、Date、Timestamp、Calendarが対象です。

| 設定 | 型 | 既定値と意味 |
|---|---|---|
| `outputPattern` | `Property<String>` | 未指定なら既存の日付・時刻または数値の書式を維持 |
| `inputPatterns` | `ListProperty<String>` | 空なら日時の入力書式を維持。指定すると置き換え |
| `locale` | `Property<String>` | 未指定なら既存の動作を維持。指定値はBCP 47言語タグ |
| `zoneId` | `Property<String>` | 未指定なら既存の動作を維持。日時formatterのゾーンを上書き |
| `roundingMode` | `Property<String>` | 未指定なら既存の数値formatterの丸め方を維持。それ以外はJavaの丸めモード名 |
| `trueString`, `falseString` | `Property<String>` | 未指定なら既存のBoolean出力（通常1/0）。既知の語を片側だけ設定すると対になる値を推定 |
| `trim` | `Property<String>` | 未指定なら変更なし。NONE、START、END、BOTHでU+0000からU+0020を除去 |
| `useIntern` | `Property<Boolean>` | 未指定なら変更なし。文字列の結果を任意でintern |
| `enumEmptyToNull` | `Property<Boolean>` | 未指定なら変更なし。列挙型の空値変換 |

カテゴリで利用できない設定は、対象型とプロパティを示してエラーにします。
数値の入力解析と出力は同じ書式を使用します。trim後の空文字は保持し、全角スペースは除去しません。
Booleanの出力設定で独自の入力語は追加されません。日時書式はJava DateTimeFormatterを使用します。
入力書式の設定はレジストリによる変換に適用し、ファイル形式の検出やSchemaカラムの入力解析は変更しません。

明示した変換設定は両コマンドのCSV/TSVの値の文字列表現に適用し、カラムformatterより優先します。
設定がなければ従来のカラム書式を維持します。Excelの文字列セルはレジストリを使用しますが、
Boolean・数値・日付セルは元の型と既存のExcelスタイルを維持します。
JSON、JSONL、YAML、XML、Parquetの出力は従来の型付きシリアライズを維持し、
この文字列書式とは独立しています。JSONの数値やBooleanを文字列には変更しません。

高度な生成処理には`registerFactory(TargetType, FactoryType, parameters)`を使用します。
ファクトリは`ConverterFactory`を実装し、publicな引数なしコンストラクタを持ちます。
現在のレジストリと、変更不可の文字列キー・文字列値のパラメータマップを受け取ります。
既存変換器の組み合わせや独自変換器の生成ができ、null以外の変換器を返す必要があります。
直接登録では、文字列、プリミティブ型、数値・Boolean・Characterのラッパー、列挙型、
BigDecimal、BigIntegerを受け取るpublicなsetterを使用します。
不明なsetterやオーバーロードされたsetterはエラーです。それ以外の型はファクトリを使用してください。
プラグインが提供する実装はクラスリテラル、タスクの実行時クラスパスにある実装は完全修飾クラス名の文字列で指定します。
スクリプト内のクラス定義には対応しません。独自実装は実行時依存として配置してください。
変換器インスタンスや設定クロージャを実行時まで保持しません。


## SQL ファイルを実行する {#execute-sql-files}

```groovy
import dev.sqlapp.gradle.plugins.SqlExecuteTask

tasks.register('applyReviewedSql', SqlExecuteTask) {
    directory = layout.projectDirectory.dir('sql/reviewed')
    encoding = 'UTF-8'
    dataSource {
        jdbcUrl = providers.environmentVariable('SQLAPP_JDBC_URL')
        username = providers.environmentVariable('SQLAPP_DB_USER')
        password = providers.environmentVariable('SQLAPP_DB_PASSWORD')
    }
}
```

`./gradlew applyReviewedSql` は、そのデータベースに対して選択された SQL を実行します。 `generateSql` とは異なり、ファイルに DDL または DML が含まれている場合、これはデータベース変更操作です。変更履歴の追跡が必要な場合は、バージョン管理された移行を使用します。 `SqlExecuteTask` は、直接 SQL および `placeholders`、`placeholderPrefix`、および `placeholderSuffix` のプレースホルダー処理用に `sqlText` も公開します。

## バージョン管理された移行 {#versioned-migrations}

[バージョン付きの SQL 移行](versioned-migrations.md#versioned-migrations)を参照してください。

### 同時移行実行 {#concurrent-migration-execution}

[バージョン付きの SQL 移行](versioned-migrations.md#concurrent-migration-execution)を参照してください。

### 故障診断と復旧 {#failure-diagnosis-and-recovery}

[バージョン付きの SQL 移行](versioned-migrations.md#failure-diagnosis-and-recovery)を参照してください。

### オプションのチェックサム検証 {#optional-checksum-validation}

[バージョン付きの SQL 移行](versioned-migrations.md#optional-checksum-validation)を参照してください。

### 移行前にライブスキーマを確認する {#check-the-live-schema-before-migration}

[バージョン付きの SQL 移行](versioned-migrations.md#check-the-live-schema-before-migration)を参照してください。

## 環境間の移行状態を比較する {#compare-migration-state-across-environments}

[バージョン付きの SQL 移行](versioned-migrations.md#compare-migration-state-across-environments)を参照してください。

## 追加のタスクの種類 {#additional-task-types}

これらのクラスは、`DbPlugin` によって固定名で登録されません。それらのデータベース効果は [タスクリファレンス](task-reference.md#public-task-types-without-fixed-names) にリストされています。

 | タスクの種類 | 目的 | 
|---|---|
 | `ExportDataTask` | 選択したテーブル行をデータ ファイルにエクスポートします | 
 | `ImportDataTask` | データファイルをデータベースにロードする | 
 | `GenerateDataConfigTask` | テストデータ構成の生成 | 
 | `GenerateDataTask` | テストデータの生成 | 
 | `ConvertDataTask` | サポートされている形式間でデータ ファイルを変換する | 
 | `ConvertGeneratorConfigTask` | ジェネレーター構成ファイルを変換する | 
 | `SqlExecuteTask` | SQL テキストまたはファイルを実行する | 
 | `SqlQueryTask` | SQL クエリを実行する | 
 | `TableSqlExecuteTask` | テーブル指向のSQLを実行する | 
 | `DropObjectsTask` | 選択したデータベース オブジェクトを削除します | 
 | `SynchronizeSchemaTask` | スキーマオブジェクトを同期する | 
 | `MigrationDownTask` | ダウンマイグレーションを実行する | 
 | `MigrationSeriesDownTask` | シリーズ指向のダウンマイグレーションを実行する | 
 | `UpdateDictionariesTask` | ドキュメント辞書を更新する | 
 | `AvailableFontsTask` | 利用可能なフォントをリストする | 

それぞれを `tasks.register('yourName', TaskType)` に登録し、実行前に入力を構成します。登録では、データベース変更タスクが `build` に依存することはありません。意図した場合にのみタスクの依存関係を追加してください。

## 実装とテストのリファレンス {#implementation-and-test-references}

- [DbPluginタスク登録](../../sqlapp-gradle-plugin/src/main/java/dev/sqlapp/gradle/plugins/DbPlugin.java)
- [ExportDataTaskTest](../../sqlapp-gradle-plugin/src/test/groovy/dev/sqlapp/gradle/plugins/ExportDataTaskTest.groovy)
- [ConvertDataTaskTest](../../sqlapp-gradle-plugin/src/test/groovy/dev/sqlapp/gradle/plugins/ConvertDataTaskTest.groovy)
- [SqlExecuteTaskTest](../../sqlapp-gradle-plugin/src/test/groovy/dev/sqlapp/gradle/plugins/SqlExecuteTaskTest.groovy)
- [MigrationExtension](../../sqlapp-gradle-plugin/src/main/java/dev/sqlapp/gradle/plugins/extension/MigrationExtension.java) および [MigrationTaskTest](../../sqlapp-gradle-plugin/src/test/groovy/dev/sqlapp/gradle/plugins/MigrationTaskTest.groovy)
