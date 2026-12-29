# ロードマップ履歴 {#roadmap-history}

[ロードマップ](roadmap.md) · [開発一覧](README.md)

2026-12-29 にロードマップから、完了部分の記録、棚卸結果、対象外の判断を移しました。各記録は記載時点の状態です。現行の対応範囲は各機能ガイドと[互換性表](../compatibility.md)を参照してください。残課題と着手条件はロードマップで管理します。今後も完了・対象外の記録には日付、実装根拠、検証範囲を付けます。

## 2026-12-29 時点の棚卸 {#inventory-as-of-2026-12-29}

リポジトリの実装、テストソース、機能仕様を照合しました。テストやデータベースでの再作成を実行したという意味ではありません。実装済みとはコード経路とテストが存在することであり、すべてのデータベース・バージョンでの検証を意味しません。残作業は[ロードマップ](roadmap.md)で管理します。対象外のツールは実装予定ではありません。

| 分野 | 判定 | 根拠と残作業 |
| --- | --- | --- |
| Excel スキーマ文書出力 | 実装済み・バックログから除外 | [コマンド](../../sqlapp-command/src/main/java/dev/sqlapp/data/db/command/html/GenerateExcelDocsCommand.java)と[テスト](../../sqlapp-command/src/test/java/dev/sqlapp/data/db/command/html/GenerateExcelDocsCommandTest.java)。ワークブックは出力専用の文書成果物です。 |
| 評価マッピングでの型変更変換 | 実装済み・バックログから除外 | 任意の `copyType` を[マッピング検証](../../sqlapp-command/src/main/java/dev/sqlapp/data/db/command/migration/assessment/MigrationTargetMappingResolver.java)で解決し、[Access ジョブ生成](../../sqlapp-command/src/main/java/dev/sqlapp/data/db/command/migration/assessment/GenerateAccessBulkMigrationJobConfigurationCommand.java)で `columnTypes` に出力します。[生成テスト](../../sqlapp-command/src/test/java/dev/sqlapp/data/db/command/migration/assessment/GenerateAccessBulkMigrationJobConfigurationCommandTest.java)があります。 |
| ツリー単位の値検証 | 一部実装済み | [検証器](../../sqlapp-core/src/main/java/dev/sqlapp/jdbc/sql/JdbcTreeDataValueVerifier.java)と[テスト](../../sqlapp-core/src/test/java/dev/sqlapp/jdbc/sql/JdbcTreeDataValueVerifierTest.java)。コピー元を削除した後の検証だけを保留しています。 |
| 制約のライフサイクル状態 | 一部実装済み | [実装済み仕様と境界](constraint-lifecycle-state-spec.md)。継承の由来情報の共通化と Oracle ドメインのライフサイクル ALTER は保留中です。 |
| 照合オブジェクト | 一部実装済み | [PostgreSQL 拡張](postgresql-schema-objects.md)は定義を保持します。移植可能なモデルと専用 HTML ページは保留中です。 |
| Oracle | 一部実装済み | 既存の 23ai/26ai 対応を基準に、具体的な残作業は[ロードマップ](roadmap.md#oracle-deferred-features)に示します。古いリリース更新での再作成は、別の未検証事項です。 |
| H2、SAP HANA、Cloud Spanner、Vertica | 一部実装済み・共有拡張は提案段階 | [項目別判定と実装順序](less-covered-dialects-shared-design.md#complete-roadmap-disposition)。共有設計は未承認の提案です。実装段階や候補 API の記述は実装の根拠になりません。 |
| COBOL 抽出 | 一部実装済み | [抽出ガイド](../gradle-plugin/normalization-and-legacy-migration.md)。スパンレコード、複雑な ODO、JEF テーブルの同梱、PL/I リーダーは実装範囲外です。 |
| PostgreSQL 管理ツール | 対象外 | PostgreSQL 18 までのコア対応と、管理コマンド・サーバー設定は別の範囲です。 |

## 照合スキーマオブジェクト {#collation-schema-objects}

現在、列とカタログは照合名を保持していますが、共有 Schema モデルは照合定義を独立したオブジェクトとして表しません。 PostgreSQL は、メタデータ/XML/DDL の再作成と PostgreSQL 18 `PG_UNICODE_FAST` を含む、Dialectローカルの [スキーマオブジェクトメタデータ拡張](postgresql-schema-objects.md) を通じて完全な照合定義を保持します。ポータブル共有モデルと専用の HTML オブジェクト ページは延期されたままです。

## 制約のライフサイクル状態 {#constraint-lifecycle-state}

[制約ライフサイクルの仕様](constraint-lifecycle-state-spec.md) は、共通の強制・検証状態、
XML、ALTER の状態遷移、診断、文書出力を定義します。継承の抑止は、親から制約を
継承したという由来情報とは分けて扱います。

## コピー元を破壊しない読み取りでのツリー単位の値検証 {#tree-level-value-verification-for-non-destructive-reads}

`JdbcTreeDataValueVerifier`（および `JdbcTreeDataCopySession.createValueVerifier`）は、`checkpoint` による再開や変更のないコピー元スナップショットなど、コピー元を破壊しない読み取りでのコピー後の値検証に対応します。

## PostgreSQL の対象外の管理ツール {#postgresql-out-of-scope-administration-tools}

コアの Dialect は PostgreSQL 18 まで対応します（[PostgreSQL スキーマオブジェクト](postgresql-schema-objects.md)を参照）。`pg_dump`、`pg_upgrade`、`vacuumdb`、`pg_createsubscriber`、`pg_recvlogical` などのコマンドラインアプリケーション、`psql` コマンド、OAuth・TLS・非同期 I/O のサーバー設定は、将来専用の PostgreSQL 管理コマンドモジュールを導入しない限り、コア Dialect の範囲外です。

## Oracle の実装済みの範囲 {#oracle-implemented-baseline}

`Oracle23ai` と `Oracle26ai`（製品バージョン `23.26.x` 以降）は、ネイティブ JSON・Boolean・Vector 型、AI Vector Search の SQL と索引、SQL マクロ、スケーラブル／セッションシーケンス、単一列と通常の複数列のデータユースケースドメイン、スキーマ注釈、JSON リレーショナル二面性ビュー（26ai の論理レプリケーションを含む）に対応します。また、高度なドメイン、マテリアライズドビュー、IOT、ドメイン索引について、一括取得した `DBMS_METADATA` 定義を代替表現として保持します。

## あまりカバーされていないデータベースDialect {#less-covered-database-dialects}

H2、SAP HANA、Cloud Spanner、VerticaのDialectは、最新のスカラー型と、主要なメタデータ・DDLの経路に対応しています（[Dialect強化の継続](dialect-enhancement-continuation.md)を参照）。残作業には共有モデリングやデータベース横断の設計が必要であり、[ロードマップ](roadmap.md#less-covered-database-dialects)で管理します。提案中の[共有設計](less-covered-dialects-shared-design.md)に、項目ごとの実装済みの範囲、残作業、進める順序を記録しています。

## Vertica のプロジェクション {#vertica-projections}

物理プロジェクションは、共有の `Projection` モデル（[物理プロジェクション](../schema/projections.md)を参照）と、VerticaのメタデータリーダーおよびDDLファクトリー（`VerticaProjectionReader`、`VerticaAlterProjectionFactory`、`VerticaDropProjectionFactory`）で対応しています。残課題は[ロードマップ](roadmap.md#vertica)で管理します。

## COBOL の実装済みの範囲 {#cobol-implemented-baseline}

`cobolSchemaImport` と `extractCobolCsv` は、固定長・可変長（RDW、BDW）レコード、JDK 文字セットによる IBM コードセット、Fujitsu JEF などのテーブル駆動コードセット、ヘッダー／明細レコード（ファイル順と `parentLinks` によるキー連携の両方）、トレーラーチェック（OCCURS 内の項目の合計や添字付き制御レコードの OCCURS 項目の読み取りを含む）、`NUMBERED_COLUMNS` 契約（OCCURS の第1正規形への正規化）に対応します。残課題は[ロードマップ](roadmap.md#cobol-host-data-set-extraction-follow-ups)で管理します。
