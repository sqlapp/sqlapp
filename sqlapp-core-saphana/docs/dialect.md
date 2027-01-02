# SAP HANA dialect

The HANA dialect uses the shared Schema model and SQL factory registry. The
2026-10-22 through 2026-10-24 enhancements cover metadata correctness and SQL regeneration in
`sqlapp-core-saphana`; no module dependency or configuration format changes are
required.

## Versions

The existing resolver boundary is unchanged: HDB versions below major 4 use
`SapHana`, and major 4 and later use `SapHanaCloud`. Cloud JSON, REAL_VECTOR,
vector indexes and fuzzy-search behavior retain the existing Cloud-only path.
The SQL/catalog references used for this enhancement are HANA Platform 2.0 and
HANA Cloud. The older Platform resolver path is retained, but older engines
have not been exercised during this enhancement.

## Supported paths

| Area | Behavior |
| --- | --- |
| Identifiers | Reserved words and leading digits are quoted; embedded double quotes are escaped. |
| Numeric types | Native TINYINT maps to unsigned `UTINYINT`; a signed Schema `TINYINT` generates SMALLINT. Schema NUMERIC generates DECIMAL. Explicit DECIMAL precision is limited to 1–38 and scale to 0–precision; unconstrained DECIMAL is retained. |
| Identity columns | ALWAYS/BY DEFAULT, start, increment, bounds, cycle, cache and ordering are emitted from the shared column properties. Zero increments and negative cache sizes fail clearly. |
| Generated columns | `ALWAYS AS` catalog expressions populate `Column.formula`; CREATE emits `GENERATED ALWAYS AS (...)`. Identity/default conflicts fail clearly. |
| Column changes | ADD, DROP and ALTER use HANA parenthesized syntax. Nullability/default changes and standalone RENAME COLUMN are supported. |
| Table names | RENAME TABLE precedes subsequent column changes. Cross-schema plans require `decorateSchemaName=true` so every subsequent operation addresses the destination schema. |
| Routines and triggers | CREATE factories now replay complete executable catalog `definition` DDL. Supplemental arguments do not have to duplicate information already in that DDL. |
| Modeled SQLScript routines | Quoted IN/OUT/INOUT signatures and scalar/table function returns. A `BEGIN ... END` statement gets `LANGUAGE SQLSCRIPT AS`; explicit language/security/schema suffixes can be preserved in `statement`. Complete `definition` takes precedence. |
| Table parameters and returns | Parameter columns are joined in bulk and rendered as native TABLE types. Table function return columns use the existing `FunctionReturning` table model. |
| User-defined table types | TABLES/TABLE_COLUMNS are read in one joined query into `Type`/`TypeColumn`. Types are excluded from physical tables; CREATE TYPE uses the same model after XML round trips. |
| Routine privileges | Direct function/procedure EXECUTE grants use `RoutinePrivilege`, including grant option and native GRANT/REVOKE. The same grants are excluded from ObjectPrivilege to avoid duplicate replay. |
| Partition CREATE | Single-level HASH/RANGE/ROUNDROBIN; uniform and heterogeneous HASH-RANGE/RANGE-RANGE/RANGE-HASH; uniform HASH-HASH/ROUNDROBIN-RANGE use the existing Partitioning model. YEAR/MONTH/HOUR single-column date expressions are supported. Three-level tables retain executable complete DDL rather than a flattened tree; RANGE-RANGE-HASH and RANGE-RANGE-RANGE replay are live-tested. Parent-specific ranges and RANGE-HASH bucket counts are retained. Unsupported modeled combinations fail explicitly. |
| NSE storage | Table and column PAGE/COLUMN load units are retained from optional catalog fields. RANGE nodes in single-level RANGE, RANGE-RANGE, RANGE-HASH and HASH-RANGE retain partition load units through heterogeneous syntax; HASH buckets inherit the parent unit. Independent HASH load-unit overrides require explicit DDL. |
| RANGE policies and placement | Leaf OTHERS ranges retain dynamic THRESHOLD/INTERVAL policies and PAGE LOADABLE aging distances. RANGE partitions preserve INSERT ON/OFF, PERSISTENT MEMORY ON/OFF, GROUP NAME/TYPE/SUBTYPE and validated NUMA node preferences. Single-level HASH NUMA preferences use CREATE followed by ordinal ALTER PARTITION operations. Unsupported storage, direction, movability and multilevel HASH placement overrides fail explicitly. See the continuation verification below for the tested scope. |
| Sequence ALTER | Explicit settings support restart, increment, bounds, cycle, cache and RESET BY. Schema diffs do not restart an unchanged start value. |
| Role/object grants | Role membership supports ADMIN OPTION; native object/schema privileges support GRANT OPTION. Names are quoted and invalid privilege tokens fail. |
| Users and system privileges | Native CREATE/ALTER/DROP USER, restricted-user CREATE, local role CREATE/DROP, user/role system-privilege readers and GRANT/REVOKE with ADMIN OPTION. Credentials must be explicitly supplied. Invalid grants are retained as metadata but cannot be silently reactivated by GRANT replay. |
| Column privilege boundary | Reader retained; unsupported column GRANT/REVOKE fails explicitly and never expands to a table grant. Native PostgreSQL-style candidate forms fail on Express; a projection view with an ordinary object grant is live-tested as the column-limited access path. |
| Foreign keys | Composite columns retain order and referenced owner identity. Equal constraint names on separate tables remain separate, using one catalog query. |
| Metadata filters | Trigger name and subject table filters are independent; unique constraints use the constraint-name filter. |
| Catalog compatibility | Foreign keys do not read nonexistent MATCH_OPTION; procedure arguments do not read nonexistent character-set/collation catalog fields. |
| Standard indexes | BTREE, CPBTREE and INVERTED types precede INDEX, and table schema decoration is honored. Unsupported index types fail clearly. Non-unique INVERTED HASH is rejected on Cloud. |
| Synonyms | CREATE SYNONYM uses the modeled source schema/object, with quoting and missing-target validation. |

## Common usage

```java
Dialect dialect = DialectResolver.getInstance().getDialect("HDB", 2, 0);
SqlFactoryRegistry registry = dialect.createSqlFactoryRegistry();

Table table = new Table("ITEMS");
table.getColumns().add("ID", c -> c.setDataType(DataType.BIGINT)
    .setIdentity(true).setIdentityGenerationType(IdentityGenerationType.ByDefault));
table.getColumns().add("PRICE", c -> c.setDataType(DataType.INT));
table.getColumns().add("QUANTITY", c -> c.setDataType(DataType.INT));
table.getColumns().add("TOTAL", c -> c.setDataType(DataType.INT)
    .setFormula("PRICE * QUANTITY"));
List<SqlOperation> create = registry.createSql(table, SqlType.CREATE);

Table target = table.clone();
target.getColumns().add("LABEL", c -> c.setDataType(DataType.NVARCHAR).setLength(100L));
List<SqlOperation> alter = registry.createSql(table.diff(target), SqlType.ALTER);
```

Advanced identity options use existing `Column.setIdentityStartValue`,
`setIdentityStep`, `setIdentityMinValue`, `setIdentityMaxValue`,
`setIdentityCycle`, `setIdentityCache`, `setIdentityCacheSize` and
`setIdentityOrder`. No HANA-specific wrapper is needed.

Modeled routines and table types use the same entry point:

```java
Function function = new Function("ITEM_ROWS");
function.getReturning().toTable().getTable().getColumns()
    .add("ID", c -> c.setDataType(DataType.INT));
function.setStatement("BEGIN RETURN SELECT 1 AS ID FROM DUMMY; END");
List<SqlOperation> routineSql = registry.createSql(function, SqlType.CREATE);

Type type = new Type("ITEM_TYPE");
type.getColumns().add(new TypeColumn("ID").setDataType(DataType.INT));
List<SqlOperation> typeSql = registry.createSql(type, SqlType.CREATE);
```

For cross-schema export/recreation, serialize the containing `Schema` so parent
identity is retained, and enable `registry.getOptions().setDecorateSchemaName(true)`.
Direct routine EXECUTE grants read by the catalog reader are represented as
`RoutinePrivilege`; pass them to `registry.createSql(grant, SqlType.GRANT)` or
`SqlType.REVOKE`. Replays execute under the current database session's authority.

## Table statistics

`SqlType.ANALYZE` on a Schema `Table` generates `REFRESH STATISTICS ON` the table,
which refreshes all of its existing data statistics objects:

```java
var registry = dialect.createSqlFactoryRegistry();
registry.getOptions().setDecorateSchemaName(true);
var operations = registry.createSqlRequired(table, SqlType.ANALYZE);
```

HANA creates no data statistics objects by itself, and this operation does not
create any: a table without them fails with error 1089. Create them once with
`SqlType.CREATE_STATISTICS`:

```java
var creation = registry.createSqlRequired(table, SqlType.CREATE_STATISTICS);
```

This generates `CREATE STATISTICS ON` the table without options, so HANA builds a
histogram for each column and leaves out columns whose type it does not support, such
as `BLOB`. To choose the objects, configure the factory:

```java
var factory = (SapHanaCreateStatisticsFactory) registry.getSqlFactory(table, SqlType.CREATE_STATISTICS);
factory.setColumnNames(List.of("CUSTOMER_ID", "STATUS"));
factory.setStatisticsType(StatisticsType.SIMPLE);
factory.setRefreshType(RefreshType.AUTO);
var creation = factory.createSql(table);
```

`HISTOGRAM`, `SIMPLE` and `TOPK` create one object for each column; `SKETCH` and
`SAMPLE` create one object for all given columns together. Name the columns for those
two: without names HANA rejects a table that has an unsupported column (error 1092).
HANA has no `IF NOT EXISTS` for statistics, so creating the same type on the same
column again fails with error 1093.

Statistics objects are not part of the Schema model, so schema differences never
create them. On HANA express, deleted rows stayed in the refreshed row count until a
delta merge.

On 2027-01-01 `SapHanaAnalyzeTableDockerTest` passed on HANA express 2.00.088: two
statistics objects refreshed at once, quoted names, a table without statistics, a
missing table, and the creation of every statistics type with both refresh types. HANA Cloud inherits the factory and is unverified, as are older
Platform versions and missing privileges.

## Delta merges and key counters

`SqlType.OPTIMIZE` generates `MERGE DELTA OF` the table, which moves the delta storage of a
column table into its main storage. HANA does nothing when the delta is empty, so deleted
rows stay in the main storage then. `SapHanaOptimizeTableFactory.setForced(true)` adds
`FORCED_MERGE`, which removes them too, but not rows deleted so recently that HANA still
keeps them for older snapshots; repeat it later then. HANA refuses a row table.

Identity columns go on after the largest inserted key by themselves, so nothing is
restarted after a transfer. HANA has no statement that raises them further, so a higher
next value of the source is not applied. Sequences that column defaults use are raised
with `ALTER SEQUENCE ... RESTART WITH`. The check takes one value of the sequence, because
`M_SEQUENCES` does not show a restart that is not used yet.

On 2027-01-02 `SapHanaTableMaintenanceDockerTest` passed on HANA express 2.00.088. HANA
Cloud inherits both and is unverified.

## Staged row replacement

`targetPreparation: STAGED_REPLACE` and `INCREMENTAL` of a transfer job replace the rows of HANA tables
in one transaction. See the
[scope and limits](../../docs/gradle-plugin/direct-transfer.md#sap-hana-staged-row-replacement).

On 2027-01-02 `SapHanaAtomicTableReplacementDockerTest` passed on HANA express 2.00.088: refused tables, a
rollback after a rejected row, a wait for a writer while readers go on, and `INCREMENTAL`.

`SqlType.DROP` of a table generates a plain `DROP TABLE`. `CASCADE` would also drop the views that use
the table.

## Column masks, views, jobs and remote sources

These were verified on HANA express 2.00.088 by reading, dropping and recreating the objects.

| HANA object | Model |
| --- | --- |
| Column mask | `Column.maskingFunction` holds the expression after `USING`. Specifics `MASK_MODE` of the table or view is `SESSION USER` when it is not the default |
| View | `statement` holds the query, `columns` the names. Specifics: `IS_READ_ONLY`, `HAS_STRUCTURED_PRIVILEGE_CHECK`, `HAS_PARAMETERS` |
| Scheduler job | `Event`: specifics `CRON`, `starts`, `ends`, `enabled`, `remarks`. `statement` holds `PROCEDURE "S"."P" PARAMETERS "X"=1` |
| Remote source | `PublicDbLink`: `driverClassName` is the adapter, `dataSource` the configuration |

Example of a mask:

```java
table.getColumns().get("CARD").setMaskingFunction("'XX-' || RIGHT(CARD, 2)");
```

- HANA masks character columns only. A mask is dropped before its column changes to another
  type. All masks of a table share one mode, so a changed mode replaces them: the columns are
  not masked between the two statements.
- The catalog has only the query of a view, so the view is rebuilt from the query, columns and
  options. A view with parameters needs a complete CREATE in `definition`; generation fails
  otherwise. The catalog does not show `WITH CHECK OPTION`, so it is lost.
- A changed job or remote source is dropped and created again. The job then belongs to the user
  who runs the DDL. Jobs are read from HANA 2.0.
- HANA never shows the password of a remote source. Specifics `CREDENTIAL_TYPE` says that a
  technical user exists. Set `userId` and `password` before creating such a source, or remove
  `CREDENTIAL_TYPE`. Other credential types and data provisioning agents need explicit DDL.
  Without the rights to see `SYS.CREDENTIALS`, `CREDENTIAL_TYPE` can be missing.
- HANA refuses to drop a remote source while virtual tables use it.

## Compatibility and limits

Public method signatures and Schema XML/YAML formats are unchanged. Native
TINYINT metadata now has an unsigned Schema type, so a fresh read can differ
from previously saved signed-type metadata. Identifier quoting and corrected
index syntax can also change generated text.

HANA CREATE INDEX does not support IF NOT EXISTS; index generation emits a
plain CREATE even when the shared create-if-not-exists option is enabled.
An existing index therefore produces a database error rather than being
silently accepted. Schema `IndexType.Hash` is not a HANA index spelling; use
`InvertedHash` where supported, or a supported BTREE/INVERTED type.

Removing a column default emits DEFAULT NULL. Changes to an existing identity
sequence/generation mode or generated expression require an explicit migration and
are rejected by the column ALTER path. Remote synonyms use `dbLinkName` plus
target schema/object for the native three-part name; HANA 2+ metadata distinguishes
the current database from a remote database. This enhancement does not add
PostgreSQL-specific extensions or claim that all PostgreSQL features have
HANA equivalents.

The initial unit tests use synthetic catalog rows, SQL rendering and resolver
boundaries. The Docker follow-up below additionally executes representative
DDL and catalog-definition round trips on HANA Express 2.0. HANA Cloud,
older Platform revisions and
features outside the exercised objects remain unverified. No production or
externally hosted database was accessed.

## PostgreSQL comparison and remaining scope

This inventory compares registered readers and factories. A shared factory is
an implementation path, not proof that every advanced vendor option works.

| Area | HANA implementation | Remaining scope |
| --- | --- | --- |
| Resolution, quoting, numeric types | Platform/Cloud resolver tests, SQL tests and Platform Docker round trips | Actual older Platform and Cloud engines |
| Tables, columns, keys, checks, indexes | Native readers, modeled single/two-level partitions, three-level complete-DDL replay including indexes, expression/NSE/aging options, single-level HASH NUMA recreation, HANA CREATE/ALTER table/index paths | Three-level trees are opaque complete definitions, not editable modeled partition trees. Arbitrary modeled expressions, mixed modeled subpartition types and independent HASH load-unit overrides require explicit DDL. Live Cloud vector/fuzzy options are not verified |
| Views, routines, triggers | Views rebuilt from the catalog query, catalog DDL replay for routines and triggers, modeled SQLScript signatures and explicit security/default-schema clauses | Non-SQLScript engines and optional external language runtimes |
| User-defined types | HANA table types use shared Type columns and native CREATE TYPE | PostgreSQL enum/range/domain types have no automatic HANA conversion |
| Sequences and synonyms | CREATE/ALTER sequence, RESET BY restart fixture, native synonym namespaces and shared DROP paths | Actual remote database access and live Cloud/older-engine verification |
| Users, roles and privileges | Password-user lifecycle, restricted-user creation, local role lifecycle, user/role system privileges, object/schema/member/routine grants, explicit invalid/column-grant boundaries | External authentication providers, externally mapped roles and vendor authorization policies not represented by the shared model require explicit DDL. Column access uses an explicit projection view rather than silently broadening a grant |
| PostgreSQL extensions and special objects | PostgreSQL-specific extension/domain/rule/operator paths have no direct mapping here | Requires a defined HANA feature and representation, not reuse of PostgreSQL SQL |
| Operational settings | Shared operations and HANA lock, temporary-table and sequence batching paths | PostgreSQL catalog settings/maintenance operations do not establish HANA equivalents |

The tested native ALTER COLUMN forms reject replacement identity settings and
generated expressions. The dialect rejects these changes instead of dropping
columns or losing data. A deliberate data migration is a separate task.

No public Schema API, XML format, configuration field or module dependency was
added for table types or table-valued routines. Saved full definitions continue
to take precedence over supplemental modeled metadata.

## References

- [HANA reserved words](https://help.sap.com/docs/HANA_CLOUD_DATABASE_CN/e982e0f3783f4c099bb1d97cbe445673/28bcd6af3eb6437892719f7c27a8a285.html)
- [Platform TABLE_COLUMNS](https://help.sap.com/docs/SAP_HANA_PLATFORM/4fe29514fd584807ac9f2a04f6754767/2100d33a75191014868bbcd89274199c.html)
- [Platform REFERENTIAL_CONSTRAINTS](https://help.sap.com/docs/SAP_HANA_PLATFORM/4fe29514fd584807ac9f2a04f6754767/20ccc0a175191014901b88e6bc175c44.html)
- [Platform RENAME COLUMN](https://help.sap.com/docs/SAP_HANA_PLATFORM/4fe29514fd584807ac9f2a04f6754767/20fb2b8b7519101499d2c6bd37c81b32.html)
- [Platform RENAME TABLE](https://help.sap.com/docs/SAP_HANA_PLATFORM/4fe29514fd584807ac9f2a04f6754767/20fbadb2751910148b24d8d93aff01d4.html)
- [HANA CREATE SYNONYM](https://help.sap.com/docs/hana-cloud-database/sap-hana-cloud-sap-hana-database-sql-reference-guide/create-synonym-statement-data-definition)
- [Cloud non-unique INVERTED HASH restrictions](https://help.sap.com/docs/hana-cloud/sap-hana-cloud-migration-guide/non-unique-inverted-hash-index)
- [Platform FUNCTION_PARAMETERS](https://help.sap.com/docs/SAP_HANA_PLATFORM/4fe29514fd584807ac9f2a04f6754767/20a4c5c17519101481f89740396d2e7d.html)
- [Platform CREATE TYPE](https://help.sap.com/docs/SAP_HANA_PLATFORM/de2486ee947e43e684d39702027f8a94/c4338e0143c14e46bf751437769cc81b.html)
- [Platform ALTER TABLE](https://help.sap.com/docs/SAP_HANA_PLATFORM/4fe29514fd584807ac9f2a04f6754767/20d329a6751910149d5fdbc4800f92ff.html)
- [HANA GRANT](https://help.sap.com/docs/hana-cloud-database/sap-hana-cloud-sap-hana-database-sql-reference-guide/grant-statement-access-control)
- [Platform partition clauses](https://help.sap.com/docs/SAP_HANA_PLATFORM/4fe29514fd584807ac9f2a04f6754767/ca6a99bbfcd94be9ab8020a86f43caae.html)
- [HANA timestamp precision](https://help.sap.com/doc/a2e5971d49834708b52c0fbbebd6c85e/2.0.03/en-US/Remote_Data_Sync_Administration_Guide_en.pdf)
- [Platform NSE load units](https://help.sap.com/docs/SAP_HANA_PLATFORM/6b94445c94ae495c83a19646e7c3fd56/6599685a709c4dab85e5b33e56ec977d.html)
- [Platform NSE partition syntax](https://help.sap.com/docs/SAP_HANA_PLATFORM/6b94445c94ae495c83a19646e7c3fd56/322bb45b63fd4d3c90ca4baf5e7558df.html)
- [RANGE-HASH syntax and HASH bucket semantics](https://help.sap.com/docs/hana-cloud-database/sap-hana-cloud-sap-hana-database-administration-guide/truncating-partitions?locale=en-US)
- [Fulltext synchronization mode encodings](https://help.sap.com/doc/PRODUCTION/95545fb91e744a87a43fae1ca08a61cf/2.0.00/en-US/SAP_HANA_Search_Developer_Guide_en.pdf)
- [Platform DROP FULLTEXT INDEX](https://help.sap.com/docs/PRODUCT_ID/4fe29514fd584807ac9f2a04f6754767/20d66989751910148a64a797565ad4dc.html)
- [Cloud removed Platform features](https://help.sap.com/docs/hana-cloud-database/sap-hana-cloud-sap-hana-database-sql-reference-guide/migration-related-impacts-to-sql-and-sqlscript-due-to-differences-in-feature-support)
- [Cloud fuzzy-index monitoring](https://help.sap.com/docs/hana-cloud-database/sap-hana-cloud-sap-hana-database-search-developer-guide/monitoring-views?locale=en-US)
- [HANA ALTER SEQUENCE](https://help.sap.com/docs/hana-cloud-database/sap-hana-cloud-sap-hana-database-sql-reference-guide/alter-sequence-statement-data-definition)
- [Platform CURRENT_DATABASE](https://help.sap.com/docs/SAP_HANA_PLATFORM/4fe29514fd584807ac9f2a04f6754767/7ddcb499036a483ab18ecb19816e6708.html)
