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

ファイルは YAML、JSON、[CSV または Excel](#csv-and-excel) です。まずテストクラスと同じ場所を、次にクラスパスのルートを探します。`@DataSet({"master.yml", "case1.yml"})` のように複数を指定すると、実行前に結合します。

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

### CSV と Excel {#csv-and-excel}

- `.csv` ファイルは 1 つのテーブルを持ち、テーブルと同じ名前にします。例は `users.csv`、`before/users.csv`、`sales.orders.csv` です。UTF-8 として読み取ります。
- `.xlsx` ファイルは 1 シートに 1 つのテーブルを持ち、シートをテーブルと同じ名前にします。Excel のシート名は 31 文字までです。

最初の行に列名を書きます。デフォルト値を使う列や比較しない列は、列ごと省いてください。セル単位では省けません。空のセルは `NULL` です。空文字列は、CSV では `""`、Excel では `${''}` と書きます。

```text
id,name,note
1,Satoh,
2,Suzuki,""
```

式は YAML と同じように使えます。JSON 列と配列の列には、JSON のテキストを書きます。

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

### 正確に決まらない値 {#values-that-are-not-known-exactly}

列を省く代わりに、式を使います。

```yaml
users:
  - id: 1
    public_id: ${notNull()}
    code: ${matches('U-[0-9]+')}
    score: ${near(0.3, 0.001)}
    created_at: ${near(now, '5s')}
    visits: ${value > 0 && value < 10}
```

| 式 | 一致する値 |
|---|---|
| `${notNull()}` | `NULL` 以外の値 |
| `${matches('regex')}` | テキスト全体が正規表現に一致する値 |
| `${near(value, tolerance)}` | 許容差以内の数値、日付、時刻。日付と時刻の許容差は時間の長さで、`'500ms'`、`'5s'`、`'2m'`、`'1h'`、`'1d'`、`'PT1M30S'` のように書く |
| `value` を使う式 | 式が真になる値 |

- 条件式の `value` は、整数と小数の列では `BigDecimal`、タイムゾーンなしの日時では `LocalDateTime`、タイムゾーン付きの日時では `OffsetDateTime` です。`${value == null}` のように条件で明示しない限り、`NULL` は一致しません。
- 主キーにこのような式を書くと、そのテーブルの行は順序に関係なく対応付けます。
- これらの式は列の値全体を表します。JSON の値や配列の一部には使えません。投入時に使うとエラーです。

### 現在時刻 {#current-time}

`now` と `today` は、1 回の呼び出しでファイルを読み取った時点の日時と日付です。`${now.minusDays(1)}`、`${today}` のように使います。タイムゾーンなしの列には、現地時刻が入ります。時刻を固定するには、テスト対象のコードとファイルに同じ時計を渡します。アノテーションは、テストクラスにある `Clock` 型のフィールドから時計を取得します。`@Autowired` のフィールドでも構いません。

```java
class UserServiceTest {
    final Clock clock = Clock.fixed(Instant.parse("2026-01-02T03:04:05Z"), ZoneOffset.UTC);
    final UserService service = new UserService(dataSource, clock);
}
```

Java API では `DbTest.of(dataSource).withClock(clock)` を使います。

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

### データベースからファイルを書き出す {#write-a-file-from-the-database}

```java
db.write(Path.of("src/test/resources/users.yml"), "users", "orders");
```

テーブルの全行を主キーの順に書き出します。データセットを作るときの出発点として使えます。形式は拡張子で決まり、既存のファイルは置き換えます。データベースが計算する列は省きます。JSON の値の中では、`2.50` は `2.5` と書き出します。共有データベースの個人情報をコミットしないでください。

### メタデータ {#metadata}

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
- ファイルへの書き出しは、常にテーブルの全行が対象です。絞り込みはできません。
- Excel の形式は `.xlsx` だけに対応しています。
