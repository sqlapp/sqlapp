# Excel テンプレートからリレーショナル テスト データを生成する {#generate-relational-test-data-from-an-excel-template}

[データ処理](README.md)

sqlapp を使用して、反復可能な開発、統合テスト、および負荷テストのデータセットを準備します。データベース メタデータから Excel 構成ワークブックを生成し、生成ルールを編集し、JDBC バッチを通じて行を読み込みます。ワークブックにはルールとルックアップ定義が含まれているため、Excel に 100 万行を入力しなくても 100 万行のデータセットを記述することができます。

2 つのステップは別々です。`GenerateDataConfigTask` はデータベースのメタデータを読み取り、テンプレートを書き込みます。 `GenerateDataTask` はこれらのテンプレートを読み取り、データを挿入します。列、キー、および SQL 生成に共有 Schema モデルを使用します。

## テンプレートを生成して編集し、ロードします {#generate-a-template-edit-it-then-load}

プラグインを適用し、[Gradle クイック スタート](../gradle-plugin/getting-started.md) で説明されているように JDBC ドライバーと一致するDialectを宣言した後、これらのタスクを `build.gradle` に登録します。プロパティ ファイルには、文書化された DataSource 形式を使用して、使い捨て開発/テスト データベースを記述する必要があります。

```groovy
tasks.register('generateDataConfig', dev.sqlapp.gradle.plugins.GenerateDataConfigTask) {
    dataSource {
        properties 'test-datasource.properties'
    }
    outputDirectory = file('src/main/generator')
    fileType = 'EXCEL'
    sqlType = 'INSERT'
    onlyCurrentSchema = true
}

tasks.register('generateData', dev.sqlapp.gradle.plugins.GenerateDataTask) {
    dataSource {
        properties 'test-datasource.properties'
    }
    directory = file('src/main/generator')
    includes.add('**/*.xlsx')
    onlyCurrentSchema = true
    dmlBatchSize = 1000
}
```

最初にテンプレート生成を実行します。

```shell
./gradlew generateDataConfig
```

生成されたワークブックを編集し、選択したテーブルとルールを確認してから、以下を実行します。

```shell
./gradlew generateData
```

Windows では、`.\gradlew.bat` を使用します。これらのタスク名はこの例で登録されています。これらはプラグインによって自動的に提供される固定タスクではありません。ロードによって編集済みのテンプレートが再生成され、上書きされないように、ステップを分離してください。この例では、ターゲット テーブルがすでに存在していることを前提としています。テンプレートの生成では、構成されたデータベースが読み取られます。ロードすると、そこに挿入が行われ、設定された SQL フックが実行されます。

既存のテンプレートをどう扱うかは `GenerateDataConfigTask` の `overwriteMode` で指定します。`OVERWRITE`（既定）は置換し、`SKIP` は編集済みテンプレートを保持して不足分だけ作成し、`BACKUP` は置換前に `<name>.<timestamp>.bak` にコピーし、`FAIL` はエラーで停止します。名前はテーブル名ですが、選択した複数スキーマに同名のテーブルがある場合は `<schema>.<table>` とし、SQL もスキーマ名で修飾します。`includeTables` などのフィルターは、データベースのテーブルにも、`targetFile` の Schema XML のテーブルにも適用されます。

## ワークブックで表現できること {#what-the-workbook-can-express}

生成された各 Excel ワークブックには 4 つのシートがあります。ラベルとコメントはローカライズできます。以下のプロパティ名は構成フィールドを識別します。

 | シート | 一般的な編集 | 役に立つとき | 
|---|---|---|
 | `Table` | `dataSourceExpression`, `startValueSql`, `columnMappingExpression` | 各開始行とマップ ソース値に対して生成する値の数を制御します。 | 
 | `Column` | `minValue`、`maxValue`、`nextValue`、`formatExpression`、候補者 `values` | 数値/日付の境界、シーケンス、カテゴリ、および書式設定された識別子の設定 | 
 | `Query` | `selectSql`、列マッピング、選択戦略、オフセットおよび制限 | データベース行から有効な参照値または関連する列の組み合わせを選択します | 
 | `File` | データソースの式、マッピング、および選択戦略 | 生成時に外部参照データを再利用する | 

このテンプレートは、初期/最終カウント SQL、初期化 SQL、INSERT SQL、および終了化 SQL も公開します。一般的なケース用に生成された SQL を保持し、データセットで必要なときにこれらの詳細フィールドを編集します。

たとえば、注文データセットは、ルックアップ グループを通じて実際のテスト顧客キーとプロダクト キーを再利用し、ステータスの小さなリストを循環させ、数量を生成し、ビジネス コードをフォーマットすることができます。ルックアップ グループ内の列は、同じルックアップ レコードから関連する値を取得できます。生成された既定では外部キーが考慮されます。ロードする前に、データベースの制約と意図した配布に照らしてそれらを確認してください。

`nextValue` および `formatExpression` は、Excel の数式ではなく、sqlapp によって評価される MVEL 式です。生成コンテキストには、`_index`、`_row_number`、`_previous`、`_min`、および `_max` が含まれます。フォーマットではさらに `_value` を使用します。候補リストはインデックスごとに循環します。ルックアップ グループは独自の選択戦略を提供します。列にルックアップ グループまたは候補値がある場合、それらは `nextValue` 式より優先されます。 `startValueSql` の初期値は、最初に生成された行にも影響します。

まず、行数といくつかの列を編集します。データセットがより具体的になるにつれて、SQL/ファイル ルックアップ、マッピング式、カスタム評価関数、およびカスタム INSERT SQL を導入できます。関連するサンプル プロジェクトでは、カスタム関数のインポートと Excel と YAML 間のジェネレーター構成の変換を示します。 [プロジェクトガイドの例](../gradle-plugin/example-project.md)を参照してください。

氏名、住所、メールアドレスなどの値には、任意の `sqlapp-testdata` JARを追加してください。
[現実的なテストデータ](realistic-test-data.md)を参照してください。

## 100 万行のデータセットを計画する {#plan-a-million-row-dataset}

`Table` シートでは、`dataSourceExpression` は生成されたテンプレートの `iterator(n)` パターンを使用できます。たとえば、`iterator(1000000)` は 100 万回の反復を要求し、`startValueSql` によって返される **開始列ごとに** とします。したがって、1 つの開始行から 100 万行が生成されます。開始行が複数あると結果が乗算されます。親/子データの場合は、式がテーブルの最終行数であると想定するのではなく、生成された開始クエリを検査します。

これは数百万行をターゲットとする構成をサポートしますが、実際のスループットは JDBC ドライバー、データベース、インデックス、制約、行幅、検索データ、および生成式によって異なります。このガイドでは、100 万行のタイミングやスループットのベンチマークは実行されませんでした。

INSERT パスは、JDBC `addBatch` および `executeBatch` と構成された `dmlBatchSize` を使用します。バッチ サイズは、一緒に送信されるステートメントの数を制御します。テンプレートで記述された行の数とは関係ありません。例の 1,000 は測定の開始点であり、普遍的な最適値ではありません。

`batchesPerCommit` はコミット間の JDBC バッチ実行回数を指定する任意の実行設定です。1回のコミットは最大で `dmlBatchSize` x `batchesPerCommit` 行を扱います。中間コミットを有効にする前に、生成経路とデータベースのトランザクション動作を確認してください。後で失敗してもコミット済みの処理は残る場合があります。このジェネレーターはバルク移行のチェックポイントや検証レポートを提供しません。

`GenerateDataInsertCommand.getLoadResult()` は、直前の実行が各テーブルに何をしたかを返します。失敗した後も
取得できます。状態は `COMPLETED`、`FAILED`、`NOT_STARTED` のいずれかで、コミットした行数も返します。コマンドが
行数を把握できない場合は null です。カスタム SQL が他のテーブルに加えた変更は含みません。`plan()` は、行を挿入せずに、
テンプレートをデータベースと照合して行数を数えます。[sqlapp Desktop](../../sqlapp-swing/README.md#test-data)
は両方を画面に表示します。

`insertMethod` は行の書き込み方法を選びます。`JDBC_BATCH`（既定）は `insertSql` を使う JDBC バッチです。`AUTO` は通常の INSERT と同じ行を書ける場合にデータベースのバルク挿入（PostgreSQL COPY、MySQL LOAD DATA、SQL Server bulk copy）を使い、それ以外は JDBC バッチに戻ります。`NATIVE` はバルク挿入を必須にします。カスタマイズされた `insertSql`、identity 列を持つテーブル、既存行をスキップする既定の INSERT（一意キー）には使いません。テーブルを1回で書くため `batchesPerCommit` は適用されません。

1つの `insertSql` で、親と子の行を挿入できます。`/*%statement generatedKeys=true*/` を付けると、
そのステートメントで生成されたキーが、列名と同じ名前で後のステートメントに渡ります。

```sql
/*%statement generatedKeys=true*/
INSERT INTO orders (name) VALUES (/*NAME*/'x');
INSERT INTO order_lines (order_id) VALUES (/*ID*/0);
```

ステートメントは、そのデータベースのスクリプトと同じ方法で区切ります。SQL Server と SAP ASE では `GO` です。
キーを使える後のステートメントがない場合と、データベースが各行に1つのキーを返さない場合、実行は失敗します。
JDBC バッチのキーを返さないデータベースでは、このような行を1行ずつ挿入します。

PostgreSQL 18、MySQL 8.4、MariaDB 11.8、SQL Server 2022、Oracle 23、Db2 12.1、Firebird 5、Informix 14.10、
SAP ASE、TiDB 8.5、OceanBase 4.3、openGauss 7.0、CockroachDB 25.4、YugabyteDB 2026.1、AlloyDB Omni 16、
Spanner エミュレーターでテストしています。

SAP HANA と Vertica の JDBC ドライバーは生成されたキーを返さないため、`generatedKeys=true` は失敗します。
その場合は付けずに、`dmlBatchSize` を 1 にして、後のステートメントに、SAP HANA では
`CURRENT_IDENTITY_VALUE()`、Vertica では列のシーケンスの `CURRVAL` を書いてください。

HiRDB 10-00 と Type4 JDBC 10-00 は2026-12-28に確認しました。このドライバーは
`RETURN_GENERATED_KEYS` に対応していません。`generatedKeys=true` は、挿入前に
生成キー非対応のメッセージで失敗するようになりました。通常の生成は既定のフェッチサイズで動作します。
JDBCへ渡すヒントを、ドライバーの上限4096までに調整します。`onlyCurrentSchema` は、
小文字でログインした場合もサーバー上の正しい大文字・小文字のスキーマ名を取得します。
フェッチサイズやスキーマ選択の追加設定は不要で、サーバー設定の変更も不要です。

同じサーバーから実際にクエリーで値を取得し、CSV・TSV・JSONLと3階層のTree JSONLを
最後まで生成して確認しました。既定のフェッチサイズと `onlyCurrentSchema` を使い、
出力を読み戻して親5行・子10行・孫10行の参照関係と、日本語、カンマ、引用符、タブ、改行を
含む値を照合しました。Tree JSONLは外部キー列を省略する場合と出力する場合の両方を確認しました。
区切り文字形式の出力では、生成値をSchemaの列コンバーターで変換してから整形します。
整数列でも `Long` を返す式を使え、範囲外の値は不完全なファイルを公開せずにエラーになります。

HiRDBには、シーケンスの現在値を返す式が文書化されていません。試した
`CURRENT VALUE FOR`、`PREVIOUS VALUE FOR`、シーケンス名で修飾した `CURRVAL` は拒否されました。
代わりに `dmlBatchSize` を1にし、一意制約または一意索引で保護したアプリケーションキーで
挿入した親を検索します。たとえば、親の名前が一意かつ非NULLで、生成する各行で新しい名前を使う場合は次のように書きます。

```sql
INSERT INTO orders (id, name) VALUES (NEXT VALUE FOR order_seq, /*NAME*/'x');
INSERT INTO order_lines (order_id, name)
SELECT id, name FROM orders WHERE name = /*NAME*/'x';
```

親IDと名前の両方を使う結合で、子5行の参照先が正しいことを確認しました。生成行番号をキーの代わりに
使っても偶然成功しないよう、事前に親を1行挿入しています。別のセッションが別の親を挿入し得るため、
一意キーによる検索を最大IDの取得に置き換えないでください。既存の名前との重複は一意制約で失敗させます。

MySQL Connector/J は `startValueSql` のすべての行をメモリに保持します。結果が非常に大きい場合は、
JDBC URL に `useCursorFetch=true` を追加してください。Vertica と Spanner は、これらの行を開いたまま
コミットできないため、`batchesPerCommit` を設定しないでください。

ルックアップ クエリ/ファイルの結果はメモリにキャッシュされるため、JDBC バッチ処理は一定の総メモリ使用量を意味しません。ルックアップ データセットのサイズを適切に保ち、生成されるボリュームを増やすときにヒープの使用量と挿入時間を測定します。

## スケールアップする前に結果を確認する {#check-the-result-before-scaling-up}

1. 最初に小さなデータセットを生成し、数、一意キー、外部キーを確認します。
2. 代表値、NULL、範囲、カテゴリの分布を検査します。
3. 反復回数を増やし、実際のドライバーと制約を使用してランタイム、ヒープ、トランザクション ログ、データベース ストレージを測定します。
4. 挿入を再実行する前に、テスト データベースのクリーンアップまたは再作成を計画します。同じテンプレートを再実行することは冪等マージではありません。

レビューした生成ルールをテスト シナリオとともに保存します。ランダム選択とカスタム関数により、実行間で正確な値が変更される可能性があります。正確な再現性が必要な場合は、決定論的なルールを使用します。

再開可能性と検証を備えた既存の行転送の場合は、[バルク移行](../migration/README.md) を使用します。すでに用意されているデータファイルをインポートするには、[データのインポート/エクスポートタスク](../gradle-plugin/custom-tasks-and-migrations.md)を使用します。
YAMLのフィールド、MVELコンテキスト変数、組み込みヘルパー関数の一覧は、[テストデータ生成 YAML・MVEL リファレンス](generator-reference.md)を参照してください。
