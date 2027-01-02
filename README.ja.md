![sqlapp](design/logo/sqlapp-logo-dark.png)

# sqlapp

**どんなデータベースも深く文書化し、リレーションを考慮した大量テストデータを生成し、検証付きでデータを移行する——すべてをひとつのSchemaモデルで。**

sqlappはデータベースを一度だけ読み取って共通のSchemaモデルにし、RDB固有オブジェクトまで網羅したHTML・ExcelドキュメントとER図、リレーション整合性のある大量テストデータ生成、検証付きデータ移行、差分SQL、適用前のスキーマ変更チェック、稼働中DBの診断・運用メンテナンスまで同じモデルで実行します。
33のDialectに対応し、`dev.sqlapp.db` Gradle Plugin、Javaライブラリ（SchemaベースのJavaエンティティ生成や実験的な`sqlapp-jdbc` SQLクライアントを含む）、[sqlapp Desktop](sqlapp-swing/README.md)から使えます。

[English](README.md) · [公式ドキュメント（日本語）](https://sqlapp.dev/ja/) ·
[Live Demo](https://sqlapp.dev/ja/demos.html) · [sqlappを選ぶ理由](docs/getting-started/why-sqlapp.md) · [対応DB・検証の根拠](docs/compatibility.md)

## sqlappを選ぶ理由

- **RDB固有オブジェクトまで押さえたHTMLドキュメントとクリック可能なER図。** テーブルと外部キーだけでなく、パーティション、継承、表領域、シーケンス、ビュー、マテリアライズドビュー、トリガー、Dialect固有の`CREATE` DDLまでオフラインHTMLに収録。ER図のテーブル見出しをクリックして定義詳細へ直接移動でき、論理名切替や観点（viewpoint）、Mermaid `.mmd` 出力にも対応します。
- **リレーションを考慮した大量テストデータ生成。** DBメタデータからExcelのルール用テンプレートを自動生成し、SQL・ファイルルックアップで親子・参照整合性を保ちながら、JDBCバッチやネイティブバルク挿入（`COPY`、`LOAD DATA`、SQL Server bulk copy）で数百万件規模のデータ投入を設計できます。
- **データを移し、結果を証明する。** 関連するテーブルを依存順に転送し、行数と順序付きの行ハッシュで移行元と移行先を比較。件数が同じでも値の変化を検出します。レガシーなスキーマの段階的刷新には **Schema Modernization with Staged Migration**（作業用DBへLoad → TransformのSQLモデルで構築・テスト → 移行先へPublish）が使えます。
- **ひとつのモデルで33製品を扱い、Gradle・Java・GUIから使える。** 主要なOSS・商用・クラウドDBに加え、HiRDB、Dr.Sum、Db2 for i、Db2 for z/OS、Microsoft Accessのように対応ツールの少ない製品もカバーします。ER図を編集できるSchema DesignerやYAML不要の転送・比較を備えた[sqlapp Desktop](sqlapp-swing/README.md)（Java同梱のポータブル版あり）、Schema XMLからの[Javaエンティティ生成](docs/gradle-plugin/java-entities.md)、2-way SQL・Schema連携UPSERT・親子ツリー書き込みに対応する[`sqlapp-jdbc`](docs/data/sqlapp-jdbc.md)（実験的、Spring Boot starterあり）も備えています。
- **スキーマ変更の危険や稼働中DBの課題を早く見つける。** 差分SQLの生成やSQL履歴からのベースライン再構築（Migration replay）に加え、DDLリスク診断がデータ消失や既存行で失敗しうる変更を報告。使い捨てDBでのリハーサル、ドリフト検知、PR向けSARIF出力、さらに読み取り専用のヘルスチェック・インデックス利用状況・スロークエリレポートまでビルドの中で完結します。

SchemaSpy、tbls、Flyway、Liquibase、dbt、MyBatis、ETLツールとの比較と、sqlappが向かない用途は[sqlappを選ぶ理由](docs/getting-started/why-sqlapp.md)にまとめています。

## できること

| 目的 | 得られるもの・ガイド |
|---|---|
| DB構造を深く理解・共有する | Schema XML、パーティション・表領域・DDLを含むオフラインHTML・Excel仕様書、クリック可能なSVG ER図、観点、Mermaid出力。[ガイド](docs/schema/html-documentation.md) |
| リレーション整合性のある大量テストデータを生成する | DBメタデータからのExcelルールテンプレート、FK対応ルックアップ、JDBCバッチ・ネイティブバルク投入。[ガイド](docs/data/test-data-generation.md) |
| 関連するデータを検証付きで移行する | 依存順の転送、明示設定による再開、行数・行ハッシュ検証、修復計画。[ガイド](docs/migration/README.md) |
| レガシーなスキーマを段階的にモダナイズする | Staged Migration：作業用DBでTransformのSQLモデルにより新スキーマを構築・テストしてから移行先へ公開。[ガイド](docs/gradle-plugin/migration-models.md#staged-migration) |
| GUIでプロジェクトのスキーマを設計・変更する | Gradleプロジェクトを開いてER図の編集、baselineとの比較、移行計画の確認。YAML不要のJDBC・CSV/TSV/JSONL・Access転送にも対応（Java同梱パッケージあり）。[sqlapp Desktop](sqlapp-swing/README.md) |
| Javaエンティティ生成や2-way SQL・ツリー書き込みを使う | Schema XMLからの保護領域付きJavaエンティティ生成、実験的な実行可能2-way SQL・`count()`/`stream()`・ネイティブUPSERT・親子ツリーセッション・Spring Boot starter。[Javaエンティティ](docs/gradle-plugin/java-entities.md) · [sqlapp-jdbc](docs/data/sqlapp-jdbc.md) |
| スキーマ変更を確認・管理する | 差分SQL、Migration replay、バージョン管理されたSQL移行、DDLリスク診断、使い捨てDBリハーサル、ドリフト検知、CI向けSARIF。[DDLリスク診断](docs/gradle-plugin/ddl-risk-diagnostics.md) · [バージョン管理移行](docs/gradle-plugin/versioned-migrations.md) |
| 稼働中DBを診断・定期メンテナンスする | 読み取り専用のヘルスチェック・重複/未使用インデックス・スロークエリレポート、パーティション・古い行の削除（row purge）・インデックス保守の計画と実行。[ヘルスチェック](docs/gradle-plugin/database-health.md) · [パーティション](docs/gradle-plugin/partition-maintenance.md) · [行削除](docs/gradle-plugin/row-purge.md) |
| GradleでDB操作を自動化する | コマンドを実行する各種タスク。[タスクリファレンス](docs/gradle-plugin/task-reference.md) |

Dialectの実装と、特定バージョンでの実機検証は異なります。[Compatibility Matrix](docs/compatibility.md)で制約と検証状況を確認してください。

## 出力プレビュー

以下は架空データとHSQLDBによるデモの出力例です（実際のHTML・SVG ER図・JSONレポートは[Live Demo](https://sqlapp.dev/ja/demos.html)で閲覧できます）。

**構造の可視化（Mermaid出力例）。** HTML版ではクリック可能なSVG ER図からテーブル定義・DDLページへ直接移動できます。

```mermaid
erDiagram
    t0["Sales demo.PUBLIC.CUSTOMER"]
    t0 {
        BIGINT CUSTOMER_ID PK "NOT NULL"
        VARCHAR CUSTOMER_NAME "NOT NULL"
    }
    t1["Sales demo.PUBLIC.CUSTOMER_ORDER"]
    t1 {
        BIGINT ORDER_ID PK "NOT NULL"
        BIGINT CUSTOMER_ID FK "NOT NULL"
        DATE ORDER_DATE "NOT NULL"
    }
    t0 ||..o{ t1 : "FK_ORDER_CUSTOMER"
```

**変更差分の確認（生成された差分SQL例・実行はしません）。**

```sql
-- Generated HSQL change SQL for review; not executed.
ALTER TABLE PUBLIC.CUSTOMER ADD COLUMN EMAIL VARCHAR(254);
```

**移行データの検証（行数が同じでも値の変化を行ハッシュで検出）。**

```text
Initial migration: MATCH; 2 tables; 5 source rows; 5 target rows
After changing CUSTOMER name: MISMATCH; 1 table; 5 source rows; 5 target rows
Detection uses ordered row hashes as well as counts. No repair was executed.
```

## 自分のプロジェクトで2タスクから試す（Gradle Plugin）

PostgreSQLのメタデータをエクスポートし（`dumpRows = false`）、オフラインHTMLリファレンスとクリック可能なER図を生成する最小設定です。
リリースは[Plugin Portal](https://plugins.gradle.org/plugin/dev.sqlapp.db)で確認し、`<sqlapp-version>`と`<jdbc-driver-version>`を実際に利用できるバージョンへ置き換えてください（このドキュメントは現在のソース`0.96.0`に合わせています）。

```groovy
plugins {
    id 'java'
    id 'dev.sqlapp.db' version '<sqlapp-version>'
}

repositories {
    mavenCentral()
}

dependencies {
    runtimeOnly 'dev.sqlapp:sqlapp-core-postgres:<sqlapp-version>'
    runtimeOnly 'org.postgresql:postgresql:<jdbc-driver-version>'
}

tasks.named('exportSchemaXml') {
    dataSource {
        jdbcUrl = providers.environmentVariable('SQLAPP_JDBC_URL')
        username = providers.environmentVariable('SQLAPP_DB_USER')
        password = providers.environmentVariable('SQLAPP_DB_PASSWORD')
    }
    includeSchemas.add('public')
    target = 'catalog'
    dumpRows = false
    outputDirectory = layout.buildDirectory.dir('schema')
    outputFileName = 'Catalog.xml'
}

tasks.named('generateHtmlDocs') {
    dependsOn(tasks.named('exportSchemaXml'))
    targetFile = layout.buildDirectory.file('schema/Catalog.xml')
    outputDirectory = layout.buildDirectory.dir('docs/database')
}
```

実行すると `build/docs/database/index.html` と `relationships.html`（クリック可能なER図）が生成されます。

```shell
./gradlew generateHtmlDocs
```

Windows PowerShellでは `.\gradlew.bat generateHtmlDocs` を使用します。DialectとJDBCドライバーは役割が異なり、JDBCワークフローでは両方が必要です。接続情報には環境変数などを使い、設定の詳細は[Gradle入門](docs/gradle-plugin/getting-started.md)を参照してください。

## 外部DBなしで試す

このリポジトリでJava 25とGradle Wrapperを使用します。

```shell
./gradlew --init-script docs/examples/offline-html/demo.init.gradle demoSqlapp
```

Windows PowerShellでは次のコマンドです。

```powershell
.\gradlew.bat --init-script docs/examples/offline-html/demo.init.gradle demoSqlapp
```

`build/docs/demo/index.html`を開くと、顧客・注文のHTML、クリック可能なER図、変更前後のスキーマ、差分SQL、移行検証結果を確認できます。
架空データ5行を独立したHSQLDB間で転送し、移行先の値だけを変更して不一致検出も確認します。
生成した差分SQLと修復は実行しません。[デモツアー](docs/getting-started/demo-tour.md)に詳細があります。

## ドキュメント・配布・開発

- [ドキュメント一覧](docs/README.md)：用途別のガイド。
- [AIコーディングエージェントで使う](docs/getting-started/ai-agents.md)：Claude CodeやCodexなどにスキルを入れる。
- [Java API](docs/getting-started/java-api.md)：Schema、XML、SQL生成。
- [sqlapp-jdbc（実験的）](docs/data/sqlapp-jdbc.md)：2-way SQL、Schema連携UPSERT、親子ツリー操作。
- [成果物と依存関係](docs/artifacts.md)：`dev.sqlapp:sqlapp-bom`、ライブラリの選択、配布形式。
- [sqlapp Desktop](sqlapp-swing/README.md)：Schema Designer・GUI転送機能とWindows・macOS・Linux向けJava同梱配布物の作成手順。
- [開発・テスト](docs/development/build-and-test.md)：Java 25とリポジトリのWrapperで`./gradlew build`を実行します。
- [サイトのメンテナンス](site/README.md)：Node.js、翻訳、デモ、Pages公開。
- [CONTRIBUTING](CONTRIBUTING.md)：貢献と検証のルール。

ライセンスは[GNU LGPL version 3以降](LICENSE.md)です。Copyright © 2007–2026 Tatsuo Satoh.
