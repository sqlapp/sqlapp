# テストデータ生成 YAML・MVEL リファレンス {#test-data-generator-yaml-and-mvel-reference}

[データ処理](README.md) · [テストデータ生成](test-data-generation.md) · [ジェネレーターの検証と再現性](generator-reproducibility.md)

YAML または JSON でテストデータ生成設定を作成・編集・検証するための簡潔なリファレンスです（AI支援ワークフローを含みます）。

## 推奨される YAML ワークフロー {#recommended-yaml-workflow}

1. **初期 YAML テンプレートを生成する**: 実データベースまたはエクスポート済み Schema XML ファイル（`targetFile`）から生成します。

   ```groovy
   tasks.register('generateDataConfig', dev.sqlapp.gradle.plugins.GenerateDataConfigTask) {
       // Use either dataSource or targetFile (Schema XML) for offline generation.
       targetFile = file('schema/catalog.xml')
       outputDirectory = file('src/main/generator')
       fileType = 'YAML'
       overwriteMode = 'SKIP'
       minimal.set(true)
       generatorConfigFactory {
           withSchemaName = true
           rowAmplificationFactor = { table -> 100 }
       }
   }
   ```

2. **YAML ファイルを編集する**: 行数、上下限、ルックアップ、フォーマットを調整します。
3. **挿入前にプレビューと診断を確認する**（実データベースまたはエクスポート済み Schema XML `targetFile` に対するオフライン実行のどちらも可能です）。

   ```groovy
   tasks.register('previewData', dev.sqlapp.gradle.plugins.GenerateDataTask) {
       // Use either dataSource or targetFile (Schema XML) for offline preview.
       targetFile = file('schema/catalog.xml')
       directory = file('src/main/generator')
       includes.add('**/*.yaml')
       preview.set(true)
       previewLimit.set(10)
       previewReportFile.set(layout.buildDirectory.file('reports/generator-preview.json'))
       failOnPreviewDiagnostics.set(true)
       randomSeed.set(42L)
       baseTime.set('2026-01-02T03:04:00')
   }
   ```

   データベース接続なしで `targetFile` を使用する場合（`preview=true` が必須）、`startValueSql` と `queries` ルックアップはスキップされて `notes` に記録されます。一方でファイルルックアップ、式、上下限、スキーマ診断は Schema XML に対して実行されます。

4. **データを挿入する**: `preview.set(false)`（デフォルト）で `GenerateDataTask` を実行します。

## 設定構造 {#configuration-structure}

設定ファイル（`*.yaml`, `*.yml`, `*.json`, `*.toml`, `*.xlsx`）は `TableGeneratorConfig` に対応します。同梱の JSON Schema は `sqlapp-command` 内の `dev/sqlapp/data/db/command/generator/table-generator-config.schema.json` にあります（[table-generator-config.schema.json](../../sqlapp-command/src/main/resources/dev/sqlapp/data/db/command/generator/table-generator-config.schema.json)）。

### テーブルレベルのフィールド {#table-level-fields}

| フィールド | 用途 | 備考 |
|---|---|---|
| `schemaName` | 対象スキーマ名 | 選択対象テーブル内で `name` が一意に解決できる場合のみ省略可能。 |
| `name` | 対象テーブルのリテラル名 | ドットはスキーマ修飾子として分割されません。 |
| `randomSeed` | 再現用シード（`Long`） | 任意。コマンド側の `randomSeed` が優先されます。 |
| `baseTime` | 固定の `LocalDateTime`（`"2026-01-02T03:04:00"`） | 任意。`_baseTime` として公開されます。コマンド側の `baseTime` が優先されます。 |
| `locale` | カラムのジェネレーターに使う `ja-JP` などの言語タグ | 任意。省略時はコマンドの `dataLocale`。 |
| `filter` | 現実的なテストデータの絞り込み。例: `address.region: [東京都]`（[ガイド](realistic-test-data.md#use-only-some-of-the-data)） | 任意。省略時はコマンドの `dataFilter`。 |
| `dataSourceExpression` | `Iterable` を返す MVEL 式 | 通常は `iterator(100)`。`startValueSql` が返す**各行ごと**に評価されます。 |
| `columnMappingExpression` | `Map` または `null` を返す MVEL 式 | `dataSourceExpression` の各要素を生成行にマッピングします。 |
| `startValueSql` | シード／親行を取得する SQL | 1行返すと `iterator(N)` に対して `N` 行生成されます。 |
| `initializeSql` / `finalizeSql` | ライフサイクル SQL フック | `preview=true` ではスキップされます。 |
| `startCountSql` / `finishCountSql` | 診断用件数取得クエリ | `preview=true` ではスキップされます。 |
| `insertSql` | カスタム INSERT SQL | 省略すると Schema から自動生成される INSERT が使われ、`AUTO`/`NATIVE` バルクインサートの対象になります。 |
| `columns` | カラム名からカラムルールへのマップ | 大文字小文字を区別せず一致します。 |
| `queries` | グループ名から `QueryGeneratorConfig` へのマップ | 実行ごとに1回メモリに読み込まれます。再現性のため `ORDER BY` を指定してください。 |
| `files` | グループ名から `FileGeneratorConfig` へのマップ | 実行ごとに1回メモリに読み込まれます。 |

> 注記: `columns`, `queries`, `files` の各エントリ内で `name` / `generationGroup` / `lookupGroup` を省略した場合、マップのキーから補完されます。`queries` エントリでは `generationGroup` のエイリアスとして `lookupGroup` も受け付けます。

### カラムレベルのフィールド（`columns.<name>`） {#column-level-fields-columnsname}

| フィールド | 用途 |
|---|---|
| `name` | カラム名。 |
| `dataType` | 正規の sqlapp `DataType` 名。 |
| `lookupGroup` | `queries` または `files` のいずれか1つのキーを参照（曖昧さ不可）。 |
| `generator` | `person.fullName` などの現実的な値。`sqlapp-testdata` が必要です（[ガイド](realistic-test-data.md)）。 |
| `minValue` | 初期値／下限を表す MVEL 式。 |
| `maxValue` | **排他的**上限（`min <= x < max`）を表す MVEL 式。`maxValue` に到達すると `minValue`（または最初に生成された値）へ折り返します。 |
| `nextValue` | 各生成行で評価される MVEL 式。 |
| `formatExpression` | 後処理の MVEL 式。`_value` を受け取ります。 |
| `values` | 候補リスト。デフォルトでは生成インデックスで循環します（`i % size`）。 |
| `nullRate` | `null` を出力する確率（`0.0`〜`1.0`）。`formatExpression` はスキップされ、`randomSeed` で再現可能です。 |
| `valueSelectionStrategy` | `values` の選択方式: `NEXT_VALUE`（デフォルトの循環）または `RANDOM`。 |
| `valueWeights` | `values` に対応する非負数値の重みリスト。重み付きランダム選択に使用し、`randomSeed` で再現可能です。 |

**値の優先順位**（高い順）:

1. `lookupGroup`（Query または File ルックアップ）
2. `generator`（現実的なテストデータ）
3. `values`（候補リスト）
4. `nextValue`（MVEL 式。`maxValue` 設定時は折り返し）
5. `startValueSql` / `minValue` をそのまま使用

`formatExpression` は値生成の後に実行されます。テーブルレベルの `columnMappingExpression` は生成後に生成行へマージされます。

### ルックアップレベルのフィールド（`queries.<group>` / `files.<group>`） {#lookup-level-fields-queriesgroup--filesgroup}

- **Query（`queries`）**: キーと `generationGroup` でグループを識別します。`selectSql`, `limit > 0`, `offset >= 0`, `selectionStrategy`（`NEXT_VALUE` または `RANDOM`）が必須で、`columnMappingExpression` と `selectionStrategyWeightExpression` は任意です。
- **File（`files`）**: キーと `lookupGroup` でグループを識別します。`Iterable<Map<String, Object>>` を返す `dataSourceExpression`, `limit > 0`, `offset >= 0`, `selectionStrategy` が必須で、`columnMappingExpression` と `selectionStrategyWeightExpression` は任意です。

> フィールド名の違いに注意してください: クエリは `generationGroup` を使用し、カラムとファイルルックアップは `lookupGroup` を使用します。

## MVEL コンテキスト変数 {#mvel-context-variables}

| 変数 | 利用可能な場所 | 意味 |
|---|---|---|
| `_index` | `nextValue`, `formatExpression` | 0始まりの全体の生成入力インデックス。 |
| `_row_number` | `nextValue`, `formatExpression` | 現在の `startValueSql` 行の0始まりインデックス。 |
| `_previous` | `nextValue`, `formatExpression` | 前回の行値のマップ（初回行では初期値／開始値）。 |
| `_min` / `_max` | `nextValue`, `formatExpression`（`_min` は `maxValue` でも利用可能） | カラム名をキーとする評価済み `minValue` / `maxValue` マップ。 |
| `_value` | `formatExpression` | フォーマット前の現在のカラム値。 |
| `_baseTime` | すべての式 | コマンド／タスクの `baseTime` で渡された `LocalDateTime`（または `null`）。 |
| `schemaName`, `tableName` | `dataSourceExpression` | 対象テーブルの識別子。 |

## 組み込み MVEL ヘルパー関数 {#built-in-mvel-helper-functions}

`GeneratorMvelUtils` と `MvelUtils` から自動登録されます:

- **データソース**: `iterator(long n)`, `fileIterator(path)`,
  `fileIterator(path, filterExpr)`, `fileIteratorRecursive(path)`,
  `fileIteratorRecursive(path, filterExpr)`
- **シード対応乱数**（`randomSeed` で制御）: `nextInt(bound)`,
  `nextInt(origin, bound)`, `nextLong(bound)`, `nextLong(origin, bound)`,
  `nextDouble(bound)`, `nextDouble(origin, bound)`, `nextFloat(bound)`,
  `nextFloat(origin, bound)`, `nextHex(len)`, `nextAlpha(len)`,
  `nextAlphaNumeric(len)`, `nextUUID()`
- **日時操作**: `addMilliSeconds(date, n)`, `addSeconds(date, n)`,
  `addMinutes(date, n)`, `addHours(date, n)`, `addDays(date, n)`,
  `addMonths(date, n)`, `addYears(date, n)`, `formatDate(date, format)`,
  `truncateTime(date)`, `truncateMillisecond(date)`, `beginningOfYear(date)`,
  `beginningOfQuarter(date, accountingPeriod)`, `sunday(date)`, `monday(date)`
- **汎用**: `isEmpty(obj)`, `isNotEmpty(obj)`, `isBlank(obj)`,
  `isNotBlank(obj)`, `coalesce(args...)`, `reverse(str)`, `isIterable(obj)`

### MVEL の注意点 {#mvel-caveats}

- オーバーロードされたメソッド呼び出しでは、実行時の引数型を安定させてください（MVEL 2.5.2 は初回評価時に選ばれたオーバーロードをキャッシュします）。
- 再現性のあるデータセットでは、`java.util.UUID.randomUUID()` の代わりに `nextUUID()` を、`LocalDateTime.now()` の代わりに `_baseTime` を使用してください。

## 主なコマンドおよび Gradle タスクのオプション {#key-command-and-gradle-task-options}

| オプション | コマンド / タスク | デフォルト | 用途 |
|---|---|---|---|
| `preview` | `GenerateDataInsertCommand` / `GenerateDataTask` | `false` | INSERT やライフサイクル SQL フックを実行せずにサンプルを生成します。 |
| `previewLimit` | `GenerateDataInsertCommand` / `GenerateDataTask` | `10` | テーブル設定あたりの最大サンプル行数。 |
| `previewReportFile` | `GenerateDataInsertCommand` / `GenerateDataTask` | `null` | プレビュー行・診断・注記を JSON または YAML（`.yaml`/`.yml`）で構造化出力します。 |
| `failOnPreviewDiagnostics` | `GenerateDataInsertCommand` / `GenerateDataTask` | `false` | スキーマ診断が1件でも検出された場合にプレビュー実行を失敗させます。 |
| `targetFile` | `GenerateDataInsertCommand` / `GenerateDataTask` | `null` | オフライン検証・プレビュー用の Schema XML ファイル（`preview=true` が必須）。 |
| `maxRowsPerTable` | `GenerateDataInsertCommand` / `GenerateDataTask` | `null` | テーブルあたりの生成行数のハード上限（任意）。 |
| `allowCustomSqlHooks` | `GenerateDataInsertCommand` / `GenerateDataTask` | `true` | `false` にするとカスタムの `initializeSql`, `finalizeSql`, `insertSql` を拒否します。 |
| `allowedDataDirectory` | `GenerateDataInsertCommand` / `GenerateDataTask` | `null` | `fileIterator` / `fileIteratorRecursive` のアクセス先を指定ディレクトリ配下に制限します。 |
| `minimal` | `GenerateDataConfigCommand` / `GenerateDataConfigTask` | `false` | `true` にするとダミーのルックアップ（`Group1`, `FileGroup1`）とボイラープレート SQL（`insertSql`, `startCountSql`, `finishCountSql`）を省略します。 |
| `randomSeed` | `GenerateDataInsertCommand` / `GenerateDataTask` | `null` | ルックアップと組み込み乱数ヘルパーの再現用シード。 |
| `baseTime` | `GenerateDataInsertCommand` / `GenerateDataTask` | `null` | `_baseTime` として公開する固定の `LocalDateTime`。 |
| `dataLocale` | すべてのジェネレーターコマンドとタスク | `null` | 現実的なテストデータの言語タグ。省略時は JVM の既定ロケール。 |
| `dataFilter` | `GenerateDataInsertCommand` / `GenerateDataTask`、ファイル出力、Tree JSONL 出力 | `null` | `filter` のない設定で、現実的なテストデータを絞り込みます。 |
| `countRowsBeforeInsert` | `GenerateDataInsertCommand` / `GenerateDataTask` | `true` | `false` にすると事前件数カウントを省略し、大規模入力の開始を高速化します。 |
| `insertMethod` | `GenerateDataInsertCommand` / `GenerateDataTask` | `JDBC_BATCH` | `JDBC_BATCH`, `AUTO`, または `NATIVE`。 |
| `dmlBatchSize` / `batchesPerCommit` | `GenerateDataInsertCommand` / `GenerateDataTask` | `500` / `Long.MAX_VALUE` | バッチサイズおよび中間コミット間隔。 |
| `overwriteMode` | `GenerateDataConfigCommand` / `GenerateDataConfigTask` | `OVERWRITE` | `OVERWRITE`, `SKIP`, `BACKUP`, または `FAIL`。 |

## プレビュー診断コード {#preview-diagnostic-codes}

`preview=true` のとき、`GeneratorPreviewValidator` は以下の診断を報告します（`failOnPreviewDiagnostics=true` の場合は実行を失敗させます）:

- `NULL_FOR_NOT_NULL`: `NOT NULL` カラムに対する明示的な `null`。
- `UNCONFIGURED_REQUIRED_COLUMN`: デフォルト値のない `NOT NULL` カラムが生成サンプルに存在しない（オフラインモードでスキップされた Query ルックアップは除外）。
- `INCOMPATIBLE_VALUE_TYPE`: サンプル値が宣言された数値・日時・UUID・真偽値型へ変換できない。
- `CHARACTER_LENGTH_EXCEEDED`: 文字列の Unicode コードポイント長が宣言された `CharacterSemantics.Char` の長さを超過している。
- `NUMERIC_INTEGER_DIGITS_EXCEEDED` / `NUMERIC_SCALE_EXCEEDED`: 正確な10進数値が宣言された精度またはスケールを超過している。
- `DUPLICATE_UNIQUE_KEY`: 同一テーブルのプレビューサンプル群内で主キーまたは一意キーのタプル重複が検出された。

## TreeInsert 向けのツリー JSONL 出力 {#tree-jsonl-output-for-treeinsert}

単一ルートの親子階層（例: `ORDERS` -> `ORDER_DETAILS` -> `DETAIL_NOTES`）に対して、`GenerateDataTreeJsonlCommand` / `GenerateDataTreeJsonlTask` はルート1行につき1つのネストされた JSON オブジェクトを UTF-8 の JSONL ファイルへ書き出します（`targetFile` の Schema XML によるオフライン実行と `dataSource` によるオンライン実行のどちらにも対応）。デフォルトでは `omitIdentityColumns=true` および `omitTreeForeignKeys=true` により DB 採番の IDENTITY キーと親から伝播される外部キーを省略するため、`InsertDataTreeJsonlCommand` / `InsertDataTreeJsonlTask`（内部で `JdbcTreeDataSession` を使用）からそのまま投入し、親キーを子へ自動伝播できます。

## フラットファイル出力（CSV, TSV, JSONL） {#flat-file-output-csv-tsv-jsonl}

`GenerateDataFileCommand` / `GenerateDataFileTask` はテーブルごとに1つのフラットファイルを `outputDirectory` へ書き出します（`outputFileType` はデフォルト `CSV`、ほかに `TSV`・`JSONL` に対応）。`targetFile` の Schema XML によるオフライン実行と `dataSource` によるオンライン実行のどちらにも対応します。テーブルは `TableOrder.CREATE`（親→子）順で生成され、親テーブルで生成されたキー列が子テーブルの外部キールックアップ（上限 `parentKeyCacheLimit`、デフォルト `100000`）および 1:1 の PK-FK 子テーブルへ引き継がれます。DB 採番の `IDENTITY` キーや自己参照・循環外部キーはフラットファイル出力では解決されないため、その場合はツリー JSONL または DB への直接 INSERT を使用してください。
