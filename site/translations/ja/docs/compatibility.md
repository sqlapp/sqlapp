# 互換性とデータベース検証マトリックス {#compatibility-and-database-verification-matrix}

このページでは、混同しやすい 3 つの事実を分けて説明します。

1. データベース ファミリにはDialect成果物が存在します。
2. リゾルバーには、そのファミリーのバージョン固有の実装が含まれています。
3. 特定のサーバー バージョンには、実際のエンジン統合テストが適用されます。

バージョン固有のクラスは、コード内で意図的な互換性動作を示します。すべての機能がその範囲内のすべてのサーバー リリースに対して実行されたことを証明するものではありません。逆に、実エンジン テストは、データベース製品の完全な機能セットではなく、そのテスト スイートのシナリオをカバーします。

このマトリックスは、2026-09-19 のリポジトリ ソースとテスト構成から監査されました。以下にリストされているテスト イメージは、このドキュメント変更の一部として再実行されませんでした。Db2 for i、Db2 for z/OS、Dr.Sum、HiRDB、CockroachDB、AlloyDBの行は、2026-12-11に各モジュールのREADMEから追加しました。この追加ではテストを再実行していません。

2027-01-01 時点で、Oracle 10g以降の表統計更新SQLの生成に対応しました。
リゾルバーの単体テストは10、11、12、18、19、21、23、26を対象としています。
使い捨てコンテナテストは18c XE（18.4）と Oracle Free 23.26.4 で成功しました。
その他のバージョンでは実行していません。
[統計更新の対応範囲と権限](../sqlapp-core-oracle/README.md#table-statistics)を参照してください。

2027-01-01 時点で、Oracle 10g以降のルーチン権限（単独のルーチンとパッケージに対する
`EXECUTE` と `DEBUG`）の読み取りとSQL生成に対応しました。使い捨てコンテナテストは
18c XE（18.4）と Oracle Free 23.26.4 で成功しました。その他のバージョンでは実行していません。
[ルーチン権限の対応範囲](../sqlapp-core-oracle/README.md#routine-privileges)を参照してください。

2027-01-01 時点で、Db2 LUW と Informix の表統計更新SQLの生成（`SqlType.ANALYZE`）に対応しました。
使い捨てコンテナテストは Db2 11.5.8.0 と 12.1.5.0、Informix 12.10、14.10、15.0 で成功しました。
その他のバージョンでは実行していません。対応範囲は
[Db2 LUW](../sqlapp-core-db2/docs/dialect-parity.md#table-statistics) と
[Informix](../sqlapp-core-informix/README.md#table-statistics) を参照してください。

2027-01-01 時点で、同じ操作に SAP HANA、SAP ASE、Vertica も対応しました。
使い捨てコンテナテストは HANA express 2.00.088、ASE（16.3 と報告されるサーバー）、Vertica 25.1.0 で成功しました。
HANA Cloud を含むその他のバージョンでは実行していません。HANA は既存の統計オブジェクトだけを更新します。
統計オブジェクトは `SqlType.CREATE_STATISTICS` で作成できます。対応範囲は
[HANA](../sqlapp-core-saphana/docs/dialect.md#table-statistics)、[ASE](../sqlapp-core-sybase/README.md#table-statistics)、
[Vertica](../sqlapp-core-vertica/README.md#table-statistics) を参照してください。

2027-01-01 時点で、Apache Phoenix も `UPDATE STATISTICS` により同じ操作に対応しました。
使い捨てコンテナテストは 5.0.0 で成功し、5.3.2 では同じ文を手動で実行して確認しました。4.x では実行していません。
[対応範囲](../sqlapp-core-phoenix/README.md#table-statistics)を参照してください。

Cloud Spanner の文は表名を指定できないため、`SqlType.ANALYZE` はデータベース全体だけに対応します。
2027-01-01 にエミュレーターで確認しました。HiRDB には対応する SQL がありません。対応範囲は
[Cloud Spanner](../sqlapp-core-spanner/README.md#optimizer-statistics) と [HiRDB](../sqlapp-core-hirdb/README.md#optimizer-statistics) を参照してください。

2027-01-01 時点で、Db2 for z/OS は `RUNSTATS` ユーティリティの呼び出しにより `SqlType.ANALYZE` に対応しました。
単体テストだけで、サーバーでは実行していません。専用の実行クラスが必要です。
[対応範囲](../sqlapp-core-db2-zos/README.md#table-statistics)を参照してください。

Db2 for i 7.4–7.6 のステージング型 bulk upsert は、IBM i 専用プロバイダー、SESSION 一時表、共通の MERGE・トランザクション処理を使います。ジャーナル処理された対象表とトランザクション分離レベルが必要で、NC は実行前に拒否します。2027-01-02 に PUB400 IBM i 7.5 と jt400 21.0.7 の外部テスト2件で、型付きデータの挿入・更新、呼び出し元 rollback、重複・CHECK 違反、後片付け、明示的な BY DEFAULT identity キーを確認しました。7.4/7.6 は単体テストだけで、ネイティブ bulk insert と採番カウンターの自動再設定は未実装です。[対応範囲と使用例](../sqlapp-core-db2-i/README.md#staging-bulk-upsert)を参照してください。

Db2 for i 7.4–7.6 の Optimize は SqlType.OPTIMIZE とキャンセル可能な RGZPFM で実装しています。実行時に SQL 名をシステム名へ解決し、永続的な非パーティション SQL 表の単一メンバーを対象にします。既定は排他ロックで、allowRead によりネイティブの読み取り許可ロックを選択できます。2027-01-02 に PUB400 IBM i 7.5 と jt400 21.0.7 で、両ロック設定での削除済み領域の回収、行・索引の保持、ビューと存在しない対象の拒否を確認しました。ジャーナルが必要で、再編成は呼び出し元トランザクションの rollback では戻りません。7.4/7.6 は単体テストだけです。[対応範囲と権限](../sqlapp-core-db2-i/README.md#table-reorganization)を参照してください。

Db2 for i 7.4–7.6 のサーバー設定は CatalogReader.getSettingReader() により QSYS2.SYSTEM_VALUE_INFO から1クエリで読み取ります。文字列の空白と数値の精度を保持し、権限不足などで取得できない値は null とし、元の表示マーカーと説明を残します。2027-01-02 に PUB400 IBM i 7.5 と jt400 21.0.7 の読み取り専用テストで158件の設定、名前フィルター、Catalog XML を確認しました。システム値は変更していません。7.4/7.6 は単体テストだけです。[対応範囲と権限](../sqlapp-core-db2-i/README.md#server-system-values)を参照してください。

Db2 for i 7.4–7.6 の一時表は SqlType.CREATE_TEMPORARY と SqlType.TRUNCATE_TEMPORARY で実装しています。SESSION 表では列定義・identity・索引に対応し、制約とパーティションは拒否します。2027-01-02 に PUB400 IBM i 7.5 と jt400 21.0.7 で外部テストが成功し、接続間の分離、commit 時の行保持／削除、二重宣言の拒否、identity を再開しないデータ消去を確認しました。7.4/7.6 は単体テストだけです。[対応範囲と使用例](../sqlapp-core-db2-i/README.md#temporary-tables)を参照してください。

Db2 for i 7.4–7.6 は SqlType.LOCK により表ロック SQL（EXCLUSIVE または SHARE）を生成します。2027-01-02 に PUB400 IBM i 7.5 と jt400 21.0.7 で外部テスト2件が成功しました。SHARE 同士の共存、EXCLUSIVE の待機、CLOSE_CURSORS_AT_COMMIT を設定した commit/rollback 後の取得を確認しました。Toolbox の既定の HOLD 動作では明示的なロックが保持されます。7.4/7.6 は単体テストだけです。[表ロック](../sqlapp-core-db2-i/README.md#table-locking)を参照してください。

Db2 for i 7.4–7.6 のオプティマイザー統計は自動収集されます。手動収集には LUW の RUNSTATS や表の ANALYZE 文ではなく、ネイティブの Statistics Manager API を使います。sqlapp はこれらの API をラップせず、表統計の SQL factory を登録しません。手動収集に相当する製品機能があるため、マトリクスでは未実装の TODO としています。IBM i サーバーでの統計更新は実行していません。[対応範囲と IBM の資料](../sqlapp-core-db2-i/README.md#table-statistics)を参照してください。

## マイグレーション再生の検証 {#migration-replay-verification}

2026-12-28 に、使い捨てコンテナで PostgreSQL 18.4、MySQL 8.4.13
（lower-case-table-names が0と1）、MariaDB 11.4.14 の再生テストが成功しました。
現在スキーマの解決、大小違いの名前の拒否、対象外の既存スキーマの保持、
成功・失敗時の後片付け、失敗時の XML 保護、repeatable、スキーマエクスポートとの
双方向の差分ゼロを確認しました。PostgreSQL では別セッションの一時表を保持し、
再生自身の一時名前空間を除外することも確認しました。管理ユーザーでの検証です。
制限権限の組み合わせ、旧版、派生製品はこのテストでは未検証です。
baseline の再生では追加で PostgreSQL の proddb から出力したスキーマ・カタログの XML を
未編集で replaydb に再生し、MySQL と MariaDB でも出力済みの baseline を確認しています。
外部キー・索引・ビューは全 SQL の再生結果と双方向の差分がありません。
baseline のカタログ名が異なる場合は警告し、再生先のカタログを使います。
製品の互換性、スキーマ名の完全一致、対象が空であることは引き続き必要です。
設定と失敗時のケースはインメモリ HSQLDB でもテストしています。
[再生ガイド](gradle-plugin/migration-replay.md#verified-database-scenarios)を参照してください。

## Java および Gradle {#java-and-gradle}

 | コンポーネント | 現在のベースライン | 互換性に関する声明 | 
|---|---|---|
 | 公開された Java 成果物 | Java 25 | ソースは Java 25 ツールチェーンを使用してコンパイルされます。コンシューマは、公開されたバイトコードと互換性のある Java 25 以降のランタイムを使用する必要があります。 | 
 | リポジトリのビルド | Gradle ラッパー 9.9.3 | これは、リリース検証用にチェックインされ、サポートされているビルド パスです。 |
 | Gradleプラグイン | Java 25; Gradle 9.9.3 がリポジトリのWrapper | Gradle の互換性範囲の下位または上位はまだ確立されていません。 Gradle API コンパイルだけから推測しないでください。 |
 | コンパニオンの例 | Java 25; Gradle ラッパー 9.8.1 | `examples/gradle/` は独自のWrapperを持つ独立したビルドです。 |

公開する前に、チェックインされたラッパーを使用してリリース ビルドを実行する必要があります。古い Gradle リリースとの互換性が保証されている場合は、TestKit マトリックスを追加し、最も古い検証済みバージョンと最新の検証済みバージョンをここに記録します。

## 対象ラベル {#coverage-labels}

 | ラベル | 意味 | 
|---|---|
 | 実エンジン | リポジトリ統合スイートは、指定されたサーバーまたはエミュレータのバージョン用に構成されているか、継続レコードがそのバージョンに対する実行を文書化します。 | 
 | モジュール | Dialect ユニット/モジュール テストと SQL またはリゾルバー テストが存在しますが、このテーブルは現在の実サーバーの実行を識別しません。 | 
 | 環境依存 | 検証には、独自のソフトウェア、クラウド サービス、または日常のテスト スイートでは提供されない別の環境が必要です。 | 

「構成済み」は「このリリースに合格」よりも意図的に弱くなります。リリース チェックリストには、どの統合スイートが実際に実行されたかを記録する必要があります。

## データベースDialectマトリックス {#database-dialect-matrix}

 | データベースファミリー | 成果物 | ソースでのバージョンを意識した実装 | 現在の実エンジンの証拠 | 現在の信頼境界 | 
|---|---|---|---|---|
| ClickHouse | `sqlapp-core-clickhouse` | 24.8 LTSを基準とし、24.10以降は接頭辞権限用の派生Dialectへ解決。古いバージョンは拒否 | 明示実行の`:sqlapp-core-dialect-test:clickhouseCompatibilityTest`を使い捨て24.8.14.39／25.8.33.6サーバーとJDBC 0.9.8で実施。メタデータ・DDL・ネイティブ値の双方向転送・VIEW／TABLE／INCREMENTALモデル公開、初回LOAD→モデル→照合付きPUBLISHと再開を検証。2027-01-02 に両バージョンで接続ノードのサーバー設定、設定を保持したロール再作成、所属、通常権限と部分取り消し、クエリログのレポートも検証。パスワード付きユーザー、完全なデフォルトロール選択、SELECT/WITHの本文マスクも両バージョンで検証し、接頭辞権限の再適用は25.8で検証。明示的な接続元・既定DBの変更とTABLE ENGINE/NAMED COLLECTION権限の再作成も両バージョンで検証 | モデル公開にはAtomicデータベースが必要で、モデルごとに独立する。実行全体のロールバックは未対応。LOADは空ターゲットへの初回コピーと照合後のテーブル単位TABLE_REPLACEに対応。[対応範囲](../sqlapp-core-clickhouse/README.md)を参照。 |
 | IBM Db2 | `sqlapp-core-db2` | 9.5, 9.7, 9.8, 10.1, 10.5, 11.1, 11.5, 12.1.0, 12.1.2, 12.1.5 | Db2 コミュニティ 11.5.8.0 および 12.1.5.0 テスト イメージ | 古いリゾルバー ブランチは保持されますが、現在のコンテナーの実行ですべてが表現されるわけではありません。 遅いクエリのレポート（`reportSlowQueries`）、索引の保守、ステージング後の行置換（`STAGED_REPLACE`）は11.5以降に対応し、両方のイメージで検証済みです。 | 
| IBM Db2 for i(実験的) | `sqlapp-core-db2-i` | 7.4、7.5、7.6(7.4はネイティブBOOLEANなし)。それ以外のリリースは拒否 | PUB400 IBM i 7.5、jt400 21.0.7（2026-12-31。JDBCバッチ／MERGEと基本的な行パージは2027-01-01に追加検証）。明示実行の外部DBテスト | 基本的な表・キー・CHECK制約・索引、XML/DDL、スカラー値、SET NULL外部キー、ビュー、シーケンスの往復を検証。SQLプロシージャとスカラー／テーブル関数のメタデータおよび完全な定義を与えた再作成を検証し、タイムスタンプ精度とオーバーロードも確認。共通JDBCバッチ、呼び出し元のコミット／ロールバック、単一行MERGE、COUNT_BIGを検証。ステージング型バルクupsertの呼び出し元rollbackと失敗時の後片付けも2027-01-02に検証。DISTINCT／配列型、独自型を使う列、ローカルの表エイリアス、グローバル変数のXML／DDLによる再作成を検証。式索引・条件付き索引・NULLを重複扱いしない一意索引、索引コメント、ALWAYS／BY DEFAULTの非表示行変更タイムスタンプ列も、XML／DDLによる再作成とSQL操作で検証。ジャーナル処理したREAD_COMMITTEDの表で、SYSTEM_TIMEと履歴表の組、スキーマDDLの実行順、削除時の追加履歴行の有無を検証。ジャーナル処理したREAD_COMMITTEDの表で、Java APIによる行パージの基本的な計画・適用、件数制限、ロールバック、承認・索引・外部キーの確認を検証。トリガーテストはCREATE TRIGGER権限不足のSQL0552で実行不可。7.4/7.6、バルク移行の障害回復、行パージの高度なシナリオは実機未検証。行パージにはジャーナル処理された表が必要。[対応範囲と制限](../sqlapp-core-db2-i/README.md)を参照。 |
| IBM Db2 for z/OS(実験的) | `sqlapp-core-db2-zos` | Db2 12、13。それ以外のリリースは拒否 | なし。単体テストのみ | 実際のDb2 for z/OSサブシステムでは未検証。機能レベルに依存する機能は、サブシステム側にそのレベルが必要。行パージには、Db2 12では機能レベル500が必要。[対応範囲と制限](../sqlapp-core-db2-zos/README.md)を参照。 |
| Databricks | `sqlapp-core-databricks` | Runtime 10.4、11.3、13.3、14.1の機能プロファイル。SQL Warehouseのバージョンは別に解決 | 明示実行の`:sqlapp-core-databricks:integrationTest`をFree Edition SQL Warehouse 2026.46とJDBC 3.3.3で実施。メタデータ・XML・DDLの再作成、SQLスカラー／テーブル関数、View／FunctionのALTER、型付き転送、CRUD、ページング、制約、一括／テーブル間MERGEを検証 | Unity Catalogのみ。旧Runtimeの境界はテスト用データで確認。複数SQLのトランザクション保証、カタログをまたぐFKの自動再作成、SQL以外のルーチンは未対応。[対応範囲](../sqlapp-core-databricks/README.md)を参照。 |
 | DuckDB | `sqlapp-core-duckdb` | 1.0 (解像度のみ)、1.1、1.2、1.4 (1.5 / 2.x も) | `duckdbCompatibilityTest` (インプロセス、コンテナなし): DuckDB JDBC 1.1.3、1.2.2.0、1.4.4.0、1.5.6.0、および 2.0.0.1 とのメタデータ ラウンド トリップ。 1.0.0 は明らかに設計どおりに失敗します | 制約メタデータには 1.1+ が必要です。 DuckDB は、制約名、インデックス順序、または名前付き ENUM タイプを保持しません。 [範囲と制限](../sqlapp-core-duckdb/README.md)を参照してください。 | 
| Dr.Sum(実験的) | `sqlapp-core-drsum` | Dr.Sum Server 5.x(5.7のマニュアルから作成) | なし。テストはメモリ上の疑似JDBC接続 | Dr.Sumサーバーでは未実行。外部キー、CHECK制約など未対応の機能は近似せず拒否。[対応範囲と制限](../sqlapp-core-drsum/README.md)を参照。 |
 | Firebird | `sqlapp-core-firebird` | 2.0, 2.1, 2.5, 3.0, 5.0 | Firebird 3.0 および 5.0 テスト イメージ | Firebird 2.x の互換性は、現在のスイートのコードレベル/モジュールの範囲です。 | 
 | H2 | `sqlapp-core-h2` | 2.x と 2.x の分割以前 | モジュールレベルのH2テスト | 1.x リーダーは保持されます。一括 upsert、ステージング後の行置換、遅いクエリのレポート（`reportSlowQueries`）は 2.x が必要で、2.0.206、2.2.224、および 2.3.232 または 2.5.252 で組み込み実行しました。 | 
 | HSQLDB | `sqlapp-core-hsql` | 2.0.0, 2.1.0, 2.2.0, 2.3.0, 2.3.4, 2.4.0 | モジュール/プロセス内テスト。 JDBC 依存関係 2.7.4 | 現在のドライバーよりも古いバージョン ブランチは互換性コードのままです。 HSQLDB 1.x はサポートされていません。リゾルバーは明示的なエラーで拒否します。 TransformのVIEW／TABLE／INCREMENTALは2.7以降が対象で、2.7.4のプロセス内実行で検証しています。DDLは非トランザクションで、行とリネージはモデルごとに公開します。[Transformガイド](../sqlapp-core-hsql/README.md#sqlapp-transform)を参照してください。 |
| HiRDB(実験的) | `sqlapp-core-hirdb` | HiRDB Version 10のみ。Version 9や今後のメジャーバージョンは選択しない | ローカルの HiRDB 10-00 / Type4 JDBC 10-00。Transform VIEW/TABLE/INCREMENTAL を含む（2026-12-26） | JDBCドライバーはライセンスを持つHiRDB環境から用意する。Transform はモデル単位で公開。VIEW の置換は非原子的で、依存ビューや権限があるビューの変更は拒否する。[対応範囲と制限](../sqlapp-core-hirdb/README.md)を参照。 |
 | インフォミックス | `sqlapp-core-informix` | 汎用 Informix リゾルバー | Informix 開発者データベース 14.10.FC9W1DE イメージ | 古いサーバー バージョンの境界は、個別のDialectクラスとして表現されません。 | 
 | Microsoft Access / MDB | `sqlapp-core-mdb` | UCanAccess 5.3.0 を介した汎用アクセス/MDB リゾルバー | Access 2000/2010 データベースの作成とメタデータのテストが文書化されています。行パージは UCanAccess 5.4.0 を通してローカルの Access 2010 ファイルで実行しました | 提供されたサンプルの日本語インデックス照合は、現在の Jackcess パスでは読み取り専用です。行パージの実行中は、ほかに何もファイルへ書き込まないことが必要です。 |
 | MariaDB | `sqlapp-core-mariadb` | 10.0, 10.0.5, 10.1.1, 10.2.0, 10.2.5, 10.2.7, 10.3.0, 10.3.5, 10.5.0, 10.6.1, 11.4.0, 11.5.0, 11.8.0, 12.1.0 | MariaDB 10.5、11.4、および 11.8 テスト イメージ | MariaDB は、互換性のある MySQL の動作を継承し、バージョン固有の違いをオーバーライドします。索引使用状況レポート(`reportIndexUsage`)は 10.5 以降が必要で、10.5、11.4、11.8 で検証済みです。スロークエリレポート(`reportSlowQueries`)とヘルスチェック(`checkDatabaseHealth`)も、対応範囲と検証範囲は同じです。 |
 | MySQL | `sqlapp-core-mysql` | 5.6.4, 5.6.5, 5.7, 5.7.6, 8.0, 8.0.1, 8.0.3, 8.0.13, 8.0.16, 8.0.19, 8.0.23, 8.4, 9.0 | MySQL 5.7、8.0、および 8.4 テスト イメージ。ユーザー作成・削除: 5.6.51、5.7.44、8.0.46、8.4.13、9.7.4 | MySQL 9.0自体はリゾルバー/モジュールの検証です。9.7.4でのユーザー作成・削除は下記で確認しています。索引使用状況レポート(`reportIndexUsage`)は 5.7 以降が必要で、5.7、8.0、8.4、9 で検証済みです。MariaDB と TiDB を除くほかの MySQL 互換製品では有効にしていません。スロークエリレポート(`reportSlowQueries`)も対応範囲と検証範囲は同じで、Aurora MySQL では有効にしていません。ヘルスチェック(`checkDatabaseHealth`)も対応範囲と検証範囲は同じで、MariaDB と TiDB 以外の MySQL 互換製品では有効にしていません。CHECK の強制と `ALTER CHECK` は 8.0.16 が境界で、単体テストで確認していますが、実際の MySQL 8.0.16 サーバーでは実行していません。 5.6.4以降のUser CREATE/DROPは実行時の認証情報とサーバー既定の認証プラグインを使います。[ユーザー作成・削除の対応範囲](../sqlapp-core-mysql/README.md#user-creation-and-deletion)を参照してください。 5.7以降は明示的なInnoDB再構築にも対応します。検証内容は下記を参照してください。 8.0.3以降のTABLE_REPLACEは下記で別途検証しています。5.7.6以降の一般InnoDB表領域も下記で別途検証しています。 |
 | Oracle データベース | `sqlapp-core-oracle` | 10g, 11g, 11g R2, 12c, 18c, 19c, 21c, 23ai, 26ai | Oracle データベース Free 23ai 画像;オプションの固定された 26ai 画像 | Oracle 26ai は製品バージョン `23.26.x` を報告します。古いブランチはすべてコンテナーでテストされているわけではありません。 Dialect のサポートは、現在のテスト JDBC ドライバーがすべてのサーバー バージョンに対して認定されていることを意味するものではありません。従来のソースのドライバー/JDK/データベースの正確な組み合わせを確認してください。索引使用状況レポート(`reportIndexUsage`)は 12.2 以降が必要で、18c XE と 23ai Free で検証済みです。サーバー既定のサンプリングでは、どの索引も未使用とは判定しません。スロークエリレポート(`reportSlowQueries`)は 12c 以降が必要で、Diagnostics Pack のビューは読まず、18c XE と 23ai Free で検証済みです。ヘルスチェック(`checkDatabaseHealth`)も、対応範囲と検証範囲は同じです。索引メンテナンスは 18c 以降が必要で、18c XE と 26ai Free で検証済みです。ステージング後の行置換(`STAGED_REPLACE`)は 12c 以降が必要で、検証範囲は同じです。 | 
 | アパッチフェニックス | `sqlapp-core-phoenix` | 汎用リゾルバーと 5.3.1 フィーチャ境界 | モジュール SQL、リゾルバ、およびシーケンス ブロックのテスト | Phoenix 5.3.1 複数行 UPSERT では、依然として実際のクラスターに対する検証が必要です。行パージ(4.7 以降)はドキュメントに基づいて作成し、クラスターでは実行していません。 | 
 | YugabyteDB YSQL | `sqlapp-core-yugabyte` | PostgreSQL エンジン 11 および 15 ベースライン | モジュールテストとローカルコンテナ 2024.2.11.0-b36 / 2026.1.2.0-b137 | サポートされているリレーショナル互換性の範囲: スキーマの再作成、COPY/upsert、チェックポイント/再開、および競合処理が両方のベースラインで検証されています。物理/分散拡張機能およびマルチノード フェイルオーバーは除外されます。 [範囲と制限](../sqlapp-core-yugabyte/README.md)を参照してください。 | 
| openGauss | `sqlapp-core-opengauss` | 5.0 以降。それより前のリリースは拒否 | モジュールテストとローカルコンテナ 5.0.0 / 6.0.0（Enmotech のイメージ） / 7.0.0-RC3 | PostgreSQL 9.2.4 を報告するサーバーのバージョン文字列から識別。`PG` と Teradata 互換の `C` のデータベースは PostgreSQL と同じ動作の Dialect に、Oracle 互換の `A` と MySQL 互換の `B`（`dolphin` 拡張が必要。6.0.0 と 7.0.0-RC3 で検証）のデータベースはそれぞれ専用の Dialect に解決し、`D` は拒否。ストレージオプション、パーティション、増分マテリアライズドビュー、プロシージャ、パッケージ、シノニム、行レベルセキュリティのポリシーを含むスキーマの再作成、COPY と MERGE による upsert、ロード後の `serial` とシーケンスの再開、SCD2 履歴スナップショット、`PG`、`A`、`C` データベースでの Transform モデル（構造の作り直しとツリーステップを含む）を3つのイメージすべてで検証。`B` データベースでは、MySQL の型、`AUTO_INCREMENT`、`ON UPDATE` を含むスキーマの再作成と変更、COPY と upsert、キーの再開、SCD2 履歴スナップショット、行パージ、`TABLE`・`VIEW`・`INCREMENTAL` の Transform モデル（構造の作り直しと Tree Steps を含む）を 6.0.0 と 7.0.0-RC3 で検証。openGauss ベースの製品は未検証。[範囲と制限](../sqlapp-core-opengauss/README.md)を参照。 遅いクエリのレポート（`reportSlowQueries`）は、3つのコンテナで検証済み。`B` のデータベースは6.0.0以降で検証。 |
| CockroachDB | `sqlapp-core-cockroach` | 24.3を基準。以降のリリースは同じ基準に解決し、認識できないバージョンはエラー | シングルノードのv24.3.39とv25.4.24のコンテナで、各49件の実エンジンテスト。PostgreSQL JDBC 42.7.15では最新のパッチリリースが必要 | テーブル名変更、プロシージャ、トリガー(カタログ読み取りは25.4以降)、LIST／RANGEパーティション定義、ロール・ユーザー・ロール所属、オブジェクト・ルーチン権限、サーバー設定、SCD2スナップショット、行パージ、データベース健全性検査、索引利用状況レポート、遅いクエリのレポートを含みます。`VACUUM` と列単位の `GRANT` は未対応です。以降のリリースは個別の検証が必要。[検証範囲と制限](../sqlapp-core-cockroach/README.md)を参照。 |
| AlloyDB / AlloyDB Omni | `sqlapp-core-alloydb` | PostgreSQLエンジン15、16、17 | 公式`google/alloydbomni`の15.17.0、16.8.0、17.9.0コンテナ | スロークエリレポート(`reportSlowQueries`)、索引メンテナンス、およびルール・ロール・権限・テーブルスペースの再作成は3つのコンテナすべてで検証済み。マネージドのGoogle Cloud AlloyDBは未検証。エンジン14以前と18以降は対象外。[使い方と検証範囲](../sqlapp-core-alloydb/README.md)を参照。 |
 | EDB Postgres アドバンスト サーバー | `sqlapp-core-edb-oracle` | EPAS 14–18 | モジュールテスト、アップストリーム PostgreSQL 14～18 での対照テスト、および右記の機能について EPAS 14.18、15.13、16.9、17.5 のコンテナ | Oracle 互換製品の実験用 PostgreSQL ベースライン。スロークエリレポート、索引メンテナンス、およびルール・ロール・権限・テーブルスペースの再作成は EPAS 14～17 で検証済み。EPAS 18、EPAS でのその他の機能、および Oracle 固有のオブジェクトは未検証です。 [範囲](../sqlapp-core-edb-oracle/README.md)を参照してください。 | 
 | Aurora PostgreSQL | `sqlapp-core-aurora-postgres` | PostgreSQL エンジン 14、15、16、17 | アップストリーム PostgreSQL 互換性マトリックス。 Aurora は実行されません | 実験的;実際の Aurora のロール/拡張機能/サービスの動作は未検証のままです。 [範囲とテスト](../sqlapp-core-aurora-postgres/README.md)を参照してください。 | 
 | Aurora MySQL | `sqlapp-core-aurora-mysql` | Aurora 3.x (MySQL 8.0) および 8.4 | 上流 MySQL 8.0.46 / 8.4.11 コンテナ。 Aurora は実行されません | 実験的; [範囲とテスト](../sqlapp-core-aurora-mysql/README.md)。 | 
 | OceanBase (MySQL モード) | `sqlapp-core-oceanbase-mysql` | OceanBase 4.2 以降の 4.x MySQL モードテナント。 3.x、 5.x、 Oracle モードは拒否 | OceanBase CE 4.3.5.6 (直接接続と obproxy 4.3.5.0 経由) と 4.2.5.5 の単一 observer コンテナ、 MySQL Connector/J と OceanBase Connector/J、 4.3.5 で実エンジンテスト 74 件 | 実験的; ステージング UPSERT、 SCD2 スナップショット、 Transform (実行制御・構造リビルド・ツリーステップ対応)、マテリアライズドビュー、 INVISIBLE 列、列グループ、ヒープテーブルは 4.3 以降が必要。シーケンス (バッチ取得・カウンタ同期対応)、ロール・権限、テーブルストレージオプション、パーティション保守 (`ADD`/`DROP_PARTITION`)、行パージ、スロークエリレポート (`OB_SQL_AUDIT`) に対応。複数ノード、 Enterprise 版は未検証。 [範囲とテスト](../sqlapp-core-oceanbase-mysql/README.md)。 | 
 | TiDB | `sqlapp-core-tidb` | TiDB 7.5 LTS 以降の 7.x と 8.x。それ以前と 9.x は拒否 | TiDB v8.5.4 と v7.5.6：unistore、および PD/TiKV・2 SQL ノード・TiFlash | 実験的。ストアドプログラム、 INVISIBLE 列、空間型は非対応。 TiDB が無視する FULLTEXT、 HASH、 DESC のインデックスキーは拒否。 CHECK には `tidb_enable_check_constraint` が必要。シーケンスの現在位置は読み取らない。ユーザー作成・削除、テーブルリネーム、`checkDatabaseHealth`（7.5 以降、`HLT001`／`HLT002`、シーケンスは判定不能として報告）、`reportIndexUsage`（7.5 以降は重複・冗長、8.0 以降は `CLUSTER_TIDB_INDEX_USAGE` による未使用検出）、直接のパーティション期限切れ削除、行パージ、Transform に記載の安全条件付きで対応（v7.5.6 と v8.5.4 で検証済み）。拡張物理メタデータは明示指定。切り離し・成果物処理・トランザクションによるステージング置換には、`tidb.assumeWritesStopped=true` と外部書込み・DDL の停止が必要。Cloud は未検証。 [範囲とテスト](../sqlapp-core-tidb/README.md) を参照 |
 | PostgreSQL | `sqlapp-core-postgres` | 8.2 から 18 までの明示的な分岐 | PostgreSQL 14 および 18.4 テスト イメージ。スロークエリレポートは PostgreSQL 10～14、16、17、18.4 で検証済み | 履歴ブランチは保存されますが、現在のコンテナーはメジャー リリースごとに再実行されるわけではありません。スロークエリレポート(`reportSlowQueries`)は 10 以降が必要で、PostgreSQL の派生 Dialect には継承されません。AlloyDB と EDB Postgres Advanced Server 14～17 では有効です。ヘルスチェック(`checkDatabaseHealth`)は対応範囲が同じで、10、11、16、18.4 で検証済みです。索引使用状況レポート(`reportIndexUsage`)も対応範囲が同じで、10、11、16、18.4 で検証済みです。 | 
 | SAP HANA | `sqlapp-core-saphana` | プラットフォームとHANAクラウドの分割 | SAP HANA エクスプレス 2.0 (`2.00.088`) 画像 | HANA クラウド ベクトル インデックスおよびファジー検索カタログの動作には、HANA クラウド テナントが必要です。 遅いクエリのレポート（`reportSlowQueries`）は2.0のイメージで検証済みで、HANA Cloudでは有効にしていません。 | 
 | Google Cloud Spanner | `sqlapp-core-spanner` | 汎用 Cloud Spanner リゾルバ | Cloud Spannerエミュレータ | 検索/ベクトル インデックス、ローカリティ/ストレージ、および一部のサービス専用メタデータには、実際のサービス環境が必要です。 | 
 | Google BigQuery | `sqlapp-core-bigquery` | 汎用 GoogleSQL BigQuery リゾルバ | Google Cloud BigQuery (`asia-northeast1`、JDBC 1.13.1、2027-01-02) でのオプトイン `:sqlapp-core-bigquery:integrationTest`: Dialect 解決、テーブル/ビュー/マテリアライズドビュー/ALTER DDL、PK/FK `NOT ENFORCED`、パーティショニング/クラスタリング (`PARTITION BY` DDL 抽出および `INFORMATION_SCHEMA.PARTITIONS` 一括読み取り)、`ARRAY`/`JSON`、`INFORMATION_SCHEMA` のテーブル/ビュー/マテリアライズドビュー/ルーチン/引数メタデータ往復、Transform (`TABLE`/`VIEW` マテリアライズ)、原子的テーブル置換 (`CREATE TABLE ... LIKE` / `CREATE OR REPLACE TABLE ... CLONE`)、およびスロークエリレポート (`INFORMATION_SCHEMA.JOBS_BY_PROJECT`) を検証 | サンドボックスモードでは DML (`UPDATE`/`DELETE`/`MERGE`) とテーブル保持期間に制限があります。`CREATE TEMP TABLE`、`MERGE` SQL 生成、インクリメンタル Transform `MERGE`、`ALTER TABLE` リネーム/制約 DDL、`GRANT`/`REVOKE` DCL、`BigQueryBulkInsertProvider`、`BigQueryBulkUpsertProvider`、`BigQuerySetBasedMigrationSnapshotProvider`、`BigQueryPartitionInspector`/`BigQueryPartitionDdlFactory`、および `BigQuerySqlSplitter` はユニットテスト済みです。[スコープ](../sqlapp-core-bigquery/README.md)を参照してください。 | 
 | SQLite | `sqlapp-core-sqlite` | 汎用 SQLite リゾルバ | Xerial SQLite JDBC を使用したファイル/インプロセス テスト | 動作は選択したドライバーに同梱された／ネイティブのSQLiteバージョンに依存します。TransformのVIEW／TABLE／INCREMENTALは3.37以降（STRICT ANY）が必要で、3.53.1で検証しています。DDL、行、リネージはまとめてロールバックします。[Transformガイド](../sqlapp-core-sqlite/README.md#sqlapp-transform)を参照してください。 |
 | マイクロソフト SQL Server | `sqlapp-core-sqlserver` | 2000, 2005, 2008/R2, 2012, 2014, 2016/SP1, 2017, 2019, 2022, 2025 | SQL Server 2017、2019、2022、および 2025 テスト イメージ。スロークエリレポートは SQL Server 2017、2019、2022、2025 で検証済み | SQL Server 2025の解決先はSqlServer2025です。2005以降のDBロールCREATE/DROPと2012以降の直接の所属変更は下記で別途検証しています。 Transform VIEW／TABLE／INCREMENTALは2016以降に対応し、rowstore／columnstoreを選択できます。Transform実機検証は2022 CU20（16.0.4205.1）です。[SQL Serverモデル](gradle-plugin/migration-models.md#sql-server-models)を参照してください。スロークエリレポート(`reportSlowQueries`、Query Store のみ)は 2016 以降が必要です。Azure SQL Database と Azure SQL Managed Instance は、実際のサービスでは未検証です。ヘルスチェック(`checkDatabaseHealth`)は対応範囲が同じで、2017 と 2022 で検証済みです。索引使用状況レポート(`reportIndexUsage`)も対応範囲が同じで、2017 と 2022 で検証済みです。 |
 | サイベース ASE | `sqlapp-core-sybase` | 汎用 Sybase リゾルバー。15.7（`MERGE` と行パージを追加） | SAP ASE 16 画像（16.0 SP03） | IDENTITY の生成されたキーの伝播は、テストされた jTDS バッチ パスで意図的に拒否されます。行パージ（`planMaintenance` / `applyMaintenance`）は 15.7 から有効で、確認したのは jTDS 1.3.1 での 16.0 SP03 だけです。 | 
 | Vertica | `sqlapp-core-vertica` | 7.2, 8.0, 9.0, 11.1.1, 12.0.4, 25.1 | Vertica CE 25.1.0-0 イメージ（`vertica-jdbc:25.3.0-0`）。保持期間に基づくパーティション保守（`DROP_PARTITION` および `MOVE`）を含む | パーティション保守には 25.1 以降（`Vertica25_1`）が必要で、旧バージョンは `UNSUPPORTED`。プロジェクション、セグメンテーション、KSAFE、フレックステーブル、および外部テーブルの作業は延期されたままです。 | 


SQL Serverのリンクサーバーのメタデータと検査付きDROPは2005以降で部分対応です。
2027-01-01にMicrosoft JDBC 14.1.1.0を使い、使い捨ての2017（14.00.3580）と
2025（17.00.5075）で `SqlServerLinkedServerDockerTest` が成功しました。9件の登録を
1クエリで取得すること、複数のログイン対応、XML、引用名、権限、トランザクション拒否、
ローカル・未存在サーバーの保護、明示したログイン対応の削除、バッチ連結を検証しました。
ローカルインスタンスのカタログだけを操作し、外部DBには接続していません。
CREATE/ALTERと資格情報の復元は未対応です。旧SQL Server、2019、2022、Managed Instanceは
この機能では未検証です。Azure SQL DatabaseではDROPを明示的に無効にします。
[範囲と権限](../sqlapp-core-sqlserver/README.md#linked-server-metadata-and-removal)を参照してください。

SQL Serverのテーブル型CREATE/DROPは2008以降で部分対応です。2027-01-01にMicrosoft JDBC
14.1.1.0を使い、使い捨ての2017（14.00.3580）と2025（17.00.5075）で
`SqlServerTableTypeDockerTest` が成功しました。15型の詳細メタデータを2クエリで取得すること、
引用名と絞り込みの再利用、XML/DDL再作成、Unicode/MAX、数値・FLOAT・小数秒精度、IDENTITYと
既定値、権限、未対応のキー・CHECKの判定、依存関係のエラーとロールバックを検証しました。
モデルからのCREATEは索引・キー、CHECK、計算列・メモリ最適化型、別名型・CLR型の列を対象外とし、
高度なケースには完全な定義DDLを明示できます。旧版、2019、2022、Azureはこの機能では
未検証です。[範囲と権限](../sqlapp-core-sqlserver/README.md#table-types)を参照してください。

Azure SQL DatabaseのファイルグループCREATE/DROPはスキップコメントだけを出力します。
JDBCのEngineEdition 5はAzureSqlDatabaseに解決し、2022の機能基準を維持します。
Schema XMLは製品名Azure SQL Databaseと報告されたバージョン番号を記録し、接続なしで
専用Dialectを復元します。古いMicrosoft SQL Server 12のスナップショットは一意に区別
できません。EngineEdition 8（Managed Instance）は通常の
SQL Server動作を維持します。JDBCモックとSQL生成テストで区別を検証し、Azureサービスの
実機には接続していません。メタデータ読取は維持します。
[対応範囲](../sqlapp-core-sqlserver/README.md#empty-filegroup-creation-and-deletion)を参照してください。

SQL Serverの通常の空ファイルグループのCREATE/DROPは、2005以降のTableSpace部分対応です。
2027-01-01にMicrosoft JDBC 14.1.1.0を使い、使い捨ての2017（14.00.3580）と
2025（17.00.5075）で `SqlServerTableSpaceDockerTest` が成功しました。XML再作成、22グループの
詳細メタデータを2クエリで取得すること、reader再利用、既定・読み取り専用・ファイル有無の状態、
権限、古いモデル・非空グループの削除拒否、明示トランザクションでの拒否を検証しました。
物理ファイルの操作と状態変更は生成の対象外です。2005–2016、2019、2022、Azureサービスは
この機能では未検証です。[範囲](../sqlapp-core-sqlserver/README.md#empty-filegroup-creation-and-deletion)を参照してください。

SQL Server の SQL DB ユーザーの CREATE/DROP は 2005 以降で既存ログインへの対応付けまたは
WITHOUT LOGIN と任意の既定スキーマに対応します。2027-01-01 に Microsoft JDBC 14.1.1.0 を
使い、使い捨ての SQL Server 2017（14.00.3580）と 2025（17.00.5075）で
`SqlServerUserDockerTest` が成功しました。単一クエリのメタデータ、認証種別、XML 再作成、
ログイン対応付け、引用名、権限、不可視・孤立したログイン、所有物による削除拒否と
ロールバックを検証しました。それ以前の版、2019、2022、Azure サービスはこの機能では
未検証です。包含・Windows・外部認証の CREATE、サーバーログイン作成と ALTER は対象外です。
[範囲と権限](../sqlapp-core-sqlserver/README.md#database-user-creation-and-deletion)を参照してください。

SQL Server の動的列マスクは 2016 以降でメタデータ・XML・CREATE とマスクのみの ALTER に
対応します。2027-01-01 に Microsoft JDBC 14.1.1.0 を使い、使い捨ての 2017（14.00.3580）と
2025（17.00.5075）で `SqlServerColumnMaskDockerTest` が成功しました。追加・置換・解除、
ALTER ANY MASK と UNMASK、Unicode とアポストロフィを含む置換文字、メタデータ、XML からの
再作成、ロールバックとデータの維持を検証しました。2016、2019、2022、Azure サービスは
この機能では未検証です。同じ列の構造変更と temporal テーブルのマスク差分は対象外です。
[範囲と制限](../sqlapp-core-sqlserver/README.md#dynamic-data-masking)を参照してください。

SQL Server の `SqlType.OPTIMIZE` によるインデックス再編成は、2005 以降の通常のディスクベースの
行ストアテーブルに対応します。2027-01-01 に Microsoft JDBC 14.1.1.0 を使い、使い捨ての
SQL Server 2017（14.00.3580）と 2025（17.00.5075）で
`SqlServerOptimizeTableDockerTest` が成功しました。全件・個別インデックス、LOB 設定、引用、
ALTER 権限、無効・存在しないインデックスとページロック禁止時のネイティブエラー、行の維持を
確認しました。それ以前の版、2019、2022、Azure サービスはこの機能では未検証です。
再編成はロールバックで取り消されず、統計更新とヒープデータページの圧縮も行いません。
[対応範囲と制限](../sqlapp-core-sqlserver/README.md#index-reorganization)を参照してください。

SQL Server のシノニムの CREATE／DROP と参照先の置換は 2005 以降に対応します。
2026-12-30 に使い捨ての 2017／2025 コンテナで `SqlServerSynonymDockerTest` が成功し、
メタデータからの再作成、引用符付きの名前、参照先変更、CREATE 権限不足、
付与済み権限の消失とロールバックを確認しました。この機能では SQL Server
2005～2016、リンクサーバー上の参照先へのアクセス、Azure サービスは実行していません。
[シノニムの対応範囲](../sqlapp-core-sqlserver/README.md#synonyms-sql-server-2005-and-later)を参照してください。

MariaDBのFUNCTION／PROCEDURE権限は10.0以降で読み取り・生成に対応し、
ホストを持たないロールは10.0.5以降が必要です。2026-12-30にConnector/J 4.0.0と
使い捨ての10.0.38・10.5.29・11.4.14・11.8.10・12.1.2サーバーで
`MariadbRoutinePrivilegeDockerTest` が成功しました。ユーザー、ロール、11.4以降のPUBLIC、
付与オプション、GRANT／REVOKEとXML往復、権限不足、メタデータの列単位SELECT権限を確認しました。
ロール導入前の境界は単体テストのみです。パッケージ権限は明示エラーにします。
[ルーチン権限の対応範囲](../sqlapp-core-mariadb/README.md#routine-privileges)を参照してください。

MariaDBの直接のロール所属の読み取りとGRANT／REVOKEは10.0.5以降、既定ロールのメタデータと
明示的な復元は10.1.1以降に対応します（オフラインで10.1を解決する場合はパッチ番号を指定）。
2026-12-30にConnector/J 4.0.0と10.0.38・10.1.48・10.5.29・11.4.14・11.8.10・12.1.2で
`MariadbRoleMemberDockerTest` が成功しました。ロールの入れ子、admin権限の縮小、
既定ロールの復元、XML往復、権限の境界を確認しました。導入直後の正確なパッチ番号は
単体テストのみです。[所属の対応範囲](../sqlapp-core-mariadb/README.md#role-memberships)を参照してください。

MariaDBのテーブル／ビュー・列権限の読み取りとGRANT／REVOKEは10.0以降、ホストを持たない
ロールは10.0.5以降に対応します。2026-12-30にConnector/J 4.0.0と一時コンテナの
10.0.38・10.1.48・10.3.39・10.5.29・11.4.14・11.8.10・12.1.2で
`MariadbTablePrivilegeDockerTest` が成功しました。ユーザー、匿名アカウント、ロール、
11.4以降のPUBLIC、表全体に作用する列の付与オプション、単独の付与オプション、10.3以降の
履歴削除、XML／REVOKE／再GRANT、引用、スキーマ・オブジェクト・列のフィルター、
メタデータの列単位SELECT権限を確認しました。ロール導入前のクエリは単体テストのみです。
[権限の対応範囲](../sqlapp-core-mariadb/README.md#table-view-and-column-privileges)を参照してください。

MariaDBの10.0.5以降のロールメタデータにCREATE／DROP生成を追加しました。
2026-12-30にConnector/J 4.0.0と一時コンテナの10.0.38・10.1.48・10.5.29・
11.4.14・11.8.10・12.1.2で `MariadbRoleDockerTest` が成功しました。
引用したホストを持たない名前、XML／削除／再作成、所属・権限の再生、作成者のadmin付き所属、
重複・存在しないロール、NO_BACKSLASH_ESCAPES、権限の境界を確認しました。
導入直後の正確なパッチ番号は単体テストのみです。
[ロールの作成・削除の対応範囲](../sqlapp-core-mariadb/README.md#role-creation-and-deletion)を参照してください。

MariaDBのユーザーメタデータとCREATE／DROPは10.0以降に対応し、ネイティブパスワード認証の
作成には実行時の資格情報を明示します。2026-12-30にConnector/J 4.0.0と一時コンテナの
10.0.38・10.1.48・10.3.39・10.5.29・11.4.14・11.8.10・12.1.2で
`MariadbUserDockerTest` が成功しました。作成・ログイン、ホストを含む識別と匿名アカウント、
ロールの除外、資格情報なしのXML、削除・再作成、所属・既定ロール・権限の再生、引用、
SQLモード、権限の境界を確認しました。ロール導入前のカタログ処理は単体テストのみです。
認証プラグイン・ポリシーは復元しません。
[ユーザーの対応範囲](../sqlapp-core-mariadb/README.md#user-creation-and-deletion)を参照してください。

MariaDBの10.3以降のシーケンス対応系統で、既存のジェネレーターによる最大1,000件ずつの
一括取得を有効にしました。2026-12-30にConnector/J 4.0.0と一時コンテナの10.3.39・
10.5.29・11.4.14・11.8.10・12.1.2で `MariadbSequenceBatchDockerTest` が成功しました。
再帰を無効にした状態で、順序を保った実際の採番値、複数クエリへの分割、正負の増分、CYCLE、
枯渇、大きな値、ロールバック、存在しないオブジェクト、権限、並行呼び出しを確認しました。
10.3初期の境界と数値マッピングの派生系統は単体テストのみです。連続範囲や欠番なしは保証しません。
レプリケーション・フェイルオーバー構成では未検証です。
[一括取得の対応範囲](../sqlapp-core-mariadb/README.md#sequence-batch-fetch)を参照してください。

MariaDBのTABLE_REPLACEは10.6.1以降で、外部キー・トリガーのない同一スキーマ内の既存の
永続・非パーティションInnoDB表に対応します。2026-12-30にConnector/J 4.0.0と一時コンテナの
10.6.28・11.4.14・11.8.10・12.1.2で `MariadbTablePublicationLifecycleDockerTest` が成功しました。
10.6.28ではlower_case_table_names=1も検証し、10.5.29では拒否を確認しました。
ネイティブ複製・交換、識別・構造の変更、依存関係、権限、一時表の隠蔽、トランザクション、
クエリ数、競合、証拠の保持を確認しました。10.6／12.1では通常の転送コマンドで
コピー・検証・公開・後処理が完了し、意図的なコピー失敗後に元の表を保持することも確認しました。
導入直後の正確なパッチ番号は単体テストのみで、クラッシュ・レプリケーション・フェイルオーバーは未検証です。
公開は表単位で、書き込みとDDLの外部調整が必要です。
[必要権限と制限](../sqlapp-core-mariadb/README.md#verified-table-replacement)を参照してください。

MariaDBの明示的な索引保守は10.5以降の永続・非パーティションInnoDB表を再構築し、
索引ごとの断片化率は推測しません。2026-12-30にMariadbIndexMaintenanceDockerTestが
Connector/J 4.0.0とローカルの10.5.29、11.4.14、11.8.10、12.1.2、および10.5.29の
lower_case_table_names=1で成功しました。通常の計画・承認済み適用、ネイティブ定義とデータの
保持、表ごとに1回の処理、権限、オフライン許可、一時表、ロックとタイムアウト、ID、
一括カタログクエリ数を確認しました。厳密な10.5.0境界は単体テストのみで、クラッシュ、
レプリケーション、フェイルオーバーは未検証です。
[対応範囲と外部DDLの調整](gradle-plugin/index-maintenance.md#mariadb)を参照してください。

MariaDBのパッケージ読み取り・再作成は10.3.5以降のOracleモードに対応し、11.4以降は
SQL/PSMにも対応します。2026-12-30にMariadbPackageLifecycleDockerTestが
Connector/J 4.0.0とローカルの10.3.39、10.5.29、11.4.14、11.8.10、12.1.2で成功しました。
11.4以降の両モード、引用が必要な日本語名、XMLとコンテキストの復元、非公開変数の初期化、
仕様・本体の置換、権限、一括クエリ数を確認しました。追加の12.1.2テストでは、
ネイティブクライアントで作成したlatin1の定義をUTF-8のJDBC経由で再作成し、
既存トランザクションの拒否と照合順序の不一致も検証しました。厳密な導入パッチは単体テストのみです。
DDLは非トランザクショナルで、クラッシュ、レプリケーション、フェイルオーバーは未検証です。
既存のMySQL 5.7／8.4のコンテキスト付き再作成テストも成功しました。
[利用方法と再適用の制限](../sqlapp-core-mariadb/README.md#packages-and-package-bodies)を参照してください。

### SQL Serverの別名型の検証 {#sql-server-alias-type-verification}

SQL Server 2005以降で通常のスカラー別名型をDomainとして読み、共有モデルから
ネイティブのCREATE TYPE FROMとDROP TYPEを生成します。数値精度/スケール、Unicodeの
文字長、MAX、NULL可否、2008以降の小数秒精度をXMLで保持します。ネイティブ基底型名で
古いLOB型を区別します。結合した読取は2005のカタログ列を使い、システム型/CLR型/テーブル型を
除外し、別名型ごとのクエリは発行しません。古いDEFAULT/RULEの存在を保持し、自動再作成を
拒否します。生成するCREATE操作内で文字型の照合順序と接続先DBの一致を確認します。
Column.setDomainで列の参照を明示できますが、既存の列メタデータリーダーには
別名型の自動バインドを追加していません。

作成にはDBのCREATE TYPE権限とスキーマのALTER権限、削除には型のCONTROLまたは
スキーマのALTER権限が必要で、依存する列があればネイティブの削除は拒否されます。
REFERENCES権限と明示的な所有者の上書きは別途DDLで設定してください。生成はSQLを実行せず、
呼び出し側のDB、autocommit、トランザクションを変更しません。ALTER/置換、CLR型/テーブル型の
ライフサイクル、依存の自動削除は対象外です。SQL Server 2000、依存関係、共有形式は
変わりません。修正後のメタデータ/フィンガープリントを再取得してください。
[アップグレード時の注意](upgrading.md#sql-server-alias-types)と[対応範囲と使用方法](../sqlapp-core-sqlserver/README.md#alias-data-types)を参照してください。

2027-01-01に、所有するSQL Server 2017（JDBC報告値14.00.3580）、2025（17.00.5075）、
大小文字を区別する2025のDBで、JDBC 14.1.1.0を使ったSqlServerAliasTypesDockerTestの
3ケースが成功しました。各ケースで32種類のネイティブ別名型定義を読み、XMLから再作成して、
基底型、バイト長、精度、スケール、NULL可否、照合順序を比較しました。数値、Unicode、MAX、
バイナリ、古いLOB、ゼロの小数秒精度を含む日時型、引用が必要な名前とドットのある生の名前、
1クエリの読取、バインドするスキーマ/名前フィルター、DEFAULT/RULEの拒否、共有モデルの
列での利用とINSERT、依存中のネイティブ削除拒否、型を作らない照合順序不一致、最小/不足権限、
呼び出し側ロールバックを検証しました。使い捨てLinuxコンテナをループバックに公開し、
再利用せず、外部・本番DBには接続していません。この機能についてSQL Server 2005～2016、
2019、2022、ネイティブWindows、CLR、Azureは実行していません。版境界は単体テストで確認しています。

### SQL Serverの統計更新の検証 {#sql-server-statistics-verification}

SQL Server 2005以降で、テーブル単位の `SqlType.ANALYZE` から引用済みの
`UPDATE STATISTICS` 文を生成し、既定ではサーバー既定のサンプリングを使います。
SQL Server用ファクトリでは既存の統計/インデックス名とFULLSCAN、SAMPLE PERCENT/ROWS、
RESAMPLEを任意に指定できます。百分率は0〜100の整数、件数は非負の64ビット整数です。
指定名ごとにSqlOperationを入力順で返し、まとめて実行する際の
部分的な失敗への対応は呼び出し側が管理します。サンプリング値を検証し、方式を1つに限定して
設定の競合を防ぎます。サンプル件数は概数で、RESAMPLEでは全行を読むことがあります。
SQL生成はSQLの実行、Tableモデルの変更、呼び出し側トランザクションの管理を行いません。
接続先DBは呼び出し側が選択し、catalogNameは出力しません。対象テーブルのALTER権限が必要で、
指定した統計が存在しない場合を含め、ネイティブのエラーを呼び出し側に伝えます。
インデックス付きビュー、パーティション設定、MAXDOP、サンプリング率の永続化、自動スケジュールは
この入口の対象外です。SQL Server 2000、共有API/形式、版解決は変わりません。[対応範囲と使用方法](../sqlapp-core-sqlserver/README.md#table-statistics)
と[Microsoftの仕様](https://learn.microsoft.com/en-us/sql/t-sql/statements/update-statistics-transact-sql)を参照してください。

2027-01-01に、所有するSQL Server 2017（JDBC報告値14.00.3580）、2025（17.00.5075）、
大小文字を区別する2025のDBで、JDBC 14.1.1.0を使ったSqlServerAnalyzeTableDockerTestの
基本動作の3ケースが成功しました。自動統計更新を無効にした状態で、生成SQLによってインデックス統計と
列統計の行数が更新され、変更カウンターがゼロになることを確認しました。引用が必要なUnicode名、
別スキーマの同名テーブルへの影響がないこと、権限不足と明示的なALTER権限、モデル、autocommit、
現在のDBが変わらないことも検証しました。使い捨てLinuxコンテナをループバックに公開し、
再利用せず、外部・本番DBには接続していません。この機能についてSQL Server 2005～2016、
2019、2022、ネイティブWindows、Azureサービスは実行していません。版境界は単体テストで確認しています。

同じ実行で、これらの版を対象に任意設定の3ケースも成功しました（合計6ケース）。
選択した統計だけが更新され、未選択の統計は古いままであること、複数指定を入力順で実行すること、
全件走査の履歴がある統計にFULLSCANとRESAMPLEを実行すると全行を読むこと、
SAMPLE PERCENT/ROWSでサンプル統計を取得できることを確認しました。存在しない統計名は
ネイティブのエラーになりました。50,100行に対して20パーセントと5,000行を指定したところ、
実際のサンプルはどちらも2017で19,453行、2025で19,662行でした。指定件数は厳密な上限では
ありません。最初の20.5パーセントの試行は両版とも構文エラーになったため、公開APIは百分率を
整数に限定し、範囲外の値をSQL生成前に拒否します。

### SQL Serverのルーチン権限の検証 {#sql-server-routine-permission-verification}

SQL Server 2005以降のT-SQLプロシージャ/スカラー/インライン/複数文の関数の明示的な権限を、
結合した1クエリでRoutinePrivilegeへ読み取ります。同じ行をObjectPrivilegeには重複して
返しません。共通の権限生成と接続APIでGRANT/DENY/REVOKE、元の付与者、再付与の可否、
明示的なCASCADE、対象種別の検査、呼び出し側トランザクションに対応します。
ネイティブのメタデータ可視性に従い、再適用前にプリンシパル/ルーチンと付与者の権限を
用意する必要があります。CLR/拡張ルーチン、テーブル値関数の列例外、新しい権限名、
付与連鎖の自動計画は生成対象外です。SQL Server 2000と共有XML/YAML形式は変わりません。
[対応範囲と権限](../sqlapp-core-sqlserver/README.md#routine-permissions)を参照してください。

2026-12-31に、SQL Server 2017（JDBC報告値14.00.3580）、2025（17.00.5075）、
大小文字を区別する2025のDBで、JDBC 14.1.1.0を使った新しいルーチンのDocker 3ケースが
成功しました。プロシージャ実行、スカラー/2種類のテーブル値関数、GRANT/DENY/REVOKE、
ロールへの付与、付与者/再付与オプション、権限の連鎖と明示的CASCADE、1クエリの読取、
スキーマ/名前の絞り込み、ObjectPrivilegeとの重複がないこと、ルーチン再作成後のXML再適用、
最小/不足権限、範囲/DB不一致の拒否、呼び出し側ロールバックを確認しました。
既存のテーブル/列権限の3ケースも成功しています。所有する使い捨てLinuxコンテナを
ループバックに公開し、再利用せず、外部・本番DBには接続していません。この機能について
SQL Server 2005～2016、2019、2022、ネイティブWindows、CLRルーチン、
Azureサービスは実行していません。

### SQL Serverのオブジェクト・列権限の検証 {#sql-server-object-and-column-permission-verification}

SQL Server 2005以降で明示的なオブジェクト/列権限を分けて読み取り、資料に明示した
テーブル/ビュー権限をGRANT・DENY・REVOKEで生成します。列例外、再付与の可否、元の
付与者を含めて保持します。OBJECT_TYPEを保持し、非対応の対象種別/権限名と非表示の
付与者には明示的な対応が必要です。各リーダーは修正した条件で1クエリを使います。
実行APIは現在のDBと対象種別を確認し、トランザクションを保ち、CASCADEを暗黙に使いません。
メタデータ可視性はネイティブに従い、固定ロールや継承した権限を展開しません。
付与者の権限を先に整え、オブジェクト権限の後に列権限を再適用してください。
SQL Server 2000と共有XML/YAML形式は変わりません。
[対応する権限名・必要権限・制限](../sqlapp-core-sqlserver/README.md#table-view-and-column-permissions)を参照してください。

2026-12-31に、SQL Server 2017（JDBC報告値14.00.3580）、2025（17.00.5075）、
大小文字を区別する2025のDBで、JDBC 14.1.1.0を使ったDocker 3ケースが成功しました。
テーブル/ビューと列の状態、列のREVOKE例外、テーブルDENYと列GRANTの組合せ、
付与者と再付与オプション、連鎖した再付与、明示的なCASCADE、各リーダー1クエリ、
スキーマ/名前の絞り込み、引用が必要なUnicode名、制限付きアカウント、オブジェクトを
再作成した後のXML再適用、呼び出し側ロールバックを確認しました。所有する使い捨て
Linuxコンテナをループバックに公開し、再利用せず、外部・本番DBには接続していません。
この機能についてSQL Server 2005～2016、2019、2022、ネイティブWindows、
Azureサービスは実行していません。

### SQL Serverのロール所属の検証 {#sql-server-role-membership-verification}

SQL Server 2012以降で、ユーザー/ロールへの直接の所属を読み取り、
ALTER ROLE ADD/DROP MEMBERで生成します。リーダーは結合した1クエリとネイティブの
メタデータ可視性を維持し、接続を受け取るAPIはトランザクションを保って現在のDBを確認します。
変更するのは指定した所属だけです。固定ロールへの所属はネイティブの権限に従い、publicは
暗黙的な所属です。ADMIN/既定ロールのフラグと任意の所属specificsはエラーにします。
プリンシパルは事前に存在する必要があり、サーバーロールへの所属・権限付与・所属集合全体の
自動同期は対象外です。SQL Server 2000～2008/R2の従来の読取経路は維持します。
[使用例・権限・制限](../sqlapp-core-sqlserver/README.md#database-role-membership)を参照してください。

2026-12-31に、SQL Server 2017（JDBC報告値14.00.3580）、2025（17.00.5075）、
大小文字を区別する2025のDBで、所属のDocker 3ケースすべてが成功しました。JDBC 14.1.1.0を
使用し、ユーザー/入れ子ロールの所属、実効権限の継承、XMLからのロール作成後の所属再適用、
1クエリのメタデータ取得と絞り込み、直接権限と他の所属の維持、最小限のALTER権限と
固定ロールの制限、不正/循環/存在しないプリンシパル、DB不一致の拒否、追加/解除の
呼び出し側ロールバックを確認しました。所有する使い捨てLinuxコンテナをループバックに
公開し、再利用せず、外部・本番DBには接続していません。この機能についてSQL Server
2012～2016、2019、2022、ネイティブWindowsサーバー、Azureサービスは実行していません。

### SQL ServerのDBロールの検証 {#sql-server-database-role-verification}

SQL Server 2005以降の通常のユーザー定義DBロールに、メタデータとオブジェクト単位の
CREATE/DROPで対応します。所有者名をXML経由で保持し、移行元のプリンシパルIDは再利用しません。
SqlServerRoles APIは移行先DBを確認し、呼び出し側のトランザクションを維持します。
ネイティブのメタデータ可視性と、CREATE ROLE・所有者指定・DROPの権限が適用されます。
固定DBロール/publicは保護し、アプリケーションロールは読取のみで、その作成・削除と
サーバーロールは対象外です。ロール所属・権限付与・変更・拡張プロパティは別に扱います。
SQL Server 2000の従来動作を維持し、共有XML/YAML形式とリゾルバーは変更しません。
[対応範囲と権限](../sqlapp-core-sqlserver/README.md#database-role-creation-and-deletion)を参照してください。

2026-12-31に、SQL Server 2017（JDBC報告値14.00.3580）と2025（17.00.5075）の
使い捨てDockerで3ケースすべて成功しました。14.1.1.jre11-preview依存から解決された
JDBC 14.1.1.0を使用しています。所有者/XML再作成、Unicode・角括弧・ドットを含む名前、
2025の大小文字を区別するDB、1クエリのメタデータ取得、制限付き・最小権限のアカウント、
所属メンバーや所有リソースのあるロールのDROP拒否、固定/アプリケーションロールの保護、
接続先DB不一致の拒否、CREATEとDROPの呼び出し側ロールバックを確認しました。
所有する使い捨てLinuxコンテナをループバックに公開し、再利用せず、外部・本番DBには
接続していません。この機能についてSQL Server 2005～2016、2019、2022、
ネイティブWindowsサーバー、Azureサービスは実行していません。

### MySQL一般表領域の検証 {#mysql-general-tablespace-verification}

一般InnoDB表領域は5.7.6以降、暗号化は8.0.13以降、拡張増分は8.0.23以降に対応します。
8.0.3のカタログ名変更とこれらの境界は、数値型TINYINT(1)版を含むリゾルバー/SQLテストで
確認します。メタデータは表領域とデータファイルを1クエリで取得し、大小文字を区別する名前と
物理属性をXML経由で保持します。読み取りにはPROCESS、オブジェクト単位のCREATE/DROPには
CREATE TABLESPACE権限が必要です。暗号化には設定済みのキーリングと該当する暗号化権限も
必要です。[使用例と再作成の制限](../sqlapp-core-mysql/README.md#general-innodb-tablespaces)を参照してください。
システム・辞書・Undo・一時・file-per-table表領域とテーブル配置は今回の拡張の対象外です。
移行元と移行先のInnoDBページサイズの一致が必要です。
Aurora MySQL、MariaDB、TiDB、OceanBaseには今回の実装を継承させません。

2026-12-31に、Connector/J 26.10.0と使い捨てDockerのMySQL 5.7.44、8.0.11、
8.0.46、8.4.13、9.7.4で検証が成功しました。8ケースで通常/圧縮表領域、両方のSQL
エスケープモード、8.4のlower_case_table_names=1での大小文字の区別、XML再作成、
メタデータ取得が1クエリであること、権限不足、重複/存在しない/非空の表領域、
トランザクション・文字コード・ページサイズの検査、所有するテスト用キーリングを使った
8.0の暗号化表領域の再作成、5.6.51が非対応のままであることを確認しました。
すべて16 KiBのInnoDBページを使う使い捨てLinuxコンテナです。5.7.6、8.0.0～8.0.3、
8.0.13、8.0.23そのもの、ほかのネイティブなページサイズ、Windowsサーバー、
8.4/9での暗号化表領域は実行していません。外部・本番DBには接続していません。

### MySQLユーザー作成・削除の検証 {#mysql-user-provisioning-verification}

2026-12-31に、所有する使い捨てコンテナのMySQL 5.6.51、5.7.44、8.0.46、8.4.13、
9.7.4で、Connector/J 26.10.0によるアカウントのCREATE/DROPを検証しました。
5.6.4の境界はリゾルバーと単体テストでの確認であり、その版のコンテナ検証ではありません。
ホストを明示したアカウントと匿名アカウント、Unicode・引用符・バックスラッシュ、
SQLモードに応じたパスワードのエスケープ、ログイン成功と誤パスワードの失敗、
認証情報を含めないメタデータ/XML、重複・存在しないアカウント、管理権限不足を確認しています。
各イメージの設定に従い、MySQL 5.xはmysql_native_password、8.x/9.xは
caching_sha2_passwordを使いました。生成処理がプラグインを選ぶことはありません。
外部認証、運用DB、派生製品での作成・削除は実行していません。
[必要権限と制限](../sqlapp-core-mysql/README.md#user-creation-and-deletion)を参照してください。

### MySQL索引メンテナンスの検証 {#mysql-index-maintenance-verification}

MySQL 5.7以降では、既存のメンテナンス計画・適用フローで明示的にInnoDB表全体をREBUILDできます。
2026-12-31に、使い捨てローカルコンテナの5.7.44、8.0.46、8.4.13、9.7.4と
Connector/J 26.10.0で検証しました。5.7.44と8.4.13はlower_case_table_names=1でも確認し、
5.7.0の境界は単体テストで確認しています。オンラインの要求でロックを強めて再試行せず、
オフライン実行には明示的な許可が必要です。対応する識別子形式の永続・非パーティションInnoDB表だけを
対象にします。必要権限、暗黙のコミット、楽観的なID検査、未対応の圧縮名形式は
[MySQLメンテナンスの対応範囲](gradle-plugin/index-maintenance.md#mysql)を参照してください。
MariaDBは専用実装を維持し、Aurora MySQL、TiDB、OceanBaseでは有効にしません。
外部DB、クラッシュ、レプリケーション、フェイルオーバーは検証していません。

### MySQLの検証付き公開 {#mysql-verified-publication}

MySQLのTABLE_REPLACEは8.0.3以降で、既存のJDBC_DIRECTのレビュー・コピー・検証・公開ジャーナルを
使います。2026-12-31に、使い捨てコンテナの8.0.11、8.0.46、8.4.13、9.7.4と
Connector/J 26.10.0で検証しました。8.4.13のlower_case_table_names=1と、5.7.44での拒否も確認し、
8.0.3自体はリゾルバーと単体テストだけの確認です。8.0.11、8.0.46、9.7.4では転送全体の実行、
コピー失敗時の保持、公開応答喪失時のUNCERTAINジャーナル/IDの保持が成功しました。
表単位の公開と削除、ID変化、外部DDLによる不確実性、
協調・メタデータロック、直接のメタデータ権限、CHECK/FK/トリガー・同名一時表の拒否、
手動/XAトランザクション、セッション設定の復元を確認しています。ネイティブの状態確認には
Connector/Jへのunwrapが必要で、Performance Schemaのトランザクション監視は使いません。
公開は表単位で、外部の書き込みとDDLの調整が必要です。クラッシュ、レプリケーション、
フェイルオーバー、マネージド派生製品は実行していません。
[必要権限、名前、復旧の制限](../sqlapp-core-mysql/README.md#verified-table-replacement)を参照してください。

## YSQL 完了スコープ {#ysql-completion-scope}

通常のリレーショナル メタデータ/再作成および COPY/UPSERT 移行スコープは、2 つの固定 YSQL 11/15 ベースラインで実装および検証されます。最小限の Java エントリ ポイント、バージョン固有の動作テーブル、トランザクションの所有権と制限には、[統合YSQLガイド](../sqlapp-core-yugabyte/README.md) を使用します。再現可能なエンジン固有のコマンドには [統合ガイド](../sqlapp-core-dialect-test/README.md#yugabytedb-ysql-compatibility) を使用します。

最新の完全な実装実行は、2,738 の通常テスト (オプションの外部 YSQL スキップ 1 つ)、各 YSQL ベースラインの 62 ケース、および Yugabyte アセンブリに合格しました。 [スキーマ全体の受け入れ記録](compatibility-history.md#whole-schema-and-data-acceptance-on-ysql) には、その正確なコマンドとチェックが含まれています。以下のセクションには、過去のバッチ証拠が保存されています。古いカウントは、この最終スコープに置き換わることはありません。その後のドキュメントの統合は、オフライン チェッカー (654 ローカル リンクと 59 到達可能ページ)、その 4 つの単体テスト、および 2 つのモジュール README 内の 11 追加ローカル リンクに合格しました。 YSQL README Java サンプルは、既存の core/PostgreSQL/Yugabyte クラスに対して Java 21 でコンパイルされました。変更されていないデータベースのテストは繰り返されませんでした。本番データベースや外部データベースにはアクセスしませんでした。

この完了要求には、YCQL、任意の循環依存関係の再構築、自動オーナー/ACL リプレイ、シーケンスのライブ ポジション マイグレーション、マルチノード フェイルオーバー、およびパフォーマンス認定は含まれません。その後、プレースメント メタデータ/CREATE が追加されました。 [その範囲](compatibility-history.md#ysql-placement-metadata-and-create-ddl)を参照してください。これらには、個別に範囲を定めた作業と証拠が必要になります。すべての PostgreSQL 機能またはすべての YugabyteDB リリースがサポートされるという意味ではありません。

## 現在の検証ビルドの JDBC バージョン {#jdbc-versions-in-the-current-verification-build}

これらは、現在のチェックアウトにおけるテストまたは実装の依存関係です。これらは、アプリケーションがこれらのバージョンを正確に使用しなければならないという宣言ではありません。

 | データベース | 現在のビルド/テスト構成で使用される JDBC 依存関係 | 
|---|---|
| ClickHouse | `com.clickhouse:clickhouse-jdbc:0.9.8:all`を明示実行の統合テストだけで使用。アプリケーションはドライバーを用意する |
| Databricks | `com.databricks:databricks-jdbc:3.3.3`を明示実行の統合テストだけで使用。アプリケーションはドライバーを用意する |
 | DuckDB | `org.duckdb:duckdb_jdbc:2.0.0.1` | 
 | Firebird | Dialect統合テストにおける Jaybird `6.0.5`。Dialect成果物は現在 `5.0.6.java11` を使用しています | 
 | HSQLDB | `org.hsqldb:hsqldb:2.7.4` | 
 | インフォミックス | `com.ibm.informix:jdbc:15.0.1.2` | 
 | Db2 | `com.ibm.db2:jcc:12.1.4.0` | 
 | MariaDB | `org.mariadb.jdbc:mariadb-java-client:3.5.9` |
 | MySQL | `com.mysql:mysql-connector-j:9.7.0` | 
 | Oracle | `com.oracle.database.jdbc:ojdbc11:23.26.2.0.0` | 
 | PostgreSQL | `org.postgresql:postgresql:42.7.11` | 
 | SAP HANA | `com.sap.cloud.db.jdbc:ngdbc:2.29.7` | 
 | Cloud Spanner | `com.google.cloud:google-cloud-spanner-jdbc:2.41.0` | 
 | Google BigQuery | `com.google.cloud:google-cloud-bigquery-jdbc:1.13.1` | 
 | SQLite | `org.xerial:sqlite-jdbc:3.53.1.0` | 
 | SQL Server | 統合テストの宣言はMicrosoft JDBC `13.4.0.jre11`です。ロール検証ではDialect依存から `14.1.1.jre11-preview` に解決されます |
 | サイベース ASE | 統合テストでの jTDS `1.3.1` | 
 | Vertica | `com.vertica.jdbc:vertica-jdbc:25.3.0-0` | 

この表にないドライバーは、データベース ベンダーまたは適切な互換性のあるディストリビューションから提供される必要があります。依存関係範囲のガイダンスについては、[公開された成果物と依存関係の選択](artifacts.md) を参照してください。

## 機能固有の互換性 {#feature-specific-compatibility}

データベース マトリックスは、すべての sqlapp 機能が同じ範囲をカバーすることを意味するものではありません。高度な操作を使用する前に、次の重点的な参考資料を参照してください。

- [バルク挿入および移行プロバイダーのマトリックス](data/bulk-insert.md)
- [Dialect 拡張機能の検証と制限事項](development/dialect-enhancement-continuation.md)
- [Schemaの視点](schema/viewpoints.md)
- [Gradle プラグイン タスク ガイド](gradle-plugin/README.md)

生成されたキーの処理、セットベースの移行、メタデータ カタログ、一時テーブル、UPSERT 構文、およびリース ストレージの互換性境界は、基本的なDialect解決よりも狭いです。

## リリース検証の期待 {#release-verification-expectations}

公開された各リリースについて:

1. 変更されたDialectモジュールごとに単体テストを実行します。
2. 必要な環境が利用可能な場合は、変更されたデータベースに対して実エンジン統合スイートを実行します。
3. テストされたすべてのサーバー イメージと JDBC ドライバーをリリース ノートに記録します。
4. 実行されなかった構成済みのスイートを特定します。
5. 新しいサーバーが最新の既知のDialectにフォールバックするという理由だけで、サポートされているバージョンの主張を拡大しないでください。

実稼働ユーザーは、実稼働で使用されているサーバーおよび JDBC ドライバーのバージョンと正確に一致する非実稼働インスタンスに対して、メタデータのエクスポートと生成された DDL を検証する必要があります。

## Symfowareの移行 {#symfoware-transition}

レガシー `sqlapp-core-symfoware` 成果物とパブリック Java パッケージは削除されました。ネイティブ インターフェイス データベースはサポートされなくなりました。これは、古い成果物またはクラスの利用者にとって重大な変更です。

Symfoware Server (Postgres) は、`PostgreSQL` を報告する互換性のある JDBC 接続を通じて `sqlapp-core-postgres` を使用し、`DatabaseMetaData` で実際の PostgreSQL エンジンのメジャー/マイナー バージョンを報告します。 PostgreSQL 解像度、メタデータリーダー、および SQL ファクトリーを再利用します。 PostgreSQL エンジンのバージョンを Symfoware 製品リリース (V12.x など) に置き換えないでください。ベア `Symfoware` は、ネイティブ インターフェイスと Postgres インターフェイスを安全に区別できないため、PostgreSQL エイリアスではありません。

ベンダー ドライバの識別、拡張機能、権限、スキーマの再作成可能性、および移行操作は、Symfoware に対して未検証のままです。この移行には実際の Symfoware サーバーは使用されませんでした。使用する前に、ターゲット サーバーとドライバーの組み合わせを確認してください。 PostgreSQL 単体テストでは、ベンダー互換性は確立されません。

## Derby Dialectを削除 {#removed-derby-dialect}

`sqlapp-core-derby`(パブリック Java パッケージを含む)は、ビルドも公開もされなくなりました。この成果物やクラスを使うアプリケーションにとっては互換性のない変更です。Derby は、移行元を含め、ソースとしてもターゲットとしてもサポートしません。Derby が必要な場合は、以前の sqlapp リリースを使用してください。

HiRDB も同じ変更で削除しましたが、その後、HiRDB Version 10 だけを対象とする実験的な `sqlapp-core-hirdb` モジュールとして復活しました。ローカルの HiRDB 10-00 / Type4 JDBC 10-00 で Transform VIEW/TABLE/INCREMENTAL を含めて検証済みです。上の表と [HiRDB Dialect](../sqlapp-core-hirdb/README.md) を参照してください。

不明な製品に対する一般的なリゾルバー フォールバックは変更されていません。一般的なDialectを受け取っても、削除されたデータベースのサポートは確立されません。データベース固有の移行 SQL を生成または実行するためにそのフォールバックを使用しないでください。

## 変更履歴 {#change-history}

日付付きの実装・検証の記録は[互換性とデータベース検証の履歴](compatibility-history.md)に移しました。
各項目は記録した時点の状態で、後の項目で置き換えられている場合があります。

SQL Serverのステージング後の行置換は2005以降に対応します。2027-01-01に使い捨ての
SQL Server 2017と2025でSqlServerAtomicTableReplacementDockerTestが成功しました。
空テーブルへの書き込みの排他、トランザクションのロールバック、RLS・temporal・indexed viewの
拒否、JDBC_BATCH・ネイティブbulkによる関連テーブルの置換と制約違反時のロールバックを
検証しました。旧バージョン、2019、2022、Managed Instanceは未検証で、Azure SQL Databaseは
有効にしていません。[範囲と権限](../sqlapp-core-sqlserver/README.md#sql-server-staged-row-replacement)を
参照してください。
