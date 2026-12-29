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

## ルーチンメタデータの棚卸 {#routine-metadata-inventory}

名前付き型参照の作業とは別に、2026-12-29 に記録しました。

- PostgreSQL の関数・関数ファミリー・ルーチン権限の reader は、戻り値と引数の全型について、読み取り呼び出し単位で遅延取得する型カタログのスナップショットを一つ使います。
  選択したルーチンの所有スキーマに限らず、スキーマをまたぐ型を取得します。空の結果では取得せず、読み取り後にキャッシュを残しません。EDB SPL の定義だけを扱う経路も、引き続き型クエリを必要としません。
- 公開の OID 一括検索は一回のクエリで取得し、JDBC の前に符号なし OID を検証します。要求順序・重複を保持し、独立した引数を返します。
  カタログ取得の失敗と型の欠落は、明示的なエラーになります。
- openGauss B のネイティブ型名の正規化と照合は、引用符内の大文字小文字・エスケープされたバッククォート・内部空白を保持します。
  追加した回帰テストは修正前には型名が大文字化されて失敗し、修正後に通過しました。
- 最初の単体検証時点では、openGauss B の複合型一覧取得の障害は未解決でした。既存の結合テストは属性だけを読んでいたためです。
  後続の Docker 検証で障害を再現し、以下に修正を記録しています。

実装根拠は、[型検索](../../sqlapp-core-postgres/src/main/java/dev/sqlapp/data/db/dialect/postgres/metadata/PostgresTypeLookup.java)、
[問い合わせ回数のテスト](../../sqlapp-core-postgres/src/test/java/dev/sqlapp/data/db/dialect/postgres/metadata/PostgresRoutineQueryCountTest.java)、
[openGauss の解析テスト](../../sqlapp-core-opengauss/src/test/java/dev/sqlapp/data/db/dialect/opengauss/metadata/OpenGaussMetadataParsingTest.java)、
[既存の B モード結合テストの境界](../../sqlapp-core-dialect-test/src/dockerTest/java/dev/sqlapp/data/db/dialect/test/opengauss/OpenGaussNamedTypeColumnTest.java)です。
protected の reader フックのシグネチャ変更は[アップグレード](../upgrading.md#postgresql-derived-routine-reader-extensions)に記録しています。

Java 25 とリポジトリ内のキャッシュを使う Wrapper で検証しました。

```powershell
.\gradlew.bat --gradle-user-home .gradle-user-home :sqlapp-core-postgres:test --tests '*PostgresRoutineQueryCountTest' --tests '*PostgresRoutineTypeIdentityTest' --offline --console=plain
.\gradlew.bat --gradle-user-home .gradle-user-home :sqlapp-core-opengauss:test --tests '*OpenGaussMetadataParsingTest' --offline --console=plain
.\gradlew.bat --gradle-user-home .gradle-user-home :sqlapp-core-postgres:test :sqlapp-core-opengauss:test --offline --console=plain
.\gradlew.bat --gradle-user-home .gradle-user-home :sqlapp-core-edb-oracle:test :sqlapp-core-cockroach:test :sqlapp-core-yugabyte:test :sqlapp-core-aurora-postgres:test :sqlapp-core-alloydb:test --offline --console=plain
```

上記の最終コマンドはすべて成功しました。サーバーを必要とする PostgreSQL と Yugabyte のテストは、既存の実行条件によりスキップされました。
最初のオフライン実行では plugin-publish のアーティファクトが不足していましたが、オンラインで依存解決した後はオフラインで成功しました。
テスト fixture の初期設定とコンパイルの失敗は最終実行までに修正しています。この最初の単体検証段階では外部 DB やコンテナにはアクセスしていません。リポジトリ全体のビルドは実行していません。

### Docker による追加検証 {#docker-follow-up}

その後、メンテナーから Docker の検証を許可されました。対象は Windows の名前付きパイプ経由で接続するローカルの Rancher Desktop エンジンです。
既存の DB や本番サービスは使用していません。コンテナは使い捨てで、再利用を無効にしています。

- PostgreSQL 14 と 18.4: PostgresRoutineMetadataDockerTest は、スキーマをまたぐ引用付き enum 型名、配列引数、既定値、TABLE 戻り値を持つ 26 個のルーチンを読み取ります。
  ルーチン権限も読み取り、それぞれの reader で選択対象全体に対する型カタログの問い合わせが一回であることを確認します。
- openGauss 6.0.0 と 7.0.0-RC3: OpenGaussRoutineMetadataDockerTest は、PG/B の各モードで 25 個のルーチンを型問い合わせ一回で読み取ります。
  B モードの複合型は enum・domain・配列の属性を含み、識別子内の連続空白も含めて一覧取得・XML 保存・DDL 再作成を確認します。
- 元の複合型の障害は 7.0.0-RC3 で再現しました。B の一覧取得では dolphin に完全な定義を生成させず、既存の属性一括 reader が照合情報を保持して SQL ファクトリーが型を再作成します。
  PG モードの一覧取得クエリの選択は変えていません。
- XML のテストで、Dialect 設定前にバッククォート付き型名の空白が失われる別の問題も見つかりました。
  SchemaUtils は、通常のスカラー型別名や enum リテラルの扱いを変えず、外側の配列を含む名前を保持するようになりました。
- OID 一括検索のクエリは、空でないリストを必須とする契約を維持します。空の OID 選択を無条件クエリとせず、専用のルーチンカタログ SQL で意図した全体スナップショットを取得します。

追加の根拠は、[PostgreSQL の Docker テスト](../../sqlapp-core-dialect-test/src/dockerTest/java/dev/sqlapp/data/db/dialect/test/postgres/PostgresRoutineMetadataDockerTest.java)、
[openGauss の Docker テスト](../../sqlapp-core-dialect-test/src/dockerTest/java/dev/sqlapp/data/db/dialect/test/opengauss/OpenGaussRoutineMetadataDockerTest.java)、
[B モードの一覧クエリ](../../sqlapp-core-opengauss/src/main/resources/dev/sqlapp/data/db/dialect/opengauss/metadata/typesB.sql)です。
使用したイメージは postgres:14、postgres:18.4、opengauss/opengauss-server:7.0.0-RC3.B025、enmotech/opengauss:6.0.0 です。

最初の広域 PostgreSQL テストでは、古い fixture の期待値が見つかりました。未使用シーケンスにはカタログ問い合わせと一括状態取得の二回が必要で、引用していない大文字混在のマテリアライズドビュー名は小文字に変わります。
fixture は正しい識別子を照合し、状態取得の一回のクエリに全対象シーケンスが含まれることを検証するようにしています。
古いテスト class は dialect-test モジュールの clean タスクで除去しました。core 全体のテストで前述の OID リソース契約の不整合も検出し、契約テストを弱めずに修正しています。

最終結果は、PostgreSQL 14/18.4 と openGauss 7.0 の選択範囲で 13 テスト成功、ホスト依存の NUMA テストが一件スキップです。
最後の openGauss 6.0 の実行は三件すべて成功しました。通常のモジュールレポートは、core 3,117 件（一件スキップ）、MySQL 508 件（八件スキップ）、MariaDB 146 件（八件スキップ）、PostgreSQL 771 件（28 件スキップ）、openGauss 58 件、EDB Oracle 47 件で、いずれも失敗ゼロです。
通常のサーバー依存テストの実行条件は維持しており、すべての任意 DB スイートを実行したという意味ではありません。

最終の一括コマンドと、成功した再実行は次のとおりです。

```powershell
.\gradlew.bat --gradle-user-home .gradle-user-home :sqlapp-core:test :sqlapp-core-postgres:test :sqlapp-core-opengauss:test :sqlapp-core-edb-oracle:test :sqlapp-core-dialect-test:dockerTest --tests '*postgres.PostgresRoutineMetadataDockerTest' --tests '*postgres.PostgresMetadataReaderTest' --tests '*postgres.Postgres140MetadataReaderTest' --tests '*opengauss.OpenGaussRoutineMetadataDockerTest' --continue --offline --console=plain
.\gradlew.bat --gradle-user-home .gradle-user-home :sqlapp-core-postgres:test :sqlapp-core-dialect-test:dockerTest --tests '*opengauss.OpenGaussRoutineMetadataDockerTest' -PopenGaussTestImage=enmotech/opengauss:6.0.0 --offline --console=plain
```

一括コマンドの Docker タスクは成功しましたが、PostgreSQL モジュールの worker で一時的に EqualsUtils のロードに失敗しました。
JAR にクラスが存在することを確認し、この障害に対するコード変更をせず再実行したところ、モジュールと Docker タスクの両方が成功しています。
リポジトリ全体のビルドと実 EDB サーバーのテストは実行していません。検証後、テスト用コンテナが停止していることを確認しました。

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
