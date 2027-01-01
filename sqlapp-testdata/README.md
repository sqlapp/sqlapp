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

- Postal codes, prefectures, cities and towns in `ja-JP/addresses.tsv` come from the [postal code data of Japan Post](https://www.post.japanpost.jp/zipcode/dl/utf-readme.html),
  downloaded on 2027-01-02. Japan Post claims no copyright on this data and allows
  free distribution. Entries that are not a single plain town name, such as those with
  house number ranges, are left out.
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
- The Japanese names and all other lists were written for this module.
