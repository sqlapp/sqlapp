# sqlapp-jdbc SQLクライアント {#sqlapp-jdbc-sql-client}

[データ処理](README.md) · [仕様書](../development/sqlapp-jdbc-spec.md)

状態：試験的。[仕様書](../development/sqlapp-jdbc-spec.md#delivery-and-acceptance)の全5段階
（SQLテキストとリソース、型付き読み取り、件数取得、ストリーミング、事前評価、
Schemaに基づくCRUD、ネイティブUPSERT、バッチ、Spring連携、オブジェクトツリーの挿入と
型付き走査を備えたツリーセッション、[JavaによるSchema宣言](../gradle-plugin/java-schema.md)、
[Spring Bootスターター](#spring-boot)）を実装済みです。
クラス名とメソッド名は1.0までに変わる可能性があります。

`sqlapp-jdbc` は、既存の[コメントテンプレート構文](jdbc-sql.md)で書いた通常のSQLを実行し、
行をレコード、引数なしコンストラクターを持つクラス、または1列のスカラー値にマッピングします。
依存するのは `sqlapp-core` と、使用するデータベースのダイアレクトモジュールだけです。

## MyBatisとの比較 {#compared-with-mybatis}

`sqlapp-jdbc` は現在も試験的・1.0未満のため、成熟したマッパーであるMyBatisをそのまま置き換えるものではありません。
一方で、SQLファーストなJava開発チームにとってより簡潔で安全に扱えるよう次の点を重視しています。

| 観点 | 一般的なMyBatisのワークフロー | `sqlapp-jdbc`（試験的） |
|---|---|---|
| 動的SQL | XMLマッパーのタグ（`<if>`、`<where>`、`<foreach>`）やJava SQLビルダー。SQLクライアントでそのまま実行できない | **2-way SQLコメントテンプレート**（`/*if ...*/`、`/*param*/0`）。サンプル値付きのままSQLエディターで直接実行できる |
| 件数取得・ストリーミング・事前確認 | 別立ての`COUNT`クエリ、独自の`ResultHandler`、バインド済みSQL確認のための外部ログ設定 | 同じ`SqlQuery`から**`count()`、`stream()`、`prepare()`**を呼び出せ、ストリーミング前にドライバー前提条件を検査する |
| マッピングと定型コード | マッパーインターフェースに加え、XMLの`resultMap`やCRUD向けコード生成 | Javaの`record`やクラスへ自動マッピングし、オブジェクト書き込みは`build()`時に検証する |
| CRUDとネイティブUPSERT | テーブルごとに`<insert>` / `<update>` / `<delete>`やDB固有の`MERGE` SQLを手書き | 共有Schemaモデルに基づく**Schema連携CRUDとネイティブ単文の`merge()` / `batchMerge()`**（`MERGE`、`ON CONFLICT`、`ON DUPLICATE KEY UPDATE`） |
| 親子テーブルへの書き込み | 親のINSERT、生成キーの詰め替え、子のループ（またはN+1の子クエリ）を手動実装 | **`insertTree()`と`execute()`ツリーセッション**が親の生成キーを子へ自動伝播し、メモリ使用量を抑えたルート単位バッチで階層を走査・更新する |

MyBatisが備えていて `sqlapp-jdbc` が意図的に持たない機能として、
マッパーインターフェースのプロキシ、2次キャッシュ、任意の多表JOINに対する`<association>` / `<collection>`の`resultMap`ネストがあります。

JDBCバッチ、親子ツリーのINSERT、XMLとテキストブロックの比較、2-way SQLの図解付き詳細解説は
[MyBatisの課題と sqlapp-jdbc の優位点](sqlapp-jdbc-vs-mybatis.md)を参照してください。

## 行の読み取り {#reading-rows}

```java
var jdbc = SqlappJdbcClient.builder(dataSource).build();
var query = jdbc.sql("""
    SELECT employee_id, employee_name
    FROM employee
    WHERE 1 = 1
    /*if departmentId != null*/
      AND department_id = /*departmentId*/0
    /*end*/
    ORDER BY employee_id
    """)
    .param("departmentId", departmentId)
    .query(EmployeeSummary.class);
List<EmployeeSummary> employees = query.list();
long count = query.count();
```

SQL専用、またはSchemaを明示したクライアントの作成時にはSQLもメタデータアクセスも行いません。
エンティティを登録しSchemaを省略した場合は、`build()` でメタデータを取得します。
それ以外では、ダイアレクトは初回使用時にドライバーのメタデータから解決します。
`Builder.dialect(...)` でダイアレクトの解決を省略できますが、テーブルのメタデータ取得は省略しません。
クライアントはスレッドセーフです。`SqlStatement` ビルダーは実行ごとのローカルな値で、
`query(...)` で不変の `SqlQuery` に固定されます。

| 呼び出し | 結果 |
|---|---|
| `list()` | すべての行。0行なら空のリスト |
| `optional()` | 0行または1行。それより多いと `IncorrectResultSizeException` |
| `single()` | ちょうど1行 |
| `stream()` | 遅延して進むストリーム。必ずクローズする |
| `count()` | 1つの件数SQL。[件数取得](#counts)を参照 |
| `prepare()` / `prepareCount()` | SQLを実行せずに、評価後のSQLと順序付きバインドを返す |

各呼び出しは、`query(...)` で固定したパラメーターでテンプレートを1回評価します。
list、count、streamはそれぞれ別のSQLです。結果の一貫性が必要な場合は、明示的な
トランザクションとデータベースの分離レベルを使用してください。

`list()` と `stream()` は、1回の往復で500行ずつ取得するようドライバーに指示します。値は
`fetchSize(rows)` で変更できます。これはドライバーへのヒントで、行数の上限ではありません。
`optional()` と `single()` は、`fetchSize` を指定しない限りドライバーの既定値を使います。

## ステートメントのタイムアウト {#statement-timeouts}

`Builder.queryTimeout(10)` でクライアント全体のJDBCステートメントの秒数上限を指定します。
0はクライアントの上限なしです。クライアント、SQL・callの個別指定、外部トランザクションの残り時間のうち、
正の最短値を適用します。外部の期限はStatement生成前と各実行の直前に再評価し、バッチも実行のたびに確認します。
期限切れなら次のStatementの生成・実行前に失敗します。Spring連携では接続プロバイダーから
トランザクションの残り時間が自動的に渡されます。

対象はクエリ、件数取得、ストリーミング文の実行、call、Entityのfind・書き込み、ツリー、
Java一括入力、File Import/Exportです。クライアントの上限も外部の期限もない場合、
ドライバーの接続とStatementにタイムアウト処理を追加しません。

ステートメントの上限が1つでもあると、ネイティブ転送は使いません。`Builder.queryTimeout(...)` が0より大きい場合や、
`@Transactional(timeout = 30)` のように期限付きのトランザクション内では、File ImportとJava一括入力は
ステージングへのロードも含め、PostgreSQLの `COPY` などのネイティブ転送APIの代わりにJDBCバッチを使います。
これらのAPIはステートメントのタイムアウトで打ち切れないためです。経路の変更は結果の診断情報に記録します。
大量の入力ではロードが大幅に遅くなることがあります。ネイティブ転送を文ごとの上限より優先する場合は、
`queryTimeout` を設定しない別のクライアントを使い、タイムアウト付きのトランザクションの外で実行してください。

この上限は文ごとであり、ファイル全体、コールバック、ストリーム消費、接続取得、JDBCメタデータ、
コミット、ロールバックの期限ではありません。中断やフェッチの動作はドライバーに依存します。自動再試行は追加しません。

## パラメーター {#parameters}

Map の名前付きエントリーには `param(map)` または `params(map)` を、record、JavaBean の getter、public インスタンスフィールドには
`param(condition)` または `params(condition)` を使います。
値はメソッド呼び出し時に null も含めて読み取ります。Map に存在しないキーは未指定のままです。
getter はフィールドより優先し、継承した getter と public フィールドも対象に含め、static メンバーは除外します。
名前はそのまま使用し、エンティティの列アノテーションや再帰的な展開は適用しません。
同名の値は後の指定で上書きします。入力自体が null、Map のキーが文字列以外または null、
プロパティの読み取り失敗、読み取り可能なプロパティのないオブジェクトは、その場でエラーになります。
これらのメソッドは `SqlStatement` と `SqlCall` の両方で利用できます。

```java
class Condition {
    public String departmentId;
}
var query = jdbc.sql(sql)
    .param(new Condition())
    .query(EmployeeSummary.class);

var parameters = new HashMap<String, Object>();
parameters.put("departmentId", null);
var sameQuery = jdbc.sql(sql)
    .param(parameters)
    .query(EmployeeSummary.class);
```

この例では `departmentId` に明示的に null を指定するため、部署条件は除外されます。
`Map.of()` は null を格納できません。null を明示的に指定する場合は、それを許容する Map を使ってください。


- 参照されるパラメーターはすべて指定する必要があります。`/*if*/` 条件だけで使うものも含みます。
  `null` も指定された値として扱います。指定がない名前は失敗し、
  `SqlTemplateException#getMissingParameters()` で確認できます。使われないパラメーターは許可されます。
- `IN` や `NOT IN` に渡すリストには、1つ以上の要素が必要です。空または null のリストは、
  SQL の実行前に `SqlTemplateException` で失敗します。そのままでは条件が SQL から消えるためです。
  空のリストが「絞り込まない」を意味する場合は、条件を `/*if isNotEmpty(ids)*/` の中に置きます。
  「該当なし」を意味する場合は、SQL を実行しないでください。
- List、Set、Map、配列はクエリー定義時にコピーされます。
- `InputStream` と `Reader` は1回しか読めないため `param` では拒否されます。
  呼び出しごとに新しい値を作るには `paramSupplier(name, supplier)` を使います。
  サプライヤーが返したクローズ可能な値は、テンプレートで使われなくても、呼び出しの後に閉じます。
- スカラー値はJDBCバインドになります。`/*name*/` のサンプルは同じ行に書いてください。
  同じ行にないとただのコメントになり、サンプルの値がそのまま実行されます。
  [コメントの読み方](jdbc-sql.md#how-a-comment-is-read)を参照してください。
- 名前や並べ替えはバインドできません。`/*$table;identifier*/orders` や `/*$order;orderBy*/id` のように
  モードを付けて書きます。[SQLの文字列とディレクティブ](jdbc-sql.md#sql-text-and-directives)を参照してください。

## データベースのメタデータ取得 {#reading-database-metadata}

`metadata()` は、JDBCのメタデータ行ではなく、既存のダイアレクト別リーダーを使ってsqlappの共有DBモデルを返します。

```java
var metadata = SqlappJdbcClient.builder(dataSource).build().metadata();

var schema  = metadata.schema("schemaA").get();
var schemas = metadata.schemas().get();
var catalog = metadata.catalog().get();
var table   = metadata.schema("schemaA").table("tableA").get();
```

返す型は `Schema`、`SchemaCollection`、`Catalog`、`Table` です。テーブルでは対応する列、キー、索引、制約を
読み込みます。Schemaではビュー、シーケンス、ルーチンなどの対応するオブジェクトも読み込み、カタログでは
そのリーダーが対応するカタログ単位のオブジェクトも読み込みます。既存リーダーの既定オプションを使います。
すべてのベンダーの全オブジェクトや完全な実行可能DDLを取得できるという保証ではなく、詳細はダイアレクト、
バージョン、メタデータの読み取り権限に依存します。

メタデータの入口やリクエストを作るだけでは接続を取得せず、`get()` で初めて実行します。呼び出すたびに
新しいリーダーで変更可能なスナップショットを作り、暗黙の結果キャッシュやエンティティマッピングの更新は行いません。
リクエストは不変で再利用できます。このAPIでDDLやDMLを生成・実行することはありません。

取得範囲は接続先のカタログです。`table("tableA")` は、そのカタログの可視スキーマ内で名前が一意なら使えます。
完全一致を優先し、なければ大文字と小文字を無視した一意な一致を使います。不存在や曖昧さはエラーにします。
スキーマとテーブルは別々に指定してください。名前のドット、パーセント、アンダースコアは文字として扱い、
修飾SQLや検索パターンとは解釈しません。名前の解決失敗やリーダーの未対応は `MetadataException` になり、
`getReason()` で理由を区別できます。読み取り失敗は原因を保持し、設定されていればSpringの変換も含めて
クライアントの例外変換を使います。

自分で所有する読み取り接続は解放し、借用接続のカタログ、スキーマ、トランザクションの状態は変更しません。
カタログの切り替えは行わないため、目的のカタログに接続する設定を使ってください。トランザクション用クライアントの
リクエストは、そのトランザクション内かつ同じスレッドで実行します。複数クエリによるメタデータ取得は、並行するDDLに
対して原子的なスナップショットを保証しないため、整合性が必要なら定義変更の実行を調整してください。

取得した定義は、そのままオブジェクト書き込み用の明示Schemaとして使えます。

```java
var schema = jdbc.metadata().schema("schemaA").get();
var mapped = SqlappJdbcClient.builder(dataSource)
    .schema(schema)
    .register(Employee.class)
    .build();
```

`Builder.schema(...)` は `SchemaCollection` も受け取るため、`metadata.schemas().get()` の結果を
要素ごとにコピーせず渡せます。明示したSchemaは正として扱い、エンティティのメタデータ自動取得を無効にします。
メタデータの入口自体は常に遅延実行ですが、エンティティを登録しSchemaを省略したクライアントの構築では、
[オブジェクト書き込み](#writing-objects)で説明した自動取得を引き続き行います。

4種類のリクエストはH2とHSQLDBでテストしています。他のDBは既存メタデータリーダーの対応範囲を使い、
このAPIによって新たなベンダー対応を保証するものではありません。

## 結果のマッピング {#result-mapping}

列ラベルは、次の順でレコードのコンポーネントまたはプロパティにマッピングされます：
明示的な `mapColumn(label, property)`、登録済みマッピングまたは `@DbColumn` の列名、完全一致、
snake_caseからcamelCaseへの変換（`employee_id` から `employeeId`）、最後に一意な大文字小文字無視の一致。
そのため、1つの型の列名は検索でも[オブジェクトの書き込み](#writing-objects)でも同じになります。
`@DbColumn` は登録していない型でも使えます：

```java
public record EmployeeView(Long id, @DbColumn("employee_name") String name) {
}

List<EmployeeView> views = jdbc.sql("SELECT id, employee_name FROM employee")
    .query(EmployeeView.class)
    .list();
```

- 既定では、すべてのレコードコンポーネントと書き込み可能なプロパティに列が必要です。SQLの別名、
  `mapColumn`、またはクラスのプロパティなら `excludeProperty(name)` を使います。`@DbColumn` を付けた
  プロパティでも、プロパティ名と同じ別名を使えます。
- `@DbTransient` のプロパティに列は不要ですが、結合などで結果に対応する列があれば値が入ります。
  `@DbChildren` のコレクションにも列は不要で、子は読み込まれません。列がないときは、どちらもJavaの初期値の
  ままです（レコードではnullまたはゼロ）。
- 余分な列は無視されます。重複したラベルや、2つの列が1つのプロパティに対応する場合は失敗します。
  別名で解消してください。
- プリミティブ型への SQL `NULL` は失敗します。値は共通の[値コンバーター](converters.md)で変換し、
  `java.time` 型はまずドライバーの型指定 `getObject` を使います。
- `String.class` や `Long.class` のようなスカラー型はちょうど1列が必要で、
  `mapColumn` と `excludeProperty` は指定できません。
  それ以外の生成方法には `RowMapper` を指定します。

### JSONプロパティ {#json-properties}

フィールドまたはrecordコンポーネントに `@DbJson` を指定すると、書き込み時に
プロパティをJSONへ変換し、読み取り時にJava型へ戻します。登録済みSchemaと型付き
クエリの射影で利用でき、CRUD、バッチ、tree/session操作でも共通の処理を使います。

```java
record Document(
    @DbId int id,
    @DbJson DocumentBody body,
    @DbJson Map<String, Object> attributes,
    @DbJson(ignoreUnknownProperties = true) Map<String, DocumentBody> versions
) {}

record DocumentBody(String title, List<String> tags) {}
```

`Map<String, T>`、`List<T>`、配列の入れ子を含め、宣言した型を保持します。
動的なMap値は、順序を保持するMap、List、文字列、真偽値、null、精度を保持する
BigInteger/BigDecimalになります。型引数なしのコレクション、ワイルドカード、
String以外のMapキー、具象コレクション型の宣言は拒否します。
Map/Listインターフェースと明示的な型引数を使ってください。

`ignoreUnknownProperties` の既定値は `false` です。`true` にすると、MapやListの
値に含まれるものも含め、未知のBean/recordメンバーを再帰的に無視します。
Mapのキーはすべてデータとして保持します。JSONにない参照型メンバーはnullになり、
プリミティブの欠落やnullはエラーになります。無視したメンバーは列全体を再保存すると
失われるため、保持したい場合はMapを使ってください。一部の列だけをSELECTする場合の
列の欠落制御とは独立した設定です。

プログラムによるマッピングでは `EntityMapping.of(Document.class).json("body")`
と `.json("versions", true)` を使えます。対応するアノテーションの設定を上書きします。
Schema列にはJSON/JSONBまたは文字列型が必要です。新しい列を宣言する場合は、
`@DbColumn(type = DataType.JSON)` またはDialectの `typeName` で保存型を選んでください。
アノテーションだけでは保存型を推測せず、DDLも適用しません。
ID、自動生成、version、監査、除外、子プロパティとの併用はできません。

SQL NULLはJavaのnullへ変換し、JavaのnullはSQL NULLとして保存します。
JSONリテラルのnullもJavaのnullになり、再保存するとSQL NULLになります。
指定したStringはJSONの文字列値です。JSONテキストをそのまま保持するStringには
指定しないでください。不正なJSON、キーの重複、後続文書、値の種類の不一致、
オーバーフロー、非有限数はプロパティ情報付きのエラーになります。
このJSON専用の方針で共通Converterの挙動は変わらず、保存データから多態的なJava型を推測しません。

任意のSQLパラメーター、スカラーのクエリ結果、独自RowMapper、Schema Rowの直接操作、
ファイル取り込みの変換規則は変わりません。組み込みH2で往復をテストしていますが、
すべてのDBの実エンジンでJSON対応を確認したことにはなりません。
JSON/JSONBのtree読取は、ドライバのバイト配列やラッパーをシリアライズする代わりに、
JDBCのJSONテキストを保持するよう修正しました。

### Beanの一部プロパティだけを取得する {#partial-bean-results}

Beanの一部のプロパティだけを取得する場合は、`query(Bean.class)` の前に
`ignoreMissingProperties(true)` を指定します。

```java
public class EmployeeBean {
    public Long id;
    public String name;
    public String memo = "";
}

List<EmployeeBean> employees = jdbc.sql("SELECT id, employee_name AS name FROM employee")
    .ignoreMissingProperties(true)
    .query(EmployeeBean.class)
    .list();
```

列がないプロパティは、コンストラクターやフィールド初期化子が設定した値を保持し、setterを呼びません。
この例では `memo` は空文字列のままです。列がないプリミティブ型のプロパティも同様です。
列が存在してSQLのNULLが返る場合は別で、参照型にはnullを代入し、プリミティブ型への代入は引き続き失敗します。

設定の既定値はfalseです。クエリ作成時に固定し、`list()`、`single()`、`optional()`、`stream()` に適用します。
`prepare()` の診断にも、欠けたプロパティを許容する方針を表示します。
明示的な `mapColumn` と `excludeProperty` の名前の検証、重複や曖昧なマッピングの検出、変換失敗の検出は維持します。

この設定は、型付きSQLクエリのBean結果だけに適用します。recordでは必要なコンストラクター引数をすべて取得する必要が
あるため、一部だけを取得する場合は専用のrecordか `RowMapper` を使ってください。スカラー、Map結果、独自マッパー、
結果全体の抽出、SQLによる書き込みではこの設定を拒否します。オブジェクト読み取りとストアドプロシージャーの
マッピングは既存の規則を維持します。

## SQLリソース {#sql-resources}

```java
var jdbc = SqlappJdbcClient.builder(dataSource).resourceRoot("sql").build();
var query = jdbc.sqlResource("employee/search.sql")
    .param("departmentId", departmentId)
    .query(EmployeeSummary.class);
```

パスはクライアントのクラスローダー上で `resourceRoot` の下にそのまま使われます。拡張子や
ダイアレクト別のファイルは推測しません。解析済みリソースはクライアントとダイアレクトごとに
キャッシュされます。開発中は `cacheSqlResources(false)` で無効にできます。`include` 指示の
解決には `includeRegistry(...)` を使います。

`sql(...)` と `countSql(...)` に渡すテキストも、クライアントとダイアレクトごとに1回だけ解析します。
クライアントは最近使われた10,000件を保持します。上限は `sqlTextCacheSize(...)` で変更でき、0 を
指定するとキャッシュを無効にします。クライアントはアプリケーションで1つを使い続け、値は
`param(...)` で渡してください。値を文字列連結するとテキストが毎回変わり、そのたびに解析します。

## 件数取得 {#counts}

`count()` は、評価後の検索結果の行数を `long` で返します。DISTINCT、GROUP BY/HAVING、結合、
UNION/UNION ALL の意味は保たれ、1行を返す集約クエリーは1件と数えます。明示的な `LIMIT`、
`OFFSET`、`TOP`、`FETCH` 句は保持されます。行マッパーは呼ばれず、検索結果の行も読みません。

明示的な件数SQLがない場合は、評価後のSQLを導出表で包みます
（`SELECT COUNT(*) FROM (...) sqlapp_count`）。バインドパラメーターも行数制限もない外側の
`ORDER BY` は削除し、それ以外は残します。バインドの並びは変わりません。

| ダイアレクト | 包み方 |
|---|---|
| PostgreSQL、MySQL、MariaDB、CockroachDB、YugabyteDB、H2、HSQLDB、SQLite、DuckDB、Firebird、Informix、SAP HANA | 導出表の別名付きで `COUNT(*)` |
| Oracle | インラインビューの別名付き（`AS` なし）で `COUNT(*)` |
| SQL Server | `COUNT_BIG(*)`。`TOP`/`OFFSET` なしで残る `ORDER BY` と名前のない列は拒否 |
| Db2 | 導出表の別名付きで `COUNT_BIG(*)` |
| その他 | 未対応。明示的な件数SQLを使う |

実行テストの対象は H2、HSQLDB、SQLite、DuckDB、PostgreSQL 17、MySQL 8.4、MariaDB 11.8、
CockroachDB 25.4、YugabyteDB、Oracle 23ai、SQL Server 2022、Db2 11.5、Firebird 5.0、
Informix 14.10、SAP HANA 2.0 です。

先頭の `WITH` 句は件数SQLの先頭に残し、本体のクエリーだけを包みます。そのため、導出表の中に
`WITH` を書けない SQL Server でも有効なSQLになります。

```sql
WITH staff AS (SELECT employee_id FROM employee WHERE department_id = ?)
SELECT COUNT(*) FROM (
SELECT employee_id FROM staff
) sqlapp_count
```

自動で認識するのは
`WITH [RECURSIVE] name [(columns)] AS [[NOT] MATERIALIZED] (query), ...` の形です。
`SEARCH` 句や `CYCLE` 句、Oracle の `WITH FUNCTION` などそれ以外の形では、本体のクエリーの前に
コメント `/*%count*/` を書きます。その前の部分はそのまま残ります。このコメント自体は件数SQLから
除かれ、`list()` やSQLクライアントでは何もしません。

```sql
WITH RECURSIVE tree (id, parent_id) AS (...) SEARCH DEPTH FIRST BY id SET ordinal
/*%count*/
SELECT id FROM tree ORDER BY ordinal
```

挿入・更新・削除・マージを行うCTE（件数取得で再実行されるため）、分離できない `WITH` 句、
位置が誤っているか重複した `/*%count*/`、複数文、`SELECT ... INTO`、ロックや `FOR` 句、
オプティマイザーヒント、射影の名前の重複、括弧などの不整合があるSQLは、SQLを実行する前に
自動変換を拒否します。理由は
`CountQueryException#getStructure()` で分かります。その場合は完全な件数SQLを指定します。
指定した件数SQLが優先され、同じパラメーターを使います。`list()` と `stream()` は検索SQLのままです。

```java
var counted = query.countSql("""
    SELECT COUNT(*) FROM employee
    WHERE 1 = 1
    /*if departmentId != null*/
      AND department_id = /*departmentId*/0
    /*end*/
    """);
long total = counted.count();
long fromResource = query.countSqlResource("employee/search-count.sql").count();
```

件数の結果は、ちょうど1行・1列で、NULLでない整数の非負値かつ `long` の範囲内でなければ失敗します。

## Map結果と結果全体の処理 {#map-results-and-whole-result-processing}

行の型を省略した `query()` はMapを返します。通常のクエリの終端操作である
`list()`、`single()`、`optional()`、`stream()`、`count()` をすべて使えます。

```java
List<Map<String, Object>> rows = jdbc.sql("SELECT id, name FROM employee")
    .query().list();
Map<String, Object> row = jdbc.sql("SELECT id, name FROM employee WHERE id = /*id*/0")
    .param("id", 1).query().single();
```

MapのキーはJDBCの列ラベルをそのまま保持し、列順に並びます。キーの参照では大文字と小文字を区別します。
列ラベルは空白にできず、大文字と小文字を無視して一意である必要があります。結果が0行でも検証します。
JOINで列名が重なる場合はSQLの別名を使ってください。SQLのNULLはnullのままです。Mapは変更できません。
BLOB、CLOB、SQLXML、SQL ARRAYは、JDBCリソースを閉じる前にバイト配列、文字列、Java配列として
読み込みます。大きな値は多くのメモリーを使います。その他の値はドライバーのJava型を保持します。
プロパティのマッピング指定である `mapColumn` と `excludeProperty` は使えません。

JOINした複数の行を集約するには、`ResultSetExtractor` を受け取る `extract(...)` を使います。

```java
Map<Long, List<String>> children = jdbc.sql("""
    SELECT p.id AS parent_id, c.name AS child_name
    FROM parent p LEFT JOIN child c ON c.parent_id = p.id
    ORDER BY p.id, c.id
    """).extract(rs -> {
        Map<Long, List<String>> grouped = new LinkedHashMap<>();
        while (rs.next()) {
            var names = grouped.computeIfAbsent(rs.getLong("parent_id"), id -> new ArrayList<>());
            String name = rs.getString("child_name");
            if (name != null) names.add(name);
        }
        return grouped;
    });
```

コールバックは先頭行の直前にある結果を受け取り、自分でカーソルを進めます。結果が0行でも呼び出します。
JDBCリソースに依存しない値を返し、ResultSet、Statement、Connectionを閉じたり保持したりしないでください。
成功、途中でのreturn、失敗のいずれでも、既存の接続所有権の規則に従ってクライアントがリソースを解放します。
SQLExceptionは通常の例外変換を通り、SQLを `getSql()` に保持します。

パラメーター、SQLリソース、`fetchSize`、`queryTimeout` を使えます。フェッチサイズはドライバーへのヒントで、
サーバー側ストリーミングを保証しません。`streamingMode` は拒否します。ストリーミングの前提条件を検証する場合は
`query(...).stream()` を使ってください。他のクエリと同様、SQLが書き込みを行う場合はトランザクションを使います。

## SQLによる更新 {#updating-with-sql}

`update()` は、テンプレートとして書いたINSERT、UPDATE、DELETE、MERGE、DDLを実行し、影響行数を返します。

```java
long closed = jdbc.sql("""
    UPDATE employee SET status = 'CLOSED'
    WHERE department_id = /*departmentId*/0
    """)
    .param("departmentId", departmentId)
    .update();
```

Schemaも型の登録も要りません。パラメーター、リソース、`queryTimeout` はクエリと同じように使えます。
`mapColumn`、`excludeProperty`、`fetchSize`、`streamingMode` を指定すると拒否します。0件を含め、
何行に影響しても正常な結果です。負の値（`Statement.SUCCESS_NO_INFO`）は、ドライバーが行数を把握していないことを表します。
失敗すると `WriteException` を送出し、その `getResult()` はnullです。

データソースのクライアントでは、呼び出しごとにコミットします。複数の呼び出しをまとめる方法は
[トランザクション](#transactions)を参照してください。データベースがトランザクション内での実行を許さない文は、
この方法では実行できません。`INSERT ... RETURNING` のように行を返す文の結果を読むには、トランザクションの中で
`query(...)` を使います。単独のクエリでは、確実にはコミットされません。

### SQLのバッチ更新 {#sql-batches}

`batchUpdate(...)` はパラメーターのMapを入力順に処理します。Schemaもエンティティの登録も不要で、
`update()` と同じトランザクション規則を使います。

```java
long[] counts = jdbc.sql("UPDATE employee SET name = /*name*/'x' WHERE id = /*id*/0")
    .batchUpdate(List.of(
        Map.of("id", 1, "name", "Alice"),
        Map.of("id", 2, "name", "Bob")));
```

行ごとのパラメーターは、`param` または `params` で指定した共通パラメーターを上書きします。nullも値として
使えますが、nullを許すMap実装を使ってください。共通の `paramSupplier` は入力ごとに1回評価し、対応する
JDBCの実行が終わるまで生成したリソースを保持します。ストリームやReaderの値の直接指定は拒否します。
入力のパラメーターMapは実行前にコピーします。

既定のバッチサイズは500で、`batchUpdate(rows, batchSize)` で変更できます。評価後のSQLが同じ連続する入力は
1つのPreparedStatementを使い、動的SQLの形が変わる箇所で分割します。順序は変えません。JDBCのバッチと
評価済みバインドリソースの数はバッチサイズで制限されますが、入力コレクション、コピーしたパラメーターMap、
返却する件数はメモリーに保持します。バッチ非対応を報告するドライバーでは逐次更新します。実行開始後の
ドライバーエラーは再試行しません。`queryTimeout` は各文に適用します。空の入力は接続を取得せず空の配列を返します。

件数は入力順で返し、`Statement.SUCCESS_NO_INFO` をそのまま保持します。失敗または不完全な件数は
`SqlBatchException` になります。`getUpdateCounts()` は完了したグループと、失敗したグループが報告した件数を
`Statement.EXECUTE_FAILED` も含めて保持します。これは実行件数であり、コミット済みの変更ではありません。
失敗時は自分で所有するトランザクションをロールバックし、データベースとSQLがロールバックに対応する場合は
前のチャンクも取り消します。暗黙のコミットや非トランザクショナルなストレージには、データベースの規則が適用されます。
参加したトランザクションでは所有者がロールバックする必要があります。
原因のSQLExceptionにはドライバーの部分的な件数と連鎖した例外を保持し、
分かる場合は `getSql()` が失敗したSQLを示します。バッチ入力と生成キーの対応付けは行いません。
必要な場合はオブジェクト書き込みを使ってください。

### SQLからの生成キー取得 {#generated-keys-from-sql}

`updateAndReturnKeys(...)` は、影響行数とJDBCが報告した全生成キー行を含む `SqlUpdateResult` を返します。

```java
SqlUpdateResult inserted = jdbc.sql("INSERT INTO employee (name) VALUES (/*name*/'x')")
    .param("name", "Alice")
    .updateAndReturnKeys("id");
long affected = inserted.updateCount();
List<Map<String, Object>> keys = inserted.generatedKeys();
```

列名を省略すると `Statement.RETURN_GENERATED_KEYS` を指定し、列名を指定するとJDBCの列名指定オーバーロードを
使います。列名は空白にできず、一意である必要があります。対応状況、列ラベル、Java型、返却する行の数と順序は
ドライバーによって異なります。空のリストはドライバーがキー行を返さなかったことを表し、挿入行との1対1の対応は
推測しません。キー行は上記のMapの規則に従い、自分で所有するトランザクションをコミットする前に読み取ります。
キーの読み取り中に失敗すると、自分で所有するトランザクションをロールバックします。既存のトランザクションに
参加する場合、結果が返ったことはコミット済みを意味しません。バッチと生成キー取得は、`update()` と同様に
クエリ専用の設定を拒否します。

## ストアドプロシージャーの呼び出し {#calling-stored-procedures}

`call()` はストアドプロシージャーや関数を実行します。通常はJDBCのエスケープ構文で書き、
パラメーターはすべてバインドコメントにします。

```java
SqlCallResult result = jdbc.call("{call add_employee(/*name*/'x', /*id*/0)}")
    .param("name", "Alice")
    .outParam("id", DataType.BIGINT)
    .execute();
Long id = result.get("id", Long.class);
```

| 宣言 | 用途 |
|---|---|
| `param(name, value)` | 入力パラメーター。クエリと同じです |
| `outParam(name, type)` | 出力パラメーター、または `{/*result*/0 = call f(/*n*/0)}` の戻り値 |
| `inOutParam(name, value, type)` | 入出力パラメーター |
| `outCursor(name, Row.class)` | カーソルの出力パラメーター。`cursor(name, Row.class)` で読み取ります |
| `resultSet(Row.class)` | プロシージャーが返す次の結果セット。`rows(index, Row.class)` で読み取ります |

```java
List<Employee> employees = jdbc.call("{call find_employees(/*departmentId*/0)}")
    .param("departmentId", departmentId)
    .resultSet(Employee.class)
    .execute()
    .rows(Employee.class);
```

- 行は[クエリ](#result-mapping)と同じ規則、または `RowMapper` でマッピングします。既定では行、カーソル、
  ラージオブジェクトを `execute()` が戻る前にすべてメモリーに読み込みます。
  逐次処理には、下記のコールバックを使ってください。
- `/*id;type=BIGINT;direction=Output*/0` のように、テンプレートで方向と型を宣言することもできます。
  その場合、`outParam` は不要です。
- 入力値が不足している場合や、出力パラメーターに型がないか、ちょうど1回使われていない場合は、呼び出しを
  実行する前に失敗します。宣言より少ない結果セットしか返らない場合も失敗します。宣言を超える結果セットは
  読み取らず、その数を `undeclaredResultSets()` が返します。
- `callResource(path)` は[SQLリソース](#sql-resources)から呼び出しを読み込みます。
- 呼び出しは書き込みを伴う場合があるので、[`update()`](#updating-with-sql)と同じようにトランザクションを使います。
  データソースのクライアントでは単独でコミットし、Springでは読み書き可能なトランザクションが必要です。
  失敗すると `WriteException` を送出します。自分でコミットやロールバックをするプロシージャーには対応していません。

ドライバーによる違いは次のとおりです。

| データベース | 注意点 |
|---|---|
| PostgreSQL | 出力パラメーターの型は、宣言された型と正確に一致する必要があります。プロシージャー（`CREATE PROCEDURE`）を呼び出すには、JDBC URLに `escapeSyntaxCallMode=callIfNoReturn` を指定します。既定では、ドライバーは関数だけを呼び出します |
| H2、HSQLDB | 関数は値を結果セットで返します。`{call f(/*n*/0)}` と `resultSet(Long.class)` を使ってください |

呼び出しはHSQLDB、H2、PostgreSQL 17、Oracle 23ai、MySQL 8.4、SQL Server 2022でテストしています。

### 大きなプロシージャ結果の逐次処理 {#processing-large-procedure-results}

行ごとのコールバックを指定すると、クライアント側で結果セットを全件保持しません。呼び出しは同期的で、
各行のマッピングと処理が終わってから次の行へ進みます。従業員一覧に続いて件数を返すプロシージャなら、
大きな一覧を逐次処理し、小さい件数の結果だけを保持できます。

```java
SqlCallResult result = jdbc.call("{call find_employees_with_count(/*departmentId*/0)}")
    .param("departmentId", departmentId)
    .fetchSize(500)
    .resultSet(Employee.class, this::process)
    .resultSet(Long.class)
    .execute();
long total = result.rows(1, Long.class).getFirst();
```

独自の `RowMapper` とコールバックを指定するオーバーロードも同じ規則に従います。
OUTカーソルでは、対応するコールバックのオーバーロードを使います。

```java
SqlCallResult result = jdbc.call("{call export_employees(/*rows*/?)}")
    .outCursor("rows", Employee.class, this::process)
    .fetchSize(500)
    .execute();
```

カーソルへの直接アクセス、集約、途中終了、LOB内容のストリーム処理には `ResultSetConsumer` を使います。
先頭行の直前にある結果を受け取り、自分でカーソルを進めます。空の結果でも呼び出します。

```java
jdbc.call("{call export_payloads()}")
    .resultSet(rs -> {
        while (rs.next()) {
            try (var input = rs.getBinaryStream("payload")) {
                if (input != null) input.transferTo(output);
            } catch (java.io.IOException failure) {
                throw new java.sql.SQLException("Cannot export payload", failure);
            }
        }
    })
    .execute();
```

`outCursor` の直接ハンドラーも同じように使えます。途中でreturnすると、その結果を閉じて後続の結果と出力の
読み取りを続けます。プロシージャのキャンセルや強制ロールバックは行いません。ResultSet、Statement、Connectionを
閉じたり保持したりせず、コールバック内で同じ接続を使って別の文を実行しないでください。
LOBストリームはコールバック中に読み取って閉じ、保持しないでください。行ごとのコールバックは、実際に行がある場合だけ呼び出します。

通常の結果セットは宣言順に処理し、更新件数は `updateCounts()` に保持します。その後、OUTパラメーターと
OUTカーソルをバインド順に読み取ります。コールバック処理と全件取得は混在できます。
`processedResultSets()` はコールバックで処理した結果セットの0始まりの番号、`processedCursors()` は
対応するOUTカーソル名を返します。空の結果や途中終了も含みます。コールバックで処理した行に対する
`rows(...)` と `cursor(...)` は、保持していないことをエラーで示し、空の結果としては返しません。

コールバックで失敗すると、その結果、文、評価済み入力リソースを解放し、呼び出しを失敗させます。自分で所有する
トランザクションはDBのトランザクション対応に従ってロールバックし、参加したトランザクションでは所有者が
ロールバックを管理します。SQLExceptionは通常の例外変換を使います。コールバックは、自分で所有する
トランザクションをコミットする前に実行します。コールバック内の外部への副作用はDBのロールバックでは取り消せず、
後続の結果やコミットで失敗する場合もあります。

`fetchSize` は正の値のJDBCヒントです。明示すると文の実行前と各結果セット・カーソルに適用し、省略時は
従来どおり結果セットに500行のヒントを適用します。クライアント側の行リストは作りませんが、ドライバーのバッファが
一定量に収まることやサーバー側ストリーミングは保証しません。使用するドライバーのプロシージャとカーソルの動作を
検証してください。LOBを含む通常のスカラーOUTパラメーターは引き続き全体を読み込みます。コールバック実行は
HSQLDBと、Spring内のH2関数でテストしています。OUTカーソルの読み取り順序と10万行の逐次処理はJDBCの模擬実装で
検証しており、外部のOracleやPostgreSQLサーバーでは検証していません。

## ストリーミング {#streaming}

```java
try (Stream<EmployeeSummary> rows = jdbc.sqlResource("employee/search.sql")
        .param("departmentId", departmentId)
        .fetchSize(500)
        .query(EmployeeSummary.class)
        .stream()) {
    rows.forEach(this::process);
}
```

- 必ず try-with-resources を使います。終端操作、`findFirst()`、`limit()`、例外ではJavaの
  ストリームはクローズされません。`close()` は何度呼んでも安全です。EOFや読み取り・マッピングの
  失敗でもリソースは解放されます。
- 結果は前方専用・読み取り専用です。`fetchSize` の既定値は500で、行数の上限ではなく
  ドライバーへのヒントです。ストリームは逐次処理専用で、開いたスレッドで消費する必要があります。
- データソースから作ったクライアントは、ストリームの間、自動コミットを無効にした専用接続を保持し、
  読み取り範囲をロールバックで終えて自動コミットを元に戻してから接続を返します。何もコミットしません。
- 借用した接続（`SqlappJdbcClient.builder(connection)`）は、コミット・ロールバック・クローズ・
  設定変更を一切しません。ストリームをクローズするまで、その接続で他のSQLを実行しないでください。

既知のドライバーの前提条件は、SQLを実行せずに実行前に確認します。選ばれたモードは
`client.streamingProfile()` で確認できます。

| ドライバー | モードと前提条件 |
|---|---|
| PostgreSQL pgJDBC | カーソルフェッチ。借用した接続は自動コミットを無効にしておく |
| MySQL Connector/J | `useCursorFetch=true` が必要。または `StreamingMode.MYSQL_ROW_BY_ROW` を選ぶ |
| SQL Server | アダプティブ応答バッファリング。`responseBuffering=full` は拒否 |
| Oracle | 前方専用フェッチ |
| H2、HSQLDB、その他 | 遅延マッピング。ドライバー側のバッファ量の上限は保証しない |

これらのモードはドライバーのドキュメントに従っています。ストリーミングの結果はH2とHSQLDBでテストしています。
さらに2026-12-26に、ストリームを開いている間のヒープ使用量を測定しました（`StreamingRetrievalTests`）。
約15 MiBの64,000行をフェッチサイズ500で、PostgreSQL 17、MySQL 8.4（カーソルフェッチ）、TiDB、
MariaDB 11.8、CockroachDB 25.4、YugabyteDB、Oracle 23ai、SQL Server 2022、Db2 11.5、Firebird 5.0、
Informix 14.10、SAP HANA 2.0、SQLite、DuckDBでストリーミングしました。最初の1,000行を読んだ時点で、
どのDBもヒープ使用量は1 MiB未満でした。同じ行を `list()` で読むと約20 MiBです。「その他」の行のドライバーについては、
これはそのドライバーのバージョンと設定での測定値であり、ドキュメントで保証された性質ではありません。そのため
`boundedBufferingVerified()` は `false` のままです。

## オブジェクトの書き込み {#writing-objects}

オブジェクトの書き込みには、共有のSchemaモデルと登録したJavaマッピングを使います。
`schema(...)` を指定しなければ、`build()` が読み取り用の接続を1つ取得し、既存のダイアレクト別
メタデータリーダーで登録テーブルの定義を取得します。

```java
var jdbc = SqlappJdbcClient.builder(dataSource)
    .register(Employee.class, OrderLine.class)
    .build();

jdbc.insert(employee);
```

テーブルの識別情報を列挙し、対応するテーブルの列、キー、制約、生成値のメタデータを共有リーダーで読み込みます。
JavaのプロパティからDBの型やキーを推測せず、DDLやDMLも実行しません。修飾しない名前は接続先カタログ内で
一意である必要があります。曖昧な場合はアノテーションかプログラムのマッピングでスキーマやカタログを指定します。
明示したカタログへのアクセスは、DBとダイアレクトリーダーの対応が必要です。テーブルは事前に存在し、接続には
メタデータの読み取り権限が必要です。リーダーの未対応、テーブルの不存在や曖昧さ、取得失敗はクライアント構築を失敗させます。

マッピングは1回だけコンパイルして検証します。その後の操作とトランザクション用クライアントは同じスナップショットを
再利用するため、DBの定義を変更した場合はクライアントを作り直してください。
明示したSchemaオブジェクトはコピーせず共有します。クライアントの構築後、その利用中は、渡したカタログ、
スキーマ、テーブルとその配下のオブジェクトを変更しないでください。これはクライアントの不変性とスレッド安全性の前提です。
取得した接続は解放し、借用接続のトランザクションは変更も終了もしません。対応状況とメタデータの完全性は既存リーダーに依存し、
自動取得はH2とHSQLDBでテストしています。

オフラインやアプリケーション管理のSchemaを使う場合は、Schema XMLやエクスポートなどから明示的に渡します。
空のSchemaを含め、`schema(...)` を1回でも指定するとクライアント全体の自動取得を無効にします。
明示した定義が正となり、不足するテーブルをDBから補わずエラーにします。この場合、構築時にDBへアクセスしません。

```java
var jdbc = SqlappJdbcClient.builder(dataSource)
    .schema(catalog)
    .register(Employee.class, OrderLine.class)
    .build();
```

型は `@DbTable` で指定したテーブル、または単純名をスネークケースにした名前のテーブル
（`OrderLine` なら `order_line`）に対応します。各フィールドは同名の列またはスネークケースにした名前の列に
対応し、`@DbColumn("employee_name")` で上書き、`@DbTransient` で除外できます。名前はまず完全一致で探し、
次に大文字小文字を区別しない一意な一致で探します。テーブルや列が曖昧または見つからない場合は
`build()` で失敗します。主キーはSchemaの定義が正です。`@DbId` は省略でき、指定する場合はその列と
完全に一致する必要があります。マッピングはすべてのキー列を含む必要があります。identity列はデータベースが
生成する値として扱い、それ以外の生成列は `@DbGenerated` で示します。プログラムで指定する場合は
`EntityMapping.of(Employee.class).table("staff").column("name",
"staff_name")` を使い、アノテーションより優先されます。

### デプロイ済みアプリのスキーマ変更 {#schema-changes-in-deployed-applications}

コンパイルしたSchemaスナップショットは自動更新しません。既存のJava型がマッピングしない列を追加しただけでは、
クライアントを再生成する前も後も、update、merge、ツリー挿入、セッション更新を妨げません。
挿入ではその列を省略するため、必須値が不足するとDBが拒否する場合があります。カスタムのセッションSELECTには、
マッピング済みの更新列、主キー、親関係のキーが必要ですが、無関係な未マッピング列は不要です。

ローリングデプロイでは、まず互換性のあるnull許容列やデフォルト付き列を追加し、それを使うアプリをデプロイします。
古い列の削除やリネームは、旧インスタンスがすべて利用を終えてから行います。必須列を追加する前に、
旧アプリ、デフォルト、トリガーのいずれかが値を供給できるようにしてください。マッピング済み列がなければ、
自動取得時のbuildで失敗します。稼働中のクライアントはSQL実行時に失敗する場合があります。
マッピング、型、キーを意図的に変更する場合は再生成し、明示Schemaもアプリと同期させます。
列を追加しても旧Javaクラスが自動的にその列を扱うことはありません。アプリのクエリではSELECT列を明示し、
リクエストの部分更新では更新列を指定し、同時編集にはバージョンのプロパティを使ってください。

### 主キーによる読み取り {#reading-by-primary-key}

`find` は登録済みの型を1行読み取ります。キーに一致する行がなければ空の `Optional` を返します：

```java
Optional<Employee> employee = jdbc.find(Employee.class, 1L);
Optional<OrderLine> line = jdbc.find(OrderLine.class, Map.of("orderId", 1, "lineNo", 2));
```

複合キーの場合は、キーの各プロパティ名と値のMapを渡します。キーの不足やnull、キー列で表せない数値は、
SQLの実行前に `IllegalArgumentException` で失敗します。マッピングしたすべての列を読み取り、
検索と同じ方法で変換します。子のコレクションは読み込まず、行のロックもしません。エンティティを書き戻す前に
他の変更を検出するには、[バージョンプロパティ](#optimistic-locking)を使います。それ以外の条件にはSQLを使います。

### 挿入と生成値 {#insert-and-generated-values}

```java
var employee = new Employee(null, "E1", "Alice");
WriteResult<Employee> result = jdbc.insert(employee);
Long id = employee.getId();
```

生成されるプロパティはnullにしておきます（ラッパー型を使ってください）。値はJDBCの生成キーで読み取り、
変更可能なエンティティに書き戻し、結果にも保持します。レコードは変更しないので、
`result.generatedValuesOf(record)` で値を取得します。生成されるプロパティに値を指定した場合は、
`WriteOptions.defaults().preserveGeneratedValues()` を設定しない限り拒否します。

失敗やロールバックが起きても、エンティティは元に戻りません。書き戻し済みの生成値は、行が存在しなくても残ります。
再試行の前に、生成されるプロパティをnullに戻すか、エンティティを作り直してください。ツリーの書き込みでは、
親の生成キーからコピーされた外部キーもnullに戻します。戻さないと、再試行は拒否されます。
レコードは変更しないので、そのまま再利用できます。

`Column.setSequenceName` を設定した列も、生成される列として扱います。`insert`、`batchInsert`、ツリーの挿入は、
INSERTの前にシーケンスから値を取得するので、テーブル側にその列の既定値は要りません。テスト済みのデータベースは、PostgreSQL 17、
CockroachDB、YugabyteDB、Oracle、SQL Server 2022、Db2、Informix、SAP HANA、H2、HSQLDB、DuckDBです。
シーケンス名は、大文字と小文字も含めて、データベースに保存されている名前として扱います。MariaDBやFirebirdなど、
ダイアレクトがこの機能に対応していない場合は、シーケンスを使う既定値が列に必要で、ツリーの挿入ではこの列に値を設定できません。

SQL Serverで識別列の値を指定するには `SET IDENTITY_INSERT` が必要です。クライアントは、必要な文の前後だけでこれをONにし、
失敗した場合も含めてOFFに戻します。1つのセッションでONにできるテーブルは1つだけで、クライアントからはその状態が見えません。
そのため、クライアントが所有しない接続（`builder(connection)` やSpring）では書き込みを拒否します。セッションでONにしていないことを
`identityInsertInitiallyOff()` で宣言すれば書き込めます。OFFに戻せなかった場合は `SESSION_STATE` で失敗します。
このとき、所有する接続は破棄しますが、借りた接続は呼び出し側で破棄してください。

nullのプロパティはSQLのNULLを挿入します。代わりに列のデフォルト値を使うには、
`useDatabaseDefault("note")`（すべての入力でその列を省略）または
`defaultWhenNull("note")`（値がnullの入力だけ省略）を使います。

### 更新と削除 {#update-and-delete}

`update(entity)` は、マッピングしたキー以外のすべての列をnullも含めて書き込む全状態の更新で、
主キーのすべての列で行を特定します。差分更新ではありません。マッピングしていない列は、
DBが管理する監査列も含めて変更しません。指定したプロパティだけを書き込むには `updateColumns(entity, "name")` を使います。
`delete(entity)` は主キーで行を特定します。キーの一部がnullの場合は、SQLを実行する前に失敗します。
主キーの変更はサポートしません。集合に対する更新や削除には[SQL](#updating-with-sql)を、
同時更新の検出には[バージョンのプロパティ](#optimistic-locking)を使ってください。

影響行数は入力ごとに報告します。0件は正常に完了した結果で、エラーではなく、行が存在しないことの
証明でもありません。一致した行ではなく変更された行を数えるドライバーは、値が変わらない行に0を返します。
JDBCの `SUCCESS_NO_INFO` は不明のまま扱います。キーによる書き込みで2行以上に影響した場合は失敗します。
入力ごとに影響行数がちょうど1行であることを求めるには `WriteOptions.defaults().expectOne()` を設定します。

### 楽観的ロック {#optimistic-locking}

読み取った後に別のトランザクションが行を変更または削除したことを検出するには、バージョンのプロパティに
`@DbVersion` を付けるか、`EntityMapping.version("version")` で指定します。

```java
public class Product {
    private Long id;
    private String name;
    @DbVersion
    private Long version;
    // getters and setters
}

try {
    jdbc.update(product);
} catch (WriteException e) {
    if (e.getReason() == WriteException.Reason.VERSION_CONFLICT) {
        // read the row again, then retry or tell the user
    }
}
```

プロパティの型は `long`、`int`、`short` またはそのラッパーで、通常の整数列に対応させます。
列名だけで検査が有効になることはありません。

| 操作 | 動作 |
|---|---|
| `insert` | nullのバージョンは0として挿入し、それ以外の値はそのまま挿入します |
| `update`、`updateColumns` | 主キーとバージョンで行を特定し、バージョンを1増やします |
| `delete` | 主キーとバージョンで行を特定します |
| `merge` | バージョンを検査できないため拒否します |

一致する行がない場合、書き込みは `VERSION_CONFLICT` で失敗します。バッチで1件でも競合すると、バッチ全体をロールバックします。
`getResult()` で影響行数が0のエントリが、失敗したJDBCバッチの中で競合した入力です。バージョンがnullの場合はSQLを実行する前に
拒否するので、列を追加するときは `NOT NULL DEFAULT 0` などで既存の行にもバージョンを設定してください。
ドライバーは入力ごとの影響行数を返す必要があります。バッチで `SUCCESS_NO_INFO` を返す場合は、競合を見逃さないように失敗させます。

可変エンティティには、書き込みが成功した後で新しいバージョンを設定します。データソースのクライアントではコミットの後、
それ以外では文の実行後です。レコードのバージョンは変わらないので、新しい値は `result.generatedValuesOf(record)` で
読み取ります。自分で管理するトランザクションを後でロールバックした場合、エンティティには新しいバージョンが残ります。
再試行する前に行を読み直してください。

[ツリーセッション](#tree-session)は、更新と削除のときに、行と一緒に読み取ったバージョンを検査します。この値は変更しないでください。
競合すると、同じ理由の `TreeWriteException` を送出します。`insertTree` は `insert` と同じように最初のバージョンを設定します。
更新したエンティティには、そのルートのバッチを実行した時点で新しいバージョンを設定し、後のバッチが失敗しても元に戻しません。
自分で書いたSQLでは、バージョンの検査と加算もSQLに書く必要があります。Springでは、競合は
`OptimisticLockingFailureException` になります。

### 監査値 {#audit-values}

行をいつ、誰が書き込んだかを記録するプロパティに注釈を付けます。クライアントは `insert`、`update` と
それぞれのバッチ版で値を設定します。

```java
public class Employee {
    @DbId
    private Long id;
    private String name;
    @DbCreatedAt
    private LocalDateTime createdAt;
    @DbUpdatedAt
    private LocalDateTime updatedAt;
    @DbCreatedBy
    private String createdBy;
    @DbUpdatedBy
    private String updatedBy;
    // getters and setters
}

SqlappJdbcClient jdbc = SqlappJdbcClient.builder(dataSource)
        .auditClock(Clock.system(ZoneId.of("Asia/Tokyo")))
        .auditActorProvider(() -> currentUser.id())
        .register(Employee.class)
        .build();
```

注釈を使わない場合は `EntityMapping.createdAt("createdAt")`、`updatedAt(...)`、`createdBy(...)`、
`updatedBy(...)` を使います。プログラムで指定した役割は、その役割の注釈より優先します。1つの型が持てるのは
役割ごとに1つのプロパティだけで、1つのプロパティが持てる役割も1つだけです。

| 操作 | `@DbCreatedAt`、`@DbCreatedBy` | `@DbUpdatedAt`、`@DbUpdatedBy` |
|---|---|---|
| `insert`、`batchInsert` | プロパティがnullのときだけ設定します | 常に設定します |
| `update`、`updateColumns`、`batchUpdate` | SETに含めず、保存済みの値を残します | 常に設定します。`updateColumns` で指定しなくても設定します |
| `delete`、`batchDelete` | 設定しません | 設定しません |
| `merge`、`insertNotExists` とそのバッチ版 | 拒否します | 拒否します |

1回の呼び出しでは、すべての入力に同じ時刻と同じ実行者を使います。時計と提供関数は、値が必要な入力が
あるときだけ呼び出すので、削除ではどちらも呼び出しません。時刻の型は `Instant`、`OffsetDateTime`、
`LocalDateTime` です。ローカル時刻とオフセット付き時刻には時計のタイムゾーンを使います。既定の
`Clock.systemDefaultZone()` はJVMのタイムゾーンを使うので、ホストによって値が変わることがあります。
`LocalDateTime` は `TIMESTAMP` 列に、ほかの2つは `TIMESTAMP WITH TIME ZONE` 列に対応付けます。
時刻は列の小数秒の桁数（Schemaの値、なければ方言の既定値）に四捨五入し、繰り上がりは次の秒に進めます。
これにより、設定した値と保存される値が一致します。この時刻はクライアントの時刻で、コミット時刻では
ありません。実行者の型は `String`、`UUID`、`Byte`、`Short`、`Integer`、`Long`、`BigInteger`、
`BigDecimal` で、提供関数の値から変換します。提供関数がない、実行者がnull、または値を変換できない場合は、
SQLを実行する前に `INVALID_INPUT` で失敗します。実行者を勝手に補うことはありません。時計と提供関数は、
トランザクションの確認の後に呼び出し元のスレッドで実行します。そのためSpringでは現在のトランザクションの中で実行され、
提供関数は認証済みユーザーなど、スレッドに結び付いた情報を読み取れます。

可変エンティティには、[バージョン](#optimistic-locking)と同じように書き込みが成功した後で値を設定します。
レコードの値は変わりません。どちらの場合も `result.generatedValuesOf(entity)` で値を読み取れます。
失敗した書き込みでは何も設定しません。一致する行がなかった更新や、ドライバーが影響行数を返さなかった更新では、
監査値を報告しません。`useDatabaseDefault` と `defaultWhenNull` にはこれらのプロパティを指定できず、
`updateColumns` には作成時の役割のプロパティを指定できません。

`@DbCreatedAt(source = AuditSource.DATABASE)` のように `source = AuditSource.DATABASE` を指定すると、
クライアントはその列をINSERTとUPDATEに含めず、列の既定値やトリガーに値を設定させます。値は読み戻さず、
プロパティも変更しないので、必要なときは行を読み直してください。注釈は既定値もトリガーも作りません。
Javaスキーマ宣言は、確認を促すために `DATABASE_AUDIT_VALUE` を報告します。

[オブジェクトツリー](#object-trees)と[ツリーセッション](#tree-session)は、挿入と更新をするエンティティに値を設定し、
ルートのバッチごとに1つの時刻と実行者を使います。バッチのルートとそのすべての子孫が同じ値を使い、次のバッチは新しい値を
取得します。エンティティにはルートのバッチを実行した時点で値を設定し、後のバッチが失敗しても元に戻しません。
バージョンのプロパティがないツリーの更新は、一致する行がなかったことを検出しません。報告する値が保存された値であることを
保証したい場合は、バージョンを使って更新を検査してください。

Springでは、後でSpringがロールバックしたトランザクションの中で書き込んだ場合も、メモリー上の値は残ります。
再試行する前に行を読み直してください。Spring Bootでは、`SqlappJdbcClientCustomizer` のBeanで時計と提供関数を設定します。

```java
@Bean
SqlappJdbcClientCustomizer auditValues(Clock clock) {
    return builder -> builder.auditClock(clock)
            .auditActorProvider(() -> SecurityContextHolder.getContext().getAuthentication().getName());
}
```

データ移行などで過去の値を残すときは、監査の役割を持たない、同じテーブルの別のクラスで書き込みます。
[JavaデータからのBulk投入](#bulk-input-from-java)と[ファイルの取り込み](#importing-files)は、アプリケーションが
監査値を設定する型を拒否し、データベースが設定する監査列をデータベースに任せます。自分で書いたSQLでは監査値を設定しません。

監査値は、通常のビルドではH2とHSQLDBで、オプトインのDockerテストではSQLite、DuckDB、PostgreSQL 17、MySQL 8.4、
MariaDB 11.8、CockroachDB 25.4、YugabyteDB、Oracle 23ai、SQL Server 2022、Db2 11.5、Firebird 5.0、
Informix 14.10、SAP HANA 2.0でテストしています。`TIMESTAMP WITH TIME ZONE` の値は、その型を持つデータベースでだけ
テストしています。PostgreSQL、CockroachDB、YugabyteDBはこの値をUTCで返します。瞬間は設定した値と同じですが、
オフセットは同じとは限らないので、`OffsetDateTime` は `isEqual` で比較するか、`Instant` に対応付けてください。
FirebirdはSchemaの宣言にかかわらず小数秒を4桁、SAP HANAは7桁で保存し、設定する値はその桁数に丸めます。
SAP HANAでは `TIMESTAMP` の桁数を宣言しないでください。Databricksでは、[トランザクション](#transactions)で
説明するとおり書き込みを拒否します。

### マージ（UPSERT） {#merge-upsert}

`merge(entity)` と `batchMerge(entities)` は、ダイアレクトのネイティブな単一文UPSERTで、主キー
または `matchKey("code")` によって挿入または更新します。指定する照合キーは一意制約の列と一致する必要が
あります。照合キーの値はすべて非nullでなければなりません。生成キーを持つ新しい行には `insert` を使ってください。

| データベース | 方式 |
|---|---|
| H2 2.x、HSQLDB 2.x、DuckDB 1.4以降 | `MERGE` |
| PostgreSQL 9.5〜14、CockroachDB、YugabyteDB | `INSERT ... ON CONFLICT ON CONSTRAINT ... DO UPDATE` |
| PostgreSQL 15以降 | `MERGE` |
| SQLite 3.24以降 | `INSERT ... ON CONFLICT (columns) DO UPDATE` |
| MySQL、MariaDB | `INSERT ... ON DUPLICATE KEY UPDATE` |
| Oracle 10g以降 | `MERGE` |
| SQL Server 2008以降 | `MERGE ... WITH (HOLDLOCK)` |
| Db2、Firebird 2.1以降、Informix、SAP HANA、Vertica、Sybase / SAP ASE 15.7以降 | `MERGE` |
| Cloud Spanner | `INSERT OR UPDATE`（主キー照合のみ・全列上書き） |

それ以外のダイアレクトや古いバージョンは拒否します。SELECTしてからINSERTする方式や、UPDATEしてから
INSERTする方式への代替はありません。`MERGE` は、別のトランザクションが同じキーを同時に挿入すると
一意制約違反になることがあり、クライアントは再試行しません。MySQLとMariaDBはテーブルのいずれかの一意キーで
照合するため、一意キーが複数あるテーブルではマージを拒否します。既定ではマージは生成値を報告しませんが、
対応ダイアレクトでは `WriteOptions.returnGeneratedValues()` を明示指定して返却を受け取れます（下記参照）。
通常のビルドではH2とHSQLDB、任意実行のDockerテスト（`:sqlapp-core-dialect-test:dockerTest`）では
SQLite、DuckDB、PostgreSQL 16/17、MySQL 8.4、MariaDB 11.8、CockroachDB 25.4、YugabyteDB、
Oracle 23ai、SQL Server 2022、Db2 11.5、Firebird 5.0、Informix 14.10、SAP HANA 2.0、
Vertica 25.1、Sybase / SAP ASE、Cloud Spanner エミュレータで実行をテストしています。

#### マージからの生成値返却 {#returning-generated-values-from-merge}

```java
Employee employee = new Employee(null, "M1", "Alice", 1, "note");
WriteResult<Employee> result = jdbc.merge(employee,
        WriteOptions.defaults().matchKey("code").returnGeneratedValues().expectOne());
Long id = employee.getId(); // also available via result.generatedValuesOf(employee)
```

`WriteOptions.returnGeneratedValues()` はオプトイン設定で、`merge` と `batchMerge` 専用です。
各入力に対し、INSERT分岐（新規生成値）とUPDATE分岐（既存行の保持値）の双方で、照合キー以外の
DB生成列をネイティブ結果セットとして取得し、可変エンティティへ書き戻して `WriteResult.generatedValuesOf(input)` に
記録します。

| データベース | 返却構文 |
|---|---|
| H2 2.x | `SELECT <cols> FROM FINAL TABLE (MERGE INTO ...)` |
| PostgreSQL 9.5〜16、CockroachDB、YugabyteDB | `INSERT ... ON CONFLICT ON CONSTRAINT ... DO UPDATE ... RETURNING <cols>`（PG 15〜16は名前付き制約がある場合に `MERGE` から自動切替） |
| PostgreSQL 17以降 | `MERGE INTO ... RETURNING target_.<cols>` |
| SQLite 3.35以降 | `INSERT ... ON CONFLICT (<cols>) DO UPDATE ... RETURNING <cols>` |
| SQL Server 2008以降 | `SET NOCOUNT ON; DECLARE @sqlapp_out TABLE (...); MERGE ... OUTPUT INSERTED.<cols> INTO @sqlapp_out; SELECT <cols> FROM @sqlapp_out;`（トリガー対応） |
| Firebird 4.0以降、DuckDB 1.4以降 | `MERGE INTO ... RETURNING <cols>` |
| MariaDB 10.5以降 | `INSERT ... ON DUPLICATE KEY UPDATE ... RETURNING <cols>`（一意キーが1つの表のみ） |
| Cloud Spanner | `INSERT OR UPDATE ... THEN RETURN <cols>`（主キー照合・非キー生成列のみ） |

マージからのネイティブ返却に非対応のダイアレクト（MySQL、Oracle、Db2、HSQLDB、Informix、SAP HANA、
Vertica、Sybase / SAP ASE、および古いバージョン）では、DML実行前に `WriteException.Reason.UNSUPPORTED` で
失敗します。入力では照合キー以外の生成プロパティを `null` にしておく必要があり（非nullは `INVALID_INPUT`）、
更新可能な非キー列がない表では既存行が返却されないため `UNSUPPORTED` として拒否します。
`batchMerge` では入力と返却行の1対1対応を保つため、1件ずつ実行します（`WriteStrategy.PER_ROW_GENERATED_KEYS`）。

一致した行では、既定でマッピングした非キーの書き込み可能列を更新します。特定のプロパティだけを
変更するには、mergeまたはbatchMergeに `WriteOptions.defaults().updateColumns("name")` を渡します。
INSERT側には、ほかのマッピング済み挿入可能列の値も渡します。未知のプロパティ、キー、生成列・計算式列の
指定や、ほかの操作での使用は拒否します。未マッピング列は更新しません。INSERTの必須値はデフォルトや
トリガーも含めてDBが検証し、クライアントはメタデータから挿入の可否を推測しません。

### 存在しない場合だけ挿入 {#insert-only-when-absent}

```java
WriteResult<Employee> result = jdbc.insertNotExists(employee,
        WriteOptions.defaults().matchKey("code"));
WriteResult<Employee> batch = jdbc.batchInsertNotExists(employees,
        WriteOptions.defaults().matchKey("code").batchSize(500));
```

既定の照合キーは主キーです。明示キーには、宣言済み一意制約のマッピング済みプロパティを
指定し、全構成要素が非NULLでINSERTに含まれる必要があります。共有の
`INSERT_SELECT_NOT_EXISTS`ファクトリーで1回の`INSERT ... SELECT ... WHERE NOT EXISTS`を
実行し、事前のSELECTは行いません。一致行は変更しません。既知の更新件数は挿入が1、
スキップが0で、ドライバの件数不明は不明のまま保持します。`expectOne()`はスキップを
拒否し、所有するトランザクションを先行バッチ入力も含めてロールバックします。

挿入の既定値オプションと`preserveGeneratedValues()`を使えます。生成値は挿入成功時も
返却・書き戻しをせず、シーケンス値の事前割り当ても行いません。生成列はDBの生成・既定値に依存します。
主キーが生成値なら、
値を供給する自然一意キーを明示指定します。バージョン付きエンティティは現時点では拒否します。
バッチは1トランザクションで実行し、借用トランザクションは呼出元所有の保留状態を維持します。
同じキーへの同時挿入では一意制約違反になる場合があります。他の制約違反も含め、
握りつぶしや再試行は行わず報告します。競合を原子的に無視する操作ではありません。
H2・HSQLDBで実行検証済みです。この新規APIの外部DB実行は未検証です。

### バッチ {#batches}

`batchInsert`、`batchUpdate`、`batchDelete`、`batchMerge` は、`batchSize` 件（既定は500件）ずつの
JDBCバッチを入力順に、1つのトランザクションで実行します。バッチサイズがコミット間隔になることは
ありません。`defaultWhenNull` を使うと入力ごとにSQLの形が変わることがあり、変わるたびにバッチを
送信します。ダイアレクトがバッチの生成キーを入力に対応付けられない場合、その入力は1件ずつ実行し、
結果にその旨を記録します。結果には方式、文の実行回数、入力ごとの件数、診断情報が含まれます。

### トランザクション {#transactions}

| クライアント | 動作 |
|---|---|
| `builder(dataSource)` | 呼び出しごとに専用の接続で独自のトランザクションを実行します。成功時はコミット、失敗時はロールバックし、結果は `COMMITTED` です |
| `builder(connection)` | 呼び出し元の接続は自動コミットを無効にしておく必要があります。クライアントはコミットもロールバックもせず、結果は `PENDING` です。失敗した場合は呼び出し元がロールバックします |
| `SqlappJdbcSpring.builder(dataSource)` | 書き込みは、同じデータソースの有効な読み書き可能なSpringトランザクション内で実行する必要があり、Springがトランザクションを終えるまで `PENDING` です |

DatabricksのJDBCドライバーなど、`setAutoCommit(false)` を無視するドライバーがあります。その場合、文はそれぞれ
単独でコミットされ、失敗した書き込みを元に戻せません。クライアントが自動コミットを無効にした後も接続が自動コミットを
報告する場合、エンティティの書き込み、オブジェクトツリー、SQLの更新、`useTransaction` は、SQLを実行する前に
`UNSUPPORTED` で失敗し、結果は `NOT_REQUIRED` になります。読み取りには影響しません。このような接続ではSpringも
トランザクションを開始できないので、Springでの書き込みは `TRANSACTION_REQUIRED` で失敗します。

複数の操作を1つのトランザクションで実行するには `inTransaction` を使います。コールバックが値を返さない場合は
`useTransaction` を使います。

```java
long moved = jdbc.inTransaction(tx -> {
    tx.insert(department);
    return tx.sql("UPDATE employee SET department_id = /*to*/0 WHERE department_id = /*from*/0")
        .param("to", department.getId())
        .param("from", oldDepartmentId)
        .update();
});
```

コールバックが受け取るクライアントを使ってください。`jdbc` のマッピングとキャッシュを共有し、クエリ、ストリーム、更新、
オブジェクトの書き込み、ツリーセッションを1つの接続で実行します。コールバックの中でも、`jdbc` を直接呼び出すと
別の接続とトランザクションを使います。受け取ったクライアントを保持したり、別のスレッドで使ったりしないでください。

- コールバックが戻るとコミットし、例外を送出するとロールバックします。コールバックの例外はそのまま伝播します。
  個々の書き込みの結果は `PENDING` です。
- 書き込みが失敗したトランザクションは、必ずロールバックします。コールバックが失敗を捕捉して戻った場合、
  `inTransaction` はその失敗を原因とする `WriteException` を送出します。読み取りの失敗は対象外です。
- `builder(connection)` とSpring、および別の `inTransaction` の中では、現在のトランザクションに参加し、
  その所有者がトランザクションを終えます。

どちらのメソッドも、最初の引数に分離レベルを指定できます。

```java
jdbc.useTransaction(IsolationLevel.SERIALIZABLE, tx -> transfer(tx, from, to));
```

- 自分の接続を持つクライアントは、トランザクションの開始前に分離レベルを設定し、終了後に元のレベルへ戻します。
  ドライバーがそのレベルを拒否した場合や、より弱いレベルを適用した場合は、コールバックを実行せず、理由は `UNSUPPORTED` です。
- 現在のトランザクションの分離レベルは変更できません。要求したレベルより弱い場合は `TRANSACTION_REQUIRED` で
  失敗します。`@Transactional(isolation = ...)` などで、そのレベルのトランザクションを開始してください。
- 各レベルの意味はデータベースが決めます。たとえばPostgreSQLは `READ_UNCOMMITTED` を `READ_COMMITTED` として扱います。
  直列化の失敗をクライアントが再試行することはありません。

自動コミットが無効な接続を返すデータソースでは、読み取りはロールバックで終わるので、読み取りが何かをコミットすることはありません。

失敗すると `WriteException` を送出します。`getReason()` は失敗の理由を返します。オブジェクトの書き込みでは、
`getResult()` が失敗までに実行したエントリとトランザクションの結果を返します。

`WriteException.getTransactionOutcome()` は、部分結果がない場合も、SQL更新、生成キーを返す更新、
SQLバッチ、callとトランザクションのコールバックについて状態を返します。ロールバック失敗は `UNKNOWN`、
コミット後の後処理失敗は `COMMITTED`、参加したトランザクションの後処理失敗は `PENDING` です。
`NOT_REQUIRED` は、その操作が終了処理を必要とするトランザクションを開始しなかったことを示します。
これらの状態はDBのトランザクション対応に依存し、トランザクション非対応のDDLをロールバック可能にはしません。

所有する `inTransaction` のコールバック内では、コールバックのクライアントで発生した書き込み例外の状態は最初 `PENDING` です。
外側のトランザクションが終了すると、同じ例外と、その `getResult()` が返す部分結果を最終状態へ更新します。
コールバック内で捕捉した例外も対象です。外側の呼び出しが戻るか例外を送出した後に確認してください。
以前に取得した結果のスナップショットは変わりません。外部の所有者が後で行うコミットやロールバックは監視しません。
確定するのは、そのスコープで発生した例外だけです。独立したクライアントから伝播した例外は自身の
トランザクション状態を維持します。コールバックのスコープで発生した `ImportException`、
`BulkInputException`、`TreeWriteException` の部分結果も最終状態へ更新します。
コールバック独自の例外はそのまま伝播します。ロールバックに失敗した場合、その `getSuppressed()` に、
理由が `ROLLBACK_FAILED`、状態が `UNKNOWN` で、DBドライバーのロールバック失敗を原因とする
`WriteException` が追加されます。

クライアントが所有する接続で、トランザクションの終わり方を確認できない場合（ロールバックまたは
コミットが失敗し、結果が `UNKNOWN` の場合）、auto-commit は戻しません。戻すと保留中の書き込みが
コミットされるためです。代わりに `Connection.abort` で接続を破棄し（プールからも除外されます）、
解放します。自動コミットの復元に失敗した場合も同じです。書き込みの完了後に接続の復元や解放が失敗した場合は `CLEANUP_FAILED` となり、
`getTransactionOutcome()` には `COMMITTED` などの結果が残り、オブジェクトの書き込みでは `getResult()` にも保持します。

### Spring {#spring}

`sqlapp-jdbc-spring` モジュール（Spring Framework 7.1.1でテスト）は `DataSourceUtils` で接続を取得するので、
クライアントは `@Transactional` メソッド、`TransactionTemplate`、`JdbcTemplate` と同じ接続とトランザクションを
共有します。トランザクション内で開いたストリームは、そのトランザクション内で閉じてください。
`SQLException` が原因の失敗はSpringの `DataAccessException` に変換するので、Springの既定のロールバック規則が
適用されます。元のsqlapp-jdbcの例外は、結果を含めて抑制例外として付きます。

```java
var jdbc = SqlappJdbcSpring.builder(dataSource)
    .schema(catalog)
    .register(Employee.class)
    .build();
```

### Spring Boot {#spring-boot}

`sqlapp-jdbc-spring-boot-starter`（Spring Boot 4.2.1でテスト）を使うと、Springのトランザクションに参加する
`SqlappJdbcClient` を注入できます。SQLの実行だけなら設定は不要です。オブジェクトの書き込みではエンティティの型を指定し、起動時にテーブルのメタデータを取得します。

```properties
sqlapp.jdbc.entities=com.example.Employee,com.example.OrderLine
```

| 任意の設定 | 意味 |
|---|---|
| `sqlapp.jdbc.schema-locations` | 明示的なSchema XMLリソース。メタデータの自動取得を無効にします |
| `sqlapp.jdbc.resource-root` | SQLリソースのパスに付けるクラスパス上の接頭辞 |
| `sqlapp.jdbc.enabled` | `false` にするとクライアントを作りません |
| `SqlappJdbcClientCustomizer` のBean | コンバーターの追加など、クライアントのビルダーを変更します |

独自の `SqlappJdbcClient` を定義した場合と、DataSourceが複数あってprimaryがない場合、スターターはクライアントを作りません。
後者では `SqlappJdbcSpring.builder(dataSource)` でクライアントを定義してください。エンティティを登録しSchemaを
明示しない場合だけ、起動時にメタデータ取得用の接続を開きます。BootのDB初期化処理が完了してからクライアントを
構築します。クライアントがDDLを実行することはありません。

## オブジェクトツリー {#object-trees}

ツリーは、ルートの型とその下にある子の型からなります。各子は、Schemaモデルの外部キーの
ちょうど1つで親とつながります。子は、親の `@DbChildren` コレクションで宣言します。
親にコレクションがない場合は `EntityMapping.of(Order.class).child(OrderNote.class)` で宣言します。
子テーブルから親への外部キーが複数ある場合は、`@DbChildren(foreignKey = "fk_line_order")` で
1つを指定します。1つのテーブルはツリーに1回だけ現れることができ、子の型はすべて登録が必要です。
ツリーの書き込みは、マッピングした列と親から補われる外部キー列を挿入します。未マッピング列は
挿入時には省略し、更新時には変更しません。必須値、デフォルト、トリガー、制約はDBが検証します。
必須値が不足すると書き込みが失敗し、所有するトランザクションはロールバックします。生成値として扱えるのは、IDENTITY列と、
シーケンスを使う列（`Column.setSequenceName`）です。

### ツリーの挿入 {#inserting-a-tree}

```java
var order = new Order("alice", new OrderDetail("pen", 2), new OrderDetail("ink", 1));
TreeWriteResult result = jdbc.insertTree(order);
Long orderId = order.getOrderId();
```

`insertTree(root)` と `batchInsertTree(roots)` は、親を子より先に挿入します。
生成された親のキーは子の行に伝播し、プロパティがnullの可変エンティティに書き戻されます。
レコードは変更されないため、値は `result.generatedValuesOf(record)` で読み取ります。
生成キーと外部キーはnullのままにしてください。値を指定した外部キーは親のキーと一致する必要があります。
子コレクションがnullなら子は挿入されません。同じインスタンスは1回しか現れることができません。
`WriteOptions.defaults().batchSize(n)` は、まとめてバッファーし実行するルートの数を決めます。
コミット間隔を決めるものではありません。

### ツリーセッション {#tree-session}

`execute(rootType, session -> ...)` は、1つのツリーを対象とする `EntitySession` を渡して
コールバックを実行し、その後、登録された内容をすべて1つのトランザクションで実行します。
`newEntity(supplier)` は新しいルートを、`newEntity(parent, supplier)` は子を登録します。
エンティティには `newEntity` が戻った後で値を設定できます。次のルートを始めると前のルートは
封印されます。その時点の値が取り込まれ、それ以降の変更は書き込まれません。
コールバックの中で生成キーが使えることを前提にしないでください。また、サプライヤーの中で
セッションを使わないでください。

```java
jdbc.execute(Order.class, session -> {
    Order order = session.newEntity(Order::new);
    order.setCustomer("alice");
    OrderDetail detail = session.newEntity(order, OrderDetail::new);
    detail.setProduct("pen");
});
```

セッションは既存の行を走査することもできます。`select(Order.class, sql,
parameters)` はルートのクエリーを登録し、`select(OrderDetail.class)` はSchemaモデルを使って
ルートのバッチごとに子を読み取ります。SQLを指定しない場合、ルートのクエリーはテーブル全体を
主キーの順に読み取ります。select はすべて最初の `next` または `newEntity` より前に登録し、
選択した型の祖先もすべて選択してください。

```java
jdbc.execute(Order.class, session -> {
    session.select(Order.class, """
        SELECT order_id, customer, status FROM orders
        WHERE status = /*status*/'READY' ORDER BY order_id
        """, Map.of("status", "READY"));
    session.select(OrderDetail.class);
    while (session.next(Order.class)) {
        Order order = session.getEntity(Order.class);
        while (session.next(OrderDetail.class)) {
            OrderDetail detail = session.getEntity(OrderDetail.class);
            detail.setQty(detail.getQty() * 2);
            session.update(detail);
        }
        order.setStatus("DONE");
        session.update(order);
    }
});
```

`next(type)` はその型のカーソルを進めます。子のカーソルは、親の現在行の子を列挙します。
`getEntity(type)` はカーソルが動くまで同じインスタンスを返し、現在行がない場合は失敗します。
選択した行は、マークした場合にだけ書き込まれます。

| 呼び出し | 効果 |
|---|---|
| `update(entity)` | マッピングされたキー以外の列をUPDATEします。値は封印時点のエンティティの値です |
| `update(original, replacement)` | レコード用です。置き換え後のキー以外の値でUPDATEします。値は呼び出した時点で取り込みます |
| `delete(entity)` | 元の主キーでDELETEします |
| `newEntity(parent, supplier)` | 選択した行の下に新しい子をINSERTします |

カーソルを進めると、離れるエンティティとその子孫が封印されます。そのため、子を走査している間も
親は編集できます。封印されたエンティティにはマークできません。また、ルートのバッチを実行し終えると
セッションはそのエンティティを保持しなくなるため、メモリはルートのバッチサイズに比例し、行数には
比例しません。それでも、アプリケーションがまだ保持している作成済みのインスタンスは、再び登録すると
検出して拒否します。主キーと親との関係を表す列は
変更できません。子のDELETEは、マークの順序に関係なく親のDELETEより先に実行されます。
子が暗黙に削除されることはないため、外部キーが親の削除を拒否することがあり、そのSQLの失敗は
そのまま報告されます。削除のマークが付いたエンティティの下では、更新も追加もできません。列を省いたクエリーの行は読み取り専用で、走査はできますが更新はできません。
ルートの型を選択している間は、新しいルートを作れません。

型付き走査は、同一トランザクション接続での親子クエリーとバッチ書き込みを
`JdbcTreeDataSession` に委譲します。通常のビルドではH2とHSQLDBで、任意実行のDockerテストでは
SQLite、DuckDB、PostgreSQL 17、MySQL 8.4、MariaDB 11.8、CockroachDB 25.4、YugabyteDB、
Oracle 23ai、SQL Server 2022、Db2 11.5、Firebird 5.0、Informix 14.10、SAP HANA 2.0 で検証しています。検出されたドライバープロファイルは
`result.getDiagnostics()` に記録されます。

MySQL Connector/Jでの走査には、接続の `useCursorFetch=true` が必須です。ない場合はドライバーがルート行を全件メモリに保持してしまうため、
クエリの実行前に `UNSUPPORTED` で失敗します。MariaDBのドライバーは、最初の子読み取りまたは書き込みの時点で残りのルート行をメモリに読み込みます。
ルートの件数が非常に多い場合は、ルートクエリの範囲を絞り、`execute` を複数回に分けてください。

SQL Serverでは、ルートクエリだけが静的サーバーカーソルを使います。設定は不要です。残りのルート行はメモリに載りませんが、開くときにルートの結果をtempdbへコピーします。
どのデータベースでも、ルート1バッチ分の子孫はすべてメモリに保持します。1件のルートに子孫が多い場合は、`batchSize` を小さくしてください。

トランザクションは[トランザクション](#transactions)の表に従います。借りた接続やSpringの
トランザクションでは `PENDING` のままです。失敗すると `TreeWriteException` が送出され、
`getResult()` に実行の証跡が入ります。コールバック自身が送出した例外は、所有している
トランザクションをロールバックした後、そのまま伝播します。

## JavaデータからのBulk投入 {#bulk-input-from-java}

File Import、Java bulk input、CSV Exportの設定は、DB列名または対応するJavaプロパティ名を受け付けます。
同じ名前が両者で異なる列を指す場合は設定を拒否するため、曖昧でない名前を使うかJavaプロパティを改名してください。
列の選択、照合キー、更新列、マッピング先、正規化ルールが対象です。通常のエンティティ書き込みは引き続き
Javaプロパティ名だけを受け付けます。ファイルのヘッダーと名前付きオブジェクトレコードのフィールドはDB列名を
優先し、存在しなければプロパティ名で解決します。これにより、エクスポートした列名のヘッダーは、名前の曖昧さを
検査せずに取り込めます。

```java
ImportResult inserted = jdbc.bulkInto(Employee.class).from(employees).insert();
ImportResult merged = jdbc.bulkInto(Employee.class).from(employeeStream)
        .columns("code", "name").matchKey("code").merge();
```

この明示的なBulk APIは登録済みエンティティのIterableまたは逐次Streamを受け付けます。
経路選択、ネイティブProvider、ステージング、列・キー規則、トランザクション処理は
File Importと共通です。`insert()`・`update()`・`merge()`は集計結果を返し、生成値や
入力ごとの結果は返さず、入力エンティティも変更しません。通常のバッチCRUDとは別です。
[ステートメントの上限](#statement-timeouts)があると、ネイティブ転送の代わりにJDBCバッチを使います。
既定列はマッピング済みの書き込み可能な非生成列です。`columns(...)`で列を省略すると、
挿入ではDB既定値を使い、更新では既存値を維持します。`keepIdentity()`、`matchKey(...)`、
`updateColumns(...)`、`staging(...)`、`stagingTable(...)`はファイルAPIと同じ規則です。
identity照合キーにも明示値が必要です。値がなければmerge・updateには完全な自然一意キーを選びます。

失敗を含め、ビルダーと入力は1回だけ消費し、再読、検証のみの走査、自動再試行はしません。
各行を消費時に検証します。ファイルImportと異なり、先行書き込み後に検証・入力が失敗する
場合があります。所有するトランザクションはロールバックします。借用の場合は結果が保留と
なり、呼出元がロールバックします。コミットやロールバックの失敗では結果が不明となる場合が
あるため、復旧前に`ImportException.getResult()`を確認してください。
`BulkInputException.getErrors()`はセル値なしで検証コードと1始まりのJavaレコード番号を
保持します。入力失敗と検証失敗は`ImportException.Reason.SOURCE`と
`ImportException.Reason.VALIDATION`で区別します。

終端操作でStreamの所有権を引き受け、設定不正も含め成功・失敗のどちらも閉じます。
放棄されたビルダーは入力を所有しません。Iterable本体は借用し、取得したAutoCloseable
Iteratorは閉じます。AutoCloseable Iterableも所有する場合は`closeSource()`を使います。
自身がIteratorでもあるオブジェクトはIterator所有権に基づき1回だけ閉じます。
ステージング適用や対象の最終コミット前に、入力全体を消費・クローズします。
クローズ失敗をコミット成功として扱いません。借用接続はauto-commit無効が必要で、
このAPIはコミットや設定変更を行いません。

JavaのバイナリフィールドはBase64テキストではなくバイト配列を使います。日時には対応する
java.timeまたはJDBCの日時型（または厳格なISOテキスト）を使えます。任意のjava.util.Dateと
Schemaの配列列は初回は未対応です。数値の精度・スケール、必須値は共通規則で検証します。
Schema Rowは毎回新規作成し、呼出元のバイトバッファを実行用に保持する前にコピーします。
全レコードの収集や入力ごとの結果リストは作りません。Executorバッファは経路に依存します。
重複追跡は異なる検証キー数に比例します。任意の`maxTrackedKeys(...)`はバイト数ではなく
キー数を制限し、過去キーを追い出さず超過を拒否します。H2・HSQLDBとH2テストProviderによる
ステージング実行は検証済みです。このJava APIの外部製品のBulk転送は未検証です。

## ファイルの取り込み {#importing-files}

`importFile` は、CSV・TSV・XLSX・JSONL・YAML・Parquetファイルを登録済みの型の表に取り込みます。

```java
ImportResult result = jdbc.importFile(Path.of("products.csv"))
        .into(Product.class)
        .merge();
```

`insert()` は全レコードを追加し、`update()` は一致する行だけを変更し、`merge()` は両方を行います。
CSV/TSV/XLSXはヘッダーを使い、オブジェクトの項目は登録済みSchemaに照らして解決します。
列名またはプロパティ名を指定し、大文字と小文字は区別しません。最初にファイル全体を
検証します。エラーが1件でもあれば何も書き込まず、`ImportValidationException` が行番号付きの
エラー一覧を返します。取り込み中にデータベースがレコードを拒否した場合は、表への変更をすべて取り消します。

値はファイルのまま使います。変更は、すべて明示的に指定します。

```java
ImportResult result = jdbc.importFile(Path.of("products.csv"))
        .charset("windows-31j")
        .into(Product.class)
        .mapColumn("Item code", "code")
        .ignoreColumns("memo")
        .rtrim("code", "name")
        .emptyToNull("description")
        .dateFormat("releasedOn", "uuuu/MM/dd")
        .matchKey("code")
        .merge();
```

### 外部バイナリファイルとMVEL式 {#external-binary-files-and-mvel-expressions}

Base64の代わりにファイルパスを持つ列には、バイナリファイル入力を有効にします。

```java
jdbc.importFile(Path.of("products.csv"))
        .into(Product.class)
        .binaryFiles(Path.of("attachments"), "image")
        .insert();
```

列の設定にはDB列名またはマッピング済みプロパティ名を使えます。
`mapColumn`で設定したヘッダー別名を解決してからファイル入力の対象列を選びます。
フィールドが`photo.png`なら、指定ディレクトリ内のそのファイルを読み込みます。
NULLはNULLのまま、空のパスはエラー、空ファイルは空のバイト配列になります。
通常ファイルだけを読み込み、シンボリックリンクを含む解決後のパスは指定ディレクトリ内
に限定します。`allowOutsideFileDirectory()`を明示的に有効にすると範囲外も許可します。
`maxFileBytes(n)`で、バイナリ値ごとの既定の16 MiB制限を変更できます。
列のバイナリ長も検証します。バイト配列への読み込みであり、LOBのストリーム入力
ではありません。DBとバルク実行経路の対応条件も適用され、この機能のテストでは
外部DBのBLOB経路を検証していません。Exportの対応範囲は変わりません。

信頼できる入力には、Importコマンドと同じセル全体のMVEL式を有効にできます。

```java
jdbc.importFile(Path.of("products.csv"))
        .into(Product.class)
        .expressions(Path.of("attachments"))
        .expressionVariables(Map.of("imageName", "photo.png"))
        .insert();
```

セルには`${readFileAsBytes(imageName)}`や`${new File(imageName)}`を指定できます。
式は既定で無効で、ヘッダーや無視する列では評価しません。各読み込みパスでセルごとに
1回評価し、評価結果を再帰的に評価しません。Fileの結果はバイト配列になります。
評価とファイル読み込みの後に、既存の正規化、型変換、検証を行います。
両設定はファイルディレクトリを共有し、最後に指定したディレクトリを両方に使います。
併用する場合、バイナリ列にはバイト配列を返す式か通常のファイルパスを指定できます。

MVELは**サンドボックスではありません**。任意のJava処理、ディレクトリ外の
読み込み、副作用を伴う処理が可能です。ディレクトリ制限は通常のパス読み込みだけに
適用されます。信頼できるデータと、再現可能で副作用のない式を使ってください。
MVELのファイルヘルパーとFile結果は、配列を確保した後に`maxFileBytes(n)`で
検証します。この制限では任意のJava処理のメモリ確保や実行時間を制限できません。

検証時と取り込み時にファイルを再読込し、式を再評価します。参照ファイルのバイト列を
含むスカラー評価結果を内容のフィンガープリントに含めます。結果が変わると取り込みが
失敗し、対象への書き込みをロールバックします（ステージング経路では対象への適用前に
失敗します）。式の副作用は取り消せず、単独の検証でスナップショットを作るわけでも
ありません。ファイルの欠落・読み込み失敗、不正な式、サイズ制限超過は、位置付きの
Importエラーとして報告し、元の入力値はエラーの値アクセサーから参照できます。

### 複数ファイルとフォルダーの取り込み {#multiple-files-and-directories}

`importFiles(...)` と `importDirectory(...)` は、複数ファイルやフォルダー内のファイルを
1つの表へまとめて取り込みます。検証と1トランザクション適用の保証は `importFile` と同じです。

```java
ImportResult fromList = jdbc.importFiles(
        Path.of("products_01.csv"), Path.of("products_02.csv"))
        .into(Product.class)
        .merge();

ImportResult fromDir = jdbc.importDirectory(Path.of("products"))
        .glob("*.csv")
        .recursive()
        .into(Product.class)
        .merge();
```

- `importFiles(Path...)` と `importFiles(Collection<Path>)` は、指定された順でファイルを読み取ります。
- `importDirectory(Path)` は既定で直下の通常ファイルのみを対象とし、相対パスの昇順で読み取ります。
  サブフォルダーを含める場合は `recursive()`、ファイル名や相対パスで絞り込む場合は `glob(...)`
  （`/` を含まないパターンはファイル名、`/` を含むパターンはフォルダーからの相対パスに一致）を使います。
  対象ファイルが0件の場合は黙って成功させずエラーになります。
- 1回の取り込みに含めるファイルは同じ `ImportFormat`（拡張子から判定、または `format(...)` で指定）である
  必要があります。表形式（`CSV`・`TSV`・`XLSX`・`PARQUET`）では全ファイルが同じ対象列集合に解決される
  必要があります（列の並び順は異なっていても構いません）。`JSONL` と `YAML` ではファイル間でレコードごとの
  項目有無が異なっていても構いません。
- 全ファイルを書き込み前にまとめて検証し（ファイル間の重複キーを含む）、1つのトランザクションで適用します。
  処理したファイル一覧は `ImportReport.getFiles()` と `ImportResult.getFiles()` で確認できます。

### JSONL・YAMLレコード {#jsonl-and-yaml-records}

同じ入口でフラットなオブジェクトを読み取ります。形式は拡張子から判定し、
`ImportFormat.JSONL`と`ImportFormat.YAML`で明示できます。
`.yaml`と`.yml`はいずれもYAMLです。

```java
jdbc.importFile(Path.of("products.jsonl")).into(Product.class).merge();
jdbc.importFile(Path.of("products.yaml")).into(Product.class).merge();
```

JSONLは物理的な1行につきJSONオブジェクト1件です。空行、項目名の重複、
余分な値、複数行にまたがるJSONオブジェクトはエラーにします。

```jsonl
{"code":"00123","name":"first"}
{"description":null,"code":"00124"}
{"code":"00125","name":""}
```

YAMLはマッピングの配列を持つ単一の文書です。コメントと複数行の
スカラー文字列を使用できます。

```yaml
- code: "00123"
  name: first
- code: "00124"
  description: null
- code: "00125"
  name: ""
```

各レコードを登録済みSchemaに対して独立に解決します。レコード間で項目を増減・並べ替え
でき、最初のレコードから列を推論する必要はありません。省略した項目は更新時に既存値を
保持し、追加時にDB既定値を使います。明示的なnullはNULL、空文字列は空文字列を
書き込みます。未知の項目、同じ列を指す別名の重複、必須項目や照合キーの欠落は検証
エラーです。mergeのレコードは追加される可能性があるため、追加時の必須条件も満たす
必要があります。

空のJSONLファイルと空のYAML配列は0件の正常な入力です。空オブジェクトも1レコードと
して扱い、Schemaがすべての必須値を補える場合は既定値だけで追加できます。
キーだけのupdateは変更せず、キーだけのmergeは一致する行を保持し、不一致なら既定値で
追加します。列マッピングは各行に存在する必要はありませんが、全行で使われない
マッピングはエラーにします。明示的な更新対象列も、その項目が存在する行だけを変更します。

JSONL/YAMLは、省略とNULLを区別するため入力順のJDBCバッチを使います。SQLが変わる
時点でバッチを実行し、列プランのキャッシュには件数上限を設けます。この形式では
Bulk転送・ステージングを使わず、ステージング設定は無視せず拒否します。
対象への変更は引き続き1トランザクションです。結果の書き込み列・追加専用列は全レコードの
和集合、欠落列は全レコードに存在しない列です。読み取り件数は変更しないupdateも含み、
影響件数にはドライバーの報告値を使います。

数値・真偽値の字句を含むスカラーテキストに、既存のSchema変換、正規化、日付・数値
書式を適用します。列型を推測せず、文字列列の先頭ゼロも保持します。他ツールとの
互換性のためYAMLの識別コードは引用を推奨します。引用しないYAMLのnull表現はCORE
スキーマで判定し、引用したnullは文字列です。ネストしたマッピング・オブジェクト、
配列、YAMLのアンカー・別名・マージキー・明示タグは、無視対象の項目でも未対応です。

両方ともレコードを逐次処理します。既定はUTF-8で、`charset(...)`によるデコードも
不正な文字を拒否します。JSONLの1行はUTF-16コード単位で16 Mi、項目数は4096までです。
各フィールドも16 Mi、項目名は65536文字、数値トークンは10000文字までです。
YAMLの1文書はさらに64 Miコードポイントまでとし、それを超える入力はファイルを
分割してください。パーサのリソース制限も適用します。検証は元のレコード開始行を
報告します（YAML構文エラーはレコード内の該当行を示す場合があります）。
検証と取り込みの間で入力バイト列のフィンガープリントを確認します。
重複キー追跡のメモリは異なるキー数に比例して増えます。

### Parquetレコード {#parquet-records}

```java
jdbc.importFile(Path.of("products.parquet")).into(Product.class).merge();
```

Parquetはcoreに含まれるため、追加のアーティファクトは不要です。
`ImportFormat.PARQUET`で明示する場合も同じ読み取り部を使います。共有のフラットな
Parquet Schemaリーダーを利用し、論理型変換を重複実装しません。空ファイルを含め、
フィールド名をヘッダーとして使います。列マッピング・無視指定はImport共通です。
Parquetへの`charset(...)`は拒否し、シート・ヘッダー行指定はXLSX専用です。

文字列、真偽値、符号付き整数、浮動小数点数、小数、バイナリ、日付、秒単位のローカル
時刻、ローカルタイムスタンプを型付きで保持します。書き込み前に対象Schemaの数値範囲、
小数の精度・スケール、文字列・バイナリ長、タイムスタンプ精度を検証します。
型不一致は暗黙に文字列化せずエラーにします。正規化・書式は文字列値だけに適用し、
型付きバイナリにBase64は不要です。

共有リーダーはネスト・繰り返しフィールド、未対応の論理型、符号なし整数、INT96、
UTC調整付きの時刻・タイムスタンプ、小数秒付きTIMEを拒否します。無視する列にも
この制限が適用されます。エラー位置は1始まりのデータレコード番号です。
変換エラーでは`ImportError.value()`に生の型付き値を含めません。
Parquetの行グループとメタデータをバッファするため、メモリ使用量はそれらと重複キー
追跡の大きさに依存します。フィンガープリントは列名と型付きレコード内容を対象とし、
バイナリのバイト列も含めます。内容を変えない圧縮形式・メタデータだけの変更では
無効になりません。外部のファイルシステムサービスやDBサービスには接続しません。

### Excelブック {#excel-workbooks}

XLSXにも共通の検証と書き込み操作を使います。既定は最初のシートの1行目です。
必要に応じてシートとヘッダー行を指定できます。

```java
ImportResult result = jdbc.importFile(Path.of("products.xlsx"))
        .into(Product.class)
        .sheet("Products")
        .headerRow(3)
        .merge();
```

- `sheet("Products")`はシート名の完全一致、`sheet(0)`は非表示シートを含む
  ブック内の位置で最初のシートを選択します。最後の指定が有効です。
  `headerRow(3)`は1始まりです。これらと`rejectFormulas()`はXLSX専用です。
- 文字列セルの先頭ゼロを保持します。文字列列への数値セルは固定のルートロケールで
  Excel表示書式を適用し、書式`00000`の数値12は`00012`になります。
  数値列には表示上の丸め前の格納数値を使います。Excelで失われた桁は復元できません。
- 数式は保存済みの結果を使い、数式の実行や外部リンクの解決は行いません。
  キャッシュは古い場合があるため、事前にExcelで再計算して保存してください。
  結果の欠落とエラーセルは検証を停止します。`rejectFormulas()`を指定すると、
  選択したヘッダーとデータ範囲のすべての数式を拒否します。
- 日付書式の数値セルはブックの1900／1904年基準を解釈し、対象列の日付・時刻・
  タイムスタンプへ変換します。`dateFormat`と`numberFormat`は文字列セルだけに適用します。
  オフセット付きの列には明示的なオフセット付き文字列が必要です。
  Excelの架空の日付1900-02-29は拒否します。文字列列には表示書式の日付を使います。
  DATE列では、深夜0時でない時刻を持つセルを、時刻を捨てずに拒否します。深夜0時のセルは日付として取り込めます。
- 欠落・空白セルはNULL、明示的な空文字列は空文字列として扱います。
  行末の欠落セルはヘッダー幅まで補い、余分な非空セルはエラーにします。
  完全な空行は読み飛ばします。エラー行番号は元のシートの番号です。
  存在しないシートやヘッダー行はエラーです。
- シートは1行ずつ読み、共有文字列と位置索引は一時ディスクファイルに保存します。
  検証失敗時を含め、クローズ時に削除します。検証と取り込みでブックを再読込し、
  選択したレコードのフィンガープリントを確認します。他シートの変更は対象外です。
  スタイルとブックのメタデータはメモリに保持し、重複キー追跡は異なるキー数に比例して
  増えます。一時ディスクには展開後の共有文字列と索引に十分な容量が必要です。
  ZIP展開制限は有効のままです。

旧形式XLS、暗号化ブック、数式の再計算は未対応です。sqlapp-core経由の既存Apache POIを
利用し、依存バージョンは変更しません。一意な共有文字列を持つ5万行のブックを読み取り
テストで確認します。これは機能検証であり、処理全体のメモリや速度の保証ではありません。

| 設定 | 効果 |
|---|---|
| `charset`, `format` | 既定はUTF-8。形式は拡張子 `csv`・`tsv`・`xlsx`・`jsonl`・`yaml`/`yml`・`parquet` で決まる |
| `mapColumn`, `ignoreColumns` | 指定がなければ、不明な列名はエラー |
| `rtrim`, `ltrim`, `trim` | U+0020だけを取り除く。U+3000などは `trimCharacters` で指定する |
| `replaceValues` | 値全体を置き換える |
| `emptyToNull`, `blankToNull`, `nullIf` | 文字列を `NULL` にする |
| `dateFormat`, `numberFormat` | 書式。指定がなければ日付はISO 8601 |
| `matchKey` | 主キーの代わりに使う別の一意キー |
| `updateColumns` | 既存行で変更する列。ほかの列は新しい行だけに使う |
| `keepIdentity` | ファイルのIDENTITY値を書き込む |
| `maxErrors` | 検証を打ち切るエラー件数。既定は100 |

前後の文字の除去、値の置き換え、`NULL` の判定、型変換、重複キーの確認の順に処理します。
列に収まらない数値や時刻はエラーです。丸めません。

### 列なし、NULL、空文字 {#missing-null-and-empty}

| ファイルの内容 | 既存の行 | 新しい行 |
|---|---|---|
| 列がない | 値を変えない | データベースのデフォルト値 |
| 空の項目 | `NULL` | `NULL`（デフォルト値にはならない） |
| CSVの `""` | 空文字 | 空文字 |

閉じていない引用符はエラーです。ただし、ファイルの末尾がたまたま引用符で終わる場合は検出できず、残り全体が
1つの値になります。その場合も、項目数と型は検証します。CSVのレコードはLFまたはCR LFで区切ります。CRだけの
改行には対応しません。

TSVには空文字の表現がありません。TSVの `\t`、`\n`、`\r`、`\\` は、sqlappが書き出すファイルと同じく
エスケープです。パス `C:\temp` は `C:\\temp` と書いてください。

主キーは更新しません。別の `matchKey` を使う場合、ファイルにある主キーは新しい行だけに使います。
バージョンプロパティを持つ型は、追加だけができます。
File ImportとJava bulk inputでは、DB列がNULL許容でも、追加する各行に明示的な非NULLのバージョンが必要です。
エンティティのinsertと異なり、これらの入力APIはnullのバージョンを0で初期化しません。

### ファイルの検証 {#checking-a-file}

```java
ImportReport report = jdbc.importFile(Path.of("products.csv"))
        .into(Product.class)
        .validate(ImportOperation.MERGE);
report.getErrors().forEach(System.out::println);
```

この処理は何も書き込みません。途中で読み取りを止めた場合、`isComplete()` はfalseになり、残りは未検証です。
エラーの文字列には値を含めません。個人情報の可能性があるためです。値は `ImportError.value()` で取得できます。
外部キー、ほかの一意キー、`CHECK` 制約は、取り込み時にデータベースが確認します。

### Bean Validation とカスタム値検証 {#bean-validation-and-custom-value-validators}

既定ではファイル取り込みは Schema 制約（型・長さ・精度・`NOT NULL`・重複キー）のみを検証します。
エンティティに付けた Jakarta Bean Validation（3.x）の制約も書き込み前の検証パスで評価したい場合は、
`valueValidator(...)` に `BeanValidation.defaults(...)` または `BeanValidation.of(validator, ...)` を渡します。

```java
ImportResult result = jdbc.importFile(Path.of("products.csv"))
        .into(Product.class)
        .valueValidator(BeanValidation.defaults())
        .merge();
```

- `jakarta.validation-api` は任意依存（`beanValidation` フィーチャー）であり、
  `valueValidator(...)` を使わない場合はクラスパスに不要です。
- ファイル（またはレコード）に存在するマップ済みプロパティのみを `Validator.validateValue(...)`
  で検証するため、省略された列は `update()` では既存値維持、`insert()` では DB デフォルト適用のまま動作します。
- Bean Validation は検証パスでのみ（書き込みパスでは再実行せず）、Schema 検証を通過したセルにだけ実行されるため、
  同じセルでの二重エラーを防ぎます。違反が 1 件でもあれば書き込まず、`ImportReport` に
  `ImportError.Code.CONSTRAINT_VIOLATION` として集約します。
- クラスレベル制約や、マップ済み列に対する `@Valid` カスケード・コンテナ要素制約は読み込み前に拒否します。
  Web DTO とエンティティを兼用する場合は、取り込み用のバリデーショングループを分けて指定してください。
- Jakarta 非依存の独自ルールを使いたい場合は `ImportValueValidator` を直接実装できます。

### ステージング表 {#staging-table}

大量のマージは、ステージング表を経由すると速くなります。`staging(...)` で選びます。

| モード | 動作 |
|---|---|
| `AUTO`（既定） | 一括UPSERTがステージング表を使い、トランザクションに参加できるデータベースで使う（PostgreSQL、SQL Server、MySQL、MariaDB、Db2、Informix）。OracleとH2はJDBCバッチ |
| `REQUIRED` | 必ず使う。使えなければエラー。Oracleでも使える |
| `NONE` | ステージング表を使わない |

ステージング表には、データベースの高速ロードで入れます。使えない場合はJDBCバッチで入れ、
`stagingCommitRows(n)` の行数ごとにコミットします（既定は10,000行）。[ステートメントの上限](#statement-timeouts)が
ある場合は常にJDBCバッチで入れます。その後、対象の表を1つの
トランザクションで変更します。`inTransaction` とSpringのトランザクションの中では、途中でコミットしません。
この場合、Oracleではステージング表の作成を拒否します。DDLがコミットを起こすためです。

`stagingTable("SCHEMA.NAME")` を使うと、OracleとPostgreSQLで既存の空の表を使い、DDLを実行しません。
この表にはファイルの列が必要です。入れた行は最後に削除します。
そのため、この表が取り込み先そのものである場合（シノニム経由も含む）や、取り込み先と行を共有しうる場合は
拒否します。どちらもビューではない通常の表に限り、PostgreSQLではパーティションや継承を使う表を
ステージング表にできません。確認は取り込みごとに1回だけで、表のデータは読みません。

ステージング表を使うと、データベースだけが等しいとみなすキーも検出できます。たとえば、大文字と小文字を
区別しない照合順序での `a` と `A` です。確認したかどうかは `result.isKeyCollationChecked()` でわかります。

Db2でステージング表を使うには、USER TEMPORARY表領域が必要です。新しいデータベースにはありません。
ない場合、`AUTO` はJDBCバッチを使い、`REQUIRED` は拒否します。

### 大きなファイル {#large-files}

- MySQL：`LOAD DATA LOCAL INFILE` を許可してください（サーバーの `local_infile=ON` と、URLの
  `allowLoadLocalInfile=true`）。新しい100万レコードのマージは、許可すると23秒、許可しないと9分でした。
  許可できない場合は、URLに `rewriteBatchedStatements=true` を付けてください（2分）。
- SQL Server：既定の経路を使ってください。キーが `VARCHAR` の場合、`StagingMode.NONE` は非常に遅くなります。
- 対象の表は1つのトランザクションで変更するため、その量がデータベースのログに収まる必要があります。
  ログが既定の大きさのDb2とInformixのコンテナーは、20万レコードを拒否しました。ステージング表へのロードを
  分割しても変わりません。ログを大きくするか、ファイルを分けてください。
- ヒープは、短いキーの場合、100万レコードで256 MiB、300万レコードで512 MiBを目安にしてください。

詳細は[測定結果](../development/sqlapp-jdbc-file-import.md#measurements)にあります。

### 結果 {#outcome}

`ImportResult` には、経路、読み取ったレコード数、ドライバーが返した影響行数、トランザクションの結果が入ります。
失敗すると、同じ結果を持つ `ImportException` を送出します。結果が `UNKNOWN` の場合は、コミットまたは
ロールバックの途中で接続が切れています。再実行の前に表を確認してください。自動では再実行しません。

失敗した取り込みを取り消せない場合は、実行を拒否します。ClickHouse、Databricks、Phoenixと、InnoDB以外の
MySQLの表が該当します。VerticaとSybase ASEは `insert()` と `update()` に対応し、`merge()` には対応しません。
検証中は全レコードのキーをメモリに保持します。実際のデータベースでは、PostgreSQL 17、Oracle 23ai、
MySQL 8.4、SQL Server 2022、Db2 11.5、Informix 14.10で確認しました。Informixの時刻の小数は5桁までで、
それより多い場合はエラーです。

## CSV Export {#csv-export}

登録済みテーブルの、マッピング済み書き込み可能列をExportします。

```java
ExportResult exported = jdbc.exportTable(Employee.class).to(Path.of("employees.csv"));
jdbc.importFile(exported.path()).into(Employee.class).insert();
```

2行目は独立した書き込みです。適切な宛先を選び、先に`exported.eligibility()`を
確認してください。Exportは対象データや実DBメタデータを検証しません。
結果には列、省略理由、行数、照合候補キー、ストリーミングプロファイル、タイムゾーン、
制限を記録します。適格性は登録済みの列・キー規則だけに適用され、制約、値、
ベンダーの対応状況によってImportできない場合があります。

既定のCSV_V1はBOMなしUTF-8、LFレコード、NULL以外を引用し、NULLは引用なしの
空フィールド、空文字・空バイナリは引用された空文字にします。文字列の空白、引用符、
内部のCR/LFは保持します。バイナリのImport・Exportは正規のパディング付き標準Base64を
使い、不正なテキストは書き込み前に拒否します。Export値の保持にはImportの正規化を
有効にしないでください。

任意の`columns(...)`は指定した列順を保持します。生成列・計算列は除外します。
`includeIdentity()`でマッピング済みidentity列を含め、挿入時は`keepIdentity()`を
指定します。省略したidentity値とシーケンス状態は保持しません。空テーブルはヘッダー
だけのファイルになります。TSV、浮動小数、LOB、配列、ベンダーオブジェクト列は未対応です。
ローカルTIMEは秒単位に限ります。対応型と精度規則の詳細は
[形式契約](../development/sqlapp-jdbc-enhancements.md#export-and-round-trip-contract)を参照してください。

Exportは事前件数取得や全行収集をせず、1回のSELECTをストリーミングします。
ドライバのバッファリングは記録したプロファイルに依存します。行順やスナップショットの
一貫性は保証しません。借用トランザクションは変更しません。
`charset(...)`はCSV_V1外の高度な設定で、Importと一致させる必要があります。
既存の出力ファイルは上書きしません。失敗時は新規ファイルを削除します。後始末が
失敗した場合は`ExportException.getPartialFile()`で残存した未完成ファイルを示し、
後始末エラーを原因例外のsuppressedに保持します。成功して戻った後に出力を利用して
ください。H2で往復をテスト済みです。このExport APIの外部DB往復は未検証です。

## 失敗時の扱い {#failures}

失敗はすべて非チェック例外 `SqlappJdbcException` のサブクラスで、SQLの出所
（`text` または `resource:<path>`）を示します。JDBCの失敗は `SQLException` を原因として保持します。
後始末の失敗は元の失敗に抑制例外として付き、元の失敗がない場合は `close()` が送出します。
不正なマッピングは `MappingException`、オブジェクトの書き込み、`update()`、呼び出し、トランザクションの失敗は `WriteException`、ツリーの書き込みの失敗は `TreeWriteException`、ファイルの取り込みの失敗は `ImportException` または `ImportValidationException` です。
`Builder.exceptionTranslator(...)` を使うと、送出する前に失敗を変換できます。

`getSql()` は、失敗した文のSQLを、バインド値を `?` にしたまま返します。文が関係しない失敗と、
ツリーの書き込み、Bulk入力、ファイルの取り込みではnullです。メッセージには、SQLを取得できることだけを示します。
Springでは、抑制例外として付いたsqlapp-jdbcの例外の `getSql()` を呼びます。

例外のメッセージをアプリケーションの利用者に見せないでください。ドライバーのメッセージを含むため、
SQLや、重複したキーなどのデータの値が入ることがあります。`getSql()` にバインド値は入りませんが、
SQLに直接書いたリテラルは入ります。

### SQLログ {#sql-log}

クライアントは、クエリ、件数取得、更新、呼び出し、`find`、オブジェクトの書き込みのSQLを、実行前に
`DEBUG` で出力します。Log4j 2 APIを使い、ロガーは `dev.sqlapp.jdbc.client.SqlappJdbcClient` です。
バッチのSQLは1回だけ出力します。ツリーの書き込み、ツリーセッション、Bulk入力、ファイルの取り込みは出力しません。

バインド値は、パスワードや個人情報の場合があるため出力しません。開発中などに値も出力するには、
クライアントで設定します。

```java
var jdbc = SqlappJdbcClient.builder(dataSource)
    .logParameterValues(true)
    .build();
```
