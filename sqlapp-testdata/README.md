# sqlapp-testdata

Optional test data for the sqlapp data generator: names, email addresses, phone
numbers, postal addresses, companies and payment card numbers for `ja-JP`,
`en-US` and `zh-CN`. Put the JAR on the runtime class path and use a `generator` in a column rule:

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

- Postal codes, prefectures, cities and towns in `ja-JP/addresses.tsv` come from the [postal code data of Japan Post](https://www.post.japanpost.jp/zipcode/dl/utf-readme.html),
  downloaded on 2027-01-02. Japan Post claims no copyright on this data and allows
  free distribution. Remarks in parentheses were removed, and a town that occurs only with
  remarks is listed once. Floors of buildings, entries that are not a single town and
  names longer than 8 characters are left out.
- The Japanese area codes come from the
  [list of area codes](https://www.soumu.go.jp/main_sosiki/joho_tsusin/top/tel_number/shigai_list.html)
  of the Ministry of Internal Affairs and Communications, as of 2026-03-01 (edited:
  the code of each town was looked up in the list).
- ZIP codes and cities in `en-US/addresses.tsv` come from the
  [2020 ZCTA to place relationship file](https://www.census.gov/geographies/reference-files/time-series/geo/relationship-files.html)
  of the U.S. Census Bureau. The area codes come from the
  [central office code report](https://nanpa.com/reports/co-code-reports/cocodes_assign)
  of NANPA. The area codes of the largest cities and 89 of the places were entered
  by hand. Cities that the report does not name have the area code of the nearest city
  in the same state that it does, by the coordinates of the
  [2020 ZCTA gazetteer](https://www.census.gov/geographies/reference-files/time-series/geo/gazetteer-files.html).
  In a sample of known cities this gave the same code for 81%.
- `en-US/last-names.tsv` holds the 1,000 most frequent surnames of the 2010 census, and
  `en-US/first-names.tsv` the 500 most frequent male and female names of the 1990
  census, both of the [U.S. Census Bureau](https://www.census.gov/topics/population/genealogy/data.html).
- The industries in `company-industries.tsv` are the divisions of the
  [Japan Standard Industrial Classification](https://www.soumu.go.jp/toukei_toukatsu/index/seido/sangyo/R05index.htm)
  (2023) and the sectors of [NAICS 2022](https://www.census.gov/naics/). The words of each
  industry were chosen for this module.
- The coordinates in `ja-JP/addresses.tsv` come from 「大字・町丁目位置参照情報 国土交通省」
  ([location reference information](https://nlftp.mlit.go.jp/isj/), 2024, files
  `01000-18.0b` to `47000-18.0b`), edited for this module: the points of a town were
  averaged, and towns that were not found have the average of the city. The coordinates in
  `en-US/addresses.tsv` come from the 2020 ZCTA gazetteer named above.
- `ja-JP/banks.tsv` comes from [zengin-code/source-data](https://github.com/zengin-code/source-data)
  (MIT License), as of 2026-12-07: banks and credit associations (信用金庫), without foreign
  banks, credit cooperatives, agricultural cooperatives and Japan Post Bank. Words such as
  銀行 and 支店 were added to the names.
- `en-US/banks.tsv` holds the banks with the most offices from the
  [BankFind data](https://api.fdic.gov/banks/docs/) of the FDIC, as of 2027-01-01.
- `zh-CN/addresses.tsv` combines the divisions of
  [modood/Administrative-divisions-of-China](https://github.com/modood/Administrative-divisions-of-China)
  (WTFPL), the postal codes and coordinates of the districts from
  [Wikidata](https://www.wikidata.org/) (CC0), and the area codes of
  [libphonenumber](https://github.com/google/libphonenumber) (Apache License 2.0),
  completed from Wikidata, as of 2027-01-02. Districts without a postal code or
  coordinates, and units that are no town or subdistrict, are left out.
- The industries in `zh-CN/company-industries.tsv` are the sections of
  [GB/T 4754-2017](https://www.stats.gov.cn/). The readings in pinyin come from the
  [Unihan database](https://www.unicode.org/charts/unihan.html), with the usual readings
  for family names.
- The Japanese names and all other lists were written for this module.
