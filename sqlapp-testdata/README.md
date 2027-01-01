# sqlapp-testdata

Optional test data for the sqlapp data generator: names, email addresses, phone
numbers, postal addresses, companies and payment card numbers for `ja-JP` and
`en-US`. Put the JAR on the runtime class path and use a `generator` in a column rule:

```yaml
name: CUSTOMERS
locale: ja-JP
dataSourceExpression: iterator(1000)
columns:
  NAME:
    generator: person.fullName
  EMAIL:
    generator: internet.email
```

See [the guide](../docs/data/realistic-test-data.md) for all generators, the locale
rules and how to add your own data.

## Data sources

The files are in `src/main/resources/dev/sqlapp/testdata`.

- Postal codes, prefectures, cities and towns in `ja-JP/addresses.tsv` are an excerpt
  of the [postal code data of Japan Post](https://www.post.japanpost.jp/zipcode/dl/utf-readme.html),
  downloaded on 2027-01-02. Japan Post claims no copyright on this data and allows
  free distribution. The area codes were added by hand.
- All other lists were written for this module.
