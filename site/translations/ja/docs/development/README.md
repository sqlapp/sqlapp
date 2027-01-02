# 開発と検証 {#development-and-verification}

AIを使う場合は、[読む順番と実装・テスト対応表](ai-guide.md)から必要な情報を選んでください。

[ドキュメント一覧](../README.md)

| 目標 | ガイド |
|---|---|
| モジュールと依存関係の方向を理解する | [アーキテクチャ](architecture.md) |
| 合意済みの決定と1.0までの互換性方針を確認する | [設計方針](design-principles.md) |
| Java 25を準備し、対象を絞ってチェックを実行する | [ビルドとテスト](build-and-test.md) |
| ドキュメントのリンクとナビゲーションをオフラインで確認する | [ドキュメントのチェック](build-and-test.md#documentation-checks) |
| 生成された製品プレビューを更新する | [デモのプレビュー](build-and-test.md#refresh-readme-demo-previews) |
| コピーされたHTMLとSVGのナビゲーションを確認する | [生成済みの例のチェック](build-and-test.md#check-the-saved-gradle-html-example) |
| 計画中の作業を確認する | [ロードマップ](roadmap.md) |
| ロードマップの完了範囲と過去の判断を確認する | [ロードマップ履歴](roadmap-history.md) |
| 制約状態の共通化と移行を確認する | [制約ライフサイクル](constraint-lifecycle-state-spec.md) |
| SQLファーストな永続化の再利用と、実装済みの実験的APIを確認する | [sqlapp-jdbc仕様](sqlapp-jdbc-spec.md) |
| EntityのJSON自動変換、Map対応、未知プロパティ制御を確認する | [Entity JSONプロパティマッピング](sqlapp-jdbc-json-mapping-spec.md) |
| SchemaからJava実行時Entityを生成する提案を確認する | [Entity生成仕様](sqlapp-jdbc-entity-generation-spec.md) |
| Schema XMLをER図で編集する機能の提案を確認する | [Schema designer仕様](schema-designer-spec.md) |
| 表の改名宣言の作業を続ける | [表の改名宣言](table-renames-spec.md) |
| sqlapp DesktopのGradleプロジェクト支援の計画を確認する | [デスクトップのプロジェクト支援](desktop-project-support-spec.md) |
| Windows、macOS、Linux向けデスクトップ配布の提案を確認する | [デスクトップ配布](desktop-distribution-spec.md) |
| sqlapp-jdbcによるCSV・TSVファイル取り込みの設計を確認する | [sqlapp-jdbcのファイル取り込み](sqlapp-jdbc-file-import.md) |
| テストデータの投入と期待データとの比較の提案を確認する（段階1から3を実装済み） | [sqlapp-dbtestの仕様](sqlapp-dbtest-spec.md) |
| 後続強化の優先順位、Schemaチェック、Export契約を確認する | [sqlapp-jdbcの後続強化](sqlapp-jdbc-enhancements.md) |
| Beanの構造宣言、監査アノテーション、CREATE/ALTER連携を確認する | [Bean宣言と監査値](sqlapp-jdbc-bean-declarations.md) |
| `merge()` からの生成値返却のDialect対応と設計を確認する | [`merge()` からの生成値の返却](sqlapp-jdbc-merge-generated-values.md) |
| 移行のUXとマッピングの優先順位を確認する | [データ移行計画](data-migration-plan.md) |
| SELECTで定義するモデルの設計と後続作業を確認する | [移行モデルの設計](migration-models-design.md) |
| sqlapp Transformの要件と段階的な提供範囲を確認する | [sqlapp Transform仕様](sqlapp-transform-spec.md) |
| 各Dialectの実装済み・未実装・対応不可の機能を確認する | [Dialect機能一覧](dialect-feature-matrix.md) |
| `MigrationModelExecutorProvider` の対応状況と次の強化対象を確認する | [TransformのDialect対応状況](transform-dialect-status.md) |
| Dialectの実装と検証を続ける | [Dialect強化の継続](dialect-enhancement-continuation.md) |
| H2、SAP HANA、Cloud Spanner、Verticaの共有設計の提案を確認する | [対応の少ないDialectの共有設計](less-covered-dialects-shared-design.md) |
| 名前付きType/Domainの識別、名前変更、DDL依存関係の承認済み仕様を確認する（A/B、未実装） | [名前付き型参照の仕様](named-type-references-spec.md) |
| データ型の解決、範囲、実DBでの再作成を検証する | [Dialectのデータ型](dialect-data-types.md) |
| タイムゾーン値の扱いとZonedDateTimeのメモを確認する | [タイムゾーンの値](time-zone-values.md) |
| 分析用DBの制約・入れ子型・ストレージのメタデータを理解する | [分析用Schemaメタデータ](analytical-schema.md) |
| PostgreSQL固有のスキーマオブジェクトを読み取り、再作成する | [PostgreSQLのスキーマオブジェクト](postgresql-schema-objects.md) |
| Firebirdのメタデータ、バージョン境界、DDLの再作成を確認する | [Firebird Dialectの対応範囲](../../sqlapp-core-firebird/docs/dialect-parity.md) |
| MySQLのメタデータ、DDL/DMLの対応範囲、残る差を比べる | [MySQL Dialectの比較](../../sqlapp-core-mysql/docs/dialect-parity.md) |
| MySQL/MariaDBのネイティブDDLを保存し、保存したコンテキストで再作成する | [MySQLのネイティブ再作成](../../sqlapp-core-mysql/docs/native-recreation.md) |
| Oracleのメタデータ、DDLの対応範囲、残る制限を確認する | [Oracle Dialectの対応範囲](../../sqlapp-core-oracle/docs/dialect-parity.md) |
| SQLiteのスキーマオブジェクトを読み取り、再作成する | [SQLiteのスキーマオブジェクト](../../sqlapp-core-sqlite/docs/schema-objects.md) |
| H2のメタデータ、DDL/DML、実DBでの実行の対応範囲を確認する | [H2 Dialectの対応範囲](../../sqlapp-core-h2/docs/dialect-parity.md) |
| HSQLDBのメタデータとDDLの再作成を確認する | [HSQLDB Dialectの対応範囲](../../sqlapp-core-hsql/docs/dialect-parity.md) |
| Oracleの評価を移行元データベースで検証する | [Oracle評価の検証](../../sqlapp-core-oracle/docs/assessment-verification.md) |
| JDBCツリーの実DBテストを確認または再実行する | [JDBCツリーの検証](jdbc-tree-data-real-db-verification.md) |
| 未完了の移行・レビュー項目を追跡する | [移行TODO](TODO.md) |
| 切り離したパーティションの退避と削除を確認する | [パーティションの引退](partition-retirement.md) |
| デフォルトパーティションからの行の移動を確認する | [デフォルトパーティションの行](partition-default-rows.md) |
| SQL Serverでのパーティションの保守を確認する | [SQL Serverでのパーティションの保守](partition-sqlserver.md) |
| ClickHouseとVerticaの自動生成パーティションの保持を確認する | [自動生成パーティションの保持](partition-auto-retention.md) |
| パーティション化していない表の、分割した行パージを確認する | [行パージの保守](row-purge-maintenance.md) |
| パーティション、行パージ、索引、統計の統合メンテナンスを確認する | [データベースのメンテナンス](maintenance.md) |
| 稼働中のデータベースに対する読み取りのみの予防的な検査を確認する | [データベースの健全性検査](database-health-check-design.md) |
| 重複、冗長、未使用の索引のレポートを確認する | [索引の利用状況レポート](index-usage-report-design.md) |
| 遅いクエリのレポートとベースラインとの比較を確認する | [遅いクエリのレポート](slow-query-report.md) |
| SQLスプリッターの引用符とセッションの方針を確認する | [SQLスプリッターのレビュー](sql-splitter-review.md) |
| 2-way SQL の構文とパーサーの規則、およびその理由を確認する | [Two-way SQL before 1.0（英語の仕様）](../../../../../docs/development/two-way-sql-v1-spec.md) |
| 共有ユーティリティの変更と変換のルールを確認する | [共有ユーティリティの動作](utilities.md) |
| 横断的な設定機構と不変デフォルトの仕様を確認する | [横断的な設定と不変デフォルト](cross-cutting-configuration-spec.md) |
| デフォルト値の移行の提案を確認する | [デフォルト値の移行](default-value-migration.md) |
| Accessの複合列の設計と未完了の検証を確認する | [Accessの複合列](access-complex-columns.md) |
| Db2 LUWのメタデータとDDLの再作成を確認する | [Db2 Dialectの対応範囲](../../sqlapp-core-db2/docs/dialect-parity.md) |

リポジトリの[貢献ルール](../../CONTRIBUTING.md)に従ってください。データベースのバージョン境界と実DBでの検証結果は、[互換性一覧](../compatibility.md)を参照してください。実際のデータベースを使うテストには、明示的に許可された接続先と認証情報が必要です。
