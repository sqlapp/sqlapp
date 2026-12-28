# Constraint lifecycle state specification

[Documentation index](../README.md) · [Development index](README.md) · [Roadmap](roadmap.md) · [Design principles](design-principles.md)

Status: implemented with the boundaries below (2026-12-27, revised after Codex & Claude reviews)

This specification defines the shared Schema model, XML representation,
cross-database state/transition mappings, ALTER SQL generation, and diagnostic
behavior for constraint lifecycle state before 1.0.

## 1. Motivation and current fragmentation

This section records the situation before implementation.

Before this implementation, constraint lifecycle state was split across two partially overlapping
fields on `Constraint`, two ad-hoc fields on `NotNullConstraint`, and multiple
dialect-specific `specifics` keys:

- **Enforcement (checked on new/updated rows)** is stored in three places:
  - `Constraint.enabled` (`boolean`, default `true`) in Oracle, SQL Server, DB2,
    MySQL, Spanner, Vertica, Firebird, Informix, Sybase, and MDB.
  - `Constraint.enforced` (`Boolean`, nullable) in Databricks,
    `AbstractSqlFactory.validateConstraintEnforcement`, and `RowPurgePlanner`
    (which rejects `null` to avoid treating unknown enforcement as safe).
  - `specifics["notEnforced"]` in PostgreSQL 18 (`CheckConstraint` and
    `ForeignKeyConstraint`).
- **Validation / trust (known to hold for existing rows)** is stored in four
  places:
  - `NotNullConstraint.validated` (`boolean`, default `true`, hardcoded XML
    attribute without `SchemaProperties`).
  - `specifics["notValid"]` in PostgreSQL (`CheckConstraint`,
    `ForeignKeyConstraint`).
  - `specifics["VALIDATED"]` in Oracle (`VALIDATED` / `NOT VALIDATED`).
  - `specifics["is_not_trusted"]` in SQL Server (`CheckConstraint`,
    `ForeignKeyConstraint`).
- **Inheritance opt-out (`NO INHERIT`)** is stored in two places:
  - `NotNullConstraint.noInherit` (`boolean`, default `false`, hardcoded XML
    attribute).
  - `specifics["noInherit"]` in PostgreSQL `CheckConstraint`.

Because of this fragmentation:
- Cross-cutting features (`DdlRiskAnalyzer`, `RowPurgePlanner`,
  `ValidateConstraintFactory`, HTML/Excel docs) cannot reason uniformly about
  constraint enforcement or validation state.
- `AbstractAlterTableFactory` defaults `State.Modified` on a constraint to
  `DROP` + `CREATE` (only `SqlServer2005AlterTableFactory` previously had a
  `stateOnly` shortcut).
- Before 1.0 ([compatibility before 1.0](design-principles.md#compatibility-before-10)),
  consolidating the model avoids locking incompatible fields and dialect-local
  `specifics` keys into Schema XML.

## 2. Shared Schema model design

### 2.1 `enforced` (`Boolean`: `true` / `false` / `null`)

Replace `Constraint.enabled` (`EnabledProperty`) with `Constraint.enforced`
(`EnforcedProperty`, `SchemaProperties.ENFORCED`) as the single enforcement
axis on `Constraint` and `DomainCheckConstraint`.

- `Boolean.TRUE`: the database is known to enforce the constraint on writes
  (`ENABLE`, `CHECK`, `ENFORCED`).
- `Boolean.FALSE`: the database does not enforce the constraint on writes
  (`DISABLE`, `NOCHECK`, `NOT ENFORCED`, informational constraint).
- `null`: enforcement state is unspecified (user-authored Schema) or not
  reported by the catalog reader (unknown).

**Why `enforced` (`Boolean`) instead of `enabled` (`boolean`)**:
- No supported database distinguishes "enabled" and "enforced" as two
  independent runtime axes on the same constraint.
- Preserving `null` (unknown) is required by safety-critical consumers such as
  `RowPurgePlanner`, which must reject constraints whose enforcement was not
  positively confirmed (`RowPurgePlannerTest`).
- `EnabledProperty` (`boolean`, default `true`) remains untouched on
  non-constraint objects (`Index`, `Trigger`, `Event`, `Mask`,
  `SystemVersioning`).

### 2.2 `validated` (`Boolean`: `true` / `false` / `null`)

Add `ValidatedProperty<T>` and `SchemaProperties.VALIDATED` (`Boolean`) and
implement it on both `Constraint` and `DomainCheckConstraint`:

- `Boolean.TRUE`: existing rows are confirmed validated / trusted by the
  database (`convalidated = true`, `VALIDATED`, `is_not_trusted = 0`).
- `Boolean.FALSE`: existing rows are confirmed not validated / untrusted
  (`NOT VALID`, `NOVALIDATE`, `WITH NOCHECK` / `is_not_trusted = 1`).
- `null`: validation state is unspecified (user-authored Schema) or not
  reported by the catalog reader (unknown).

`validated` is modeled independently of `enforced` because Oracle supports
`DISABLE VALIDATE` (`enforced = false, validated = true`). Combinations that a
specific database forbids when **both axes are explicitly requested** (for
example SQL Server `enforced = false, validated = true` or PostgreSQL 18
`enforced = false, validated = true`) must be rejected explicitly by that
dialect's SQL factories.

`DomainCheckConstraint` does not extend `Constraint`, so sharing
`ValidatedProperty` and `EnforcedProperty` via interfaces keeps PostgreSQL and
Oracle 23ai domain checks consistent with table constraints.

### 2.3 `noInherit` (`boolean`, default `false`)

Add `NoInheritProperty<T>` and `SchemaProperties.NO_INHERIT` (`boolean`,
default `false`) and implement it **only** on `CheckConstraint` and
`NotNullConstraint`.

- `true`: the constraint is declared `NO INHERIT` and is not inherited by child
  tables.
- `false` (default): normal inheritance behavior.

Primary key, unique, foreign key, and exclude constraints do not expose
`noInherit`.

### 2.4 Explicitly out of scope for this model

The following concepts are intentionally **not** merged into `enforced`,
`validated`, or `noInherit`:

- **Inherited provenance (`inherited`)**: whether a constraint on a child or
  partition table was inherited from a parent (`conislocal`, `coninhcount`,
  `Postgres100TableReader.INHERITED_SPECIFIC = "postgres.inherited"`). A
  constraint in PostgreSQL can be both locally defined and inherited; it is not
  the inverse of `noInherit`. Shared provenance modeling remains a separate
  roadmap item.
- **Optimizer trust / query rewrite hints**: Oracle `RELY` / `NORELY` and DB2
  `TRUSTED` / `ENABLE QUERY OPTIMIZATION`. These declare an optimizer hint
  independent of actual row validation (Oracle allows `DISABLE NOVALIDATE RELY`)
  and stay in dialect `specifics` for now.
- **SQL Server `NOT FOR REPLICATION`** (`is_not_for_replication`): stays in
  SQL Server `specifics`. Note: `SqlServerHealthCatalogReader` intentionally
  ignores `is_not_trusted` when `is_not_for_replication = 1` (see §5.4).
- **Informix filtering modes** (`FILTERING WITHOUT ERROR`,
  `FILTERING WITH ERROR` in `InformixConstraintModes`): stays in Informix
  `specifics`; `DISABLED` maps to `enforced = false`.
- **HiRDB check-pending flags** (`hirdb.CHECK_PEND`, `hirdb.CHECK_PEND2`):
  stays in HiRDB `specifics` until HiRDB catalog semantics are verified.

### 2.5 Consumer rules for three-valued (`null`) state

Every consumer must follow these explicit semantics so `null` is never silently
turned into a false safety guarantee or an unintended DDL clause. **CREATE**
and **ALTER** follow different rules for `null`:

| Consumer | `enforced` = `null` | `validated` = `null` | `true` | `false` |
|---|---|---|---|---|
| **Schema XML write** | Omit attribute | Omit attribute | Write `enforced="true"` / `validated="true"` | Write `enforced="false"` / `validated="false"` |
| **Schema XML read** | Remains `null` | Remains `null` | `Boolean.TRUE` | `Boolean.FALSE` |
| **MetadataReader** | Leave `null` when catalog does not confirm enforcement | Leave `null` when catalog does not confirm validation | Set `Boolean.TRUE` when catalog or engine semantics positively confirm it | Set `Boolean.FALSE` when catalog reports non-enforced / unvalidated |
| **CREATE DDL** | Use database default (omit enforcement clause) | Use database default (omit validation clause) | Use database default or explicit clause if dialect requires | Emit `NOT ENFORCED` / `DISABLE` / `NOCHECK` / `NOT VALID` / `NOVALIDATE`, or throw if unsupported |
| **ALTER DDL (diff resolution)** | **No change requested**: resolve against `original.enforced` before diff/SQL generation (subject to coupled-axis rules in §3.2) | **No change requested**: resolve against `original.validated` before diff/SQL generation (subject to coupled-axis rules in §3.2) | **Explicit request**: apply the capability rules below for `null -> true`; otherwise emit state-change ALTER when `original` is not `Boolean.TRUE` | **Explicit request**: emit state-change ALTER whenever `original` is not `Boolean.FALSE` (including `null -> false` and `true -> false`) |
| **Safety checks (`RowPurgePlanner`)** | **Reject** on constraint object (unknown enforcement is not proven safe) | **Reject** on constraint object (unknown validation is not proven safe) | Accept constraint only when **both** `enforced == true` and `validated == true` | Reject constraint **and** block its backing index (see §5.1) |
| **`DdlRiskAnalyzer`** | On ADD: database default (enforced); on ALTER: no enforcement change requested | On ADD: database default (validated); on ALTER: no validation change requested | Existing rows are validated when operation requires validation (see §5.2) | Does not validate existing rows unless another axis requires it (e.g., Oracle `DISABLE VALIDATE`) |
| **HealthCheck (`ConstraintState`)** | Not applicable to catalog health queries (catalog queries read native columns directly) | Not applicable to catalog health queries | `VALID` (when both `true`) | `NOT_ENFORCED` (when `enforced=false`) / `NOT_VALIDATED` (when `enforced!=false && validated=false`) |

For `noInherit` (`boolean`, default `false`): omit from XML when `false`, write
`noInherit="true"` when `true`.

#### Explicit true requests and dialect capabilities

`Dialect.getConstraintEnforcementSupport` and `getConstraintValidationSupport`
classify each constraint kind independently with `ConstraintStateSupport`:

| Capability | `null -> true` request | Result |
|---|---|---|
| `ALWAYS_TRUE` | No lifecycle SQL | The engine guarantees this axis; no state change is needed |
| `UNKNOWN` | No lifecycle SQL; emit `SqlType.COMMENT` warning | The request remains unfulfilled; `DDL013` records a WARNING finding and `INDETERMINATE` evaluation |
| `MUTABLE` | Use the existing ALTER/recreation path (reject unsupported combinations) | The dialect can establish the supported requested state |

The default is conservative: an axis without lifecycle SQL support is `UNKNOWN`,
not automatically `ALWAYS_TRUE`. A missing catalog field alone never proves a
positive guarantee. For example H2 `NOCHECK`, HSQLDB integrity switches and SQLite
PRAGMAs can leave existing rows unchecked. Their CHECK/FK validation remains
`UNKNOWN`. Confirmed PK/UK metadata is unchanged; normalization does not turn
unknown metadata into true or make it safe for `RowPurgePlanner`.

SQL generation and diagnostics share `ConstraintLifecycle` resolution. Warnings
identify the constraint and axis, recur on subsequent diffs until confirmed,
and also accompany a real definition change without suppressing that change.
`DDL013` does not report successful validation or schedule a validation check as
if SQL had been applied. Existing diagnostic policy controls still apply: use
`failOnIndeterminate` to fail a report with these unresolved requests.

#### Null-resolution rule for ALTER DDL and recreation

Model-level `equals()` and `diff()` distinguish all three values (`null`,
`true`, `false`). However, **before generating ALTER SQL** (after capability normalization, whether an
in-place state transition or a `DROP` + `CREATE` for a definition change):

1. For each axis (`enforced`, `validated`), if the target value is `null`, it
   means **"no change requested on this axis"**.
2. If **both** axes on the target are `null` (or equal to `original` after
   resolving `null` to `original`), and no other constraint property changed,
   **emit no SQL at all** (prevents hand-authored XML with omitted attributes
   from triggering spurious `DROP` + `CREATE` against a database-exported
   Schema where `enforced="true"` / `validated="true"`).
3. If the constraint's definition changed (e.g., CHECK expression changed) and
   the target omits `enforced` or `validated` (`null`), carry over the
   original value on the omitted axis when recreating so `NOT ENFORCED` /
   `NOT VALID` is not silently dropped.
4. If **one** axis is explicitly set on the target (`true` or `false`) and the
   other axis is `null`, apply the dialect's coupled-axis transition table
   (§3.2) instead of blindly combining the explicit value with `original` into a
   forbidden pair.

### 2.6 XML, `equals`, `clone`, `diff`, and primary key XML path

- `Constraint.equals`, `Constraint.toStringDetail`, `Constraint.writeXmlOptionalAttributes`,
  and `Constraint` XML reader handlers handle `ENFORCED` and `VALIDATED` via
  `SchemaProperties`.
- `CheckConstraint` and `NotNullConstraint` additionally handle `NO_INHERIT` via
  `SchemaProperties.NO_INHERIT`.
- `NotNullConstraint` removes its hardcoded `NO_INHERIT` / `VALIDATED` string
  constants and custom `AbstractSetValue` registrations in favor of the shared
  `SchemaProperties` handling.
- `NotNullConstraint.setColumn` / `resetColumn` sets `column.setNotNull(true)`
  when `!Boolean.FALSE.equals(getEnforced())` (matching prior default-enforced
  behavior when `enforced` is `null` or `true`).
- `UniqueConstraint.writeXmlAsPrimary` must delegate lifecycle attribute writing
  (`enforced`, `validated`, `deferrability`) to a shared helper on `Constraint`
  so future constraint attributes cannot be omitted on primary keys.
- **Explicit error for removed `enabled` XML attribute**: because
  `AbstractObjectXmlReaderHandler.setValue` ignores unknown attributes by
  default, `Constraint` and `DomainCheckConstraint` XML reader handlers must
  register `"enabled"` (and legacy `"enable"`) to throw an
  `IllegalArgumentException` instructing the user to migrate to
  `enforced="true|false"`. A disabled constraint in an older XML file must
  never be silently read as enforced.

## 3. Dialect state and transition matrix

Evidence tags used in the tables below:
- `[codebase]`: verified in existing sqlapp code/tests
- `[official doc]`: checked against vendor SQL documentation
- `[unverified]`: not yet verified against official vendor docs or a live engine; retained as an explicit verification limitation

### 3.1 Full lifecycle dialects (enforcement + validation)

| Dialect | Constraint kinds | Version boundary | Metadata mapping | CREATE clauses | In-place ALTER transitions | Explicit forbidden combinations |
|---|---|---|---|---|---|---|
| **PostgreSQL** | CHECK, FK, NOT NULL (18+), Domain CHECK | `NOT VALID`: FK 9.1+, CHECK 9.2+, NOT NULL 18+ `[codebase]` `[official doc]`<br>`NO INHERIT`: CHECK 9.2+, NOT NULL 18+ `[codebase]` `[official doc]`<br>`NOT ENFORCED` CREATE: CHECK/FK 18+ `[codebase]` `[official doc]`<br>`ALTER CONSTRAINT ... [NOT] ENFORCED`: **FK 18+, CHECK 19+** `[official doc]` (CHECK 19+ direct ALTER is not implemented; current factories recreate) | `conenforced` (18+; for <18 or PK/UK/EXCLUDE, `true` when confirmed by catalog), `convalidated`, `connoinherit`; PK/UK confirmed in catalog set `enforced=true, validated=true` | `NO INHERIT`, `NOT ENFORCED` (18+), `NOT VALID` | `validated: false/null -> true`: `ALTER TABLE ... VALIDATE CONSTRAINT` `[codebase]` `[official doc]`<br>`enforced` toggle on **FK (18+)** and **CHECK (19+, not implemented here)**: `ALTER TABLE ... ALTER CONSTRAINT ... [NOT] ENFORCED` `[official doc]`<br>`enforced` toggle on **CHECK (18)**: not supported in-place -> `DROP` + `CREATE` `[official doc]`<br>`noInherit` on NOT NULL (18+): `ALTER TABLE ... ALTER CONSTRAINT ... [NO] INHERIT` `[codebase]` `[official doc]`<br>`validated: true -> false` (any kind, including NOT NULL 18+): not supported in-place (`ALTER CONSTRAINT ... NOT VALID` does not exist in PG 18 `[official doc]`) -> fall back to `DROP` + `CREATE` (and remove invalid `Postgres180NotNullConstraintBuilder.setNotValid`) | Explicit `(enforced=false, validated=true)` on PG 18+ (`NOT ENFORCED` is always `NOT VALID`); `NOT VALID` / `NOT ENFORCED` on PK/UK/EXCLUDE or unsupported versions |
| **Oracle** | PK, UK, FK, CHECK, NOT NULL, Domain CHECK (23ai+) | All supported Oracle versions; domain checks 23ai+ `[codebase]` | `STATUS` (`ENABLED` -> `enforced=true`, `DISABLED` -> `false`); `VALIDATED` (`VALIDATED` -> `validated=true`, `NOT VALIDATED` -> `false`) `[codebase]` | `[ENABLE\|DISABLE] [VALIDATE\|NOVALIDATE]` `[codebase]` `[official doc]` | Any state-only change among the 4 combinations: `ALTER TABLE ... MODIFY CONSTRAINT <name> ENABLE\|DISABLE VALIDATE\|NOVALIDATE` (always emit both clauses when preserving the other axis; see §3.2) `[official doc]` | None of the 4 `(enforced, validated)` combinations are forbidden (`DISABLE VALIDATE` is valid) `[official doc]` |
| **SQL Server** | CHECK, FK (PK/UK backing `is_disabled` where applicable) | SQL Server 2005+ (`is_disabled`, `is_not_trusted`); 2000 (`IsDisabled`) `[codebase]` | `is_disabled = 0` -> `enforced=true`, `1` -> `false`; `is_not_trusted = 0` -> `validated=true`, `1` -> `false`; PK/UK confirmed active -> `enforced=true, validated=true` `[codebase]` | `WITH CHECK` / `WITH NOCHECK`; disabled or untrusted inline constraints emit follow-up `NOCHECK` / `CHECK CONSTRAINT` `[codebase]` | See coupled-axis table in §3.2 (`WITH CHECK CHECK CONSTRAINT`, `NOCHECK CONSTRAINT`, `CHECK CONSTRAINT`) `[codebase]` `[official doc]` | Explicit `(enforced=false, validated=true)` (disabled constraints cannot be trusted in SQL Server) `[codebase]` `[official doc]` |

### 3.2 Single-axis / coupled-axis ALTER transition rules

When one lifecycle axis is explicitly specified on the target and the other
axis is `null` (unspecified), databases couple the two axes differently. The
table below defines the exact resulting state and generated SQL:

| Dialect | Original `(enforced, validated)` | Target `(enforced, validated)` | Generated SQL | Resulting DB state | Validates existing rows? |
|---|---|---|---|---|---|
| **Oracle** | `(e0, v0)` | `(true, null)` | `MODIFY CONSTRAINT <name> ENABLE <v0_clause>` (if `v0 != null`) or `MODIFY CONSTRAINT <name> ENABLE` (if `v0 == null`, DB defaults to `VALIDATE`) | `(true, v0 != null ? v0 : true)` | Only if resulting `validated == true` (when `v0 == true` or `v0 == null`) |
| **Oracle** | `(e0, v0)` | `(false, null)` | `MODIFY CONSTRAINT <name> DISABLE <v0_clause>` (if `v0 != null`) or `MODIFY CONSTRAINT <name> DISABLE` (if `v0 == null`, DB defaults to `NOVALIDATE`) | `(false, v0 != null ? v0 : false)` | Only if `v0 == true` (`DISABLE VALIDATE`) |
| **Oracle** | `(e0, v0)` | `(null, true)` | `MODIFY CONSTRAINT <name> <e0_clause> VALIDATE` (if `e0 != null`) or `MODIFY CONSTRAINT <name> ENABLE VALIDATE` (if `e0 == null`) | `(e0 != null ? e0 : true, true)` | **Yes** |
| **Oracle** | `(e0, v0)` | `(null, false)` | `MODIFY CONSTRAINT <name> <e0_clause> NOVALIDATE` (if `e0 != null`) or `MODIFY CONSTRAINT <name> ENABLE NOVALIDATE` (if `e0 == null`) | `(e0 != null ? e0 : true, false)` | No |
| **Oracle** | any | `(e1, v1)` both non-null | `MODIFY CONSTRAINT <name> <e1_clause> <v1_clause>` | `(e1, v1)` | **Yes** if `v1 == true` |
| **SQL Server** | `(true, true)` or `(true, false)` or `(null, *)` | `(false, null)` or `(false, false)` | `ALTER TABLE ... NOCHECK CONSTRAINT <name>` | `(false, false)` (coupled: disabling clears trust) | No |
| **SQL Server** | `(false, false)` or `(null, *)` | `(true, null)` | `ALTER TABLE ... CHECK CONSTRAINT <name>` (re-enables without checking existing rows) | `(true, false)` (remains untrusted) | **No** |
| **SQL Server** | `(false, false)` or `(true, false)` or `(null, *)` | `(true, true)` or `(null, true)` (when `e0 != false`) | `ALTER TABLE ... WITH CHECK CHECK CONSTRAINT <name>` | `(true, true)` | **Yes** |
| **SQL Server** | `(true, true)` | `(true, false)` or `(null, false)` | `NOCHECK CONSTRAINT <name>` then `CHECK CONSTRAINT <name>` | `(true, false)` | No |
| **SQL Server** | any | `(false, true)` (both explicit) | **Throw `IllegalArgumentException`** | — | — |
| **PostgreSQL 18+** | `(false, false)` or `(null, *)` | `(true, null)` or `(true, true)` (FK 18+, CHECK 19+) | `ALTER TABLE ... ALTER CONSTRAINT <name> ENFORCED` | `(true, true)` (coupled: `ENFORCED` validates existing rows) | **Yes** |
| **PostgreSQL 18+** | `(true, true)` or `(true, false)` or `(null, *)` | `(false, null)` or `(false, false)` (FK 18+, CHECK 19+) | `ALTER TABLE ... ALTER CONSTRAINT <name> NOT ENFORCED` | `(false, false)` (coupled: `NOT ENFORCED` clears validation) | No |
| **PostgreSQL 9.1+** | `(true, false)` or `(null, false)` or `(null, null)` | `(null, true)` or `(true, true)` (when `e0 != false`) | `ALTER TABLE ... VALIDATE CONSTRAINT <name>` | `(true, true)` | **Yes** |
| **PostgreSQL 18+** | `(false, false)` | `(true, false)` (both explicit) | Not supported in-place -> `DROP` + `CREATE` (with `NOT VALID`) or explicit error per dialect option | `(true, false)` | No |
| **PostgreSQL 18+** | any | `(false, true)` (both explicit) | **Throw `IllegalArgumentException`** | — | — |

Additional rejection and re-enable cases:

| Dialect | Original | Target | Behavior |
|---|---|---|---|
| SQL Server / PostgreSQL | `(false, *)` | `(null, true)` | Throw; enable enforcement explicitly before validating |
| SQL Server | `(null, null)` | `(null, false)` | Throw; specify enforcement explicitly to select the resulting state |
| SQL Server | `(false, false)` | `(true, false)` | `CHECK CONSTRAINT`, resulting in `(true, false)` without existing-row validation |

#### Oracle write restriction (B: preserve omitted axes and warn)

Oracle `(true, true) -> (false, null)` intentionally preserves validation and
produces `DISABLE VALIDATE`, **not** `DISABLE NOVALIDATE`. This state rejects
INSERT, UPDATE and DELETE with ORA-25128. `enforced=false` describes the native
disabled constraint state; it does not promise that writes are permitted.

When an omitted axis resolves to `DISABLE VALIDATE`, emit this `SqlType.COMMENT`
immediately before the statement that applies that state:

```sql
-- WARNING: DISABLE VALIDATE rejects INSERT, UPDATE and DELETE on the table (ORA-25128). Specify validated="false" as well to allow writes.
```

This also applies to definition-change recreation. Explicit `(false, true)` is
intentional and receives no SQL comment. Both explicit and implicit requests
receive the `DDL012` write-restriction WARNING in DDL risk diagnostics. A no-op
with both axes omitted emits neither a SQL comment nor a write-restriction finding. Specify both `enforced=false` and
`validated=false` when the intended result is to allow writes without enforcing
the constraint. The Docker test checks DML rejection and subsequent successful
INSERT/UPDATE/DELETE after that explicit request.

When an unspecified (`null`) axis changes as a mandatory side effect of the
database engine (for example SQL Server `NOCHECK CONSTRAINT` clearing trust, or
PostgreSQL `ALTER CONSTRAINT ... ENFORCED` validating existing rows), sqlapp
**allows the transition** rather than rejecting it, and reflects the actual
engine behavior in `DdlRiskAnalyzer`.

### 3.3 Enforcement-only and informational-constraint dialects

The implemented mappings below use the shared `enforced` property. The final
column records the handling of explicit true requests when metadata is null;
`M` = `MUTABLE`, `T` = `ALWAYS_TRUE`, `?` = `UNKNOWN`.

| Dialect | Constraint kinds | Version boundary | Metadata mapping | CREATE clauses | In-place ALTER transitions | Notes / validation | True request resolution (enforcement / validation) |
|---|---|---|---|---|---|---|---|
| **DB2 LUW** | PK, UK, FK, CHECK | `NOT ENFORCED` on PK/UK: LUW 10.5+; FK/CHECK: all supported `[codebase]` | `ENFORCED = 'Y'` -> `enforced=true` (and `validated=true` for PK/UK), `'N'` -> `enforced=false, validated=null` `[codebase]` | `NOT ENFORCED` when `enforced=false` `[codebase]` | `ALTER TABLE ... ALTER [FOREIGN KEY\|CHECK] <name> [NOT] ENFORCED` (FK & CHECK only `[official doc]`; PK/UK not supported in-place -> `DROP` + `CREATE`) | Keep `TRUSTED` / `ENABLE QUERY OPTIMIZATION` in `specifics`; reject `validated=false` | M when non-enforcement is supported, otherwise T / PK/UK with confirmed/requested enforcement true: T; CHECK/FK and non-enforced PK/UK: ? |
| **DB2 for z/OS / IBM i** | PK, UK, FK, CHECK | Host dialects `[codebase]` | `ENFORCED = 'Y'` -> `enforced=true`, `'N'` -> `enforced=false` `[codebase]` | Reject `enforced=false` (`Db2HostSqlBuilder` / `Db2HostAlterTableFactory` currently reject non-enforced constraints `[codebase]`) | Reject `enforced=false` / `validated=false` | Separated from DB2 LUW because host SQL builders do not emit `NOT ENFORCED` | ? / ? (conservative base capability) |
| **MySQL / MariaDB** | CHECK (MySQL 8.0.16+), PK/UK/FK | MySQL 8.0.16+ (`ENFORCED` column) `[codebase]` | `ENFORCED = 'YES'` -> `enforced=true`, `'NO'` -> `false`; PK/UK -> `enforced=true, validated=true` `[codebase]` | `NOT ENFORCED` when `enforced=false` (MySQL CHECK only) `[codebase]` | MySQL 8.0.16+: `ALTER TABLE ... ALTER CHECK <name> [NOT] ENFORCED` `[codebase]` (verified on MySQL 8.0.46; exact 8.0.16 boundary not exercised) | MariaDB does not support `NOT ENFORCED` on CHECK; reject `enforced=false` on MariaDB and `validated=false` on both | Supported MySQL CHECK: M; PK/UK: T; FK and unsupported CHECK: ? / PK/UK: T; CHECK/FK: ? |
| **Cloud Spanner** | FK (GoogleSQL), CHECK | Current GoogleSQL `[codebase]` `[unverified]` | `ENFORCED = 'YES'` -> `enforced=true`, `'NO'` -> `false` `[codebase]` | `NOT ENFORCED` on FK when `enforced=false` `[codebase]` | `DROP` + `CREATE` `[unverified]` | Reject `enforced=false` on CHECK, `enforced=false` with FK `ON DELETE`, and `validated=false` | Supported FK: M; otherwise ? / ? |
| **Databricks** | PK, UK, FK (informational), CHECK (enforced) | PK/FK: Runtime 13.3+; UK: Runtime 18.2+ `[codebase]` `[unverified]` | PK/UK/FK -> `enforced=false`; CHECK -> `enforced=true` `[codebase]` | `NOT ENFORCED` on PK/UK/FK `[codebase]` | Unsupported / `DROP` + `CREATE` | Reject `enforced=true` on PK/UK/FK, `enforced=false` on CHECK, and `validated=false` | Informational kinds support only false; explicit true is rejected / ? |
| **Vertica** | CHECK (7.2+), PK/UK | CHECK 7.2+ `[codebase]` `[unverified]` | `IS_ENABLED` -> `enforced` `[codebase]` | `ENABLED` / `DISABLED` `[codebase]` | `DROP` + `CREATE` `[unverified]` | Reject `validated=false` | Supported kinds: M / ? |
| **Firebird** | PK, UK, FK, CHECK | All supported `[codebase]` | Unique backing `INDEX_INACTIVE` -> `enforced=!inactive` (and `validated=true` when active) `[codebase]` | Reject `enforced=false` `[codebase]` | Reject `enforced=false` / `validated=false` | Replaces `!constraint.isEnabled()` in `FirebirdConstraintSql` | ? / ? (confirmed active PK/UK metadata already records true) |
| **Informix** | PK, UK, FK, CHECK, NOT NULL | All supported `[codebase]` `[unverified]` | `InformixConstraintModes`: `DISABLED` -> `enforced=false`, `ENABLED` / `FILTERING *` -> `enforced=true` `[codebase]` | `DISABLED` / filtering mode `[codebase]` | Per Informix mode rules `[unverified]` | Replaces `isEnabled()` in `InformixConstraintModes` and `InformixCreateNotNullConstraintFactory`; reject `validated=false` | Supported kinds: M / ? |
| **HiRDB** | PK, UK, FK, CHECK | All supported `[codebase]` | Existing readers | Reject `enforced=false`, `validated=false` `[codebase]` | Reject | Simplifies `!isEnabled() || Boolean.FALSE.equals(getEnforced())` to `Boolean.FALSE.equals(getEnforced())` | ? / ? |
| **Sybase / MDB / H2 / HSQL / SQLite / Snowflake / BigQuery / Yugabyte / others** | Existing constraint kinds | Existing boundaries `[codebase]` | Sybase `is_disabled` -> `enforced`; readers set `enforced=true, validated=true` on confirmed active PK/UK; absent CHECK/FK metadata is not positive evidence | `AbstractSqlFactory` rejects `enforced=false` and `validated=false` by default | Default `DROP` + `CREATE` | Dialects that support `enforced=false` or `validated=false` override the base guard | H2/HSQL/SQLite PK/UK: T/T; H2 CHECK: T/?; HSQL/SQLite CHECK and all three FK: ?/?; Yugabyte inherits PostgreSQL capabilities; other kinds use conservative base defaults |

### 3.4 Base SQL factory guard

`AbstractSqlFactory` validates `enforced`, `validated`, and `noInherit` by
by default:
- `Boolean.FALSE.equals(constraint.getEnforced())` -> throw
  `UnsupportedOperationException` unless overridden by a dialect that supports
  non-enforced constraints.
- `Boolean.FALSE.equals(constraint.getValidated())` -> throw
  `UnsupportedOperationException` unless overridden by a dialect that supports
  unvalidated constraints.
- `constraint instanceof NoInheritProperty<?> p && p.isNoInherit()` -> throw
  `UnsupportedOperationException` unless overridden by a dialect that supports
  `NO INHERIT` (PostgreSQL).

## 4. ALTER state-transition architecture

In `AbstractAlterTableFactory.addConstraintDefinition`:
1. Normalize explicit `null -> true` requests by dialect capability first,
   retaining warnings for unfulfilled axes. **Resolve omitted (`null`) target axes** against `original` (per
   §2.5). If the resolved target equals `original` (no effective change), emit
   nothing and return.
2. Introduce `isConstraintLifecycleChangeOnly(Constraint original, Constraint target)`
   which clones `target`, copies `original`'s lifecycle properties (`enforced`,
   `validated`, and `noInherit` when applicable) onto the clone, and checks
   `original.equals(normalized)`.
3. When `diff.getState() == State.Modified` and
   `isConstraintLifecycleChangeOnly(original, target)` is `true`, call a new
   protected hook:
   ```java
   protected boolean addAlterConstraintStateDefinition(
       Table originalTable, Table table,
       Constraint original, Constraint target,
       DbObjectDifference diff, List<SqlOperation> result)
   ```
   The hook receives the raw `target` (with `null` preserved so the dialect can
   apply its coupled-axis table in §3.2).
4. Default implementation returns `false` (falling back to `DROP` + `CREATE`
   using the null-resolved target so omitted axes are preserved on recreation).
5. Dialects with in-place state transitions (PostgreSQL, Oracle, SQL Server,
   MySQL 8, DB2 LUW) override this hook to emit in-place `ALTER TABLE`
   statements and throw on explicitly forbidden combinations.

**Additional ALTER paths outside `AbstractAlterTableFactory.addConstraintDefinition`**:
- **SQLite native ALTER preflight**: lifecycle no-ops and unconfirmed true requests
  bypass constraint-version checks; shared generation retains the warnings.
  Real unsupported structural changes still fail explicitly.
- **MySQL combined ALTER** (`MySqlAlterTableFactory`): applies lifecycle
  changes in the combined clause builder and preserves omitted axes on recreation.
- **SQL Server inline column CHECK constraints** (`SqlServer2005AlterTableFactory.addOtherDefinitions`):
  must apply the same `null` resolution and state-only transition logic.
- **`DomainCheckConstraint`** (PostgreSQL / Oracle 23ai domain ALTER factories):
  must apply the same `null` resolution and validation/enforcement transition
  logic rather than dropping and recreating domain checks on `null` vs `true`.

## 5. Cross-cutting consumers

### 5.1 `RowPurgePlanner`

- **Constraint check**: require **both**
  `Boolean.TRUE.equals(constraint.getEnforced())` **and**
  `Boolean.TRUE.equals(constraint.getValidated())` for a `UniqueConstraint` to
  qualify directly as a row-identity key. Both `null` (unknown) and `false` are
  rejected on the constraint object.
- **Backing-index fallback guard** (preserving "usability before strictness"):
  in `RowPurgePlanner.uniqueKey`, an enabled, non-partial, non-expression
  unique `Index` guarantees uniqueness on its own **unless** it backs a
  constraint known to weaken that guarantee. Therefore, block a backing `Index`
  only when its owning `UniqueConstraint` has:
  - `deferrability != Deferrability.NotDeferrable` (existing rule), OR
  - `Boolean.FALSE.equals(constraint.getEnforced())`, OR
  - `Boolean.FALSE.equals(constraint.getValidated())`.
  Do **not** block a valid unique `Index` merely because a constraint's
  `enforced` or `validated` is `null` (unknown).
- Metadata readers and `*RowPurgeSupport` classes for engines whose PK/UK are
  confirmed enforced and validated set both `enforced = true` and
  `validated = true`.

### 5.2 `DdlRiskAnalyzer`

Current early-return filters in `DdlRiskAnalyzer` skip `State.Modified` when
only lifecycle properties change (`foreignKey`, `check`, `unique`).

Required updates (aligned with §2.5 and the coupled-axis table in §3.2):

1. **On `State.Added` (or definition change)**:
   - Existing rows are **not** validated only when:
     - `Boolean.FALSE.equals(constraint.getValidated())`, OR
     - `Boolean.FALSE.equals(constraint.getEnforced())` **and**
       `!Boolean.TRUE.equals(constraint.getValidated())`.
   - `enforced == false && validated == true` (Oracle `DISABLE VALIDATE`)
     **does** validate existing rows and must still emit the risk finding and
     live-data check plan.
   - When existing rows are not validated, record `NO_RISK_DETECTED` strictly
     scoped to **existing-row violation failure** (e.g., `"The constraint is
     not validated (or not enforced without validation); existing rows are not
     checked for violations by this statement. Lock impact is not evaluated by
     this rule."`). Do **not** claim the DDL is lock-free or otherwise safe.
2. **On `State.Modified` (state-only lifecycle change)**:
   - Resolve omitted (`null`) axes per §2.5 / §3.2: if no effective change
     exists (e.g., `true -> null` or `false -> null` on `validated`), treat as
     no validation promotion (`NO_APPLICABLE_RULE`).
   - Emit the corresponding `ADD_CHECK` / `ADD_FOREIGN_KEY` / `ADD_UNIQUENESS`
     risk finding and live-data check plan when the transition validates
     existing rows:
     - `validated` explicitly set to `Boolean.TRUE` when original is `false` or
       `null` (`false -> true` or `null -> true`), **even if `enforced` is
       `false`** (covers Oracle `DISABLE NOVALIDATE -> DISABLE VALIDATE`).
     - `enforced` explicitly set to `Boolean.TRUE` when original is `false` or
       `null` and target is not `validated = false` **on dialects where
       enabling enforcement validates existing rows** (e.g., PostgreSQL 18
       `ALTER CONSTRAINT ... ENFORCED`, Oracle `ENABLE` with `v0 == null`).
       Note: on SQL Server, `enforced: false -> true` with `validated == null`
       emits `CHECK CONSTRAINT` (re-enabling without validating existing rows),
       so it does **not** validate existing rows unless `validated == true` is
       also requested. Where `DdlRiskAnalyzer` has dialect context, use the
       dialect's §3.2 rule; without dialect context, conservatively treat
       `enforced: false -> true` (with `validated != false`) as potentially
       validating existing rows.
3. Evaluate `NotNullConstraint` lifecycle changes consistently if
   `NotNullConstraint` is brought into `DdlRiskAnalyzer` scope.

### 5.3 `ValidateConstraintFactory`

- `PostgresValidateConstraintFactory`, `OracleValidateConstraintFactory`, and
  `SqlServerValidateConstraintFactory`:
  - Check `Boolean.FALSE.equals(constraint.getEnforced())` uniformly (removing
    `!constraint.isEnabled()` and `specifics["notEnforced"]` checks).
  - Keep `SqlType.VALIDATE_CONSTRAINT` behavior unchanged.

### 5.4 HealthCheck (`ConstraintState`)

- `ConstraintState` remains a diagnostic summary projection (`VALID`,
  `NOT_VALIDATED`, `NOT_ENFORCED`), not the Schema model itself.
- Catalog health readers (`PostgresHealthCatalogReader`,
  `OracleHealthCatalogReader`, `SqlServerHealthCatalogReader`,
  `MySqlHealthCatalogReader`) continue projecting native catalog states to
  `ConstraintState.Status`.
- **SQL Server `NOT FOR REPLICATION` note**: `SqlServerHealthCatalogReader`
  intentionally treats `is_not_for_replication = 1` as `VALID` even when
  `is_not_trusted = 1`, whereas the Schema model records the raw catalog state
  (`validated = false` and `specifics["is_not_for_replication"] = "true"`).
  Whether `WITH CHECK CHECK` can restore trust for `NOT FOR REPLICATION`
constraints remains unverified and is outside this change; do not assume that
`validated=true` converges for that combination.

This distinction is intentional and documented so DDL recreation preserves
  `WITH NOCHECK ... NOT FOR REPLICATION` while health checks avoid false
  positives.

### 5.5 HTML and Excel documentation (`sqlapp-command`)

- In `table.html`:
  - Across `UniqueConstraints`, `CheckConstraints`, `ForeignKeyConstraints`,
    and `NotNullConstraints`:
    - Render `Enforced` column only when at least one constraint in the section
      has `Boolean.FALSE.equals(enforced)`.
    - Render `Validated` column only when at least one constraint in the
      section has `Boolean.FALSE.equals(validated)`.
    - Render `NO INHERIT` column on `CheckConstraints` and `NotNullConstraints`
      only when at least one constraint has `noInherit == true`.
- In `GenerateExcelDocsCommand`:
  - Replace `constraint.isEnabled()` with enforced/validated status output.

## 6. Incompatible changes (pre-1.0)

Per [compatibility before 1.0](design-principles.md#compatibility-before-10),
the following breaking changes were applied and recorded in `docs/upgrading.md`:

1. **Java API**:
   - Remove `EnabledProperty` (`isEnabled()` / `setEnabled(boolean)`) from
     `Constraint` and `DomainCheckConstraint`; use `getEnforced()` /
     `setEnforced(Boolean)`.
   - Change `NotNullConstraint.isValidated()` / `setValidated(boolean)` to
     `Boolean getValidated()` / `setValidated(Boolean)` inherited from
     `Constraint` (`ValidatedProperty`).
   - Move `noInherit` to `NoInheritProperty` on `CheckConstraint` and
     `NotNullConstraint`.
2. **Schema XML**:
   - Omitted (`null`) `enforced` and `validated` attributes preserve existing
     default-constraint XML documents unchanged.
   - Old XML files containing `enabled="false"` (or `enabled="true"`) on a
     constraint or domain check will fail fast with an actionable error
     pointing to `enforced="false"` rather than being silently ignored.
   - Check and named NOT NULL constraints use `noInherit="true"` (omitted when
     `false`).
3. **Dialect `specifics` keys removed / replaced**:
   - PostgreSQL: `notValid`, `noInherit`, `notEnforced` (replaced by
     `validated`, `noInherit`, `enforced`).
   - Oracle: `VALIDATED` (replaced by `validated`; `RELY` stays in `specifics`).
   - SQL Server: `is_not_trusted` (replaced by `validated`;
     `is_not_for_replication` stays in `specifics`).
   - Databricks: evaluate removing legacy `databricks.enforced` fallback before
     1.0.

## 7. Acceptance criteria and test plan

Every phase must keep the full multi-project build green and verify the
pipeline `metadata -> Schema XML -> clone / equals / diff -> CREATE & ALTER DDL -> diagnostics`.

1. **`sqlapp-core` unit tests**:
   - 3-valued XML round-trip (`true`, `false`, `null`) for `enforced` and
     `validated` on `UniqueConstraint` (both PK via `writeXmlAsPrimary` and UK),
     `CheckConstraint`, `ForeignKeyConstraint`, `NotNullConstraint`,
     `ExcludeConstraint`, and `DomainCheckConstraint`.
   - `noInherit` XML round-trip (`true` written, `false` omitted) on
     `CheckConstraint` and `NotNullConstraint`.
   - Legacy `enabled="false"` attribute on a constraint or domain check XML
     throws an actionable error (never silently ignored).
   - `clone()`, `equals()`, and `diff()` detect every transition among
     `null` / `true` / `false`.
   - `AbstractAlterTableFactory`: target `null` against original `true` emits
     **no SQL**; definition change with target `null` preserves original
     `enforced` / `validated` on recreation.
   - `RowPurgePlannerTest`:
     - On `UniqueConstraint`: rejects `enforced == null`, `enforced == false`,
       `validated == null`, and `validated == false`; accepts only
       `enforced == true && validated == true`.
     - On backing `Index` fallback: blocks backing index when owning constraint
       has `enforced == false`, `validated == false`, or deferred
       deferrability; still allows valid unique index when owning constraint
       has `enforced == null` or `validated == null`.
   - `DdlRiskAnalyzerTest`:
     - `State.Added` with `validated=false` or (`enforced=false` without
       `validated=true`) emits `NO_RISK_DETECTED` scoped to existing-row
       violations (not lock safety).
     - `State.Added` with `enforced=false && validated=true` (Oracle
       `DISABLE VALIDATE`) **still** emits the risk finding and live-data check
       plan.
     - `State.Modified` promoting `validated: false -> true`, `null -> true`
       (including when `enforced=false`), or `enforced: false -> true` (on
       validating dialects) triggers risk + live-data check plan.
     - `State.Modified` with target `validated=null` (`false -> null` or
       `true -> null`) is treated as no validation change requested; SQL Server
       `enforced: false -> true, validated: null` does not report existing-row
       validation risk.
     - `State.Modified` changing only `deferrability` or `noInherit` remains
       out of scope for existing-row violation risk.
2. **Dialect unit tests**:
   - Metadata reader tests verifying catalog values map to `enforced`,
     `validated`, `noInherit` (and leave `null` when catalog lacks the column).
   - CREATE DDL tests and version-boundary tests (PG 9.1 / 9.2 / 18 / 19,
     DB2 LUW 10.5 vs DB2 Host, MySQL 8.0.16 vs MariaDB, Vertica 7.2,
     Databricks Runtime 13.3 / 18.2).
   - Coupled-axis and state-only ALTER DDL tests covering every row of §3.2
     (including Oracle 4-state + single-axis preservation, SQL Server
     `NOCHECK` / `CHECK` / `WITH CHECK CHECK` + inline column CHECK,
     PostgreSQL 18 FK vs CHECK vs NOT NULL, DomainCheckConstraint).
   - Negative tests for explicitly forbidden combinations (SQL Server
     `(false, true)`, PG18 `(false, true)`, unsupported dialects rejecting
     `enforced=false` / `validated=false` / `noInherit=true`).
3. **`sqlapp-command` tests**:
   - `GenerateHtmlDocsCommandTest`: conditional columns appear only when a
     non-default state exists; default tables remain unchanged.
   - `GenerateExcelDocsCommandTest`: enforced/validated output reflects the new
     model.

## 8. Implementation phases (always-green order)

These phases are retained as implementation history.

The implementation followed these phases. Temporary fields and compatibility
paths mentioned here describe intermediate steps, not current APIs:

1. **Phase 1 — Additive shared model & ALTER infrastructure (`sqlapp-core`)**:
   - Add `ValidatedProperty`, `NoInheritProperty`, `SchemaProperties.VALIDATED`,
     `SchemaProperties.NO_INHERIT`.
   - Add `ValidatedProperty` to `Constraint` and `DomainCheckConstraint`; add
     `NoInheritProperty` to `CheckConstraint` and `NotNullConstraint`; unify
     `NotNullConstraint` and `UniqueConstraint.writeXmlAsPrimary`.
   - Keep `Constraint.enabled` temporarily so existing dialects still compile.
   - Add `null`-resolution and `addAlterConstraintStateDefinition` hook to
     `AbstractAlterTableFactory`.
   - Update `DdlRiskAnalyzer` (handling both `enforced`/`validated` and
     temporary `enabled` until Phase 4).
2. **Phase 2 — Core lifecycle dialects (`postgres`, `oracle`, `sqlserver`)**:
   - Migrate metadata readers, CREATE/ALTER/VALIDATE factories, domain checks,
     SQL Server inline column CHECKs, and tests to `enforced` / `validated` /
     `noInherit` (removing `specifics["notValid"]`, `specifics["noInherit"]`,
     `specifics["notEnforced"]`, `specifics["VALIDATED"]`,
     `specifics["is_not_trusted"]`, and invalid
     `Postgres180NotNullConstraintBuilder.setNotValid`).
3. **Phase 3 — Remaining dialects & `sqlapp-command`**:
   - Migrate `db2` (LUW and Host separately), `mysql`, `spanner`, `databricks`,
     `vertica`, `firebird`, `informix`, `hirdb`, `sybase`, `mdb`, and other
     dialects from `Constraint.enabled` to `enforced` / `validated`.
   - Ensure PK/UK readers and `*RowPurgeSupport` set `enforced=true,
     validated=true` where confirmed.
   - Update `table.html` and `GenerateExcelDocsCommand` in `sqlapp-command`.
4. **Phase 4 — Removal of `Constraint.enabled`, strict guards & docs sync**:
   - Remove `EnabledProperty` from `Constraint` and `DomainCheckConstraint` and
     add explicit XML error handlers for legacy `enabled` / `enable` attributes.
   - Enable `RowPurgePlanner` (`enforced == true && validated == true` +
     backing-index guard) and `AbstractSqlFactory` default guards for
     `validated=false` and `noInherit=true`.
   - Update `docs/development/roadmap.md`, `docs/development/README.md`,
     `docs/upgrading.md`, and Japanese translations (`site/translations/ja/`).

## Implementation boundaries

- This lifecycle implementation targets PostgreSQL through 18. CHECK enforcement
  changes use recreation on that version; PostgreSQL 19 support is outside this
  change.
- PostgreSQL CREATE DOMAIN cannot contain NOT VALID. An unvalidated named domain
  CHECK is added by a following ALTER DOMAIN ADD CONSTRAINT ... NOT VALID.
- Oracle domain ALTER normalizes omitted axes but keeps the existing explicit
  rejection of unsupported domain constraint changes. This change does not
  invent ALTER DOMAIN constraint syntax beyond the documented implementation.
- These changes do not query an external database or add per-object metadata
  queries. Real-engine verification uses disposable Docker containers separately
  from the unit tests.
- PostgreSQL unvalidated named NOT NULL constraints, like CHECK/FK constraints,
  are added after CREATE TABLE with ALTER TABLE; NOT VALID is not legal inside
  CREATE TABLE. The temporary-table generator rejects unvalidated or NO INHERIT
  named NOT NULL options rather than silently discarding them.
- Oracle retains its existing column/CHECK representation for NOT NULL. CREATE
  through NotNullConstraint rejects non-default enforcement/validation states;
  the column-only fallback cannot reproduce those states. Existing named
  constraints can still use the state-only ALTER and validation factories.

SQL references: [PostgreSQL 18 ALTER TABLE](https://www.postgresql.org/docs/18/sql-altertable.html),
[PostgreSQL 18 ALTER DOMAIN](https://www.postgresql.org/docs/18/sql-alterdomain.html),
[Oracle ALTER DOMAIN](https://docs.oracle.com/en/database/oracle/oracle-database/26/sqlrf/alter-domain.html),
[SQL Server ALTER TABLE](https://learn.microsoft.com/en-us/sql/t-sql/statements/alter-table-transact-sql),
[MySQL ALTER TABLE](https://dev.mysql.com/doc/refman/8.0/en/alter-table.html),
and [Db2 LUW ALTER TABLE](https://www.ibm.com/docs/en/db2/12.1.x?topic=statements-alter-table).

MySQL 8.0.16 has a dedicated dialect/resolver boundary, including both TINYINT(1)
mapping variants. MySQL-compatible products do not inherit non-enforced CHECK
support without their own verified implementation. Row purge also refuses a
nullable unique key when an explicitly unvalidated/non-enforced named NOT NULL
constraint is the only claimed non-null guarantee.

## Verification record (2026-12-27)

- All modules' test sources compiled with the repository Gradle Wrapper and
  Java 25 (`testClasses --offline`).
- The complete `:sqlapp-core:test` run passed. Earlier failures in concurrently
  changing Two-way SQL tests no longer reproduce in the final run.
- Full unit-test tasks passed for PostgreSQL, Oracle, SQL Server, MySQL, Db2 LUW,
  Firebird, Informix, Vertica, and HSQLDB after fixing the affected expectations
  and metadata fixtures. Other affected dialect tasks (Spanner, Databricks,
  HiRDB, MDB, Sybase, H2, SQLite, and Db2 host variants) also passed. External
  database tests retain their normal skip conditions.
- After the final PostgreSQL NOT NULL and Oracle creation guards, reran
  `:sqlapp-core-postgres:test` and `:sqlapp-core-oracle:test` with
  `--tests '*Constraint*Test' --tests '*Domain*Test'`: both passed. HTML and Excel
  documentation generation tests passed as well. Cross-dialect lifecycle and
  derived-product health-check tests passed.
- Test output was isolated under each module's
  `build/constraint-lifecycle-validation/` to avoid interference with concurrent
  Gradle runs. Those unit-test runs used no external database, Docker service,
  or production data. Docker acceptance runs are recorded separately below.
- `python -B scripts/check_documentation.py` passed (1,494 local links and 134
  reachable pages); the site's seven tests passed. Japanese translations of
  the new public compatibility guidance were reviewed. The translation checker
  still reports five pre-existing stale/invalid pages: compatibility, roadmap,
  command API, Gradle plugin README, and Gradle task reference. These unrelated
  differences were not accepted as translated.

### Docker acceptance

The opt-in Docker source set is also compiled and executed. It is separate from
the normal `testClasses` task. Its remaining legacy constraint API calls and
assertions on removed specifics keys were migrated to the shared properties.
The new `ConstraintLifecycleDockerTest` checks generated CREATE/ALTER SQL,
metadata/XML state preservation, rejection of new violating rows, failed
validation with existing violations, and successful validation after cleanup.
PostgreSQL additionally covers CHECK/FK enforcement changes, named NOT NULL with
existing NULL rows, NO INHERIT, and domain CHECK validation. Oracle covers all
four enforcement/validation combinations; SQL Server covers coupled trust loss
on disable and untrusted re-enable.

The existing `OracleExplicitSqlOperationTest` also passed its three cases, and
`SqlServerExplicitSqlOperationTest` passed on all four images: 2017, 2019, 2022,
and 2025. Run those checks with:

```powershell
.\gradlew.bat :sqlapp-core-dialect-test:dockerTest --tests '*ConstraintLifecycleDockerTest.oracle23' --tests '*OracleExplicitSqlOperationTest' --tests '*SqlServerExplicitSqlOperationTest' --offline --console=plain --max-workers=2
```

Observed engines and final results:

| Engine | Lifecycle verification | Result |
| --- | --- | --- |
| PostgreSQL 18.4 | CHECK/FK enforcement, CHECK/NOT NULL/domain validation, metadata/XML | Passed |
| Oracle Free 23.26.4.0.0 (26ai branding) | Four CHECK states, validation failures/recovery, metadata/XML | Passed |
| MySQL 8.0.46 | Non-enforced CHECK, validation on enabling, metadata/XML | Passed |
| SQL Server 2022 (16.00.4335) | CHECK trust/enforcement coupling, validation failures/recovery, metadata/XML | Passed |
| Db2 LUW 12.1.5 (`SQL120150`) | CHECK enforcement, validation on enabling, metadata/XML | Passed after reader fix |

The initial combined acceptance run passed six cases (the four main lifecycle
cases and the existing explicit-operation cases on PostgreSQL 18.4 and 19.0),
but found that the Db2 CHECK reader left enforcement unknown. The query now
joins `SYSCAT.TABCONST` in the same batched SELECT and maps `ENFORCED` to a nullable
Boolean. It uses the same catalog column already used by the Db2 FK reader;
there is no new per-constraint query or dependency. No validation/trust state
is inferred from that enforcement column. The new reader regression test covers
confirmed true, confirmed false, and unknown. All 452 Db2 module unit tests and
the Db2 Docker acceptance test passed after this fix.

```powershell
.\gradlew.bat :sqlapp-core-dialect-test:dockerTest --tests '*ConstraintLifecycleDockerTest' --tests '*PostgresExplicitSqlOperationTest' --offline --console=plain --max-workers=2
.\gradlew.bat :sqlapp-core-db2:test :sqlapp-core-dialect-test:dockerTest --tests '*Db2ConstraintLifecycleDockerTest' --offline --console=plain --max-workers=2
```

Across these runs, all 14 distinct acceptance cases passed after the fix. The
PostgreSQL 19.0 case checks the existing explicit validation/checkpoint/COPY
path; it does not extend the lifecycle matrix above to all PostgreSQL 19 states.
All containers were disposable test-owned instances. No external or production
database was accessed. Other products and exact older lifecycle version
boundaries (including MySQL 8.0.16) were not exercised by this Docker run.

### Follow-up verification

The follow-up adds Oracle write-restriction diagnostics (`DDL012`) and
unfulfilled lifecycle-state diagnostics (`DDL013`, ruleset version 5), preserves
the omitted-axis rule, and removes Yugabyte's remaining legacy `notValid` lookup.
Yugabyte unit tests verify exactly one FK creation after a placed unique
constraint for both validated and unvalidated FKs. Current-run test results are
reported separately from the historical verification record above.

References for conservative unknown state:
[H2 constraint and integrity commands](https://www.h2database.com/html/commands.html),
[HSQLDB integrity controls](https://www.hsqldb.org/doc/guide/management-chapt.html),
[SQLite integrity PRAGMAs](https://www.sqlite.org/pragma.html), and
[Oracle ORA-25128](https://docs.oracle.com/en/error-help/db/ora-25128/).

### Follow-up results (2026-12-27)

Executed with Java 25 and the repository Gradle Wrapper, using `--offline
--console=plain --max-workers=2 --continue` and
`-Dorg.gradle.java.compile-classpath-packaging=true`. A temporary init script
isolated all output under the OS temporary directory. Repository build scripts,
dependency versions and local settings were not changed for this verification.

| Task / scope | Tests | Skipped | Failures / errors |
|---|---:|---:|---:|
| `:sqlapp-core:test` (one unrelated class excluded; see below) | 3030 | 1 | 0 |
| `:sqlapp-core-oracle:test` | 721 | 16 | 0 |
| `:sqlapp-core-mysql:test` | 507 | 8 | 0 |
| `:sqlapp-core-yugabyte:test` | 49 | 1 | 0 |
| `:sqlapp-core-db2:test` | 452 | 0 | 0 |
| `:sqlapp-core-h2:test` | 400 | 0 | 0 |
| `:sqlapp-core-hsql:test` | 241 | 0 | 0 |
| `:sqlapp-core-sqlite:test` | 883 | 0 | 0 |
| `:sqlapp-core-postgres:test` | 753 | 28 | 0 |
| `:sqlapp-core-dialect-test:test --tests '*ConstraintLifecycleDialectTest'` | 7 | 0 | 0 |
| `:sqlapp-command:test --tests '*DiagnoseDdlRisk*Test'` | 16 | 0 | 0 |
| `:sqlapp-core-dialect-test:dockerTest --tests '*ConstraintLifecycleDockerTest.oracle23'` | 1 | 0 | 0 |

The final invocation passed: 7,006 tests passed and 54 were skipped under their
normal conditions. This is not a claim that the entire repository test suite ran.
The unrelated in-progress `RowPurgeJdbcCutoffTest` referenced a missing
`RowPurgeStatement.TimestampCutoff` API and blocked test-source compilation; the
temporary init script excluded that one class. The Docker compilation was
restricted to `ConstraintLifecycleDockerTest.java`; other Docker test sources
were not compiled in the final invocation. Earlier attempts encountered missing
class outputs and unrelated Docker compilation failures; the final run used
isolated output and JAR compile classpaths.

Oracle Free 23.26.4.0.0 (26ai branding), from
`gvenzl/oracle-free:23-slim-faststart`, confirmed the generated warning, preserved
validation, ORA-25128 for INSERT/UPDATE/DELETE with an existing valid row, and
successful writes after explicitly requesting both axes false. The test also
retained the existing four-state, metadata and XML checks. Its disposable
container was removed after completion. No external or production database was
accessed; no SQL Server NOT FOR REPLICATION experiment was performed.

`python -B scripts/check_documentation.py` passed (1,501 links, 134 reachable
pages), and the site's `npm test` passed all seven tests. Reviewed Japanese
public-guide translations were updated with their source hashes. Translation
validation still reports the same five unrelated stale/invalid pages:
compatibility, roadmap, command API, Gradle plugin README and task reference.
