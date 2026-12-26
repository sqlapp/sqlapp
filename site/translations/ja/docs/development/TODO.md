# 移行 TODO {#migration-todo}

更新日: 2026-12-26。

## 1.0前の非互換変更(sqlapp-core) {#incompatible-changes-before-10-sqlapp-core}

1.0以降は難しくなる非互換変更(形式、保存される成果物、公開API、依存関係)を探すため、
2026-12-24に`sqlapp-core`をレビューしました。テスト名がないものはコードを読んだ結果です。

完了(2026-12-24):

- [x] Schema XMLの形式バージョン: ルート要素に`formatVersion="1"`が付きます(`SchemaXmlFormat`)。
  属性のないファイルはバージョン1として読み、それ以外の値はエラーです。Schema以外の出力では
  `StaxWriter.setWriteFormatVersion(false)`で無効にできます(`SchemaXmlFormatTest`)。
- [x] 権限の属性名`hierachy`とそのAPI(`HierachyProperty`、`isHierachy`、`SchemaProperties.HIERACHY`)を、
  coreと全Dialectで`hierarchy`に改名しました。
- [x] バージョン追加の途中で見つけた不具合: `setSequenceSchemaName`が`Sequence`全体を置き換え、
  XMLの属性順によってはidentityの開始値と増分が失われていました。シーケンスを複製するようにし、
  属性は文書の順に適用します(`ColumnTest`)。
- [x] `FingerprintBuilder.addLegacy`を削除しました。移行計画(形式10)、実行レポート(形式4)、環境スナップショット(形式2)は
  型付きエンコーディングを使い、それより前の形式を拒否します(`MigrationFingerprintGoldenTest`)。
  データベース接続のフィンガープリントと`runMigrationPipeline`のパイプラインのフィンガープリントも同じエンコーディングを使い、
  バイト列だけのハッシュは`FingerprintBuilder.sha256`を呼びます。そのままにしたもの: SCD2構成のフィンガープリント
  (すでに長さの前置きと`null`の印があります)、ジョブ修復計画のフィンガープリント(sqlapp-coreで計算する値と一致させる必要があります)、
  16進だけの`sha256sum`マニフェスト、名前にだけ使うハッシュ。
- [x] 9つの日時Schemaプロパティ(`CreatedAt`、`LastAlteredAt`、`LockedAt`、`ExpiredAt`、`ExecuteAt`、`LastExecuted`、
  `Starts`、`Ends`、`PurgeStart`)を`LocalDateTime`にし、`Date`のオーバーロードを削除しました。
  リーダーはJVMの既定のタイムゾーンで`DateUtils.toLocalDateTime`により変換します。
- [x] コンパイルされていなかった`module-info.java`を削除しました。共通のビルド規約により、すべてのjarは成果物名から
  名付けた自動モジュールです(`sqlapp-core-db2`は`dev.sqlapp.core.db2`)。サービスは`META-INF/services`だけで登録します
  (誤った`Virtica`という名前は`module-info.java`にしかありませんでした)。
- [x] 可変の`Interval`ファサード、そのサブクラス14個、`LegacyIntervalSupport`と従来の間隔コンバーターを削除しました。
  すべての`INTERVAL*` DataTypeは`TemporalAmount`になった`IntervalValue`を使います。間隔列は正規テキスト、
  修飾子付きSQLリテラル、標準修飾子のペイロードを読み、正規テキストを書きます(`IntervalValueColumnTest`)。
- [x] Schemaモデルは`Serializable`ではなくなりました(`DbCommonObject`、名前付きオブジェクトとスキーマオブジェクトの基底、
  差分、`DbInfo`、`TypeStructure`。`SchemaModelSerializationTest`)。`BinaryUtils.toObject`/`toBinary(Object)`、
  `FileUtils.readObject`/`writeObject`、`CommonUtils.copy`を削除し、バイナリコンバーターは未知のオブジェクトを
  Javaシリアライズしなくなりました。不要になったモデルクラスの`serialVersionUID`フィールドの削除は残っています。

対応しないと決めたもの(2026-12-24):

- Schema XMLの未知の属性をエラーにすること。Schema XMLはsqlappが書き出すもので手で編集する想定はないため、
  リーダーは引き続き無視します。

形式と保存されるデータ:

- [x] Schema XMLで資格情報を既定で読み書きしない: `User.password`(MySQL、Oracle、PostgreSQLのリーダーが読むハッシュ)と
  H2テーブルリンクの平文パスワード。`equals`と`toString`からも外します。
  2026-12-25に完了: リーダーはこれらを取得しません。ユーザーとリンクの`password`と`passwordEncrypted`は
  `StaxWriter.setWriteCredentials(true)`のときだけ書き出し、`XmlReaderOptions.setIncludeCredentials(true)`がなければ
  これらを含むファイルを拒否します(`SchemaXmlCredentialTest`、`H2TableLinkMetadataTest`)。

公開APIとモジュール境界:

- [x] `dev.sqlapp.jdbc.bulk`(139クラス)を分割した: bulk insertとupsert(20クラス)は残し、一括移行ジョブは
  `dev.sqlapp.jdbc.bulk.migration`、Transformの実行は`dev.sqlapp.jdbc.transform`、SCD2スナップショットは
  `dev.sqlapp.jdbc.snapshot`へ移しました。クラス名は変えていません。
  [アップグレード](../upgrading.md#bulk-migration-transform-and-snapshot-packages)を参照してください。
- [x] 外部ライブラリの型と依存: `dev.sqlapp.util.file`は独自の設定型を持ち、univocity-parsersは`implementation`依存に
  なりました。sqlapp-jdbcとsqlapp-commandもこれらのクラスで読み書きします。univocityの固定長クラスは削除しました。
  coreは`log4j-api`にだけ依存します。`FontUtils`はsqlapp-commandへ移し、`Point.toJava2D()`は削除しました。
  2-way SQLはMVELを使い続けます([設計方針](design-principles.md#libraries-and-dependencies))。
  [アップグレード](../upgrading.md#text-files-logging-and-desktop-apis-in-sqlapp-core)を参照してください。
- [x] `dev.sqlapp.util.file`の裏のunivocity-parsersを置き換える(2026-12-26決定):
  当面は`univocity-parsers:2.9.1`を継続します。`dev.sqlapp.util.file`が独自の設定型の裏に
  `implementation`依存として隠蔽済みのため、1.0後でも公開APIを壊さずに差し替え可能です。
  OSV上の既知脆弱性や推移的依存がなく、[インポートのパーサー設定](sqlapp-jdbc-file-import.md#parser-settings)での
  性能とエッジケースも検証済みです。Jackson CSV 3.3.1はクォート外の単独CR拒否、
  `CsvWriterSettings`の一部設定(`quoteNulls`、`emptyValue`、クォート内改行正規化)、
  およびTSVのバックスラッシュエスケープに対応しないため、将来CVE・JDK非互換・実運用上の不具合が
  生じた場合は、ランダム入力比較で検証した小型の自前CSV/TSVパーサー・ライターへの置き換えを優先します。
- [ ] `Converters.getDefault()`(呼び出し175箇所)を不変にし、カスタマイズしたインスタンスは明示的に渡します。
  静的な`DefaultSqlExecutor.setInstance`も置き換えます。

整理と調査:

- [x] `@Deprecated`メソッド(`StringUtils.snakeToCamelCase`、`camelToSnakeCase`、
  `CachedMvelEvaluator.addPackageImports`、さらに`DialectHolder.oracle23cDialect`、
  `AbstractTask.getClassLoaderInstance`、`SybaseForeignKeyConstraintReader.getSqlSqlNode`)を削除し、
  綴りの誤った識別子を直しました(`unquote`、`getColumnCreateDefinition`、`callChildren`、
  `evalChildren`、`setChildren`、`writeRowsXml`、`loadParentRows`、`nextFirstStartElement`、
  `JavaTimeUtils`、`supportsCascadeRestrict`、引数`withSchema`)。
  [アップグレード](../upgrading.md#renamed-and-removed-java-apis)を参照してください。
- [x] 例外の階層: `SqlappDataConversionException`は`SqlappException`を継承します。
  `CommandException`、`InvalidFileTypeException`、`InvalidValueException`はsqlapp-commandの
  `dev.sqlapp.data.db.command.exceptions`へ移し、未使用の`InvalidFontNameException`は削除しました。
- [x] `CACHE`と`CACHE_SIZE`(シーケンス)、`IDENTITY_CACHE`と`IDENTITY_CACHE_SIZE`(列)を、それぞれ1つのサイズに統合しました。
  `null`はデータベースの既定値(サイズなしのSQL Server `CACHE`も含む)、`0`はキャッシュなし
  (`NOCACHE`、`NO CACHE`、またはPostgreSQL、CockroachDB、H2、DB2、SAP HANA、Verticaの`CACHE 1`)、`n`は`CACHE n`です。
  リーダー、シーケンスと識別列のSQLファクトリ、Schema XMLの属性を同時に変えました。
  [アップグレード](../upgrading.md#sequence-and-identity-cache-size)を参照してください。
- [x] `Dialect`の分割の最初の2段階(2026-12-24): 識別子(引用符、大文字小文字、引用、完全名)を`IdentifierSyntax`へ、
  スクリプト処理(分割、区切り文字の切り替え、スクリプトの出力)を`SqlScriptSyntax`へ移しました。
  各Dialectは`createIdentifierSyntax()`と`createSqlScriptSyntax()`でこれらを作ります。通常は引用符、大文字小文字、
  分割処理をコンストラクタへ渡すだけです。`Dialect`には委譲する`final`の`quote`、`quoteIdentifier`、`unquote`、
  `getObjectFullName`、`createSqlSplitter`が残り、2,017行から1,798行になりました。既定と同じ処理を繰り返していた
  11個の`doQuote`のオーバーライドは削除しました。
  [アップグレード](../upgrading.md#dialect-identifier-and-script-rules)を参照してください。
- [x] `Dialect`の分割、リテラル(2026-12-24): `toStringLiteral`、`toStandardStringLiteral`、
  `checkStringLiteral`、`getSqlValueDefinition`を`LiteralSyntax`へ移し、`createLiteralSyntax()`で作るようにしました。
  7個のDialectは`LiteralSyntax.Backslash.ORDINARY`を渡すだけです。PostgreSQLには名前付きの
  `PostgresLiteralSyntax`があり、`Postgres190`がそれを継承します。`Dialect`には委譲する`final`の
  `toStringLiteral`と`getSqlValueDefinition`が残り、1,734行になりました。
  [アップグレード](../upgrading.md#dialect-literal-rules)を参照してください。
- [x] `Dialect`の分割、機能フラグ(2026-12-24に決定): フラグは`Dialect`に残し、機能用のオブジェクトは作りません。
  Dialectモジュールにある約450個の`supports*`または`requires*`メソッドのうち、`Dialect`が宣言する49個のフラグを
  オーバーライドしているのは316個だけです。残りはDialect固有のもの(例: `SqliteVersions`)か、型ハンドラー、
  ファクトリー、バルクプロバイダーのもので、移す対象になりません。これまでの移動に効果があったのは、状態
  (引用符、大文字小文字、分割処理、バックスラッシュの扱い)を移し、多くのオーバーライドがコンストラクタ引数1つに
  なったからです。フラグには状態がありません。442個の本体のうち384個は`return true`か`return false`で、
  バージョンのサブクラス(`Postgres84`、SQLiteやFirebirdの各バージョン)をたどって変わります。別のオブジェクトにすると
  同じバージョン階層を繰り返すだけで判断は1つも減りません。また42個のフラグは引数を取るかサーバーのバージョンを読みます。
  呼び出し元はこれまでどおり`dialect.supportsX()`を呼びます。
- [x] 未使用の機能フラグ(2026-12-24): テスト以外のコードから読まれていなかった`Dialect`の16個のフラグを、
  19モジュールにある119個のオーバーライドとともに削除しました: `supportsWith`、`supportsWithRecursive`、
  `supportsLimit`、`supportsTop`、`supportsRownum`、`supportsSchema`、`supportsCascadeDelete`、
  `supportsCascadeUpdate`、`supportsCascadeRestrict`、`supportsDefaultValueFunction`、`supportsFunctionOverload`、
  `supportsProcedureOverload`、`supportsIndexNameTableScope`、`supportsColumnSequence`、
  `supportsBatchExecuteResult`、`supportsBatchUpdateCount`。どれもコードにつなぎませんでした。カスケードと
  ページングのフラグは置き換え済みで、CTEの`count()`にも`supportsWith`は不要です。すでに`WITH`で始まるクエリは、
  データベースがそれを受け付けることを示しており、変換ではその`WITH`をカウントの前に残すからです。
  `Sqlite383`は`supportsWith`のためだけにあったため削除し、3.8.3から3.8.7は`Sqlite382`に解決されます。
  `Dialect`は1,619行になりました。[アップグレード](../upgrading.md#unused-dialect-capability-flags)を参照してください。
- [x] `SequenceProperty.setSequenceName`がSchemaと共有している`Sequence`の名前をその場で変えていました
  (`ColumnTest`で再現)。現在は別のシーケンスを参照し、そのオブジェクトが所有するシーケンスだけ名前を変えます。

## その他モジュールの1.0前レビュー {#pre-10-review-of-the-other-modules}

2026-12-26に`sqlapp-command`、`sqlapp-gradle-plugin`、`sqlapp-jdbc`、`sqlapp-elk-svg`と、`sqlapp-core`の
残件を静的にレビューしました。テスト名がないものはコードを読んだ結果です。不具合、設計上の選択、未検証の疑いを
同じ優先度に混ぜないよう、種類ごとに分けています。

確認済み不具合(最優先):

- [x] `AbstractDataSourceCommand.execute`は、`getConnection()`が失敗すると`closeDataSource = false`でも
  DataSourceを閉じていました。現在は選択済みの解放ハンドラーを呼び、そのハンドラーが失敗しても元の接続エラーを
  置き換えません(2026-12-26、`ConnectionAcquisitionFailureTest`)。
- [ ] `AbstractCommand.initializeContext()`は`run()`の開始時に動き、呼び出し側が設定したコンテキスト値を環境変数で、
  さらにJVMシステムプロパティで上書きします。明示した値を優先する必要があります。すべての環境変数がMVELとSQL
  テンプレートから見える点を維持するかどうかは、別に決めます。
- [ ] 同梱のHTMLアセット5ファイルがCRLFでコミットされているため、ハッシュが`SOURCES.sha256`と一致せず、
  `GenerateHtmlDocsCommandTest`が失敗します(2026-12-26に再現)。対象は`NOTICE.txt`、`prism/9000.0.1/LICENSE`と、
  `highlight.js/11.11.1`の`LICENSE`、`highlight.min.js`、`styles/github.min.css`です。LFにすると5つとも一致します。
  `.gitattributes`の`-text`のルールと合わせて、LFのファイルをコミットします。ルールだけではコミット済みの内容は
  変わりません。

設計改善(非互換)、優先度 高:

- [ ] DataSourceの所有権: `closeDataSource`の既定値(現在は`true`で、呼び出し側が渡したプールも閉じる)と、
  DataSourceを閉じない`executeNoTran`を`executeNoTranAndClose`と同じくフラグに従わせるかを決めます。
  `MigrationCommand`は別の実行の内側で`executeNoTran`を呼ぶため、そこでDataSourceを閉じると外側が壊れます。
- [ ] 復旧や切替判定のために再読み込みするファイル(`run.json`、`MigrationCutoverReportIO`)のバージョン契約:
  バージョンの欠落、未知のバージョン、不正な型の扱いを定義します。新しいリーダーがバージョンなしのファイルを
  受け入れることは可能ですが、未知のキーを拒否する古いリーダーは新しいキーを含むファイルを読めません。未知のキーを
  拒否し、バージョンを持たない設定ファイル(`MaintenancePolicyFile`、`DdlRiskConfigurationFile`、
  `SchemaDriftConfigurationFile`)も同じ判断が必要です。
- [ ] `sqlapp-core`からicu4jを外します。使用箇所は`TextWidthUtils`だけで、その呼び出し元は`sqlapp-elk-svg`だけなので、
  そちらへ移します。
- [ ] 公開APIに現れるサードパーティの型と`api`依存: java-diff-utils(`DeltaUtils`。呼び出し元の
  `DbObjectPropertyDifference`は別パッケージなので、package-privateにするだけでは足りません)、`sqlapp-elk-svg`の
  ELKとXtext、`sqlapp-command`のPOI、HikariCP、Jacksonの`JsonNode`、`sqlapp-gradle-plugin`のHikariCP、
  `jakarta.activation-api`、`groovy-yaml`。このリポジトリに呼び出し元がないことは、公開APIが使われていない証拠には
  なりません。HikariCPの宣言はプラグインが7.0.2、他が7.1.0です。解決後のバージョンは確認していません。
- [ ] `sqlapp-core-tidb`は公開用プラグインを適用していますが、ルートの`build.gradle`の`mavenPublishedModules`
  (BOMとMaven Central)に入っていません。意図したものか確認します。

設計改善(非互換)、優先度 中:

- [ ] 例外: `ImportValidationException`は`ImportException`ではないため、`catch (ImportException)`で捕捉できません。
  `SqlappJdbcException`と`DdlRiskFileException`は`RuntimeException`を直接継承しています。`ExportException`と
  `BulkInputException`は、`Serializable`ではない型のフィールドをtransientなしで持っています。
- [ ] 残っている`Serializable`の型(例: `SqlOperation`、`BulkOption`、`Converters`、いくつかのDialectの
  `*JdbcTypeHandler`クラス)。
- [ ] 可変のstatic状態: `MvelUtils`、`CommandDefaultUtils`、`HtmlUtils.setLocale`。

実行検証待ち(優先度 高):

- [ ] Gradleの入力宣言: `RenderOptionExtension`は自身のプロパティを持ちますが、
  `GenerateHtmlDocsTask.getRenderOptions`は`@Input`です(`@Nested`への変更候補)。`ConvertersExtension`と
  `UpdateDictionariesTask`では`@Internal`がprivateフィールドに付いています。
- [ ] Configuration CacheとProject Isolationをタスクごとに検証します。Gradleは独自のシリアライズを使うため、
  `Serializable`でない型や通常のフィールドというだけでは非互換の証拠になりません。`ConfigurationCacheTest`は
  一部のタスクを対象にしています。`CheckSchemaDriftTask`と`DiagnoseDdlRiskTask`は
  `getProject().getRootProject()`を使っています。

設計整理、優先度 低(不具合ではない):

- [ ] `withVersionDown`に安全な既定値`false`を設けます。必須入力として文書化されているため、`@Optional`がないことは
  宣言ミスではありません。`SynchronizeSchemaTask`で未使用のままなら、そこからプロパティを削除します。
- [ ] 名前の統一: Gradle DSLのプロパティ(`configFile`と`configurationFile`、`failOnDifferences`と
  `failOnDifference`)、`SqlCallResult`のアクセサ、パッケージ`command.partition`と`command.purge`、
  `version`と`formatVersion`(`LegacyMigrationContract`、`LegacyMigrationMapping`、ロード計画、viewpointは
  `version`)、タイポ(`calulucateY`、`getPartitionRage`)、別名タスク`assessAccessOracleMigration`。

## パーティションメンテナンス {#partition-maintenance}

2026-12-12時点の状況です。コードと、メンテナーの日付付きメモ`memo.txt`(パーティションの
記録は2026-12-07、2026-12-12に更新)で確認しました。
[パーティションメンテナンスのガイド](../gradle-plugin/partition-maintenance.md)も参照してください。

PostgreSQL 10以降で完了:

- [x] メンテナンスの意図は独立した`PartitionPolicy`で表す。Schemaモデルは現在のDB構造だけを持つ。
- [x] core・コマンド・Gradleで共通のplan/applyの入口
  (`planPartitionMaintenance`、`applyPartitionMaintenance`)。計画には解決済みの識別子、
  ポリシーと状態のフィンガープリント、計画時刻を保持する。
- [x] DAY・MONTHの区間、先行作成と保持の期間、期限切れ操作の明示的な許可
  (`allowedExpiryOperations`、既定はなし)。
- [x] apply前の再検証、繰り返し適用しても同じ結果になること、見送り・未対応・結果不明の明示的な報告。
- [x] 期限切れの第1段階(NORMAL DETACH)。PostgreSQL 10、11、18で検証済み。
- [x] スキーマ差分で子パーティションの境界が変わった場合、黙って捨てずにエラーとして報告する。
- [x] 期限切れの第2段階: 保留状態を検出するDETACH CONCURRENTLY(PostgreSQL 14以降)と、
  記録に基づくFINALIZE。ユーザーガイドに記載済み。
- [x] sqlappが切り離した表の退避(`SET SCHEMA`)と削除(`RESTRICT`)を実行記録から行う
  ([partition-retirement.md](partition-retirement.md))。PostgreSQL 11.22、14.22、18.4で検証済み。
- [x] 外部テーブルのパーティション: 期限切れのものは報告して(`EXPIRED_NOT_AUTOMATIC`)切り離さず、
  現在の区間のものは作り直さない。PostgreSQL 11.22と18.4で再確認済み(`PostgresForeignPartitionTest`)。
- [x] 決定(2026-12-12): パーティションはパーティションポリシーで保守する。スキーマ差分は既存の
  パーティション分割された表のパーティションを既定で比較から外す(`DefaultSchemaEqualsHandler#comparePartitions`
  で比較する)ので、保守で作ったパーティションを削除しなくなった。
- [x] YugabyteDB YSQL 15を条件付きで有効にした(トランザクション内のDDL、退避と削除には
  テーブル単位のロック、CONCURRENTLYとFINALIZEはなし)。2025.2.0.0と2026.1.2.0で検証済み。
- [x] 新しいパーティションの行をデフォルトパーティションから移す(`defaultPartition.moveRows`と`maxRows`、
  タスクの`allowDefaultRowMove`)。PostgreSQL 11以降で、11.22、14.22、18.4で検証済み
  ([partition-default-rows.md](partition-default-rows.md))。YugabyteDB 2025.2.0.0と2026.1.2.0でも
  テーブル単位のロックありで検証済み。
- [x] 複数ノードの YugabyteDB クラスター: ノードごとに `system_identifier` が違うため、
  `yb_servers()` の `universe_uuid` でクラスターを識別する。計画、適用、実行記録はどのノード経由でも
  一致する。2025.2.0.0 と 2026.1.2.0 の 3 ノードで検証済み(`YugabytePartitionMultiNodeTest`)。
- [x] 決定・対応済み(2026-12-12): パーティションキーは列と式の順序付きの並びとする。式の要素は
  `expression` を持つ `ReferenceColumn`(XML では `<column expression="date_trunc('month', created)"/>`)。
  PostgreSQL ではそのように読み取り、モデルから括弧付きで作成する。10.23 と 18.4 で確認済み
  (`PostgresPartitionOfRoundTripTest`)。キー全体を表す `Partitioning.expression`(Vertica)は変えない。
- [x] 対応済み(2026-12-13): `HOUR` と `YEAR` の単位、`yearStartMonth` による年度、区間の数としての保持期間
  (`hours`/`years` のキー)、今後オフセットが変わるゾーンでの `timestamptz` の `HOUR` に対する `TIME_ZONE_NOT_FIXED`、
  `MANY_PARTITIONS`(方言の警告、PostgreSQL は 1,000。`maxPartitions` でエラー)。仕様は
  `docs/development/partition-intervals.md`。Docker `PostgresPartitionIntervalTest` を 10.23、11.22、16、18.4 で確認。
  非互換: `PartitionPolicy.retention` は区間の数の `Integer` になった。
- [x] 対応済み(2026-12-13、レビュー指摘): 接続喪失後にコミットを確認できても、後続のパーティションや表が未実行なら成功を
  返さない(残りを示す `NOT_APPLIED`。`CONCURRENTLY` での切り離し、アーカイブ、削除)。パーティションキーは同じ式や列を
  位置ごとに保持する(モデル、XML、CREATE。Docker 18.4)。
- [x] 対応済み(2026-12-12): PostgreSQL で式 1 つの RANGE キーのパーティション保守。仕様は
  `docs/development/partition-expression-keys.md`。`timestamp` の `date_trunc('month'|'day', created)`、
  `timestamptz` の `created AT TIME ZONE 'Area/Location'` 付きの同じ形、16 以降の
  `date_trunc(unit, created, 'Area/Location')`(境界はデータベースが計算)。`partexprs` のノードツリーから認識する
  (`PostgresPartitionKeyRecognizer`)。`KEY_UNIT_MISMATCH`、`KEY_TIME_ZONE_MISMATCH`、`BOUND_NOT_ALIGNED`、
  `KEY_BOUNDS_INVALID`。Docker: 10.23、11.22、15(3 引数のキーは PostgreSQL が拒否)、16、18.4
  (`PostgresPartitionExpressionKeyTest`)。YugabyteDB は確認するまで式のキーを未対応として報告する。
  Docker でも確認済み(2026-12-13): America/New_York の 23 時間と 25 時間の日を `AT TIME ZONE` で(11.22、18.4)、3 引数形式で日と月を(16、18.4)、
  `maxRows` 超過(`DEFAULT_ROWS_OVER_LIMIT`、18.4)、`CONCURRENTLY`、中断した並行切り離しとその `FINALIZE`(14、18.4)。
- [x] MySQL 8.0 以降でのパーティションの保守
  (`docs/development/partition-mysql.md`、2026-12-13 承認)。第 1 段階の計画と作成は 2026-12-18 に完了し、
  Docker の 8.0、8.4、9 で確認済み(`MySqlPartitionMaintenanceTest`)。第 2 段階の、記録と回復を伴う
  `EXCHANGE PARTITION` による期限切れ、`ARCHIVE`、`DROP` も 2026-12-18 に完了(`MySqlPartitionExpiryTest`)。
  2026-12-19にDockerのMySQL 8.4（`MySqlPartitionMaintenanceTest`）で、JDBC境界の障害注入による
  DDL中の接続喪失（`VERIFIED_APPLIED`、`VERIFIED_NOT_APPLIED`、`NEEDS_REVIEW`）と、
  `approvedPlanFile` を伴うGroup Replication識別情報（`mysql-group:<group_name>`）を確認済み。
- [x] 決定(2026-12-12): 同じデータベースから読んだ値は厳密に解析する(パーティション境界は
  `StrictPartitionValueParser` を使う)。一般の日付変換は、他システムからのデータや DB 間の移行のため
  寛容なままにする。読み残した末尾の文字を黙って捨てる点は、変換が警告を出せるようになったら警告にする。

未完了:

- [ ] PostgreSQL 派生製品のパーティション保守の実機検証:
  Aurora PostgreSQL（14–17）、AlloyDB（15–17）、EDB Postgres Advanced Server（14–18）は
  それぞれの Dialect の `supportsPartitionMaintenance()` で有効化済み。
  AlloyDB Omni 15（`15.17.0`）、16（`16.8.0`）、17（`17.9.0`）は 2026-12-27 に Docker
  （`AlloyDBOmniPartitionMaintenanceDockerTest`）で作成、デフォルトパーティションからの行移動、
  `DETACH` / `DETACH CONCURRENTLY` / `FINALIZE`、`ARCHIVE`、`DROP` を検証済み。
  マネージドの Google Cloud AlloyDB、AWS Aurora PostgreSQL、EDB Postgres Advanced Server は
  実機環境が利用できるまで未検証（experimental）のまま。CockroachDB には `PARTITION OF` がないため対象外。
- [x] Oracle・SQL Serverへの拡張ではDDL生成を重複させず、既存のALTER経路を再利用する。
  `OracleAlterTableFactory` が使う `OracleTablePartitionMaintenance`（ADD、DROP、SPLIT、MERGE PARTITION）と
  `SqlServer2005AlterPartitionFunctionFactory`（SPLIT、MERGE RANGE）が対象。
  2026-12-19に確認: PostgreSQLとMySQLには再利用できる同等経路がない。
  `Postgres100CreateTableFactory` はモデルの文字列境界で `PARTITION OF` を生成し、
  `PostgresPartitionDdlFactory` はオフセット付きの型付き境界を書く。
  MySQLの `ADD PARTITION` は `MySqlPartitionDdlFactory` だけが生成するため、別実装のままとする。
- [x] Oracle 18c（12.2以降）のパーティション保守（2026-12-19）:
  `OraclePartitionKeys`、`OraclePartitionInspector`、`OraclePartitionDdlFactory`、`OraclePartitionApplySupport` を
  `Oracle18c` とそのサブクラスへ接続して実装済み。
  `OracleAlterTableFactory` / `OracleTablePartitionMaintenance` / `OracleLocalPartitionSplit` の
  `ADD`、`SPLIT`、`DROP PARTITION` を再利用する。期限切れでは
  `CREATE TABLE ... FOR EXCHANGE WITH TABLE` + `EXCHANGE PARTITION` + `DROP PARTITION` を
  `DATA_OBJECT_ID` で追跡し、退役は `DROP TABLE ... PURGE` とする（Oracleは `ARCHIVE` 非対応）。
  Oracle 18c XE（18.4.0.0.0、`Oracle18cPartitionMaintenanceDockerTest`）と
  Oracle Free 23ai/26ai（`OraclePartitionMaintenanceDockerTest`）のDockerで検証済み。
- [x] SQL Server 2016 SP1以降のパーティション保守: [承認済み仕様](partition-sqlserver.md)（2026-12-19）。
  `SqlServer2005AlterPartitionFunctionFactory` の `SPLIT` と `MERGE RANGE` を再利用し、
  SQL Server 2017・2019・2022・2025のDocker（`SqlServerPartitionMaintenanceDockerTest`）で実装を検証済み。
- [x] 所属関係だけが変わるスキーマ差分でATTACH・DETACHを生成する。
  2026-12-19に合意・実装・レビューし、PostgreSQL 10・14・18とYugabyteDB 2025.2で検証済み。
  MySQLの `UNSUPPORTED` 報告とOracleの `EXCHANGE PARTITION` 対応も、同日にMySQL 8.4・Oracle 23aiのDockerで確認済み。
  coreの `SqlType` に `ATTACH_PARTITION` と `DETACH_PARTITION` を追加する。
  PostgreSQL・YugabyteDBは、従来 `PostgresPartitionChanges` が停止していた、表がパーティションになる場合
  （ATTACH、`PARTITION OF` と同じモデルの文字列境界）と、パーティションでなくなる場合
  （DETACH、`PostgresPartitionDdlFactory.detachPartition` を共用）に生成する。
  境界変更は引き続きエラーとし、対応しても明示設定が必要（DETACHとATTACHは行走査とデフォルト表ロックを伴う）。
  MySQLは切り離しがなく `UNSUPPORTED`（`MySqlPartitionChanges`）、
  Oracleは `EXCHANGE PARTITION`（`OraclePartitionChanges`）に対応付ける。
  DDLリスクとしてATTACHの行走査・デフォルト表ロック、DETACHのACCESS EXCLUSIVEとCONCURRENTLY可否を追加する。
- [x] SQL Server lint（DDLリスク診断 `DDL011`、2026-12-19）: 1つ以上のスキームを通じ複数表で共有する
  パーティション関数を警告する。単独のスキーマlintができたらそちらにも追加する。
- 未検証(メンテナーが了承済み): apply中のTCP障害とフェイルオーバー(JDBC境界での障害注入だけを
  使った)とOSの時計の変更。詳細なapplyケースはPostgreSQL 18.4でだけ実行した。

## セッションクォートポリシー {#session-quoting-policy}

検証: 17 モジュール全体にわたる 129 の選択されたテストが、失敗、エラー、スキップなしで合格しました。 2 つの実行スコープについては、[検証記録](sql-splitter-review.md#session-policy-verification-2026-10-25) を参照してください。後の DB2 フォローアップでも、完全なテストソース コンパイルとすべての 257 モジュール テストに合格しました。以前のコンパイルの停止は再発しませんでした。

- [x] PostgreSQL: 明示的な初期 `standardConformingStrings` ポリシーを提供します。既存の最新のデフォルト (`true`) を維持し、検出可能な SET/RESET、DISCARD ALL、および関連するまたは不定の set_config 呼び出しを実用的な構成ガイダンスとともに拒否します。
- [x] MySQL / MariaDB: 明示的な初期 `noBackslashEscapes` および `ansiQuotes` フラグを提供します。式の結果やセッション状態を推測する代わりに、実行可能コメントを含む sql_mode の割り当てを拒否します。
- [x] 解析ごとに設定を固定し、スプリッターが再利用されるときに同じポリシーを保持します。共有コールバックには、データベース固有の設定ルールは含まれません。

このスプリッターのレビューでは、未解決の実装項目は残りません。オフライン分割は、SQL 実行エンジンではありません。トランザクション状態を再構築したり、ルーチンまたは動的 SQL に隠されたセッション効果を推測したりしません。呼び出し元は、各固定モード セグメントに対して実際の初期引用ポリシーを提供する必要があります。コマンド/GUI プレビューでは、文書化されたデフォルトが使用されます。高度な初期ポリシーはDialectスプリッターで利用できます。 [方針と事例](sql-splitter-review.md#fixed-session-quoting-policy)を参照してください。

すべての 17 レビュー済みモジュールの完全なスイートが合格しました: 前回の DB2 実行を含む 5,245 テストで、失敗、エラー、スキップはありません。 [フルスイート検証記録](sql-splitter-review.md#full-module-suite-verification-2026-10-26)を参照してください。外部データベース検証は実行されないままであり、そのターゲットと動作に対して明示的な承認が必要です。

## SQLスプリッター工事完了 {#completed-sql-splitter-work}

最終フォローアップ検証: 17 モジュール全体にわたる 122 の選択されたテストが、失敗、エラー、スキップなしで合格しました。正確な範囲、中間障害、残りの制限については、[検証記録](sql-splitter-review.md#additional-dialect-verification-2026-10-25) を参照してください。

- [x] 共有トークナイザー内のインライン コメントと二重引用符で囲まれたトークンを保護します。
- [x] SQL Server / Sybase: 文字列、引用符で囲まれた識別子、ネストされたコメント内の GO を無視します。 GO の繰り返しを保持し、スプリッターが再利用されるときに状態をリセットします。
- [x] MySQL / MariaDB: バッククォート識別子、デフォルト モードのエスケープ文字列、および DELIMITER ディレクティブを保護します。
- [x] HSQLDB: 共有トークナイザーを通じて引用符で囲まれた識別子とインライン コメントを保護します。
- [x] Oracle: 匿名ブロック リテラル内のスラッシュ行を含む、q/Q および nq/NQ の代替引用符を保護し、終了区切り文字の欠落を報告します。
- [x] H2: 通常の SQL および ALIAS ボディ内のドルで囲まれたリテラルを保護します。
- [x] SAP HANA: パラメーター、ネストされた BEGIN、IF、WHILE、FOR、および CASE 構造、引用符、コメントを含む、匿名の DO ブロックをまとめて保持します。欠落しているブロックの端を拒否します。


- [x] SQL ステートメントが隣接している場合 (複数文字の区切り文字を含む)、区切り文字の後の最初の文字を消費する共有トークナイザーを修正しました。
- [x] コア、MySQL、DB2、Firebird、H2 に隣接ステートメント回帰テストを追加します。
- [x] 他のDialect境界戦略を確認し、選択したスプリッター、PostgreSQL リゾルバー、コマンド インスペクション、および Swing プレビュー テストを実行します。54 は初期検証に合格しました。
- [x] Swing README を更新し、互換性境界、検証コマンド、および残りの制限を [レビュー記録](sql-splitter-review.md) に記録します。

## PostgreSQL 匿名 DO ブロック分割 {#postgresql-anonymous-do-block-splitting}

- [x] 共有 PostgreSQL SQL スプリッター内の匿名 `DO` ブロックを修正します。

複製、現在 [`MigrationSqlInspectionTest`](../../sqlapp-command/src/test/java/dev/sqlapp/data/db/command/migration/schema/MigrationSqlInspectionTest.java) によってチェックされています:

```sql
DO $$ BEGIN PERFORM 1; PERFORM 2; END $$;
SELECT 3;
```

固定スプリッターは 2 つの SQL 部分、つまり 1 つの完全な `DO` ブロックとそれに続く `SELECT 3` を返します。これは、オフライン エディターの境界プレビューと、同じDialectスプリッターを使用するコマンド/プランニング パスに影響します。現在、プレビューではその出力が公開されています。検証や実行の承認ではありません。

実装場所：[`PostgresSqlSplitter`](../../sqlapp-core-postgres/src/main/java/dev/sqlapp/data/db/dialect/postgres/util/PostgresSqlSplitter.java)。共有Dialectの実装では、特殊なケースの CREATE FUNCTION ではなく、ドル引用符を含む引用符で囲まれたトークンが認識されるようになりました。バージョン境界およびその他のDialectについては、[スプリッターのレビュー](sql-splitter-review.md) を参照してください。

回帰カバレッジ:

- `$$` とタグ付けされた `$body$` 本体、オプションの言語句、および隣接する SQL。
- 内部セミコロン、ネストされたブロック、引用符で囲まれた文字列およびコメント。
- 通常の文字列/コメント内のドルのようなテキスト、および終了タグの欠落。
- 既存の `CREATE FUNCTION` の動作とサポートされている古いDialectの解決。
- コマンド検査テストでは、修正された境界カウントがアサートされます。廃止された Swing README の制限は削除されました。
- パーサーのみの回帰テストは、実際のデータベースを必要とするテストとは分離されたままになります。

初期検証: すべての 54 で選択されたパーサー、リゾルバー、コマンド、およびプレビュー テストに合格しました。コマンドと未実行のスコープについては、[レビュー記録](sql-splitter-review.md#initial-verification-2026-10-25) を参照してください。外部データベースは使用されませんでした。

## 複雑な列にアクセスする {#access-complex-columns}

- [ ] Access の複雑な列 (添付ファイル、複数値、バージョン履歴) を子テーブルに展開します。名前変更の動作を確認するために、Microsoft Access サンプル ファイルをブロックしました。 [複雑な列にアクセスする](access-complex-columns.md)を参照してください。

## sqlapp-jdbc

2026-12-19時点: [sqlapp-jdbc-spec.md](sqlapp-jdbc-spec.md)の第1～5段階は実装済みです。
H2、HSQLDB、SQLite、DuckDB、PostgreSQL 17、MySQL 8.4、MariaDB 11.8、CockroachDB 25.4、
YugabyteDB、Oracle 23ai、SQL Server 2022、Db2 11.5、Firebird 5.0、Informix 14.10、SAP HANA 2.0で検証しました。

未完了:

- [ ] MERGE対応の残りのDialect（Sybase / SAP ASE、Vertica、Spanner、Databricks、Db2 for i / z/OS）で
  `getNativeUpsertStrategy()` / `getCountSqlSyntax()` を検証・有効化する。
- [x] 最初の4サーバー以外に追加したDBで、ストリーミング取得モードと大きい結果のメモリ使用量を測定する。
  2026-12-26に完了（`StreamingRetrievalTests`）: 64,000行（約15 MiB）のストリーミングで、オプトインの
  Docker DBのすべてとSQLite、DuckDBのヒープ使用量は1 MiB未満だった。`list()` では約20 MiB。その他の
  ドライバーのプロファイルは変更していない。[ストリーミング](../data/sqlapp-jdbc.md#streaming)参照。
- [x] CTE（`WITH ...`）の自動 `count()`。2026-12-26に対応: WITH句は件数SQLの前に残し、本体の
  クエリーだけを包む。WITH句を解析できない場合は `/*%count*/` で本体のクエリーを示し、データを
  変更するCTEは拒否する（`CountSqlConverterTest`、`SqlQueryH2Test`）。2026-12-26に両方の形を
  H2、SQLite、DuckDB、PostgreSQL、MySQL、MariaDB、CockroachDB、YugabyteDB、SQL Server 2022、
  Firebird、Oracle、Db2、Informix、SAP HANAで実行確認（`countKeepsTheWithClause`）。
- [x] 対応Dialectの `merge()` からの生成値返却を検討する。
  2026-12-26に評価・設計完了: [`merge()` からの生成値返却](sqlapp-jdbc-merge-generated-values.md)
  に各Dialectの対応可否マトリクス（`ON CONFLICT ... RETURNING`、`MERGE ... RETURNING`、
  `OUTPUT INSERTED`、`FINAL TABLE`、非対応Dialect）、オプトインの
  `WriteOptions.returnGeneratedValues()` 設計、段階的実装計画を記録した。
- [x] `merge()` からの生成値返却（Phase 1）を実装する（2026-12-26完了）:
  `Dialect.supportsMergeReturningResultSet()` / `handleMergeReturningSql(...)`
  （`H2_200`、`Postgres95`、`Postgres150` 非対応、`Postgres170`、`Yugabyte15`、
  `Sqlite` 3.35+、`CockroachDB` / `Yugabyte11` は継承）、
  `WriteOptions.returnGeneratedValues()`、`EntityWriter` の ResultSet 返却経路を実装。
  組み込み H2 2.3.232（`SqlWriteH2Test`）で INSERT / UPDATE 両分岐と `batchMerge` を
  実機検証済み。PostgreSQL・SQLite・YugabyteDB はユニットテスト済み。
- [x] `merge()` からの生成値返却（Phase 2）を実装し、組み込み SQLite 3.55・DuckDB 2.0
  で実機検証する（2026-12-26完了）: `SqlServer2008`（`OUTPUT INSERTED.<cols>;`）、
  `Firebird40`/`Firebird50`（`MERGE ... RETURNING`）、`DuckDb14`（`MERGE ... RETURNING`）、
  `Mariadb10_50`（`INSERT ... ON DUPLICATE KEY UPDATE ... RETURNING`）を追加。
  組み込み SQLite 3.55（`SqlappJdbcSqliteTest`）と DuckDB 2.0（`SqlappJdbcDuckDbTest`）で
  実機検証し、共通サーバーテスト `SqlappJdbcServerTest.mergeReturnGeneratedValues()` を追加。
- [x] Docker 環境で `SqlappJdbcServerTest.mergeReturnGeneratedValues()` 等を実行し、
  PostgreSQL 16（`ON CONFLICT ... RETURNING` フォールバック）、PostgreSQL 17、
  CockroachDB、YugabyteDB、SQL Server 2022（`AFTER INSERT, UPDATE` トリガー付き表での
  `DECLARE @sqlapp_out TABLE ... OUTPUT ... INTO @sqlapp_out` 含む）、Firebird 5.0、
  MariaDB 11.8（単一 PK＋非キー生成列の no-op UPDATE 含む、および複数一意キー表の
  `UNSUPPORTED` 拒否）を実機検証する（2026-12-26完了; 組み込み H2 2.3・SQLite 3.55・
  DuckDB 2.0 とあわせて計 10 エンジンで検証済み）。
- [x] ファイルインポート: Excel（第2段階）。2026-12-20に実装済み（XLSX）。
  [ファイルインポート](sqlapp-jdbc-file-import.md)参照。
- [ ] ファイルインポート: ステージング行のSQL処理（第3段階）。
  [ファイルインポート](sqlapp-jdbc-file-import.md)参照。
- [x] 大規模インポートの時間とメモリ、MySQLの `local_infile` 有効時、`stagingCommitRows` の既定を測定する。
  2026-12-20に[測定済み](sqlapp-jdbc-file-import.md#measurements)。
- [ ] `TsvParser` は既定で `#` 行と値の外側の空白を除く。`ImportDataCommand` でも変更するか判断する。
- [ ] 仕様で延期したSchemaからJava Entityの生成、任意の複数親オブジェクトグラフ。
- [x] [Bean宣言](sqlapp-jdbc-bean-declarations.md)の段階2の監査値:
  `@DbCreatedAt`、`@DbUpdatedAt`、`@DbCreatedBy`、`@DbUpdatedBy`、プログラムによる役割の指定、
  単一とバッチのオブジェクト書き込みでの `auditClock` と `auditActorProvider`。2026-12-25に完了。
  検証はH2とHSQLDBのみです。
- [x] 監査値の段階3: ルートのバッチごとのツリー書き込みとエンティティセッション、Springのトランザクションでの動作、
  レポートの注記 `DATABASE_AUDIT_VALUE`。2026-12-25に完了。検証はH2とHSQLDBのみです。
- [x] オプトインのDockerのデータベースで、アプリケーションが設定する監査の時刻を検証します（`AuditValueTests`）。
  2026-12-26に完了。PostgreSQL、CockroachDB、YugabyteDBはタイムゾーン付きの値をUTCで返します。Firebird（4桁）と
  SAP HANA（7桁）では、方言の小数秒の桁数の定義が必要でした。
- [x] Databricksで監査値を検証します（`DatabricksAuditIntegrationTest`、SQL Warehouse、Databricks18_2）。
  2026-12-26に完了。単体のエンティティの挿入と更新では、設定した値が保存されます。`TIMESTAMP`（瞬間）の値は
  UTCで返ります。
- [x] Databricksのドライバーのように `setAutoCommit(false)` を無視するドライバーでは、単独でコミットされた文に
  `COMMITTED` や `ROLLED_BACK` を報告せず、sqlapp-jdbcの書き込みを拒否します。2026-12-26に完了。エンティティ、
  ツリー、SQLの更新、`useTransaction` の書き込みは、SQLの実行前に `UNSUPPORTED` で失敗します
  （`AutoCommitIgnoredH2Test`、`DatabricksJdbcWriteIntegrationTest`）。
- [ ] Databricksのようにトランザクションのないデータベースでsqlapp-jdbcの書き込みが必要な場合に備えて、
  原子性のない書き込みを明示的に許可するオプションを検討します。
