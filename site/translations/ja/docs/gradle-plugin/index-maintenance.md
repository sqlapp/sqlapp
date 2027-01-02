# 索引メンテナンス {#index-maintenance}

索引メンテナンスは、データベースの索引の断片化を測り、しきい値に従って索引ごと(パーティション
分割された索引ではパーティションごと)に `REORGANIZE` または `REBUILD` を実行します。メンテナンス
ポリシーファイルの `indexes` セクションで設定し、ほかの種類のメンテナンスと一緒に
`planMaintenance` と `applyMaintenance` で実行します。すべての種類が共有するタスク、実行記録、
承認済みの計画については[パーティションメンテナンス](partition-maintenance.md)を参照してください。
複数の種類を適用するとき、索引は最後に実行するので、行パージの後に、それで必要になった再構築が
続きます。

既定ではオンラインで再構築しますが、短時間のメタデータロックでブロックや待ちが生じる場合があります。可能なら
再開可能な方法で実行します。オフラインの再構築は、`allowedOperations` に
`INDEX_REBUILD_OFFLINE` があるときだけ実行します。索引メンテナンスは索引の定義を変えません。
`FILLFACTOR`、`PAD_INDEX`、`DATA_COMPRESSION` を指定することはありません。

対応データベース: SQL Server 2005 以降、Azure SQL Database、Azure SQL Managed Instance、
[PostgreSQL 10 以降](#postgresql)、[AlloyDB 15〜17](#alloydb)、[EDB Postgres Advanced Server 14〜17](#edb-postgres-advanced-server)、[Db2 for Linux, UNIX and Windows 11.5 以降](#db2)、[Oracle 18c 以降](#oracle)、[MySQL 5.7以降](#mysql)、[MariaDB 10.5以降](#mariadb)、[SAP ASE 15.7 以降](#sap-ase)、[Informix](#informix)、[Firebird 4.0以降](#firebird)、[SQLite 3.37 以降](#sqlite)。SQL Server 2000 と、PostgreSQL をもとにしたその他の製品を含む
ほかのデータベースは `UNSUPPORTED` と報告します。設計は
[データベースのメンテナンス](../development/maintenance.md#index-maintenance)にあります。

## SQLite {#sqlite}

SQLite 3.37 以降では、`REINDEX` でインデックスを1つずつ再構築します。`PRIMARY KEY` と `UNIQUE` 制約のインデックスも対象です。
断片化は、`dbstat` から読み取ったインデックスのページの未使用率です。ファイル内のページの並び順は測定しません。

```yaml
indexes:
  - id: all-indexes
    rebuildFrom: 30
    rebuild:
      online: OFF
```

- **`INDEX_REBUILD_OFFLINE` を許可してください。** `REINDEX` はデータベースへの書き込みをすべて止めるため、オンラインの
  再構築はありません。既定の `online: REQUIRED` では、再構築をすべて見送ります。
- SQLite に `REORGANIZE` はありません。`rebuildFrom` 未満では何もしません。
- `dbstat` は SQLite のコンパイルオプションで、SQLite JDBC ドライバーでは有効です。使えない場合は、表を指定して
  `strategy: REBUILD` を使います。
- `WITHOUT ROWID` 表の主キーは表そのものなので、再構築しません。
- 実行ロックは JVM 内で保持します。ほかの書き込みを待つ時間は、`lockTimeout` と `statementTimeout` の短い方までです。
  実行中の `REINDEX` に時間制限はありません。

接続した(attach)データベースも含め、SQLite 3.55.0 のプロセス内実行でテスト済みです。

## MySQL {#mysql}

MySQL 5.7以降では、既存のplanMaintenance/applyMaintenanceフローで明示的に表全体を
再構築できます。対象表とstrategyのREBUILDを明示してください。閾値方式と測定専用の設定は
拒否します。永続・非パーティションInnoDB表ごとに、索引名がnullのTABLE項目を1件作ります。
断片化率、ページ数、密度は不明/nullのままで、DATA_FREEから断片化率を推測しません。
追加タスクや新しい必須設定はありません。

```yaml
indexes:
  - id: selected-tables
    tables: [app.orders]
    strategy: REBUILD
```

オンラインではALTER TABLE ... FORCE, ALGORITHM=INPLACE, LOCK=NONEを使います。
FULLTEXTなどの未対応形状では、ロックを強めたりCOPYに切り替えたりせず失敗します。
rebuild.online: OFFではEXCLUSIVEロックを使い、INDEX_REBUILD_OFFLINEの許可が必要です。
オンラインでも短時間のメタデータロックは発生します。REORGANIZE、再開可能な再構築、
SQL Server固有の調整設定には対応しません。他のエンジン、ビュー、パーティション表、
同名のセッション一時表は拒否します。ASCII、引用符を要する記号、日本語のような大小文字を
持たないUnicode名と、auxなどの予約ファイル名接尾辞に対応します。アクセント付きラテン文字、
ギリシャ文字、キリル文字など、InnoDBが圧縮した大小文字対応形式で保持する識別子は未対応です。
これらの名前を明示的に選ぶと、IDを推測せず検証エラーにします。

InnoDB表IDの取得にはPROCESS、対象表にはメタデータの可視性と、サーバーが判定する実効的な
ALTER/CREATE/INSERT権限が必要です。2つの一括クエリでIDと適格性を読み取り、5.7では
INNODB_SYS_TABLES、8.0以降ではINNODB_TABLESを使います。各変更の直前にIDを再確認し、
SHOW CREATE TABLEで同名一時表を拒否します。カタログではセッションの同名一時表を特定できない
ため、この操作ごとの問い合わせが必要です。DDLの実効権限はサーバーが確認し、権限不足・
ロック・SQLエラーは失敗として記録します。

既存の承認済み計画、協調ロック、時間予算を使います。接続先を1サーバーに固定し、外部DDLを
調整してください。ID検査は楽観的で、アドバイザリロックはアプリケーションのDDLを排除しません。
DDLは暗黙にコミットされ、原子的DDLを持たない5.7も同様です。タイムアウト・接続切断・クラッシュ
では結果が不確実な場合があるため、再試行前にサーバーと実行記録を調べてください。5.7は索引専用の
セッション制御でメタデータロックとJDBCの実行タイムアウトを使い、8.0以降は既存のセッション制御を
維持します。セッション設定は復元します。処理全体のロールバック、自動再試行、レプリケーション・
フェイルオーバーの検証、独立した統計情報更新は含みません。Aurora MySQL、TiDB、OceanBaseは
自動的に有効にせず、MariaDBは専用実装を維持します。

2026-12-31に、使い捨てMySQL 5.7.44、8.0.46、8.4.13、9.7.4とConnector/J 26.10.0で
MySqlIndexMaintenanceDockerTestが成功しました。5.7.44と8.4.13はlower_case_table_names=1
でも確認しています。コマンドの計画、承認済み計画、オンライン/オフラインの許可、データと定義の保持、
引用符と日本語名、PROCESS/DDL権限不足、ANSI_QUOTES・NO_BACKSLASH_ESCAPESでの同名一時表、
ロック待ち、協調ロック、IDの変化、未対応の名前形式、ロックを強めないFULLTEXTオンライン失敗を
確認しました。5.7.0自体は単体テストとリゾルバーの確認だけです。運用DB、クラッシュ復旧、
レプリケーション、フェイルオーバーは実行していません。

ベンダー資料: [オンラインDDL](https://dev.mysql.com/doc/refman/8.4/en/innodb-online-ddl-operations.html)、
[ALTERの必要権限](https://dev.mysql.com/doc/refman/8.4/en/alter-table.html)、
[識別子のマッピング](https://dev.mysql.com/doc/refman/8.4/en/identifier-mapping.html)。

## MariaDB {#mariadb}

MariaDB 10.5以降では、明示的なInnoDB表全体の再構築に対応します。
索引ごとの論理断片化率は公開されていません。DATA_FREEは未使用の割り当て領域で、
共有表領域の値の場合もあります。断片化率やページ数を推測せず、次のように指定します。

```yaml
indexes:
  - id: rebuild-orders
    tables: [app.orders]
    strategy: REBUILD
```

既存データベースでは、既定の方式はFRAGMENTATIONのままです。REBUILDでは対象表を
明示し、minPageCount、reorganizeFrom、rebuildFrom、scanModeを指定できません。
測定値にかかわらず対応する単位を再構築します。MariaDBはREBUILDを必須とし、閾値方式の
ポリシーは検証エラーになります。永続・非パーティションInnoDB表の全索引とデータを、
索引名がnullのTABLE項目1件で表します。レポートの断片化率、ページ数、密度はnullです。
他のエンジン、パーティション、システムバージョン管理表、一時表は対象外で、
明示した未対応表は名前解決エラーになります。

オンラインではALTER TABLE ... FORCE, ALGORITHM=INPLACE, LOCK=NONEを実行し、
ネイティブ定義を保って表全体を1回だけ再構築します。索引ごとには繰り返しません。
オンライン非対応の構成はサーバーが拒否し、より強いロックで自動再試行しません。
オンラインDDLでも短時間のメタデータロックが必要で、lockTimeoutまで待つ場合があります。
rebuild.online: OFFではLOCK=EXCLUSIVEを使い、INDEX_REBUILD_OFFLINEの許可が必要です。
REORGANIZE、再開可能な再構築、SQL Server固有の調整には対応せず、必須の未対応指定は拒否します。

InnoDBの表ID取得にPROCESS、対象表のメタデータ可視性、実効的なALTER権限が必要です。
2つの一括カタログクエリでIDと対象条件を解決します。変更直前にIDを再確認し、
SHOW CREATE TABLEでセッションの同名一時表を拒否します。11.2より前のカタログでは
区別できず、一括取得の代替がないため、この確認だけは操作ごとに実行します。
ロールを含む実効ALTER権限はサーバーが確認し、権限不足やDDLエラーは成功扱いせずFAILEDに
記録します。既存の承認済み計画、実行ロック、記録、オフライン許可、時間制限を使います。
DDLは独立してコミットされ、タイムアウトや切断ではサーバー側の結果が不確定な場合があります。
再実行前に表と実行記録を確認してください。ジョブ全体のロールバックや自動再試行はありません。

単一サーバーに接続を固定し、完了まで外部DDLを調整してください。アドバイザリロックが
調整するのはsqlappの保守処理で、任意のDDLは排除しません。ID確認は楽観的な検査で、
比較と交換の原子的な保証ではありません。レプリケーション、Galera、フェイルオーバーは
今回の対応範囲では検証していません。オプティマイザー統計を独立して更新する操作は、
この索引再構築機能の対象外です。

2026-12-30の検証: MariadbIndexMaintenanceDockerTestが、Connector/J 4.0.0と
ローカルの10.5.29、11.4.14、11.8.10、12.1.2のコンテナー、および10.5.29の
lower_case_table_names=1で成功しました。コマンドでの計画・承認・適用、複数索引に対する
1回の処理、生成列・CHECK・一意制約、自動採番状態、引用が必要な日本語名、オンライン／
オフライン許可、PROCESS／ALTER不足、一時表、メタデータロックのタイムアウト、協調ロック、
IDの変化、一括カタログクエリ数を確認しています。厳密な10.5.0境界は単体テストのみで、
外部DBへの接続、クラッシュ、レプリケーション、フェイルオーバーの検証は行っていません。

ベンダー資料: [ALTER TABLE](https://mariadb.com/docs/server/reference/sql-statements/data-definition/alter/alter-table)、
[TABLESの指標](https://mariadb.com/docs/server/reference/system-tables/information-schema/information-schema-tables/information-schema-tables-table)。

## 最小の例 {#minimal-example}

```yaml
# maintenance.yaml
indexes:
  - id: all-tables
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
    maxDuration = 'PT2H'
}
```

このポリシーはすべてのユーザーテーブルを対象にします。1000 ページ以上の索引について、断片化が
10% 未満なら何もせず、10% 以上 30% 未満なら `REORGANIZE`、30% 以上なら `REBUILD` が必要です。
Standard のようにオンラインの再構築がないエディションでは、必要な再構築は `REORGANIZE` に
なります。2 時間を過ぎた後は索引の操作を始めず、再開可能な再構築はその時点で一時停止します。

## ポリシーの設定 {#policy-settings}

| 設定 | 既定値 | 意味 |
|---|---|---|
| `id` | 必須 | ほかのセクションを含め、ポリシーファイル全体で一意です。 |
| `tables` | すべてのユーザーテーブル | `table` または `schema.table`。スキーマのない名前は 1 つのテーブルに解決できる必要があります。1 つのテーブルが属せる索引ポリシーは 1 つだけです。 |
| `excludeTables` | なし | 除く名前。`*` をワイルドカードに使えます: `dbo.staging_*`、`*_archive`。スキーマのないパターンはテーブル名に一致します。何にも一致しないパターンは警告になります。 |
| `minPageCount` | `1000` | これより小さい索引のパーティションはメンテナンスしません。 |
| `reorganizeFrom` | `10` | `REORGANIZE` が必要になる断片化のパーセント。 |
| `rebuildFrom` | `30` | `REBUILD` が必要になる断片化のパーセント。`reorganizeFrom` 以上です。 |
| `scanMode` | `LIMITED` | `sys.dm_db_index_physical_stats` のモード: `LIMITED`、`SAMPLED`、`DETAILED`。ページ密度を測るのは `SAMPLED` と `DETAILED` だけです。 |
| `rebuild.online` | `REQUIRED` | `REQUIRED`: オフラインにはしません。オンラインにできないときは `offlineFallback` で決めます。`PREFERRED`: オンラインにできず、`INDEX_REBUILD_OFFLINE` が許可されていればオフライン、そうでなければ `offlineFallback`。`OFF`: 常にオフラインで、`INDEX_REBUILD_OFFLINE` が必要です。 |
| `rebuild.offlineFallback` | `REORGANIZE` | `REORGANIZE` または `SKIP`。 |
| `rebuild.resumable` | `PREFERRED` | `PREFERRED`: 可能なら再開可能。`REQUIRED`: 再開可能な方法で再構築できない索引は `UNSUPPORTED`。`OFF`。 |
| `rebuild.maxDop` | サーバーの設定 | `MAXDOP`、0 から 64。 |
| `rebuild.sortInTempdb` | `false` | `SORT_IN_TEMPDB = ON`。再開可能な再構築とは組み合わせられません。 |
| `rebuild.waitAtLowPriority` | 使わない | SQL Server 2014 以降のオンラインの再構築に使う `{ maxDuration: PT5M, abortAfterWait: SELF }`。`maxDuration` は分単位の整数です。`abortAfterWait` は `NONE`(既定)、`SELF`、`BLOCKERS`。 |
| `statementTimeout` | `PT2H` | 1 つの文の最長時間。`PT1S` から `P1D`。 |

しきい値は半開区間です。断片化がちょうど `rebuildFrom` なら再構築です。`resumable: REQUIRED` と
`sortInTempdb: true`、または `online: OFF` の組み合わせはエラーです。どのエラーも
`indexes[0].rebuildFrom` のようにその場所を示し、ファイル全体を拒否します。

次の索引はメンテナンスせず、それぞれ理由を付けて報告します: ヒープ、無効化された索引と仮想の索引、
メモリ最適化テーブル、列ストア、XML、空間などの特殊な索引。`ALLOW_PAGE_LOCKS = OFF` の索引は
再編成できません。`REORGANIZE` が必要なときは、可能ならオンラインで再構築し、できなければ
スキップします。

## SQL Server の各バージョンでできること {#what-each-sql-server-version-can-do}

| 機能 | 使えるようになったバージョン |
|---|---|
| `REORGANIZE`、`REBUILD`、1 つのパーティション | 2005 |
| オンラインの再構築 | Enterprise、Developer、Evaluation エディション、Azure SQL |
| `(max)` または `xml` のデータを持つ索引のオンラインの再構築 | 2012(`text`、`ntext`、`image` は不可) |
| 1 つのパーティションのオンラインの再構築、`waitAtLowPriority` | 2014 |
| 再開可能な再構築 | 2017。計算列や `timestamp` のキー列、LOB の付加列を持つ索引は不可 |

sqlapp は実行時にエディションとバージョンを読みます。機能が使えないときは、計画の各項目がその理由を
示します。

## PostgreSQL {#postgresql}

PostgreSQL でもポリシー、計画、適用は同じです。違いは次のとおりです。

- データベースに `pgstattuple` 拡張(`CREATE EXTENSION pgstattuple`)が、ユーザーに
  `pgstatindex` を実行する権限が必要です。権限は、たとえばロール `pg_stat_scan_tables` で
  与えます。足りないとき、計画は `VALIDATION_FAILED`、適用は `NOT_APPLIED` になります。
- 断片化は `pgstatindex` の `leaf_fragmentation`、ページ密度は `avg_leaf_density`、ページ数は
  索引全体の大きさです。`pgstatindex` は常に索引全体を読むので、`scanMode` を変えても結果は
  同じです。判定に使うのは断片化だけです。順序は整っていてもページの中身が少ない索引は、計画の
  ページ密度が低くなりますが、再構築されません。
- 再構築は PostgreSQL 12 以降で `REINDEX INDEX CONCURRENTLY` です。PostgreSQL 10 と 11 には
  ブロックする `REINDEX INDEX` しかなく、`INDEX_REBUILD_OFFLINE` を許可したうえで
  `online: PREFERRED` または `OFF` のときに実行します。
- `REORGANIZE` はありません。断片化が `reorganizeFrom` 以上 `rebuildFrom` 未満の索引は、理由を付けて
  `SKIPPED` にします。再開可能な再構築もありません。`maxDop`、`sortInTempdb`、
  `waitAtLowPriority` を設定したポリシーはエラーです。
- パーティション表は、そのすべてのパーティションを表します。`tables` にはパーティション表の名前を
  書きます。計画には、各パーティションの索引がそれぞれの名前で並びます。
- 保守するのは有効な B-tree 索引だけです。ほかの索引方式、排他制約の索引、無効な索引は
  `EXCLUDED` と報告します。
- ユーザーは表の所有者であるか、PostgreSQL 17 以降では表の `MAINTAIN` 権限を持つ必要があります。

`REINDEX INDEX CONCURRENTLY` は、先に始まったトランザクションを待ちます。`statementTimeout` やロックの
タイムアウトなどで失敗すると、PostgreSQL は元の索引を残し、末尾が `_ccnew` または `_ccold` の
無効な索引も残します。sqlapp は次の計画でそれを `EXCLUDED` と報告し、削除はしません。
`DROP INDEX CONCURRENTLY` で削除してください。

## AlloyDB {#alloydb}

AlloyDB の動作は [PostgreSQL](#postgresql) と同じで、対応するすべてのバージョンでオンラインで再構築
します。スキーマ `google_ml` の表は、AlloyDB の拡張のものなので、対象に選びません。
ScaNN 索引は、B-tree 以外のほかの索引と同じく `EXCLUDED` と報告します。AlloyDB Omni 15.17.0、
16.8.0、17.9.0 で試験済みです。マネージドの Google Cloud AlloyDB では試験していません。

## EDB Postgres Advanced Server {#edb-postgres-advanced-server}

EDB Postgres Advanced Server の動作は [PostgreSQL](#postgresql) と同じで、対応するすべてのバージョンで
オンラインで再構築します。スキーマ `sys` の表は製品のものなので、対象に選びません。Oracle 互換モードの
14.18、15.13、16.9、17.5 で試験済みです。バージョン 18 は試験していないため、`UNSUPPORTED` と報告します。

## Db2 for Linux, UNIX and Windows {#db2}

Db2 11.5 以降でも、ポリシー、計画、適用は同じです。数値は `REORGCHK` のもので、Db2 がカタログの
統計から計算します。そのため、**索引の統計が最新であることが必要です**。Db2 の既定である自動の
`RUNSTATS` で足ります。統計がない索引は、`not measured` として `EXCLUDED` になります。

- 断片化は、`F7`(削除済みの印が付いた行識別子)、`F8`(空のリーフページ)、および `REORGCHK` が
  `F5` に印を付けたときだけ加えるリーフページの未使用部分(100 - `F5`)のうち、最も大きい値です。
  ページ密度は `F5`、ページ数はリーフページの数です。`scanMode` を変えても結果は同じです。
- `REORGANIZE` は `REORG INDEX ... CLEANUP ALL` です。削除済みの項目を取り除き、空のページを
  解放します。
- **再構築は表のすべての索引が対象です**。Db2 には索引を1つだけ再構築する方法がないためです。
  `REORG INDEXES ALL` を使い、データパーティションでは `ON DATA PARTITION` を付けて、その
  パーティションの分割された索引をすべて再構築します。実行は1回で、ほかの索引の結果には
  `covered by the statement of ...` と表示します。何も必要としない索引も一緒に再構築されます。
  単独で再構築できるのは、パーティション表の分割されていない索引だけです。
- オンラインの再構築は `ALLOW WRITE ACCESS`、`online: OFF` では `ALLOW NO ACCESS` を使います。
  再開可能な再構築はありません。`maxDop`、`sortInTempdb`、`waitAtLowPriority` を設定した
  ポリシーはエラーです。
- 表の操作が終わると、`RUNSTATS ... FOR SAMPLED DETAILED INDEXES` を1回実行して、変更した索引の
  統計を更新します。更新しないと、次の計画が古い数値を見て、もう一度再構築してしまいます。
  `maxDuration` を使い切っていても実行します。表と列の分布の統計は残ります。失敗すると、索引の
  保守は済んでいても実行は `FAILED` になります。次の適用の前に `RUNSTATS` を実行してください。
- 計画と記録のパーティション番号は、`DATAPARTITIONID` + 1 です。
- 多次元クラスタリング(MDC)表、挿入時刻クラスタリング(ITC)表、列編成表の索引と、XML 索引、
  拡張索引は `EXCLUDED` と報告します。ただし、表を再構築すると、その表の XML 索引と拡張索引も
  再構築されます。

ユーザーには、表の `CONTROL`、または権限 `SQLADM`、`DBADM`、`SYSMAINT`、`SYSCTRL`、`SYSADM` の
いずれかが必要です。確認するのはサーバーで、足りないと各操作が `SQL2214N` で `FAILED` になります。
`DBADM` のないユーザーで使うときは、管理者がデータベースごとに一度だけ次を実行しておく必要が
あります。Db2 が初回の利用時に表スペースを作るためです。

```sql
CALL SYSPROC.REORGCHK_IX_STATS('T', 'USER');
-- Db2 12.1 and later, for the run lock:
BEGIN DECLARE H VARCHAR(128); CALL DBMS_LOCK.ALLOCATE_UNIQUE('sqlapp', H); END
```

Db2 Community 11.5.8 と 12.1.5 で確認しました。Db2 for z/OS と Db2 for i には対応していません。

## Oracle {#oracle}

Oracle 18c(12.2.0.2)以降でも、ポリシー、計画、適用は同じです。Oracle で索引を正確に測る方法は
`ANALYZE INDEX ... VALIDATE STRUCTURE` だけで、実行中は表を変更できません。そこで sqlapp は、項目に
必要な領域をオプティマイザ統計から見積もります。そのため、**表と索引の統計が最新であることが必要です**。
ほとんどの表では、Oracle の自動統計収集で足ります。大量に削除したあとは、計画の前に
`DBMS_STATS.GATHER_TABLE_STATS` を実行してください。

- 断片化は、再構築で減らせるリーフブロックの割合(%)です。50 以上のときだけ報告し、それ未満は 0 と
  します。ランダムなキーの索引は 70% ほど埋まっているのが普通で、再構築しても効果が続かないためです。
  ページ密度はリーフブロックの使用率の見積もり、ページ数はリーフブロックの数です。`scanMode` を変えても
  結果は同じです。
- `REORGANIZE` は `COALESCE` です。表の変更を止めずにリーフブロックをまとめます。既定のしきい値では、
  対象になった索引は再構築します。代わりに `COALESCE` を使うには `rebuildFrom: 100` を設定します。
- 再構築は `REBUILD ONLINE` です。Standard Edition など、オンラインの索引作成がないエディションでは、
  ポリシーがオフラインの再構築を許していなければ `COALESCE` を使います。再開可能な再構築はありません。
  `maxDop`、`sortInTempdb`、`waitAtLowPriority` を設定したポリシーはエラーです。
- 索引のパーティションとサブパーティションは、1つずつ計画して保守します。計画と記録での番号は、
  そのオブジェクト ID です。
- `COALESCE` のあとは、`DBMS_STATS.GATHER_INDEX_STATS` で変更した索引の統計を更新します。更新しないと、
  次の計画が古い数値を見てしまうためです。再構築では Oracle が統計を更新します。
- 統計がないかロックされている索引、圧縮された索引、索引構成表の索引は、`not measured` として
  `EXCLUDED` になります。Oracle は、既定ではハッシュサブパーティションの統計を集めません。
  `GRANULARITY => 'ALL'` を使ってください。`strategy: REBUILD` のポリシーなら、このような索引も
  測らずに再構築します。
- ビットマップ索引、ドメイン索引、クラスタ索引、索引構成表そのものの索引と、使用不可の索引は `EXCLUDED`
  です。一時表は対象に選びません。

`REBUILD ONLINE` は、表で開いているトランザクションを無制限に待ちます。この待ちは `statementTimeout` でも
`DDL_LOCK_TIMEOUT` でも終わりません。そこで sqlapp は、先に表の共有ロックを取得してすぐ解放します
(`LOCK TABLE ... IN SHARE MODE WAIT`)。同じトランザクションを、ロックタイムアウトまでに限って待つためです。
ロックを取得できないと、操作は `ORA-00054` で `FAILED` になり、索引は変わりません。その間、表の変更が待たされる
ことがあります。ロックの解放後に始まったトランザクションが、再構築を遅らせる可能性は残ります。

ユーザーには、索引の所有者であるか、`ALTER ANY INDEX` が必要です。ほかの所有者の索引の統計を更新するには
`ANALYZE ANY` も必要です。確認するのはサーバーで、権限が足りないと操作は `FAILED` になります。

Oracle Database 18c XE と Oracle AI Database 26ai Free(23.26.4)で確認しました。Standard Edition では
試験していません。

## SAP ASE {#sap-ase}

SAP ASE 15.7 以降でも、ポリシー、計画、適用は同じです。

- 断片化は、索引のページのうち項目に使われていない割合(%)で、`derived_stat(..., 'space utilization')` から
  求めます。索引のフィルファクターが項目に残す領域の半分未満しか使われていないときだけ報告し、それ以外は 0 と
  します。ページ密度はこの領域使用率です。`scanMode` を変えても結果は同じです。
- 再構築は `REORG REBUILD table index` です。常にオンラインで動くため、`online: OFF` はエラーです。
  `maxDop`、`sortInTempdb`、`waitAtLowPriority` を設定したポリシーもエラーです。再開可能な再構築はありません。
- ASE には、ここで使える `REORGANIZE` がありません。試験では、`REORG RECLAIM_SPACE` を実行しても索引のページは
  減りませんでした。`reorganizeFrom` 以上 `rebuildFrom` 未満の索引は `SKIPPED` です。
- ローカル索引のパーティションは、1つずつ計画して再構築します。計画と記録での番号は、そのパーティション ID です。
- **オールページロックの表は保守しません**。ASE が `REORG` を拒否するためです。これは既定のロック方式なので、
  索引が `other index` として `EXCLUDED` になったときは、ロック方式を確認してください。そのような索引は作り直すか、
  `ALTER TABLE ... LOCK DATAROWS` で表を変更してください。
- 名前に `]` を含む索引も `EXCLUDED` です。`REORG` がその索引を見つけられないためです。

測定と再構築のどちらにも、表の所有者であるか、`sa_role` が必要です。それ以外の表の索引は、`not measured` として
`EXCLUDED` になります。

16.0 SP03 PL02 で確認しました。ラウンドロビンのパーティションも含みます。セマンティックパーティションには、
試験用サーバーにないライセンスが必要です。15.7 では実行していません。

## Informix {#informix}

Informix でも、ポリシー、計画、適用は同じです。実行するのは SQL 管理 API の `index repack shrink` で、
`sysadmin:task(...)` として呼び出します。

- 断片化は、サーバーの現在の数値から見積もります。`UPDATE STATISTICS` は不要です。使うのは、表の行数、索引の
  ページ数、**キーの最大長**です。すべてのキーが最大長だとしても空いたままになるページの割合(%)を断片化とします。
  50 以上のときだけ報告し、それ未満は 0 とします。ページ密度はその残りです。`scanMode` を変えても結果は同じです。
- 列の最大長より短いキーや、重複したキーに必要な領域は、この仮定より小さくなります。そのため、`VARCHAR` 列の
  索引では、実際の空きが計画の表示より多いことがあります。その場合は、表を明示した `strategy: REBUILD` を
  使ってください。
- 断片化された索引(複数のパーティションを持つ索引)は、全パーティションで 1 つの項目です。
- repack は常にオンラインで動くため、`online: OFF` はエラーです。`maxDop`、`sortInTempdb`、`waitAtLowPriority` を
  設定したポリシーもエラーです。`REORGANIZE` と再開可能な再構築はありません。
- 大量に削除した直後は、削除した項目がサーバーにまだ残っていて、最初の repack で減るページが少ないことがあります。
  残りは次の実行で減ります。値の種類がとても少ない索引は、見積もりより大きいままになることがあります。
  パーティションは、最初のエクステントより小さくなりません。
- 関数索引、ほかのアクセスメソッドの索引、無効な索引は `EXCLUDED` です。不透明型の列の索引は、`not measured` として
  `EXCLUDED` になります。

repack は、表で開いているトランザクションを無制限に待ちます。この待ちは `statementTimeout` でも終わりません。
その間も、ほかのセッションは表を読み書きできます。そこで sqlapp は、先に表の共有ロックを取得してすぐ解放します。
同じトランザクションを、ロックタイムアウトまでに限って待つためです。ロックを取得できないと、操作は `FAILED` になり、
索引は変わりません。ロックの解放後に始まったトランザクションが、repack を遅らせる可能性は残ります。

ユーザーには SQL 管理 API の利用権限が必要です。`informix` のような DBSA グループのメンバーか、データベース
`sysadmin` への `CONNECT` と、`sysadmin:task('grant admin', ...)` による権限を持つユーザーです。計画はどのユーザーでも
できます。接続には `DELIMIDENT=Y` と、ログを取るデータベースが必要です。

12.10.FC12W1、14.10.FC9W1、15.0.1.0.3 で確認しました。

## Firebird {#firebird}

Firebird 4.0 以降でも、ポリシー、計画、適用は同じです。実行するのは `ALTER INDEX ... ACTIVE` で、有効な索引を
再構築します。テーブル名はスキーマなしで書きます。

- **一意索引と、主キー、一意キー、外部キーの索引は `EXCLUDED` です。** 4.0.2 と 5.0.0 では、再構築が失敗すると、
  カタログでは有効と表示されたまま、次に再構築が成功するまで索引が使われません。このとき一意索引では、サーバーが
  重複したキーを受け入れます。外部キーでは、その後のテーブルの変更で、データベースが内部整合性エラーで停止します。
- それ以外の索引では、再構築のトランザクションでテーブルを予約します。テーブルを変更したほかのトランザクションが
  開いたままのときは、索引に触れる前に、ロックタイムアウトで `FAILED` になります。ディスク不足など、ほかの理由で
  再構築が失敗したときは、もう一度実行してください。成功するまで、問い合わせはその索引を使いません。
- 数値は `gstat -i` のもので、接続のログイン情報を使ってサービスマネージャーから読み取ります。断片化は、ページの
  半分未満しか使われていないとき 100 からページ密度を引いた値で、それ以外は 0 です。サーバーは密度を 20 パーセント
  刻みで報告します。`scanMode` を変えても結果は同じです。
- 削除した行の項目は、ガベージコレクションで消えるまで使用中と数えます。テストでは、昇順の索引のページは
  ガベージコレクションのときに結合されました。そのため、再構築が必要になるのは主に降順の索引です。
- オンラインの再構築はありません。`rebuild: {online: PREFERRED}` または `OFF` を指定し、`INDEX_REBUILD_OFFLINE` を
  許可してください。再構築中も問い合わせは続けられますが、テーブルの変更は待ちます。`REORGANIZE` はなく、`maxDop`、
  `sortInTempdb`、`waitAtLowPriority` はエラーです。
- gstat で選べるのは、名前が ASCII の英数字、`_`、`$` だけのテーブルです。ポリシーにほかの名前があるか、索引を持つ
  テーブルが 100 を超えるときは、データベースのすべての索引を読み取ります。

計画には、システム権限の `USE_GSTAT_UTILITY` と `IGNORE_DB_TRIGGERS` が必要です。SYSDBA はこれらを持っています。
再構築には、テーブルを変更する権限が必要です。接続は Jaybird ドライバーのものに限ります。Firebird 3.0 は、ロック
タイムアウトと実行ロックに 4.0 が必要なため、対応していません。

4.0.2 と 5.0.0 で確認しました。

## 計画 {#planning}

`planMaintenance` は計画の `indexes` セクションを書きます。ポリシーごとに状態、テーブル、問題を、
索引のパーティションごとに測った断片化、ページ数、ページ密度、操作(`NONE`、`REORGANIZE`、
`REBUILD`、`EXCLUDED`、`SKIPPED`、`UNSUPPORTED`、`INVALID`)、再構築がオンラインか、再開可能か、
代わりの操作、一致した規則と理由を書きます。計画は、スキャンモードごとにすべてのテーブルを
1 つの文で測ります。

| 計画の状態 | 意味 |
|---|---|
| `CHANGES` | 操作の必要な索引が少なくとも 1 つあります。 |
| `NO_CHANGE` | 操作の必要な索引はありません。 |
| `UNSUPPORTED` | データベースに索引メンテナンスがありません。 |
| `VALIDATION_FAILED` | テーブルが見つからないかあいまい、テーブルが 2 つの索引ポリシーに入っている、設定が矛盾している、ユーザーに `VIEW DATABASE STATE`(2022 以降では `VIEW DATABASE PERFORMANCE STATE` でも可)がない、または測定結果が索引のパーティションごとに 1 行ではありません。 |

ポリシーが `UNSUPPORTED` または `VALIDATION_FAILED` のとき、タスクは計画を書いた後に失敗します。
`failOnProblems = false` のときは失敗しません。

## 適用 {#applying}

`applyMaintenance` はテーブルごとに次を行います。

1. パーティションメンテナンスと行パージが共有する、テーブルの実行ロックを取ります。ほかの実行が
   ロックしているテーブルは `DEFERRED_CONCURRENT` です。
2. テーブルの `ALTER` 権限を確かめてから、索引を測り直して判定し直します。
3. `approvedPlanFile` があれば、承認より重い操作(`REORGANIZE` が承認された索引の `REBUILD`、
   または計画になかった索引)を `NOT_APPROVED` として拒否します。軽い操作は実行します。
4. 開始を記録し、各操作をポリシーの `statementTimeout` で、それぞれ別の文で実行します。

`maxDuration` は適用全体を制限します。それを過ぎた後は索引の操作を始めません。再開可能な再構築の
`MAX_DURATION` は、残り時間と `statementTimeout` の小さい方を分単位にしたものです。そこに達した
再構築はロールバックではなく一時停止して `DEFERRED_BUDGET` になり、後の実行が再開します。

以前の sqlapp の実行が記録した一時停止中の再開可能な再構築は、索引にまだ再構築が必要なら再開し、
不要なら中止します。sqlapp が始めたものではない一時停止中の再構築は `EXCLUDED` と報告し、
手を付けません。一時停止を記録する前に実行がクラッシュした再構築もこれに含まれます。そのような
再構築は自分で再開または中止してください。

| 状態 | タスクを失敗にするか | 意味 |
|---|---|---|
| `APPLIED` | いいえ | 操作を実行しました。 |
| `NO_CHANGE` | いいえ | 索引に操作は不要か、操作をスキップしました。 |
| `EXCLUDED` | いいえ | メンテナンスしない索引です。理由を参照してください。 |
| `NOT_ALLOWED` | いいえ | 再構築がオフラインで、`INDEX_REBUILD_OFFLINE` が許可されておらず、代わりの操作もありません。 |
| `NOT_APPROVED` | いいえ | ポリシーまたは操作が承認済みの計画にありません。 |
| `DEFERRED_CONCURRENT` | いいえ | ほかの実行がテーブルのロックを持っています。 |
| `DEFERRED_BUDGET` | いいえ | `maxDuration` を使い切ったか、再開可能な再構築が一時停止しました。 |
| `UNSUPPORTED` | いいえ | データベースまたは索引が、ポリシーが求めることをできません。 |
| `VALIDATION_FAILED` | はい | ポリシーにエラーがあります。 |
| `NOT_APPLIED` | はい | 確認に失敗しました: 読み取り専用のデータベース、権限、または承認済みの計画とは別のデータベース。 |
| `FAILED` | はい | 文が失敗しました。ほかの索引とテーブルは引き続き実行します。 |

## 実行記録 {#run-records}

索引メンテナンスは、ほかの種類の記録と並べて、適用の実行ディレクトリに書きます。

```text
maintenance/runs/20261225T030000Z-<run id>/
  run.json                   # the run; its indexes section has every result
  indexes-<object id>.json   # one table: STARTED with the decisions, then the results
```

記録には、測定結果付きの判定、実行した文、それぞれにかかった時間、失敗したときの SQLSTATE が
入ります。一時停止した再構築については、サーバーが付けた開始時刻も入ります。

## Java とコマンドの API {#java-and-command-apis}

`PlanMaintenanceCommand` と `ApplyMaintenanceCommand` が `indexes` セクションを実行します。
詳しい結果は `getIndexResults()` と `getIndexResult()` が返します。コマンドの下では、
`IndexMaintenance.plan` が接続上でポリシーを計画し、`IndexPlanner.decide` がデータベースに
アクセスせずに 1 つの測定済みの索引について判定し、`IndexApplier.apply` が適用します。必要なら
独自の `IndexRunRecorder` を渡せます。Dialect は `Dialect.createIndexMaintenanceSupport()` を
提供します。
