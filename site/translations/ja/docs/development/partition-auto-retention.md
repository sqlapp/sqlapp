# パーティション保守: 自動作成パーティション（ClickHouse・Vertica） {#partition-maintenance-auto-created-partitions-clickhouse-and-vertica}

状態: 第1段階（共通基盤とClickHouseの `DROP_PARTITION`）、第2段階（ClickHouseの `MOVE`）、
第3段階（Vertica 25.1.0以降の `DROP_PARTITION` と `MOVE`）は実装・検証済みです。
検証環境はClickHouse 24.8.14.39・25.8.33.6、Vertica CE 25.1.0-0の単一ノードです（2026-12-20）。

[パーティション保守ガイド](../gradle-plugin/partition-maintenance.md)、[式のキー](partition-expression-keys.md)、
[区間](partition-intervals.md)、[退役](partition-retirement.md)を基礎とします。

## 課題と範囲 {#problem-and-scope}

ClickHouse（`MergeTree` 系列）とVerticaは式（`PARTITION BY <expr>`）で表を分割します。
`INSERT` 時に式の値から自動作成されるため、`CREATE PARTITION` DDLはなく、未来の区間の先行作成（`ahead`）は意味を持ちません。
必要なのは**保持期間による期限切れ処理**です。対象を識別し、アーカイブ表へ移動（`MOVE`）するか、直接削除（`DROP_PARTITION`）します。

### ClickHouseにネイティブTTLがあってもsqlappを使う理由 {#why-sqlapp-when-clickhouse-has-native-ttl}

ClickHouseは表単位の `TTL ... DELETE` と `TTL ... TO VOLUME` に対応しています。
sqlappはこれを置き換えず、複数DBに共通の次の運用制御を追加します。

- PostgreSQL、MySQL、Oracle、SQL Server、Db2、Informix、SAP HANAと共通のYAMLポリシー、`planMaintenance` / `applyMaintenance`。
- 明示承認（`approvedPlanFile`）、時計ずれの検査（`maxClockSkew`）、1実行の影響上限 `maxPerRun`、構造化監査記録（`FileRunRecorder`）。
- 実行前に構造互換性を必須確認し、期限切れ区間を別表へ退避する `MOVE PARTITION ... TO TABLE`。

### 初版の対象外 {#out-of-scope-for-v1}

- **ClickHouseの `DETACH PARTITION`**: 独立したSQL表を作らず、ローカルの `detached/` へpartを移します。
  `action: DETACH` で公開すると意味が異なり、2段階退役の期待を壊すため初版では除外します。
- **ClickHouseの `Replicated*`、`Shared*`、`Distributed` 表**: `system.parts` はノードローカルですが、
  `DROP PARTITION` はレプリカへ非同期伝播します。初版は単一ノードの非複製 `MergeTree` 表だけを対象とし、
  `Replicated*`、`Shared*`、`Distributed` は `UNSUPPORTED_OPERATION` として拒否します。
- **Verticaの階層分割（`GROUP BY`）**: 異なる粒度のパーティションを共通ROSコンテナーへまとめるため、初版は `UNSUPPORTED_KEY` です。
- **2段階退役（`expiry.archive`、`expiry.drop`）**: 切り離した独立表だけの機能で、自動分割表には適用しません。

---

## RDBMSのRANGE分割との違い {#differences-from-rdbms-range-partitioning}

| 観点 | RDBMS（`PostgreSQL`、`MySQL` など） | ClickHouse / Vertica |
|---|---|---|
| 作成 | 明示DDL（`ahead` 区間を先行作成） | `PARTITION BY <expr>` に基づく `INSERT` 時の自動作成 |
| 過去・未来の欠落 | 空白を検査し未来を作成 | 疎な構造が正常で、空区間は存在しない |
| 識別情報 | 子表のOID、または名前付き区間 | `system.parts` の `partition_id` / `v_monitor.partitions` の `partition_key` |
| 期限切れ | 独立表へ `DETACH` 後、後日 `ARCHIVE` / `DROP` | 既存退避表へ直接 `MOVE`、または直接 `DROP_PARTITION` |
| トランザクション | トランザクション対応（PG、SQL Server、Db2）、または文ごとの自動コミット | ClickHouse: DDLトランザクションなし（`setAutoCommit(false)` は例外）。Vertica: メタ関数が暗黙コミット |
| 実行ロック | サーバー側のアドバイザリ・名前付きロック（HANA/InformixはJVM内） | SAP HANA・Informixと同じJVM内協調ロック |

---

## ポリシーと共通APIの設計 {#policy-and-common-api-design}

### 1. 自動分割モード（表単位の判定） {#_1-auto-partitioned-mode-table-level-detection}

YAMLに定型フラグを要求せず、`PartitionInspector.isAutoPartitioned(Table parent)`（既定 `false`）で表ごとに判断します。
ClickHouse・Verticaに直ちに対応し、現在 `OraclePartitionInspector` で `UNSUPPORTED` のOracle Interval Partitioningなどにも、
プランナー契約を変えずに拡張できます。

`isAutoPartitioned(parent)` が `true` の場合:

- `PartitionPlanner` は未来区間生成、`creates(...)`、未来との重複検査、`nameTemplate` の一意性、`defaultPartition` 処理を省きます。
- `keptPeriods` は `1 + retention`（現在と保持区間）です。
- **無視しない厳密な検証**:
  - `retention` は**必須**です。省略は `VALIDATION_FAILED`。`expiry` なしの `retention` は報告専用として有効です。
  - `ahead`、`nameTemplate`、`defaultPartition`、`fileGroup` の明示指定は `VALIDATION_FAILED` です。
- **既存フィンガープリントを変えない `ahead` と `nameTemplate` の明示指定の検出**:
  - `PartitionPolicy` は `ahead` と `nameTemplate` をnullableで保持し、コンストラクターで `null` を上書きしません。
  - `effectiveAhead()` は `ahead != null ? ahead : DEFAULT_AHEAD`（`1`）を返し、
    `effectiveNameTemplate()` は `nameTemplate == null` の場合に区間の既定を返します。
  - `PartitionMaintenance.policyFingerprint(PartitionPolicy)` は `effectiveAhead()` と `effectiveNameTemplate()` をハッシュ化し、
    既存の手動ポリシーの `policyFingerprint` を維持します。
  - 同様に `PartitionExpiry` へnullableの `targetTable` を追加します。従来 `PartitionMaintenance.policyFingerprint` は
    Java recordの `toString()` による `String.valueOf(policy.expiry())` をハッシュ化していたため、
    `PartitionExpiry` に要素を足すだけで `targetTable == null` でも `toString()` が変わります。
    従って `policyFingerprint` は `PartitionExpiry` を変更前と完全に同じ文字列
    `PartitionExpiry[action=..., mode=..., maxPerRun=..., finalizePending=..., archive=..., drop=...]`
    として組み立て、非nullの場合だけ `targetTable` を加える必要があります。
    単体テストで変更前のSHA-256を固定し、既存の `DETACH` の `policyFingerprint` と承認済み計画を有効に保ちます。

### 2. 期限切れ操作: `MOVE` と `DROP_PARTITION` {#_2-expiry-actions-move-and-drop-partition}

`PartitionExpiry.Action` に既存の退役操作とは別の2操作を追加します。

| 操作 | 意味 | YAML | 適用許可（`allowedOperations`） |
|---|---|---|---|
| `DETACH` | 既存RDBMSの独立表への切り離し | `action: DETACH` | `PARTITION_DETACH` |
| `MOVE` | 期限切れ区間を既存退避表へ直接移動 | `action: MOVE` + `targetTable: schema.table` | `PARTITION_MOVE` |
| `DROP_PARTITION` | 現役表から期限切れ区間を即時削除 | `action: DROP_PARTITION` | `PARTITION_DROP` |
| `ARCHIVE` / `DROP` | 切り離し済み表の既存の2段階退役 | `expiry.archive` / `expiry.drop` | `DETACHED_TABLE_ARCHIVE` / `DETACHED_TABLE_DROP` |

退役の `DROP` と `DROP_PARTITION` を分けることで、切り離し済み表の遅延削除（`DROP`）を許可した運用者が、
現役表の即時の破壊的な `DROP PARTITION` も意図せず許可することを防ぎます。

YAML例:

```yaml
policies:
  - id: events-archive
    table: analytics.events
    interval: MONTH
    timeZone: UTC
    retention:
      months: 12
    expiry:
      action: MOVE
      targetTable: analytics.events_archive
      maxPerRun: 1

  - id: logs-purge
    table: analytics.logs
    interval: DAY
    timeZone: UTC
    retention:
      days: 30
    expiry:
      action: DROP_PARTITION
      maxPerRun: 1
```

`MOVE` と `DROP_PARTITION` の規則:

- `DROP_PARTITION` と `MOVE` の `expiry.mode` は省略可で既定 `NORMAL` です。
  `CONCURRENTLY` は検証エラーです。`DETACH` の `expiry.mode` は引き続き必須です。
- `MOVE` と `DROP_PARTITION` での `expiry.finalizePending: true`、`expiry.archive`、`expiry.drop` は検証エラーです。
- `expiry.targetTable` は `MOVE` で必須、他の操作で禁止です。
- `PartitionOperation` に `MOVE_PARTITION` と `DROP_PARTITION` を追加します。
- `PartitionDdlFactory` に `movePartition(Table parent, Table partition, Table targetTable)` と `dropPartition(Table parent, Table partition)` を追加します。
- 1.0前の変更として `PartitionPlan.detaches()` を `expiries()` へ改名し、各計画に `PartitionExpiry.Action` を持たせます。
  `PartitionApprovedPlan.Operation` にも `MOVE_PARTITION` と `DROP_PARTITION` を追加します。

### 3. プランナー入口、`Kind.CONVERTED`、`valueClass` {#_3-planner-entry-point-kind-converted-and-valueclass}

現在 `PartitionPlanner.key(...)` は `PartitioningType.Range` / `RangeColumns` と単一の `partitioningColumns` を持たない表を拒否します。
自動分割表（`isAutoPartitioned(parent) == true`）では次のようにします。

- `PartitionPlanner.key(...)` は `PartitionKey.Resolver.resolve(parent)` に直接委譲します。
  オンラインでは `PartitionApplySupport.resolveKey(...)`、オフラインでは表メタデータ・specificsから作ったリゾルバーが実装します。
- 認識した式は `PartitionKey.Kind.CONVERTED` と、式の物理粒度の `unit` を返します。
  例は `toYYYYMMDD(ts)` や `DATE_TRUNC('day', ts)` の `DAY` です。
- `Kind.CONVERTED` は同じか粗い区間（`interval.unit() >= key.unit()`、`YEAR` キーでは `yearStartMonth == 1`）を許可します。
  日単位の表でも物理粒度と一致させず、`interval: MONTH` と `retention: {months: 12}` を指定できます。
- `PartitionKey.converted(...)` に任意の `ZoneId timeZone` を持たせ、`PartitionPlanner` が式キーにも一律に `KEY_TIME_ZONE_MISMATCH` を検査します。
- **`HOUR` のDST検査に必要な `valueClass` の対応**:
  `PartitionPlanner.checkInterval(...)` は `key.valueClass() == OffsetDateTime.class` の場合だけ、
  `HOUR` に `TIME_ZONE_NOT_FIXED` を適用します。従って列型から `valueClass` を決定的に設定します。
  - ClickHouseの `Date` → `LocalDate.class`（`HOUR` は `UNSUPPORTED_KEY`）。
    初版の `Date32` と `Nullable(...)` のキーは `UNSUPPORTED_KEY` です。
    `system.parts` が `Date32` の `max_date` を `1970-01-01`、`Nullable(DateTime)` の `max_time` を `0` のままにするためです。
  - 非nullの `DateTime` / `DateTime('tz')` / `DateTime64(p)` / `DateTime64(p, 'tz')` → **`OffsetDateTime.class`**。
    Unix epochの瞬間を格納するため、`HOUR` は固定オフセットゾーンが必要で、DST境界も検査します。
  - Verticaの `DATE` または `col::date` → `LocalDate.class`（`HOUR` を拒否）。
  - Verticaのゾーンなし `TIMESTAMP` → `LocalDateTime.class`（PostgreSQLの `timestamp` と同じ壁時計値）。
  - 明示 `AT TIME ZONE '<zone>'` 付き `TIMESTAMPTZ` → **`OffsetDateTime.class`**（`HOUR` は固定オフセットが必要）。
- `PartitionInspector.partitionsOf(parent, allTables)` は各 `partition_id` / `partition_key` を型付き半開区間
  `PartitionBound.range([lower], [upper], rawKey)` に変換します。既存の選択
  （`upper <= retentionBoundary`、古い上限順、`maxPerRun` 上限）をそのまま使えます。
- Verticaの `NULL`・空キーや想定外形式など、解析不能なキーは `UNREADABLE_BOUND` で表の処理を停止し、黙って無視・削除しません。

### 4. 実効タイムゾーンの検証とデータ範囲の安全確認 {#_4-effective-time-zone-verification-and-data-range-safety-guard}

暗黙のサーバー・セッションゾーンによる境界のずれは、保持すべきデータの削除を招きます。両DBで厳密に照合します。

- **ClickHouse**（24.8.14.39・25.8.33.6で検証）:
  - 初版はキー列の `Nullable(...)` と `Date32` を `UNSUPPORTED_KEY` で拒否します。
  - `Date` は時刻変換がなく、`policy.timeZone` は現在区間の決定だけに使います。
  - **`DateTime` / `DateTime64` の優先順位**: 例えば `toYYYYMM(ts, 'Asia/Tokyo')` 内の `DateTime('UTC')` のように
    複数箇所にゾーンがあれば、関数の明示引数が優先です。厳密に次の順に解決します。
    1. **関数引数**（`toYYYYMM(col, 'Zone')`、`toStartOfHour(col, 'Zone')` など）。
    2. **列型**（`DateTime('Zone')`、`DateTime64(p, 'Zone')`）。
    3. **`serverTimeZone()`**。`timezone()` / `session_timezone` ではありません。
       24.8・25.8では、ゾーンなし `DateTime` の `toYYYYMM(ts)` は、
       `SETTINGS session_timezone = 'Asia/Tokyo'` でも `serverTimeZone()` を使用することを確認しました。
    解決不能、または `policy.timeZone` とゾーンIDが一致しなければ停止します。
    `UTC` と `Etc/UTC` のような別名も両方の名前を示し、`KEY_TIME_ZONE_MISMATCH` または `UNSUPPORTED_KEY` で安全に失敗します。
  - **追加のデータ範囲検査**: `system.parts` は非nullの `DateTime` / `DateTime64` に `min_time` / `max_time`、
    非nullの `Date` に `min_date` / `max_date` を返します。`DROP_PARTITION` または `MOVE` の直前に、
    対象の全アクティブpart（`active = 1 AND rows > 0`）の `max_time` または `max_date` が
    **有効な値**（epochゼロ、`1970-01-01`、`1970-01-01 00:00:00` 以外）で、
    保持境界未満（`max_time < retentionBoundaryInstant` または `max_date < retentionBoundaryDate`）と確認します。
    `max_time` / `max_date` が未設定（epochゼロ / `1970-01-01`）または保持境界以上なら、
    `NOT_APPLIED` / エラーで停止し、黙って通しません。
- **Vertica**:
  - `DATE` とゾーンなし `TIMESTAMP` は壁時計値で、`policy.timeZone` は現在区間の決定だけです。
  - 明示 `AT TIME ZONE '<zone>'` を持つ `TIMESTAMPTZ`（Verticaは `"timezone"('<zone>', table.col)` に正規化）は、
    `policy.timeZone` と一致しなければ `KEY_TIME_ZONE_MISMATCH` です。
  - 明示変換の**ない** `TIMESTAMPTZ` は、各挿入セッションの `TIMEZONE` で式を評価するため境界が不定になり、`UNSUPPORTED_KEY` で拒否します。

### 5. 承認済み計画の安定性（`stateFingerprint`）と`MOVE`先の読取 {#_5-approved-plan-stability-statefingerprint-and-move-target-loading}

RDBMSの `PartitionMaintenance.stateFingerprint` は全パーティションをハッシュ化しますが、自動分割では新期間への通常の
`INSERT`、特に `HOUR`・`DAY` の入力だけで新しい区間が生じ、`apply` 前に承認を無効化してしまいます。
自動分割表（`isAutoPartitioned(parent) == true`）では次のようにします。

- `stateFingerprint` の対象:
  - `environment`、`dialect`、`identifierLimit`、修飾した親表名、`key.fingerprint()`、`autoPartitioned=true`。
  - 名前・境界順に並べた**期限切れ区間だけ**（`upper <= retentionBoundary`）。現役・未来の区間は除外します。
  - `MOVE` は修飾した `targetTable` 名、構造要約・識別情報も含み、置換や変更で承認を無効化します。
- **既に期限切れの区間へ追加された行の契約**:
  `stateFingerprint` は区間の識別情報と境界を含み、行数は含みません。`plan` と `apply` の間に
  **既に期限切れ**の区間へ遅延行が入っても計画は有効で、その行も削除・移動します。
  遅延行を失いたくない運用では `DROP_PARTITION` ではなく退避表への `MOVE` を使ってください。
- **第2段階の `PartitionCatalogReader` による `MOVE` 先の読取**:
  現在 `PartitionCatalogReader.read(...)` は `policies.forEach(p -> p.tableName())` の表だけを
  `tableReader.getAllFull` で詳細取得します。`MOVE` では `PartitionCatalogReader` が `expiry.targetTable()` の
  スキーマと表も `detailSchemas` と `policyTables` に加え、列・キー・索引・specificsを同じ一括クエリで読み、N+1を発生させません。

### 6. 実行、タイムアウト、検証、識別子 {#_6-execution-timeouts-verification-and-identifiers}

#### 非トランザクション実行とタイムアウト {#non-transactional-execution-and-timeouts}

- **トランザクション**:
  - ClickHouse JDBC（`clickhouse-jdbc:0.9.8:all`）は `setAutoCommit(false)`、`commit()`、`rollback()` で
    `SQLFeatureNotSupportedException` を送出します（24.8・25.8で確認）。
    `PartitionApplySupport.supportsTransactions()`（既定 `true`、ClickHouseは `false`）を追加し、
    `PartitionApplier` が非対応ドライバーで `setAutoCommit(false)`、`commit()`、`rollback()` を呼ばないようにします。
  - ClickHouse・Verticaとも、トランザクション外（`requiresNoTransaction(...) == true`）で1区間ずつ処理します。
- **タイムアウト**:
  - **ClickHouse**: HTTP JDBCでは `SET` が文間で保持されず、`Statement.setQueryTimeout(1)` も3秒のクエリを
    中断・時間切れにしないことをDockerで確認しました。従って文ごとに
    `SETTINGS max_execution_time = <sec>, lock_acquire_timeout = <sec>` を渡します。
    `max_execution_time = 1` は `SELECT` をサーバー側の `Code: 159 (TIMEOUT_EXCEEDED)` で停止し、
    `ALTER TABLE ... DROP PARTITION ID '...' SETTINGS max_execution_time = ..., lock_acquire_timeout = ...` も受理されます。
    進行中の `DROP PARTITION` を `max_execution_time` が中断するとは仮定しません。
    ClickHouseの `setTimeouts` / `setSessionTimeouts` は何もしません。
  - **Vertica**（25.1.0-0のDockerで確認）:
    - `SET SESSION RUNTIMECAP '<n> seconds'` は実行時間を制限しますが、`MOVE_PARTITIONS_TO_TABLE` の
      `O` ロック待ちは制限しません。ユーザー固有の `RUNTIMECAP` 上限が厳しければ（エラー `4059`）、その上限を維持します。
    - `ALTER SESSION SET LockTimeout = <sec>` は管理者・非スーパーユーザーの両方で使え、
      `MOVE_PARTITIONS_TO_TABLE` の待機を中断します（`code=11692, SQLState=55V03`）。
    - 変更前に `SHOW RUNTIMECAP` と `v_monitor.configuration_parameters` の `current_value` / `current_level` で
      `LockTimeout` を読み、`restoreSessionSettings` と `runEnded` で完全に復元します。
      元が `UNLIMITED` / 非 `SESSION` のときだけ `NONE` / `CLEAR PARAMETER` を使います。

#### 協調ロックと警告の配置 {#cooperative-locking-and-warning-placement}

- ClickHouse・Verticaともサーバー側のセッションアドバイザリロックはありません。
- `SapHanaPartitionApplySupport`、`InformixPartitionApplySupport` と同じJVM内協調ロックを使います。
  DB・表の識別情報をキーとする `ConcurrentHashMap<String, Connection>` で、`unlockSession` / `runEnded` で解放し、閉じた接続を回収します。
- `PartitionPrecondition` は `CONFIRMED`、適用を阻止する `UNCONFIRMED`、`ENFORCED_BY_DDL` だけなので、
  別プロセスをDBロックで排他しない制限は `PartitionPrecondition` ではなく、`Severity.WARNING` の `PartitionPlanIssue` として報告します。

#### 遅延データ、切断、実行後検証 {#late-arriving-data-disconnection-and-post-execution-verification}

期限切れ区間へ遅延行が入ると自動的に再作成され、JVM内ロックは切断後もサーバーで継続するDDLを待てないため、次の確認を行います。

1. **DDL前**に `PartitionApplySupport` が開始記録（`ExpiryTarget`）へスナップショットを記録します。
   - **ClickHouse**: `partition_id` の非空アクティブpart名（`WHERE active = 1 AND rows > 0`）と
     `max(max_block_number)`。`rows > 0` で `DROP PARTITION` が作る0行の被覆partを除きます
     （Docker例: `202503_3_3_1`、`rows = 0`、`blocks = 3..3`）。
   - **Vertica**: `v_monitor.partitions` と `v_catalog.projections` を結合し、ROSコンテナーの `ros_id` の集合をソートします。
2. **DDLの正常終了後**:
   - **ClickHouse**:
     - 区間がない（`MISSING`、すなわち `active = 1 AND rows > 0` のpartなし）→ `APPLIED`。
     - 残る場合でも `min(current.min_block_number) > pre.max_block_number` なら元のpartはすべて移動・削除され、
       厳密に新しい遅延行だけなので `APPLIED`。再作成され次回再処理する旨を記録します。それ以外は `NEEDS_REVIEW`。
   - **Vertica**:
     - `DROP_PARTITIONS` / `MOVE_PARTITIONS_TO_TABLE` は明示的な状態文字列
       （`'Partition dropped'` / `'N distinct partition values moved...'`）を返します。
       何もしない `'Partition does not exist'` / `'0 distinct partition values moved'` は `DDL_ERROR` で拒否するため、成功文字列を基準とします。
       `DROP_PARTITION` は直後の遅延行・mergeoutにかかわらず `APPLIED`。
       `MOVE` は同じ `table_id` の移動先に `ros_id > preDstMaxRosId` を確認して `APPLIED`、他は `NEEDS_REVIEW`。
3. **`COMMIT_UNCERTAIN` 後**（DDL中の切断・時間切れ）:
   - **ClickHouse**:
     - 区間なし（`MISSING`）→ `VERIFIED_APPLIED`。
     - 区間があっても `min(current.min_block_number) > pre.max_block_number` → 遅延行による再作成として `VERIFIED_APPLIED`。
       それ以外は**`NEEDS_REVIEW`**。切断後もDDLが動作し得るため、初版は区間が残る場合に `VERIFIED_NOT_APPLIED` を返しません。
   - **Vertica**:
     - Tuple Moverの `mergeout` が未削除行にも新 `ros_id` を付けるので、移動元の `min_ros_id > pre_max_ros_id` は使いません。
     - 元区間が完全にない（`rosCount == 0`）場合、`DROP_PARTITION` は `VERIFIED_APPLIED`。
       `MOVE` は同じ `table_id` の移動先で `max(ros_id) > preDstMaxRosId` と有効行増加 `>= preSrcRows` も確認したときだけ
       `VERIFIED_APPLIED`、他は `NEEDS_REVIEW`。
     - 元区間が残る（`rosCount > 0`）なら**`NEEDS_REVIEW`**。
4. **遅延データの契約**: 期限切れ区間の遅延行は区間を再作成し、後の実行で再び期限切れ処理されることを明記します。

#### 表とパーティションの識別情報 {#table-and-partition-identifiers}

RDBMSの退役経路（`DetachTarget`、`tablesById`、`PartitionRetirement`、既存JSON）全体で
`ParentTableIdentity.id()` を `long` から `String` へ変更する代わりに、次とします。

- `ParentTableIdentity` は `long id` を維持し、任意の `String uid` を追加します。既存利用側は既定 `null`。
  ClickHouseは `system.tables.uuid`、Verticaは `Long.toString(table_id)` を使い、置換検査は `id` と `uid` の両方で行います。
- `MOVE` / `DROP_PARTITION` の記録は、数値OIDを要求せず、`String partitionId` / `partitionKey` と
  実行前スナップショットを持つ専用の `ExpiryTarget` を使います。

---

## Dialect固有の設計（Dockerで検証済み） {#dialect-specific-design-verified-against-docker}

### ClickHouse（`sqlapp-core-clickhouse`） {#clickhouse-sqlapp-core-clickhouse}

- **検証バージョン**: `24.8.14.39` と `25.8.33.6`、`clickhouse-jdbc:0.9.8:all`。
- **表の条件**:
  - エンジン名が `MergeTree` で終わり、`Replicated` または `Shared` で始まらず、`Distributed` でもない。
  - `system.tables` の `partition_key` が空でない。
- **一括メタデータ読取（N+1なし）**:
  ```sql
  SELECT database, table, partition_id, partition,
         min(min_date) AS min_date, max(max_date) AS max_date,
         min(min_time) AS min_time, max(max_time) AS max_time
  FROM system.parts
  WHERE active = 1 AND rows > 0 AND database IN (...) AND table IN (...)
  GROUP BY database, table, partition_id, partition
  ```
- **初版で認識する `PARTITION BY` 式と境界解析元**:
  `DROP PARTITION` は常に `PARTITION ID '<partition_id>'` を対象にし、`partition` のDST文字列表現の曖昧さを避け、式ごとの決定的な列を解析します。
  - `toYYYYMM(col[, tz])` → `MONTH`（`Kind.CONVERTED`）、`partition_id` の `yyyyMM`。
  - `toStartOfMonth(col[, tz])` → `MONTH`（`Kind.CONVERTED`）、`partition` の `yyyy-MM-dd`。
  - `toYYYYMMDD(col[, tz])` → `DAY`（`Kind.CONVERTED`）、`partition_id` の `yyyyMMdd`。
  - `toStartOfDay(col[, tz])`（`DateTime` / `DateTime64` のみ）→ `DAY`（`Kind.CONVERTED`）、
    `partition_id` のUnix epoch秒。`toStartOfHour` と同様です。初版では `Date` に対する `toStartOfDay` を拒否します。
  - `toDate(col[, tz])`、単一 `Date` 列 → `DAY`（`Kind.CONVERTED`）、`partition` の `yyyy-MM-dd`。
  - `toYear(col[, tz])` → `YEAR`（`Kind.CONVERTED`）、`partition_id` の `yyyy`。
  - `toStartOfYear(col[, tz])` → `YEAR`（`Kind.CONVERTED`）、`partition` の `yyyy-MM-dd`。
  - `toStartOfHour(col[, tz])` → `HOUR`（`Kind.CONVERTED`）、`partition_id` のUnix epoch秒を
    解決済み `ZoneId` の `Instant` に変換し、DSTの曖昧なローカル時刻を避けます。
- **DDL**:
  - `DROP_PARTITION`:
    `ALTER TABLE db.t DROP PARTITION ID '<escaped_partition_id>' SETTINGS max_execution_time = <sec>, lock_acquire_timeout = <sec>`
  - `MOVE`:
    `ALTER TABLE db.t MOVE PARTITION ID '<escaped_partition_id>' TO TABLE dst_db.dst_t SETTINGS max_execution_time = <sec>, lock_acquire_timeout = <sec>`
    同じDB内・DB間の両方を24.8・25.8で確認しました。
- **`MOVE` の必須互換性確認（完全一致、24.8・25.8で検証）**:
  - 移動先が存在し、移動元と異なり、計画時に**非ゼロUUIDが必須**です。欠落・ゼロなら `MOVE_TARGET_INCOMPATIBLE`。
  - **引数も含めて**同じエンジンであること。`ReplacingMergeTree(v)` と `ReplacingMergeTree()` の違いも `MOVE_TARGET_INCOMPATIBLE`。
  - 列名・物理型・順序が同一。
  - `partition_key`、`sorting_key`（`ORDER BY`）、`primary_key`、`storage_policy` が同一。
  - スキッピング索引（`system.data_skipping_indices`）とプロジェクションが上位集合でなく**完全一致**。24.8は移動先の追加定義も拒否します。
  - 移動先の列 `TTL`、行削除の表 `TTL`、`GROUP BY` の表 `TTL` は禁止です。
    `TO DISK`、`TO VOLUME`、`RECOMPRESS` だけを許可し、他は `MOVE_TARGET_INCOMPATIBLE`。
  - 実行ロック下の実行直前にUUID一致と構造互換性を再検査します。
- **ClickHouse `MOVE` の権限**:
  - 移動元: 現ユーザーまたは `enabledRoles()` の表単位 **`SELECT` + `ALTER DELETE`**（または `ALL` / `ALL PRIVILEGES`）。
    24.8では `ALTER TABLE` または `ALTER MOVE PARTITION` だけでは失敗し、列単位 `SELECT(col)` も24.8・25.8で失敗します。
  - 移動先: 現ユーザーまたは `enabledRoles()` の表単位 **`INSERT`**（または `ALL` / `ALL PRIVILEGES`）。
- **ClickHouse `MOVE` の実行後・切断時検証**:
  - 移動元の `max_block_number` と行数、移動先UUID、同じ `partition_id` の移動先 `max_block_number` と行数を事前記録します。
  - 正常終了時の `APPLIED` は、移動元からの除去**および**同UUIDの移動先の新ブロック
    （`targetMaxBlock > preDstMaxBlock`）を確認した場合です。事前確認と `MOVE` の間の `ReplacingMergeTree` 重複排除で
    誤った `NEEDS_REVIEW` を出さないよう、行数一致は求めません。`COMMIT_UNCERTAIN` の回復時は、
    同UUIDの行数増加 `>= preSrcRows` も確認した場合**だけ** `VERIFIED_APPLIED`。
    第三者の削除など、移動元から消えても移動先へ届いていなければ**`NEEDS_REVIEW`**です。
- **ClickHouse `MOVE` の注意**:
  - `MOVE PARTITION TO TABLE` は移動先の `MATERIALIZED VIEW` を起動せず、`CONSTRAINT` も検証しません。
- **`max_partition_size_to_drop`**（24.8・25.8で検証）:
  - `system.server_settings` と `system.settings` の既定はともに `50000000000`（50 GB）。
  - `DROP PARTITION` で超えると `Code: 359, SQLState: 22000`（`TABLE_SIZE_EXCEEDS_MAX_DROP_SIZE_LIMIT`）。
  - `MOVE PARTITION TO TABLE` は止めません（`SETTINGS max_partition_size_to_drop = 1` で確認）。
  - sqlappは `max_partition_size_to_drop = 0` に上書きせず、大きすぎる区間は `DDL_ERROR` として失敗します。
- **DB識別情報**: `serverUUID()`（24.8・25.8で検証）+ `currentDatabase()`。
- **第1段階の既知の制限**:
  - **部分的な `REVOKE`**: 現ユーザーと `enabledRoles()` の `SHOW GRANTS` を確認します。
    `db.*` に許可し `db.t` で一部取り消した場合、24.8に `CHECK GRANT` がないため事前確認は `GRANTED` になります。
    サーバーは取り消しを適用し、`DROP PARTITION` を `DDL_ERROR` として安全に拒否します。
  - **DDL途中の実TCP切断**: 実ClickHouseへの模擬切断フックで回復分類は検証済みですが、途中のソケット遮断は自動化していません。
    残る区間は常に `NEEDS_REVIEW` です。

### Vertica（`sqlapp-core-vertica`） {#vertica-sqlapp-core-vertica}

- **対応・検証版**: Vertica **25.1.0以降**。Dockerの `ratiopbc/vertica-ce:v25.1.0-0` と `vertica-jdbc:25.3.0-0` で検証しました。
  25.1未満の未検証版は `UNSUPPORTED` です。
- **表の条件**:
  - `v_catalog.tables.partition_expression` が空でない。
  - `v_catalog.tables.partition_group_expression` は空。階層分割の `GROUP BY` は `UNSUPPORTED_KEY`。
  - 式変更後に `REORGANIZE` しない表などの空 `partition_key` は `UNREADABLE_BOUND` で計画停止。
- **一括メタデータ読取（N+1なし）**:
  `v_monitor.partitions` に直接 `table_name` はないため、`anchor_table_id` を使って
  `v_catalog.projections` と `v_catalog.tables` を結合します（25.1.0で確認）。
  ```sql
  SELECT t.table_schema, t.table_name, p.partition_key
  FROM v_monitor.partitions p
  JOIN v_catalog.projections pr ON pr.projection_id = p.projection_id
  JOIN v_catalog.tables t ON t.table_id = pr.anchor_table_id
  WHERE t.table_schema IN (...) AND t.table_name IN (...)
  GROUP BY t.table_schema, t.table_name, p.partition_key
  ```
- **認識する `PARTITION BY` 式（初版、25.1.0で正規化形式を確認）**:
  - `date_trunc('month'|'day'|'year'|'hour', <table>.<col>)` → 対応単位。`partition_key` は `2025-01-01 00:00:00`。
  - `((date_part('year', <table>.<col>) * 100) + date_part('month', <table>.<col>))` と
    `YEAR(col)*100 + MONTH(col)`（`::int` キャストに正規化）→ `MONTH`。`partition_key` は `202501`。
  - `date_part('year', <table>.<col>)` と `YEAR(col)`（`::int` キャストに正規化）→ `YEAR`。`partition_key` は `2025`。
  - `(<table>.<col>)::date` / `<table>.<col>`（`DATE`）→ `DAY`。`partition_key` は `2025-01-15`。
  - `date_trunc(..., "timezone"('<zone>', <table>.<col>))`（`TIMESTAMPTZ`）→ 対応単位、`OffsetDateTime.class`、
    `policy.timeZone` と一致する明示 `zone`。
- **DDLと戻り値検査**:
  - メタ関数に渡す識別子は、SQL文字列内でも必ず二重引用符で囲みます（`"schema"."table"`、内部の `"` は `""`）。大文字・ドット・引用符に対応します。
  - `DROP_PARTITION`: `SELECT DROP_PARTITIONS('<quoted_src>', '<key>', '<key>', false)`。
  - `MOVE`: `SELECT MOVE_PARTITIONS_TO_TABLE('<quoted_src>', '<key>', '<key>', '<quoted_dst>', false)`。
  - どちらも進行中のトランザクションを暗黙コミットします（25.1.0で確認）。
  - `force_split` は既定の **`false`**。
  - **戻り値確認**: `DROP_PARTITIONS` は `'Partition does not exist'`、`MOVE_PARTITIONS_TO_TABLE` は
    `'0 distinct partition values moved'` をエラーなしで返すため、文字列を検査します。
    `DROP_PARTITIONS` が `'Partition dropped'`、または `MOVE_PARTITIONS_TO_TABLE` が `N >= 1` の移動を返さなければ適用済みにしません。
- **行数と `MOVE` 後の検証**:
  - 表ごとに**1つのスーパープロジェクション**
    （`v_catalog.projections WHERE anchor_table_id = ? AND is_super_projection = true ORDER BY projection_id LIMIT 1`）を選び、
    `ros_row_count - deleted_row_count` で削除行と複製・追加プロジェクションの二重計数を除きます。
  - 複数ノードでは、セグメント化（`is_segmented = true`）は全ノードを合計し、
    非セグメント化・複製（`is_segmented = false`）は各ノードが全件を持つためノードごとの合計の `MAX` を使います。
  - `MOVE` は移動元の有効行数、移動先 `table_id`、移動先 `max(ros_id)`、有効行数を記録します。
    `MOVE` の実行後は移動先の `table_id` が計画時の `table_id` と一致し、新 `ros_id > preDstMaxRosId` が必要です。
    `COMMIT_UNCERTAIN` 回復時にはさらに有効行数増加 `>= preSrcRows` を求めます。
    第三者の `DROP` など、元から消えても同じ `table_id` の移動先に届かなければ**`NEEDS_REVIEW`**です。
- **`MOVE` の必須事前検査**:
  - `MOVE_PARTITIONS_TO_TABLE` は移動0件でも表を自動作成するため、sqlappは計画時と実行前に
    `targetTable` が既存で有効な `table_id` を持ち、元と異なり、列・型・`partition_expression` が互換と確認します。
    Vertica自身もプロジェクション・ソート・セグメント・制約を検査します（エラー7119）。
- **権限**（入れ子ロール・`PUBLIC` を含め25.1.0で確認）:
  - `HAS_TABLE_PRIVILEGE('<quoted_table>', 'TRUNCATE' | 'SELECT' | 'INSERT')` で検査します。
    直接・入れ子ロール・`PUBLIC` を通じた表権限とスキーマ `USAGE` を適用し、
    スキーマ `USAGE` や表アクセスがなければ `42501` / `42V01` を `DENIED` に対応付けます。
  - `DROP_PARTITION`: 元表の `TRUNCATE` と元スキーマの `USAGE`。
  - `MOVE`: 元表の `SELECT` + `TRUNCATE`、移動先の `INSERT`、両スキーマの `USAGE`。
- **DB識別情報**: `v_catalog.databases` の `database_id`、`database_name`。
  親表は `v_catalog.tables.table_id`（`long` + `String`）で、JVM内ロックは `database_id` + `table_id` をキーとします。

---

## 第1段階の完了条件（Dockerテスト） {#phase-1-completion-gates-docker-tests}

次の同時実行・障害ケースを第1段階の完了条件とします。

- 対象区間の `system.merges` でバックグラウンドマージ中と確認した状態でのClickHouse `DROP PARTITION`。
- 実ClickHouseに対する独自 `executeExpiry` フックでのDDL途中の模擬切断回復。
  残るなら `NEEDS_REVIEW`、消えたか、厳密に新しい `min_block_number > pre.max_block_number` で再作成されたなら
  `VERIFIED_APPLIED`。実TCPソケット遮断はまだ自動化していません。

---

## 段階的な提供計画 {#phased-delivery-plan}

1. **第1段階 — 共通基盤とClickHouse `DROP_PARTITION`**:
   - `sqlapp-core`、`sqlapp-command`、`sqlapp-gradle-plugin` の共通変更:
     `isAutoPartitioned`、`DROP_PARTITION` / `MOVE`、`expiries()` への改名、
     フィンガープリントを維持するnullableの `ahead` / `nameTemplate`、`Kind.CONVERTED` のゾーンと `valueClass`、
     期限切れだけの `stateFingerprint`、`supportsTransactions()`、`ParentTableIdentity.uid`、
     JVM内ロックの `WARNING`、実行前スナップショット検証。
   - ClickHouseの `PartitionInspector`、`PartitionDdlFactory`（`DROP_PARTITION`）、
     `PartitionApplySupport`（JVM内ロック、`serverTimeZone()`、`max_time` / `max_date`、`SETTINGS` タイムアウト、
     ブロック番号検証）、単体・Dockerテスト。
2. **第2段階 — ClickHouse `MOVE`**:
   - `PartitionCatalogReader` による移動先詳細取得、必須互換性確認（`engine`、列、キー、ストレージポリシー、
     スキッピング索引、プロジェクション）、Dockerテスト。
3. **第3段階 — Vertica `DROP_PARTITION` と `MOVE`（実装・検証済み）**:
   - `Vertica25_1` のバージョン制限（`>= 25.1.0`、古い版は `UNSUPPORTED`）、
     `VerticaTableReader` の `v_monitor.partitions` 一括読取、`VerticaPartitionInspector`、
     `VerticaPartitionDdlFactory`、`VerticaPartitionApplySupport`
     （`ALTER SESSION SET LockTimeout` + `SET SESSION RUNTIMECAP`、戻り値検査、スーパープロジェクションの有効行数、
     `HAS_TABLE_PRIVILEGE` + スキーマ `USAGE`、引用識別子）、単体テストと
     `ratiopbc/vertica-ce:v25.1.0-0` に対するDockerテスト。
