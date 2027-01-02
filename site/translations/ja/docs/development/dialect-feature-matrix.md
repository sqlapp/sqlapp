# Dialect 機能一覧 {#dialect-feature-matrix}

[開発一覧](README.md) · [互換性マトリクス](../compatibility.md)

PostgreSQL を基準に、各 Dialect モジュールが実装している機能をまとめた一覧です。示しているのは「コードがあるか」です。対応サーバーバージョンと実機での検証状況は[互換性マトリクス](../compatibility.md)にあり、ここでの `OK` は実機で検証済みという意味ではありません。

## 表の見方 {#how-to-read-the-tables}

| 記号 | 意味 |
|---|---|
| `OK` | 実装済み。スキーマオブジェクトでは、メタデータの読み取りと DDL 生成（権限では `GRANT`）の両方がある。 |
| `Partial` | 一部だけ実装。表の下の注を参照。 |
| `Read` | メタデータの読み取りだけ。DDL 生成はない。 |
| `Gen` | SQL 生成だけ。メタデータの読み取りはない。 |
| `TODO` | 未開発。DB に機能または相当するものがある、あるいは製品側に妨げるものがない。 |
| `N/A` | サポートできない。DB に機能がない。 |
| `—` | 不要。表の下の注を参照。 |
| `?` | DB に機能があるか、または継承したコードがその DB で動くかが不明。 |

実装済みの記号は、2026-12-26 にコンパイル済みの作業ツリーから取得しました。各モジュールの最新の Dialect クラスを読み込み、カタログリーダー、SQL ファクトリ、保守機能のファクトリ、サービスプロバイダーを DB 接続なしで列挙しています。必ず例外を投げるファクトリは数えていません。パーティション定義の列と、注で説明しているセルは、ソースとモジュールの README から手作業で設定しました。`TODO` と `N/A` の区別は製品知識による判断で、各ベンダーのマニュアルとは照合していません。作業を計画する前にマニュアルを確認してください。

作業ツリーには未コミットの作業があり、それも含めています。対象は、openGauss のシノニム・Transform・SCD2 スナップショット・採番カウンター、OceanBase のパーティション保守と行パージ、スロークエリレポートです。古いサーバーバージョンでは、最新の Dialect クラスより対応範囲が狭いことがあります。

2026-12-29 のソース確認で、openGauss のパッケージを `OK` に修正しました。上記のコンパイル済みコードからの一覧取得は再実行していません。

2026-12-30 に SQL Server 2005 以降の CREATE・DROP・参照先の置換を追加し、SQL Server のシノニムを `OK` に更新しました。[モジュールの対応範囲と制限](../../sqlapp-core-sqlserver/README.md#synonyms-sql-server-2005-and-later)を参照してください。このオブジェクトは集計対象外です。

## 集計 {#summary}

記号ごとの機能数です。「PostgreSQL にないオブジェクト」の表は含みません。`N/A` には `—` を含みます。機能は PostgreSQL 側から選んでいるため、この数は Dialect の品質を示すものではありません。

| Dialect | OK | Partial / Read / Gen | TODO | N/A | ? |
|---|--:|--:|--:|--:|--:|
| **PostgreSQL** | 49 | 0 | 0 | 1 | 0 |
| Aurora PostgreSQL | 40 | 7 | 2 | 1 | 0 |
| AlloyDB | 49 | 0 | 0 | 1 | 0 |
| EDB EPAS | 49 | 0 | 0 | 1 | 0 |
| YugabyteDB | 44 | 0 | 2 | 3 | 1 |
| CockroachDB | 23 | 0 | 18 | 6 | 3 |
| openGauss | 39 | 3 | 7 | 0 | 1 |
| Oracle | 37 | 7 | 0 | 6 | 0 |
| SQL Server | 43 | 2 | 0 | 5 | 0 |
| Db2 LUW | 41 | 1 | 0 | 8 | 0 |
| Db2 for z/OS | 22 | 0 | 22 | 6 | 0 |
| Db2 for i | 26 | 0 | 14 | 10 | 0 |
| MySQL | 38 | 0 | 0 | 12 | 0 |
| Aurora MySQL | 28 | 6 | 4 | 12 | 0 |
| MariaDB | 39 | 0 | 0 | 11 | 0 |
| TiDB | 28 | 7 | 0 | 15 | 0 |
| OceanBase (MySQL) | 33 | 1 | 6 | 10 | 0 |
| SAP HANA | 37 | 0 | 1 | 12 | 0 |
| Informix | 40 | 1 | 0 | 8 | 1 |
| SAP ASE | 29 | 5 | 9 | 7 | 0 |
| Firebird | 33 | 1 | 0 | 16 | 0 |
| HiRDB | 17 | 2 | 15 | 13 | 3 |
| Vertica | 28 | 4 | 0 | 18 | 0 |
| ClickHouse | 17 | 4 | 5 | 24 | 0 |
| Databricks | 14 | 0 | 15 | 20 | 1 |
| Dr.Sum | 4 | 0 | 6 | 20 | 20 |
| Cloud Spanner | 16 | 0 | 6 | 26 | 2 |
| Phoenix | 11 | 2 | 4 | 33 | 0 |
| H2 | 29 | 0 | 0 | 21 | 0 |
| HSQLDB | 32 | 0 | 0 | 18 | 0 |
| SQLite | 22 | 0 | 0 | 28 | 0 |
| DuckDB | 25 | 0 | 0 | 25 | 0 |
| Access (MDB) | 10 | 0 | 0 | 40 | 0 |

## テーブルと制約 {#tables-and-constraints}

| Dialect | テーブル | 差分ALTER | 索引 | PK / UNIQUE | 外部キー | CHECK | EXCLUDE | パーティション定義 | 一時表 |
|---|:-:|:-:|:-:|:-:|:-:|:-:|:-:|:-:|:-:|
| **PostgreSQL** | OK | OK | OK | OK | OK | OK | OK | OK | OK |
| Aurora PostgreSQL | OK | OK | OK | OK | OK | OK | OK | OK | OK |
| AlloyDB | OK | OK | OK | OK | OK | OK | OK | OK | OK |
| EDB EPAS | OK | OK | OK | OK | OK | OK | OK | OK | OK |
| YugabyteDB | OK | OK | OK | OK | OK | OK | N/A | OK | OK |
| CockroachDB | OK | OK | OK | OK | OK | OK | N/A | TODO | OK |
| openGauss | OK | OK | OK | OK | OK | OK | ? | OK | OK |
| Oracle | OK | OK | OK | OK | OK | OK | N/A | OK | OK |
| SQL Server | OK | OK | OK | OK | OK | OK | N/A | OK | OK |
| Db2 LUW | OK | OK | OK | OK | OK | OK | N/A | OK | OK |
| Db2 for z/OS | OK | OK | OK | OK | OK | OK | N/A | OK | TODO |
| Db2 for i | OK | OK | OK | OK | OK | OK | N/A | OK | OK |
| MySQL | OK | OK | OK | OK | OK | OK | N/A | OK | OK |
| Aurora MySQL | OK | OK | OK | OK | OK | OK | N/A | OK | OK |
| MariaDB | OK | OK | OK | OK | OK | OK | N/A | OK | OK |
| TiDB | OK | OK | OK | OK | OK | OK | N/A | OK | OK |
| OceanBase (MySQL) | OK | OK | OK | OK | OK | OK | N/A | OK | OK |
| SAP HANA | OK | OK | OK | OK | OK | OK | N/A | OK | OK |
| Informix | OK | OK | OK | OK | OK | OK | N/A | OK | OK |
| SAP ASE | OK | OK | OK | OK | OK | OK | N/A | TODO | OK |
| Firebird | OK | OK | OK | OK | OK | OK | N/A | N/A | OK |
| HiRDB | OK | OK | OK | Partial | OK | OK | N/A | OK | OK |
| Vertica | OK | OK | OK | OK | OK | OK | N/A | OK | OK |
| ClickHouse | OK | OK | OK | N/A | N/A | OK | N/A | OK | OK |
| Databricks | OK | OK | N/A | OK | OK | OK | N/A | OK | ? |
| Dr.Sum | OK | TODO | OK | OK | N/A | N/A | N/A | ? | ? |
| Cloud Spanner | OK | OK | OK | OK | OK | OK | N/A | N/A | N/A |
| Phoenix | OK | OK | OK | OK | N/A | N/A | N/A | N/A | N/A |
| H2 | OK | OK | OK | OK | OK | OK | N/A | N/A | OK |
| HSQLDB | OK | OK | OK | OK | OK | OK | N/A | N/A | OK |
| SQLite | OK | OK | OK | OK | OK | OK | N/A | N/A | OK |
| DuckDB | OK | OK | OK | OK | OK | OK | N/A | N/A | OK |
| Access (MDB) | OK | OK | OK | OK | OK | OK | N/A | N/A | N/A |

HiRDB の PK / UNIQUE が `Partial` なのは、汎用の `UNIQUE` 表制約が DB にないためです。主キー、ユニーク索引、クラスタキーには対応しています。Dr.Sum はキーを `NOT NULL UNIQUE` または `COMPOUND KEY` に変換します。ClickHouse には強制される主キーがなく、ソートキーは別にモデル化しています。HiRDB の CHECK と外部キー、SQLite の外部キーは `CREATE TABLE` の中でだけ生成します。YugabyteDB は PostgreSQL の `EXCLUDE` 用コードを継承していますが、製品側がこの制約を拒否します。

Db2 for i 7.4–7.6 の一時表は SqlType.CREATE_TEMPORARY と SqlType.TRUNCATE_TEMPORARY で実装しています。SESSION 表では列定義・identity・索引に対応し、制約とパーティションは拒否します。2027-01-02 に PUB400 IBM i 7.5 と jt400 21.0.7 で外部テストが成功し、接続間の分離、commit 時の行保持／削除、二重宣言の拒否、identity を再開しないデータ消去を確認しました。7.4/7.6 は単体テストだけです。[対応範囲と使用例](../../sqlapp-core-db2-i/README.md#temporary-tables)を参照してください。

## ビュー・ルーチン・型 {#views-routines-and-types}

| Dialect | ビュー | マテビュー | 関数 | プロシージャ | トリガー | シーケンス | ドメイン | ユーザー定義型 | ルール | 演算子 / クラス |
|---|:-:|:-:|:-:|:-:|:-:|:-:|:-:|:-:|:-:|:-:|
| **PostgreSQL** | OK | OK | OK | OK | OK | OK | OK | OK | OK | OK |
| Aurora PostgreSQL | OK | OK | OK | OK | OK | OK | OK | OK | Read | OK |
| AlloyDB | OK | OK | OK | OK | OK | OK | OK | OK | OK | OK |
| EDB EPAS | OK | OK | OK | OK | OK | OK | OK | OK | OK | OK |
| YugabyteDB | OK | OK | OK | OK | OK | OK | OK | OK | OK | OK |
| CockroachDB | OK | OK | OK | TODO | TODO | OK | N/A | OK | N/A | N/A |
| openGauss | OK | OK | OK | OK | OK | OK | OK | OK | OK | OK |
| Oracle | OK | OK | OK | OK | OK | OK | OK | OK | N/A | Read |
| SQL Server | OK | N/A | OK | OK | OK | OK | OK | Partial | OK | N/A |
| Db2 LUW | OK | OK | OK | OK | OK | OK | OK | OK | N/A | N/A |
| Db2 for z/OS | OK | OK | OK | OK | OK | OK | OK | N/A | N/A | N/A |
| Db2 for i | OK | OK | OK | OK | OK | OK | OK | N/A | N/A | N/A |
| MySQL | OK | N/A | OK | OK | OK | N/A | N/A | N/A | N/A | N/A |
| Aurora MySQL | OK | N/A | OK | OK | OK | N/A | N/A | N/A | N/A | N/A |
| MariaDB | OK | N/A | OK | OK | OK | OK | N/A | N/A | N/A | N/A |
| TiDB | OK | N/A | N/A | N/A | N/A | OK | N/A | N/A | N/A | N/A |
| OceanBase (MySQL) | OK | OK | OK | OK | OK | OK | N/A | N/A | N/A | N/A |
| SAP HANA | OK | N/A | OK | OK | OK | OK | N/A | OK | N/A | N/A |
| Informix | OK | N/A | OK | OK | OK | OK | N/A | OK | N/A | N/A |
| SAP ASE | OK | TODO | OK | OK | OK | N/A | Read | N/A | TODO | N/A |
| Firebird | OK | N/A | OK | OK | OK | OK | OK | N/A | N/A | N/A |
| HiRDB | OK | N/A | OK | OK | OK | OK | N/A | OK | N/A | N/A |
| Vertica | OK | N/A | OK | OK | N/A | OK | N/A | N/A | N/A | N/A |
| ClickHouse | OK | OK | OK | N/A | N/A | N/A | N/A | N/A | N/A | N/A |
| Databricks | OK | OK | OK | TODO | N/A | N/A | N/A | N/A | N/A | N/A |
| Dr.Sum | OK | N/A | ? | ? | N/A | N/A | N/A | N/A | N/A | N/A |
| Cloud Spanner | OK | N/A | ? | N/A | N/A | OK | N/A | N/A | N/A | N/A |
| Phoenix | OK | N/A | Read | N/A | N/A | OK | N/A | N/A | N/A | N/A |
| H2 | OK | N/A | OK | N/A | OK | OK | OK | N/A | N/A | N/A |
| HSQLDB | OK | N/A | OK | OK | OK | OK | OK | OK | N/A | N/A |
| SQLite | OK | N/A | N/A | N/A | OK | N/A | N/A | N/A | N/A | N/A |
| DuckDB | OK | N/A | OK | N/A | N/A | OK | OK | OK | N/A | N/A |
| Access (MDB) | OK | N/A | N/A | N/A | N/A | N/A | N/A | N/A | N/A | N/A |

PostgreSQL のプロシージャは `Function` モデル（`ROUTINE_KIND=PROCEDURE`）で読み取り・生成します。PostgreSQL のルールは、完全な定義から再作成します。派生製品も `CREATE RULE` のファクトリを継承します。AlloyDB Omni、EDB EPAS、YugabyteDB、openGauss では確認済みで、ほかは `Read` のままです。DuckDB の `CREATE TYPE` の列挙型と、Firebird・Db2 for z/OS・Db2 for i の独自型はドメインとして扱います。Phoenix と Access で汎用 JDBC リーダー（`Jdbc*Reader`）が返す値は、Phoenix の関数を除いて数えていません。CockroachDB は PostgreSQL のトリガーとドメインのファクトリを継承していますが、読み取りに対応していないため数えていません。

SQL ServerのDomainは、2005以降の通常のスカラー別名型の範囲で `OK` です。1クエリの読取と、基底型・サイズ・NULL可否を保持する `CREATE TYPE` / `DROP TYPE` に対応します。照合順序の不一致と古いDEFAULT/RULEバインドの自動再作成は拒否し、CLR型・テーブル型は対象外です。[対応範囲と使用方法](../../sqlapp-core-sqlserver/README.md#alias-data-types)を参照してください。

SQL Server Rule は 2005 以降の独立した legacy rule の CREATE/DROP に対応します。CREATE は完全な `definition` を再利用します。バインド、ALTER、依存関係の自動処理は対象外です。SQL/XML 単体テストのみで、実機では未検証です。[範囲と権限](../../sqlapp-core-sqlserver/README.md#legacy-rules)を参照してください。

SQL Server User-defined type は 2008 以降で `Partial` です。テーブル型のメタデータを2クエリで取得し、基本的なディスクベースのテーブル型の CREATE/DROP に対応します。モデルからの CREATE は組み込み型の列、列順、型の長さ・精度、照合順序、既定値、IDENTITY を保持します。索引・キー、CHECK、計算列・メモリ最適化型、別名型・CLR型の列は完全な定義DDLの明示が必要です。[範囲と権限](../../sqlapp-core-sqlserver/README.md#table-types)を参照してください。

## PostgreSQL にないオブジェクト {#objects-postgresql-does-not-have}

| Dialect | パッケージ | シノニム / 別名 | イベント / ジョブ | DBリンク | 列マスク | プロジェクション |
|---|:-:|:-:|:-:|:-:|:-:|:-:|
| **PostgreSQL** | N/A | N/A | N/A | Note 1 | N/A | N/A |
| Aurora PostgreSQL | N/A | N/A | N/A | Note 1 | N/A | N/A |
| AlloyDB | N/A | N/A | N/A | Note 1 | N/A | N/A |
| EDB EPAS | OK | OK | ? | OK | TODO | N/A |
| YugabyteDB | N/A | N/A | N/A | Note 1 | N/A | N/A |
| CockroachDB | N/A | N/A | N/A | N/A | N/A | N/A |
| openGauss | OK | OK | N/A | Note 1 | ? | N/A |
| Oracle | OK | OK | OK | Read | TODO | N/A |
| SQL Server | N/A | OK | N/A | Partial | OK | N/A |
| Db2 LUW | OK | OK | N/A | Note 2 | OK | N/A |
| Db2 for z/OS | N/A | OK | N/A | N/A | OK | N/A |
| Db2 for i | N/A | OK | N/A | N/A | OK | N/A |
| MySQL | N/A | N/A | OK | N/A | N/A | N/A |
| Aurora MySQL | N/A | N/A | OK | N/A | N/A | N/A |
| MariaDB | OK | N/A | OK | N/A | N/A | N/A |
| TiDB | N/A | N/A | N/A | N/A | N/A | N/A |
| OceanBase (MySQL) | N/A | N/A | OK | N/A | N/A | N/A |
| SAP HANA | N/A | OK | OK | OK | OK | N/A |
| Informix | ? | OK | N/A | ? | N/A | N/A |
| SAP ASE | N/A | N/A | N/A | Read | N/A | N/A |
| Firebird | OK | N/A | N/A | N/A | N/A | N/A |
| HiRDB | N/A | ? | N/A | ? | N/A | N/A |
| Vertica | N/A | N/A | Read | N/A | ? | OK |
| ClickHouse | N/A | N/A | N/A | N/A | ? | OK |
| Databricks | N/A | N/A | N/A | N/A | TODO | N/A |
| Dr.Sum | N/A | N/A | N/A | N/A | N/A | N/A |
| Cloud Spanner | N/A | OK | N/A | N/A | N/A | N/A |
| Phoenix | N/A | N/A | N/A | N/A | N/A | N/A |
| H2 | N/A | OK | N/A | OK | N/A | N/A |
| HSQLDB | N/A | OK | N/A | N/A | N/A | N/A |
| SQLite | N/A | N/A | N/A | N/A | N/A | N/A |
| DuckDB | N/A | N/A | N/A | Read | N/A | N/A |
| Access (MDB) | N/A | N/A | N/A | N/A | N/A | N/A |

`Note 1`: 外部サーバー、ユーザーマッピング、外部テーブル（FDW）は `DbLink` モデルではなく [PostgreSQL スキーマオブジェクト](postgresql-schema-objects.md)として扱います。`Note 2`: Db2 LUW のフェデレーションは `DbLink` モデルではなく専用の型付きリーダーで扱います。SQL Server と SAP ASE のリンクサーバーは公開 DB リンクとして、H2 のリンク表はテーブルリンクとして読み取ります。DuckDB の `ATTACH` したデータベースは、パスを持つ `Catalog` として読み取ります。`ATTACH` は接続中だけ有効なので、生成しません。

openGauss のパッケージは Oracle 互換（`A`）データベースで対応しています。仕様と本体（初期化ブロックを含む）を `gs_package` から読み取り、完全な CREATE 文として `definition` に保持して再作成します。[モジュールの対応範囲と制限](../../sqlapp-core-opengauss/README.md#what-is-read-and-recreated)を参照してください。この表は集計対象外なので、今回の修正で集計値は変わりません。

2026-12-30 に MariaDB のPackageを `OK` に更新しました。10.3.5以降で、仕様と本体の完全な実行可能定義、SQLモード、照合順序を保持します。ネイティブの置換では添付された対象本体を再作成し、権限を保持します。11.4より前はOracleモードが必須で、11.4以降はSQL/PSMにも対応します。リーダーは一括取得で、パッケージごとのSHOWは実行しません。この表は集計対象外です。[利用方法、必要権限、制限](../../sqlapp-core-mariadb/README.md#packages-and-package-bodies)を参照してください。

SQL Server の列マスクは 2016 以降で `OK` です。`Column.maskingFunction` を使い、列メタデータの一括取得、XML、CREATE、マスクのみの ALTER による追加・置換・解除に対応します。独立した Mask オブジェクトではなく列属性です。関数はサーバーで検証し、同じ列の構造変更と temporal テーブルのマスク差分は別途扱う必要があります。[範囲と検証状況](../../sqlapp-core-sqlserver/README.md#dynamic-data-masking)を参照してください。

SAP HANA 2.0 の列マスクは、テーブルとビューについて `Column.maskingFunction` で `OK` です。メタデータの一括読み取り、CREATE、ALTER TABLE でのマスク変更に対応しています。イベント／ジョブは `SCHEDULER JOB` について `OK` で、プロシージャの呼び出しも含めて読み取り、再作成します。DB リンクは、リモートソースについて `PublicDbLink` で `OK` です。パスワードは読み取れないため、技術ユーザーを持つソースは、再作成の前にパスワードの設定が必要です。この表は集計の件数に含みません。HANA express 2.00.088 で検証しました。[対応範囲と制限](../../sqlapp-core-saphana/docs/dialect.md#column-masks-views-jobs-and-remote-sources)を参照してください。

SQL Server DB linkは2005以降のインスタンス単位のPublicDbLinkリンクサーバーで `Partial` です。サーバーごとに1行のメタデータと検査付きDROPに対応し、ログイン対応の削除には明示指定が必要です。CREATE/ALTERと認証の再現は対象外です。ローカルサーバーを保護し、プロバイダー文字列は取得せず、複数のログイン対応をuserIdにまとめません。Azure SQL DatabaseではこのDROPを無効にします。[範囲と権限](../../sqlapp-core-sqlserver/README.md#linked-server-metadata-and-removal)を参照してください。

## 権限・表領域・設定 {#security-tablespaces-and-settings}

| Dialect | ロール | ロール所属 | ユーザー | オブジェクト権限 | 列権限 | ルーチン権限 | 表領域 | サーバー設定 |
|---|:-:|:-:|:-:|:-:|:-:|:-:|:-:|:-:|
| **PostgreSQL** | OK | OK | OK | OK | OK | OK | OK | OK |
| Aurora PostgreSQL | Read | Read | Read | Read | Read | OK | Read | OK |
| AlloyDB | OK | OK | OK | OK | OK | OK | OK | OK |
| EDB EPAS | OK | OK | OK | OK | OK | OK | OK | OK |
| YugabyteDB | OK | OK | OK | OK | OK | OK | OK | OK |
| CockroachDB | TODO | TODO | TODO | TODO | TODO | TODO | N/A | TODO |
| openGauss | Read | Read | OK | OK | OK | OK | Read | OK |
| Oracle | Read | Read | Read | Read | Read | OK | Read | OK |
| SQL Server | OK | OK | OK | OK | OK | OK | Partial | OK |
| Db2 LUW | OK | OK | N/A | OK | OK | OK | Read | OK |
| Db2 for z/OS | TODO | TODO | N/A | OK | OK | OK | TODO | TODO |
| Db2 for i | N/A | N/A | N/A | OK | OK | OK | N/A | OK |
| MySQL | OK | OK | OK | OK | OK | OK | OK | OK |
| Aurora MySQL | Read | Read | Read | Read | Read | Gen | TODO | OK |
| MariaDB | OK | OK | OK | OK | OK | OK | N/A | OK |
| TiDB | Partial | OK | OK | OK | Partial | N/A | N/A | OK |
| OceanBase (MySQL) | OK | OK | Read | OK | OK | OK | N/A | OK |
| SAP HANA | OK | OK | OK | OK | OK | OK | N/A | OK |
| Informix | OK | OK | OK | OK | OK | OK | Read | OK |
| SAP ASE | Read | Read | Read | OK | OK | OK | Read | OK |
| Firebird | OK | OK | OK | OK | OK | OK | Read | OK |
| HiRDB | N/A | N/A | OK | OK | ? | TODO | Read | TODO |
| Vertica | Read | Read | Read | OK | N/A | OK | Read | OK |
| ClickHouse | OK | OK | Partial | Partial | Partial | N/A | N/A | OK |
| Databricks | N/A | N/A | N/A | TODO | TODO | TODO | N/A | TODO |
| Dr.Sum | N/A | ? | ? | TODO | N/A | ? | N/A | ? |
| Cloud Spanner | OK | OK | N/A | OK | OK | ? | N/A | N/A |
| Phoenix | N/A | N/A | N/A | Read | N/A | N/A | N/A | N/A |
| H2 | OK | OK | OK | OK | N/A | N/A | N/A | OK |
| HSQLDB | OK | OK | OK | OK | OK | OK | N/A | OK |
| SQLite | N/A | N/A | N/A | N/A | N/A | N/A | N/A | OK |
| DuckDB | N/A | N/A | N/A | N/A | N/A | N/A | N/A | OK |
| Access (MDB) | N/A | N/A | N/A | N/A | N/A | N/A | N/A | N/A |

SQL Serverのルーチン権限は、2005以降のT-SQLのP/FN/IF/TFを対象に`OK`です。結合した1クエリでObjectPrivilegeとは分けてRoutinePrivilegeへ読み取り、共通の権限生成で状態・付与者・付与オプションを保持します。CLR/拡張ルーチンの種別は、従来の読取のみの経路を維持します。[対応種別・権限・再適用](../../sqlapp-core-sqlserver/README.md#routine-permissions)を参照してください。

Vertica のオブジェクト権限とルーチン権限は `OK` です。表、ビュー、シーケンス、スキーマ、リソースプールと、引数の型で区別したすべての種類の関数・プロシージャが対象です。Vertica には列に対する権限付与がありません。25.1 で検証しました。[対応範囲と制限](../../sqlapp-core-vertica/README.md#object-and-routine-permissions)を参照してください。

SAP ASE のオブジェクト・列・ルーチン権限は `OK` です。付与と、`public` への付与に対する例外を `sysprotects` から再現できる順に読み、同じ内容を生成します。述語付き権限は生成しません。16.0 SP03 で検証しました。[対応範囲と再現](../../sqlapp-core-sybase/README.md#table-column-and-routine-permissions)を参照してください。

SQL Serverのオブジェクト/列権限は、2005以降の資料に明示したテーブル/ビュー権限を対象に`OK`です。リーダーごとに1クエリでオブジェクト/列の行を分離し、状態・付与者・付与オプションをXML経由で保持します。GRANT・DENY・列のREVOKE例外をネイティブの範囲で再適用し、CASCADEは明示指定時のみ使います。ほかの保護対象の種別や新しい権限名は生成対象外です。[対応する権限名・必要権限・再適用順序](../../sqlapp-core-sqlserver/README.md#table-view-and-column-permissions)を参照してください。

SQL Serverのロール所属は2012以降で`OK`です。直接の所属を結合した1クエリで読み取り、ALTER ROLE ADD/DROP MEMBERで生成します。ユーザー定義ロールの入れ子にも対応します。固定ロールへの所属にはネイティブの権限が必要で、publicの所属は暗黙的です。ADMIN/既定ロールのフラグは非対応です。旧版はメタデータ読取のみを維持します。[対応範囲と再適用](../../sqlapp-core-sqlserver/README.md#database-role-membership)を参照してください。

SQL ServerのRoleは、2005以降の通常のユーザー定義DBロールを対象に`OK`です。メタデータとオブジェクト単位のCREATE/DROPで、所有者を名前でXML経由に保持します。固定ロール/publicは保護し、アプリケーションロールは読取のみです。その作成・削除とサーバーロールは対象外です。所属メンバーや所有するセキュリティ保護可能なリソースは自動削除しません。所属・権限付与の列はそれぞれの対応状況を維持します。[対応範囲と権限](../../sqlapp-core-sqlserver/README.md#database-role-creation-and-deletion)を参照してください。

MySQLの表領域は5.7.6以降の一般InnoDB表領域を対象に`OK`です。表領域とデータファイルを1クエリで読み取り、オブジェクト単位のCREATE/DROPとXML経由で物理属性を保持します。システム・Undo・一時・file-per-table表領域、ALTER、テーブル配置は対象外です。PROCESSとCREATE TABLESPACE権限が必要で、暗号化は8.0.13以降、拡張増分は8.0.23以降に対応します。[対応範囲と再作成の制限](../../sqlapp-core-mysql/README.md#general-innodb-tablespaces)を参照してください。

MySQLのユーザー対応は5.6.4以降で`OK`です。ホストを明示したCREATE/DROPで実行時のパスワードとサーバー既定の認証プラグインを使います。接続を受け取るAPIはSQLモードを解決し、オフラインでモード依存のパスワードを扱う場合は明示的なコンテキストが必要です。メタデータと既定のXMLには認証情報を含めません。外部認証、ロック・有効期限・プラグインの指定は別のDDLが必要です。派生製品は各製品の対応を維持します。[対応範囲と使用例](../../sqlapp-core-mysql/README.md#user-creation-and-deletion)を参照してください。

PostgreSQL の `GRANT` / `REVOKE` と、ロール、ユーザー、表領域の `CREATE` 文と `ALTER` 文は、カタログ全体の SQL には含めず、それぞれのオブジェクトから生成します。[モジュールの README](../../sqlapp-core-postgres/README.md#rules-roles-privileges-and-tablespaces)を参照してください。派生製品もこれらのファクトリを継承します。`OK` は製品側で確認したもので、ほかは `Read` のままです。Aurora MySQL のルーチン権限が `Gen` なのは、継承した MySQL の生成処理だけがあり、リーダーがないためです。

2026-12-30 に MariaDB のルーチン権限を `OK` に更新しました。FUNCTION／PROCEDURE の付与を1クエリで読み取り、ユーザーアカウントとホストを持たないロール向けに、付与オプションを保持して生成します。10.3.5以降ではPACKAGE／PACKAGE BODYの権限も読み取り・生成します。該当する権限がある場合だけ実体名を一括照合し、曖昧・孤立した権限は再適用しません。[対応範囲と必要なSELECT権限](../../sqlapp-core-mariadb/README.md#routine-privileges)を参照してください。

2026-12-30 に MariaDB のロール所属を `OK` に更新しました。10.0.5以降で、ユーザー／ロールへの直接の所属とADMIN OPTIONを1クエリで読み取り、生成します。既定ロールは10.1.1以降で、追加のGRANTとは分けて明示的に復元します。ロール作成は現在 `OK` です。[ロールの作成・削除の対応範囲](../../sqlapp-core-mariadb/README.md#role-creation-and-deletion)を参照してください。[所属の対応範囲と制限](../../sqlapp-core-mariadb/README.md#role-memberships)を参照してください。

2026-12-30 に MariaDB のテーブル／ビュー・列権限を `OK` に更新しました。リーダーごとに1クエリで直接の付与を読み取り、ユーザーとロール向けに生成します。列の付与オプションは表全体に作用します。[必要権限と再生の制限](../../sqlapp-core-mariadb/README.md#table-view-and-column-privileges)を参照してください。

2026-12-30 に MariaDB のRoleを `OK` に更新しました。10.0.5以降でホストを持たない識別子によるCREATE／DROPに対応します。CREATEはDBの仕様により作成者へのadmin付き所属を追加し、所属・権限は別途復元します。予約名のPUBLIC／NONEは拒否します。[作成・削除・再生の制限](../../sqlapp-core-mariadb/README.md#role-creation-and-deletion)を参照してください。

2026-12-30 に MariaDB のUserを `OK` に更新しました。10.0以降でホストを含むユーザー識別を保持し、実行時の資格情報を明示してネイティブパスワード認証のCREATE／DROPに対応します。10.0.5以降はユーザーメタデータからロールを除外します。認証設定・ポリシーの復元は対応範囲外です。[ユーザーの対応範囲と必要権限](../../sqlapp-core-mariadb/README.md#user-creation-and-deletion)を参照してください。

Firebird の User は 3.0 以降で `OK` です。ユーザーは `SEC$USERS` からパスワードなしで取得し、CREATE/DROP の作成側には実行時に渡すパスワードが必要です。3.0、4.0、5.0 で検証しました。[対応範囲](../../sqlapp-core-firebird/README.md#users)を参照してください。

SQL Server User は 2005 以降の SQL DB ユーザーで `OK` です。オブジェクト単位の CREATE/DROP で、既存ログインへの対応付けまたは WITHOUT LOGIN と既定スキーマに対応します。2012 以降は単一クエリのメタデータで認証種別を保持し、不可視・孤立した INSTANCE の対応付けはログインの明示なしに再作成しません。包含・Windows・外部認証の CREATE、ログイン作成と ALTER は対象外です。[範囲と権限](../../sqlapp-core-sqlserver/README.md#database-user-creation-and-deletion)を参照してください。

SQL Server Tablespace は 2005 以降で `Partial` です。通常の空ファイルグループの CREATE/DROP にはカタログの明示が必要で、データファイルは操作しません。メタデータは既定・読み取り専用状態とファイルの有無を保持し、詳細読取のファイル取得を一括化しています。ファイルの追加、物理設定、状態変更と特殊なファイルグループの生成は対象外です。[範囲とトランザクション制約](../../sqlapp-core-sqlserver/README.md#empty-filegroup-creation-and-deletion)を参照してください。

Azure SQL DatabaseのファイルグループCREATE/DROPは意図的にスキップし、コメントだけを
残します。メタデータは引き続き読み取れます。接続時のEngineEdition 5判定、Schema XMLの
製品識別Azure SQL Database、またはオフラインでのAzureSqlDatabaseの明示選択で有効に
なります。Managed InstanceはSQL Serverの
ファイルグループ動作を維持します。[プラットフォーム別の範囲](../../sqlapp-core-sqlserver/README.md#empty-filegroup-creation-and-deletion)を参照してください。

Oracle のルーチン権限は10g以降で `OK` です。単独のルーチンとパッケージに対する `EXECUTE` と `DEBUG` の付与を1クエリで読み取り、`GRANT` / `REVOKE` を生成します。すべての付与を取得するには `DBA_TAB_PRIVS` を参照できる必要があります。[対応範囲、権限、再適用](../../sqlapp-core-oracle/README.md#routine-privileges)を参照してください。

Db2 LUW のサーバー設定は 9.1 以降で `OK` です。データベース構成(`db.`)とインスタンス構成(`dbm.`)を 1 回の問い合わせで取得します。11.5.8 と 12.1.5 で検証しました。[対応範囲と権限](../../sqlapp-core-db2/docs/dialect-parity.md#server-settings)を参照してください。

Db2 for i 7.4–7.6 のサーバー設定は CatalogReader.getSettingReader() により QSYS2.SYSTEM_VALUE_INFO から1クエリで読み取ります。文字列の空白と数値の精度を保持し、権限不足などで取得できない値は null とし、元の表示マーカーと説明を残します。2027-01-02 に PUB400 IBM i 7.5 と jt400 21.0.7 の読み取り専用テストで158件の設定、名前フィルター、Catalog XML を確認しました。システム値は変更していません。7.4/7.6 は単体テストだけです。[対応範囲と権限](../../sqlapp-core-db2-i/README.md#server-system-values)を参照してください。

## データ転送と Transform {#data-transfer-and-transform}

| Dialect | ネイティブbulk insert | bulk upsert | MERGE / upsert SQL | シーケンス一括採番 | 採番カウンター再設定 | 表の原子的置換 | SCD2スナップショット | Transform |
|---|:-:|:-:|:-:|:-:|:-:|:-:|:-:|:-:|
| **PostgreSQL** | OK | OK | OK | OK | OK | OK | OK | OK |
| Aurora PostgreSQL | OK | OK | OK | OK | OK | OK | OK | OK |
| AlloyDB | OK | OK | OK | OK | OK | OK | OK | OK |
| EDB EPAS | OK | OK | OK | OK | OK | OK | OK | OK |
| YugabyteDB | OK | OK | OK | OK | OK | OK | TODO | OK |
| CockroachDB | OK | OK | OK | OK | OK | OK | TODO | OK |
| openGauss | OK | OK | OK | OK | OK | OK | OK | OK |
| Oracle | OK | OK | OK | OK | OK | OK | OK | OK |
| SQL Server | OK | OK | OK | OK | OK | OK | OK | OK |
| Db2 LUW | OK | OK | OK | OK | OK | OK | OK | OK |
| Db2 for z/OS | TODO | TODO | OK | OK | TODO | TODO | TODO | TODO |
| Db2 for i | TODO | OK | OK | OK | TODO | TODO | TODO | TODO |
| MySQL | OK | OK | OK | N/A | OK | OK | OK | OK |
| Aurora MySQL | OK | OK | OK | N/A | OK | TODO | OK | OK |
| MariaDB | OK | OK | OK | OK | OK | OK | OK | OK |
| TiDB | OK | OK | OK | OK | OK | Partial | OK | OK |
| OceanBase (MySQL) | TODO | OK | OK | OK | OK | TODO | OK | OK |
| SAP HANA | OK | OK | OK | OK | OK | OK | OK | OK |
| Informix | OK | OK | OK | OK | OK | OK | OK | OK |
| SAP ASE | OK | OK | OK | N/A | OK | OK | OK | OK |
| Firebird | OK | OK | OK | OK | OK | OK | OK | OK |
| HiRDB | TODO | TODO | N/A | TODO | N/A | TODO | TODO | OK |
| Vertica | OK | OK | OK | OK | OK | OK | OK | OK |
| ClickHouse | OK | N/A | N/A | N/A | N/A | Partial | TODO | OK |
| Databricks | OK | OK | OK | N/A | TODO | N/A | TODO | OK |
| Dr.Sum | TODO | ? | N/A | N/A | N/A | TODO | TODO | TODO |
| Cloud Spanner | TODO | TODO | OK | OK | TODO | TODO | TODO | OK |
| Phoenix | TODO | OK | OK | OK | N/A | N/A | TODO | TODO |
| H2 | OK | OK | OK | OK | OK | OK | OK | OK |
| HSQLDB | OK | OK | OK | OK | OK | OK | OK | OK |
| SQLite | OK | OK | OK | N/A | OK | OK | OK | OK |
| DuckDB | OK | OK | OK | OK | OK | OK | OK | OK |
| Access (MDB) | OK | N/A | N/A | N/A | OK | N/A | N/A | N/A |

Db2 for i 7.4–7.6 のステージング型 bulk upsert は、IBM i 専用プロバイダー、SESSION 一時表、共通の MERGE・トランザクション処理を使います。ジャーナル処理された対象表とトランザクション分離レベルが必要で、NC は実行前に拒否します。2027-01-02 に PUB400 IBM i 7.5 と jt400 21.0.7 の外部テスト2件で、型付きデータの挿入・更新、呼び出し元 rollback、重複・CHECK 違反、後片付け、明示的な BY DEFAULT identity キーを確認しました。7.4/7.6 は単体テストだけで、ネイティブ bulk insert と採番カウンターの自動再設定は未実装です。[対応範囲と使用例](../../sqlapp-core-db2-i/README.md#staging-bulk-upsert)を参照してください。

`Note 3`: ClickHouse は `TablePublicationProvider` で 1 表ずつ置換します。ネイティブ bulk insert プロバイダーがない Dialect でも JDBC バッチは使えます。openGauss の bulk upsert と単一文の `SqlType.MERGE` は、どちらも `MERGE` を使います。SQLite の upsert には 3.24 以降が必要です。HiRDB の Transform は `VIEW`・`TABLE`・`INCREMENTAL` に対応し、ビューの置換には制限があります。Transform の詳細は [Transform 機能の Dialect 対応状況](transform-dialect-status.md)を参照してください。

TiDB は実行時パスワードを明示するネイティブパスワードユーザーの作成・削除、ロールの作成・削除と所属の付与に対応します。ロールの検出は所属または既定のロールに使われたものに限ります。テーブル／ビュー権限と一部のグローバル権限に対応します。列権限の生成・読取りには 8.5.6 以降が必要で、オフライン解決でもパッチ番号を渡します。古い版では生成を拒否します。[TiDB の権限対応範囲](../../sqlapp-core-tidb/README.md#sequence-allocation-and-security)を参照してください。

2026-12-30 に MariaDB のシーケンス一括採番を `OK` に更新しました。10.3以降のシーケンス対応系統で、既存のジェネレーターが最大1,000件ずつ実際の採番値を取得します。再帰CTEや計算による補間は使いません。件数・順序とDBのCYCLE・枯渇時の動作を保持しますが、連続範囲や欠番なしの予約は保証しません。[利用方法、必要権限、制限](../../sqlapp-core-mariadb/README.md#sequence-batch-fetch)を参照してください。

2026-12-30 に MariaDB の原子的テーブル置換を `OK` に更新しました。10.6.1以降で、外部キー・トリガーのない同一スキーマ内の永続・非パーティションInnoDB表を、既存の検証付きJDBC_DIRECT経路で複製・交換します。公開は表単位で、ID・DDLの楽観的検査を使うため、書き込みとDDLの外部調整が必要です。[必要権限、ジャーナル、制限](../../sqlapp-core-mariadb/README.md#verified-table-replacement)を参照してください。

Firebird のシーケンスのまとめ取りは 2.0 以降で `OK` です。1 回の `EXECUTE BLOCK` で値を取得します。キーカウンターの再設定は 3.0 以降で `OK` で、Identity 列とシーケンスが対象です。どちらも 3.0、4.0、5.0 で検証し、まとめ取りは 2.5 でも実行しました。[Firebird の対応範囲](../../sqlapp-core-firebird/README.md#sequence-blocks-and-key-counters)を参照してください。

SAP HANA のキーカウンターの再設定は `OK` です。identity 列は挿入したキーに自動で追従し、シーケンスは再開始します。HANA express 2.00.088 で検証しました。[キーカウンター](../../sqlapp-core-saphana/docs/dialect.md#delta-merges-and-key-counters)を参照してください。

SAP ASE のキーカウンターは `OK` です。identity 列は挿入したキーに自動で追従します。ASE 16.0 で検証しました。[identity カウンター](../../sqlapp-core-sybase/README.md#table-reorganization-and-identity-counters)を参照してください。

Vertica のキーカウンターの再設定は、`IDENTITY` 列とシーケンスが対象で `OK` です。25.1 で検証しました。[キーカウンター](../../sqlapp-core-vertica/README.md#key-counters)を参照してください。

Informix のキーカウンターの再設定は `OK` です。serial 列は挿入したキーに自動で追従し、シーケンスは再開始します。12.10、14.10、15.0 で検証しました。[キーカウンター](../../sqlapp-core-informix/README.md#key-counters)を参照してください。

SQL Serverのatomic table replacementは2005以降で `OK` です。STAGED_REPLACEで行をトランザクション内で置換し、物理的なTABLE_REPLACEではありません。既存テーブルを維持し、TABLOCKX/HOLDLOCKで空・非空の対象を保護します。副作用のあるテーブル機能はバージョン別の集合単位のカタログ検証で拒否します。Azure SQL Databaseは対象外です。[範囲と権限](../../sqlapp-core-sqlserver/README.md#sql-server-staged-row-replacement)を参照してください。

Firebird の index maintenance は 4.0 以降で `OK` です。対象は、一意索引でも外部キーの索引でもない索引です。4.0.2 と 5.0.0 で検証しました。[範囲と制限](../gradle-plugin/index-maintenance.md#firebird)を参照してください。スロークエリレポートは `N/A` です。監視テーブルで見えるのは現在の接続の文だけで、5.0 のプロファイラーは開始したセッションだけを記録し、トレースはログファイルだからです。

Firebird の SCD2 snapshot は 3.0 以降で `OK` です。実行ごとにグローバル一時表を作成し、終了時に削除します。3.0、4.0、5.0 で検証しました。[スナップショットの実行](../migration/snapshot.md#type-2-snapshot-execution)を参照してください。

Firebird の atomic table replacement は 4.0 以降で `OK` です。`STAGED_REPLACE` で行をトランザクション内で置換します。このとき、スキーマのない Firebird を転送ジョブの移行先にできるようにしました。4.0 と 5.0 で検証しました。[範囲と制限](../gradle-plugin/direct-transfer.md#firebird-staged-row-replacement)を参照してください。

Vertica の atomic table replacement は 9.0 以降で `OK` です。`STAGED_REPLACE` で行をトランザクション内で置換します。IDENTITY 列を持つテーブルは拒否します。25.1 で検証しました。[範囲と制限](../gradle-plugin/direct-transfer.md#vertica-staged-row-replacement)を参照してください。

SAP HANA の atomic table replacement は `OK` です。`STAGED_REPLACE` で行をトランザクション内で置換します。読み取り側には、コミットまで古い行が見えます。HANA express 2.00.088 で検証しました。[範囲と制限](../gradle-plugin/direct-transfer.md#sap-hana-staged-row-replacement)を参照してください。

SAP ASE の atomic table replacement は 15.7 以降で `OK` です。`STAGED_REPLACE` で行をトランザクション内で置換します。読み取りも置換を待ちます。16.0 SP03 PL02 で検証しました。[範囲と制限](../gradle-plugin/direct-transfer.md#sap-ase-staged-row-replacement)を参照してください。

Oracleのatomic table replacementは、Oracle 18c XEと26ai Freeで実行したうえで、2027-01-02に12c以降を `OK` へ更新しました。SQL Serverと同じく、`STAGED_REPLACE` で行をトランザクション内で置換します。[範囲と制限](../gradle-plugin/direct-transfer.md#oracle-staged-row-replacement)を参照してください。Db2 LUWも、Db2 11.5.8と12.1.5で実行したうえで、同日に11.5以降を `OK` へ更新しました。Db2では読み取りも置換の終了を待ちます。[範囲と制限](../gradle-plugin/direct-transfer.md#db2-staged-row-replacement)を参照してください。

## パーティション・行・索引・クエリの保守 {#partition-row-index-and-query-maintenance}

| Dialect | パーティション作成 | デフォルト行の移動 | 切り離し | 切り離し表の退避 | 切り離し表の削除 | 直接削除 / 移動 | 行パージ | 索引保守 | スロークエリ |
|---|:-:|:-:|:-:|:-:|:-:|:-:|:-:|:-:|:-:|
| **PostgreSQL** | OK | OK | OK | OK | OK | — | OK | OK | OK |
| Aurora PostgreSQL | OK | OK | OK | OK | OK | — | OK | TODO | TODO |
| AlloyDB | OK | OK | OK | OK | OK | — | OK | OK | OK |
| EDB EPAS | OK | OK | OK | OK | OK | — | OK | OK | OK |
| YugabyteDB | OK | OK | OK | OK | OK | — | OK | N/A | TODO |
| CockroachDB | TODO | TODO | TODO | TODO | TODO | TODO | OK | N/A | TODO |
| openGauss | TODO | TODO | TODO | TODO | TODO | TODO | OK | TODO | OK |
| Oracle | OK | OK | OK | N/A | OK | — | OK | OK | OK |
| SQL Server | OK | OK | OK | OK | OK | — | OK | OK | OK |
| Db2 LUW | OK | N/A | OK | N/A | OK | — | OK | OK | OK |
| Db2 for z/OS | TODO | TODO | TODO | TODO | TODO | TODO | OK | TODO | TODO |
| Db2 for i | TODO | TODO | TODO | TODO | TODO | TODO | OK | TODO | TODO |
| MySQL | OK | OK | OK | OK | OK | — | OK | OK | OK |
| Aurora MySQL | OK | OK | OK | OK | OK | — | OK | TODO | TODO |
| MariaDB | OK | OK | OK | OK | OK | — | OK | OK | OK |
| TiDB | OK | OK | Partial | Partial | Partial | OK | OK | N/A | Partial |
| OceanBase (MySQL) | OK | TODO | TODO | TODO | TODO | OK | OK | N/A | OK |
| SAP HANA | OK | OK | N/A | N/A | N/A | OK | OK | TODO | OK |
| Informix | OK | OK | OK | N/A | OK | — | OK | OK | OK |
| SAP ASE | TODO | TODO | TODO | TODO | TODO | TODO | OK | OK | OK |
| Firebird | N/A | N/A | N/A | N/A | N/A | N/A | OK | OK | N/A |
| HiRDB | TODO | TODO | TODO | TODO | TODO | TODO | TODO | TODO | ? |
| Vertica | N/A | N/A | N/A | N/A | N/A | OK | N/A | N/A | OK |
| ClickHouse | N/A | N/A | TODO | TODO | TODO | OK | TODO | N/A | OK |
| Databricks | TODO | TODO | TODO | TODO | TODO | TODO | N/A | N/A | TODO |
| Dr.Sum | ? | ? | ? | ? | ? | ? | N/A | ? | ? |
| Cloud Spanner | N/A | N/A | N/A | N/A | N/A | N/A | N/A | N/A | TODO |
| Phoenix | N/A | N/A | N/A | N/A | N/A | N/A | OK | N/A | TODO |
| H2 | N/A | N/A | N/A | N/A | N/A | N/A | OK | N/A | OK |
| HSQLDB | N/A | N/A | N/A | N/A | N/A | N/A | OK | N/A | N/A |
| SQLite | N/A | N/A | N/A | N/A | N/A | N/A | OK | OK | N/A |
| DuckDB | N/A | N/A | N/A | N/A | N/A | N/A | OK | N/A | N/A |
| Access (MDB) | N/A | N/A | N/A | N/A | N/A | N/A | OK | N/A | N/A |

`—`: パーティションを切り離してから表を削除する方式のため不要です。PostgreSQL と、YugabyteDB を除く派生 Dialect は `DETACH ... CONCURRENTLY` にも対応します。ClickHouse と Vertica は INSERT 時にパーティションが自動作成されます。Aurora MySQL は、MySQL と同じに動くという仮定のもとで、MySQL のパーティション保守と行パージを継承します。Aurora では確認していません。TiDB は範囲作成、デフォルト分割、直接期限切れ削除に対応し、安定したクラスター識別子と最下位キーの非 NULL 条件が必要です。モジュール README を参照してください。OceanBase が対応するのは作成と直接削除だけです。Cloud Spanner の行パージは `N/A` です。Spanner は行削除ポリシー（TTL）で期限の過ぎた行を削除し、Schema モデルはそれを読み取り、生成し、移行します。Databricks と Dr.Sum の行パージは `N/A` です。これらの分析用エンジンには期限の範囲に使うインデックスがなく、Databricks の Delta の `DELETE` には行数の上限がなく、それだけでコミットされます。期限の過ぎた行は 1 つの文で削除するか、パーティションを削除してください。Db2 for i 7.5の基本的な行パージのJava APIによる計画・適用は、2027-01-01にPUB400のジャーナル処理したREAD_COMMITTEDの表で検証しました。高度なシナリオと7.4／7.6は未検証です。Db2 for z/OS、Phoenix の行パージはベンダーのドキュメントに基づいて実装し、サーバーでは実行していません。HiRDB の行パージは `TODO` のままです。

2026-12-30 に MariaDB の索引保守を `OK` に更新しました。10.5以降で、明示的なREBUILDポリシーにより、永続・非パーティションInnoDB表を既存の計画・適用フローで1回だけ再構築します。索引ごとの論理断片化率は得られないため、指標は未測定とし、閾値方式は拒否します。オンラインはINPLACE／NONEを指定し、強いロックに自動切替しません。明示的なオフライン処理には許可が必要です。[対応範囲と検証](../gradle-plugin/index-maintenance.md#mariadb)を参照してください。

TiDB のスロークエリーレポートは保存済み完了区間を使い、常に不完全として表示します。切り離し・成果物処理・ステージングからのトランザクション置換は、`tidb.assumeWritesStopped=true` と、計画から検証・復旧完了までの外部書込み・DDL の停止を前提に対応します。名前付きロックではアプリケーションの書込みを排除できません。[TiDB の制限](../../sqlapp-core-tidb/README.md#remaining-write-fencing-limits)を参照してください。

TiDB Transform は明示的な `AUTO` / `DELETE`、整数秒の `lockTimeout`（1〜3600）、
クラスター共通の実行アドバイザリーロック、ステップ単位の DML トランザクションによる tree steps にも対応します。
実行には `tidb_txn_mode=pessimistic` が必要です。
構造再構築は、非トランザクショナル DDL による宣言列の変更とテーブル・ビュー間の種類変更に対応します。
TiDB 固有の喪失情報に CHECK 制約とネイティブの権限を含めます。既存ビューは保持し、選択したビューを計画順に再構築します。
未選択の依存ビューで実行前に利用できたものは実行終了時に検証します。
副作用の可能性があるビューと既に利用不能なビューは未検証として報告します。
部分公開と再試行の制限はモジュール README を参照してください。

MySQLの索引メンテナンスは、5.7以降で既存の計画・適用フローによる明示的な表全体のREBUILDに
対応します。断片化率は推測せず、オンライン実行でロックを自動強化しません。PROCESSと実効的な
ALTER/CREATE/INSERT権限が必要です。永続・非パーティションInnoDB表と対応する識別子形式だけが
対象で、派生製品では自動的に有効にしません。
[対応範囲、権限、復旧の制限](../gradle-plugin/index-maintenance.md#mysql)を参照してください。

MySQLの原子的テーブル置換は、8.0.3以降で同一Schema内の永続・非パーティションInnoDB表に
対応します。FK・トリガー・CHECKのある表は拒否します。既存の検証付きJDBC_DIRECT公開ジャーナルを
使い、Connector/Jのネイティブなトランザクション状態確認、直接付与したメタデータ権限、
外部の書き込みとDDLの調整が必要です。
[対応範囲と復旧の制限](../../sqlapp-core-mysql/README.md#verified-table-replacement)を参照してください。

AlloyDB の索引メンテナンスとスロークエリレポートは、AlloyDB Omni 15、16、17 で実行したうえで、
2027-01-01 に `OK` へ更新しました。

AlloyDB のルール、ロール、ロールメンバーシップ、ユーザー、オブジェクト権限、列権限、テーブルスペースは、
AlloyDB Omni 15、16、17 で読み取り・再作成・変更を確認したうえで、2027-01-01 に `OK` へ更新しました。

EDB EPAS の同じ項目（索引メンテナンスとスロークエリレポートを含む）も、Oracle 互換モードの EPAS
14.18、15.13、16.9、17.5 で実行したうえで、2027-01-01 に `OK` へ更新しました。公開イメージが見つからない
EPAS 18 では、索引メンテナンスとスロークエリレポートを有効にしていません。quay.io の公開イメージは
廃止予定で、EnterpriseDB Limited Use License の対象です。

SAP ASE のインデックス保守は、データオンリーロックの表について `OK` です。インデックスまたはインデックスパーティションごとに `REORG REBUILD` を実行します。16.0 SP03 PL02 で検証しました。[範囲と制限](../gradle-plugin/index-maintenance.md#sap-ase)を参照してください。

SAP ASE のスロークエリレポートは、アドホックな文について `OK` です。ステートメントキャッシュから集計します。16.0 SP03 PL02 で検証しました。[要件](../gradle-plugin/slow-query-report.md#sap-ase-requirements)を参照してください。

Informix のインデックス保守は `OK` です。SQL 管理 API の `index repack shrink` を実行します。12.10、14.10、15.0 で検証しました。[範囲と制限](../gradle-plugin/index-maintenance.md#informix)を参照してください。

Informix のスロークエリレポートは `OK` です。SQL トレースから集計するため、トレースを有効にする必要があります。12.10、14.10、15.0 で検証しました。[要件](../gradle-plugin/slow-query-report.md#informix-requirements)を参照してください。

Vertica のスロークエリレポートは `OK` です。Data Collector のリクエスト履歴から集計します。25.1 で検証しました。[要件](../gradle-plugin/slow-query-report.md#vertica-requirements)を参照してください。

スロークエリレポートは、Db2 11.5.8、12.1.5 と HANA express 2.00.088 で実行したうえで、2027-01-01 に Db2 LUW(11.5 以降)と
SAP HANA 2.0 を `OK` へ更新しました。HANA Cloud では有効にしていません。openGauss も、5.0.0、6.0.0、7.0.0-RC3 で実行したうえで、同じ日に更新しました。

索引の保守は、Db2 11.5.8 と 12.1.5 で実行したうえで、2027-01-01 に Db2 LUW(11.5 以降)を `OK` へ更新しました。
Oracle(18c 以降)は、Oracle 18c XE と 26ai Free で実行したうえで、2027-01-02 に `OK` へ更新しました。

H2 は 2027-01-02 に更新しました。ロール所属、一括挿入(JDBC バッチ)、一括 upsert、ステージング後の行置換、遅いクエリの
レポートは、2.0.206、2.2.224、2.5.252 で組み込み実行したうえで、H2 2.x を `OK` としました。行置換は 2.5.252 の代わりに
2.3.232 で実行しました。索引の保守は `N/A` です。H2 には索引を再構築する文がありません。

HSQLDB は 2027-01-02 に更新しました(2.7.4 のプロセス内で実行済み)。ユーザーと `CHECKPOINT DEFRAG` は `OK` です。インデックスを
再構築する文も統計を収集する文も HSQLDB にはないため、インデックス保守と統計収集は `N/A` です。

H2 のロール、ユーザー、表権限、リンク表(DB リンク)も同じ日に `OK` にしました(2.5.252 で実行済み)。スキーマ全体の権限と
`ALTER ANY SCHEMA` は読み取りません。

DuckDB は 2027-01-02 に更新しました。ユーザー定義型、サーバー設定、キーカウンターの再開始は `OK` です。1.0.0、1.1.3、1.2.2、
1.4.4、1.5.6、2.0 のプロセス内で実行済みです。[モジュールのガイド](../../sqlapp-core-duckdb/README.md)を参照してください。
`CHECKPOINT` は以前から `SqlType.DEFRAG` で生成できます。DuckDB に `REINDEX` はないため、インデックス保守は `N/A` です。

Access は 2027-01-02 に UCanAccess 5.4.0 で更新しました。ネイティブ bulk insert とキーカウンターの再開始は `OK` です。CHECK と
ビューは、5.5.0 での検証後に `OK` にしました。UCanAccess に対応する SQL がないため、生成した操作を sqlapp が実行するときに、
入力規則と保存クエリを sqlapp がファイルへ書き込みます。[対応範囲](../../sqlapp-core-mdb/README.md#validation-rules-and-saved-queries)を参照してください。テーブルのアトミック置換、セットベースの SCD2 スナップショット、Transform は `N/A` です。ファイルへの
コミットがアトミックでなく、100,000 行のコミット中にプロセスを止めると 26,322 行だけが残りました。インデックス保守は、
UCanAccess に対応する文がないため `N/A` です。

SQLite は 2027-01-02 に更新しました。インデックス保守は 3.37 以降で `OK` です(3.55.0 で実行済み)。
[対応範囲](../gradle-plugin/index-maintenance.md#sqlite)を参照してください。`VACUUM` は以前から `SqlType.DEFRAG` で生成できます。
サーバー設定は `OK` です。`getSettingReader()` で PRAGMA を読み取り、カタログのエクスポートにも含めます。テーブルのアトミック置換は、`journal_mode = WAL` のデータベースファイルで `OK` です
(3.55.0 で転送とロールバックを実行済み)。

## SQL 操作とトランザクション {#sql-operations-and-transactions}

| Dialect | DDLロールバック | LOCK TABLE | 統計更新 | VACUUM / 最適化 | 制約の後検証 | COPYストリーム |
|---|:-:|:-:|:-:|:-:|:-:|:-:|
| **PostgreSQL** | OK | OK | OK | OK | OK | OK |
| Aurora PostgreSQL | OK | OK | OK | OK | OK | OK |
| AlloyDB | OK | OK | OK | OK | OK | OK |
| EDB EPAS | OK | OK | OK | OK | OK | OK |
| YugabyteDB | OK | OK | OK | ? | OK | OK |
| CockroachDB | OK | ? | ? | ? | OK | OK |
| openGauss | OK | OK | OK | OK | OK | OK |
| Oracle | N/A | OK | OK | OK | OK | N/A |
| SQL Server | OK | OK | OK | OK | OK | N/A |
| Db2 LUW | OK | OK | OK | OK | OK | N/A |
| Db2 for z/OS | OK | TODO | OK | TODO | TODO | N/A |
| Db2 for i | OK | OK | TODO | OK | N/A | N/A |
| MySQL | N/A | OK | OK | OK | N/A | N/A |
| Aurora MySQL | N/A | OK | OK | OK | N/A | N/A |
| MariaDB | N/A | OK | OK | OK | N/A | N/A |
| TiDB | N/A | OK | OK | OK | N/A | N/A |
| OceanBase (MySQL) | N/A | OK | OK | OK | N/A | N/A |
| SAP HANA | N/A | OK | OK | OK | N/A | N/A |
| Informix | OK | OK | OK | OK | ? | N/A |
| SAP ASE | OK | OK | OK | OK | N/A | N/A |
| Firebird | OK | OK | OK | N/A | N/A | N/A |
| HiRDB | N/A | OK | N/A | ? | N/A | N/A |
| Vertica | N/A | OK | OK | OK | N/A | N/A |
| ClickHouse | N/A | N/A | N/A | OK | N/A | N/A |
| Databricks | N/A | N/A | OK | TODO | N/A | N/A |
| Dr.Sum | N/A | ? | ? | ? | N/A | N/A |
| Cloud Spanner | N/A | N/A | OK | N/A | N/A | N/A |
| Phoenix | N/A | N/A | OK | N/A | N/A | N/A |
| H2 | N/A | OK | OK | N/A | N/A | N/A |
| HSQLDB | N/A | OK | N/A | OK | N/A | N/A |
| SQLite | OK | N/A | OK | OK | N/A | N/A |
| DuckDB | OK | N/A | OK | OK | N/A | N/A |
| Access (MDB) | N/A | N/A | N/A | N/A | N/A | N/A |

「DDLロールバック」は `isDdlRollbackable()` の値です。この列の `N/A` は、Dialect が DDL をロールバック不可として扱うことを示します。PostgreSQL の `ANALYZE` と `VACUUM` のオプションは `PostgresMaintenanceBuilder` で生成します。CockroachDB と YugabyteDB の `?` は、PostgreSQL の SQL を継承しているものの、製品側で使えるか確認していないことを示します。

SQL Serverの統計更新は2005以降のテーブル単位で `OK` です。既存の `SqlType.ANALYZE` から、既定では全既存統計の `UPDATE STATISTICS` を生成します。SQL Server用ファクトリでは個別統計/インデックス名と `FULLSCAN`・`SAMPLE`・`RESAMPLE` を任意に指定でき、指定名ごとにSQLを返します。パーティション設定やインデックス付きビューは対象外です。[対応範囲と実行方法](../../sqlapp-core-sqlserver/README.md#table-statistics)を参照してください。

SQL Server の optimize は、2005 以降の行ストアインデックス再編成で `OK` です。入口は `SqlType.OPTIMIZE` で、既定では全インデックスを再編成し、任意で対象名と LOB 圧縮を指定できます。ヒープのデータページ回収、統計更新、再構築は対象外で、ネイティブの制限は実行エラーとして伝わります。[範囲とトランザクションの制限](../../sqlapp-core-sqlserver/README.md#index-reorganization)を参照してください。

SAP HANA の optimize は `SqlType.OPTIMIZE` で `OK` です。カラムテーブルに `MERGE DELTA` を実行します。HANA express 2.00.088 で検証しました。[対応範囲と制限](../../sqlapp-core-saphana/docs/dialect.md#delta-merges-and-key-counters)を参照してください。

SAP ASE の optimize は `SqlType.OPTIMIZE` で `OK` です。`REORG REBUILD` を実行し、`REORG COMPACT` も選べます。ASE 16.0 で検証しました。[対応範囲と制限](../../sqlapp-core-sybase/README.md#table-reorganization-and-identity-counters)を参照してください。

Vertica の `LOCK TABLE` と optimize は `SqlType.LOCK` と `SqlType.OPTIMIZE` で `OK` です。optimize は表に対して Tuple Mover の mergeout を実行し、`PURGE_TABLE` も選べます。25.1 で検証しました。[対応範囲と制限](../../sqlapp-core-vertica/README.md#table-locks-and-storage-merges)を参照してください。

Informix の `LOCK TABLE` と optimize は `SqlType.LOCK` と `SqlType.OPTIMIZE` で `OK` です。optimize は、断片化していない表を `ALTER FRAGMENT ... INIT` で元の dbspace に作り直します。12.10、14.10、15.0 で検証しました。[対応範囲と制限](../../sqlapp-core-informix/README.md#table-locks-and-rebuilds)を参照してください。

Oracle と Db2 LUW の optimize は `SqlType.OPTIMIZE` で `OK` です。Oracle(10g 以降)は `SHRINK SPACE CASCADE` で、表とその索引をオンラインで縮小します。行移動の有効化が必要です。Db2 は `REORG TABLE` を呼び出します。既定は書き込みを止める従来の再編成で、インプレースの再編成と `RECLAIM EXTENTS` も選べます。Db2 の制約の検証は `SqlType.VALIDATE_CONSTRAINT` で `OK` です。SET INTEGRITY ペンディング状態の表について、すべての制約を検査します。Oracle は 18c XE と Oracle Free 23.26.4、Db2 は 11.5.8 と 12.1.5 で検証しました。対応範囲は [Oracle](../../sqlapp-core-oracle/README.md#table-reorganization) と [Db2 LUW](../../sqlapp-core-db2/docs/dialect-parity.md#table-reorganization) を参照してください。

Oracle の統計更新は10g以降で `OK` です。`SqlType.ANALYZE` から
`DBMS_STATS.GATHER_TABLE_STATS` を生成し、サーバーの既定設定に従います。
サンプリング率とインデックス統計の収集は任意で指定できます。18c XE と Oracle Free 23.26.4 で検証しました。
[対応範囲、権限、トランザクションの制限](../../sqlapp-core-oracle/README.md#table-statistics)を参照してください。

Db2 LUW と Informix の統計更新は `SqlType.ANALYZE` で `OK` です。Db2 は `RUNSTATS` を呼び出し、既定で分布統計とインデックス統計も収集します。11.5.8 と 12.1.5 で検証しました。Informix は `UPDATE STATISTICS` をサーバー既定のモードで生成します。12.10、14.10、15.0 で検証しました。対応範囲は [Db2 LUW](../../sqlapp-core-db2/docs/dialect-parity.md#table-statistics) と [Informix](../../sqlapp-core-informix/README.md#table-statistics) を参照してください。

SAP HANA、SAP ASE、Vertica の統計更新は `SqlType.ANALYZE` で `OK` です。HANA は `REFRESH STATISTICS` を使い、既存の統計オブジェクトが必要です。統計オブジェクトは `SqlType.CREATE_STATISTICS` で作成できます。ASE は `UPDATE STATISTICS` を使い、対象列の範囲を選べます。Vertica は `ANALYZE_STATISTICS` を使います。HANA express 2.00.088、ASE 16、Vertica 25.1 で検証しました。対応範囲は [HANA](../../sqlapp-core-saphana/docs/dialect.md#table-statistics)、[ASE](../../sqlapp-core-sybase/README.md#table-statistics)、[Vertica](../../sqlapp-core-vertica/README.md#table-statistics) を参照してください。

Phoenix の統計更新は `SqlType.ANALYZE` で `OK` です。`UPDATE STATISTICS` を使い、既定では表とその索引を対象にします。5.0.0 と 5.3.2 で検証しました。[対応範囲](../../sqlapp-core-phoenix/README.md#table-statistics)を参照してください。

Cloud Spanner の統計更新は、データベース全体を対象として `OK` です。`ANALYZE` は表名を指定できないため、`SqlType.ANALYZE` を `Catalog` に登録しています。確認したのはエミュレーターだけです。HiRDB は、統計を SQL ではなく `pdgetcst` コマンドで収集するため `N/A` です。対応範囲は [Cloud Spanner](../../sqlapp-core-spanner/README.md#optimizer-statistics) と [HiRDB](../../sqlapp-core-hirdb/README.md#optimizer-statistics) を参照してください。

Db2 for z/OS の統計更新は `SqlType.ANALYZE` で `OK` です。`SYSPROC.DSNUTILU` で `RUNSTATS` ユーティリティを呼び出します。実行には、戻りコードも確認する `Db2ZosUtilityExecutor` を使ってください。単体テストだけで、サーバーでは実行していません。[対応範囲](../../sqlapp-core-db2-zos/README.md#table-statistics)を参照してください。

Db2 for i 7.4–7.6 のオプティマイザー統計は自動収集されます。手動収集には LUW の RUNSTATS や表の ANALYZE 文ではなく、ネイティブの Statistics Manager API を使います。sqlapp はこれらの API をラップせず、表統計の SQL factory を登録しません。手動収集に相当する製品機能があるため、マトリクスでは未実装の TODO としています。IBM i サーバーでの統計更新は実行していません。[対応範囲と IBM の資料](../../sqlapp-core-db2-i/README.md#table-statistics)を参照してください。

Db2 for i 7.4–7.6 の表ロックは SqlType.LOCK で実装しています（既定は EXCLUSIVE、共通の表オプションで SHARE を指定可能）。2027-01-02 に PUB400 IBM i 7.5 と jt400 21.0.7 で外部テスト2件が成功しました。SHARE の共存、EXCLUSIVE の待機、CLOSE_CURSORS_AT_COMMIT を設定した commit/rollback 後の取得を確認しました。Toolbox の既定の HOLD 動作では明示的なロックが保持されます。7.4/7.6 は単体テストだけです。[対応範囲と使用例](../../sqlapp-core-db2-i/README.md#table-locking)を参照してください。

## ClickHouse の実装範囲 {#clickhouse-implementation-scope}

2027-01-02 に更新しました。ロールと接続ノードのサーバー設定は引き続き実装済みです。
所属は、完全な Catalog の CREATE またはユーザー単位の明示的な選択によって OK になりました。
NONE、固定リスト、ALL、ALL EXCEPT は、将来のロール付与に対する意味も保持します。
User は Partial です。パスワードを明示した CREATE/DROP に対応しましたが、認証・接続元・アカウント設定を自動再作成用にはエクスポートしません。
明示的なユーザーの HOST CREATE/ALTER は ClickHouseUserHosts で IP、NAME、REGEXP に対応し、User ALTER は DEFAULT DATABASE にも対応します。
リーダーは空でない既定データベースを保持します。24.8.14.39 の system.users.host_names_like が設定済みの LIKE を返さないため、HOST の自動取得は引き続き対象外です。
接続元制限と既定データベースの再生成を 24.8.14.39 と 25.8.33.6 で検証しました。

デフォルトロール方針は認証情報を取得せずに読み取ります。
TABLE ENGINE と NAMED COLLECTION の権限は、全対象・部分失効を含め、XML と CREATE/GRANT/REVOKE を通じて対象名を保持します。
24.8 のカタログで欠ける対象名は一括 SHOW GRANTS で補完します。24.8.14.39 と 25.8.33.6 で検証しました。
その他の引数付き・廃止済み権限は対象外のため、オブジェクト／列権限は Partial のままです。
接頭辞権限は 24.10 以降で生成し、24.8–24.9 では拒否します。SHOW CREATE ROLE と SHOW GRANTS の一括取得により、
接頭辞フラグのないカタログでもオブジェクトごとの問い合わせを避けます。
MASKED のスロークエリレポートは SELECT/WITH の代表文をマスクして表示します。ネイティブの文字列・heredoc・コメントと SETTINGS の値にも対応します。
INSERT 本体、未対応の文、引用が不確かな文は非表示にし、NONE では本文を取得しません。
ログ条件・保存期間・書き出し遅延による不完全さは引き続き報告します。
ユーザー・デフォルトロール・マスクは、使い捨ての 24.8.14.39・25.8.33.6 と JDBC 0.9.8 で検証しました。
接頭辞権限の再適用は 25.8 で検証しました。24.10 そのもののサーバーは実行しておらず、境界の単体テストと公式構文に基づきます。

残る TODO は変更していません。SCD2 にはトランザクションまたは書き込みを停止した公開処理が必要です。
DETACH・退避・切り離し後の削除には、独立した SQL テーブルではなく物理パーツの識別と復旧が必要です。
分割した行削除は分析エンジンを対象外とする承認済み v1 の範囲に従います。アトミック置換は引き続きテーブル単位です。
自己管理サーバーの基準に対する Column mask の疑問符も維持し、Cloud のマスキング対応とは扱いません。
[実装範囲と制限](../../sqlapp-core-clickhouse/README.md#remaining-matrix-gaps)を参照してください。

Db2 for i 7.4–7.6 の Optimize は SqlType.OPTIMIZE とキャンセル可能な RGZPFM で実装しています。実行時に SQL 名をシステム名へ解決し、永続的な非パーティション SQL 表の単一メンバーを対象にします。既定は排他ロックで、allowRead によりネイティブの読み取り許可ロックを選択できます。2027-01-02 に PUB400 IBM i 7.5 と jt400 21.0.7 で、両ロック設定での削除済み領域の回収、行・索引の保持、ビューと存在しない対象の拒否を確認しました。ジャーナルが必要で、再編成は呼び出し元トランザクションの rollback では戻りません。7.4/7.6 は単体テストだけです。[対応範囲と権限](../../sqlapp-core-db2-i/README.md#table-reorganization)を参照してください。

## PostgreSQL だけの機能 {#postgresql-only-features}

共通の Schema モデルや SPI がないため、ほかの Dialect とは比較していません。PostgreSQL のクラスを拡張した Dialect は継承できますが、ここで対象にしているのは PostgreSQL 本体だけです。

| 機能 | 入口 |
|---|---|
| 拡張、FDW、外部テーブル | `PostgresSchemaObject` |
| 行レベルセキュリティのポリシー | `PostgresSchemaObject` |
| 照合順序、拡張統計 | `PostgresSchemaObject` |
| パブリケーション、サブスクリプション | `PostgresSchemaObject` |
| 定義済みロール | `PostgresPredefinedRoleBuilder` |
| EXPLAIN のオプション | `PostgresExplainBuilder` |
| `JSON_TABLE` と SQL/JSON 関数 | `PostgresJsonTableBuilder`, `PostgresSqlJsonBuilder` |
| 監視、バッファキャッシュ、amcheck | `PostgresMonitoringBuilder`, `PostgresBufferCacheBuilder`, `PostgresAmcheckBuilder` |
| pgcrypto、UUID、dblink | `PostgresPgcryptoBuilder`, `PostgresUuidBuilder`, `PostgresDblinkServerBuilder` |

## PostgreSQL 自体の未開発機能 {#gaps-on-postgresql-itself}

比較対象の機能はすべて実装済みです。統計は `SqlType.ANALYZE` で更新できます。`planMaintenance` と `applyMaintenance` で実行する `maintenance.yaml` の `statistics` セクションは SQL Server、PostgreSQL、AlloyDB、EDB EPAS、Oracle、Db2 LUW だけが実装済みです。[統計メンテナンス](../gradle-plugin/statistics-maintenance.md)を参照してください。
