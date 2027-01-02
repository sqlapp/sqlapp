# Schema XMLからJava Entityを生成する {#generate-java-entities-from-schema-xml}

[Gradleプラグイン](README.md) · [タスク参照](task-reference.md) · [Javaによるスキーマ宣言](java-schema.md)

`generateJavaEntities` は、レビュー済みのSchema XMLからsqlapp-jdbc用の変更可能な
スカラーPOJOを生成します。ファイルだけを読み、データベースには接続せず、ALTER SQLの
生成・実行もしません。関連オブジェクト、子コレクション、継承、record、JPA、Lombok、
独自テンプレートは対象外です。

Mavenプロジェクトでは同じ名前のゴールを使います。
[Mavenのガイド](../getting-started/maven.md#generate-sqlapp-jdbc-entities-with-the-maven-plugin)を参照してください。

## 正とする側を選ぶ {#choose-the-source-of-truth}

表ごとに、次のいずれかの方向を選びます。

- データベースまたはSchema XMLを正とする場合：Schema XMLを出力・レビューしてから
  Javaバインディングを再生成します。変更SQLは、変更前後のXMLを
  [generateDiffSql](schema-sql-and-html.md)で比較して作ります。
- 手書きJavaを正とする場合：[generateJavaSchema](java-schema.md)、補足情報、
  レビュー済みベースラインから、目標Schemaと変更SQLを作ります。

生成された実行時バインディングは、完全なDDL宣言ではありません。これをJavaを正とする
処理へ戻してデータベース変更を導出しないでください。サービス、検証などの手書きの
処理は別ファイルに置きます。

## 最小構成 {#minimal-configuration}

```groovy
plugins {
    id 'java'
    id 'dev.sqlapp.db' version '<sqlapp-version>'
}

repositories { mavenCentral() }

dependencies {
    implementation 'dev.sqlapp:sqlapp-jdbc:<sqlapp-version>'
}

generateJavaEntities {
    schemaFile = layout.projectDirectory.file('schema/catalog.xml')
    packageName = 'com.example.entities'
}
```

タスクを実行し、ソースとマニフェストをレビューしてから、必要に応じてコンパイルします。

```shell
./gradlew generateJavaEntities
./gradlew generateJavaEntities --preview
```

2つ目のコマンドはタスクの `dryRun` プロパティを設定します。Gradle自身の `--dry-run`
はタスクグラフを表示するだけで、生成処理の検証は実行しません。

既定の出力先は `build/generated/sources/sqlapp/entities` です。ソースセットや
コンパイル依存は自動では追加しません。明示的に接続する場合は次のようにします。

```groovy
sourceSets.main.java.srcDir(tasks.named('generateJavaEntities'))
```

これにより宣言された出力を接続し、コンパイルの前に生成を実行します。
[実行可能なオフライン例](../../examples/gradle/README.md#java-entity-generation)は、
同梱の架空のSchemaを使い、データベースを必要としません。

## 選択と上書き {#selection-and-overrides}

`tables` を省略するとすべての通常表が対象です。空リストを明示すると `NO_TABLES`
で失敗します。ビューとマテリアライズドビューは生成しません。名前は大文字・小文字を
区別するSQL識別子そのもので、ドットでは分割しません。短い名前が曖昧な場合は修飾します。

```groovy
generateJavaEntities {
    addTable('EMPLOYEE')
    // Alternatively: addTable('CATALOG', 'APP', 'EMPLOYEE')
    configFile = layout.projectDirectory.file('schema/entities.yaml')
}
```

別の方法として、`viewpointsFile` と `viewpointId` を組み合わせ、既存の
[viewpoint](../schema/viewpoints.md)を選択できます。`tables` とは排他的です。
修飾の必要性は、選択外の表も含めた入力Schema全体で引き続き判定します。

コマンドの1回の実行は1カタログ単位です。異なるカタログは別のCatalog XMLへ出力し、
出力ディレクトリも分けます。SchemaまたはSchemaCollectionのXMLルートは、同一カタログ
内での代替形式です。各実行は不要になった管理対象ソースを削除するため、独立した
実行同士でマニフェストのディレクトリを共有しないでください。

任意のYAMLは上書き専用で、タスクのパス、選択、実行設定は変更できません。

```yaml
qualification:
  catalog: auto
  schema: auto
typeMappings:
  UUID: java.util.UUID
tables:
  - table: EMPLOYEE
    className: Employee
    columns:
      EMPLOYEE_NAME:
        propertyName: employeeName
      STATE:
        javaType: com.example.State
      INTERNAL_NOTE:
        exclude: true
```

表のセレクタは、catalog、schema、nameのマッピングでも指定できます。
上書きは選択された表のちょうど1件に解決する必要があります。列の選択肢は
`propertyName`、`javaType`、`generated`、`exclude`、`json`、
`ignoreUnknownProperties` です。除外と他の指定は
組み合わせられず、主キー列は除外できません。

命名は `EMPLOYEE_NAME` を `EmployeeName` / `employeeName` に変換し、
先頭の略語を `URLName` → `urlName`、`IPAddress` → `ipAddress` のように
プロパティへ変換します。主キーアノテーションの順番は物理列順ではなくキー順です。
`auto` では、入力全体で曖昧になる場合だけcatalog/schemaを出力します。環境に応じた
明示指定には `always` と `never` が使えます。不正な名前や衝突は上書きで解消する必要が
あり、生成処理が黙って改名することはありません。Javaの日時型の既定値は、旧来のSQL
datetime型も含めjava.timeを使います。既存のDataTypeの既定クラスの動作は変えません。

## JSON値 {#json-values}

JSON/JSONB列は、既定では引き続き生のJSONテキストを持つStringプロパティを生成します。
構造化した値とJSONマッピングを一緒に生成するには、列ごとに明示します。

```yaml
tables:
  - table: DOCUMENT
    columns:
      ATTRIBUTES:
        javaType: java.util.Map<java.lang.String, java.lang.Object>
        json: true
      BODY:
        javaType: com.example.DocumentBody
        json: true
        ignoreUnknownProperties: true
```

`json: true` は `@DbJson` を出力します。`ignoreUnknownProperties` は既定でfalseで、
`json: true` と併用する場合だけ指定できます。trueなら
`@DbJson(ignoreUnknownProperties = true)` を出力します。Beanの未知のメンバーは
再帰的に無視され、列全体を書き戻すと失われます。Mapのキーはデータとして保持します。
Beanクラス自体はアプリケーション側で用意してください。

JSONの `javaType` には、完全修飾したBeanクラス、スカラー値の型、
`java.util.Map<java.lang.String, T>`、`java.util.List<T>`、配列とそれらの入れ子を
指定できます。型引数はMap/Listに指定でき、Beanクラス自体への指定は対象外です。
rawコレクション、ワイルドカード、String以外のMapキー、具象コレクション
クラス、任意のJavaソース式は拒否します。ジェネリクス構文は列単位のJSONマッピングだけに
対応し、型全体のマッピングは従来の完全修飾クラス名・配列構文を維持します。
解決できるBeanのメンバー型は実行時と同じJSON検証で確認します。未解決の型は
`UNVERIFIED_TYPE` 警告となり、一緒に生成・コンパイルするか、`validationClasspath`
を指定して先に検証できます。

JSONマッピングにはJSON/JSONBまたはテキストの格納列が必要で、主キー、生成列、除外とは
併用できません。既存のhidden列の規則も適用します。`javaType` を省略すると通常の
既定型を保持します。StringをJSONに明示すると、生のJSONテキストではなくJSONの文字列値
として扱います。型の上書きからJSON設定を推測しません。生成アノテーションだけで登録と
CRUDを行え、追加のプログラム側JSONマッピングは不要です。NULL、厳密な解析、未知の
メンバーの動作は[JSONプロパティ](../data/sqlapp-jdbc.md#json-properties)を参照してください。
BeanクラスやJSONスキーマは生成しません。

## 独自型と診断 {#custom-types-and-diagnostics}

未解決の独自 `javaType` は `UNVERIFIED_TYPE` 警告となり、その型のコンパイル前にも
生成できます。列の既定値と同じ型なら、この警告は不要です。独立した検証エラーは
すべて集めてから失敗します。

`validationClasspath` は任意の `ConfigurableFileCollection` で、クラスパスとして
追跡します。生成時に検証するには、ビルド済みの型を追加します。

```groovy
generateJavaEntities {
    validationClasspath.from(files('lib/domain-types.jar'))
}
```

既定では空で、プロジェクトのコンパイル済み出力は暗黙には含めません。同じプロジェクトの
enumは未指定のままにして、生成クラスと一緒にコンパイルします。mainのコンパイル済み
出力を検証入力に戻すと循環依存になります。

## 読み書きの動作 {#write-and-read-behavior}

マップしたnullは、データベース既定値がある列でも明示的なSQL NULLを送ります。
NOT NULL DEFAULT列では、値を設定するか、sqlapp-jdbcの `defaultWhenNull(property)`
または `useDatabaseDefault(property)` 書込オプションを意図的に使わなければinsertが
失敗します。生成時には既定値について警告し、SQL式から初期値を推測しません。
列の除外には既存の未マップ列の書込動作が適用され、データベース制約は引き続き有効です。

hidden列は `HIDDEN_COLUMN_EXCLUDED` を出して省略します。除外以外の列単位の上書きで
含めることができ、hiddenの主キーは常に保持します。`HIDDEN_COLUMN_INCLUDED` は
SELECT *ではその列が返らないことを警告します。マップされた全列を含む明示的な
射影を使ってください。

計算列とSQL Server ROWVERSIONは読み取り可能なままで、書込とEntityのファイル出力・
取込から除外されます。ROWVERSIONにはgeneratedアノテーションを付けず、値はinsertや
updateの書戻しではなくselect後に読み取ります。楽観ロックは提供しません。
generatedの上書きは拒否します。

identityとシーケンスのメタデータを再利用します。自動採番可能なSQL型でもidentityや
シーケンスのメタデータがなければ生成扱いを推測しません。生成指定が明示されていない場合、
insertがNULLを送る旨を診断します。identityと併存する別の列で明示的な
`generated: true` を指定すると、生成キーを1列しか返さないドライバーについて警告します。
生成値の取得はDialectに依存し、ツリー書込ではidentityまたはシーケンスのメタデータが
ない生成列を拒否します。

## 再生成と復旧 {#regeneration-and-recovery}

出力ディレクトリにはソースと `sqlapp-entities-manifest.json` を置きます。
生成ソースをバージョン管理する場合は両方をコミットします。手書きJavaから分けた
専用ディレクトリを推奨します。マニフェストには相対パス、解決済みの表の識別子、
正規化した内容のハッシュを記録し、CRLFでのチェックアウトを編集扱いしません。

未編集の管理対象ソースは置換され、選択から外れると削除されます。選択されたソースが
欠けていれば再作成します。無関係なファイルには触れません。競合する未管理ファイルや
編集済みの管理対象ソースがあると公開前に失敗します。必要な編集を別の場所に保存してから、
競合ファイルを削除し再実行してください。壊れたマニフェストは所有情報を捨てずに、
バージョン管理から復元します。

ソースを先に、マニフェストを最後に公開します。中断後は同じ入力で再実行すると収束し、
失敗時には完了済みと未完了のパスを報告します。ディレクトリ全体の公開は原子的では
ありません。同じディレクトリへの実行は直列化してください。dry runは検証と計画だけを
行い、ディレクトリ、一時ファイル、マニフェストを作りません。変更のないコマンド再実行は
何も書き込まず、Gradleはup-to-dateと判定できます。

## Schema変更後の5手順 {#five-steps-after-a-schema-change}

1. 新しいSchema XMLを出力・レビューし、以前のレビュー済みXMLを残します。
2. 両XMLを比較して変更SQLを生成・レビューし、プロジェクトで選んだ移行手順で適用します。
3. レビュー済みSchemaからEntityを再生成し、明示的な上書きを調整して、警告と管理対象
   ソースの削除を確認します。
4. アプリケーションのCRUD、明示的な射影、既定値の扱いをコンパイル・テストします。
5. レビュー済みXML、上書き、生成ソース、マニフェストをまとめてコミットします。

`exclude` は実行時のプロパティを除くだけで、データベースの削除を宣言しません。
生成バインディングを後に手書き宣言として使っても、省略列から完全なSchemaを記述する
ことはできません。Javaを正とする処理では、`completeScope = true` によって、以前の
管理スコープに存在し現在は宣言されないオブジェクトが削除される可能性があります。
補足情報と削除を明示的にレビューし、生成時の除外をデータ削除の根拠にしないでください。

## Java APIと検証範囲 {#java-api-and-verification-scope}

sqlapp-commandの `GenerateJavaEntitiesCommand` は同じ設定を公開します。
`getResult()` は公開成功時またはdry run成功時だけ設定され、生成診断、ファイル操作、
dry runフラグ、完了済み・未完了パスを含みます。設定とファイルの失敗は
`CommandException` を使い、`EntityGenerationException` は型付きの全診断を
持ったまま透過させます。

sqlapp-jdbcの `EntityGenerator` はCatalog、Schema、SchemaCollectionからメモリ上で
生成し、入力の変更やファイルへのアクセスは行いません。成功結果にはソースと警告が入り、
検証失敗では専用例外を投げます。対象の表が0件の場合も例外です。

実行時は、生成クラスをSqlappJdbcClientへ登録します。元のSchemaをビルダーのschema
メソッドに渡すとそのメタデータを再利用し、省略するとクライアントがデータベースの
メタデータを自動検出します。どちらも同じ生成アノテーションを使います。生成コマンド
自体が検出のために接続することはありません。

生成ソースのコンパイルとCRUDは、Java 25と組込H2・HSQLDBで、明示的なSchema登録と
メタデータの自動検出の両方を検証しました。SQL Server ROWVERSIONはSQLの検証と模擬JDBC
ドライバーのみで確認しています。SQL Server実機での実行や、他のDialect全般でのCRUD
互換性を確認したものではありません。
