# 統計メンテナンス {#statistics-maintenance}

統計メンテナンスは、古くなったオプティマイザー統計を見つけ、それだけを更新します。メンテナンスの
ポリシーファイルの `statistics` セクションで、ほかの種類のメンテナンスとともに `planMaintenance` と
`applyMaintenance` で実行します。すべての種類に共通するタスク、実行記録、承認済みの計画については、
[パーティションメンテナンス](partition-maintenance.md)を参照してください。複数の種類を適用するときは、
[索引](index-maintenance.md)の後に統計を測って更新します。そのため、索引の再構築で更新されたばかりの
統計を二重に更新することはありません。

対応するデータベースは、SQL Server 2008 R2 SP2、2012 SP1 以降、Azure SQL Database、
Azure SQL Managed Instance、[PostgreSQL 10 以降](#postgresql)、AlloyDB 15 から 17、EDB Postgres
Advanced Server 14 から 17、[Oracle 18c 以降](#oracle)、[Db2 LUW 11.5 以降](#db2)です。PostgreSQL をもとにしたほかの製品を含め、それ以外のデータベースは `UNSUPPORTED` と報告します。設計は
[データベースのメンテナンス](../development/maintenance.md#statistics-maintenance)にあります。

## 最小の例 {#minimal-example}

```yaml
# maintenance.yaml
statistics:
  - id: all-statistics
```

```groovy
tasks.named('planMaintenance') {
    dataSource { url = 'jdbc:sqlserver://localhost;databaseName=app' }
    policyFile = file('maintenance.yaml')
    outputFile = layout.buildDirectory.file('maintenance/plan.json')
}

tasks.named('applyMaintenance') {
    dataSource { url = 'jdbc:sqlserver://localhost;databaseName=app' }
    policyFile = file('maintenance.yaml')
}
```

このポリシーはすべてのユーザーテーブルを対象にします。`allowedOperations` への指定は不要です。
次のどれかに当てはまる統計を更新します。

- 一度も更新されておらず、テーブルに行があるか、行があるかどうかをデータベースが把握していない
- 前回の更新から `minModifications` 行以上が変更され、それが前回の更新時の行数の
  `modificationRatio` 以上である。または、行が置き換えられたことだけが分かり、行数は分からない
- `maxAge` が設定されていて、前回の更新からその期間以上たっている

## ポリシーの設定 {#policy-settings}

| 設定 | 既定値 | 意味 |
|---|---|---|
| `id` | 必須 | ほかのセクションを含め、ポリシーファイル全体で一意です。 |
| `enabled` | `true` | `false` ならポリシーをスキップします。 |
| `tables` | すべてのユーザーテーブル | `table` または `schema.table`。スキーマのない名前は 1 つのテーブルに解決できる必要があります。1 つのテーブルが属せる統計ポリシーは 1 つだけです。 |
| `excludeTables` | なし | 除く名前。`*` をワイルドカードに使えます: `dbo.staging_*`、`*_archive`。何にも一致しないパターンは警告になります。 |
| `minModifications` | `1000` | 変更された行がこれより少なければ更新しません。1 以上です。 |
| `modificationRatio` | `0.10` | 変更が必要な行の割合。`0` から `1` で、`0.10` は 10% です。大きなテーブルでは、より小さい値が必要なことがあります。 |
| `maxAge` | 使わない | 変更がなくても、この期間がたった統計を更新します。例: `P7D`。週次で実行するときは、`P6DT12H` のように少し短くします。 |
| `sample` | `DEFAULT` | `DEFAULT`: オプションを付けず、保存されたサンプル率を含めてサーバーに任せます。`FULLSCAN`: すべての行。`RESAMPLE`: 前回の更新の率。`1` から `100` の整数: そのパーセント。 |
| `statementTimeout` | `PT1H` | 1 つの文の最長時間。`PT1S` から `P1D`。 |

どのエラーも `statistics[0].maxAge` のようにその場所を示し、ファイル全体を拒否します。

以下の除外、権限、実行する文は SQL Server のものです。ほかは [PostgreSQL](#postgresql)、[Oracle](#oracle)、[Db2](#db2) を参照してください。

自動更新を止めてある統計は、止めたままにします。`NORECOMPUTE` の統計は `NORECOMPUTE` を付けて
更新します。付けないと、SQL Server は自動更新を再び有効にします。

次の統計はメンテナンスせず、それぞれ理由を付けて `EXCLUDED` と報告します。

- サーバーが更新できない列ストア索引の統計と、無効化された索引、仮想の索引の統計
- 外部テーブル、メモリ最適化テーブル、クラスター化索引が無効化されたテーブルのすべての統計
- 増分統計と、読み取り可能なセカンダリの一時統計

存在しない統計は作りません。フィルターに一致する行がないフィルター選択された統計は、更新しても
データがないままなので、実行のたびに更新します。

## 権限 {#permissions}

計画には統計の列に対する `SELECT`、適用にはテーブルに対する `ALTER` が必要です。SQL Server は、
ユーザーが読めない統計についてエラーを出さず、何も返しません。sqlapp はそれを `NOT_MEASURED` と、
計画を `VALIDATION_FAILED` と報告します。

## 計画 {#planning}

`planMaintenance` は計画の `statistics` セクションを書きます。ポリシーごとに状態、テーブル、問題を、
統計オブジェクトごとに行数、変更数、前回の更新、操作(`NONE`、`UPDATE`、`EXCLUDED`、`INVALID`)、
判定した規則を書きます。1 つの文で最大 1000 テーブルの統計を読みます。

ポリシーが `UNSUPPORTED` または `VALIDATION_FAILED` のとき、タスクは計画を書いた後に失敗します。
`failOnProblems = false` なら失敗しません。

## 適用 {#applying}

`applyMaintenance` はすべてのテーブルの統計を測ります。次に、更新する統計があるテーブルごとに
次を行います。

1. ほかの種類のメンテナンスと共有する、テーブルの実行ロックを取ります。
2. `ALTER` 権限を確かめ、テーブルを測り直して判定し直します。
3. `approvedPlanFile` があれば、計画にない更新を除きます。
4. 開始を記録し、統計オブジェクトごとに 1 つの `UPDATE STATISTICS` を、ポリシーの
   `statementTimeout` で実行します。

更新する統計がないテーブルはロックしません。`maxDuration` を過ぎた後は更新を始めません。
`UPDATE STATISTICS` を実行すると、そのテーブルの問い合わせは再コンパイルされます。

| 状態 | タスクを失敗にするか | 意味 |
|---|---|---|
| `APPLIED` | いいえ | 統計を更新しました。 |
| `NO_CHANGE` | いいえ | 統計は古くなっていません。 |
| `EXCLUDED` | いいえ | メンテナンスしない統計です。理由を参照してください。 |
| `NOT_APPROVED` | いいえ | ポリシーまたは更新が承認済みの計画にないか、承認の後に `sample` が変わりました。 |
| `DEFERRED_CONCURRENT` | いいえ | ほかの実行がテーブルのロックを持っています。 |
| `DEFERRED_BUDGET` | いいえ | `maxDuration` を使い切りました。 |
| `UNSUPPORTED` | いいえ | データベースまたはそのバージョンが、統計メンテナンスに対応していません。 |
| `VALIDATION_FAILED` | はい | ポリシーにエラーがあるか、統計を読めません。 |
| `NOT_APPLIED` | はい | 確認に失敗しました: 読み取り専用のデータベース、権限、または承認済みの計画とは別のデータベース。 |
| `FAILED` | はい | 文が失敗しました。ほかの統計とテーブルは引き続き実行します。 |

## 実行記録 {#run-records}

統計メンテナンスは、ほかの種類の記録と並べて、適用の実行ディレクトリに書きます。

```text
maintenance/runs/20270101T030000Z-<run id>/
  run.json                      # the run; its statistics section has every result
  statistics-<object id>.json   # one table: STARTED with the decisions, then the results
```

テーブルごとのファイルは、更新する統計があるテーブルにだけあります。

## PostgreSQL {#postgresql}

`ANALYZE` はテーブルのすべての統計をまとめて更新するので、計画の項目は `app.orders` のように
テーブル単位です。手動または autovacuum による前回の `ANALYZE` から変更された行を数えます。
更新の多いテーブルは autovacuum がすでに解析しています。このセクションが役立つのは、autovacuum が
扱わない次のものです。

- **パーティションテーブル。** autovacuum はパーティションを解析しますが、パーティションテーブル自体は
  解析しません。その統計は、複数のパーティションにまたがる問い合わせでプランナーが必要とします。
  PostgreSQL 14 以降では、パーティションと並ぶ独立した項目になります。14 より前のサーバーはいつ解析したかを
  記録しないので `EXCLUDED` とし、パーティションだけをメンテナンスします。
- `autovacuum_enabled = off` のテーブルと、リストアやアップグレードの後で統計がないテーブル。

パーティションテーブルの変更数は推定値です。前回の `ANALYZE` からの行数の変化に、パーティションが
まだ数えている変更を足します。その後に autovacuum が解析したパーティションでの更新や、古い
パーティションが同じ大きさの新しいものに入れ替わったことは分かりません。これらには `maxAge` を
設定してください。

パーティションテーブルの `ANALYZE` は、すべてのパーティションも解析します。同じく古くなっていた
パーティションは、`covered by the statement of ...` というメッセージ付きの `APPLIED` になり、
個別の文は実行しません。

- **`sample`** は `DEFAULT` だけです。`ANALYZE` にはサンプリングのオプションがないので、代わりに
  `default_statistics_target` または `ALTER TABLE ... SET STATISTICS` で統計ターゲットを設定して
  ください。ほかの値は `VALIDATION_FAILED` になります。
- **権限。** 計画はどのユーザーでもできます。適用には、テーブルとそのパーティション、または
  データベースの所有者であることが必要です。PostgreSQL 17 以降では、それらに対する `MAINTAIN` でも
  かまいません。`ANALYZE` は権限がなくても警告を出すだけなので、sqlapp は先に確かめて `NOT_APPLIED` と
  報告します。
- 外部テーブル、マテリアライズドビュー、一時テーブルはメンテナンスしません。
- `pg_stat_reset()` の後やサーバーのクラッシュの後は、PostgreSQL がいつ解析したかを失うので、次の実行で
  行のあるすべてのテーブルを解析します。

AlloyDB と EDB Postgres Advanced Server でも動作は同じです。製品自身のテーブル(AlloyDB のスキーマ
`google_ml` と EDB のスキーマ `sys`)は対象から除きます。

## Oracle {#oracle}

`DBMS_STATS.GATHER_TABLE_STATS` は、テーブル、その列、その索引の統計をまとめて収集します。そのため、
計画の項目は `APP.ORDERS` のようなテーブルか、`APP.ORDERS.P2027` のようなパーティションです。変更数は、
前回の収集から Oracle 自身が数えたものです。古い統計は Oracle の夜間タスクがすでに収集しています。この
セクションが役立つのは、そのタスクを止めているデータベースや、大量のロードの直後のように夜間では遅い場合です。

- **パーティションテーブル。** テーブル全体が古いときは、1 つの文でテーブルとパーティションを収集します。
  同じく古くなっていたパーティションは、`covered by the statement of ...` というメッセージ付きの `APPLIED` に
  なります。パーティションだけが古いときは、そのパーティションだけを収集し、テーブル全体の統計は
  そのまま残します。サブパーティションは独立した項目になりません。
- `METHOD_OPT` や `INCREMENTAL` など、`DBMS_STATS.SET_TABLE_PREFS` の**設定**は、そのまま有効です。
  `GRANULARITY` の設定が `GLOBAL` ならパーティションを、`PARTITION` または `SUBPARTITION` ならテーブル自体を
  `EXCLUDED` にします。
- **`sample`**: `DEFAULT` はテーブルの設定に従います。変更していなければ `AUTO_SAMPLE_SIZE` です。`FULLSCAN` と
  パーセントは `estimate_percent` を指定するので、Oracle は高速な自動の方法を使えません。`RESAMPLE` は
  `VALIDATION_FAILED` になります。
- **対象外**: ロックされた統計と外部テーブル。一時テーブルはメンテナンスしません。
- **計画の権限。** 所有者は自分のテーブルを計画できます。Oracle はほかのユーザーのテーブルの変更数を、
  エラーを出さずに隠します。そのため、それらには `SYS.DBA_TAB_MODIFICATIONS` に対する `SELECT` が必要です。
  たとえば `SELECT_CATALOG_ROLE` で与えられます。権限がなければ `NOT_MEASURED` とし、計画は
  `VALIDATION_FAILED` になります。自分のテーブルだけを選ぶには `tables` を使ってください。
- **適用の権限。** テーブルの所有者であるか、`ANALYZE ANY` が必要です。23ai 以降では、スキーマだけに
  与えたものでもかまいません。
- パーティションの削除や交換は、テーブルの変更として数えられません。これらには `maxAge` を設定してください。

## Db2 {#db2}

`RUNSTATS` はテーブル、そのすべてのデータパーティション、索引の統計をまとめて収集するので、計画の項目は
`APP.ORDERS` のようなテーブルです。変更数は、前回の `RUNSTATS` から Db2 自身が数えたものです
(`MON_GET_TABLE` の `STATS_ROWS_MODIFIED`)。自動の `RUNSTATS` も同じ数を使います。このセクションは、
それを止めているデータベースや、大量のロードの直後のように自動では遅い場合のためのものです。

- **テーブルの読み取り。** データベースを活動化した後、Db2 がテーブルの変更数を示すのは、そのテーブルが
  読まれたか変更されたときだけです。そのため sqlapp は、ほかのテーブルを最小のサンプルへの問い合わせで
  開きます。読むのはデータパーティションごとに数ページです。このようなテーブルごとに短い文を 1 つ実行するので、
  活動化の後の最初の計画は時間がかかります。最後の接続と一緒にデータベースが止まらないように、
  `ACTIVATE DATABASE` で活動化しておいてください。
- **非活動化の後の変更数は概数です。** Db2 は値を保存しますが、5000 が 4748 になるなど、少し小さくなります。
- **置き換えられた行。** `TRUNCATE` や `LOAD ... REPLACE` の後、Db2 に分かるのは行が置き換えられたことだけです。
  このとき、しきい値に関係なく統計を更新します。計画の `modifications` は `null` です。
- **`sample`**: `DEFAULT` は、テーブルに統計プロファイルがあればそれを使い(`USE PROFILE`)、なければ
  `WITH DISTRIBUTION AND SAMPLED DETAILED INDEXES ALL` を使います。Db2 はプロファイルとほかのオプションを
  一緒に受け付けないので、`FULLSCAN` とパーセント(`TABLESAMPLE BERNOULLI`)では常に後者を使います。
  `RESAMPLE` は `VALIDATION_FAILED` になります。
- **対象外**: 外部テーブル。マテリアライズ照会テーブル、統計ビュー、一時テーブルはメンテナンスしません。
- **計画の権限。** 関数 `SYSPROC.MON_GET_TABLE` に対する `EXECUTE` と、開く必要があるテーブルに対する
  `SELECT` が必要です。権限がなければテーブルを `NOT_MEASURED` とし、計画は `VALIDATION_FAILED` になります。
- **適用の権限。** テーブルに対する `CONTROL` か、`SQLADM` などの権限が必要です。Db2 自身が検査するので、
  権限がなければ `FAILED` になります。

## 検証 {#verification}

Db2 は、2027-01-02 にコンテナの Db2 LUW 11.5.8 と 12.1.5 でテストしました。対象は、古い統計、古くない統計、
空のテーブル、データパーティション、多次元クラスタリングのテーブル、列編成テーブル、外部テーブル、
インスタンスの再起動、`TRUNCATE`、統計プロファイル、パーセントの指定、承認済みの計画、権限の不足です。
パーティション化されたデータベース環境、pureScale、HADR ではテストしていません。

Oracle は、2027-01-02 にコンテナの 18c XE と 26ai Free（23.26.4）でテストしました。対象は、古い統計、古くない統計、削除された
統計、ロックされた統計、空のテーブル、オーバーフローのある索引構成表、パーティション、サブパーティション、
ロックされたパーティション、`GRANULARITY` の設定、パーセントの指定、承認済みの計画、権限の不足、
26ai ではスキーマだけに与えた `ANALYZE ANY` です。19c、21c と外部テーブルではテストしていません。

PostgreSQL は、2027-01-01 にコンテナのバージョン 10、13、14、17、18 でテストしました。対象は、古い
テーブル、古くないテーブル、一度も解析されていないテーブル、空のテーブル、2 階層のパーティション
テーブル、承認済みの計画、権限の不足、`MAINTAIN` です。AlloyDB Omni 15.17、16.8、17.9 と
EDB Postgres Advanced Server 14.18、15.13、16.9、17.5 は、2027-01-02 に、アプリケーションのテーブルの
所有者でテストしました。対象は、古いテーブル、古くないテーブル、パーティションテーブルです。
マネージドの Google Cloud AlloyDB ではテストしていません。

SQL Server は、2027-01-01 に、コンテナの SQL Server 2017、2022、2025 でテストしました。対象は、古い統計、古くない
統計、一度も更新されていない統計、`NORECOMPUTE`、列ストア、増分、無効化された索引の統計の除外、
承認済みの計画、実行ロック、権限の不足、1 回の実行での索引の再構築に続く統計の更新です。
次はサーバーで実行していません。2017 より前のバージョンと Azure SQL(バージョンの確認は単体テスト
だけ)、および外部テーブル、メモリ最適化テーブル、一時統計、仮想の索引の除外です。

## Java とコマンドの API {#java-and-command-apis}

`PlanMaintenanceCommand` と `ApplyMaintenanceCommand` が `statistics` セクションを実行します。
詳しい結果は `getStatisticsResults()` と `getStatisticsResult()` が返します。コマンドの下では、
`StatisticsMaintenance.plan` が接続上でポリシーを計画し、`StatisticsPlanner.decide` がデータベースに
アクセスせずに 1 つの測定済みの統計オブジェクトについて判定し、`StatisticsApplier.apply` が適用します。
Dialect は `Dialect.createStatisticsMaintenanceSupport()` を提供します。ポリシーを使わずに SQL Server の
1 つのテーブルの統計を更新するには、
[`SqlType.ANALYZE`](../../sqlapp-core-sqlserver/README.md#table-statistics) を使います。
