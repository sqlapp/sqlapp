# TiDB dialect (experimental)

`sqlapp-core-tidb` supports TiDB 7.5 LTS and later 7.x and 8.x releases.
TiDB 7.4 and earlier, and 9.x, are not supported. The container suite passes
on TiDB v8.5.4 and v7.5.6; see [Validation](#validation) for the tested topologies.

## Use

Add `dev.sqlapp:sqlapp-core-tidb` at the same version as other sqlapp
artifacts. The module reuses the `sqlapp-core-mysql` Schema model, readers and
SQL factories. Connect with MySQL Connector/J; it is not a dependency of this
module.

```java
Dialect dialect = DialectResolver.getInstance().getDialect(connection);
// Offline: supply the TiDB release, not the MySQL version the server reports.
Dialect offline = DialectResolver.getInstance().getDialect("TiDB", 8, 5, null);
```

The `mysql.tinyInt1Mapping` dialect option works as for MySQL.

`TiDb75` (TiDB 7.5) extends `MySql801`: TiDB reports MySQL 8.0.11 and accepts
CHECK constraints, invisible and functional index key parts, roles and
expression defaults, but not the MySQL 8.0.19 row alias `INSERT ... AS alias ON
DUPLICATE KEY UPDATE`, so merges and upserts use `VALUES()`. `TiDb76` (TiDB 7.6
and later 7.x and 8.x) extends `TiDb75` and differs only in metadata reading:
TiDB 7.6 adds `TIDB_CHECK_CONSTRAINTS` and reports `DEFAULT_GENERATED`.

### Identification

MySQL Connector/J reports product `MySQL` with the full server version, for
example `8.0.11-TiDB-v8.5.4`. Identification reads the TiDB release from it and
issues no query. It does not change autocommit or the MySQL product-name cache.
A TiDB server with an unsupported release fails clearly.

## TiDB-specific model

| Specifics key | Object | Meaning |
| --- | --- | --- |
| `tidb_clustered` | primary key constraint | `CLUSTERED` or `NONCLUSTERED`. Read from `TABLES.TIDB_PK_TYPE`, generated after the key list. The server default depends on `tidb_enable_clustered_index`, so the reader always records it. |
| `tidb_auto_random` | BIGINT primary key column | `AUTO_RANDOM` shard bits, optionally followed by range bits (`5` or `4, 40`). Read from `TABLES.TIDB_ROW_ID_SHARDING_INFO`. |
| `SHARD_ROW_ID_BITS` | table | The table option of the same name. Read from `TABLES.TIDB_ROW_ID_SHARDING_INFO`. |

All three come from the same `information_schema.TABLES` query as the tables.
An unrecognized sharding description fails reading instead of being dropped.

## Differences handled

| TiDB behavior | Handling |
| --- | --- |
| No stored functions, procedures, triggers or events | Not read; creating one fails with `UnsupportedOperationException`. |
| No INVISIBLE columns, no spatial types | Generation fails naming the column. |
| `FULLTEXT`, `USING HASH` and `DESC` key parts are accepted and then ignored | Generation fails instead of creating a different index. HASH from another product is dropped (`keepsIndexType`). |
| CHECK constraints are not listed in `TABLE_CONSTRAINTS` | 7.6 and later: read from `TIDB_CHECK_CONSTRAINTS` in one query. 7.5: see [Per-table statements on TiDB 7.5](#per-table-statements-on-tidb-75). The catalogs omit `ENFORCED`; the reader obtains it from SHOW CREATE for each table with CHECKs. |
| Expression defaults on 7.5 have no `DEFAULT_GENERATED` in `COLUMNS.EXTRA` | See [Per-table statements on TiDB 7.5](#per-table-statements-on-tidb-75). |
| `GLOBAL_VARIABLES` is empty and there is no `performance_schema.global_variables` | Settings are read from `information_schema.VARIABLES_INFO` (`CURRENT_VALUE`), without SESSION-only variables. |
| A primary key named `PRIMARY` is rejected | The primary key is generated without a constraint name; MySQL and TiDB discard that name anyway. |
| `CREATE SEQUENCE` | Read from `information_schema.SEQUENCES` with one query; generated with `NOCACHE`, `NOCYCLE`, `COMMENT` and `ALTER SEQUENCE ... RESTART WITH`. Sequences are BIGINT: another data type fails. The next value is `NEXT VALUE FOR seq`. |

### Per-table statements on TiDB 7.5

TiDB 7.5 gives no catalog query for two facts, so the reader makes a documented
exception to the batched metadata rule:

- **CHECK constraints.** `CHECK_CONSTRAINTS` has no table name and a CHECK name
  may repeat in a schema. When `CHECK_CONSTRAINTS` lists a constraint in a
  schema, the reader runs `SHOW CREATE TABLE` for each base table of that schema
  and assigns the constraint to the table whose DDL contains
  ``CONSTRAINT `name` CHECK (clause)`` exactly. Schemas without CHECK
  constraints cost one query.
- **Expression defaults.** `DEFAULT (uuid())` and the literal `DEFAULT 'uuid()'`
  look the same in `COLUMNS`. Only for a table with a default shaped like a
  function call, the reader runs `SHOW CREATE TABLE` once and tells them apart.

TiDB 7.6 and later identify CHECK tables in one catalog query, then run one
`SHOW CREATE TABLE` per table with CHECKs to read enforcement, because no supported
bulk catalog exposes that state. Tables without CHECKs need no additional query.
The 7.5 lookup also reads enforcement from the DDL it already retrieves. Both
paths preserve disabled CHECKs as `enforced=false` and generate `NOT ENFORCED`;
enforcement changes use `ALTER CHECK`. Enabling a CHECK validates existing data
and can fail. Unknown validation state remains unknown.
Expression defaults need no per-table statement on 7.6 and later.

## Limitations

- **CHECK constraints need `tidb_enable_check_constraint = ON`.** With the
  default `OFF`, TiDB parses CHECK constraints and silently discards them, and
  the dialect cannot see the setting when it generates DDL. Enable it before
  creating tables from a model with CHECK constraints.
- **The sequence position is not read.** `information_schema.SEQUENCES` has the
  definition but not the next value, so a recreated sequence starts at its start
  value. After copying data, set `nextValue` in the model (generated as
  `RESTART WITH`) or run `SELECT SETVAL(seq, n)`.
- TiDB Cloud remains unverified without an explicitly authorized disposable cluster.

### Maintenance and Transform

Partition maintenance supports range creation, splitting a default partition and
direct expiry with `DROP PARTITION`. Detach, archive and table retirement require
`tidb.assumeWritesStopped=true` and the operational conditions below. By default,
expiring the lowest partition requires a simple, non-nullable key:
TiDB cannot lock out concurrent null-key inserts while dropping that partition.
Use row purge for nullable or expression keys. Row purge uses bounded deletes,
foreign-key safety checks and TiDB transaction timeouts without MySQL binary-log
settings. Maintenance requires pessimistic transactions.

On releases without a readable native cluster identity, configure dialect option
`tidb.maintenanceClusterId` with a stable, unique identifier for this cluster on
every planning and execution connection. Never reuse the identifier for a clone.
Missing identity blocks execution. Named maintenance locks work across SQL nodes;
a nonblocking lock attempt can wait up to one second because of TiDB's minimum
named-lock timeout.

Transform models use explicitly declared temporary stages because TiDB does not
support `CREATE TABLE ... SELECT`. Managed tables, views and incremental models
retain the shared ownership, preflight and publication checks. Models require
side-effect-free SELECT expressions: locks, sequence mutations, session
assignments, sleeps, benchmarks and executable SQL comments are rejected before
metadata derivation, which can evaluate functions on TiDB. Temporary stages are
subject to TiDB's local temporary-table limits. Serializable isolation is
unsupported; repeatable read uses TiDB snapshot isolation. The JDBC read-only
hint is skipped because TiDB rejects it.

Transform runs accept `replacement=AUTO` or `DELETE` and a `lockTimeout` of
1–3600 whole seconds (default 3 seconds). Runs require session
`tidb_txn_mode=pessimistic`. The executor saves and restores
`innodb_lock_wait_timeout` and takes cluster-wide named locks for all model
outputs and tree-step tables in a stable order. Lock contention fails before
publication and restores the session settings. These advisory locks coordinate
sqlapp runs; they do not fence application writes or concurrent external DDL.
`TRUNCATE` is rejected because it commits implicitly.

Java/YAML tree steps support `APPEND` and `REPLACE` on existing tables. Each
step publishes its deletes and writes in one DML transaction; `REPLACE` deletes
children before parents and refuses incoming foreign keys from tables outside
the step and cycles between written tables. A failed step rolls back its own
changes; earlier published models and steps remain committed.

Structural rebuilds (`rebuildStructure=true`) support changed declared columns
and changes between tables and views. `reviewModels` reports indexes, CHECK
constraints, column comments and grants associated with affected objects before
execution. CHECK metadata uses the normal TiDB readers, including the documented
7.5 per-table exception; grants come from the native privilege tables.
Incoming foreign keys are refused before any rebuild.

TiDB has no view-dependency catalog. Rebuilds retain existing views and rebuild
selected managed views in plan order. Definitions are read in one query; possible
unselected dependents are compiled before and after the run with one `EXPLAIN`
per view. This is an intentional per-object validation exception: TiDB has no
bulk view-compilation API. A mention by name alone never causes a view to be
dropped or refused. Already unavailable or potentially stateful views are
reported as unverified. If a previously available retained view fails afterwards,
the run fails with publication details and releases its locks and settings.
DDL is nontransactional: earlier changes may already be committed, so inspect
the output and lineage before retrying. Coordinate external writers and DDL.

### Extended physical options

Set dialect option `tidb.readExtendedTableOptions=true` to read physical options
that are not all available from bulk catalogs. It defaults to false. This opt-in
path issues one `SHOW CREATE TABLE` per requested base table on every supported
release, an intentional exception because TiDB has no practical bulk catalog for
these definitions. It also issues one filtered batch query for TiFlash replica
configuration; catalog reading adds one query for placement policies.

| Specifics key | Object | Meaning |
| --- | --- | --- |
| `AUTO_ID_CACHE` | table | Auto-ID cache size. |
| `PRE_SPLIT_REGIONS` | table | Region pre-split count. |
| `tidb_ttl_column`, `tidb_ttl_interval`, `tidb_ttl_unit` | table | TTL column plus a positive integer interval and unit. Unsupported interval expressions fail clearly. |
| `TTL_ENABLE`, `TTL_JOB_INTERVAL` | table | TTL enable state and scheduling interval; enabled TTL remains enabled on regeneration. |
| `PLACEMENT_POLICY` | table | Reference to a placement policy. |
| `tidb_placement_policy.<name>` | catalog | Placement policy definition, generated before schema objects. |
| `tidb_tiflash_replicas`, `tidb_tiflash_labels` | table | Requested replica count and location labels, generated as a separate ALTER statement. Transient replica availability is not modeled. |

Schema diffs now generate separate ALTER statements for TTL, auto-ID cache,
row-ID sharding, placement policy and TiFlash changes, using the same validation
as CREATE. Set explicit target values, such as `TTL_ENABLE='OFF'` or a replica
count of zero. Removing physical settings without explicit replacement values,
and changing `PRE_SPLIT_REGIONS` on an existing table, fails instead of silently
doing nothing. Use reviewed explicit DDL to remove/reset settings.

Replacing a named index or constraint uses separate DROP and ADD statements;
TiDB rejects both operations on the same object in one ALTER. DDL commits
individually, so a failed ADD can leave the object absent: inspect the database
and regenerate the remaining diff before retrying. Clustered or unknown-clustering
primary-key replacement requires an explicit reviewed table rebuild.

Table-only recreation requires referenced placement policies to exist first.
TiFlash replica creation requires a running TiFlash store. Review TTL and placement
options before applying regenerated DDL to another cluster.

## Bulk data

The MySQL bulk insert (`LOAD DATA LOCAL INFILE`, so the connection needs
`allowLoadLocalInfile=true`) and the staging bulk upsert are reused with two
syntax changes and a foreign-key safeguard:

- TiDB rejects a column named both in the `LOAD DATA` column list and in its
  `SET` clause, so the first column, which carries the abort guard, is read
  through a user variable.
- TiDB has no `CREATE TABLE ... SELECT`, so the temporary staging table is
  declared with the target column types (`COLUMNS.COLUMN_TYPE` and collation),
  read in one query.
- TiDB's native load skips foreign-key checks. For targets with foreign keys,
  `AUTO` uses JDBC batches; explicitly requesting `NATIVE` fails
  with an actionable error instead of bypassing integrity checks. Upsert stages
  use JDBC loading, followed by constraint-enforcing target DML.

TiDB 7.5 native loads can commit an open transaction, even when loading a local
temporary table. Across the supported release range, `AUTO` therefore uses JDBC
batches whenever a transaction is open or `useTransaction=true`; explicit
`NATIVE` is rejected in that case. Nontransactional native loading remains
available and may retain partial rows after failure. Staging upserts use the
transaction-preserving JDBC path.

## Sequence allocation and security

Sequence creation omits the cache clause when `cacheSize` is unset, preserving
the database default. Set it to `0` or `1` for `NOCACHE`, or to a larger value
for an explicit `CACHE` size. Previously, an unset size generated `NOCACHE`.

`SequenceGenerator` fetches actual sequence values in batches of at most 1000,
using a recursive CTE. It supports non-unit and negative increments, cache gaps,
cycles and exhaustion without synthesizing values from arithmetic. Larger
requests are split into several queries. A zero-size request executes no SQL.
The server's recursion limit must allow the requested batch; lowering it causes
an error instead of returning fabricated values.

The SQL factory registry generates native-password user creation/deletion,
role creation/deletion, additive role grants/revocations, table/view grants,
and supported global grants. Accounts must
include both user and host; use `MySqlAccount.name(user, host)` to construct them.
Account metadata now uses this complete identity rather than a bare user name.
**This changes TiDB user names in Schema models and XML.** Update lookups and
saved account names before replaying old models. Credentials are never read.
User creation requires an explicit nonempty plaintext password via
`User.setPassword(...)` and generates `CREATE USER ... IDENTIFIED WITH
mysql_native_password AS '<verifier>'`; metadata and XML never supply credentials,
and authentication/lock/expiry/schema options require separate explicit DDL.
Explicit table renames generate `ALTER TABLE ... RENAME TO ...`.

Table privileges come from `mysql.tables_priv` in one query because TiDB's
`TABLE_PRIVILEGES` compatibility view can be empty. Global privilege reading uses
three queries regardless of the account count: privilege-column discovery,
privilege flags from `mysql.user` without credential columns, and
`mysql.global_grants`. Global SQL generation accepts supported table privileges,
CREATE USER/ROLE, DROP ROLE, PROCESS, RELOAD, SHOW DATABASES, SUPER, USAGE and the
ROLE_ADMIN, SYSTEM_VARIABLES_ADMIN and CONNECTION_ADMIN dynamic privileges.
Other privilege names fail generation rather than being ignored.

Role membership does not support `WITH ADMIN OPTION`; requesting it fails.
Ordinary membership SQL is additive. To restore default roles, obtain the
`MySqlGrantRoleMemberFactory` from the registry and call
`createRestoreSql(completeMemberships)` with every direct membership for each
included recipient. It replaces only those recipients' default-role sets.
Role discovery sees roles used by memberships/default-role assignments; an
unused role cannot reliably be distinguished from a locked user account.

[Column privileges](https://docs.pingcap.com/tidb/stable/column-privilege-management/)
require TiDB 8.5.6 or later. `TiDb856` reads `mysql.columns_priv` in one joined
query and generates column grants/revocations. Earlier dialects have no column
privilege reader and reject column privilege SQL. JDBC resolution includes the
patch version; offline resolution must supply it, for example
`getDialect("TiDB", 8, 5, 6)`. An unspecified 8.5 patch conservatively keeps
column privileges disabled. TRIGGER privileges are rejected on every release.

## Health check and index usage reporting

`checkDatabaseHealth` supports TiDB 7.5 and later for `HLT001` and `HLT002`.
It reads `AUTO_INCREMENT` columns from `information_schema.COLUMNS` and
`information_schema.TABLES`. User sequences from `information_schema.SEQUENCES`
are reported as indeterminate because TiDB does not expose sequence positions in
the catalog. TiDB has no `DISABLE KEYS` indexes and does not report
`TABLE_CONSTRAINTS.ENFORCED`, so `HLT004` and `HLT009` are not supported.

`reportIndexUsage` supports TiDB 7.5 and later. On TiDB 7.5, only duplicate and
redundant indexes are reported because `information_schema.CLUSTER_TIDB_INDEX_USAGE`
was introduced in TiDB 8.0. On TiDB 8.0 and later, `CLUSTER_TIDB_INDEX_USAGE`
and `CLUSTER_INFO` provide cluster-wide read counts, last access times and node
start times. Per-index sizes and write counts are unavailable and remain unknown;
counters synchronize periodically (`performance.index-usage-sync-lease`) and
reset on TiDB node restarts.

## Slow query reporting

The existing high-level `reportSlowQueries` task uses TiDB's cluster-wide
`CLUSTER_STATEMENTS_SUMMARY_HISTORY` for the currently selected database.
It combines nodes, plans and resource groups by digest and converts nanoseconds
to milliseconds. It reads only completed collection intervals wholly inside the
requested window; the current interval and overlapping boundary intervals are
excluded. A window with no retained completed intervals fails explicitly.

Reports use source `TIDB_STATEMENTS_SUMMARY` and interval aggregation. This is an
additive public enum/JSON value. They always report `complete: false`, because
retention, eviction, internal-statement settings and per-node collection settings
can omit executions. Limits retain overall statement counts and measured time.
Unavailable sources, disabled collection or insufficient privileges fail without
enabling collection or resetting statistics. Some Cloud tiers do not expose the
source; Cloud remains unverified.

Only normalized `DIGEST_TEXT` is selected, never sample SQL or plans. It is masked
again before export; ambiguous escape modes and unfinished tokens withhold the
text. Backtick identifiers are preserved using quoted identifiers in the masked
display. Text-disabled requests do not select digest text. CPU time and logical
page reads are unavailable and remain unknown. Stable same-cluster baseline
comparison requires a readable native cluster identity or
`tidb.maintenanceClusterId`; unknown identities do not bypass overlap checks.
See [statement summary tables](https://docs.pingcap.com/tidb/v7.5/statement-summary-tables/)
for collection and retention behavior.

## Remaining write-fencing limits

Exchange-based detach, archive/drop of detached artifacts and transactional
staged replacement are available only with explicit dialect option
`tidb.assumeWritesStopped=true`. The default remains disabled. This is a caller
assertion, not a lock, writer detector or command to stop applications.

Before planning or staging, stop every other writer and external DDL operation
on the affected target tables, across every SQL node. Include application
instances, batches, CDC/replication apply, TTL jobs and other sqlapp runs. Drain
active write transactions. Keep this condition in force through execution,
verification, cleanup, retries and recovery; after an uncertain result, reconcile
the recorded state before allowing writes again. sqlapp cannot verify this
operational prerequisite and does not acquire experimental table locks.

Apply the option to every target connection used for planning, execution and
recovery. For example, configure the connection returned by the target data source:

```java
SqlappConnection connection = new SqlappConnection(jdbcConnection);
connection.setDialectOptions(Map.of(
    "tidb.assumeWritesStopped", "true",
    "tidb.maintenanceClusterId", "my-cluster-1"));
```

Partition maintenance still requires its normal allowed operations and durable
run records. Detach records an assumption marker, creates an empty matching
table, removes its partitioning, exchanges the partition and drops the now-empty
partition. Native TiDB table/partition IDs distinguish pre-exchange and
post-exchange states, including empty partitions. Only recorded finalization may
resume an existing destination; unexpected nonempty destinations stop execution.
Retirement uses recorded physical IDs. Candidate dependent views that cannot be
verified block archive/drop. DDL commits individually, so interruption can leave
artifacts requiring finalization or manual reconciliation.

`STAGED_REPLACE` uses the shared verified-stage workflow: child-first DELETE,
parent-first INSERT and final verification in one target transaction. It replaces
rows while preserving table structure, indexes and grants; it does not atomically
change the schema. Use `JDBC_BATCH` and a pessimistic session with foreign-key
checks enabled. `tidb_batch_commit=OFF` and `tidb_dml_batch_size=0` are required;
non-atomic batch settings are rejected. Failure before commit rolls back the target DML and retains
staging evidence; an unconfirmed commit retains its existing recovery semantics.
Plans and run SQL include a `DO 0` comment recording the external-quiescence
assertion. That marker is a no-op, not an exclusion lock.

Without this option, detach/retirement and staged replacement remain unavailable;
direct partition expiry and row purge retain their existing safeguards. TiDB's
[table locks](https://docs.pingcap.com/tidb/v7.5/sql-statement-lock-tables-and-unlock-tables/)
are experimental and are not enabled or used by this feature.

## Validation

```shell
./gradlew :sqlapp-core-tidb:test
./gradlew :sqlapp-core-dialect-test:tidbCompatibilityTest
# Other image: -PtidbTestImage=pingcap/tidb:v7.5.6
# PD/TiKV: -PtidbTestTopology=tikv
# PD/TiKV, two SQL nodes and TiFlash: -PtidbTestTopology=tiflash
```

The second command starts a disposable `pingcap/tidb:v8.5.4` container (unistore
storage), enables `tidb_enable_check_constraint` on it, and each test class
creates and drops its own database. It covers identification without queries,
types through metadata and regenerated DDL, per-table index reading, reading the
whole catalog, recreating tables (clustering, AUTO_RANDOM, SHARD_ROW_ID_BITS,
UNIQUE, CHECK, FK, prefix, functional and invisible indexes, generated columns,
expression defaults), views and sequences from the Schema model with the
recreated constraints enforced, bulk insert and upsert, and the server behavior
that the index rejections depend on.

| Date | Image | Command | Result |
| --- | --- | --- | --- |
| 2026-12-26 | `pingcap/tidb:v8.5.4` | `tidbCompatibilityTest` | 9 tests passed |
| 2026-12-26 | `pingcap/tidb:v7.5.6` | `tidbCompatibilityTest -PtidbTestImage=pingcap/tidb:v7.5.6` | 9 tests passed |

The historical rows above cover the original nine-test suite. The expanded suite
also tests JDBC CRUD, generated keys, trees, file imports, transactional load
failures, metadata query counts, partition maintenance, purge, Transform and
physical options. Cluster-only tests use a second SQL node and actual TiFlash
reads when their topology is selected.

| Date | Expanded suite | Result |
| --- | --- | --- |
| 2026-12-26 | `tidbCompatibilityTest -PtidbTestTopology=tiflash` on v8.5.4 | 71 passed, 3 skipped, 0 failed |
| 2026-12-26 | `tidbCompatibilityTest -PtidbTestTopology=tiflash -PtidbTestImage=pingcap/tidb:v7.5.6` | 71 passed, 3 skipped, 0 failed |

Both expanded runs include PD, TiKV, two SQL nodes and TiFlash. The skips are
sequence-backed JDBC keys, zoned audit types and opt-in import measurement.
The original TiDB unit suite had 16 passing tests. Validation used an isolated source
copy to avoid interference from concurrent work in the main checkout.

On 2026-12-27, the TiDB unit suite passed all 25 tests. The focused
`TiDbTransformIntegrationTest` passed all 19 tests on each of
`pingcap/tidb:v8.5.4` and `pingcap/tidb:v7.5.6`, using
`tidbCompatibilityTest -PtidbTestTopology=tikv` with the image selected by
`-PtidbTestImage`. Both runs include PD/TiKV and a second SQL node for lock
contention, plus tree replacement, append, rollback and foreign-key guards.
This is a focused Transform run, not a rerun of the entire compatibility suite.

Structural rebuild validation (2026-12-27): `TiDbStructuralRebuildTest` passed
all five cases on `pingcap/tidb:v7.5.6` and `pingcap/tidb:v8.5.4`. The cases
cover loss review, retained and selected views, table/view kind changes,
incremental full-refresh lineage, incoming foreign keys and cleanup after a
retained view becomes unavailable. The v8.5.4 final run also passed all 19
existing Transform cases on PD/TiKV with a second SQL node.

Cloud testing is opt-in through `tidbCloudCompatibilityTest`. It runs metadata,
bulk and JDBC client tests, creating and dropping disposable databases. It
requires environment variables `SQLAPP_TIDB_CLOUD_JDBC_URL`,
`SQLAPP_TIDB_CLOUD_USER`, `SQLAPP_TIDB_CLOUD_PASSWORD` and
`SQLAPP_TIDB_CLOUD_ALLOW_DESTRUCTIVE_TESTS=true`. The JDBC URL must omit the
database and include `sslMode=VERIFY_IDENTITY`. Enable CHECK constraints on the
disposable cluster beforehand; the suite does not change its global settings.
This task is prepared but has not been run against Cloud.

### 日本語

TiDB 7.5 LTS以降の7.x系と8.x系を対象とする実験的なDialectです。7.4以前と9.xは対象外です。
`sqlapp-core-mysql`のSchemaモデル・読取り・SQL生成を再利用し、MySQL Connector/Jで接続します。
オフライン解決ではTiDBのリリース番号(例: 8.5)を指定してください。

- **識別。** Connector/Jが返すサーバーバージョン(`8.0.11-TiDB-v8.5.4`)からTiDBのリリースを読み取り、
  クエリは発行しません。`MySql801`を継承し、TiDBが受け付けない`INSERT ... AS alias`は使いません。
- **TiDB固有の情報。** 主キーの`CLUSTERED`/`NONCLUSTERED`(`tidb_clustered`)、`AUTO_RANDOM`
  (`tidb_auto_random`)、`SHARD_ROW_ID_BITS`をテーブル取得と同じクエリで読み取り、DDLに再現します。
- **非対応の定義。** ストアドファンクション・プロシージャ・トリガー・イベント、INVISIBLE列、空間型は
  生成時に失敗します。TiDBが受け付けたうえで無視する`FULLTEXT`、`USING HASH`、`DESC`のキーも、
  別のインデックスが作られないよう生成時に失敗します。
- **CHECK制約。** 7.6以降は`TIDB_CHECK_CONSTRAINTS`から1クエリで読み取ります。既定の
  `tidb_enable_check_constraint = OFF`ではTiDBがCHECK制約を黙って捨てるため、モデルから作成する前に`ON`にしてください。
- **7.5でのテーブル単位の文。** 7.5には制約のテーブル名と式デフォルトの区別をカタログで得る手段がありません。
  CHECK制約があるスキーマのテーブルと、関数呼び出しの形のデフォルトを持つテーブルに限り、
  `SHOW CREATE TABLE`をテーブルごとに発行します(一括取得規則の例外)。7.6以降でもCHECKの有効状態を取得するため、CHECKを持つテーブルごとに発行します。
- **設定とバルク。** 設定は`VARIABLES_INFO`から読み取ります。`LOAD DATA`の先頭列はユーザー変数経由で読み込み、
  アップサートのステージング表は対象表の列型から宣言します(TiDBに`CREATE TABLE ... SELECT`がないため)。
- **シーケンス。** `information_schema.SEQUENCES`から1クエリで読み取ります。次の値は取得できないため、
  再作成したシーケンスは開始値から始まります。データ移行後は`nextValue`(`RESTART WITH`)または
  `SETVAL`で進めてください。
- **追加対応。** パーティション保守、行パージ、Transform、
  `PRE_SPLIT_REGIONS`・配置ポリシー・TTL・TiFlashレプリカ、
  ユーザー作成/削除(`CREATE USER`/`DROP USER`)、テーブルリネーム、
  データベースヘルスチェック(`checkDatabaseHealth`)、
  インデックス使用状況レポート(`reportIndexUsage`)に対応します。
  詳細と制限は上の各節を参照してください。TiDB Cloudの実機検証は対象外です。
