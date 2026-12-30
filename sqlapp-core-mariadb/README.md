# MariaDB dialect enhancement

## Packages and package bodies

MariaDB 10.3.5+ reads Package and PackageBody objects into the existing Schema
collections and generates native CREATE, replacement and DROP SQL. Before 11.4,
packages use Oracle SQL mode (PL/SQL); 11.4+ also supports SQL/PSM in ordinary
mode. The new Mariadb10_35 branch preserves older readers: 10.3.0–10.3.4 and
an offline 10.3 without a patch do not enable packages. Supply the exact patch
for offline resolution. Numeric TINYINT(1) variants use the same boundary.

Use the existing schema readers and the context-aware high-level entry point:

```java
var dialect = DialectResolver.getInstance().getDialect(sourceConnection);
var reader = dialect.getCatalogReader().getSchemaReader();
reader.setSchemaName("app");
var schema = reader.getAllFull(sourceConnection).getFirst();
var specification = schema.getPackages().get("tools");
MariadbPackages.create(targetConnection, specification);
// MariadbPackages.replace(targetConnection, specification);
// MariadbPackages.replaceBody(targetConnection, schema.getPackageBodies().get("tools"));
// MariadbPackages.drop(targetConnection, specification);
```

Import MariadbPackages from dev.sqlapp.data.db.dialect.mariadb.util. CREATE needs
the destination package to be absent. A specification finds its body through
the containing Schema, so keep both collections attached. Replacement checks
all target definitions before modifying the specification. Replacing a
specification drops the native body; the helper refuses an omitted target body
when one already exists and restores an attached target body afterwards.
Native OR REPLACE retains grants; DROP removes native package grants.

Each reader uses two set-based queries regardless of object count: the server's
charset inventory and the selected mysql.proc rows. It reads raw body rather
than relying on body_utf8, which is empty for packages on affected older
releases, and converts each source using its recorded client charset on the
server. No per-package SHOW CREATE is used. Reading requires SELECT on db,
name, type, definer, security_type, comment, sql_mode, character_set_client,
collation_connection, db_collation, created, modified and body in mysql.proc.
With readStatement disabled, body and charset conversion are omitted and the
metadata is not sufficient for recreation. Missing permission/source/charset
fails explicitly. A raw definer with ambiguous multiple @ separators is refused
rather than assigned to a guessed account.

The complete executable CREATE text is authoritative in definition; private
variables, routines and initialization blocks remain inside it. Package routines
are not duplicated as standalone Function or Procedure objects. SQL mode,
connection collation and creation database collation are retained in specifics.
An explicit mariadb_sql_mode_empty marker retains empty SQL mode through XML;
nonempty mysql_sql_mode overrides it. The helper composes MySqlStoredObjectContext
with collation preservation,
restoring SQL mode, current database and connection collation even on failure.
The target database collation must match the recorded creation collation.
Source text travels through the JDBC connection encoding, so the recreated
client-charset label can be normalized; this does not promise byte-identical
mysql.proc metadata. Raw factory SQL must run under the recorded creation
context; SET STATEMENT cannot safely change parser mode or client encoding.

Use a dedicated auto-commit connection with a selected current database. Active
transactions are refused before DDL. DDL commits independently: body creation
can fail after the specification succeeds, and earlier DDL is not rolled back.
Keep the target Schema and inspect both database objects before retrying.
Required CREATE ROUTINE / ALTER ROUTINE and definer privileges are checked by
the server. Coordinate concurrent DDL and package calls; replacement resets
session package state. Cross-version PL/SQL-to-SQL/PSM translation, automatic
renaming and preserving in-memory package state are outside this scope.
Change source/comments in definition; shadowed statement/remarks changes and
implicit rename/move are refused.

PACKAGE and PACKAGE BODY routine grants are read and generated from 10.3.5,
using ROUTINE_KIND in specifics, preserving user/role identity and grant options.
Use MariadbPackages.grant / revoke to apply the existing privilege factories
under a parse-compatible mode, also before 11.4. Native package grants can store
UTF-8 identifiers interpreted as latin1 in mysql.procs_priv. The reader resolves
both native and legacy-encoded identities against mysql.proc in one additional
bulk query, retaining raw names in specifics when they differ. Multiple native
matches fail; unmatched grants retain an ORPHAN diagnostic and cannot be replayed.
No system-table repair or unverified decoding is performed. Package grant reads
therefore also require SELECT on mysql.proc (db, name, type).
Older MariaDB and MySQL continue to reject these kinds. Schema XML and shared
model APIs are unchanged; only the MySQL privilege reader/factory extension
hooks are shared. See [CREATE PACKAGE](https://mariadb.com/docs/server/reference/sql-statements/data-definition/create/create-package),
[CREATE PACKAGE BODY](https://mariadb.com/docs/server/reference/sql-statements/data-definition/create/create-package-body)
and [mysql.proc](https://mariadb.com/docs/server/reference/system-tables/the-mysql-database-tables/mysql-proc-table).

On 2026-12-30, MariadbPackageLifecycleDockerTest passed on test-owned MariaDB
10.3.39, 10.5.29, 11.4.14, 11.8.10 and 12.1.2 with Connector/J 4.0.0. Oracle
mode is covered on all five; SQL/PSM and opposite ambient SQL mode on 11.4+.
Coverage includes quoted Japanese identities, private variables/initialization,
XML recreation, specification/body replacement, body retention safeguards,
context restoration after failure, native encoded grant identities and replay,
constant metadata query counts, and missing metadata SELECT. A sixth test on
12.1.2 seeds latin1 source bytes with the container's native client, verifies
recreation through UTF-8 JDBC, and checks active-transaction, schema-collation
and denied-CREATE guards. Exact 10.3.5 introduction is unit-tested only.
No external/production database was used; crash, replication, Galera and failover
were not tested. MySQL 5.7 and 8.4 native DDL/context recreation regression tests
also passed; their package support remains disabled.

## Index maintenance

MariaDB 10.5+ supports explicit, whole-table InnoDB rebuilds through the normal
planMaintenance / applyMaintenance workflow:

```yaml
indexes:
  - id: rebuild-orders
    tables: [app.orders]
    strategy: REBUILD
```

A permanent, unpartitioned InnoDB table is one operation covering its data and
all indexes. Native ALTER TABLE FORCE with ALGORITHM=INPLACE and LOCK=NONE keeps
the definition and refuses unsupported online shapes; there is no automatic
lock escalation. Explicit offline execution needs INDEX_REBUILD_OFFLINE and
uses LOCK=EXCLUSIVE. Short metadata locks are still required online. PROCESS,
metadata visibility and effective ALTER privileges are required. MariaDB does
not supply logical per-index fragmentation; reports leave these metrics null
and threshold policies are rejected. No statistics-update operation is added.

Catalog reads are set-based (two statements for inventory or selected IDs).
A per-operation SHOW CREATE TABLE check detects session temporary shadows,
which catalogs before 11.2 cannot expose. IDs are checked before execution;
cooperative maintenance run locks do not fence external DDL. Coordinate DDL
through completion and pin one server. DDL commits independently; a timeout or
lost connection can have an uncertain outcome, so inspect the table and records
before retrying. Replication, Galera, failover and crash behavior are untested.
See the [guide](../docs/gradle-plugin/index-maintenance.md#mariadb) for policies,
permissions and limits. Shared APIs add an optional strategy and TABLE unit;
existing YAML retains its previous behavior. See [upgrade notes](../docs/upgrading.md#explicit-index-rebuild-strategy).

Verification on 2026-12-30: MariadbIndexMaintenanceDockerTest passed on local
10.5.29, 11.4.14, 11.8.10 and 12.1.2 containers with Connector/J 4.0.0, plus
lower_case_table_names=1 on 10.5.29. It covers command planning/approval/apply,
one operation for multiple indexes, generated columns/CHECK/unique constraints,
auto-increment state, quoted Japanese names, online/offline permission, PROCESS
and ALTER denial, temporary shadows, metadata lock timeout, cooperative locks,
identity drift and constant inventory query counts. Exact 10.5.0 gating is
unit-tested only; no external database, crash, replication or failover was used.

## Verified table replacement

MariaDB 10.6.1+ supports the existing JDBC_DIRECT transfer path with:

```yaml
targetPreparation: TABLE_REPLACE
schemaMode: REQUIRE_EXISTING
verify: true
```

Use an existing permanent, unpartitioned InnoDB target, with all selected
tables in one schema. The target connection must select a default database for
the transfer checkpoint table. The standard transfer entry point reviews the
originals and random stage names, creates native LIKE clones, copies and
verifies every stage, then publishes one table at a time. No new configuration
or API is required. STAGED_REPLACE retains its transactional meaning.

Publication exchanges target and stage using one three-leg RENAME TABLE
statement; the original table is retained under the stage name. InnoDB table
IDs and normalized native CREATE definitions are checked before/after the
exchange. Only the table name and dynamic AUTO_INCREMENT counter are excluded
from the definition fingerprint; columns, indexes, generated columns, CHECKs
and table options remain checked. Clones whose definition differs are rejected.
After every table is published, the shared workflow removes the old stages
with recorded-ID guards. Native name-bound privileges remain name-bound.
Views referencing the unchanged target name continue to resolve to that name.

Incoming/outgoing foreign keys, triggers, partitions, temporary tables (including
shadows), views as targets, system-versioned tables and other engines are
rejected. Operations require auto-commit and no active transaction, including
one started manually while auto-commit is enabled. SELECT and TRIGGER must be
granted directly at global/schema/table scope to prove complete metadata
visibility; role-only grants for those two permissions are not accepted.
PROCESS is required for the InnoDB identity/dependency catalogs. Normal CREATE,
ALTER, DROP and INSERT permissions are also needed for cloning/exchange/cleanup.
Grant permissions on the selected schema so random stage names are covered.

Object/dependency/permission inspections are batched. One SHOW CREATE TABLE per
existing object is the exception: MariaDB has no bulk equivalent containing all
engine options, and pre-11.2 catalogs do not expose temporary-table shadows.
For existing objects, inspection uses eight fixed queries plus one definition query per
table; no extra queries are issued for individual columns or indexes.
SHOW CREATE temporarily pins its own quoting/SQL mode using SET STATEMENT;
session settings are restored by the server. DDL metadata-lock waits are bounded
to five seconds; cooperative publishers use nonblocking, sorted advisory locks.

These are optimistic ID/DDL guards, not exclusion of arbitrary writers or DDL.
Quiesce external writes and schema changes through publication AND cleanup.
Use a pinned single-server connection endpoint: IDs are server-local, and
failover/load-balanced/Galera or replicated publication is not qualified.
Locks coordinate this provider only. Late noncooperating DDL can change the
object between checks and RENAME/DROP; no compare-and-swap guarantee is claimed.
An uncertain publication retains evidence rather than rolling back or deleting
old stages automatically. A job is atomic per table, never across all tables.
Copy/verification failure preserves original targets. On publication/cleanup
failure, inspect retained names, IDs, Outcome and publication-state.json before
fresh review/retry; do not assume earlier publications were rolled back.

The 10.6.1 dialect boundary is explicit: include the patch version when resolving
10.6 offline. 10.6.0 and unqualified 10.6 retain the previous 10.5 branch; 10.7+
inherits the new branch without changing its partition capabilities. Numeric
TINYINT(1) variants use the same boundary. MySQL and other products do not
inherit this provider. Shared interfaces, Schema XML and YAML formats are unchanged.
See [RENAME TABLE](https://mariadb.com/docs/server/reference/sql-statements/data-definition/rename-table)
and [atomic DDL](https://mariadb.com/docs/server/reference/sql-statements/data-definition/atomic-ddl).

On 2026-12-30, `MariadbTablePublicationLifecycleDockerTest` passed on disposable
10.6.28, 11.4.14, 11.8.10 and 12.1.2 with Connector/J 4.0.0; 10.6.28 was also
run with lower_case_table_names=1, and 10.5.29 was verified to reject publication.
Tests cover quoted/Unicode names, auto-increment/generated/CHECK/index clones,
views, ID/DDL drift, query counts, temporary shadows, unsupported dependencies
and engines, transaction rejection, permissions, cooperative races, lock-wait
failure and detection of late noncooperating DDL with retained old rows.
The standard transfer command completes verified publication and guarded cleanup
on 10.6/12.1, and retains originals/stages after an injected copy failure.
The exact 10.6.1 introduction boundary is unit-tested only. No server-crash,
replication, Galera or failover test was run, and no external database was used.

## Sequence batch fetch

MariaDB's 10.3+ sequence-capable dialects support batch fetch through the
existing high-level generator:

```java
var sequence = new Sequence("order_ids").setSchemaName("app");
try (var generator = new SequenceValueGenerator(connection, dialect, sequence)) {
    var values = generator.generateValues(2501);
}
```

The generator uses at most 1,000 values per JDBC query, so 2,501 values use
three queries. SequenceGetter is also supported for cached individual reads.
The underlying SEQUENCE_NEXT_VALUES factory binds one integer count through
context and fetches actual NEXT VALUE FOR results. Direct queries can exceed
1,000; the row generator covers every positive Java int. Zero or negative
direct SQL counts return no rows and consume no values. Use nonnegative int
counts with the high-level APIs.

The query uses constant rows, without recursive CTEs, helper tables, a selected
default database when the schema is specified, or the separate SEQUENCE
row-generator storage engine. It does not change session recursion settings.
Rows are ordered and materialized before evaluating NEXT VALUE FOR, preserving
the native sequence order within the returned batch. Names are always quoted;
omitting the schema uses the connection's default database. INSERT on the
sequence is required; SELECT alone is insufficient.

Returned values are not extrapolated from model metadata, so non-unit/negative
increments, CYCLE and large values retain server semantics. The generator checks
the final count and rejects null/incomplete results. It does not change the
Schema sequence's stored nextValue, cache, increment or bounds. Explicit
sequence preallocation for non-identity columns is enabled; AUTO_INCREMENT and
identity-sequence preallocation are unchanged. Other database products and
shared API/XML formats are unchanged.

A batch is not an atomic reservation of a contiguous range. Concurrent callers
and server caches may produce gaps; CYCLE can repeat values. Rollback does not
return consumed values. Exhaustion, permission errors, missing sequences and
other server failures propagate; an unsuccessful batch may already have
consumed values and must not be retried on the assumption that nothing changed.
The factory does not read or alter sequence state before each request.
See [NEXT VALUE FOR](https://mariadb.com/docs/server/reference/sql-structure/sequences/sequence-functions/next-value-for-sequence_name)
and [sequence overview](https://mariadb.com/docs/server/reference/sql-structure/sequences/sequence-overview).

On 2026-12-30, `MariadbSequenceBatchDockerTest` passed on disposable 10.3.39,
10.5.29, 11.4.14, 11.8.10 and 12.1.2 with Connector/J 4.0.0. Coverage includes
quoted cross-schema names without a default database, zero/negative direct
counts, a direct 1,001-row query, 2,501 values in three queries, cached reads,
non-unit/negative increments, ascending/descending CYCLE, exhaustion during a
batch, signed 64-bit values, unsigned values beyond Long on 11.8/12.1,
rollback, missing objects, INSERT versus SELECT permission, SQL modes and two
concurrent cached connections. Recursion was disabled in the main connection.
The early 10.3 dialect boundary and numeric variants are unit-tested only;
replicated/multi-primary deployments and failover were not run. No external or
production database was used.

## User creation and deletion

MariaDB 10.0+ generates CREATE/DROP for User. Supply an explicitly quoted user
and host, and a nonempty plaintext password at runtime for CREATE:

```java
var user = new User(MySqlAccount.name("reader", "localhost"));
user.setPassword(runtimePassword);
var registry = dialect.createSqlFactoryRegistry();
var create = registry.createSqlRequired(user, SqlType.CREATE);
var drop = registry.createSqlRequired(user, SqlType.DROP);
```

CREATE selects mysql_native_password explicitly and derives its native verifier
from the supplied UTF-8 password using the JDK digest provider. The SQL contains
the verifier, not plaintext, and is independent of NO_BACKSLASH_ESCAPES and
old_passwords. The verifier and generated SQL are still credentials: protect
them and do not publish or log them. A server requiring plaintext password
validation may reject verifier-based creation; its error is propagated.
Null/empty passwords, NUL and invalid Unicode fail without echoing the value.
An existing hash passed to User.setPassword is treated as plaintext, not reused.

This is provisioning with an explicitly supplied password, not authentication
configuration restoration. Metadata and default Schema XML never supply
passwords, verifiers, plugins or alternative authentication methods. Reattach
runtime credentials to an XML-loaded User before CREATE. Socket/PAM/ed25519,
multiple authentication methods, TLS requirements, resource limits, lock/expiry
policy and password-policy round trips are outside this implementation.
Admin, lock/expiry dates, external identity, default schema and specifics other
than host are rejected on CREATE rather than silently ignored. Restore
memberships and privileges separately after creating users and roles.

The dedicated user reader uses one query on `mysql.user`, retaining quoted
user-plus-host identities and host in `specifics`. Same-named accounts on
different hosts remain distinct; anonymous users retain their empty user name.
From 10.0.5 the query excludes roles with is_role; the earlier query does not
reference that column. SELECT on User and Host is required, plus is_role from
10.0.5. Neither credential columns nor one query per account is needed.
Use the reader's setObjectName with a complete quoted account for one host,
or a raw user name for all its hosts. Blank filters fail; quote an anonymous
account explicitly. Missing SELECT permission fails the read.

CREATE/DROP operate on one account, without OR REPLACE, IF EXISTS/IF NOT EXISTS,
CASCADE or FORCE. Missing accounts on DROP and existing accounts on CREATE
fail on the server. DROP needs no password and does not terminate existing
sessions or remove schema objects owned by the user. CREATE requires global
CREATE USER or INSERT on the mysql database; DROP requires global CREATE USER
or DELETE on that database. Read-only metadata permissions do not authorize
these operations. ALTER/rename, automatic grant reconciliation and one-call
Catalog provisioning are outside this scope. Other products and the shared
model/XML format are unchanged.
See [CREATE USER](https://mariadb.com/docs/server/reference/sql-statements/account-management-sql-statements/create-user),
[native password authentication](https://mariadb.com/docs/server/reference/plugins/authentication-plugins/authentication-plugin-mysql_native_password)
and [DROP USER](https://mariadb.com/docs/server/reference/sql-statements/account-management-sql-statements/drop-user).

On 2026-12-30, `MariadbUserDockerTest` passed on disposable 10.0.38, 10.1.48,
10.3.39, 10.5.29, 11.4.14, 11.8.10 and 12.1.2 with Connector/J 4.0.0.
It covers native creation/login with quoted, Unicode, backslash and newline
passwords; old_passwords=1 and NO_BACKSLASH_ESCAPES; host-specific and anonymous
accounts; role exclusion; XML without credentials; deletion/recreation and
membership/default/privilege replay; duplicate/missing accounts; filters;
column-limited metadata SELECT; and denied CREATE/DROP. The pre-10.0.5 catalog
path and numeric dialect variants are unit-tested only. No external or
production database was used. Password-validation plugins and external or
alternative authentication methods were not tested.

## Table, view and column privileges

MariaDB 10.0+ reads explicit table/view and column grants through the Catalog
ObjectPrivilege and ColumnPrivilege readers, using one query per reader.
Generate GRANT/REVOKE with the existing registry entry point:

```java
var registry = dialect.createSqlFactoryRegistry();
var operations = registry.createSqlRequired(privilege, SqlType.GRANT);
```

The schema and object name are required; column grants also require a column.
User identities retain both user and host, including anonymous users. Hostless
roles require 10.0.5+ and preserve `GRANTEE_KIND=ROLE` in `specifics` through XML.
Existing users, roles and target objects are prerequisites for replay.

Readers require SELECT on Host, User, Db, Table_name and Table_priv in
`mysql.tables_priv`; column reads also need Host, User, Db, Table_name,
Column_name and Column_priv in `mysql.columns_priv`. From 10.0.5 both readers
also require Host, User and is_role in `mysql.user`. Credential columns are
not needed. Missing permission or unresolved identities fail explicitly.
The 10.0.0–10.0.4 queries omit the role catalog column.

Only direct grants are represented; global/database privileges, inherited role
rights and grantor provenance are outside this scope. Empty table privilege
sets are not expanded from aggregated column privileges. A lone Grant bit is
represented as ObjectPrivilege with privilege `GRANT OPTION`. The legacy
catalog token Delete versioning rows becomes `DELETE HISTORY`, supported by
the 10.3+ factory for engines with system-versioned tables.

MariaDB stores column WITH GRANT OPTION at table scope. ColumnPrivilege
grantable therefore reflects the table's Grant bit, and generated grants with
that flag include a warning comment. Revoking a column privilege does not
revoke the table's Grant bit: explicitly REVOKE the ObjectPrivilege
`GRANT OPTION` when removing delegation. GRANT without the flag is additive
and does not downgrade an existing option. Restore an exact snapshot onto a
clean privilege state, or explicitly revoke obsolete privileges/options first.
See [GRANT](https://mariadb.com/docs/server/reference/sql-statements/account-management-sql-statements/grant),
[tables_priv](https://mariadb.com/docs/server/reference/system-tables/the-mysql-database-tables/mysql-tables_priv-table)
and [columns_priv](https://mariadb.com/docs/server/reference/system-tables/the-mysql-database-tables/mysql-columns_priv-table).

On 2026-12-30, `MariadbTablePrivilegeDockerTest` passed on disposable 10.0.38,
10.1.48, 10.3.39, 10.5.29, 11.4.14, 11.8.10 and 12.1.2 with Connector/J
4.0.0. It covers users, roles, anonymous accounts, PUBLIC on 11.4+, standalone
grant options, column grant-option scope, history deletion on 10.3+,
XML/revoke/regrant, NO_BACKSLASH_ESCAPES, filters and column-limited SELECT
permissions. The pre-role catalog path is unit-tested only; no external or
production database was used.

## Role creation and deletion

MariaDB 10.0.5+ generates CREATE/DROP for the existing Role model:

```java
var registry = dialect.createSqlFactoryRegistry();
var role = new Role("reader");
var create = registry.createSqlRequired(role, SqlType.CREATE);
var drop = registry.createSqlRequired(role, SqlType.DROP);
```

SQL uses the raw, hostless role name as one quoted identifier. An at-sign is
part of the name, not a user/host separator. Blank names, NUL, and the reserved
PUBLIC/NONE names fail explicitly. CREATE rejects Role.grantable=true: ADMIN
OPTION belongs to each RoleMember edge. No shared model or XML format changes
are required, and other database products retain their existing factories.

Generated CREATE explicitly uses WITH ADMIN CURRENT_USER, MariaDB's default:
the creator receives an ADMIN OPTION membership. Role definitions do not carry
memberships or object privileges; restore those separately after creating all
roles. For an exact snapshot, keep creator edges while applying the required
grants, then explicitly revoke any automatically created creator edges absent
from the source snapshot. No automatic privilege reconciliation is performed.
Existing user accounts and target schema objects are still prerequisites.

CREATE/DROP operate on one role and omit OR REPLACE and IF EXISTS/IF NOT EXISTS.
An existing role on CREATE, missing role on DROP, or insufficient permission is
a server error. CREATE needs global CREATE USER or INSERT on the mysql
database; DROP needs global CREATE USER or DELETE on the mysql database.
The existing role reader needs SELECT on User and is_role in `mysql.user` and
retains its single-query implementation. Metadata permissions do not permit
creation or deletion by themselves.

DROP removes the role's privileges and membership edges. It does not clear
saved default-role names or deactivate the role in existing sessions. Use the
explicit default-role operation when a saved default must be cleared. Role
renaming/ALTER and one-call Catalog provisioning are outside this scope.
See [CREATE ROLE](https://mariadb.com/docs/server/reference/sql-statements/account-management-sql-statements/create-role)
and [DROP ROLE](https://mariadb.com/docs/server/reference/sql-statements/account-management-sql-statements/drop-role).

On 2026-12-30, `MariadbRoleDockerTest` passed on disposable 10.0.38, 10.1.48,
10.5.29, 11.4.14, 11.8.10 and 12.1.2 with Connector/J 4.0.0. It covers
hostless names with quotes, at-signs, non-ASCII characters and backslashes;
creation, metadata/XML, deletion, recreation, nested/user memberships and
privilege restoration; creator-edge reconciliation; duplicate/missing roles;
NO_BACKSLASH_ESCAPES; metadata filters and column-limited SELECT; and denied
CREATE/DROP. The exact 10.0.5 introduction boundary and numeric dialect
variants are unit-tested only. No external or production database was used.

## Role memberships

MariaDB 10.0.5+ reads direct role memberships, including role-to-role edges and
WITH ADMIN OPTION, through `dialect.getCatalogReader().getRoleMemberReader()`.
Full Catalog reads populate `catalog.getRoleMembers()`. The reader uses one
query joining `mysql.roles_mapping` and `mysql.user`; it does not expand
inherited/transitive edges or issue queries for individual users or roles.
User names include the host. Role names are raw, hostless identifiers and keep
`GRANTEE_KIND=ROLE` in `specifics` through Schema XML round trips.

Use the SQL registry's `SqlType.GRANT` or `SqlType.REVOKE` for ordinary additive
membership changes. GRANT can add ADMIN OPTION but does not remove an existing
one. Neither operation changes saved default roles. A member with its default
flag set emits a SQL warning explaining this separation.
For metadata restoration, use the explicit native factory:

```java
var members = dialect.getCatalogReader().getRoleMemberReader().getAll(connection);
MariadbGrantRoleMemberFactory grants = dialect.createSqlFactoryRegistry()
    .getSqlFactory(new RoleMember(), SqlType.GRANT);
var operations = grants.createRestoreSql(members);
```

Supply ALL direct memberships for each included recipient. This generates
grants, restores exact ADMIN OPTION flags (including downgrades), then sets one
default role or NONE for each included user. Omitted recipients are untouched;
unrelated existing edges are not revoked. Duplicate edges with conflicting
flags and multiple defaults for one user fail before SQL is returned. Accounts
and roles must already exist; this feature does not create them. Generated SQL
is not executed and makes no atomic-publication guarantee.

For individual changes, `createAdminOptionSql(member, false)` removes only the
admin option and retains the edge. `createDefaultRoleSql(account, roleName)`
sets a user's default explicitly; pass null for the role name to clear it.
Default roles and the `mysql.user.default_role` column require 10.1.1+;
10.0 readers never reference that column. Offline 10.1 resolution needs the
patch version to enable defaults. A default-role request against an older or
unqualified 10.1 dialect fails explicitly. The new 10.1.1 dialect and numeric
TINYINT(1) variant use the same boundary.

The default flag describes only defaults attached to current direct edges.
MariaDB retains a saved default after its edge is revoked or its role is
dropped; that dormant setting is outside the RoleMember model. Use the explicit
default-role operation when such a saved setting must be cleared. Roles cannot
have a user default role.

To filter, `setGrantee` accepts a quoted user/host account or a raw role name.
Use `MariadbRoleMemberReader.setGranteeRoleName` for a raw role name beginning
with a quote character. Setting both filters, malformed accounts and blank
role filters fail explicitly. Filter values are bound, not concatenated SQL.

The dedicated reader needs SELECT on Host, User, Role and Admin_option in
`mysql.roles_mapping`, and Host, User and is_role in `mysql.user`; 10.1.1+ also
needs default_role. Credential fields are not selected. Missing permissions or
unresolved principal kinds fail rather than returning partial membership data.
Applying GRANT/REVOKE requires authority to administer the role; changing another
user's default also needs the server's mysql privilege-table write permission.
See [role mappings](https://mariadb.com/docs/server/reference/system-tables/the-mysql-database-tables/mysql-roles_mapping-table),
[REVOKE](https://mariadb.com/docs/server/reference/sql-statements/account-management-sql-statements/revoke)
and the [10.1.1 default-role introduction](https://mariadb.org/mariadb-10-1-1-default-roles/).

On 2026-12-30, `MariadbRoleMemberDockerTest` passed on disposable MariaDB
10.0.38, 10.1.48, 10.5.29, 11.4.14, 11.8.10 and 12.1.2 with Connector/J 4.0.0.
It covers host-specific users, nested roles, quoting, XML round trips,
GRANT/REVOKE, admin-only downgrades, explicit default restoration/clearing,
saved defaults after REVOKE, untouched recipients, bound filters, missing
permissions, column-limited reads and rejection of unauthorized GRANT.
10.0.5 and 10.1.1 introduction boundaries are unit-tested; those exact early
patches were not run on a server. MySQL-compatible products retain their
existing membership providers; only the MariaDB module enables these factories.

## Routine privileges

MariaDB 10.0+ reads explicit FUNCTION and PROCEDURE privileges through
`dialect.getCatalogReader().getRoutinePrivilegeReader()`; a full Catalog read
also loads them into `catalog.getRoutinePrivileges()`. Generate each privilege
with the ordinary SQL registry using `SqlType.GRANT` or `SqlType.REVOKE`.
The reader fetches all requested grants in one query from `mysql.procs_priv`.
When package grants exist, one additional bulk mysql.proc lookup resolves native
identities; FUNCTION/PROCEDURE-only reads retain the original one-query path.
It preserves EXECUTE, ALTER ROUTINE, WITH GRANT OPTION and standalone GRANT
OPTION, and distinguishes a function and procedure with the same name.

User grantees retain both user and host. Hostless role grantees are supported
from 10.0.5, using `mysql.user.is_role`; earlier readers never reference that
column. Role metadata keeps the raw role name and `GRANTEE_KIND=ROLE` in
`specifics`, so XML round trips also retain the correct GRANT/REVOKE syntax.
For hand-authored grants, use a `Role` grantee or set `GRANTEE_KIND=ROLE`;
ordinary user grants use the existing quoted user/host account identity.
Roles and accounts must already exist: this feature does not create them or
change role memberships. PUBLIC grants use the same hostless role representation.

Reading requires SELECT on the Host, User, Db, Routine_name, Routine_type and
Proc_priv columns of `mysql.procs_priv` and, from 10.0.5, the Host, User and
is_role columns of `mysql.user`. No password, authentication plugin or hash
column is selected. An inaccessible catalog fails explicitly rather than
returning an empty or partial privilege list. Global/database-level inherited
privileges and grantor provenance are not replayed by this reader.
PACKAGE/PACKAGE BODY grants are supported from 10.3.5; earlier versions fail
explicitly. See the [package scope](#packages-and-package-bodies).

The model and Schema XML format are unchanged. A full MariaDB Catalog read now
includes routine privileges and requires the SELECT permissions above. MySQL,
Aurora MySQL, TiDB and OceanBase keep their existing reader selection and
account syntax. See the MariaDB references for
[routine grant storage](https://mariadb.com/docs/server/reference/system-tables/the-mysql-database-tables/mysql-procs_priv-table),
[role identity](https://mariadb.com/docs/server/reference/system-tables/the-mysql-database-tables/mysql-user-table)
and [GRANT](https://mariadb.com/docs/server/reference/sql-statements/account-management-sql-statements/grant).

On 2026-12-30, `MariadbRoutinePrivilegeDockerTest` passed on disposable servers
10.0.38, 10.5.29, 11.4.14, 11.8.10 and 12.1.2 with MariaDB Connector/J 4.0.0.
It covers users with distinct hosts, hostless roles, PUBLIC on 11.4+, quoted
names, grant-only rows, grant options on users and roles, GRANT/REVOKE and XML
round trips, NO_BACKSLASH_ESCAPES, missing SELECT permission and column-limited
catalog access. On 11.4+, it also verifies explicit failure on a package grant.
The pre-role 10.0.5 boundary is covered by unit SQL tests; 10.0.0–10.0.4 was not
run on a server. Account/role creation and membership replay remain outside
this feature. Local container connections explicitly disable TLS because these
test containers have no TLS configuration; production connection settings are
unchanged.

## Transform models

MariaDB 10.5+ supports VIEW, TABLE and INCREMENTAL through the existing
`ExecuteMigrationModelsCommand`, `MigrationModelRunner`, Gradle
`executeMigrationModels` and `runMigrationPipeline` entry points. Add this
module at runtime; it already includes MariaDB Connector/J. No new mandatory
model configuration is required. Older MariaDB Dialects retain their existing
behavior and do not resolve a Transform executor. MySQL and Aurora providers
remain separate.

Select an existing default database and configure UTC and utf8mb4, for example:

```text
jdbc:mariadb://localhost:3306/work?connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true
```

The session must report `time_zone='+00:00'`, `character_set_connection=utf8mb4`,
enabled `innodb_strict_mode`, STRICT_TRANS_TABLES or STRICT_ALL_TABLES,
NO_ZERO_DATE, NO_ZERO_IN_DATE, ERROR_FOR_DIVISION_BY_ZERO and
NO_ENGINE_SUBSTITUTION. ORACLE and EMPTY_STRING_IS_NULL modes are unsupported.
The executor validates these settings without changing them. Load inputs before
running models. Database names containing backticks are unsupported; identifiers
must fit 64 characters. `lower_case_table_names` controls table identity and is
retained by the inherited Schema reader for PUBLISH selection.

```yaml
models:
  - name: order_totals
    materialized: incremental
    columns:
      - {name: id, type: INT}
      - {name: amount, type: "DECIMAL(12,2)"}
    primaryKey: [id]
    query: SELECT id, amount FROM incoming_orders
```

TABLE replaces rows while retaining the managed table and dependent views.
INCREMENTAL inserts new keys and updates matching complete primary keys without
deleting absent keys. Composite and key-only models, empty deltas, parameters,
`isIncremental`, fixtures and reviewed fullRefresh use the existing model
semantics. Schema/PK changes are refused even with fullRefresh. VIEW currently
requires parameter-free SQL and preserves compatible managed views only.

The MySQL-compatible staging/publication algorithm is shared in the existing
MySQL module; database-independent transaction and publication evidence are in
core. MariaDB supplies native table factories, `utf8mb4_nopad_bin`, float
comparison and catalog DEFAULT semantics. This reuses the existing module
dependency. Strings and keys preserve case and trailing spaces. TINYINT
inference remains numeric; BOOLEAN accepts 0/1. A SELECT is evaluated once into
a temporary InnoDB stage, copied into its typed stage and checked for value
changes before publication. Warning-producing statements and silent rounding,
truncation, padding, temporal precision loss and invalid/duplicate keys fail.
Use explicit casts in model SQL for intentional conversions. The scalar type
and length limits match the [MySQL Transform guide](../sqlapp-core-mysql/README.md).
FLOAT values are compared as DOUBLE because older MariaDB cannot CAST AS FLOAT.

MariaDB's unquoted catalog `NULL` means DEFAULT NULL and is accepted; the
string default `'NULL'` and other non-null defaults are refused. Ownership
markers use the separate `sqlapp-mariadb` namespace and output UUIDs. Lineage
is stored in each output database's `_sqlapp_transform_state`; rows and lineage
are published in one internal DML transaction. Missing/changed lineage requires
reviewed fullRefresh. No unmanaged output is adopted or dropped. Non-InnoDB,
system-versioned/sequence outputs, extra constraints/indexes, generated/invisible
columns, triggers, partitions and referencing FKs are refused. Output preflight
uses seven set-based catalog queries across the selected model set.

DDL commits independently. There is no whole-run rollback, shared snapshot or
concurrent-writer guarantee: later model/data-test failure does not undo earlier
publication. A first-build failure may leave a managed empty output/registry.
`MariadbModelPublicationException` distinguishes uncertain commit, unconfirmed
rollback, post-publication connection restoration and cleanup failures. On an
unconfirmed rollback, automatic cleanup and auto-commit restoration are skipped;
discard the connection and inspect outputs, ownership, lineage and reports
before retrying. Coordinate output writers and schema changes externally.

`MariadbMigrationModelExecutor` supports `MigrationModelExecutionSettings` for
`AUTO`/`DELETE` row replacement (`TRUNCATE` is rejected because it commits
implicitly), whole-second `lockTimeout` (1..31536000s, default 3s),
`rebuildStructure` (`reviewModels` / `buildNote`, Delivery 1b) and tree steps
(`supportsTreeSteps() = true`, Delivery 2). During `beginRun`/`endRun`, it
saves and bounds session `innodb_lock_wait_timeout` and `lock_wait_timeout`,
acquires deterministic `GET_LOCK` advisory locks in sorted order over model
outputs and tree-step tables, rechecks catalog metadata under those locks, and
releases/restores them on `endRun`. Because MariaDB lacks
`INFORMATION_SCHEMA.VIEW_TABLE_USAGE`, structural rebuilds resolve dependent
views conservatively from `INFORMATION_SCHEMA.VIEWS` definitions via
`MigrationModelViewReferences`. A failure after `DROP` during `rebuildStructure`
cannot roll back and is reported as `MariadbModelPublicationException`
(`COMMIT_UNCERTAIN`). Tree steps publish each step's `DELETE` (children first
for `REPLACE`) and `JdbcTreeDataSession` writes inside one per-step InnoDB DML
transaction while preserving earlier published models or steps on later failure.

```shell
./gradlew :sqlapp-core-mariadb:test
./gradlew :sqlapp-core-dialect-test:dockerTest --tests '*Mariadb*TransformIntegrationTest'
```

The second command is opt-in and creates/removes disposable 10.5/11.4/11.8
containers, including an 11.4 run with `lower_case_table_names=1`. It covers
YAML commands, fixtures/data tests and pipeline PUBLISH to embedded HSQLDB.
Ordinary module tests do not require a database; existing geometry integration
tests remain separately opt-in. MariaDB 12.x Transform has not been run on a
real server.

### 日本語

MariaDB 10.5以降でVIEW／TABLE／INCREMENTALに対応します。既存のコマンド・Gradleタスク・
pipelineと同じYAMLを使用し、新しい必須設定はありません。旧版MariaDBの挙動は維持し、
Transform providerだけを対象外とします。接続先DBと入力を事前に用意し、上記のUTC・
utf8mb4・strict SQL mode・innodb_strict_modeを接続側で設定してください。ORACLE／
EMPTY_STRING_IS_NULLは非対応です。実行側で接続設定を黙って変更しません。

MySQLと一時表による検証・増分更新・lineage管理を共通化し、MariaDB固有のDDL factory、
utf8mb4_nopad_bin照合順序、FLOAT比較、DEFAULTのカタログ表現を差し替えます。既存の
モジュール依存を使い、新規依存は追加しません。文字列キーの大小文字と末尾空白を維持し、
暗黙の丸め・切捨て・精度落ち・警告を拒否します。意図的な変換はSELECTへ記述してください。
カタログのNULLは許容しますが、文字列デフォルトの'NULL'は拒否します。

TABLEは管理表の実体と依存VIEWを維持して行を置換し、INCREMENTALは完全なPKで追加・更新して
デルタにない行を維持します。削除伝播や列／PKの自動変更はありません。VIEWのパラメーターは
未対応です。所有権はsqlapp-mariadb専用マーカーとUUID、lineageは各DBの予約表で管理します。
無管理出力を自動取得・DROPせず、system-versioned表などの未対応構造は事前に拒否します。

DDLは個別commitし、全体rollbackは保証しません。各モデルの行とlineageは同じDMLトランザクションで
公開します。後続モデル／データテストの失敗で先行公開を取り消しません。commit不明・rollback未確認・
公開後の接続復元／cleanup失敗を例外とレポートで区別し、rollback未確認時はcleanupとauto-commit復元を
行いません。接続を破棄し、出力・所有権・lineage・レポートを確認してから再実行してください。
使い捨てDBテストの実行方法と検証対象版は上記のとおりです。12.xの実DB検証は未実施です。

`MariadbMigrationModelExecutor` は `AUTO`/`DELETE` 置換（`TRUNCATE` は暗黙コミットするため拒否）、
整数秒の `lockTimeout`（1..31536000秒、既定3秒）、構造リビルド（`rebuildStructure` /
`reviewModels` / `buildNote`、Delivery 1b）、および Tree steps（`supportsTreeSteps() = true`、
Delivery 2）に対応します。`beginRun`/`endRun` でセッションの `innodb_lock_wait_timeout` と
`lock_wait_timeout` を保存・設定し、モデル出力とステップ書込テーブルに対する決定論的な
`GET_LOCK` をソート順で取得してロック配下で再検証し、終了時に解放・復元します。MariaDB には
`INFORMATION_SCHEMA.VIEW_TABLE_USAGE` がないため、構造リビルドの依存ビューは
`INFORMATION_SCHEMA.VIEWS` 定義から `MigrationModelViewReferences` で保守的に解決します。
`DROP` 後の失敗はロールバックできず `MariadbModelPublicationException`（`COMMIT_UNCERTAIN`）で
報告します。Tree steps は各ステップの `DELETE`（`REPLACE` 時は子から親の順）と書き込みを
ステップ単位の 1 つの InnoDB DML トランザクションで公開します。

## Existing dialect verification

Real-server tests live in `sqlapp-core-dialect-test` and use Testcontainers.
Run `:sqlapp-core-dialect-test:mariadbIntegrationTest` for the disposable
10.5/11.4/11.8 matrix, or `:sqlapp-core-dialect-test:dockerTest` for the general
suite including these scenarios on 11.8. Normal builds do not start Docker.
See [INTEGRATION_TESTS.md](INTEGRATION_TESTS.md) for scenarios, lifecycle and
historical qualification results.

The local pass includes period-key enrichment within the 11.4+ unique-constraint
reader, supporting direct reader use and optional filter extensions without
changing the shared default predicate policy. See
[ENHANCEMENT_STATUS.md](ENHANCEMENT_STATUS.md) for exact status and coverage limits.

MariaDB is the next target after the Phoenix local enhancement pass. Existing
SQL generators and MySQL inheritance are retained; this pass starts by checking
metadata preservation and recreation rather than treating shared MySQL coverage
as proof of MariaDB behavior.

## Initial fixes

- MariaDB 11.5+ sequence metadata now maps DATA_TYPE to the shared DataType as
  well as retaining its native name. The type survives Schema XML and CREATE.
- Sequence numeric metadata uses exact integer conversion. Unexpected
  fractional values fail rather than being silently truncated.
- CREATE SEQUENCE honors the existing createIfNotExists option instead of
  always emitting IF NOT EXISTS.
- CREATE SEQUENCE emits NOCACHE for cacheSize=0. An unspecified cache size
  keeps server defaults; negative sizes fail explicitly. XML and version tests
  cover 10.3 through 12.1.
- CREATE_OPTIONS strips only standalone, unquoted partitioned catalog flags;
  quoted option strings, embedded commas/quotes and replacement characters
  retain their original text through XML and CREATE TABLE.
- CREATE SEQUENCE emits AS integer type only on 11.5+. On 10.3–11.4,
  explicit signed BIGINT uses the server's default type without AS; other
  explicit types fail with a version-specific error. Non-integer sequence types
  fail rather than producing invalid SQL. Catalog precision is not emitted as
  an integer display width, and unsigned types retain their signedness.
- The 10.2.7+ column reader uses locale-independent INVISIBLE detection.
  Regression tests cover Turkish locale, virtual/stored generated expressions,
  XML preservation and native default expressions.
- Temporal CREATE TABLE clauses distinguish the SYSTEM_TIME keyword from
  quoted application-period identifiers. Missing or repeated period boundary
  columns fail explicitly instead of silently omitting a requested period.
  These generator changes apply to the MariaDB registry used from 10.3 onward;
  callers remain responsible for choosing a server version supporting the
  requested temporal feature. XML and SQL regression tests use 11.5.
  CREATE and ALTER column-definition builder entry points both retain ROW
  START/ROW END roles after XML; ordinary columns receive no period role.
- MariaDB 11.4+ application-time periods use one INFORMATION_SCHEMA.PERIODS
  query and exact catalog/schema/table matching. Period names and start/end
  columns survive XML and CREATE TABLE. Pre-11.4 application periods remain
  outside this implementation. KEY_PERIOD_USAGE is fetched in one additional
  bulk query, and its period reference survives XML in constraint specifics
  (mariadb.withoutOverlapsPeriod). On 11.4+, modeled CREATE/ALTER replaces the
  trailing full start/end columns with the period WITHOUT OVERLAPS key part,
  preserving primary/unique semantics without modifying the source model.
  Unresolved periods, unsupported key shapes and older dialects fail explicitly.
  Ordinary unique constraints retain the inherited behavior.
- The 10.2.7+ CHECK metadata query joins by schema, constraint name and table
  name, preventing expressions from other tables with the same constraint name
  from being attached to the requested table. Retrieval remains one bulk query.
  Mocked reader/XML/DDL regression coverage includes 10.2.7, 10.5, 11.5 and 12.1.

Dialect changes stay in sqlapp-core-mariadb; a shared sqlapp-core XML value-element
fix preserves commas inside ENUM/SET values after serialization. Existing public signatures and
Schema XML formats, and add no dependencies. Resolver selection for 11.0–11.3
now uses the compatible 10.5 dialect/10.2.7 metadata readers rather than the 11.4
readers, avoiding unsupported PERIODS/KEY_PERIOD_USAGE and system-time columns.
Other selections are unchanged. INFORMATION_SCHEMA.SEQUENCES remains confined to 11.5+.
MariaDB 10.3–11.4 uses a separate reader: one filtered TABLES discovery followed
by UNION ALL batches of at most 100 sequence storage tables. It preserves start,
increment, bounds, cache size and cycle without advancing the sequence. Missing
storage rows and cache sizes exceeding the shared model's Integer range fail.
The cached allocation boundary is not treated as the last issued value.
Sequence-specific SELECT privileges are required; query failures propagate.
On 11.5+, the catalog header query is followed by UNION ALL batches of 100 to
read cache_size from sequence storage, retaining signed/unsigned catalog types.
The full reader therefore uses one catalog query plus ceil(count / 100) storage
queries on both legacy and modern paths. Cache values must fit the shared
Integer model; invalid/missing rows and values fail explicitly.
Batch boundary and malformed-row tests cover duplicate/invalid IDs, missing
rows, negative/overflowing cache sizes and fractional values. Application period
readers reject blank identities and repeated boundary columns.
ENGINE and COMMENT are retained by legacy discovery and by a qualified TABLES
join on 11.5+, without extra per-object queries, and emitted by CREATE SEQUENCE.
Invalid ENGINE tokens fail; comments use the existing SQL literal escaping.
Other sequence table options and current runtime position are not reconstructed.

Reference: [MariaDB INFORMATION_SCHEMA.SEQUENCES](https://mariadb.com/docs/server/reference/system-tables/information-schema/information-schema-tables/information-schema-sequences-table).
Sequence syntax: [MariaDB CREATE SEQUENCE](https://mariadb.com/docs/server/reference/sql-structure/sequences/create-sequence).
CHECK catalog reference: [MariaDB INFORMATION_SCHEMA.CHECK_CONSTRAINTS](https://mariadb.com/docs/server/reference/system-tables/information-schema/information-schema-tables/information-schema-check_constraints-table).

## Investigation scope

The 10.2.7+ table reader now uses a MariaDB-owned catalog query restricted to
BASE TABLE, SYSTEM VERSIONED and TEMPORARY. Views continue through ViewReader;
SEQUENCE rows are no longer also exposed as ordinary tables. Sequence metadata
before 11.5 is retrieved by the separate batched reader. Query rendering tests cover the type
filter and optional schema/table batches across 10.2, 10.3, 11.4, 11.5 and 12.1.
Older readers are unchanged; the 11.0–11.3 resolver boundary is corrected above.

Reference: [MariaDB INFORMATION_SCHEMA.TABLES](https://mariadb.com/docs/server/reference/system-tables/information-schema/information-schema-tables/information-schema-tables-table).

- Live verification of batched sequence storage reads on 10.3–11.4.
- Generated/invisible columns, CHECK constraints and MariaDB-specific metadata.
- Type, default, quoting and version boundaries inherited from MySQL.
- Metadata-to-XML-to-DDL behavior and explicit validation boundaries.

Unit tests use mocked metadata and SQL generation. Authorized local Docker
qualification covers 10.5, 11.4 and 11.8; other versions and production-like
privilege configurations remain unqualified.

The inherited index reader has dedicated MariaDB metadata/XML/DDL tests for
IGNORED state, same-named indexes on separate tables, compound key order and
prefix lengths, with one bulk metadata query. The absence of IGNORED on 10.5
keeps indexes enabled. No production change was required for this audit.
See [Ignored Indexes](https://mariadb.com/docs/server/ha-and-performance/optimization-and-tuning/optimization-and-indexes/ignored-indexes)
for the 10.6 feature boundary. Broader limitations are tracked in
[ENHANCEMENT_STATUS.md](ENHANCEMENT_STATUS.md).

Stored-object tests cover view algorithm/security/check/output names and routine
body/security/decimal returns/INOUT ENUM values through metadata, XML and DDL on
11.5. The shared XML fix keeps explicit value elements intact and retains legacy
comma-separated property input; XML output format is unchanged.

The MariaDB 10.3+ registry validates routine completeness before generating SQL:
missing/blank bodies and missing function return types fail with guidance to
check metadata privileges or supply complete CREATE definitions. Complete
definitions remain authoritative even when supplemental components are present.
Pre-10.3 factories are unchanged; Oracle/package syntax still requires separate
qualification.
Whitespace-only full definitions and function return definitions are rejected
as invalid input, including when a supplemental body is available.
