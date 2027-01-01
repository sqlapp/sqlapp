# Names, addresses and other realistic test data

[Data processing](README.md) · [Test-data generation](test-data-generation.md) · [YAML and MVEL reference](generator-reference.md)

The optional `sqlapp-testdata` JAR adds generators for names, email addresses,
phone numbers, postal addresses, companies and payment cards for Japan (`ja-JP`), the
United States (`en-US`) and mainland China (`zh-CN`). Add the JAR, choose
the language and region, and name a generator in a column rule. Without the JAR
the data generator works as before.

## Quick start

Add `sqlapp-testdata` next to the dialect and the JDBC driver:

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

The templates then suggest generators for columns whose names are clear, such as
`EMAIL`, `ZIP_CODE` or `氏名`. Review them like the rest of the template, or write
them yourself:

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

Use `runtimeClasspath.from(configurations.sqlappRuntime)` in the tasks that
generate the data too. Generators work for database INSERT, preview, CSV, TSV,
JSONL and Tree JSONL output, and in YAML, JSON, TOML and Excel configurations.

## Related values in one row

All generators of a row describe the same person, address, company and card. The
reading belongs to the name, and the postal code to the prefecture and city.

For a second address or person in the same row, add a group name after `@`.
Columns with the same group belong together:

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

`formatExpression` and `nullRate` also apply to generated values. For example,
`_value.replace(' ', '')` removes the space between family and given name.
A `lookupGroup` takes precedence over `generator`, and `generator` over `values`
and `nextValue`.

## Locale

The locale is the first of these that is set:

1. `locale` in the configuration of the table
2. `dataLocale` of the command or Gradle task
3. the JVM default locale, if there is data for its language

Set one of the first two when the result must not depend on the computer. `ja`
selects `ja-JP`, but `en-GB` is an error rather than United States data.

## Use only some of the data

`filter` restricts the data, for example to the addresses of some regions. The keys
are generator names, and the values are those to use:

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

The filter selects whole addresses, so the city, the postal code and the area code
still belong to the region.

- An entry must match one value of every key.
- `*` stands for any text: `横浜市*` selects all wards of Yokohama, and `10*` the postal
  codes that start with 10.
- You can filter by `address.postalCode`, `address.regionCode`, `address.region`,
  `address.city`, `address.town` (not `en-US`), `address.district` (`zh-CN` only), `person.lastName`, `person.firstName`,
  `person.gender`, `company.industry`, `company.industryCode`, `product.category`,
  `product.name`, `bank.name`, `payment.cardBrand` and, for `ja-JP`, `bank.code`,
  `bank.branchCode` and `bank.branchName`.
- `person.age` takes ages and ranges, such as `person.age: 20-39`. Without it, people are
  18 to 79 years old.
- A key such as `address.region@shipping` applies only to that group. There it replaces
  the condition of `address.region`.

To use one filter for all tables, set `dataFilter` on the command or Gradle task:

```groovy
tasks.named('generateData') {
    dataFilter = ['address.city': ['横浜市*', '川崎市*']]
}
```

A `filter` in the configuration of a table replaces `dataFilter` as a whole, and
`filter: {}` turns it off for the table. In Excel, write
`address.region=東京都,神奈川県; person.gender=FEMALE` in the data filter cell of the
Table sheet. A comma separates values there, so use the code or `*` for a name that
contains one: `company.industryCode=11` or `company.industry=Agriculture*`.

A value without data, an unknown key or a combination without data fails before any
data is written. The message names similar or available values.

## Generators

| Generator | `ja-JP` | `en-US` | `zh-CN` | Example |
|---|---|---|---|---|
| `person.fullName` | Yes | Yes | Yes | 佐藤 花子, Mary Smith, 王志强 |
| `person.lastName`, `person.firstName` | Yes | Yes | Yes | 佐藤, Mary |
| `person.fullNameKana`, `person.lastNameKana`, `person.firstNameKana` | Yes | No | No | サトウ ハナコ |
| `person.fullNameRoman` | Yes | No | Yes | Hanako Sato |
| `person.gender` | Yes | Yes | Yes | MALE, FEMALE |
| `person.birthDate`, `person.age` | Yes | Yes | Yes | 1985-04-12, 41 |
| `person.jobTitle`, `company.department` | Yes | Yes | Yes | 課長, 営業部 |
| `internet.email` (unique) | Yes | Yes | Yes | hanako.sato.0k3f9z@example.com |
| `internet.userName` (unique) | Yes | Yes | Yes | hanako.sato.0k3f9z |
| `internet.url`, `internet.ipAddress` | Yes | Yes | Yes | https://www.example.com/20483751, 192.0.2.10 |
| `phone.number`, `phone.digits` | Yes | Yes | Yes | 03-0123-4567, 212-555-0123 |
| `phone.mobile`, `phone.mobileDigits` | Yes | No | Yes | 090-0123-4567, 15401234567 |
| `address.postalCode` | Yes | Yes | Yes | 162-0062, 10001 |
| `address.postalCodeDigits` | Yes | No | No | 1620062 |
| `address.region`, `address.regionCode` | Yes | Yes | Yes | 東京都 and 13, New York and NY |
| `address.city`, `address.street`, `address.full` | Yes | Yes | Yes | 新宿区, 120 Oak Street |
| `address.district` | No | No | Yes | 朝阳区 |
| `address.town`, `address.houseNumber` | Yes | No | Yes | 市谷加賀町, 1-2-3 |
| `address.regionKana`, `address.cityKana`, `address.townKana` | Yes | No | No | トウキョウト, シンジュクク, イチガヤカガチョウ |
| `address.building` | Yes | Yes | Yes | 青空マンション 302号室, Apt 302 |
| `address.latitude`, `address.longitude` | Yes | Yes | Yes | 35.7006, 139.7350 |
| `address.countryCode` | Yes | Yes | Yes | JP, US, CN |
| `company.name` | Yes | Yes | Yes | 株式会社青空商事 |
| `company.nameKana` (without the legal form) | Yes | No | No | アオゾラショウジ |
| `company.industry`, `company.industryCode` | Yes | Yes | Yes | 卸売業、小売業 and I, Construction and 23 |
| `product.name`, `product.category`, `product.price` | Yes | Yes | Yes | ステンレスボウル, キッチン用品, 1180 |
| `product.janCode` | Yes | No | No | 13 digits starting with 20 |
| `product.upcCode` | No | Yes | No | 12 digits starting with 4 |
| `product.eanCode` | No | No | Yes | 13 digits starting with 21 |
| `bank.name`, `bank.accountType`, `bank.accountNumber`, `bank.accountHolder` | Yes | Yes | Yes | みずほ銀行, 普通, 0123456, サトウ ハナコ |
| `bank.code`, `bank.nameKana`, `bank.branchCode`, `bank.branchName`, `bank.branchNameKana` | Yes | No | No | 0001, ミズホ, 004, 丸の内中央支店, マルノウチチユウオウ |
| `bank.routingNumber` | No | Yes | No | 9 digits starting with 99 |
| `payment.cardNumber`, `payment.cardBrand` | Yes | Yes | Yes | 4111111111111111, VISA |
| `payment.maskedCardNumber`, `payment.cardLast4` | Yes | Yes | Yes | ************1111, 1111 |
| `payment.cardHolder`, `payment.cardExpiry` | Yes | Yes | Yes | HANAKO SATO, 12/29 |
| `payment.syntheticCardNumber` (unique) | Yes | Yes | Yes | 16 digits starting with 9999 |

Only the generators marked unique give a different value for every row of a run.
Use them for columns with a unique key. An unknown name fails before any data is
written and lists the available names.

## Is the data real?

- Email addresses use the reserved domains `example.com`, `example.net` and
  `example.org`.
- Japanese phone numbers have a local number that starts with 0, which the
  numbering plan does not assign. United States numbers use 555-0100 to 555-0199,
  the range for fictional use. Chinese landline numbers have a local number that starts
  with 0, and mobile numbers the prefix 154, which is not assigned to an operator.
- `payment.cardNumber` picks one of a few numbers that payment services publish for
  tests. `payment.syntheticCardNumber` passes the check digit test but belongs to no
  card brand, so a brand check rejects it.
- `payment.maskedCardNumber` and `payment.cardLast4` belong to `payment.cardNumber`. The
  expiry is one month to five years after `baseTime`, or after today without it. There is
  no security code, because the card industry rules (PCI DSS) forbid storing it after
  authorization.
- Banks are real. For `ja-JP` the branches and codes are real too, and the kana is
  written as in bank transfer files. The account number and its holder are random, so an
  account number can exist by coincidence. **Never send generated bank data to a real
  payment system.** The routing number for `en-US` and the account
  number for `zh-CN`, which starts with 9999, belong to no bank.
- URLs use the reserved domains, and IP addresses the networks for documentation.
- Coordinates are the centre of the town for `ja-JP`, or of the city where the town is
  unknown, of the ZIP code area for `en-US`, and of the district for `zh-CN`. They do not point to the house.
- A product always has the same price and code. The codes use the range for internal use
  in a company, so they belong to no product on sale.
- Job titles suit the age: nobody is a 部長 before 42.
- An age is the one on the day of `baseTime`, or today without it, and the birth date
  matches it. Set `baseTime` with `randomSeed` to repeat the same dates.
- Names are random combinations of common names, and companies of common words.
  They can match a real person or company by coincidence.
- Postal code, region and city are real and belong together. The house number is
  random, so an address can exist. Do not send mail to generated addresses.

The industries are the divisions of the Japan Standard Industrial Classification (2023)
for `ja-JP`, the sectors of NAICS 2022 for `en-US` and the sections of GB/T 4754-2017 for
`zh-CN`, without public administration.
The company name suits the industry: 株式会社青空建設 is in 建設業. Official names have up
to 72 characters; use `company.industryCode` for a short column.

Each locale has 1,000 given names (500 male, 500 female). `ja-JP` and `en-US` have 1,000
family names. `zh-CN` has 280, and common ones such as 王 and 李 occur more often.
`ja-JP` has about 116,000 places in all 47 prefectures, and `en-US` about 23,000 in all
50 states and Washington, D.C. The area code of a phone number belongs to the city. For
some smaller cities in the United States it is the one of the nearest known city. `zh-CN` has about 36,000 towns
and subdistricts in all 31 provincial regions of mainland China, with the postal code of
the district. Hong Kong, Macao and Taiwan use other postal and telephone systems and are
not included. Most entries are equally likely, so the data is not a statistical sample of a population.
Family names such as `O'Brien` contain an apostrophe, as real data does. The
[module README](../../sqlapp-testdata/README.md#data-sources) lists the data sources.

## Repeatable values

With `randomSeed` the same configuration gives the same values. Adding or removing
another column does not change them. A new version of `sqlapp-testdata` can contain
other names and addresses and then gives other values.

## Add a language, a region or your own data

Implement `dev.sqlapp.data.db.command.generator.testdata.TestDataProvider` from
`sqlapp-command`, and name the class in the file
`META-INF/services/dev.sqlapp.data.db.command.generator.testdata.TestDataProvider`
of your JAR:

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

Take random values from `context.random("part")` so that `randomSeed` works. Two
providers for the same locale must not supply the same generator name. Implement
`inferGenerator` to suggest generators in templates, and `getFilterNames` and `filter` to
support `filter`.
