# 索引の利用状況レポート {#index-usage-report}

`reportIndexUsage` は、稼働中のデータベースの索引定義と利用カウンターを読み、不要かもしれない索引を
一覧にします。何も変更せず、索引を削除する文も出力しません。候補があってもビルドは失敗しません。

| 種類 | 意味 | 確かさ |
|---|---|---|
| `DUPLICATE` | 同じ定義の索引がほかにある | カタログから確定 |
| `REDUNDANT` | 同じキーで始まり、同じ列以上を格納する索引がほかにある。例: `(a, b)` があるときの `(a)` | 手がかり。短い索引の方が小さく、速いことがある |
| `UNUSED` | 観測期間中に読み取りが 1 回も数えられていない | 手がかり。[カウンターから分からないこと](#what-the-counters-do-not-show)を参照 |

対応するデータベース:

- **PostgreSQL 10 以降。** Aurora、AlloyDB、EDB、YugabyteDB など、PostgreSQL を基にした
  製品には対応していません。
- **CockroachDB 24.3 以降。** v24.3.39 と v25.4.24 で試験済みです。索引定義とノード単位の読み取り
  カウンターを `crdb_internal.table_indexes`、`pg_catalog.pg_attribute`、`pg_catalog.pg_index`、
  `crdb_internal.index_usage_statistics` から読み取ります。
  キー列は索引内の順序と昇順・降順を保持し、STORING 列は別に報告します。
  索引ごとの書き込み回数、バイト単位のサイズ、カウンターのリセット時刻は公開されていないため不明のままです。
- **SQL Server 2016 以降と Azure SQL。** SQL Server 2017 と 2022 で試験済みです。SQL Server 2016 と
  Azure SQL では試験していません。
- **MySQL 5.7 以降。** MySQL 5.7、8.0、8.4、9 で試験済みです。Aurora MySQL、OceanBase には
  対応していません。
- **MariaDB 10.5 以降。** MariaDB 10.5、11.4、11.8 で試験済みです。パフォーマンススキーマは既定で無効です。
  無効のままでは、重複と冗長な索引だけを報告します。読み取りを数えるには、`performance_schema=ON` で
  サーバーを起動してください。
- **TiDB 7.5 以降(7.x と 8.x)。** v7.5.6 と v8.5.4 で試験済みです。TiDB 7.5 では重複と冗長な索引だけを
  報告します。TiDB 8.0 以降では、`information_schema.CLUSTER_TIDB_INDEX_USAGE` からクラスタ全体の
  読み取り回数と最終アクセス時刻を取得します。索引ごとのサイズと書き込み回数は取得できないため不明のままです。
- **Oracle Database 12.2 以降。** 18c XE と 23ai Free で試験済みです。サーバーの既定では実行の一部だけを標本として
  記録するため、どの索引も未使用とはしません。[カウンターから分からないこと](#what-the-counters-do-not-show)を
  参照してください。12.1 は試験しておらず、報告できるのは冗長な索引だけです。Diagnostics Pack が必要な
  ビューは読みません。

それ以外のデータベースではタスクが失敗します。設計は
[索引の利用状況レポートの仕様](../development/index-usage-report-design.md)にあります。
無効(invalid / disabled / unusable)な索引と不可視(invisible / ignored)の索引は分析しません。[データベースの健全性検査](database-health.md)を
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
| `schemas` | 全ユーザースキーマ | スキーマ名または `*` を使うパターン。MySQL と MariaDB ではデータベース名で、既定はサーバーの全データベース |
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
- `Writes` は、SQL Server では索引の変更回数です。PostgreSQL、MySQL、MariaDB ではテーブルの変更回数を示すため、
  列名は `Table changes` になります。
- 主キー、一意索引、制約の索引、クラスター化索引、レプリカ識別に使う索引は `UNUSED` になりません。
  `DUPLICATE` にはなり得ます。その場合は、何がその索引を必要としているかを示します。
- MySQL と MariaDB では、外部キーに必要な索引は `UNUSED` になりません。最後の 1 つの削除をサーバーが拒否するからです。
  主キーと同じ列のセカンダリ索引は、`sys.schema_redundant_indexes` と同じく `REDUNDANT` です。小さいため、
  スキャンではその索引の方が速いことがあります。
- `Check first` は、未使用の索引が外部キーを支えている場合や、式を含む場合に注意を示します。

## カウンターから分からないこと {#what-the-counters-do-not-show}

- **期間。** カウンターは、SQL Server のインスタンスや MySQL、MariaDB のサーバーの再起動と、PostgreSQL のクラッシュで
  最初から数え直しになります。対象期間が `minObservationPeriod` に届かない場合や、期間が分からない場合は、どの
  索引も未使用とはしません。読み取りのない索引は、未判定として別に一覧にします。
- **まれな処理。** 30 日の期間では、年に 1 回の処理は見えません。そのような処理がある場合は期間を長く
  してください。
- **ほかのサーバー。** レプリカやスタンバイでの読み取りは、そのサーバーでだけ数えられます。それぞれで
  レポートを実行してください。
- **Oracle Database の標本。** 既定(`V$INDEX_USAGE_INFO` の `INDEX_STATS_COLLECTION_TYPE` が 1)では、使われている
  索引でも記録が残らないことがあります。試験では 103 回の実行がまったく記録されませんでした。その場合、読み取りの
  ない索引は未判定として一覧にします。未使用とするのは、すべての実行を記録しているときだけです。この設定は
  Oracle の非公開パラメーターなので、変更する前に Oracle サポートへ確認してください。
- **新しい索引。** 索引の作成日時を記録するのは Oracle Database だけで、新しい索引は判断しません。SQL Server、MySQL、MariaDB では、テーブルの作成から
  期間が経っていない索引は判断しません。MySQL と MariaDB では `CREATE INDEX` などの変更でテーブル全体のカウンターが
  消え、作成日時も新しくなるため、そのテーブルの索引はすべて判断しない状態に戻ります。
- **MySQL と MariaDB で消えたカウンター。** `RENAME TABLE`、パフォーマンススキーマの切り詰め、稼働中の有効化は、痕跡を
  残しません。また MySQL 5.7 と MariaDB は、行が見つからない検索を数えません。
- **MySQL と MariaDB の `FULLTEXT`、`VECTOR` 索引。** 検索が数えられないため、未使用とはしません。
- **ヒント。** クエリのヒントで名前を指定された索引は、読み取りがなくても必要です。

## 権限 {#privileges}

- **PostgreSQL:** データベースに接続できれば、ほかの権限は不要です。
- **SQL Server:** データベースに対する `VIEW DEFINITION`。ない場合は索引が欠けることがあり、レポートに
  その旨を書きます。カウンターには `VIEW SERVER STATE`(SQL Server 2022 以降は
  `VIEW SERVER PERFORMANCE STATE`)が必要です。なくても、重複と冗長な索引は報告します。
- **Oracle Database:** ロール `SELECT_CATALOG_ROLE` または `SELECT ANY DICTIONARY`。ない場合は、ユーザーが
  アクセスできるテーブルの冗長な索引だけをサイズなしで報告し、レポートにその旨を書きます。
- **MySQL と MariaDB:** 調べるデータベースに対する `SELECT`。`*.*` に対する `SELECT` がない場合は、索引が欠けることがあると
  レポートに書きます。ロールから得た権限は認識しません。カウンターには `performance_schema.*` に対する `SELECT`、
  サイズには `mysql.innodb_index_stats` に対する `SELECT` が必要です。なくても、残りは報告します。
- **TiDB:** 調べるデータベースに対する `SELECT`。`*.*` に対する `SELECT` がない場合は、索引が欠けることがあると
  レポートに書きます。TiDB 8.0 以降でカウンターを読むには `information_schema.CLUSTER_TIDB_INDEX_USAGE`
  (およびクラスタノード起動時刻用の `information_schema.CLUSTER_INFO`)の参照権限が必要です。なくても、
  重複と冗長な索引は報告します。
