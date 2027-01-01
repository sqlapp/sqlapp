# データベースの健全性検査 {#database-health-check}

`checkDatabaseHealth` は、稼働中のデータベースのカタログを読み、障害につながりやすい次の状態を
報告します。

- 値を使い切りつつあるシーケンスと IDENTITY 列
- 存在しているのにデータベースが使っていない索引(ほかの操作の後に使えなくなったもの、無効化されたもの)
- 既存の行が違反しているかもしれない制約と、まったく強制されていない制約
- トランザクション ID の周回が近い PostgreSQL のデータベース(周回の直前に、サーバーはすべての書き込みを拒否します)

カタログビューを読むだけで、何も変更しません。`planMaintenance` と `applyMaintenance` とは別のタスクです。

対応するデータベース:

- **PostgreSQL 10 以降。** Aurora、AlloyDB、EDB、YugabyteDB など、PostgreSQL を基にした
  製品には対応していません。
- **CockroachDB 24.3 以降。** v24.3.39 と v25.4.24 で試験済みです。シーケンスの利用状況
  (`HLT001`、`HLT002`)、無効な索引 (`HLT003`)、未検証の制約 (`HLT008`) を検査します。
  周回 (`HLT006`、`HLT007`)、パーティション索引のアタッチ (`HLT005`)、
  `NOT ENFORCED` (`HLT009`) は CockroachDB には適用しません。
- **SQL Server 2016 以降と Azure SQL。** SQL Server 2017 と 2022 で試験済みです。SQL Server 2016 と
  Azure SQL では試験していません。
- **MySQL 5.7 以降。** 5.7、8.0、8.4、9 で試験済みです。Aurora MySQL、OceanBase など
  MySQL と互換の製品には対応していません。
- **MariaDB 10.5 以降。** 10.5、11.4、11.8 で試験済みです。
- **TiDB 7.5 以降(7.x と 8.x)。** v7.5.6 と v8.5.4 で試験済みです。`AUTO_INCREMENT` の
  利用状況(`HLT001`、`HLT002`)を検査します。TiDB はカタログにシーケンスの現在位置を公開しないため、
  ユーザーシーケンスは判定不能として報告されます。
- **Oracle Database 12c 以降。** 18c XE と 23ai Free で試験済みです。12c、19c、21c とスタンバイでは
  試験していません。Diagnostics Pack のビューは読みません。

それ以外のデータベースでは、何も検査できないためタスクは失敗します。設計は
[データベースの健全性検査の仕様](../development/database-health-check-design.md)にあります。

## 最小の例 {#minimal-example}

```groovy
checkDatabaseHealth {
    dataSource {
        jdbcUrl = providers.environmentVariable('SQLAPP_JDBC_URL')
        username = providers.environmentVariable('SQLAPP_DB_USER')
        password = providers.environmentVariable('SQLAPP_DB_PASSWORD')
    }
    reportFile = layout.buildDirectory.file('reports/database-health.json')
    markdownReportFile = layout.buildDirectory.file('reports/database-health.md')
}
```

必須なのは `dataSource` だけです。コンソールには常に要約を表示します。レポートは、タスクが失敗する前に
書き出します。接続 URL とユーザーは記録しません。

## ルール {#rules}

| ルール | 意味 | 重大度 | データベース |
|---|---|---|---|
| `HLT001` | シーケンスまたは IDENTITY 列の値を `warnAtPercent` 以上使っている | `WARNING` | すべて |
| `HLT002` | 値を `errorAtPercent` 以上使っている、または残りがない | `ERROR` | すべて |
| `HLT003` | 索引が無効(invalid)である。並行操作が完了しなかった、または Oracle で索引が `UNUSABLE` か、その関数が有効でない | `ERROR` | PostgreSQL、CockroachDB、Oracle |
| `HLT004` | 索引が無効化(disabled)されている | `WARNING` | SQL Server、MySQL(MyISAM)、MariaDB(MyISAM、Aria) |
| `HLT005` | パーティションテーブルの索引に、アタッチされていないパーティションがある | `INFO` | PostgreSQL |
| `HLT006` | トランザクション ID またはマルチトランザクション ID を `wraparoundWarnAtPercent` 以上使っている | `WARNING` | PostgreSQL |
| `HLT007` | 同じく `wraparoundErrorAtPercent` 以上使っている | `ERROR` | PostgreSQL |
| `HLT008` | 制約が検証されていない。既存の行が違反している可能性がある | `WARNING` | PostgreSQL、CockroachDB、SQL Server、Oracle |
| `HLT009` | 制約が無効化されている、または `NOT ENFORCED` である。どの行も検査されない | `INFO` | MariaDB、TiDB、CockroachDB 以外のすべて。MySQL では 8.0.16 以降の CHECK 制約 |

シーケンスの上限は、シーケンス自身の範囲と、値を入れる列の型の範囲のうち最も狭いものです。`integer` 列に
値を入れる `bigint` シーケンスは、列の上限に近づいた時点で報告します。分かるのは `DEFAULT` がその
シーケンスを参照する列と、PostgreSQL の所有列だけです。トリガーやアプリケーションから使うシーケンスは
自身の範囲だけで検査し、検出結果にその旨を書きます。

MySQL と MariaDB では `AUTO_INCREMENT` 列を IDENTITY 列として扱います。MySQL のカウンターが型の最大値にある
ときは、残りが多くても 1 つであることを意味します。残りの値は、グローバルの `auto_increment_increment` の刻みで数えます。

MariaDB ではシーケンスも検査します。シーケンスの次の値は、最大でキャッシュサイズ分だけ進んでいます。

Oracle の次の値は `LAST_NUMBER` で、最大でキャッシュサイズ分だけ進んでいます。`SCALE` 付きのシーケンスは、
接頭辞を除いて残る桁数で検査します。セッションシーケンスは、セッションごとに最初から始まるので検査しません。

### 索引 {#indexes}

PostgreSQL では、別のセッションが作成中の索引は報告しません。

Oracle の索引は、テーブルやパーティションを移動または交換すると `UNUSABLE` になります。問い合わせはその索引なしで
何も言わずに動きますが、一意キーや主キーを強制する索引なら、テーブルの変更が失敗します。関数索引の関数が
存在しないか無効になると、挿入がすべて失敗します。部分索引が `INDEXING OFF` のパーティションで使えないのは
意図した状態なので、報告しません。

不可視の索引は報告しません。サーバーが最新の状態に保っており、隠すのは意図した決定だからです。

### 制約 {#constraints}

`HLT008` は、2 段階の変更や一括ロードの後に残った制約を見つけます。PostgreSQL では `NOT VALID` で追加した制約、
SQL Server では `WITH NOCHECK` で追加した制約や、`WITH CHECK` なしで有効に戻した制約、Oracle では
`ENABLE NOVALIDATE` で有効にした制約です。新しい行は検査されますが、
既存の行は検査されておらず、オプティマイザーも制約を利用できません。検出結果には、検証に使う文を載せます。
その文はテーブル全体を読み、違反する行があると失敗するので、先に違反する行を探してください。

`HLT009` は、意図して強制していない場合もあるため、情報として扱います。問題として扱うには、ポリシーファイルの
`ruleSeverities` で重大度を上げてください。

継承した制約やパーティションに引き継がれた制約は、親について 1 回だけ報告します。SQL Server の
`NOT FOR REPLICATION` の制約は、検証してもサーバーが信頼しないため、未検証としては報告しません。Oracle のビューの
制約は、強制されることがないので報告しません。

MySQL は、`foreign_key_checks = 0` でロードした後などに、既存の行を検査したかどうかを記録しません。そのため
`HLT008` は未対応と表示します。MariaDB も記録せず、制約を個別に無効化することもできないので、
`HLT008` と `HLT009` のどちらもありません。

### トランザクション ID の周回 {#transaction-id-wraparound}

通常は PostgreSQL が自分で周回を防ぎます。自動バキュームは、経過が `autovacuum_freeze_max_age`(既定は
2 億、約 9%)に達したテーブルを処理します。そのため 50% に達したデータベースでは、自動バキュームが妨げられて
いるか、追いついていません。検出結果には、調べる対象を載せます。

- 接続中のデータベースで最も古い 3 つのテーブル。異常終了したセッションが残した一時テーブルも含みます。
- 処理を妨げている古いトランザクション、準備済みトランザクション、レプリケーションスロット。

古いデータベースが 1 つあるとサーバー全体の書き込みが止まるため、1 回の実行でサーバーの全データベースを
検査します。テーブルを知るには、報告されたデータベースに接続して実行してください。これらのルールに `schemas` は
適用しません。データベースを除くには、その名前を `excludeObjects` に書きます。

## 設定 {#settings}

| 設定 | 既定値 | 意味 |
|---|---|---|
| `rules` | そのデータベースが対応する全ルール | 検査するルール ID。対応していないルールを明示するとタスクは失敗する |
| `schemas` | 全ユーザースキーマ | スキーマ名または `*` を使うパターン |
| `excludeObjects` | なし | `schema.sequence`、`schema.table`、`schema.table.index`、`schema.table.constraint`、`schema.table.column` の名前または `*` を使うパターン。`HLT006` と `HLT007` ではデータベースの名前 |
| `warnAtPercent` | `70` | `HLT001` のしきい値 |
| `errorAtPercent` | `85` | `HLT002` のしきい値。`warnAtPercent` より大きく 100 以下 |
| `wraparoundWarnAtPercent` | `50` | `HLT006` のしきい値。2,147,483,648 個の ID に対する割合 |
| `wraparoundErrorAtPercent` | `75` | `HLT007` のしきい値。`wraparoundWarnAtPercent` より大きく 100 以下 |
| `failOnSeverity` | `ERROR` | `INFO`、`WARNING`、`ERROR`、`NONE` のいずれか |
| `failOnIndeterminate` | `true` | 検査できなかったものがあれば失敗する |
| `policyFile` | なし | 重大度の上書き、抑止、失敗条件を書く YAML のポリシー。[`checkSchemaDrift`](schema-drift.md) と同じ形式 |
| `statementTimeout` | `PT60S` | カタログを読む各問い合わせの ISO-8601 形式のタイムアウト |
| `reportFile`、`markdownReportFile` | なし | JSON と Markdown のレポート |

名前は大文字と小文字を区別し、完全一致で比べます。`failOnSeverity` と `failOnIndeterminate` は、タスクか
ポリシーファイルのどちらか一方だけに設定してください。

## 権限と不完全な検査 {#privileges-and-incomplete-checks}

検査できなかったものは「判定不能」として報告します。`checkSchemaDrift` や `diagnoseDdlRisk` と違い、
既定でタスクは失敗します。

- **PostgreSQL と CockroachDB:** シーケンスの最終値を読むには、そのシーケンスの `SELECT` または `USAGE` が必要です。
  PostgreSQL 14 以降では、ロール `pg_read_all_data` があれば全シーケンスを読めます。
  索引、制約、PostgreSQL の周回のルールに権限は不要です。
- **SQL Server:** カタログビューは、ユーザーに見えないオブジェクトをエラーなしで省きます。データベースの
  `VIEW DEFINITION` を付与してください。ほかの権限は不要です。
- **SQL Server:** 列のデフォルトがスキーマなしでシーケンスを参照し、同じ名前のシーケンスが複数の
  スキーマにある場合、それらのシーケンスは判定不能になります。
- **MySQL、MariaDB、TiDB:** サーバーは、権限のないテーブルをエラーなしで省きます。`*.*` の `SELECT` を、直接またはデフォルト
  ロールで付与してください。
- **TiDB:** `information_schema.SEQUENCES` は現在のシーケンス位置を公開しないため、ユーザーシーケンスは判定不能として報告されます。必要に応じて `excludeObjects` で除外するか、`failOnIndeterminate = false` を設定してください。
- **MySQL と MariaDB:** 先頭の列の値ごとに行へ番号を振る MyISAM や Aria のテーブルは、次の値がカタログに
  ないため、その列は判定不能になります。
- **MariaDB:** `SELECT` 権限のないシーケンスは判定不能になります。
- **MariaDB 10.5:** 列のデフォルトが使うシーケンスに `SELECT` と `INSERT` の両方の権限がないユーザーは、サーバーの制限で
  そのテーブルを読めません。このテーブルは判定不能になります。シーケンスに両方を付与するか、`excludeObjects` でテーブルを
  除いてください。MariaDB 10.6 にはこの制限はありません。
- **Oracle:** `SELECT_CATALOG_ROLE` があれば全スキーマが見えます。なければ、ユーザーがアクセスできる
  オブジェクトだけを読みます。

MySQL、MariaDB、Oracle では、一部のスキーマしか見えないユーザーでも、その範囲なら完全に検査できます。`schemas` に
パターンを使わずに指定してください。MySQL と MariaDB ではユーザーが `SELECT` を持つデータベース、Oracle ではユーザー自身の
スキーマです。

```groovy
checkDatabaseHealth {
    schemas = ['APP']
}
```

抑止で受け入れられるのは検出結果であり、判定不能ではありません。ユーザーが読めないオブジェクトは
`excludeObjects` で除くか、`failOnIndeterminate = false` を設定してください。

## 検出結果を受け入れる {#accepting-a-finding}

Markdown レポートには、検出結果ごとに、ポリシーファイルへ追加する項目を載せます。

```yaml
suppressions:
  - id: "accept-disabled-index"
    ruleId: HLT004
    target:
      schema: dbo
      type: INDEX
      parent: orders
      name: ix_orders_bulk
    reason: "Disabled between nightly loads"
```

除外したオブジェクトは検査しません。抑止した検出結果はレポートに残ります。
