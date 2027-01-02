# データベーステストのテストデータと期待データ {#test-data-and-expected-data-for-database-tests}

[データ処理](README.md) · [公開された成果物](../artifacts.md)

`sqlapp-dbtest` は、データベーステストの前にファイルの行を投入し、テストの後にテーブルを別のファイルと比較します。テスト対象のアプリケーションが使う永続化ライブラリは問いません。

## クイックスタート {#quick-start}

アノテーションを使うには JUnit 6 が必要です。このモジュールと、データベースの Dialect、JDBC ドライバーをテストに追加します。

```groovy
dependencies {
    testImplementation 'dev.sqlapp:sqlapp-dbtest:<sqlapp-version>'
    testRuntimeOnly 'dev.sqlapp:sqlapp-core-postgres:<sqlapp-version>'
    testRuntimeOnly 'org.postgresql:postgresql:<jdbc-driver-version>'
}
```

ファイルは `src/test/resources` の、テストクラスと同じ場所に置きます。

```yaml
# users.yml
users:
  - { id: 1, name: Satoh }
  - { id: 2, name: Suzuki, note: null }
orders: []
```

```java
class UserServiceTest {
    final DataSource dataSource = TestDatabase.dataSource();
    final UserService service = new UserService(dataSource);

    @Test
    @DataSet("users.yml")
    @ExpectedDataSet("users-expected.yml")
    void renamesUser() {
        service.rename(1, "Sato");
    }
}
```

テーブルは作成済みである必要があります。`DataSource` はテストクラスのフィールドから取得します。複数ある場合は、`dataSource` でフィールド名を指定します。

- メソッドのアノテーションは、クラスの同じアノテーションを置き換えます。
- 行はすべての `@BeforeEach` メソッドの後に投入し、`@AfterEach` の前に比較します。テストメソッドが失敗した場合、比較は行いません。
- Spring のテストでは `sqlapp-dbtest-spring` を追加します。[Spring](#spring)を参照してください。

## ファイル {#files}

ファイルは YAML または JSON です。まずテストクラスと同じ場所を、次にクラスパスのルートを探します。`@DataSet({"master.yml", "case1.yml"})` のように複数を指定すると、実行前に結合します。

| ファイルの記述 | 投入 | 比較 |
|---|---|---|
| キーがない | データベースのデフォルト値になる | その列は比較しない |
| `note: null` | `NULL` を挿入する | 値が `NULL` でなければならない |
| テーブルがない | そのテーブルに触れない | そのテーブルを確認しない |
| `orders: []` | テーブルを空にする | 行があってはならない |

- 存在しない、または一意に決まらないテーブル名と列名はエラーです。必要なら `sales.orders` のようにスキーマ名を付けてください。
- バイナリの値は Base64 で書きます。UUID も書けます。
- JSON 列には、入れ子の YAML や JSON をそのまま書けます。
- 値には `${1 + 2}` のような式を書けます。式はコードを実行できるため、ファイルはテストのソースコードと同じように扱ってください。

## 投入 {#loading}

デフォルトは `CLEAN_INSERT` です。ファイルにあるテーブルの全行を削除し、新しい行を外部キーの順序で挿入します。`strategy = LoadStrategy.INSERT` は挿入だけを行います。投入に失敗した場合、変更は残りません。

ファイルにないテーブルの行は削除しません。そのテーブルが削除対象の行を参照している場合は、メッセージにテーブル名が出ます。`orders: []` のようにファイルへ追加してください。

ID 列にキーを投入した後は、次の挿入と衝突しないようにカウンターを進めます。カウンターを戻すことはないため、次のキーが 1 になることを前提にしないでください。

## 比較 {#comparing}

行数は一致しなければなりません。すべての期待行に主キーがあれば主キーで対応付け、なければ順序に関係なく対応付けます。差異はまとめて報告します。

```text
PUBLIC.USERS: 1 row differs, 1 row is missing
  ID=1  NAME: expected "Sato" but was "Satoh"
  ID=3  missing (users-expected.yml: users[1])
```

値は列の型に従って比較します。`100` と `100.0` は等しく、タイムゾーン付きの日時は同じ時点なら等しく、JSON のキーの順序は問いません。整数列に対する `1.5` のように、列が保持できない期待値はファイルの誤りとしてエラーにします。

## Spring {#spring}

`sqlapp-dbtest` の代わりに `sqlapp-dbtest-spring` を使います。テストのクラスパスに置くだけで有効になります。

```groovy
testImplementation 'dev.sqlapp:sqlapp-dbtest-spring:<sqlapp-version>'
```

```java
@SpringBootTest
@Transactional
class UserServiceTest {
    @Autowired UserService service;

    @Test
    @DataSet("users.yml")
    @ExpectedDataSet("users-expected.yml")
    void renamesUser() {
        service.rename(1, "Sato");
    }
}
```

- テストのコンテキストにある `DataSource` の Bean を使うため、フィールドは不要です。Bean が複数ある場合は、プライマリーの Bean を使います。`dataSource` で別の Bean を指定できます。その名前の Bean がなければ、フィールド名とみなします。
- テストに `@Transactional` を付けた場合のように、この `DataSource` を管理するトランザクションの中では、行の投入と比較も同じトランザクションで行い、ロールバックで元に戻ります。Java API の `DbTest.of(dataSource)` も同じです。
- それ以外では、投入した行をコミットします。起動中のサーバーを呼び出すテストでは、サーバーが自分の接続を使うため、この動作が適切です。トランザクションが別の `DataSource` だけを管理している場合も同じです。
- テストのトランザクションの中では、未反映の JPA の変更を投入前と比較前に書き込むため、テストで `flush()` を呼ぶ必要はありません。投入後は永続化コンテキストをクリアします。テストがすでに持っているエンティティは管理対象から外れるので、読み直してください。2次キャッシュは変更しません。
- `REQUIRES_NEW` や別スレッドのように、テスト対象がテストのトランザクションの外で動く場合、投入した行は見えず、行のロックを待つこともあります。このような処理は `@Transactional` を付けずにテストしてください。

JPA では、JDBC 接続を公開する `JpaTransactionManager` が必要です。Spring Boot と Hibernate の組み合わせは、これを満たします。満たさない場合、投入と比較はコミットせずに、メッセージを出して失敗します。JTA のトランザクションには対応していません。

## Java API {#java-api}

```java
DbTest db = DbTest.of(dataSource).relativeTo(UserServiceTest.class);
db.load("users.yml");
service.rename(1, "Sato");
db.assertMatches("users-expected.yml");
```

`DbTest.of(dataSource)` は、[Spring](#spring) のトランザクションの中を除き、独自の接続を使って投入した行をコミットします。`DbTest.of(connection)` はその接続の現在のトランザクションで動き、コミットもクローズもしないため、テスト側ですべてロールバックできます。先に自動コミットを無効にしてください。有効なままだと、文ごとに直ちにコミットされます。

H2 と Oracle では、ID のカウンターを進める処理がコミットを伴います。そのため、借用したトランザクションではこの処理を省略し、カウンターが遅れていれば警告をログに出します。[Spring](#spring) のトランザクションでは、投入前に別の接続でカウンターを進めるため、ロールバックは完全に行われます。プールの接続が1本しかない場合のように、これができないときだけ警告を出します。テストがさらに行を挿入する場合は、ファイルからキーを省いてください。`SyncCounters.ALWAYS` はそれでもカウンターを進めますが、ロールバックはできなくなります。`SyncCounters.OFF` はカウンターを進めません。

テーブルのメタデータは `DataSource` ごとに 1 回だけ読み取ります。テストがテーブルを変更した後は `db.clearMetadata()` を呼んでください。

## 許可するホスト {#allowed-hosts}

`CLEAN_INSERT` はテーブルの全行を削除します。そのため、設定なしで投入できるのは、組み込みデータベースと、`localhost` などのループバックアドレスだけです。それ以外のホストでは、行を変更する前に失敗します。ホストを許可するには、正確な名前を指定します。次のうち最初に見つかったものを使います。

1. システムプロパティ `sqlapp.dbtest.allowedHosts`
2. 環境変数 `SQLAPP_DBTEST_ALLOWED_HOSTS`
3. テストのクラスパスのルートにある `sqlapp-dbtest.properties` の同じキー

```properties
sqlapp.dbtest.allowedHosts=ci-db,test-db.example.com
```

`localhost` からリモートのデータベースへのトンネルは判別できません。

## 制限 {#limits}

- `GENERATED ALWAYS` で宣言した ID 列は、Oracle のように指定したキーを拒否することがあります。ファイルからキーを省くか、列を `GENERATED BY DEFAULT` で宣言してください。
- 外部キーが循環するテーブルには安全な順序がありません。投入に失敗することがあり、その場合はメッセージにテーブル名が出ます。
- 投入と比較は H2、PostgreSQL、MySQL、Oracle、SQL Server でテストしています。他のデータベースではテストしていません。Spring との連携は、H2 と Spring 7.1、Hibernate 7.4 でテストしています。
- CSV と Excel のファイル、パターン、許容誤差には対応していません。
