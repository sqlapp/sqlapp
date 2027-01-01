# JavaによるSchema宣言 {#java-schema-declarations}

[Gradle Plugin](README.md) · [タスクリファレンス](task-reference.md) · [sqlapp-jdbc](../data/sqlapp-jdbc.md)

状態：試験的。`generateJavaSchema` は、アノテーションを付けたJavaクラスから、Schema XMLと、
現在のスキーマをその状態に変えるSQLを作ります。データベースには接続せず、何も実行しません。
出力を確認してから、SQLを[バージョン付きマイグレーション](versioned-migrations.md)として適用してください。

## テーブルを宣言する {#declare-the-tables}

[`sqlapp-jdbc`](../data/sqlapp-jdbc.md#writing-objects)が読み書きするクラスをそのまま使い、命名規則も同じです。
DDLの詳細は、アノテーションの任意の要素で指定します。

```java
@DbTable(value = "EMP", remarks = "Employees")
@DbUnique(name = "UK_EMP_CODE", properties = "code")
@DbForeignKey(name = "FK_EMP_DEPT", properties = "deptId", references = Department.class)
public class Employee {
    @DbId
    @DbGenerated(identity = true)
    private Long id;
    @DbColumn(length = 10, nullable = DbNullability.NOT_NULL)
    private String code;
    @DbColumn(length = 10, scale = 2)
    private BigDecimal salary;
    @DbColumn(scale = 6)
    private LocalDateTime hiredAt;
    private Integer deptId;
}
```

導けない情報は推測せず、エラーにします。新しい `String` の列には `length`、`BigDecimal` の列には `length` と `scale` が
必要です。時刻と日時の列には、小数秒の桁数を示す `scale` が必要です。既定の桁数がデータベースによって異なるためです。
問題はまとめて報告します。索引には `@DbIndex`、`jsonb` などのデータベース固有の型には `typeName` を使います。

### パーティションのメンテナンス {#partition-maintenance}

Entityに日時のRANGEポリシーを宣言できます。

```java
@DbTable(value = "events", schema = "public")
@DbPartitioning(property = "createdAt", timeZone = "Asia/Tokyo",
    ahead = 3, retention = 12, start = "2026-01-01")
public record Event(@DbId long id,
    @DbId @DbColumn(value = "created_at", scale = 6) LocalDateTime createdAt) {}
```

`property` はマッピング対象のJavaプロパティで、生成される `partitionBy` は
解決後のDB列名です。`timeZone` は必須です。`interval` の既定値はMONTHで、
HOUR、DAY、YEARも指定できます。`ahead` の既定値は1、
`retention` は0（期限切れを報告しない）、`yearStartMonth` は1です。
任意の `id` でスキーマとテーブルから決まる安定したポリシーIDを変更し、`nameTemplate`
でパーティション名、`start` で初期化の開始期間を指定できます。
保持期間は期限切れを報告するだけで、削除を許可しません。

`generateJavaSchema` は宣言がある場合、スキーマ成果物と同じ場所に `maintenance.yaml`
を出力します。宣言がなくなった場合やコンパイル・SQL生成に失敗した場合は削除します。
レポートにはそのハッシュも記録します。レビュー済みのスキーマSQLを適用した後、
[パーティションのメンテナンス](partition-maintenance.md#initializing-an-empty-table)
に従い、このファイルを `planMaintenance` と `applyMaintenance` に渡してください。
行を投入する前に初期化します。候補SchemaとスキーマSQLでは通常テーブルを作成します。
既存のメンテナンスプランナーがDBの機能、キー、制約を検証し、対応DB上の空の通常テーブルだけを
初期化します。データのある通常テーブルは再構築しません。既にパーティション化された
テーブルではキーを検証し、不足期間を補います。

各範囲期間をさらにHASHサブパーティションに分割できます。

```java
@DbTable(value = "events", schema = "public")
@DbPartitioning(property = "createdAt", timeZone = "Asia/Tokyo",
    subpartitionBy = @DbSubpartitioning(property = "tenantId", count = 4))
public record TenantEvent(@DbId long id, @DbId int tenantId,
    @DbId @DbColumn(scale = 6) LocalDateTime createdAt) {}
```

`subpartitionBy` は任意です。指定する場合、`property` は別のマッピング済み
プロパティを指し、`count` には各期間のHASH分割数を2以上で明示する必要があります。
生成YAMLではプロパティを `subpartitionBy.column` に解決し、`type: HASH` を出力します。
共有メンテナンスプランナーがDB固有のキー型、制約、対応バージョンを検証し、
未対応の設定は無視せず報告します。MySQL、MariaDB、OceanBase 4.2+ MySQL、PostgreSQL 11以降、Oracle 18c以降、SAP HANA 2.0以降で
HASHサブパーティションの初期化に対応します（MySQL、MariaDB、OceanBase MySQLでは、対応する非整数列に自動で
`SUBPARTITION BY KEY` を使います）。主キーと一意キーには必要な
パーティションキーを含めます。この例では両方のキーを主キーに含めています。

Javaからは `SchemaDeclarationResult.partitionPolicies()` を共有メンテナンスAPIに渡せます。
この宣言が扱うのは単一日時列の範囲キーです。式、リスト、最上位のハッシュパーティションは
引き続き補足Schemaや高度なメンテナンス設定で定義します。

### 索引 {#indexes}

`@DbIndex` のキーはプロパティ名で指定します。`where` を指定すると部分索引（フィルター選択索引）になり、
`includes` はキー以外の列を追加します。

```java
@DbIndex(name = "ux_employee_active_email", properties = "email",
    unique = true, where = "deleted_at IS NULL")
@DbIndex(name = "ix_employee_department", properties = "departmentId",
    includes = {"name", "email"})
```

`where` はWHEREの後に書くSQLそのもので、キーワードは付けず、データベースの列名を使います。
プロパティ名は置き換えません。`includes` にはプロパティ名を指定します。キーの列は指定できません。
順序には意味がなく、sqlappは列名の順に書き出します。一意の部分索引は、条件を満たす行の間だけで一意です。
マージや外部キーのキーにはなりません。

Javaで指定していない条件と付加列は、キーや一意性を変えてもベースラインの値のままです。
`noWhere = true` と `noIncludes = true` で削除します。条件の変更はCHECK制約の条件と同じ規則に従います。
エクスポートしたベースラインと文字列が違う場合は失敗し、前回レビューした候補を `baselineReportFile` と
合わせて指定すると変更できます。条件や付加列を変えると、索引を作り直します。

データベースがその機能を作れない場合は、省略せずにタスクを失敗させます。sqlappが条件を書き出すのは
PostgreSQL、SQL Server 2008以降、SQLite、Firebird 5以降、Spanner、Db2 for iです。付加列を書き出すのは
PostgreSQL 11以降、SQL Server 2005以降、Cockroach、Spanner、Phoenix、Db2 for z/OSの一意索引です。
それぞれに固有の制限があります。SQL Serverでは、付加列があり種類を指定していない索引は、
非クラスター化のrowstore索引になります。

### Virtual FK {#virtual-foreign-keys}

`@DbForeignKey(virtual = true)` で、データベース上では強制しない関係を宣言できます。

```java
@DbForeignKey(name = "FK_EMP_DEPT", properties = "deptId",
    references = Department.class, virtual = true)
```

プロパティ、型、参照先キーは物理FKと同じ規則で検証します。候補のSchema XMLにはVirtual FKを保持し、
`generateJavaSchema` ではSQLから除外して、解決したテーブルと列の関係を
`outputDirectory` 配下の `foreignkey/java-schema.txt` に書き出します。
データベースからエクスポートしたSchemaを使う場合は、そのディレクトリを
`foreignKeyDefinitionDirectory` に指定できます。Virtual FKがなければ空のファイルになり、
コンパイルまたはSQL生成に失敗した場合は削除します。テキスト形式は識別子の引用に対応しないため、
ドット、カンマ、括弧、改行、関係の区切り文字を含む名前は、読み込めない定義を生成せずエラーにします。

参照元の列をカバーする索引がなければ、`VIRTUAL_FOREIGN_KEY_INDEX_CREATED` を報告し、
`ix_<constraint-name>` という名前の非一意索引を生成します。名前が衝突した場合は数値の接尾辞を付けます。
SQLには索引の作成を含めます。既存のPK、UNIQUE制約、条件のない通常のB-tree索引の先頭列が、
FKの列と順番どおり一致すれば再利用します。付加列、部分索引、キーの途中から一致する列は対象外です。
自動生成した索引はスコープで管理し、次回以降も再利用します。物理FKの動作は従来どおりです。
`onDelete` と `onUpdate` のルールは物理FKでのみ指定でき、Virtual FKはデータベースの書き込みを連鎖させません。

### CHECK制約 {#check-constraints}

`@DbCheck` はテーブルのCHECK制約を宣言します。条件は `CHECK` キーワードを付けずに、
最終的な列名を使ったSQLで書きます。

```java
@DbTable("EMP")
@DbCheck(name = "CK_EMP_SALARY", expression = "SALARY >= 0")
public class Employee { ... }
```

条件の文字列は書いたとおりに使います。`nameCase`、Javaのプロパティ名、`renamesFile` では変わらず、
データベース間で変換もしません。引用符なしの名前はデータベースの大文字小文字の扱いに従います。
H2が小文字の名前に対して行うように、生成されるDDLが列名を引用符で囲む場合は、条件でも同じように
囲みます（`"salary" >= 0`）。レポートには、宣言したすべての条件（`EXPRESSION_AS_WRITTEN`）と、
改名した列が条件に残っている可能性のあるテーブル（`EXPRESSION_ON_RENAMED_TABLE`）を記録します。

ベースラインに同じ名前のCHECK制約がすでにある場合、空白と式全体を囲む括弧を無視して等しい文字列なら、
ベースラインの文字列を残し、SQLは生成しません。それ以外の違いがあるとタスクは失敗します。
データベースが同じ条件を `([SALARY]>=(0))` のように書き換えている可能性があるためです。
両者が同じ意味ならベースラインの文字列を宣言します。

条件を意図して変えるときは、前回の実行でレビューした `candidate-schema.xml` を `baselineFile` に、
その `java-schema-report.json` を `baselineReportFile` に指定します。タスクはCRLFの改行を無視して、
レポートにその候補が記録されていることを確認し、前回の `managedScopeFile` が管理するCHECK制約のうち
条件が変わったものを置き換えます。レポートには `EXPRESSION_REPLACED` として記録します。
新しい制約の追加では既存のすべての行を検査します。エクスポートしたベースラインの場合は、
新しい条件を新しい名前で宣言し、古い制約を `dropsFile` で削除します。

### シーケンス {#sequences}

`@DbSequence` はスキーマ単位のシーケンスを宣言します。スキーマを指定しなければ、宣言したクラスの
テーブルのスキーマを使います。値が同じなら、複数のクラスが同じシーケンスを宣言できます。
値が違う場合はエラーです。

```java
@DbTable("ORDERS")
@DbSequence(name = "ORDER_NO_SEQ", start = 1000, startSpecified = true)
public record Order(@DbId int id,
        @DbColumn(defaultValue = "NEXT VALUE FOR ORDER_NO_SEQ") Long no) { }
```

値を指定するときは `startSpecified` または `incrementSpecified` を設定します。こうすることで `0` や
負の値も指定できます。フラグなしで値だけを書いた場合と、増分を `0` にした場合はエラーです。
新しいシーケンスで指定しなかった値はデータベースの既定値に任せ、レポートに
`SEQUENCE_DATABASE_DEFAULTS` として記録します。上限・下限、キャッシュ、循環の設定は補足ファイルに
書きます。補足ファイルの値は、指定した値と一致していなければなりません。sqlappがそのデータベースの
シーケンスを作成できない場合、タスクは失敗します。

開始値はシーケンスを作成するときに使います。ベースラインにすでにシーケンスがある場合は、
ベースラインの開始値を残し、レポートに `SEQUENCE_START_KEPT` を記録します。開始値を変えると、
稼働中のシーケンスをリスタートすることになるためです。リスタートはレビューしたマイグレーションで
行います。増分を変えた場合は、増分を変更します。

`@DbGenerated(sequence = "ORDER_NO_SEQ")` を付けると、その列は、宣言したシーケンス、またはベースラインか
補足ファイルにあるシーケンスから値を取ります。別のスキーマのシーケンスは `SCHEMA.NAME` と書きます。
スキーマを付けない名前は、まずテーブルのスキーマから探します。名前が曖昧な場合と見つからない場合、
IDENTITY列にシーケンスを指定した場合はエラーです。H2、PostgreSQL、Oracle、SQL Server 2012以降のように、
sqlappがINSERTの前にシーケンスの値を取得できるデータベースでは、sqlappがプロパティに値を入れます。
それ以外のデータベースでは、CREATE TABLEがシーケンスを使っていない限りタスクは失敗します。
たとえば `NEXT VALUE FOR ORDER_NO_SEQ` のような `defaultValue` で使います。ほかのプログラムが
行を挿入する場合も、このようなDEFAULTを指定します。

宣言したシーケンスは `managed-scope.yaml` に記録します。列が使っているだけのシーケンスは管理対象に
なりません。宣言されなくなったシーケンスは残し、`dropsFile` の `kind: SEQUENCE` か
`completeScope = true` で削除します。列、またはSchemaにあるビュー、トリガー、ルーチンがまだ
シーケンスを使っている間は、削除は失敗します。同じ実行でそれらの使用をやめる場合も失敗します。
データベースによっては、生成されるSQLが先にシーケンスを削除するためです。使用をやめる変更を
1つのマイグレーションで適用し、次のマイグレーションでシーケンスを削除します。アプリケーションの
クエリなど、Schemaの外にあるSQLは確認しません。

## タスクを実行する {#run-the-task}

```groovy
plugins {
    id 'java'
    id 'dev.sqlapp.db' version '<sqlapp-version>'
}

dependencies {
    implementation 'dev.sqlapp:sqlapp-jdbc:<sqlapp-version>'
}

generateJavaSchema {
    classNames = ['com.example.Department', 'com.example.Employee']
    baselineFile = file('schema/current.xml')
    managedScopeFile = file('schema/managed-scope.yaml')
}
```

ベースラインは `exportSchemaXml` で出力します。ベースラインがない場合は新しいデータベースの宣言とみなすので、
製品を指定してください。

```groovy
generateJavaSchema {
    classNames = ['com.example.Department', 'com.example.Employee']
    databaseProduct = 'PostgreSQL'
    databaseVersion = '17'
    defaultSchema = 'public'
}
```

| `build/java-schema` の出力 | 内容 |
|---|---|
| `candidate-schema.xml` | 目標のスキーマ。`generateHtmlDocs`、`diagnoseDdlRisk` など、Schema XMLを使うタスクにそのまま渡せます |
| `schema-changes.sql` | ベースラインから目標へのSQL。差分がなければ空です |
| `managed-scope.yaml` | Javaが管理するオブジェクト。確認後にコミットし、次回の実行に渡します |
| `java-schema-report.json` | `status`、フィンガープリント、解決したテーブル名と列名、注意事項 |

同じ入力からは、バイト単位で同じ出力ができます。入力ファイルを上書きすることはありません。

宣言をコンパイルできない場合や、そのSQLを生成できない場合は、タスクは失敗します。ディレクトリには
`java-schema-report.json` だけが残ります。このレポートには `"status": "FAILED"`、`"executablePlan": false`、
失敗した `stage` とすべてのエラーが入ります。コンパイラーが途中まで進んでいれば、診断用に
`partial-candidate-schema.xml` も出力します。前回の実行の候補、SQL、スコープは削除するため、古い
`schema-changes.sql` を今回の出力と取り違えることはありません。部分的な候補は不完全なので、ベースラインには
使わないでください。失敗したレポートは `baselineReportFile` としても拒否します。データベースが不明な場合や
入力ファイルがない場合のような設定の誤りでは、これまでどおりディレクトリを変更しません。

`inputs` の `structuralFingerprint` は、Schemaを形作るものだけを対象にします。テーブル、列とその
アノテーション、マッピングの設定、補足ファイル、削除、名前の変更、各種の設定です。`@DbVersion`、
`@DbChildren` などの実行時だけのメタデータでは変わりません。`fingerprintVersion` はその計算方法の版です。

## 変わるものと変わらないもの {#what-changes-and-what-does-not}

- ベースラインにあってJavaが宣言していないテーブル、列、その他のオブジェクトは残します。
- Javaで指定していない項目は、ベースラインの値のままです。Javaの型から別の定義が考えられる箇所は、レポートに書きます。
- プロパティやクラスを消しても、何も削除しません。削除は `dropsFile` で指定します。`completeScope = true` にすると、
  前回の `managedScopeFile` にあって宣言されなくなったオブジェクトをすべて削除します。
- 名前の変更は推測しません。`renamesFile` で指定します。`generateDiffSql` と同じ
  [列のリネーム宣言](column-renames.md)を使います。テーブルの rename を含むファイルは、ここではエラーになります。

```yaml
formatVersion: 2
drops:
  - kind: COLUMN      # TABLE, COLUMN, CONSTRAINT, INDEX or SEQUENCE
    schema: public    # optional when the table or sequence name is unique
    table: emp        # not for SEQUENCE
    name: status      # not for TABLE
```

`formatVersion: 1` のファイルも、`SEQUENCE` なしで引き続き読み込めます。タスクは `managed-scope.yaml` を
`formatVersion: 2` で書き出し、`sequences` を追加します。バージョン1のスコープは、管理するシーケンスが
ないものとして読み込みます。

## Javaで書けないものを補う {#add-what-java-cannot-state}

`supplementFiles` には、チェック制約、パーティション、シーケンス、ビュー、式やデータベース固有の索引、列の追加情報などを書いたSchema XMLを指定します。
同じ項目の値がJavaと食い違う場合はエラーです。

## 任意の設定 {#optional-settings}

| プロパティ | 意味 |
|---|---|
| `defaultSchema` | スキーマを指定していないテーブルのスキーマ。ベースラインのスキーマが1つなら不要です。ベースラインがない場合、このスキーマは既存とみなし、ほかのスキーマは作成します |
| `nameCase` | 命名規則から作る新しい名前の大文字・小文字。`LOWER`（既定）または `UPPER` |
| `databaseProduct`, `databaseVersion` | ベースラインに製品の情報がない場合の対象データベース |
| `baselineReportFile` | 候補が `baselineFile` である実行のレポート。宣言したCHECK条件の意図した変更を許可します。レポートには `baselineProvenance` を `NONE`、`EXPORTED_OR_UNKNOWN`、`DECLARATION_CANDIDATE` のいずれかで記録します |
| `runtimeClasspath` | クラスの読み込み元。`main` ソースセットの出力を含みます |
| `outputDirectory` | 既定は `build/java-schema` |

## Java API {#java-api}

`sqlapp-command` の `GenerateJavaSchemaCommand` は、Gradleなしで同じ処理を行います。
`sqlapp-jdbc` の `SchemaDeclaration` は、Schemaモデルへの変換だけを行います。

```java
SchemaDeclarationResult result = SchemaDeclaration.builder()
    .declare(Department.class, Employee.class)
    .build()
    .compile(baseline, previousScope);
```
