# 索引の利用状況レポート: 重複、冗長、未使用の索引 {#index-usage-report-duplicate-redundant-and-unused-indexes}

[ドキュメント索引](../README.md) · [開発索引](README.md)

状態: PostgreSQL、SQL Server、MySQL、MariaDB、Oracle Database は実装済みです(2026-12-26)。
[利用者向けガイド](../gradle-plugin/index-usage.md)を参照してください。

`reportIndexUsage` は、稼働中のデータベースで不要かもしれない索引を一覧にします。カタログと、データベースが
すでに集めている統計を読むだけです。

## 決定事項 {#decisions}

- **[健全性検査](database-health-check-design.md)のルールではなく、レポートにする。** 読み取りが数えられて
  いないことは手がかりであり、誤った状態ではありません。ビルドの合否を決める材料にはしません。候補があっても
  タスクは失敗しません。
- **`DROP INDEX` は出力しない。** 索引の名前と、先に確かめることを示します。
- **観測期間が足りないものは、未使用とは呼ばない。** `minObservationPeriod`(30 日)に届かない場合や、
  カウンターの開始が分からない場合、読み取りのない索引は候補とは別に一覧にします。30 日は出発点であり、
  ベンダーの推奨値ではありません。
- **候補をすべて削除しても、クエリの最後の索引は失わせない。** [残す索引](#which-index-is-kept)を参照して
  ください。

## 定義 {#definitions}

比較するのは、同じテーブルにあり、方式と条件が同じで、どちらも使える索引だけです。キーの文字列には、
順序、演算子クラス、照合順序のうち既定と異なるものを含めます。

次をすべて満たすとき、索引 A は B の*代わりになる*とします。

- A のキーが B のキーと同じである。B-tree と非クラスター化索引では、B のキーで始まる場合も含む。
- B の付加列を、A がキーまたは付加列としてすべて格納している。順序は問わない。
- B が何も強制しない。または、A が同じキーで同じ規則を強制する。規則には `NULLS NOT DISTINCT`、遅延可能な
  制約、`IGNORE_DUP_KEY` を含む。

互いに代わりになるなら `DUPLICATE` です。A だけが B の代わりになり、ほかに B を必要とするものがなければ、
B は `REDUNDANT` です。

読み取りが数えられておらず、何も強制せず、クラスター化索引でも、外部キーの参照先でも、レプリカ識別でも
ない索引が `UNUSED` です。MySQL と MariaDB は、外部キーの列で始まる最後の索引の削除を拒否します。そのため、この 2 つでは
外部キーに必要な索引も `UNUSED` にしません。

検出しないもの: すべてのキーが逆順の索引と、SQL Server でクラスター化索引と同じキーの非クラスター化索引。
どちらも目的があって作られている場合があります。MySQL は、主キーと同じ列のセカンダリ索引を自ら冗長と
しているため(`sys.schema_redundant_indexes`)、このレポートもそれに合わせます。`c` の索引があるときの
`c(10)` のような列の先頭部分の索引と、パーサーがカタログビューに出ない `FULLTEXT` 索引は比較しません。

## 残す索引 {#which-index-is-kept}

重複する索引の中では、役割の重要なもの(主キー、制約、外部キーの参照先、レプリカ識別の順)を残します。次に
読み取りの多いもの、次に名前が先のものです。候補に対して示す残す索引が、それ自体で重複や冗長になることは
ありません。

読み取りのある冗長な索引を、未使用の長い索引を理由に報告することはしません。その場合の候補は長い方です。
そうしないと、両方を削除したときにクエリの索引がなくなります。

## 読み取り方 {#reading}

| | PostgreSQL 10+ | SQL Server 2016+、Azure SQL | MySQL 5.7+、MariaDB 10.5+ |
|---|---|---|---|
| 読み取り | `pg_stat_get_numscans` | `sys.dm_db_index_usage_stats` のシーク、スキャン、ルックアップ | `table_io_waits_summary_by_index_usage` の `COUNT_READ` |
| 最後の読み取り | 16 以降 | あり | 記録されない |
| 書き込み | テーブルの変更行数 | 索引の変更回数 | テーブルの変更回数 |
| カウンターの開始 | `pg_stat_database.stats_reset`。15 以降は、それと `pg_stat_archiver.stats_reset` の遅い方 | インスタンスの起動とデータベースの作成の遅い方。`AUTO_CLOSE` では不明 | サーバーの起動(`Uptime`) |
| 索引の作成 | 記録されない | 記録されない。テーブルの作成を下限とする | 記録されない。同じ下限を使う |

- **PostgreSQL のクラッシュ。** クラッシュするとカウンターは消えます。15 以降では、その後もデータベースの
  `stats_reset` は null のままで、バックエンドだけが強制終了された場合はサーバーの起動時刻も変わりません。
  アーカイバーの統計にはクラッシュの時刻が入り、通常の再起動では保たれます。15、16、18.4 で確認しました。
  14 以前はデータベースの列に入ります(10 と 14 で確認)。
- **PostgreSQL のパーティションテーブル。** アタッチされたパーティションの索引は単独では削除できません。
  サイズとカウンターは、パーティションテーブルの索引に合算します。
- **SQL Server の現地時刻。** ビューはサーバーの現地時刻を使います。読み取り時点の UTC との差を適用するため、
  夏時間の切り替えより前の時刻は、その分ずれることがあります。
- **SQL Server の索引の種類。** 比較するのは非クラスター化の行ストア索引だけです。メモリ最適化、空間、XML の
  索引にはカウンターがありません。
- **MySQL のテーブルの変更。** `CREATE INDEX` はテーブルの全索引のカウンターを消し、`CREATE_TIME` を更新する
  ため、上の下限がこの場合にも働きます。`RENAME TABLE` はカウンターを消しますが `CREATE_TIME` を変えません。
  これは検出できないため、レポートに注記します。5.7、8.0、8.4 で確認しました。
- **MySQL のパフォーマンススキーマの設定。** 計測器、コンシューマー、`setup_objects` を読みます。そこで対象外の
  テーブルは、0 回ではなくカウンターなしとします。サーバーのメモリが足りず数えられなかった索引も同じです。
- **MySQL の `FULLTEXT` 索引。** `MATCH ... AGAINST` は索引なしの読み取りとして数えられ、索引のカウンターは
  0 のままです(5.7、8.0、8.4、9 で確認)。そのため、このレポートではカウンターなしとします。
  `sys.schema_unused_indexes` も同じカウンターを使っています。
- **MySQL の名前。** カタログビューの名前の列は大文字と小文字を区別しません。ビューを 1 つずつ読んで Java で
  組み合わせるため、テーブル `t` と `T` は混ざりません。
- **MySQL の不可視の索引**は、使えない索引として数えます。クエリに使われないため、ほかの索引が冗長である
  理由にもなりません。
- **MariaDB。** MySQL の読み取りを使い、次の違いに対応します。10.5、11.4、11.8 で確認しました。
  パフォーマンススキーマは既定で無効で、その場合は定義だけを比較します。行が見つからない検索は数えられません。
  `VECTOR` 索引の検索も数えられません。`IGNORED` の索引は、不可視の索引と同じに扱います。システム
  バージョニングのテーブルも対象です。
- **Oracle Database の利用状況。** `DBA_INDEX_USAGE`(12.2 以降)に読み取りと最後の読み取りがあり、再起動後も
  残ります。既定では標本だけを記録します。18c XE と 23ai Free で、2 つの索引にそれぞれ 100 回と 3 回の実行を
  したところ、記録されたのは 1 つだけか、まったくなしでした。`_iut_stat_collection_type` を `ALL` にすると
  5 回中 5 回が記録されました。そのため、標本に記録のない索引は、期間に関係なく未判定とします。
- **Oracle Database のカウンターの開始。** データベース、プラガブルデータベース、カウンターの表の作成と、
  インスタンスの起動のうち、最も遅いものです。その後に収集方法が変更されていれば、不明とします。索引の作成日時は
  記録されるので、下限に使います。
- **Oracle Database の定義。** 逆キー索引は、先頭のキーでの検索には使えません。グローバルパーティション索引、
  ビットマップ結合索引、ドメイン索引、ベクトル索引は比較しません。最後の 2 つは読み取りでも判断しません。使えない
  パーティションがある索引は、使えない索引として数えます。同じ列に可視の索引を 2 つ作ることはできないため、
  重複は出ない見込みです。
- **Oracle Database のライセンス。**
  [ライセンス情報](https://docs.oracle.com/en/database/oracle/oracle-database/19/dblic/Licensing-Information.html)は、
  `DBA_HIST_*`、アクティブセッション履歴、ADDM を Diagnostics Pack に挙げています。`DBA_INDEX_USAGE` の名前は
  ありません(19c と 23ai の版を確認)。このレポートは、挙げられたビューを読みません。
- **MariaDB の `WITHOUT OVERLAPS`。** この一意索引は、同じ列の普通の一意索引と同じに見えますが、より多くを
  禁止するため、2 つは重複ではありません。カタログビューで分かるのは 11.4 以降だけです。`SHOW CREATE TABLE`
  ならどの版でも分かるため、同じ一意索引が複数あるテーブルごとに読みます。
- これを除き、文の数は、索引の数によって変わりません。

## モジュール {#modules}

| モジュール | 変更 |
|---|---|
| `sqlapp-core` | `dev.sqlapp.data.db.indexusage`。`Dialect.createIndexUsageReader()`。健全性検査と共有する `CatalogObjectScope` |
| `sqlapp-core-postgres`、`sqlapp-core-sqlserver`、`sqlapp-core-mysql`、`sqlapp-core-mariadb`、`sqlapp-core-oracle` | カタログの問い合わせ |
| `sqlapp-command` | `ReportIndexUsageCommand`、JSON、Markdown、コンソールのレポート |
| `sqlapp-gradle-plugin` | `ReportIndexUsageTask` |

モジュールの依存は追加しません。PostgreSQL を基にした製品と そのほかの MySQL 互換の製品は、この対応を引き継ぎません。

## テスト {#tests}

- データベースなし: 重複、前方一致、付加列、強制する規則、残す索引、使用と未使用の組み合わせ、観測期間、
  対象範囲、オプション。
- Docker: PostgreSQL 10、11、16、18.4 と、別のタイムゾーンで動かした SQL Server 2017、2022。MySQL 5.7、8.0、
  8.4、9。MariaDB 10.5、11.4、11.8。Oracle Database 18c XE、23ai Free。権限のないユーザー。PostgreSQL 14、16、18.4 でのクラッシュ。

## 出典 {#sources}

2026-12-26 に確認しました。

- PostgreSQL: [cumulative statistics](https://www.postgresql.org/docs/current/monitoring-stats.html),
  [pg_index](https://www.postgresql.org/docs/current/catalog-pg-index.html)
- SQL Server: [sys.dm_db_index_usage_stats](https://learn.microsoft.com/en-us/sql/relational-databases/system-dynamic-management-views/sys-dm-db-index-usage-stats-transact-sql)
- MySQL: [table I/O summary](https://dev.mysql.com/doc/refman/8.4/en/performance-schema-table-wait-summary-tables.html),
  [sys.schema_redundant_indexes](https://dev.mysql.com/doc/refman/8.4/en/sys-schema-redundant-indexes.html)
- MariaDB: 実際のサーバーで確認
- Oracle Database: [DBA_INDEX_USAGE](https://docs.oracle.com/en/database/oracle/oracle-database/19/refrn/DBA_INDEX_USAGE.html),
  [V$INDEX_USAGE_INFO](https://docs.oracle.com/en/database/oracle/oracle-database/19/refrn/V-INDEX_USAGE_INFO.html)
