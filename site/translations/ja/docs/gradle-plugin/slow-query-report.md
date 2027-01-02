# 遅いクエリのレポート {#slow-query-report}

`reportSlowQueries` は、データベースがすでに集めている文の統計を読み、合計時間、平均時間、論理読み取りの
順に文を並べた JSON と HTML(片方でも可)のレポートを出力します。以前のレポートと比較し、文が遅くなって
いたら失敗させることもできます。

`planMaintenance` や `applyMaintenance` とは別の、読み取り専用のタスクです。ポリシーファイル、承認、ロックは
不要です。サーバー設定の変更、統計のリセット、拡張機能の有効化、`EXPLAIN` の実行は一切行いません。

対応するデータベース:

- **Google BigQuery**(1 つのリージョンの `INFORMATION_SCHEMA.JOBS_BY_PROJECT`。`asia-northeast1` と
  JDBC 1.13.1 で試験済み)。[BigQuery の要件](#bigquery-requirements)を参照してください。
- **ClickHouse 24.8 LTS 以降**。接続ノードのクエリログを区間集計します。[ClickHouse の要件](#clickhouse-requirements)を参照してください。
- **PostgreSQL 10 以降**(`pg_stat_statements`)。Aurora PostgreSQL、YugabyteDB などの
  派生 Dialect では、自動的には有効になりません。
- **AlloyDB 15〜17**(取得元は同じです。AlloyDB Omni 15.17.0、16.8.0、17.9.0 で試験済みで、
  マネージドの Google Cloud AlloyDB では試験していません)。[AlloyDB の要件](#alloydb-requirements)を
  参照してください。
- **EDB Postgres Advanced Server 14〜17**(取得元は同じです。14.18、15.13、16.9、17.5 で試験済みで、
  バージョン 18 は試験していないため有効にしていません)。[EDB の要件](#edb-requirements)を参照してください。
- **CockroachDB 24.3 以降** (`crdb_internal.statement_statistics`、v24.3.39 と v25.4.24 で試験済み)。
  選択中のデータベースについて、時間区間ごとに集計されたクラスター全体の統計を報告します。
  区間の統計が削除されて文が欠落することがあるため、レポートは不完全として扱います。
- **MySQL 5.7 以降**(パフォーマンススキーマの文ダイジェスト)。Aurora MySQL などの
  派生 Dialect では、自動的には有効になりません。
- **MariaDB 10.5 以降**(取得元は同じですが、既定では無効です)。[MariaDB の要件](#mariadb-requirements)を
  参照してください。
- **Oracle Database 12c 以降**(共有プール、`V$SQL` と `V$SQLSTATS`)。Diagnostics Pack や Tuning Pack は不要です。
- **Db2 for Linux, UNIX and Windows 11.5 以降**(パッケージキャッシュ、`MON_GET_PKG_CACHE_STMT`。11.5.8 と
  12.1.5 で試験済み)。Db2 for z/OS と Db2 for i には対応していません。[Db2 の要件](#db2-requirements)を
  参照してください。
- **SAP HANA 2.0**(`M_SQL_PLAN_CACHE`。SAP HANA express 2.00.088 で試験済み)。HANA Cloud は試験していないため、
  有効にしていません。[SAP HANA の要件](#sap-hana-requirements)を参照してください。
- **openGauss 5.0 以降**(`dbe_perf.statement`。5.0.0、6.0.0、7.0.0-RC3 の、すべての互換モードのデータベースで
  試験済み。`B` は 6.0.0 以降)。[openGauss の要件](#opengauss-requirements)を参照してください。
- **H2 2.0 以降**(`INFORMATION_SCHEMA.QUERY_STATISTICS`。既定では無効です。2.0.206、2.2.224、2.5.252 で試験済み)。
  [H2 の要件](#h2-requirements)を参照してください。
- **SQL Server 2016 以降、Azure SQL Database、Azure SQL Managed Instance**(クエリストアのみ)。
  `sys.dm_exec_query_stats` は使いません。

- **SAP ASE**(ステートメントキャッシュ `monCachedStatement`。16.0 SP03 PL02 で試験済み)。
  [SAP ASE の要件](#sap-ase-requirements)を参照してください。
- **Informix**(SQL トレース `sysmaster:syssqltrace`。12.10、14.10、15.0 で試験済み)。
  [Informix の要件](#informix-requirements)を参照してください。
- **Vertica**(Data Collector のリクエスト履歴 `dc_requests_issued` と `dc_requests_completed`。
  25.1 で試験済み)。[Vertica の要件](#vertica-requirements)を参照してください。
- **TiDB 7.5 LTS 以降の 7.x/8.x**（選択中のデータベースの、クラスター全体の文サマリー履歴の完了区間）。[TiDB の要件](#tidb-requirements)を参照してください。

設計仕様は[遅いクエリのレポート](../development/slow-query-report.md)にあります。

## ClickHouse の要件 {#clickhouse-requirements}

ClickHouse 24.8 LTS 以降では、接続ノードの system.query_log から現在のデータベースの初期クエリ完了イベントを取得します。
2027-01-02 に Docker の 24.8.14.39・25.8.33.6 と JDBC 0.9.8 で検証しました。
system.query_log と system.databases の SELECT 権限が必要です。クエリログは事前に有効にしてください。
タスクはログの有効化も強制書き出しも行いません。区間が空の場合は失敗し、ログ設定、フィルター、サンプリング、保存期間、
書き出し遅延を確認するよう案内します。

時間窓は開始を含み終了を含まない区間で、クエリ開始時刻ではなく完了時刻を使います。境界をまたぐクエリは完了した区間に入ります。
処理時間はミリ秒で、処理中に失敗したイベントも数えます。CPU 時間と論理ページ読み取りは不明です。
二重計上を避けるため子クエリは除外します。保存期間、サンプリング、非同期の書き出しで実行が欠け得るため、
レポートは常に不完全と表示します。接続ノードのみの値で、クラスター全体の合計ではありません。

MASKED は、クエリハッシュごとの最新の代表文を取得して SELECT/WITH の文字列・数値と SETTINGS の値をマスクします。
バックスラッシュを使う単一引用符文字列、heredoc、ネイティブのコメント形式に対応し、引用された識別子は保持します。
引用符のない SETTINGS の文字列値も設定値全体として隠します。INSERT のデータ本体、その他の文種別、複数文、
閉じていない引用・コメント、バックスラッシュを含む識別子など不確かな文は NOT_MASKABLE として非表示にします。
未加工の本文はレポートや診断に出力しません。NONE では query 列を取得せず、識別子と数値のみを保持します。
識別子は符号なしの正規化クエリハッシュです。比較にはサーバーとデータベースの UUID を使い、UUID のないデータベースの同一性は証明しません。
ベースラインによる下限は、同一性を確認できる場合のみ適用します。
[モジュールの対応範囲](../../sqlapp-core-clickhouse/README.md#slow-query-reporting)と
[ClickHouse のクエリログ](https://clickhouse.com/docs/reference/system-tables/query_log)を参照してください。

## 最小の例 {#minimal-example}

```groovy
tasks.named('reportSlowQueries') {
    dataSource {
        jdbcUrl = providers.environmentVariable('SQLAPP_JDBC_URL')
        username = providers.environmentVariable('SQLAPP_DB_USER')
        password = providers.environmentVariable('SQLAPP_DB_PASSWORD')
    }
    reportFile = layout.buildDirectory.file('reports/slow-queries.json')
    htmlReportFile = layout.buildDirectory.file('reports/slow-queries.html')
}
```

対象は接続先のデータベースだけです。`reportFile` と `htmlReportFile` の少なくとも一方が必要です。

## タスクのプロパティ {#task-properties}

| プロパティ | CLI オプション | 既定値 | 意味 |
|---|---|---|---|
| `reportFile` | `--report-file` | なし | 出力する JSON レポート |
| `htmlReportFile` | `--html-report-file` | なし | 出力する HTML レポート |
| `limit` | `--limit` | `20` | HTML レポートとコンソールで、順位表ごとに表示する文の数 |
| `window` | `--window` | `PT24H`(区間を持つ統計のみ) | 区間を持つ統計(クエリストア、TiDB、CockroachDB、Informix、Vertica、BigQuery)で、現在からさかのぼる期間(ISO-8601)。累積の統計(PostgreSQL、MySQL、MariaDB、Oracle、Db2、SAP HANA、SAP ASE、openGauss、H2)で設定すると失敗します。 |
| `maxStatements` | `--max-statements` | `5000` | JSON レポートに残す文の最大数。合計時間の大きい順 |
| `statementText` | `--statement-text` | `MASKED` | `MASKED` または `NONE`。リテラルは決して出力しません。 |
| `statementTimeout` | `--statement-timeout` | `PT60S` | カタログの問い合わせごとのタイムアウト(ISO-8601) |
| `schemaFile` | `--schema-file` | なし | 文が使うテーブルを示すための、データベースのスキーマ XML |
| `baselineReportFile` | `--baseline-report-file` | なし | 比較対象にする以前の JSON レポート |
| `regressionRatio` | `--regression-ratio` | `1.5` | 平均時間の比率のしきい値(`current / baseline >= regressionRatio`) |
| `regressionMinExecutions` | `--regression-min-executions` | `10` | ベースラインと現在の両方に必要な最小実行回数 |
| `regressionMinTotalTime` | `--regression-min-total-time` | `PT1S` | 性能低下と判定するために必要な、現在の合計時間の最小値(ISO-8601) |
| `failOnRegression` | `--fail-on-regression` | `false` | 性能低下を検出したとき、レポートの出力後にタスクを失敗させる |

## 文が使うテーブル {#tables-of-the-statements}

`exportSchemaXml` が同じデータベースから出力したファイルを `schemaFile` に指定すると、遅い文が使うテーブルの
大きさと索引を確認できます。

```groovy
tasks.named('reportSlowQueries') {
    dataSource { ... }
    schemaFile = file('schema/catalog.xml')
    htmlReportFile = layout.buildDirectory.file('reports/slow-queries.html')
}
```

- HTML レポートは、文ごとに使うテーブルと行数を示し、順位表の下に各テーブルの主キー、ほかの索引、パーティション
  キーを示します。JSON レポートでは `tables` に同じ内容があります。
- ファイルを読むだけで、データベースへの問い合わせは増えません。そのため以前のファイルも使えます。行数はファイルを
  出力した時点のものです。多くはデータベースの推定値で、データベースに値がなければ示しません。
- `exportSchemaXml` は、レポートより十分前に実行してください。その問い合わせ自体も統計に入り、Oracle ではほかの文を
  共有プールから追い出すことがあります。
- テーブル名は文のテキストから取り出します。システムビューや一時テーブルなど、ファイルにない名前は
  「見つからない」と示します。複数のスキーマに同じ名前のテーブルがあり、どれを使ったかをデータベースが記録して
  いないときは、すべてを示します。
- ビューは、その元のテーブルもあわせて示します。ほかのビューを経由するテーブルも含みます。元のテーブルは、ファイルに
  あるビューの定義から取り出します。暗号化されたビューなど、ファイルに定義がないビューには、その旨を示します。
  マテリアライズドビューは、文がそれ自体の行を読むため、そのまま示します。
- シノニムは、それが指すテーブルを示します。ファイルにないスキーマのテーブルを指すときはその名前を示すので、
  `exportSchemaXml` の `includeSchemas` にスキーマを追加できます。データベースリンクの先や別のサーバーのテーブルは、
  ファイルにはありません。
- データベースが途中で切り詰めたテキストでは、示したもの以外のテーブルも使っていることがあります。

## ベースラインとの比較 {#comparing-against-a-baseline}

`baselineReportFile` を指定すると、データベース製品、統計の取得元、集計方法が同じ以前の JSON レポートと、
今回の結果を比較します。

```groovy
tasks.named('reportSlowQueries') {
    dataSource { ... }
    baselineReportFile = file('reports/before-release.json')
    reportFile = layout.buildDirectory.file('reports/after-release.json')
    htmlReportFile = layout.buildDirectory.file('reports/after-release.html')
    failOnRegression = true
}
```

- 3 つのしきい値のすべてに達した(`>=`)文を `REGRESSION` に分類します。`regressionRatio` には達したものの
  `regressionMinExecutions` または `regressionMinTotalTime` に届かない文は、`BELOW_MINIMUM` として別に一覧にし、
  タスクは失敗させません。まれにしか実行しないバッチのクエリには、`regressionMinExecutions` を小さくして
  ください。
- `failOnRegression` が `true` のときは、証拠が残るように、JSON と HTML のレポートを出力してからタスクを
  失敗させます。
- 累積の統計(PostgreSQL、MySQL、MariaDB、Oracle、Db2、SAP HANA、openGauss、H2)では、ベースラインとの差分を計算します。ただし、リセット(PostgreSQL では
  `stats_reset` またはエントリごとの `stats_since`、MySQL と MariaDB では `FIRST_SEEN`、Oracle では `LAST_LOAD_TIME`、
  Db2 では `INSERT_TIMESTAMP`、SAP HANA では `LAST_PREPARATION_TIMESTAMP`、openGauss ではサーバーの起動)が
  あった場合は、現在の値をそのまま使い、`resetOccurred` を記録します。
- 区間を持つ統計(SQL Server のクエリストア)で同じデータベースを比較するときは、実行を二重に数えないように、
  ベースラインの終了時刻以降に始まる最初の区間から自動的に読み取ります。区間が残っていなければ失敗します。
- `reportFile` と `htmlReportFile` にベースラインのファイルは指定できません。ベースラインを上書きせず、
  データベースを読む前にタスクが失敗します。
- PostgreSQL では、レポート用のロールが、サーバーを識別する `pg_control_system()` を実行できる必要があります。
  既定では許可されています。レポートに識別情報が欠けていて、データベースが異なることをほかの情報からも
  確認できない場合は、累積値を差し引かずに比較することはせず、比較が失敗します。ロールに
  `EXECUTE ON FUNCTION pg_catalog.pg_control_system()` を付与してください。ベースラインに識別情報が欠けている
  場合は、ベースラインも作り直してください。

## 文の識別子 {#statement-identifiers}

JSON と HTML のレポートには、データベースで文を調べるための `identifier` が文ごとにあります。

| データベース | `identifier` |
|---|---|
| PostgreSQL | `queryid` |
| SQL Server | `query_hash` |
| MySQL、MariaDB | `DIGEST` |
| Oracle | `FORCE_MATCHING_SIGNATURE`。シグネチャがゼロのときは `SQL_ID` |
| Db2 | `STMTID`。ゼロのときは 16 進数の `EXECUTABLE_ID` |
| SAP HANA | `STATEMENT_HASH` |
| openGauss | `unique_sql_id` |
| H2 | リテラルを除いたテキストのフィンガープリント |
| SAP ASE | リテラルを除いたテキストのフィンガープリント。テキストを表示できないときは `hashkey:` と `Hashkey` |
| Informix | リテラルを除いたテキストのフィンガープリント |
| Vertica | `digest` |
| BigQuery | `query_info.query_hashes.normalized_literals`。ないときは `job_id` |

Oracle では、表示しているテキストの `SQL_ID` を `sqlId`、文を解析したスキーマを `schema` として示します。SAP HANA の
`schema` は文のカレントスキーマで、すべてのユーザーで同じだった場合に示します。JSON レポートには `textFingerprint` も
あります。これは sqlapp がマスク済みテキストから計算する値で、識別子を比較できないときに文を対応付けるために
使います。

## リテラルのマスクと機密情報 {#literal-masking-and-privacy}

文のテキストは、JSON、HTML、コンソールに出力する前に必ずマスクします。

- 文字列、バイナリ、数値のリテラルは `?` に置き換えます。
- 行コメントとブロックコメントは取り除きます。
- 識別子とパラメーター名は残します。
- 字句の境界が確実でない場合(閉じていない引用符やコメント、PostgreSQL の通常の文字列に含まれる
  バックスラッシュなど)は、テキストを出力せず、`textStatus` を `NOT_MASKABLE` にします。

リテラルをそのまま出力する設定はありません。JDBC URL とユーザー名はレポートに書きません。マスク後の SQL
にもテーブル名と列名は残るため、レポートはスキーマの文書と同じように取り扱ってください。

## PostgreSQL の要件 {#postgresql-requirements}

- `pg_stat_statements` を `shared_preload_libraries` で読み込み、対象のデータベースにインストールしておく必要が
  あります(`CREATE EXTENSION pg_stat_statements`)。拡張機能がどのスキーマにあっても自動的に検出します。
- 読み取る列は、サーバーのバージョンではなく、インストールされている拡張機能のバージョンで決まります。
- `pg_stat_statements`(PostgreSQL 14 以降では `pg_stat_statements_info` も)に対する `SELECT` と、
  `pg_read_all_stats` のメンバーシップを付与してください。`pg_read_all_stats` がない場合、ほかのユーザーの行は
  順位表に混ぜずに `hiddenStatements` へ分け、レポートを不完全と記録します。

## AlloyDB の要件 {#alloydb-requirements}

[PostgreSQL の要件](#postgresql-requirements)がそのまま当てはまります。AlloyDB Omni は、既定では
`pg_stat_statements` を読み込みません。`shared_preload_libraries` の現在の値の末尾に追加して再起動して
ください。値に含まれるほかのライブラリは AlloyDB のものなので、置き換えないでください。

## EDB の要件 {#edb-requirements}

[PostgreSQL の要件](#postgresql-requirements)がそのまま当てはまります。EDB Postgres Advanced Server は、
既定では `pg_stat_statements` を読み込みません。`shared_preload_libraries` の現在の値の末尾に追加して
再起動してください。値に含まれるほかのライブラリは製品のものなので、置き換えないでください。

## MySQL の要件 {#mysql-requirements}

- パフォーマンススキーマが有効で、コンシューマー `global_instrumentation` と `statements_digest` も有効である
  必要があります。いずれも既定で有効です。無効のものがあるとタスクは失敗し、有効にする方法を示しますが、
  実行はしません。
- `performance_schema.*` に対する `SELECT` を付与してください。
- JDBC URL でデータベースを指定してください。文は、参照するテーブルのデータベースではなく、実行時に選択して
  いたデータベースに属します。
- MySQL は、文とデータベースの組ごとに 1 行を、大きさに上限のあるテーブルに保持します
  (`performance_schema_digests_size`)。テーブルがいっぱいになると、新しい文は全データベース分をまとめた 1 行に
  加算されます。その場合、レポートはその回数と時間を不完全の理由として示します。設定値を大きくするか、
  `performance_schema.events_statements_summary_by_digest` をときどき切り詰めてください。
- サーバーの再起動、またはテーブルの切り詰めで、値は最初から数え直しになります。比較では、これを文ごとに
  判別します。
- ストアドプロシージャの中の文は `CALL` 文に含まれ、個別には表示されません。
- クライアントがサーバー側でプリペアした文も一覧に載りません。実行があれば、レポートはサーバー全体での回数と
  時間を不完全の理由として示します。MySQL Connector/J と MariaDB Connector/J は `useServerPrepStmts` を
  設定しない限りクライアント側でプリペアするため、その文は一覧に載ります。
- 失敗した実行も数値に含め、その回数を別に示します。CPU 時間は、コンシューマー `events_statements_cpu` が
  有効なときに表示します。このコンシューマーは 8.0 の新しいリリース以降にあり、既定では無効です。MySQL には
  論理読み取りがないため、その順位表は出力しません。
- 統計はサーバーごとです。レポートの対象は接続先のサーバーだけで、レプリカやグループのほかのメンバーは
  含みません。

## MariaDB の要件 {#mariadb-requirements}

[MySQL の要件](#mysql-requirements)と同じですが、次の点が異なります。

- パフォーマンススキーマは既定で**無効**です。サーバーの設定に `performance_schema=ON` を指定し、サーバーを
  再起動してください。
- 引用符のない名前がキーワードでもある場合は大文字で表示され、一部は同義語になります。たとえばテーブル `user` は
  `SYSTEM_USER` と表示されます。その場合も `schemaFile` でテーブルは見つかります。
- CPU 時間は取得できません。
- サーバーは、ホスト名、ポート、`server_id` で識別します。コンテナーを作り直した場合など、いずれかが変わると、
  比較では別のサーバーのレポートとして扱います。

## Oracle の要件 {#oracle-requirements}

- `SELECT_CATALOG_ROLE`、または `SYS` の `V_$SQL`、`V_$SQLSTATS`、`V_$DATABASE`、`V_$INSTANCE`、`V_$PARAMETER` に
  対する `SELECT` を付与してください。
- プラガブルデータベースに接続してください。そのデータベースの文だけを読みます。`SYS` や `SYSTEM` など、Oracle が
  管理するユーザーが解析した文は除きます。
- レポートの対象は、その時点で共有プールに残っている文です。`V$SQL` にある文に加えて、そこからは消えたものの
  `V$SQLSTATS` に統計が残っている文も含みます。どれだけ長く残るかはデータベースによって異なります。調べたい
  負荷の後、早めにレポートを出力してください。
- `V$SQLSTATS` だけに残っている文のスキーマは `unknown` です。23ai では、サーバーが記録していれば、最後に実行した
  ユーザーを示します。スキーマが不明な文には `SYS` の内部の文が混ざることがあります。除くとアプリケーションの
  遅い文を見落とすため、残しています。
- DDL や新しいオプティマイザー統計により、関係する文の値は最初から数え直しになります。比較ではこれを判別し、
  現在の値をそのまま使います。それ以外の差分は推定と記録します。
- リテラルだけが異なる文は 1 つのエントリにまとめます。ただし、PL/SQL ブロックと `INSERT ... VALUES` には
  Oracle が共通のシグネチャを付けないため、まとめられません。バインド変数を使ってください。
- PL/SQL 内の文の時間は、呼び出し元のブロックの時間にも含まれます。そのため、全体に占める割合は表示しません。
  パラレル実行サーバーの時間は含みますが、`DBMS_SESSION.SLEEP` のようなアイドル待機は含みません。
- 最大時間と失敗した実行の回数は取得できません。
- クラスター(RAC)では接続先のインスタンスだけを読み、レポートを不完全と記録します。

## Db2 の要件 {#db2-requirements}

- 関数 `SYSPROC.MON_GET_PKG_CACHE_STMT` と `SYSPROC.MON_GET_DATABASE` の `EXECUTE`、または権限 `SQLADM` を
  付与してください。**付与は、レポートより十分前に済ませてください。** 試験では、`GRANT` を実行すると
  パッケージキャッシュから動的な文が消え、その値も失われました。
- データベース構成パラメーター `MON_ACT_METRICS` が `NONE` でない必要があります。既定は `BASE` です。メトリックの
  ない実行は値に含まれず、レポートに不完全の理由として示します。メトリックのある文が 1 つもないときは
  タスクが失敗し、`UPDATE DB CFG USING MON_ACT_METRICS BASE` を表示しますが、実行はしません。
- その時点でパッケージキャッシュに残っている文を、全メンバーについて報告します。調べたい負荷の直後に
  実行してください。データベースが非アクティブになると、キャッシュは空になります。`ACTIVATE DATABASE` で
  アクティブにしていない限り、Db2 は最後の接続が終わったときに非アクティブにします。
- リテラルかコメントだけが異なる文は、1 つのエントリになります。
- テーブルに対する DDL と `RUNSTATS` により、そのテーブルを使う文の値は数え直しになります。比較ではこれを検出し、
  現在の値をそのまま使います。それ以外の差分は推定と記録します。
- プロシージャの中の SQL は単独でも一覧に載り、その時間は `CALL` にも含まれます。そのため、合計に対する割合は
  表示しません。
- Db2 は経過時間をミリ秒単位の整数で数えます。そのため、非常に速い文は平均がゼロになることがあり、そのような
  文は比較しません。
- 失敗した実行も含まれ、区別できません。論理読み取りは全バッファープールのページ数で、ページの大きさは
  表スペースによって異なります。

## SAP HANA の要件 {#sap-hana-requirements}

- `CATALOG READ` を付与してください。ないときは自分の文しか見えず、レポートは不完全になります。
- `indexserver.ini` の `sql` セクションの `plan_cache_statistics_enabled` が `true`(既定)である必要があります。
  無効のときはタスクが失敗し、有効にする文を表示しますが、実行はしません。
- テナントデータベースに接続してください。`SYS` と `_SYS_*` のユーザーの文は除きます。
- その時点で SQL プランキャッシュに残っている文を報告します。調べたい負荷の直後に実行してください。
- リテラルが異なる文は、HANA が異なるハッシュを付けるため、別のエントリになります。1 つにまとめるには、
  バインド変数を使ってください。
- テーブルに対する DDL では、値は維持されます。`ALTER SYSTEM CLEAR SQL PLAN CACHE` などでプランが削除されると、
  数え直しになります。その後の準備が 1 回だけであれば、比較で検出します。それ以外の差分は推定と記録します。
- プロシージャの中の SQL は単独でも一覧に載り、その時間は `CALL` にも含まれます。そのため、合計に対する割合は
  表示しません。
- 失敗した実行は数えられず、論理読み取りは取得できません。CPU 時間は、サーバーが記録しているときに表示します。

## openGauss の要件 {#opengauss-requirements}

- ユーザーには `MONADMIN` が必要です(`ALTER USER report_user MONADMIN`)。`SYSADMIN` があっても必要です。
  ないときは、タスクが失敗してその旨を示します。
- **`instr_unique_sql_count` を大きくしてください。** openGauss が保持する文は既定で 100 件だけで、その数に達すると
  新しい文はすべて記録されません。そのときレポートは不完全になります。サーバーで、たとえば
  `gs_guc reload -D /var/lib/opengauss/data -c "instr_unique_sql_count=1000"` を実行して設定します。変更すると、
  統計が空になることがあります。
- `enable_resource_track` が `on`(既定)である必要があります。無効のとき、または `instr_unique_sql_count` が `0` の
  ときはタスクが失敗し、統計を有効にするコマンドを表示しますが、実行はしません。
- openGauss は文のデータベースを記録しないため、**接続したサーバーのすべてのデータベース**を報告します。2 つの
  データベースのテーブルに対する同じクエリは、2 つの文になります。
- リテラルかコメントだけが異なる文は、1 つのエントリになり、全ユーザーの値を合算します。
- サーバーを再起動すると数え直しになり、比較ではこれを検出します。`reset_unique_sql` の実行は検出できないため、
  差分は推定と記録します。
- 関数の中の SQL は、呼び出した文に含まれます。`instr_unique_sql_track_type` が `all` のときは単独でも記録されます。
  `all` のとき、合計に対する割合は表示しません。
- 失敗した実行も含まれ、区別できません。
- openGauss は、長いテキストを `track_activity_query_size`(既定は 1024 バイト)で切り詰めます。
- サーバーに MySQL 互換(`B`)のデータベースがあるときは、二重引用符で囲まれたテキストもマスクし、バックスラッシュか
  `#` を含むテキストは出力しません。その意味を確定できないためです。

## H2 の要件 {#h2-requirements}

- **統計を有効にしてください。** 管理者で `SET QUERY_STATISTICS TRUE` を実行します。データベースを閉じると、H2 は設定も
  統計も失います。有効でないときは、タスクが失敗してこの文を示します。
- アプリケーションの SQL にリテラルがある場合は、**`QUERY_STATISTICS_MAX_ENTRIES` を大きくしてください。** H2 はテキストごとに
  1 つのエントリを持ち、既定では 100 件を超えると古いものを捨てます。100 件以上のとき、レポートは不完全として扱います。
- リテラルだけが異なるテキストは、1 つの文に合計します。`//` コメントがあるなど、マスクできないテキストは、テキストのない
  1 つのエントリにまとめます。
- 統計の読み取りに権限は不要です。データベースのすべてのユーザーが対象です。
- H2 は CPU 時間、読み取り量、期間の開始を記録しません。失敗した実行は数えません。

## SAP ASE の要件 {#sap-ase-requirements}

- 接続先のデータベースの**アドホックな文**を、ステートメントキャッシュから読み取ります。ストアドプロシージャの中の文と、
  DDL のように ASE がキャッシュしない文は含みません。
- 既定では、ASE は統計を集めません。`sa_role` を持つログインで、次を実行してください。

  ```sql
  sp_configure 'enable monitoring', 1
  sp_configure 'enable stmt cache monitoring', 1
  ```

  `statement cache size` は 0 より大きい必要があります。満たしていないときは、これらのコマンドを示して失敗します。
- 接続するログインには `mon_role` が必要です。
- 統計は累積です。文ごとに、いつからキャッシュにあるかを示します。キャッシュから外れた文の統計は失われ、ASE は
  そのことを知らせません。
- リテラルだけが違う文は、`enable literal autoparam` の設定にかかわらず、まとめて集計します。ASE はリテラルを
  `@@@V0_INT` などの名前で表します。
- 時間はミリ秒単位の整数なので、速い文では 0 になることがあります。

## Informix の要件 {#informix-requirements}

- Informix は、**SQL トレース**を有効にするまで文の履歴を残しません。`informix` ユーザーで、データベース
  `sysadmin` に接続して有効にしてください。

  ```sql
  EXECUTE FUNCTION task('set sql tracing on', 20000, 4, 'low', 'global');
  ```

  この例では、サーバー全体の直近 20,000 文を 1 文 4 KB で残し、共有メモリーを 80 MB 使います。トレース中は、
  すべての文に少し時間がかかります。構成に `SQLTRACE` を設定しない限り、サーバーを止めるとトレースも終わります。
  トレースが無効なときは、この手順を示して失敗します。
- 接続先のデータベースで**期間内に完了した**実行を、リテラルだけが違うものをまとめて集計します。`{comment}` を含む
  など、マスクできない文は、テキストのない 1 つのエントリにまとめます。二重引用符の中も
  伏せます。クライアントが `DELIMIDENT` を設定しない限り、Informix では文字列を表すためです。そのため、引用符付きの
  名前だけが違う文はまとめて集計します。
- 次の場合は、レポートを不完全とします。トレースの開始が期間の開始より後である。トレースがいっぱいで、期間内の文が
  破棄された。一部のユーザーだけをトレースしている。文がトレースのサイズより長い。期間を短くするか、残す文の数を
  増やしてください。
- `informix` 以外のユーザーには、`sysmaster` で `GRANT SELECT ON syssqltrace` と
  `GRANT SELECT ON syssqltrace_info` が必要です。
- 論理読み取りはバッファーの読み取りです。CPU 時間は取得しません。

## Vertica の要件 {#vertica-requirements}

- **期間内に完了した**リクエストを、同じ `digest` ごとに集計します。リテラルだけが違うリクエストには、Vertica が
  同じ値を付けます。
- `dbadmin` で接続するか、ロール `SYSMONITOR` を有効にしてください。付与したうえで、たとえば
  `ALTER USER report_user DEFAULT ROLE SYSMONITOR` を実行します。有効でないと自分のリクエストしか見えず、
  レポートは不完全になります。
- COPY、DDL、計画できなかったリクエストには値がありません。一覧には出さず、件数と時間を示してレポートを不完全とします。
- Data Collector が残す履歴には上限があります。期間内のリクエストが破棄されていると、レポートは不完全になります。
  `SET_DATA_COLLECTOR_POLICY` で `RequestsIssued` と `RequestsCompleted` の保存量を増やしてください。
- 時間にはリソースプールでの待ち時間を含みます。CPU 時間と読み取り量は取得しません。
- `digest` を記録しないバージョンでは、その旨のメッセージで失敗します。

## BigQuery の要件 {#bigquery-requirements}

- プロジェクトに対する `bigquery.jobs.listAll` が必要です。たとえばロール `roles/bigquery.resourceViewer` で
  付与できます。ない場合、タスクは失敗します。
- 対象は、接続先プロジェクトの**1 つのリージョン**にある、すべてのユーザーのクエリジョブです。リージョンは JDBC URL の
  `Location` で指定します。指定がないと `us` か、BigQuery がエラーメッセージで示したリージョンを使います。
  リージョンごとにタスクを実行してください。
- 期間は、完了したジョブを**作成時刻**で選びます。時間はジョブの開始から終了までで、開始前の待ち時間は含みません。
  BigQuery がジョブを残すのは最大 180 日です。期間内に完了したジョブがない場合、タスクは失敗します。
- 複数の文からなるスクリプトは、中の各文を一覧に出します。スクリプト自体のジョブは、その時間が各文の時間を
  含むため除きます。
- 失敗したジョブも数えます。CPU 時間と読み取り量は取得しません。
- 三重引用符の文字列、`#`、文字列内のバックスラッシュのエスケープを含むテキストは、`NOT_MASKABLE` として出力しません。
- 実行中のジョブとほかのリージョンが含まれないため、レポートは常に不完全と表示します。

## SQL Server の要件 {#sql-server-requirements}

- クエリストアが有効(`READ_WRITE` または `READ_ONLY`)である必要があります。`OFF` のときはタスクが失敗し、
  `ALTER DATABASE CURRENT SET QUERY_STORE = ON;` を表示しますが、実行はしません。`ERROR` 状態のときはタスクが
  失敗し、SQL Server 2017 以降の復旧手順を表示します。
  ```sql
  ALTER DATABASE CURRENT SET QUERY_STORE = OFF;
  EXEC sp_query_store_consistency_check;
  ALTER DATABASE CURRENT SET QUERY_STORE = ON;
  ALTER DATABASE CURRENT SET QUERY_STORE (OPERATION_MODE = READ_WRITE);
  ```
  (SQL Server 2016 では `ALTER DATABASE CURRENT SET QUERY_STORE CLEAR ALL;` です。)
- 対象のデータベースで `VIEW DATABASE STATE`(SQL Server 2016 から 2019)または
  `VIEW DATABASE PERFORMANCE STATE`(SQL Server 2022 以降)を付与してください。`sys.objects` でストアド
  プロシージャと関数の名前を解決できるように、`VIEW DEFINITION` も付与してください。`VIEW DEFINITION` がないと、
  モジュール名は未解決の `object_id` の値として表示され、レポートは不完全と記録されます。
- 実行回数、合計時間、平均時間、CPU 時間、論理読み取りは、区間、プラン、実行の種類(中断と失敗を含む)を
  またいだ加重合計と加重平均として計算します。
- デプロイで削除して作り直したプロシージャは、新しい `object_id` になります。ベースラインとの比較では、
  名前で同じプロシージャと判断します。デプロイ前の時間も含む期間でレポートを出すと、以前の実行は未解決の
  モジュールとして別に表示され、レポートは不完全と記録されます。
- 数値は、クエリストアが記録したものです。試験では、作成直後のデータベースのクエリストアが一部の実行を
  記録しないことがありました。そのため、実行回数が呼び出し回数より少ないことがあります。

## TiDB の要件 {#tidb-requirements}

- データベースを選択し、文サマリーの収集を事前に有効にします。
  `CLUSTER_STATEMENTS_SUMMARY_HISTORY` へのアクセスと、必要な SELECT/PROCESS 権限が必要です。
  タスクは収集を有効化せず、保存期間も変更しません。
- `window` に完全に収まる完了区間だけを使います。収集開始直後、短すぎるウィンドウ、履歴の期限切れ、
  ベースラインより新しい完了区間がない場合は、空のレポートにせず明示的に失敗します。
- ノード・プラン・リソースグループをダイジェスト単位で集計し、ナノ秒をミリ秒へ変換します。
  保存期間や退避で実行が欠け得るため、常に `complete: false` です。CPU 時間と論理読み取り数は不明です。
- JSON のソースは `TIDB_STATEMENTS_SUMMARY` です。正規化済みの `DIGEST_TEXT` だけを読み、さらにマスクします。
  サンプル SQL やプランは選択しません。エスケープモードが不明な場合やトークンが未完の場合は
  `NOT_MASKABLE` とします。`statementText=NONE` ではダイジェスト本文も読みません。
  引用識別子は二重引用符で表示します。
- 同一クラスターのベースライン絞り込みには、読取り可能なクラスター ID または Dialect オプション
  `tidb.maintenanceClusterId` が必要です。クラスター内では同じ値を使い、複製には別の値を使ってください。
  識別子が不完全でも、区間の重複は拒否します。Cloud の一部の構成では履歴を公開していません。
  Cloud は未検証です。

## 不完全なレポートとエラー {#incomplete-reports-vs-errors}

次の場合、タスクは空のレポートを出力せずに**失敗**します。Dialect またはバージョンが未対応、
`pg_stat_statements` がないか事前に読み込まれていない、MySQL か MariaDB が文ダイジェストを集めていないか、そこでデータベースが
選択されていない、Db2 がどの文も計測していない、SAP HANA がプランキャッシュの統計を集めていない、openGauss か H2 が文の統計を集めていない、クエリストアが `OFF` または `ERROR`、必要な権限がない、
累積の統計に `window` を指定した。

次の場合、タスクは `complete: false` で**成功**し、HTML とコンソールに警告を表示します。`pg_read_all_stats` が
なく、ほかのユーザーの文がある。PostgreSQL がエントリを追い出した(`dealloc > 0`)か、`pg_stat_statements_info` を
読めなかった。MySQL か MariaDB のダイジェストのテーブルがいっぱいである。そこでサーバー側のプリペアド文を実行した。クエリストアが `READ_ONLY` であるか、要求した期間が最も古い区間より前に始まる。モジュールを
解決できない(削除済み、または `VIEW DEFINITION` がない)。Oracle のデータベースがクラスターである。
Db2 でメトリックのない実行があった。SAP HANA のユーザーに `CATALOG READ` がない。openGauss の文の統計がいっぱいである。H2 の文の統計が 100 件以上ある。Informix の SQL トレースが期間全体に及ばない。Vertica で見えない、値がない、または破棄されたリクエストがある。文のテキストを出力できない(`DISCARDED`、
`ENCRYPTED`、`RESTRICTED`、`NOT_MASKABLE`)。
