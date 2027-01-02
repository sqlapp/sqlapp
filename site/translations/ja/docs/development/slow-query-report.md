# 遅いクエリのレポート {#slow-query-report}

状態: フェーズ 1 と 2 は、PostgreSQL 10 以降(`pg_stat_statements`)と SQL Server 2016 以降(クエリストア)に
ついて実装済みです(2026-12-26)。ベースラインとの比較と `failOnRegression` を含みます。
[遅いクエリのレポートのガイド](../gradle-plugin/slow-query-report.md)を参照してください。フェーズ 3 は
[MySQL](#mysql) 5.7 以降、[MariaDB](#mariadb) 10.5 以降、[Oracle](#oracle) 12c 以降、
[Db2](#db2) 11.5 以降、[SAP HANA](#sap-hana) 2.0、[openGauss](#opengauss) 5.0 以降、[H2](#h2) 2.0 以降について実装済みです。フェーズ 4 は[スキーマの情報](#schema-context)として実装済みです(2026-12-27)。

TiDB 7.5 以降でも、クラスター全体の文サマリー履歴の完了区間による区間レポートに対応しました。保存期間や退避で実行が欠け得るため、常に不完全と表示します。区間境界、プライバシー、識別子の要件は [TiDB の対応範囲](../../sqlapp-core-tidb/README.md#slow-query-reporting)を参照してください。MySQL / Oracle のフェーズを有効にするものではありません。

`reportSlowQueries` は、データベースがすでに集めている文の統計を読み、最も時間のかかっている文を報告します。
2 つのレポートを比較することもできるため、リリースやアップグレードで文が遅くなったことを見つけられます。
最初の対象は PostgreSQL と SQL Server です。

関連: [データベースの保守](maintenance.md)、[SARIF レポート](sarif-report-design.md)、
[設計原則](design-principles.md)。

ClickHouse 24.8 LTS 以降では、接続ノードの system.query_log の完了イベントを区間集計します。24.8.14.39・25.8.33.6 で検証しました。保存期間・サンプリング・書き出し遅延により常に不完全とし、空の区間は失敗させます。MASKED は SELECT/WITH の本文と SETTINGS の値をマスクし、INSERT 本体など不確かな文は非表示にします。NONE では本文を取得しません。CPU と論理ページ読み取りは不明です。[対応範囲](../../sqlapp-core-clickhouse/README.md#slow-query-reporting)を参照してください。

SAP ASE では、ステートメントキャッシュの累積の統計を、リテラルを除いたテキストごとに集計します。`enable literal autoparam` が無効だと、リテラルがテキストに残るためです（16.0 SP03 PL02 で検証しました）。[要件](../gradle-plugin/slow-query-report.md#sap-ase-requirements)を参照してください。

Informix では、SQL トレースを完了時刻の区間で、リテラルを除いたテキストごとに集計します。サーバーのハッシュはリテラルごとに異なるためです（12.10、14.10、15.0 で検証しました）。[要件](../gradle-plugin/slow-query-report.md#informix-requirements)を参照してください。

Vertica では、Data Collector の履歴を完了時刻の区間で、サーバーの `digest` ごとに集計します（25.1 で検証しました）。[要件](../gradle-plugin/slow-query-report.md#vertica-requirements)を参照してください。

## 決定事項 {#decisions}

- **独立した読み取り専用のタスクにする。** `applyMaintenance` の一種ではありません。ポリシー、承認、ロック、
  実行記録がなく、必要な権限も異なります。
- **SQL Server ではクエリストアだけを読む。** `sys.dm_exec_query_stats` の値は累積で、プランキャッシュとともに
  消えます。一方、クエリストアは時間の区間ごとに値を持ちます。レポートが自動で両者を切り替えることは
  ありません。
- **サーバー設定は決して変更しない。** 統計の取得元が使えないときは、タスクが失敗し、有効にする方法を示します。
  クエリストアの有効化、拡張機能の作成、統計のリセット、報告対象の文の実行は行いません。したがって
  `EXPLAIN` も実行しません。
- **どの取得元でもリテラルをマスクする。** リテラルを含まないテキストを保証する取得元はありません。
- **欠けているデータを、ゼロや空のレポートとして見せない。**
- **自動比較は 1 つのデータベース製品の中だけで行う。** Oracle から PostgreSQL など、製品をまたぐ移行の前後の
  文には共通の識別子がなく、SQL テキストも異なるため、比較しません。

## 最小の例 {#minimal-example}

```groovy
reportSlowQueries {
    dataSource {
        jdbcUrl = providers.environmentVariable('SQLAPP_JDBC_URL')
        username = providers.environmentVariable('SQLAPP_DB_USER')
        password = providers.environmentVariable('SQLAPP_DB_PASSWORD')
    }
    reportFile = layout.buildDirectory.file('reports/slow-queries.json')
    htmlReportFile = layout.buildDirectory.file('reports/slow-queries.html')
}
```

対象は接続先のデータベースだけです。

## タスクの設定 {#task-settings}

| 設定 | 既定値 | 意味 |
|---|---|---|
| `reportFile` | なし | JSON レポート。2 つのファイルの少なくとも一方が必要です。 |
| `htmlReportFile` | なし | HTML レポート |
| `limit` | `20` | HTML レポートとコンソールで、順位表ごとに表示する文の数 |
| `window` | `PT24H` | 現在からさかのぼる期間。区間を持つ取得元(クエリストア)専用で、ほかの取得元で設定するとエラーです。 |
| `maxStatements` | `5000` | JSON レポートに残す文の数。合計時間の大きい順 |
| `statementText` | `MASKED` | `MASKED`、または識別子だけを出力する `NONE`。リテラルを出力する設定はありません。 |
| `statementTimeout` | `PT60S` | カタログの問い合わせごとのタイムアウト |
| `schemaFile` | なし | データベースのスキーマ XML。[スキーマの情報](#schema-context)を参照 |

比較の設定は[比較](#comparison)にあります。

## レポート {#report}

各レポートには次を記録します。

- 形式のバージョン、データベースの製品とバージョン、データベースの識別情報、レポートの時刻
- `source`: `PG_STAT_STATEMENTS`、`EVENTS_STATEMENTS_SUMMARY_BY_DIGEST`、`V_SQL`、
  `DB2_PACKAGE_CACHE`、`M_SQL_PLAN_CACHE`、`OPENGAUSS_UNIQUE_SQL`、`H2_QUERY_STATISTICS`、`ASE_STATEMENT_CACHE`、`INFORMIX_SQL_TRACE`、`VERTICA_REQUESTS`、`QUERY_STORE` のいずれか。拡張機能の
  バージョン、または結果に影響するオプションも含む
- `aggregation`: `CUMULATIVE`(最後のリセット以降)または `INTERVAL`
- 計測期間の開始と終了。開始が分からないときは `null` とし、レポートにその旨を示す
- `complete`。`false` のときはその理由も含む
- `truncated`。`maxStatements` を超える文があるとき

JDBC URL とユーザー名は書きません。

文ごとに次の値を持ちます。

| 値 | PostgreSQL | SQL Server |
|---|---|---|
| 識別子 | `queryid` | `query_hash` と、文を含むモジュールの名前 |
| 実行回数、合計時間、平均時間 | あり | あり。各区間の平均と回数から計算 |
| 最大時間 | あり | あり |
| CPU 時間 | なし | あり |
| 論理読み取り | 共有ブロックのヒットと読み取り | `avg_logical_io_reads` |
| 中断した実行と失敗した実行 | なし | あり。`execution_type` から取得 |
| 関数内の入れ子 | `toplevel`。PostgreSQL 14 以降 | 文を含むモジュール |
| マスク済みテキスト、`textStatus`、テキストのフィンガープリント | あり | あり |

どのレポートでも時間はミリ秒です。読み取りはページ数で、ページサイズも示します。取得元にない値は、JSON では
`null`、HTML では「not available」とし、決して `0` にはしません。

`textStatus` は、テキストを表示した理由、または表示しない理由を文ごとに示します。値は `SHOWN`、
`NOT_REQUESTED`(`statementText` が `NONE`)、`NO_PRIVILEGE`、サーバーが破棄した `DISCARDED`、
`ENCRYPTED`、`RESTRICTED`、`NOT_MASKABLE` です。

HTML レポートは、合計時間、平均時間、論理読み取りの順に文を並べます。SQL Server の合計と平均には、中断した
実行と失敗した実行を含めます。タイムアウトする文は遅い文だからです。それらの回数は横に示します。PostgreSQL
では、入れ子の文の時間が呼び出し元の文の時間にも含まれます。そのため、全体に占める割合は最上位の文だけから
計算します。PostgreSQL 14 より前では両者を区別できないため、`pg_stat_statements.track` が `all` のときは
割合を表示しません。

### 不完全なレポート {#incomplete-reports}

次の場合、タスクは失敗しません。`complete` を `false` にし、HTML レポートの先頭とコンソールに表示します。

- ログインから見えない、ほかのユーザーの文がある。その数と、合計時間に占める割合を示す
- PostgreSQL のエントリが追い出された(PostgreSQL 14 以降で `dealloc` がゼロより大きい)
- クエリストアが `READ_ONLY` 状態である(`readonly_reason` も示す)、または期間が最も古い区間より前に始まる
- サーバーがテキストを出さない、または sqlapp がマスクできない文がある

クエリストアのキャプチャモードは常に表示します。`AUTO` と `CUSTOM` は、設計上、まれな文や軽い文を
記録しないからです。

### エラー {#errors}

次の場合、タスクは失敗し、取るべき対応を示します。空のレポートは決して出力しません。

- Dialect またはバージョンが未対応である
- `pg_stat_statements` がデータベースにインストールされていない、または `shared_preload_libraries` にない
- クエリストアが `OFF` または `ERROR` 状態である
- 必要な権限がない

取得元は使えるものの、期間内に文がない場合は、文が 0 件の成功したレポートです。どの期間を読んだかを示します。

## PostgreSQL {#postgresql}

`pg_read_all_stats` ロールがある PostgreSQL 10 以降に対応します。PostgreSQL を継承する Dialect は、この対応を
継承しません。それぞれを個別に確認してから追加します。

- **読み取る列は、サーバーのバージョンではなく拡張機能のバージョンで決める。** アップグレードしても、
  `ALTER EXTENSION pg_stat_statements UPDATE` を実行するまで、拡張機能は古いバージョンのままです。
- 拡張機能のスキーマはカタログから読みます。設定は不要です。
- 現在のデータベースの行だけを読みます。`queryid` と `toplevel` の値が同じ行は、全ユーザー分を合計します。

| PostgreSQL | 違い |
|---|---|
| 12 以前 | `total_time`、`mean_time`、`max_time` |
| 13 | `total_exec_time` などの `*_exec_time` 列。計画時間は別の列 |
| 14 | `toplevel`。`dealloc` と `stats_reset` を持つ `pg_stat_statements_info` |
| 17 | エントリごとの `stats_since` |

計画時間は合計に含めません。`pg_stat_statements.track_planning` は既定で無効だからです。

`pg_read_all_stats` がなくても問い合わせは成功しますが、ほかのユーザーの文のテキストと `queryid` は隠されます。
`null` の `queryid` で見分けられるこれらの行は、1 つの文にまとめることも、順位を付けることもしません。
`GROUP BY` すると、無関係な文が 1 つの大きなエントリに混ざるからです。数値は残っているため、要約に件数と
合計に占める割合を示します。サーバーがテキストのファイルを破棄したために、テキストが `null` になる行も
あります。その行は `queryid` を保っているため、テキストなしで報告します。

## SQL Server {#sql-server}

SQL Server 2016 以降、Azure SQL Database、Managed Instance に対応します。クエリストアは、SQL Server 2022 以降の
新しいデータベースと Azure SQL では既定で有効、2016 から 2019 では既定で無効です。クエリストアが無効なときの
エラーには次の文を示します。sqlapp は実行しません。

```sql
ALTER DATABASE CURRENT SET QUERY_STORE = ON;
```

- 期間によって、開始時刻がその中にある区間(既定で 60 分)を選びます。進行中の区間も含みます。期間は半開区間
  (`start <= t < end`)です。レポートには実際の期間を記録します。開始は最初の区間の開始、終了は、最後の区間の
  終了とレポートの時刻のうち早い方です。
- 1 つの区間に、同じプランと `execution_type` の行が複数あることがあり、一部はまだメモリ上にあります。行は
  合計します。平均は `avg_duration * count_executions` の合計を回数の合計で割った値であり、平均の平均には
  しません。
- 文は `query_hash` と、文を含むモジュールでまとめます。モジュールはスキーマと名前で記録します。デプロイで
  削除して作り直すと `object_id` が変わるからです。すでに存在しないモジュールには名前がありません。その文は
  `object_id` ごとに分けたままにし、未解決と記録します。
- リテラルだけが異なり、リテラルごとに保存された文は、通常は 1 つのエントリになります。エントリには、テキストと
  プランの数、合計時間が最も大きいテキストを示します。
- 内部クエリ(`is_internal_query`)は除きます。
- 暗号化されたモジュールの文(`sys.query_store_query_text.is_part_of_encrypted_module`)と、
  `has_restricted_text` の印がある文のテキストは表示しません。
- `sys.objects` でモジュール名を解決できるように、`VIEW DATABASE STATE`(2022 以降では
  `VIEW DATABASE PERFORMANCE STATE`)に加えて `VIEW DEFINITION` を付与してください。未解決のモジュールがあると、
  レポートは不完全になります。
- クエリストアが `ERROR` 状態のとき、エラーには SQL Server 2017 以降の復旧手順
  (`ALTER DATABASE CURRENT SET QUERY_STORE = OFF;`、`EXEC sp_query_store_consistency_check;`、
  `ALTER DATABASE CURRENT SET QUERY_STORE = ON;`、
  `ALTER DATABASE CURRENT SET QUERY_STORE (OPERATION_MODE = READ_WRITE);`)を表示し、SQL Server 2016 向けに
  `ALTER DATABASE CURRENT SET QUERY_STORE CLEAR ALL;` も示します。

ドキュメントに記載されている権限:

| バージョン | 統計のビュー | `sys.query_store_query_text` |
|---|---|---|
| 2016 から 2019 | `VIEW DATABASE STATE` | `VIEW SERVER STATE` |
| 2022 以降 | `VIEW DATABASE PERFORMANCE STATE` | `VIEW SERVER PERFORMANCE STATE` |

Microsoft のドキュメントによれば、テキストにはサーバーレベルの権限が必要です。しかし Azure SQL Database には、
付与できるそのような権限がありません。2026-12-26 に Docker の SQL Server 2017 と 2019(`VIEW DATABASE STATE` のみ)、
SQL Server 2022 と 2025(`VIEW DATABASE PERFORMANCE STATE` のみ)で検証し、データベースレベルの権限だけで、
`sys.query_store_query_text` とその `query_sql_text` を含むクエリストアのすべてのビューを、エラーもテキストの
欠落もなく読めることを確認しました。それでもサーバーがテキストを出さない場合(`has_restricted_text` や暗号化
されたモジュールなど)、レポートは失敗せず、その文に印を付けて不完全になります。

## MySQL {#mysql}

MySQL 5.7 から対応します。MySQL を継承する Dialect は、この対応を継承しません。取得元は
`performance_schema.events_statements_summary_by_digest` で、累積です。2026-12-26 に MySQL 5.7、8.0、8.4、9 で
次を確認しました。

- 行は、ダイジェストと、文の実行時に選択していたデータベースに属します。接続先のデータベースの行だけを
  読むため、データベースを選択していない接続はエラーです。
- ダイジェストが `NULL` の行は、収まりきらなかった全データベースの文を集めたものです。順位には含めず、
  レポートを不完全にします。この行は、テーブルがいっぱいのときにだけ現れます。
- `FIRST_SEEN` はエントリの開始です。エントリが消えるのは切り詰めか再起動のときだけなので、比較ではこれで
  リセットを見つけます。全体のリセット時刻はなく、期間はテーブルの最も古いエントリから始まります。
- データベースの識別情報は、`server_uuid` とデータベース名です。保守で使う識別情報は、レプリケーション
  グループの全メンバーで同じです。一方、統計はサーバーごとなので、ほかのメンバーの値を差し引くと誤りに
  なります。
- エラーで終わった文も数えます(`SUM_ERRORS`)。中断した実行は区別しません。構文エラーの文は載りません。
- ストアドプロシージャの中の文は載りません。その時間は `CALL` に含まれます。
- サーバー側のプリペアド文(バイナリプロトコル)の実行にはダイジェストがなく、ダイジェストが `NULL` の行にも
  入りません(2026-12-27 に 5.7、8.0、8.4、9 で確認)。`events_statements_summary_global_by_event_name` だけが、
  サーバー全体の `statement/com/Execute` として数えます。実行があればレポートを不完全とし、回数と時間を示します。
- `SUM_CPU_TIME` は、コンシューマー `events_statements_cpu` が有効でない限り `0` なので、有効なときだけ
  読みます。
- `DIGEST_TEXT` の識別子は、どの SQL モードでもバッククォートで囲まれます。ただし、文の中で引用符のない名前が
  キーワードでもある場合は、囲まれません。ほかのテキストと同じようにマスク
  します。名前に含まれるバッククォートは二重にならないため、そのようなテキストは通常、出力しません。
  `QUERY_SAMPLE_TEXT` はリテラルを含むため、決して読みません。
- ダイジェストは 5.7 では 32 文字、8.0 以降では 64 文字です。メジャーアップグレードの後は、テキストで対応
  付けます。

## MariaDB {#mariadb}

MariaDB 10.5 から、[MySQL](#mysql) の読み取り処理を使って対応します。2026-12-27 に 10.5、11.4、11.8 で次を確認しました。

- `performance_schema` は既定で無効です。有効にすれば、コンシューマーも有効です。
- 列は MySQL 5.7 と同じです。CPU 時間と `server_uuid` はありません。識別情報は、パーティション保守と同じホスト名、
  ポート、`server_id` に、データベース名を加えたものです。`server_uid` は古いリリースにないため使いません。
- サーバー側のプリペアド文の実行には、MySQL と同じくダイジェストがありません。
- SQL 文の `PREPARE` と `EXECUTE` では、ダイジェストに `EXECUTE` とプリペアド文の名前だけが残ります。
- 引用符のない名前がキーワードでもある場合は大文字のキーワードになり、同義語はそのうちの 1 つになります。`user` は
  `SYSTEM_USER`、`day` は `SQL_TSI_DAY` です。MySQL 8.4 も同じです。スキーマの情報では両方の名前を探します。
- 名前に含まれるバッククォートは二重になるため、そのようなテキストもマスクできます。

## Oracle {#oracle}

Oracle Database 12c から対応します。取得元は共有プール、つまり子カーソルの `V$SQL` と `V$SQLSTATS` です。`DBA_HIST_*` と
`V$ACTIVE_SESSION_HISTORY` は、ライセンスが必要な Diagnostics Pack に含まれるため、決して読みません。2026-12-26 に
18c XE と 23ai Free で次を確認しました。

- どちらのビューも、片方だけでは足りません。`V$SQLSTATS` は文をより長く保持できますが、解析したスキーマも、値を
  数え始めた時刻もありません。`V$SQL` に文があればその値を、なければ `V$SQLSTATS` の値を使います。
- `V$SQLSTATS` だけにある文は開始時刻がないため、差分は推定です。スキーマも不明で、`SYS` の文が混ざることが
  ありますが、残します。遅い文を見落とすほうが、余分な文が出るより悪いからです。23ai の `LAST_EXEC_USER_ID` は、
  0 でないときだけ使います。ほかのユーザーの文でも 0 になるからです。
- 試験したデータベースでは、`V$SQL` から消えた文の一部は、ドキュメントの記載どおり `V$SQLSTATS` に統計が残って
  いました。テキストだけが残り、実行回数がゼロの文も多くありました。そのような行は除きます。
- テーブルへの DDL や新しいオプティマイザー統計は、カーソルを無効にします。その後、値はゼロから数え直しに
  なりますが、`FIRST_LOAD_TIME` は変わりません。変わるのは子カーソルの `LAST_LOAD_TIME` だけです。そのため、
  エントリの開始は、子カーソルの最も古い `LAST_LOAD_TIME` とします。それがベースラインより後なら、現在の値を
  そのまま使います。
- カーソルは痕跡を残さずに共有プールから消えるため、それ以外の差分は推定です。これは取得元の性質なので、
  レポートを不完全にはしません。
- 文は `FORCE_MATCHING_SIGNATURE` でまとめます。PL/SQL ブロック、DDL、`INSERT ... VALUES` のようにゼロのときは
  `SQL_ID` を使います。`sqlId` は、最も時間のかかったテキストを示します。
- `ORACLE_MAINTAINED = 'Y'` のユーザーが解析した文は除きます。新しいデータベースでは、共有プールの大部分を
  占めます。
- `PROGRAM_ID` は、ストアド PL/SQL の文には付きますが、無名ブロックの文には付きません。そのため、入れ子の時間を
  分けられず、合計は計算しません。
- 識別情報は `DBID`、`DB_UNIQUE_NAME`、インスタンス番号、`CON_DBID` です。スタンバイは `DBID` が同じで、共有
  プールはインスタンスごとにあるからです。
- `q'[...]'` 形式の文字列もマスクします。識別子と文字列の外にある数字は常にマスクするため、バインド変数 `:1` は
  `:?` になります。
- 未検証: 12c、19c、21c、クラスター、スタンバイ、コンテナーでないデータベース。

## Db2 {#db2}

Db2 for Linux, UNIX and Windows 11.5 以降に対応します。取得元は、全メンバーの `MON_GET_PKG_CACHE_STMT` です。
2027-01-01 に 11.5.8 と 12.1.5 で次の点を確認しました。

- リテラルかコメントだけが異なる文は `STMTID` が同じなので、これを識別子にします。
- テーブルに対する DDL と `RUNSTATS` は、そのテーブルを使うエントリを削除し、`GRANT` は動的なエントリをすべて
  削除します。その後は `INSERT_TIMESTAMP` がベースラインより後になるため、数え直しになったと分かります。
- `MON_ACT_METRICS` が `NONE` のとき、実行回数は数えられますが、時間はゼロのままです。平均が実際より小さく
  ならないように `NUM_COORD_EXEC_WITH_METRICS` だけを使い、ほかの実行があればレポートを不完全とします。
- プロシージャの静的 SQL には独自のエントリがあり、`CALL` にもその時間が含まれるため、合計は計算しません。
- 識別情報は、ホスト、インスタンス、スキーマ `SYSIBM` の作成日時です。
- 未検証: 複数のメンバー(pureScale、データベースパーティション)。

## SAP HANA {#sap-hana}

SAP HANA 2.0 に対応します。取得元は `M_SQL_PLAN_CACHE` です。2027-01-01 に SAP HANA express 2.00.088 で次の点を
確認しました。

- `STATEMENT_HASH` はリテラルごとに異なります。複数のユーザーのエントリは合算します。
- DDL の後、HANA は文を準備し直します。値は維持され、`LAST_PREPARATION_TIMESTAMP` が変わります。そのため、これが
  数え始めの日時になるのは `PREPARATION_COUNT` が 1 の間だけです。それ以外では、数え始めは不明とします。
- `CATALOG READ` がないと、ビューはエラーを出さずに、そのユーザーの文だけを返します。
- プロシージャの SQL には独自のエントリがあり、`CALL` にもその時間が含まれるため、合計は計算しません。
- 識別情報は、システム ID、ホスト、スキーマ `SYS` の作成日時で、再起動しても変わりません。
- 未検証: 複数のホストと HANA Cloud。HANA Cloud の Dialect はリーダーを返しません。

## openGauss {#opengauss}

openGauss 5.0 以降の、すべての互換モードに対応します。取得元は `pg_stat_statements` ではなく
`dbe_perf.statement` です。2027-01-01 に 5.0.0、6.0.0、7.0.0-RC3 で次の点を確認しました。

- ビューにデータベースの列がないため、レポートはサーバー全体を対象にします。2 つのデータベースにある同名の
  テーブルでは、`unique_sql_id` が異なります。
- エントリが `instr_unique_sql_count` に達すると、新しい文は痕跡なく記録されなくなります。既定の 100 のとき、
  5.0.0 は 99 件、6.0.0 は 100 件で止まったため、1 件少ない時点でいっぱいとみなします。
- `enable_resource_track` が無効か、件数が 0 のとき、ビューは空になります。負荷のないサーバーとは区別し、
  エラーにします。
- クエリのリテラルはサーバーが置き換えますが、`PREPARE`、`DO`、`CREATE FUNCTION` などのユーティリティ文では残ります。
  すべてのテキストをもう一度マスクします。テキストのデータベースは不明なので、サーバーに `B` のデータベースが
  1 つでもあれば、すべてのテキストに厳しい規則を使います。
- DDL では値が維持されます。数え直しと分かるのは、サーバーの起動だけです。
- JDBC のプリペアド文の実行は数えられます。SQL の `EXECUTE` は数えられませんでした。
- 未検証: スタンバイとクラスター。統計はサーバーごとにあります。

## H2 {#h2}

H2 2.0 以降に対応します。取得元は `INFORMATION_SCHEMA.QUERY_STATISTICS` です。2027-01-02 に 2.0.206、2.1.214、2.2.224、
2.3.232、2.5.252 で次の点を確認しました。

- `QUERY_STATISTICS` の設定は読み取れません。リーダー自身の問い合わせも記録されるため、ビューが空なら統計は無効です。
- エントリは、完全に同じ SQL テキストごとに 1 つです。リーダーは、マスクしたテキストのフィンガープリントで合計します。
- エントリ数の上限も読み取れないため、既定の上限である 100 件に達したら、いっぱいの可能性があるとみなします。
- マスク処理は `//` コメントを認識しません。コメント内の引用符でリテラルの始まりが分からなくなり得るため、この
  コメントがあるテキストはマスクできないものとして扱います。

## SQL テキストのマスク {#masking-sql-text}

リテラルはどの取得元にも残り得ます。クエリストアは、ユーザーが送ったままのテキストを保持します。PostgreSQL は
定数を正規化しますが、ドキュメントによれば、多くのエントリが追い出されると定数が残ることがあり、
PostgreSQL 17 より前では、ユーティリティコマンドはテキストの完全一致で比較されます。

既存の `SqlTokenizer.maskStringLiterals` では不十分です。文の検査を目的としたもので、引用符で囲まれた
テキストだけを置き換え、数値を残すからです。`sqlapp-core` のマスク処理は、Dialect のトークナイザーと引用の
規則を共有し、次のように動作します。

- 文字列、バイナリ、数値のリテラルを `?` に置き換える
- 値やトレース識別子を含み得るコメントを取り除く
- 識別子とパラメーター名を残す

数値リテラルは、`ORDER BY 1`、`LIMIT 100`、`CASE WHEN status = 1` のように構造の一部であっても、すべて
置き換えます。どの数値が無害かを判断するには完全なパーサーが必要なため、詳細が失われることを受け入れます。

マスクが確実でないときは、必ずテキストを出力せず、識別子だけを示します。閉じていない引用符やコメントと、
PostgreSQL の通常の文字列に含まれるバックスラッシュが該当します。後者の意味は
`standard_conforming_strings` によって変わります。SQL Server では、文について記録された設定から
`QUOTED_IDENTIFIER` が有効だったと証明できない限り、二重引用符で囲まれたテキストをマスクします。

マスクで取り除くのはリテラルであり、名前ではありません。レポートにはテーブル名と列名が残るため、スキーマの
文書と同じように取り扱う必要があります。

**テキストのフィンガープリント**は、マスク済みテキストに次の処理をした後の SHA-256 です。空白をまとめ、
`$1` などの PostgreSQL のパラメーターを `?` にし、`?` だけを含むリストを 1 つの `?` にします。マスク済み
テキストだけから計算するため、フィンガープリントからリテラルを推測することはできません。

## スキーマの情報 {#schema-context}

`schemaFile` を指定すると、文が使うテーブルの行数、索引、パーティションキーをレポートに加えます。

- **取得元はデータベースではなくスキーマ XML です。** レポートの問い合わせは 1 本のままで、権限の追加も不要です。
  読み取る統計にメタデータの問い合わせが混ざることもありません。設定しなければ何も変わりません。
- **名前はマスク済みのテキストから取り出します。** `SqlTableNames` は文法全体ではなく、テーブルを書く位置
  (`FROM`、`JOIN`、`INTO`、`UPDATE`、`USING` など)を読みます。共通表式、関数、パラメーター、Oracle の
  データベースリンクは除きます。
- **推測はしません。** ファイルにない名前は「見つからない」と示します。スキーマの指定がなく、複数のスキーマにある
  名前は、取得元がスキーマを記録しているときだけ解決します。Oracle では解析したスキーマ、SQL Server ではモジュールの
  スキーマ、MySQL と MariaDB では選択中のデータベースです。それ以外はすべての候補を示します。
- **シノニムはたどります。** シノニムのシノニムも同じです。Oracle のパブリックシノニムは、解析したスキーマの
  オブジェクトより後、ほかのスキーマのオブジェクトより先に調べます。リモートのテーブルや、ファイルにないテーブルを指す
  シノニムは、指す先の名前を付けて「見つからない」と示します。
- **ビューは展開します。** マスクした定義を `SqlTableNames` で読みます。スキーマの指定がない名前は、ビューのスキーマの
  ものとします。ただし PostgreSQL は、出力時の検索パスに応じてスキーマを省くため除きます。元のテーブルは文ではなく
  ビューに記録し(`baseTables`)、文の側の名前は書かれたままにします。ファイルに読み取れる定義がないときは `null` で、
  テーブルがないこととは区別します。
- 索引の不足などの助言はしません。それには実行計画が必要です。

精度は 2026-12-27 に、データベース自身が持つビューの定義と、データベースが記録している依存関係を突き合わせて
測りました。

| 定義 | ビュー | 見つけたテーブル | 見落とし | 誤った名前 |
|---|---|---|---|---|
| PostgreSQL 16 のシステムビュー | 140 | 324 | 0 | 0 |
| MySQL 8.4 の `sys` スキーマ | 100 | 157 | 0 | 0 |
| Oracle 18c の `SYS` のビューの 4 分の 1 | 1624 | 3956 | 0 | 2 |

ほかに PostgreSQL のビュー 1 件はマスクできませんでした。呼び出した関数やパッケージの依存関係のように、テキストに
テーブルとして現れないものは、見落としに数えていません。Oracle の定義にある内部用の
`NO_ROOT_SW_FOR_LOCAL (...)` は `CONTAINERS (...)` と同じに読みました。Oracle の誤った名前は `DUAL` と内部の `X$` テーブルです。
これらの定義は問い合わせだけなので、ほかの種類の文と SQL Server の構文は `SqlTableNamesTest` の事例で確認しています。

## 比較 {#comparison}

`baselineReportFile` に以前の JSON レポートを指定すると、今回のレポートに比較結果が含まれます。

| 設定 | 既定値 | 意味 |
|---|---|---|
| `baselineReportFile` | なし | 以前の JSON レポート |
| `regressionRatio` | `1.5` | 平均時間について、現在をベースラインで割った値 |
| `regressionMinExecutions` | `10` | 両方に必要な実行回数 |
| `regressionMinTotalTime` | `PT1S` | 現在の期間に必要な合計時間 |
| `failOnRegression` | `false` | レポートの出力後に失敗させる |

3 つのしきい値のすべてに達した文を性能低下とします。しきい値と等しい値は、達したものとします(`>=`)。
ベースラインの平均がゼロの場合は比率がないため、その文は `NOT_COMPARABLE` です。

既定値は頻繁に実行する文に合わせてあり、ノイズを抑えます。1 日に 1 回実行し、30 秒から 120 秒に遅くなった
バッチの文は、`regressionMinExecutions` に届きません。そのため、`regressionRatio` には達したものの、ほかの
2 つのしきい値には届かない文は `BELOW_MINIMUM` として別に一覧にし、タスクは失敗させません。そのような文も
性能低下として扱うには、`regressionMinExecutions` を小さくします。

両方の期間とその長さを並べて示します。2 つの最小値は絶対値なので、一方のレポートが 24 時間、もう一方が 1 時間を
対象とする場合は効き方が変わります。一方の期間がもう一方の 2 倍より長いときは警告を表示します。

製品、`source`、`aggregation` のいずれかが異なる場合や、ベースラインの形式のバージョンが未対応の場合、比較は
エラーです。出力ファイルがベースラインのファイルである場合もエラーです。次の実行が、性能の低下した値と
比較してしまうからです。

データベースの識別情報が不完全でも、「別のデータベース」とは決して解釈しません。累積の取得元では、分かって
いる部分またはメジャーバージョンからデータベースが異なると分かる場合を除き、比較はエラーです。差し引くべき値を
そのまま使うと、性能低下が隠れるからです。区間を持つ取得元では、同じ場合に期間が重なっているとエラーです。

区間を持つ取得元では、同じデータベースの 2 つのレポートが、同じ実行を二重に数えてはなりません。そのため、
現在の期間は、ベースラインの終了時刻以降に始まる最初の区間から始まり、レポートにその開始を記録します。
接しているだけの期間は重なりません。これにより、毎日のジョブが前日より数秒早く始まっても動作します。区間が
残っていない場合、比較はエラーです。

### 文の対応付け {#matching-statements}

1. 両方のレポートが同じデータベース、同じメジャーバージョンのものであるときは、識別子で対応付けます。
   未解決のモジュールの文は、識別子では対応付けません。PostgreSQL は、メジャーバージョンをまたいで `queryid` が
   安定することを約束していません。また PostgreSQL 17 より前では、テーブルを削除して作り直した場合にも
   変わります。バージョンをまたぐ `query_hash` の安定性は、ドキュメントに記載がありません。
2. それ以外は、テキストのフィンガープリントが両方で一意なときに、それで対応付けます。結果には
   `MATCHED_BY_TEXT` の印を付けます。

対応する文がないものは `ONLY_IN_BASELINE` または `ONLY_IN_CURRENT` です。レポートが不完全または切り詰められて
いるときは、新規や削除とは決して呼びません。また、性能低下になることもありません。

### 累積の取得元 {#cumulative-sources}

PostgreSQL、MySQL、MariaDB、Oracle、Db2、SAP HANA、openGauss、H2 の値は最後のリセットから増え続けるため、同じデータベースの 2 つのレポートは重なります。現在の期間は
文ごとに求めます。

| 場合 | 現在の期間 |
|---|---|
| ベースライン以降にリセットがない | 現在の値からベースラインの値を引く |
| `stats_reset`、またはエントリの `stats_since`(MySQL と MariaDB では `FIRST_SEEN`、Oracle では `LAST_LOAD_TIME`、Db2 では `INSERT_TIMESTAMP`、SAP HANA では `LAST_PREPARATION_TIMESTAMP`)がベースラインより後 | 現在の値をそのまま使う |
| 不明(PostgreSQL 13 以前、Oracle、Db2、SAP HANA、openGauss、H2)で、減った値がない | 現在の値からベースラインの値を引き、推定と記録する |
| 不明で、減った値がある | `NOT_COMPARABLE` |

比較した文ごとに、`resetOccurred` と現在の期間の実際の開始(`stats_reset`、`stats_since`、`FIRST_SEEN`、`LAST_LOAD_TIME` のいずれか)を記録し、
両方を表示します。リセット直後のレポートは対象期間が短く、その値は小さな標本です。

PostgreSQL 14 から 16 では、追い出されたエントリが、それ自体の痕跡を残さずに数え直しになることがあります。
ベースライン以降に `dealloc` が増えたときは、差分を推定と記録し、減った値は `NOT_COMPARABLE` とします。
メジャーアップグレードの前後など、異なる 2 つのデータベースは、差し引かずに比較します。最大時間は差し引け
ないため、比較しません。

平均時間は、データ量、キャッシュ、負荷によっても変わります。レポートは何が変わったかを示し、原因は挙げません。

## モジュール {#modules}

| モジュール | 変更 |
|---|---|
| `sqlapp-core` | パッケージ `dev.sqlapp.data.db.slowquery`: レポートのモデル、リーダーのインターフェース、JDBC を使わない比較、マスク処理。`Dialect.createSlowQueryReader()` は、未対応のとき `null` |
| `sqlapp-core-postgres`、`sqlapp-core-sqlserver`、`sqlapp-core-mysql`、`sqlapp-core-oracle`、`sqlapp-core-db2`、`sqlapp-core-saphana`、`sqlapp-core-opengauss` | リーダーと、バージョンごとの SQL |
| `sqlapp-command` | `ReportSlowQueriesCommand`、JSON と HTML の出力 |
| `sqlapp-gradle-plugin` | プロパティの公開だけを行う `ReportSlowQueriesTask` |

モジュールの依存関係は追加せず、既存の動作も変えません。`PostgresMonitoringBuilder.statementStatistics()` は
そのままにします。PostgreSQL 18 の WAL と並列ワーカーの列を返すものだからです。統計は全体を 1 回の問い合わせで
読み、文ごとに問い合わせることは決してしません。

## フェーズ {#phases}

1. PostgreSQL と SQL Server のレポート。
2. ベースラインとの比較と `failOnRegression`。
3. 対応データベースの追加:
   - MySQL: 実装済み。[MySQL](#mysql) を参照。
   - MariaDB: 実装済み。[MariaDB](#mariadb) を参照。
   - Oracle: 実装済み。[Oracle](#oracle) を参照。
   - Db2: 実装済み。[Db2](#db2) を参照。
   - SAP HANA: 実装済み。[SAP HANA](#sap-hana) を参照。
   - openGauss: 実装済み。[openGauss](#opengauss) を参照。
   - H2: 実装済み。[H2](#h2) を参照。
4. スキーマの情報: 実装済み。[スキーマの情報](#schema-context)を参照。

この作業は、[データベースの保守](maintenance.md#statistics-maintenance)の `statistics` の節の後に予定しています。
古い統計は、文が遅くなるよくある原因だからです。

## テスト {#tests}

- データベースを使わない単体テスト: マスク(引用符、入れ子のコメント、識別子に隣接する数値、Unicode と
  バイナリのリテラル、閉じていないテキスト)、フィンガープリント、比較の表のすべての行、しきい値と等しい値、
  ベースラインの平均がゼロの場合、接する期間と重なる期間、`null` の値、HTML のエスケープ。
- 用意した一群のリテラルが、エラーメッセージとログを含むどの出力にも現れないことのテスト。
- Docker、PostgreSQL 12、13、14、17、18: 列、`public` 以外のスキーマにある拡張機能、古いバージョンの拡張機能、
  `pg_read_all_stats` のないログイン、リセット、追い出し、拡張機能がない場合、事前に読み込まれていない場合。
- Docker、SQL Server 2017、2019、2022、2025: 加重平均、中断した実行、クエリストアの `OFF` と `READ_ONLY`、
  パラメーター化されていない文、削除して作り直したモジュール、ドキュメントに記載された各権限を持つログイン。
- Docker、MySQL 5.7、8.0、8.4、9: 1 つのデータベースへの限定、失敗した実行、切り詰め、いっぱいになった
  ダイジェストのテーブル、無効な収集、サーバー側のプリペアド文、権限のないログイン。
- Docker、MariaDB 10.5、11.4、11.8: 上と同じ項目。
- Docker、Oracle 18c XE と 23ai Free: リテラルのまとめ、差し引き、DDL による数え直し、`SYS` の文、権限のない
  ログイン、`V$SQLSTATS` だけにある文(カーソルを隠すビューで再現)。
- Docker、Db2 11.5.8 と 12.1.5: リテラルのまとめ、差し引き、DDL による数え直し、記載した権限がないログインと
  あるログイン、メトリックのない実行。
- Docker、SAP HANA express 2.00.088: リテラルごとのエントリ、`CATALOG READ` のないログイン、DDL をまたぐ差し引き、
  消去したプランキャッシュ、無効にした統計。
- Docker、openGauss 5.0.0、6.0.0、7.0.0-RC3: モード `PG`、`A`、`B`(dolphin のない 5.0.0 のイメージを除く)、`C` のデータベース、JDBC のプリペアド文、DDL を
  またぐ差し引き、`MONADMIN` のないログイン、いっぱいになった統計と無効にした統計。
- Docker、PostgreSQL 17、MySQL 8.4、MariaDB 11.4、SQL Server 2022、Oracle 23ai Free: 同じデータベースの文と `exportSchemaXml` の
  スキーマ XML の照合。行数、索引、パーティション化したテーブルを含む。
- Azure SQL には、使用を許可された外部のデータベースが必要です。それまでは未検証とし、互換性一覧にもそう
  記載する必要があります。

## 未解決の問題 {#open-questions}

- セカンダリレプリカの行(`replica_group_id`、SQL Server 2022 以降)を、プライマリの行とどう区別するか。
- 比較結果を SARIF でも出力するか。既存のレポートは Schema XML ファイルを指すが、遅い文には対応するソース
  ファイルがない。
- クエリストアは履歴を保持するため、SQL Server では、ベースラインのファイルなしで 1 つのデータベースの 2 つの
  期間も比較できるようにするか。
- 最初の実運用の後の、既定のしきい値。

## 出典 {#sources}

2026-12-26 に参照:

- PostgreSQL の `pg_stat_statements`:
  [10](https://www.postgresql.org/docs/10/pgstatstatements.html)、
  [11](https://www.postgresql.org/docs/11/pgstatstatements.html)、
  [12](https://www.postgresql.org/docs/12/pgstatstatements.html)、
  [13](https://www.postgresql.org/docs/13/pgstatstatements.html)、
  [14](https://www.postgresql.org/docs/14/pgstatstatements.html)、
  [15](https://www.postgresql.org/docs/15/pgstatstatements.html)、
  [16](https://www.postgresql.org/docs/16/pgstatstatements.html)、
  [17](https://www.postgresql.org/docs/17/pgstatstatements.html)、
  [18](https://www.postgresql.org/docs/18/pgstatstatements.html)
  (`pg_stat_statements` が記録するのは正常に完了した文だけで、失敗した実行や中断した実行は記録しないことの
  確認を含む)
- SQL Server:
  [クエリストア](https://learn.microsoft.com/en-us/sql/relational-databases/performance/monitoring-performance-by-using-the-query-store)、
  [実行時統計](https://learn.microsoft.com/en-us/sql/relational-databases/system-catalog-views/sys-query-store-runtime-stats-transact-sql)、
  [クエリ](https://learn.microsoft.com/en-us/sql/relational-databases/system-catalog-views/sys-query-store-query-transact-sql)、
  [クエリテキスト](https://learn.microsoft.com/en-us/sql/relational-databases/system-catalog-views/sys-query-store-query-text-transact-sql)、
  [オプション](https://learn.microsoft.com/en-us/sql/relational-databases/system-catalog-views/sys-database-query-store-options-transact-sql)
- MySQL 8.4:
  [文サマリーテーブル](https://dev.mysql.com/doc/refman/8.4/en/performance-schema-statement-summary-tables.html)、
  [文ダイジェスト](https://dev.mysql.com/doc/refman/8.4/en/performance-schema-statement-digests.html)。
  これらに記載のない点は、[MySQL](#mysql) に挙げたサーバーで確認しました。
- Oracle 19c:
  [`V$SQLSTATS`](https://docs.oracle.com/en/database/oracle/oracle-database/19/refrn/V-SQLSTATS.html)、
  [`V$SQLAREA`](https://docs.oracle.com/en/database/oracle/oracle-database/19/refrn/V-SQLAREA.html)、
  [ライセンス](https://docs.oracle.com/en/database/oracle/oracle-database/19/dblic/Licensing-Information.html)。
  値がいつ数え直しになるかは記載がないため、[Oracle](#oracle) に挙げたサーバーで確認しました。
