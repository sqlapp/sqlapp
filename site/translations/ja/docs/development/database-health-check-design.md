# データベースの健全性検査: 読み取りのみの予防的な検査 {#database-health-check-read-only-preventive-checks}

[ドキュメント索引](../README.md) · [開発者向け索引](README.md)

状態: フェーズ 1 から 3 は実装済みです(2026-12-27)。[利用者向けガイド](../gradle-plugin/database-health.md)を
参照してください。

`checkDatabaseHealth` は、稼働中のデータベースのカタログを読み、障害につながりやすい状態を報告します。
対象は、値を使い切りつつあるシーケンスと IDENTITY 列、存在しているのにデータベースが使っていない索引、
検証されていない制約、およびトランザクション ID の周回が近い PostgreSQL のデータベースです。何も変更せず、変更の実行を自分から提案することもありません。

[DDL リスク診断](ddl-risk-diagnostics-design.md)の診断モデルと、
[スキーマドリフトの一致検査](schema-drift-match-check-design.md)を土台にします。

## 決定事項 {#decisions}

- **独立したタスクにする。** `checkDatabaseHealth` は `maintenance.yaml` のセクションではありません。
  `planMaintenance` は承認できる計画を書き、`applyMaintenance` は既定で全セクションを実行します。検査には
  適用するものがありません。メンテナンスのワークフローを 1 つにする理由は種類の順序(索引を再構築する前に
  行を削除する)ですが、検査に順序はありません。
- **既存の診断モデルを使う。** 結果は `RuleOutcome`、重大度は `DiagnosticSeverity`、失敗条件と抑止は
  `DiagnosticPolicy` です。OK/WARNING/ERROR/UNSUPPORTED をまとめた状態は作りません。
- **検査できなかったものを健全と表示しない。** [完全性](#completeness)を参照してください。
- **SARIF には対応しない。** `SarifReport` は Schema XML ファイルの行を指しますが、この検査にはその
  ファイルがありません。

## ルール {#rules}

ルールセットは `sqlapp-health`、バージョン 1 です。ルール ID は変更も再利用もしません。

| ルール | 意味 | 既定の重大度 | PostgreSQL 10 以降 | SQL Server 2016 以降、Azure SQL | MySQL 5.7 以降 | MariaDB 10.5 以降 | Oracle 12c 以降 |
|---|---|---|---|---|---|---|---|
| `HLT001` | シーケンスまたは IDENTITY 列が値の `warnAtPercent` 以上を使っている | `WARNING` | 対応 | 対応 | 対応 | 対応 | 対応 |
| `HLT002` | シーケンスまたは IDENTITY 列が値の `errorAtPercent` 以上を使っている、または残りがない | `ERROR` | 対応 | 対応 | 対応 | 対応 | 対応 |
| `HLT003` | 索引が無効(invalid)。ほかの操作の後に使えなくなった | `ERROR` | 対応 | 該当なし | 該当なし | 該当なし | 対応 |
| `HLT004` | 索引が無効化(disabled)されている | `WARNING` | 該当なし | 対応 | MyISAM | MyISAM、Aria | 該当なし |
| `HLT005` | パーティションテーブルの索引が未完成。アタッチされた索引がないパーティションがある | `INFO` | 対応 | 該当なし | 該当なし | 該当なし | 該当なし |
| `HLT006` | データベースがトランザクション ID またはマルチトランザクション ID の `wraparoundWarnAtPercent` 以上を使っている | `WARNING` | 対応 | 該当なし | 該当なし | 該当なし | 該当なし |
| `HLT007` | 同じく `wraparoundErrorAtPercent` 以上を使っている | `ERROR` | 対応 | 該当なし | 該当なし | 該当なし | 該当なし |
| `HLT008` | 制約が新しい行には適用されるが、既存の行については検証されていない | `WARNING` | 対応 | 対応 | 記録なし | 記録なし | 対応 |
| `HLT009` | 制約がどの行にも強制されていない | `INFO` | 18 以降 | 対応 | 8.0.16 以降 | 該当なし | 対応 |

しきい値 2 つを 2 つのルールにしたのは、`DiagnosticRule` の既定の重大度が 1 つで、重大度の上書きや抑止が
ルール単位で効くためです。1 つのルールにすると、上書きで両方の段階が同じ重大度になります。1 つの
オブジェクトについては、2 つのうち重い方だけを報告します。

索引の無効化は意図したものかもしれないので、`HLT004` は警告です。ほかの操作の残りである `HLT003` とは
別のルールにします。

PostgreSQL を基にした製品(Aurora、AlloyDB、EDB、YugabyteDB、CockroachDB など)は、対応を引き継ぎません。MySQL を基にした製品も同じです。
確認できたものから追加します。下限の SQL Server 2016 は、この検査を提供する範囲であり、カタログビューの制約では
ありません。Azure SQL は製品バージョンを 12 と返すので、Dialect のリゾルバーが `EngineEdition` で判別します。

## シーケンスと IDENTITY の使用率 {#sequence-and-identity-usage}

計算には `BigDecimal` と専用のカタログ問い合わせを使います。Schema モデルの列リーダーは使いません。次の
IDENTITY 値を `long` で持つため、最後の値を払い出した `bigint` の IDENTITY で桁あふれするからです。

- **次の値。** 生成器が次に払い出す値です。[設計原則](design-principles.md)の `nextValue` と同じ考え方です。
  未使用の生成器では開始値です。
- **範囲。** 生成器の範囲(`MINVALUE`、`MAXVALUE`)と、値を入れる全列の整数型の範囲の共通部分です。列が
  複数あれば、最も狭いものを使います。
- **シーケンスの列。** PostgreSQL では、所有列(`OWNED BY`、IDENTITY)と、`DEFAULT` がシーケンスを参照する
  全列です。SQL Server では、`DEFAULT` がシーケンスを参照する全列です。SQL Server は既定では `db_owner` に
  しか `sys.sql_expression_dependencies` を読ませないので、参照はデフォルトの定義文から取ります。サーバーは
  定義文を `NEXT VALUE FOR [schema].[name]` の形で保存します。関数、トリガー、アプリケーションの中での利用は
  カタログから分かりません。列が分からないシーケンスの検出結果には、シーケンスの範囲だけを検査したと書きます。
- **起点。** 使用済みとして数える最初の値です。昇順の生成器では、開始値と 1 の小さい方で、範囲の下限を
  下回りません。降順では、開始値と -1 の大きい方で、範囲の上限を上回りません。範囲の端だけでは不十分です。
  1 から始まる SQL Server の `bigint` シーケンスは `MINVALUE` が -2^63 なので、最初から半分使ったことに
  なります。開始値だけでも不十分です。`START WITH 2000000000` で作り直したシーケンスが未使用に見えます。
- **使用率。** 起点から次の値の手前までの値の数を、起点から上限までの値の数で割ります。どちらも増分単位で
  数えます。`used >= threshold` のとき、丸めずに判定して報告します。次の値が上限を超えていれば、残りはなく
  使用率は 100% です。次の値が上限と同じなら、残りは 1 つです。
- **`CYCLE`。** 循環する生成器は、自身の範囲を使い切りません。ただし、列がその範囲全体を格納できない場合は
  検査します。生成器が一周する前に、列の上限で挿入が失敗するからです。この場合の起点は範囲の下限(降順では
  上限)です。
- **キャッシュ。** カタログの値は、最後に払い出した値より最大でキャッシュサイズ分だけ進んでいることが
  あります。安全側の誤差なので補正しません。
- **MySQL。** `information_schema.TABLES.AUTO_INCREMENT` を読みます。8.0 以降の値は最大で 1 日古いキャッシュから
  返り、空のときに読まれたテーブルでは `NULL` のままです。そこでリーダーは、自分のセッションの
  `information_schema_stats_expiry` を 0 にし、後で元に戻します。ヒントの `SET_VAR` はこの変数を受け付けません。
  カウンターは、型の最大値を使う前も使った後も最大値のままなので、残り 1 つは既にないことがあります。列が
  索引の先頭でない MyISAM のテーブルでは、カウンターがグループごとにあり、カタログは常に 1 を返すので、
  `INDETERMINATE` です。
- **MariaDB。** `AUTO_INCREMENT` は MySQL と同じですがキャッシュはなく、InnoDB は最大値を使うとその 1 つ先に
  進みます(`bigint unsigned` を除く)。シーケンスの状態はシーケンス自体にしかなく、テーブルのように読みます。
  使うのは `next_not_cached_value` で、キャッシュした値の次の値です。`information_schema.SEQUENCES` は新しい
  バージョンにしかなく、この値を含みません。`UNION ALL` の 1 文で 100 個のシーケンスを読みます。読めない
  シーケンスがあると文が失敗するので、そのシーケンスだけになるまで分割します。増分の 0 は
  `auto_increment_increment` を意味します。サーバーは、`DEFAULT` のシーケンスをスキーマ付きで引用符に入れて
  保存します。
- **Oracle。** `SEQUENCES` ビューの `LAST_NUMBER` を読みます。開始値はディクショナリにないので、1(降順では -1)と
  みなします。列は、`DATA_DEFAULT` がシーケンスを参照する列と IDENTITY 列です。IDENTITY 列は、生成された
  `ISEQ$$` の名前ではなく列として報告します。`EXTEND` なしの `SCALE` シーケンスは、最大値のうち 6 桁を接頭辞に
  使うので、最大値よりずっと前に `ORA-64603` になります。値の長さはすべて同じなので、列の型とは比べません。
  セッションシーケンスと、ごみ箱にあるテーブルのシーケンスは除きます。

## 索引の状態 {#index-states}

**PostgreSQL。** `pg_index.indisvalid = false` は並行作成の実行中にも成り立つので、無効な索引は次の順に
判定します。

1. パーティションテーブルの索引(`relkind = 'I'`)なら `HLT005`。`ON ONLY` で作った索引は、全パーティションに
   アタッチされた索引ができるまで無効です。
2. `pg_stat_progress_create_index`(PostgreSQL 12 以降)に載っていれば作成中なので、報告しません。
3. 並行の索引操作が取るロック(`SHARE UPDATE EXCLUSIVE` 以上)を別のセッションがテーブルに持っていれば
   `INDETERMINATE`。PostgreSQL 10 と 11、`DROP INDEX CONCURRENTLY`、およびユーザーに詳細が見えない進捗の
   行に対応します。
4. それ以外は `HLT003`。

カタログの行とロックは同じ瞬間に読まれないので、その間に終わった作成が失敗に見えることがあります。最初の
読み取りで `HLT003` の候補があれば、文をもう一度実行し、2 回とも候補だった索引だけを報告します。

**SQL Server。** ユーザーテーブルとビューの `sys.indexes.is_disabled = 1` です。クラスター化索引の場合は
テーブルにアクセスできなくなるので、理由にその旨を書きます。

**MySQL と MariaDB。** 索引を無効化できるのは、MyISAM と MariaDB の Aria だけです(`DISABLE KEYS`)。このようなテーブルのダンプはロードのために
無効化するので、ロードが中断すると無効のまま残ります。

**Oracle。** `STATUS = 'UNUSABLE'`(パーティションとサブパーティションを含む)と `FUNCIDX_STATUS = 'DISABLED'` を
`HLT003` とします。`HLT004` ではなくエラーにするのは、多くが移動の残りであり、テーブルの変更が失敗するからです。
キーを強制する索引なら `ORA-01502`、関数がなくなった場合はすべての挿入が `ORA-30554` になります。ローカルの
部分索引は、テーブルのパーティションが `INDEXING OFF` なら使えないのが設計どおりです。パーティションは位置で
対応付けます。失敗したオンライン作成と、ドメイン索引の状態は検査しません。

不可視の索引は、どのデータベースでも報告しません。最新の状態に保たれており、隠すのは意図した決定だからです。

## 制約の状態 {#constraint-states}

- **2 つのルール。** 検証されていない制約の多くは、2 段階の変更や一括ロードの残りです。強制されていない制約は、
  カタログに記録された決定なので、情報にとどめます。
- **PostgreSQL。** テーブルとドメインの CHECK、外部キー、NOT NULL の制約について、`pg_constraint.convalidated` と、
  18 以降の `conenforced` を読みます。強制されていない制約は検証もされていませんが、報告するのは `HLT009` だけです。
  `conislocal = false` の行は除きます。親テーブルから来た制約で、参照先のパーティションごとに作られる内部の外部キーの
  行も含みます。親を検証すれば、これらも検証されます。
- **SQL Server。** `sys.foreign_keys` と `sys.check_constraints` の `is_disabled` と `is_not_trusted` を読みます。
  無効化された制約は信頼もされていませんが、報告するのは `HLT009` だけです。`NOT FOR REPLICATION` の制約は、
  `WITH CHECK CHECK CONSTRAINT` の後も信頼されないままなので(SQL Server 2022 で確認)、`HLT008` の対象外です。
- **MySQL。** CHECK 制約の `TABLE_CONSTRAINTS.ENFORCED` を読みます。`foreign_key_checks = 0` でのロードは
  記録されないので、`HLT008` には対応しません。
- **MariaDB。** 同じく記録がなく、`NOT ENFORCED` もありません。`check_constraint_checks` はセッションの検査だけを
  止め、跡を残しません。どちらのルールにも対応しません。
- **Oracle。** CHECK、NOT NULL、主キー、一意、外部キーの制約の `STATUS` と `VALIDATED` を読みます。
  `DISABLE VALIDATE` は報告しません。サーバーがテーブルの変更をすべて拒否するので、制約は成り立っています。
  ビューの制約は `DISABLE NOVALIDATE` にしかできないので除きます。
- **検査しないもの。** カタログビューしか読まないため、実際に違反する行があるかどうかは調べません。トリガーを
  無効にした PostgreSQL の外部キーも対象外です。

## トランザクション ID の周回 {#transaction-id-wraparound}

- **測る値。** `pg_database.datfrozenxid` と `datminmxid` の経過を、2^31 に対する割合で表します。2^31 は、古い行が
  未来のものに見え始める経過です。サーバーはその少し前に止まります。PostgreSQL 14 以降では、残り 300 万です。
- **サーバーの全データベース。** `template0` も含みます。最も古い 1 つが、全体の書き込みを止めるからです。
  `schemas` は適用しません。スキーマを絞った利用者が、この検査を止めるつもりとは考えにくいためです。
- **データベースごとに検出結果は 1 つ。** トランザクション ID とマルチトランザクション ID は、原因も対処も同じ
  です。理由にはしきい値を超えた方を、事実には両方を載せます。
- **既定値。** 50% と 75% です。正常な状態が違うので、シーケンスのしきい値とは分けます。自動バキュームは
  `autovacuum_freeze_max_age`(2 億、約 9%)から働きます。75% は 16.1 億で、`vacuum_failsafe_age`(16 億)と
  ほぼ同じです。PostgreSQL 14 以降の VACUUM は、ここから索引の掃除など、必須でない処理を省きます。50% なら、対処に使える ID が
  約 10 億残っています。
- **対処の手がかり。** 経過だけでは対処できません。そこで、接続中のデータベースで最も古い 3 つのテーブルと、
  `autovacuum_freeze_max_age` より古く、回収を妨げているものを載せます。後者はセッション、準備済み
  トランザクション、レプリケーションスロットです。VACUUM を実行中のセッションは除きます。終了させると状態が
  悪化するからです。準備済みトランザクションとスロットの名前はレポートに載りますが、ユーザーと文は載りません。
  経過は、他人のセッションの分も含めて誰でも読めます(10、14、18.4 で確認)。
- **検査しないもの。** マルチトランザクションのメンバー領域と、`autovacuum_freeze_max_age` などのテーブル単位の
  設定です。

## 完全性 {#completeness}

| 状況 | 結果 |
|---|---|
| PostgreSQL: シーケンスに `SELECT` も `USAGE` もない | そのシーケンスは `INDETERMINATE`。`last_value` は未使用でも権限不足でも `NULL` になるので、同じ文で権限も読む |
| PostgreSQL: スタンバイ上の UNLOGGED シーケンス | そのシーケンスは `INDETERMINATE` |
| SQL Server: データベースに `VIEW DEFINITION` がない | カタログビューは失敗せずに行を省くので、ルール全体が `INDETERMINATE`。見えるものは検査する |
| SQL Server: デフォルトがスキーマなしでシーケンスを参照し、複数のスキーマに同じ名前がある | それらのシーケンスは `INDETERMINATE` |
| MySQL、MariaDB: `*.*` の `SELECT` がない。情報スキーマのビューはロールを含まないので、`SHOW GRANTS` から読む | ルール全体が `INDETERMINATE`。ただし `schemas` が、ユーザーが `SELECT` を持つデータベースだけを指定していれば別 |
| MySQL、MariaDB: MyISAM や Aria のテーブルのグループごとのカウンター | その列は `INDETERMINATE` |
| MariaDB: シーケンスに `SELECT` がない | そのシーケンスは `INDETERMINATE` |
| MariaDB: `TABLES` にあるのに `COLUMNS` に 1 行もないテーブル。10.5 は、デフォルトのシーケンスに `SELECT` と `INSERT` の両方がないユーザーに、エラーなしで列を隠す | シーケンスのルールで、そのテーブルは `INDETERMINATE` |
| MariaDB: サーバーが開けず、`TABLES` の `ENGINE` が空のテーブル。上の場合は、定義がキャッシュにあるかどうかで変わる。行は `TABLE_ROWS` などの統計を選んだときにしか出ない | 索引のルールで、そのテーブルは `INDETERMINATE` |
| Oracle: `DBA_` ビューを読めない | `ALL_` ビューを読む。ルール全体が `INDETERMINATE`。ただし `schemas` がユーザー自身のスキーマだけを指定していれば別 |
| Dialect がルールに対応していない | カバレッジに `UNSUPPORTED` と記載。`rules` でそのルールを指定した場合、または検査できたルールが 1 つもない場合は、ポリシーが失敗する |
| `schemas` に合う検査対象がない | 重大度 `WARNING` の設定診断 |
| `excludeObjects` のパターンに合うものがない | オブジェクトは増減するので、重大度 `INFO` の設定診断 |

- `failOnIndeterminate` の既定値は、**このコマンドに限り** `true` です。`DiagnosticPolicy.DEFAULT` は変えません。
  抑止は判定不能には効かないので、ユーザーが読めないオブジェクトは `excludeObjects` で除きます。
- レポートには、ルールごとに検査した数、除外した数、読んだカタログビューを記録します。SQL Server で個別の
  オブジェクトに付けた `DENY` は検出しません。
- 健全なオブジェクトは数えるだけで、一覧にはしません。評価は検出結果と判定不能についてだけ書きます。

`RuleEvaluation.changeId` には、レポートの対象 ID(`S1`、`S2` など)が入ります。対象は構造化したターゲットを
持ちます。ターゲットのカタログは設定しません。1 回の実行が読むデータベースは 1 つであり、設定しなければ抑止を
環境間で共有できるからです。

## タスクの設定 {#task-settings}

必須なのはデータソースだけです。

```groovy
checkDatabaseHealth {
    dataSource {
        jdbcUrl = providers.environmentVariable('SQLAPP_JDBC_URL')
        username = providers.environmentVariable('SQLAPP_DB_USER')
        password = providers.environmentVariable('SQLAPP_DB_PASSWORD')
    }
}
```

| 設定 | 既定値 | 意味 |
|---|---|---|
| `rules` | そのデータベースが対応する全ルール | 検査するルール ID |
| `schemas` | 全ユーザースキーマ | スキーマ名または `*` を使うパターン |
| `excludeObjects` | なし | `schema.sequence`、`schema.table`、`schema.table.index`(または `.constraint`、`.column`)の名前か `*` を使うパターン。周回のルールではデータベースの名前 |
| `warnAtPercent` | `70` | `HLT001` のしきい値 |
| `errorAtPercent` | `85` | `HLT002` のしきい値。`warnAtPercent` より大きく 100 以下 |
| `wraparoundWarnAtPercent` | `50` | `HLT006` のしきい値 |
| `wraparoundErrorAtPercent` | `75` | `HLT007` のしきい値。`wraparoundWarnAtPercent` より大きく 100 以下 |
| `policyFile` | なし | 重大度の上書き、抑止、失敗条件を書く YAML のポリシー。`checkSchemaDrift` と同じ形式 |
| `failOnSeverity` | `ERROR` | `INFO`、`WARNING`、`ERROR`、`NONE` のいずれか |
| `failOnIndeterminate` | `true` | [完全性](#completeness)を参照 |
| `statementTimeout` | `PT60S` | カタログを読む各問い合わせのタイムアウト |
| `reportFile` | なし | JSON レポート |
| `markdownReportFile` | なし | Markdown レポート |

しきい値は出発点であり、ベンダーの推奨値ではありません。名前は大文字と小文字を含めて完全一致で比べます。
専用の設定ファイルはありません。共有したい内容はポリシーファイルに書けるからです。

レポートは、ポリシーでタスクが失敗する前に書き出します。実行する文の数は、MariaDB のシーケンスを除いて、オブジェクトの数に依存しません。

## モジュール {#modules}

| モジュール | 変更 |
|---|---|
| `sqlapp-core` | `dev.sqlapp.data.db.health`: ルール、使用率の計算、検査、結果。`Dialect.createHealthCatalogReader()`。`EvidenceMethod.DATABASE_CATALOG` |
| `sqlapp-core-postgres`、`sqlapp-core-sqlserver`、`sqlapp-core-mysql`、`sqlapp-core-mariadb`、`sqlapp-core-oracle` | カタログの問い合わせ |
| `sqlapp-command` | `CheckDatabaseHealthCommand`、JSON、Markdown、コンソールのレポート |
| `sqlapp-gradle-plugin` | `CheckDatabaseHealthTask` |

モジュールの依存は追加しません。

## フェーズ {#phases}

1. PostgreSQL と SQL Server の `HLT001` から `HLT005`。
2. `HLT006` から `HLT009` と、MySQL、Oracle。
3. MariaDB。

重複、冗長、未使用の索引は、この検査のルールではなく、独立した
[索引の利用状況レポート](index-usage-report-design.md)で扱います。読み取りのない索引は手がかりであって、
誤った状態ではないからです。SARIF は予定していません。データベースの状態には、指し示すファイルの行が
ありません。

## テスト {#tests}

- データベースなし: しきい値ちょうどとわずかに届かない場合。次の値が上限の 1 つ手前、上限、上限超え
  (`bigint` を含む)。降順、負数、増分付きのシーケンス。広い列と狭い列での `CYCLE`。複数の列。起点。
  絞り込み。対応していないルール。ポリシーと既定値の違い。
- コマンド: ポリシーの失敗より前にレポートを書くこと。誤った設定。
- Docker: PostgreSQL 10、11、16、18 と SQL Server 2017、2022。それぞれ権限のないユーザーでも試し、並行作成の
  実行中も試す。
- Docker: MySQL 5.7、8.0、8.4、9、MariaDB 10.5、11.4、11.8、Oracle 18c XE、23ai Free。それぞれ、1 つのスキーマしか見えないユーザーでも
  試す。記載した対処で検出がなくなる。
- Docker での周回: PostgreSQL 10、14、18.4。`pg_resetwal` で次の ID を 56% と 79% まで進める。別のサーバーでは、
  古いセッション、準備済みトランザクション、レプリケーションスロットを残す。どちらでも、記載した対処で検出が
  なくなる。スタンバイは試していない。

## 出典 {#sources}

2026-12-26 に確認しました。上記の MySQL と Oracle の事実は、2026-12-27 に MySQL 5.7 と 8.4、Oracle 18c と 23ai で
確かめたものです。MariaDB の事実は 10.5、10.6、10.11、11.4、11.8 で確かめました。

- PostgreSQL: [pg_sequences](https://www.postgresql.org/docs/current/view-pg-sequences.html),
  [pg_index](https://www.postgresql.org/docs/current/catalog-pg-index.html),
  [CREATE INDEX](https://www.postgresql.org/docs/current/sql-createindex.html),
  [progress reporting](https://www.postgresql.org/docs/current/progress-reporting.html),
  [explicit locking](https://www.postgresql.org/docs/current/explicit-locking.html),
  [preventing wraparound failures](https://www.postgresql.org/docs/current/routine-vacuuming.html#VACUUM-FOR-WRAPAROUND)
- SQL Server: [sys.sequences](https://learn.microsoft.com/en-us/sql/relational-databases/system-catalog-views/sys-sequences-transact-sql),
  [sys.identity_columns](https://learn.microsoft.com/en-us/sql/relational-databases/system-catalog-views/sys-identity-columns-transact-sql),
  [metadata visibility](https://learn.microsoft.com/en-us/sql/relational-databases/security/metadata-visibility-configuration),
  [HAS_PERMS_BY_NAME](https://learn.microsoft.com/en-us/sql/t-sql/functions/has-perms-by-name-transact-sql),
  [disabled indexes](https://learn.microsoft.com/en-us/sql/relational-databases/indexes/disable-indexes-and-constraints)
