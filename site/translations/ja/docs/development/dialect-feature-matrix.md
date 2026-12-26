# Dialect 機能一覧 {#dialect-feature-matrix}

[開発一覧](README.md) · [互換性マトリクス](../compatibility.md)

PostgreSQL を基準に、各 Dialect モジュールが実装している機能をまとめた一覧です。示しているのは「コードがあるか」です。対応サーバーバージョンと実機での検証状況は[互換性マトリクス](../compatibility.md)にあり、ここでの `○` は実機で検証済みという意味ではありません。

## 表の見方 {#how-to-read-the-tables}

| 記号 | 意味 |
|---|---|
| `○` | 実装済み。スキーマオブジェクトでは、メタデータの読み取りと DDL 生成（権限では `GRANT`）の両方がある。 |
| `△` | 一部だけ実装。表の下の注を参照。 |
| `R` | メタデータの読み取りだけ。DDL 生成はない。 |
| `G` | SQL 生成だけ。メタデータの読み取りはない。 |
| `☐` | 未開発。DB に機能または相当するものがある、あるいは製品側に妨げるものがない。 |
| `×` | サポートできない。DB に機能がない。 |
| `—` | 不要。表の下の注を参照。 |
| `?` | DB に機能があるか、または継承したコードがその DB で動くかが不明。 |

実装済みの記号は、2026-12-26 にコンパイル済みの作業ツリーから取得しました。各モジュールの最新の Dialect クラスを読み込み、カタログリーダー、SQL ファクトリ、保守機能のファクトリ、サービスプロバイダーを DB 接続なしで列挙しています。必ず例外を投げるファクトリは数えていません。パーティション定義の列と、注で説明しているセルは、ソースとモジュールの README から手作業で設定しました。`☐` と `×` の区別は製品知識による判断で、各ベンダーのマニュアルとは照合していません。作業を計画する前にマニュアルを確認してください。

作業ツリーには未コミットの作業があり、それも含めています。対象は、openGauss のシノニム・Transform・SCD2 スナップショット・採番カウンター、OceanBase のパーティション保守と行パージ、スロークエリレポートです。古いサーバーバージョンでは、最新の Dialect クラスより対応範囲が狭いことがあります。

## 集計 {#summary}

記号ごとの機能数です。「PostgreSQL にないオブジェクト」の表は含みません。`×` には `—` を含みます。機能は PostgreSQL 側から選んでいるため、この数は Dialect の品質を示すものではありません。

| Dialect | ○ | △ / R / G | ☐ | × | ? |
|---|--:|--:|--:|--:|--:|
| **PostgreSQL** | 41 | 7 | 1 | 1 | 0 |
| Aurora PostgreSQL | 40 | 7 | 2 | 1 | 0 |
| AlloyDB | 40 | 7 | 2 | 1 | 0 |
| EDB EPAS | 40 | 7 | 2 | 1 | 0 |
| YugabyteDB | 37 | 6 | 3 | 3 | 1 |
| CockroachDB | 22 | 0 | 19 | 6 | 3 |
| openGauss | 32 | 7 | 10 | 0 | 1 |
| Oracle | 31 | 7 | 6 | 6 | 0 |
| SQL Server | 32 | 9 | 4 | 5 | 0 |
| Db2 LUW | 34 | 1 | 7 | 8 | 0 |
| Db2 for z/OS | 20 | 0 | 24 | 6 | 0 |
| Db2 for i | 20 | 0 | 20 | 10 | 0 |
| MySQL | 33 | 1 | 4 | 12 | 0 |
| Aurora MySQL | 22 | 6 | 11 | 11 | 0 |
| MariaDB | 29 | 5 | 5 | 11 | 0 |
| TiDB | 19 | 5 | 11 | 15 | 0 |
| OceanBase (MySQL) | 25 | 6 | 9 | 10 | 0 |
| SAP HANA | 31 | 0 | 7 | 12 | 0 |
| Informix | 33 | 1 | 7 | 8 | 1 |
| SAP ASE | 19 | 5 | 19 | 7 | 0 |
| Firebird | 26 | 1 | 8 | 15 | 0 |
| HiRDB | 16 | 3 | 16 | 12 | 3 |
| Vertica | 20 | 5 | 9 | 16 | 0 |
| ClickHouse | 13 | 0 | 12 | 24 | 1 |
| Databricks | 14 | 0 | 16 | 19 | 1 |
| Dr.Sum | 4 | 0 | 7 | 19 | 20 |
| Cloud Spanner | 15 | 0 | 8 | 25 | 2 |
| Phoenix | 9 | 2 | 6 | 33 | 0 |
| H2 | 21 | 3 | 6 | 20 | 0 |
| HSQLDB | 29 | 1 | 3 | 16 | 1 |
| SQLite | 17 | 0 | 5 | 28 | 0 |
| DuckDB | 20 | 0 | 6 | 24 | 0 |
| Access (MDB) | 5 | 1 | 7 | 36 | 1 |

## テーブルと制約 {#tables-and-constraints}

| Dialect | テーブル | 差分ALTER | 索引 | PK / UNIQUE | 外部キー | CHECK | EXCLUDE | パーティション定義 | 一時表 |
|---|:-:|:-:|:-:|:-:|:-:|:-:|:-:|:-:|:-:|
| **PostgreSQL** | ○ | ○ | ○ | ○ | ○ | ○ | ○ | ○ | ○ |
| Aurora PostgreSQL | ○ | ○ | ○ | ○ | ○ | ○ | ○ | ○ | ○ |
| AlloyDB | ○ | ○ | ○ | ○ | ○ | ○ | ○ | ○ | ○ |
| EDB EPAS | ○ | ○ | ○ | ○ | ○ | ○ | ○ | ○ | ○ |
| YugabyteDB | ○ | ○ | ○ | ○ | ○ | ○ | × | ○ | ○ |
| CockroachDB | ○ | ○ | ○ | ○ | ○ | ○ | × | ☐ | ○ |
| openGauss | ○ | ○ | ○ | ○ | ○ | ○ | ? | ○ | ○ |
| Oracle | ○ | ○ | ○ | ○ | ○ | ○ | × | ○ | ○ |
| SQL Server | ○ | ○ | ○ | ○ | ○ | ○ | × | ○ | ○ |
| Db2 LUW | ○ | ○ | ○ | ○ | ○ | ○ | × | ○ | ○ |
| Db2 for z/OS | ○ | ○ | ○ | ○ | ○ | ○ | × | ○ | ☐ |
| Db2 for i | ○ | ○ | ○ | ○ | ○ | ○ | × | ○ | ☐ |
| MySQL | ○ | ○ | ○ | ○ | ○ | ○ | × | ○ | ○ |
| Aurora MySQL | ○ | ○ | ○ | ○ | ○ | ○ | × | ○ | ○ |
| MariaDB | ○ | ○ | ○ | ○ | ○ | ○ | × | ○ | ○ |
| TiDB | ○ | ○ | ○ | ○ | ○ | ○ | × | ○ | ○ |
| OceanBase (MySQL) | ○ | ○ | ○ | ○ | ○ | ○ | × | ○ | ○ |
| SAP HANA | ○ | ○ | ○ | ○ | ○ | ○ | × | ○ | ○ |
| Informix | ○ | ○ | ○ | ○ | ○ | ○ | × | ○ | ○ |
| SAP ASE | ○ | ○ | ○ | ○ | ○ | ○ | × | ☐ | ○ |
| Firebird | ○ | ○ | ○ | ○ | ○ | ○ | × | × | ○ |
| HiRDB | ○ | ○ | ○ | △ | ○ | ○ | × | ○ | ○ |
| Vertica | ○ | ○ | ○ | ○ | ○ | ○ | × | ○ | ○ |
| ClickHouse | ○ | ○ | ○ | × | × | ○ | × | ○ | ○ |
| Databricks | ○ | ○ | × | ○ | ○ | ○ | × | ○ | ? |
| Dr.Sum | ○ | ☐ | ○ | ○ | × | × | × | ? | ? |
| Cloud Spanner | ○ | ○ | ○ | ○ | ○ | ○ | × | × | × |
| Phoenix | ○ | ○ | ○ | ○ | × | × | × | × | × |
| H2 | ○ | ○ | ○ | ○ | ○ | ○ | × | × | ○ |
| HSQLDB | ○ | ○ | ○ | ○ | ○ | ○ | × | × | ○ |
| SQLite | ○ | ○ | ○ | ○ | ○ | ○ | × | × | ○ |
| DuckDB | ○ | ○ | ○ | ○ | ○ | ○ | × | × | ○ |
| Access (MDB) | ○ | ○ | ○ | ○ | ○ | ? | × | × | × |

HiRDB の PK / UNIQUE が `△` なのは、汎用の `UNIQUE` 表制約が DB にないためです。主キー、ユニーク索引、クラスタキーには対応しています。Dr.Sum はキーを `NOT NULL UNIQUE` または `COMPOUND KEY` に変換します。ClickHouse には強制される主キーがなく、ソートキーは別にモデル化しています。HiRDB の CHECK と外部キー、SQLite の外部キーは `CREATE TABLE` の中でだけ生成します。YugabyteDB は PostgreSQL の `EXCLUDE` 用コードを継承していますが、製品側がこの制約を拒否します。

## ビュー・ルーチン・型 {#views-routines-and-types}

| Dialect | ビュー | マテビュー | 関数 | プロシージャ | トリガー | シーケンス | ドメイン | ユーザー定義型 | ルール | 演算子 / クラス |
|---|:-:|:-:|:-:|:-:|:-:|:-:|:-:|:-:|:-:|:-:|
| **PostgreSQL** | ○ | ○ | ○ | ○ | ○ | ○ | ○ | ○ | R | ○ |
| Aurora PostgreSQL | ○ | ○ | ○ | ○ | ○ | ○ | ○ | ○ | R | ○ |
| AlloyDB | ○ | ○ | ○ | ○ | ○ | ○ | ○ | ○ | R | ○ |
| EDB EPAS | ○ | ○ | ○ | ○ | ○ | ○ | ○ | ○ | R | ○ |
| YugabyteDB | ○ | ○ | ○ | ○ | ○ | ○ | ○ | ○ | R | ○ |
| CockroachDB | ○ | ○ | ○ | ☐ | ☐ | ○ | × | ○ | × | × |
| openGauss | ○ | ○ | ○ | ○ | ○ | ○ | ○ | ○ | R | ○ |
| Oracle | ○ | ○ | ○ | ○ | ○ | ○ | ○ | ○ | × | R |
| SQL Server | ○ | × | ○ | ○ | ○ | ○ | R | R | R | × |
| Db2 LUW | ○ | ○ | ○ | ○ | ○ | ○ | ○ | ○ | × | × |
| Db2 for z/OS | ○ | ○ | ○ | ○ | ○ | ○ | ○ | × | × | × |
| Db2 for i | ○ | ○ | ○ | ○ | ○ | ○ | ○ | × | × | × |
| MySQL | ○ | × | ○ | ○ | ○ | × | × | × | × | × |
| Aurora MySQL | ○ | × | ○ | ○ | ○ | × | × | × | × | × |
| MariaDB | ○ | × | ○ | ○ | ○ | ○ | × | × | × | × |
| TiDB | ○ | × | × | × | × | ○ | × | × | × | × |
| OceanBase (MySQL) | ○ | ☐ | ○ | ○ | ○ | ○ | × | × | × | × |
| SAP HANA | ○ | × | ○ | ○ | ○ | ○ | × | ○ | × | × |
| Informix | ○ | × | ○ | ○ | ○ | ○ | × | ○ | × | × |
| SAP ASE | ○ | ☐ | ○ | ○ | ○ | × | R | × | ☐ | × |
| Firebird | ○ | × | ○ | ○ | ○ | ○ | ○ | × | × | × |
| HiRDB | ○ | × | ○ | ○ | ○ | ○ | × | ○ | × | × |
| Vertica | ○ | × | ○ | ○ | × | ○ | × | × | × | × |
| ClickHouse | ○ | ○ | ○ | × | × | × | × | × | × | × |
| Databricks | ○ | ○ | ○ | ☐ | × | × | × | × | × | × |
| Dr.Sum | ○ | × | ? | ? | × | × | × | × | × | × |
| Cloud Spanner | ○ | × | ? | × | × | ○ | × | × | × | × |
| Phoenix | ○ | × | R | × | × | ○ | × | × | × | × |
| H2 | ○ | × | ○ | × | ○ | ○ | ○ | × | × | × |
| HSQLDB | ○ | × | ○ | ○ | ○ | ○ | ○ | ○ | × | × |
| SQLite | ○ | × | × | × | ○ | × | × | × | × | × |
| DuckDB | ○ | × | ○ | × | × | ○ | ○ | ☐ | × | × |
| Access (MDB) | R | × | × | × | × | × | × | × | × | × |

PostgreSQL のプロシージャは `Function` モデル（`ROUTINE_KIND=PROCEDURE`）で読み取り・生成します。PostgreSQL のルールは読み取りと DROP だけで、`CREATE RULE` のファクトリは登録されていません。DuckDB の `CREATE TYPE` の列挙型と、Firebird・Db2 for z/OS・Db2 for i の独自型はドメインとして扱います。Phoenix と Access で汎用 JDBC リーダー（`Jdbc*Reader`）が返す値は、Phoenix の関数を除いて数えていません。CockroachDB は PostgreSQL のトリガーとドメインのファクトリを継承していますが、読み取りに対応していないため数えていません。

## PostgreSQL にないオブジェクト {#objects-postgresql-does-not-have}

| Dialect | パッケージ | シノニム / 別名 | イベント / ジョブ | DBリンク | 列マスク | プロジェクション |
|---|:-:|:-:|:-:|:-:|:-:|:-:|
| **PostgreSQL** | × | × | × | ※1 | × | × |
| Aurora PostgreSQL | × | × | × | ※1 | × | × |
| AlloyDB | × | × | × | ※1 | × | × |
| EDB EPAS | ○ | ○ | ? | ○ | ☐ | × |
| YugabyteDB | × | × | × | ※1 | × | × |
| CockroachDB | × | × | × | × | × | × |
| openGauss | ☐ | ○ | × | ※1 | ? | × |
| Oracle | ○ | ○ | ○ | R | ☐ | × |
| SQL Server | × | R | × | R | ☐ | × |
| Db2 LUW | ○ | ○ | × | ※2 | ○ | × |
| Db2 for z/OS | × | ○ | × | × | ○ | × |
| Db2 for i | × | ○ | × | × | ○ | × |
| MySQL | × | × | ○ | × | × | × |
| Aurora MySQL | × | × | ○ | × | × | × |
| MariaDB | ☐ | × | ○ | × | × | × |
| TiDB | × | × | × | × | × | × |
| OceanBase (MySQL) | × | × | ○ | × | × | × |
| SAP HANA | × | ○ | ☐ | ☐ | ☐ | × |
| Informix | ? | ○ | × | ? | × | × |
| SAP ASE | × | × | × | R | × | × |
| Firebird | ○ | × | × | × | × | × |
| HiRDB | × | ? | × | ? | × | × |
| Vertica | × | × | R | × | ? | ○ |
| ClickHouse | × | × | × | × | ? | ○ |
| Databricks | × | × | × | × | ☐ | × |
| Dr.Sum | × | × | × | × | × | × |
| Cloud Spanner | × | ○ | × | × | × | × |
| Phoenix | × | × | × | × | × | × |
| H2 | × | ○ | × | R | × | × |
| HSQLDB | × | ○ | × | × | × | × |
| SQLite | × | × | × | × | × | × |
| DuckDB | × | × | × | ? | × | × |
| Access (MDB) | × | × | × | × | × | × |

`※1`: 外部サーバー、ユーザーマッピング、外部テーブル（FDW）は `DbLink` モデルではなく [PostgreSQL スキーマオブジェクト](postgresql-schema-objects.md)として扱います。`※2`: Db2 LUW のフェデレーションは `DbLink` モデルではなく専用の型付きリーダーで扱います。SQL Server と SAP ASE のリンクサーバーは公開 DB リンクとして、H2 のリンク表はテーブルリンクとして読み取ります。

## 権限・表領域・設定 {#security-tablespaces-and-settings}

| Dialect | ロール | ロール所属 | ユーザー | オブジェクト権限 | 列権限 | ルーチン権限 | 表領域 | サーバー設定 |
|---|:-:|:-:|:-:|:-:|:-:|:-:|:-:|:-:|
| **PostgreSQL** | R | R | R | R | R | ○ | R | ○ |
| Aurora PostgreSQL | R | R | R | R | R | ○ | R | ○ |
| AlloyDB | R | R | R | R | R | ○ | R | ○ |
| EDB EPAS | R | R | R | R | R | ○ | R | ○ |
| YugabyteDB | R | R | R | R | R | ○ | ○ | ○ |
| CockroachDB | ☐ | ☐ | ☐ | ☐ | ☐ | ☐ | × | ☐ |
| openGauss | R | R | R | R | R | ○ | R | ○ |
| Oracle | R | R | R | R | R | ☐ | R | ○ |
| SQL Server | R | R | R | R | R | ☐ | R | ○ |
| Db2 LUW | ○ | ○ | × | ○ | ○ | ○ | R | ☐ |
| Db2 for z/OS | ☐ | ☐ | × | ○ | ○ | ○ | ☐ | ☐ |
| Db2 for i | × | × | × | ○ | ○ | ○ | × | ☐ |
| MySQL | ○ | ○ | R | ○ | ○ | ○ | ☐ | ○ |
| Aurora MySQL | R | R | R | R | R | G | ☐ | ○ |
| MariaDB | R | ☐ | R | R | R | G | × | ○ |
| TiDB | R | R | R | R | R | × | × | ○ |
| OceanBase (MySQL) | R | R | R | R | R | G | × | ○ |
| SAP HANA | ○ | ○ | ○ | ○ | ○ | ○ | × | ○ |
| Informix | ○ | ○ | ○ | ○ | ○ | ○ | R | ○ |
| SAP ASE | R | R | R | ☐ | ☐ | ☐ | R | ○ |
| Firebird | ○ | ○ | ☐ | ○ | ○ | ○ | R | ○ |
| HiRDB | × | × | ○ | ○ | ? | ☐ | R | ☐ |
| Vertica | R | R | R | R | ☐ | ☐ | R | ○ |
| ClickHouse | ☐ | ☐ | ☐ | ☐ | ☐ | × | × | ☐ |
| Databricks | × | × | × | ☐ | ☐ | ☐ | × | ☐ |
| Dr.Sum | × | ? | ? | ☐ | × | ? | × | ? |
| Cloud Spanner | ○ | ○ | × | ○ | ○ | ? | × | × |
| Phoenix | × | × | × | R | × | × | × | × |
| H2 | R | ☐ | R | R | × | × | × | ○ |
| HSQLDB | ○ | ○ | R | ○ | ○ | ○ | × | ○ |
| SQLite | × | × | × | × | × | × | × | ☐ |
| DuckDB | × | × | × | × | × | × | × | ☐ |
| Access (MDB) | × | × | × | × | × | × | × | × |

PostgreSQL ではオブジェクト権限を読み取りますが、`GRANT` / `REVOKE` を生成できるのはルーチン権限だけです。Aurora MySQL、MariaDB、OceanBase のルーチン権限が `G` なのは、継承した MySQL の生成処理だけがあり、リーダーがないためです。

## データ転送と Transform {#data-transfer-and-transform}

| Dialect | ネイティブbulk insert | bulk upsert | MERGE / upsert SQL | シーケンス一括採番 | 採番カウンター再設定 | 表の原子的置換 | SCD2スナップショット | Transform |
|---|:-:|:-:|:-:|:-:|:-:|:-:|:-:|:-:|
| **PostgreSQL** | ○ | ○ | ○ | ○ | ○ | ○ | ○ | ○ |
| Aurora PostgreSQL | ○ | ○ | ○ | ○ | ○ | ○ | ○ | ○ |
| AlloyDB | ○ | ○ | ○ | ○ | ○ | ○ | ○ | ○ |
| EDB EPAS | ○ | ○ | ○ | ○ | ○ | ○ | ○ | ○ |
| YugabyteDB | ○ | ○ | ○ | ○ | ○ | ○ | ☐ | ○ |
| CockroachDB | ○ | ○ | ○ | ○ | ○ | ○ | ☐ | ○ |
| openGauss | ○ | ○ | ☐ | ○ | ○ | ○ | ○ | ○ |
| Oracle | ○ | ○ | ○ | ○ | ○ | ☐ | ○ | ○ |
| SQL Server | ○ | ○ | ○ | ○ | ○ | ☐ | ○ | ○ |
| Db2 LUW | ○ | ○ | ○ | ○ | ○ | ☐ | ○ | ○ |
| Db2 for z/OS | ☐ | ☐ | ○ | ○ | ☐ | ☐ | ☐ | ☐ |
| Db2 for i | ☐ | ☐ | ○ | ○ | ☐ | ☐ | ☐ | ☐ |
| MySQL | ○ | ○ | ○ | × | ○ | ☐ | ○ | ○ |
| Aurora MySQL | ○ | ○ | ○ | × | ○ | ☐ | ○ | ○ |
| MariaDB | ○ | ○ | ○ | ☐ | ○ | ☐ | ○ | ○ |
| TiDB | ○ | ○ | ○ | ☐ | ○ | ☐ | ○ | ☐ |
| OceanBase (MySQL) | ☐ | ○ | ○ | ☐ | ○ | ☐ | ○ | ○ |
| SAP HANA | ○ | ○ | ○ | ○ | ☐ | ☐ | ○ | ○ |
| Informix | ○ | ○ | ○ | ○ | ☐ | ○ | ○ | ○ |
| SAP ASE | ○ | ○ | ○ | × | ☐ | ☐ | ○ | ○ |
| Firebird | ○ | ○ | ○ | ☐ | ☐ | ☐ | ☐ | ○ |
| HiRDB | ☐ | ☐ | × | ☐ | × | ☐ | ☐ | △ |
| Vertica | ○ | ○ | ○ | ○ | ☐ | ☐ | ○ | ○ |
| ClickHouse | ○ | × | × | × | × | ※3 | ☐ | ○ |
| Databricks | ○ | ○ | ○ | × | ☐ | × | ☐ | ○ |
| Dr.Sum | ☐ | ? | × | × | × | ☐ | ☐ | ☐ |
| Cloud Spanner | ☐ | ☐ | ○ | ○ | ☐ | ☐ | ☐ | ○ |
| Phoenix | ☐ | ○ | ○ | ○ | × | × | ☐ | ☐ |
| H2 | ☐ | ☐ | ○ | ○ | ○ | ☐ | ○ | ○ |
| HSQLDB | ○ | ○ | ○ | ○ | ○ | ○ | ○ | ○ |
| SQLite | ○ | ○ | ○ | × | ○ | ☐ | ○ | ○ |
| DuckDB | ○ | ○ | ○ | ○ | ☐ | ○ | ○ | ○ |
| Access (MDB) | ☐ | × | × | × | ☐ | ☐ | ☐ | ☐ |

`※3`: ClickHouse は `TablePublicationProvider` で 1 表ずつ置換します。ネイティブ bulk insert プロバイダーがない Dialect でも JDBC バッチは使えます。openGauss の bulk upsert は `MERGE` を使いますが、単一文の `SqlType.MERGE` ファクトリは有効になっていません。SQLite の upsert には 3.24 以降が必要です。HiRDB の Transform は `TABLE` だけに対応します。Transform の詳細は [Transform 機能の Dialect 対応状況](transform-dialect-status.md)を参照してください。

## パーティション・行・索引・クエリの保守 {#partition-row-index-and-query-maintenance}

| Dialect | パーティション作成 | デフォルト行の移動 | 切り離し | 切り離し表の退避 | 切り離し表の削除 | 直接削除 / 移動 | 行パージ | 索引保守 | スロークエリ |
|---|:-:|:-:|:-:|:-:|:-:|:-:|:-:|:-:|:-:|
| **PostgreSQL** | ○ | ○ | ○ | ○ | ○ | — | ○ | ☐ | ○ |
| Aurora PostgreSQL | ○ | ○ | ○ | ○ | ○ | — | ○ | ☐ | ☐ |
| AlloyDB | ○ | ○ | ○ | ○ | ○ | — | ○ | ☐ | ☐ |
| EDB EPAS | ○ | ○ | ○ | ○ | ○ | — | ○ | ☐ | ☐ |
| YugabyteDB | ○ | ○ | ○ | ○ | ○ | — | ☐ | × | ☐ |
| CockroachDB | ☐ | ☐ | ☐ | ☐ | ☐ | ☐ | ☐ | × | ☐ |
| openGauss | ☐ | ☐ | ☐ | ☐ | ☐ | ☐ | ☐ | ☐ | ☐ |
| Oracle | ○ | ○ | ○ | × | ○ | — | ○ | ☐ | ☐ |
| SQL Server | ○ | ○ | ○ | ○ | ○ | — | ○ | ○ | ○ |
| Db2 LUW | ○ | × | ○ | × | ○ | — | ○ | ☐ | ☐ |
| Db2 for z/OS | ☐ | ☐ | ☐ | ☐ | ☐ | ☐ | ☐ | ☐ | ☐ |
| Db2 for i | ☐ | ☐ | ☐ | ☐ | ☐ | ☐ | ☐ | ☐ | ☐ |
| MySQL | ○ | ○ | ○ | ○ | ○ | — | ○ | ☐ | ☐ |
| Aurora MySQL | ☐ | ☐ | ☐ | ☐ | ☐ | ☐ | ☐ | ☐ | ☐ |
| MariaDB | ○ | ○ | ○ | ○ | ○ | — | ○ | ☐ | ☐ |
| TiDB | ☐ | ☐ | ☐ | ☐ | ☐ | ☐ | ☐ | × | ☐ |
| OceanBase (MySQL) | ○ | ☐ | ☐ | ☐ | ☐ | ○ | ○ | × | ☐ |
| SAP HANA | ○ | ○ | × | × | × | ☐ | ○ | ☐ | ☐ |
| Informix | ○ | ○ | ○ | × | ○ | — | ☐ | ☐ | ☐ |
| SAP ASE | ☐ | ☐ | ☐ | ☐ | ☐ | ☐ | ☐ | ☐ | ☐ |
| Firebird | × | × | × | × | × | × | ☐ | ☐ | ☐ |
| HiRDB | ☐ | ☐ | ☐ | ☐ | ☐ | ☐ | ☐ | ☐ | ? |
| Vertica | × | × | × | × | × | ○ | ☐ | × | ☐ |
| ClickHouse | × | × | ☐ | ☐ | ☐ | ○ | ☐ | × | ☐ |
| Databricks | ☐ | ☐ | ☐ | ☐ | ☐ | ☐ | ☐ | × | ☐ |
| Dr.Sum | ? | ? | ? | ? | ? | ? | ☐ | ? | ? |
| Cloud Spanner | × | × | × | × | × | × | ☐ | × | ☐ |
| Phoenix | × | × | × | × | × | × | ☐ | × | ☐ |
| H2 | × | × | × | × | × | × | ○ | ☐ | ☐ |
| HSQLDB | × | × | × | × | × | × | ☐ | ☐ | × |
| SQLite | × | × | × | × | × | × | ☐ | ☐ | × |
| DuckDB | × | × | × | × | × | × | ☐ | ☐ | × |
| Access (MDB) | × | × | × | × | × | × | ☐ | ☐ | × |

`—`: パーティションを切り離してから表を削除する方式のため不要です。PostgreSQL と、YugabyteDB を除く派生 Dialect は `DETACH ... CONCURRENTLY` にも対応します。ClickHouse と Vertica は INSERT 時にパーティションが自動作成されます。Aurora MySQL と TiDB は、継承した MySQL の保守機能を意図的に無効にしています。OceanBase が対応するのは作成と直接削除だけです。

## SQL 操作とトランザクション {#sql-operations-and-transactions}

| Dialect | DDLロールバック | LOCK TABLE | 統計更新 | VACUUM / 最適化 | 制約の後検証 | COPYストリーム |
|---|:-:|:-:|:-:|:-:|:-:|:-:|
| **PostgreSQL** | ○ | ○ | ○ | ○ | ○ | ○ |
| Aurora PostgreSQL | ○ | ○ | ○ | ○ | ○ | ○ |
| AlloyDB | ○ | ○ | ○ | ○ | ○ | ○ |
| EDB EPAS | ○ | ○ | ○ | ○ | ○ | ○ |
| YugabyteDB | ○ | ○ | ○ | ? | ○ | ○ |
| CockroachDB | ○ | ? | ? | ? | ○ | ○ |
| openGauss | ○ | ○ | ○ | ○ | ○ | ○ |
| Oracle | × | ○ | ☐ | ☐ | ○ | × |
| SQL Server | ○ | ○ | ☐ | ☐ | ○ | × |
| Db2 LUW | ○ | ○ | ☐ | ☐ | ☐ | × |
| Db2 for z/OS | ○ | ☐ | ☐ | ☐ | ☐ | × |
| Db2 for i | ○ | ☐ | ☐ | ☐ | × | × |
| MySQL | × | ○ | ○ | ○ | × | × |
| Aurora MySQL | × | ○ | ○ | ○ | × | × |
| MariaDB | × | ○ | ○ | ○ | × | × |
| TiDB | × | ○ | ○ | ○ | × | × |
| OceanBase (MySQL) | × | ○ | ○ | ○ | × | × |
| SAP HANA | × | ○ | ☐ | ☐ | × | × |
| Informix | ○ | ☐ | ☐ | ☐ | ? | × |
| SAP ASE | ○ | ○ | ☐ | ☐ | × | × |
| Firebird | ○ | ○ | ○ | × | × | × |
| HiRDB | × | ○ | ☐ | ? | × | × |
| Vertica | × | ☐ | ☐ | ☐ | × | × |
| ClickHouse | × | × | × | ○ | × | × |
| Databricks | × | × | ○ | ☐ | × | × |
| Dr.Sum | × | ? | ? | ? | × | × |
| Cloud Spanner | × | × | ☐ | × | × | × |
| Phoenix | × | × | ☐ | × | × | × |
| H2 | × | ○ | ○ | × | × | × |
| HSQLDB | × | ○ | ? | ☐ | × | × |
| SQLite | ○ | × | ○ | ☐ | × | × |
| DuckDB | ○ | × | ○ | ☐ | × | × |
| Access (MDB) | × | × | × | × | × | × |

「DDLロールバック」は `isDdlRollbackable()` の値です。この列の `×` は、Dialect が DDL をロールバック不可として扱うことを示します。PostgreSQL の `ANALYZE` と `VACUUM` のオプションは `PostgresMaintenanceBuilder` で生成します。CockroachDB と YugabyteDB の `?` は、PostgreSQL の SQL を継承しているものの、製品側で使えるか確認していないことを示します。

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

- 共通の `Rule` モデルからの `CREATE RULE` 生成。
- オブジェクト権限と列権限の `GRANT` / `REVOKE`、およびロール、ロール所属、ユーザー、表領域の DDL。
- 索引保守（`createIndexMaintenanceSupport()`）。実装しているのは SQL Server だけです。
