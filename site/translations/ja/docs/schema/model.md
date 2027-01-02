# Schemaモデル {#schema-model}

[ドキュメント一覧](../README.md) · [セクション一覧](README.md)

sqlappのSchemaモデルは、メタデータリーダー、XML、SQLファクトリー、ドキュメント生成、正規化、移行で共有する正規の表現です。
異なるDBのDialectにまたがる操作を実現するときは、このモデルを構築・変更します。

モデルは`dev.sqlapp:sqlapp-core`が提供します。依存関係の設定は[Java API入門](../getting-started/java-api.md)、
JDBC接続やDB固有SQLのためのDialectも必要な場合は[配布成果物](../artifacts.md)を参照してください。

Schema XMLの属性値は、改行、復帰、タブを数値文字参照で保持します。
属性名やXML構造を変えずに、行コメントの境界を含む複数行のSQL式を保持できます。
これらの文字を失った状態で以前に書き込まれたXMLから、その文字を復元することはできません。
XMLのテキストとCDATAは、SQLビューの文に含まれる文字などの補助Unicode文字も、サロゲートペアを分割せず保持します。

## オブジェクトの階層 {#object-hierarchy}

列とドメインのenumラベルは、XMLとcloneで宣言順序を保持します。
Schemaの等価比較と差分検出もラベル順序を考慮し、同じラベルの並べ替えを`values`の変更として検出します。
SETの値も意味を持つ順序を保持します。Set APIで値を渡す場合も宣言順序を維持してください。
ALTER対応は追加しません。PostgreSQLのenumドメイン変更は既存のドメインALTERファクトリーで拒否し、
openGauss Bの列変更は既存のTEXTを経由する変換を使います。適用前に生成SQLを確認してください。
ラベル文字列の保存方法とXML形式は変更しません。

DomainのXMLは、LOBサイズや10進浮動小数点精度を含め、元の`length`を保持します。
配列Domainにも適用されるため、保存前にモデルを編集してもDDL生成に使う元のサイズを保持できます。

一般的なリレーショナルオブジェクトの階層は次のとおりです。

```text
Catalog
└── Schema
    ├── Table
    │   ├── Column
    │   ├── Constraint
    │   ├── Index
    │   └── Row data (when loaded)
    ├── View and materialized view
    ├── Projection (physical storage representation; separate from views/indexes)
    ├── Sequence
    ├── Routine
    ├── Function
    ├── Trigger
    └── other schema objects
```

ワークフローには必要十分な最小のルートを使用できます。単一スキーマのアプリケーションでは`Schema`からはじめ、
複数スキーマのメタデータスナップショットには通常`Catalog`を使用します。Schema XMLは選択したルートの型を保持します。

オブジェクトは、それを所有するコレクションに追加します。コレクションが設定する親子関係は、修飾名、制約の解決、XML、SQL生成で使用されます。

```java
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.Table;

Catalog catalog = new Catalog("application");
Schema schema = new Schema("public");
Table customer = new Table("customer");

catalog.getSchemas().add(schema);
schema.getTables().add(customer);
```

子を作成して内容を設定し、ひとつの所有者に追加してください。
同じ可変の子インスタンスを複数の親コレクションで共有しないでください。
2つのワークフローで別々の所有権が必要な場合は、独立したモデルを作成するか複製します。

## 名前付き型参照 {#named-type-references}

`Column`と`TypeColumn`は、外側の`arrayDimension`とあわせて名前付き`Type`および`Domain`への構造化参照を保持できます。

- **名前付き`Type`参照**には`TypeStructure.namedType(...)`（`TypeStructure.Kind.TYPE`）を使用します。
- **名前付き`Domain`参照**には`domainName`、`domainSchemaName`、`domainColumnName`、および`domainReferenceSemantics`を使用します（PostgreSQLのドメイン／enumやDb2 LUWの特殊型／配列型のようにドメイン名が列の型そのものになる場合は`DomainReferenceSemantics.TYPE_NAME`、Oracle 23aiのデータユースケースドメインのように列が物理型とサイズを保持する場合は`DomainReferenceSemantics.ASSOCIATION`）。

解決状態と構造化診断を確認するには、列の`inspectNamedTypeReference()`またはスキーマツリー全体の`SchemaUtils.inspectNamedTypeReferences(...)`を呼び出します。`Type`、`Domain`、`DomainColumn`、`Schema`の名前を変更すると、モデル内の参照が自動で追従します。バッチDDL生成（`SqlFactoryRegistry.createDdlSql`、`createDdlDiffSql`、`DdlGenerationScope`）は依存関係に沿って`CREATE`、`ALTER`、`DROP`を並べ替え、未解決の外部前提に対して実行対象外の`-- WARNING:`コメントを出力します（`Options.setRequireResolvedNamedTypeReferences(true)`を有効にし、`Options.getExternalNamedTypePrerequisites()`で宣言していない場合は例外を送出します）。実データベース往復テストはPostgreSQL 18.4、Db2 LUW 12.1、Oracle 23aiで確認済みです。`TypeStructure`内のネストした`TYPE`ノードとスキーマをまたぐオブジェクト移動は引き続き保留です。

## テーブルと列 {#tables-and-columns}

物理プロジェクションには独自のSchemaコレクション、XML、参照の意味付けがあります。[物理プロジェクション](projections.md)を参照してください。

sqlappがDialect間で表現できる型について、列はDBに依存しない`DataType`列挙型を使用します。
長さ、精度、スケール、NULL許容、Identity、既定値、説明、Dialect固有の詳細は別々のプロパティです。

```java
import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;

Table orders = new Table("orders");

Column orderId = new Column("order_id")
        .setDataType(DataType.BIGINT)
        .setNotNull(true);
Column customerId = new Column("customer_id")
        .setDataType(DataType.BIGINT)
        .setNotNull(true);
Column description = new Column("description")
        .setDataType(DataType.VARCHAR)
        .setLength(500);

orders.getColumns().add(orderId);
orders.getColumns().add(customerId);
orders.getColumns().add(description);
```

列を参照する制約やインデックスよりも先に、列を追加してください。
参照を作成するときは`table.getColumns()`から取得した列インスタンスを再利用すると、名前と親子関係の整合性を保てます。

コレクションは反復処理と名前による検索に対応します。

```java
Column id = orders.getColumns().get("order_id");

for (Column column : orders.getColumns()) {
    System.out.println(column.getName());
}
```

名前を持つオブジェクトのコレクションには、次の検索規則があります。

- `get(name)` はオブジェクトを 1 つ返し、存在しない場合は null を返します。
  固有名を優先し、次に通常名で検索します。
- `getAll(...)` は同じ検索規則ですべての指定名を解決し、指定順と同じ名前の繰り返しを保持します。
  配列・リスト・コレクションのすべてのオーバーロードで、最初に見つからなかった名前を示す
  `IllegalArgumentException` を送出します。
- `getAllPresent(...)` は存在しない名前を明示的に除外し、指定順と同じ名前の繰り返しを保持します。
  一括取得では null の入力と null の名前要素を拒否します。
- `find(name)` は通常名が一致するすべてのオブジェクトをコレクション順で返し、
  単一取得・一括取得と同様に `caseSensitive` に従います。`findIgnoreCase(name)` は、
  その設定に関係なく大文字・小文字を無視します。これらの検索では固有名を照合しません。
  通常名を共有するルーチンのオーバーロードを列挙するときに使用できます。

単一取得・一括取得では、既存の固有名優先の選択規則を維持します。
ルーチンのオーバーロードを選ぶ場合は、複数のルーチンが共有する通常名に依存せず、固有名を指定してください。
`Row.getAll(...)` も存在しない列名を拒否しますが、存在する列の null 値は保持します。

識別子の大文字・小文字や引用のルールはDBごとに異なります。
既存DBの往復変換ではメタデータが報告する名前を保持し、SQL識別子の引用は選択したDialectに任せてください。

## 主キー制約と一意制約 {#primary-and-unique-constraints}

主キー制約を作成する最も簡単な方法は`Table.setPrimaryKey`です。

```java
orders.setPrimaryKey("pk_orders", orderId);
```

複合キーでは、キーの順序で列を渡します。

```java
orders.setPrimaryKey(
        "pk_orders",
        orders.getColumns().get("tenant_id"),
        orders.getColumns().get("order_id"));
```

別の一意制約には制約コレクションを使用します。

```java
orders.getConstraints().addUniqueConstraint(
        "uq_orders_external_id",
        orders.getColumns().get("external_id"));
```

参照する列は、事前にそのテーブルに所属している必要があります。
DBによっては制約名を省略できますが、安定した名前を明示すると生成差分とDDLを確認しやすくなります。

## 外部キー {#foreign-keys}

関係を追加する前に両方のテーブルと列を作成してください。子の列と参照先の親の列は対応する順序に揃えます。

```java
Table customer = schema.getTables().get("customer");
Table orderTable = schema.getTables().get("orders");

orderTable.getConstraints().addForeignKeyConstraint(
        "fk_orders_customer",
        orderTable.getColumns().get("customer_id"),
        customer.getColumns().get("customer_id"));
```

複合外部キーには配列を使用します。

```java
orderTable.getConstraints().addForeignKeyConstraint(
        "fk_orders_account",
        new Column[] {
                orderTable.getColumns().get("tenant_id"),
                orderTable.getColumns().get("account_id")
        },
        new Column[] {
                account.getColumns().get("tenant_id"),
                account.getColumns().get("account_id")
        });
```

スキーマをまたいで曖昧になる短いテーブル名に依存しないでください。
利用できる情報に応じて、sqlappはカタログ、スキーマ、テーブル、列の識別情報を使って関係を解決します。

## インデックス {#indexes}

すでにテーブルが所有する列への参照でインデックスを追加します。

```java
import dev.sqlapp.data.schemas.Index;

orders.getIndexes().add(new Index(
        "idx_orders_customer",
        orders.getColumns().get("customer_id")));
```

インデックスと一意制約は別のモデルオブジェクトです。
リレーショナルな一意性のルールには一意制約を、アクセス経路やDB固有のインデックス動作にはインデックスを使用します。
Dialectが関連するDDLで実装する場合もありますが、意図したオブジェクト型を保つことでメタデータ比較を改善できます。

`visible` と `enabled` は別の意味です。`visible="false"` のインデックスは、オプティマイザーには
無視されますが、更新は続きます(OracleとMySQLの `INVISIBLE`、MariaDBの `IGNORED`)。
`enabled="false"` は、データベースがインデックスを更新しないことを表します。

一意インデックスと一意制約の `nullsDistinct` は、`Distinct`、`NotDistinct`、`AllDistinct` の
いずれかです。値がなければデータベースの既定に従いますが、既定はデータベースによって異なります。
SQL Serverの一意キーはNULLを1つだけ許し、他の多くのデータベースは複数許します。H2と
PostgreSQL 15以降では読み取りと生成に対応し、他のDialectは句を生成しません。

インデックスと一意制約の `fillFactor` は、作成時にページをどこまで埋めるかを表す割合で、1から100
までの値です。値がなければデータベースの既定に従います。

```java
orders.getIndexes().get("idx_orders_customer").setFillFactor(80);
```

空き領域を指定するデータベースには、残りの割合を出力します。`80` は `PCTFREE 20` になります。

| データベース | インデックス | 一意制約 |
| --- | --- | --- |
| PostgreSQLとその派生製品、SQL Server、Oracle、SAP ASE | 読み取りと生成 | 読み取りと生成 |
| HiRDB | 読み取りと生成 | 主キーのみ |
| Db2 LUW、Db2 for z/OS、SAP HANA | 読み取りと生成 | 未対応 |
| Informix | 生成のみ | 未対応 |

他のDialectは値を無視します。Informixはカタログに値を記録しないため、データベースとの比較では
常に差分になります。異なるデータベース製品への移行では、値を引き継ぎません。

## 統計 {#statistics}

`getStatistics()` は、行数やサイズなど、データベースが観測した値を持ちます。定義の一部では
ないため、既定の比較では無視され、DDLにも使われません。設定値はプロパティか `specifics` に
入れます。

```java
Long rows = orders.getStatistics().getRowCount();
Long bytes = orders.getIndexes().get("idx_orders_customer").getStatistics().getDataBytes();
Long allRows = ObjectStatistics.totalRowCount(orders);
```

サイズの単位はバイトで、データベースが報告しない値はnullです。行数はカタログの値で、多くの
データベースでは推定値です。`totalRowCount`、`totalDataBytes`、`totalIndexBytes`、
`totalAllocatedBytes`、`totalLobBytes` は、値がパーティションにだけ記録される場合に
パーティションを合計します。`getFragmentationPercent()` は、取得できる場合に論理断片化率
（0〜100）を返します。データベース固有の値は、`getStatistics().get("seq_scan")` のようにキーで
取得できます。

インデックスのサイズ(インデックスの `getDataBytes()`)の取得元は次のとおりです。

| データベース | 取得元 | 条件 |
| --- | --- | --- |
| PostgreSQL、openGauss | `pg_class.relpages` | `VACUUM` または `ANALYZE` の実行後 |
| SQL Server | `sys.allocation_units`。2000では `sysindexes` | |
| Oracle | `LEAF_BLOCKS` | 統計の収集後。表領域が `USER_TABLESPACES` にあること |
| Db2 LUW、Db2 for z/OS | `NLEAF` | `RUNSTATS` の実行後 |
| Db2 for i | `QSYS2.SYSINDEXSTAT` | |
| MySQL、MariaDB | `mysql.innodb_index_stats` | InnoDBの永続統計と、この表への `SELECT` 権限 |
| Informix | `sysindices.leaves` | `UPDATE STATISTICS` の実行後 |
| SAP ASE | `used_pages` | 15.0以降 |
| ClickHouse | スキップインデックスの `data_compressed_bytes` | 21.11以降 |

Oracle、Db2、Informixの値はリーフページだけの合計です。SQL Serverのクラスター化インデックスと
InnoDBの主キーはテーブルそのものなので、インデックスのサイズはnullです。

## 異なるルートからテーブルを検索する {#find-tables-from-different-roots}

ルートの型が分かっている場合は、直接所有するコレクションを使用します。

```java
Table table = schema.getTables().get("orders");
Schema publicSchema = catalog.getSchemas().get("public");
```

`Schema.getTable(name)`は、テーブル、マテリアライズドビュー、ビューの順に調べます。
物理テーブルを明確に必要とする呼び出し元では`getTables()`を使用してください。

複数のXMLルート型を受け付けるコードでは、テーブルのリストに正規化します。

```java
import dev.sqlapp.data.schemas.DbCommonObject;
import dev.sqlapp.data.schemas.SchemaUtils;

DbCommonObject<?> root = SchemaUtils.readXml(java.nio.file.Path.of("schema.xml"));
for (Table table : SchemaUtils.toTables(root)) {
    System.out.println(table.getName());
}
```

`SchemaUtils.toTables`は`Catalog`、`SchemaCollection`、`Schema`、`TableCollection`、`Table`を扱います。
他のルート型からは空のリストを返します。

`SchemaUtils.readXml(String)` はスレッドのコンテキストクラスローダーを使い、
クラスパスのルートからだけ読み込みます。`readXml(Class<?>, String)` は指定クラスからの
相対名を解決し、名前が `/` で始まる場合はクラスパスのルートから読み込みます。
どちらもファイルや URL へのフォールバックは行いません。ファイルには `Path` または
`File` を使います。URL は明示的にストリームを開いて `readXml(InputStream)` に渡します。
リーダーはストリームを閉じます。XML テキストには `StringReader` と `readXml(Reader)` を使います。

## XMLの往復変換 {#xml-round-trips}

すべての`DbCommonObject`は、ファイル、ストリーム、Writerに自身を書き込めます。

```java
import java.io.File;

File file = new File("schema.xml");
catalog.writeXml(file);

Catalog loaded = SchemaUtils.readXml(file);
```

リーダーはXMLのルートオブジェクト型を検出します。ファイルの契約が分かっていれば期待する型に代入し、
複数のルートを受け付けるツールでは`DbCommonObject<?>`として読み込み、型を確認してください。

ルート要素には形式バージョン`formatVersion="1"`が付きます。リーダーはそれ以外のバージョンを別の意味で読まずにエラーにし、
以前のリリースが書いたファイルのように属性がないものは現在のバージョンとして読みます。定数は`SchemaXmlFormat`にあります。

XMLは多くのGradleタスクが使う交換形式です。新たにDBへ接続せずドキュメントやSQL生成を再現する必要がある場合は、
確認済みのXMLスナップショットを保持してください。[Schema XML・SQL・HTMLタスク](../gradle-plugin/schema-sql-and-html.md)も参照してください。

## DialectとSQL生成 {#dialects-and-sql-generation}

モデルはDBオブジェクトを表し、`Dialect`は製品・バージョンごとの動作を提供します。
移行先のJDBC接続からDialectを解決し、その`SqlFactoryRegistry`でSQLを生成します。

```java
Dialect dialect = DialectResolver.getInstance().getDialect(connection);
List<SqlOperation> operations = dialect.createSqlFactoryRegistry()
        .createSql(orders, SqlType.CREATE);
```

SQL生成は複数の操作を返すことがあり、それらを実行はしません。実行前にすべての操作を確認してください。
必要なimportと接続所有権のルールは[Java API入門](../getting-started/java-api.md#generate-database-specific-sql)にあります。

## 変更と並行処理 {#mutation-and-concurrency}

Schemaオブジェクトとそのコレクションは可変です。制御されたひとつのワークフロー内でモデルを構築・変換してください。
同じモデルを複数の書き込み元から同時に変更しないでください。2つの操作で独立した変更が必要な場合は、別々のモデルを作成するか、変更前に対象のオブジェクトを複製します。

既存テーブルを変更するときは、変更する列へのすべての参照を考慮します。対象には主キー・一意制約、外部キー、インデックス、パーティション、DB固有のプロパティが含まれます。
名前だけを個別に変更するよりも、関連オブジェクトを一緒に更新するコマンドやモデル変換APIを優先してください。

## 関連ドキュメント {#related-documentation}

- [Java API入門](../getting-started/java-api.md)
- [Schema Viewpoints](viewpoints.md)
- [GradleのSchema XML・SQL・HTMLワークフロー](../gradle-plugin/schema-sql-and-html.md)
- [アーキテクチャ](../development/architecture.md)
- [Compatibility Matrix](../compatibility.md)
