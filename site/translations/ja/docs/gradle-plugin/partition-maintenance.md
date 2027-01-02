# パーティションの保守 {#partition-maintenance}

sqlapp は、表の日付パーティションを前もって用意しておけます。保守のポリシーファイル `maintenance.yaml` の `partitions` セクションに各表の時間による分割の仕方を書き、`planMaintenance` がポリシーとデータベースを比べて足りないものを報告し、`applyMaintenance` が足りないパーティションを作成します。ポリシーとタスクの両方が許可した場合は、期限切れのパーティションの切り離しも行います。ファイルのほかのセクションは[データベースの保守](../development/maintenance.md)で定めています。この版が対応するのは `partitions` だけで、ほかのセクションがあるファイルはエラーです。

| タスク | 内容 | データベースへの影響 |
|---|---|---|
| `planMaintenance` | 現在の区間とその後の区間のパーティションを計画し、期限切れのパーティションを一覧にし、実行できないことを報告します | 読み取りのみ |
| `applyMaintenance` | 現在の区間とその後の区間で足りないパーティションを作成し、許可されていれば期限切れパーティションの処理（切り離し、退避、削除、直接削除・移動）を実行します | パーティションを作成します。切り離し・退避・削除・移動はポリシーとタスクの両方が許可した場合だけです |

`expiry` の設定がなければ、期限切れのパーティションは報告するだけです。`expiry` により切り離したパーティションは、タスクとポリシーの両方で `archive` や `drop` を許可しない限り、行を持ったまま通常の表として残ります。[期限切れのパーティションを切り離す](#detaching-expired-partitions)および[切り離したパーティションの退避と削除](#archiving-and-dropping-detached-partitions)を参照してください。

## 最小の例 {#minimal-example}

`maintenance.yaml`:

```yaml
partitions:
  - id: events-monthly
    table: public.events
    interval: MONTH
    timeZone: Asia/Tokyo
    ahead: 3
    retention:
      months: 12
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
}
```

`gradlew planMaintenance` は計画を `build/maintenance/plan.json` に書き、要約をコンソールに出力します。`gradlew applyMaintenance` は計画し直してから、足りないパーティションを作成します。プラグインと JDBC ドライバーの設定は [はじめに](getting-started.md) を参照してください。

表は通常、`date`、`timestamp`、`timestamp with time zone` のいずれか 1 列、または[式のキー](#expression-keys)の 1 つで、すでに RANGE パーティション分割されています。例：

```sql
CREATE TABLE public.events (
    id bigint NOT NULL,
    created_at timestamptz NOT NULL
) PARTITION BY RANGE (created_at);
```

対応するデータベースでは、`partitionBy`（および必要に応じて `start` や `subpartitionBy`）を指定して、空の通常テーブルをそのままパーティション表として初期化することもできます。[空テーブルの初期化](#initializing-an-empty-table)を参照してください。

## ポリシーの設定 {#policy-settings}

| 設定 | 意味 |
|---|---|
| `id` | 必須。計画、記録、レポートで使う、変わらないポリシーの識別子です。ファイル内で重複できません。 |
| `table` | 必須。`schema.table`、または表が 1 つのスキーマにしかない場合は `table`。複数のスキーマに同じ名前がある場合はエラーです。 |
| `interval` | 必須。`HOUR`、`DAY`、`MONTH`、`YEAR` のいずれかです。地域時刻の 1 時間、または暦の 1 日、1 か月、1 年ごとに 1 つのパーティションです。 |
| `yearStartMonth` | 任意。`YEAR` のときだけ指定できます。年の最初の月で、1〜12、既定は `1` です。`4` にすると、年 `2026` は 2026-04-01 から 2027-04-01 までの年度になります。 |
| `timeZone` | 必須。日と月の始まり、および現在の区間を決めるタイムゾーンで、`Asia/Tokyo` や `UTC` などです。必ず指定するので、結果はタスクを実行するマシンに左右されません。 |
| `ahead` | 現在の区間の後に用意しておく区間の数です。既定は `1`。`0` の場合は現在の区間だけです。 |
| `retention` | 任意。パーティションを残す期間で、現在の区間の始まりから数えます。`interval` の単位で `hours: n`、`days: n`、`months: n`、`years: n` のいずれかを指定し、`n` は 1 以上です。期限切れのパーティションを決めるだけで、それだけではどの操作も許可しません。 |
| `expiry` | 任意。期限切れのパーティションをどうするかです。`retention` が必要です。[期限切れのパーティションを切り離す](#detaching-expired-partitions)を参照してください。 |
| `maxPartitions` | 任意。保持する区間（`ahead + 1` と `retention` の合計）の上限です。超えるポリシーはその表を止めます（`MANY_PARTITIONS`）。数えるのはポリシーの区間で、実在するパーティション数ではありません。デフォルトパーティション、ポリシー外のパーティション、まだ切り離していないパーティションは数えません。指定しない場合、PostgreSQL ではパーティションが多いと計画が遅くなるため、1,000 を超えると警告します。 |
| `defaultPartition` | 任意。`moveRows: true` と `maxRows: n` で、新しいパーティションの行をデフォルトパーティションから移します。[デフォルトパーティションからの行の移動](#moving-rows-out-of-the-default-partition)を参照してください。 |
| `fileGroup` | 任意（SQL Server）。`ALTER PARTITION SCHEME ... NEXT USED`（および初期化時の `ALL TO (...)`、既定は `PRIMARY`）に使うファイルグループです。すでにパーティション化されている表で省略した場合は、最後のパーティションと同じファイルグループを使います。 |
| `partitionBy` | 任意。空の通常テーブルを初期化する際の RANGE パーティションキー列名です（すでにパーティション化されている表ではキー照合に使われ、不一致時は `KEY_MISMATCH` を報告します）。[空テーブルの初期化](#initializing-an-empty-table)を参照してください。 |
| `start` | 任意。空テーブルを初期化する際に最初に作成する区間です（`YYYY-MM-DD` または ISO-8601 の地域日時）。すでにパーティション化されている表では無視されます。 |
| `subpartitionBy` | 任意。MySQL、MariaDB、OceanBase 4.2+ MySQL、PostgreSQL 11+、Oracle 18c+、SAP HANA 2.0+ における空テーブル初期化および照合用の複合 `HASH` サブパーティション設定（`type: HASH`、`column`、`count`）です。MySQL、MariaDB、OceanBase MySQL では、整数列は `SUBPARTITION BY HASH`、対応する非整数列（`VARCHAR`、`BINARY`、MariaDB の `UUID` など）は `SUBPARTITION BY KEY` を使います（`TEXT`、`BLOB`、`JSON`、空間型は拒否されます）。SQL Server と TiDB では `UNSUPPORTED_OPERATION` として報告します。 |
| `nameTemplate` | 任意。新しいパーティションの名前です。`{table}` は表の名前、`{start:pattern}` は区間の始まりを `DateTimeFormatter` のパターンで書いたものです。既定は、`HOUR` では `{table}_p{start:yyyyMMddHH}`、`DAY` では `{table}_p{start:yyyyMMdd}`、`MONTH` では `{table}_p{start:yyyyMM}`、`YEAR` では `{table}_p{start:yyyy}`（区間が始まる年）です。現在、`ahead`、保持する区間の名前はすべて違っていなければなりません（`NAME_IN_USE`）。 |

表がすでにパーティション化されている場合、パーティションのキーとその型は表から決まります。`partitionBy`（および `subpartitionBy`）を指定すると、表がポリシーと一致しているかを検証します。未知のキー、型の誤り、足りない値はエラーです。エラーはすべて、`policies[1].retention` のように場所付きで報告され、ファイルが正しくなるまでデータベースは読みません。

サブパーティションのポリシーでは、複数列キーや式ではなく、単一列を指定します。
列はSchema上の名前との完全一致を優先し、大小文字だけ異なる表記は一意に解決できる場合だけ受け入れます。
OracleとPostgreSQLでは、解決した列の識別子を比較し、引用識別子の大小文字を区別します。
PostgreSQLでは、すべての葉の `MODULUS` が設定した分割数に等しく、重複しない `REMAINDER` で
ハッシュ空間全体を覆う必要もあります。境界が欠落・読取不能、またはmodulusが混在する場合は
`KEY_MISMATCH` を報告します。

### 区間と境界 {#periods-and-bounds}

- 計画の対象は、現在の区間と、その後の `ahead` 個の区間です。`MONTH`、`ahead: 3` で 2026-12-05 に実行すると、区間は 2026-12、2027-01、2027-02、2027-03 です。過去の足りない区間は補いません。
- 境界は `timeZone` の暦に従います。1 日を 24 時間として数えることはしません。
- `date` のキーは日付を使います。`timestamp` のキーは `timeZone` の地域の日時を使います。`timestamp with time zone` のキーは、`timeZone` の地域の日時が表す瞬間を使い、`'2027-01-01 00:00:00+09:00'` のようにオフセット付きで書きます。そのため、セッションのタイムゾーンで境界が変わることはありません。
- `timestamp with time zone` のキーで、真夜中の夏時間の切り替えなどにより、区間の境界が地域の時刻に存在しない、または 2 回ある場合はエラーです（`LOCAL_TIME_NOT_UNIQUE`）。境界をずらすことはしません。
- `HOUR` には `timestamp` か `timestamp with time zone` のキーが必要です。`timestamp with time zone` のキーでは夏時間の切り替えが必ず時の境界に当たるため、`America/New_York` のように今後オフセットが変わるタイムゾーンでは表を止めます（`TIME_ZONE_NOT_FIXED`）。`UTC` か、`Asia/Tokyo` のようにそうした変更のないゾーンを使ってください。`timestamp` のキーは地域時刻を持つので、どのゾーンでも使えます。飛ばされた 1 時間は空のパーティションになり、2 回ある 1 時間は 1 つのパーティションを共有します。`HOUR` では、適用を 1 時間に 1 回以上、`ahead` を 2 以上にして実行してください。
- 同じ境界を持つ既存のパーティションは、名前に関係なく作成済みの区間とみなします。複数の区間を含むパーティションは、構成の違いとして報告します（`COVERED_BY_LARGER_PARTITION`）。分割はしません。
- 上限が保持期間の境界以前のパーティションは期限切れです。境界をまたぐパーティションは残します。
- パーティションは表と別のスキーマにあってもかまいません。どのスキーマにあっても見つけます。

### 式のキー {#expression-keys}

PostgreSQL では、キーを次の形の式 1 つにすることもできます。`hour`、`day`、`month`、`year` は `interval` と同じにします（`yearStartMonth` が 1 以外の `YEAR` に合う式はありません）。

```sql
PARTITION BY RANGE (date_trunc('month', created))
PARTITION BY RANGE (date_trunc('day', created AT TIME ZONE 'Asia/Tokyo'))
PARTITION BY RANGE (date_trunc('month', created, 'Asia/Tokyo'))
```

- 1 つ目は `timestamp` 列に使います。2 つ目と 3 つ目は `timestamp with time zone` 列に使います。3 つ目は、その `date_trunc` が `IMMUTABLE` になった PostgreSQL 16 以降が必要です（PostgreSQL 15 以前はこのキーを作成できません）。`timestamp with time zone` 列や `date` 列への `date_trunc('month', created)` は、PostgreSQL 自体が拒否します。
- キーのタイムゾーンは、ポリシーの `timeZone` と同じで、`Asia/Tokyo` のような IANA の地域名か `UTC` でなければなりません。略称、`+09` のようなオフセット、`Etc/` の名前には対応しません。
- キーは、文字列ではなくカタログから、関数、引数の型、定数、列、演算子クラスで認識します。別のスキーマの同名関数、キャスト、ほかの単位、それ以外の形は、理由を付けて `UNSUPPORTED_KEY` になります。`interval` と違う単位は `KEY_UNIT_MISMATCH`、違うタイムゾーンは `KEY_TIME_ZONE_MISMATCH` です。
- 境界は `'2026-12-01 00:00:00'` のようなキーの値です。3 つ目の形では、境界と保持期間の境界を、キーの単位とタイムゾーンでデータベースが計算します。計画はそれを UTC の瞬間として持ち、境界が重複したり逆行したりすると表を止めます（`KEY_BOUNDS_INVALID`）。
- 境界がキーの月や日の始まりにない既存のパーティションは、区間に対応付けられないため表を止めます（`BOUND_NOT_ALIGNED`）。
- デフォルトパーティションからの行の移動では、sqlapp が `pg_catalog` の関数で書いたキーの式を境界と比べます。キーが `NULL` の行はデフォルトパーティションに残ります。
- 計画の対象にはキー（`key`：種類、形、列、単位、タイムゾーン、演算子クラス）が出て、キーが変わると `stateFingerprint` が変わります。
- YugabyteDB では、確認するまで式のキーを `UNSUPPORTED_KEY` として報告します。

### パーティションの名前 {#partition-names}

新しい名前は、データベースの識別子の長さの上限と照らし合わせます。上限はデータベースから、そのエンコーディングのバイト数として読みます（PostgreSQL では `server_encoding` での `max_identifier_length` バイト）。長すぎる名前はエラーで（`NAME_TOO_LONG`）、短くすることはしません。上限またはエンコーディングが分からない場合、操作は準備できていないものとして適用しません。ほかの表が使っている名前はエラーです（`NAME_IN_USE`）。

## 空テーブルの初期化 {#initializing-an-empty-table}

対象が通常（非パーティション）の空テーブルであり、ポリシーに `partitionBy` が指定されている場合、`planMaintenance` は `INITIALIZE_TABLE` 操作を計画し、`applyMaintenance` は初期パーティション（`start` から `current + ahead` まで）を持つ RANGE パーティション表へ変換します。

```yaml
partitions:
  - id: events-monthly
    table: public.events
    interval: MONTH
    timeZone: Asia/Tokyo
    ahead: 2
    partitionBy: created_at
    start: "2026-01-01"
    subpartitionBy:
      type: HASH
      column: tenant_id
      count: 4
```

- **空テーブルの保護**: 初期化は空テーブルに対してのみ実行されます。行が存在する表は計画時・適用時ともに `TABLE_NOT_EMPTY` で失敗します。`applyMaintenance` の実行時は、排他ロックを取得したうえで DDL 実行直前にもう一度空であることを確認します。
- **キーと制約の整合**: 主キーや一意制約・一意インデックスは `partitionBy`（および設定時は `subpartitionBy.column`）を含んでいる必要があります。
- **スキーマ差分の維持**: 初期化後は、定義側のスキーマが通常の `CREATE TABLE` のままでも、スキーマ比較（`diffSchemaXml`、`generateDiffSql`）は既定で DB 側のパーティション構成を維持します（[アップグレード](../upgrading.md)を参照）。
- **PostgreSQLの再作成**: 旧テーブルを削除する前に、外向きの外部キーをモデル化されたオプションとともに再作成します。
  仮想外部キーは論理上の定義だけを維持します。元の所有者と、付与オプションを含むテーブル・列の権限を
  同じトランザクション内で復元します。再作成した表に余分な既定権限を加えず、新規の期間テーブルと
  HASHの葉も元の所有者に所属させます。所有者以外が付与元となる権限は、その権限チェーンを正確に再現できないため、
  DDL前に `INITIALIZATION_BLOCKED` として報告します。初期化前に所有者から権限を再付与してください。
- **初期化結果が不明な場合**: 接続断やコミット結果不明の後は、RANGEキー、サブパーティション構成、
  すべての初期期間を検証します。元の空テーブルが変わっていなければ `VERIFIED_NOT_APPLIED`、
  部分適用や構成の不一致があれば `NEEDS_REVIEW` を報告します。
- **Dialect ごとの対応**:
  - **MySQL 8.0+ / MariaDB 10.5+**（および Aurora MySQL）: `ALTER TABLE ... PARTITION BY RANGE ... [SUBPARTITION BY HASH|KEY (...) SUBPARTITIONS <count>] (...)`（整数列には `HASH`、対応する非整数列には `KEY` を使用し、既存の `HASH` / `KEY` サブパーティション表をどちらも受け入れます）。期限切れのサブパーティション付き期間は期間単位の `DROP_PARTITION`（`PARTITION_DROP` の許可が必要）に対応します。`DETACH` は自動フォールバックせず `UNSUPPORTED_OPERATION` として拒否されます。
  - **TiDB 7.5+**: 空テーブルに対する `ALTER TABLE ... PARTITION BY RANGE ... (...)`（`subpartitionBy` は `UNSUPPORTED_OPERATION`）。
  - **OceanBase 4.2+ MySQL**: 空テーブルに対する `ALTER TABLE ... PARTITION BY RANGE ... [SUBPARTITION BY HASH|KEY (...) SUBPARTITIONS <count>] (...)`（整数列には `HASH`、対応する非整数列には `KEY` を使用）。期限切れのサブパーティション付き期間は期間単位の `DROP_PARTITION`（`PARTITION_DROP` の許可が必要）に対応します。
  - **PostgreSQL 11+**（および `yb_ddl_transaction_block_enabled` と `enable_object_locking_for_table_locks` を有効にした YugabyteDB 15+、実験的対応の Aurora PostgreSQL、AlloyDB、EDB Oracle）: トランザクション内での再作成と入れ替えにより初期化し、`HASH` サブパーティションのリーフ（`<period>_h<i>`）作成とカタログ上のブロッカー検査（ビュー、ルール、トリガー、外部キー、パブリケーション）を行います。期限切れのサブパーティション付き期間は期間単位の `DETACH`（`CONCURRENTLY` を含む）と切り離し後の `drop` に対応します。`ALTER TABLE ... SET SCHEMA` は子リーフを移動しないため、`archive` は `UNSUPPORTED_OPERATION` として拒否されます。
  - **SQL Server 2016 SP1+**: 専用の `PARTITION FUNCTION`（`pf_<schema>_<table>`）と `PARTITION SCHEME`（`ps_<schema>_<table>`）を作成し、クラスター化・非クラスター化の全インデックスと PK/UNIQUE 制約をスキームへ揃えます。`subpartitionBy` は `UNSUPPORTED_OPERATION` として報告します。
  - **Oracle 18c+（12.2 以降の Dialect モデル）**: `ALTER TABLE ... MODIFY PARTITION BY RANGE (...) [SUBPARTITION BY HASH (...) SUBPARTITIONS <count>] (...) UPDATE INDEXES`。Oracle の DDL は実行直前に暗黙 `COMMIT` を行うため（直前の `LOCK TABLE` が解放される）、`planMaintenance` は初期化中の同時書き込みを運用で止めるよう促す `WARNING` を出力します。期限切れのサブパーティション付き期間は期間単位の `DROP_PARTITION`（`PARTITION_DROP` の許可が必要）に対応します。`DETACH` は自動フォールバックせず `UNSUPPORTED_OPERATION` として拒否されます。
  - **SAP HANA 2.0+**: 空のカラムテーブルに対する `ALTER TABLE ... PARTITION BY RANGE (<col>) (PARTITION ...)`（`subpartitionBy` 指定時は heterogeneous の `SUBPARTITION BY HASH (<subcol>) PARTITIONS <count>`。自動コミット DDL のため、初期化中の同時書き込みを運用で止めるよう促す `WARNING` を出力）。
  - **IBM Db2 LUW 11.5 / 12.1**: 外部キー・トリガー・依存ビュー/MQT を持たない空の行編成テーブルに対するトランザクション内での再作成と入れ替え（`CREATE TABLE ... PARTITION BY RANGE (...) (...)`、`DROP TABLE`、`RENAME TABLE`、およびインデックス再作成。`subpartitionBy` は `UNSUPPORTED_OPERATION`）。
  - **IBM Informix 14.10+**: dbspace が判明している空の通常テーブル（非サブテーブル）に対するトランザクション内の `ALTER FRAGMENT ON TABLE ... INIT FRAGMENT BY EXPRESSION (...)`（`subpartitionBy` は `UNSUPPORTED_OPERATION`）。
  - **対象外**: ClickHouse と Vertica は `INSERT` 時にパーティションを自動生成するため、初期化は `UNSUPPORTED_OPERATION` として報告します。

## 計画の読み方 {#reading-the-plan}

ポリシーごとに 1 つの状態が付きます。

| 状態 | 意味 |
|---|---|
| `NO_CHANGE` | すべての区間にパーティションがあります。 |
| `CHANGES` | 作成、切り離し、または保留中の切り離しの完了を行うパーティションがあります。 |
| `UNSUPPORTED` | 表、そのキー、またはデータベースに対応していません。 |
| `VALIDATION_FAILED` | ポリシーまたはデータベースの状態が検証を通りませんでした。 |

`UNSUPPORTED` と `VALIDATION_FAILED` は成功として数えません。区間が既存のパーティションの一部と重なる場合や、既存のパーティションの境界を読めない場合は、その表全体を止めます（`stopped: true`）。その表には何も計画せず、問題の一覧に影響する区間を示します。ほかの表は計画します。

JSON の計画（`formatVersion: 1`）は、計画した種類ごとのセクションを `kinds` の下に持ちます。`kinds.partitions` セクションは独自の `formatVersion` を持ち、次のものが入ります。

| 部分 | 内容 |
|---|---|
| `baseTime`、`policies[].policy` | 計画の基準時刻と、既定値を解決したポリシー |
| `environment`、`database` | 製品、版、識別子の上限、データベースの識別情報 |
| `policies[].target` | 表、キーの列と型、現在の区間の始まり、表の OID |
| `policies[].operations` | 実行する順の操作の一覧：`FINALIZE_PARTITION`、`CREATE_PARTITION`、`DETACH_PARTITION` の順で、それぞれ名前、境界、SQL、その SQL をトランザクション内で実行できるか、前提条件、`ready` |
| `policies[].retention` | 保持期間の境界、期限切れのパーティション、`deferredByLimit`（`maxPerRun` のために後の実行へ回した期限切れのパーティションの数） |
| `policies[].issues` | 各問題の重要度、コード、パーティション、区間、メッセージ |
| `summary` | 状態ごとのポリシーの数 |

前提条件の状態は `CONFIRMED`、`UNCONFIRMED`、`ENFORCED_BY_DDL` のいずれかです。SQL があり、`UNCONFIRMED` の前提条件がない操作は `ready` です。`ready` は成功を約束するものではありません。権限、ロック、タイムアウトは適用時に確認するためです。`ENFORCED_BY_DDL` は、DDL の実行時にデータベースが条件を確認することを表します。デフォルトパーティションがある場合、パーティションの追加は表のロックを持ったままデフォルトパーティションを走査します。デフォルトパーティションが大きいと、ロックを長く持ちます。計画は、新しい範囲ごとにデフォルトパーティションに行があるかを読みます。そのような行は、ポリシーが移さない限りエラー `DEFAULT_PARTITION_HAS_ROWS` になります。

| 値 | 用途 |
|---|---|
| `policyFingerprint` | 既定値を解決したポリシーの同一性 |
| `stateFingerprint` | 観測したデータベースの状態の同一性：製品、版、識別子の上限、表、キー、パーティション |
| `planId` | 計画の同一性：両方の fingerprint、基準時刻、解決した操作 |
| `baseTime` | 時刻に依存する判断の再現 |

`planMaintenance` は、`2026-12-05T00:00:00Z` のような ISO-8601 の時刻を `baseTime` に受け取り、別の時刻で計画できます。同じ `baseTime` で同じ計画になるのは、ポリシー、データベースの状態、sqlapp の版も同じ場合だけです。

## 適用 {#applying}

`applyMaintenance` は実行した時刻で計画し直し、表ごとに個別のトランザクションで次の処理を行います。

1. ロックと文のタイムアウトを設定します。
2. その表の実行ロックを、待たずに取得します。
3. 表を読み直し、ロックを持ったまま計画し直します。
4. 表が同じものか、指定されていれば承認済みの計画、前提条件、権限を確認します。
5. 開始を記録し、DDL を順に実行してコミットします。

期限切れのパーティションの切り離しは、その後に別の段階として行います。[期限切れのパーティションを切り離す](#detaching-expired-partitions)を参照してください。失敗した表はロールバックし、ほかの表は続けます。その場合、タスクは失敗します。DDL を自動で再実行することはありません。

| 設定 | 意味 |
|---|---|
| `policyFile` | 必須。保守のポリシーファイルです。 |
| `only` | 適用する種類で、`partitions` のようなセクション名で指定します。既定はファイルのすべてのセクションです。 |
| `approvedPlanFile` | 任意。`planMaintenance` が書いた JSON の計画で、これと照合して適用します。 |
| `outputFile` | 任意。最新実行結果の JSON サマリー（`status`、`successful`、`attentionRequired`、`attentionReasons`、`runDirectory`、`logFile`、セクション別サマリー、`notApproved`、`failures`。パスワードや JDBC URL は含みません）を固定パスに出力します。監視や通知連携に使えます。 |
| `runDirectory` | 実行記録（`run.json`、表ごとの記録、タイムスタンプ付きの `run.log`、ホスト単位ロック `.maintenance.lock`）のディレクトリです。既定は `<project directory>/maintenance/runs` です。指定がなく、以前の版の `<project directory>/partition-maintenance/runs` がある場合、タスクは止まります。`runDirectory` に古いディレクトリを指定するか、記録を移してください。 |
| `lockTimeout` | 1 回のロックを待つ最長の時間で、ISO-8601 の期間で指定します。既定は `PT3S` です。 |
| `statementTimeout` | パーティションの保守の 1 つの文の最長の実行時間で、ISO-8601 の期間で指定します。既定は `PT30S` です。 |
| `allowedOperations` | タスクが実行してよい、データを消すか表を止める操作です。`PARTITION_DETACH`、保留中の切り離しを完了する `PARTITION_FINALIZE`、[切り離した表](#archiving-and-dropping-detached-partitions)の `DETACHED_TABLE_ARCHIVE` と `DETACHED_TABLE_DROP`、[ClickHouse](#clickhouse) と [Vertica](#vertica) の直接の期限切れ処理の `PARTITION_DROP` と `PARTITION_MOVE`、ポリシーが求めるときにデフォルトパーティションから行を移す `PARTITION_DEFAULT_ROW_MOVE`、[行パージ](row-purge.md)の `ROW_DELETE`、[索引メンテナンス](index-maintenance.md)の `INDEX_REBUILD_OFFLINE`、およびローカルの古い実行記録ディレクトリを整理する `housekeeping` の `RUN_RECORD_DELETE` があります。既定は何も許可しません。 |
| `maxClockSkew` | 新しい切り離しを実行するために許す、データベースの時計とタスクの時計の差の上限で、ISO-8601 の期間で指定します。既定は `PT5M` で、無効にはできません。すでに保留中の切り離しの完了には、この時計の確認を使いません。 |
| `maxDuration` | [索引](index-maintenance.md#applying)と[統計](statistics-maintenance.md#applying)のメンテナンスのための、適用全体の最長時間で、ISO-8601 の期間で指定します。これを過ぎた後はこれらの操作を始めず、再開可能な再構築はここで一時停止します。既定はなしです。 |

タイムアウトは 1 ミリ秒から 1 日までです。1 日はこの版の制限です。タイムアウトはロック 1 回、文 1 つごとに適用されるので、作成するパーティションが多い表では、全体ではもっと長くかかることがあります。ロック待ちや文の時間切れは、`LOCK_TIMEOUT` または `STATEMENT_TIMEOUT` として SQLSTATE とともに報告します。

### 結果 {#results}

| 結果 | 意味 |
|---|---|
| `APPLIED` | パーティションを作成し、コミットしました。 |
| `NO_CHANGE` | 作成するものがありません。 |
| `NOT_APPLIED` | 適用していません：計画の問題、未確認の前提条件、権限、承認済みの計画、または差し替えられた表のためです。 |
| `NOT_ALLOWED` | 適用していません：計画がデフォルトパーティションから行を移しますが、`allowedOperations` に `PARTITION_DEFAULT_ROW_MOVE` がありません。その表には何も作成しません。 |
| `DEFERRED_CONCURRENT` | 適用していません：別の実行がその表の実行ロックを持っていました。次の実行で計画し直します。 |
| `FAILED` | DDL または読み取りが失敗し、ロールバックしました。 |
| `COMMIT_UNCERTAIN` | コミットを送りましたが、その結果が分からず、確認もできませんでした。 |
| `VERIFIED_APPLIED` | コミットの結果が分かりませんでしたが、その後に計画したパーティションが見つかりました。この実行がコミットしたことの証明にはなりません。 |
| `VERIFIED_NOT_APPLIED` | コミットの結果が分かりませんでしたが、その後に表が変わっていないことを確認しました。 |
| `NEEDS_REVIEW` | コミットの結果が分からず、表はどちらの状態でもありません。次の実行の前に確認してください。 |

タスクが成功するのは、すべての表が `APPLIED`、`NO_CHANGE`、`VERIFIED_APPLIED` のいずれかで、期限切れの結果と保留中の切り離しの結果が[期限切れの操作の結果](#expiry-results)で成功とするものであり、すべての記録を書けた場合だけです。`DEFERRED_CONCURRENT` はタスクを失敗させます。

コミットの結果が分からない場合、その接続はコミットせずに `abort` でただちに終わらせ、プールに返し、二度と使いません。そのうえで新しい接続が実行ロックを最長 30 秒待って取得し、表を読みます。データベースが同じものだと示せない場合、結果は `COMMIT_UNCERTAIN` のままです。ドライバーが接続を終わらせられない場合、その接続には触れず、閉じもしません。ドライバーによっては、閉じることで開いたトランザクションをコミットしてしまうためです。

### 実行記録 {#run-records}

```text
maintenance/runs/
  20261206T101530Z-<run id>/
    run.json
    <plan id>.json
```

実行ごとに新しいディレクトリを作り、既存の実行は書き換えません。`run.json` には、実行、データベースの識別情報、要約、接続の状態（`OPEN`、`DISCARDED_AND_CLOSED`、`DISCARDED`）が入ります。表ごとのファイルには、計画と fingerprint、実行した SQL、結果、失敗の種類、SQLSTATE が入ります。切り離すパーティションや完了させるパーティションは、その DDL の前に OID と型付きの境界とともに書き（状態は `EXPIRY_STARTED` または `RECOVERY_STARTED`）、表の処理が終わると結果で置き換えます。ファイルは一時ファイルを経由して一度に置き換えます。実行の開始と各表の開始は DDL の前に書き、書けない場合は何も適用しません。コミット後に記録を書けなかった場合は、データベースの結果とは別に報告します。記録にはパスワードや接続 URL を含めません。記録だけを根拠に再実行しないでください。次の実行は必ずデータベースを読みます。

### 承認済みの計画を適用する {#applying-an-approved-plan}

確認したものだけを適用するには、`planMaintenance` の JSON を保存し、`approvedPlanFile` に指定します。承認済みの計画は SQL の入力ではありません。タスクは実行ロックを持ったまま計画し直し、新しい計画が承認済みの計画とデータベースの識別情報、表の OID、`policyFingerprint`、`stateFingerprint`、操作（境界、順序、前提条件を含む）で一致した場合だけ適用します。作成するものがない表も照合します。切り離すパーティションは、切り離す前にもう一度照合します。完了させる保留中の切り離しは承認済みの計画に入っている必要があり、完了後の作成と切り離しは[保留中の切り離しを完了する](#finishing-a-pending-detach)のとおりに照合します。どれかが違う場合、たとえば翌月に入った後は、その表には何も適用しません。新しく計画してください。`kinds.partitions` セクションのない承認済みの計画では、パーティションの保守を何も適用せず `NOT_APPROVED` を報告し、タスクは失敗しません。以前の `planPartitionMaintenance` タスクの計画は拒否するので、計画し直してください。

データベースの識別情報は、PostgreSQL の `system_identifier`、データベースの OID、データベース名です。`system_identifier` は `pg_control_system()` から読みます。ユーザーがこれを実行できない場合、識別情報が不完全になり、承認済みの計画は使えません。データベースの版が変わる前に作った計画は、版が `stateFingerprint` に含まれるため、変更後には一致しません。クラスタの物理コピーは同じ `system_identifier` を持つので、並べて適用先にしないでください。YugabyteDB ではノードごとに `system_identifier` が違うため、代わりに `yb_servers()` の `universe_uuid` を使います。あるノード経由で作った計画を別のノード経由で適用でき、1 回の実行の接続が別々のノードに届いてもかまいません。

## 期限切れのパーティションを切り離す {#detaching-expired-partitions}

`expiry` を設定すると、期限切れのパーティションを切り離します。

```yaml
partitions:
  - id: events-monthly
    table: public.events
    interval: MONTH
    timeZone: Asia/Tokyo
    retention:
      months: 12
    expiry:
      action: DETACH
      mode: NORMAL        # or CONCURRENTLY
      maxPerRun: 1
      finalizePending: false
```

```groovy
applyMaintenance {
    // ...
    allowedOperations = ['PARTITION_DETACH']
}
```

| 設定 | 意味 |
|---|---|
| `action` | 必須。`DETACH` です。パーティションは行を持ったまま通常の表として残ります。 |
| `mode` | 必須。`NORMAL` はトランザクションの中で切り離し、表に `ACCESS EXCLUSIVE` ロックを取ります。`CONCURRENTLY` はトランザクションの外で、親表には弱いロックを取りますが、完了時には子に排他的なロックが必要で、ほかのトランザクションを待つことがあります。PostgreSQL 14 以降が必要で、デフォルトパーティションがあると使えません。 |
| `maxPerRun` | 1 回の実行でその表について切り離す、または完了させるパーティションの最大数です。既定は `1` です。 |
| `finalizePending` | `true` にすると、sqlapp が始めて中断した並行の切り離しを、ほかの何よりも先に完了させます。既定は `false` です。[保留中の切り離しを完了する](#finishing-a-pending-detach)を参照してください。 |

操作は両方の側で許可する必要があります。ポリシーでは `expiry` で、タスクでは `allowedOperations` で許可します。ポリシーの操作をタスクが許可していない場合は `NOT_ALLOWED` になり、タスクは失敗し、何も切り離しません。

- 古いものから順に、上限の境界、スキーマ、名前の順で選びます。`maxPerRun` のために残した期限切れのパーティションは `deferredByLimit` として報告します。これはタスクを失敗させず、後の実行で扱います。
- 切り離すのは、表の直接のパーティションである通常の表だけです。下限が `MINVALUE` のパーティション、外部テーブル、パーティション化されたパーティションは報告し（`EXPIRED_NOT_AUTOMATIC`）、手作業に任せます。デフォルトパーティションが期限切れになることはありません。
- 切り離しは、同じ表の作成の後に、作成が成功した場合だけ行います。切り離しが失敗しても、作成は取り消しません。
- DDL の前に、もう一度実行ロックを取り、計画し直し、承認済みの計画、権限、各パーティションが OID で見てまだ付いていることを確認し、パーティションを記録します。表を参照する外部キーは、切り離すときに PostgreSQL が確認します。それにより拒否された切り離しは `FAILED` です。
- データベースの時計（`clock_timestamp()`）とタスクの時計の差が `maxClockSkew` 以内でなければ、何も切り離しません。`baseTime` を固定した実行は切り離しません。
- `CONCURRENTLY` の `mode` を `NORMAL` に切り替えることはありません。デフォルトパーティションがあるとエラー（`CONCURRENT_DETACH_WITH_DEFAULT`）になり、PostgreSQL 14 より古いデータベースでもエラー（`UNSUPPORTED_OPERATION`）になって、その表を止めます。実行ロックはセッションに対して持ち、DDL を実行する間は `lockTimeout` と `statementTimeout` をセッションに設定し、その後で元に戻します。戻ったことを示せない場合は、接続を捨てます。`statementTimeout` は、`CONCURRENTLY` がほかのトランザクションを待つ時間も制限します。
- 中断した並行の切り離し（たとえば `statementTimeout` によるもの）は、PostgreSQL で保留中のまま残ることがあります。表の切り離しが保留中の間は、どちらのモードでも、その表の新しいパーティションは切り離しません（`PENDING_DETACH`）。

### 保留中の切り離しを完了する {#finishing-a-pending-detach}

保留中の切り離しは `ALTER TABLE ... DETACH PARTITION ... FINALIZE` で完了します。sqlapp がこれを行うのは、次のすべてが成り立つ場合だけです。

1. ポリシーに `finalizePending: true` がある。
2. タスクの `allowedOperations` で `PARTITION_FINALIZE` を許可している。
3. 同じ `runDirectory` の下に、sqlapp による並行の切り離しの開始記録があり、データベース、表の OID、パーティションの OID、名前、境界が一致する。終わらなかった実行や結果が分からない実行の記録も対象です。
4. 承認済みの計画を使う場合、その計画に完了（`FINALIZE_PARTITION`）が入っている。

完了は、作成と新しい切り離しより先に行い、`maxPerRun` に数えます。実行ロックを持ったまま、計画、承認済みの計画、保留中なのがそのパーティションだけであること、その OID、権限をもう一度確認します。記録がない、読めない、または一致しない場合は完了させません。結果には理由を示し、パーティションを確認して手で `FINALIZE` を実行するよう案内します。別の `runDirectory` の記録は見つからないので、別の記録で始めた切り離しは手で完了させてください。完了を実行して成功しなかった場合や、結果が分からない場合は、その実行ではその表のほかの操作をすべて止めます。

完了の DDL を実行する前に再開を拒否した場合、作成は進むことがありますが、タスクは失敗します。保留中の切り離しが残る間、新しい切り離しは始めません。`baseTime` を固定した場合も、自動では再開しません。

切り離しが保留中の間に作った承認済みの計画では、完了の前に計画全体と照合します。完了の後は、完了によって変わる `stateFingerprint` を除いて作成を照合し、完了させるものが残っていないことを求めます。切り離しは、`maxPerRun` から完了の数を引いた数までにしてから照合します。これは計画に載っていたものと同じです。承認済みの計画にない操作は加えません。

### 期限切れの操作の結果 {#expiry-results}

各表の期限切れの結果と保留中の切り離しの結果は、作成の結果とは別に、コンソール、表の記録、`run.json`（`expiryStatus`、`recoveryStatus`）で報告します。

| 結果 | 意味 |
|---|---|
| `NONE` | ポリシーにその操作がありません。 |
| `APPLIED` | パーティションを切り離した、または保留中の切り離しを完了しました。 |
| `NO_CHANGE` | 何もすることがありません。 |
| `NOT_ALLOWED` | ポリシーが求める操作を、タスクが許可していません。 |
| `NOT_APPLIED` | 実行していません：作成の失敗、時計の差、固定した `baseTime`、計画、承認済みの計画、権限、変わったパーティション、または記録のためです。 |
| `DEFERRED_CONCURRENT` | 別の実行がその表の実行ロックを持っていました。 |
| `PENDING_DETACH` | 表の切り離しが保留中で、`FINALIZE` が必要です。 |
| `FAILED` | DDL が失敗しました。 |
| `COMMIT_UNCERTAIN`、`VERIFIED_APPLIED`、`VERIFIED_NOT_APPLIED`、`NEEDS_REVIEW` | 作成と同じです。パーティションは OID で読み直します。 |

`NONE`、`APPLIED`、`NO_CHANGE`、`VERIFIED_APPLIED` が成功で、それ以外の結果はタスクを失敗させます。

コミット後に接続が失われ、再接続でそのコミットを確認できた場合でも、破棄した接続は実行ロックを持っていないため、次のパーティションや表には進みません。対象が残っていれば結果は `NOT_APPLIED` になり、残った対象を示してタスクを失敗させます。確認済みの対象はそれぞれの結果を保ち、残りは次の実行で処理します。`CONCURRENTLY` での切り離しと、アーカイブ・削除の両方に当てはまります。

## 切り離した表の退避と削除 {#archiving-and-dropping-detached-partitions}

切り離したパーティションは通常の表として残ります。`expiry` の `archive` と `drop` は、その表を後の実行で扱います。

```yaml
    expiry:
      action: DETACH
      mode: NORMAL
      archive:
        schema: archive      # must exist; sqlapp does not create it
        maxPerRun: 1
      drop:
        after:
          months: 3          # or days, counted from the detach
        maxPerRun: 1
```

```groovy
applyMaintenance {
    // ...
    allowedOperations = ['PARTITION_DETACH', 'DETACHED_TABLE_ARCHIVE', 'DETACHED_TABLE_DROP']
}
```

| 設定 | 意味 |
|---|---|
| `archive.schema` | `ALTER TABLE ... SET SCHEMA` で表を移すスキーマです。表のインデックス、所有するシーケンス、型も一緒に移ります。 |
| `archive.maxPerRun` | 1 回の実行でポリシーごとに退避する表の上限です。既定は `1` です。 |
| `drop.after` | `days` または `months` で、正の値です。sqlapp が切り離しを確認してからこの期間が過ぎた表を `DROP TABLE ... RESTRICT` で削除します。 |
| `drop.maxPerRun` | 1 回の実行でポリシーごとに削除する表の上限です。既定は `1` です。 |

- 扱うのは sqlapp が切り離した表だけです。同じ `runDirectory` にある以前の実行の記録が、同じデータベースと表について切り離しを確認している必要があります。手で切り離した表や、別の記録で切り離した表は、退避も削除もしません。ある実行で切り離した表は、後の実行で退避または削除します。
- 表は OID で探します。記録した名前のままで、記録したスキーマか退避先のスキーマにあり、パーティションでも継承関係もない通常の表である必要があります。名前を変えた表や別の場所に移した表には触れません。
- `archive` があるときは、退避先のスキーマにある表だけを削除します。1 回の実行で表が進むのは 1 段階だけで、削除はその表の退避が成功したか、退避することがなかったときだけ行います。
- 移動で持っていく名前が退避先のスキーマで使われている場合（`ARCHIVE_NAME_IN_USE`）や、退避先のスキーマがない場合は、計画のエラーです。依存するビューや外部キーがあると削除は `FAILED` になります（`RESTRICT`）。`CASCADE` では何も削除しません。
- 表ごとに個別のトランザクションで、実行ロック、OID での確認、権限、`LOCK TABLE ... IN ACCESS EXCLUSIVE MODE`（`lockTimeout` で上限）、同じ確認をもう一度、開始の記録、DDL の順に行います。ユーザーには表の所有者の権限、表のスキーマの `USAGE`、退避では退避先のスキーマの `CREATE` が必要です。
- コミットの結果がわからないときは、切り離しと同じく確認します。新しい接続、識別情報、実行ロック、OID での表の確認です。
- 退避や削除が終わっていない記録や、結果がわからない記録があると、その表は確認のために止めます（`RETIRE_NEEDS_REVIEW`）。
- `planMaintenance` も同じ記録（`runDirectory`、既定は適用と同じ）を読み、`ARCHIVE_TABLE` と `DROP_TABLE` を表の OID とともに出力します。承認済みの計画には同じ操作が載っている必要があります。

表の記録と `run.json` には、[期限切れの操作の結果](#expiry-results)と同じ結果で `archive` と `drop` の結果（`archiveStatus`、`dropStatus`）が入ります。設計は [partition-retirement.md](../development/partition-retirement.md) にあります。

## デフォルトパーティションからの行の移動 {#moving-rows-out-of-the-default-partition}

パーティションのない区間の行は、デフォルトパーティションに入ります。その区間のパーティションは、それらの行をデフォルトパーティションから移さないと作成できません。ポリシーとタスクの両方が許可するとき、sqlapp がこれを行います。

```yaml
    defaultPartition:
      moveRows: true
      maxRows: 100000      # required with moveRows
```

```groovy
applyMaintenance {
    // ...
    allowedOperations = ['PARTITION_DEFAULT_ROW_MOVE']
}
```

- `maxRows` は、新しいパーティション 1 つに移す行の上限です。それより多い行は計画のエラー `DEFAULT_ROWS_OVER_LIMIT` になり、その表には何も作成しません。
- 計画は、新しい範囲ごとにデフォルトパーティションの行を最大 `maxRows + 1` まで数え、そのパーティションを数えた行数（`defaultRowMove`）とともに `CREATE_PARTITION_MOVING_DEFAULT_ROWS` として挙げます。承認済みの計画には同じ操作が必要ですが、行数は比べません。
- 表またはデフォルトパーティションを参照する外部キーがある、表またはデフォルトパーティションに行トリガーかルールがある、デフォルトパーティションが通常の表ではない、またはパブリケーションがレプリカ識別子のないデフォルトパーティションの削除を公開している場合は、行を移さず、計画のエラー `DEFAULT_ROWS_NOT_MOVABLE` になります。公開されている表は警告 `DEFAULT_PARTITION_PUBLISHED` になります。論理レプリケーションからは、移動が削除と挿入に見えるためです。
- 表のトランザクションの中で、そのようなパーティションごとに次を行います。`lockTimeout` を上限とする `LOCK TABLE <default> IN SHARE ROW EXCLUSIVE MODE`（読み取りは続き、デフォルトパーティションへの書き込みは待ちます）、同じ確認と行数の数え直し、境界と同じ `CHECK` 制約を付けた `CREATE TABLE ... (LIKE <table> INCLUDING DEFAULTS INCLUDING CONSTRAINTS INCLUDING GENERATED INCLUDING STORAGE INCLUDING COMMENTS)`、行数が数えた数と一致しなければならない 1 つの `WITH moved AS (DELETE ... RETURNING ...) INSERT ... OVERRIDING SYSTEM VALUE` 文、`ATTACH PARTITION`、そして `CHECK` 制約の削除です。生成列は計算し直し、識別列の値は保ちます。
- どこかで失敗するとトランザクションをロールバックします。行はデフォルトパーティションに残り、パーティションは作成しません。ATTACH は `ACCESS EXCLUSIVE` ロックの下でデフォルトパーティションを走査し、その時間は `statementTimeout` で制限します。
- 結果は、パーティションごとの `movedRows` を表の記録にも出します。開始の記録には、デフォルトパーティション、その OID、数えた行数を書きます。

PostgreSQL 11 以降、またはテーブル単位のロック(`enable_object_locking_for_table_locks`)を有効にした YugabyteDB YSQL 15 が必要です。テーブル単位のロックがないと、ロックが `0A000` で失敗し、何も変わりません。設計は [partition-default-rows.md](../development/partition-default-rows.md) にあります。

## MySQL {#mysql}

MySQL 8.0 以降で、パーティションの計画と作成、期限切れのパーティションの切り離し、退避、削除ができます（8.0、8.4、9 で確認済み）。表は `database.table` と書きます。ポリシーファイルとタスクは同じです。

| キー | 列 | 区間 |
|---|---|---|
| `RANGE COLUMNS(col)` | `DATE` または `DATETIME` | `date` 列、`timestamp` 列と同じ |
| `RANGE (TO_DAYS(col))` | `DATE` または `DATETIME` | `DAY` 以上 |
| `RANGE (TO_SECONDS(col))` | `DATE` または `DATETIME` | すべて |
| `RANGE (UNIX_TIMESTAMP(col))` | `TIMESTAMP` | すべて。境界は `timeZone` での区間の始まり |
| `RANGE (YEAR(col))` | `DATE` または `DATETIME` | `yearStartMonth` なしの `YEAR` |
| `RANGE (EXTRACT(YEAR_MONTH FROM col))` | `DATE` または `DATETIME` | `MONTH` 以上 |

ほかのRANGEキー、複数列のRANGEキーは `UNSUPPORTED_KEY` です。
単一列のHASH/KEYサブパーティションには、一致する `subpartitionBy` ポリシーが必要です。

- MySQL のパーティションには上限しかなく、新しいパーティションは最も高い上限より上にしか追加できません。`ALTER TABLE ... ALGORITHM=INPLACE, LOCK=NONE, ADD PARTITION` で追加するので、書き込みは止まりません。最も高い上限と現在の区間の間に抜けている区間は、先に 1 区間 1 パーティションで作ります。ポリシーが保つ数より多く抜けていれば、表を止めます（`PERIODS_MISSING`）。
- `MAXVALUE` パーティションがないと、MySQL は最も高い上限より上の行を拒否します（エラー 1526）。2 回の実行の間を余裕をもって覆う `ahead` を選んでください。たとえば月単位で毎日実行するなら `ahead: 3` です。
- `MAXVALUE` パーティションがあると、新しいパーティションは `REORGANIZE PARTITION` で作ります。これは `MAXVALUE` パーティションのすべての行をコピーし、その間は書き込みを止めます（`LOCK=SHARED`）。計画は警告します（`DEFAULT_PARTITION_PRESENT`）。パーティションを先に作って空に保ってください。行がある場合はデフォルトパーティションと同じ扱いです（[デフォルトパーティションからの行の移動](#moving-rows-out-of-the-default-partition)を参照）。`moveRows`、`maxRows`、`PARTITION_DEFAULT_ROW_MOVE` が必要で、すべての行をコピーするので `maxRows` はその全行を数えます。
- 最も低いパーティションは、`NULL` を含めてそれより古い値をすべて受け取ります。
- DDL 文はそれぞれ単独でコミットします。1 つが失敗しても、それより前に作ったパーティションは残ります。結果は `FAILED` で、メッセージがそれらを挙げます。次の実行は最も高い上限から続けます。
- `lockTimeout` は `lock_wait_timeout` に設定し、秒単位に切り上げます。`statementTimeout` は読み取りを `max_execution_time` で、DDL 文を JDBC のクエリタイムアウトで、これも秒単位で制限します。止めた DDL 文は全体がロールバックされます。
- 実行ロックはセッションが持つ `GET_LOCK` です。
- ユーザーには、表、そのデータベース、または全体に対してユーザーに与えた、表への `ALTER` 権限が必要です。ロールを通した権限は見えないので、その場合はその操作を適用しません。表は名前で識別するので、同じ名前で削除して作り直した表は見分けられず、各実行はその時点の表から計画します。
- `expiry` は `mode: NORMAL` だけです。MySQL には切り離しがないので、パーティションの行を、同じデータベースにあるその名前の新しい表と交換し、空になったパーティションを削除します。これは両方の表の `LOCK TABLES` の下で行います（表への書き込みは交換と削除を待ちますが、どちらもメタデータだけを変えます）。切り離した表はインデックスを保ちます。最も低いパーティションも切り離し、次のパーティションがそれより古い値をすべて受け取るようになります。
- キー列が `NULL` の行は最も低いパーティションに入りますが、期限切れではありません。キー列が `NULL` を許す場合、計画は警告し（`NULL_KEY_IN_LOWEST_PARTITION`）、適用は切り離しの前と `LOCK TABLES` の下でもう一度、最も低いパーティションを読みます。そのような行がある間は切り離さず、パーティション名を示すメッセージで期限切れの処理を失敗させます。キー列を `NOT NULL` にするか、それらの行にキーの値を入れてください。日付関数のキー（`TO_DAYS`、`TO_SECONDS`、`YEAR`、`EXTRACT(YEAR_MONTH ...)`）は、ゼロや不正な日付でも `NULL` になります。緩い `sql_mode` では `NOT NULL` の列にもそうした日付が入るため、このキーでは適用が常に最も低いパーティションをインデックスなしで読みます。ほかのパーティションは読みません。
- 切り離しの文は 1 つずつコミットします。途中で止まった切り離しは、パーティションがあるのにその名前の表を残します。これは保留中（`DETACH_PENDING`）として報告し、それが終わるまでほかは切り離しません。`finalizePending: true` と `PARTITION_FINALIZE` の許可があれば、次の実行が実行の記録から、まだ済んでいない段階だけを実行して完了させます。
- `ARCHIVE` は切り離した表を `RENAME TABLE` で移し、`DROP` は `DROP TABLE` で削除します。ビューが使う表は移動も削除もせず、トリガーのある表は移動しません。
- 期限切れには、パーティションと切り離した表を示す InnoDB の `TABLE_ID` を読むための `PROCESS` 権限と、データベースへの `LOCK TABLES` と `CREATE` が必要です。データベース名、表名、パーティション名は英字、数字、`_`、`$` だけにしてください。
- Aurora MySQL も、MySQL と同じに動くという仮定のもとで同じ実装を使います。Aurora では確認していません。[Aurora MySQL の README](../../sqlapp-core-aurora-mysql/README.md#partition-maintenance-and-row-purge-assumed-mysql-behavior) を参照してください。

## TiDB {#tidb}

TiDB 7.5 以降では、計画・適用・復旧の全接続に `tidb.assumeWritesStopped=true` を設定した場合だけ、
切り離し、記録に対応する最終化、アーカイブ、削除に対応します。計画前に対象表への他の全書込み、
バックグラウンドの書込みジョブ、外部 DDL を停止し、実行中の書込みトランザクションの終了を待ってください。
検証と必要な復旧が完了するまで停止を維持します。この設定は呼出し側の宣言を記録するもので、
sqlapp は書込みの停止・検知や実験的なテーブルロックの取得を行いません。
未指定時には従来の直接期限切れ削除と行パージを使います。

通常の操作許可検査と永続的な実行記録も必要です。TiDB の物理 ID で交換と成果物処理を追跡し、
中断した交換は一致する記録の最終化によってのみ再開します。DDL は個別にコミットされます。
結果が不明な場合は成果物と証跡を照合するまで書込みを再開しないでください。
[TiDB の運用上の前提](../../sqlapp-core-tidb/README.md#remaining-write-fencing-limits)を参照してください。

## MariaDB {#mariadb}

MariaDB 10.5 以降（Docker で 10.5、11.4、11.8 を確認済み）で、MySQL と同じ RANGE / RANGE COLUMNS キーとポリシーファイルを使って計画、作成、切り離し、退避、削除ができます。表は `database.table` と書きます。

- パーティション作成は `ALTER TABLE ... ADD PARTITION (...)`、`MAXVALUE` 分割は `ALTER TABLE ... REORGANIZE PARTITION ...` を使います（MariaDB の `ALTER TABLE` 文法ではパーティション操作の前に `ALGORITHM=` や `LOCK=` 句を置けません）。
- MariaDB 10.7 以降（`Mariadb10_70`、11.4 / 11.8 を含む）では、`DETACH` にネイティブの単一文 `ALTER TABLE db.t CONVERT PARTITION p TO TABLE db.p` を使います。保留状態は生じないため `FINALIZE` は提供しません。切り離しには `PROCESS`（`INNODB_SYS_TABLES` 参照用）、表への `ALTER` / `DROP`、データベースへの `CREATE` / `INSERT` 権限が必要です。最も低いパーティションは MySQL と同じように `NULL` のキーを確認し、その行を読んだ場合は `LOCK TABLES db.t WRITE` の下でもう一度読んでから、同じロックの下で変換します。
- MariaDB 10.5 / 10.6（`Mariadb10_50`）では、`DETACH` に MySQL と同じ 6 段階の `CREATE TABLE LIKE` + `REMOVE PARTITIONING` + `LOCK TABLES` + `EXCHANGE PARTITION` + `DROP PARTITION` + `UNLOCK TABLES` 方式と `FINALIZE` 再開を使います。
- `ARCHIVE` は `LOCK TABLES ... WRITE` の下で `ALTER TABLE db.p RENAME TO arch.p` を使って退避します（MariaDB は `LOCK TABLES` 保持中の `RENAME TABLE` をエラー 1192 で拒否するため）。InnoDB の `TABLE_ID`（`information_schema.INNODB_SYS_TABLES`）は維持されます。`DROP` は `DROP TABLE` を実行します。ビューからの参照は `information_schema.VIEWS` で検出し、退避と削除を止めます。
- `lockTimeout` は `lock_wait_timeout`（秒単位、エラー 1205 は `LOCK_TIMEOUT`）、`statementTimeout` は `max_statement_time`（小数秒単位、エラー 1969 は `STATEMENT_TIMEOUT`）および JDBC クエリタイムアウトを設定し、終了後に元に戻します。
- DB 識別子は Primary 状態の Galera クラスタでは `wsrep_cluster_state_uuid`、それ以外では `mariadb-server:<hostname>:<port>:<server_id>` を使います。

## SQL Server {#sql-server}

SQL Server 2016 SP1 以降（Docker で 2017、2019、2022、2025 を確認済み）で、計画、作成、`SWITCH PARTITION` + `MERGE RANGE` による切り離し、退避（`ALTER SCHEMA ... TRANSFER`）、削除（`DROP TABLE`）ができます。表は `schema.table` と書きます。

```yaml
partitions:
  - id: orders-monthly
    table: dbo.orders
    interval: MONTH
    timeZone: Asia/Tokyo
    ahead: 3
    fileGroup: FG_ORDERS
    retention:
      months: 24
    expiry:
      action: DETACH
      mode: NORMAL
      maxPerRun: 1
      archive:
        schema: archive
      drop:
        after:
          months: 3
```

- 対象は `date`、`datetime`、`datetime2`、`datetimeoffset` のいずれか 1 列に対する `RANGE RIGHT` パーティション関数のみです。`RANGE LEFT`、`smalldatetime`、計算列、複数の構成や表で共有されたパーティション関数（`PARTITION_FUNCTION_SHARED`）は `UNSUPPORTED` になります。
- 新しい境界は既存の最も高い境界より上に追加し、境界ごとに `ALTER PARTITION SCHEME ... NEXT USED`（`fileGroup` 指定時はそのファイルグループ、省略時は最後のパーティションのファイルグループ）と `ALTER PARTITION FUNCTION ... SPLIT RANGE (...)` を実行します。最も高い境界より下に抜けている区間は `PERIODS_MISSING` として報告し、補いません。
- 最後のパーティションは最も高い境界以上のすべての値を受け取ります。新境界以上の行は `TOP (maxRows + 1)` で数え、`defaultPartition.moveRows`、`maxRows`、`PARTITION_DEFAULT_ROW_MOVE` がない場合は行のある分割で表を止めます（`DEFAULT_PARTITION_HAS_ROWS`）。
- 期限切れの切り離しは 1 トランザクション内（`mode: NORMAL`、保留状態が生じないため `CONCURRENTLY` と `FINALIZE` は提供しません）で実行します。パーティションと同じファイルグループに整合索引付きのステージング表 `<table>_x<boundary>` を作り、`ALTER TABLE ... SWITCH PARTITION $PARTITION.<fn>(...) TO staging` の後、`ALTER PARTITION FUNCTION ... MERGE RANGE (...)` で空パーティションを統合します。最も低いパーティションを統合した後は、先頭のパーティションがそれより古い値を受け取ります。非整合索引、インデックス付きビュー、非整合列ストア索引がある表は切り離しのみ `NOT_SWITCHABLE` となり、作成は続行します（適用時に切り離しが許可されている場合、作成の実行後に切り離しが `NOT_APPLIED` として報告されるため、エラーは隠れません）。
- 実行ロックは `sp_getapplock`（`Exclusive`, `Transaction`）、`lockTimeout` は `SET LOCK_TIMEOUT`（終了後に復元、エラー `1222` は `LOCK_TIMEOUT`）、`statementTimeout` は JDBC クエリタイムアウトを使います。時計は `SYSDATETIMEOFFSET()`、識別子名は 128 文字の `sysname` 上限で確認し、権限（表・構成・関数への `ALTER`、スキーマへの `CREATE TABLE` / `ALTER`）は `HAS_PERMS_BY_NAME` で確認します。
- DB 識別子に `database_guid` + `DB_NAME()`（`sys.database_recovery_status` を参照できない場合は `SERVERPROPERTY('ServerName')` + `DB_NAME()` にフォールバック）を使うため、Always On 可用性グループのフェイルオーバー後も記録を引き継げます。
- Azure SQL Database（`EngineEdition = 5`）および Azure SQL Managed Instance（`EngineEdition = 8`）は **experimental**（実環境未検証）として有効化しています。Azure SQL Database では `PRIMARY` ファイルグループのみ利用できるため、`fileGroup` は省略するか `PRIMARY` を指定してください。

設計は [partition-sqlserver.md](../development/partition-sqlserver.md) にあります。

## Oracle {#oracle}

Oracle 18c（12.2 以降の Dialect モデル）以降（Docker で Oracle 18c XE 18.4 および Oracle Free 23ai/26ai を確認済み）で、計画、作成、`EXCHANGE PARTITION` + `DROP PARTITION` による切り離しと `FINALIZE` 再開、および `DROP` による退役（`DROP TABLE ... PURGE`）ができます。表は `SCHEMA.TABLE` と書きます。

```yaml
partitions:
  - id: orders-monthly
    table: APP.ORDERS
    interval: MONTH
    timeZone: Asia/Tokyo
    ahead: 3
    nameTemplate: "ORDERS_P{start:yyyyMM}"
    retention:
      months: 24
    expiry:
      action: DETACH
      mode: NORMAL
      maxPerRun: 1
      finalizePending: true
      drop:
        after:
          months: 3
```

- 対象は `DATE` または `TIMESTAMP`（タイムゾーンなし）の単一列による `RANGE` パーティション分割で、任意で `subpartitionBy` と一致する単一列の `HASH` サブパーティションを指定できます。ほかのサブパーティション方式、インターバルパーティション表（Oracle が自動管理するため）、式のキー、複数列のキー、`TIMESTAMP WITH [LOCAL] TIME ZONE`、表レベルの圧縮が有効なパーティション表は `UNSUPPORTED` / `UNSUPPORTED_OPERATION` として報告します。
- パーティションは上限のみを持ちます（`VALUES LESS THAN`）。新しいパーティションは Oracle のパーティション保守 DDL パスを再利用して、最も高い上限より上に `ALTER TABLE ... ADD PARTITION` で追加します。
- `MAXVALUE` パーティションがある場合は `ALTER TABLE ... SPLIT PARTITION` で新しいパーティションを作成します（ローカル索引は `UPDATE INDEXES`、索引構成表では `UPDATE GLOBAL INDEXES` で維持します）。`MAXVALUE` パーティション内の行は `ROWNUM <= maxRows + 1` で数え、行がある場合は `defaultPartition.moveRows`、`maxRows`、`PARTITION_DEFAULT_ROW_MOVE` が必要です（指定がない場合は `DEFAULT_PARTITION_HAS_ROWS`）。
- Oracle の DDL 文はそれぞれ自動コミットするため、作成と切り離しはデータベーストランザクションの外で実行します。
- `expiry` は `mode: NORMAL` のみ（`CONCURRENTLY` は提供しません）と `DROP` 退役（`DROP TABLE ... PURGE`）に対応します。Oracle にはスキーマをまたぐ表のリネームがないため、`ARCHIVE` には対応しません。
- 切り離しは次の 3 つの自動コミット段階で実行します。
  1. `CREATE TABLE schema.p FOR EXCHANGE WITH TABLE schema.parent`
  2. `ALTER TABLE schema.parent EXCHANGE PARTITION p WITH TABLE schema.p WITH VALIDATION UPDATE [GLOBAL] INDEXES`
  3. `ALTER TABLE schema.parent DROP PARTITION p UPDATE [GLOBAL] INDEXES`
  途中で中断した切り離しは、パーティションが残ったまま同じ名前の独立した表を残します（`DETACH_PENDING`）。`finalizePending: true` と `PARTITION_FINALIZE` の許可があれば、次の実行が現在の状態を確認し、実行記録から未完了の段階だけを実行して完了させます（パーティションと独立した表の両方に行がある場合は停止します）。
- 切り離した表は `DATA_OBJECT_ID`（未設定時は `OBJECT_ID`）で追跡し、`DROP` 退役を行います。
- 実行ロックは、ユーザーが `DBMS_LOCK` を実行できるとき（接続ごとに 1 回 `ALL_OBJECTS` から読みます）にそれを使い、できない場合は JVM 内の協調ロックを使って計画で警告します（`IN_JVM_RUN_LOCK`）。このとき、同じ表に対する別プロセスの sqlapp 実行は DB では排他されません。`DBMS_LOCK` 自体のエラーはフォールバックせず、その操作を失敗させます。`lockTimeout` は `ALTER SESSION SET DDL_LOCK_TIMEOUT = <seconds>` に設定し（終了後に復元、`ORA-00054`、`ORA-04021`、`ORA-30006` は `LOCK_TIMEOUT`）、`statementTimeout` は JDBC クエリタイムアウトを使います（`ORA-01013` は `STATEMENT_TIMEOUT`）。
- DB 識別子は `SYS_CONTEXT('USERENV', 'DB_UNIQUE_NAME')` と `CON_NAME`、親表の識別子は `ALL_OBJECTS.OBJECT_ID`、時計は `SYSTIMESTAMP` を使います。識別子は Oracle の 128 バイト UTF-8 上限で確認し、1,000 パーティションを超えるポリシーは警告します（`MANY_PARTITIONS`）。
- 接続ユーザーは表のスキーマを所有しているか、`ALTER ANY TABLE`（作成）、`CREATE ANY TABLE` および `LOCK ANY TABLE` または対象表への `READ` 以外のオブジェクト権限（切り離し）、`DROP ANY TABLE`（削除）の権限が必要です。

## SAP HANA {#sap-hana}

SAP HANA 2.0 以降で、計画、不足している RANGE パーティションの作成（`ALTER TABLE ... ADD PARTITION`）、`PARTITION OTHERS` の行移動ガード、および期限切れパーティションの報告（`retention`）と直接削除（`expiry`）ができます。表は `SCHEMA.TABLE` と書きます。

```yaml
partitions:
  - id: orders-monthly
    table: APP.ORDERS
    interval: MONTH
    timeZone: Asia/Tokyo
    ahead: 3
    retention:
      months: 24
```

- 対象はカラムテーブルにおける `DATE`、`SECONDDATE`、`TIMESTAMP` の単一列、または式キー `YEAR(col)`、`MONTH(col)`、`HOUR(col)`（`HOUR(col)` は `SECONDDATE` / `TIMESTAMP` のみ）による単一階層の `RANGE` パーティション分割のみです。ローテーブル、複数階層（サブパーティション）表、3 階層／定義ベースの表、動的レンジパーティション（`OTHERS DYNAMIC THRESHOLD` / `INTERVAL`）、複数列キー、その他の式は `UNSUPPORTED` / `UNSUPPORTED_KEY` として報告します。
- 各パーティションは明示的な半開境界を持ちます。
  - 列キー（`RANGE (col)`）: SAP HANA の `TABLE_PARTITIONS` カタログは境界を `yyyyMMdd` 形式で返し、`ADD PARTITION` DDL は `DATE`、`SECONDDATE`、`TIMESTAMP` のいずれの列でも日付のみのリテラル（`ALTER TABLE schema.table ADD PARTITION '2026-12-01' <= VALUES < '2027-01-01'`）で出力します。`DAY`、`MONTH`、`YEAR` 間隔に対応し、列キーそのままの `HOUR` は `UNSUPPORTED`（`UNSUPPORTED_OPERATION`）として報告します。
  - 式キー: `YEAR(col)` は `yyyy` 境界（1 月始まりの `YEAR`）、`MONTH(col)` は `yyyyMM` 境界（`MONTH` / `YEAR`）、`HOUR(col)` は `'yyyyMMddHH'` 境界（`HOUR` / `DAY` / `MONTH` / `YEAR`）を使います。
- `PARTITION OTHERS`（デフォルトパーティション）がある場合、SAP HANA は `ADD PARTITION` 時に該当する行を `OTHERS` から新しいパーティションへ自動的に移動します。計画では `DUMMY` に対する 1 回のクエリで各新範囲の行数を `LIMIT (maxRows + 1)` で数え、行がある場合は `defaultPartition.moveRows`、`maxRows`、`PARTITION_DEFAULT_ROW_MOVE` が必要です（指定がない場合は `DEFAULT_PARTITION_HAS_ROWS`）。
- SAP HANA の DDL は自動コミットするため、作成はデータベーストランザクションの外で実行します。SAP HANA のドライバーは `abort` に対応していませんが、コミットすべき変更が残らないため、切れた接続は代わりに閉じ、結果を読み直します。
- `expiry.action: DROP_PARTITION` は期限切れパーティションを直接削除します（`ALTER TABLE ... DROP PARTITION '2024-01-01' <= VALUES < '2024-02-01'`）。許可する操作に `PARTITION_DROP` が必要です。行は元に戻せません。SAP HANA 2.0 には `DETACH` / `EXCHANGE` / `SWITCH` がないため、`DETACH`、`archive`、`drop` は `UNSUPPORTED_OPERATION` として報告します。
  - SAP HANA は削除のたびにパーティションの番号を振り直します。そのため、削除の文とその後の確認には、番号ではなく境界を使います。
  - SAP HANA は、外部キーから参照されている行があってもパーティションを削除します。sqlapp は先にそのような行を探し、あれば `NOT_APPLIED` とします。パーティションより先に参照元の行を削除してください。この確認の対象は、ユーザーが読み取れる外部キーと表だけです。確認の後に追加された行は検出できません。
  - ポリシーの `subpartitionBy` に `HASH` サブパーティションを指定していれば、期間ごとまとめて削除します。`PARTITION OTHERS` は削除しません。
  - 表を変更したトランザクションが開いたままの場合、`lockTimeout` の経過後に失敗し、何も削除しません。
- SAP HANA にはサーバー側の名前付きアドバイザリロックがないため、DB 識別子と `TABLE_OID` をキーにした JVM 内の協調ロックを使います（`IN_JVM_RUN_LOCK` の `WARNING` を出力します。別プロセスの sqlapp 実行は DB では排他されません）。`lockTimeout` は `SET TRANSACTION LOCK WAIT TIMEOUT <ms>` に設定し（エラーコード `131`、`133`、`146` は `LOCK_TIMEOUT`）、`statementTimeout` は JDBC クエリタイムアウトを使います（エラーコード `139`、`613` は `STATEMENT_TIMEOUT`）。
- DB 識別子は `SYS.M_DATABASE` の `SYSTEM_ID` と `DATABASE_NAME`、親表の識別子は `TABLES.TABLE_OID`、時計は `CURRENT_UTCTIMESTAMP` を使います。識別子は SAP HANA の 127 文字上限で確認し、1,000 パーティションを超えるポリシーは警告します（`MANY_PARTITIONS`）。
- 接続ユーザーは表のスキーマを所有しているか（`SCHEMAS.SCHEMA_OWNER`）、表またはスキーマに対する `ALTER` 権限が必要です（`EFFECTIVE_PRIVILEGES`）。

## IBM Db2 {#ibm-db2}

IBM Db2 LUW 11.5 および 12.1（`Db2_1150` 以降）で、計画、`ADD PARTITION` による作成、`DETACH PARTITION ... INTO ...` による切り離し、`DROP` による退役（`DROP TABLE`）ができます。表は `SCHEMA.TABLE` と書きます。

```yaml
partitions:
  - id: events-monthly
    table: APP.EVENTS
    interval: MONTH
    timeZone: Asia/Tokyo
    ahead: 3
    nameTemplate: "EVENTS_P{start:yyyyMM}"
    retention:
      months: 24
    expiry:
      action: DETACH
      mode: NORMAL
      maxPerRun: 1
      drop:
        after:
          months: 3
```

- 対象は `DATE` または `TIMESTAMP` の単一列による `RANGE` パーティション分割のみです。コンポジットパーティション、列オーガナイズ表（`TABLEORG='C'`）、式のキー、複数列のキー、アタッチ保留状態（`STATUS='A'`、`SET INTEGRITY` 待ち）のパーティションを持つ表は `UNSUPPORTED` / `UNSUPPORTED_OPERATION` として報告します。
- 既存のパーティションは半開区間（`STARTING FROM (...) INCLUSIVE` または `MINVALUE`、および `ENDING AT (...) EXCLUSIVE` または `MAXVALUE`）である必要があります。半開区間でない有限境界は推測せず `UNREADABLE_BOUND` として報告します。
- 新しいパーティションは `ALTER TABLE ... ADD PARTITION ... STARTING FROM (...) INCLUSIVE ENDING AT (...) EXCLUSIVE` で追加し、期限切れパーティションは `ALTER TABLE ... DETACH PARTITION ... INTO ...` で切り離します。いずれも Db2 のトランザクション内で実行します。
- `expiry` は `mode: NORMAL` のみ（`CONCURRENTLY` と `FINALIZE` は提供しません。Db2 は非同期パーティション切り離しの後処理をバックグラウンドで完了します）と `DROP` 退役（`DROP TABLE`）に対応します。Db2 LUW にはメタデータのみでスキーマをまたぐ表のリネームがないため、`ARCHIVE` には対応しません。
- 切り離した独立表は `SYSCAT.TABLES` の `(TBSPACEID, TABLEID)` で追跡し、`DROP` 退役を行います。
- 実行ロックは、Db2 12 以降で `DBMS_LOCK` モジュールが `SYSCAT.MODULES` にあるとき（接続ごとに 1 回読みます）にそれを使い、そうでない場合は JVM 内の協調ロックを使って計画で警告します（`IN_JVM_RUN_LOCK`）。Db2 11.5 は常に JVM 内のロックを使います。11.5 の `DBMS_LOCK` はロックを `SYSTOOLS.DBMS_LOCK_DET` の行として持ち、保持中のロックの要求は SQLCODE `-206` で失敗し、解放せずに終わったセッションのロックが残るためです（11.5.8 で確認。12.1.5 はロックをセッションで保持します）。`EXECUTE` 権限がないなど `DBMS_LOCK` 自体のエラーはフォールバックせず、その操作を失敗させます。`lockTimeout` は `SET CURRENT LOCK TIMEOUT <seconds>` に設定し（終了後に復元、SQLCODE `-911` / `-913` 理由コード `68` は `LOCK_TIMEOUT`）、`statementTimeout` は JDBC クエリタイムアウトを使います（SQLCODE `-952` / SQLSTATE `57014` は `STATEMENT_TIMEOUT`）。
- DB 識別子は `CURRENT SERVER`（取得できる場合はホスト名とインスタンス名を含む）、時計は `CURRENT TIMESTAMP - CURRENT TIMEZONE`（UTC）を使い、識別子は Db2 の 128 バイト UTF-8 上限で確認します。1,000 パーティションを超えるポリシーは警告します（`MANY_PARTITIONS`）。
- 接続ユーザーは `SYSADM` / `DBADM` を持つか、表の所有者であるか、`ALTER` / `CONTROL`（作成）、対象スキーマの `CREATEIN` / `CREATETAB`（切り離し）、`CONTROL` / `DROPIN`（削除）の権限が必要です。

## IBM Informix {#ibm-informix}

IBM Informix（Docker で Informix 14.10 を確認済み）では、`FRAGMENT BY EXPRESSION` 表に対して、計画、`ALTER FRAGMENT ON TABLE ... ADD PARTITION` による作成、`REMAINDER` の行移動ガード（`BEFORE <remainder>`）、`ALTER FRAGMENT ON TABLE ... DETACH PARTITION` による切り離し、および `DROP` による退役（`DROP TABLE`）ができます。表は `owner.table` と書きます。

```yaml
partitions:
  - id: events-monthly
    table: informix.events
    interval: MONTH
    timeZone: Asia/Tokyo
    ahead: 3
    nameTemplate: "events_p{start:yyyyMM}"
    retention:
      months: 24
    expiry:
      action: DETACH
      mode: NORMAL
      maxPerRun: 1
      drop:
        after:
          months: 3
```

- 対象は `DATE` または `DATETIME YEAR TO ...` の単一列に対する半開区間のレンジ条件（`col >= low AND col < high`、`col < high`、`col >= low`、および任意の `REMAINDER` フラグメント）を持つ `FRAGMENT BY EXPRESSION` 表のみです。`FRAGMENT BY RANGE ... INTERVAL(...)` 表（Informix が自動管理するため）、`ROUND ROBIN`、`LIST`、型付き副表（`UNDER`）、複数列や半開区間でない式は `UNSUPPORTED` / `UNREADABLE_BOUND` として報告します。
- 新しい `DATE` 境界はロケールに依存しない `MDY(month, day, year)` リテラルを使います（`DBDATE` によって境界が変わらないようにするため）。`DATETIME` 境界は列の `DATETIME YEAR TO ...` 修飾子に合わせます。新しいフラグメントは最後の非 `REMAINDER` フラグメントの dbspace を引き継ぎます。
- `REMAINDER` フラグメントがある場合、`ADD PARTITION ... BEFORE <remainder>` により該当する行が `REMAINDER` から新しいフラグメントへ自動的に移動します。計画では `sysmaster:sysdual` に対するクエリで各新範囲の行数を `SELECT FIRST (maxRows + 1) 1` で数え、行がある場合は `defaultPartition.moveRows`、`maxRows`、`PARTITION_DEFAULT_ROW_MOVE` が必要です（指定がない場合は `DEFAULT_PARTITION_HAS_ROWS`）。
- 作成、切り離し、削除は Informix のトランザクション内で実行します。接続先のデータベースはトランザクションログ有効（`sysmaster:sysdatabases` の `is_logging = 1`）である必要があります。
- `expiry` は `mode: NORMAL` のみ（`CONCURRENTLY` と `FINALIZE` は提供しません）と `DROP` 退役（`LOCK TABLE ... IN EXCLUSIVE MODE` + `DROP TABLE`）に対応します。Informix にはメタデータのみで所有者をまたぐ表のリネームがないため、`ARCHIVE` には対応しません。
- 切り離した独立表は `systables.tabid` で追跡し、`DROP` 退役を行います。
- Informix にはサーバー側の名前付きアドバイザリロックがないため、DB 識別子と `tabid` をキーにした JVM 内の協調ロックを使います（`IN_JVM_RUN_LOCK` の `WARNING` を出力します。別プロセスの sqlapp 実行は DB では排他されません）。`lockTimeout` は `SET LOCK MODE TO WAIT <seconds>` に設定し（終了後に `NOT WAIT` へ復元、`-107`、`-143`、`-154`、`-244` などのロックエラーは `LOCK_TIMEOUT`）、`statementTimeout` は JDBC クエリタイムアウトを使います（`-213` は `STATEMENT_TIMEOUT`）。
- DB 識別子は `DBINFO('dbhostname')`、`DBSERVERNAME`、`DBINFO('dbname')`、時計は `DBINFO('utc_current')`（UTC エポック秒）を使い、識別子は Informix の 128 バイト UTF-8 上限で確認します。1,000 パーティションを超えるポリシーは警告します（`MANY_PARTITIONS`）。
- 接続ユーザーは `informix` または DBA（`sysusers.usertype = 'D'`）、表の所有者、あるいは `systabauth` の `ALTER` 権限（切り離しには `RESOURCE` / `DBA`、`DROP` には表の所有者または DBA）が必要です。

## ClickHouse {#clickhouse}

ClickHouse（`MergeTree` 系、24.8 LTS 以降。Docker で 24.8 と 25.8 を確認済み）は `PARTITION BY <expr>` に基づいて `INSERT` 時にパーティションを自動生成するため、未来期間の事前作成（`ahead`）は使いません。ClickHouse のパーティション保守では、保持期間に基づく **`DROP_PARTITION`** と **`MOVE`**（`ALTER TABLE ... MOVE PARTITION ID '...' TO TABLE ...`）を計画・適用します。

```yaml
partitions:
  - id: events-monthly
    table: analytics.events
    interval: MONTH
    timeZone: UTC
    retention:
      months: 12
    expiry:
      action: MOVE
      targetTable: analytics.events_archive
      maxPerRun: 1
```

`DROP_PARTITION` または `MOVE` を適用するには、タスク側で `PARTITION_DROP` または `PARTITION_MOVE` を明示的に許可する必要があります。

```groovy
applyMaintenance {
    policyFile = file('maintenance.yaml')
    allowedOperations = ['PARTITION_MOVE'] // or ['PARTITION_DROP']
}
```

- ClickHouse の表では `retention` が必須です。`expiry` を省略すると、削除や移動を行わずに期限切れパーティションのみを報告します。`ahead`、`nameTemplate`、`defaultPartition`、`fileGroup` を指定すると検証エラー（`INVALID_POLICY_OPTION`）になります。
- `DROP_PARTITION` と `MOVE` では `expiry.mode` は省略可能で、既定値は `NORMAL` です。RDBMS Dialect の `DETACH` では引き続き `expiry.mode` が必須です。
- **`MOVE` の移動先要件**: `targetTable` はすでに存在し、移動元と異なる表であり、ゼロ以外の UUID を持ち、エンジン（**引数を含む**。例: `ReplacingMergeTree(ver)`）、列と物理型、`PARTITION BY`、`ORDER BY`、`PRIMARY KEY`、`storage_policy`、スキッピングインデックス（完全一致）、プロジェクション（完全一致）が移動元と一致している必要があります。列レベルの `TTL`、行を削除する `TTL`、または `GROUP BY` 付きの `TTL` を持つ移動先表は拒否されます（`MOVE_TARGET_INCOMPATIBLE`。許可されるのは `TO DISK`、`TO VOLUME`、`RECOMPRESS` のみです）。
- **`MOVE` の動作上の注意**: ClickHouse の `MOVE PARTITION TO TABLE` は移動先の `MATERIALIZED VIEW` を起動せず、移動先の `CONSTRAINT` も検査しません。`max_partition_size_to_drop` は `MOVE` を止めません。
- 対応エンジン: `Atomic` データベース（非ゼロの表 UUID）上の非複製 `MergeTree` 系テーブル。`Replicated*`、`Shared*`、`Distributed`、`Memory`、および `Ordinary` データベース（オールゼロ UUID）は `UNSUPPORTED` として報告します。
- 対応する `PARTITION BY` 式: `toYYYYMM(col[, tz])`、`toYYYYMMDD(col[, tz])`、`toStartOfMonth(col[, tz])`、`toStartOfDay(col[, tz])`（`DateTime` / `DateTime64` のみ）、`toDate(col[, tz])`、`toYear(col[, tz])`、`toStartOfYear(col[, tz])`、`toStartOfHour(col[, tz])`、および裸の `Date` 列。このバージョンでは `Date32`、`Nullable(...)`、`LowCardinality(...)` 列は `UNSUPPORTED_KEY` です。
- `DateTime` / `DateTime64` の実効タイムゾーンの優先順位は「関数の引数 → 列の型 → `serverTimeZone()`」で、`policy.timeZone` と一致している必要があります。
- パーティションを削除する直前に、`system.parts` の `max_date` / `max_time` が設定済み（`1970-01-01` / エポック 0 ではない）かつ保持境界より厳密に前であることを確認します。ClickHouse の `max_partition_size_to_drop` 上限（既定 50 GB）は上書きしないため、上限を超えるパーティションは `DDL_ERROR` として失敗します。
- **遅着データの契約**: 承認済みプランのハッシュには期限切れパーティションのみを含めるため、通常期間や未来期間への `INSERT` で承認済みプランは無効になりません。`plan` と `apply` の間にすでに期限切れのパーティションへ追加された行は、そのパーティションと一緒に削除されます。削除後に遅着データが挿入されるとパーティションが自動再作成され、次回以降の実行で再び期限切れとして処理されます。
- **ロックと権限**: ClickHouse にはサーバー側のセッションアドバイザリロックがないため、`serverUUID` と表 UUID をキーにした JVM 内の協調ロックを使います（`IN_JVM_RUN_LOCK` の `WARNING` を出力します。同じ表に対する別プロセスの sqlapp 実行は DB では排他されません）。`DROP_PARTITION` には、接続ユーザー（直接または `enabledRoles()` 経由）に対象表へのテーブル単位の `ALTER DELETE`、`ALTER TABLE`、`ALTER`、または `ALL` が必要です。`MOVE` には、移動元表へのテーブル単位の `SELECT` と `ALTER DELETE`（または `ALL`）、および移動先表へのテーブル単位の `INSERT`（または `ALL`）が必要です。ユーザーまたはロールの `SHOW GRANTS` に部分的な `REVOKE` があれば、その対象の表では、一部の列だけの取り消しであっても権限がないものとして扱います。権限付与オプションだけの取り消しは権限を残します。

## Vertica {#vertica}

Vertica（25.1.0 以降。Docker で `ratiopbc/vertica-ce:v25.1.0-0` と `vertica-jdbc:25.3.0-0` を用いて確認済み。未確認の旧バージョンは `UNSUPPORTED` として報告）は `PARTITION BY <expr>` に基づいて `INSERT` 時にパーティションを自動生成するため、未来期間の事前作成（`ahead`）は使いません。Vertica のパーティション保守では、保持期間に基づく **`DROP_PARTITION`**（`SELECT DROP_PARTITIONS(..., false)`）と **`MOVE`**（`SELECT MOVE_PARTITIONS_TO_TABLE(..., false)`）を計画・適用します。

```yaml
partitions:
  - id: events-monthly
    table: analytics.events
    interval: MONTH
    timeZone: UTC
    retention:
      months: 12
    expiry:
      action: MOVE
      targetTable: analytics.events_archive
      maxPerRun: 1
```

`DROP_PARTITION` または `MOVE` を適用するには、タスク側で `PARTITION_DROP` または `PARTITION_MOVE` を明示的に許可する必要があります。

```groovy
applyMaintenance {
    policyFile = file('maintenance.yaml')
    allowedOperations = ['PARTITION_MOVE'] // or ['PARTITION_DROP']
}
```

- Vertica の表では `retention` が必須です。`expiry` を省略すると、削除や移動を行わずに期限切れパーティションのみを報告します。`ahead`、`nameTemplate`、`defaultPartition`、`fileGroup` を指定すると検証エラー（`INVALID_POLICY_OPTION`）になります。
- `DROP_PARTITION` と `MOVE` では `expiry.mode` は省略可能で、既定値は `NORMAL` です。`force_split` は常に `false` です。
- **表の要件**: `v_catalog.tables.partition_expression` が空でなく、`partition_group_expression` が空である必要があります（`GROUP BY` による階層パーティションは `UNSUPPORTED_KEY` として拒否します）。空の `partition_key` を持つ表（`PARTITION BY` を変更して `REORGANIZE` していない状態）は `UNREADABLE_BOUND` で計画を停止します。
- **対応する `PARTITION BY` 式**（Vertica 正規化形式）: `date_trunc('month'|'day'|'year'|'hour', col)`、`EXTRACT(YEAR FROM col)*100 + EXTRACT(MONTH FROM col)` / `YEAR(col)*100 + MONTH(col)`（任意の `::int` キャスト付きの `date_part` に正規化）、`EXTRACT(YEAR FROM col)` / `YEAR(col)`、`col::date`、裸の `DATE` 列、および明示的な `AT TIME ZONE '<zone>'` / `timezone('<zone>', col)` で包まれた `TIMESTAMPTZ`。明示的なタイムゾーンのない裸の `TIMESTAMPTZ` は `UNSUPPORTED_KEY` として拒否します。
- **`MOVE` の移動先要件**: Vertica は移動対象が 0 件でも存在しない移動先表を自動作成するため、sqlapp は計画時および実行前に `targetTable` がすでに存在し、有効な `table_id`、一致する列・型・NULL 制約、および一致する `PARTITION BY` 式を持つことを必須とします。実行時には Vertica 自身もプロジェクションのソート順・セグメンテーション・制約の互換性を検査します（エラー 7119）。ドットや二重引用符を含む移動先識別子は SQL の二重引用符識別子（例: `"My.Schema"."My.Tbl""Q"`）で指定できます。
- **戻り値検査と `MOVE` 後の検証**: `DROP_PARTITIONS` と `MOVE_PARTITIONS_TO_TABLE` は何も削除・移動しなかった場合でもエラーにせずステータス文字列を返します。sqlapp は戻り値文字列を検査し、`'Partition dropped'` または `N >= 1` 件のパーティション移動が報告されない限り適用済みとしません。`MOVE` の実行後は、移動先が計画時と同じ `table_id` を持ち、スーパープロジェクション上に新しい `ros_id` があることを確認します（切断などの不確実なエラーからの回復時には、1 つのスーパープロジェクション上で `ros_row_count - deleted_row_count` による有効行数の増加も確認します）。
- **タイムアウト、ロック、権限**: sqlapp は実行前の `LockTimeout`（`v_monitor.configuration_parameters`）と `RUNTIMECAP`（`SHOW RUNTIMECAP`）を記録したうえで、`ALTER SESSION SET LockTimeout`（スーパーユーザー・一般ユーザー双方で `MOVE_PARTITIONS_TO_TABLE` の `O` ロック待ちを制限）と `SET SESSION RUNTIMECAP`（ユーザー自身の `RUNTIMECAP` 上限がすでに厳しい場合はそれを維持）を設定し、終了後に元の値へ正確に復元します。Vertica にはサーバー側のセッションアドバイザリロックがないため、`database_id` と `table_id` をキーにした JVM 内の協調ロックを使います（`IN_JVM_RUN_LOCK` の `WARNING` を出力します。別プロセスの sqlapp 実行は DB では排他されません）。`DROP_PARTITIONS` と `MOVE_PARTITIONS_TO_TABLE` はどちらも進行中のトランザクションを暗黙コミットするため、トランザクション外で実行します。`DROP_PARTITION` には（直接、ロール経由、または `PUBLIC` 経由で）移動元表への `TRUNCATE` とスキーマへの `USAGE` が必要です。`MOVE` には移動元表への `SELECT` と `TRUNCATE`、移動先表への `INSERT`、および両スキーマへの `USAGE` が必要です。
- **既知の制限（単一ノード検証）**: Vertica のパーティション保守は単一ノード環境（`ratiopbc/vertica-ce:v25.1.0-0`）でのみ検証済みであり、複数ノードクラスタ（複数ノードのセグメントまたは複製スーパープロジェクション）は未検証です。

## 対応するデータベースと制限 {#supported-databases-and-limits}

| 項目 | 対応 |
|---|---|
| データベース | PostgreSQL の Dialect 10 から 19。PostgreSQL 10.23、11.22、14.22、18.4 で確認済みで、適用の詳細なケースは 18.4 で実行しました。`CONCURRENTLY` と `FINALIZE` には PostgreSQL 14 以降が必要です。 |
| YugabyteDB | YSQL 15 で、2025.2.0.0 と 2026.1.2.0 で確認済みです。`yb_ddl_transaction_block_enabled` がオンでない限り、適用は何も変更しません。退避、削除、デフォルトパーティションからの行の移動にはテーブル単位のロック（`enable_object_locking_for_table_locks`）も必要です。`CONCURRENTLY` と `FINALIZE` は提供しません。2025.2 では、ロック待ちは `lockTimeout` にかかわらず約 2 秒で `XX000` になります。クラスタは `universe_uuid` で識別し、3 ノードで確認済みです。YSQL 11 は有効にしていません。 |
| PostgreSQL をもとにしたその他の製品 | AlloyDB / AlloyDB Omni（15–17）は Docker の AlloyDB Omni `15.17.0`、`16.8.0`、`17.9.0` で検証済みです（作成、デフォルトパーティションからの行移動、`DETACH` / `DETACH CONCURRENTLY` / `FINALIZE`、`ARCHIVE`、`DROP`）。マネージドの Google Cloud AlloyDB は未検証の **experimental（実験的対応）** です。Aurora PostgreSQL（14–17）と EDB Postgres Advanced Server（14–18）も PostgreSQL のネイティブ宣言的パーティション保守を再利用する **experimental** として有効化しており、実機での検証は未実施です（EDB 固有のパーティション拡張は対象外です）。CockroachDB には対応しておらず、`UNSUPPORTED` として報告します。 |
| MySQL | 8.0 以降で、8.0、8.4、9 で確認済みです。作成、交換による切り離し、退避、削除。[MySQL](#mysql) を参照してください。 |
| MariaDB | 10.5 以降（Docker で 10.5、11.4、11.8 を確認済み）。作成、10.7 以降でのネイティブ `CONVERT PARTITION ... TO TABLE` 切り離し（10.5 / 10.6 は交換 + 削除と `FINALIZE`）、`ALTER TABLE ... RENAME TO` による退避、削除。[MariaDB](#mariadb) を参照してください。 |
| SQL Server | 2016 SP1 以降（Docker で 2017、2019、2022、2025 を確認済み）。`RANGE RIGHT` の作成（`NEXT USED` + `SPLIT RANGE`）、切り離し（`SWITCH PARTITION` + `MERGE RANGE`）、退避、削除。[SQL Server](#sql-server) を参照してください。 |
| Oracle | 18c（12.2 以降の Dialect モデル）以降（Docker で 18c XE および Free 23ai/26ai を確認済み）。`RANGE` の作成（`ADD` / `SPLIT PARTITION`）、切り離し（`FOR EXCHANGE` + `EXCHANGE PARTITION` + `DROP PARTITION`、`FINALIZE` 対応）、`DROP TABLE ... PURGE` による退役（`ARCHIVE` は非対応）。[Oracle](#oracle) を参照してください。 |
| IBM Db2 | LUW 11.5 および 12.1（`Db2_1150` 以降）。トランザクション内での `RANGE` 作成（`ADD PARTITION`）、ネイティブの `DETACH PARTITION ... INTO ...`、`DROP TABLE` による退役（`ARCHIVE` は非対応）。[IBM Db2](#ibm-db2) を参照してください。 |
| IBM Informix | Docker で Informix 14.10 を確認済み。ログ有効 DB におけるトランザクション内での `FRAGMENT BY EXPRESSION` 作成（`ADD PARTITION`、`BEFORE` `REMAINDER` 行移動ガード）、ネイティブの `DETACH PARTITION`、`DROP TABLE` による退役（`ARCHIVE` は非対応、`RANGE ... INTERVAL` 表は `UNSUPPORTED`）。[IBM Informix](#ibm-informix) を参照してください。 |
| SAP HANA | 2.0 以降。単一列 `RANGE` の作成（`ADD PARTITION`）、`PARTITION OTHERS` の行移動ガード、`retention` による期限切れ報告、`DROP_PARTITION`（`DETACH` / `ARCHIVE` は非対応）。[SAP HANA](#sap-hana) を参照してください。 |
| ClickHouse | 24.8 LTS 以降（Docker で 24.8 と 25.8 を確認済み）。自動生成の非複製 `MergeTree` における保持期間報告、`DROP_PARTITION`（`ALTER TABLE ... DROP PARTITION ID`）、および `MOVE`（`ALTER TABLE ... MOVE PARTITION ID ... TO TABLE`）。[ClickHouse](#clickhouse) を参照してください。 |
| Vertica | 25.1.0 以降（Docker で単一ノードの `ratiopbc/vertica-ce:v25.1.0-0` を確認済み。複数ノードクラスタは未検証。旧バージョンは `UNSUPPORTED`）。自動生成の式パーティションにおける保持期間報告、`DROP_PARTITION`（`DROP_PARTITIONS(..., false)`）、および `MOVE`（`MOVE_PARTITIONS_TO_TABLE(..., false)`）。[Vertica](#vertica) を参照してください。 |
| 表 | `date`、`timestamp`、`timestamp with time zone` のいずれか 1 列、または[式のキー](#expression-keys) 1 つでの RANGE パーティション分割（PostgreSQL。10.23、11.22、16、18.4 で確認。3 引数の形は PostgreSQL 15 が拒否） |
| 操作 | 対応 Dialect における空の通常テーブルから RANGE パーティション表への初期化（任意の `HASH` サブパーティションを含む）、現在の区間とその後の区間で足りないパーティションの作成と許可されたときのデフォルトパーティションからの行の移動（PostgreSQL 11 以降）、期限切れの通常のパーティションの切り離し、sqlapp が始めた保留中の切り離しの完了、sqlapp が切り離した表の退避と削除 |
| 行わないこと | 行が存在する通常テーブルのパーティション表への変換、パーティションの分割、期限切れの区間やどの区間にも入らない行のデフォルトパーティションからの移動、手で切り離した表の退避と削除、退避した表の復元、デフォルト・外部テーブル・サブパーティション化されたパーティションの切り離し |

- `planMaintenance` はデータベースを何も変更しません。
- スキーマ比較（`diffSchemaXml`、`generateDiffSql`）は、既存のパーティション分割された表のパーティションを既定で外すので、保守で作ったパーティションを削除しません。[Schema XML、SQL、および HTML タスク](schema-sql-and-html.md)を参照してください。`comparePartitions` で比較します。
- 表を読む間、セッションの `DateStyle` と `TimeZone` を `ISO, YMD` と `UTC` に設定し、読み終えたら元に戻します。設定できない場合は表を読みません。
- 実行ロックは PostgreSQL のアドバイザリロックで、作成と通常の切り離しには `pg_try_advisory_xact_lock`、並行の切り離しと再開には `pg_try_advisory_lock` を同じキーで使います。同じ表に対する sqlapp の実行どうしを分けるもので、ほかのプログラムは止めません。ほかのプログラムが同時に作成したパーティションは PostgreSQL が拒否し、DDL のエラーとして報告します。
- 接続ユーザーには、`SET ROLE` なしで表の所有者の権限があること（`pg_has_role(current_user, owner, 'USAGE')`）と、新しいパーティションのスキーマへの `CREATE` 権限が必要です。切り離しには、表に対する同じ所有者の権限と、パーティションのスキーマへの `USAGE` 権限が必要です。パーティション自体を所有している必要はありません。権限が足りない場合や確認できない場合、その操作は適用しません。切り離しに失敗しても、成功した作成は取り消しません。
- 外部テーブルもパーティションとして読むので、外部テーブルのパーティションを作り直すことはありません。自動では切り離しません。
- タスクの接続は、それ自身のトランザクションの中にあってはいけません。適用は自分のトランザクションで実行します。

## cron からの実行 {#running-from-cron}

どちらのタスクも毎回実行され、`UP-TO-DATE` にはなりません。

```text
15 3 * * * cd /opt/app && flock -n /var/lock/sqlapp-maintenance.lock ./gradlew --no-daemon --console=plain --offline applyMaintenance --output-file=/var/lib/sqlapp/latest-apply.json >> /var/log/maintenance.log 2>&1
```

- 定期実行では、Gradle デーモンを常駐させない `--no-daemon`、ログファイルに ANSI 制御文字を混ぜない `--console=plain`、設定フェーズを再利用する `--configuration-cache`、依存関係キャッシュ済みホストでの外部参照を防ぐ `--offline` の併用を推奨します。
- `planMaintenance` / `applyMaintenance` は `dataSource.applicationName` の既定値に `sqlapp-planMaintenance` / `sqlapp-applyMaintenance` を設定するため（URL やドライバプロパティに明示指定がない対応 JDBC ドライバへ自動反映）、DB 側のセッション監視ビューから保守ジョブを識別しやすくなります。
- `planMaintenance` と `applyMaintenance` はどちらも Gradle のタスク CLI オプションに対応しています（一覧は `./gradlew help --task applyMaintenance` / `./gradlew help --task planMaintenance` で確認できます）。`--only=partitions,rowPurge`、`--allowed-operations=ROW_DELETE`、`--approved-plan-file=...`、`--output-file=...`、`--run-directory=...`、`--max-duration=PT30M` などで一時的な上書きが可能です。
- コマンド出力は Gradle のロガーに橋渡しされるため、タスクに `consoleOutputLevel` を明示していない場合は Gradle の `--quiet` や `--debug` がコンソール出力レベルに反映されます。また `applyMaintenance` は実行ディレクトリ内の `run.json` の隣にタイムスタンプ付きの `run.log` を自動で保存します。
- 後続スクリプトから Slack・メール・監視システムへ通知する場合は、`applyMaintenance` に `outputFile` を設定すると、タイムスタンプ付きディレクトリを探さずに固定パスから最新結果の JSON サマリー（`successful`、`attentionRequired`、`attentionReasons`、`runDirectory`、`logFile`、`notApproved`、`failures`）を参照できます。
- `applyMaintenance` は `runDirectory` に非ブロッキングの `.maintenance.lock` を取得するため、同一ホストでの重複起動を即座に防ぎます。また `maintenance.yaml` に `housekeeping.runRecords` を設定し `allowedOperations` に `RUN_RECORD_DELETE` を含めると、未完了ラン・削除待ちの切り離し記録・一時停止中の索引再構築記録を保護したまま古い実行ディレクトリを安全に整理できます。
- コンテナや一時ワークスペースで実行する場合は、保留中の切り離しや退避・削除の記録が次回実行まで残るよう、`runDirectory` に永続領域を指定してください。
- `planMaintenance` は計画を書いた後、`UNSUPPORTED` または `VALIDATION_FAILED` のポリシーがあると失敗します。その場合もタスクを成功にしておくには `failOnProblems = false` を設定します。接続や出力の失敗は、それでも失敗します。
- `applyMaintenance` は、[結果](#results) で説明したとおり、すべての表が成功しない限り失敗します。
- タスクが失敗すると、Gradle は 0 以外の終了コードで終わります。cron のジョブやログで `$?` を確認し、表ごとの詳細は実行記録のディレクトリで確認してください。
- 別の実行が表を持っているのを見つけた実行は `DEFERRED_CONCURRENT` を報告して失敗します。実行が重なりうる場合は、`flock -n` のようなホスト側ロックを使うか間隔を空けてください。

## Java とコマンドの API {#java-and-command-apis}

タスクは `sqlapp-command` の `PlanMaintenanceCommand` と `ApplyMaintenanceCommand` を呼び出し、これらは `MaintenancePolicyFile` で `maintenance.yaml` を読みます。コマンドクラスを使わない場合は、`PartitionMaintenance.plan(catalog, policies, options)` が読み取った `Catalog` から計画し、`PartitionApplier` が接続、`PartitionCatalogLoader`、`PartitionRunRecorder` を使って適用します。`runDirectory` も `baseDirectory` も指定しないコマンドの実行は、ポリシーファイルの隣の `maintenance/runs` に記録します。`PartitionApplier` を直接使うプログラムは、自分の記録方法を渡します。
