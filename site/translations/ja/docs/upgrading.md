# sqlapp のアップグレード {#upgrading-sqlapp}

すべての sqlapp モジュールを 1 つのテスト済みユニットとしてアップグレードします。 Schema モデル、メタデータリーダー、Dialect、コマンド レイヤー、または Gradle タスクの変更は、アプリケーション ソースがコンパイル可能な場合でも、生成された XML および SQL に影響を与える可能性があります。

このガイドでは、消費者側の検証について説明します。稼働中の運用データベースは必要なく、データベース ベンダーのアップグレード ガイダンスに代わるものでもありません。

## UCanAccess 5.5.0 による Microsoft Access {#microsoft-access-through-ucanaccess-550}

`sqlapp-core-mdb` は UCanAccess 5.5.0 を使います。両方を同時に更新してください。古い sqlapp は新しい JDBC 製品名
`Microsoft Access` を認識しません。Access データベースの古い製品名やバージョンを記録した承認、計画、ベースライン、
Schema XML は作り直してください。検査で接続先と比較するためです。UCanAccess 自身のエラーの SQLState は `15000` ではなく
標準の値になります。この値を指定した再試行の設定は直してください。

- Access の CREATE TABLE に CHECK を含めなくなりました。生成した操作を sqlapp が実行するときに、入力規則として保存します。
  スクリプトにはコメントとして出力します。ビューの CREATE と DROP は例外にならず、同じ方法で保存クエリを書き込み、または削除します。
  `MdbUnsupportedViewFactory` は削除しました。
- JDBC で Access を読み取ると、保存クエリの SQL と、表の入力規則と説明も返すようになりました。比較する前に Schema XML を
  作り直してください。クロス集計、アクション、非表示のクエリを、SQL のないビューとして返すことはなくなりました。
- 独自の実行クラスでは、`getSqlText()` を送る代わりに `SqlOperation.execute(statement)` を呼び出してください。

## 生成キーのカウンターの確認だけを行う処理 {#generated-key-counters-that-are-only-inspected}

`GeneratedKeyCounters.Action` に定数 `BEHIND` を追加しました。これを返すのは、新しいメソッド `GeneratedKeyCounters.inspect` だけです。`Action` を `default` なしの `switch` 式で扱っている場合は、この定数の分岐が必要です。`synchronize` は変わりません。

## BigQuery の DDL、オプション、ルーチンの種類 {#bigquery-ddl-options-and-routine-kinds}

BigQuery のリーダーは、テーブルオプション、ビューの列名と説明、`rounding_mode`、データセットの説明を保持し、
テーブル関数と集計関数も返すようになりました。外部キー名の先頭にテーブル名は付きません。比較する前に Schema XML を
作り直してください。古い XML にないオプションは、`NULL` に戻す変更として生成されます。

- BigQuery が既存テーブルに対して実行できない変更は、無視したりサーバーで失敗したりせず、`UnsupportedOperationException` を
  スローします。対象は `PARTITION BY`、`CLUSTER BY`、照合順序の変更と、`NOT NULL` 列の追加です。テーブルを作り直してください。
- 外部テーブルとスナップショットは、`definition` からだけ作成します。
- 他のデータベースの `FLOAT`、`MONEY`、バイナリラージオブジェクト、`ENUM` の列は BigQuery の型になります。
  `NUMERIC` に収まらない 10 進数型は `BIGNUMERIC` になります。
- 全行を対象とする文の末尾は `WHERE TRUE` になります。

## ClickHouse のカタログとアクセス情報 {#clickhouse-catalog-and-access-metadata}

24.8 以降では、明示的な User CREATE/ALTER に ClickHouseUserHosts（IP、NAME、REGEXP）を指定できます。
リストがすべて空なら HOST NONE です。clickhouse.host と併用しないでください。
User ALTER は User.defaultSchemaName にも対応し、リーダーは空でない default_database をこの値に設定します。
比較前に Schema XML を再エクスポートしてください。返された SQL 操作はすべて実行してください。
アカウント設定とデフォルトロールが別操作になる場合があり、全体は原子的ではありません。
HOST の自動取得は引き続き対象外です。24.8.14.39 では system.users.host_names_like に設定済みの LIKE が現れません。
認証情報は取得しません。既存の共通 API は変更していません。

TABLE ENGINE と NAMED COLLECTION の権限は、ObjectPrivilege による名前付き対象と明示的な全対象に対応しました。
リーダーは対象名を objectName と clickhouse.access_object に保持し、スキーマは設定しません。
24.8 の対象名は一括 SHOW GRANTS で補完します。対象名が空または欠けた旧エクスポートは全対象として再実行せず、再取得してください。
正確な対象名と部分 REVOKE を XML で保持します。カタログの空の access_object は、null の objectName と clickhouse.table_wildcard=1 に正規化します。
共通 API・XML 構造は変更しませんが、これらの権限のメタデータ上の識別と生成 SQL が修正されます。

ClickHouse のカタログはロール、ユーザー識別情報、デフォルトロール方針、所属、明示的な権限とサーバー設定を取得します。
認証・接続元・アカウント設定の完全な再作成情報は取得しないため、識別情報だけのユーザーを Catalog CREATE で再作成することは拒否します。
ターゲットの User を明示的に作り、User.setPassword で別途パスワードを指定してください。新規ユーザーのデフォルトロールは NONE です。
ClickHouseDefaultRoles は NONE、固定リスト、ALL、ALL EXCEPT を表し、既存ユーザーには明示的な User ALTER で適用します。
完全な Catalog CREATE では全所属の付与後にユーザーごとの選択を一度だけ適用します。単独の default=true の所属からは一覧を推測しません。
24.10 以降は ClickHouse2410 に解決され、接頭辞権限を生成します。24.8–24.9、曖昧な対象、その他の引数付き・廃止済み権限は引き続き拒否します。
MASKED のレポートには安全にマスクした SELECT/WITH 本文が現れるようになります。INSERT 本体や不確かな構文は非表示です。
既存の共通 API と Schema XML 構造は変更していません。デフォルトロール方針は Dialect 固有の specifics に保持します。
[対応範囲と制限](../sqlapp-core-clickhouse/README.md#remaining-matrix-gaps)を参照してください。

## Oracle 26ai のメタデータから漏れていたドメイン {#oracle-26ai-domains-missing-from-metadata}

23.26.4 のように、通常のドメインの種類を `REGULAR` と報告する Oracle 26ai のリリースでも、通常のドメインを
読み取るようになりました。以前は、NULL を許可する文字型以外の単一列ドメインがエラーなしで漏れ、複数列の
ドメインには列がありませんでした。比較する前に Oracle の Schema XML をエクスポートし直してください。
古いファイルにないドメインは、差分として報告されます。

## sqlapp-core-test の公開終了 {#sqlapp-core-test-is-no-longer-published}

`sqlapp-core-test` は内部モジュールになりました。`sqlapp-bom` に含まれず、今後はリリースしません。
依存関係を削除してください。データベーステストでテストデータを投入し、テーブルを比較するには
[`sqlapp-dbtest`](data/database-tests.md) を使ってください。以前の基底クラスを置き換えるものではありません。

## SQLite のカタログ {#sqlite-catalog}

カタログリーダーは、SQLite のデータベースを名前のないカタログ 1 つとして返すようになりました。以前は何も返さなかったため、
既定のターゲット `catalog` で `exportSchemaXml` を実行すると、空のファイルが出力されていました。出力にはスキーマと設定が含まれます。

## H2 と HSQLDB のシステムスキーマ {#system-schemas-of-h2-and-hsqldb}

- H2 と HSQLDB の Catalog の CREATE は、`INFORMATION_SCHEMA`、`SYSTEM_LOBS` と、そのオブジェクトの権限を生成しなくなりました。
  読み取りは従来どおりです。HSQLDB では、所有者が GRANT なしで持つ権限も生成しません。
- スキーマ `PUBLIC` の CREATE は、H2 では `CREATE SCHEMA IF NOT EXISTS` になり、HSQLDB では生成しません。
- HSQLDB の Catalog の CREATE は、ほかの権限がすべてそろった `TRIGGER` 権限を `GRANT ALL` として生成します。
- H2 の Catalog の CREATE は、先にすべてのスキーマを、次に全スキーマのオブジェクトを種類ごとに生成します。
- 所有者が管理者でない HSQLDB のスキーマは、所有者を specific の `SCHEMA_OWNER` に持ち、CREATE の末尾に `AUTHORIZATION` が
  付くようになりました。所有者は移行先に存在している必要があります。

## H2 のロール、ユーザー、権限、リンク表 {#h2-roles-users-privileges-and-linked-tables}

- H2 の Catalog の CREATE は、ロールと表権限、およびモデルにパスワードがあるユーザーも生成するようになりました。
  メタデータから読み取ったユーザーにはパスワードがないため省きます。そのユーザーは事前に必要です。
- H2 の Schema の CREATE は、リンク表も生成するようになりました。ユーザーを持つリンクには `TableLink.setPassword` が必要で
  (なしの場合は空文字)、ないと生成に失敗します。以前はエラーなしで省いていました。以前と同じ結果にするには、リンクを Schema から
  削除してください。

## Schemaモデルからのバイト長の削除 {#byte-length-removed-from-the-schema-model}

- `octetLength` を、カラム、引数、関数の戻り値の型、ドメイン、パーティション関数から削除しました。
  `SchemaProperties.OCTET_LENGTH`、`OctetLengthProperty`、Schemaの `LengthProperties` インターフェイスも
  削除しました。`length` を使ってください。Schema XML にはこの属性を出力しません。既存のファイルにある属性は無視します。
- Oracle の `RAW` のカラムとドメインは、サイズを `length` に持つようになりました。以前は `RAW(16)` が
  `RAW(0)` として生成され、サイズの変更が差分として報告されませんでした。Oracle の Schema XML に `RAW` が
  含まれる場合は、エクスポートし直してください。以前に書き出したファイルには、その `length` がありません。
- Oracle の文字セットのアセスメントは、文字の長さだけをデータベースと比較します。

## テストデータ生成のテーブルフィルターとコミット {#test-data-generator-table-filters-and-commits}

- `GenerateDataConfigTask` と `GenerateDataConfigCommand` は、`includeSchemas`、
  `excludeSchemas`、`includeTables`、`excludeTables` を `targetFile` の指定時にも適用するようになりました。
  以前はフィルターが無視され、Schema XML のすべてのテーブルのテンプレートが作成されていました。適用したくない
  フィルターは削除してください。
- `insertMethod` が `AUTO` または `NATIVE` の場合、バルク挿入で書き込むテーブルも、JDBC バッチと同じように、
  テーブルの完了時にコミットするようになりました。以前は後のテーブルと一緒に、または最後にコミットされたため、
  失敗すると完了済みのテーブルの行も失われることがありました。

## スキーマドリフト: 状態を書いていない制約 {#schema-drift-constraints-without-a-stated-state}

期待側の Schema XML に `enforced` と `validated` がなく、データベースが両方を true と報告する場合に、
`checkSchemaDrift` がすべての制約を `DRIFT005` と報告することはなくなりました。この finding の抑止設定は
削除してください。無効にされた制約は引き続き報告します。

## テストデータ生成のジェネレーター列とデータのロケール {#test-data-generator-generator-column-and-data-locale}

ジェネレーターの設定に、任意の項目が3つ増えました。テーブルの `locale` と `filter`、カラムの
`generator` です。既存のYAML、JSON、TOML、Excelのファイルを変更する必要はありません。

- 生成されるExcelテンプレートでは、Columnシートの書式の式の後にジェネレーター列が増え、値の列が
  1列ずつ右にずれます。Tableシートには、スキーマ名の隣にデータのロケールと絞り込みのセルが増えます。
  これらがないブックも引き続き読み込めます。セルの位置を指定して読み書きするスクリプトは
  確認してください。
- `generator` には、任意の `sqlapp-testdata` JARが必要です。JARがクラスパスにあると、
  `GenerateDataConfigTask` は `EMAIL` のように意味が明確なカラムに、従来の式の代わりに
  ジェネレーターを提案します。JARがなければ、提案される値は変わりません。
- `GenerateDataTask`、`GenerateDataFileTask`、`GenerateDataTreeJsonlTask` が、Gradleの
  configuration cacheで動くようになりました。以前は、変数を使う式がある設定が
  「is not a valid expression」で失敗していました。この理由で `--no-configuration-cache` を
  付けていた場合は、外してください。

[現実的なテストデータ](data/realistic-test-data.md)を参照してください。

## インデックスの可視性、NULLの扱い、統計のキー {#index-visibility-null-treatment-and-statistics-keys}

次の値を含むSchema XMLは、書き出し直してください。以前の形式は変換されません。

- 不可視または無視されるインデックスは `visible="false"` になります。以前は、MySQL、MariaDB、
  TiDBでは `enabled="false"`、Oracleではspecificsの `oracle.index.visibility` でした。これらの
  データベースでは、`setEnabled(false)` の代わりに `setVisible(false)` を使ってください。UNIQUE制約の
  可視性の変更も、報告して適用するようになりました。
- 一意キーのNULLの扱いは、プロパティ `nullsDistinct` になりました。specificsの
  `h2.nullsDistinct`(`YES`、`NO`、`ALL`)と、PostgreSQLの `nullsNotDistinct` を置き換えます。
  PostgreSQL 15以降は、表現できない `AllDistinct` を拒否します。
- `getStatistics()` は、型付きの値を持つ `DbInfo` である `ObjectStatistics` を返します。行数のキーは、
  Db2のパーティション、H2、DuckDBでも `ROWS` です。SQL Serverのパーティションは、`used_space` と
  `total_space` の代わりに `DATA_LENGTH` と `ALLOCATED_LENGTH` を持ちます。`Statistics` では、
  `AVG_ROW_COMPRESSION_RAITO` が `AVG_ROW_COMPRESSION_RATIO` に、`ROW_COMPRESSED` が
  `PCT_ROWS_COMPRESSED` になりました。
- 設定値を統計からspecificsへ移しました。SAP HANAのパーティションの `DYNAMIC_RANGE_THRESHOLD` と、
  SQL Serverのファイルの `type` です。しきい値の変更は差分として報告されます。MySQLは
  `ROW_FORMAT` を統計に重ねて入れなくなりました。

## インデックスの充填率 {#index-fill-factor}

インデックスと一意制約の充填率は、プロパティ `fillFactor` になりました。インデックスやキーに
次のspecificsを含むSchema XMLは、書き出し直してください。これらは使われなくなりました。

- PostgreSQLの `fillfactor`。specificsの `OPTIONS` にも含まれていました
- SQL Serverの `FILLFACTOR` と `fill_factor`、SAP ASEの `fill_factor`
- Oracleの `PCT_FREE`、Db2 LUWの `PCTFREE`、HiRDBの `hirdb.FREE_AREA`。これらは空き領域の割合なので、
  `PCTFREE` 20は `fillFactor="80"` になります
- SAP HANAの `BTREE_FILL_FACTOR`

テーブルの値は変わりません。Oracle、SAP ASE、SAP HANAのCREATE文に充填率が含まれるようになり、
Oracleでは充填率が異なるインデックスを再構築します。

## SQL Serverのリンクサーバー {#sql-server-linked-servers}

2005以降のPublicDbLinkメタデータはローカル・旧式のリモートサーバーを除外し、ログイン対応の
数にかかわらずリンクサーバーごとに1行を返します。カタログの文脈、サーバーID、製品・
プロバイダーとサーバーオプションを保持します。userIdに任意のログイン対応を選ばなくなり、
資格情報を含み得るprovider_stringも出力しません。ログイン対応と資格情報の復元はこの表現の
対象外です。コレクションの内容、XML、フィンガープリントが変わるため、スナップショットを
読み直してください。Schema XML形式自体は変わりません。

新しいDROP生成はネイティブのリンクサーバー識別を確認し、既定ではログイン対応を維持します。
同時に削除するにはdropLoginsを明示してください。操作はインスタンス全体に作用し、サーバーの
ALTER ANY LINKED SERVER権限と、ユーザートランザクション外での実行が必要です。
CREATE/ALTERは未対応のままです。Azure SQL DatabaseではDROPを無効にし、SQL Server 2000は
変更しません。[範囲](../sqlapp-core-sqlserver/README.md#linked-server-metadata-and-removal)を参照してください。

## SQL Serverのテーブル型 {#sql-server-table-types}

SQL Server 2008以降で基本的なテーブル型のType CREATE/DROPを追加しました。
索引・キー、CHECK、計算列、メモリ最適化がある型には、完全な定義の明示が必要です。
欠落した再作成を防ぐため、判定フラグをメタデータとXMLに保持します。列メタデータのNULL可否、
数値・小数秒精度、照合順序、Unicodeのバイト長、IDENTITYの開始値・増分、列順を修正しました。
値やフィンガープリントが変わる場合があるため、再作成の前にスナップショットを読み直して
ください。2014以降だけのメモリ最適化カタログ列は旧版から分離しました。

SqlServer2008TypeReader.setObjectNameはドットを保持した生の型名を受け取るようになりました。
結合した名前ではなく、スキーマとカタログを別のセッターで指定してください。新しい判定情報が
ない古いメタデータは、CREATEの前に確認・再取得が必要です。共有のXML・モデル形式と別名型の
Domain対応は変わりません。[範囲](../sqlapp-core-sqlserver/README.md#table-types)を参照してください。

## SQL Serverのファイルグループのメタデータと作成・削除 {#sql-server-filegroup-metadata-and-lifecycle}

Azure SQL Databaseでは、PRIMARYと移行元のファイルグループを含め、CREATE/DROPは意図的に
スキップコメントだけを出力します。接続によるEngineEdition 5の解決は、共通のSqlServer2022
インスタンスではなく `AzureSqlDatabase`（SqlServer2022のサブタイプ）を返すため、クラスの
完全一致で判定するコードは対応が必要です。Managed Instanceと通常のSQL Serverは既存の
DDL動作を維持します。新しいAzure SQL DatabaseのメタデータはSchema XMLに
`productName="Azure SQL Database"` を記録し、報告されたバージョン番号を維持します。
XMLだけの解決でも専用Dialectとファイルグループのスキップを復元できます。
Microsoft SQL Server 12だけを記録した古いスナップショットではAzureと一意に区別できないため、
読み直してください。製品名の変更はXMLやフィンガープリントに影響しますが、新しいXML属性は
追加しません。新規のオフライン対象は `new AzureSqlDatabase()` または製品名
Azure SQL Databaseを明示して解決してください。メタデータ読取は維持します。

2005以降のファイルグループのメタデータは、既定・読み取り専用状態と
`specifics.has_files` を保持するようになりました。値の修正によりXMLやフィンガープリントが
変わる場合があるため、以前のスナップショットを読み直してください。詳細読取はファイルを
グループごとに取得せず、要求された集合について一括取得します。

TableSpace CREATE/DROPは、カタログを明示した通常の空ファイルグループに対応しました。
ファイル、PRIMARY・既定・読み取り専用・特殊なグループ、およびファイルの有無を明示していない
古い型付きメタデータは拒否します。物理ファイルの操作と状態変更は別途必要です。
これらのALTER DATABASE操作には自動コミットモードが必要で、呼び出し元のトランザクション内では
実行できません。生成処理がコミットや接続状態の変更を行うことはありません。SQL Server 2000と
共有形式は変わりません。[対応範囲](../sqlapp-core-sqlserver/README.md#empty-filegroup-creation-and-deletion)を参照してください。

## SQL ServerのDBユーザー {#sql-server-database-users}

SQL Server 2005以降でSQL DBユーザーのオブジェクト単位のCREATE/DROPを追加しました。
手書きのUserにloginUserNameがなければWITHOUT LOGINで作成し、指定されていれば既存の
ログインに対応付けます。パスワードと未対応のCREATEオプションは明示エラーです。
組み込みユーザーは保護し、ロール所属と権限は引き続き別に扱います。

2012以降のユーザーメタデータには `specifics.authentication_type` を追加し、サーバー
プリンシパルを一括結合してログイン名を解決します。不可視・孤立したINSTANCEのログインは
WITHOUT LOGINと推測せず未解決として扱います。再作成には可視または明示的に指定した
ログイン名が必要です。認証種別とログイン名のない古いメタデータでは、WITHOUT LOGINと
分かっているユーザーに限ってNONEを明示してください。認証種別を取得するには
スナップショットを読み直してください。追加メタデータによりXMLやフィンガープリントが
変わる場合があります。共有形式とSQL Server 2000は変わりません。
[対応範囲](../sqlapp-core-sqlserver/README.md#database-user-creation-and-deletion)を参照してください。

## SQL Serverの動的データマスク {#sql-server-dynamic-data-masks}

SQL Server 2016以降で `Column.maskingFunction` を使ったマスクのみのALTERテーブル差分を
生成するようになりました。以前は型の変更だけを出力し、マスクが反映されない場合がありました。
同じ列の他のプロパティとマスクの変更は分けてください。同時に変更すると明示エラーにします。
SQL Server 2005–2014ではマスク差分を拒否します。計算列のマスクと、空文字以外の空白のみの
関数も、無視したりそのまま渡したりせずエラーにします。

マスクのリテラルはUnicode文字列になりました。readerはネイティブカタログの二重化された
アポストロフィを復号します。値やフィンガープリントが変わる場合があるため、アポストロフィを
含む以前のスナップショットは再作成の前に読み直してください。共有のXML/YAML形式は
変わりません。[範囲と権限](../sqlapp-core-sqlserver/README.md#dynamic-data-masking)を参照してください。

## SQL Serverの別名型 {#sql-server-alias-types}

SQL Server 2005以降で、通常のスカラー別名型のDomain CREATE/DROPを追加しました。
このDialectのDomain参照は既定でTYPE_NAMEの意味を持ち、Column.setDomainで明示した参照は
別名型の名前を出力します。読取では数値精度、Unicodeの文字長、ゼロを含む小数秒精度、
型IDによる結合を修正しました。Domainメタデータからシステムのsysnameと
CLR型/テーブル型を除外し、ネイティブの基底型名、バイト長、古いDEFAULT/RULEバインドの
マーカーを保持します。メタデータXMLの値とフィンガープリントに影響するため、以前の
スナップショットを再利用せずソースを読み直してください。
SqlServer2005DomainReader.setObjectNameはドットを含めて生の別名型名を受け取ります。
結合した名前ではなく、スキーマとカタログをそれぞれのセッターで指定してください。
以前の継承したドット分割の動作から変わります。

文字型の照合順序をモデルで指定した場合、CREATE時の現在のDBと一致する必要があります。
不一致なら生成SQLはエラーになり、型を作成しません。バインドしたデフォルトとルールは別途
再作成する必要があり、通常のCREATEでは拒否します。型の権限、明示的な所有者の上書き、
別名型の置換はこの対応の対象外です。共有XML/YAML形式、依存関係、SQL Server 2000、
版解決は変わりません。[対応範囲と移行時の制限](../sqlapp-core-sqlserver/README.md#alias-data-types)を参照してください。

## SQL Serverのルーチン権限 {#sql-server-routine-permissions}

SQL Server 2005以降のT-SQLプロシージャとスカラー/インライン/複数文の関数の権限を、
重複させずObjectPrivilegeからRoutinePrivilegeへ移します。旧コレクションから読んでいた
利用側を変更し、メタデータ/フィンガープリントを再取得してください。オブジェクト/列権限の
生成範囲は変わりません。新しいルーチンGRANT/REVOKEファクトリとSqlServerPermissionsの
オーバーロードは、状態・付与者・再付与オプションの規則を共通化し、実行前にネイティブの
種別を確認します。CLRやほかのルーチン種別は、従来のオブジェクト権限の読取経路を維持します。
異なるspecificNameは非対応で、SQL ServerのルーチンACLはスキーマ/オブジェクトの
同一性を使います。共有XML/YAML形式と版解決は変わりません。
[対応範囲・権限・再適用](../sqlapp-core-sqlserver/README.md#routine-permissions)を参照してください。

## SQL Serverのオブジェクト・列権限 {#sql-server-object-and-column-permissions}

SQL Server 2005以降にSqlServerPermissionsとObjectPrivilege/ColumnPrivilegeの
GRANT/REVOKEファクトリを追加します。適用はGrant/Deny/Revokeの状態、再付与の可否、
記録された付与者に従い、明示的な取消しは権限を削除します。権限クラスとminor IDで
オブジェクト/列の行を正しく分離し、絞り込みを修正し、取得できない列権限の日時は読みません。
specificsにOBJECT_TYPEを追加するため、再読取後のメタデータやフィンガープリントは
変わる場合があります。非対応の種別/権限名、非表示の付与者、hierarchy=false、未知の
オプションは無視せずエラーにします。共有XML/YAML形式、SQL Server 2000、版解決は
変わりません。付与者の権限を先に整え、オブジェクト権限の後に列例外を再適用してください。
一連の処理の原子性が必要なら呼び出し側のトランザクションを使います。
[対応範囲と権限](../sqlapp-core-sqlserver/README.md#table-view-and-column-permissions)を参照してください。

## SQL Serverのロール所属 {#sql-server-role-memberships}

SQL Server 2012以降にRoleMemberのGRANT/REVOKEファクトリを登録し、
SqlServerRoles.addMember/removeMemberを追加します。1回の呼び出しでDBロールへの
直接の所属を1件変更し、呼び出し側のトランザクションを維持します。明示したカタログ名は
現在のDBと一致する必要があります。ユーザーとロールは事前に存在する必要があります。
ADMIN OPTION、既定ロールのフラグ、未知の所属specifics、publicへの明示的な所属は、
無視せずエラーにします。固定ロールへの所属はネイティブの認可規則に従います。
SQL Server 2000～2008/R2は所属のメタデータ読取のみを維持し、共有XML/YAML形式、
メタデータの形、Dialectの版解決は変わりません。[対応範囲と権限](../sqlapp-core-sqlserver/README.md#database-role-membership)を参照してください。

## SQL ServerのDBロール作成・削除 {#sql-server-database-role-lifecycle}

SQL Server 2005以降の通常のユーザー定義DBロールに、CREATE/DROPファクトリと
SqlServerRolesを追加します。SQL Server 2000とDialectの版解決は変わりません。
2005以降のロールリーダーではspecificsにis_fixed_roleも保持するため、Schema XML/YAMLの
形式変更はなくても、再読取後のメタデータとフィンガープリントは変わる場合があります。
既存の所有者・種別のメタデータ名を保ち、実行時のプリンシパルIDは再作成に使いません。
アプリケーションロールはメタデータ読取のみを保ち、通常ロールとして生成しません。
固定ロールとpublicは保護対象です。ロール所属と権限付与は別に扱います。
実行APIはカタログの同一性を確認し、呼び出し側のトランザクションを維持します。
直接生成したSQLも意図したDBで実行してください。[対応範囲と所有者](../sqlapp-core-sqlserver/README.md#database-role-creation-and-deletion)を参照してください。

## MySQL一般表領域とバージョン境界 {#mysql-general-tablespaces-and-version-boundaries}

MySQL 5.7.6～5.7.xの解決先はMySql576、8.0.13～8.0.15はMySql8013、
8.0.23～8.3.xはMySql8023になります。数値型TINYINT(1)版と次バージョンの連鎖にも
同じ境界を追加します。MySql800、MySql8016、MySql840は、新しい最も近い互換クラスを
継承します。クラスの厳密比較と次バージョンの比較を確認してください。パッチ番号なしの
オフライン5.7は、対応機能を限定した従来の解決先を維持します。

MySQLカタログ全体の読み取りに一般表領域が加わり、InnoDBカタログに対するPROCESS権限が
必要になります。オブジェクト単位のCREATE/DROPとMySqlTableSpacesを追加しますが、共有の
Schema XML/YAML形式は変わりません。表領域の再作成は空のオブジェクトを作り、移行先の
データファイルパスの明示とInnoDBページサイズの一致が必要です。今回の拡張ではテーブルの
配置は復元しません。[対応範囲と権限](../sqlapp-core-mysql/README.md#general-innodb-tablespaces)を参照してください。

## MySQL公開機能と8.0.3の境界 {#mysql-publication-and-the-803-boundary}

MySQL 8.0.3～8.0.12の解決先が、MySql801とMySql8013の間に追加したMySql803へ変わります。
数値型TINYINT(1)版と次バージョンの連鎖も同じ境界です。Dialectのクラスを厳密に比較している
呼び出し側を確認してください。8.0.0～8.0.2とパッチ番号なしのオフライン8.0は従来の分岐を保ち、
後続版は新しい分岐を継承します。TABLE_REPLACEにはMySQL 8.0.3以降と、JdbcConnectionへの
unwrapによるConnector/Jのネイティブなトランザクション状態の確認が必要です。FK・トリガー・
CHECK制約のない既存の永続・非パーティションInnoDB表に、明示的なメタデータ/DDL権限を使って
対応します。公開は復旧用の証拠を残す表単位の処理であり、ジョブ全体のトランザクションではありません。
共有API、Schema XML、YAML形式は変わりません。[対応範囲と復旧の制限](../sqlapp-core-mysql/README.md#verified-table-replacement)を参照してください。

## Duration の近似換算の統一 {#consistent-duration-approximation}

`DurationConverter` は、暦の期間の年と月をまとめてから近似換算し、Interval文字列や
`IntervalValue` の入力と同じ結果を返すようになりました。たとえば、`Period.ofMonths(12)` は
従来の360日から365.25日に変わり、`Period.of(1, -12, 0)` は5.25日からゼロに変わります。
負の月数や、対応する他の暦の期間にも同じ正規化を適用します。
正規化されていない期間から算出した期待値や保存済みの経過時間を確認してください。
公開メソッドのシグネチャとSchema XMLは変わりません。この固定の近似では12か月の境界をまたぐと加算性が成り立たず、
実際の暦に基づく経過時間も計算しません。[Durationの近似換算](data/converters.md#duration-approximation)を参照してください。

## パーティション初期化とサブパーティション検証 {#partition-initialization-and-subpartition-validation}

PostgreSQLの空テーブル初期化では、元の表を削除する前に、外向きの外部キー、所有者、
付与オプションを含むテーブル・列の権限を復元します。メンテナンスロールの既定権限は、
再作成する表と新しいパーティションツリーから除去します。所有者以外が付与元となる権限は、
権限チェーンを失わないよう `INITIALIZATION_BLOCKED` として初期化を止めます。
先にテーブル所有者から再付与してください。

サブパーティション検証では、先頭要素だけの比較で受け入れていた複数列キーや式を拒否します。
PostgreSQLではHASH境界の欠落やmodulusの混在も拒否し、引用された列名の大小文字を区別します。
大小文字を無視した表記も、一意に解決できる場合は引き続き受け入れます。
既存のPostgreSQL用Schemaフィクスチャには、葉の実際のHASH境界を保持してください。
これらの不一致は `KEY_MISMATCH` を報告します。ポリシーYAMLとSchema XMLの形式は変わりません。
`SubpartitionPolicy.resolveColumn` は、初期化と検証で使う同じ一意な列解決のための追加APIです。

初期化後の再接続検証では、空の作成リストを成功とみなす代わりに、キー、サブパーティション構成、
初期期間を確認します。接続障害後に成功と報告された過去の初期化実行は、状態を再確認してください。

## MySQLユーザーの作成・削除 {#mysql-user-provisioning}

MySQL 5.6.4以降でUserオブジェクトのCREATE/DROPを生成するようになりました。
ホストを明示したアカウント名と実行時の認証情報を指定してください。メタデータと既定の
XMLにはパスワードを含めません。MySqlUsersは接続のSQLモードを読み取り、サーバー既定の
認証プラグインを使います。生成SQLには平文の認証情報が含まれ、アカウントDDLは暗黙に
コミットされます。バックスラッシュを含むパスワードをオフラインでSQLへ変換するときは、
実行先のSQLモードを指定する必要があります。APIの追加であり、Schema/XML形式の変更や
派生製品での自動有効化はありません。[対応範囲、権限、使用例](../sqlapp-core-mysql/README.md#user-creation-and-deletion)を参照してください。

## MariaDBパッケージ対応と10.3.5の境界 {#mariadb-package-support-and-the-1035-boundary}

MariaDB 10.3.5～10.4はMariadb10_30から新しいMariadb10_35へ解決先が変わり、後続版は
パッケージ対応を継承します。10.3.0～10.3.4と、パッチ番号なしのオフライン10.3は
Mariadb10_30を維持します。数値型のTINYINT(1)派生系統も同じ境界です。
MySqlStoredObjectContextに、CREATEと同じコンテキスト復元を使うexecuteを追加しました。
Package／PackageBodyは完全なCREATE定義と作成時のSQLモード・照合順序を保持し、
コンテキスト付きの作成・置換にはMariadbPackagesを使います。11.4より前はOracleモードが
必須で、11.4以降はSQL/PSMも使えます。仕様を置換すると本体が削除されるため、
同じSchemaに対象の本体も含めてください。10.3.5以降はPACKAGE／PACKAGE BODYの
権限を拒否せずに読み取り・生成します。共有SchemaモデルとXML形式は変わりません。
ネイティブDDLはジョブ全体のトランザクションにはなりません。
[対応範囲、必要権限、制限](../sqlapp-core-mariadb/README.md#packages-and-package-bodies)を参照してください。

## 明示的な索引再構築方式 {#explicit-index-rebuild-strategy}

IndexPolicyにstrategyレコード成分とStrategy列挙型を追加しました。既存コンストラクターと
YAMLはFRAGMENTATIONの動作を保ちますが、レコードの分解パターンには成分の追加が必要です。
REBUILDは対象表の明示を必須とし、測定専用の設定との併用を拒否します。
IndexMeasurement.IndexKindに表全体の処理を表すTABLEを追加したため、網羅的なenumの
switchは対応が必要です。共有IndexMaintenanceSupportに既定のポリシー検証と実行フックを
追加し、既存実装の動作を維持しました。索引計画JSONにstrategyを追加し、TABLE項目は
索引名と測定指標をnullにします。MariaDB 10.5以降は明示的なInnoDB表の再構築に対応します。
[索引メンテナンスガイド](gradle-plugin/index-maintenance.md#mariadb)を参照してください。
Schema XMLと既存のYAML設定は変わりません。

## MariaDBのテーブル公開と10.6.1の境界 {#mariadb-table-publication-and-the-1061-boundary}

MariaDB 10.6.1以降は、原子的なテーブル公開に対応する新しいMariadb10_61系統へ解決します。
10.6.0と、パッチ番号なしのオフライン10.6はMariadb10_50を維持します。
オフラインでTABLE_REPLACEを有効にするにはパッチ番号を指定してください。
数値型のTINYINT(1)派生系統と後続版も同じ境界を使い、ほかの機能は引き続き継承します。

検証付きJDBC_DIRECT TABLE_REPLACEが、外部キー・トリガーのない、同一スキーマ内の
既存の永続・非パーティションInnoDB表に対応しました。表単位の公開であり、ジョブ全体の
トランザクションではありません。公開用DDL権限に加え、直接付与されたSELECT／TRIGGERによる
メタデータの可視性とPROCESSが必要です。楽観的な識別・構造検査では協調しない変更を排除できないため、
後処理まで書き込みとDDLを外部で調整してください。不確定・部分失敗の後は、保持されたステージと
公開ジャーナルを確認してから改めてレビューし、再実行します。
共有API、Schema XML、YAML形式は変わりません。
[対応範囲と制限](../sqlapp-core-mariadb/README.md#verified-table-replacement)を参照してください。

## TIMESTAMP、DATETIME、SMALLDATETIMEの値はLocalDateTime {#timestamp-datetime-and-smalldatetime-values-are-localdatetime}

`DataType.TIMESTAMP`、`DataType.DATETIME`、`DataType.SMALLDATETIME` のJavaクラスを
`java.sql.Timestamp` または `java.util.Date` から `java.time.LocalDateTime` に変更しました。
行の値、変換後のパラメーター、Parquetの `TIMESTAMP` の値、型ハンドラーで読む値も変わるため、
`java.sql.Timestamp` や `java.util.Date` へのキャストを置き換えてください。タイムゾーンのない
日時は夏時間で存在しない時刻でもずれなくなり、`DATETIME` でミリ秒より下の桁が落ちなくなりました。

Db2、Dr.Sum、HiRDB、Informix、Phoenix、SAP ASE、SAP HANA、Verticaでは、引き続き
`useSqlTimestamp()` によりドライバーと `java.sql.Timestamp` で受け渡しますが、行の値は
`LocalDateTime` を保持します。MySQLとMariaDBの `DATETIME` パラメーターは、JVMやセッションの
タイムゾーンで壁時計時刻がずれないよう引き続き文字列で送ります。`DataType.TIMESTAMPVERSION` は
`java.sql.Timestamp` から `java.time.Instant` に変更し、ドライバーとは `java.sql.Timestamp` で
受け渡します。`DataType.valueOf(java.sql.Timestamp.class)` と
`DataType.valueOf(java.util.Date.class)` は引き続き `DataType.TIMESTAMP` と
`DataType.DATETIME` に対応付けます。

## DATEの値はLocalDate {#date-values-are-localdate}

`DataType.DATE` のJavaクラスを `java.sql.Date` から `java.time.LocalDate` に変更しました。
行の値、変換後のパラメーター、Parquetの `DATE` の値、型ハンドラーで読む値も変わるため、
`java.sql.Date` へのキャストを置き換えてください。`DATE` の値と `DataType.DATE` の既定値は、
JVMのタイムゾーンに依存しなくなりました。

Db2、Dr.Sum、HiRDB、Informix、SAP ASE、SAP HANA、Verticaでは、引き続き
`DateType.useSqlDate()` によりドライバーと `java.sql.Date` で受け渡しますが、行の値は
`LocalDate` を保持します。`DataType.valueOf(java.sql.Date.class)` は引き続き
`DataType.DATE` に対応付けます。

## TIMEの値はLocalTime {#time-values-are-localtime}

`DataType.TIME` のJavaクラスを `java.sql.Time` から `java.time.LocalTime` に変更しました。
行の値、変換後のパラメーター、型ハンドラーで読む値も変わるため、`java.sql.Time` へのキャストを
置き換えてください。`TIME` の値を読み書きしても小数秒は失われません。列の桁数を超える値は
データベースに渡り、データベース自身の規則で丸めまたは切り捨てが行われます。

Db2、Dr.Sum、HiRDB、Informix、MDB、SAP ASE、SAP HANA、Verticaでは、引き続きドライバーと
`java.sql.Time` で受け渡すため、ミリ秒より下の桁は失われます。これらのDialectでは `sqlapp-jdbc` の
ファイル取り込みもミリ秒より下の `TIME` 値を切り捨てずにエラーにします。MySQLとMariaDBの
`TIME` のうち00:00:00から23:59:59.999999の範囲外の値は、`LocalTime` で保持できないため、
読み取り時にエラーになります。SQL Serverの `TIME` パラメーターは文字列で送ります。
そうしないとドライバーが `DATETIME` として丸めるためです。

Parquetの入出力で `TIME` の小数秒を保持するようになりました。`DataType.valueOf(Class)` は
`OffsetTime`、`OffsetDateTime`、`ZonedDateTime` を `VARCHAR` ではなくタイムゾーン付きの型に
対応付けます。`TIME`、`TIMESTAMP`、`DATETIME`、`SMALLDATETIME` の既定値は、
JVMのタイムゾーンに依存しなくなりました。


## MariaDBのユーザー識別と作成 {#mariadb-user-identities-and-provisioning}

MariaDB 10.0以降のユーザー読み取りは、引用したユーザー名＋ホストを名前として保持し、
同名・別ホストのアカウントと匿名アカウントを区別するようになりました。
10.0.5以降はクエリからロールを除外し、`mysql.user` のUser・Hostに加えis_roleへの
SELECT権限が必要です。それより前のクエリはis_roleを参照しません。
既存のメタデータ名、エクスポート、フィンガープリントが変わる場合があります。
旧形式の名前を変換するには、保持されたhostとMySqlAccount.nameで組み合わせ、ホストを推測しないでください。

10.0以降でUser用のネイティブCREATE／DROPファクトリを登録します。
CREATEは実行時に指定した空でない平文のUser.passwordを必要とし、mysql_native_passwordを選択します。
生成SQLにはネイティブ認証用ハッシュが含まれるため、資格情報として保護してください。
平文による検証が必要なサーバーでは、この形式を拒否する場合があります。
メタデータと既定のXMLには再利用できる資格情報がないため、XMLの読み込み後にパスワードを再指定します。
共有モデルとXML形式は変わりません。

CREATEは未対応のアカウント設定を黙って捨てず、拒否します。
パスワードアカウントの作成に対応するもので、認証プラグイン、TLS・リソース・パスワードのポリシー、
ロック・有効期限の状態は復元しません。DROPは完全なアカウント識別だけを必要とし、
既存セッションを終了しません。所属・権限は別途復元してください。
[ユーザーの対応範囲と必要権限](../sqlapp-core-mariadb/README.md#user-creation-and-deletion)を参照してください。

## MariaDBのロール作成・削除 {#mariadb-role-creation-and-deletion}

MariaDB 10.0.5以降で、Role用のネイティブCREATE／DROPファクトリを登録するようになりました。
それより前のバージョンは未対応のままです。既存のレジストリからRoleごとにSQLを生成します。
ロール名はユーザー／ホストのアカウントではなく、ホストを持たない識別子です。
共有モデルとSchema XML形式は変わりません。CREATEではRole.grantable=trueを拒否し、
委譲権限は各RoleMemberのadminフラグで表します。

CREATEはWITH ADMIN CURRENT_USERを明示し、作成者への所属を追加します。
所属・権限の復元前にロールを作成してください。正確に復元するには、必要な付与を適用した後で、
元のスナップショットにない作成者の所属を明示的にREVOKEする必要もあります。
DROPは権限・所属を削除しますが、保存された既定ロール名と既存セッションの状態は変えません。
CREATE／DROPには対応するDB管理権限が必要で、メタデータのSELECT権限だけでは実行できません。
[ロールの作成・削除の対応範囲](../sqlapp-core-mariadb/README.md#role-creation-and-deletion)を参照してください。

## MariaDBのテーブル・列権限メタデータ {#mariadb-table-and-column-privilege-metadata}

MariaDB 10.0以降のObjectPrivilege／ColumnPrivilegeリーダーは、情報スキーマのビューに代えて
`mysql.tables_priv` と `mysql.columns_priv` から直接の付与を読み取ります。
前者のHost・User・Db・Table_name・Table_privへのSELECT権限が必要です。
列の読み取りには後者のHost・User・Db・Table_name・Column_name・Column_privも必要です。
10.0.5以降では、両リーダーに `mysql.user` のHost・User・is_roleも必要です。
Catalog全体の読み取りを含め、権限不足は明示的に失敗させます。

ユーザーの付与先名は引用したユーザー名＋ホストとなり、ホストを持たないロールは
`specifics` の `GRANTEE_KIND=ROLE` によりXML往復でも保持します。
エクスポートとそのフィンガープリントが変わる場合があります。共有モデル、XML形式、
MySQLのSQL動作は変わりません。再生前にユーザー、ロール、対象オブジェクトが必要です。

列の付与オプションは、DBが表全体で保持するGrantビットを反映します。
解除には権限を `GRANT OPTION` としたObjectPrivilegeを使用します。
列だけをREVOKEしても委譲権限は解除されません。フラグなしのGRANTでも既存のオプションは縮小しません。
[対応範囲、必要権限、再生](../sqlapp-core-mariadb/README.md#table-view-and-column-privileges)を参照してください。

## MariaDBのロール所属と既定ロール {#mariadb-role-memberships-and-default-roles}

MariaDB 10.0.5以降のCatalog全体の読み取りに、直接のロール所属を追加しました。
追加のSELECT権限として、`mysql.roles_mapping` のHost・User・Role・Admin_optionと、
`mysql.user` のHost・User・is_roleが必要です。10.1.1以降ではdefault_roleも必要です。
権限不足では読み取りを明示的に失敗させます。エクスポートにRoleMemberが追加される場合があり、
ホストを持たないロールの付与先は `specifics` の `GRANTEE_KIND=ROLE` で保持します。
共通モデルとXML形式は変わりません。再生先のユーザーとロールは事前に作成してください。

10.1.0とパッチ番号未指定の10.1は、10.0.0ではなく10.0.5のロール機能を持つDialectに解決します。
10.1.1以降は既定ロール対応の新しいDialectに解決します。オフラインの10.1解決で既定ロールSQLを
有効にするにはパッチ番号を指定してください。数値TINYINT(1)の派生設定も同じ境界を使います。

通常の所属のGRANT／REVOKEは保存された既定ロールを変更しません。
付与先ごとの完全なメタデータ復元には `createRestoreSql`、個別変更にはadmin／既定ロールの
明示操作を使ってください。MariaDBは所属を剥奪しても保存された既定値を残します。
現在の所属がない休眠状態の既定値はRoleMemberメタデータの対象外です。
[対応範囲・権限・復元方法](../sqlapp-core-mariadb/README.md#role-memberships)を参照してください。

## MariaDBのルーチン権限メタデータ {#mariadb-routine-privilege-metadata}

MariaDB 10.0以降のCatalog全体の読み取りに、FUNCTION／PROCEDUREの権限を追加しました。
既存のメタデータ権限に加えて、`mysql.procs_priv` のHost・User・Db・Routine_name・
Routine_type・Proc_privと、10.0.5以降では `mysql.user` のHost・User・is_roleへの
SELECT権限が必要です。専用のルーチン権限リーダーはこの列だけを必要とし、資格情報の列は不要です。
権限不足では読み取りを明示的に失敗させます。エクスポートにルーチン権限が追加される場合があり、
PACKAGE／PACKAGE BODYの付与はまだ再生できないため明示エラーにします。
ロールへの付与は `specifics` の `GRANTEE_KIND=ROLE` によりXML往復でも保持します。
[MariaDBのルーチン権限の対応範囲](../sqlapp-core-mariadb/README.md#routine-privileges)を参照してください。

## スキーマ差分での DB 側パーティション構成の維持 {#preserving-db-side-partitioning-in-schema-diff}

DB 側の表がパーティション化されており（`original.getPartitioning() != null`）、
定義側でパーティション構成が省略されている場合（`target.getPartitioning() == null`）、
`DefaultSchemaEqualsHandler` は既定で `REMOVE PARTITIONING` の出力（MySQL / MariaDB）や
`IllegalArgumentException` の送出（PostgreSQL、SQL Server）を行わず、DB 側のパーティション構成を差分なしとして維持するようになりました。

- 維持対象には `Table.getPartitioning()`、テーブルのファイルグループの違い、テーブルの `specifics` にある
  `postgres.partitionBy`、整合する `Index.getPartitioning()`、インデックスと PK/UNIQUE 制約の
  `FILE_GROUP_NAME`、および SQL Server で参照されている `PartitionScheme` / `PartitionFunction` が含まれます。
  維持は SQL コメントではなくログで報告します。
- SQL Server では、維持されたパーティション表に後から追加・変更したインデックスは、定義側のファイルグループではなく
  DB 側のパーティションスキーム上に配置します。
- 定義側に別のパーティション構成が明示されている場合（`target.getPartitioning() != null`）は、従来の動作のままです。
- 定義側で省略したパーティション構成を明示的に解除したい場合は、
  `new DefaultSchemaEqualsHandler().setRemovePartitioning(true)` を指定してください。
  SQL Server のカタログ差分では、`DROP PARTITION SCHEME` が `DROP PARTITION FUNCTION` より先
  （かつテーブル・インデックス変更の後）に出力されるようになりました。

## Entity生成のJSON設定 {#entity-generation-json-options}

Entity生成の列上書きに `json` と `ignoreUnknownProperties` を追加しました。
`json: true` では型付きMap/List/BeanプロパティにJSONアノテーションを出力します。
既定値は生のJSONテキストを持つStringのままです。[JSON生成](gradle-plugin/java-entities.md#json-values)
を参照してください。

`EntityGenerationOptions.ColumnOverride` にnull許容のrecordコンポーネントを2つ、
`EntityGenerationResult.Property` に解決済みのbooleanコンポーネントを2つ追加しました。
従来の4引数・7引数コンストラクターは引き続き利用できます。再コンパイル時にはrecord
パターンに新しいコンポーネントを加えるか、アクセサーを使ってください。
既存のスカラー生成とソースマニフェスト形式は変わりません。

## PostgreSQL 派生製品のルーチン reader 拡張 {#postgresql-derived-routine-reader-extensions}

ルーチンメタデータは引数や戻り値の型ごとに SELECT を実行しなくなりました。
PostgreSQL 派生製品の関数・関数ファミリー・ルーチン権限の reader は、一回の読み取り内で遅延取得した型カタログのスナップショットを共有します。
スキーマをまたぐ型も含め、呼び出し後に破棄します。追加設定は不要です。
公開されている PostgresUtils の型一括検索も一回のクエリで取得し、要求順序・重複・引数状態の独立性を保持します。

独自のメタデータ reader サブクラスは、次の protected フックで呼び出し単位の `PostgresTypeLookup` を受け取り、スーパークラスへ渡すよう更新してください。

- `createFunction(ExResultSet, PostgresTypeLookup)` と
  `setArguments(ExResultSet, Function, PostgresTypeLookup)`。
- `setReturningRecordType(ExResultSet, Function, PostgresTypeLookup)`。
- `createFunctionFamily(ExResultSet, PostgresTypeLookup)` と
  `createPrivilege(ExResultSet, PostgresTypeLookup)`。従来の Connection を受け取るシグネチャを置き換えます。

組み込みの openGauss と EDB Oracle のオーバーライドは同時に更新しています。EDB SPL の定義は引き続き型クエリを必要としません。
このリファクタリングに伴う Schema XML や Gradle 設定形式の変更はありません。

openGauss B では、引用されたネイティブ型名の大文字小文字・エスケープ・内部空白を、正規化と型照合の過程で保持するようになりました。
過去のエクスポートで大文字化された型名は、コピー元から再エクスポートしてください。破損した XML だけでは元の表記を復元できません。
共有の Schema XML 正規化も、所有する Dialect が設定される前のバッククォート付き型名を、外側の配列を含めて保持します。

openGauss B の複合型は、enum・domain・配列の属性で dolphin が実行計画に失敗するサーバー生成の完全な定義ではなく、照合を含む構造化属性として読み取ります。
再作成には完全なメタデータ読み取り（`getAllFull`）と SQL ファクトリーを使用し、これらの複合型の `Type.definition` が設定されていることを前提にしないでください。
XML の形式は変わりませんが、新しいエクスポートには従来欠けていた属性の照合情報が含まれる場合があります。
検証したバージョンと範囲は[Docker 検証記録](development/roadmap-history.md#docker-follow-up)を参照してください。

PostgreSQL の型 `"char"` は `CHAR` として読み取られなくなりました。
この型の列・ドメイン・属性・引数・戻り値は、引用符を含む型名 `"char"` を持つ `OTHER` になります。
そのため `f("char")` と `f(character)` のようなオーバーロードは 2 つの別のルーチンとなり、DDL は宣言どおりの型を再作成します。
この型を使うスキーマは再エクスポートしてください。古い XML ファイルには `CHAR` と記録されています。
別のデータベースへの変換ではこの型は置き換えられません。先に列を `CHAR(1)` に変更してください。

長さを指定しない PostgreSQL の `bpchar` は `CHAR(1)` として読み取られなくなりました。
`VARCHAR` に対する `TEXT` と同様に、型名 `BPCHAR`、長さ 1073741824 の `CHAR` になり、DDL は `BPCHAR` を出力します。
列・ドメイン・属性・配列と、手書きの型名 `bpchar` が対象です。`bpchar(n)` は従来どおり `CHAR(n)` です。
該当するスキーマは再エクスポートしてください。古い XML ファイルには長さ 1 と記録されており、そこから作成したテーブルはそれより長い値を拒否します。

## 名前付き型参照と SQL コメント実行 {#named-type-references-and-sql-comment-execution}

- **`SqlType.COMMENT` 操作を JDBC へ送信しないように変更しました。**
  `ConnectionSqlExecutor` と `DataSourceSqlExecutor` は、`SqlType.COMMENT` 操作（DDL ファクトリーが出力する `-- WARNING:` コメントなど）を `Statement.execute(...)` に渡さず、ログ出力してスキップします。
- **PostgreSQL と Db2 LUW のメタデータリーダーが確定した名前付き型を束縛するようになりました。**
  カタログメタデータで対象種別が確定できる場合、テーブル列および複合型／ROW 型属性に構造化された `TypeStructure.Kind.TYPE` または `Domain`（`DomainReferenceSemantics.TYPE_NAME`）参照を設定します。PostgreSQL 10+ では完全に構造化できた複合型（属性の明示 `COLLATE` を含む）の `Type.definition` をクリアし、構造化属性から DDL を再生成してリネームに追従します。Oracle 23ai は引き続き `DomainReferenceSemantics.ASSOCIATION` で物理型とサイズを保持します。
- **バッチ DDL 順序制御と厳格な前提検証を追加しました。**
  `GenerateSimpleSqlCommand`、`GenerateDiffSqlCommand`、`SynchronizeSchemaCommand` は複数オブジェクトの DDL 選択を `DdlGenerationScope` 付きで `SqlFactoryRegistry.createDdlSql(...)` / `createDdlDiffSql(...)` 経由に統一しました。未解決の前提を `-- WARNING:` コメントではなくエラーにしたい場合は、`Options.setRequireResolvedNamedTypeReferences(true)`（外部型は `Options.getExternalNamedTypePrerequisites()` で宣言）を有効にしてください。

## 横断的な設定機構と不変デフォルト {#cross-cutting-configuration-and-immutable-defaults}

可変な静的既定値を、不変の `Converters.standard()` とプロセス全体の `dev.sqlapp.config.SqlappConfig` に置き換えました。

| 削除した API | 移行先 |
|---|---|
| `Converters.getDefault()` | 組み込み・内部変換は `Converters.standard()`、設定されたユーザーデータ変換は `SqlappConfig.getDefault().getConverters()` |
| `DefaultSqlExecutor`（`getInstance()` / `setInstance(...)`） | `SqlappConfig.builder().sqlExecutor(...)` / `SqlappConfig.getDefault().getSqlExecutor()`、またはコマンド単位の `setSqlExecutor(...)` |
| `CommandDefaultUtils` | `SqlappConfig.builder()` の接続・コミット・ロールバックハンドラ、または `AbstractDataSourceCommand` のコマンド単位 setter |
| `DataSourceConnectionUtils.set*Handler(...)` | `SqlappConfig.builder()` の接続・解放・例外ハンドラ |
| `HtmlUtils.setLocale(Locale)` | `GenerateHtmlDocsCommand.setLocale(Locale)`、Gradle の `generateHtmlDocs.locale`、または `SqlappConfig.builder().locale(...)` |
| `GenerateHtmlDocsCommand.virtualForeignKeyLabel` / `GenerateHtmlDocsTask.virtualForeignKeyLabel` | 削除（生成される HTML や ER 図に影響しない未使用プロパティでした） |
| `GenerateHtmlDocsCommand.getMessage(...)` / `getResourceBundle(Locale)` | `HtmlUtils.getMessage(...)` を使用 |
| `MvelUtils.setDefaultEncoding(String)` | `MvelUtils.readFileAsText(path, encoding)` または `MvelUtils.getReader(path, encoding)` にエンコーディングを明示指定 |

`SqlappConfig.locale` の現在の適用対象は HTML ドキュメント生成です。`GenerateDataConfigCommand`、`ConvertGeneratorConfigCommand`、`GenerateNormalizationPlanCommand` は、直接設定しない限り引き続き `Locale.getDefault()` を使用します。

`SqlappConfig` を変更していない場合でも、以下の2つの動作変更があります。

- **コマンドのハンドラに `null` を渡すと `SqlappConfig` の既定値に戻るようになりました。** 以前は `AbstractDataSourceCommand` で `setCommitHandler(null)`、`setLastCommitHandler(null)`、`setRollbackHandler(null)`、`setReleaseConnectionHandler(null)`、`setReleaseConnectionAndCloseDataSourceHandler(null)` を呼ぶと何もしない動作になりましたが、現在は `SqlappConfig` の既定ハンドラ（例: `Connection::commit`）へフォールバックします。無効にしたい場合は `conn -> {}` のような明示的な no-op ラムダを渡してください。
- **`Dialect.getValueForDisplay` の表示形式の変更。** ネイティブ型名を持たない ClickHouse 列は、真偽値が `1` ではなく `true`、日時が末尾 `.0` 付き、`Timestamp` を渡した `DATE` 列は時刻も含めて表示され、`TIME` の値は `1970-01-01 10:15:30` ではなく `10:15:30` と表示されるようになりました。また `standard` 方言では、`UUID` 列へ UUID ではない `byte[]`（16バイトのバイナリでも ASCII の UUID 文字列でもない値）を渡した場合、Base64 フォールバック文字列ではなく例外を送出します。

## Schema XMLへのテーブル論理名の保存 {#logical-names-of-tables-in-schema-xml}

Schema XMLは、テーブルやビューなどのスキーマオブジェクトの論理名を`displayName`として保存するようになりました。
以前のバージョンでは列などの子オブジェクトだけに書き込み、テーブルの論理名は失われていました。
この属性は論理名が設定されている場合だけ出力します。Schema比較では、これまでどおり無視します。

## Schema比較でのenumラベル順序 {#enum-label-order-in-schema-comparisons}

ColumnとDomainの等価比較およびSchema差分は、enumラベルとSETの値の宣言順序を比較するようになりました。
同じラベル集合の並べ替えも`values`の変更として報告し、ALTER SQLの生成や、方言が変更に対応していない場合の
非対応エラーにつながることがあります。モデルに渡すSetを構築する際は宣言順序を保ち、新たに報告される差分を確認してください。
公開APIのシグネチャ、ラベル文字列の保存方法、Schema XMLの構文は変更しません。

## テキストの Map 反復処理から Jackson 型の公開を廃止 {#text-map-iteration-without-jackson-in-the-public-api}

`dev.sqlapp.iterable.TextMapIterable`、Jackson の `ObjectReader` を受け取る4種類の
コンストラクター、`getObjectReader()` を公開 API から削除しました。
代わりに `DataFormat.CSV.createMapIterable(source)`（または `TSV`、`SSV`、`JSONL`、`YAML`）
へ `File`、`Path`、`InputStream`、`Reader` を渡してください。使用例：

```java
var rows = DataFormat.CSV.createMapIterable(path);
```

Jackson を使用する Iterator は内部実装になりました。読み取り動作は変わらず、
内部では引き続き Jackson を使用します。独自の `ObjectReader` を渡すことはできません。
最後まで読み取る前に終了する場合は、返された `AutoCloseable` Iterator を閉じてください。

## 読み取り専用の ROWVERSION Entity プロパティ {#read-only-rowversion-entity-properties}

sqlapp-jdbc では、Schema の DataType.ROWVERSION 列は手書き Entity へのマッピングも含めて
書込不可になりました。計算列と同様に insert、update、merge、ツリー書込と FileExport の
CSV 出力から除外されます。エクスポート列に明示的に指定した場合は拒否されます。
これらの値を指定または出力していたアプリケーションにとって非互換の動作変更です。
SELECT でのプロパティの読み取りは維持されます。ROWVERSION に DbGenerated を付けないで
ください。insert/update では値を再取得しないため、現在値は再度 select して読み取ります。
identity の生成キーの書き戻しは引き続き利用できます。ROWVERSION による楽観ロックの
追加や公開 API の署名変更はありません。

ファイル取込でも、プロパティへのマップの有無にかかわらず ROWVERSION は読み取り専用です。
CSV/JSONL 入力から省いてください。NOT NULL の ROWVERSION にも入力値は不要で、
欠落列の報告や既定値だけの insert からも除外されます。含めると READ_ONLY_COLUMN に
なるため、そのフィールドを削除するか、明示的に無視してください。BulkInput の自動列選択でも
除外され、明示指定は拒否されます。FileExport の CSV に必要なキーと値が含まれていれば、
そのまま再取込できます。identity の扱いには引き続き既存のオプションが必要です。

## rename の設定とテーブルの rename の宣言 {#rename-settings-and-declared-table-renames}

rename の設定はテーブルも対象になり、名前が変わりました。古い名前は使えません。

| 旧 | 新 |
|---|---|
| `columnRenameDetection`（Gradle、設定ファイル、レポート） | `renameDetection` |
| `columnRenamesFile`（Gradle、設定ファイル） | `renamesFile` |
| `ColumnRenameDetection` | `RenameDetection` |
| `ColumnRenameDeclarationException` | `RenameDeclarationException` |
| `ColumnRenamesFile` | `RenamesFile`。`read` は `tables()` と `columns()` を持つ `RenameDeclarations` を返す |
| `EqualsHandler.validateColumnRenameSettings` | `validateRenameSettings` |

以前はエラーだった `tables:` を宣言ファイルに書けます。
[テーブルの rename](gradle-plugin/column-renames.md#table-renames)を参照してください。宣言が
なければ、生成する SQL は変わりません。`SchemaChangeKind` で分岐しているコードには、
`RENAME_TABLE` の分岐が必要です。

## デスクトップアプリケーションの名前とパッケージ {#desktop-application-name-and-packages}

Swing アプリケーションの名前が sqlapp Desktop になりました。Gradle タスク `desktopZip` は、
macOS と Linux のパッケージも作成する `desktopPortable` に置き換わりました。パッケージ内の
フォルダー、ランチャー、ファイルの名前は `sqlapp-desktop` になり、以前の
`sqlapp-swing` ではありません。ショートカットとスクリプトを更新してください。モジュール名、`installDist`、
`~/.sqlapp` の設定は変わりません。
[デスクトップガイド](../sqlapp-swing/README.md#packages-with-java-included)を参照してください。

アプリケーションは **Project** で開き、画面を **Migrations**、**Transfer**、**Reports**、
**Tools** にまとめるようになりました。メインクラスは `dev.sqlapp.swing.MigrationApplication` から
`dev.sqlapp.swing.DesktopApplication` に変わりました。独自の起動設定は更新してください。
Gradle の `run` とパッケージのランチャーは変更不要です。

## 適用対象がないときの setup と finalize の SQL {#setup-and-finalize-sql-without-pending-migrations}

`migration` と `replayMigrations` は、未適用の版付き migration も repeatable もない場合、
`setupSqlDirectory` と `finalizeSqlDirectory` を実行しなくなりました。
以前は毎回実行していました。この場合、`migrationPlan` は両方のステートメント数を 0 と報告します。
統計更新など毎回必要な SQL は、`migration` の外で実行してください。
適用対象がないのに setup または finalize のステートメントを含むレビュー済みの計画は、作り直してください。

## 再生の baseline {#replay-baseline}

`replayMigrations` に、組で指定する入力 `baselineSchemaFile` と `baselineVersion` を追加しました。
`baselineHistoryTableName` の既定値は本来の migration 履歴名、未設定なら
`changelog` で、baseline の履歴除外だけに使います。実行は引き続き専用の履歴と
タスクに明示した接続先を使います。baseline がある場合、空の
`includeSchemas` は現在スキーマの代わりに baseline のスキーマを選びます。
[baseline ガイド](gradle-plugin/migration-replay.md#starting-from-a-baseline)を参照してください。

エクスポートした baseline のカタログ名は使い捨て DB と異なっていても構いません。
両方の名前を警告に示し、接続先のカタログにオブジェクトを作成します。
製品の確認、スキーマ名の完全一致、変更前の空確認は引き続き必要です。
PostgreSQL のスキーマ・カタログ出力と MySQL/MariaDB の baseline は、
使い捨てコンテナで全 SQL の再生結果との差分ゼロをテストしています。

## 使い捨て DB のメタデータの安全性 {#disposable-database-metadata-safety}

再生とリハーサルは、メタデータ取得に方言のカタログ識別情報を使うようになり、
MySQL の既定の JDBC database term に対応しました。追加の
`SchemaReader.isSystemSchema` フックは通常のメタデータ探索を絞らずに、
使い捨て対象で PostgreSQL のシステム・一時名前空間を保護します。
履歴定義の主キー列は NOT NULL を明示し、サーバーが返す名前付き NOT NULL 制約を
保持することで PostgreSQL 18 の履歴正規化に対応しました。XML 形式と既存のプロパティ名は変わりません。

## 表メタデータのエクスポート選択 {#export-table-metadata-selection}

`exportSchemaXml` は表のメタデータと行の出力に `includeTables` と `excludeTables` を適用するように
なりました。以前のバージョンはこれらのタスク設定を黙って無視していました。
スキーマ・オブジェクトのフィルターと組み合わせて適用し、ビュー・マテリアライズドビュー・
シーケンスを選択・除外することはありません。既存設定でも、元の指定どおり表の出力数が減る場合があります。
レビュー済みの移行入力を置き換える前に出力内容を確認してください。プロパティ名と XML 形式の変更はありません。

## 再生 XML のルートとスキーマ識別 {#migration-replay-xml-root-and-schema-identity}

`replayMigrations` と `ReplayMigrationsCommand` の既定値は `target = 'schema'` になりました。
複数の出力スキーマには `target = 'catalog'` を明示し、[再生ガイド](gradle-plugin/migration-replay.md)に従って
target XML を絞り込んでください。オブジェクト全般の除外には `excludeObjects`、表だけの履歴除外には
`excludeTables` を使います。選択したスキーマが再生後に存在しない場合はエラーになります。
再生とリハーサルは、DB が報告するスキーマ名との大小だけの違いを変更前に拒否します。

## スキーマコレクションの差分 {#schema-collection-differences}

スキーマコレクションはリスト上の順序ではなく名前で照合します。レビュー済みの差分は再生成してください。
既存スキーマの順序だけでは DROP/CREATE を生成しなくなりますが、実際のスキーマ追加・削除と
同名スキーマ内の変更は引き続き差分になります。

## HiRDBの日付・時刻定数と生成キー {#hirdb-temporal-constants-and-generated-keys}

HiRDBの `DATE`、`TIME`、`TIMESTAMP` は、引用符付きの文字列定数として出力するようになりました。
同じ値をINSERT、等価比較、DEFAULT句で使えます。レビュー済みのSQLファイルは再生成してください。
0以外の小数秒を持つ `TIME` と、列の宣言精度（0、2、4、6）に収まらない `TIMESTAMP` は、
SQLを実行する前に `IllegalArgumentException` で失敗します。以前は一部の形式がサーバーに拒否され、
細かい時刻印は黙って切り捨てられて等価比較に失敗することがありました。適切な列を選ぶか、
SQL化の前に値を明示的に変換してください。出力処理は黙って丸めたり切り捨てたりしません。

HiRDBの `supportsGeneratedKeys()` はfalseを返すようになりました。データ生成の `generatedKeys=true` は、
Type4ドライバーの非対応メソッドを呼ぶ代わりに、挿入前に生成キー取得が非対応であることを報告します。
[テストデータ生成](data/test-data-generation.md)にある一意キーによる親検索の例を使ってください。

追加した `Dialect.getMaxFetchSize()` の既定値は `Integer.MAX_VALUE` で、HiRDBは4096を返します。
JDBCクエリー、生成、エクスポート、スナップショットの読み取りでは、設定値や検索結果の行数を変えずに
フェッチサイズのヒントを上限まで調整します。そのため、HiRDBでも既定の10000のままで動作します。
0と、ドライバー固有の負数のヒントは従来の動作を保ちます。スナップショットのフォールバック処理は、
自分で管理するトランザクションを対象の現在行カーソルを開く前に開始し、カーソルの無効化を防ぎます。
呼び出し側が管理するトランザクションのコミットや設定変更は、引き続き行いません。

HiRDBの `onlyCurrentSchema` は、未実装のJDBCスキーマ取得メソッドの代わりにサーバーへ問い合わせます。
コンバーターがnullに変換する日付・時刻の空文字は `NULL` として出力し、精度エラーには列名、元の値、
宣言精度を含めます。確認したバージョンはHiRDB 10-00／Type4 JDBC 10-00だけです。

## Schema XML の入力元 {#schema-xml-input-sources}

`SchemaUtils.readXml(String)` はスレッドのコンテキストクラスローダーを使い、
クラスパスのルートからだけ読み込みます。SchemaUtils のパッケージ、ファイル、URL
への探索は廃止しました。`SchemaUtils.readXml(Class<?>, String)` も指定クラスの
リソース探索だけを使います。見つからない場合は `FileNotFoundException` を送出します。
String 版の宣言例外は `FileNotFoundException` と `XMLStreamException` から
`IOException` に変わるため、例外処理を更新してください。ファイルには `readXml(Path)`
または `readXml(File)` を、URL には明示的に開いたストリームと `readXml(InputStream)` を
使います。XML テキストは `StringReader` に渡します。Schema XML 形式と方言の動作は変わりません。

## tree読取のJSONテキスト {#json-text-in-tree-reads}

JSON/JSONB列のtree/session読取では、Schema Rowへ渡す前にJDBCのテキスト変換を
使うよう修正しました。H2のJSONバイト列やドライバのラッパーは、Base64や
ラッパーのプロパティとしてシリアライズされず、JSON文書として保持されます。
誤った旧表現に依存していたコードは、JSONテキストを使うよう変更してください。
新しいDbJsonプロパティマッピングは明示的に有効にするもので、未指定のEntity変換は
変わりません。[JSONプロパティ](data/sqlapp-jdbc.md#json-properties)を参照してください。

## マテリアライズドビューの命名 {#materialized-view-naming}

共通モデルの `Mview` と `MviewLog` を `MaterializedView` と
`MaterializedViewLog` に変更しました。コレクション、getter/property
インターフェース、メタデータ Reader、SQL Factory とそのオーバーライドも
同様に変更してください。例えば `Schema.getMviews()` は
`Schema.getMaterializedViews()` に、`Schema.getMviewLogs()` は
`Schema.getMaterializedViewLogs()` になります。

- `ObjectType.MView` を `ObjectType.MaterializedView` に変更してください。
  列挙定数 `MVIEW`、`MVIEWS`、`MVIEW_LOG`、`MVIEW_LOGS` は
  `MATERIALIZED_VIEW`、`MATERIALIZED_VIEWS`、`MATERIALIZED_VIEW_LOG`、
  `MATERIALIZED_VIEW_LOGS` に変更します。
- Schema XML の要素 `mview`、`mviews`、`mviewLog`、`mviewLogs` を
  `materializedView`、`materializedViews`、`materializedViewLog`、
  `materializedViewLogs` に変更してください。既存スキーマは再エクスポートするか、
  読み込み前に要素名を移行してください。旧名の互換エイリアスはありません。
- スキーマオブジェクトの選択では `materializedView` / `materializedViews` を
  使用します。これらのプロパティを参照する独自の式や HTML テンプレートも更新してください。
- HTML 出力は `materializedviews.html`、`materializedviewlogs.html`、
  `materializedviews/`、`materializedviewlogs/` を使用します。文書を再生成し、
  外部リンクを更新してください。翻訳キーも正式名を使用します。
- Excel とスロークエリのスキーマオブジェクト種別、およびスキーマドリフト診断は `MVIEW` から
  `MATERIALIZED_VIEW` に変わります。これらの出力の利用側も更新してください。

DB が定める `ALL_MVIEWS`、`MVIEW_NAME`、`DBMS_MVIEW` などの識別子・API は
変更しません。生成する DB SQL はネイティブの構文を維持します。

## GradleのJSON整形 {#gradle-json-formatting}

`ConvertDataTask`、`GenerateHtmlDocsTask`、`UpdateDictionariesTask`では、
`jsonConverter`、`yamlConverter`、`tomlConverter`のプロパティと設定メソッドを、
デフォルトが`true`の入力`jsonIndentOutput: Property<Boolean>`に置き換えました。
Groovyでは`jsonConverter { indentOutput = false }`を`jsonIndentOutput = false`に、
Kotlinでは`jsonIndentOutput.set(false)`に変更してください。値はタスク実行時に反映され、
Configuration Cacheに対応します。

`JsonConverterTaskProperty`、`YamlConverterTaskProperty`、
`TomlConverterTaskProperty`の各インターフェースと、コンバーターのgetter/setterは削除しました。
これらのGradleタスクには、任意の形式コンバーターのインスタンス、サブクラス、Mapperの
カスタマイズを渡せなくなります。その用途にはコマンドAPIを使用してください。
YAML/TOMLはJSON用のインデントフラグを使用しないため、旧コンバータープロパティに
対応するインデント設定は追加しません。コマンドとcoreのコンバーターAPIは引き続き利用できます。
スカラー変換のカスタマイズは、以下の宣言的な設定と登録方式に変更しました。

対応する`TaskPropertiesEnum.JSON_CONVERTER`、
`TaskPropertiesEnum.YAML_CONVERTER`、`TaskPropertiesEnum.TOML_CONVERTER`の各定数は、
`TaskPropertiesEnum.JSON_INDENT_OUTPUT`に置き換えました。

## Gradleスカラー変換の宣言的設定 {#declarative-gradle-scalar-converters}

Gradle拡張から`put(Class, Converter)`、`put(String, Converter)`、
`getConverters()`を削除しました。カテゴリ設定、`forType(...)`、
`register(TargetType, ConverterType, parameters)`または
`registerFactory(TargetType, FactoryType, parameters)`に置き換えてください。
変換器インスタンスは渡せなくなります。`enumEmptyToNull`は`Property<Boolean>`に変更しました。
Javaの呼び出し元では`hasCustomConverters()`を`hasSettings()`に、
`setEnumEmptyToNull(boolean)`を`getEnumEmptyToNull().set(...)`に置き換えてください。
coreとcommandのインスタンス指定APIは引き続き利用できます。
コマンドに明示した変換器はCSV/TSVの文字列にも適用され、カラムformatterより優先します。
既定値、適用順、型付き出力の制約は
[スカラー設定](gradle-plugin/custom-tasks-and-migrations.md#scalar-converter-settings)を参照してください。

## 制約のライフサイクル状態 {#constraint-lifecycle-state}

- `Constraint` と `DomainCheckConstraint` は、null を許す `enforced` と
  `validated` を使います。制約の `isEnabled()` / `setEnabled(...)` は
  `getEnforced()` / `setEnforced(Boolean)` に置き換えてください。インデックス、
  トリガー、イベント、マスク、システムバージョニングの有効状態は変更しません。
- `NotNullConstraint.isValidated()` は `getValidated()` になり、setter は
  null を許す Boolean を受け取ります。CHECK と名前付き NOT NULL 制約は `noInherit` を公開します。
- 制約の XML では、`enabled="true|false"`（または `enable`）を
  `enforced="true|false"` に置き換えてください。旧属性は移行を案内するエラーになります。
  強制状態と検証状態の属性を省略した場合は、確認済みではなく不明として保持します。
- PostgreSQL の specifics `notValid`、`notEnforced`、`noInherit`、Oracle の
  `VALIDATED`、SQL Server の `is_not_trusted` は共通プロパティに置き換えてください。
  否定形のフラグから肯定形の共通プロパティへ移す際は値を反転します。
- `PostgresConstraintOptions.NOT_VALID`、
  `PostgresConstraintOptions.NO_INHERIT`、
  `Postgres180CreateCheckConstraintFactory.NOT_ENFORCED` の使用を削除してください。
  これらの公開定数も、対応する specifics のキーとともに削除しました。
- ALTER の目標の軸が null の場合は、その軸の変更を要求せず、再作成でも元の状態を保持します。
  CREATE で軸を省略した場合はデータベースの既定動作を使います。
  明示した状態が未対応の場合は、破棄せずエラーにします。
- 行削除の計画では、強制・検証が両方確認済みの場合だけ制約を行識別に使います。
  有効な一意インデックスは独立して採用できますが、所有する制約が明示的に非強制・未検証、
  または遅延可能な場合は採用しません。破壊的な保守を計画する前にメタデータを再出力してください。
- Excel の制約シートでは Enabled 列を Enforced、Validated、No Inherit に置き換えます。
  強制・検証の空欄は不明を意味します。HTML の状態列は、その節に既定以外の状態がある場合だけ表示します。
- `Postgres180NotNullConstraintBuilder.setNotValid` は、未対応の SQL を生成していたため削除しました。
  検証済みから未検証への変更は制約の再作成で行います。

- ALTER は、常に真である軸や確認不能な軸への明示的な true 要求だけでは制約を再作成しません。
  方言は `ConstraintStateSupport` と `getConstraintEnforcementSupport`、
  `getConstraintValidationSupport` により各軸を分類します。確認不能な要求には
  `SqlType.COMMENT` の警告を出し、要求は未達のまま残します。メタデータを確認済みに変更しません。
- Oracle では、省略した軸の元の値を引き続き維持します。その結果が
  `DISABLE VALIDATE` になる場合、表への DML が拒否されることを生成 SQL で警告します。
  書き込みを許可するには、強制状態と検証状態の両方に false を明示してください。
- DDL リスク診断のルールセットはバージョン 5 になり、Oracle の書き込み制限用の `DDL012` と、
  状態要求の未達を示す `DDL013` を追加しました。`RuleEvaluation` は
  `INDETERMINATE` から警告の指摘を参照できるようになりました。
  `NO_RISK_DETECTED` からは引き続き参照できません。利用側は警告を保持し、
  状態変更 SQL が省略されたことを要求状態の確認済みという意味に解釈しないでください。


## H2 の ROW のフィールド名と PostgreSQL の列クエリ {#h2-row-field-names-and-postgresql-column-queries}

- H2 の `ROW(...)` 型は、引用符付きフィールド名の大文字・小文字と空白を保持するようになりました。
  この変更より前に出力した Schema XML では、フィールド名が大文字になっていることがあります。
  データベースと比較する前に、もう一度出力してください。
- `PostgresUtils.setColumnMetadata` は、ユーザー定義型の名前を、列ごとにクエリを実行する代わりに、
  結果セットの `type_name` 列から取得します。独自の列クエリは `type_name` を返す必要があります。
  値がない場合はエラーになります。

## DataSource の所有権、ファイルのバージョン、保守パッケージと Gradle の命名 {#datasource-ownership-versioned-files-maintenance-packages-and-gradle-naming}

- `AbstractDataSourceCommand.isCloseDataSource()` の既定値が `false` になりました。
  `setCloseDataSource(true)` を指定しない限り、コマンドは呼び出し元が所有する `DataSource` の
  プールを閉じません。`executeNoTran` は、入れ子の実行や借用した接続での実行のため、これまでどおり
  閉じません。トランザクションを使わない単独のコマンドは `executeNoTranAndClose` を使います。
- `run.json`（`MaintenanceRunFiles`）と `MigrationCutoverReport` は、`formatVersion: 1` を
  書き込むようになりました。`run.json` を読む処理、`MigrationCutoverReportIO`、
  `MaintenancePolicyFile`、`DdlRiskConfigurationFile`、`SchemaDriftConfigurationFile` は、
  `formatVersion` がなければ `1` とみなし、整数でない値や未知のバージョンを拒否します。
- `dev.sqlapp.data.db.command.partition.*` と `dev.sqlapp.data.db.command.purge.*` を
  `dev.sqlapp.data.db.command.maintenance` に移動しました。内部で Jackson の `JsonNode` を扱う
  補助クラス（`MaintenancePlanFile`、`IndexPlanReport`、`IndexPolicyFile`、`ApprovedPlanFile`、
  `PartitionPolicyFile`、`RowPurgePlanReport`、`RowPurgePolicyFile`）は、パッケージプライベートに
  なりました。
- `GenerateDiffSqlTask.withVersionDown` の既定値が `false` になりました。使われていなかった
  `withVersionDown` プロパティを `SynchronizeSchemaTask` から削除しました。
- `CheckSchemaDriftCommand`／`CheckSchemaDriftTask` と
  `DiagnoseDdlRiskCommand`／`DiagnoseDdlRiskTask` の `configFile` を `configurationFile` に
  改名しました。`CompareTransferStagingCommand` と `CompareTransferStagingTask` の
  `failOnDifference` は `failOnDifferences` に改名しました。
- 別名の Gradle タスク `assessAccessOracleMigration`（`AssessAccessOracleMigrationTask`）を
  削除しました。`assessDatabaseMigration` に `targetDatabase = 'oracle'` を指定して使ってください。
- `sqlapp-elk-svg` では、`EdgeUtils.calulucateY` を `calculateY` に、
  `SchemaElkUtils.getPartitionRage` を `getPartitionRange` に改名しました。

## TiDB の整合性と保守 {#tidb-integrity-and-maintenance}

TiDB 7.5 以降では、メタデータのエクスポートと DDL の再生成で CHECK の有効状態を保持します。
無効な制約は `enforced=false` のまま保持して `NOT ENFORCED` を生成し、
有効状態の変更には `ALTER CHECK` を生成します。一括カタログには有効状態がないため、
7.6 以降の CHECK 読み取りでは、CHECK を持つテーブルごとに SHOW CREATE クエリが1回追加されます。
7.5 では既存のテーブル照会を再利用します。

TiDB のスキーマ差分は、TTL、Auto ID キャッシュ、行 ID シャーディング、配置ポリシー、
TiFlash の設定変更を適用するようになりました。従来はこれらの差分から SQL が生成されない場合がありました。
保留中の差分は適用前に確認してください。今後は変更が実際に反映されます。
未対応の物理設定削除と、作成時専用の事前分割オプションの変更は明示的にエラーにします。
変更後の値を明示するか、確認済みの手動 DDL を指定してください。
同名インデックス・制約の置換は、DROP と ADD を別々の文で生成します。
DDL は非トランザクションであり、後続の失敗で置換が未完了になる場合があります。
クラスタ化された主キー、またはクラスタ化状態が不明な主キーの置換には、確認済みのテーブル再構築が必要です。
公開メソッドのシグネチャと Schema XML の形式は変わりません。

TiDB の切り離し・成果物処理・トランザクションによるステージング置換は、
`tidb.assumeWritesStopped=true` の明示指定で利用できます。計画・ステージング開始前に
外部の全書込みと DDL を停止し、実行中の書込みトランザクションの終了を待ち、検証・復旧が済むまで停止を維持してください。
この宣言は書込みを停止・検知するものではなく、既定は引き続き無効です。
実装メソッド `TiDbPartitionApplySupport.pendingDetaches` は共有インターフェースに合わせて
`SQLException` を宣言するため、直接呼び出すコードでは処理が必要です。

TiDB Transform の実行では、モデルの出力表と tree step の書込み表をクラスター共通の
アドバイザリーロックで調整し、終了時にセッションのロック待ち時間を復元するようになりました。
セッションは `tidb_txn_mode=pessimistic` が必要で、楽観的セッションでは公開前に拒否します。
`replacement=DELETE` と、1〜3600 秒の整数秒の `lockTimeout` を指定できます。既定は3秒です。

TiDB のシーケンス作成では、`cacheSize` が未指定の場合、従来の `NOCACHE` の代わりに
CACHE 句を省略して DB の既定値を使います。キャッシュなしで作成する従来の動作を保つには、
`cacheSize=0` を明示してください。対象は TiDB 7.5 以降の対応リリースで、既存のシーケンスは変更しません。

TiDB のネイティブバルクロードは外部キーを検証しません。外部キーのある表へのバルク挿入では、
`AUTO` は JDBC バッチに切り替わり、`NATIVE` の明示指定は失敗するようになりました。
該当する表にネイティブロードを使っていたアプリケーションでは、`AUTO` または `JDBC_BATCH` を使ってください。
参照整合性を迂回できていた従来の動作を、意図的に変更しています。

TiDB 7.5 のロードは呼び出し元のトランザクションをコミットする場合があるため、
トランザクション内と `useTransaction=true` の場合もネイティブロードを拒否します。
対応リリース全体で、トランザクション付き挿入とアップサートのステージには `AUTO` で JDBC バッチを使います。
トランザクションを使わないネイティブロードでは、失敗時に一部の行が残る場合があります。

TiDB のパーティション保守と行パージには安定した対象識別子が必要です。
ネイティブ識別子を読み取れないリリースでは、計画と実行で `tidb.maintenanceClusterId` を一致させてください。
拡張物理メタデータは `tidb.readExtendedTableOptions=true` で明示的に有効にします。
これらの機能を有効にする前に、[TiDB ガイド](../sqlapp-core-tidb/README.md)を確認してください。

## PostgreSQL のルール、ロール、表領域 {#postgresql-rules-roles-and-tablespaces}

- PostgreSQL のスキーマの SQL はルールも作成します。スキーマの差分は、ルールを追加、置換、削除
  します。`DROP RULE` は表の名前を指定します。
- `Rule` は、表と名前の組で識別します。2 つの表にある同じ名前のルールが互いを置き換えることは
  なくなり、ビューのルールも `tableName` を保持します。
- PostgreSQL と、それをもとにした製品のカタログの SQL は、クラスタ全体に属するロール、ユーザー、
  表領域を含みません。カタログの差分が `DROP ROLE`、`DROP USER`、`DROP TABLESPACE` を生成する
  こともなくなりました。SQL は、ロール、ユーザー、表領域そのものから生成してください。
- PostgreSQL のロールのリーダーは、有効期限を `rolvaliduntil` ではなく `valid until` に保存します。
  ユーザーのリーダーは、設定を `useconfig` ではなく `config` に保存します。以前の Schema XML と
  比較する前に、メタデータを読み直してください。
- PostgreSQL 9.3 以降では、権限を `information_schema` ではなくカタログから読みます。シーケンス、
  型、スキーマ、データベース、表領域の権限と、すべてのロールの権限が加わります。システムスキーマの
  オブジェクトはスキーマを指定したときだけ読み、表の権限を繰り返すだけの列権限は含みません。
- ビューを削除して作り直すスキーマの差分は、そのビューの変更のないルールとトリガーも作り直します。

## モジュールのAPI依存関係、例外の階層、コマンドのコンテキスト {#module-api-dependencies-exception-hierarchy-and-command-context}

- `Table` は JDBC を直接読まなくなりました。コンストラクタ `Table(String, ResultSet)` と
  `Table(String, ResultSet, RowValueConverter)` を削除し、`Table.read(Connection)`、
  `Table.read(ResultSet)`、`Table.readMetaData(ResultSet)`、`Table.readData(ResultSet)`、
  `Table.readData(ResultSet, Consumer)` は `dev.sqlapp.util.DbUtils`(`readTable`、
  `readTableMetaData`、`readTableData`)へ移りました。`TableRelationTreeHolder` は
  `dev.sqlapp.data.schemas` から `dev.sqlapp.jdbc.sql` へ移りました。
- `dev.sqlapp.util.TextWidthUtils` は `sqlapp-core` から `sqlapp-elk-svg` の
  `dev.sqlapp.elk.util.TextWidthUtils` へ移りました。`sqlapp-core` は `com.ibm.icu:icu4j` に
  依存しなくなり、`sqlapp-elk-svg` が `icu4j` と `org.eclipse.xtext:org.eclipse.xtext.xbase.lib` を
  `implementation` の依存関係として宣言します。
- `dev.sqlapp.util.DeltaUtils` は `sqlapp-core` の公開 API ではなくなりました(パッケージ内だけで
  使う `dev.sqlapp.data.schemas.DeltaUtils` へ移りました)。
  `io.github.java-diff-utils:java-diff-utils` は `sqlapp-core` の `implementation` の依存関係に
  なりました。
- `sqlapp-command` は `sqlapp-elk-svg`、`sqlapp-jdbc`、Apache POI(`poi`、`poi-ooxml`)を
  `implementation` の依存関係として宣言し、使っていない `poi-scratchpad` を外しました。
  `GenerateHtmlDocsCommand.toIframeStyle` は private に、`JavaSchemaFiles` はパッケージ内だけに
  なりました。
- `sqlapp-gradle-plugin` は、使っていない `ConfigUtils` クラスとその依存関係の `groovy-yaml` と
  Jackson 2、使っていない `jakarta.activation-api` を削除し、`HikariCP` を `implementation` の
  依存関係として `7.1.0` に揃えました。
- `SqlappJdbcException` は `SqlappException` を、`ImportValidationException` は
  `ImportException` を(`Reason.VALIDATION` で)、`DdlRiskFileException` は `CommandException` を
  継承するようになりました。`ExportException.partialFile` と `BulkInputException.errors` は
  `transient` になりました。
- `AbstractCommand.initializeContext()` は、すべての環境変数や JVM のシステムプロパティを
  コマンドコンテキストへ自動注入しなくなりました。自動取り込みされるのは
  `SQLAPP_PARAM_<name>` 環境変数と `-Dsqlapp.param.<name>` システムプロパティのみです
  (優先順位は明示的なコンテキスト値(明示 `null` を含む) `>` `sqlapp.param.*` `>`
  `SQLAPP_PARAM_*`)。その他の値は `command.getContext().put(...)`(Gradle では
  `parameters`)で明示的に渡してください。
- `DataSourceConfigFiles` は、設定適用時に文字列値内の `${VAR}` および
  `${VAR:default}` プレースホルダーを解決するようになりました(JVM システムプロパティが
  環境変数より優先され、デフォルトなしの未設定変数はエラーで停止します。リテラルは
  `\${...}` でエスケープします)。
- `SqlOperation`、`Converter`、`Converters`、`BulkOption`、`BulkUpsertOption`、
  `BulkMigrationCheckpoint`、`BulkMigrationRepairOption`、`BulkMigrationRetryOption`、
  `ChunkedBulkMigrationOption`、`GeneratedKeyInfo`、`AbstractDto`(`ParameterDefinition`)、
  `FixedByteLengthFileSetting`(`FixedByteLengthFieldSetting`)、`ColumnStartValue` と、
  ClickHouse、Databricks、Dr.Sum、DuckDB、Informix、SQLite、Vertica の Dialect の
  `JdbcTypeHandler` / `IntervalTypeHandler` クラスは、`java.io.Serializable` を実装しなくなりました。
  値の型(`IntervalValue`、`AbstractGeometry`)、ユーティリティのコレクション(`dev.sqlapp.util`)、
  例外は `Serializable` のままです。

## 自動コミットを維持するドライバーでのsqlapp-jdbcの書き込み {#sqlapp-jdbc-writes-on-drivers-that-keep-auto-commit}

DatabricksのJDBCドライバーのように、クライアントが自動コミットを無効にした後も接続が自動コミットを報告する場合、
sqlapp-jdbcはSQLを実行する前に `UNSUPPORTED` で書き込みを拒否するようにしました。以前は、文がそれぞれ単独で
コミットされたまま書き込みを実行し、`COMMITTED` と報告していました。失敗した場合は、先に書いた行が残っていても
`ROLLED_BACK` と報告していました。読み取りは変わりません。これらのデータベースへは、データベース自身のツールか、
それに対応したBulkや移行のコマンドで書き込んでください。[トランザクション](data/sqlapp-jdbc.md#transactions)を
参照してください。

## FirebirdとSAP HANAの小数秒 {#firebird-and-sap-hana-fractional-seconds}

Firebirdの方言は、`TIME` と `TIMESTAMP`、およびFirebird 4.0以降のそれぞれの `WITH TIME ZONE` 型の
小数秒を4桁と定義するようにしました。これはサーバーが保存する100マイクロ秒の単位で、それより下の桁は
切り捨てられます。SAP HANAの方言は、`TIMESTAMP` の小数秒を7桁と定義します。DDLは変わりません。
列の桁数に従う書き込みは、次のようにこの桁数を使います。

- Firebirdのメタデータリーダーはこれらの列の長さを4と報告します。そのため、以前に保存したSchema XMLと
  比較すると、長さの差分が出ます。
- [ファイルの取り込み](data/sqlapp-jdbc.md#importing-files)は、Firebirdでは5桁以上、SAP HANAでは
  8桁以上の小数秒を持つ値を、サーバーに切り捨てさせずに `OUT_OF_RANGE` で拒否します。
- [監査値](data/sqlapp-jdbc.md#audit-values)はこの桁数に丸めます。以前は、Firebirdでは監査の時刻が
  保存された値と異なることがあり、`TIMESTAMP` の桁数を宣言できないSAP HANAでは、アプリケーションが
  設定する監査の時刻を拒否していました。

## TimesTenのDialectの削除 {#timesten-dialect-removed}

`sqlapp-core-oracle` にあったTimesTenのDialectを削除しました。古い型の登録だけの内容で、サーバーで
テストしたことはありませんでした。TimesTenへの接続は認識されなくなります。

## 生成するSQLの日付と時刻のリテラル {#date-and-time-literals-in-generated-sql}

生成した `INSERT` 文や `/*#value;literal*/` のように、値をリテラルで書くSQLは、値全体を保ち、データベースで
実行できるようになりました。レビュー済みのSQLファイルは、再生成すると変わることがあります。

- `TIME` の値は小数秒を保ちます（`'03:04:05.123456'`）。以前はミリ秒より下の桁が失われていました。
  ちょうどの秒には、Db2が拒否していた `.000` を付けません。
- Oracleの `DATE` は `TO_DATE('…', 'YYYY-MM-DD HH24:MI:SS')` です。以前は引用符がありませんでした。
  `DATE` が保持できない小数秒は書きません。Oracleの `TIMESTAMP WITH TIME ZONE` は、オフセット付きの
  `TIMESTAMP '…'` リテラルです。
- SQL Serverの `DATE`、`TIME`、`DATETIME2`、`DATETIMEOFFSET` は文字列です。JDBCエスケープは、失敗するか、
  列と比較できませんでした。
- `DATE` は、PostgreSQLでは `DATE '…'`、JDBCエスケープのままのデータベースでは `{d '…'}` です。以前は
  どちらも、時刻のない `{ts '…'}` でした。
- HSQLDB、H2、DuckDBのオフセット付きの値は、そのデータベースのリテラルを使います。また、DuckDBの
  `TIMESTAMP` は、ドライバーが変換しないJDBCエスケープではなくなりました。
- Spannerの `TIMESTAMP` は、`Z` を付けてUTCで書きます。以前は、サーバーが自身の既定のゾーンで
  文字列を読み取っていました。
- `DATETIME` の値は、Informix、SAP HANAで引用符が付きます。5.6.4より前のMySQLでは、
  `ClassCastException` で失敗しなくなりました。

ゾーンのない列に入れるオフセット付きの値は、バインド値と同じく、これまでどおりJVMの既定のゾーンに
変換します。Javaコードでは、`TimeType` のコンバーターとフォーマッターが `java.sql.Time` ではなく
`LocalTime` を使うようになりました。

## 名前付きオブジェクトのコレクション検索 {#named-object-collection-lookups}

`AbstractNamedObjectCollection.getAll(...)` のすべてのオーバーロードで、指定名がすべて存在することを要求し、
見つからない名前を示す `IllegalArgumentException` を送出するようにしました。
従来は配列・リスト入力では null を保持し、コレクション入力では存在しない名前を黙って除外していました。
存在しないオブジェクトを除外したい場合は `getAllPresent(...)` を使用してください。
両方の一括取得 API は指定順と同じ名前の繰り返しを保持し、null の入力と null の名前要素を拒否します。
`Row.getAll(...)` も存在しない列名を拒否しますが、存在する列の null 値は保持します。

`find(name)` は引き続きコレクションの大文字・小文字の区別設定に従います。
大文字・小文字を明示的に無視する場合は `findIgnoreCase(name)` を使用してください。
参照先の列名を大文字・小文字だけ変更した後も、参照列の検索は区別設定に従います。
大文字・小文字を区別するコレクションでは、変更前の表記での検索は一致しなくなります。
Schema XML の構造と単一取得での固有名優先の規則は変わりません。

## コンバーターレジストリの変更 {#converter-registry-mutations}

`Converters.getConverterMap()` は内部の変更可能な Map の代わりに読み取り専用スナップショットを返し、
継承関係による検索キャッシュは含みません。Map の直接変更を `put(...)` または
`setConverterMap(...)` に置き換えてください。後者は入力をコピーして全登録を置換するため、
その後に入力 Map を変更しても影響しません。
両方の変更メソッドは検索キャッシュを無効化し、null のキーやコンバーターを拒否します。
一括置換では null の Map も拒否します。コンバーター自体は引き続き変更可能です。
共有デフォルトは変換処理の開始前に設定してください。並行した設定変更はサポートしません。


## 名前空間とウェブサイトの移行 {#namespace-and-website-migration}

すべての Java パッケージを `com.sqlapp` から `dev.sqlapp` に移行しました。
アプリケーションを再コンパイルし、import、完全修飾クラス名、リフレクション設定、
ログカテゴリ、Spring のスキャン対象、サービス登録、リソースパスを更新してください。
旧クラス名を含む Java シリアライズ済みオブジェクトは移行または再生成が必要です。
旧名前空間の別名は提供しません。
ソースのチェックアウトを更新した後はクリーンビルドを行い、旧クラスファイルや
サービス定義がビルド出力に残らないようにしてください。

Maven の group ID は `com.sqlapp` から `dev.sqlapp` に変わります。
既存の artifact 名は変更しません。新しい名前空間での最初のリリースは
`0.95.0` です。旧座標のダウングレードではなく、新しいリリース系列です。
`1.0` までは引き続き破壊的変更を行う可能性があります。Gradle プラグイン ID は `com.sqlapp.db` から
`dev.sqlapp.db` に変わります。sqlapp の依存関係とプラグインをまとめて更新してください。
自動モジュール名と OSGi シンボル名も新しい名前空間に変わります。

新しいリリース系列では、モジュールのバージョンを揃える `dev.sqlapp:sqlapp-bom` も提供します。
[BOMの使用例](artifacts.md#align-versions-with-the-bom)を参照してください。Java 25が必要です。
移行時にはプラグインとライブラリのバージョンを揃えてください。

ドキュメントサイトは <https://sqlapp.dev/> に移転し、ベースパスをルートに変更します。
GitHub リポジトリの URL は変更しません。旧パッケージを参照する生成コードと
ドキュメントを再生成してください。パッケージ名の変更によって Schema XML の要素名や
データベース SQL は変わりません。独自のクラス名設定は更新が必要です。

## 保守タスクの統合 {#unified-maintenance-tasks}

パーティションのタスクは、[データベースの保守](development/maintenance.md)の保守タスクに置き換わります。この版が対応するのは `partitions`、`rowPurge`、`indexes` の種類です。

| 以前 | 現在 |
|---|---|
| `planPartitionMaintenance`、`PlanPartitionMaintenanceTask` | `planMaintenance`、`PlanMaintenanceTask` |
| `applyPartitionMaintenance`、`ApplyPartitionMaintenanceTask` | `applyMaintenance`、`ApplyMaintenanceTask` |
| `PlanPartitionMaintenanceCommand`、`ApplyPartitionMaintenanceCommand` | `dev.sqlapp.data.db.command.maintenance` の `PlanMaintenanceCommand`、`ApplyMaintenanceCommand` |
| ポリシーファイルのルート `policies:` | `maintenance.yaml` の `partitions:` セクション。ほかのルートキーがあるファイルはエラー |
| `allowedExpiryOperations`：`DETACH`、`FINALIZE`、`DROP_PARTITION`、`MOVE`、`ARCHIVE`、`DROP` | `allowedOperations`：`PARTITION_DETACH`、`PARTITION_FINALIZE`、`PARTITION_DROP`、`PARTITION_MOVE`、`DETACHED_TABLE_ARCHIVE`、`DETACHED_TABLE_DROP` |
| `allowDefaultRowMove = true` | `allowedOperations` の `PARTITION_DEFAULT_ROW_MOVE` |
| 実行記録の既定のディレクトリ `partition-maintenance/runs` | `maintenance/runs` |
| ルートに `policies` がある計画の JSON | パーティションの計画を `kinds.partitions` の下に持つ計画の JSON |
| コマンドの `getResult()`、`getTargets()` | `getPartitionResult()`、`getPartitionTargets()` |

ポリシーファイルのルートキー、タスクのブロック、タスクの設定の名前を変えてください。以前のタスクが書いた計画は拒否するので、`approvedPlanFile` で適用する前に計画し直してください。実行記録の形式は変わりませんが、適用は保留中の切り離しの完了と、切り離した表の退避や削除に記録を使います。`runDirectory` の指定がなく `partition-maintenance/runs` がある場合、両方のタスクは止まり、両方のディレクトリを示します。`runDirectory` に古いディレクトリを指定するか、その中身を `maintenance/runs` に移してください。

`sqlapp-core` では、`DatabaseIdentity` が `dev.sqlapp.data.db.maintenance` に移り、`ParentTableIdentity` は `TableIdentity`、`PartitionRunInfo` は `MaintenanceRun` になり、`PartitionApplySupport` のセッションのメソッドは新しい親の `MaintenanceSessionSupport` に移って、`resolveParent` は `resolveTable` という名前になります。`PartitionPolicyFile` は `partitions` のリストだけを読み、ファイル全体は `MaintenancePolicyFile` が読みます。パーティション保守のクラスはすべて `dev.sqlapp.data.db.partition` から `dev.sqlapp.data.db.maintenance.partition` へ、行パージのクラスはすべて `dev.sqlapp.data.db.purge` から `dev.sqlapp.data.db.maintenance.purge` へ移り、`dev.sqlapp.data.db.maintenance.index` と並びます。

行パージも同じタスクに加わります。[行パージ](gradle-plugin/row-purge.md)を参照してください。

- `RowPurgePolicyFile` は、ルートに `policies:` のリストを持つファイルではなく、`maintenance.yaml` の `rowPurge` セクションを読みます。`read(File)` と `read(String)` は `read(JsonNode, String, List<String>)` に置き換わり、エラーの名前は `Row purge policy policies[0].batchSize` ではなく `rowPurge[0].batchSize` になります。`MaintenancePolicyFile.Policies` には 3 つ目の要素 `rowPurge` が加わります。
- ポリシーの ID はファイルのすべてのセクションを通じて一意です。YAML のキーの重複は、どのセクションでもエラーです。
- 1 回の適用は、すべての種類を 1 つの実行 ID と 1 つの実行ディレクトリで実行します。失敗した種類があっても後の種類は止まらず、タスクは最後に失敗します。`run.json` では、パーティションの結果(`successful`、`connectionState`、`summary`、`tables`)が `partitions` キーの下に移り、行パージは `rowPurge` を加えます。ルートの `status` と `successful` は実行全体を表します。パーティションの履歴は、実行ディレクトリの `rowPurge-*.json` を読みません。
- `ApplyMaintenanceCommand` は、すべての種類の後にデータソースを 1 回だけ閉じます。
- `MaintenanceKind.ROW_PURGE` は実装済みになり、`MaintenanceOperation` に `ROW_DELETE` が加わります。`planMaintenance` には、行パージが削除する行を数える `countMode`(既定は `BOUNDED`)が加わります。

SQL Server では索引メンテナンスも加わります。[索引メンテナンス](gradle-plugin/index-maintenance.md)を参照してください。

- `maintenance.yaml` の `indexes` セクションは、未対応として拒否されるのではなく読まれるようになります。`MaintenancePolicyFile.Policies` には 4 つ目の要素 `indexes` が加わります。
- `MaintenanceKind.INDEXES` は実装済みになり、`MaintenanceOperation` に `INDEX_REBUILD_OFFLINE` が加わります。`applyMaintenance` には `maxDuration`(既定はなし)が加わります。
- SQL Server 2005 以降では、`Dialect.createMaintenanceSessionSupport()` は、セッションに対する実行ロックも取る `SqlServerMaintenanceSessionSupport` を返します。パーティションメンテナンスは引き続き `createPartitionApplySupport()` を使います。
- パーティションの履歴は、実行ディレクトリの `indexes-*.json` も読みません。

SQL Server と PostgreSQL の[統計メンテナンス](gradle-plugin/statistics-maintenance.md)が加わり、すべての種類がそろいます。

- `statistics` セクションは、拒否されるのではなく読まれるようになります。`MaintenancePolicyFile.Policies` では、`housekeeping` の前に要素 `statistics` が加わります。
- すべての種類が実装済みになったので、`MaintenanceKind.isImplemented()` を削除しました。

## 索引の条件、付加列、索引の対応付け {#index-predicates-included-columns-and-index-matching}

SQL生成で、対象データベースが作れない索引の条件（`Index.where`）や付加列（`Index.getIncludedColumns()`）を
省略しなくなりました。代わりに、索引名を示すエラーで失敗します。Schema XML、`generateDiffSql`、
直接のSQL生成が対象で、影響を受けるのはH2、HSQLDB、MySQLとMariaDB（条件）、Oracle、SAP HANA、Informix、
AccessとDb2 for Linux, UNIX and Windows（両方）、PostgreSQL 11より前（付加列）、SQL Server 2000（両方）と
2005（条件）、Dr.Sum（付加列）です。このような対象ではSchemaからその機能を外すか、索引を別の移行で
扱ってください。これらの機能を書き出す独自の `AbstractCreateIndexFactory` は、`handlesWhere(Index)` または
`handlesIncludes(Index)` をオーバーライドする必要があります。基底メソッドを呼ばない `addObjectDetail` の
オーバーライドでは、最初に `checkFeatures(index)` を呼んでください。

`IndexCollection.find` は、キー列だけでは索引を対応付けなくなりました。コレクションのどこかで名前が
一致すればそれを優先し、なければキー、一意性、種別、条件、付加列が同じ索引が1つだけの場合に限り対応付けます。
このため、条件や付加列が変わった索引は、キーが同じ別の索引と対応付けられず、Schemaの差分で削除して
作り直します。`addAll` も、キーが同じでこれらが違う索引を残します。付加列の順序は差分になりません。
列名を変更すると、付加列の列名も変わります。

`@DbIndex` に `where`、`noWhere`、`includes`、`noIncludes` が加わりました。宣言した索引のキーや一意性が
変わった場合も、単純な索引にはならず、ベースラインの索引の条件、付加列、種別、オプションを引き継ぎます。

## JavaによるSchema宣言: シーケンスとファイルのバージョン2 {#java-schema-declarations-sequences-and-file-version-2}

`generateJavaSchema` は `managed-scope.yaml` を `formatVersion: 2` で書き出し、`sequences` を追加します。
バージョン1のファイルも、管理するシーケンスがないものとして引き続き読み込みます。ただし、古いsqlappは
新しいファイルを読めません。スコープを共有するビルドはまとめてアップグレードしてください。
`dropsFile` はバージョン1と2を受け付けます。`kind: SEQUENCE` にはバージョン2が必要です。

Java APIでは、`ManagedScope` に2つ目のコンポーネント `sequences` が加わりました。引数1つの
コンストラクターは、テーブルだけのスコープ用に残しています。新しい `Kind.SEQUENCE` では
`SchemaDrop.table()` はnullです。`SchemaDrop.Kind` に対するswitchには新しい定数が必要です。

`java-schema-report.json` は形式バージョン2になります。`status` が加わり、`inputs.declarationFingerprint` は
`structuralFingerprint` と `fingerprintVersion` に置き換わります。同じ宣言でも新しい値は古い値と異なりますが、
変わるのは1回だけです。`@DbVersion`、`@DbChildren`、除外したプロパティのアノテーションを含まなくなったためです。
記録した値や承認済みの値は置き換えてください。`SchemaDeclaration.fingerprint()` は
`structuralFingerprint()` に名前が変わりました。バージョン1のレポートも `baselineReportFile` として
引き続き受け付けます。

`generateJavaSchema` の実行が失敗すると、出力ディレクトリにある前回の出力をそのまま残さず、
`FAILED` のレポートと、作れる場合は `partial-candidate-schema.xml` に置き換えるようになりました。
これまでどおり、レビューした出力は再実行の前にディレクトリの外へコピーしてください。

## sqlapp-jdbcの列追加とタイムアウト {#sqlapp-jdbc-additive-schema-changes-and-timeouts}

Entityのupdate、merge、ツリー・セッション書き込みは、テーブルにほかの書き込み可能列があっても、
マッピング済み列を対象に動作するようになりました。以前はそのようなマッピングを拒否していました。
未マッピング列は挿入で省略し、更新しません。mergeやツリー書き込みで挿入の必須値が不足した場合は、
マッピングの拒否ではなくDBエラーになります。セッションの射影にはマッピング済み更新列とキーが必要ですが、
無関係なDB列は不要になりました。マッピング済みのnullは引き続き書き込むので、リクエストの部分更新では更新列を明示します。

`WriteOptions.updateColumns(...)` は挿入値を除かず、merge・batchMergeの一致時の更新側を制限します。
`Builder.queryTimeout(...)` は共通のJDBC文の上限を追加します。Springのトランザクション期限は、
この上限とSQLの個別上限を自動的に短縮するようになりました。期限切れなら追加SQL前に失敗します。
上限付き一括ロード・ステージングロードはネイティブ転送の代わりにJDBCバッチを選び、その変更を報告します。
速度が低下する場合があります。上限はインポート全体、アプリのコールバック、接続取得、トランザクションの完了を対象にしません。
独自の接続プロバイダーは `ConnectionLease.remainingTimeoutSeconds()` を実装できます。

## sqlapp-jdbcのトランザクション状態と入力名 {#sqlapp-jdbc-transaction-outcomes-and-input-names}

`WriteException.getTransactionOutcome()` は、部分結果がない場合もトランザクション状態を返します。
所有するトランザクション内で捕捉した例外は、外側のトランザクション終了時に最終状態へ更新します。
更新後の部分結果は例外の `getResult()` を再取得して確認してください。以前の結果のスナップショットは変わりません。
ロールバック失敗は、DBドライバーの例外を直接抑制例外にする代わりに、理由が `ROLLBACK_FAILED`、状態が
`UNKNOWN` で、元のロールバック失敗を原因とする `WriteException` を抑制例外として保持します。
`WriteException.Reason` の網羅的なswitchと、抑制されたロールバック失敗を調べるコードを更新してください。

最終状態へ更新するのは、外側のトランザクションのスコープで発生した例外だけです。独立したトランザクションの
状態は維持します。`ImportException`、`BulkInputException`、`TreeWriteException` の部分結果も同じ規則で更新します。

File ImportとJava bulk insertでは、DB列がNULL許容でもNULLのバージョンを拒否するようになりました。
通常は0など、明示的なバージョンを指定してください。エンティティのinsertと異なり、自動初期化は行いません。
XLSXからDATE列への取り込みでは、深夜0時でない時刻を捨てずに拒否するようになりました。
日付だけのセルか、タイムスタンプ列を使ってください。

File Import、Java bulk input、CSV Exportの設定では、DB列名とJavaプロパティ名で異なる列を指す名前を
拒否するようになりました。従来はDB列を優先していました。曖昧でない名前を使うかJavaプロパティを改名してください。
ファイルのヘッダーと名前付きオブジェクトレコードのフィールドは列名優先を維持します。通常のエンティティ書き込みは
引き続きJavaプロパティ名だけを受け付けます。明示したSchemaオブジェクトは共有するため、クライアント構築後、
その利用中はオブジェクトとその配下を変更しないでください。

## sqlapp-jdbcのSchema自動取得 {#automatic-schema-discovery-for-sqlapp-jdbc}

`.schema(...)` を省略して `.register(...)` でエンティティを登録すると、`build()` でテーブルのメタデータを
取得するようになりました。従来は接続を開かず失敗していました。この時点でDBのテーブルが存在し、読み取りが可能である
必要があります。空のSchemaを含め、明示したSchemaは自動取得を無効にし、正として扱います。不足するテーブルを
DBから補いません。SQL専用クライアントは引き続き構築時に接続しません。メタデータはクライアントの存続期間中
キャッシュするため、定義変更後はクライアントを作り直してください。

Bootでは `sqlapp.jdbc.entities` を指定し `sqlapp.jdbc.schema-locations` を省略すると、BootのDB初期化処理後の
起動中にDBへアクセスします。Schema XMLを指定すればオフラインで構築できます。クライアント自身はDDLを実行しません。

## Parquetをcoreに統合 {#parquet-libraries-in-sqlapp-parquet}

Parquetは `sqlapp-core` に含まれ、Hardwood 1.1.0.CR2とSnappy・ZSTD・LZ4コーデックを使用します。
`sqlapp-parquet` アーティファクトは廃止したため、依存宣言から削除してください。
Apache Parquet Java・Hadoop・Aircompressorは、テストを含めて使用しません。
これらをsqlapp経由で使っていたアプリケーションは、自身で依存関係を宣言してください。

不要になった `ParquetTableIO.requireAvailable()` は削除しました。ほかのJavaエントリポイント、
フラットファイル、Schema XML、設定は変更しません。Hardwoodの書込APIは実験段階です。
SNAPPY・GZIP・ZSTD・LZ4_RAW・従来のLZ4で圧縮されたファイルを読めます。
任意のコーデックがない場合は、追加すべき依存を示すエラーになります。

## sqlapp-jdbcの空のリスト {#sqlapp-jdbc-empty-lists}

`IN` や `NOT IN` に空または null のリストを渡すと、SQLの実行前に `SqlTemplateException` で
失敗するようになりました。これまでは条件がSQLから消え、対象の行が変わるおそれがありました。
条件を `/*if isNotEmpty(ids)*/` の中に置くか、空のリストではSQLを実行しないでください。
ツリーセッションのルートクエリーでは `TreeWriteException` になります。
`sqlapp-core` のテンプレートのクラスも同じように失敗します。
[2-way SQLの値](#values-in-two-way-sql)を参照してください。

## sqlapp-jdbcの失敗メッセージとSQLログ {#sqlapp-jdbc-failure-messages-and-sql-log}

新しい `getSql()` で失敗したSQLを取得できる場合、`SqlappJdbcException` のメッセージの末尾に
`(getSql() returns the SQL)` が付きます。メッセージ全体を比較するコードを更新してください。
クライアントは、ロガー `dev.sqlapp.jdbc.client.SqlappJdbcClient` でSQLを `DEBUG` に出力するようになりました。
バインド値は `Builder.logParameterValues(true)` の場合だけ出力します。

## sqlapp-jdbcのファイル形式 {#sqlapp-jdbc-file-formats}

`ImportFormat`に`XLSX`・`JSONL`・`YAML`・`PARQUET`を追加するため、このenumの
網羅的switchを更新してください。File Importはこれらの拡張子を認識し、`.yml`も
YAMLとして扱います。既存のCSV/TSVの既定値・操作は変更しません。
Parquetは型付きバイナリ入力のため`charset(...)`を拒否します。JSONL/YAMLは各レコードを
登録済みSchemaで解決し、異なる項目集合を許可します。省略は追加時に既定値、更新時に
既存値保持とし、明示的なnullは引き続きNULLを書き込みます。空JSONLファイル・空YAML配列も
受け付けます。行ごとの項目の有無を保持するため、この形式はJDBCバッチを選択し、
ステージング設定は拒否します。CSV/TSV/XLSX/Parquetの経路は変更しません。

## sqlapp-jdbcのJava Bulk入力 {#sqlapp-jdbc-java-bulk-input}

明示的なJava Bulk APIとして`BulkInput`と`BulkInputException`を追加します。
`ImportException.Reason`に`SOURCE`と`VALIDATION`を追加するため、このenumの網羅的な
switchを更新してください。既存のファイルImportの2パス検証と内容指紋の契約は維持します。
Java Bulk入力は消費中に検証し、先行書き込み後にロールバックが必要になる場合があるため、
結果のトランザクション状態を確認してください。通常のCRUD・バッチメソッドとSchema XMLは変更しません。

## sqlapp-jdbcの条件付き挿入 {#sqlapp-jdbc-conditional-insertion}

新しい明示的なエンティティ操作用に、`WriteOperation`へ`INSERT_NOT_EXISTS`を追加します。
このenumの網羅的switchを更新してください。既存のinsert・update・mergeの契約は変更せず、
条件付き挿入は生成値を報告しません。

## sqlapp-jdbcのバイナリファイル値 {#sqlapp-jdbc-binary-file-values}

File ImportはCSV Exportと対になり、NULL以外のバイナリ列に正規のパディング付き
標準Base64を要求するようになりました。従来のHex、生テキスト、パディングなし、
空白入りのバイナリフィールドはImport前に変換してください。不正な符号化は対象への
書き込み前の検証で失敗します。引用なしの空フィールドはNULL、引用された空CSV
フィールドは長さゼロのバイト配列です。共有Converterは変更していません。

## パーティション保守 {#partition-maintenance}

自動パーティション生成データベース（ClickHouse 24.8 以降および Vertica 25.1 以降の `DROP_PARTITION` と `MOVE`）での直接的なパーティション期限切れ処理に対応するため、`dev.sqlapp.data.db.partition` の Java API と Vertica の Dialect リゾルバに以下の 1.0 以前の変更があります。

- `VerticaDialectResolver` は Vertica 25.1 以降を `Vertica25_1`（`Vertica12_0_4` を継承）へ解決するようになり、Vertica 25.1 以降で保持期間に基づくパーティション保守（`DROP_PARTITION` および `MOVE`）を有効化しました。旧バージョンの Vertica は引き続き従来の Dialect クラスに解決され、パーティション保守では `UNSUPPORTED` を報告します。Vertica 25.1 以降の具象 Dialect クラスを検証しているテストや呼び出し元を更新してください。
- `PartitionPlan.detaches()` を `PartitionPlan.expiries()` に改名しました。計画された期限切れ操作を参照する Java の呼び出し元やテストを更新してください。
- `PartitionExpiry.Action` に `DROP_PARTITION` と `MOVE` を、`PartitionOperation` / `PartitionApprovedPlan.Operation` に `DROP_PARTITION` と `MOVE_PARTITION` を追加しました。これらの enum に対する網羅的な switch を更新してください。
- `PartitionPolicy`、`PartitionExpiry`、`ParentTableIdentity`、`PartitionEnvironment`、`PlannedPartition`、`PartitionRunRecorder.DetachTarget` に任意のレコードコンポーネントを追加しました（既存の互換コンストラクタは維持しています）。既存の `DETACH` ポリシーの `policyFingerprint` は変わらないため、既存の承認済みプランは引き続き有効です。
- 既存の RDBMS ポリシーについて YAML 設定の変更は不要です（`DETACH` では引き続き `expiry.mode` が必須です）。

## Schema XMLの形式バージョンと`hierarchy` {#schema-xml-format-version-and-hierarchy}

書き出すSchema XMLのルート要素に`formatVersion="1"`が付くようになりました。属性のないファイルは引き続きバージョン1として読み込み、
それ以外の値はエラーになります。確認済みのXMLスナップショットやテキスト比較では、ルート要素にこの属性が増えます。
Schema以外の出力では`StaxWriter.setWriteFormatVersion(false)`で無効にできます。

オブジェクト権限とルーチン権限の属性`hierachy`を`hierarchy`に改名し、Java APIも合わせて変更しました。
`HierachyProperty`は`HierarchyProperty`に、`isHierachy()`/`setHierachy(...)`は`isHierarchy()`/`setHierarchy(...)`に、
`SchemaProperties.HIERACHY`は`SchemaProperties.HIERARCHY`になりました。リーダーは旧属性名を無視するため、
以前のリリースが書いたファイルでは`WITH HIERARCHY OPTION`付きの権限が失われます。スキーマを再エクスポートするか、
保存済みXMLの属性名を置き換えてください（例: `sed -i 's/ hierachy=/ hierarchy=/g' Catalog.xml`）。

## Schema XMLの資格情報 {#credentials-in-schema-xml}

Schema XMLは既定で資格情報を持たなくなりました。ユーザー、データベースリンク、パブリックデータベースリンク、
テーブルリンクの`password`属性と、リンクの`passwordEncrypted`属性は書き出されません。これらの属性を含むファイルは、
属性名を示すエラーになり読み込めません。保存済みXMLから属性を削除するか、読み書きの両方で有効にしてください。
`StaxWriter.setWriteCredentials(true)`で書き出し、`XmlReaderOptions.setIncludeCredentials(true)`で読み込みます。
有効にすると、モデルが持つ平文のパスワードやハッシュがファイルに保存されます。

MySQL、Oracle、PostgreSQLのユーザーリーダーはパスワードハッシュを取得・設定しなくなり、H2のテーブルリンクリーダーは
リンクのパスワードを設定しなくなりました。ユーザーとリンクの`equals`、差分、`toString`はパスワードとその暗号化フラグを無視するため、
パスワードだけの変更はスキーマの差分にならず、`ALTER`も生成されません。Javaのgetterとsetterは残しているので、パスワードが必要なDDLを生成するときは
実行時に設定してください。たとえばHiRDBやSAP HANAの`CREATE USER`、EDB Postgres Advanced Serverの
`CREATE DATABASE LINK`です。

## 移行のフィンガープリント {#migration-fingerprints}

移行計画、実行レポート、環境スナップショットのフィンガープリントは、`null`と文字列`null`を区別する
型付きの`FingerprintBuilder`エンコーディングで計算します。計画は形式バージョン10、実行レポートは形式バージョン4、
環境スナップショットは形式バージョン2になります。それより前の形式のファイルは拒否されます。計画、レポート、
スナップショットを作り直し、`expectedPlanFingerprint`、`expectedReportFingerprint`、
`expectedDatabaseConnectionFingerprint`などの承認済みの値を置き換えてください。
データベース接続のフィンガープリント、`runMigrationPipeline`の`expectedConfigurationFingerprint`で承認する
パイプラインのフィンガープリント、そのロードとモデルのフィンガープリントも同様に変わります。
`FingerprintBuilder.addLegacy`は削除しました。

## 日時のSchemaプロパティ {#date-time-schema-properties}

`createdAt`、`lastAlteredAt`、`lockedAt`、`expiredAt`、`executeAt`、`lastExecuted`、`starts`、`ends`、
`purgeStart`は`java.sql.Timestamp`ではなく`java.time.LocalDateTime`になり、`java.util.Date`を受け取るセッターの
オーバーロードは削除しました。`timestamp.toLocalDateTime()`や`DateUtils.toLocalDateTime(date)`などで
`LocalDateTime`を渡してください。メタデータリーダーはドライバーの`Timestamp`を従来どおりJVMの既定のタイムゾーンで
変換します。Schema XMLの文字列は`uuuu-MM-dd HH:mm:ss[.fraction]`のままなので、保存済みのファイルはそのまま読めます。
これらの値の`toString`と、それを使うスキーマ差分の文字列は`2011-01-01T00:00`のようなISO形式になります。

## TOMLのルート値 {#toml-root-values}

Jackson 3.3 は、TOML出力時のルート配列を、無効なTOMLとして出力する代わりに拒否します。
`TomlConverter.toJsonString` を呼び出す場合は、`Map.of("items", rows)` のように、
リストを名前付きキーの下に配置してください。コマンドの行エクスポート形式は既に
オブジェクトをルートに使うため、設定変更は不要です。

## Schema XMLに記録する派生製品の製品情報 {#product-identity-of-derived-databases-in-schema-xml}

JDBCドライバーが上流の製品名を返すデータベースから読み込んだSchema XMLは、派生製品の製品情報を記録するようになりました。これにより、後で接続なしで生成するSQLは、PostgreSQLやMySQLそのものではなくその製品のDialectを使います。

| データベース | 従来の記録 | 新しい記録 |
|---|---|---|
| YugabyteDB、AlloyDB、EDB Postgres Advanced Server、Aurora PostgreSQL | `PostgreSQL`とエンジンのバージョン | 製品名とエンジンのバージョン |
| Aurora MySQL | `MySQL`とエンジンのバージョン | `Aurora MySQL`とエンジンのバージョン |
| CockroachDB | `PostgreSQL 13`（互換対象のバージョン） | `CockroachDB`とリリース |
| openGauss | `PostgreSQL 9.2` | `openGauss`、リリース、`opengauss.sqlCompatibility` |

メタデータの読み込みは変わりません。以前のバージョンでこれらのデータベースから書き出したSchema XMLは上流のDialectに解決されるため、書き出し直してください。その他のデータベースは従来どおりドライバーが返す製品情報を記録します。`new CockroachDB()`などリゾルバーを経由しないDialectはリリースを持たないため、ドライバーが返す製品情報を記録します。

## PostgreSQL 8.2〜9.6のテーブルのストレージパラメーター {#postgresql-82-96-table-storage-parameters}

PostgreSQL 8.2〜9.6から読み込んだテーブルは、テーブルに設定された`fillfactor`と`autovacuum_*`のストレージパラメーターをSchemaの固有情報として保持するようになりました。キー名はPostgreSQL 10以降で使っているものと同じです。従来はこれらが失われていたため、再作成したテーブルから`fillfactor`が消えていました。現在は`CREATE TABLE`が`WITH (fillfactor = ...)`として書き戻します。10より前ではテーブルに設定した値だけを記録し、10以降ではサーバーのautovacuum設定も記録します。これらのバージョンから書き出したSchema XMLにパラメーターを含めるには、書き出し直してください。10以降の読み込みは変わりません。

## Apache POI 6 {#apache-poi-6}

`sqlapp-core` と `sqlapp-command` が公開する Apache POI を 5.5.1 から 6.0.1 へ更新しました。
POI 6 は非推奨 API を削除し、Java 17 以降を必要とします。sqlapp は既に Java 25 を必要としています。
sqlapp が公開する POI の型を使う連携コードは再コンパイルし、削除された POI API の呼び出しを修正してください。
sqlapp の Excel 数式読み取りは、セルのキャッシュ値に依存せず、引き続き数式を評価します。
sqlapp の設定や Schema XML の変更はありません。

## オフラインHTMLのアセット {#offline-html-assets}

生成HTMLは、表の操作に標準JavaScriptを使い、構文強調ライブラリを同梱します。Javaの `RenderOptions` とGradleの `RenderOptionExtension` の設定から `cdnScheme` と `withJquery` を削除してください。これらのプロパティとアクセサーは削除されました。代わりの設定は不要です。`HighlightMethod.getJs()`、`getCss()`、`getCommonPath()` はCDNのURLではなくローカルの `assets/` パスを返します。独自テンプレートではページからの相対パスを使ってください（詳細ページは `../`）。公開・コピーの際は、生成された `assets/` ディレクトリと、その中の `NOTICE.txt`、両方の `LICENSE`、`SOURCES.sha256` を保持してください。

## Transformの置換方式の既定値 {#transform-replacement-defaults}

`MigrationModelExecutionSettings.DEFAULT`、モデルのコマンド、Gradleタスクの既定値を、
明示的な`TRUNCATE`から`Replacement.AUTO`へ変更しました。PostgreSQL、Aurora PostgreSQL、
AlloyDBではAUTOをTRUNCATEへ、YugabyteDBとCockroachDBではDELETEへ解決します。
実行結果には解決後の方式を記録します。後者の2製品では明示的なTRUNCATEを拒否します。
モデルYAMLの変更は不要です。`Replacement`の網羅的なswitch、既定値を検査するテスト、
設定を直接参照する独自Executorは更新してください。`isDefault()`は、AUTOかつ
ロック待機時間が既定の場合を表し、明示的な置換方式は上書き設定として扱います。

## Transformの公開結果 {#transform-publication-outcomes}

MySQLとMariaDBのTransform公開例外は、
`dev.sqlapp.jdbc.transform.MigrationModelPublicationException.Outcome`を共有するようになりました。
MySQL固有の例外クラスと`outcome()`／`target()`の意味は維持しますが、enumのバイナリ名と
`outcome()`の戻り値型は`MySqlModelPublicationException.Outcome`から共通型へ移動しました。
明示的なimportを共通enumへ変更し、更新したsqlappモジュールと一緒に再コンパイルしてください。
既存のモデルYAMLとMySQLの所有権／lineageマーカーは変更しません。MariaDBは専用の所有権名前空間を使います。

## Schema の差分 {#schema-diff}

スキーマ差分は列の rename を推測しなくなりました。列が1つ消えて同じ位置に別の列が
現れた場合、差分は DROP と ADD として報告し、`generateDiffSql` も `RENAME COLUMN`
ではなく DROP と ADD を生成します。以前は推測を誤ると、意味の違う列に古い値が残って
いました。いまは DROP が見えるようになり、`diagnoseDdlRisk` は `DDL002` として
報告します。多くの DB はテーブルの途中に列を追加できないため、位置は rename の
根拠として弱いものでした。

以前の動作を維持するには、equals handler の rename 検出を `INFER` にします。

```groovy
generateDiffSql {
    equalsHandler {
        setColumnRenameDetection(dev.sqlapp.data.schemas.ColumnRenameDetection.INFER)
    }
}
```

Java では `new DefaultSchemaEqualsHandler().setColumnRenameDetection(ColumnRenameDetection.INFER)` を使います。
`NONE` では、Firebird と H2 の ALTER の factory は、削除された列と追加された列の
両方を含むテーブルの差分を拒否しなくなりました。`INFER` では、以前のあいまいさの
検査がそのまま適用されます。

推測せずに列の名前を変えるには、rename を YAML ファイルで宣言し、
`generateDiffSql`、`diffSchemaXml`、`diagnoseDdlRisk` で `columnRenameDetection` を
`EXPLICIT` にして `columnRenamesFile` を指定します。宣言した組だけが rename に
なります。[列の rename の宣言](gradle-plugin/column-renames.md)を参照してください。

差分は、DECIMAL や NUMERIC のように scale を持つ型の scale も比較するように
なりました。以前は scale だけの変更が無視されていましたが、いまは差分として
SQL を生成します。

## SQL世代 {#sql-generation}

汎用 JDBC 列リーダーは、式を保存できない場合に生成された列を拒否するようになりました。生成式または完全なテーブル DDL を読み取るベンダー メタデータリーダーを使用します。派生リーダーは、`createColumn` または `completeColumn` に `Column.formula` を設定できます。後者は検証前に実行され、Access メタデータがネイティブ ファイルから計算列式を提供できるようになります。メタデータを一括で強化するリーダーは、`validateGeneratedColumn` をオーバーライドして、強化後に検証できます。

標準の JDBC TIME および TIMESTAMP 宣言の場合、列およびルーチン引数の表示幅は小数秒の精度に変換されます。認識できない幅は、無効な精度を生成するのではなく、対処可能なエラーで失敗します。ベンダー固有の日時宣言は、引き続きメタデータリーダーの責任となります。

引用符で囲まれたユーザー タイプ名は、Schema XML および SQL の生成を通じて、引用符、大文字と小文字、および内部の空白を保持します。 SQL 行コメントは、CR、LF、および CRLF 行末を認識しますが、リテラル値は元の文字を保持します。

式または未解決のキー コンポーネントを含む一意のインデックスは、解決された列のみを使用するのではなく、行キーの選択から除外されます。明示的な `NOT_NULL_UNIQUE_INDEX` 選択は、使用可能なインデックスが存在しない場合に `MissingWhereClauseKeyException` をスローするようになり、無条件の UPDATE または DELETE を防ぎます。テーブル名の変更に伴う制約の削除では、名前が変更された所有者が使用されます。

条件ベースの `UPDATE_TABLE`、`UPDATE_FOR_APP`、および `DELETE_FOR_APP` の生成では、使用可能なキーのないテーブルもサポートされます。使用可能なキーは UPDATE 割り当てから除外されたままになります。通常のキー付き UPDATE および DELETE では、引き続き使用可能なキーが必要です。ルート行 DELETE の生成では、ルート行述語を含む複数の祖先レベルにわたって個別の親エイリアスが使用されるようになりました。

部分的な一意のインデックスは、共有 SQL ファクトリによって無条件の行キーとして使用されなくなりました。キー付き UPDATE、DELETE、MERGE、または INSERT SELECT NOT EXISTS ステートメントを生成するときに、主キーまたは完全なテーブルの一意のキーを指定します。 UPDATE 生成では、更新可能な非キー列が残っていない場合、空の SET 句を含む SQL を返すのではなく、`IllegalArgumentException` をスローするようになりました。テーブルの違いは、作成と削除の外部キーの依存関係の順序に従います。列の名前変更と定義の変更を組み合わせると、最初に列の名前が変更されます。パブリック メソッドのシグネチャと Schema XML 形式は変更されません。

## SAP ASEの日付・時刻型 {#sap-ase-date-and-time-types}

SAP ASEのDialect（`sqlapp-core-sybase`）は、ASEの日付・時刻型をモデル化するようになりました。
メタデータでは`date`をDATE、`time`を小数秒3桁のTIME、`bigtime`を小数秒6桁でネイティブ名
`BIGTIME`のTIME、`bigdatetime`を小数秒6桁のTIMESTAMPとして読み取ります。これまではOTHERでした。
生成するDDLもそれに合わせて変わります。可搬なDATEは`DATE`、TIMEは`TIME`（小数秒が3桁を超える場合は
`BIGTIME`）になります。どちらも以前は`DATETIME`でした。可搬なTIMESTAMPは、1/300秒しか保持しない
`DATETIME`ではなく`BIGDATETIME`になります。DATETIMEとSMALLDATETIMEは変わりません。
BIGTIMEとBIGDATETIMEにはASE 15.5以降が必要です。これらの列をOTHERとして保存したSchema XMLも
読み込めます。新しい型にするにはメタデータを読み直し、TIMESTAMP列の生成DDLは適用前に確認してください。

## JDBC SQL テンプレートの実行 {#jdbc-sql-template-execution}

`JdbcBatchUpdateHandler` は、最初の行の SQL 構造を後の行に再利用するのではなく、既定の高速バッチ パスで動的テンプレートを拒否するようになりました。 SQL が `reEval()` を使用し続ける問題を修正しました。条件、ループ、可変長バインド リスト、SQL 置換/出力、インクルード、またはカスタム ノードを使用する場合は、`evaluateSqlPerRow` から `setEvaluateSqlPerRow(true)` を設定します。例とトランザクション境界については、[JDBC SQL テンプレート](data/jdbc-sql.md) を参照してください。バッチ サイズ 1 以下では、すでにすべての行が独立して評価されています。

ハンドラー コンストラクターで提供される生成キー コールバックは、通常のコンテキストベースの実行で実行されるようになりました。 SQL レジストリの単一文字列登録、キャッシュ ロード、インクルード拡張、条件分岐、混合 JDBC 結果、および INOUT バインディングの動作も修正されました。コレクション クローンには独立したバインド パラメーター コンテナーが含まれるようになりました。それらの値とストリーム参照は共有されたままになります。パブリック メソッドのシグネチャと Schema XML 形式は保持されます。

## 2-way SQLの構文 {#syntax-of-two-way-sql}

- 文字列リテラル、引用符で囲んだ識別子、`--` コメントの中のコメントは、ディレクティブとして読まなくなりました。
  例外は、`-- else` のような行の分岐だけです。
- 取り除くのはサンプルだけです。これまでは、直後の `;`、`+2`、`::int` などのSQLも消えていました。
- `/* id */0` と、`/*id*/name` のように使えないサンプルの前のバインドはエラーです。
  これまで `/* id */0` は、サンプルの値で実行していました。
- `/*else if condition*/` と `/*else*/` は分岐になりました。`elseif`、不明なバインドのオプション、
  閉じていないブロック、開始のないブロックは、SQLの解析時にエラーになります。
- Java: `BindVariableNodeFactory` などのノードのファクトリーを削除しました。解析済みのテンプレートは不変で、
  スレッド間で共有できます。dialect と SQL のレジストリは `SqlEvaluationOptions` で渡してください。

[コメントの読み方](data/jdbc-sql.md#how-a-comment-is-read)を参照してください。

## 2-way SQLの値 {#values-in-two-way-sql}

- `col = /*x*/0` は、要素が1つでもコレクションと配列を拒否します。`col IN /*x*/(0)` と書くか、
  配列を1つの値として渡す場合は `/*x;type=ARRAY*/0` のように型を指定してください。
  PostgreSQL では、`/*x;type=VARCHAR[]*/` が `List`、`Set`、Java配列を変換します。
- PostgreSQL の配列列に渡した Java配列とコレクションは、列の要素型のSQL配列としてバインドします。
  null は null の配列になります。
- `IN /*xs*/(0)` に空または null のリストを渡すと、`IllegalArgumentException` で失敗します。
  これまでは条件が消え、不正なSQLが残ることもありました。
- リストの要素は渡した順序のままです。これまでは並べ替えていました。
- リストのバインドでも、`byte[]`、`Byte[]`、`char[]` は1つの値です。これまでは要素に展開していました。
- `Collection` ではない `Iterable`、`Enumeration`、`Map` は1つの値です。先に `List` にコピーしてください。
- リストを分割するのは、1つの `IN` リストに上限がある dialect だけです。共通の上限 1,000 はなくなり、
  dialect なしで評価したSQLは分割しません。1,000要素を超えるリストには Oracle の dialect を指定してください。
  上限を超える場合、単純な列ではない式は失敗します。
- `Dialect.getMaxStatementParameterCount()` を超えるバインドを含むステートメントは、実行前に失敗します。
  SQL Server の dialect は新たに 2,097 を、Spanner は 950 に代えて 10,000 を定義します。
  複数行の INSERT も同じ値で分割します。
- バインドの前のSQLは書かれたとおりにコピーします。`a=/*a*/1` は `a = ?` ではなく `a= ?` になります。
- `SqlComparisonOperator`、`ParametersContext` の演算子のメソッド、`ParametersContextBuilder` の
  演算子の引数を削除しました。`ParametersContext.onEmptyList` も削除しました。
  `schemaName(SqlComparisonOperator.IN, names)` の代わりに `schemaName(names)` を渡してください。
  ほかの比較はSQLに書きます。

## 2-way SQLの文字列出力とディレクティブ {#text-output-and-directives-in-two-way-sql}

以前の書き方はSQLの解析時に失敗し、メッセージに新しい書き方が出ます。

| 以前 | 現在 |
|---|---|
| `/*#x*/`, `/*$x*/sample` | モードを付ける: `;identifier`, `;literal`, `;orderBy`, `;raw` |
| `/*$x;length=3*/ALL_USERS` | `/*$x + '_USERS';identifier*/ALL_USERS` |
| `/*$x;sqlKeywordCheck=true*/` | `/*$x;orderBy*/` |
| `/*VALUES*/VALUES … /*END*/` | `/*%values*/VALUES … /*end*/` |
| `/*ROWS=(target=ROOT)*/` | `/*%rows target=ROOT*/` |
| `/*ROW>(columns=(A))*/` | `/*%row >;columns=(A)*/` |
| `/*@name=x;type=int@*/` | `/*%param x;type=INT*/` |
| `/*@in expr*/`, `/*@out expr*/` | `/*%in expr*/`, `/*%out expr*/` |
| `/*query(generatedKey=RETURN_GENERATED_KEYS)*/` | `/*%statement generatedKeys=true*/` |

- 文字列出力は、値から `--`、`;`、コメント記号を取り除かなくなりました。モードが受け付けない値は
  `SqlSecurityException` で失敗します。null も、`literal` 以外では失敗します。
  空の文字列は `raw` と `literal` が受け付けます。
- `literal` は数値と真偽値を引用符なしで書き出します。以前は文字列でした。
- `%statement` は、書かれたオプションだけを適用します。`query` は、フェッチサイズ 1024 などの既定値も
  設定していました。
- スクリプトを分割しても、先頭の `/*%…*/` ディレクティブはそのステートメントに付いたままです。
  後にステートメントがないディレクティブはエラーです。
- `GenerateDataInsertCommand` は、生成されたキーを同じ `insertSql` の後のステートメントに渡します。
  JDBCバッチのキーを返さないデータベースでは、そのような `insertSql` を1行ずつ実行します。
  1行分のステートメントの途中でコミットすることはなくなりました。
  `insertSql` の最後のステートメントに `generatedKeys=true` を付けるとエラーになります。
- `GenerateDataInsertCommand` は、MySQL で `startValueSql` の行をストリーミングしなくなりました。
  その間の挿入を Connector/J が拒否するためです。行がメモリに収まらない場合は、JDBC URL に
  `useCursorFetch=true` を追加してください。
- openGauss の `JSONB` 列は、`JSON` ではなく `JSONB` として読み込みます。
- `GeneratedKeyInfo.getCatalogName()` と `getSchemaName()` は削除しました。使われておらず、
  Spanner のドライバーでは読み取ると失敗するためです。
- Transform のモデルの行コメントにある `/*$ref*/` は、そのまま残ります。
- Java: `QueryNode` は `StatementNode` に、`OutputVariableNode.OutputMode` は `OutputMode` に変わりました。
  `ReplaceVariableNode.getLength()` と `getSqlKeywordCheck()` は削除しました。

## シーケンスとIDENTITYの次の値 {#sequence-and-identity-next-value}

`lastValue`と`identityLastValue`は、最後に発行した値ではなく、以前から次に発行する値を保持していました。
名前を`nextValue`と`identityNextValue`に変更しました。

- Java: `getLastValue`/`setLastValue`は`getNextValue`/`setNextValue`に、
  `getIdentityLastValue`/`setIdentityLastValue`は
  `getIdentityNextValue`/`setIdentityNextValue`に、`LastValueProperty`と
  `IdentityLastValueProperty`は`NextValueProperty`と
  `IdentityNextValueProperty`に、`SchemaProperties.LAST_VALUE`と
  `IDENTITY_LAST_VALUE`は`NEXT_VALUE`と`IDENTITY_NEXT_VALUE`になりました。
- Schema XMLには`nextValue`と`identityNextValue`を書き込みます。古い属性も同じ意味で読み込めます。
  保存済みXMLをテキストで比較すると、新しい名前が差分になります。
- HTMLドキュメントの列名は「Next Value」になりました。

SQL Server、MariaDB、SAP HANA、Vertica、Informix、Spanner、CockroachDBのCREATEは、既知の次の値を
捨てなくなりました。`START WITH`で、CockroachDBの定義の場合はその後の再起動で、次の値から開始します。
以前は`startValue`から、Oracleのように移行元が開始値を返さない場合は最小値から開始していました。
元の開始値で作成するには、先に`nextValue`を消去してください。Db2は変わりません。

PostgreSQL 10以降では、再起動後にまだ値を発行していないシーケンスやIDENTITYは再起動の値を、
未使用のものは開始値を読み取るようになりました。以前は値なしでした。SQL Server 2017以降の
未使用のシーケンスも開始値を読み取ります。

## シーケンスとIDENTITYのキャッシュサイズ {#sequence-and-identity-cache-size}

真偽値の`cache`(シーケンス)と`identityCache`(IDENTITY列)プロパティを削除しました。
設定は`cacheSize`と`identityCacheSize`だけで表します。

| 値 | 意味 |
| --- | --- |
| 指定なし(`null`) | データベースの既定値。CREATEはキャッシュ句を出力しません |
| `0` | キャッシュなし。`NOCACHE`、`NO CACHE`、またはPostgreSQLとCockroachDBでは`CACHE 1` |
| `n` | `CACHE n` |

`setCache(false)`と`setIdentityCache(false)`は`setCacheSize(0)`と
`setIdentityCacheSize(0)`に、`isCache()`はサイズの判定に置き換えてください。Schema XMLでは
`cache="false"`を`cacheSize="0"`に置き換えます。`cache="false"`または
`identityCache="false"`を読み込むと、キャッシュを黙って有効にせず、この置き換えを示して失敗します。
以前のバージョンが出力した`cache="true"`は既定値を示すだけなので、引き続き受け付けます。

リーダーはキャッシュなしのシーケンスに`0`を返すようになりました。DB2 LUW、H2、SAP HANA、
Vertica、PostgreSQL、CockroachDBではカタログの`CACHE 1`がキャッシュなしを意味し、`0`として
読み込みます。このため既定のPostgreSQLやCockroachDBのシーケンスは`0`になります。
サイズなしのSQL Server `CACHE`は指定なしとして読み込みます。Vertica
のIDENTITY列も同じ規則に従い、キャッシュ`1`を`0`として読み込み、
`identityCacheSize="0"`からはキャッシュ`1`を生成します。

サイズを指定しない場合に`NO CACHE`を生成しなくなりました。Db2 11.1のCREATEは
`NO CACHE`を出力せず、句を省略します。ALTERでサイズを指定なしに変える場合、Oracleは既定値の
`CACHE 20`、PostgreSQLは`CACHE 1`を出力し、SAP HANAはキャッシュを変更しません。
共通のファクトリ(H2とDuckDBが使用)、Db2、CockroachDBは失敗し、サイズの明示を求めます。

## Schemaモデル API の整理 {#schema-model-api-cleanup}

Schema XML の名前が変わります。古い名前を使う保存済み Schema XML は書き換えてください。
古い属性 `enable` や要素 `<includes>` を読むと、既定値(有効、付加列なし)で読み込む代わりに、
新しい名前を示すメッセージで失敗します。属性名は大文字と小文字を区別せずに照合するため、
`readonly` は引き続き `readOnly` として読まれます。

| 変更前 | 変更後 |
| --- | --- |
| 属性 `enable`（制約、索引、トリガー、イベント、マスク、システムバージョニング） | `enabled` |
| 属性 `readonly`（テーブル、ビュー、表領域、引数） | `readOnly` |
| 要素 `<includes>`（索引と一意制約の INCLUDE 列） | `<includedColumns>` |

同じ名前が `DbObject.toMap()` のキー、差分の変更プロパティのキー、HTML テンプレートの値
（`enabledCount`、`readOnlyCount`、`includedColumnsCount`）にも使われます。

`dev.sqlapp.data.schemas` の Java API の変更（別名はありません）:

| 変更前 | 変更後 |
| --- | --- |
| `EnableProperty.isEnable`, `setEnable`; `SchemaProperties.ENABLE` | `EnabledProperty.isEnabled`, `setEnabled`; `SchemaProperties.ENABLED` |
| `ReadonlyProperty.getReadonly`, `setReadonly`; `SchemaProperties.READONLY` | `ReadOnlyProperty.getReadOnly`, `setReadOnly`; `SchemaProperties.READ_ONLY` |
| `IncludeColumnsProperty`, `IncludeColumnsGetter`, `Index.getIncludes()`, `UniqueConstraint.getIncludes()` | `IncludedColumnsProperty`, `IncludedColumnsGetter`, `getIncludedColumns()` |
| `ISchemaProperty` | `SchemaModelProperty` |
| `Table.isPimaryKeyColumn`, `isAllPimaryKeyColumn` | `isPrimaryKeyColumn`, `isAllPrimaryKeyColumn` |
| `MigrationDataTest`, `MigrationModelUnitTest`, `MigrationTransformationTest` | `MigrationDataTestDefinition`, `MigrationModelUnitTestDefinition`, `MigrationTransformationTestDefinition`（YAML キーは変更なし） |
| `JoinProperty` | 削除（実装がありませんでした） |
| `SerializableFunction`, `SerializablePredicate`, `SerializableSupplier` | 削除。`java.util.function` を使います |

- `EqualsHandler.DEFAULT_INSTANCE` と `DefaultSchemaEqualsHandler.DEFAULT_INSTANCE`
  を削除しました。setter を呼ぶとプロセス内のすべての比較が変わったためです。比較ごとに
  `new DefaultSchemaEqualsHandler().setComparePartitions(true)` のようにハンドラーを作成します。
  `IncludeFilterEqualsHandler.EQUALS_NAME_HANDLER` と
  `ExcludeFilterEqualsHandler.EQUALS_WITHOUT_NAME_HANDLER` は public でなくなりました。
- 名前フィルター（`NamedObjectFilter`、`SchemaObjectFilter`、メタデータ読み込みのフィルター）は
  `*` だけをワイルドカードとして扱います。`$`、`.`、`+`、`(` などの文字はその文字自身に一致するため、
  `BIN$*` が Oracle のごみ箱の名前に一致するようになりました。名前の中で正規表現に頼っていたフィルターは
  書き換えが必要です。`new ObjectNameHolder("T*")` もワイルドカードを適用します。
- `Sortable.sort(Comparator)` の空のデフォルト実装はなくなりました。実装してください。`Catalog.sort` と
  `Schema.sort` は `Comparator<? super DbObject<?>>` を受け取ります。
  `RowCollection.sort(Comparator)` は行を並べ替えるようになりました（以前は何もしませんでした）。
- fluent な setter と並んで `void` を返していた setter はオブジェクトを返します:
  `setRowIteratorHandler`（`Catalog`、`Schema`、`Table` とそのコレクション。
  `RowIteratorHandlerProperty` は総称型になりました）、`setAddDbObjectFilter`、
  `Row.setParentRow`、`Rule.setTable`、`EqualsHandler.setReferenceEqualsPredicate`、
  `setValueEqualsPredicate`、`setEqualsLastPredicate`、
  `ExcludeFilterEqualsHandler.setExcludeProperties`。
- `loadXml(String)` と `loadXml(String, XmlReaderOptions)` を削除しました。文字列がファイルパス、
  クラスパスのリソース、URL のどれかを区別できなかったためです。`Path` か `File` を渡してください。
  `loadXml` は既存のオブジェクトに読み込みます。新しいオブジェクトは `SchemaUtils.readXml(Path)` が返します。
- `ColumnPredicate`、`TablePredicate`、`AddDbObjectPredicate`、`RowValueConverter` など
  `dev.sqlapp.data.schemas.function` のインタフェースは `Serializable` を継承しなくなりました。

Apache POI は sqlapp-core の API に含まれなくなり、sqlapp-core は POI を `implementation`
依存として宣言します。POI を使うコードは自分で依存を宣言してください。
`DataFormat.createWorkbook`、`createWorkBook`、`getObjectReader`、
`dev.sqlapp.data.schemas.rowiterator.ExcelUtils`、`dev.sqlapp.iterable.ExcelIterable`
は公開 API から削除しました。ワークブックは `DataFormat.createMapIterable` または
`createRowIteratorHandler` で読み込みます。コマンドが使うワークブックの補助メソッドは sqlapp-command の
`dev.sqlapp.data.db.command.util.ExcelUtils` にあります（`getFirstOrCreateSeet` は `getFirstOrCreateSheet`）。

XLSX のワークブックを読み込むとき、失敗後に Apache POI の zip bomb 判定の上限
（`ZipSecureFile.setMinInflateRatio`）をプロセス全体で下げる処理はなくなりました。エクスポートは日付セルごとに
新しいセルスタイルを書き込んでおり、日付セルがおよそ 2,000 個以上あるワークブックは zip bomb として拒否されていました。
日付は 1 つのスタイルを共有するようになりました。以前のバージョンでエクスポートしたワークブックは、エクスポートし直すよう
求めるメッセージで失敗します。

## 名前を変えた・削除したJava API {#renamed-and-removed-java-apis}

綴りの誤った識別子は別名を残さずに改名しました。呼び出し元とオーバーライドを更新してください。

| 変更前 | 変更後 |
| --- | --- |
| `Dialect.unQuote` | `Dialect.unquote` |
| `Dialect.supportsCascadeRistrict` | 削除しました。[未使用のDialectの機能フラグ](#unused-dialect-capability-flags)を参照してください |
| `DbDataType.getColumCreateDefinition`、`DbDataTypeCollection.getColumCreateDefinition` | `getColumnCreateDefinition` |
| `AbstractStaxElementHandler.callChilds`、`setChilds` | `callChildren`、`setChildren` |
| `NeedsEndNode.evalChilds` | `evalChildren` |
| `Table.writeXmlRowDatas` | `Table.writeRowsXml` |
| `StaxReader.nextFristStartElement` | `StaxReader.nextFirstStartElement` |
| `dev.sqlapp.util.Java8DateUtils` | `dev.sqlapp.util.JavaTimeUtils` |
| `PartitionFunction.PatitionFunctionValues` | `PartitionFunction.PartitionFunctionValues` |
| `DateUtils.truncateMilisecond`、`JavaTimeUtils.truncateMilisecond`、`MvelUtils.truncateMilisecond` | `truncateMillisecond` |

`SimpleBeanUtils.toTable`は、従来の`javax.persistence.*`と`javax.validation.constraints.*`では
なく、Jakarta Persistence(`jakarta.persistence.*`)とJakarta Validation
(`jakarta.validation.constraints.*`)のアノテーションを読むようになりました。`sqlapp-core`は
`jakarta.persistence:jakarta.persistence-api:3.2.0`と
`jakarta.validation:jakarta.validation-api:3.1.1`に依存します。`SimpleBeanUtils.toTable`に渡す
エンティティクラスのアノテーションをJakartaのものに変えてください。

非推奨のメンバーを削除しました: `StringUtils.snakeToCamelCase`と
`camelToSnakeCase`(`snakeToCamel`と`camelToSnake`を使います)、
`CachedMvelEvaluator.addPackageImports`(`addPackageImport`を使います)、
`DialectHolder.oracle23cDialect`(`oracle23aiDialect`を使います)、
`AbstractTask.getClassLoaderInstance`(`getClassLoaderCache()`を使います)、および未使用の
`SybaseForeignKeyConstraintReader.getSqlSqlNode`です。

`CommandException`、`InvalidFileTypeException`、`InvalidValueException`は、sqlapp-coreの
`dev.sqlapp.exceptions`からsqlapp-commandの`dev.sqlapp.data.db.command.exceptions`へ移りました。
未使用の`InvalidFontNameException`は削除しました。`SqlappDataConversionException`は
`SqlappException`を継承するようになったため、`catch (SqlappException e)`のブロックで変換の失敗も捕捉されます。

### Dialectの識別子とスクリプトの規則 {#dialect-identifier-and-script-rules}

識別子の引用とSQLスクリプトの処理を、`Dialect`から、各Dialectがファクトリメソッドで一度だけ作る
2つのオブジェクトへ移しました。

- `IdentifierSyntax`: `Dialect.getIdentifierSyntax()`で取得し、
  `protected IdentifierSyntax createIdentifierSyntax()`で作ります。引用符や大文字小文字が異なるDialectは、
  `new IdentifierSyntax('[', ']', DefaultCase.NonConvert, true)`のようにコンストラクタへ渡し、
  引用の規則が異なる場合だけサブクラスを作ります。
- `SqlScriptSyntax`: `Dialect.getSqlScriptSyntax()`で取得し、
  `protected SqlScriptSyntax createSqlScriptSyntax()`で作ります。独自の分割処理を持つDialectは
  `new SqlScriptSyntax(this, () -> new MySplitter(this))`のように渡し、区切り文字の切り替えや
  スクリプトの出力が異なる場合はサブクラスを作ります。

`Dialect.quote`、`quoteIdentifier`、`unquote`、`getObjectFullName`、`createSqlSplitter`は残り、
`final`になりました。これらはこのオブジェクトへ委譲します。そのほかの呼び出し元とすべてのオーバーライドを
更新してください。

| 変更前 | 変更後 |
| --- | --- |
| `Dialect.getOpenQuote`、`getCloseQuote`、`getDefaultCase`、`storesMixedCaseIdentifiers`、`needQuote`、`isQuoted`、`nativeCaseString` | `dialect.getIdentifierSyntax()`の同名メソッド |
| `Dialect`でのこれらのメソッド、`doQuote`、`quote`、`unquote`、`getObjectFullName`のオーバーライド | `createIdentifierSyntax()`のオーバーライド |
| `Dialect.storesLowerCaseIdentifiers` | 削除しました。`getDefaultCase()`が`LowerCase`のとき、`nativeCaseString`が引用されていない名前を小文字にします |
| `Dialect.setChangeAndResetSqlDelimiter`、`createSqlDelimiter`、`toText`、`toTextFromSqlOperation` | `dialect.getSqlScriptSyntax()`の同名メソッド |
| `Dialect`でのこれらのメソッドまたは`createSqlSplitter`のオーバーライド | `createSqlScriptSyntax()`のオーバーライド |
| `Dialect.getDelimiter`、`isSqlComment` | `SqlScriptSyntax.getDelimiter`(protected、static)。未使用の`isSqlComment`は削除しました |

生成されるSQL、引用、スクリプトのテキストは変わりません。

### Dialectのリテラルの規則 {#dialect-literal-rules}

SQLのリテラルを`Dialect`から`LiteralSyntax`へ移しました。`Dialect.getLiteralSyntax()`で取得し、
`protected LiteralSyntax createLiteralSyntax()`で作ります。文字列リテラルのバックスラッシュを通常の文字として
扱うDialectは`new LiteralSyntax(this, LiteralSyntax.Backslash.ORDINARY)`を渡します。既定の
`LiteralSyntax.Backslash.REJECTED`は、これまでどおりそのような値を拒否します。エスケープが異なるDialectや、
型ごとに列の値の出力が異なるDialectは`LiteralSyntax`のサブクラスを作ります。後のバージョンは、
`Postgres190`が`PostgresLiteralSyntax`を継承するように、前のバージョンのクラスを継承します。

`Dialect.toStringLiteral`と`getSqlValueDefinition`は残り、`final`になりました。これらのオーバーライドは
`createLiteralSyntax()`へ移してください。`toStandardStringLiteral`と`checkStringLiteral`は
`LiteralSyntax`のprotected staticメソッドになりました。生成されるリテラルは変わりません。

### 未使用のDialectの機能フラグ {#unused-dialect-capability-flags}

sqlappのどのコードも読んでいなかった`Dialect`の16個のフラグを、そのオーバーライドとともに削除しました:
`supportsWith`、`supportsWithRecursive`、`supportsLimit`、`supportsTop`、`supportsRownum`、`supportsSchema`、
`supportsCascadeDelete`、`supportsCascadeUpdate`、`supportsCascadeRestrict`、`supportsDefaultValueFunction`、
`supportsFunctionOverload`、`supportsProcedureOverload`、`supportsIndexNameTableScope`、
`supportsColumnSequence`、`supportsBatchExecuteResult`、`supportsBatchUpdateCount`。
これらのオーバーライドと呼び出しを削除してください。代わりに次を使います。

| 削除したもの | 使うもの |
| --- | --- |
| `supportsCascadeDelete`、`supportsCascadeUpdate`、`supportsCascadeRestrict` | `supportsRuleOnDelete(CascadeRule)`、`supportsRuleOnUpdate(CascadeRule)` |
| `supportsLimit`、`supportsTop`、`supportsRownum` | `supportsLimitOffset`、`supportsStandardOffsetFetchRows`と、Dialectの`SELECT_FOR_APP`ファクトリー(`AbstractSelectForAppFactory`) |
| `supportsDefaultValueFunction` | `getDefaultExpressionSupport()` |

`SqliteVersions.Sqlite383`と`DialectHolder.sqlite383`は`supportsWith`のためだけにあったため削除しました。
SQLite 3.8.3から3.8.7は`Sqlite382`に解決されます。生成されるSQLと読み取るメタデータは変わりません。

### bulk、移行、Transform、スナップショットのパッケージ {#bulk-migration-transform-and-snapshot-packages}

`dev.sqlapp.jdbc.bulk`には一括INSERTとUPSERT(`BulkInsert*`、`BulkUpsert*`、`BulkOption`、
`StagedBulkUpsert`、`StagingBulkUpsertExecutor`、`JdbcBatchBulkInsertExecutor`、`GeneratedKeyCounter*`)が
残ります。その他のクラスは名前を変えずに移動しました。

| クラス | 新しいパッケージ |
| --- | --- |
| `BulkMigration*`、`ChunkedBulkMigration*`とそのストア、リスナー、ライフサイクル。`AtomicTableReplacementProvider`、`TablePublicationProvider` | `dev.sqlapp.jdbc.bulk.migration` |
| `MigrationModel*`、`AbstractMigrationModelExecutor`(Transform) | `dev.sqlapp.jdbc.transform` |
| `*MigrationSnapshot*`(SCD2スナップショット) | `dev.sqlapp.jdbc.snapshot` |

importを更新し、独自のプロバイダーの`META-INF/services`ファイルの名前を変えてください。たとえば
`dev.sqlapp.jdbc.bulk.MigrationModelExecutorProvider`は`dev.sqlapp.jdbc.transform.MigrationModelExecutorProvider`
になります。古い名前のプロバイダーファイルは見つからなくなります。`BulkUpsertTransaction.hasCompletionFailure`は
publicになりました。

## sqlapp-coreのテキストファイル、ログ、デスクトップAPI {#text-files-logging-and-desktop-apis-in-sqlapp-core}

- univocity-parsersはsqlapp-coreのAPIではなくなり、依存するプロジェクトのコンパイルクラスパスにも入りません。
  `CsvParser`、`TsvParser`、`CsvWriter`、`TsvWriter`は`dev.sqlapp.util.file`の`Consumer<CsvParserSettings>`などを
  受け取ります。これらの型にはsqlappが使う設定だけがあります。`settings.getFormat().setDelimiter(c)`と
  `setLineSeparator(s)`は`settings.setDelimiter(c)`と`settings.setLineSeparator(s)`に、
  `setLineSeparatorDetectionEnabled`と`setCommentProcessingEnabled`は`setLineSeparatorDetection`と
  `setCommentProcessing`に置き換えます。列の選択、ヘッダーの抽出、univocityの`Record`
  (`AbstractFileParser`の`parseNextRecord`、`readAllRecord`)は削除しました。パーサーは常に呼び出し元のスレッドで
  読みます。univocityを直接使うプロジェクトは自分で依存を宣言してください。
- `FixedWidthParser`、`FixedWidthWriter`、`FileType.FIXED_WIDTH`を削除しました。univocityの列設定が必要でした。
  `FixedByteLengthParser`と`FixedByteLengthWriter`を使ってください。
- `FileType.createParser`と`createWriter`、`FileType`を受け取る`TextFileReader`と`TextFileWriter`のコンストラクターは
  設定のコールバックを受け取らなくなりました。`AbstractFileParser`と`AbstractFileWriter`には型パラメーターがありません。
- 転送ジョブのファイルの読み込み(`TransferCsvSource`)は、quoted値の中のエスケープされていない引用符をエラーにし、
  `#`で始まる行をデータとして読むようになりました。sqlappが書き出すファイルには影響しません。
- sqlapp-coreは`log4j-api`にだけ依存します。`log4j-core`と`log4j-jcl`は推移的に入らなくなったので、
  アプリケーションにLog4jのバックエンドを追加してください。[Log4j 2 構成](logging-and-diagnostics.md#log4j-2-configuration)を
  参照してください。Gradleプラグインとデスクトップアプリケーションはlog4j-coreを含みます。
- `FontUtils`はsqlapp-coreの`dev.sqlapp.util`からsqlapp-commandの`dev.sqlapp.data.db.command.util`へ移りました。
  `Point.toJava2D()`を削除し、`PointConverter`は`java.awt.Point`を受け付けなくなりました。sqlapp-coreは
  `java.desktop`を使わなくなりました。

## Java シリアライズ {#java-serialization}

Schema モデル(`DbCommonObject` と、Catalog、Table、Column、Row、各コレクション型、差分、`DbInfo`、`TypeStructure`)は `java.io.Serializable` を実装しなくなりました。`ObjectOutputStream` に書き込むと `NotSerializableException` がスローされます。`Dialect`、`VersionResolver`、`DbDataType`、`DbDataTypeCollection`、JDBC の型ハンドラー、`ReaderOptions`、`TableOptions`、`SqlNodeCache`、`BindParameter`、`SqlParameterCollection`、`Node`、`ParametersContext`、`ThreadContext`、`BulkUpsertDuplicateRowSelector`、`AbstractSqlBuilder`、文字列とハッシュのビルダー、`dev.sqlapp.util.iterator` のイテレーターも `java.io.Serializable` を実装しなくなりました。スキーマは Schema XML で保存し、`clone()` で複製してください。フィルタなしでデシリアライズしていた `BinaryUtils.toObject`、`BinaryUtils.toBinary(Object)`、`FileUtils.readObject`、`FileUtils.writeObject`、`CommonUtils.copy` を削除しました。バイナリコンバーターは、バイト配列、Blob、文字列、ストリーム、UUID、long、配列以外の値を、Java シリアライズのストリームとして保存せずに拒否します。

## 間隔値 {#interval-values}

可変クラス `dev.sqlapp.data.interval.Interval`、その 14 個の修飾子サブクラス(`IntervalYear` ... `IntervalMinuteToSecond`)、`LegacyIntervalSupport`、`Interval*Converter` と `Interval*ArrayConverter` クラス、および HSQL の間隔コンバーターを削除しました。すべての `INTERVAL*` DataType は不変の `IntervalValue` を返します。これは `java.time.temporal.TemporalAmount` でもあるため、`interval.add(temporal)` は `temporal.plus(value)` に置き換え、`Iterators.range` には `IntervalValue` のステップを渡してください。CSV、TSV、JSON、XML のデータファイルの間隔列は `P14M` のような sqlapp の正規テキストで書き込まれます。以前のテキスト形式も引き続き読み取れます。[従来 API の削除](data/interval-values.md#legacy-api-removal) を参照してください。

## モジュール名 {#module-names}

sqlapp の jar は自動モジュールです。コンパイルされていなかった `module-info.java` を削除し、すべての jar に成果物名から導いた `Automatic-Module-Name` を付けました(`sqlapp-core-db2` は `dev.sqlapp.core.db2`、`sqlapp-elk-svg` は `dev.sqlapp.elk.svg`)。既存の名前 `dev.sqlapp.core`、`dev.sqlapp.command`、`dev.sqlapp.gradle.plugin`、`dev.sqlapp.jdbc`、`dev.sqlapp.jdbc.spring`、`dev.sqlapp.jdbc.spring.boot` は変わりません。サービスは `META-INF/services` だけで登録します。

## 従来の Graphviz レンダラーの削除 {#legacy-graphviz-renderer-removal}

レガシー `sqlapp-graphviz` モジュールはこのソース ツリーから削除され、ビルドまたは公開されなくなります。 `dev.sqlapp.graphviz` をインポートするアプリケーションは、レンダリング コードを `sqlapp-elk-svg` に移行する必要があります。 ELK API はドロップイン交換品ではありません。現在の HTML ドキュメントと ER ダイアグラム コマンドはすでに ELK を使用しており、レンダラー構成を変更する必要はありません。以前に公開された Graphviz 成果物は、この変更によって削除されません。

## 1。現在の入力を記録する {#1-record-the-current-inputs}

バージョンを変更する前に、次のことを記録してください。

- 現在の sqlapp プラグインとモジュールのバージョン。
- Java および Gradle または Maven バージョン。
- データベース製品と正確なサーバーのバージョン。
- JDBC ドライバーの座標と解決されたバージョン。
- 解決された sqlapp Dialectクラス。
- 関連するタスクまたはコマンドの構成。そして
- 現在のバージョンのレビュー済み Schema XML スナップショット。

資格情報と行データをレコードに含めないでください。メタデータのみのベースラインの場合は、`dumpRows = false` を使用してエクスポートします。 Schema スナップショットは、宣言された依存関係だけでなく、現在のメタデータリーダーが理解した内容をキャプチャします。

## 2。すべての sqlapp バージョンを揃える {#2-align-every-sqlapp-version}

Gradle プラグイン、コア、コマンド、レンダラー、テスト サポート、およびDialect成果物には 1 つのバージョンを使用します。

```groovy
plugins {
    id 'dev.sqlapp.db' version '<sqlapp-version>'
}

def sqlappVersion = '<sqlapp-version>'

dependencies {
    implementation "dev.sqlapp:sqlapp-core:${sqlappVersion}"
    runtimeOnly "dev.sqlapp:sqlapp-core-postgres:${sqlappVersion}"
}
```

Gradle の `plugins` ブロックには、リテラルまたは設定で提供されるプラグイン バージョンが必要なので、依存関係プロパティと視覚的に一致するようにしてください。

```xml
<properties>
  <sqlapp.version>YOUR_SQLAPP_VERSION</sqlapp.version>
</properties>
```

すべての Maven sqlapp 依存関係に `${sqlapp.version}` を使用します。 sqlapp は現在 BOM を提供していないため、共有プロパティにより、古いDialectまたはコマンド JAR がランタイム クラスパスに残ることが防止されます。

## 3。 JDBC ドライバーの決定を明示的に保つ {#3-keep-the-jdbc-driver-decision-explicit}

Dialectの現在の推移的な依存関係に黙ってドライバーを選択させるのではなく、ドライバーを直接宣言します。同じ変更でドライバーをアップグレードするかどうかを決定します。

機密性の高いデータベースの場合は、個別に検証することを検討してください。

1. 新しい sqlapp と既存のドライバー。
2. 既存の sqlapp と新しいドライバー。そして
3. 最終的な結合バージョン。

[互換性マトリックス](compatibility.md) は、リポジトリ テストで使用されるバージョンを記録します。これは証拠であり、別の環境に対する自動的な保証ではありません。

## 4。依存関係の解決を検査する {#4-inspect-dependency-resolution}

Gradle:

```shell
./gradlew dependencies --configuration runtimeClasspath
./gradlew dependencyInsight --dependency sqlapp-core --configuration runtimeClasspath
```

Maven:

```shell
./mvnw dependency:tree "-Dincludes=dev.sqlapp:*"
```

sqlapp バージョンが 1 つ選択されていること、および目的のDialectとドライバーが存在することを確認します。パッケージ化されたアプリケーションとコンパイル クラスパスを確認してください。Dialectは、サービス記述子を通じて実行時に検出されます。

## 5。データを変更せずに検証する {#5-verify-without-changing-data}

読み取り専用またはファイル専用の操作から始めます。

1. ビルド構成をコンパイルし、依存関係を解決します。
2. 使い捨てデータベースまたは認可された非実稼働データベースに接続します。
3. 解決されたDialectを確認します。
4. `dumpRows = false` を使用してメタデータをエクスポートします。そして
5. 実行せずに、保存したXMLからHTMLまたはSQLを生成します。

移行、SQL の実行、インポート、修復、または一括ロードのタスクから検証を開始しないでください。

## 6。 Schema XML を比較 {#6-compare-schema-xml}

同一のフィルターを使用して、古いバージョンと新しいバージョンの同じデータベースをエクスポートします。 `verification/old/Catalog.xml` と `verification/new/Catalog.xml` など、出力を別々にしておきます。

以下の変更を確認します。

- カタログ、スキーマ、テーブル、および列の ID。
- 型、長さ、精度、スケール、および NULL 可能性。
- 主制約、一意制約、外部キー制約、およびチェック制約。
- インデックス、シーケンス、デフォルト、生成された値。
- ビュー、ルーチン、Dialect固有のオブジェクト。そして
- オフラインのDialect選択に使用される製品メタデータ。

書式設定や順序付けにより、大きなテキストの差分が作成される可能性があります。スキーマ比較またはターゲット オブジェクト検査を使用して、セマンティックな変更をシリアル化順序から分離します。メタデータの改善により、表現が合法的に変更される可能性があります。新しいモデルが意図したオブジェクトを正しく文書化または再作成できることを確認します。

## 7。生成された SQL を確認する {#7-review-generated-sql}

新しい空のディレクトリに SQL を生成します。メインテーブル DDL の前後のステートメントを含め、すべての `SqlOperation` を比較します。

識別子の引用、型マッピング、デフォルト、生成された値、アイデンティティ/シーケンスの動作、制約、インデックス、ベンダー句、トランザクション操作、およびDialectにファクトリがないためにステートメントが存在しないことを確認します。

最初に結果を使い捨てデータベースにのみ適用し、次にそのメタデータを読み取って、目的のモデルと比較します。

## 8。データベース変更ワークフローの検証 {#8-verify-database-changing-workflows}

移行、インポート、同期、ローダー、および一括操作については、成功と強制失敗の両方をテストします。確認します:

- トランザクション境界と部分的なコミット。
- 動作を再試行して再開します。
- チェックポイント、リース、フィンガープリント、および承認の検証。
- ロールバックまたは復元動作。
- 意図的な再実行のべき等性。そして
- 成功後と失敗後のレポート。

互換性がテストで証明されることを目的としている場合を除き、古いチェックポイントや承認を新しいバージョンのテストにコピーしないでください。

## 9。レビュー済みのベースラインを意図的に更新する {#9-update-reviewed-baselines-deliberately}

コミットされた Schema XML、生成された SQL、または承認成果物は、セマンティックな変更が理解された後にのみ置き換えてください。レビューのために古い成果物をソース履歴に保存します。

新しいメタデータのエクスポートを運用移行に自動的にフィードしないでください。新しいメタデータ、レビュー済みの望ましい状態、生成された計画、および実行の承認を別の段階として保持します。

## ロールバック計画 {#rollback-plan}

以前に固定された座標、レビュー済みの XML および SQL、アプリケーション 成果物、移行レポート、データベースのバックアップ/復元手順を保持します。アプリケーションの依存関係をロールバックしても、DDL や移行されたデータは元に戻りません。データベースのロールバックは個別に設計および検証する必要があります。

## アップグレードのチェックリスト {#upgrade-checklist}

- [ ] Java およびビルドツールのバージョンは、新しいベースラインを満たしています。
- [ ] すべての sqlapp 成果物は 1 つのバージョンに解決されます。
- [ ] JDBC ドライバーのバージョンは明示的です。
- [ ] 予期されるDialectは、ターゲット サーバーのメタデータから解決されます。
- [ ] 新旧Schema XMLを比較してみました。
- [ ] 生成された SQL は使い捨てデータベースでレビューされました。
- [ ] 出力は別のディレクトリに書き込まれました。
- [ ] 成功、失敗、および再実行の動作がテストされました。
- [ ] 認証情報と実稼働行データが成果物に存在しません。
- [ ] アプリケーションとデータベースのロールバック手順の準備が完了しました。

サポートの詳細については、[公開された成果物](artifacts.md)、[互換性](compatibility.md)、および [ロギングと診断](logging-and-diagnostics.md) を参照してください。
