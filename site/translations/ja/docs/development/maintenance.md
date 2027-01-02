# データベースのメンテナンス: パーティション、行パージ、索引、統計を 1 つのワークフローで {#database-maintenance-one-workflow-for-partitions-row-purge-indexes-and-statistics}

状態: 提案(2026-12-24)。フェーズ 1 は、[フェーズ](#phases)が後に回した部分を除いて実装済みです
(2026-12-25): `partitions` セクションを持つ `maintenance.yaml`、パーティションのタスクに代わる
`planMaintenance` と `applyMaintenance`、最初の共通の型です。フェーズ 2 も実装済みです
(2026-12-25): PostgreSQL と H2 の `rowPurge` セクションです。[行パージのガイド](../gradle-plugin/row-purge.md)
を参照してください。フェーズ 3 も実装済みです(2026-12-25): SQL Server 2005 以降と Azure SQL の
`indexes` セクションです。[索引メンテナンスのガイド](../gradle-plugin/index-maintenance.md)と
[実装上の注記](#index-implementation-notes)を参照してください。フェーズ 5 も実装済みです
(2026-12-26): `RUN_RECORD_DELETE` を使う `housekeeping` セクション、ホスト単位の
`.maintenance.lock`、サマリーの `attentionRequired` です。フェーズ 4 も実装済みです
(2027-01-01): SQL Server と PostgreSQL の `statistics` セクションです。
[統計メンテナンスのガイド](../gradle-plugin/statistics-maintenance.md)と
[実装上の注記](#statistics-implementation-notes)を参照してください。この文書の残りはまだ実装されていません。

この仕様は、sqlapp の運用メンテナンス機能を 1 つのワークフロー
`planMaintenance` / `applyMaintenance` と 1 つのポリシーファイルにまとめます。あわせて、
断片化に応じて `REORGANIZE` と `REBUILD` を切り替える索引メンテナンス、統計メンテナンス、
sqlapp 自身の実行記録の後片付けを追加します。新しい種類は SQL Server から始めます。共通モデルは
他のデータベースにも広げられる形にします。

[パーティションメンテナンスのガイド](../gradle-plugin/partition-maintenance.md)、
[行パージのメンテナンス](row-purge-maintenance.md)、
[パーティションの引退](partition-retirement.md)、
[設計原則](design-principles.md)の上に作ります。

## 決定事項 {#decisions}

2026-12-24 に合意した内容です。

- **ワークフローは 1 つ。** `planMaintenance` と `applyMaintenance` が
  `planPartitionMaintenance` と `applyPartitionMaintenance` を置き換えます。計画していた
  `planRowPurge` と `applyRowPurge` のタスクは追加しません。行を削除した後に索引を再構築したい
  利用者は、正しい順に並べて予約する必要がある 2 つのタスクではなく、1 つのタスクを実行します。
- **ポリシーファイルは 1 つ。** `maintenance.yaml` に、メンテナンスの種類ごとのセクションを置きます。
- **SQL Server から始める。** 索引と統計のメンテナンスは SQL Server から始めます。共通モデルには
  SQL Server 固有の用語を入れないので、他の Dialect は Dialect のインターフェースを実装するだけで
  追加できます。
- **テーブルのロックは全種類で 1 つ。** 同じテーブルに対するパーティションの DDL、行の削除、
  索引のメンテナンス、統計の更新は互いに排他します。

2026-12-26 に合意した内容です。

- **読み取りのみの検査は別のタスク。** 何も変更しない予防的な検査はメンテナンスの種類ではなく、
  `maintenance.yaml` にセクションを持ちません。`checkDatabaseHealth` が受け持ちます。
  [データベースの健全性検査](database-health-check-design.md)を参照してください。ワークフローを 1 つに
  する理由である種類の順序は、検査には当てはまりません。

## メンテナンスの種類 {#kinds-of-maintenance}

| 種類 | YAML のセクション | 変更するもの | 最初の対象データベース |
|---|---|---|---|
| パーティション | `partitions` | パーティションの DDL: 作成、切り離し、退避、削除、デフォルトパーティションからの行の移動 | 既存: PostgreSQL、MySQL、MariaDB、SQL Server、Oracle、SAP HANA、Db2、Informix、ClickHouse、Vertica |
| 行パージ | `rowPurge` | 期限切れの行を分割して `DELETE` | [行パージのメンテナンス](row-purge-maintenance.md)の仕様のとおり |
| 索引 | `indexes` | 断片化に応じた `ALTER INDEX ... REORGANIZE` または `REBUILD`、または明示的な表全体の再構築 | SQL Server 2005以降、PostgreSQL 10以降、Db2 LUW 11.5以降、Oracle 18c以降、MySQL 5.7以降とMariaDB 10.5以降（明示的なInnoDB再構築）、SAP ASE 15.7以降、Informix、Firebird 4.0以降 |
| 統計 | `statistics` | 変更が多い統計の `UPDATE STATISTICS`、`ANALYZE`、`DBMS_STATS`、または `RUNSTATS` | SQL Server 2008 R2 SP2、2012 SP1 以降、PostgreSQL 10 以降、AlloyDB 15〜17、EDB EPAS 14〜17、Oracle 18c 以降、Db2 LUW 11.5 以降 |
| 後片付け | `housekeeping` | ローカルの実行記録ディレクトリから古い sqlapp の実行記録を削除 | すべてのデータベース(ローカルファイルのみ) |

1 回の apply の中では、種類は常に次の順に実行します。

1. パーティション
2. 行パージ
3. 索引
4. 統計
5. 後片付け

断片化を測る前に行を削除し、統計を選ぶ前に索引を再構築するので、各手順はそれより前の手順の結果に
対して動きます。後片付けは、その実行が書いたばかりの記録を読むので最後に実行します。

この仕様の対象外で、後のフェーズの候補とするもの:

- IDENTITY とシーケンスの枯渇検査(読み取りのみ)
- 信頼されていない制約の再検証(`WITH CHECK CHECK CONSTRAINT`、`VALIDATE CONSTRAINT`)
- 領域の回収(`VACUUM`、`OPTIMIZE TABLE`、`SHRINK SPACE`、ヒープの再構築)
- 無効になったオブジェクトの再コンパイル
- 使われていない索引と重複索引の報告(自動では削除しない)
- 整合性の検査(`DBCC CHECKDB`、`amcheck`)と容量の監視
- PostgreSQL のトランザクション ID 周回の監視と `VACUUM FREEZE`

この一覧のうち読み取りのみの検査は、ここではなく
[データベースの健全性検査](database-health-check-design.md)で設計します。

## 最小の例 {#minimal-example}

`maintenance.yaml`:

```yaml
partitions:
  - id: events-monthly
    table: dbo.events
    interval: MONTH
    timeZone: Asia/Tokyo
    ahead: 3
    retention:
      months: 12

rowPurge:
  - id: audit-log
    table: dbo.audit_log
    column: created_at
    timeZone: Asia/Tokyo
    retention:
      days: 90
    action: DELETE

indexes:
  - id: all-indexes

statistics:
  - id: all-statistics
```

`build.gradle`:

```groovy
planMaintenance {
    dataSource {
        jdbcUrl = providers.environmentVariable('SQLAPP_JDBC_URL')
        username = providers.environmentVariable('SQLAPP_DB_USER')
        password = providers.environmentVariable('SQLAPP_DB_PASSWORD')
    }
    policyFile = file('maintenance.yaml')
    outputFile = layout.buildDirectory.file('maintenance/plan.json')
}

applyMaintenance {
    dataSource {
        jdbcUrl = providers.environmentVariable('SQLAPP_JDBC_URL')
        username = providers.environmentVariable('SQLAPP_DB_USER')
        password = providers.environmentVariable('SQLAPP_DB_PASSWORD')
    }
    policyFile = file('maintenance.yaml')
    allowedOperations = ['ROW_DELETE']
}
```

このファイルで `applyMaintenance` は、足りないパーティションを作成し、期限切れの監査行を削除し、
断片化した索引をオンラインで再編成または再構築し、古くなった統計を更新します。パーティションの
切り離しやテーブルのオフライン化は行いません。それらの操作は `allowedOperations` に含まれていない
ためです。

## ポリシーファイル {#policy-file}

- ルートには `partitions`、`rowPurge`、`indexes`、`statistics`、`housekeeping` の
  セクションと、任意の `formatVersion`・`enabled`（真偽値、既定は `true`）を置きます。
  セクションは少なくとも 1 つが必要です。未知のキーはエラーです。
- ルートに `enabled: false` を設定すると、ファイル内の定義を削除やコメントアウトせずに
  すべてのセクションを一時的に無効化できます。`planMaintenance` / `applyMaintenance` は
  ファイル全体の検証（ID の一意性を含む）を行ったうえで、データベースに接続せず処理を
  スキップします。
- `housekeeping` 以外の各セクションは、空でないポリシーのリストです。`housekeeping` は
  1 つのマッピングです。
- 各ポリシー項目（`partitions[*]`、`rowPurge[*]`、`indexes[*]`）および `housekeeping` にも
  任意の `enabled` 真偽値（既定は `true`）を指定できます。無効化された項目も検証は行われますが、
  `planMaintenance` / `applyMaintenance` ではスキップされ、ログおよび適用サマリー
  （`disabledPolicies`）に記録されます。セクション内のすべてのポリシーが無効な場合、その
  セクションはデータベースに接続せずスキップされます。
- すべてのポリシーに `id` があります。ID はファイル全体で一意なので、計画、記録、報告は種類を
  付けずにポリシーを名指しできます。
- `partitions` の各項目のキーは、現在の `partition-policies.yaml` の `policies` リストの
  項目とまったく同じです。`rowPurge` の各項目のキーは、現在の `RowPurgePolicyFile` の
  `policies` リストと同じです。変わるのはルートのキーだけです。

### 索引と統計の対象テーブルの選び方 {#table-selection-for-indexes-and-statistics}

```yaml
indexes:
  - id: sales
    tables: [dbo.orders, dbo.order_lines]   # optional; default: every user table
    excludeTables: [dbo.staging_*]           # optional
```

- `tables` は省略できます。省略すると、接続したデータベースのすべてのユーザーテーブル
  (SQL Server では `is_ms_shipped = 0`)が対象になります。
- 名前は `schema.table`、または 1 つのスキーマに解決できるときは `table` です。あいまいな名前や
  存在しない名前は、他の種類と同じくエラーです。
- `excludeTables` には名前と `*` のパターンを書けます。何にも一致しないパターンは、テーブルは
  増えたり減ったりするので、エラーではなく警告として報告します。
- 1 つのテーブルは、`indexes` のポリシー 1 つと `statistics` のポリシー 1 つの対象に
  なれます。同じ種類の 2 つのポリシーが 1 つのテーブルを対象にするのは、パーティションメンテナンスと
  同じくエラー(`DUPLICATE_POLICY_TABLE`)です。
- ビューポイントによる選択(`viewpoint: sales`)は後の候補で、この仕様には含めません。

## 共通の土台 {#shared-foundation}

いまパーティションメンテナンスが持っている概念を、`sqlapp-core` の新しいパッケージ
`dev.sqlapp.data.db.maintenance` の共通の土台にします。パーティションと行パージのパッケージは、
それぞれの計画と実行のロジックをそのまま持ちます。

| 共通の型 | 置き換えるもの、または再利用するもの | 目的 |
|---|---|---|
| `DatabaseIdentity` | `dev.sqlapp.data.db.partition` から移動 | 計画と記録の中でのデータベースの識別 |
| `MaintenanceRun` | `PartitionRunInfo` | 実行 ID、開始時刻、基準時刻、データベースの識別 |
| `TableIdentity` | `ParentTableIdentity` | テーブルのオブジェクト ID、スキーマ、名前、UID |
| `MaintenanceSessionSupport` | `PartitionApplySupport` のセッション部分 | どの種類にも必要な Dialect の操作: `identify`、`applyProblem`(例: 読み取り専用のデータベース)、`resolveTable`、`setTimeouts`、`tryLock`/`lock` とそのセッション単位の版、`currentTime`、`transactionEnded`、`runEnded` |
| `MaintenanceRunRecorder` | `PartitionRunRecorder` を一般化 | 実行と各手順の開始と完了を、種類ごとの内容とともに記録 |
| `MaintenanceRunContext` | 新規 | 同じ実行の前の手順が各テーブルに何をしたか |
| `MaintenanceKind` | 新規 | 実行する順に並べた種類と、そのセクション名 |
| `MaintenanceOperation` | タスクの設定での `PartitionExpiry.Action` の名前 | [許可する操作](#allowed-operations)の操作と、それぞれの種類 |
| `MaintenanceWorkflow` | 新規 | 1 つの種類: ポリシーを計画し、その計画を適用する |
| `MaintenanceStatus.Category` | 新規 | 種類ごとのすべての状態に共通の分類 |

フェーズ 1 では `DatabaseIdentity`、`MaintenanceRun`、`TableIdentity`、
`MaintenanceSessionSupport`、`MaintenanceKind`、`MaintenanceOperation` を追加します。記録、
実行コンテキスト、ワークフロー、状態の分類は、それを必要とする最初の種類とともに追加し、使う側が
1 つではなく 2 つある状態で形を決めます。

`PartitionApplySupport` は `MaintenanceSessionSupport` を継承し、パーティションの操作だけを
残します。`Dialect` には `createMaintenanceSessionSupport()` を追加します。新しい種類には
それぞれファクトリメソッドを 1 つ追加し(`createIndexMaintenanceSupport()`、
`createStatisticsMaintenanceSupport()`)、既存のパーティションのメソッドと同じく、Dialect が
対応しないときは `null` を返します。

### 実行コンテキスト {#run-context}

`MaintenanceRunContext` は実行の進行中に埋まり、後の種類が読みます。

- テーブルごとの、DDL で変わったパーティション
- テーブルごとの、行パージが直接削除した行
- テーブルごとの、再編成または再構築した索引と索引のパーティション
- テーブルごとの、更新した統計

統計メンテナンスは、これを判定には使いません。再構築で統計が更新されるかどうかは実行方法によって
変わるためです。再開可能ではない `REBUILD PARTITION = n` は索引の統計を更新しませんが、再開可能な
`REBUILD PARTITION = n` は索引全体の統計を更新します。そのため統計の手順は、
索引の手順の後で測り直し、実際の値だけで判定します。再構築で実際に更新された統計オブジェクトは
`last_updated` が新しくなり `modification_counter` がリセットされるので、再び選ばれることは
ありません。更新されなかったものは引き続き選ばれます。報告ではこの実行コンテキストを使い、
テーブルが選ばれた理由と、同じ実行の再構築ですでに更新された統計を示します。

`planMaintenance` は、前の手順が何を変えるかを知ることができません。索引と統計の計画は削除の前に
測ったもので、計画にもそう明記します。apply は前の手順の後で測り直します。

### 状態と終了コード {#statuses-and-exit-code}

各種類は、それぞれの詳しい状態(例: パーティションメンテナンスの `VERIFIED_APPLIED`)を
そのまま持ちます。どの状態も、次の共通の分類のどれか 1 つに属します。

| 分類 | 意味 | タスクを失敗にする |
|---|---|---|
| `APPLIED` | 計画したことをすべて行い、確認した | いいえ |
| `NOTHING_TO_DO` | 変更は不要だった | いいえ |
| `DEFERRED` | 後の実行に回した: 他の実行がロックを持っていた(`DEFERRED_CONCURRENT`)か、予算を使い切った(`DEFERRED_BUDGET`) | いいえ。ただし、パーティションの延期で未来のパーティションがなくなる場合は失敗 |
| `NOT_ALLOWED` | 操作が `allowedOperations` に含まれていない | いいえ |
| `NOT_APPROVED` | 承認済みの計画にない、または承認後に変わった(`DRIFTED`) | いいえ |
| `UNSUPPORTED` | Dialect、バージョン、エディションが対応していない | いいえ |
| `VALIDATION_FAILED` | ポリシーまたはデータベースのメタデータが不正 | はい |
| `FAILED` | 操作が失敗した | はい |

1 つのテーブルが失敗しても、他のテーブルや後の種類は止まりません。失敗の分類に入る結果が 1 つでも
あれば、タスクは最後に失敗します。そのため、後の成功で失敗が隠れることはありません。

パーティションの延期は、次の期間のパーティションがなくなる(`ahead` の余裕を使い切る)ときに
タスクを失敗にします。それ以外のパーティションの延期は、次の実行が再び試みます。

## ロックとタイムアウト {#locks-and-timeouts}

- 実行ロックの名前空間は全種類で 1 つにし、テーブルの識別をキーにします。これは、いまの
  パーティションのロック名と、[行パージのメンテナンス](row-purge-maintenance.md)で提案している
  別の名前空間を置き換えます。フェーズ 1 はパーティションのロック名を変えず、共有の名前空間は
  フェーズ 2 の行パージとともに追加します。
- 各種類は、そのテーブルを処理している間だけテーブルのロックを取り、実行全体では持ちません。
  そのため、長い索引の実行が止めるのは、処理中のテーブルだけです。
- ロックは、いまのパーティションメンテナンスと同じく待たずに取ります。ロックを持たれていた
  テーブルは `DEFERRED_CONCURRENT` になります。
- 1 つのテーブルで複数のトランザクションを使う種類(行パージのバッチ、索引の操作)では、ロックは
  セッション単位です。それ以外は、いまと同じくトランザクション単位です。
- 実装は Dialect に残します。SQL Server は `sp_getapplock`、PostgreSQL は advisory lock、
  MySQL は `GET_LOCK`(64 文字を超える名前はハッシュにする)、その他の Dialect は既存の実装です。

タイムアウトは種類ごとの違いが大きく、1 つの既定値を共有できません。`lockTimeout`
(既定 `PT3S`)は共有します。`applyMaintenance` の `statementTimeout`(既定は
いまと同じ `PT30S`)は、文が短いパーティションに使います。行パージは行パージの既定値を持ち、
索引と統計はポリシーで独自に設定します(既定は索引が `PT2H`、統計が `PT1H`)。1 回の再構築に
何時間もかかることがあるためです。索引メンテナンスとともに追加する実行全体の `maxDuration`
(既定なし)を使い切ると、どの種類も新しい操作を始めません。

## 許可する操作 {#allowed-operations}

`applyMaintenance` の `allowedOperations` は、`allowedExpiryOperations` と
`allowDefaultRowMove` を置き換えます。これまでどおり、データを消す操作やテーブルを止める操作は、
ポリシーとタスクの両方で許可する必要があります。

| 操作 | `allowedOperations` が必要 | 種類 |
|---|---|---|
| パーティションの作成 | いいえ | パーティション |
| `PARTITION_DETACH`、`PARTITION_FINALIZE` | はい | パーティション |
| `PARTITION_DROP`、`PARTITION_MOVE`: パーティションの直接の削除または移動(ClickHouse、Vertica) | はい | パーティション |
| `DETACHED_TABLE_ARCHIVE`、`DETACHED_TABLE_DROP`: 以前に切り離したテーブル。[パーティションの引退](partition-retirement.md)を参照 | はい | パーティション |
| `PARTITION_DEFAULT_ROW_MOVE` | はい | パーティション |
| `ROW_DELETE` | はい | 行パージ |
| `INDEX_REORGANIZE`、オンラインの `INDEX_REBUILD` | いいえ | 索引 |
| `INDEX_REBUILD_OFFLINE` | はい | 索引 |
| `STATISTICS_UPDATE` | いいえ | 統計 |
| `RUN_RECORD_DELETE` | はい | 後片付け |

計画が必要とする操作をタスクが許可していない場合は `NOT_ALLOWED` として報告し、その種類はその
テーブルに対して他に何も変更しません。

## 計画と承認済みの計画 {#plans-and-approved-plans}

`planMaintenance` は読み取りのみです。実行した種類ごとに 1 つのセクションを持つ、1 つの JSON
計画を書きます。各セクションはそれぞれの指紋を持つので、承認は一部の種類だけを対象にできます。

`approvedPlanFile` を指定すると、`applyMaintenance` は承認済みの計画に含まれるものだけを
適用します。

- 承認済みの計画にセクションがない種類は、全体が `NOT_APPROVED` になります。
- パーティションと行パージは、いまの承認の規則をそのまま使います。
- 索引と統計では、承認済みの計画は (対象, 操作) の組の許可リストです。apply は測り直します。
  現在の判定が承認した操作か、それより軽い操作(承認した `REBUILD` の代わりの `REORGANIZE`、
  または操作なし)なら適用します。より重い操作や計画にない対象は、`DRIFTED` 付きの
  `NOT_APPROVED` になります。

## 実行記録 {#run-records}

- `runDirectory` の既定は、Gradle のタスクではプロジェクトディレクトリの下、コマンドでは
  `baseDirectory`、それがなければポリシーファイルのディレクトリの下の `maintenance/runs` です。
  いまのパーティションメンテナンスと同じく、1 回の実行が 1 つのディレクトリを書きます。
- パーティションの記録はいまの内容のままなので、保留中の切り離し、`FINALIZE`、引退は引き続き
  それらを見つけられます。
- 古い既定のディレクトリ `partition-maintenance/runs` が同じ基準のディレクトリに存在し、
  `runDirectory` を設定していない場合、plan と apply は両方のディレクトリを示すエラーで止まります。
  空のディレクトリで始めると、保留中の切り離しが知らないうちに終わらないまま残るためです。
- 記録を書けない場合は、これまでどおり、その手順はデータベースを変更する前に止まります。

## 索引メンテナンス {#index-maintenance}

### 明示的再構築とMariaDB {#explicit-rebuilds-and-mariadb}

実装済み: IndexPolicyの任意設定strategyにREBUILDを追加しました。断片化率を推測せず、
対応する単位を再構築します。対象表の明示が必須で、測定専用の設定は拒否し、既定は
FRAGMENTATIONのままです。MariaDB 10.5以降では、永続・非パーティションInnoDB表ごとに
TABLE項目を1件作り、INPLACEとNONE／EXCLUSIVEを明示してALTER TABLE FORCEを実行します。
このSQLはDialectに置き、共有プランナーは明示的な再構築と表単位の処理だけを扱います。
カタログ取得は一括です。11.2より前の同名一時表の検出に必要な操作ごとのSHOW CREATE TABLEが
文書化した例外です。IDの楽観的検査と協調ロックを使うため、外部DDLの調整が必要です。
指標は未測定でnullとして出力します。必須の未対応設定は拒否し、自動ロック強化や再試行はしません。
制限は[公開ガイド](../gradle-plugin/index-maintenance.md#mariadb)を参照してください。

MySQL 5.7以降でも、明示的なInnoDB表全体の再構築に対応します。5.7のリーダーは
INNODB_SYS_TABLESを使い、8.0以降はINNODB_TABLESへ差し替えます。5.7専用の索引セッションは
サーバーID、協調ロック、メタデータロック/JDBCタイムアウトを再利用し、原子的DDLは保証しません。
新しい版のセッション動作は維持します。同名一時表はSHOW CREATE TABLEで確認し、呼び出し側の
SQLモードは変えません。圧縮された大小文字対応形式のファイル名は明示的に拒否します。
他のMySQL派生製品では有効にしません。[対応範囲と必要権限](../gradle-plugin/index-maintenance.md#mysql)を参照してください。

### Db2 {#db2}

Db2 LUW 11.5 以降では、`SYSPROC.REORGCHK_IX_STATS` を計画ごとに1回呼び出して測ります。計算式を
sqlapp に書き写すことはしません。`F7` と `F8` はクリーンアップで 0 になり、印の付いた `F5` は再構築で
基準を満たすので、その最大値は必ず収束します。`F5` は印が付いたときだけ数えます。ページ分割で大きく
なる正常な索引は、ページの約 70% しか使わないためです。共有の適用処理には、Db2 のために2つの機能を
加えました。どの Dialect でも使えます。複数の索引が同じ文になるときは1回だけ実行することと、
`IndexMaintenanceSupport.afterOperations` が表ごとに最後の文を1つ返せることです。Db2 に後者が必要なのは、
`REORG` が測定のもとになる統計を更新せず、`RUNSTATS` を1つのデータパーティションに限定できないためです。
[公開ガイド](../gradle-plugin/index-maintenance.md#db2)を参照してください。

### Oracle {#oracle}

Oracle 18c 以降には、複数の索引の断片化を、変更を止めずにまとめて測る方法がありません。`ANALYZE INDEX ...
VALIDATE STRUCTURE` は表をロックし、1回に1つの索引しか扱えません。そこで、`AVG_COL_LEN`、`NUM_ROWS`、
`LEAF_BLOCKS`、`PCT_FREE`、`INI_TRANS` からリーフの密度を見積もります。26ai では、試した索引のほとんどで、
`ANALYZE` の `PCT_USED` との差は 1 ポイント以内でした。`AVG_COL_LEN` が丸められるため、短いキーや `NULL` の多い
キーでは差が大きくなります。ブロックを半分以上減らせるときだけ数えるので、この誤差も吸収できます。
`REBUILD ONLINE` は開いているトランザクションを無制限に待つため、`IndexMaintenanceSupport.execute` に
ロックタイムアウトを渡し、先に共有ロックで待ちます。索引のパーティションの番号にはオブジェクト ID を使います。
位置は、パーティションを削除すると変わるためです。明示的な `strategy: REBUILD` は、どの Dialect でも測定を
必要としなくなりました。[公開ガイド](../gradle-plugin/index-maintenance.md#oracle)を参照してください。

### 索引の判定 {#index-decision}

しきい値は、sqlapp の他のすべての範囲と同じく半開区間です。

| 断片化 | 操作 |
|---|---|
| `< reorganizeFrom` | なし |
| `>= reorganizeFrom` かつ `< rebuildFrom` | `REORGANIZE` |
| `>= rebuildFrom` | `REBUILD` |

ページ数が `minPageCount` 未満の索引や索引のパーティションは、メンテナンスしません。
パーティション化された索引では、パーティションごとに判定します。

計画の各項目は根拠を持ちます: 測った断片化、ページ数、測った場合のページ充填率、一致した規則、
代替や除外の理由です。以前の Microsoft の目安は 5% と 30%(30% を含む)でしたが、最近の目安は
固定のしきい値自体を推奨していません。下の既定値は出発点であり、根拠を見て利用者が調整できます。

### 索引のポリシー {#index-policy}

```yaml
indexes:
  - id: sales
    tables: [dbo.orders, dbo.order_lines]
    minPageCount: 1000          # default 1000
    reorganizeFrom: 10          # percent, default 10
    rebuildFrom: 30             # percent, default 30
    scanMode: LIMITED           # LIMITED (default), SAMPLED, DETAILED
    rebuild:
      online: REQUIRED          # REQUIRED (default), PREFERRED, OFF
      offlineFallback: REORGANIZE   # REORGANIZE (default), SKIP
      resumable: PREFERRED      # PREFERRED (default), REQUIRED, OFF
      maxDop: 4                 # default: server setting
      sortInTempdb: false       # default false
      waitAtLowPriority:        # default: not used
        maxDuration: PT5M
        abortAfterWait: SELF    # NONE, SELF, BLOCKERS
    statementTimeout: PT2H
```

- `online: REQUIRED` では、オフラインの再構築は決して行いません。再構築をオンラインにできない
  ときは、`offlineFallback` に従って `REORGANIZE` か `SKIP` を選び、理由とともに報告します。
- `online: PREFERRED` では、オンラインにできないとき、タスクが `INDEX_REBUILD_OFFLINE` を
  許可している場合に限ってオフラインで再構築します。許可していなければ `offlineFallback` に
  従います。
- `online: OFF` では常にオフラインで再構築し、`INDEX_REBUILD_OFFLINE` が必要です。
- `resumable` には `ONLINE = ON` と SQL Server 2017 以降が必要で、どの索引でも使えるわけでは
  ありません。分かっている制約: `SORT_IN_TEMPDB = ON` とは併用できない。計算列または
  `timestamp`/`rowversion` のキー列を持つ索引や、LOB 列を付加列に含む索引では使えない。読み取りは
  これらの情報を断片化と同じ文で読み、実装では対応するすべてのバージョンについて Microsoft の
  `ALTER INDEX` のドキュメントと照らし合わせて確認します。
- `resumable: PREFERRED` では、索引が対応していれば再開可能な再構築を使い、対応していなければ
  通常のオンライン再構築を使って理由を報告します。通常の再構築が `statementTimeout` で止まると
  ロールバックされます。
- `resumable: REQUIRED` では、再開可能な再構築に対応する索引だけを再構築します。再構築が必要な
  それ以外の索引は、理由付きで `UNSUPPORTED` になります。
- 無効な組み合わせはポリシーのエラー(`VALIDATION_FAILED`)です: `resumable: REQUIRED` と
  `sortInTempdb: true`、`resumable: REQUIRED` と `online: OFF`。`resumable: PREFERRED` で
  `sortInTempdb: true` の場合、そのポリシーは再開可能な再構築を使わず、計画に一度だけそう示します。
- sqlapp は `FILLFACTOR`、`PAD_INDEX`、`DATA_COMPRESSION` を指定しないので、再構築しても
  索引に保存されている設定は変わりません。索引メンテナンスは索引の定義を変更しません。

### SQL Server での索引の読み取り {#reading-indexes-on-sql-server}

1 つの文で対象のすべての索引を読みます。テーブルごと、索引ごとの文はありません。

```sql
SELECT s.name AS schema_name, t.name AS table_name, t.object_id,
       i.name AS index_name, i.index_id, i.type, i.is_disabled,
       i.is_hypothetical, i.allow_page_locks,
       ps.partition_number, ps.index_level, ps.alloc_unit_type_desc,
       ps.avg_fragmentation_in_percent, ps.page_count,
       ps.avg_page_space_used_in_percent
FROM sys.tables t
JOIN sys.schemas s ON s.schema_id = t.schema_id
JOIN sys.indexes i ON i.object_id = t.object_id
CROSS APPLY sys.dm_db_index_physical_stats(DB_ID(), t.object_id, i.index_id, NULL, 'LIMITED') ps
WHERE t.is_ms_shipped = 0
  AND ps.index_level = 0
  AND ps.alloc_unit_type_desc = 'IN_ROW_DATA'
```

`dm_db_index_physical_stats` は、割り当て単位(`IN_ROW_DATA`、`LOB_DATA`、
`ROW_OVERFLOW_DATA`)ごとに 1 行を返し、`DETAILED` モードでは B-tree の階層ごとにも行を返します。
判定には、索引のパーティションごとにちょうど 1 行、`IN_ROW_DATA` のリーフ階層
(`index_level = 0`)を使います。断片化、ページ数、`minPageCount` はすべてその行を基準にします。
`LOB_DATA` と `ROW_OVERFLOW_DATA` の行は判定に使いません。絞り込んだ後も 1 つの索引の
パーティションに複数の行が残る場合、読み取りは重複した操作を計画せず、その索引について
`VALIDATION_FAILED` を報告します。

実際の文では、オンラインで再構築できるかを決める列(索引やテーブルの LOB 列)、テーブルが
メモリ最適化テーブルかどうか、一時停止中の再開可能な操作(`sys.index_resumable_operations`、
2017 以降)も読みます。`avg_page_space_used_in_percent` は `LIMITED` モードでは `NULL` です。
ページ充填率の規則には `SAMPLED` か `DETAILED` が必要です。

計画では必要な権限を確認します。読み取りには `VIEW DATABASE STATE`(2022 以降は
`VIEW DATABASE PERFORMANCE STATE`)、適用には各テーブルの `ALTER` が必要です。

### 索引の除外 {#index-exclusions}

| 索引 | 扱い | 理由 |
|---|---|---|
| 無効化された索引(`is_disabled = 1`) | 除外 | `REBUILD` すると再び有効になってしまう |
| 仮想索引 | 除外 | 実際の索引ではない |
| ヒープ(`index_id = 0`) | 除外 | 索引ではない。ヒープの再構築は領域の回収で、後の候補 |
| メモリ最適化テーブル | 除外 | この意味での断片化がない |
| 列ストア | 除外 | 行グループの規則(`sys.dm_db_column_store_row_group_physical_stats`)が必要。後のフェーズ |
| XML、空間、フルテキスト、ベクトル、JSON | 除外 | メンテナンスの規則が異なる |
| `ALLOW_PAGE_LOCKS = OFF` | `REORGANIZE` はできない: 必要な `REORGANIZE` は、許可されていれば `REBUILD` に、そうでなければ `SKIP` になる | ページロックがないと `REORGANIZE` は失敗する |

どの除外も理由とともに報告し、黙って除外することはありません。

### SQL Server での索引の操作とバージョン {#index-operations-and-versions-on-sql-server}

```sql
ALTER INDEX [ix] ON [dbo].[orders] REORGANIZE [PARTITION = 3];
ALTER INDEX [ix] ON [dbo].[orders] REBUILD [PARTITION = 3]
    WITH (ONLINE = ON [(WAIT_AT_LOW_PRIORITY (...))], RESUMABLE = ON,
          MAX_DURATION = 30 MINUTES, MAXDOP = 4);
```

| 機能 | 使える範囲 | Dialect のクラス |
|---|---|---|
| `dm_db_index_physical_stats`、`REORGANIZE`、`REBUILD`、`PARTITION = n` | 2005 | `SqlServer2005` |
| `ONLINE = ON` | Enterprise、Developer、Evaluation(`SERVERPROPERTY('EngineEdition') = 3`)、Azure SQL Database(5)、Azure SQL Managed Instance(8) | 実行時に確認 |
| `varchar(max)`、`nvarchar(max)`、`varbinary(max)`、`xml` 列を含む索引のオンライン再構築 | 2012(`text`、`ntext`、`image` はどのバージョンでも不可) | `SqlServer2012` |
| 単一パーティションのオンライン再構築、`WAIT_AT_LOW_PRIORITY` | 2014 | `SqlServer2014` |
| 再構築の `RESUMABLE = ON` と `MAX_DURATION` | 2017 | `SqlServer2017` |
| `VIEW DATABASE PERFORMANCE STATE` | 2022 | `SqlServer2022` |

SQL Server 2000 には `dm_db_index_physical_stats` がないので、索引メンテナンスは
`UNSUPPORTED` を報告します。2005 から 2012 では単一パーティションをオンラインで再構築できない
ので、`online: REQUIRED` ではそのような再構築に `offlineFallback` を使います。

### 索引の操作の適用 {#applying-index-operations}

テーブルごとに、テーブルのロックを取った状態で次を行います。

1. そのテーブルの対象索引を測り直す
2. 承認済みの計画が指定されていれば、それと比べる
3. 手順の開始を記録する
4. 操作を 1 つずつ、それぞれ別の文で実行し、各結果を記録する

- `REORGANIZE` は止められても、それまでの作業が残ります。そのため文のタイムアウトで失うものは
  ありません。
- `resumable` を使うとき、`MAX_DURATION` は実行の残りの予算と `statementTimeout` の小さい方
  です。そこに達した再構築はロールバックではなく一時停止になり、`DEFERRED_BUDGET` になります。
- 各テーブルの最初に、sqlapp が記録した一時停止中の再開可能な再構築を、索引にまだ再構築が必要なら
  再開し、不要なら中止します。sqlapp が始めたものではない一時停止中の操作は、報告するだけで
  手を付けません。
- 書き込めないデータベース(例: 読み取り可能なセカンダリレプリカ)は、どの手順よりも前に拒否します
  (`applyProblem`)。

### 実装上の注記 {#index-implementation-notes}

フェーズ 3 は、この節を次の判断と相違点のもとで実装しています。

- **バージョンは実行時に判定します。** `SqlServer2005` が、それ以降のすべてのバージョンの索引の
  サポートを作ります。[索引の操作とバージョン](#index-operations-and-versions-on-sql-server)の表の
  機能は、Dialect のクラスではなく `SERVERPROPERTY('EngineEdition')` と `ProductVersion` から
  判定します。Azure SQL は常にバージョン 12 を返し、すべての機能を持つためです。SQL Server 2000 には
  索引のサポートがありません(`UNSUPPORTED`)。
- **測定は 1 つの文で行います。** 計画は、スキャンモードごとにすべてのテーブルを 1 つの文で測ります
  (1 つの文で最大 1000 テーブル)。適用は、各テーブルをそのロックを取った状態で、テーブルごとに
  1 つの文で測り直します。ロックがテーブルごとなので、テーブルごとの文が必要です。メンテナンス
  しない索引は `dm_db_index_physical_stats` を呼ばずに一覧に入れ、除外を報告します。
- **実行ロック。** 適用は、パーティションメンテナンスと同じアプリケーションロック
  `sqlapp:partition:<object id>` をセッションに対して(`@LockOwner = 'Session'`)取ります。
  そのため同じテーブルでは、どの種類もほかの種類を排除します。ロックされているテーブルは
  `DEFERRED_CONCURRENT` です。
- **2 つの索引ポリシーに入るテーブル**は、後のポリシーの `VALIDATION_FAILED` のエラー
  (`DUPLICATE_POLICY_TABLE`)です。
- **一時停止中の再構築。** 再開可能な再構築の後、適用は `sys.index_resumable_operations` を
  読みます。一時停止した再構築は `DEFERRED_BUDGET` で、その記録はサーバーが付けた開始時刻を
  残します。後の実行は、同じデータベースの以前の記録にそのテーブル、索引、開始時刻があるときに
  限り、一時停止中の再構築を自分のものとして扱います。そのような記録を残さずに終わった実行の
  再構築(例: クラッシュの後)は、報告するだけで手を付けません。手作業で中止または再開してください。
- **クエリのタイムアウト。** 各文のクエリのタイムアウトは `statementTimeout` です。再開可能な
  再構築は `MAX_DURATION` で自分で一時停止するので、5 分を足します。
- **`maxDuration`。** 実行の予算は適用の開始から数え、索引と統計のメンテナンスだけが使います。
  予算を過ぎた後は、これらの操作を始めません。
- **オフラインの再構築**では `ONLINE` を書きません。既定が `OFF` で、2014 より前の単一パーティションの
  再構築はこのオプションを受け付けないためです。
- **実行を失敗にしない状態:** `NO_CHANGE`、`EXCLUDED`、`NOT_ALLOWED`、`NOT_APPROVED`、
  `DEFERRED_CONCURRENT`、`DEFERRED_BUDGET`、`UNSUPPORTED`。`VALIDATION_FAILED`、`NOT_APPLIED`、
  `FAILED` は実行を失敗にします。
- **記録**は、共有の実行ディレクトリの `indexes-<object id>.json` と、`run.json` の `indexes`
  セクションです。

## 統計メンテナンス {#statistics-maintenance}

### 統計の判定 {#statistics-decision}

統計オブジェクトは次のときに更新します。

- 一度も更新されておらず、テーブルに行がある
- `modification_counter >= max(minModifications, rows * modificationRatio)`
- `maxAge` が設定されていて、`last_updated` から `maxAge` 以上たっている

再構築した索引の統計を外す規則はありません。apply は索引の手順の後で統計を測るので、再構築で
実際に更新された統計は規則に一致しなくなり、更新されなかった統計(例えば
再開可能ではない `REBUILD PARTITION = n` の後)は引き続き選ばれます。[実行コンテキスト](#run-context)を
参照してください。計画の各項目は、行数、変更カウンター、最終更新時刻、一致した規則を持ちます。

### 統計のポリシー {#statistics-policy}

```yaml
statistics:
  - id: all-statistics
    minModifications: 1000      # default 1000
    modificationRatio: 0.10     # default 0.10
    maxAge: P7D                 # default: not used
    sample: DEFAULT             # DEFAULT (default), FULLSCAN, RESAMPLE, or a percent such as 20
    statementTimeout: PT1H
```

`sample: DEFAULT` ではサンプリングのオプションを送りません。そのため、保存されたサンプル率を含め、
サーバーの既定のサンプリングが使われます。

### SQL Server での統計 {#statistics-on-sql-server}

1 つの文で対象のすべての統計オブジェクトを読みます。

```sql
SELECT s.name AS schema_name, t.name AS table_name, st.name AS stats_name,
       st.stats_id, st.is_temporary, sp.rows, sp.modification_counter,
       sp.last_updated
FROM sys.tables t
JOIN sys.schemas s ON s.schema_id = t.schema_id
JOIN sys.stats st ON st.object_id = t.object_id
OUTER APPLY sys.dm_db_stats_properties(st.object_id, st.stats_id) sp
WHERE t.is_ms_shipped = 0
```

```sql
UPDATE STATISTICS [dbo].[orders] [stats_name] [WITH FULLSCAN | SAMPLE 20 PERCENT | RESAMPLE [, NORECOMPUTE]];
```

- `sys.dm_db_stats_properties` は SQL Server 2008 R2 SP2 と 2012 SP1 からあります。読み取りでは
  製品のバージョンを確認し、それより前では `UNSUPPORTED` を報告します。この仕様では
  `sysindexes.rowmodctr` への代替はありません。
- 一時統計(`is_temporary = 1`、読み取り可能なセカンダリで作られる)、メモリ最適化テーブル、
  パーティションごとの増分統計は除外し、報告します。
- テーブルのロックを取った状態で、そのテーブルの統計オブジェクトごとに 1 つの文を実行します。

### 実装上の注記 {#statistics-implementation-notes}

フェーズ 4 は、次の決定と変更を加えてこの節を実装しています。

- **読めないことと未更新を区別する。** `sys.dm_db_stats_properties` は、ユーザーに `SELECT` がなければ
  行を返さず、一度も更新されていない統計には `NULL` の行を返します。`OUTER APPLY` で両方を残し、前者は
  黙って抜かさずに `NOT_MEASURED` のエラーにします。
- **`NORECOMPUTE` を保つ。** これを付けない `UPDATE STATISTICS` は自動更新を再び有効にするので、
  `no_recompute = 1` の統計はこれを付けて更新します。
- **除外の追加。** 列ストア索引、無効化された索引、仮想の索引の統計と、外部テーブル、クラスター化索引が
  無効化されたテーブルです。
- **必要なテーブルだけロックする。** apply は全テーブルをまとめて測り(1 文で 1000 テーブル)、
  古い統計があるテーブルだけをロックして測り直します。
- **承認**は、更新する統計と `sample` の設定が対象です。`sample` を変えるとポリシーは `NOT_APPROVED` に
  なります。
- **経過時間**はサーバーで計算します。`last_updated` にはタイムゾーンがないためです。
- **SQL** は Dialect の `SqlType.ANALYZE` のファクトリーで作ります。
- **状態**は、索引メンテナンスから `NOT_ALLOWED` を除いたものです。記録は
  `statistics-<object id>.json` と、`run.json` の `statistics` セクションです。
- **`maxDuration`** は、索引と同じく統計にも適用します。

### PostgreSQL の統計 {#statistics-on-postgresql}

PostgreSQL 10 以降は、次の決定に基づいて実装済みです(2027-01-01)。

- **項目はテーブルごとに 1 つ。** `ANALYZE` はテーブルのすべての統計を更新するためです。統計の名前は
  `null`、キーは `schema.table` です。
- **パーティションテーブルも項目にする**(PostgreSQL 14 以降)。autovacuum が解析しないためです。サーバーは
  その変更を数えないので、パーティションとそれ自体の `reltuples` の差に、パーティションの
  `n_mod_since_analyze` を足します。
- **PostgreSQL 18 の `ANALYZE ONLY` は使わない。** パーティションのカウンターがそのまま残り、
  パーティションテーブルが毎回古いと判定されるためです。
- **`StatisticsMaintenanceSupport.covers`** は、パーティションテーブルの文がパーティションも解析したことを
  applier に伝えます。文は 1 回だけ実行されます。
- **`StatisticsMaintenanceSupport.sampleProblem`** は、データベースにない `sample` を無視せずに拒否します。
- **権限は先に確かめる。** 権限のない `ANALYZE` は、警告を出して成功するためです。

[公開ガイド](../gradle-plugin/statistics-maintenance.md#postgresql)を参照してください。

### Oracle の統計 {#statistics-on-oracle}

Oracle 18c 以降は、次の決定に基づいて実装済みです(2027-01-02)。

- **テーブルと、その各パーティションを項目にする。** テーブルの文はテーブルの設定に従い、パーティションも
  まとめて収集します。パーティションだけのときは `granularity => 'PARTITION'` で収集し、ほかの
  パーティションは読みません。
- **変更数は `*_TAB_MODIFICATIONS` からフラッシュせずに読む。** フラッシュには `ANALYZE ANY` が必要です。
  18c と 23ai のビューは、まだメモリにある変更数も示しますが、最下位のレベルだけです。そのため、
  パーティションの合計がテーブルの変更数より多ければ、合計を使います。テーブルの統計より古い
  パーティションの変更数は合計に含めません。含めると、ロックされたパーティションのためにテーブルが
  いつまでも古いままになります。
- **ほかのユーザーのテーブルには `DBA_TAB_MODIFICATIONS` が必要。** `ALL_TAB_MODIFICATIONS` はそれらを
  エラーなしで省くので、変更がないように見えます。23ai では `ANALYZE ANY` があっても、18c では `SELECT` だけの
  パーティションテーブルで起こります。
- **行数が分からないことがある**(`tableRows` は -1、計画では `null`)。`DELETE_TABLE_STATS` の後のように、
  統計も変更数もなく、セグメントはある場合です。このテーブルは収集します。セグメントがなければ空なので、
  何もしません。空のテーブルの統計は、最初のロードの後でオプティマイザーを誤らせるためです。

[公開ガイド](../gradle-plugin/statistics-maintenance.md#oracle)を参照してください。

### Db2 の統計 {#statistics-on-db2}

Db2 LUW 11.5 以降は、次の決定に基づいて実装済みです(2027-01-02)。

- **項目はテーブルごとに 1 つ。** `RUNSTATS` をデータパーティションに限定できないためです。
  データパーティションの変更数は合計します。
- **変更数は `MON_GET_TABLE` の `STATS_ROWS_MODIFIED` から読む。** 値は丸められますが、非活動化の後も残ります。
  ただし、活動化の後にアクセスされていないデータパーティションの行は返しません。行がないことを変更なしと
  読んではいけません。夜間のジョブが使われていないデータベースに接続したときは、すべてのテーブルがそうなります。
- **行のないテーブルは `TABLESAMPLE SYSTEM(0.0001)` で開く。** すべてのデータパーティションを数ページずつ読みます。
  `ADMIN_GET_TAB_INFO`、`REORGCHK_TB_STATS`、`ADMIN_GET_TAB_DICTIONARY_INFO` はテーブルを開きません。そのため、
  このようなテーブルごとに 1 つの文を実行します。集合単位で読む原則の例外です。それでもそろわないテーブルは
  `NOT_MEASURED` です。
- **`TRUNCATE` と `LOAD REPLACE` の後の変更数は -1。** 以前の行数から新しい行数は分からないので、
  `modifications` が -1(計画では `null`)なら、常に古い統計とします。
- **変更の後の現在の行数は分からない。** Db2 は挿入と削除を一緒に数えるためです。
- **適用の権限はサーバーが検査する。** 権限は、SQL からは見えないオペレーティングシステムのグループから
  得られることがあるためです。

[公開ガイド](../gradle-plugin/statistics-maintenance.md#db2)を参照してください。

## 後片付け {#housekeeping}

```yaml
housekeeping:
  runRecords:
    keep: {days: 90}            # required: days or months
    keepLatest: 10              # default 10
```

後片付けは、`runDirectory` の下の古い実行ディレクトリを削除します。データベースには触れません。
計画には削除するディレクトリを列挙し、削除には `RUN_RECORD_DELETE` が必要です。

次のどれかに当てはまる実行ディレクトリは残します。

- `keep` より新しい
- 最新の `keepLatest` 件の実行のどれか
- その実行に完了の記録がない(中断した実行は証拠であり、その開始の記録は保留中の切り離しを
  終えるのに必要になることがある)
- 一時停止した再開可能な再構築を始めていて、その操作が完了または中止されたことを示す後の記録が
  ない。次の実行が再開または中止するのは、残っている記録が所有する一時停止中の操作だけです
  ([索引の操作の適用](#applying-index-operations)を参照)。そのため、この記録を削除すると、
  その操作はデータベース管理者に任されることになります。
- パーティションの切り離しの記録を含み、その切り離したテーブルについて後の完了した `DROP` の
  記録がない。[パーティションの引退](partition-retirement.md)は `drop.after` をその記録の
  `detachedAt` から数えるので、テーブルを削除するまで記録が必要です。

後片付けは `runDirectory` にロックファイルを置き、2 つの実行が同時に記録を削除したり書いたり
しないようにします。古いディレクトリから順に削除します。

## モジュール {#modules}

| モジュール | 変更 |
|---|---|
| `sqlapp-core` | `dev.sqlapp.data.db.maintenance`(土台、`MaintenanceKind`、統合した計画と適用)、`dev.sqlapp.data.db.maintenance.index` と `dev.sqlapp.data.db.maintenance.statistics`(ポリシー、正規化した測定値、JDBC を使わない計画、Dialect のインターフェース)、土台に合わせたパーティションと行パージ、`Dialect` の新しいファクトリメソッド |
| `sqlapp-core-sqlserver` | セッションの操作、索引と統計の読み取りと SQL。バージョン境界は `SqlServer2005`、`2012`、`2014`、`2017` の Dialect クラスに置く |
| パーティションに対応するその他の `sqlapp-core-{db}` | `PartitionApplySupport` の実装をセッション部分とパーティション部分に分割し、ロック名を変更 |
| `sqlapp-command` | `maintenance.yaml` の読み込み、`PlanMaintenanceCommand`、`ApplyMaintenanceCommand`、ファイルの実行記録と後片付け。パーティションのコマンドは削除 |
| `sqlapp-gradle-plugin` | プロパティを公開するだけの `PlanMaintenanceTask` と `ApplyMaintenanceTask`。パーティションのタスクは削除 |

モジュールの依存関係は追加しません。

## タスクの設定 {#task-settings}

`planMaintenance`:

| 設定 | 意味 |
|---|---|
| `policyFile` | 必須。`maintenance.yaml`。 |
| `outputFile` | JSON の計画。省略可能で、ないときは要約だけを出力する。 |
| `only` | 計画する種類: `partitions`、`rowPurge`、`indexes`、`statistics`、`housekeeping`。既定はファイルのすべてのセクション。 |
| `runDirectory` | 読む実行記録。既定 `<project directory>/maintenance/runs`。 |
| `baseTime` | 再現できる計画のための、省略可能な固定の基準時刻。 |
| `failOnProblems` | 適用できないポリシーがあるとき、計画を書いた後に失敗する。既定 `true`。 |

`applyMaintenance`:

| 設定 | 意味 |
|---|---|
| `policyFile` | 必須。 |
| `approvedPlanFile` | 省略可能な承認済みの計画。 |
| `only` | 適用する種類。予定を分けるため(例: パーティションは毎日、索引は毎週)。既定はすべてのセクション。 |
| `runDirectory` | 既定 `<project directory>/maintenance/runs`。 |
| `allowedOperations` | [許可する操作](#allowed-operations)を参照。既定なし。 |
| `maxDuration` | 実行の予算。既定なし。索引メンテナンスとともに追加する。 |
| `lockTimeout` | 既定 `PT3S`。 |
| `statementTimeout` | 既定 `PT30S`。パーティションが使う。[ロックとタイムアウト](#locks-and-timeouts)を参照。 |
| `maxClockSkew` | 既定 `PT5M`。無効にはできない。パーティションの期限切れと行パージが使う。 |

ファイルにセクションがない種類を `only` に指定するとエラーです。

## 互換性 {#compatibility}

次は互換性のない変更です。1.0 前なので許容し、実装時に `docs/upgrading.md` に列挙します。

- `planPartitionMaintenance` と `applyPartitionMaintenance` を削除します。代わりに
  `planMaintenance` と `applyMaintenance` を使い、同じ範囲にするには
  `only = ['partitions']` を指定します。
- `PlanPartitionMaintenanceCommand` と `ApplyPartitionMaintenanceCommand` は
  `PlanMaintenanceCommand` と `ApplyMaintenanceCommand` に置き換えます。
- ルートが `policies` の `partition-policies.yaml` は、`maintenance.yaml` の
  `partitions` セクションになります。ポリシーのキーは変わりません。
- `allowedExpiryOperations` は `allowedOperations` になります: `DETACH` は
  `PARTITION_DETACH`、`FINALIZE` は `PARTITION_FINALIZE`、`DROP_PARTITION` は
  `PARTITION_DROP`、`MOVE` は `PARTITION_MOVE`、`ARCHIVE` は `DETACHED_TABLE_ARCHIVE`、
  `DROP` は `DETACHED_TABLE_DROP` になります。`allowDefaultRowMove = true` は
  `PARTITION_DEFAULT_ROW_MOVE` になります。ポリシーの `expiry.action` の値
  (`DETACH`、`DROP_PARTITION`、`MOVE`)は変わりません。
- 既定の実行ディレクトリが変わります。[実行記録](#run-records)を参照してください。
- `planPartitionMaintenance` が書いた計画は `applyMaintenance` が拒否します。計画し直してください。
- 実行ロックの名前はフェーズ 2 で変わります。アップグレード中に古いバージョンと新しいバージョンを同時に実行すると
  互いに排他しないので、両方を実行しないでください。
- Java の型: `PartitionRunInfo` は `MaintenanceRun` に、`ParentTableIdentity` は
  `TableIdentity` になり、`DatabaseIdentity` は `dev.sqlapp.data.db.maintenance` に移り、
  `PartitionApplySupport` は分割されます。
- 行パージ: `RowPurgePolicyFile` はルートの `policies` リストではなく `rowPurge` セクションを
  読みます。[行パージの仕様](row-purge-maintenance.md)は、共有ロックと統合タスクに合わせて
  更新します。

## フェーズ {#phases}

1. **土台と、パーティションの統合タスク。** 共通の型を切り出し、`maintenance.yaml`、
   `planMaintenance`、`applyMaintenance` を追加し、同じ変更でパーティションのタスクを削除します。
   パーティションメンテナンスの動作は、[互換性](#compatibility)の項目以外は変わりません。既存の
   パーティションの単体テストと Docker テストは、意味を変えずにすべて通る必要があります。
   共有のロックの名前空間と `maxDuration` は、それを必要とするフェーズ 2 と 3 に回します。
2. **土台の上の行パージ。** [行パージのメンテナンス](row-purge-maintenance.md)のとおりの実データの
   メタデータ、適用、記録、Dialect の対応を、共有ロック、記録、実行コンテキストを使って作ります。
   PostgreSQL と H2 について実装済みです(2026-12-25)。1 回の適用はすべての種類を 1 つの実行
   ディレクトリと 1 つの実行 ID で実行し、失敗した種類があっても後の種類を止めません。
3. **SQL Server の索引メンテナンス。** 計画、読み取り、SQL、適用、再開可能な操作の扱い。
   実装済みです(2026-12-25)。[実装上の注記](#index-implementation-notes)を参照してください。
4. **SQL Server の統計メンテナンス。** 索引の手順の後で測るので、再構築で更新済みの統計を
   二重に更新しません。実装済み(2027-01-01)。[実装上の注記](#statistics-implementation-notes)を参照。
5. 実行記録の**後片付け**。
6. 索引と統計の**対象データベースの追加**: PostgreSQL(`ANALYZE`、12 以降の
   `REINDEX ... CONCURRENTLY`、`pgstattuple` 拡張による断片化。索引は 2026-12-26、統計は 2027-01-01 に実装済み)、Db2
   (`REORG INDEXES ... CLEANUP` または完全な `REORG INDEXES`、`RUNSTATS`。索引は 2027-01-01、統計は 2027-01-02 に実装済み)、Oracle
   (`COALESCE` または `REBUILD ONLINE`、`DBMS_STATS`。2027-01-02 に実装済み)。

フェーズ 1 の後、フェーズ 2 と 3 は互いに依存しません。

## テスト {#tests}

- JDBC を使わない計画: しきい値の境界(ちょうど `reorganizeFrom`、ちょうど `rebuildFrom`、
  `minPageCount - 1`)、すべての除外、エディションとバージョンごとのオンラインの代替、現在の操作が
  軽い場合と重い場合の承認、再構築の後に測った値での統計の規則、再開可能かどうかの判定と無効な
  組み合わせ、`dm_db_index_physical_stats` の複数行の正規化、保留中の切り離し・中断した実行・
  一時停止中の再開可能な再構築を含む後片付けの保持規則。
- ポリシーファイル: すべてのセクション、未知のキー、セクションをまたぐ ID の重複、テーブルの
  重複した対象指定、存在しないセクションを指す `only`、古い実行ディレクトリの検出。
- SQL Server の各 Dialect クラスの、バージョン境界での SQL 生成。
- 問い合わせの回数: テーブル数に関係なく、索引のメタデータに 1 文、統計に 1 文。
- Docker、SQL Server 2017、2019、2022、2025 の Developer イメージ: 実際の断片化を測って
  メンテナンスする。無効化した索引は無効のまま残る。`MAX_DURATION` で一時停止した再構築を次の実行が
  再開する。1 つのテーブルに対する 2 つの同時 apply で `DEFERRED_CONCURRENT` が 1 つ出る。
  1 回の実行で行パージの後に索引と統計のメンテナンスが行われる。再開可能ではない
  `REBUILD PARTITION = n` の後は、統計メンテナンスで索引の統計が更新される。再開可能な
  `REBUILD PARTITION = n` の後は、統計メンテナンスで再び更新されない。`DETAILED` モードでも索引のパーティションごとに 1 つの
  操作を計画する。
- Docker、SQL Server Express(`MSSQL_PID=Express`、`EngineEdition = 4`): オンライン再構築が
  できず、`offlineFallback` が使われる。
- 統合タスクに移した既存のパーティションの Docker テスト。

## 未解決の論点 {#open-questions}

- パーティションと行パージのパッケージを、後で `dev.sqlapp.data.db.maintenance` の下に移すか
  どうか。この仕様では、変更量を抑えるためにいまの場所に残します。
- 最初の実運用の後の、既定のしきい値とタイムアウト。
- ポリシーでビューポイントを使ってテーブルを選べるようにするかどうか。
