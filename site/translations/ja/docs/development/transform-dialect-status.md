# Transform 機能の Dialect 対応状況 {#transform-dialect-support-status}

[開発一覧](README.md) · [sqlapp Transform 仕様](sqlapp-transform-spec.md) · [移行モデルガイド](../gradle-plugin/migration-models.md)

調査基準日: 2026-12-26

本ドキュメントは、sqlapp の全 33 Dialect モジュールにおける `MigrationModelExecutorProvider` の対応状況、実装パターン、既存 Executor の機能ギャップ、および今後のエンハンス候補をまとめたものです。

対象 SPI:
- `sqlapp-core/src/main/java/dev/sqlapp/jdbc/transform/MigrationModelExecutorProvider.java`
- `sqlapp-core/src/main/java/dev/sqlapp/jdbc/transform/MigrationModelExecutor.java`
- `sqlapp-core/src/main/java/dev/sqlapp/jdbc/transform/MigrationModelExecutorResolver.java`

## サマリー {#summary}

- **対応済み: 28 / 33 Dialect**（28 種すべてが `VIEW` / `TABLE` / `INCREMENTAL` に対応。方言ごとの制限あり）
  - **トランザクション実行 (`supportsTransactions() = true`)**: 13 Dialect（`PostgreSQL`, `Aurora PostgreSQL`, `AlloyDB`, `YugabyteDB`, `CockroachDB`, `EDB Postgres Advanced Server`, `openGauss`, `SQL Server`, `Db2 (LUW)`, `SAP HANA`, `Informix`, `DuckDB`, `SQLite`）
  - **Auto-commit / モデル単位公開 (`supportsTransactions() = false`)**: 15 Dialect（`Oracle`, `MySQL`, `Aurora MySQL`, `OceanBase MySQL`, `TiDB`, `MariaDB`, `ClickHouse`, `Databricks`, `H2`, `HSQLDB`, `Firebird`, `Vertica`, `SAP ASE`, `Cloud Spanner`, `HiRDB`）
- **未対応: 5 / 33 Dialect**
  - いずれも Docker テスト基盤なし（メインフレーム・レガシー・組み込み等）
- **厳密な解決**: 全 Provider が `dialect instanceof ...` に加えて `dialect.getProductName()` を厳密に照合しているため、派生 Dialect（例: `sqlapp-core-edb-oracle`）が親 Provider に誤って解決されることはありません。

## 対応済み Dialect（28 種） {#supported-dialects}

### Provider 条件と基本構成 {#provider-gates-and-base-architecture}

| Dialect | モジュール | Provider 判定 (`supports`) | 実行時バージョン / セッション条件 | 継承元 Executor | トランザクション | 所有権 / 状態管理 | テスト配置 |
|---|---|---|---|---|---|---|---|
| **PostgreSQL** | `sqlapp-core-postgres` | `Postgres100` && `"PostgreSQL"` | major >= 10 | `AbstractMigrationModelExecutor` | あり | `COMMENT ON` (`pg_description`) | `src/test` + `dockerTest` |
| **Aurora PostgreSQL** | `sqlapp-core-aurora-postgres` | `AuroraPostgres14..17` && `"Aurora PostgreSQL"` | major >= 10 + Writer 確認 | `PostgresMigrationModelExecutor` | あり | `COMMENT ON`（製品独自 prefix） | `src/test` + `dockerTest` |
| **AlloyDB** | `sqlapp-core-alloydb` | `AlloyDB15..17` && `"AlloyDB"` | major >= 10 + Writer 確認 | `PostgresMigrationModelExecutor` | あり | `COMMENT ON`（製品独自 prefix） | `src/test` + `dockerTest` |
| **YugabyteDB** | `sqlapp-core-yugabyte` | `Yugabyte15` && `"YugabyteDB"` | PG15 + Transactional DDL・advisory locks 有効 | `PostgresMigrationModelExecutor` | あり | `COMMENT ON`（製品独自 prefix） | `src/test` + `dockerTest` |
| **CockroachDB** | `sqlapp-core-cockroach` | `CockroachDB` && `"CockroachDB"` | `SERIALIZABLE` + `autocommit_before_ddl=off` | `PostgresMigrationModelExecutor` | あり | TABLE: `COMMENT ON` / VIEW: `_sqlapp_transform_views` | `src/test` + `dockerTest` |
| **EDB Postgres Advanced Server** | `sqlapp-core-edb-oracle` | `EdbOracle` && `"EDB Postgres Advanced Server"` | EPAS 14–18 + PgJDBC + `edb_stmt_level_tx=off` | `PostgresMigrationModelExecutor` | あり | `COMMENT ON`（製品独自 prefix） | `src/test` + `dockerTest`（通常の PostgreSQL による対照） |
| **openGauss** | `sqlapp-core-opengauss` | `OpenGauss`（`PG`、`A`、`B`、`C` 互換） | openGauss 5.0 以降（`PG`、`A`、`C` データベース）。`dolphin` のある 7.0 の `B` データベース | `PostgresMigrationModelExecutor` | あり | `COMMENT ON`（製品独自 prefix） | `src/test` + `dockerTest`（5.0.0 / 7.0.0-RC3） |
| **SQL Server** | `sqlapp-core-sqlserver` | `SqlServer2000` && `"Microsoft SQL Server"` | major >= 13 (SQL Server 2016+) | `AbstractMigrationModelExecutor` | あり | Extended Property | `src/test`（統合テスト） |
| **Db2 (LUW)** | `sqlapp-core-db2` | `Db2_1150` && `"DB2"` | 11.5+ + ユーザー一時表スペース | `AbstractMigrationModelExecutor` | あり | `COMMENT ON`（ハッシュ化した識別子） + `SQLAPP_TRANSFORM_LOCK` の行 | `src/test` + `dockerTest` |
| **SAP HANA** | `sqlapp-core-saphana` | `SapHana`（`SapHanaCloud` を除く） && `"SAP HANA"` | HANA 2.0（major 2）、実行中は DDL 自動コミットを無効化 | `AbstractMigrationModelExecutor` | あり | テーブル／ビューのコメント（ハッシュ化した識別子） + `SQLAPP_TRANSFORM_LOCK` の行 | `src/test` + `dockerTest` |
| **Informix** | `sqlapp-core-informix` | `Informix` && `"Informix Dynamic Server"` | 12.10+ + ログ付き非 ANSI データベース + `DELIMIDENT=Y` | `AbstractMigrationModelExecutor` | あり | `SQLAPP_TRANSFORM_STATE` の行（名前 + `tabid`、実行ロックを兼ねる） | `src/test` + `dockerTest`（12.10 / 14.10 / 15.0） |
| **Oracle** | `sqlapp-core-oracle` | `Oracle` && `"Oracle"`（`create` で `Oracle12c` 必須） | 12.2+ | `AbstractMigrationModelExecutor` | なし | `COMMENT ON` + `SQLAPP_TRANSFORM_STATE` | `src/test`（単体 + 統合） |
| **MySQL** | `sqlapp-core-mysql` | `MySql8019` && `"MySQL"` | 8.0.19+ | `AbstractMySqlFamilyMigrationModelExecutor` | なし | `_sqlapp_transform_state` | `src/test` + `dockerTest` |
| **Aurora MySQL** | `sqlapp-core-aurora-mysql` | `AuroraMySql80/84` && `"Aurora MySQL"` | `innodb_read_only=0`（Writer） | `AbstractMySqlFamilyMigrationModelExecutor` | なし | `_sqlapp_transform_state` | `src/test` + `dockerTest` |
| **OceanBase MySQL** | `sqlapp-core-oceanbase-mysql` | `OceanBaseMySql43` && `"OceanBase MySQL"` | OceanBase 4.3+ の MySQL モード（4.2 は一時テーブルなし）。厳格モードはセッションで設定（テナント既定値には含まれない） | `AbstractMySqlFamilyMigrationModelExecutor` | なし | `_sqlapp_transform_state` | `src/test` + `dockerTest`（MySQL Connector/J と OceanBase Connector/J） |
| **TiDB** | `sqlapp-core-tidb` | `TiDb75` && `"TiDB"` | 7.x/8.x の TiDB 7.5 以降。副作用のないモデルと明示宣言した一時ステージ | `AbstractMySqlFamilyMigrationModelExecutor` | なし | `_sqlapp_transform_state` | `src/test` + `tidbCompatibilityTest` |
| **MariaDB** | `sqlapp-core-mariadb` | `Mariadb10_50` && `"MariaDB"` | 10.5+ + 非 `ORACLE` / 非 `EMPTY_STRING_IS_NULL` モード | `AbstractMySqlFamilyMigrationModelExecutor` | なし | `_sqlapp_transform_state` | `src/test` + `dockerTest` |
| **DuckDB** | `sqlapp-core-duckdb` | `DuckDb` | なし | `AbstractMigrationModelExecutor` | あり | テーブルコメント (`duckdb_tables()`) | `src/test`（実 DB） |
| **ClickHouse** | `sqlapp-core-clickhouse` | `ClickHouse` | `Atomic` DB 必須（ドキュメント上 24.8+） | `AbstractMigrationModelExecutor` | なし | DDL コメント / Atomic ステージ swap | `src/test` + `dockerTest` |
| **SQLite** | `sqlapp-core-sqlite` | `Sqlite` && `"SQLite"` | 3.37+（`STRICT ANY` 必須） | `AbstractMigrationModelExecutor` | あり | `main._sqlapp_transform_state` | `src/test`（実 DB） |
| **H2** | `sqlapp-core-h2` | `H2_200` && `"H2"` | 2.x + `CASE_INSENSITIVE_IDENTIFIERS=false` | `AbstractMigrationModelExecutor` | なし | `_sqlapp_transform_state` | `src/test`（実 DB） |
| **HSQLDB** | `sqlapp-core-hsql` | `Hsql2_4_0` && `"HSQL"` | 2.7+ + `SQL_TEXT` / `ignore_case=false` | `AbstractMigrationModelExecutor` | なし | `_sqlapp_transform_state` | `src/test`（実 DB） |
| **Firebird** | `sqlapp-core-firebird` | `Firebird30` && `"Firebird"` | 3.0+ + 既定文字セット UTF8 + auto-commit | `AbstractMigrationModelExecutor` | なし | 関係のコメント + `SQLAPP_TRANSFORM_STATE` | `src/test` + `dockerTest`（3.0 / 4.0 / 5.0） |
| **Vertica** | `sqlapp-core-vertica` | `Vertica25_1` && `"Vertica"` | 25.1+ + auto-commit + カレントスキーマ | `AbstractMigrationModelExecutor` | なし | 関係のコメント + スキーマごとの `SQLAPP_TRANSFORM_STATE` | `src/test` + `dockerTest`（25.1） |
| **SAP ASE** | `sqlapp-core-sybase` | `Sybase` && `"Adaptive Server Enterprise"` | `@@version_number` >= 16000 (16.0+) + auto-commit + ユーザーデータベース | `AbstractMigrationModelExecutor` | なし | `SQLAPP_TRANSFORM_STATE` 行（名前 + `sysobjects.id` + 種類） | `src/test` + `dockerTest` (16.0 SP03) |
| **Cloud Spanner** | `sqlapp-core-spanner` | `Spanner` && `"Cloud Spanner"` | GoogleSQL データベース + auto-commit + デフォルトスキーマ | `AbstractMigrationModelExecutor` | なし | `SQLAPP_TRANSFORM_STATE` 行 + テーブルの hidden トークン列 | `src/test` + `dockerTest`（エミュレーター） |
| **Databricks** | `sqlapp-core-databricks` | `Databricks13_3` && `"Databricks"` | Runtime 13.3+ または SQL ウェアハウス + auto-commit + Unity Catalog の Delta テーブル | `AbstractMigrationModelExecutor` | なし | リレーションのコメント（`sqlapp-transform:1:`、リネージ付き） | `src/test` + `integrationTest`（実 SQL ウェアハウス） |
| **HiRDB** | `sqlapp-core-hirdb` | `HiRDB` && `"HiRDB"` | V10 (`major == 10`)、1 run 1 schema | `AbstractMigrationModelExecutor` | なし | `COMMENT ON` (`MASTER.SQL_TABLES`) + `SQLAPP_TRANSFORM_STATE` | `src/test` + 明示実行の実機テスト（10-00） |

### 機能マトリクス {#capability-matrix}

| Dialect | Replacement (`AUTO`/`DELETE`/`TRUNCATE`) | `lockTimeout` | 排他ロック方式 | `rebuildStructure` (`reviewModels` / 1b) | Tree Steps (Delivery 2) | Tx 証跡 / ステータス照会 | `Storage` (`COLUMNSTORE` 等) | ファイルソース直接読込 |
|---|---|---|---|---|---|---|---|---|
| **PostgreSQL** | `TRUNCATE`（既定） / `DELETE` | あり（既定 3s） | `pg_advisory_xact_lock` | あり | あり | あり / あり | なし | なし |
| **Aurora PostgreSQL** | `TRUNCATE`（既定） / `DELETE` | あり（既定 3s） | `pg_advisory_xact_lock` | なし | なし | あり / あり | なし | なし |
| **AlloyDB** | `TRUNCATE`（既定） / `DELETE` | あり（既定 3s） | `pg_advisory_xact_lock` | あり（Omni 15–17） | あり（Omni 15–17） | あり / あり | なし | なし |
| **YugabyteDB** | `DELETE` のみ | あり（既定 3s） | `pg_try_advisory_xact_lock` ポーリング | なし | なし | あり（XID なし） / なし | なし | なし |
| **CockroachDB** | `DELETE` のみ | あり（既定 3s） | なし（`SERIALIZABLE` 競合検知） | なし | なし | あり（XID なし） / なし | なし | なし |
| **EDB Postgres Advanced Server** | `TRUNCATE`（既定） / `DELETE` | あり（既定 3s） | `pg_advisory_xact_lock` | なし | なし | あり / あり | なし | なし |
| **openGauss** | `TRUNCATE`（既定） / `DELETE` | あり（既定 3s） | `pg_try_advisory_xact_lock` のポーリング | あり（5.0.0 / 6.0.0 / 7.0.0-RC3） | あり（5.0.0 / 6.0.0 / 7.0.0-RC3） | あり（`txid_current()`、照会なし） / なし | なし | なし |
| **SQL Server** | `DELETE`（既定） / `TRUNCATE` | あり（既定 3s） | `sp_getapplock` + `TABLOCKX` | あり | あり（2022） | あり（XID なし） / なし | あり | なし |
| **Db2 (LUW)** | `AUTO` / `DELETE` のみ | あり（秒単位、既定 3s） | ロック表の行 + `CURRENT LOCK TIMEOUT` | なし | なし | なし / なし | なし | なし |
| **SAP HANA** | `DELETE`（既定） / `TRUNCATE` | あり（ミリ秒単位、既定 3s） | ロック表の行 + セッションのロック待機時間 | なし | なし | なし / なし | あり（`ROWSTORE` / `COLUMNSTORE`） | なし |
| **Informix** | `AUTO` / `DELETE` のみ | あり（秒単位の整数、既定 3s） | 状態表の行 + `SET LOCK MODE TO WAIT` | なし | なし | なし / なし | なし | なし |
| **Oracle** | `AUTO` / `DELETE` のみ | あり（秒単位、既定 3s） | テーブルロック待機秒設定 | なし | なし | なし / なし | なし | なし |
| **MySQL** | `AUTO` / `DELETE` のみ | あり（秒単位の整数、既定 3s） | `GET_LOCK` + `innodb_lock_wait_timeout` / `lock_wait_timeout` | あり（8.4。非トランザクション DDL） | あり（8.4。ステップ単位 InnoDB Tx） | なし / なし | なし | なし |
| **Aurora MySQL** | `AUTO` / `DELETE` のみ（仮定） | あり（秒単位の整数、既定 3s。仮定） | `GET_LOCK` + `innodb_lock_wait_timeout` / `lock_wait_timeout`（仮定） | あり（MySQL 互換を仮定。AWS Aurora 未検証） | あり（MySQL 互換を仮定。ステップ単位 InnoDB Tx。AWS Aurora 未検証） | なし / なし | なし | なし |
| **OceanBase MySQL** | `AUTO` / `DELETE` のみ | あり（整数秒、既定 3 秒） | `GET_LOCK` + `ob_trx_lock_timeout`（マイクロ秒） | あり（4.3+、非トランザクション DDL） | あり（4.3+、ステップ単位 DML tx） | なし / なし | なし | なし |
| **TiDB** | `AUTO` / `DELETE` のみ | あり（整数秒、1〜3600、既定3秒） | クラスター共通の `GET_LOCK` + `innodb_lock_wait_timeout`。悲観的セッション | あり（非トランザクショナル DDL。既存ビューを保持・検証） | あり（ステップ単位の DML トランザクション） | なし / なし | なし | なし |
| **MariaDB** | `AUTO` / `DELETE` のみ | あり（秒単位の整数、既定 3s） | `GET_LOCK` + `innodb_lock_wait_timeout` / `lock_wait_timeout` | あり（10.5 / 11.4 / 11.8。非トランザクション DDL、`INFORMATION_SCHEMA.VIEWS` からビュー依存を解決） | あり（10.5 / 11.4 / 11.8。ステップ単位 InnoDB Tx） | なし / なし | なし | なし |
| **DuckDB** | 既定のみ | なし | 単一トランザクション | あり（確認のみ。出力は常に作り直す） | あり（1.0–2.0。セーブポイントなし） | なし / なし | なし | あり |
| **ClickHouse** | 既定のみ | なし | Atomic DB 単位 swap | なし | なし | なし / なし | なし | なし |
| **SQLite** | `AUTO` / `DELETE` のみ | なし | `UPDATE` による書込ロック先取り | あり | あり | なし / なし | なし | なし |
| **H2** | 既定のみ | なし | 呼出側協調 | なし | なし | なし / なし | なし | なし |
| **HSQLDB** | `AUTO` / `DELETE` のみ | なし | 呼出側協調 | なし | なし | なし / なし | なし | なし |
| **Firebird** | `AUTO` / `DELETE` のみ | なし（Jaybird TPB） | 呼出側協調 | なし | なし | なし / なし | なし | なし |
| **Vertica** | `AUTO` / `DELETE` のみ | あり（秒単位の整数、各モデルの構築中だけ設定） | 呼出側協調 | なし | なし | なし / なし | なし | なし |
| **SAP ASE** | `AUTO` / `DELETE` のみ | あり（秒単位、実行中だけ `set lock wait`） | 呼出側協調 | なし | なし | なし / なし | なし | なし |
| **Cloud Spanner** | `AUTO` / `DELETE` のみ（モデルごとに 80,000 ミューテーションの見積もり） | なし（競合は中止して再試行） | 呼出側協調 | なし | なし | なし / なし | なし | なし |
| **Databricks** | `AUTO` のみ（モデルごとに `INSERT OVERWRITE` / `MERGE` の 1 コミット） | なし（競合する Delta のコミットは失敗） | 呼出側協調 | なし | なし | なし / なし | なし | なし |
| **HiRDB** | `AUTO` / `DELETE` のみ | なし | モデル単位 DML トランザクション | なし | なし | なし / なし | なし | なし |

## 共通基盤と実装パターン {#shared-utilities-and-implementation-patterns}

`sqlapp-core` (`dev.sqlapp.jdbc.transform`) に整備済みの共通ユーティリティ:
- `AbstractMigrationModelExecutor`: 識別子クォート、フィクスチャ SQL 生成（`VALUES` / `UNION ALL`）、コメントテンプレート評価
- `MigrationModelQuery`, `MigrationModelStages`, `MigrationModelOutputColumns`: ステージング SQL・宣言列契約検証
- `MigrationModelRebuildPlan`: 構造再構築（Delivery 1b）の共通計画モデル
- `MigrationModelViewReferences`: カタログにビューの依存関係がないエンジン（SQLite、DuckDB）で、依存する可能性のあるビューを名前で探す
- `MigrationModelTransactions`, `MigrationModelPublicationException`: DDL が非トランザクションなエンジン向けのモデル単位公開補助

### 4 つの参照パターン {#four-reference-patterns}

1. **パターン A: Transactional DDL + 親 Executor 継承**
   - 例: `PostgresMigrationModelExecutor` を継承する Aurora PostgreSQL, AlloyDB, YugabyteDB, CockroachDB, EDB Postgres Advanced Server, openGauss。
   - `PostgresMigrationModelExecutor` の `supportsStructuralRebuild()` と `supportsTreeSteps()` は `getClass() == PostgresMigrationModelExecutor.class` でガードされており、サブクラス側で実機検証のうえ明示的に開放する設計です。`AlloyDBMigrationModelExecutor` は AlloyDB Omni 15、16、17 で検証し、両方を開放しています。`OpenGaussMigrationModelExecutor` も openGauss 5.0.0、6.0.0、7.0.0-RC3 の `PG`、`A`、`C` データベースで検証し、両方を開放しています。openGauss にない `to_regclass`、`regrole`、`relrowsecurity` は Executor のカタログ用フックで置き換えています。MySQL 互換の `B` データベース（7.0.0-RC3）では構造の作り直しを検証済みで、ツリーステップは未実行です。Executor は自身のカタログクエリだけを `dolphin` 向けに書き換え、モデルの SQL は書かれたとおりに実行します。
2. **パターン B: Transactional DDL + 独自カタログ・再構築**
   - 例: `SqlServerMigrationModelExecutor`, `SqliteMigrationModelExecutor`, `Db2MigrationModelExecutor`, `SapHanaMigrationModelExecutor`, `InformixMigrationModelExecutor`。
   - `SqlServerMigrationModelExecutor` は `MigrationModelRebuildPlan`（1b）と `MigrationModel.Storage` 対応のリファレンス実装です。
3. **パターン C: Non-Transactional DDL (`auto-commit`) + 状態テーブル + モデル単位 DML Tx**
   - 例: `OracleMigrationModelExecutor`, `AbstractMySqlFamilyMigrationModelExecutor`, `H2MigrationModelExecutor`, `HsqlMigrationModelExecutor`, `FirebirdMigrationModelExecutor`, `VerticaMigrationModelExecutor`, `SybaseMigrationModelExecutor`, `SpannerMigrationModelExecutor`（ステージテーブルなし。モデルごとに変換検査付きの `INSERT ... SELECT` を 1 回実行）、`DatabricksMigrationModelExecutor`（モデルごとにアトミックな Delta の文を 1 つ実行: CTAS、`INSERT OVERWRITE` または `MERGE`）。
   - `supportsTransactions() = false` とし、部分公開・不確定結果を `MigrationModelPublicationException` で明示報告します。
4. **パターン D: 分析 / OLAP エンジン独自方式**
   - 例: `DuckDbMigrationModelExecutor`（CSV/Parquet ファイルソース直接読込）、`ClickHouseMigrationModelExecutor`（Atomic DB ステージ swap）。

## 未対応 Dialect（5 種）とエンハンス候補 {#unsupported-dialects}

### Docker テスト基盤がない Dialect（5 種） {#unsupported-without-docker-tests}

| Dialect | モジュール | 備考 |
|---|---|---|
| **Db2 for z/OS** | `sqlapp-core-db2-zos` | `sqlapp-core-db2` 実装後に差分検討。ローカルコンテナなし。 |
| **Db2 for i** | `sqlapp-core-db2-i` | `sqlapp-core-db2` 実装後に差分検討。ローカルコンテナなし。 |
| **Apache Phoenix** | `sqlapp-core-phoenix` | HBase ベース（`UPSERT SELECT`）。トランザクション・一時テーブル制約大。 |
| **Dr.Sum** | `sqlapp-core-drsum` | 商用分析 DB。ローカルテスト環境なし。 |
| **MS Access (MDB)** | `sqlapp-core-mdb` | 対応不可。UCanAccess に `CREATE VIEW` がなく、ファイルへのコミットもアトミックでない。 |

## 既存 28 Dialect の機能ギャップ {#capability-gaps}

1. **HiRDB のビュー置換の制限**
   - `HiRDBMigrationModelExecutor` は `VIEW`・`TABLE`・`INCREMENTAL` に対応し、HiRDB 10-00 / Type4 JDBC 10-00 で検証済み。VIEW の置換はプローブと復元を伴う非原子的な DROP/CREATE で、依存ビューまたは明示的な権限があるビューの変更は拒否する。INCREMENTAL の行と `SQLAPP_TRANSFORM_STATE` の系譜はモデル単位で同時に公開する。[HiRDB Transform の契約](../../sqlapp-core-hirdb/README.md#transform)を参照。
2. **構造再構築 (`rebuildStructure` / `reviewModels`, Delivery 1b)**
   - 現状: **PostgreSQL**、**SQL Server**、**AlloyDB**（AlloyDB Omni 15–17 で検証）、**openGauss**（5.0.0 / 7.0.0-RC3）、**SQLite**、**DuckDB**（1.0–2.0）、**MySQL**（MySQL 8.4 で検証。DDL が非トランザクションのため `DROP` 後の失敗は `COMMIT_UNCERTAIN` として報告）、**Aurora MySQL**（MySQL 互換の仮定で有効化。upstream MySQL 8.4 コンテナでテスト済み、AWS Aurora 実機未検証）、**MariaDB**（10.5 / 11.4 / 11.8 で検証。非トランザクション DDL、`INFORMATION_SCHEMA.VIEWS` の定義からビュー依存を保守的に解決）が対応。
   - DuckDB には所有権マーカーがなく、オプションなしでも出力を作り直す。オプションは事前確認と、失われるもの・影響する可能性があるビューとトリガーの報告を追加する。
   - 次の候補: **Aurora PostgreSQL**（実際の Aurora クラスタが必要。Docker テストは Aurora の識別情報を付けた upstream PostgreSQL で動くため、エンジンの検証にはならない）、続いて分散 PostgreSQL 系。
3. **Tree Steps (`supportsTreeSteps` / `buildTreeStep`, Delivery 2)**
   - 現状: **PostgreSQL**、**AlloyDB**（AlloyDB Omni 15–17 で検証）、**openGauss**（5.0.0 / 7.0.0-RC3）、**SQL Server**（SQL Server 2022 で検証。`XACT_ABORT` が有効なためステップごとのセーブポイントはなし）、**SQLite**、**DuckDB**（1.0–2.0。セーブポイントはなく、`REPLACE` は互いに参照するテーブルを作り直す）、**MySQL**（MySQL 8.4 で検証。各ステップの `DELETE` と書き込みをラン単位の `GET_LOCK` 配下で 1 つの InnoDB DML トランザクションとして公開し、先行モデル・ステップ全体のロールバックはなし）、**Aurora MySQL**（MySQL 互換の仮定で有効化。upstream MySQL 8.4 コンテナでテスト済み、AWS Aurora 実機未検証）、**MariaDB**（10.5 / 11.4 / 11.8 で検証。ラン単位の `GET_LOCK` 配下でステップ単位の InnoDB DML トランザクションとして公開）が対応。
   - 次の候補: **Aurora PostgreSQL**（実際の Aurora クラスタが必要）、続いて他のトランザクション対応エンジン（**Db2**、**SAP HANA**、**Informix**）。
4. **ストレージレイアウト (`supportsStorage`: `ROWSTORE` / `COLUMNSTORE`)**
   - 現状: **SQL Server** と **SAP HANA**（行テーブルまたは列テーブル）が対応。
   - 将来候補: **MariaDB**（ColumnStore）。
5. **トランザクション証跡・ステータス照会**
   - ステータス照会は **PostgreSQL** / **Aurora PostgreSQL** / **AlloyDB** のみ実装。
   - **SQL Server** / **YugabyteDB** / **CockroachDB** は照会可能な XID を持たないバージョン・設定証跡のみ返却。
   - **openGauss** は `txid_current()` を記録するが、過去のトランザクションの結果を返す関数がサーバーにない（`txid_status` と `pg_xact_status` がない）ため、コミットの確認応答を失った後に再開したパイプラインはモデルを作り直す。
6. **ドキュメント整合性**
   - [migration-models.md](../gradle-plugin/migration-models.md) 冒頭のサマリーは DuckDB / ClickHouse / PostgreSQL / SQL Server の 4 種のみ記載のままとなっており、25 Dialect 全体の反映が未了。

7. **EPAS の実機検証**
   - `Db2TransformIntegrationTest` は Db2 12.1.5 Community Edition で成功しています。`EdbOracleTransformIntegrationTest` も成功していますが、EPAS の JDBC 識別情報を付けた通常の PostgreSQL で実行しています。EPAS の Oracle 互換設定（`edb_redwood_date`、`edb_stmt_level_tx`、空文字の扱い）の検証には、引き続き実際の EPAS サーバーが必要です。

8. **Cloud Spanner の実サービス検証**
   - `SpannerTransformIntegrationTest` は Cloud Spanner エミュレーターで実行しており、エミュレーターは 80,000 ミューテーションのコミット上限を適用しません。セカンダリインデックスのミューテーションも数える Executor の見積もりは Spanner のドキュメントに従っており、実インスタンスでの検証が引き続き必要です。

## 新規 Dialect 追加時のチェックリスト {#new-dialect-checklist}

1. **Provider と SPI 登録**
   - `<Db>MigrationModelExecutorProvider` を実装（`instanceof` と `getProductName()` の厳密一致 + バージョンゲート）。
   - `src/main/resources/META-INF/services/dev.sqlapp.jdbc.transform.MigrationModelExecutorProvider` を追加。
   - 登録はサービスファイルのみです。sqlapp の jar は `module-info.java` を持たない自動モジュールです。
2. **Executor 実装**
   - `supportsTransactions()` を正確に決定（DDL がロールバックできない場合は必ず `false` とし `auto-commit` を要求）。
   - `validateModels`: バージョン・セッション設定・対応型・予約名・所有権マーカー・安全性制約（被参照 FK、トリガ、ポリシー等）を検証。
   - `materialize` / `materializeIncremental` / `incrementalState`: 1 回評価ステージング、ロスレス宣言列チェック、所有権・lineage 永続化を実装。
   - `fixtureRelation` / `literal` / `dataTestLiteral` / `predicateNotTrue` / `describeFailure`、必要に応じて `beginRun` / `endRun` / `reviewModels` / `buildNote` / `supportsStorage` / `transactionEvidence` を実装。
3. **テスト**
   - 単体テスト (`<Db>MigrationModelExecutorTest`): Provider 解決、バージョンゲート、識別子・フィクスチャ、SQL 生成、エラー整形。
   - 実 DB 統合テスト（`src/test` または `sqlapp-core-dialect-test/src/dockerTest`）: `VIEW`/`TABLE`/`INCREMENTAL`、`fullRefresh`、ロスレス検証、管理外出力の拒否、ロールバックまたは `MigrationModelPublicationException` 経路。
4. **ドキュメント**
   - モジュール `README.md`、本ページ、[migration-models.md](../gradle-plugin/migration-models.md)、および `site/translations/ja/` の対訳を更新。
