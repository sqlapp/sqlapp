# 行パージ {#row-purge}

行パージは、表の期限切れの行を小さなバッチに分け、バッチごとに個別のトランザクションで削除します。
大量の削除で長いロックや巨大なトランザクションを抱えることはありません。保守のポリシーファイルの
`rowPurge` セクションとして書き、ほかの種類の保守と一緒に `planMaintenance` と
`applyMaintenance` で実行します。すべての種類に共通のタスク、実行記録、承認済みの計画は
[パーティションの保守](partition-maintenance.md)を参照してください。

行パージは既定では削除しません。ポリシーが削除するのは `action: DELETE` がある場合だけで、
適用が削除するのは `allowedOperations` に `ROW_DELETE` がある場合だけです。両方がそろわなければ、
計画も適用も、削除される行を報告するだけです。

対応するデータベース: PostgreSQL 10 以降、MySQL 8.0 以降、Aurora MySQL 3.x と 8.4(MySQL と同じに動くと仮定。Aurora では未確認)、MariaDB 10.5 以降、Oracle Database 18c 以降、
SQL Server 2016 SP1 以降、Db2 LUW 11.5 以降、SAP HANA 2.0 以降、YugabyteDB YSQL 15、openGauss 5.0 以降(いずれも通常の表とパーティション表)、
Informix 14.10、CockroachDB 24.3 と 25.4、Firebird 4.0 以降、SAP ASE 15.7 以降、HSQLDB 2.4 以降、SQLite、DuckDB(`requireIndex: false` で)、UCanAccess を通した Microsoft Access、H2 2.x(テストと組み込み用)。
Db2 12 for z/OS(機能レベル 500)と 13、Apache Phoenix 4.7 以降は、ドキュメントに基づいて対応しており、サーバーでは試験していません。Db2 for i 7.4から7.6は実装済みで、Java APIによる基本的な計画・適用を7.5で検証しました。7.4と7.6は未検証です。
YugabyteDB YSQL 11、Firebird 3.0、HiRDB、Cloud Spanner、分析用エンジンの ClickHouse・Vertica・Databricks・Dr.Sum を含むほかのデータベースは
`UNSUPPORTED` と報告します。次に対応する予定のデータベースを含む設計は
[行パージのメンテナンス](../development/row-purge-maintenance.md)にあります。

## 最小の例 {#minimal-example}

```yaml
# maintenance.yaml
rowPurge:
  - id: job-history-90d
    table: public.job_history
    column: created_at
    timeZone: Asia/Tokyo
    retention:
      days: 90
    action: DELETE
```

```groovy
tasks.named('planMaintenance') {
    dataSource { url = 'jdbc:postgresql://localhost/app' }
    policyFile = file('maintenance.yaml')
    outputFile = layout.buildDirectory.file('maintenance/plan.json')
}

tasks.named('applyMaintenance') {
    dataSource { url = 'jdbc:postgresql://localhost/app' }
    policyFile = file('maintenance.yaml')
    approvedPlanFile = layout.buildDirectory.file('maintenance/plan.json')
    allowedOperations = ['ROW_DELETE']
}
```

このポリシーは、`public.job_history` のうち `created_at` が Asia/Tokyo で 90 日前の 0 時より前の行を
削除します。境界は半開区間 `created_at < cutoff` です。列が `NULL` の行は削除しません。

## ポリシーの設定 {#policy-settings}

| 設定 | 既定 | 意味 |
|---|---|---|
| `id` | 必須 | ほかのセクションを含め、ポリシーファイル全体で一意。 |
| `table` | 必須 | `table` または `schema.table`。スキーマのない名前は 1 つの表に解決できる必要があります。 |
| `column` | 必須 | 期限の列: `DATE`、`TIMESTAMP`、`TIMESTAMP WITH TIME ZONE`。 |
| `timeZone` | 必須 | カットオフの計算に使う `Asia/Tokyo` や `UTC` などのリージョン ID。 |
| `retention` | 必須 | `hours`、`days`、`months`、`years` のいずれか 1 つ。0 も指定できます。 |
| `boundaryAlignment` | 単位による | `DAY_START`(日、月、年の既定)、`HOUR_START`(時間の既定)、`EXACT`(秒単位)。 |
| `filters` | なし | すべて満たす必要がある追加の条件。列ごとに `equals`、`notEquals`、`in`(100 個まで)、`isNull: true\|false` のいずれか。SQL のテキストは受け付けません。 |
| `action` | なし(報告だけ) | 削除するには `DELETE`。 |
| `batchSize` | `auto` | 1 回のバッチで削除する行数。`auto`（表や索引の種類に応じた Dialect の既定値を選択。通常の行テーブルは `1000`、カラム型テーブルは大きめのバッチ）または `1` から `1000000` の整数。 |
| `maxRowsPerRun` | `100000` | 1 回の実行で削除する行数。残りは後の実行に回します。 |
| `maxDurationPerTable` | `PT10M` | 表ごとの時間の目安。バッチの合間に確かめます。 |
| `pauseBetweenBatches` | `PT0S` | コミットしたバッチごとの休止。`PT60S` まで。 |
| `requireIndex` | `true` | 期限の列で始まる索引、または等価のフィルターの列に続いて期限の列を持つ索引を必須にします。 |
| `foreignKeyPolicy` | `DENY` | 外部キーから参照される表を拒否します。`ALLOW_RESTRICT` は `RESTRICT` と `NO ACTION` のキーを許可し、違反するとバッチが失敗します。`ALLOW_CASCADE` は `CASCADE`、`SET NULL`、`SET DEFAULT` も許可します。 |
| `skipLocked` | `false` | ほかのトランザクションがロックしている行を飛ばします(PostgreSQL)。 |
| `maxRetriesPerBatch` | `0` | ロックのタイムアウトやデッドロックの後にバッチを再試行する回数。5 回まで。 |

`DELETE` のトリガーやルール、許可した外部キーがあると、計画に警告が出ます。その影響は行数の上限の
外にあるためです。エラーは `rowPurge[0].batchSize` のように場所を示し、ファイル全体を拒否します。

## 計画 {#planning}

`planMaintenance` は計画の `rowPurge` セクションを書きます。ポリシーごとに、状態、解決した表、型付きの
カットオフ、`?` の付いた DELETE 文、ポリシーと表のフィンガープリント、計画 ID、問題を出力します。
行の数え方は `countMode` で決めます。

| `countMode` | 数え方 |
|---|---|
| `BOUNDED`(既定) | `maxRowsPerRun + 1` 行まで。1 回の実行で削除するより多くの行があるかを `moreRowsExist` が示します。 |
| `EXACT` | 該当するすべての行。大きな範囲を読むことがあります。 |
| `NONE` | 数えません。 |

| 計画の状態 | 意味 |
|---|---|
| `CHANGES` | 適用で行が削除される可能性があります。 |
| `NO_CHANGE` | 該当する行がありません。 |
| `REPORT_ONLY` | ポリシーに `action` がありません。 |
| `UNSUPPORTED` | データベースまたは表の種類に対応していません。 |
| `VALIDATION_FAILED` | ポリシーまたは表を安全にパージできません。たとえば `MISSING_INDEX`、`NO_UNIQUE_KEY`、`REFERENCED_BY_FOREIGN_KEY`。 |

`UNSUPPORTED` または `VALIDATION_FAILED` のポリシーがあると、`failOnProblems = false` でない限り、
タスクは計画を書いた後に失敗します。

## 適用 {#applying}

`applyMaintenance` はポリシーごとに次のことをします。

1. 表の実行ロックを取ります。パーティションの保守と後の種類も同じロックを使います。ほかの実行が
   ロックしている表は `DEFERRED_CONCURRENT` です。
2. ロックの下で表を読み直し、権限、データベースの時計のずれ(`maxClockSkew`)、`approvedPlanFile`
   があればポリシー、表、操作が承認済みの計画と同じことを確かめます。
3. 承認済みのカットオフを使います。実データの条件より広がることはありません。実データより後の承認済みの
   カットオフは拒否します。
4. 開始を記録し、バッチごとにコミットしながら削除します。バッチが 1 行も削除しないか、
   `maxRowsPerRun` に達するか、`maxDurationPerTable` を使い切ると止まります。

各バッチには、タスクの `lockTimeout` と `statementTimeout` がかかります。後のバッチが失敗しても、
コミット済みのバッチで削除した行は削除されたままです。

| 状態 | タスクが失敗 | 意味 |
|---|---|---|
| `APPLIED` | いいえ | 行を削除しました。`stopReason` を参照。 |
| `NO_CHANGE` | いいえ | 1 行も削除しなかったか、報告だけのポリシーです。 |
| `NOT_ALLOWED` | いいえ | `allowedOperations` に `ROW_DELETE` がありません。 |
| `UNSUPPORTED` | いいえ | データベースがパージに対応していません。 |
| `DEFERRED_CONCURRENT` | いいえ | ほかの実行が表のロックを持っています。 |
| `DEFERRED_LOCKED` | いいえ | `skipLocked` で、該当する行がすべてロックされていました。 |
| `NOT_APPLIED` | はい | 確認に失敗しました: 計画の問題、権限、時計のずれ、承認済みの計画との不一致。 |
| `PARTIAL_FAILED` | はい | いくつかのバッチをコミットした後、バッチが失敗しました。 |
| `FAILED` | はい | 最初のバッチが失敗しました。 |
| `COMMIT_UNCERTAIN` | はい | コミット中に接続が失敗し、最後のバッチがコミットされたか分かりません。接続は破棄します。 |

保守に共通の状態に合わせ、`NOT_ALLOWED` と `DEFERRED_CONCURRENT` ではタスクは失敗しません。後の種類と
表も実行します。

## 実行記録 {#run-records}

行パージは、パーティションの記録と同じ、適用の実行ディレクトリに書きます。

```text
maintenance/runs/20261225T030000Z-<run id>/
  run.json                  # the run; its rowPurge section has every result
  rowPurge-<plan id>.json   # one table: STARTED before the first batch, then the result
```

記録には、ポリシー、表とその識別子、実データ・承認済み・実際に使ったカットオフ、DELETE 文、削除した行数、
バッチ数、止まった理由が入ります。カットオフ以外のバインド値、パスワード、接続 URL は入りません。開始の
記録を書けなければ、その表はパージしません。

## データベースごとの注意 {#database-notes}

- **PostgreSQL**: バッチは `FOR UPDATE [SKIP LOCKED]` で最大 `batchSize` 行をロックし、同じ文で
  その行の条件をもう一度確かめて削除します。行は、ロックした行の `ctid`(その文の中だけで使います)で
  特定し、パーティション表と継承の子を持つ表では `tableoid` も合わせて使うので、キーは要りません。バッチが
  待っている間にほかのトランザクションが更新した行は、後のバッチで削除されます。ユーザーには表の `SELECT`、`DELETE`、`UPDATE`(行ロックのため)が必要です。実行ロックは
  `pg_try_advisory_lock` です。パーティション表では、ロック待ちの行をほかのトランザクションの更新が別の
  パーティションへ移すと、待っていたバッチは SQLSTATE `40001` で失敗します。バッチはロールバックされ、
  行は残ります。このバッチを再試行するには `maxRetriesPerBatch` を設定します。
- **H2**: `DELETE ... FETCH FIRST ? ROWS ONLY`。`skipLocked` には対応しません。実行ロックは JVM の中だけに
  あり、ほかのプロセスを排除しません。計画は `IN_JVM_RUN_LOCK` の警告でこれを示します。計画と適用の間に
  同じ名前で削除・再作成された表には気づきません。
- **MySQL / MariaDB**: InnoDB の表に `DELETE ... LIMIT ?`。ほかのストレージエンジン、ビュー、システムバージョン管理表には
  対応しません。一意キーは不要で、`skipLocked` には対応しません。セッションがバイナリログを `STATEMENT` 形式で
  書くときは、順序のない `DELETE ... LIMIT` が文ベースのレプリケーションで安全でないため、計画は
  `UNSAFE_EXECUTION_SETTING` で失敗します。`ROW` か `MIXED` を使ってください。`TIMESTAMP` 型の期限列には
  対応しません。`DATETIME` か `DATE` を使ってください。`lockTimeout` は `innodb_lock_wait_timeout` も設定します。
  実行ロックはパーティション保守と共通の `GET_LOCK` です。
- **Oracle**: `DELETE ... AND ROWNUM <= ?`。一意キーは不要で、`skipLocked` には対応しません。Oracle には DML の
  ロックタイムアウトがないため、行ロックを待つバッチを止めるのは `statementTimeout` だけで、JDBC ドライバーが文を
  キャンセルして実現します。次の二つの設定では、待っているバッチにキャンセルが届かず、バッチはほかのトランザクションが
  終わるまで待ちます。`sqlnet.ora` で `DISABLE_OOB=ON` を設定したサーバー(一部のコンテナーイメージがそうです)は、処理中
  にしかキャンセルに気づかず、ロックを待っている間は気づきません。また、ドライバーは既定でキャンセルを帯域外(TCP の
  緊急データ)で送るため、Windows 上の Docker のポート転送のようにそれを落とすネットワークでは、接続プロパティー
  `oracle.net.disableOob=true` を設定してください。ユーザーには表の
  `DELETE` と `SELECT` が必要です。実行ロックは、ユーザーが実行できれば `DBMS_LOCK`、できなければ JVM の中だけに
  あり、`IN_JVM_RUN_LOCK` の警告を出します。
- **SQL Server**: `DELETE TOP (?)`。一意キーは不要です。`skipLocked` は `UNSUPPORTED_OPTION` で拒否します。
  `READPAST` が飛ばすのは読む索引のロックだけなので、ほかの列を更新したトランザクションのロックではバッチが待ちます。
  ロックされた行があるとバッチは `lockTimeout` まで待ちます。再試行するには `maxRetriesPerBatch` を設定してください。
  システム バージョン管理のテンポラル表、履歴表、メモリ最適化表、外部表、FileTable には対応しません。
  クラスター化列ストア索引を持つ表では、`batchSize: auto` のときバッチあたり `50000` 行を使い、
  `COLUMN_STORE_TABLE` の警告を出します（削除は削除ビットマップやデルタストアに記録されるため、領域回収には
  `ALTER INDEX ... REORGANIZE` やパーティションの切り替え・削除を検討してください）。非クラスター化列ストア索引を持つ表では、
  ロック エスカレーションを避けるため行ストアのバッチサイズ（`1000`）を維持しつつ `COLUMN_STORE_TABLE` の警告を出します。
  ユーザーには表の `DELETE` と `SELECT` が必要です。実行ロックは、パーティション保守・索引保守と共通のセッション アプリケーション
  ロックです。
- **Db2 LUW**: `DELETE ... FETCH FIRST CAST(? AS INTEGER) ROWS ONLY`。一意キーは不要で、`skipLocked` には
  対応しません。削除した行が履歴表に移るため、システム期間テンポラル表には対応しません。
  カラム編成表（`TABLEORG = 'C'`）では `batchSize: auto` のときバッチあたり `10000` 行を使い、
  `COLUMN_STORE_TABLE` の警告を出します（`REORG TABLE ... RECLAIM EXTENTS` や古いパーティションの切り離しを検討してください）。
  `lockTimeout` は `SET CURRENT LOCK TIMEOUT` です。実行ロックは Db2 12 以降では `DBMS_LOCK`、Db2 11.5 では JVM の中だけにあり、
  `IN_JVM_RUN_LOCK` の警告を出します。
- **SAP HANA**: バッチは `LIMIT` で選んだ最大 `batchSize` 個のキーの行を、条件をもう一度確かめて削除します。
  表には主キー、または NOT NULL の列からなる一意キーが必要です。`skipLocked` には対応しません。一時表、
  挿入専用表、レプリカ表、仮想表、テンポラル表には対応しません。`COLUMN` 表では `batchSize: auto` のとき
  バッチあたり `10000` 行を使い、`COLUMN_STORE_TABLE` の警告を出します（削除はマージされるまでデルタ／MVCC 領域に
  蓄積するため、大量パージ後の `MERGE DELTA` や古いパーティションの削除を検討してください）。実行ロックは JVM の中だけにあり、
  `IN_JVM_RUN_LOCK` の警告を出します。
- **YugabyteDB**（YSQL 15、2026.1）: YSQL には `ctid` がないので、バッチはキーで行をロックして削除します。
  `DELETE ... WHERE key IN (SELECT key ... LIMIT ? FOR UPDATE OF c [SKIP LOCKED])` の形で、削除する行の条件をもう一度確かめます。
  表には主キー、または NOT NULL の列からなる遅延しない一意キーが必要です。パーティション表は、パーティションキーを含む主キーを使います。
  `skipLocked` に対応します。継承の子を持つ表には対応しません（継承は YugabyteDB の beta 機能です）。
  範囲インデックスとみなすのは、`HASH` の列を含まない `lsm` インデックスだけです。単一列のインデックスは `ASC` か `DESC` を付けない限り `HASH` なので、
  期限の列のインデックスは `(created_at ASC)` のように作ってください。`lockTimeout` は行ロックの待ちを終わらせず、`statementTimeout` が終わらせます。
  実行ロックはパーティション保守と同じ advisory lock です。行パージには `yb_ddl_transaction_block_enabled` は不要です。YSQL 11 には対応しません。
- **CockroachDB**（24.3 と 25.4）: `DELETE ... WHERE <predicate> LIMIT ?` です。一意キーは不要で、`skipLocked` には対応しません。
  行ロックを待ったバッチは、コミットされた行を見て、まだ条件に合う場合だけ削除します。期限の列のインデックスは、
  先頭のキー列が隠れたシャード列になる HASH 分割（`USING HASH`）のものは数えません。`lockTimeout` は行ロックの待ちを終わらせ（`55P03`）、
  `statementTimeout` はバッチを取り消します（`57014`）。直列化の失敗（`40001`）は `maxRetriesPerBatch` まで再試行します。
  CockroachDB は advisory lock の関数を受け付けますが、ほかのセッションを締め出さないので、実行ロックは JVM の中だけにあり、
  `IN_JVM_RUN_LOCK` の警告を出します。同じ表の行パージを 2 つのプロセスから実行しないでください。表への `SELECT` と `DELETE` が必要です。
  パーティション保守には引き続き対応しません。
- **openGauss**（5.0、6.0、7.0 の PG、A、B、C 互換）: PostgreSQL と同じく、`FOR UPDATE [SKIP LOCKED]` で `ctid` によって削除します。
  パーティション表（範囲パーティションで確認）と継承の子を持つ表にも対応し、`skipLocked` にも対応します。
  範囲インデックスとみなすのは、有効な `btree` か `ubtree` のインデックスだけです。openGauss には `lock_timeout` がないので、
  `lockTimeout` は `lockwait_timeout` と `update_lockwait_timeout` を設定します。行ロックの待ちは `YY003`（ロックのタイムアウト）で終わります。
  実行ロックはパーティション保守と同じ advisory lock です。openGauss 5.0 と B 互換（MySQL 互換）のデータベースには表の継承がありません。
  B 互換は 7.0 の `dolphin` 拡張で確認しました。そこでは `||` が `OR` で、真偽値は `1` として読まれます。
- **Informix**（14.10）: 断片化していない表は `rowid` で削除します。
  `DELETE ... WHERE rowid IN (SELECT x.r FROM (SELECT FIRST ? rowid AS r ...) AS x) AND <predicate>` の形で、キーは不要です。
  断片化した表には `rowid` がないので、主キーか NOT NULL の列からなる一意キーが必要で、同じ形で使います。
  `FIRST` は導出表の中でだけ使え、`IN` の副問い合わせに直接は書けません（エラー -944）。`skipLocked` には対応しません。
  データベースはログ付きである必要があり、RAW 表には対応しません。`lockTimeout` は `SET LOCK MODE TO WAIT` で、`statementTimeout` を上限にします。
  JDBC の問い合わせタイムアウトは、ロックの待ちが終わってから文を終わらせるためです。どちらのタイムアウトでも、待っているバッチはロックのタイムアウトとして終わります。
  実行ロックは JVM の中だけにあり、`IN_JVM_RUN_LOCK` の警告を出します。
- **Firebird**（4.0 と 5.0）: `DELETE ... ROWS ?` です。一意キーは不要で、`skipLocked` には対応しません。
  対応するのは永続表だけで、ビュー、外部表、仮想表、グローバル一時表には対応しません。
  有効なインデックスは昇順でも降順でも数えます。式のインデックスは数えず、Firebird 5.0 の部分インデックスも数えません。
  `lockTimeout` はトランザクションの `isc_tpb_lock_timeout`（秒単位）で、`statementTimeout` は JDBC の問い合わせタイムアウトです。
  Firebird はロックの待ちが終わったときもデッドロックのときも同じく `isc_deadlock` を報告するので、どちらもロックのタイムアウトとして
  `maxRetriesPerBatch` まで再試行します。表名にスキーマは付けません。Firebird 3.0 には対応しません。
  その `CURRENT_TIMESTAMP` にはタイムゾーンがないので時計の確認で比べられず、文のタイムアウトもないためです。
  実行ロックは JVM の中だけにあり、`IN_JVM_RUN_LOCK` の警告を出します。
- **HSQLDB**（2.4 以降、2.7 で確認）: `DELETE ... LIMIT ?` です。一意キーは不要で、`skipLocked` には対応しません。
  HSQLDB にはロック待ちのタイムアウトがなく、JDBC の問い合わせタイムアウトもロックを待っている文を終わらせません。
  既定の `LOCKS` トランザクションモードでは、バッチはほかのトランザクションが終わるまで待ちます。
  実行ロックは JVM の中だけにあり、`IN_JVM_RUN_LOCK` の警告を出します。
- **SQLite**: `rowid` を持つ表は `DELETE ... WHERE rowid IN (SELECT rowid ... LIMIT ?) AND <predicate>` で削除し、キーは不要です。
  `WITHOUT ROWID` の表は主キーで削除します。SQLite には日付の型がありません。sqlapp と `CURRENT_TIMESTAMP` が書く
  ISO-8601 の文字列（`YYYY-MM-DD` か `YYYY-MM-DD HH:MM:SS[.SSS]`）の期限は、カットオフを `date(?)` か `datetime(?)` として比べ、
  秒に切り捨てるので、その秒の中の行は後の実行に残ります。タイムゾーン付きの列は `datetime(column)` として比べるので、インデックスは使われません。
  整数は sqlapp が読むのと同じく、Unix 秒、または 10^11 以上ならエポックからのミリ秒（SQLite の JDBC ドライバーが既定で書く形）として、
  ポリシーの `timeZone` で求めたカットオフと比べます。1 つの列に両方の形が混ざっていても構いません。実数のユリウス日は削除しません。部分インデックスと式のインデックスは数えません。
  書き込みはデータベース全体をロックするので、`skipLocked` には対応しません。`lockTimeout` と `statementTimeout` は、
  短いほうを `PRAGMA busy_timeout` に設定して、データベースのロックの待ちを合わせて区切ります。
  SQLite のドライバーは JDBC の問い合わせタイムアウトもビジータイムアウトとして使うので、それは設定せず、待たないバッチには時間の上限がありません。
  外部キーは `PRAGMA foreign_keys` がオフでも報告します。実行ロックは JVM の中だけにあり、`IN_JVM_RUN_LOCK` の警告を出します。
- **DuckDB**（2.0 で確認）: `DELETE ... WHERE rowid IN (SELECT rowid ... LIMIT ?) AND <predicate>` で削除し、キーは不要です。
  DuckDB は範囲を行グループごとの最小値と最大値（ゾーンマップ）で絞り込み、インデックスは使いません（ART インデックスは等価の検索だけに使われます）。
  そのためポリシーには `requireIndex: false` が必要で、計画は `MISSING_INDEX` の警告付きになります。
  `batchSize: auto` のとき DuckDB はバッチあたり `50000` 行を使い、`COLUMN_STORE_TABLE` の警告を出します。
  時間とともに追加された行のように、おおむね期限の順に並んでいれば、この走査は軽くなります。`skipLocked` には対応しません。
  DuckDB はロックを待たず、ほかのトランザクションの書き込みと衝突したバッチはすぐに失敗して、ロックのタイムアウトとして再試行します。
  そのため `lockTimeout` は使わず、`statementTimeout` は文を中断します。DuckDB がこの衝突を見つけるのは、
  ほかのトランザクションがインデックスのある列を変えたときだけです。ほかの列へのコミット前の変更は見えず、行はその変更ごと削除されます（2.0.1 で確認）。
  計画はこれを `CONCURRENT_UPDATE_UNDETECTED` の警告で知らせます。ほかの接続が表に書き込まないときに実行してください。DuckDB の外部キーには動作がないので、参照されている行は削除しません。
  実行ロックは JVM の中だけにあり、`IN_JVM_RUN_LOCK` の警告を出します。DuckDB のファイルは、書き込んでいるプロセスのほかからは開けないので、
  ほかの書き込みはすべて排除されます。
- **SAP ASE**（15.7 以降、16.0 SP03 と jTDS 1.3.1 で確認）: `TOP` にはリテラルしか書けないので、バッチの行数は変数を受け付ける `set rowcount` で制限します。
  `declare @n int select @n = ? set rowcount @n delete from ... where <predicate> set rowcount 0` の形で、キーは不要です。
  全ページロックとデータ行ロックの表、ラウンドロビンのパーティション表で確認しました。`set rowcount` はトリガーの中の文も制限するので、
  有効な削除トリガーがある表は `UNSUPPORTED` として断ります。トリガーがエラーなしに一部の行しか変えなくなるためです。
  安全であれば、実行の間だけトリガーを無効にしてください。失敗したバッチは行数の設定をセッションに残すので、実行は表ごとにそれを `0` に戻します。
  ASE の外部キーには削除時の動作がないので、参照されている行はバッチを失敗させます。`skipLocked` には対応しません。
  `lockTimeout` は `set lock wait` で、秒に切り上げ、最小 1 秒です。セッションのロック待ちは表ごとに元に戻しますが、
  `@@lock_timeout` では区別できないので、`set lock nowait` はサーバーの既定に戻ります。`statementTimeout` は JDBC の問い合わせタイムアウトです。
  `TOP` に上限も書けないので、上限付きの件数も一致する行をすべて数えます。jTDS は `java.time` の値をバインドできないので、
  カットオフとフィルターの値は `java.sql` の値としてバインドします。実行ロックは JVM の中だけにあり、`IN_JVM_RUN_LOCK` の警告を出します。
- **Db2 for z/OS**（機能レベル 500 の 12 と 13。ドキュメントに基づき、サーバーでは試験していません）: `DELETE ... FETCH FIRST ? ROWS ONLY` で削除します。
  z/OS はここに定数か変数しか書けないので、パラメーターはキャストしません。キーは不要で、`skipLocked` には対応しません。
  通常の表、履歴表、アーカイブ表を、パーティションの有無にかかわらず削除します。システム期間テンポラル表とアーカイブが有効な表は断ります。
  削除した行が履歴表やアーカイブ表に移るためで、そちらの表を削除の対象にしてください。式のインデックスと XML のインデックスは数えず、
  情報提供の外部キーは除きます。`lockTimeout` は Db2 13 では `SET CURRENT LOCK TIMEOUT` で、秒に切り上げ、最大 32767 秒とし、表ごとに元に戻します。
  Db2 12 にはこの特殊レジスターがありません。バッチはサブシステムのパラメーター `IRLMRWT` が許す間ロックを待ち、
  JDBC の問い合わせタイムアウトである `statementTimeout` がそれを終わらせます。SQLCODE -911 と -913 は、理由コードが `00C9008E` ならロックのタイムアウト、
  `00C90088` ならデッドロックです。実行ロックは JVM の中だけにあり、`IN_JVM_RUN_LOCK` の警告を出します。
- **Db2 for i**（7.4から7.6。2027-01-01にPUB400 7.5とjt400 21.0.7でJava APIによる基本的な計画・適用を検証。7.4／7.6は未検証）: `DELETE ... FETCH FIRST ? ROWS ONLY` で削除します。
  キーは不要で、`skipLocked` には対応しません。SQL の表を、パーティションの有無にかかわらず削除します。分散（DB2 Multisystem）表とシステム期間を持つ表は断ります。
  行はコミットメント制御の下で削除するので、表はジャーナル処理されている必要があります。そうでなければ最初のバッチが SQL7008 で失敗します。
  数えるのはバイナリー基数インデックスだけで、エンコード・ベクトル・インデックスは数えません。Db2 for i にはセッションのロックのタイムアウトがありません。
  バッチはファイルのレコード待機時間（`WAITRCD`、既定は 60 秒）の間、行のロックを待ち、SQL0913 はロックのタイムアウトです。`lockTimeout` は使いません。
  IBM Toolbox for Java（jt400）では接続プロパティー `query timeout mechanism=cancel` を設定してください。設定しないと、
  `statementTimeout` は見積もり時間だけに基づいて照会管理機能が適用します。実行ロックは JVM の中だけにあり、`IN_JVM_RUN_LOCK` の警告を出します。
  7.5の試験では、ジャーナル処理した通常のSQL表とREAD_COMMITTEDを使い、上限付き／正確な件数取得、承認、削除上限、ロールバック、期限ちょうど・NULL・フィルター対象外の行の保持、外部キー・ポリシー・索引変更による拒否を検証しました。コマンド／YAML、パーティション表・時制表、連鎖削除、トリガーの作用、競合、タイムアウトの実効性はIBM iでは未検証です。
- **Apache Phoenix**（4.7 以降。ドキュメントに基づき、サーバーでは試験していません）: `DELETE ... LIMIT ?` で削除します。キーは不要で、`skipLocked` には対応しません。
  自動コミットがオフのとき、Phoenix はバッチの行を読み、その削除をコミットのときに送るので、`batchSize` は `phoenix.mutate.maxSize` より小さくしてください。
  Phoenix の `DATE`、`TIME`、`TIMESTAMP` の値はエポックからのミリ秒で表した時点です。カットオフはその時点としてバインドし、
  ローカルのカットオフはポリシーの `timeZone` で時点にします。削除するのはグローバル・テナントのユーザー表だけです。
  トランザクション表でない表には行ロックがありません。バッチが読んだ後にほかのクライアントが変えた行は、その変更ごと削除されます。
  計画はこれを `CONCURRENT_UPDATE_UNDETECTED` で知らせます。有効なセカンダリー・インデックスを数えますが、行キーは数えないので、
  期限の列が主キーの先頭にあるときは `requireIndex: false` を設定してください。ロックのタイムアウトはなく、`statementTimeout` は JDBC の問い合わせタイムアウトです。
  実行ロックは JVM の中だけにあり、`IN_JVM_RUN_LOCK` の警告を出します。
- **Microsoft Access**（UCanAccess を通した .mdb と .accdb。UCanAccess 5.5 と Access 2010 のファイルで確認）: `DELETE ... LIMIT ?` で削除します。
  UCanAccess はこれをメモリー上の写しで実行し、コミットごとにファイルへ書き込みます。キーは不要で、`skipLocked` には対応しません。
  削除するのはローカルの表で、リンク・テーブルは断ります。Access のインデックスはすべて数えます。参照整合性のあるリレーションシップは外部キーです。
  連鎖削除のあるリレーションシップでは、関連する行をファイルが削除し、UCanAccess はそれについて無害な「persistence mismatch」を記録することがあります。
  UCanAccess はマクロを実行しないので、削除のデータ マクロは動きません。UCanAccess は Access のロックを取らないので、
  どの計画も `CONCURRENT_UPDATE_UNDETECTED` の警告を出します。ほかに何もファイルへ書き込まないときに実行してください。
  Access も、同じ JVM のほかの接続も同様です。UCanAccess 5.4.0 では、ほかの接続がファイルへの書き込みに失敗し、バッチとデッドロックすることがあります。
  ロックのタイムアウトはなく、`statementTimeout` は JDBC の問い合わせタイムアウトです。実行ロックは JVM の中だけにあり、`IN_JVM_RUN_LOCK` の警告を出します。
- **HiRDB** にはまだ対応していません。HiRDB の `DELETE` には行数の上限がなく、キーを使うバッチを確かめるサーバーがありませんでした。
- **ClickHouse、Vertica、Databricks、Dr.Sum** には対応しません。これらの分析用エンジンは期限の列の範囲にインデックスを使わず、
  保持期間の管理にはバッチでの行の削除が向かないためです。古いパーティションを削除してください。
  Databricks の Delta の `DELETE` には行数の上限がなく、JDBC ドライバーが自動コミットをオンのままにするので、それだけでコミットされ、バッチにできません。
  期限の過ぎた行は 1 つの `DELETE ... WHERE` で削除し、ファイルは `VACUUM` で回収してください。
- **Cloud Spanner** には対応しません。Spanner は、`ROW DELETION POLICY (OLDER_THAN(created_at, INTERVAL 90 DAY))` のような
  行削除ポリシー（TTL）によって、期限の過ぎた行を自分で削除します。sqlapp はこれを Schema モデルの一部として読み取り、生成し、移行します。
  [Spanner モジュール](../../sqlapp-core-spanner/README.md#row-deletion-policies-ttl)を参照してください。
  削除は行の期限が過ぎてからしばらくして裏で行われるので、期限切れの行を見せてはいけない問い合わせには、引き続き条件が必要です。
  状態などほかの列の条件は、ポリシーが指す `TIMESTAMP` の生成列で表せます。

## Java とコマンドの API {#java-and-command-apis}

`PlanMaintenanceCommand` と `ApplyMaintenanceCommand` が `rowPurge` セクションを実行し、
`getRowPurgeResults()` と `getRowPurgeResult()` が詳しい結果を返します。コマンドの下では、
`RowPurgeMaintenance.plan` が接続上でポリシーを計画し、`RowPurgeApplier.apply` が適用します。必要なら
独自の `RowPurgeRunRecorder` を渡せます。Dialect は `Dialect.createRowPurgeSupport()` を提供します。
