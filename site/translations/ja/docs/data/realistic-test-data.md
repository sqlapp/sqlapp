# 氏名・住所などの現実的なテストデータ {#names-addresses-and-other-realistic-test-data}

[データ処理](README.md) · [テストデータ生成](test-data-generation.md) · [YAML・MVEL リファレンス](generator-reference.md)

任意で追加できる `sqlapp-testdata` のJARは、氏名、メールアドレス、電話番号、住所、会社名、
支払いカードのジェネレーターを提供します。日本（`ja-JP`）、米国（`en-US`）、中国本土（`zh-CN`）の
データがあります。JARを追加し、言語と地域を選び、カラムのルールに
ジェネレーター名を書くだけで使えます。JARがない場合、データ生成の動作は従来と変わりません。

## クイックスタート {#quick-start}

DialectとJDBCドライバーに並べて `sqlapp-testdata` を追加します。

```groovy
configurations {
    sqlappRuntime
}

dependencies {
    sqlappRuntime 'dev.sqlapp:sqlapp-testdata:<sqlapp-version>'
    sqlappRuntime 'dev.sqlapp:sqlapp-core-postgres:<sqlapp-version>'
    sqlappRuntime 'org.postgresql:postgresql:<jdbc-driver-version>'
}

tasks.register('generateDataConfig', dev.sqlapp.gradle.plugins.GenerateDataConfigTask) {
    runtimeClasspath.from(configurations.sqlappRuntime)
    targetFile = file('schema/catalog.xml')
    outputDirectory = file('src/main/generator')
    fileType = 'YAML'
    dataLocale = 'ja-JP'
}
```

これで、`EMAIL`、`ZIP_CODE`、`氏名` のように意味が明確なカラムには、テンプレートが
ジェネレーターを提案します。テンプレートの他の部分と同じように確認してください。自分で
書くこともできます。

```yaml
name: CUSTOMERS
locale: ja-JP
dataSourceExpression: iterator(1000)
columns:
  ID:
    nextValue: _index + 1
  NAME:
    generator: person.fullName
  NAME_KANA:
    generator: person.fullNameKana
  EMAIL:
    generator: internet.email
  ZIP_CODE:
    generator: address.postalCode
  PREFECTURE:
    generator: address.region
```

データを生成するタスクにも `runtimeClasspath.from(configurations.sqlappRuntime)` を
指定してください。ジェネレーターは、データベースへのINSERT、プレビュー、CSV、TSV、JSONL、
Tree JSONLの出力と、YAML、JSON、TOML、Excelの設定で使えます。

## 1行の中で関連する値 {#related-values-in-one-row}

1行のすべてのジェネレーターは、同じ人物、住所、会社、カードを表します。読みは氏名に、
郵便番号は都道府県と市区町村に対応します。

同じ行に2つ目の住所や人物が必要な場合は、`@` の後にグループ名を付けます。同じグループの
カラム同士が対応します。

```yaml
columns:
  BILLING_ZIP:
    generator: address.postalCode
  BILLING_CITY:
    generator: address.city
  SHIPPING_ZIP:
    generator: address.postalCode@shipping
  SHIPPING_CITY:
    generator: address.city@shipping
```

`formatExpression` と `nullRate` は生成した値にも適用されます。たとえば
`_value.replace(' ', '')` は姓と名の間の空白を取り除きます。
`lookupGroup` は `generator` より優先され、`generator` は `values` と `nextValue` より
優先されます。

## ロケール {#locale}

ロケールは、次のうち最初に設定されているものを使います。

1. テーブルの設定の `locale`
2. コマンドまたはGradleタスクの `dataLocale`
3. JVMの既定ロケール（その言語のデータがある場合）

結果を実行するコンピューターに依存させたくない場合は、1か2を設定してください。`ja` は
`ja-JP` を選びますが、`en-GB` は米国のデータにはならず、エラーになります。

## 一部のデータだけを使う {#use-only-some-of-the-data}

`filter` は、使うデータを絞り込みます。たとえば、特定の地域の住所だけを使えます。キーは
ジェネレーター名、値は使いたいものです。

```yaml
name: CUSTOMERS
locale: ja-JP
filter:
  address.region: [東京都, 神奈川県]
  person.gender: FEMALE
dataSourceExpression: iterator(1000)
columns:
  PREFECTURE:
    generator: address.region
  CITY:
    generator: address.city
  PHONE:
    generator: phone.number
```

住所そのものを絞り込むため、市区町村、郵便番号、市外局番は地域に対応したままです。

- すべてのキーについて、いずれかの値に一致したものを使います。
- `*` は任意の文字列を表します。`横浜市*` は横浜市のすべての区、`10*` は10で始まる郵便番号を
  選びます。
- 絞り込みに使えるのは、`address.postalCode`、`address.regionCode`、`address.region`、
  `address.city`、`address.town`（`en-US` 以外）、`address.district`（`zh-CN` のみ）、`person.lastName`、`person.firstName`、
  `person.gender`、`company.industry`、`company.industryCode`、`product.category`、
  `product.name`、`bank.name`、`payment.cardBrand` です。`ja-JP` では、`bank.code`、
  `bank.branchCode`、`bank.branchName` も使えます。
- `person.age` には、`person.age: 20-39` のように年齢や範囲を書きます。指定しなければ、18歳から
  79歳までです。
- `address.region@shipping` のようなキーは、そのグループだけに効きます。そのグループでは、
  `address.region` の条件の代わりになります。

すべてのテーブルに同じ絞り込みを使うには、コマンドまたはGradleタスクに `dataFilter` を
設定します。

```groovy
tasks.named('generateData') {
    dataFilter = ['address.city': ['横浜市*', '川崎市*']]
}
```

テーブルの設定の `filter` は、`dataFilter` 全体の代わりになります。`filter: {}` と書くと、その
テーブルでは絞り込みません。Excelでは、Tableシートのデータの絞り込みのセルに
`address.region=東京都,神奈川県; person.gender=FEMALE` のように書きます。ここではコンマが値の区切りに
なるため、コンマを含む名前には、`company.industryCode=11` のようにコードを使うか、
`company.industry=Agriculture*` のように `*` を使います。

データがない値、未知のキー、該当するデータがない組み合わせは、データを書き込む前にエラーに
なります。メッセージには、似た値や使える値が表示されます。

## ジェネレーター {#generators}

| ジェネレーター | `ja-JP` | `en-US` | `zh-CN` | 例 |
|---|---|---|---|---|
| `person.fullName` | あり | あり | あり | 佐藤 花子、Mary Smith、王志强 |
| `person.lastName`, `person.firstName` | あり | あり | あり | 佐藤、Mary |
| `person.fullNameKana`, `person.lastNameKana`, `person.firstNameKana` | あり | なし | なし | サトウ ハナコ |
| `person.fullNameRoman` | あり | なし | あり | Hanako Sato |
| `person.gender` | あり | あり | あり | MALE、FEMALE |
| `person.birthDate`, `person.age` | あり | あり | あり | 1985-04-12、41 |
| `person.jobTitle`, `company.department` | あり | あり | あり | 課長、営業部 |
| `internet.email`（一意） | あり | あり | あり | hanako.sato.0k3f9z@example.com |
| `internet.userName`（一意） | あり | あり | あり | hanako.sato.0k3f9z |
| `internet.url`, `internet.ipAddress` | あり | あり | あり | https://www.example.com/20483751、192.0.2.10 |
| `phone.number`, `phone.digits` | あり | あり | あり | 03-0123-4567、212-555-0123 |
| `phone.mobile`, `phone.mobileDigits` | あり | なし | あり | 090-0123-4567、15401234567 |
| `address.postalCode` | あり | あり | あり | 162-0062、10001 |
| `address.postalCodeDigits` | あり | なし | なし | 1620062 |
| `address.region`, `address.regionCode` | あり | あり | あり | 東京都と13、New YorkとNY |
| `address.city`, `address.street`, `address.full` | あり | あり | あり | 新宿区、120 Oak Street |
| `address.district` | なし | なし | あり | 朝阳区 |
| `address.town`, `address.houseNumber` | あり | なし | あり | 市谷加賀町、1-2-3 |
| `address.regionKana`, `address.cityKana`, `address.townKana` | あり | なし | なし | トウキョウト、シンジュクク、イチガヤカガチョウ |
| `address.building` | あり | あり | あり | 青空マンション 302号室、Apt 302 |
| `address.latitude`, `address.longitude` | あり | あり | あり | 35.7006、139.7350 |
| `address.countryCode` | あり | あり | あり | JP、US、CN |
| `company.name` | あり | あり | あり | 株式会社青空商事 |
| `company.nameKana`（法人格は含まない） | あり | なし | なし | アオゾラショウジ |
| `company.industry`, `company.industryCode` | あり | あり | あり | 卸売業、小売業とI、Constructionと23 |
| `product.name`, `product.category`, `product.price` | あり | あり | あり | ステンレスボウル、キッチン用品、1180 |
| `product.janCode` | あり | なし | なし | 20で始まる13桁 |
| `product.upcCode` | なし | あり | なし | 4で始まる12桁 |
| `product.eanCode` | なし | なし | あり | 21で始まる13桁 |
| `bank.name`, `bank.accountType`, `bank.accountNumber`, `bank.accountHolder` | あり | あり | あり | みずほ銀行、普通、0123456、サトウ ハナコ |
| `bank.code`, `bank.nameKana`, `bank.branchCode`, `bank.branchName`, `bank.branchNameKana` | あり | なし | なし | 0001、ミズホ、004、丸の内中央支店、マルノウチチユウオウ |
| `bank.routingNumber` | なし | あり | なし | 99で始まる9桁 |
| `payment.cardNumber`, `payment.cardBrand` | あり | あり | あり | 4111111111111111、VISA |
| `payment.maskedCardNumber`, `payment.cardLast4` | あり | あり | あり | ************1111、1111 |
| `payment.cardHolder`, `payment.cardExpiry` | あり | あり | あり | HANAKO SATO、12/29 |
| `payment.syntheticCardNumber`（一意） | あり | あり | あり | 9999で始まる16桁 |

1回の実行で行ごとに異なる値になるのは、「一意」と書いたジェネレーターだけです。一意キーの
あるカラムにはこれらを使ってください。未知の名前は、データを書き込む前にエラーになり、
使える名前が表示されます。

## データは実在するか {#is-the-data-real}

- メールアドレスは、予約済みドメインの `example.com`、`example.net`、`example.org` を
  使います。
- 日本の電話番号は、市内局番以降が0で始まります。番号計画ではこの番号は割り当てられません。
  米国の番号は、架空の用途のための範囲である555-0100から555-0199を使います。
  中国の固定電話は市内番号が0で始まり、携帯電話は事業者に割り当てられていない154で始まります。
- `payment.cardNumber` は、決済サービスがテスト用に公開している少数の番号から選びます。
  `payment.syntheticCardNumber` はチェックディジットの検査には通りますが、どのカードブランドにも
  属さないため、ブランドの検査では拒否されます。
- `payment.maskedCardNumber` と `payment.cardLast4` は、`payment.cardNumber` に対応します。有効期限は
  `baseTime` の1か月後から5年後までです。指定がなければ、今日を基準にします。カード業界の基準
  （PCI DSS）が承認後の保存を禁じているため、セキュリティコードはありません。
- 銀行は実在のものです。`ja-JP` では支店とコードも実在のもので、カナは振込データの表記です。口座番号と
  名義は無作為に作るため、口座番号が偶然実在することはあります。**生成した銀行のデータを、実際の決済
  システムに送らないでください。** `en-US` のルーティング番号と、9999で始まる
  `zh-CN` の口座番号は、どの銀行のものでもありません。
- URLには予約済みのドメイン、IPアドレスには文書用のネットワークを使います。
- 緯度と経度は、`ja-JP` では町域の中心（分からない場合は市区町村の中心）、`en-US` では郵便番号の区域の
  中心、`zh-CN` では区・県の中心です。建物の位置ではありません。
- 同じ商品の価格とコードは、常に同じです。コードには社内用の番号帯を使うため、市販の商品とは重なりません。
- 役職は年齢に合います。たとえば、42歳未満の部長はいません。
- 年齢は `baseTime` の日（指定がなければ今日）の時点のもので、生年月日と一致します。同じ日付を再現する
  には、`baseTime` と `randomSeed` の両方を指定します。
- 氏名は一般的な姓と名、会社名は一般的な単語のランダムな組み合わせです。実在の人物や会社と
  偶然一致することがあります。
- 郵便番号、都道府県・州、市区町村は実在し、互いに対応します。番地はランダムなので、住所が
  実在することがあります。生成した住所に郵便物を送らないでください。

業種は、`ja-JP` が日本標準産業分類（令和5年7月告示）の大分類、`en-US` がNAICS 2022のセクター、
`zh-CN` がGB/T 4754-2017の門類です。公務は含みません。会社名は業種に合います。たとえば、株式会社青空建設は建設業です。正式名称は最長で
72文字あるため、短いカラムには `company.industryCode` を使ってください。

どのロケールにも、1000件の名（男女各500件）があります。姓は `ja-JP` と `en-US` が1000件、`zh-CN` が
280件で、王や李のような多い姓ほどよく出ます。場所は、`ja-JP` が
47都道府県すべての約11万6千件、`en-US` が50州とワシントンD.C.の約2万3千件です。電話番号の市外局番は
市区町村に対応します。米国の一部の小さな市では、番号が分かっている最も近い市のものを使います。
`zh-CN` は中国本土の31の省級地域すべての約3万6千の鎮や街道で、郵便番号は区・県のものです。香港、
マカオ、台湾は郵便と電話の制度が異なるため、含みません。ほとんどの項目は同じ確率で選ばれるため、人口の統計的な標本ではありません。
`O'Brien` のように、実際のデータと同じくアポストロフィを含む姓もあります。データの出典は
[モジュールのREADME](../../sqlapp-testdata/README.md#data-sources)にあります。

## 値の再現 {#repeatable-values}

`randomSeed` を指定すると、同じ設定から同じ値が得られます。他のカラムを追加・削除しても
値は変わりません。`sqlapp-testdata` の新しいバージョンで氏名や住所の一覧が変わると、値も
変わります。

## 言語・地域・独自データの追加 {#add-a-language-a-region-or-your-own-data}

`sqlapp-command` の `dev.sqlapp.data.db.command.generator.testdata.TestDataProvider` を
実装し、JARの
`META-INF/services/dev.sqlapp.data.db.command.generator.testdata.TestDataProvider`
ファイルにクラス名を書きます。

```java
public class EmployeeDataProvider implements TestDataProvider {
    @Override
    public Locale getLocale() {
        return Locale.ROOT; // for every locale
    }

    @Override
    public Set<String> getGeneratorNames() {
        return Set.of("employee.code");
    }

    @Override
    public TestDataRow createRow(TestDataContext context) {
        return name -> "E" + (100000 + context.uniqueNumber("employee", 900000));
    }
}
```

`randomSeed` が効くように、乱数は `context.random("part")` から取得してください。同じ
ロケールの2つのプロバイダーが、同じジェネレーター名を提供することはできません。テンプレートで
ジェネレーターを提案するには `inferGenerator` を、`filter` に対応するには `getFilterNames` と
`filter` を実装します。
