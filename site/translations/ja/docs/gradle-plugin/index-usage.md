# 索引の利用状況レポート {#index-usage-report}

`reportIndexUsage` は、稼働中のデータベースの索引定義と利用カウンターを読み、不要かもしれない索引を
一覧にします。何も変更せず、索引を削除する文も出力しません。候補があってもビルドは失敗しません。

| 種類 | 意味 | 確かさ |
|---|---|---|
| `DUPLICATE` | 同じ定義の索引がほかにある | カタログから確定 |
| `REDUNDANT` | 同じキーで始まり、同じ列以上を格納する索引がほかにある。例: `(a, b)` があるときの `(a)` | 手がかり。短い索引の方が小さく、速いことがある |
| `UNUSED` | 観測期間中に読み取りが 1 回も数えられていない | 手がかり。[カウンターから分からないこと](#what-the-counters-do-not-show)を参照 |

対応するデータベース:

- **PostgreSQL 10 以降。** Aurora、AlloyDB、EDB、YugabyteDB、CockroachDB など、PostgreSQL を基にした
  製品には対応していません。
- **SQL Server 2016 以降と Azure SQL。** SQL Server 2017 と 2022 で試験済みです。SQL Server 2016 と
  Azure SQL では試験していません。

それ以外のデータベースではタスクが失敗します。設計は
[索引の利用状況レポートの仕様](../development/index-usage-report-design.md)にあります。
無効(invalid / disabled)な索引は分析しません。[データベースの健全性検査](database-health.md)を
使ってください。

## 最小の例 {#minimal-example}

```groovy
reportIndexUsage {
    dataSource {
        jdbcUrl = providers.environmentVariable('SQLAPP_JDBC_URL')
        username = providers.environmentVariable('SQLAPP_DB_USER')
        password = providers.environmentVariable('SQLAPP_DB_PASSWORD')
    }
    markdownReportFile = layout.buildDirectory.file('reports/index-usage.md')
}
```

必須なのは `dataSource` だけです。コンソールには要約と、大きい順に 20 件の候補を表示します。接続 URL と
ユーザーはレポートに記録しません。

## 設定 {#settings}

| 設定 | 既定値 | 意味 |
|---|---|---|
| `schemas` | 全ユーザースキーマ | スキーマ名または `*` を使うパターン |
| `excludeObjects` | なし | `schema.table` または `schema.table.index` の名前か `*` を使うパターン |
| `minObservationPeriod` | `P30D` | 未使用と判断する前に、カウンターが対象としているべき期間(ISO-8601) |
| `statementTimeout` | `PT60S` | カタログの問い合わせごとのタイムアウト(ISO-8601) |
| `reportFile`, `markdownReportFile` | なし | JSON と Markdown のレポート |

名前は大文字と小文字も含めて完全に一致するものだけを対象にします。除外した索引は報告しませんが、ほかの
索引が冗長である理由にはなります。

## レポートの読み方 {#reading-the-report}

- 候補はサイズの大きい順に並びます。
- `Covered by` は残す索引です。それ自体が重複や冗長の候補になることはありません。また、読み取りのある
  索引を、読み取りのない索引を理由に冗長とすることもありません。
- `Writes` は、SQL Server では索引の変更回数です。PostgreSQL はテーブル単位でしか数えないため、列名は
  `Table changes` になります。
- 主キー、一意索引、制約の索引、クラスター化索引、レプリカ識別に使う索引は `UNUSED` になりません。
  `DUPLICATE` にはなり得ます。その場合は、何がその索引を必要としているかを示します。
- `Check first` は、未使用の索引が外部キーを支えている場合や、式を含む場合に注意を示します。

## カウンターから分からないこと {#what-the-counters-do-not-show}

- **期間。** カウンターは、SQL Server ではインスタンスの再起動で、PostgreSQL ではクラッシュで最初から
  数え直しになります。対象期間が `minObservationPeriod` に届かない場合や、期間が分からない場合は、どの
  索引も未使用とはしません。読み取りのない索引は、観測期間が足りないものとして別に一覧にします。
- **まれな処理。** 30 日の期間では、年に 1 回の処理は見えません。そのような処理がある場合は期間を長く
  してください。
- **ほかのサーバー。** レプリカやスタンバイでの読み取りは、そのサーバーでだけ数えられます。それぞれで
  レポートを実行してください。
- **新しい索引。** どちらのデータベースも索引の作成日時を記録しません。SQL Server では、テーブルの作成から
  期間が経っていない索引は判断しません。
- **ヒント。** クエリのヒントで名前を指定された索引は、読み取りがなくても必要です。

## 権限 {#privileges}

- **PostgreSQL:** データベースに接続できれば、ほかの権限は不要です。
- **SQL Server:** データベースに対する `VIEW DEFINITION`。ない場合は索引が欠けることがあり、レポートに
  その旨を書きます。カウンターには `VIEW SERVER STATE`(SQL Server 2022 以降は
  `VIEW SERVER PERFORMANCE STATE`)が必要です。なくても、重複と冗長な索引は報告します。
