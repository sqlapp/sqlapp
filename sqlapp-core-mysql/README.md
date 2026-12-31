# MySQL dialect

## General InnoDB tablespaces

MySQL 5.7.6+ reads general InnoDB tablespaces and their single datafile and has
object-level CREATE/DROP factories for TableSpace. The common entry point uses
server defaults and an explicit path:

```java
MySqlTableSpaces.create(connection, "app_space", "app_space.ibd");
MySqlTableSpaces.drop(connection, "app_space");
```

For replay, pass a TableSpace read by
`dialect.getCatalogReader().getTableSpaceReader().getAll(connection)` to
`MySqlTableSpaces.create(connection, tableSpace)`. It composes the same SQL
factories as offline generation and returns the executed SqlOperation list.
The connection must use Connector/J, autocommit, no active transaction and
utf8mb4 client/connection encodings. DDL implicitly commits; failures propagate.
The input model and session settings are preserved.

General tablespaces are server-wide rather than schema-owned; schema filters
do not restrict this list. The reader joins the InnoDB tablespace and datafile
catalogs in one query,
requires PROCESS, and preserves case-sensitive names even with
lower_case_table_names=1. Permission and catalog errors fail explicitly.
System, dictionary, Undo, temporary and file-per-table spaces are excluded.
The 5.7.6–8.0.2 reader uses INNODB_SYS_TABLESPACES/INNODB_SYS_DATAFILES;
8.0.3+ uses INNODB_TABLESPACES/INNODB_DATAFILES. The path and ENGINE=InnoDB,
PAGE_SIZE, FILE_BLOCK_SIZE, ENCRYPTION and AUTOEXTEND_SIZE specifics survive
Schema XML. FILE_BLOCK_SIZE comes from the compressed page size when present,
otherwise the InnoDB page size, rather than the filesystem block size.

CREATE/DROP requires CREATE TABLESPACE. DROP keeps ENGINE=InnoDB on 5.7;
8.x+ resolves the engine from the dictionary and omits the clause removed in
newer servers. General-space encryption is supported
from 8.0.13; growth increments from 8.0.23 (zero means server growth policy,
positive values are multiples of 4 MiB). Older readers record the known legacy
unencrypted/default-growth behavior and older factories omit those default
clauses; unsupported nondefault requests fail. An omitted encryption setting
uses the target server policy. Encryption needs an already configured keyring
and, depending on server policy, TABLE_ENCRYPTION_ADMIN; this API does not
configure keys or change server security settings.

Recreation creates an empty tablespace, not a physical backup or data import.
Inspect/rebind the datafile path for the target before execution; it must end in
.ibd, use forward slashes (including Windows), and be acceptable to the server's
file/path policy. Existing files are not overwritten by this API. Source
PAGE_SIZE must match target innodb_page_size; the connection API checks this,
and offline callers must check it before executing generated SQL. Exactly one
explicit datafile is required. Compact Schema XML may store its explicit path
only in the file name when name and filePath are identical; the factory accepts
that representation. Unknown or unsupported options fail rather than
being discarded. DROP of a nonempty or missing tablespace fails without moving
or dropping member tables. Table-to-tablespace metadata/placement and ALTER
TABLESPACE are outside this extension; recreating table placement still needs
explicit vendor DDL. There is no new shared Schema XML or YAML format, task,
dependency or inherited enablement for Aurora MySQL, MariaDB, TiDB or OceanBase.

Version rules follow the vendor documentation for
[CREATE TABLESPACE](https://dev.mysql.com/doc/refman/8.0/en/create-tablespace.html)
[DROP TABLESPACE](https://dev.mysql.com/doc/refman/8.4/en/drop-tablespace.html),
and [growth increments](https://dev.mysql.com/doc/refman/8.0/en/innodb-tablespace-autoextend-size.html).
See [recorded verification](../docs/compatibility.md#mysql-general-tablespace-verification).

## Verified table replacement

MySQL 8.0.3+ supports verified per-table replacement in the existing JDBC_DIRECT
transfer workflow. Require existing permanent, unpartitioned InnoDB targets in
one schema and select a default database in the target JDBC URL for checkpoints:

```yaml
targetPreparation: TABLE_REPLACE
schemaMode: REQUIRE_EXISTING
verify: true
```

The standard transfer entry point reviews original and random stage names,
clones native definitions with CREATE TABLE LIKE, copies and verifies all stages,
then exchanges each target/stage pair using one three-leg RENAME TABLE. Old rows
remain under the stage name until all tables publish successfully. Cleanup checks
the recorded object ID. Views and native privileges bound to the target name
continue to refer to that name. STAGED_REPLACE retains its transactional semantics.

InnoDB IDs and canonical native CREATE definitions are checked before/after
publication. Fingerprints exclude only the table name and dynamic AUTO_INCREMENT
counter; columns, indexes, generated expressions, defaults and table options remain
checked. SHOW CREATE temporarily uses fixed SQL mode, quoting and UTC, restoring
the caller's settings even after failure. Metadata-lock waits for mutating DDL are
limited to five seconds and restored. Native account/DDL errors are not ignored.

System schemas, incoming/outgoing foreign keys, triggers, CHECK constraints, partitioned tables,
views as targets, session temporary shadows and other engines are rejected.
CHECK constraints are excluded because MySQL CREATE TABLE LIKE regenerates their
schema-unique names; this feature does not silently rename or remove constraints.
ASCII, quoted punctuation, Japanese/uncased Unicode and reserved filename suffixes
are supported. Compressed case-mapped InnoDB identifiers, such as accented Latin,
Greek or Cyrillic names, are not yet supported and fail explicitly.

Use Connector/J and a UTF-8/utf8mb4 connection. A pool/wrapper must support
JdbcConnection unwrapping: native protocol state is checked before any SQL so an
explicit START TRANSACTION or XA transaction cannot be implicitly committed.
Auto-commit must be enabled and no transaction may be active. No Performance
Schema transaction instrumentation or extra transaction-query privileges are needed.
PROCESS and directly granted SELECT/TRIGGER visibility at global/schema/table
scope are required; role-only visibility cannot be established. Normal CREATE,
ALTER, DROP and INSERT grants must cover the schema and random stage names.

Permission, object and dependency checks are batched. Existing objects use ten
fixed read queries plus one SHOW CREATE per table; the per-object exception is
necessary because no bulk query supplies complete native DDL and detects session
temporary shadows. No query is added per column or index.

Publication is atomic per table, not across the job. Pin one server and stop or
coordinate external writes and DDL from review through cleanup. Cooperative locks
do not fence arbitrary writers/DDL; ID/DDL checks are optimistic, not compare-and-swap.
Keep publication-state.json and the returned per-table Outcome. Copy/verification
failure leaves targets untouched and stages retained. Failure after publication
starts can leave a partial or uncertain result; inspect both names/IDs and journal
before a fresh review/retry. There is no automatic failure cleanup or whole-job
rollback. Crash, replication, failover and managed derived products need separate
qualification. MariaDB keeps its own provider; Aurora MySQL, TiDB and OceanBase
are not enabled. Shared interfaces, Schema XML and YAML formats are unchanged.

Docker verification on 2026-12-31 passed with Connector/J 26.10.0 on MySQL
8.0.11, 8.0.46, 8.4.13 and 9.7.4, plus lower_case_table_names=1 on 8.4.13
and rejection on 5.7.44. High-level transfer, copy-failure retention and lost
publication acknowledgments with retained UNCERTAIN journal/IDs were
verified on 8.0.11, 8.0.46 and 9.7.4. Exact 8.0.3 is unit/resolver coverage only.

The 8.0.3 dialect boundary is explicit, including numeric TINYINT(1) variants.
Older 8.0.0–8.0.2 and offline 8.0 without a patch number do not enable publication.
See [atomic DDL](https://dev.mysql.com/doc/refman/8.0/en/atomic-ddl.html),
[RENAME TABLE](https://dev.mysql.com/doc/refman/8.4/en/rename-table.html) and
[CREATE TABLE LIKE](https://dev.mysql.com/doc/refman/8.4/en/create-table-like.html).

## Explicit index maintenance

MySQL 5.7+ supports the existing planMaintenance/applyMaintenance entry points
with explicit tables and strategy REBUILD. One permanent, unpartitioned InnoDB
table is rebuilt once, without estimating fragmentation or changing index
definitions. Online execution explicitly requests INPLACE/NONE and never falls
back to stronger locks; offline execution needs INDEX_REBUILD_OFFLINE.
PROCESS and effective ALTER/CREATE/INSERT privileges are required. Temporary
shadows, other engines and unsupported identifier encodings are refused.
5.7 and 8.0+ use their own InnoDB catalogs; existing newer session behavior is
preserved. DDL commits independently and optimistic IDs/run locks require
external DDL coordination. Aurora MySQL/TiDB/OceanBase are not enabled.
See [policy, scope, identifiers, permissions and recovery limits](../docs/gradle-plugin/index-maintenance.md#mysql).

## User creation and deletion

MySQL 5.6.4+ has object-level CREATE/DROP factories for `User`. The common
entry points are `MySqlUsers.create(connection, user)` and
`MySqlUsers.drop(connection, user)` in
`dev.sqlapp.data.db.dialect.mysql.util`. They resolve the actual server dialect
and session SQL mode, execute the shared factories and return their operations.
Use a UTF-8 JDBC connection with character_set_client and
character_set_connection set to utf8mb4. Session settings and the input object
are unchanged. Account DDL implicitly commits; it is not transactionally undone
with application data. Duplicate creation, missing accounts and permission
failures propagate instead of being hidden by IF EXISTS/IF NOT EXISTS.

```java
User user = new User(MySqlAccount.name("application", "%"))
    .setPassword(runtimePassword);
MySqlUsers.create(connection, user);
// Supply runtimePassword from the application's credential provider.
// MySqlUsers.drop(connection, new User(user.getName()));
```

Both user and host must be explicit; backtick quoting preserves apostrophes,
backticks, backslashes, Unicode and anonymous accounts. Host-specific accounts
remain distinct. CREATE requires an explicit nonempty runtime password through
`User.setPassword`; it uses IDENTIFIED BY and the server's default authentication
plugin rather than hardcoding mysql_native_password. Server password policy and
authentication configuration still apply. It does not recreate external
authentication, account locks, expiry, admin/default-schema options or plugin
configuration: unsupported requested options fail and require separate explicit
DDL. Required privileges are CREATE USER (or the server's corresponding mysql
system-schema privileges); read-only configurations can require additional
administrative privileges. Metadata reading still needs SELECT on mysql.user.

For offline generation use the existing SQL factory registry. If the password
contains a backslash, set `user.getSpecifics().put("mysql_sql_mode", targetSqlMode)`
to the exact execution session mode, including an empty string when appropriate;
there is no safe mode to guess. Use the same mode and UTF-8 connection at replay.
The high-level API resolves that value automatically. Generated/returned SQL
contains plaintext credentials: do not log it, place it in Schema XML, source
control or ordinary migration artifacts. Metadata readers do not retrieve
passwords; default XML and toString omit credentials. A metadata/XML round trip
needs fresh runtime credentials before CREATE; grants are separate operations.
MySQL accounts and roles share a namespace, so the user reader does not claim
to distinguish every locked/expired account from a role.

This capability is enabled only for MySQL. MariaDB and TiDB keep their own
factories; Aurora MySQL and OceanBase do not inherit this implementation.
Docker verified 5.6.51, 5.7.44, 8.0.46, 8.4.13 and 9.7.4 on 2026-12-31,
using Connector/J 26.10.0 in owned disposable containers;
5.6.4 itself is covered by resolver/unit tests, not an exact-version container.
See [CREATE USER](https://dev.mysql.com/doc/refman/8.4/en/create-user.html) and
[native authentication changes](https://dev.mysql.com/doc/refman/8.4/en/native-pluggable-authentication.html).

## Transform models

MySQL 8.0.19+ has a `MigrationModelExecutor` provider for VIEW, TABLE and
INCREMENTAL. Add this module at runtime and use the existing
`executeMigrationModels`, `ExecuteMigrationModelsCommand`, `MigrationModelRunner`
or `runMigrationPipeline` entry point. This module already depends on Connector/J.
No new mandatory YAML property or engine selector is added. Older MySQL Dialects
retain their existing behavior but do not resolve a Transform executor. MariaDB
and Aurora MySQL are separate products and are not implicitly enabled.

Select a default database in the JDBC URL, for example:

```text
jdbc:mysql://localhost:3306/work?connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true
```

The session must use `time_zone='+00:00'`, `character_set_connection=utf8mb4`,
`innodb_strict_mode`, STRICT_TRANS_TABLES or STRICT_ALL_TABLES, NO_ZERO_DATE,
NO_ZERO_IN_DATE, ERROR_FOR_DIVISION_BY_ZERO and NO_ENGINE_SUBSTITUTION. Missing
conditions fail with an actionable error; the executor does not change session
settings to guess transaction or conversion guarantees. Databases and inputs
must already exist. `schema` means a MySQL database. Database names containing
backticks are unsupported. Identifiers must fit 64 characters.

Schema metadata records `lower_case_table_names`: mode 0 preserves case-sensitive
table identity; modes 1 and 2 resolve table aliases without case sensitivity.
PUBLISH uses that captured policy and still rejects ambiguous selections.

```yaml
sources:
  - name: orders
    table: raw_orders
models:
  - name: clean_orders
    materialized: incremental
    columns:
      - {name: id, type: INT}
      - {name: amount, type: "DECIMAL(12,2)"}
    primaryKey: [id]
    query: SELECT id, amount FROM /*$source*/orders
```

The example reads the complete source on each build. Optional `isIncremental`
template branches can select a reviewed delta. Model SQL uses MySQL syntax;
arbitrary SELECT statements are not translated between products. File sources
must be loaded first. VIEW parameters remain unsupported; TABLE/INCREMENTAL
accept existing sqlapp parameters. Unit-test fixtures use UNION ALL and UTF-8
hex literals, independent of NO_BACKSLASH_ESCAPES.

### Builds and ownership

TABLE replaces all rows of its managed InnoDB output. INCREMENTAL inserts and
updates by the complete declared PK, preserving rows absent from the delta.
Composite keys, key-only models and empty deltas use the same configuration.
Deletion propagation is not implied. Full refresh replaces all rows and lineage;
it does not change an existing schema or PK. Existing table identity and dependent
views remain intact. A schema/PK mismatch requires preserving or moving the
output aside through a separate reviewed operation before recreating it.

A SELECT is evaluated once into a private InnoDB temporary stage with an internal
row ordinal. The same rows are inserted into a typed stage, checked against
their original values and published. The ordinal is not an output column.
Implicit rounding, truncation, invalid conversion, character/binary changes,
NULL keys, duplicate keys and database warnings fail before target row changes.
Intentional conversions belong in user-authored SQL. Output column definitions
use the canonical Schema model and MySQL SQL factories.

Declared scalar types include signed/unsigned integer types, DECIMAL/NUMERIC,
REAL/DOUBLE, BOOLEAN, CHAR/VARCHAR/NCHAR/NVARCHAR, BINARY/VARBINARY, DATE, TIME and
TIMESTAMP (MySQL DATETIME). Decimal precision is 1..65, scale 0..30, temporal
precision at most 6. Binary columns require lengths; CHAR is limited to 255,
VARCHAR to 16383 utf8mb4 characters, BINARY to 255 and VARBINARY to 65535 bytes.
Native row/key-size limits still apply. Floating PKs are refused. Other types
require an explicit supported conversion in the SELECT. TABLE can infer supported
scalar types without declarations, but inferred columns need simple aliases.
TINYINT inference is numeric, retaining values such as 2; declared BOOLEAN admits
only 0/1. Character outputs use utf8mb4_0900_bin, preserving case and trailing
spaces in VARCHAR keys. Fixed CHAR/BINARY padding that changes values is refused.

Every table has a versioned ownership comment containing a resolved database/name
identity digest and an output UUID, created with the table. Incremental lineage
is separate: `_sqlapp_transform_state` is created automatically in each output
database. Its ownership, engine and exact structure are checked before use.
Lineage rows refer to the output UUID, so a recreated output cannot reuse an old
row. Missing/changed lineage requires reviewed fullRefresh. Publishing an
incremental output as TABLE clears its lineage in the same DML transaction.

VIEW has a versioned ownership marker in a constant predicate of its stored
definition, with no extra output columns. It uses SQL SECURITY INVOKER and the
default view algorithm. A private view first validates the definition and output
shape without evaluating its rows. Compatible managed views use CREATE OR
REPLACE; changed columns are refused even if fullRefresh is set. Unmanaged views,
WITH CHECK OPTION and DEFINER-security views are refused. Manual algorithm changes
are unsupported and are not retained by a rebuild. Private validation views are
dropped after the operation; a connection failure can require manual inspection.

No existing unmanaged output is adopted or dropped. Table/view mode changes,
non-InnoDB outputs, extra constraints/indexes, defaults, generated/invisible
columns, triggers, partitions and referencing foreign keys are refused. Catalog
preflight uses seven set-based queries for the complete selected set, not one
query per existing object. Ownership is management evidence, not authentication
against someone who can change the metadata or stored definition.

### Execution control and structural rebuild

`MySqlMigrationModelExecutor` supports `MigrationModelExecutionSettings` for
`AUTO`/`DELETE` row replacement (`TRUNCATE` is rejected because it commits
implicitly in MySQL and cannot publish rows with lineage atomically), whole-second
`lockTimeout` (1..31536000s, default 3s) and `rebuildStructure`. During a run
(`beginRun`/`endRun`), the executor saves and bounds session
`innodb_lock_wait_timeout` and `lock_wait_timeout`, acquires deterministic
per-output `GET_LOCK` advisory locks in sorted order, rechecks catalog metadata
under those locks, and releases the locks and restores session timeouts on
`endRun`. Derived MySQL-family dialects remain opted out until verified.

With `rebuildStructure = true`, `reviewModels` inspects `INFORMATION_SCHEMA`
(`VIEW_TABLE_USAGE`, indexes, constraints, column comments, privileges and
incoming foreign keys) without executing DDL and reports dependent views to
recreate and objects that dropping would lose. Column/PK changes (including
inferred-column tables after staging succeeds), TABLE/VIEW kind changes and
incompatible VIEW replacements drop dependent managed views in reverse dependency
order and recreate outputs in plan order; unselected, external or out-of-order
views and incoming foreign keys are refused before dropping. Incremental schema
changes still require `fullRefresh`. Because MySQL DDL commits implicitly, a
failure after `DROP` cannot roll back and is reported as
`MySqlModelPublicationException` (`COMMIT_UNCERTAIN`).

`MySqlMigrationModelExecutor` also supports Transform tree steps (`supportsTreeSteps() = true`,
Delivery 2). All written tables must be existing InnoDB tables; their `GET_LOCK`
locks join the model outputs in sorted order during `beginRun`. For `REPLACE`,
incoming foreign keys from tables outside `writes`, triggers on written tables
and foreign key cycles among written tables are refused before any change, and
rows are deleted children-first. Each step runs its optional `DELETE` and
`JdbcTreeDataSession` writes inside one per-step InnoDB DML transaction: a
failure inside the step rolls back that step's rows atomically, while earlier
published models or steps remain committed (matching MySQL's `transactional() = false`
contract).

### Transactions and recovery

MySQL DDL commits independently. `transactional()` is false: a later model or
data-test failure leaves earlier publications intact. Each TABLE/INCREMENTAL
model publishes rows and lineage in one internal InnoDB DML transaction. No
whole-run/distributed transaction or shared source snapshot is promised. Callers
must exclusively coordinate output writers and schema changes.

New output/registry creation precedes DML publication. A first-build failure can
leave a managed empty table or registry. Do not interpret failure as proof that
no changes occurred. `MySqlModelPublicationException` distinguishes uncertain
commit, unconfirmed rollback, connection-restore failure after publication and
cleanup failure after publication. Safe categories reach Runner/pipeline reports
without driver row values. An uncertain commit remains uncertain even after a
later rollback acknowledgement. Unconfirmed rollback disables auto-commit
restoration and cleanup; close/discard that connection. Inspect output, ownership,
lineage and reports before a reviewed retry/resume. No automatic recovery is added.

### Verification

Publication outcomes now use the shared
`dev.sqlapp.jdbc.transform.MigrationModelPublicationException.Outcome` enum.
`MySqlModelPublicationException` remains the MySQL-specific exception subtype,
and `outcome()`/`target()` retain their meaning. Recompile clients using the old
nested enum binary name together with the updated modules.

Opt-in tests create and remove disposable MySQL containers; they never read
external connection environment variables:

```shell
./gradlew :sqlapp-core-dialect-test:dockerTest --tests 'dev.sqlapp.data.db.dialect.test.mysql.*TransformIntegrationTest'
```

The ordinary module tests require no database. Real-engine verification uses
MySQL 8.0.46 and 8.4.13; 8.0.19 itself and MySQL 9.x have not been executed.

### 日本語

MySQL 8.0.19以降のVIEW／TABLE／INCREMENTALに対応します。既存のCommand・Runner・
Gradleタスク・pipelineとYAMLを使い、新しい必須設定はありません。MySQLの旧版、
MariaDB、Aurora MySQLへの対応範囲は自動拡張しません。

既定DBと入力を事前に用意し、接続はUTC・utf8mb4・strict SQL modeで設定してください。
必要条件は上記のとおりで、実行側が黙って接続設定を変更することはありません。
schemaはMySQLのDBを意味し、バッククォートを含むDB名には対応しません。
Schemaには`lower_case_table_names`の名前解決方針も保存します。0では表名の大小文字を
区別し、1／2では区別せずにPUBLISH対象を解決します。曖昧な選択は拒否します。
ファイルは先にロードします。VIEWのパラメーターは未対応ですが、TABLEとINCREMENTALは
既存のパラメーターとisIncremental分岐を使えます。fixtureはNO_BACKSLASH_ESCAPESに
依存しないUTF-8の16進リテラルとUNION ALLで生成します。

TABLEは既存表の実体・列・PK・依存VIEWを維持して全行を置換します。INCREMENTALは
宣言PKで追加・更新し、デルタにない行を維持します。複合PK・PKのみのモデル・空デルタに
対応し、削除伝播はありません。fullRefreshでも列やPKは自動変更しません。
SELECTを一度だけ一時表へ評価し、型付き一時表へ入れた同じ行を元値と比較して公開します。
内部の行番号は出力へ出しません。暗黙の丸め・切捨て・文字列／バイナリの変化・NULL／
重複キー・DB警告は拒否します。意図的な変換はSELECTへ記述してください。
対応型と長さ・精度の上限は上記のとおりです。TINYINTの推論は数値を維持し、宣言BOOLEANは
0/1だけを許容します。文字列はutf8mb4_0900_binを使い、VARCHARキーの大小文字と末尾空白を
維持します。固定長の埋め合わせで値が変わる変換は拒否します。

TABLEの所有権はDB・表名の識別ハッシュとUUIDを持つコメントに保存し、lineageは各DBの
予約表_sqlapp_transform_stateへ別保存します。管理表の所有権・構造・InnoDBを検査し、
出力を再作成した場合に古いUUIDのlineageを使いません。lineageの欠落・変更には確認済みの
fullRefreshを要求します。TABLEとして公開した場合は古い増分lineageも同時に消去します。

VIEWは定義内の定数条件に所有権を保存し、余計な出力列を作りません。SQL SECURITY INVOKERと
既定algorithmを使い、行を評価せずに一時的なVIEWで定義・列を検証します。互換性のある
管理VIEWだけをCREATE OR REPLACEし、列変更・無管理VIEW・CHECK OPTION・DEFINERは拒否します。
手動algorithm変更の維持は保証しません。無管理出力を自動取得・DROPせず、非InnoDB・追加制約／
索引・デフォルト・生成列／不可視列・トリガー・partition・参照FKがある表を拒否します。
既存出力のカタログ検査は選択全体に対する7クエリで行います。

`MySqlMigrationModelExecutor` は `AUTO`/`DELETE` 置換（`TRUNCATE` は暗黙コミットし
lineage と原子的に公開できないため拒否）、整数秒の `lockTimeout`（1..31536000秒、
既定3秒）、および `rebuildStructure` に対応します。`beginRun`/`endRun` ではセッションの
`innodb_lock_wait_timeout` と `lock_wait_timeout` を保存・設定し、出力単位の決定論的な
`GET_LOCK` をソート順で取得してロック配下でカタログを再検証したうえで、終了時に解放・
復元します。MySQL 派生方言は検証までオプトアウトを維持します。

`rebuildStructure = true` を指定すると、`reviewModels` が `INFORMATION_SCHEMA`
（`VIEW_TABLE_USAGE`・索引・制約・列コメント・権限・参照FK）を DDL 実行なしで検査し、
再作成される依存VIEWと失われるオブジェクトを報告します。列／PK変更（ステージ検証後の
未宣言列テーブルを含む）、TABLE／VIEW種別変更、非互換VIEW置換では依存する管理VIEWを
逆順で DROP し計画順で再作成します。未選択・無管理・順序不正のVIEWや参照FKは DROP 前に
拒否し、INCREMENTAL の構造変更には `fullRefresh` を要求します。DDL が暗黙コミットする
ため、DROP 後に失敗した場合はロールバックできず `MySqlModelPublicationException`
（`COMMIT_UNCERTAIN`）として報告します。

`MySqlMigrationModelExecutor` は Transform の Tree steps（`supportsTreeSteps() = true`、
Delivery 2）にも対応します。書き込み対象はすべて既存の InnoDB テーブルである必要があり、
`beginRun` でモデル出力と合わせてソート順に `GET_LOCK` を取得します。`REPLACE` では
`writes` 外からの参照FK・書き込みテーブル上のトリガー・`writes` 内のFK循環を変更前に
拒否し、子から親の順で `DELETE` します。各ステップは `DELETE` と `JdbcTreeDataSession`
の書き込みをステップ単位の 1 つの InnoDB DML トランザクションで公開します。ステップ内で
失敗した場合はそのステップの行を原子的にロールバックしますが、先行して公開済みのモデルや
ステップは維持されます（MySQL の `transactional() = false` 契約と同一）。

DDLは個別commitするため全体rollbackは保証しません。各TABLE／INCREMENTALの行とlineageは
1つの内部DMLトランザクションで公開しますが、後続モデル・データテストの失敗で先行公開を
取り消しません。全体スナップショットや同時書込みは保証せず、呼出側で排他調整してください。
初回失敗後に管理対象の空表が残る場合があります。commit不明・rollback未確認・公開後の接続復元／
cleanup失敗はMySqlModelPublicationExceptionとレポートで区別します。rollback未確認時は
auto-commit復元・cleanupを行わず、接続を破棄してください。行・所有権・lineage・レポートを
確認してから再実行／resumeし、自動復旧は行いません。実DBテストは許可した使い捨てコンテナだけを
使用し、MySQL 8.0.46／8.4.11で検証します。8.0.19そのものと9.xは未実行です。
